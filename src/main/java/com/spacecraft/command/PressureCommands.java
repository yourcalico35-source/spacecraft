package com.spacecraft.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.spacecraft.core.PowerFormat;
import com.spacecraft.pressure.PressureDebug;
import com.spacecraft.pressure.PressureService;
import com.spacecraft.pressure.PressureSettings;
import com.spacecraft.pressure.PressureStats;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomManager;
import com.spacecraft.pressure.ship.ShipRoomManager;
import com.spacecraft.pressure.world.WorldRoomManager;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import java.util.Locale;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * {@code /spacecraft pressure …} (opérateurs, niveau 2, P7_DESIGN §11.3) :
 * <ul>
 *   <li>{@code info [<pos>]} : pièce à cette position (bloc de vaisseau compris), calculée tout de suite si besoin ; sans
 *       position, la pièce où respire l'exécutant ; une pièce qui fuit donne sa brèche (les deux cases et leur bloc) ;</li>
 *   <li>{@code set <pourcent> [<pos>]} : fixe l'O2 d'une pièce étanche (aussi {@code /spacecraft room fill <pourcent>
 *       [<pos>]}, pour tester la respiration et la superposition avant la fusion des gaz de P5) ;</li>
 *   <li>{@code debug on|off} : abonnement à la superposition de débogage ;</li>
 *   <li>{@code recompute} : toutes les pièces du niveau et des vaisseaux chargés sont refaites ;</li>
 *   <li>{@code stats} : compteurs des parcours.</li>
 * </ul>
 */
public final class PressureCommands {
	private PressureCommands() {
	}

