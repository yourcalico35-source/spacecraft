package com.spacecraft.content.block.machine;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.content.blockentity.MachineKind;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Machine à empreinte (MULTICELL_DESIGN) : block entity {@link MachineBlockEntity} sur la seule case principale, taille SE en cases,
 * convoyeurs (et gaz du réseau) aux seuls ports dessinés de sa définition ({@code MultiCellSpecs}). Kit de survie (1×1×1, mode
 * d'une case), assembleur (1×1×2) et raffinerie (2×4×2, à état visible : {@link RefineryBlock}).
 */
public class MultiCellMachineBlock extends FootprintEntityBlock implements ConveyorConnectable {
	private final MachineKind kind;
	private final MapCodec<MultiCellMachineBlock> codec;

	public MultiCellMachineBlock(Properties properties, MachineKind kind, MultiCellSpec spec) {
		super(properties, spec);
		this.kind = kind;
		this.codec = simpleCodec(props -> new MultiCellMachineBlock(props, kind, spec));
	}

	public MachineKind kind() {
		return kind;
	}

	@Override
	protected MapCodec<? extends MultiCellMachineBlock> codec() {
		return codec;
	}

	@Override
	protected BlockEntity newMainBlockEntity(BlockPos pos, BlockState state) {
		return new MachineBlockEntity(kind, pos, state);
	}
}
