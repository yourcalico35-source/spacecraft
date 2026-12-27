package com.spacecraft.command;

import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintAccess;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintIndex;
import com.spacecraft.blueprint.BlueprintItem;
import com.spacecraft.blueprint.BlueprintLibrary;
import com.spacecraft.blueprint.BlueprintPrinter;
import com.spacecraft.blueprint.BlueprintRef;
import com.spacecraft.logic.LogThrottle;
import com.spacecraft.mixin.CommandSourceStackAccessor;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.TemplateRotationArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Rotation;
import org.jspecify.annotations.Nullable;

/**
 * {@code /spacecraft blueprint print} (et {@code /blueprint print}) : un joueur en mode créatif, opérateur ou non, fait apparaître
 * d'un coup le vaisseau d'un plan auquel il a droit (P9_DESIGN §9.10). Syntaxe :
 * <ul>
 *   <li>{@code print} : plan tenu en main principale, devant le joueur, sans rotation ;</li>
 *   <li>{@code print hand [<pos>] [<rotation>]} : plan tenu en main, posé sur la case d'appui {@code <pos>} ;</li>
 *   <li>{@code print <plan> [<pos>] [<rotation>]} : plan de la bibliothèque du serveur, désigné comme pour {@code load}.</li>
 * </ul>
 *
 * <p>Seul compte le joueur qui a tapé la commande ({@link #requester}) : la console, un bloc de commande, RCON, toute fonction (même
 * {@code /function} lancé par un joueur, récompense de progrès : pile muette), un faux joueur d'un autre mod, un joueur absent de la
 * liste des joueurs et un {@code /execute as} lancé par l'une de ces sources sont refusés ; avec {@code /execute as} lancé par un
 * joueur, c'est lui qui imprime (son mode, sa main, ses droits, sa limite ; il est le propriétaire). Il doit être en créatif, même
 * opérateur. Ses droits sont les siens ({@link BlueprintAccess#isManager}), jamais ceux de la pile reçue. Plans permis : les siens et
 * les plans partagés (règle de {@code load}), tous pour un gestionnaire ; un plan qu'il ne peut pas voir est « introuvable » ; une
 * copie protégée de l'hôtel des ventes est toujours refusée ({@link BlueprintAccess}).
 *
 * <p>Délais : au plus un essai par tick et par joueur, gestionnaire compris (un {@code /execute as @e} ne multiplie rien ; refus sans
 * délai annoncé) ; pour un
 * joueur ordinaire, {@value #RETRY_TICKS} ticks dès que son plan est résolu (même si l'impression est ensuite refusée : un refus
 * coûte au serveur) et {@value #COOLDOWN_TICKS} ticks après une impression réussie. Un joueur ordinaire n'imprime qu'à sa portée
 * ({@link BlueprintPrinter.Request#trusted}). Les règles du monde (place, limites, espace) sont celles de {@link BlueprintPrinter}.
 * Les parties mobiles du plan s'impriment avec lui, au repos ; le message en donne le nombre.
 * Chaque impression, chaque refus d'accès d'un plan tenu en main et chaque refus d'une pile muette (personne ne lit sa réponse) vont au
 * journal (refus limités en rafale).
 */
public final class BlueprintPrintCommand {
	/** Délai après une impression réussie d'un joueur ordinaire (5 s). */
	static final int COOLDOWN_TICKS = 100;
	/** Délai d'un joueur ordinaire dès que son plan est résolu, même si l'impression est refusée ensuite (1 s). */
	static final int RETRY_TICKS = 20;

	private static final String KEY = "command.spacecraft.blueprint.print.";
	/** Dernier essai et fin du délai de chaque joueur (ticks du serveur). */
	private static final Map<UUID, Gate> GATES = new HashMap<>();
	/** Refus d'accès au journal : une rafale, puis une ligne de temps en temps (un joueur peut les enchaîner). */
	private static final LogThrottle DENIED_LOG = LogThrottle.flood();

	private BlueprintPrintCommand() {
	}

	/** Nœud {@code print} de l'arbre des commandes de plan ({@link BlueprintCommands#tree}). Pas de {@code requires} : refus clairs. */
	static LiteralArgumentBuilder<CommandSourceStack> node() {
		return Commands.literal("print")
			.executes(context -> print(context.getSource(), null, null, Rotation.NONE))
			.then(placement(Commands.literal("hand").executes(context -> print(context.getSource(), null, null, Rotation.NONE)), false))
			.then(placement(BlueprintCommands.planArgument(BlueprintCommands.Access.LOAD)
				.executes(context -> print(context.getSource(), plan(context), null, Rotation.NONE)), true));
	}

