package com.spacecraft.content.block.power;

import com.mojang.serialization.MapCodec;
import com.spacecraft.access.AccessRules;
import com.spacecraft.content.block.ConstructibleBehaviour;
import com.spacecraft.content.block.OrientedBlock;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.SolarPanelBlockEntity;
import com.spacecraft.core.PowerFormat;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.ship.math.AxisRotation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.phys.BlockHitResult;

/**
 * Panneau solaire (de base ou avancé, selon sa {@link BlockDefinitions.PowerSourceDefinition}) : une seule face active, les
 * cellules, qui produit selon l'incidence du soleil sur elle (FACING_ROLL_DESIGN, annexe « Panneaux solaires »). Clic droit :
 * production actuelle.
 *
 * <p>Orientation : l'une des 24 ({@link #ORIENTATION}, instance propre, distincte de celles des formes d'armure et des blocs à
 * empreinte), sans représentants canoniques ; face active = image du dessus du modèle ({@link #activeFace}). Un
 * {@link OrientedBlock} : outil (touches de rotation, pipette), désassemblage, fusion et plans tournent l'orientation entière. Posé à
 * la main, le panneau est toujours face vers le haut, au roulis nul (état par défaut, quel que soit le regard).
 *
 * <p>Compatibilité : un état d'avant l'orientation (propriété absente : chunk, vaisseau, plan) est relu à l'état par défaut,
 * {@code north_up}, dont la variante est le modèle d'avant sans rotation : même rendu, même production.
 */
public class SolarPanelBlock extends SEEntityBlock implements OrientedBlock, SolarPanel {
	/**
	 * Orientation du panneau (24 valeurs, {@code north_up} = modèle tel quel, cellules vers le haut). Statique :
	 * {@code createBlockStateDefinition} est appelé par le constructeur de {@code Block}, avant les champs. Toujours lire cette
	 * instance (les états comparent leurs propriétés par identité).
	 */
	public static final EnumProperty<ShapeOrientation> ORIENTATION = EnumProperty.create("orientation", ShapeOrientation.class);

	private final BlockDefinitions.PowerSourceDefinition definition;
	private final MapCodec<SolarPanelBlock> codec;

	public SolarPanelBlock(Properties properties, BlockDefinitions.PowerSourceDefinition definition) {
		super(properties);
		this.definition = definition;
		this.codec = simpleCodec(props -> new SolarPanelBlock(props, definition));
		// Écrit explicitement : la valeur des états sauvegardés sans orientation (palier par défaut gardé).
		registerDefaultState(defaultBlockState().setValue(ORIENTATION, ShapeOrientation.NORTH_UP));
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(ORIENTATION);
	}

	/** Puissance crête de ce panneau. */
	@Override
	public BlockDefinitions.PowerSourceDefinition definition() {
		return definition;
	}

	@Override
	protected MapCodec<SolarPanelBlock> codec() {
		return codec;
	}

	// --- Orientation ---------------------------------------------------------------------------------------------

	/** Orientation d'un état de panneau ({@code north_up} pour un état qui n'en porte pas). */
	public static ShapeOrientation orientation(BlockState state) {
		return state.hasProperty(ORIENTATION) ? state.getValue(ORIENTATION) : ShapeOrientation.NORTH_UP;
	}

	/** Face active (cellules) : image du dessus du modèle ; vers le haut pour un état sans orientation. */
	public static Direction activeFace(BlockState state) {
		return orientation(state).up();
	}

	@Override
	public Direction cellFace(BlockState state) {
		return activeFace(state);
	}

	@Override
	public ShapeOrientation orientationOf(BlockState state) {
		return orientation(state);
	}

	/** Aucune symétrie : chaque orientation est son propre représentant (le roulis se voit sur le dessus et le dessous). */
	@Override
	public ShapeOrientation canonicalOrientation(ShapeOrientation orientation) {
		return orientation;
	}

	@Override
	public BlockState oriented(BlockState state, ShapeOrientation orientation) {
		return state.setValue(ORIENTATION, orientation);
	}

	/** Rotation d'un panneau posé (désassemblage, fusion, plans) : orientation composée, palier gardé. */
	@Override
	public BlockState rotated(BlockState state, AxisRotation rotation) {
		return oriented(state, orientationOf(state).then(rotation));
	}

	/** Lacet vanilla (gabarits de structure) : orientation entière tournée, comme les formes d'armure. */
	@Override
	protected BlockState rotate(BlockState state, Rotation rotation) {
		return rotated(state, ShapeOrientation.yaw(rotation));
	}

	/**
	 * Miroir vanilla (gabarits de structure) : avant et dessus du modèle passés au miroir, l'orientation reste une rotation (même règle
	 * que {@code FacingRollBlock#mirrored}) ; miroir et lacet se composent comme leurs matrices (gauche-droite puis demi-tour = avant-
	 * arrière). Un panneau face vers le haut garde sa face active, mais le miroir gauche-droite (nord ↔ sud) tourne son dessus d'un
	 * demi-tour, comme un lacet.
	 */
	@Override
	protected BlockState mirror(BlockState state, Mirror mirror) {
		if (mirror == Mirror.NONE) {
			return state;
		}
		ShapeOrientation orientation = orientationOf(state);
		return oriented(state, ShapeOrientation.fromBaseAndBack(mirror.mirror(orientation.up()).getOpposite(), mirror.mirror(orientation.north())));
	}

	// --- Comportement --------------------------------------------------------------------------------------------

	@Override
	public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return new SolarPanelBlockEntity(pos, state);
	}

	@Override
	public InteractionResult useInGrid(GridContext context, BlockState state, BlockPos gridPos, Player player, BlockHitResult hitResult) {
		return usePanel(context, state, gridPos, player);
	}

	/** Clic sur un panneau de l'une ou l'autre taille ; {@code gridPos} porte la block entity. */
	static InteractionResult usePanel(GridContext context, BlockState state, BlockPos gridPos, Player player) {
		if (openConfigOnSneak(context, gridPos, player)) {
			return InteractionResult.SUCCESS;
		}
		if (!context.isFunctional(gridPos)) {
			ConstructibleBehaviour.notFunctionalMessage(context, state, gridPos, player);
			return InteractionResult.SUCCESS;
		}
		if (context.getBlockEntity(gridPos) instanceof SolarPanelBlockEntity panel) {
			// Lire la production : accès au bloc (docs/OWNERSHIP.md).
			if (!AccessRules.checkAccess(player, context, gridPos)) {
				return InteractionResult.SUCCESS;
			}
			double max = panel.maxOutput();
			player.sendOverlayMessage(Component.translatable("message.spacecraft.solar_panel",
				PowerFormat.megawatts(panel.availableOutput()), PowerFormat.megawatts(max), PowerFormat.percent(panel.availableOutput() / max)));
			return InteractionResult.SUCCESS;
		}
		return InteractionResult.PASS;
	}
}
