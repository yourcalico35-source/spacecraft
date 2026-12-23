package com.spacecraft.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.LegacySlopeConversion;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.UuidArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

/**
 * {@code /spacecraft armor legacy …} (opérateurs, niveau 2) : anciennes pentes {@code light_armor_slope} (ARMOR_SHAPES_DESIGN,
 * décision 5, lot 2 ; confirmation : corrections après revue, point 2).
 * <ul>
 *   <li>{@code count [rayon] [centre]} : compte, sans rien modifier, celles des chunks chargés autour du centre (64 blocs par
 *       défaut, horizontalement, toute la hauteur) et celles des vaisseaux chargés du niveau (avec leur UUID) ; rend un jeton de
 *       confirmation valable 60 s pour cette source, ce centre et ce rayon ;</li>
 *   <li>{@code convert <rayon> [centre]} : même bilan et même jeton, sans rien modifier ;
 *       {@code convert <rayon> [centre] confirm <jeton>} : convertit ;</li>
 *   <li>{@code ship <uuid>} : bilan et jeton pour un vaisseau chargé ; {@code ship <uuid> confirm <jeton>} : convertit.</li>
 * </ul>
 * Depuis la console (sans entité), le centre doit être donné explicitement (sinon ce serait le point d'apparition).
 * <b>Irréversible</b> : sur le monde d'un joueur, seulement avec son accord et une sauvegarde ; à essayer d'abord sur une copie.
 * Les plans de la bibliothèque ne sont pas convertis (l'ancienne pente reste projetable).
 */
public final class ArmorCommands {
	/** Rayon par défaut du comptage (blocs). */
	private static final int DEFAULT_RADIUS = 64;
	/** Rayon maximal (blocs) : seuls les chunks chargés sont lus. */
	private static final int MAX_RADIUS = 1024;
	/** Durée de validité d'un jeton (ticks du niveau : 60 s). */
	static final long TOKEN_TICKS = 1200;

	/** Conversion en attente de confirmation : jeton, cible (monde : centre et rayon ; vaisseau : UUID), dimension, échéance. */
	private record Pending(String token, ResourceKey<Level> dimension, @Nullable BlockPos center, int radius, @Nullable UUID ship, long expiresAt) {
	}

	/** Conversions en attente, par source (entité, ou nom de la source sans entité). */
	private static final Map<String, Pending> PENDING = new ConcurrentHashMap<>();

	private ArmorCommands() {
	}

