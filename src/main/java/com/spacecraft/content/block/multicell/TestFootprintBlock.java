package com.spacecraft.content.block.multicell;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.blockentity.TestFootprintBlockEntity;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Bloc de test {@code spacecraft:test_footprint} (MULTICELL_DESIGN, étape 5) : empreinte 2×3×4 asymétrique
 * ({@link MultiCellSpecs#TEST_FOOTPRINT}), conteneur sur la case principale, trois ports de convoyeur, une case en demi-dalle.
 * Toujours enregistré (tests serveur et client), hors onglet créatif, hors palette et sans recette ; ses gabarits de débogage
 * montrent un cube numéroté par case et une flèche « avant ».
 */
public class TestFootprintBlock extends FootprintEntityBlock implements ConveyorConnectable {
	public static final MapCodec<TestFootprintBlock> CODEC = simpleCodec(TestFootprintBlock::new);

	public TestFootprintBlock(Properties properties) {
		super(properties, MultiCellSpecs.TEST_FOOTPRINT);
	}

	@Override
	protected MapCodec<TestFootprintBlock> codec() {
		return CODEC;
	}

	/** Le conteneur n'a pas de logique par tick : il est piloté par le réseau de convoyeurs. */
	@Override
	protected boolean ticks() {
		return false;
	}

	@Override
	protected BlockEntity newMainBlockEntity(BlockPos pos, BlockState state) {
		return new TestFootprintBlockEntity(pos, state);
	}
}