	/** Branches {@code [<pos>] [<rotation>]} sous {@code parent}. */
	private static <T extends ArgumentBuilder<CommandSourceStack, T>> T placement(T parent, boolean named) {
		return parent.then(Commands.argument("pos", BlockPosArgument.blockPos())
			.executes(context -> print(context.getSource(), named ? plan(context) : null, BlockPosArgument.getBlockPos(context, "pos"), Rotation.NONE))
			.then(Commands.argument("rotation", TemplateRotationArgument.templateRotation())
				.executes(context -> print(context.getSource(), named ? plan(context) : null, BlockPosArgument.getBlockPos(context, "pos"),
					TemplateRotationArgument.getRotation(context, "rotation")))));
	}

	private static String plan(CommandContext<CommandSourceStack> context) {
		return com.mojang.brigadier.arguments.StringArgumentType.getString(context, "plan");
	}

	/**
	 * Imprime le plan désigné ({@code query} null : plan tenu en main principale), posé sur la case d'appui {@code support} (null :
	 * devant la source, selon sa position et son lacet). Renvoie 1 si le vaisseau est créé, 0 sinon (refus envoyé à la source).
	 */
	static int print(CommandSourceStack source, @Nullable String query, @Nullable BlockPos support, Rotation rotation) {
		// Pile muette : toute fonction (récompense de progrès, /function, fonctions du serveur) ; un joueur qui tape ne l'est jamais.
		// Personne ne lit la réponse : le refus va au journal, pour les administrateurs.
		if (source.isSilent()) {
			deniedSilent(source);
			source.sendFailure(Component.translatable(KEY + "player_only"));
			return 0;
		}
		ServerPlayer requester = requester(source);
		if (requester == null || requester instanceof FakePlayer) {
			source.sendFailure(Component.translatable(KEY + "player_only"));
			return 0;
		}
		if (!requester.isCreative()) {
			source.sendFailure(Component.translatable(KEY + "creative_only"));
			return 0;
		}
		// Droits du joueur lui-même : ni une pile élevée (fonction, mod) ni l'entité d'un /execute as ne comptent.
		CommandSourceStack rights = requester.createCommandSourceStack();
		boolean manager = BlueprintAccess.isManager(requester);
		long now = source.getServer().getTickCount();
		UUID id = requester.getUUID();
		Gate gate = GATES.get(id);
		if (gate != null && now < gate.attempt()) {
			gate = null; // autre serveur dans la même JVM (solo) : temps remis à zéro
		}
		if (gate != null && !manager && now < gate.openAt()) {
			long seconds = Math.max(1L, (gate.openAt() - now + 19L) / 20L);
			source.sendFailure(Component.translatable(KEY + "cooldown", seconds));
			return 0;
		}
		if (gate != null && gate.attempt() == now) {
			// Gestionnaire, ou joueur ordinaire refusé avant que son plan soit résolu : un seul essai par tick, sans délai à annoncer.
			source.sendFailure(Component.translatable(KEY + "one_per_tick"));
			return 0;
		}
		GATES.entrySet().removeIf(entry -> entry.getValue().attempt() < now && entry.getValue().openAt() <= now);
		GATES.put(id, new Gate(now, gate == null ? now : gate.openAt()));

		Resolved resolved = query == null ? fromHand(source, requester, manager) : fromLibrary(source, rights, query);
		if (resolved == null) {
			return 0;
		}
		if (!manager) {
			GATES.put(id, new Gate(now, now + RETRY_TICKS));
		}
		BlueprintData plan = resolved.data();
		BlueprintPrinter.Placement placement = support != null
			? BlueprintPrinter.Placement.above(support, plan, BlueprintPrinter.yaw(rotation))
			: BlueprintPrinter.Placement.inFront(BlockPos.containing(source.getPosition()), Direction.fromYRot(source.getRotation().y), plan,
				BlueprintPrinter.yaw(rotation), BlueprintPrinter.DEFAULT_GAP);
		BlueprintPrinter.Request request = new BlueprintPrinter.Request(id, requester.getScoreboardName(), requester, resolved.origin(),
			manager);
		switch (BlueprintPrinter.print(source.getLevel(), plan, placement, request)) {
			case BlueprintPrinter.Result.Refused refused -> {
				source.sendFailure(refused.message());
				return 0;
			}
			case BlueprintPrinter.Result.Printed printed -> {
				if (!manager) {
					GATES.put(id, new Gate(now, now + COOLDOWN_TICKS));
				}
				int shipId = printed.ship().getId();
				int parts = printed.parts().size();
				source.sendSuccess(() -> parts > 1 ? Component.translatable(KEY + "done_parts", plan.name(), plan.totalBlockCount(), parts, shipId)
					: Component.translatable(KEY + (parts == 1 ? "done_part" : "done"), plan.name(), plan.totalBlockCount(), shipId), true);
				if (printed.headsMissing() > 0) {
					source.sendFailure(Component.translatable(KEY + "heads_missing", printed.headsMissing()));
				}
				return 1;
			}
		}
	}