	public static void initialize() {
		CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) -> register(dispatcher));
	}

	private static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("spacecraft")
			.then(Commands.literal("armor")
				.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.then(Commands.literal("legacy")
					.then(Commands.literal("count")
						.executes(context -> preview(context.getSource(), DEFAULT_RADIUS, null))
						.then(Commands.argument("radius", IntegerArgumentType.integer(0, MAX_RADIUS))
							.executes(context -> preview(context.getSource(), radius(context), null))
							.then(Commands.argument("center", BlockPosArgument.blockPos())
								.executes(context -> preview(context.getSource(), radius(context), BlockPosArgument.getBlockPos(context, "center"))))))
					.then(Commands.literal("convert")
						.then(Commands.argument("radius", IntegerArgumentType.integer(0, MAX_RADIUS))
							.executes(context -> preview(context.getSource(), radius(context), null))
							.then(Commands.literal("confirm")
								.then(Commands.argument("token", StringArgumentType.word())
									.executes(context -> convert(context.getSource(), radius(context), null, token(context)))))
							.then(Commands.argument("center", BlockPosArgument.blockPos())
								.executes(context -> preview(context.getSource(), radius(context), BlockPosArgument.getBlockPos(context, "center")))
								.then(Commands.literal("confirm")
									.then(Commands.argument("token", StringArgumentType.word())
										.executes(context -> convert(context.getSource(), radius(context), BlockPosArgument.getBlockPos(context, "center"),
											token(context))))))))
					.then(Commands.literal("ship")
						.then(Commands.argument("ship", UuidArgument.uuid())
							.executes(context -> previewShip(context.getSource(), UuidArgument.getUuid(context, "ship")))
							.then(Commands.literal("confirm")
								.then(Commands.argument("token", StringArgumentType.word())
									.executes(context -> convertShip(context.getSource(), UuidArgument.getUuid(context, "ship"), token(context))))))))));
	}

	private static int radius(CommandContext<CommandSourceStack> context) {
		return IntegerArgumentType.getInteger(context, "radius");
	}

	private static String token(CommandContext<CommandSourceStack> context) {
		return StringArgumentType.getString(context, "token");
	}

	/** Clé de la source : entité, sinon nom (console, bloc de commande). */
	private static String sourceKey(CommandSourceStack source) {
		return source.getEntity() != null ? source.getEntity().getUUID().toString() : "source:" + source.getTextName();
	}

	/** Centre : explicite, sinon la position de l'entité source ; null (refus) depuis la console sans coordonnées. */
	private static @Nullable BlockPos center(CommandSourceStack source, @Nullable BlockPos explicit) {
		if (explicit != null) {
			return explicit;
		}
		if (source.getEntity() == null) {
			source.sendFailure(Component.translatable("command.spacecraft.armor.legacy.needs_center"));
			return null;
		}
		return BlockPos.containing(source.getPosition());
	}

	/** Bilan du monde (et des vaisseaux chargés) autour du centre, jeton de confirmation ; renvoie le total des anciennes pentes. */
	private static int preview(CommandSourceStack source, int radius, @Nullable BlockPos explicit) {
		BlockPos center = center(source, explicit);
		if (center == null) {
			return 0;
		}
		ServerLevel level = source.getLevel();
		LegacySlopeConversion.Report world = LegacySlopeConversion.world(level, center, radius, false);
		source.sendSuccess(() -> Component.translatable("command.spacecraft.armor.legacy.count", radius, center.toShortString(), describe(world)), false);
		int total = world.total();
		for (ShipEntity ship : ShipManager.get(level).ships()) {
			LegacySlopeConversion.Report report = LegacySlopeConversion.ship(ship, false);
			if (report.skippedShips() > 0) {
				source.sendSuccess(() -> Component.translatable("command.spacecraft.armor.legacy.ship_skipped", ship.getUUID().toString()), false);
			} else if (report.total() > 0) {
				total += report.total();
				source.sendSuccess(() -> Component.translatable("command.spacecraft.armor.legacy.ship_count", ship.getUUID().toString(), describe(report)),
					false);
			}
		}
		if (world.total() > 0) {
			String token = issue(source, new Pending(newToken(), level.dimension(), center, radius, null, 0));
			String command = String.format(Locale.ROOT, "/spacecraft armor legacy convert %d %d %d %d confirm %s", radius, center.getX(), center.getY(),
				center.getZ(), token);
			offer(source, command);
		}
		return total;
	}

	private static int convert(CommandSourceStack source, int radius, @Nullable BlockPos explicit, String token) {
		BlockPos center = center(source, explicit);
		if (center == null) {
			return 0;
		}
		ServerLevel level = source.getLevel();
		if (!consume(source, token, level, center, radius, null)) {
			return 0;
		}
		LegacySlopeConversion.Report report = LegacySlopeConversion.world(level, center, radius, true);
		SpaceCraft.LOGGER.info("Anciennes pentes converties dans le monde ({} autour de {}, rayon {}) par {} : {}", level.dimension().identifier(),
			center.toShortString(), radius, source.getTextName(), report);
		source.sendSuccess(() -> Component.translatable("command.spacecraft.armor.legacy.converted", describe(report)), true);
		return report.total();
	}

	private static @Nullable ShipEntity ship(ServerLevel level, UUID id) {
		for (ShipEntity ship : ShipManager.get(level).ships()) {
			if (ship.getUUID().equals(id)) {
				return ship;
			}
		}
		return null;
	}

	private static int previewShip(CommandSourceStack source, UUID id) {
		ServerLevel level = source.getLevel();
		ShipEntity ship = ship(level, id);
		if (ship == null) {
			source.sendFailure(Component.translatable("command.spacecraft.armor.legacy.no_ship", id.toString()));
			return 0;
		}
		LegacySlopeConversion.Report report = LegacySlopeConversion.ship(ship, false);
		if (report.skippedShips() > 0) {
			source.sendFailure(Component.translatable("command.spacecraft.armor.legacy.ship_skipped", id.toString()));
			return 0;
		}
		source.sendSuccess(() -> Component.translatable("command.spacecraft.armor.legacy.ship_count", id.toString(), describe(report)), false);
		if (report.total() > 0) {
			String token = issue(source, new Pending(newToken(), level.dimension(), null, 0, id, 0));
			offer(source, String.format(Locale.ROOT, "/spacecraft armor legacy ship %s confirm %s", id, token));
		}
		return report.total();
	}

	private static int convertShip(CommandSourceStack source, UUID id, String token) {
		ServerLevel level = source.getLevel();
		if (!consume(source, token, level, null, 0, id)) {
			return 0;
		}
		ShipEntity ship = ship(level, id);
		if (ship == null) {
			source.sendFailure(Component.translatable("command.spacecraft.armor.legacy.no_ship", id.toString()));
			return 0;
		}
		LegacySlopeConversion.Report report = LegacySlopeConversion.ship(ship, true);
		if (report.skippedShips() > 0) {
			source.sendFailure(Component.translatable("command.spacecraft.armor.legacy.ship_skipped", id.toString()));
			return 0;
		}
		SpaceCraft.LOGGER.info("Anciennes pentes converties sur le vaisseau {} par {} : {}", id, source.getTextName(), report);
		source.sendSuccess(() -> Component.translatable("command.spacecraft.armor.legacy.converted", describe(report)), true);
		return report.total();
	}

	/** Enregistre la conversion en attente de cette source (remplace la précédente), échéance dans 60 s ; renvoie le jeton. */
	private static String issue(CommandSourceStack source, Pending pending) {
		long expiresAt = source.getLevel().getGameTime() + TOKEN_TICKS;
		PENDING.put(sourceKey(source), new Pending(pending.token(), pending.dimension(), pending.center(), pending.radius(), pending.ship(), expiresAt));
		return pending.token();
	}

	/**
	 * Le jeton correspond-il à la conversion en attente de cette source (même dimension, même centre et même rayon, ou même
	 * vaisseau), dans les 60 s ? Usage unique ; message d'échec sinon.
	 */
	private static boolean consume(CommandSourceStack source, String token, ServerLevel level, @Nullable BlockPos center, int radius,
		@Nullable UUID ship) {
		String key = sourceKey(source);
		Pending pending = PENDING.get(key);
		boolean valid = pending != null && pending.token().equals(token) && pending.dimension().equals(level.dimension())
			&& level.getGameTime() <= pending.expiresAt() && java.util.Objects.equals(pending.center(), center) && pending.radius() == radius
			&& java.util.Objects.equals(pending.ship(), ship);
		if (!valid) {
			source.sendFailure(Component.translatable("command.spacecraft.armor.legacy.bad_token"));
			return false;
		}
		PENDING.remove(key, pending);
		return true;
	}

	private static String newToken() {
		return String.format(Locale.ROOT, "%06x", ThreadLocalRandom.current().nextInt(1 << 24));
	}

	/** Propose la commande de confirmation (clic : la place dans le chat). */
	private static void offer(CommandSourceStack source, String command) {
		source.sendSuccess(() -> Component.translatable("command.spacecraft.armor.legacy.confirm", (int) (TOKEN_TICKS / 20),
			Component.literal(command).withStyle(Style.EMPTY.withClickEvent(new ClickEvent.SuggestCommand(command)).withUnderlined(true))), false);
	}

	/** « N (droites, angles extérieurs, intérieurs ; immergées ; entrées ; étanchéité changée) ». */
	private static Component describe(LegacySlopeConversion.Report report) {
		return Component.translatable("command.spacecraft.armor.legacy.report", report.total(), report.straight(), report.outer(), report.inner(),
			report.waterlogged(), report.entries(), report.airtightChanged());
	}

	/** Jeton de la conversion en attente de cette source, ou null (tests : le jeton est sinon donné dans le chat). */
	public static @Nullable String pendingToken(CommandSourceStack source) {
		Pending pending = PENDING.get(sourceKey(source));
		return pending == null ? null : pending.token();
	}
}