	public static void initialize() {
		CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) -> register(dispatcher));
	}

	private static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("spacecraft")
			.then(Commands.literal("pressure")
				.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.then(Commands.literal("info")
					.executes(context -> info(context, null))
					.then(Commands.argument("pos", BlockPosArgument.blockPos())
						.executes(context -> info(context, BlockPosArgument.getLoadedBlockPos(context, "pos")))))
				.then(setNode("set"))
				.then(Commands.literal("debug")
					.then(Commands.literal("on").executes(context -> debug(context.getSource(), true)))
					.then(Commands.literal("off").executes(context -> debug(context.getSource(), false))))
				.then(Commands.literal("recompute").executes(context -> recompute(context.getSource())))
				.then(Commands.literal("stats").executes(context -> stats(context.getSource()))))
			.then(Commands.literal("room")
				.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.then(setNode("fill"))));
	}

	/** {@code <nom> <pourcent> [<pos>]} : fixe l'O2 d'une pièce étanche. */
	private static LiteralArgumentBuilder<CommandSourceStack> setNode(String name) {
		return Commands.literal(name)
			.then(Commands.argument("percent", DoubleArgumentType.doubleArg(0.0, 100.0))
				.executes(context -> set(context, null))
				.then(Commands.argument("pos", BlockPosArgument.blockPos())
					.executes(context -> set(context, BlockPosArgument.getLoadedBlockPos(context, "pos")))));
	}

	/** Pièce visée : gestionnaire, case de grille, et vaisseau éventuel. */
	private record Target(RoomManager manager, BlockPos cell, @Nullable ShipEntity ship) {
	}

	/**
	 * Pièce d'une position du monde (bloc d'un vaisseau qui occupe ce point, sinon monde), ou, sans position, celle où respire
	 * le joueur (à défaut, la case de son œil dans le monde).
	 */
	private static @Nullable Target target(CommandSourceStack source, @Nullable BlockPos pos) {
		ServerLevel level = source.getLevel();
		if (pos == null) {
			if (source.getEntity() instanceof ServerPlayer player) {
				PressureService.Located located = PressureService.locate(player);
				if (located != null) {
					return new Target(located.manager(), cellOf(located.room()), located.ship());
				}
				pos = BlockPos.containing(player.getEyePosition());
			} else {
				pos = BlockPos.containing(source.getPosition());
			}
		}
		Vec3 point = Vec3.atCenterOf(pos);
		for (ShipEntity ship : ShipManager.get(level).ships()) {
			BoundingBox bounds = ship.getStorage().bounds();
			if (ship.isRemoved() || ship.isUnreadable() || bounds == null || !ship.getWorldBounds().contains(point)) {
				continue;
			}
			BlockPos local = BlockPos.containing(ship.getTransform().toLocal(point));
			if (bounds.isInside(local)) {
				return new Target(ship.rooms(), local, ship);
			}
		}
		return new Target(PressureService.world(level), pos, null);
	}

	/** Une case quelconque de la pièce (sa graine). */
	private static BlockPos cellOf(Room room) {
		return BlockPos.of(room.seed());
	}

	/**
	 * Pièce de la cible, calculée tout de suite si besoin ; null sans pièce possible : case du monde hors de la hauteur de
	 * construction (l'œil d'un joueur dans le vide d'une tranche), ou case sans clé exacte ({@link RoomManager#isIndexable} :
	 * {@code asLong} la replierait sur une case 4 096 blocs plus loin, où le calcul semerait une pièce).
	 */
	private static @Nullable Room compute(CommandSourceStack source, Target target) {
		if (!RoomManager.isIndexable(target.cell()) || target.ship() == null && source.getLevel().isOutsideBuildHeight(target.cell())) {
			return null;
		}
		return target.manager().computeNow(target.cell().asLong(), source.getLevel().getGameTime());
	}

	private static int info(CommandContext<CommandSourceStack> context, @Nullable BlockPos pos) {
		CommandSourceStack source = context.getSource();
		Target target = target(source, pos);
		Room room = target == null ? null : compute(source, target);
		if (room == null) {
			BlockPos at = target == null ? BlockPos.containing(source.getPosition()) : target.cell();
			source.sendFailure(Component.translatable("command.spacecraft.pressure.none", at.getX(), at.getY(), at.getZ()));
			return 0;
		}
		send(source, describe(room, target.ship()));
		Component breach = describeBreach(source.getLevel(), room, target.ship());
		if (breach != null) {
			send(source, breach);
		}
		return room.volume();
	}

	/**
	 * Par où fuit une pièce : « Brèche : l'air sort de x y z (Demi-bloc d'armure légère) vers x y z (Air) », en coordonnées du
	 * monde même à bord (celles du F3 et de {@code info <pos>}). Pièce trop grande ou case à l'air libre : pas de brèche, le
	 * message le dit. Null si la pièce ne fuit pas.
	 */
	public static @Nullable Component describeBreach(ServerLevel level, Room room, @Nullable ShipEntity ship) {
		if (room.reason() == null) {
			return null;
		}
		MutableComponent message;
		if (room.breaches().size() >= 2) {
			BlockPos inside = BlockPos.of(room.breaches().getLong(0));
			BlockPos outside = BlockPos.of(room.breaches().getLong(1));
			message = Component.translatable("command.spacecraft.pressure.breach", place(level, inside, ship), place(level, outside, ship));
		} else if (room.reason().hasBreach()) {
			message = Component.translatable("command.spacecraft.pressure.breach_open");
		} else {
			message = Component.translatable("command.spacecraft.pressure.breach_too_large", PressureSettings.maxRoomCells);
		}
		return message.withStyle(ChatFormatting.GOLD);
	}

	/** « x y z (bloc) », ou la seule position si le chunk n'est pas chargé : une commande n'en charge aucun (R5). */
	private static Component place(ServerLevel level, BlockPos cell, @Nullable ShipEntity ship) {
		BlockPos pos = ship == null ? cell : BlockPos.containing(ship.getTransform().toWorld(Vec3.atCenterOf(cell)));
		MutableComponent place = Component.literal(pos.getX() + " " + pos.getY() + " " + pos.getZ());
		BlockState state;
		if (ship != null) {
			state = ship.getStorage().getBlockState(cell);
		} else {
			LevelChunk chunk = level.getChunkSource().getChunkNow(cell.getX() >> 4, cell.getZ() >> 4);
			state = chunk == null ? null : chunk.getBlockState(cell);
		}
		return state == null ? place : place.append(" (").append(state.getBlock().getName()).append(")");
	}

	/** « Pièce n°12 (vaisseau 5) : étanche, 75 m³, 6 525 / 7 500 L (87 %), graine x y z ». */
	public static Component describe(Room room, @Nullable ShipEntity ship) {
		Component status = Component.translatable("pressure.spacecraft.status." + room.status().name().toLowerCase(Locale.ROOT));
		if (room.reason() != null) {
			status = Component.translatable("command.spacecraft.pressure.status_reason", status,
				Component.translatable("pressure.spacecraft.reason." + room.reason().name().toLowerCase(Locale.ROOT)));
		}
		Component host = ship == null ? Component.translatable("command.spacecraft.pressure.world")
			: Component.translatable("command.spacecraft.pressure.ship", ship.getId());
		BlockPos seed = BlockPos.of(room.seed());
		return Component.translatable("command.spacecraft.pressure.info", room.id(), host, status, room.volume(),
			String.format(Locale.ROOT, "%.0f", room.oxygen()), String.format(Locale.ROOT, "%.0f", room.capacity()), PowerFormat.percent(room.level()),
			seed.getX() + " " + seed.getY() + " " + seed.getZ()).withStyle(room.isSealed() ? ChatFormatting.AQUA : ChatFormatting.RED);
	}

	private static int set(CommandContext<CommandSourceStack> context, @Nullable BlockPos pos) throws CommandSyntaxException {
		CommandSourceStack source = context.getSource();
		double percent = DoubleArgumentType.getDouble(context, "percent");
		Target target = target(source, pos);
		Room room = target == null ? null : compute(source, target);
		if (room == null) {
			BlockPos at = target == null ? BlockPos.containing(source.getPosition()) : target.cell();
			source.sendFailure(Component.translatable("command.spacecraft.pressure.none", at.getX(), at.getY(), at.getZ()));
			return 0;
		}
		if (!target.manager().setOxygen(room, room.capacity() * percent / 100.0)) {
			source.sendFailure(Component.translatable("command.spacecraft.pressure.not_sealed", room.id()));
			return 0;
		}
		send(source, describe(room, target.ship()));
		return (int) Math.round(percent);
	}

	private static int debug(CommandSourceStack source, boolean on) throws CommandSyntaxException {
		ServerPlayer player = source.getPlayerOrException();
		if (on) {
			PressureDebug.subscribe(player);
		} else {
			PressureDebug.unsubscribe(player);
		}
		send(source, Component.translatable(on ? "command.spacecraft.pressure.debug_on" : "command.spacecraft.pressure.debug_off"));
		return 1;
	}

	private static int recompute(CommandSourceStack source) {
		ServerLevel level = source.getLevel();
		long now = level.getGameTime();
		int count = 0;
		WorldRoomManager world = PressureService.existingWorld(level);
		if (world != null) {
			count += world.rooms().size();
			world.markAllDirty(now);
		}
		for (ShipEntity ship : ShipManager.get(level).ships()) {
			ShipRoomManager rooms = ship.existingRooms();
			if (rooms != null) {
				count += rooms.rooms().size();
				rooms.markAllDirty(now);
			}
		}
		int total = count;
		send(source, Component.translatable("command.spacecraft.pressure.recompute", total));
		return total;
	}

	private static int stats(CommandSourceStack source) {
		ServerLevel level = source.getLevel();
		PressureStats total = new PressureStats();
		int rooms = 0;
		int deposits = 0;
		WorldRoomManager world = PressureService.existingWorld(level);
		if (world != null) {
			total.add(world.stats());
			rooms += world.rooms().size();
			deposits += world.deposits().size();
		}
		int ships = 0;
		for (ShipEntity ship : ShipManager.get(level).ships()) {
			ShipRoomManager manager = ship.existingRooms();
			if (manager != null) {
				total.add(manager.stats());
				rooms += manager.rooms().size();
				deposits += manager.deposits().size();
				ships++;
			}
		}
		send(source, Component.translatable("command.spacecraft.pressure.stats_rooms", rooms, deposits, ships).withStyle(ChatFormatting.GOLD));
		send(source, Component.translatable("command.spacecraft.pressure.stats_scans", total.scans, total.probes, total.cells,
			String.format(Locale.ROOT, "%.2f", total.nanos / 1.0e6), String.format(Locale.ROOT, "%.3f", total.lastTickNanos / 1.0e6)));
		send(source, Component.translatable("command.spacecraft.pressure.stats_misc", total.deferred, total.incomplete,
			String.format(Locale.ROOT, "%.0f", total.lostLitres), total.decompressions));
		return rooms;
	}

	private static void send(CommandSourceStack source, Component message) {
		source.sendSuccess(() -> message, false);
	}
}
