package com.spacecraft.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import com.spacecraft.gps.GpsEntry;
import com.spacecraft.gps.GpsNames;
import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.space.orbit.OrbitState;
import com.spacecraft.space.orbit.OrbitTransitions;
import com.spacecraft.space.transit.TransitPlan;
import java.util.Locale;
import java.util.Optional;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

/**
 * Commandes de P6b, réservées aux opérateurs (restriction sur chaque sous-nœud, voir {@link ShipCommands}) :
 * <ul>
 *   <li>{@code /spacecraft orbit status [id]} : état de transit d'un vaisseau (le plus proche par défaut), le passage qui le
 *       concerne (orbite ou tranche) et sa destination ;</li>
 *   <li>{@code /spacecraft orbit go [id]} : passage immédiat (mêmes contrôles qu'en vol, sans le seuil) : montée depuis
 *       l'Overworld, entrée dans la Terre au point de la face la plus proche depuis la tranche 0, tranche voisine
 *       ailleurs ;</li>
 *   <li>{@code /spacecraft gps list} : entrées du registre GPS ;</li>
 *   <li>{@code /spacecraft ship name <nom>} : renomme le vaisseau porteur ou visé (vide : nom retiré) ; ouverte à tous, mais
 *       seuls l'équipage du vaisseau (propriétaire et coéquipiers) et les opérateurs peuvent le renommer.</li>
 * </ul>
 */
public final class OrbitCommands {
	private static final SimpleCommandExceptionType NOT_FOUND =
		new SimpleCommandExceptionType(Component.translatable("message.spacecraft.ship.not_found"));
	/** Portée de visée d'un vaisseau pour {@code ship name} (blocs). */
	private static final double AIM_RANGE = 16.0;

	private OrbitCommands() {
	}

