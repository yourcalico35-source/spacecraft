package com.spacecraft.content.block.mech;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.blockentity.mech.WheelSuspensionBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions.WheelDefinition;
import com.spacecraft.ship.wheel.WheelSize;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.EnumProperty;

/**
 * Suspension et roue électrique (WHEELS_DESIGN, « Blocs ») : un bloc par taille (1×1, 2×2, 3×3), le carter est un cube plein dans la
 * coque, la roue (dessinée à part, voir {@code WheelSuspensionRenderer}) est hors du bloc, du côté de la face de montage.
 *
 * <p>Orientation : {@link #MOUNT} ({@code HORIZONTAL_FACING}) est la face de montage, du côté de la roue ; l'axe de la roue est cette
 * direction, la suspension travaille toujours selon −Y local du vaisseau. Il n'existe donc ni état « haut » ni état « bas » : un vaisseau
 * couché ne peut pas porter ses roues ({@code ShipDisassembler.rotate} renvoie null pour un {@code HORIZONTAL_FACING} basculé,
 * désassemblage et fusion couchés refusés avec motif, limite assumée comme l'axe des charnières).
 *
 * <p>Pose : la face cliquée si elle est horizontale (le carter se colle au flanc du châssis, la roue sort vers l'extérieur) ; sur le
 * dessus ou le dessous d'un bloc, la face de montage regarde le joueur. L'outil de construction peut imposer l'une des quatre faces
 * horizontales (rotation à la Space Engineers : seul le lacet agit, ARMOR_SHAPES_DESIGN), sinon il le pose comme l'objet. Réglée par
 * l'écran générique ; passive : la physique du vaisseau pilote la block entity, aucun tick propre.
 */
public class WheelSuspensionBlock extends SEEntityBlock {
	/** Face de montage (côté de la roue) : les quatre directions horizontales. */
	public static final EnumProperty<Direction> MOUNT = BlockStateProperties.HORIZONTAL_FACING;

	private final WheelSize size;
	private final MapCodec<WheelSuspensionBlock> codec;

	public WheelSuspensionBlock(Properties properties, WheelSize size) {
		super(properties);
		this.size = size;
		this.codec = simpleCodec(props -> new WheelSuspensionBlock(props, size));
		registerDefaultState(stateDefinition.any().setValue(MOUNT, Direction.NORTH));
	}

	public WheelSize size() {
		return size;
	}

	/** Valeurs d'équilibrage de cette taille. */
	public WheelDefinition definition() {
		return size.definition();
	}

	/** Face de montage d'un état de ce bloc (nord pour un autre bloc). */
	public static Direction mount(BlockState state) {
		return state.hasProperty(MOUNT) ? state.getValue(MOUNT) : Direction.NORTH;
	}

	@Override
	protected MapCodec<? extends WheelSuspensionBlock> codec() {
		return codec;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(MOUNT);
	}

	/** Face cliquée si elle est horizontale, sinon face de montage tournée vers le joueur (jamais vers le haut ni le bas). */
	@Override
	public BlockState getStateForPlacement(BlockPlaceContext context) {
		Direction clicked = context.getClickedFace();
		Direction mount = clicked.getAxis().isHorizontal() ? clicked : context.getHorizontalDirection().getOpposite();
		return defaultBlockState().setValue(MOUNT, mount);
	}

	@Override
	protected BlockState rotate(BlockState state, Rotation rotation) {
		return state.setValue(MOUNT, rotation.rotate(state.getValue(MOUNT)));
	}

	@Override
	protected BlockState mirror(BlockState state, Mirror mirror) {
		return state.rotate(mirror.getRotation(state.getValue(MOUNT)));
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new WheelSuspensionBlockEntity(pos, state);
	}

	/** La physique du vaisseau pilote la block entity : aucun tick propre. */
	@Override
	protected boolean ticks() {
		return false;
	}
}
