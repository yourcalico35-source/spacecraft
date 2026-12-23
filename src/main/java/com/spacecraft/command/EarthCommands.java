package com.spacecraft.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.spacecraft.SpaceCraft;
import com.spacecraft.space.earth.EarthClearance;
import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.earth.EarthLayouts;
import com.spacecraft.space.earth.EarthMapService;
import com.spacecraft.space.earth.EarthMapping;
import com.spacecraft.space.earth.SpaceLayoutData;
import com.spacecraft.space.slice.SpaceSliceLevels;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;

/**
 * Commandes de la Terre (P6C_DESIGN §I), réservées aux opérateurs (restriction sur le nœud {@code earth}) :
 * <ul>
 *   <li>{@code /spacecraft earth info} : disposition (centre, demi-arête, échelle, ancre) et état de la carte ;</li>
 *   <li>{@code /spacecraft earth regenerate [recenter]} : recalcul de la carte sans le cache ; {@code recenter} ramène d'abord
 *       l'ancre au point d'apparition actuel du monde ;</li>
 *   <li>{@code /spacecraft earth goto <x> <z>} : place l'exécutant dans la tranche 0, à {@link EarthLayout#spaceArrivalGap}
 *       blocs au-dessus du point de la face qui montre le point (x, z) de l'Overworld (borné à la carte), regard vers la
 *       face ;</li>
 *   <li>{@code /spacecraft earth audit} (P6c, étape 11) : vaisseaux de toutes les tranches d'après le registre des vaisseaux
 *       (chargés ou non) : tranche, position, Y global, distance à la Terre (dedans, dans la marge de
 *       {@link EarthLayout#CLEARANCE_MARGIN} blocs) et au départ ; ceux de la Terre d'abord, au plus {@value #AUDIT_LINES}
 *       lignes dans le chat, la liste complète dans le journal du serveur ; puis la version de la disposition et les dernières
 *       sorties de la Terre ({@link EarthClearance}). Renvoie le nombre de vaisseaux dans la Terre ou sa marge.</li>
 * </ul>
 */
public final class EarthCommands {
	/** Lignes de vaisseaux de l'audit dans le chat (la liste complète va au journal du serveur). */
	static final int AUDIT_LINES = 20;
	/** Dernières sorties de la Terre montrées par l'audit. */
	static final int AUDIT_RELOCATIONS = 10;

	private EarthCommands() {
	}

