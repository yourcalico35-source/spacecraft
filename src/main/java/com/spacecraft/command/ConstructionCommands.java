package com.spacecraft.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.FloatArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.spacecraft.core.PowerFormat;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ComponentSource;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import java.util.Locale;
import java.util.function.Function;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * {@code /spacecraft construction info|weld|grind|damage|set <pos> …} (opérateurs, niveau 2) : lire ou imposer l'état de
 * construction d'un bloc du monde, ou du bloc de vaisseau qui occupe cette position. Souder et meuler par commande ne
 * consomme ni ne rend rien.
 */
public final class ConstructionCommands {
	private ConstructionCommands() {
	}

	public static void initialize() {
		CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) -> register(dispatcher));
	}

	private static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("spacecraft")
			.then(Commands.literal("construction")
				.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.then(Commands.literal("info").then(Commands.argument("pos", BlockPosArgument.blockPos())
					.executes(context -> run(context, target -> info(context.getSource(), target)))))
				.then(Commands.literal("weld").then(Commands.argument("pos", BlockPosArgument.blockPos())
					.then(Commands.argument("points", FloatArgumentType.floatArg(0.0F)).executes(context -> run(context, target -> {
						ConstructionService.weld(target.context(), target.pos(), ComponentSource.CREATIVE, FloatArgumentType.getFloat(context, "points"));
						return info(context.getSource(), target);
					})))))
				.then(Commands.literal("grind").then(Commands.argument("pos", BlockPosArgument.blockPos())
					.then(Commands.argument("points", FloatArgumentType.floatArg(0.0F)).executes(context -> run(context, target -> {
						ConstructionService.grind(target.context(), target.pos(), ComponentSource.CREATIVE, FloatArgumentType.getFloat(context, "points"),
							(Player) null);
						return info(context.getSource(), target);
					})))))
				.then(Commands.literal("damage").then(Commands.argument("pos", BlockPosArgument.blockPos())
					.then(Commands.argument("points", FloatArgumentType.floatArg(0.0F)).executes(context -> run(context, target -> {
						ConstructionService.damage(target.context(), target.pos(), FloatArgumentType.getFloat(context, "points"),
							context.getSource().getLevel().getRandom());
						return info(context.getSource(), target);
					})))))
				.then(Commands.literal("set").then(Commands.argument("pos", BlockPosArgument.blockPos())
					.then(Commands.argument("mounted", IntegerArgumentType.integer(1))
						.then(Commands.argument("integrity", FloatArgumentType.floatArg(0.0F)).executes(context -> run(context, target -> {
							ConstructionService.set(target.context(), target.pos(),
								new ConstructionState(IntegerArgumentType.getInteger(context, "mounted"), FloatArgumentType.getFloat(context, "integrity")));
							return info(context.getSource(), target);
						}))))))));
	}

	/** Bloc visé par une commande : contexte de grille et position de grille (monde ou locale). */
	private record Target(GridContext context, BlockPos pos) {
	}

	private static int run(CommandContext<CommandSourceStack> context, Function<Target, Integer> action) throws CommandSyntaxException {
		CommandSourceStack source = context.getSource();
		BlockPos pos = BlockPosArgument.getLoadedBlockPos(context, "pos");
		Target target = locate(source.getLevel(), pos);
		if (target == null) {
			source.sendFailure(Component.translatable("command.spacecraft.construction.none", pos.getX(), pos.getY(), pos.getZ()));
			return 0;
		}
		return action.apply(target);
	}

	/** Bloc constructible du monde, sinon bloc constructible de vaisseau qui occupe ce point ; null sinon. */
	private static @Nullable Target locate(ServerLevel level, BlockPos pos) {
		if (ConstructionDefinitions.get(level.getBlockState(pos)) != null) {
			return new Target(StaticGridManager.get(level).contextAt(pos), pos);
		}
		Vec3 point = Vec3.atCenterOf(pos);
		for (ShipEntity ship : ShipManager.get(level).ships()) {
			if (ship.isRemoved() || !ship.getWorldBounds().contains(point)) {
				continue;
			}
			BlockPos local = BlockPos.containing(ship.getTransform().toLocal(point));
			GridContext context = ship.gridContext();
			if (context != null && ConstructionDefinitions.get(ship.getBlockState(local)) != null) {
				return new Target(context, local);
			}
		}
		return null;
	}

	private static int info(CommandSourceStack source, Target target) {
		BlockState state = target.context().getBlockState(target.pos());
		ConstructionDefinition def = ConstructionDefinitions.get(state);
		ConstructionState current = ConstructionService.read(target.context(), target.pos());
		if (def == null || current == null) {
			source.sendSuccess(() -> Component.translatable("command.spacecraft.construction.removed"), false);
			return 0;
		}
		source.sendSuccess(() -> Component.translatable("command.spacecraft.construction.info", state.getBlock().getName(),
			Component.translatable("stage.spacecraft." + BuildStage.of(state).getSerializedName()), current.mounted(), def.unitCount(),
			String.format(Locale.ROOT, "%.1f", current.integrity()), String.format(Locale.ROOT, "%.0f", def.maxIntegrity()),
			PowerFormat.percent(current.integrity() / def.maxIntegrity()), PowerFormat.percent(def.criticalIntegrity() / def.maxIntegrity()),
			Component.translatable(ConstructionRules.isFunctional(def, current, BuildStage.of(state)) ? "command.spacecraft.construction.functional"
				: "command.spacecraft.construction.not_functional")), false);
		return current.mounted();
	}
}
