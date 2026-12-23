package com.spacecraft.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.ArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.exceptions.DynamicCommandExceptionType;
import com.mojang.brigadier.exceptions.SimpleCommandExceptionType;
import com.spacecraft.paint.Paint;
import com.spacecraft.paint.PaintFinish;
import com.spacecraft.paint.PaintGunSettings;
import com.spacecraft.paint.Paintable;
import com.spacecraft.paint.WorldPaintStore;
import com.spacecraft.ship.ShipEntity;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.commands.arguments.EntityArgument;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.structure.BoundingBox;

/**
 * {@code /spacecraft paint …} (opérateurs, niveau 2 ; docs/PAINT_DESIGN.md) : peint ou efface d'un coup, sans énergie.
 * <ul>
 *   <li>{@code area <de> <à> …} : les blocs du monde d'une boîte chargée ({@value #MAX_VOLUME} cases au plus) ;</li>
 *   <li>{@code ship <entité> …} : tous les blocs d'un vaisseau chargé ;</li>
 *   <li>suivi de {@code <couleur RRGGBB> [finition]}, ou de {@code clear}.</li>
 * </ul>
 */
public final class PaintCommands {
	/** Cases lues au plus par {@code area}. */
	private static final int MAX_VOLUME = 1 << 18;

	private static final DynamicCommandExceptionType BAD_COLOR = new DynamicCommandExceptionType(
		text -> Component.translatable("command.spacecraft.paint.bad_color", text));
	private static final DynamicCommandExceptionType BAD_FINISH = new DynamicCommandExceptionType(
		text -> Component.translatable("command.spacecraft.paint.bad_finish", text));
	private static final SimpleCommandExceptionType NOT_A_SHIP =
		new SimpleCommandExceptionType(Component.translatable("message.spacecraft.ship.not_found"));
	private static final SimpleCommandExceptionType NOT_LOADED =
		new SimpleCommandExceptionType(Component.translatable("argument.pos.unloaded"));
	private static final SimpleCommandExceptionType TOO_BIG =
		new SimpleCommandExceptionType(Component.translatable("command.spacecraft.paint.too_big", MAX_VOLUME));

	private PaintCommands() {
	}

	@FunctionalInterface
	private interface Painter {
		/** Nombre de blocs changés. */
		int paint(CommandContext<CommandSourceStack> context, int paint) throws CommandSyntaxException;
	}

	public static void initialize() {
		CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) -> register(dispatcher));
	}

	private static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("spacecraft")
			.then(Commands.literal("paint")
				.requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.then(Commands.literal("area")
					.then(Commands.argument("from", BlockPosArgument.blockPos())
						.then(paints(Commands.argument("to", BlockPosArgument.blockPos()), PaintCommands::area))))
				.then(Commands.literal("ship")
					.then(paints(Commands.argument("ship", EntityArgument.entity()), PaintCommands::ship)))));
	}

	private static ArgumentBuilder<CommandSourceStack, ?> paints(ArgumentBuilder<CommandSourceStack, ?> node, Painter painter) {
		return node
			.then(Commands.literal("clear").executes(context -> run(context, painter, Paint.NONE)))
			.then(Commands.argument("color", StringArgumentType.word())
				.executes(context -> run(context, painter, Paint.of(color(context), PaintFinish.STANDARD)))
				.then(Commands.argument("finish", StringArgumentType.word())
					.suggests((context, builder) -> SharedSuggestionProvider.suggest(Arrays.stream(PaintFinish.values()).map(PaintFinish::getSerializedName), builder))
					.executes(context -> run(context, painter, Paint.of(color(context), finish(context))))));
	}

	private static int run(CommandContext<CommandSourceStack> context, Painter painter, int paint) throws CommandSyntaxException {
		int changed = painter.paint(context, paint);
		context.getSource().sendSuccess(() -> Paint.isPainted(paint)
			? Component.translatable("command.spacecraft.paint.painted", changed, PaintGunSettings.describe(paint))
			: Component.translatable("command.spacecraft.paint.cleared", changed), true);
		return changed;
	}

	private static int area(CommandContext<CommandSourceStack> context, int paint) throws CommandSyntaxException {
		ServerLevel level = context.getSource().getLevel();
		BoundingBox box = BoundingBox.fromCorners(BlockPosArgument.getLoadedBlockPos(context, "from"), BlockPosArgument.getLoadedBlockPos(context, "to"));
		if ((long) box.getXSpan() * box.getYSpan() * box.getZSpan() > MAX_VOLUME) {
			throw TOO_BIG.create();
		}
		if (!level.hasChunksAt(box.minX(), box.minZ(), box.maxX(), box.maxZ())) {
			throw NOT_LOADED.create();
		}
		List<BlockPos> targets = new ArrayList<>();
		for (BlockPos pos : BlockPos.betweenClosed(box.minX(), box.minY(), box.minZ(), box.maxX(), box.maxY(), box.maxZ())) {
			if (Paintable.accepts(level.getBlockState(pos))) {
				targets.add(pos.immutable());
			}
		}
		return WorldPaintStore.setAll(level, targets, pos -> paint);
	}

	private static int ship(CommandContext<CommandSourceStack> context, int paint) throws CommandSyntaxException {
		if (!(EntityArgument.getEntity(context, "ship") instanceof ShipEntity ship)) {
			throw NOT_A_SHIP.create();
		}
		List<BlockPos> targets = new ArrayList<>();
		ship.getStorage().forEachBlock((x, y, z, state) -> {
			if (Paintable.accepts(state)) {
				targets.add(new BlockPos(x, y, z));
			}
		});
		int changed = 0;
		for (BlockPos pos : targets) {
			if (ship.setPaint(pos, paint)) {
				changed++;
			}
		}
		return changed;
	}

	private static int color(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		String text = StringArgumentType.getString(context, "color");
		Integer rgb = Paint.parseHex(text);
		if (rgb == null) {
			throw BAD_COLOR.create(text);
		}
		return rgb;
	}

	private static PaintFinish finish(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		String text = StringArgumentType.getString(context, "finish");
		for (PaintFinish finish : PaintFinish.values()) {
			if (finish.getSerializedName().equals(text)) {
				return finish;
			}
		}
		throw BAD_FINISH.create(text);
	}
}
