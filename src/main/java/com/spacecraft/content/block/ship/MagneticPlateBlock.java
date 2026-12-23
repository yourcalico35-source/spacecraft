package com.spacecraft.content.block.ship;

import com.mojang.serialization.MapCodec;
import java.util.EnumMap;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Plaque magnétique (P8_DESIGN §5.6, §12) : patin plat qui gare un vaisseau sur le monde comme un train d'atterrissage,
 * et le verrouille sur le pont d'un autre vaisseau (lien {@code GEAR}). Sous-classe de {@link LandingGearBlock} : les
 * échantillons de coque, le garage et la détection des patins la traitent comme un train, patin à la face avant du bloc.
 *
 * <p>Forme : une semelle de 4/16 collée à la face avant (le patin est la face du bloc, comme pour le train), reliée au
 * dos de la case par un fût central de 6/16 : posée sous une coque, la plaque ne flotte pas à distance de la coque.
 */
public class MagneticPlateBlock extends LandingGearBlock {
	public static final MapCodec<MagneticPlateBlock> CODEC = simpleCodec(MagneticPlateBlock::new);
	/** Épaisseur de la semelle (fraction de bloc). */
	public static final double PLATE_THICKNESS = 4.0 / 16.0;
	private static final Map<Direction, VoxelShape> SHAPES = buildShapes();

	public MagneticPlateBlock(Properties properties) {
		super(properties);
	}

	@Override
	protected MapCodec<? extends MagneticPlateBlock> codec() {
		return CODEC;
	}

	@Override
	protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
		return SHAPES.get(facing(state));
	}

	@Override
	protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
		return SHAPES.get(facing(state));
	}

	/** Forme orientée : semelle contre la face {@code facing}, fût jusqu'à la face opposée. */
	private static Map<Direction, VoxelShape> buildShapes() {
		Map<Direction, VoxelShape> shapes = new EnumMap<>(Direction.class);
		for (Direction facing : Direction.values()) {
			shapes.put(facing, Shapes.or(slab(facing, 0.0, 4.0), stem(facing)));
		}
		return shapes;
	}

	/** Tranche de la case entre {@code from} et {@code to} pixels comptés depuis la face {@code facing}. */
	private static VoxelShape slab(Direction facing, double from, double to) {
		return switch (facing) {
			case DOWN -> Block.box(0, from, 0, 16, to, 16);
			case UP -> Block.box(0, 16 - to, 0, 16, 16 - from, 16);
			case NORTH -> Block.box(0, 0, from, 16, 16, to);
			case SOUTH -> Block.box(0, 0, 16 - to, 16, 16, 16 - from);
			case WEST -> Block.box(from, 0, 0, to, 16, 16);
			case EAST -> Block.box(16 - to, 0, 0, 16 - from, 16, 16);
		};
	}

	/** Fût central de 6×6 pixels, de la semelle jusqu'au dos de la case. */
	private static VoxelShape stem(Direction facing) {
		return switch (facing.getAxis()) {
			case Y -> Block.box(5, 0, 5, 11, 16, 11);
			case Z -> Block.box(5, 5, 0, 11, 11, 16);
			case X -> Block.box(0, 5, 5, 16, 11, 11);
		};
	}
}
