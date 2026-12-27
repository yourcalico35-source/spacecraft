package com.spacecraft.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.math.ShipTransform;
import java.util.Locale;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.joml.Vector3dc;

/**
 * {@code /spacecraft ship …} : assemblage, désassemblage, inspection et commandes de mouvement de débogage, et
 * {@code /spacecraft debug attach} (vie à bord), réservées aux opérateurs.
 *
 * <p>Le nœud {@code spacecraft} est partagé avec les autres commandes du mod, dont certaines ouvertes à tous
 * ({@code grid info}). Brigadier fusionne les nœuds littéraux de même nom en gardant le {@code requires} du
 * premier enregistré : la restriction porte donc sur chaque sous-commande, pas sur la racine ni sur le nœud
 * {@code ship}, qui accueille aussi {@code ship name} (ouverte à l'équipage du vaisseau, {@code OrbitCommands}).
 */
public final class ShipCommands {
	private static final SimpleCommandExceptionType NOT_FOUND =
		new SimpleCommandExceptionType(Component.translatable("message.spacecraft.ship.not_found"));

	private ShipCommands() {
	}

	/** Action sur un vaisseau désigné par son identifiant d'entité ou par « nearest ». */
	@FunctionalInterface
	private interface ShipAction {
		int run(CommandContext<CommandSourceStack> context, ShipEntity ship) throws CommandSyntaxException;
	}

