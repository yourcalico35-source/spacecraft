package com.spacecraft.content.block.power;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.IntegerProperty;

/**
 * Batterie (de base ou avancée, selon sa {@link BlockDefinitions.PowerStorageDefinition} et son empreinte {@link MultiCellSpec}) :
 * bloc à empreinte en relief, 24 orientations, aucun port de convoyeur, comme dans SE. Batterie (fiche 04) : une case (mode dégénéré),
 * pile de cellules dans la baie avant, jauge en fente à trois segments. Batterie avancée (fiche 05) : 2×2×2 cases
 * ({@code MultiCellSpecs#ADVANCED_BATTERY}), block entity sur la seule case principale. {@link #CHARGE} est un <b>état visible</b>
 * (MULTICELL_DESIGN, décision 6) : 0 (repos, vide) à 3 (pleine), un segment allumé par tiers de capacité entamé, recopié sur chaque
 * case visuelle ({@code VisualStateSync#writeCells}) et dessiné par les variantes de gabarit {@code template_<bloc>_<ijk>_charge_<n>}.
 * Cassée, elle garde sa charge dans l'objet ({@code spacecraft:stored_energy}).
 */
public class BatteryBlock extends FootprintEntityBlock {
	public static final int MAX_CHARGE_LEVEL = 3;
	public static final IntegerProperty CHARGE = IntegerProperty.create("charge", 0, MAX_CHARGE_LEVEL);
	/** Seuil au-delà duquel on montre le niveau {@code k + 1} : vide, un tiers, deux tiers. */
	private static final double[] THRESHOLDS = {0.001, 1.0 / 3.0, 2.0 / 3.0};
	/** Marge d'hystérésis de chaque seuil (part de la capacité). */
	private static final double[] HYSTERESIS = {0.0005, 0.004, 0.004};

	private final BlockDefinitions.PowerStorageDefinition definition;
	private final MapCodec<BatteryBlock> codec;

	public BatteryBlock(Properties properties, BlockDefinitions.PowerStorageDefinition definition, MultiCellSpec spec) {
		super(properties, spec);
		this.definition = definition;
		this.codec = simpleCodec(props -> new BatteryBlock(props, definition, spec));
		registerDefaultState(defaultBlockState().setValue(CHARGE, 0));
	}

	/** Capacité et puissances de cette batterie. */
	public BlockDefinitions.PowerStorageDefinition definition() {
		return definition;
	}

	/** Niveau affiché : 0 si vide, sinon une cellule par tranche de capacité entamée. */
	public static int chargeLevel(double ratio) {
		if (ratio <= THRESHOLDS[0]) {
			return 0;
		}
		return Math.min(MAX_CHARGE_LEVEL, (int) Math.ceil(ratio * MAX_CHARGE_LEVEL - 1.0E-9));
	}

	/**
	 * Niveau affiché avec hystérésis, à partir du niveau montré {@code shown} : on monte au niveau {@code k} au-delà de son seuil
	 * ({@code 0,1 %}, 1/3, 2/3) plus une marge, on en redescend en deçà du seuil moins la marge (0,5 ‰ pour le vide, 4 ‰ ailleurs) ;
	 * entre les deux, le niveau montré reste. Vide (0) et pleine (1) donnent toujours 0 et 3. Pour la recopie de battement d'une
	 * charge qui dérive sous le réseau : l'état ne clignote pas autour d'un seuil.
	 */
	public static int chargeLevel(double ratio, int shown) {
		int level = Math.clamp(shown, 0, MAX_CHARGE_LEVEL);
		while (level < MAX_CHARGE_LEVEL && ratio > THRESHOLDS[level] + HYSTERESIS[level]) {
			level++;
		}
		while (level > 0 && ratio <= THRESHOLDS[level - 1] - HYSTERESIS[level - 1]) {
			level--;
		}
		return level;
	}

	@Override
	protected MapCodec<BatteryBlock> codec() {
		return codec;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(CHARGE);
	}

	@Override
	protected BlockEntity newMainBlockEntity(BlockPos pos, BlockState state) {
		return new BatteryBlockEntity(pos, state);
	}
}