	public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("spacecraft")
			.then(Commands.literal("orbit")
				.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.then(Commands.literal("status")
					.executes(c -> status(c.getSource(), nearest(c.getSource())))
					.then(Commands.argument("id", IntegerArgumentType.integer(0))
						.executes(c -> status(c.getSource(), byId(c.getSource(), IntegerArgumentType.getInteger(c, "id"))))))
				.then(Commands.literal("go")
					.executes(c -> go(c.getSource(), nearest(c.getSource())))
					.then(Commands.argument("id", IntegerArgumentType.integer(0))
						.executes(c -> go(c.getSource(), byId(c.getSource(), IntegerArgumentType.getInteger(c, "id")))))))
			// Exigence sur « list » et non sur « gps » : Brigadier fusionne les nœuds de même nom en gardant l'exigence du premier
			// inscrit, et « /spacecraft gps accept|decline » (points GPS partagés, GroupCommands) est ouvert à tous.
			.then(Commands.literal("gps")
				.then(Commands.literal("list").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS)).executes(c -> gpsList(c.getSource())))));
		dispatcher.register(Commands.literal("spacecraft")
			.then(Commands.literal("ship")
				.then(Commands.literal("name")
					.executes(c -> name(c.getSource(), ""))
					.then(Commands.argument("name", StringArgumentType.greedyString())
						.executes(c -> name(c.getSource(), StringArgumentType.getString(c, "name")))))));
	}

	private static int status(CommandSourceStack source, ShipEntity ship) {
		OrbitState state = OrbitTransitions.state(ship);
		TransitPlan plan = OrbitTransitions.currentPlan(ship);
		Component message;
		if (plan == null) {
			message = Component.translatable("message.spacecraft.orbit.status_none", ship.getId(), ship.level().dimension().identifier().toString());
		} else {
			Vec3 destination = plan.map(OrbitTransitions.transitPosition(ship), ship.position());
			message = Component.translatable("message.spacecraft.orbit.status", ship.getId(),
				Component.translatable("message.spacecraft.orbit.kind." + plan.kind().name().toLowerCase(Locale.ROOT)),
				Component.translatable("hud.spacecraft.ship.orbit." + state.name().toLowerCase(Locale.ROOT)),
				String.format(Locale.ROOT, "%.0f", OrbitTransitions.distanceToTransit(ship)),
				plan.destination().identifier().toString(), String.format(Locale.ROOT, "(%.1f, %.1f, %.1f)", destination.x, destination.y, destination.z),
				ship.transitEpoch());
		}
		source.sendSuccess(() -> message, false);
		return state.ordinal();
	}

	private static int go(CommandSourceStack source, ShipEntity ship) {
		OrbitState result = OrbitTransitions.forceTransit(ship);
		if (result == null) {
			source.sendSuccess(() -> Component.translatable("message.spacecraft.orbit.forced", ship.getUUID().toString()), true);
			return 1;
		}
		source.sendFailure(Component.translatable("message.spacecraft.orbit.refused",
			Component.translatable("hud.spacecraft.ship.orbit." + result.name().toLowerCase(Locale.ROOT))));
		return 0;
	}

	private static int gpsList(CommandSourceStack source) {
		GpsRegistry registry = GpsRegistry.get(source.getServer());
		for (GpsEntry entry : registry.entries()) {
			Component label = entry.label().isEmpty() ? defaultLabel(entry) : Component.literal(entry.label());
			Component line = Component.translatable("message.spacecraft.gps.entry", label,
				Component.translatable("block.spacecraft." + entry.kind().id()), entry.dimension().identifier().toString(),
				String.format(Locale.ROOT, "(%.0f, %.0f, %.0f)", entry.position().x, entry.position().y, entry.position().z), entry.range(),
				Component.translatable(entry.active() ? "message.spacecraft.gps.active" : "message.spacecraft.gps.inactive"));
			source.sendSuccess(() -> line, false);
		}
		int total = registry.size();
		source.sendSuccess(() -> Component.translatable("message.spacecraft.gps.total", total), false);
		return total;
	}

	/** Libellé par défaut d'un émetteur sans nom : « Vaisseau abcd » à bord, « Station » dans le monde. */
	public static Component defaultLabel(GpsEntry entry) {
		return entry.ship().map(uuid -> (Component) Component.translatable("gps.spacecraft.default_ship", uuid.toString().substring(0, 4)))
			.orElse(Component.translatable("gps.spacecraft.default_station"));
	}

	private static int name(CommandSourceStack source, String raw) throws CommandSyntaxException {
		ServerPlayer player = source.getPlayerOrException();
		ShipEntity ship = carrierOrAimed(player);
		if (ship == null) {
			throw NOT_FOUND.create();
		}
		if (!ShipOwnership.mayRename(player, ship)) {
			source.sendFailure(ShipOwnership.deniedMessage(ship));
			return 0;
		}
		String clean = GpsNames.sanitize(raw);
		ship.setCustomName(clean.isEmpty() ? null : Component.literal(clean));
		ShipRegistry.get(source.getServer()).update(ship);
		source.sendSuccess(() -> clean.isEmpty() ? Component.translatable("message.spacecraft.ship.name_cleared", ship.getId())
			: Component.translatable("message.spacecraft.ship.named", ship.getId(), clean), true);
		return 1;
	}

	/** Vaisseau porteur (assis ou attaché), sinon vaisseau visé à moins de {@value #AIM_RANGE} blocs. */
	private static ShipEntity carrierOrAimed(ServerPlayer player) {
		if (player.getVehicle() instanceof ShipEntity ship) {
			return ship;
		}
		ShipEntity attached = ServerShipAttachments.shipOf(player);
		if (attached != null) {
			return attached;
		}
		Vec3 eye = player.getEyePosition();
		Optional<ShipRaycast.Hit> hit = ShipManager.get(player.level()).raycast(eye, eye.add(player.getLookAngle().scale(AIM_RANGE)));
		return hit.map(ShipRaycast.Hit::ship).orElse(null);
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
}
