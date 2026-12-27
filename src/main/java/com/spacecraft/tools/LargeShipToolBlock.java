package com.spacecraft.tools;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Outil de vaisseau (foreuse, soudeuse, meuleuse) à sa vraie taille (BLOCS_GRANDE_TAILLE_DESIGN) : bloc à empreinte, même block entity
 * que {@link ShipToolBlock}. Sa case principale est celle de l'avant : la zone de travail part d'elle, comme celle de l'ancien.
 */
public class LargeShipToolBlock extends FootprintEntityBlock implements ConveyorConnectable, ShipToolHolder {
	private final ShipToolKind kind;
	private final MapCodec<LargeShipToolBlock> codec;

	public LargeShipToolBlock(Properties properties, ShipToolKind kind, MultiCellSpec spec) {
		super(properties, spec);
		this.kind = kind;
		this.codec = simpleCodec(props -> new LargeShipToolBlock(props, kind, spec));
	}

	@Override
	protected MapCodec<LargeShipToolBlock> codec() {
		return codec;
	}

	@Override
	public ShipToolKind kind() {
		return kind;
	}

	@Override
	protected BlockEntity newMainBlockEntity(BlockPos pos, BlockState state) {
		return new ShipToolBlockEntity(pos, state);
	}
}
