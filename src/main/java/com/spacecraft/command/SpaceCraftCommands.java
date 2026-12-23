package com.spacecraft.command;

import com.mojang.brigadier.CommandDispatcher;
import com.spacecraft.core.PowerFormat;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.PowerReport;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.GridRights;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.grid.ShipGrid;
import java.util.Optional;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Commandes {@code /spacecraft}. {@code grid info} (ouverte à tous) : bilan de la grille du bloc visé, qu'il soit dans
 * le monde ou sur un vaisseau, sinon de la grille sous les pieds, sinon du vaisseau qui porte l'exécutant ;
 * {@code grid info <pos>} (opérateurs) : grille statique ou vaisseau à cette position. Lecture seule.
 *
 * <p>Sans position, seules les grilles sur lesquelles l'exécutant a un droit sont lues (opérateur ; équipage du vaisseau ;
 * dans le monde, allié au poseur d'au moins un bloc de la grille : {@link GridRights}, audit du 2026-12-05, 6.B3) : une grille
 * refusée est passée comme si elle n'existait pas, jusqu'au même « aucune grille » qu'en l'absence de grille.
 */
public final class SpaceCraftCommands {
	private static final double TARGET_RANGE = 8.0;
	/** Profondeur sous les pieds où chercher un bloc de vaisseau (le joueur peut être légèrement au-dessus du pont). */
	private static final double SHIP_BELOW_DEPTH = 1.5;

	private SpaceCraftCommands() {
	}