	public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("spacecraft")
			.then(Commands.literal("earth")
				.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.then(Commands.literal("info").executes(c -> info(c.getSource())))
				.then(Commands.literal("audit").executes(c -> audit(c.getSource())))
				.then(Commands.literal("regenerate")
					.executes(c -> regenerate(c.getSource(), false))
					.then(Commands.literal("recenter").executes(c -> regenerate(c.getSource(), true))))
				.then(Commands.literal("goto")
					.then(Commands.argument("x", DoubleArgumentType.doubleArg())
						.then(Commands.argument("z", DoubleArgumentType.doubleArg())
							.executes(c -> go(c.getSource(), DoubleArgumentType.getDouble(c, "x"), DoubleArgumentType.getDouble(c, "z"))))))));
	}

	private static int info(CommandSourceStack source) {
		EarthMapService.Status status = EarthMapService.status();
		EarthLayout layout = status.layout();
		source.sendSuccess(() -> Component.translatable("message.spacecraft.earth.info", number(layout.centerX()), number(layout.centerY()),
			number(layout.centerZ()), number(layout.halfSize()), number(layout.scale()), number(layout.anchorX()), number(layout.anchorZ())), false);
		Component map;
		if (status.ready()) {
			Component origin = status.fromCache() ? Component.translatable("message.spacecraft.earth.map_cached")
				: Component.translatable("message.spacecraft.earth.map_computed", String.format(Locale.ROOT, "%.0f", status.totalNanos() / 1.0e6));
			map = Component.translatable("message.spacecraft.earth.map_ready", status.compressedSize(), status.paletteSize(), origin);
		} else {
			map = Component.translatable(status.computing() ? "message.spacecraft.earth.map_computing" : "message.spacecraft.earth.map_missing");
		}
		source.sendSuccess(() -> map, false);
		return status.ready() ? 1 : 0;
	}

	private static int regenerate(CommandSourceStack source, boolean recenter) {
		EarthMapService.regenerate(source.getServer(), recenter);
		EarthLayout layout = EarthMapService.layout();
		source.sendSuccess(() -> Component.translatable("message.spacecraft.earth.regenerating", number(layout.anchorX()), number(layout.anchorZ())),
			true);
		return 1;
	}

	private static int go(CommandSourceStack source, double x, double z) throws CommandSyntaxException {
		ServerPlayer player = source.getPlayerOrException();
		// Hôte de la Terre (tranche 0, ou ce qui la joue en test) et disposition du jeu : les mêmes que les transitions.
		ServerLevel space = SpaceSliceLevels.level(source.getServer(), 0);
		if (space == null) {
			source.sendFailure(Component.translatable("command.spacecraft.space.unavailable"));
			return 0;
		}
		EarthLayout layout = EarthLayouts.current(source.getServer());
		EarthMapping.SurfacePoint point = EarthMapping.toEarth(layout, x, z);
		Vec3 target = point.above(EarthLayout.spaceArrivalGap);
		Vec3 look = point.face().normal().reverse();
		float yaw = (float) (Mth.atan2(-look.x, look.z) * Mth.RAD_TO_DEG);
		float pitch = (float) (-Math.asin(Math.clamp(look.y, -1.0, 1.0)) * Mth.RAD_TO_DEG);
		player.teleport(new TeleportTransition(space, target, Vec3.ZERO, yaw, pitch, TeleportTransition.DO_NOTHING));
		Component face = Component.translatable("earth.spacecraft.face." + point.face().name().toLowerCase(Locale.ROOT));
		source.sendSuccess(() -> Component.translatable("message.spacecraft.earth.goto", number(x), number(z), face,
			String.format(Locale.ROOT, "(%.0f, %.0f, %.0f)", target.x, target.y, target.z)), true);
		if (point.outsideMap()) {
			source.sendSuccess(() -> Component.translatable("message.spacecraft.earth.outside_map"), false);
		}
		return 1;
	}

	private static int audit(CommandSourceStack source) {
		EarthClearance.Audit audit = EarthClearance.audit(source.getServer());
		SpaceLayoutData data = SpaceLayoutData.get(source.getServer());
		List<EarthClearance.AuditRow> rows = audit.rows();
		int near = audit.nearEarth();
		source.sendSuccess(() -> Component.translatable("message.spacecraft.earth.audit.header", rows.size(), audit.registered(), near,
			number(EarthLayout.CLEARANCE_MARGIN)), false);
		source.sendSuccess(() -> Component.translatable("message.spacecraft.earth.audit.layout", data.version(), data.purgedGpsEntries(),
			data.pendingShifts().size()), false);
		SpaceCraft.LOGGER.info("Audit de l'espace : {} vaisseaux dans les tranches ({} au registre, {} hors de l'espace), {} dans la Terre ou à moins "
			+ "de {} blocs", rows.size(), audit.registered(), audit.outsideSpace(), near, number(EarthLayout.CLEARANCE_MARGIN));
		for (int i = 0; i < rows.size(); i++) {
			EarthClearance.AuditRow row = rows.get(i);
			SpaceCraft.LOGGER.info("  {}", auditText(row));
			if (i < AUDIT_LINES) {
				source.sendSuccess(() -> auditLine(row), false);
			}
		}
		if (rows.size() > AUDIT_LINES) {
			source.sendSuccess(() -> Component.translatable("message.spacecraft.earth.audit.more", rows.size() - AUDIT_LINES), false);
		}
		List<SpaceLayoutData.Relocation> relocations = data.relocations();
		if (!relocations.isEmpty()) {
			source.sendSuccess(() -> Component.translatable("message.spacecraft.earth.audit.relocations", relocations.size()), false);
			for (SpaceLayoutData.Relocation relocation : relocations.subList(Math.max(0, relocations.size() - AUDIT_RELOCATIONS), relocations.size())) {
				source.sendSuccess(() -> relocationLine(relocation), false);
			}
		}
		return near;
	}

	private static Component auditLine(EarthClearance.AuditRow row) {
		Component earth = row.inside() ? Component.translatable("message.spacecraft.earth.audit.inside")
			: Component.translatable(row.inMargin() ? "message.spacecraft.earth.audit.margin" : "message.spacecraft.earth.audit.distance",
				number(Math.rint(row.earthDistance())));
		Component state = Component.translatable(row.loaded() ? "message.spacecraft.earth.audit.loaded" : "message.spacecraft.earth.audit.unloaded");
		Component speed = row.velocity() == null ? Component.translatable("message.spacecraft.earth.audit.speed_unknown")
			: Component.translatable("message.spacecraft.earth.audit.speed", speed(row.velocity().length()), speed(row.towardEarth()));
		return Component.translatable("message.spacecraft.earth.audit.ship", label(row.name(), row.ship()), signed(row.slice()),
			number(Math.floor(row.position().x)), number(Math.floor(row.position().y)), number(Math.floor(row.position().z)),
			number(Math.floor(row.globalY())), earth, number(Math.rint(row.startDistance())), state, speed);
	}

	/** Vitesse (m/s) au dixième. */
	private static String speed(double value) {
		return String.format(Locale.ROOT, "%.1f", value);
	}

	/** Ligne du journal (sans traduction : le serveur dédié n'a pas les langues du client). */
	private static String auditText(EarthClearance.AuditRow row) {
		String earth = row.inside() ? "dans la Terre" : String.format(Locale.ROOT, "%.0f m de la Terre%s", row.earthDistance(),
			row.inMargin() ? " (marge)" : "");
		String speed = row.velocity() == null ? "vitesse inconnue (registre d'avant)"
			: String.format(Locale.ROOT, "%.1f m/s (%.1f m/s vers la Terre)", row.velocity().length(), row.towardEarth());
		return String.format(Locale.ROOT, "%s [%s] tranche %s, (%.1f, %.1f, %.1f), Y global %.1f ; %s ; %.0f m du départ ; %s ; %s", row.ship(),
			row.name(), signed(row.slice()), row.position().x, row.position().y, row.position().z, row.globalY(), earth, row.startDistance(),
			row.loaded() ? "chargé" : "déchargé", speed);
	}

	private static Component relocationLine(SpaceLayoutData.Relocation relocation) {
		String kind = relocation.player() ? "player" : relocation.group() ? "group" : "ship";
		Component face = Component.translatable("earth.spacecraft.face." + relocation.face().name().toLowerCase(Locale.ROOT));
		return Component.translatable("message.spacecraft.earth.audit.relocation", Component.translatable("message.spacecraft.earth.audit.kind." + kind),
			label(relocation.name(), relocation.entity()), face, point(relocation.from()), point(relocation.to()), relocation.gameTime());
	}

	/** Nom donné, sinon les 8 premiers caractères de l'UUID. */
	private static String label(String name, UUID uuid) {
		return name.isEmpty() ? uuid.toString().substring(0, 8) : name;
	}

	private static String signed(int slice) {
		return slice > 0 ? "+" + slice : Integer.toString(slice);
	}

	private static String point(Vec3 point) {
		return String.format(Locale.ROOT, "%.0f, %.0f, %.0f", point.x, point.y, point.z);
	}

	private static String number(double value) {
		return value == Math.rint(value) && Math.abs(value) < 1.0e15 ? String.format(Locale.ROOT, "%.0f", value)
			: String.format(Locale.ROOT, "%.2f", value);
	}
}
