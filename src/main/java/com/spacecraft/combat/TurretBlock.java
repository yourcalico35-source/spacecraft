package com.spacecraft.combat;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.FacingRoll;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;

/**
 * Socle d'une tourelle (P9_DESIGN §8.5, lot 4 ; tourelle lance-missiles : §8.13) : bloc plein ; {@link #FACING} est la face de la
 * monture (haut par défaut : posée sur un sol, la tourelle regarde le ciel), sur laquelle pivote la tête (bloc interne
 * {@code turret_head_part} pour la gatling, {@code missile_turret_head_part} pour le lance-missiles, dessiné par le client dans la
 * case voisine, sans collision : la tourelle demande un dégagement d'un bloc). Posée, la monture est la face cliquée ; sur un sol ou
 * un plafond, le roulis met le canon au repos dans le sens du regard du joueur ({@link #autoOrientation}). Les autres
 * faces sont des accès de convoyeur (munitions de l'arme : caisses de gatling ou missiles). L'arme ({@link WeaponKind}) vient du
 * bloc, comme pour {@link WeaponBlock} ; les deux tourelles partagent la block entity {@code spacecraft:turret}.
 */
public class TurretBlock extends SEEntityBlock implements ConveyorConnectable, FacingRollBlock, WeaponHolder {
	private final WeaponKind kind;
	private final MapCodec<TurretBlock> codec;

	public TurretBlock(Properties properties, WeaponKind kind) {
		super(properties);
		if (!kind.isTurret()) {
			throw new IllegalArgumentException("pas une tourelle : " + kind);
		}
		this.kind = kind;
		this.codec = simpleCodec(props -> new TurretBlock(props, kind));
		registerDefaultState(stateDefinition.any().setValue(FACING, Direction.UP));
	}

	/** Arme de la tourelle : {@link WeaponKind#GATLING_TURRET} ou {@link WeaponKind#MISSILE_TURRET}. */
	@Override
	public WeaponKind kind() {
		return kind;
	}

	@Override
	protected MapCodec<TurretBlock> codec() {
		return codec;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(FACING, ROLL);
	}

	@Override
	public BlockState getStateForPlacement(BlockPlaceContext context) {
		return FacingRollBlock.placed(defaultBlockState(), context.getClickedFace(), context);
	}

	/**
	 * Pose automatique : monture verticale (sol, plafond), roulis dont le canon au repos ({@link TurretAim.Frame#forward}) pointe dans
	 * la direction horizontale du regard, loin du joueur (la règle commune, haut du modèle droit dans la vue, le tournerait vers lui) ;
	 * monture murale : règle commune (roulis 0, canon au repos vers le haut). Les tourelles déjà posées gardent leur roulis.
	 */
	@Override
	public ShapeOrientation autoOrientation(Direction front, Direction horizontal) {
		if (front.getAxis() == Direction.Axis.Y && horizontal.getAxis().isHorizontal()) {
			for (int roll = 0; roll < FacingRoll.ROLLS; roll++) {
				if (FacingRoll.rolled(front, roll, TurretAim.Frame.legacyForward(front)) == horizontal) {
					return FacingRoll.orientation(front, roll);
				}
			}
		}
		return FacingRollBlock.super.autoOrientation(front, horizontal);
	}

	/** La monture n'est pas un accès de convoyeur. */
	@Override
	public boolean connectsConveyor(BlockState state, Direction side) {
		return side != facing(state);
	}

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new TurretBlockEntity(pos, state);
	}
}