	public static void initialize() {
		CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) -> register(dispatcher));
	}

	private static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("spacecraft")
			.then(Commands.literal("grid")
				.then(Commands.literal("info")
					.executes(context -> gridInfo(context.getSource(), null))
					// Interroger une position quelconque révélerait les bases des autres joueurs : réservé aux opérateurs.
					.then(Commands.argument("pos", BlockPosArgument.blockPos())
						.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
						.executes(context -> gridInfo(context.getSource(), BlockPosArgument.getLoadedBlockPos(context, "pos")))))));
	}

	/**
	 * Bilan de la grille à la position donnée (grille statique, sinon bloc de vaisseau qui l'occupe) ; sans position, au
	 * bloc visé (le plus proche entre le monde et les vaisseaux), sinon sous les pieds, sinon au vaisseau porteur.
	 */
	private static int gridInfo(CommandSourceStack source, @Nullable BlockPos explicitPos) {
		ServerLevel level = source.getLevel();
		StaticGridManager manager = StaticGridManager.get(level);
		if (explicitPos != null) {
			StaticGrid grid = manager.gridAt(explicitPos);
			if (grid != null) {
				return staticGridInfo(source, grid);
			}
			ShipEntity ship = shipBlockAt(level, Vec3.atCenterOf(explicitPos));
			return ship != null ? shipGridInfo(source, ship) : noGrid(source, explicitPos);
		}

		Target target = target(source, level);
		if (target.ship() != null && mayRead(source, target.ship())) {
			return shipGridInfo(source, target.ship());
		}
		BlockPos pos = target.pos();
		StaticGrid grid = manager.gridAt(pos);
		if (grid != null && mayRead(source, grid)) {
			return staticGridInfo(source, grid);
		}
		BlockPos feet = BlockPos.containing(source.getPosition());
		grid = manager.gridAt(feet);
		if (grid == null) {
			grid = manager.gridAt(feet.below());
		}
		if (grid != null && mayRead(source, grid)) {
			return staticGridInfo(source, grid);
		}
		ShipEntity carrier = carrierShip(source, level);
		return carrier != null && mayRead(source, carrier) ? shipGridInfo(source, carrier) : noGrid(source, pos);
	}

	/**
	 * L'exécutant peut-il lire cette grille du monde (audit du 2026-12-05, 6.B3) ? Opérateur (pas un faux joueur), ou joueur qui a
	 * un droit sur elle ({@link GridRights}) ; toute autre source sans permission : non.
	 */
	private static boolean mayRead(CommandSourceStack source, StaticGrid grid) {
		return operator(source) || source.getEntity() instanceof ServerPlayer player && GridRights.mayRead(player, null, grid);
	}

	/** {@link #mayRead(CommandSourceStack, StaticGrid)} pour un vaisseau (son propriétaire et ses alliés ; grille non chargée : oui). */
	private static boolean mayRead(CommandSourceStack source, ShipEntity ship) {
		if (operator(source)) {
			return true;
		}
		ShipBlockEntityHost host = ship.blockEntityHost();
		return source.getEntity() instanceof ServerPlayer player && (host == null || GridRights.mayRead(player, ship, host.grid()));
	}

	private static boolean operator(CommandSourceStack source) {
		return !(source.getEntity() instanceof FakePlayer) && source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
	}

	/** Bloc visé : bloc du monde ({@code ship} nul), ou vaisseau si l'un de ses blocs est touché avant le monde. */
	private record Target(BlockPos pos, @Nullable ShipEntity ship) {
	}

	private static Target target(CommandSourceStack source, ServerLevel level) {
		BlockPos feet = BlockPos.containing(source.getPosition());
		Entity entity = source.getEntity();
		if (entity == null) {
			return new Target(feet, null);
		}
		double range = entity instanceof Player player ? player.blockInteractionRange() : TARGET_RANGE;
		Vec3 eye = entity.getEyePosition();
		Vec3 end = eye.add(entity.getViewVector(1.0F).scale(range));
		HitResult hit = entity.pick(range, 1.0F, false);
		boolean worldHit = hit instanceof BlockHitResult && hit.getType() == HitResult.Type.BLOCK;
		double worldDistance = worldHit ? hit.getLocation().distanceTo(eye) : Double.POSITIVE_INFINITY;
		Optional<ShipRaycast.Hit> shipHit = ShipManager.get(level).raycast(eye, end);
		if (shipHit.isPresent() && shipHit.get().distance() < worldDistance) {
			return new Target(feet, shipHit.get().ship());
		}
		return new Target(worldHit ? ((BlockHitResult) hit).getBlockPos() : feet, null);
	}

	/** Vaisseau qui porte l'exécutant : celui où il est assis, celui auquel il est attaché, sinon un bloc de vaisseau sous ses pieds. */
	private static @Nullable ShipEntity carrierShip(CommandSourceStack source, ServerLevel level) {
		Entity entity = source.getEntity();
		if (entity != null && entity.getVehicle() instanceof ShipEntity ship && !ship.isRemoved()) {
			return ship;
		}
		if (entity instanceof ServerPlayer player) {
			ShipEntity ship = ServerShipAttachments.shipOf(player);
			if (ship != null) {
				return ship;
			}
		}
		Vec3 feet = source.getPosition();
		return ShipManager.get(level).raycast(feet.add(0, 0.25, 0), feet.subtract(0, SHIP_BELOW_DEPTH, 0)).map(ShipRaycast.Hit::ship).orElse(null);
	}

	/** Vaisseau dont un bloc occupe ce point du monde, ou null. */
	private static @Nullable ShipEntity shipBlockAt(ServerLevel level, Vec3 point) {
		for (ShipEntity ship : ShipManager.get(level).ships()) {
			if (!ship.isRemoved() && ship.getWorldBounds().contains(point)
				&& !ship.getStorage().getBlockState(BlockPos.containing(ship.getTransform().toLocal(point))).isAir()) {
				return ship;
			}
		}
		return null;
	}

	private static int staticGridInfo(CommandSourceStack source, StaticGrid grid) {
		send(source, Component.translatable("command.spacecraft.grid.header", grid.id(), grid.size(), grid.blockEntities().size(),
			grid.conveyorNetworkCount()).withStyle(ChatFormatting.GOLD));
		sendPower(source, grid.power().lastReport());
		if (grid.truncated()) {
			send(source, Component.translatable("command.spacecraft.grid.truncated").withStyle(ChatFormatting.RED));
		}
		return grid.size();
	}

	/** Grille d'un vaisseau : un seul réseau électrique pour tout le vaisseau, comme dans Space Engineers. */
	private static int shipGridInfo(CommandSourceStack source, ShipEntity ship) {
		ShipBlockEntityHost host = ship.blockEntityHost();
		if (host == null) {
			return noGrid(source, ship.blockPosition());
		}
		ShipGrid grid = host.grid();
		send(source, Component.translatable("command.spacecraft.grid.ship_header", ship.getId(), grid.id(), grid.size(),
			grid.blockEntities().size(), grid.conveyorNetworkCount()).withStyle(ChatFormatting.GOLD));
		sendPower(source, grid.power().lastReport());
		return grid.size();
	}

	private static void sendPower(CommandSourceStack source, PowerReport report) {
		send(source, Component.translatable("command.spacecraft.grid.production",
			PowerFormat.megawatts(report.generation()), PowerFormat.megawatts(report.generationAvailable())));
		send(source, Component.translatable("command.spacecraft.grid.consumption",
			PowerFormat.megawatts(report.totalSupplied()), PowerFormat.megawatts(report.totalDemand())));
		send(source, Component.translatable("command.spacecraft.grid.storage",
			PowerFormat.megawattHoursOf(report.storedMWh(), report.capacityMWh()),
			PowerFormat.percent(report.chargeRatio()), signed(report.batteryFlow()), report.storages()));
		send(source, Component.translatable("command.spacecraft.grid.satisfaction", satisfactionLine(report)));
	}

	private static int noGrid(CommandSourceStack source, BlockPos pos) {
		source.sendFailure(Component.translatable("command.spacecraft.grid.none", pos.getX(), pos.getY(), pos.getZ()));
		return 0;
	}

	/** « Survie 100% · Usines 50% » pour les classes qui demandent de l'énergie. */
	private static Component satisfactionLine(PowerReport report) {
		MutableComponent line = Component.empty();
		boolean any = false;
		for (PowerPriority priority : PowerPriority.values()) {
			if (report.demand(priority) <= 0) {
				continue;
			}
			if (any) {
				line.append(" · ");
			}
			double satisfaction = report.satisfaction(priority);
			ChatFormatting color = satisfaction >= 0.999 ? ChatFormatting.GREEN : satisfaction > 0 ? ChatFormatting.YELLOW : ChatFormatting.RED;
			line.append(Component.translatable("priority.spacecraft." + priority.id()))
				.append(" ")
				.append(Component.literal(PowerFormat.percent(satisfaction)).withStyle(color));
			any = true;
		}
		return any ? line : Component.translatable("command.spacecraft.grid.no_demand");
	}

	private static String signed(double megawatts) {
		return (megawatts > 0 ? "+" : "") + PowerFormat.megawatts(megawatts);
	}

	private static void send(CommandSourceStack source, Component message) {
		source.sendSuccess(() -> message, false);
	}
}
