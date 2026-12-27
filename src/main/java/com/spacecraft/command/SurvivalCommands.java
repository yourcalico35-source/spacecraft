package com.spacecraft.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.core.GasFormat;
import com.spacecraft.grid.gas.GasNode;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.survival.SuitRuntime;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitSettings;
import com.spacecraft.survival.SuitState;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Commandes de survie, réservées aux opérateurs (P5) :
 * <ul>
 *   <li>{@code /spacecraft suit [cibles] info|fill|empty|set <energy|oxygen|hydrogen> <valeur>|toggle <helmet|jetpack|dampeners>}
 *       (énergie en fraction de 0 à 1, gaz en litres) ;</li>
 *   <li>{@code /spacecraft gas set <x y z> <litres>} : contenu d'un réservoir (ou d'un tampon) du monde ou d'un vaisseau ;</li>
 *   <li>{@code /spacecraft gas fill <oxygen|hydrogen> [rayon]} : remplit les réservoirs de ce gaz autour de la source.</li>
 * </ul>
 * Le nœud {@code spacecraft} est partagé : la restriction porte sur les nœuds {@code suit} et {@code gas} (voir
 * {@link ShipCommands}).
 */
public final class SurvivalCommands {
	/** Rayon de {@code gas fill}, en blocs : par défaut et au plus. */
	private static final int FILL_RADIUS = 16;
	private static final int MAX_FILL_RADIUS = 128;

	private SurvivalCommands() {
	}

	@FunctionalInterface
	private interface Targets {
		Collection<ServerPlayer> get(CommandContext<CommandSourceStack> context) throws CommandSyntaxException;
	}

