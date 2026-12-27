package com.spacecraft.combat;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Arme à sa vraie taille (BLOCS_GRANDE_TAILLE_DESIGN), fixe ou tourelle selon son {@link WeaponKind} : bloc à empreinte, mêmes block
 * entities que {@link WeaponBlock} et {@link TurretBlock}.
 */
public class LargeWeaponBlock extends FootprintEntityBlock implements ConveyorConnectable, WeaponHolder {
	private final WeaponKind kind;
	private final MapCodec<LargeWeaponBlock> codec;

	public LargeWeaponBlock(Properties properties, WeaponKind kind, MultiCellSpec spec) {
		super(properties, spec);
		this.kind = kind;
		this.codec = simpleCodec(props -> new LargeWeaponBlock(props, kind, spec));
	}

	@Override
	protected MapCodec<LargeWeaponBlock> codec() {
		return codec;
	}

	@Override
	public WeaponKind kind() {
		return kind;
	}

	@Override
	protected BlockEntity newMainBlockEntity(BlockPos pos, BlockState state) {
		return kind.isTurret() ? new TurretBlockEntity(pos, state) : new WeaponBlockEntity(pos, state);
	}
}