	public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("spacecraft")
			.then(Commands.literal("ship")
				.then(op("assemble")
					.then(Commands.argument("pos", BlockPosArgument.blockPos())
						.executes(c -> report(c.getSource(),
							ShipAssembler.assemble(c.getSource().getLevel(), BlockPosArgument.getLoadedBlockPos(c, "pos"))))))
				.then(withTarget(op("disassemble"), (c, ship) -> report(c.getSource(), ShipDisassembler.disassemble(ship))))
				.then(withTarget(op("info"), ShipCommands::info))
				.then(withTarget(op("delete"), ShipCommands::delete))
				.then(withTarget(op("stop"), ShipCommands::stop))
				.then(op("list").executes(c -> list(c.getSource())))
				.then(withExplicitTarget(op("park"), toggleArguments(ShipCommands::park)))
				.then(withExplicitTarget(op("anchor"), toggleArguments(ShipCommands::anchor)))
				.then(withExplicitTarget(op("velocity"), vectorArguments((c, ship, v) -> {
					if (refuseMotion(c, ship)) {
						return 0;
					}
					ship.setVelocity(v);
					// Vitesse retenue, bornée à la vitesse maximale.
					String applied = format(ship.getVelocity());
					c.getSource().sendSuccess(() -> Component.translatable("message.spacecraft.ship.velocity", ship.getId(), applied), true);
					return 1;
				})))
				.then(withExplicitTarget(op("spin"), vectorArguments((c, ship, w) -> {
					if (refuseMotion(c, ship)) {
						return 0;
					}
					ship.setAngularVelocity(w);
					String applied = format(ship.getAngularVelocity());
					c.getSource().sendSuccess(() -> Component.translatable("message.spacecraft.ship.spin", ship.getId(), applied), true);
					return 1;
				}))))
			.then(Commands.literal("debug")
				.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.then(Commands.literal("attach")
					.executes(c -> debugAttach(c.getSource(), c.getSource().getPlayerOrException()))
					.then(Commands.argument("player", EntityArgument.player())
						.executes(c -> debugAttach(c.getSource(), EntityArgument.getPlayer(c, "player")))))));
	}

	/** Sous-commande réservée aux opérateurs. */
	private static LiteralArgumentBuilder<CommandSourceStack> op(String name) {
		return Commands.literal(name).requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS));
	}

	/**
	 * {@code /spacecraft debug attach [joueur]} : état d'attache côté serveur (vaisseau, pieds et regard locaux, position
	 * monde), séquences du protocole et compteurs (corrections, refus, téléportations, détachements imposés).
	 */
	private static int debugAttach(CommandSourceStack source, ServerPlayer player) {
		ShipAttachment attachment = ShipAttachable.of(player);
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		String state = attachment == null
			? (ServerShipAttachments.isRestorePending(player) ? "restauration en attente" : "non attaché")
			: String.format(Locale.ROOT, "vaisseau %d, pieds %s, regard (%.1f, %.1f), au sol %s, monde %s", attachment.shipId,
				format(attachment.actualFeet()), attachment.yaw, attachment.pitch, attachment.onGround, format(player.position()));
		Component line = Component.literal(player.getScoreboardName() + " : " + state);
		Component counters = Component.literal(String.format(Locale.ROOT,
			"séquences client %d / serveur %d ; corrections %d, refus %d, attaches %d, détachements imposés %d (%s), téléportations %d (%d attaché)",
			session.lastClientSeq(), session.serverSeq(), session.corrections, session.rejectedClaims, session.acceptedClaims, session.forcedDetaches,
			session.lastForcedReason, session.teleports, session.teleportsWhileAttached));
		source.sendSuccess(() -> line, false);
		source.sendSuccess(() -> counters, false);
		return attachment == null ? 0 : 1;
	}

	@FunctionalInterface
	private interface VectorAction {
		int run(CommandContext<CommandSourceStack> context, ShipEntity ship, Vector3d vector);
	}

	/** Ajoute trois arguments réels x y z à une action de vaisseau. */
	private static ShipActionNode vectorArguments(VectorAction action) {
		return (literal, resolver) -> literal.then(Commands.argument("x", DoubleArgumentType.doubleArg())
			.then(Commands.argument("y", DoubleArgumentType.doubleArg())
				.then(Commands.argument("z", DoubleArgumentType.doubleArg())
					.executes(c -> action.run(c, resolver.resolve(c), new Vector3d(
						DoubleArgumentType.getDouble(c, "x"), DoubleArgumentType.getDouble(c, "y"), DoubleArgumentType.getDouble(c, "z")))))));
	}

	@FunctionalInterface
	private interface ToggleAction {
		int run(CommandContext<CommandSourceStack> context, ShipEntity ship, boolean on);
	}

	/** Ajoute les littéraux {@code on} et {@code off} à une action de vaisseau. */
	private static ShipActionNode toggleArguments(ToggleAction action) {
		return (literal, resolver) -> literal
			.then(Commands.literal("on").executes(c -> action.run(c, resolver.resolve(c), true)))
			.then(Commands.literal("off").executes(c -> action.run(c, resolver.resolve(c), false)));
	}

	/** Vitesse imposée refusée à un vaisseau illisible ou à une station ancrée (message d'échec envoyé). */
	private static boolean refuseMotion(CommandContext<CommandSourceStack> context, ShipEntity ship) {
		if (ship.isUnreadable()) {
			context.getSource().sendFailure(Component.translatable("message.spacecraft.ship.unreadable", ship.getId()));
			return true;
		}
		if (ship.isAnchored()) {
			context.getSource().sendFailure(Component.translatable("message.spacecraft.ship.is_anchored", ship.getId()));
			return true;
		}
		return false;
	}

	@FunctionalInterface
	private interface ShipResolver {
		ShipEntity resolve(CommandContext<CommandSourceStack> context) throws CommandSyntaxException;
	}

	@FunctionalInterface
	private interface ShipActionNode {
		ArgumentBuilder<CommandSourceStack, ?> attach(ArgumentBuilder<CommandSourceStack, ?> node, ShipResolver resolver);
	}

	/**
	 * Action simple : {@code <literal>} (vaisseau le plus proche de la source), {@code <literal> nearest}
	 * et {@code <literal> <id>}.
	 */
	private static ArgumentBuilder<CommandSourceStack, ?> withTarget(ArgumentBuilder<CommandSourceStack, ?> literal, ShipAction action) {
		ShipActionNode node = (builder, resolver) -> builder.executes(c -> action.run(c, resolver.resolve(c)));
		node.attach(literal, ShipCommands::nearest);
		return withExplicitTarget(literal, node);
	}

	/** Cible explicite ({@code nearest} ou identifiant) : obligatoire pour les actions à arguments, sans ambiguïté. */
	private static ArgumentBuilder<CommandSourceStack, ?> withExplicitTarget(ArgumentBuilder<CommandSourceStack, ?> literal, ShipActionNode node) {
		literal.then(node.attach(Commands.literal("nearest"), ShipCommands::nearest));
		literal.then(node.attach(Commands.argument("id", IntegerArgumentType.integer(0)),
			c -> byId(c.getSource(), IntegerArgumentType.getInteger(c, "id"))));
		return literal;
	}

	private static ShipEntity nearest(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		return nearest(context.getSource());
	}

	private static ShipEntity nearest(CommandSourceStack source) throws CommandSyntaxException {
		return ShipManager.get(source.getLevel()).nearest(source.getPosition(), Double.MAX_VALUE / 4).orElseThrow(NOT_FOUND::create);
	}

	private static ShipEntity byId(CommandSourceStack source, int id) throws CommandSyntaxException {
		for (ServerLevel level : source.getServer().getAllLevels()) {
			ShipEntity ship = ShipManager.get(level).byId(id);
			if (ship != null) {
				return ship;
			}
		}
		throw NOT_FOUND.create();
	}

	private static int report(CommandSourceStack source, ShipOperationResult result) {
		if (result.success()) {
			source.sendSuccess(result::message, true);
			return 1;
		}
		source.sendFailure(result.message());
		return 0;
	}

	private static int info(CommandContext<CommandSourceStack> context, ShipEntity ship) {
		ShipTransform transform = ship.getTransform();
		AABB bounds = ship.getWorldBounds();
		Component message = Component.translatable("message.spacecraft.ship.info",
			ship.getId(), ship.getStorage().blockCount(), Math.round(ship.getMass()),
			format(transform.position()), format(transform.centerOfMass()),
			String.format(Locale.ROOT, "(%.3f, %.3f, %.3f, %.3f)", transform.rotation().x(), transform.rotation().y(), transform.rotation().z(), transform.rotation().w()),
			format(ship.getVelocity()), format(ship.getAngularVelocity()),
			ship.isAsleep() ? CommonComponents.GUI_YES : CommonComponents.GUI_NO,
			String.format(Locale.ROOT, "%.1f × %.1f × %.1f", bounds.getXsize(), bounds.getYsize(), bounds.getZsize()));
		context.getSource().sendSuccess(() -> message, false);
		Component state = Component.translatable("message.spacecraft.ship.motion",
			Component.translatable("message.spacecraft.ship.motion." + ship.getMotionState().name().toLowerCase(Locale.ROOT)),
			ship.getCollisionBody().lastContactCount());
		context.getSource().sendSuccess(() -> state, false);
		MinecraftServer server = context.getSource().getServer();
		Component owner = Component.translatable("message.spacecraft.ship.owner", ShipOwnership.ownerLabel(ship),
			Component.translatable(ShipOwnership.protectionActive(server) ? "message.spacecraft.ship.protection.on" : "message.spacecraft.ship.protection.off"));
		context.getSource().sendSuccess(() -> owner, false);
		if (ship.isUnreadable()) {
			context.getSource().sendFailure(Component.translatable("message.spacecraft.ship.unreadable", ship.getId()));
		}
		return 1;
	}

	private static int delete(CommandContext<CommandSourceStack> context, ShipEntity ship) {
		int id = ship.getId();
		ship.discard();
		context.getSource().sendSuccess(() -> Component.translatable("message.spacecraft.ship.deleted", id), true);
		return 1;
	}

	private static int park(CommandContext<CommandSourceStack> context, ShipEntity ship, boolean on) {
		if (ship.isUnreadable() || ship.isAnchored()) {
			context.getSource().sendFailure(Component.translatable(ship.isUnreadable()
				? "message.spacecraft.ship.unreadable" : "message.spacecraft.ship.is_anchored", ship.getId()));
			return 0;
		}
		ship.setParked(on);
		context.getSource().sendSuccess(() -> Component.translatable(on ? "message.spacecraft.ship.parked" : "message.spacecraft.ship.unparked",
			ship.getId()), true);
		return 1;
	}

	private static int anchor(CommandContext<CommandSourceStack> context, ShipEntity ship, boolean on) {
		if (ship.isUnreadable()) {
			context.getSource().sendFailure(Component.translatable("message.spacecraft.ship.unreadable", ship.getId()));
			return 0;
		}
		ship.setAnchored(on);
		context.getSource().sendSuccess(() -> Component.translatable(on ? "message.spacecraft.ship.anchored" : "message.spacecraft.ship.unanchored",
			ship.getId()), true);
		return 1;
	}

	private static int stop(CommandContext<CommandSourceStack> context, ShipEntity ship) {
		ship.stopMotion();
		context.getSource().sendSuccess(() -> Component.translatable("message.spacecraft.ship.stopped", ship.getId()), true);
		return 1;
	}

	private static int list(CommandSourceStack source) {
		int count = 0;
		for (ServerLevel level : source.getServer().getAllLevels()) {
			for (ShipEntity ship : ShipManager.get(level).ships()) {
				count++;
				Component line = Component.translatable("message.spacecraft.ship.list_entry", ship.getId(),
					level.dimension().identifier().toString(), format(ship.getTransform().position()), ship.getStorage().blockCount());
				source.sendSuccess(() -> line, false);
			}
		}
		int total = count;
		source.sendSuccess(() -> Component.translatable("message.spacecraft.ship.list_total", total), false);
		return total;
	}

	private static String format(Vec3 v) {
		return String.format(Locale.ROOT, "(%.3f, %.3f, %.3f)", v.x, v.y, v.z);
	}

	private static String format(Vector3dc v) {
		return String.format(Locale.ROOT, "(%.2f, %.2f, %.2f)", v.x(), v.y(), v.z());
	}
}