	public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("spacecraft")
			.then(suitActions(Commands.literal("suit").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS)),
				context -> List.of(context.getSource().getPlayerOrException()))
				.then(suitActions(Commands.argument("targets", EntityArgument.players()), context -> EntityArgument.getPlayers(context, "targets"))))
			.then(Commands.literal("gas")
				.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.then(fillGas(GasType.OXYGEN, fillGas(GasType.HYDROGEN, Commands.literal("fill"))))
				.then(Commands.literal("set")
					.then(Commands.argument("pos", BlockPosArgument.blockPos())
						.then(Commands.argument("litres", DoubleArgumentType.doubleArg(0.0))
							.executes(c -> setGas(c.getSource(), BlockPosArgument.getLoadedBlockPos(c, "pos"), DoubleArgumentType.getDouble(c, "litres"))))))));
	}

	private static <T extends ArgumentBuilder<CommandSourceStack, T>> T fillGas(GasType type, T node) {
		return node.then(Commands.literal(type.id()).executes(c -> fillTanks(c.getSource(), type, FILL_RADIUS))
			.then(Commands.argument("radius", IntegerArgumentType.integer(1, MAX_FILL_RADIUS))
				.executes(c -> fillTanks(c.getSource(), type, IntegerArgumentType.getInteger(c, "radius")))));
	}

	private static <T extends ArgumentBuilder<CommandSourceStack, T>> T suitActions(T node, Targets targets) {
		node.then(Commands.literal("info").executes(c -> info(c.getSource(), targets.get(c))))
			.then(Commands.literal("fill").executes(c -> apply(c.getSource(), targets.get(c), runtime -> {
				runtime.chargeEnergy(1.0);
				runtime.chargeOxygen(SuitSettings.oxygenCapacity);
				runtime.chargeHydrogen(SuitSettings.hydrogenCapacity);
			})))
			.then(Commands.literal("empty").executes(c -> apply(c.getSource(), targets.get(c), runtime -> {
				runtime.setEnergy(0.0);
				runtime.setOxygen(0.0);
				runtime.setHydrogen(0.0);
			})))
			.then(Commands.literal("set")
				.then(gauge("energy", targets, (runtime, value) -> runtime.setEnergy(value)))
				.then(gauge("oxygen", targets, (runtime, value) -> runtime.setOxygen(value)))
				.then(gauge("hydrogen", targets, (runtime, value) -> runtime.setHydrogen(value))))
			.then(Commands.literal("toggle")
				.then(toggle("helmet", SuitState.HELMET_CLOSED, targets))
				.then(toggle("jetpack", SuitState.JETPACK_ON, targets))
				.then(toggle("dampeners", SuitState.DAMPENERS_ON, targets)));
		return node;
	}

	@FunctionalInterface
	private interface GaugeSetter {
		void set(SuitRuntime runtime, double value);
	}

	private static ArgumentBuilder<CommandSourceStack, ?> gauge(String name, Targets targets, GaugeSetter setter) {
		return Commands.literal(name).then(Commands.argument("value", DoubleArgumentType.doubleArg(0.0))
			.executes(c -> {
				double value = DoubleArgumentType.getDouble(c, "value");
				return apply(c.getSource(), targets.get(c), runtime -> setter.set(runtime, value));
			}));
	}

	private static ArgumentBuilder<CommandSourceStack, ?> toggle(String name, byte toggle, Targets targets) {
		return Commands.literal(name).executes(c -> apply(c.getSource(), targets.get(c), runtime -> runtime.flip(toggle)));
	}

	@FunctionalInterface
	private interface SuitAction {
		void apply(SuitRuntime runtime);
	}

	private static int apply(CommandSourceStack source, Collection<ServerPlayer> players, SuitAction action) {
		for (ServerPlayer player : players) {
			action.apply(SuitService.runtime(player));
			SuitService.syncNow(player);
		}
		return info(source, players);
	}

	private static int info(CommandSourceStack source, Collection<ServerPlayer> players) {
		for (ServerPlayer player : players) {
			SuitRuntime runtime = SuitService.runtime(player);
			String line = String.format(Locale.ROOT, "%s : énergie %.1f %%, O2 %.2f L, H2 %.2f L, casque %s, jetpack %s, amortisseurs %s, état %d",
				player.getScoreboardName(), runtime.energy() * 100.0, runtime.oxygen(), runtime.hydrogen(),
				runtime.has(SuitState.HELMET_CLOSED) ? "fermé" : "ouvert", runtime.has(SuitState.JETPACK_ON) ? "allumé" : "éteint",
				runtime.has(SuitState.DAMPENERS_ON) ? "actifs" : "coupés", runtime.status());
			source.sendSuccess(() -> Component.literal(line), false);
		}
		return players.size();
	}

	/** Fixe le contenu du nœud de gaz à cette position (réservoir : son gaz ; générateur : ses deux tampons). */
	private static int setGas(CommandSourceStack source, BlockPos pos, double litres) {
		GasNode node = gasNodeAt(source.getLevel(), pos);
		if (node == null) {
			source.sendFailure(Component.translatable("command.spacecraft.gas.none", pos.getX(), pos.getY(), pos.getZ()));
			return 0;
		}
		for (GasType type : GasType.values()) {
			if (node.providesGas(type) || node.acceptsGas(type)) {
				node.setGasAmount(type, Math.min(litres, node.gasCapacity(type)));
			}
		}
		source.sendSuccess(() -> Component.translatable("command.spacecraft.gas.set", pos.getX(), pos.getY(), pos.getZ(),
			String.format(Locale.ROOT, "%.0f", litres)), true);
		return 1;
	}

	/**
	 * Remplit les réservoirs de {@code type} dont le centre est à {@code radius} blocs au plus de la source : ceux du monde, dans
	 * les chunks chargés, et ceux des vaisseaux. Un réservoir arrêté est rempli aussi ; un réservoir en construction est laissé.
	 *
	 * @return nombre de réservoirs pleins à la fin
	 */
	private static int fillTanks(CommandSourceStack source, GasType type, int radius) {
		ServerLevel level = source.getLevel();
		Vec3 center = source.getPosition();
		double maxDistanceSqr = (double) radius * radius;
		List<GasTankBlockEntity> tanks = new ArrayList<>();
		ChunkPos.rangeClosed(ChunkPos.containing(BlockPos.containing(center)), (radius >> 4) + 1).forEach(pos -> {
			LevelChunk chunk = level.getChunkSource().getChunkNow(pos.x(), pos.z());
			if (chunk == null) {
				return;
			}
			for (BlockEntity blockEntity : chunk.getBlockEntities().values()) {
				if (blockEntity instanceof GasTankBlockEntity tank
					&& Vec3.atCenterOf(tank.getBlockPos()).distanceToSqr(center) <= maxDistanceSqr) {
					tanks.add(tank);
				}
			}
		});
		for (ShipEntity ship : ShipManager.get(level).intersecting(AABB.ofSize(center, 2.0 * radius, 2.0 * radius, 2.0 * radius))) {
			ShipBlockEntityHost host = ship.blockEntityHost();
			if (ship.isRemoved() || host == null) {
				continue;
			}
			for (BlockEntity blockEntity : host.blockEntities()) {
				if (blockEntity instanceof GasTankBlockEntity tank
					&& ship.getTransform().toWorld(Vec3.atCenterOf(tank.getBlockPos())).distanceToSqr(center) <= maxDistanceSqr) {
					tanks.add(tank);
				}
			}
		}
		int filled = 0;
		double added = 0.0;
		for (GasTankBlockEntity tank : tanks) {
			if (tank.gas() == type && tank.isFunctional()) {
				added += tank.capacity() - tank.litres();
				tank.setGasAmount(type, tank.capacity());
				filled++;
			}
		}
		Component gas = Component.translatable("gas.spacecraft." + type.id());
		if (filled == 0) {
			source.sendFailure(Component.translatable("command.spacecraft.gas.fill_none", gas, radius));
			return 0;
		}
		int count = filled;
		String litres = GasFormat.litres(added);
		source.sendSuccess(() -> Component.translatable("command.spacecraft.gas.fill", gas, count, radius, litres), true);
		return filled;
	}

	/** Nœud de gaz du monde à cette position, sinon celui du bloc de vaisseau qui l'occupe. */
	private static @Nullable GasNode gasNodeAt(ServerLevel level, BlockPos pos) {
		BlockEntity blockEntity = level.getBlockEntity(pos);
		if (blockEntity instanceof GasNode node) {
			return node;
		}
		Vec3 point = Vec3.atCenterOf(pos);
		for (ShipEntity ship : ShipManager.get(level).ships()) {
			ShipBlockEntityHost host = ship.blockEntityHost();
			if (!ship.isRemoved() && host != null && ship.getWorldBounds().contains(point)
				&& host.get(BlockPos.containing(ship.getTransform().toLocal(point))) instanceof GasNode node) {
				return node;
			}
		}
		return null;
	}
}
