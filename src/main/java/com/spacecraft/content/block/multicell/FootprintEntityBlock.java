package com.spacecraft.content.block.multicell;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.item.SuccessorBlockItem;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.ship.interact.ShipPlaceContext;
import com.spacecraft.ship.interact.ShipProtection;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BlockItemStateProperties;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Base des blocs fonctionnels à empreinte (MULTICELL_DESIGN, étape 3). Une sous-classe donne sa {@link MultiCellSpec} au
 * constructeur et réalise {@link #newMainBlockEntity} ; éventuellement {@link #useMain}.
 *
 * <ul>
 *   <li><b>Propriétés</b> : {@code build_stage}, {@link FootprintBlock#ORIENTATION} et {@code part} (absente pour une empreinte
 *       d'une case). La définition est connue de {@link #createBlockStateDefinition}, appelé par le constructeur de {@code Block},
 *       grâce au prologue du constructeur (JEP 513 : champs affectés avant {@code super}). État par défaut : case principale,
 *       {@code NORTH_UP}.</li>
 *   <li><b>Pose</b> : {@link #getStateForPlacement} oriente le bloc ({@link AutoOrientation}) et rend l'état de la case posée
 *       sur la case visée ({@link FootprintPlacement}) ; l'objet de bloc dans le monde vérifie toutes les cases. {@link #onPlace}
 *       (serveur) pose les cases manquantes, {@link #affectNeighborsAfterRemoval} (serveur) retire les autres cases d'un bloc dont
 *       une case disparaît, sans particules ni son par case, sous garde de réentrance (par case principale).</li>
 *   <li><b>Fonctionnement</b> : block entity sur la seule case principale ; un clic sur n'importe quelle case vaut un clic sur la
 *       case principale ({@link #useInGrid} final, puis {@link #useMain}) ; menu et poseur aussi ramenés à elle.</li>
 *   <li><b>Formes</b> : par case et par orientation ({@link MultiCellSpec#shape}), même instance à tous les paliers.</li>
 *   <li><b>Lumière</b> ({@link #getLightDampening}) : une case fermée aux paliers complet et endommagé arrête la lumière comme un
 *       bloc d'armure (15) ; une case {@code lightPassing}, et toute case aux paliers partiel et squelette, l'atténue de 1.</li>
 *   <li><b>Convoyeurs</b> : {@link #connectsConveyor} ne relie que les ports déclarés et les faces internes (une sous-classe qui
 *       implémente {@code ConveyorConnectable} hérite de cette règle).</li>
 *   <li><b>Rotation</b> : 24 orientations ({@code rotate}) ; miroir non pris en charge (identité).</li>
 * </ul>
 */
public abstract class FootprintEntityBlock extends SEEntityBlock implements FootprintBlock {
	/** Cases principales en cours de pose ou de retrait (garde de réentrance de onPlace et affectNeighborsAfterRemoval). */
	private static final ThreadLocal<LongOpenHashSet> BUSY = ThreadLocal.withInitial(LongOpenHashSet::new);
	/** Poses par {@link #onPlace} qui ont laissé des cases (occupées ou hors du monde) : compteur pour les tests. */
	private static final java.util.concurrent.atomic.AtomicLong INCOMPLETE = new java.util.concurrent.atomic.AtomicLong();

	private final MultiCellSpec spec;
	private final @Nullable IntegerProperty part;

	protected FootprintEntityBlock(Properties properties, MultiCellSpec spec) {
		// Prologue (JEP 513) : createBlockStateDefinition, appelé par le constructeur de Block, lit déjà ces champs.
		this.spec = spec;
		this.part = spec.parts() > 1 ? IntegerProperty.create("part", 0, spec.parts() - 1) : null;
		super(properties);
		BlockState state = stateDefinition.any().setValue(ORIENTATION, ShapeOrientation.NORTH_UP);
		registerDefaultState(part == null ? state : state.setValue(part, spec.footprint().mainPart()));
	}

	@Override
	public final MultiCellSpec spec() {
		return spec;
	}

	@Override
	public final @Nullable IntegerProperty partProperty() {
		return part;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(ORIENTATION);
		if (part != null) {
			builder.add(part);
		}
	}

	/** Block entity de la case principale ; null pour un bloc qui n'en a pas (train d'atterrissage). */
	protected abstract @Nullable BlockEntity newMainBlockEntity(BlockPos pos, BlockState state);

	/** Nombre de poses par {@code onPlace} (objet, outil, {@code /setblock}) qui ont laissé au moins une case : tests. */
	public static long incompletePlacements() {
		return INCOMPLETE.get();
	}

	@Override
	protected boolean hasBlockEntity(BlockState state) {
		return isMain(state);
	}

	/** Block entity seulement sur la case principale. */
	@Override
	public final @Nullable BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
		return isMain(state) ? newMainBlockEntity(pos, state) : null;
	}

	// --- Pose --------------------------------------------------------------------------------------------

	/**
	 * Orientation de la pose automatique pour un contexte (monde ou bord : {@code ShipPlaceContext} donne le regard et la face cliquée
	 * dans le repère local). {@code FACE_OUT} : avant hors de la face pleine cliquée ({@link #supportFace}), regard en repli.
	 * {@code MOUNT_OUT} : monture sur la face cliquée, pleine ou non.
	 */
	public ShapeOrientation autoOrientation(BlockPlaceContext context) {
		return spec.autoOrientation().orientation(context.getHorizontalDirection(), context.getNearestLookingDirection(), supportFace(context),
			context.replacingClickedOnBlock() ? null : context.getClickedFace());
	}

	/**
	 * Face cliquée (normale sortante, vers la case posée) quand le clic touche une face pleine d'un support : bloc cliqué non remplacé,
	 * face robuste ({@code isFaceSturdy}) ; null sinon (clic sur un bloc remplaçable, face partielle d'une pente ou d'une dalle). À bord,
	 * le support est lu dans le stockage du vaisseau, en repère local.
	 */
	public static @Nullable Direction supportFace(BlockPlaceContext context) {
		if (context.replacingClickedOnBlock()) {
			return null;
		}
		Direction face = context.getClickedFace();
		BlockPos support = context.getClickedPos().relative(face.getOpposite());
		BlockGetter blocks = context instanceof ShipPlaceContext ship && ship.ship() != null ? ship.blocks() : context.getLevel();
		BlockState state = blocks.getBlockState(support);
		return !state.isAir() && state.isFaceSturdy(blocks, support, face) ? face : null;
	}

	/** Pose résolue pour un contexte et une orientation : case principale et indice de la case posée sur la case visée. */
	public FootprintPlacement.Result solve(BlockPlaceContext context, ShapeOrientation orientation) {
		return FootprintPlacement.solve(spec.footprint(), orientation, context.getClickedPos(), context.getClickedFace());
	}

	/** État de la case principale d'un bloc d'orientation {@code orientation} (palier par défaut, complet). */
	public BlockState mainState(ShapeOrientation orientation) {
		return defaultBlockState().setValue(ORIENTATION, orientation);
	}

	/**
	 * État de la case posée sur la case visée (orientation automatique, solveur) ; null si l'objet de bloc ne peut pas poser toute
	 * l'empreinte dans le monde (une case non remplaçable, hors de la hauteur ou de la bordure, gênée par une entité, interdite au
	 * joueur ou refusée par un mod de protection). À bord ({@code ShipPlaceContext}), le service vérifie lui-même les cases.
	 *
	 * <p>Un objet qui porte des propriétés d'état ({@code block_state} : copie créative) les voit appliquées par {@code BlockItem} à la
	 * seule case posée, après coup : son orientation et son indice de case sont donc pris en compte ici (orientation imposée, case
	 * posée imposée), pour que l'empreinte posée par {@link #onPlace} reste cohérente.
	 */
	@Override
	public @Nullable BlockState getStateForPlacement(BlockPlaceContext context) {
		BlockItemStateProperties properties = SuccessorBlockItem.stateProperties(context.getItemInHand());
		ShapeOrientation forced = properties.get(ORIENTATION);
		ShapeOrientation orientation = forced != null ? forced : autoOrientation(context);
		FootprintPlacement.Result result = solve(context, orientation);
		BlockPos mainPos = result.main();
		int placed = result.part();
		Integer forcedPart = part == null ? null : properties.get(part);
		if (forcedPart != null && forcedPart != placed) {
			placed = forcedPart;
			mainPos = spec.footprint().mainOf(context.getClickedPos(), orientation, placed);
		}
		BlockState main = mainState(orientation);
		if (!(context instanceof ShipPlaceContext) && context.getItemInHand().is(asItem())
			&& !otherCellsPlaceable(context, mainPos, main, context.getClickedPos())) {
			return null;
		}
		return cellState(main, placed);
	}

	/** Cases du bloc (case principale {@code main}, état {@code mainState}) autres que {@code except}, posables par l'objet de bloc. */
	private boolean otherCellsPlaceable(BlockPlaceContext context, BlockPos main, BlockState mainState, BlockPos except) {
		Level level = context.getLevel();
		Player player = context.getPlayer();
		CollisionContext collision = player == null ? CollisionContext.empty() : CollisionContext.placementContext(player);
		Footprint footprint = spec.footprint();
		ShapeOrientation orientation = FootprintBlock.orientation(mainState);
		for (int index = 0; index < footprint.parts(); index++) {
			BlockPos cell = footprint.cell(main, orientation, index);
			if (cell.equals(except)) {
				continue;
			}
			BlockState cellState = cellState(mainState, index);
			if (level.isOutsideBuildHeight(cell) || !level.getWorldBorder().isWithinBounds(cell) || !level.getBlockState(cell).canBeReplaced(context)
				|| !level.isUnobstructed(cellState, cell, collision) || player != null && !level.mayInteract(player, cell)) {
				return false;
			}
			// Mods de protection : chaque case occupée en plus de la case visée (couverte par le clic), avant la pose (serveur).
			if (player instanceof ServerPlayer serverPlayer && !ShipProtection.allowUseAt(serverPlayer, level, context.getHand(),
				new BlockHitResult(Vec3.atCenterOf(cell), Direction.UP, cell, false))) {
				return false;
			}
		}
		return true;
	}

	/** Toutes les autres cases de l'empreinte sont remplaçables (ou déjà les bonnes cases) et dans la hauteur de construction. */
	@Override
	protected boolean canSurvive(BlockState state, LevelReader level, BlockPos pos) {
		Footprint footprint = spec.footprint();
		ShapeOrientation orientation = FootprintBlock.orientation(state);
		int own = part(state);
		BlockPos main = mainCell(state, pos);
		for (int index = 0; index < footprint.parts(); index++) {
			if (index == own) {
				continue;
			}
			BlockPos cell = footprint.cell(main, orientation, index);
			if (level.isOutsideBuildHeight(cell)) {
				return false;
			}
			BlockState current = level.getBlockState(cell);
			if (!current.canBeReplaced() && !isCell(current, orientation, index)) {
				return false;
			}
		}
		return true;
	}

	/**
	 * Monde, serveur : une case de ce bloc qui vient d'apparaître (objet de bloc, outil, soudure d'une projection, {@code /setblock})
	 * pose aussitôt les cases manquantes au même palier, avant les mises à jour de voisinage ; une case occupée par autre chose est
	 * laissée (la pose a été refusée avant, sauf commande d'opérateur). Garde de réentrance par case principale.
	 */
	@Override
	protected void onPlace(BlockState state, Level level, BlockPos pos, BlockState oldState, boolean movedByPiston) {
		super.onPlace(state, level, pos, oldState, movedByPiston);
		if (level.isClientSide() || oldState.is(this) || spec.footprint().single()) {
			return;
		}
		BlockPos main = mainCell(state, pos);
		LongOpenHashSet busy = BUSY.get();
		if (!busy.add(main.asLong())) {
			return;
		}
		try {
			Footprint footprint = spec.footprint();
			ShapeOrientation orientation = FootprintBlock.orientation(state);
			int own = part(state);
			int left = 0;
			for (int index = 0; index < footprint.parts(); index++) {
				if (index == own) {
					continue;
				}
				BlockPos cell = footprint.cell(main, orientation, index);
				if (level.isOutsideBuildHeight(cell) || !level.isLoaded(cell)) {
					left++;
					continue;
				}
				BlockState current = level.getBlockState(cell);
				if (!isCell(current, orientation, index)) {
					if (current.canBeReplaced()) {
						level.setBlock(cell, cellState(state, index), Block.UPDATE_ALL);
					} else {
						left++;
					}
				}
			}
			// Empreinte incomplète (commande d'opérateur, test qui pose un bloc à côté) : les cases laissées sont des débris.
			if (left > 0) {
				INCOMPLETE.incrementAndGet();
				if (SpaceCraft.LOGGER.isDebugEnabled()) {
					SpaceCraft.LOGGER.debug("Empreinte incomplète : {} posé en {} ({}), {} case(s) sur {} laissée(s) (occupée(s) ou hors du monde)",
						BuiltInRegistries.BLOCK.getKey(this), main.toShortString(), orientation.getSerializedName(), left, footprint.parts() - 1);
				}
			}
		} finally {
			busy.remove(main.asLong());
		}
	}

	/**
	 * Monde, serveur : une case de ce bloc a disparu (cassée, meulée, détruite, remplacée) ; les autres cases encore rattachées
	 * passent à l'air ({@code UPDATE_ALL | UPDATE_SUPPRESS_DROPS} : ni particules ni son par case ; le contenu d'un conteneur est
	 * répandu par la block entity de la case principale). Appelé seulement avec {@code UPDATE_NEIGHBORS} : les chemins silencieux
	 * (assemblage) retirent eux-mêmes toutes les cases.
	 */
	@Override
	protected void affectNeighborsAfterRemoval(BlockState state, ServerLevel level, BlockPos pos, boolean movedByPiston) {
		super.affectNeighborsAfterRemoval(state, level, pos, movedByPiston);
		if (spec.footprint().single()) {
			return;
		}
		BlockPos main = mainCell(state, pos);
		LongOpenHashSet busy = BUSY.get();
		if (!busy.add(main.asLong())) {
			return;
		}
		try {
			Footprint footprint = spec.footprint();
			ShapeOrientation orientation = FootprintBlock.orientation(state);
			int own = part(state);
			for (int index = 0; index < footprint.parts(); index++) {
				if (index == own) {
					continue;
				}
				BlockPos cell = footprint.cell(main, orientation, index);
				if (level.isLoaded(cell) && isCell(level.getBlockState(cell), orientation, index)) {
					level.setBlock(cell, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL | Block.UPDATE_SUPPRESS_DROPS);
				}
			}
		} finally {
			busy.remove(main.asLong());
		}
	}

	/**
	 * Pose par un joueur dans le monde : il devient le poseur du bloc, sur la block entity de la case principale. Objet de bloc posé
	 * par une case secondaire (contre un mur, par exemple) : {@code BlockItem} a écrit ses données de block entity
	 * ({@code block_entity_data}, réservées aux opérateurs pour les types sensibles) et ses composants à la case visée, qui n'en a
	 * pas ; ils sont réappliqués à la case principale. Un palier imposé par les propriétés d'état de l'objet est recopié sur toutes les
	 * cases.
	 */
	@Override
	public void setPlacedBy(Level level, BlockPos pos, BlockState state, @Nullable LivingEntity by, ItemStack itemStack) {
		BlockPos main = MultiCellBlock.owner(pos, state, level::getBlockState);
		BlockState mainState = main.equals(pos) ? state : level.getBlockState(main);
		if (!level.isClientSide() && !main.equals(pos) && itemStack.is(asItem())) {
			BlockItem.updateCustomBlockEntityTag(level, by instanceof Player player ? player : null, main, itemStack);
			BlockEntity blockEntity = level.getBlockEntity(main);
			if (blockEntity != null) {
				blockEntity.applyComponentsFromItemStack(itemStack);
				blockEntity.setChanged();
			}
		}
		if (!level.isClientSide() && itemStack.is(asItem()) && itemStack.has(DataComponents.BLOCK_STATE)) {
			BuildStage stage = BuildStage.of(state);
			for (BlockPos cell : MultiCellBlock.otherCells(pos, state, level::getBlockState)) {
				BlockState current = level.getBlockState(cell);
				if (BuildStage.of(current) != stage) {
					level.setBlock(cell, current.setValue(BuildStage.PROPERTY, stage), Block.UPDATE_CLIENTS);
				}
			}
		}
		super.setPlacedBy(level, main, mainState.getBlock() == this ? mainState : state, by, itemStack);
	}

	// --- Fonctionnement ------------------------------------------------------------------------------------

	/**
	 * Clic sur n'importe quelle case : la case principale répond ({@link #useMain}). Une case orpheline (débris) ne fait rien.
	 */
	@Override
	public final InteractionResult useInGrid(GridContext context, BlockState state, BlockPos gridPos, Player player, BlockHitResult hitResult) {
		BlockPos main = MultiCellBlock.owner(context, gridPos);
		BlockState mainState = main.equals(gridPos) ? state : context.getBlockState(main);
		if (!isMain(mainState) || mainState.getBlock() != this) {
			return InteractionResult.PASS;
		}
		return useMain(context, mainState, main, gridPos, player, hitResult);
	}

	/**
	 * Interaction ramenée à la case principale {@code mainPos} ; {@code clickedPos} est la case réellement visée. Défaut : celle des
	 * blocs à block entity (menu, configuration, droits).
	 */
	protected InteractionResult useMain(GridContext context, BlockState mainState, BlockPos mainPos, BlockPos clickedPos, Player player,
		BlockHitResult hitResult) {
		return super.useInGrid(context, mainState, mainPos, player, hitResult);
	}

	@Override
	protected @Nullable MenuProvider getMenuProvider(BlockState state, Level level, BlockPos pos) {
		return super.getMenuProvider(state, level, MultiCellBlock.owner(pos, state, level::getBlockState));
	}

	// --- Formes, lumière, convoyeurs ---------------------------------------------------------------------------

	@Override
	protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
		return spec.shape(FootprintBlock.orientation(state), part(state));
	}

	@Override
	protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
		return spec.shape(FootprintBlock.orientation(state), part(state));
	}

	/**
	 * Case fermée aux paliers complet et endommagé : 15 (arrête la lumière comme un mur d'armure, malgré {@code noOcclusion}) ;
	 * case {@code lightPassing}, ou palier partiel et squelette (ajourés) : 1.
	 */
	@Override
	protected int getLightDampening(BlockState state) {
		return BuildStage.isOperational(state) && !spec.lightPassing(part(state)) ? 15 : 1;
	}

	/** Ports déclarés et faces internes seulement ; une sous-classe {@code ConveyorConnectable} hérite de cette règle. */
	public boolean connectsConveyor(BlockState state, Direction side) {
		return spec.connectsConveyor(FootprintBlock.orientation(state), part(state), side);
	}

	/**
	 * Liaison avec le voisin connu ({@code ConveyorConnectable#linked}) : une face interne ne se relie qu'à la case attendue du même
	 * bloc (même orientation, bon indice) ; un tube posé dans le trou d'une case manquante n'y prend donc pas de bras.
	 */
	public boolean connectsConveyorTo(BlockState state, Direction side, BlockState neighbour) {
		ShapeOrientation orientation = FootprintBlock.orientation(state);
		int own = part(state);
		if (!spec.connectsConveyor(orientation, own, side)) {
			return false;
		}
		int expected = spec.neighbour(orientation, own, side);
		return expected < 0 || isCell(neighbour, orientation, expected);
	}

	// --- Rotation --------------------------------------------------------------------------------------------

	@Override
	protected BlockState rotate(BlockState state, Rotation rotation) {
		return rotated(state, ShapeOrientation.yaw(rotation));
	}

	/** Miroir non pris en charge (un bloc à empreinte n'a pas d'image miroir) : état inchangé. */
	@Override
	protected BlockState mirror(BlockState state, Mirror mirror) {
		return state;
	}
}