	/** Dernier essai d'un joueur et tick à partir duquel il peut réessayer (joueur ordinaire). */
	private record Gate(long attempt, long openAt) {
	}

	/**
	 * Joueur qui a tapé la commande : celui dont la source de commande ({@link ServerPlayer#commandSource}) est l'émetteur de la pile
	 * (l'accesseur {@link CommandSourceStackAccessor}), et qui est bien le joueur connecté sous son UUID (pas un PNJ d'un autre mod).
	 * {@code /execute as} change l'entité, pas l'émetteur. Null : console, bloc de commande, RCON, ou {@code /execute as} lancé par
	 * l'une d'elles.
	 */
	static @Nullable ServerPlayer requester(CommandSourceStack source) {
		CommandSource emitter = ((CommandSourceStackAccessor) source).spacecraft$source();
		ServerPlayer player = source.getPlayer();
		ServerPlayer found = null;
		if (player != null && player.commandSource() == emitter) {
			found = player;
		} else {
			for (ServerPlayer online : source.getServer().getPlayerList().getPlayers()) {
				if (online.commandSource() == emitter) {
					found = online;
					break;
				}
			}
		}
		return found != null && source.getServer().getPlayerList().getPlayer(found.getUUID()) == found ? found : null;
	}

	/** Plan trouvé et son dépôt (journal). */
	private record Resolved(BlueprintData data, String origin) {
	}

	/**
	 * Plan tenu en main principale ({@link BlueprintAccess#resolve}) : copie protégée refusée, envoi d'un autre joueur et plan de
	 * bibliothèque non permis « introuvables », comme s'ils n'existaient pas ; chacun de ces refus va au journal.
	 */
	private static @Nullable Resolved fromHand(CommandSourceStack source, ServerPlayer requester, boolean manager) {
		BlueprintRef ref = BlueprintItem.ref(requester.getMainHandItem());
		if (ref == null) {
			source.sendFailure(Component.translatable(KEY + "no_plan"));
			return null;
		}
		return switch (BlueprintAccess.resolve(requester, manager, ref)) {
			case BlueprintAccess.Resolution.Found found -> new Resolved(found.data(), found.origin());
			case BlueprintAccess.Resolution.Protected ignored -> {
				denied(requester, ref, "copie protégée de l'hôtel des ventes");
				source.sendFailure(Component.translatable(KEY + "protected"));
				yield null;
			}
			case BlueprintAccess.Resolution.Hidden hidden -> {
				denied(requester, ref, hidden.why());
				yield notFound(source, ref);
			}
			case BlueprintAccess.Resolution.Missing ignored -> notFound(source, ref);
			case BlueprintAccess.Resolution.Unreadable unreadable -> {
				source.sendFailure(Component.translatable("command.spacecraft.blueprint.load.unreadable", unreadable.fileName(),
					Component.translatable(unreadable.problem().translationKey())));
				yield null;
			}
		};
	}

	/** Plan de la bibliothèque désigné par son nom (règles et messages de {@code load} : un plan invisible n'existe pas). */
	private static @Nullable Resolved fromLibrary(CommandSourceStack source, CommandSourceStack rights, String query) {
		BlueprintLibrary library = BlueprintLibrary.get(source.getServer());
		BlueprintIndex.Entry entry = BlueprintCommands.find(rights, library, query, BlueprintCommands.Access.LOAD);
		if (entry == null) {
			return null;
		}
		BlueprintData data = BlueprintCommands.readOrReport(rights, library, entry);
		return data == null ? null : new Resolved(data, "bibliothèque");
	}

	private static @Nullable Resolved notFound(CommandSourceStack source, BlueprintRef ref) {
		source.sendFailure(Component.translatable("command.spacecraft.blueprint.not_found", ref.name()));
		return null;
	}

	/**
	 * Refus d'une pile muette au journal (débit borné) : le joueur émetteur s'il est connu (récompense de progrès, {@code /function}
	 * lancé par un joueur), sinon le nom de la source (fonction du serveur).
	 */
	private static void deniedSilent(CommandSourceStack source) {
		ServerPlayer emitter = requester(source);
		DENIED_LOG.info(SpaceCraft.LOGGER, source.getServer().getTickCount(), "Impression refusée à {} ({}) : pile de commande muette (fonction)",
			emitter != null ? emitter.getScoreboardName() : source.getTextName(), emitter != null ? emitter.getUUID() : "pas un joueur");
	}

	private static void denied(ServerPlayer requester, BlueprintRef ref, String why) {
		DENIED_LOG.info(SpaceCraft.LOGGER, requester.level().getServer().getTickCount(), "Impression refusée à {} ({}) : plan {} « {} » tenu en main ({})",
			requester.getScoreboardName(), requester.getUUID(), ref.id(), ref.name(), why);
	}
}
