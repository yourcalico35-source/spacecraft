package com.spacecraft.content.item;

import com.spacecraft.content.block.Constructible;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.OrientedBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.door.HangarShutterCurtainBlock;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.core.definition.BlockSuccessors;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.registry.ModDataComponents;
import com.spacecraft.ship.interact.ShipProtection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.jspecify.annotations.Nullable;

/**
 * Outil de construction (P4_DESIGN §6.6) : pose un <b>squelette</b> du bloc sélectionné, qui ne consomme que la
 * première unité de sa liste ; la soudeuse fait le reste. La sélection (composant {@code spacecraft:construction_selection})
 * se choisit à la palette (touche G, ou clic droit dans le vide sans sélection), à la pipette (accroupi + clic sur un bloc
 * constructible) ; l'orientation imposée se règle avec les six touches de rotation à la Space Engineers (ARMOR_SHAPES_DESIGN,
 * « Rotation à la Space Engineers ») : 24 orientations pour un bloc à 24 orientations (forme d'armure, bloc à empreinte, bloc à
 * face et roulis {@link FacingRollBlock}), la face d'un bloc {@link SEBlock#FACING} ou {@code HORIZONTAL_FACING} (siège, portes,
 * roues) sinon. En créatif, le bloc est posé complet, sans rien consommer.
 *
 * <p>Pose à bord : {@code ShipInteractionService} (même suite de contrôles qu'un objet de bloc en P3).
 */
public class ConstructionToolItem extends Item {
	/** Ouverture de la palette, branchée par le client (sans effet sur un serveur dédié). */
	public static Consumer<InteractionHand> openPalette = hand -> {
	};

	public ConstructionToolItem(Properties properties) {
		super(properties);
	}

	/**
	 * Sélection de l'outil ou du raccourci. Une sélection enregistrée avec un ancien bloc remplacé ({@link BlockSuccessors}) est lue
	 * comme celle de son successeur, en pose automatique : leurs orientations ne se correspondent pas.
	 */
	public static @Nullable ConstructionSelection selection(ItemStack stack) {
		ConstructionSelection selection = stack.get(ModDataComponents.CONSTRUCTION_SELECTION);
		if (selection == null) {
			return null;
		}
		Block block = BuiltInRegistries.BLOCK.getValue(selection.block());
		Block current = BlockSuccessors.current(block);
		return current == block ? selection : new ConstructionSelection(BuiltInRegistries.BLOCK.getKey(current), Optional.empty());
	}

	/** Bloc sélectionné s'il existe et déclare une liste de construction, sinon null. */
	public static @Nullable Block selectedBlock(ItemStack stack) {
		return selectedBlock(selection(stack));
	}

	/** Bloc d'une sélection s'il existe et déclare une liste de construction, sinon null. */
	public static @Nullable Block selectedBlock(@Nullable ConstructionSelection selection) {
		if (selection == null) {
			return null;
		}
		Block block = BlockSuccessors.current(BuiltInRegistries.BLOCK.getValue(selection.block()));
		return ConstructionDefinitions.isDeclared(block) && !ConstructionDefinitions.isHidden(block) ? block : null;
	}

	/**
	 * Propriété d'orientation que l'outil peut imposer à ce bloc : {@link SEBlock#FACING} (six faces), sinon
	 * {@code HORIZONTAL_FACING} (quatre faces : suspensions à roue) ; null pour un bloc sans orientation simple, une forme d'armure
	 * (orientation parmi 24, à part) ou un ancien bloc (ancienne pente : escalier vanilla, posé comme l'objet).
	 */
	public static @Nullable EnumProperty<Direction> facingProperty(Block block) {
		BlockState state = block.defaultBlockState();
		if (state.hasProperty(SEBlock.FACING)) {
			return SEBlock.FACING;
		}
		if (state.hasProperty(BlockStateProperties.HORIZONTAL_FACING) && !ConstructionDefinitions.isLegacy(block)) {
			return BlockStateProperties.HORIZONTAL_FACING;
		}
		return null;
	}

	/** Faces que l'outil peut imposer à ce bloc : celles que sa propriété ({@link #facingProperty}) et sa liste admettent (vide : aucune). */
	public static Set<Direction> imposableFacings(Block block) {
		EnumProperty<Direction> property = facingProperty(block);
		ConstructionDefinition def = ConstructionDefinitions.get(block);
		if (property == null || def == null) {
			return Set.of();
		}
		EnumSet<Direction> facings = EnumSet.noneOf(Direction.class);
		for (Direction direction : property.getPossibleValues()) {
			if (def.allowedFacings().contains(direction)) {
				facings.add(direction);
			}
		}
		return Collections.unmodifiableSet(facings);
	}

	/**
	 * Sélection de {@code block} qui garde l'orientation imposée de la sélection {@code current} quand elle lui est permise
	 * ({@link #imposableFacings}), sinon pose automatique : changement de bloc à la palette ou à la pipette, même règle au client et
	 * au serveur. L'orientation entière (face et roulis) d'un bloc à face et roulis passe à un autre bloc à face et roulis ; à un bloc à
	 * face seule, sa face. Une face seule (sélection d'avant le roulis, suspension à roue) passe telle quelle : un bloc à face et roulis
	 * prend alors le roulis de la pose automatique. L'orientation d'une forme d'armure, d'un bloc à empreinte ou d'un panneau solaire
	 * n'est pas reportée (ses images ne désignent pas un avant).
	 */
	public static ConstructionSelection carried(@Nullable ConstructionSelection current, Block block) {
		Identifier id = BuiltInRegistries.BLOCK.getKey(block);
		if (current == null) {
			return new ConstructionSelection(id, Optional.empty());
		}
		Set<Direction> allowed = imposableFacings(block);
		Optional<ShapeOrientation> rolled = selectedBlock(current) instanceof FacingRollBlock ? current.orientation() : Optional.empty();
		if (block instanceof FacingRollBlock && rolled.isPresent()) {
			return allowed.contains(rolled.get().north()) ? new ConstructionSelection(id, Optional.empty(), rolled)
				: new ConstructionSelection(id, Optional.empty());
		}
		Optional<Direction> facing = current.facing().isPresent() ? current.facing() : rolled.map(ShapeOrientation::north);
		return new ConstructionSelection(id, facing.filter(allowed::contains));
	}

	/**
	 * État posé par l'outil (palier complet, l'appelant le passe en squelette) : état de pose du bloc, puis face imposée si le bloc
	 * la porte ({@link #facingProperty}) et que la liste l'admet (bloc à face et roulis : roulis de la pose automatique pour cette
	 * face). Même calcul côté client (aperçu) et serveur.
	 */
	public static @Nullable BlockState placementState(Block block, BlockPlaceContext context, Optional<Direction> facing) {
		return placementState(block, context, facing, Optional.empty());
	}

	/**
	 * État posé par l'outil pour une sélection : face imposée, puis orientation imposée parmi les 24 d'un bloc orientable (forme
	 * d'armure, porte de hangar, bloc à face et roulis), comme {@link #placementState(Block, BlockPlaceContext, Optional)}.
	 */
	public static @Nullable BlockState placementState(Block block, BlockPlaceContext context, @Nullable ConstructionSelection selection) {
		return selection == null ? placementState(block, context, Optional.empty(), Optional.empty())
			: placementState(block, context, selection.facing(), selection.orientation());
	}

	private static @Nullable BlockState placementState(Block block, BlockPlaceContext context, Optional<Direction> facing,
		Optional<ShapeOrientation> orientation) {
		BlockState state = block.getStateForPlacement(context);
		if (state == null || !Constructible.is(state)) {
			return null;
		}
		EnumProperty<Direction> property = facingProperty(block);
		if (facing.isPresent() && property != null && state.hasProperty(property) && imposableFacings(block).contains(facing.get())) {
			// Bloc à face et roulis : face seule imposée (sélection d'avant le roulis, face reportée d'un autre bloc), roulis de la
			// pose automatique pour cette face.
			state = block instanceof FacingRollBlock ? FacingRollBlock.placed(state, facing.get(), context) : state.setValue(property, facing.get());
		}
		if (orientation.isPresent() && block instanceof OrientedBlock oriented
			&& (!(block instanceof FacingRollBlock) || imposableFacings(block).contains(orientation.get().north()))) {
			// Bloc à 24 orientations (forme d'armure, porte de hangar, bloc à face et roulis) : orientation imposée à l'outil (touches de
			// rotation, pipette), ramenée à son représentant canonique. Un bloc à face et roulis la revérifie ici, comme select à la
			// sélection : une sélection forgée (composant écrit en créatif) dont la face sort de la liste du bloc est ignorée
			// (face imposée ou pose automatique).
			state = oriented.oriented(state, orientation.get());
		}
		return state;
	}

	/**
	 * Pose de l'outil : case principale et son état (palier complet, l'appelant le passe en squelette) ; null si le bloc ne se pose
	 * pas ici. Bloc à empreinte ({@link FootprintEntityBlock}, MULTICELL_DESIGN, décision 2) : orientation imposée par l'outil ou
	 * automatique, puis solveur de pose ({@code FootprintPlacement}) : la case principale n'est pas forcément la case visée. Autre
	 * bloc : case visée et {@link #placementState}. Même calcul côté client (aperçu) et serveur, dans le monde et à bord.
	 */
	public static MultiCellBlock.@Nullable Cell placement(Block block, BlockPlaceContext context, @Nullable ConstructionSelection selection) {
		if (block instanceof FootprintEntityBlock footprint) {
			if (!ConstructionDefinitions.isDeclared(block)) {
				return null;
			}
			ShapeOrientation orientation = selection != null && selection.orientation().isPresent() ? selection.orientation().get()
				: footprint.autoOrientation(context);
			return new MultiCellBlock.Cell(footprint.solve(context, orientation).main(), footprint.mainState(orientation));
		}
		BlockState state = placementState(block, context, selection);
		return state == null ? null : new MultiCellBlock.Cell(context.getClickedPos(), state);
	}

	/**
	 * Cases gênées d'un bloc à empreinte posé dans le monde (case principale {@code main}, état {@code mainState}), un bit par indice
	 * de case : hors de la hauteur ou de la bordure, non remplaçable, gênée par une entité ou interdite au joueur. 0 : tout est libre.
	 * Sert au refus et à l'aperçu (cases gênantes en rouge).
	 */
	public static long blockedCellsInWorld(Level level, Player player, BlockPos main, BlockState mainState) {
		if (!(mainState.getBlock() instanceof FootprintBlock footprint)) {
			return canPlaceInWorld(level, player, main, mainState) ? 0L : 1L;
		}
		Footprint cells = footprint.spec().footprint();
		ShapeOrientation orientation = FootprintBlock.orientation(mainState);
		CollisionContext collision = CollisionContext.placementContext(player);
		long blocked = 0L;
		for (int part = 0; part < cells.parts(); part++) {
			BlockPos at = cells.cell(main, orientation, part);
			BlockState cellState = footprint.cellState(mainState, part);
			if (level.isOutsideBuildHeight(at) || !level.getWorldBorder().isWithinBounds(at) || !level.getBlockState(at).canBeReplaced()
				|| !level.isUnobstructed(cellState, at, collision) || !level.mayInteract(player, at)) {
				blocked |= 1L << part;
			}
		}
		return blocked;
	}

	/**
	 * Contrôles de pose dans le monde, comme {@code BlockItem#canPlace} et {@code Level#mayInteract}. Bloc de plusieurs cases
	 * ({@link MultiCellBlock} : porte de 2 blocs) : chaque case secondaire doit être remplaçable, dans la hauteur de
	 * construction, libre d'entités et permise au joueur (même calcul côté client : l'aperçu passe au rouge). Bloc à empreinte :
	 * toutes ses cases, case principale comprise ({@link #blockedCellsInWorld}).
	 */
	public static boolean canPlaceInWorld(Level level, Player player, BlockPos pos, BlockState state) {
		if (state.getBlock() instanceof FootprintBlock) {
			return player.mayBuild() && blockedCellsInWorld(level, player, pos, state) == 0L;
		}
		if (!(state.canSurvive(level, pos) && level.isUnobstructed(state, pos, CollisionContext.placementContext(player))
			&& level.mayInteract(player, pos) && player.mayBuild() && level.getWorldBorder().isWithinBounds(pos))) {
			return false;
		}
		for (MultiCellBlock.Cell cell : MultiCellBlock.secondaries(state, pos)) {
			BlockPos at = cell.pos();
			if (level.isOutsideBuildHeight(at) || !level.getBlockState(at).canBeReplaced()
				|| !level.isUnobstructed(cell.state(), at, CollisionContext.placementContext(player)) || !level.mayInteract(player, at)
				|| !level.getWorldBorder().isWithinBounds(at)) {
				return false;
			}
		}
		return true;
	}

	@Override
	public InteractionResult useOn(UseOnContext context) {
		Player player = context.getPlayer();
		if (player == null) {
			return InteractionResult.PASS;
		}
		ItemStack stack = context.getItemInHand();
		Level level = context.getLevel();
		if (player.isSecondaryUseActive()) {
			// Pipette : le bloc cliqué devient la sélection (le blocage par accroupissement vanilla n'utilise pas le bloc).
			if (player instanceof ServerPlayer serverPlayer) {
				BlockState clicked = pickedState(level.getBlockState(context.getClickedPos()));
				if (Constructible.is(clicked)) {
					pick(serverPlayer, context.getHand(), clicked);
				}
			}
			return InteractionResult.SUCCESS;
		}
		Block block = selectedBlock(stack);
		if (block == null) {
			if (level.isClientSide()) {
				openPalette.accept(context.getHand());
			}
			return InteractionResult.SUCCESS;
		}
		if (!(player instanceof ServerPlayer serverPlayer) || !(level instanceof ServerLevel serverLevel)) {
			return InteractionResult.SUCCESS;
		}
		placeInWorld(serverLevel, serverPlayer, stack, block, new BlockPlaceContext(context));
		return InteractionResult.SUCCESS_SERVER;
	}

	/** Pose dans le monde, côté serveur : place libre, droits, puis squelette ({@link ConstructionService#placeFrame}). */
	private static void placeInWorld(ServerLevel level, ServerPlayer player, ItemStack stack, Block block, BlockPlaceContext context) {
		if (!context.canPlace()) {
			player.sendOverlayMessage(Component.translatable("message.spacecraft.construction.cannot_place"));
			return;
		}
		ConstructionSelection selection = selection(stack);
		MultiCellBlock.Cell cell = placement(block, context, selection);
		if (cell == null || !canPlaceInWorld(level, player, cell.pos(), cell.state())) {
			player.sendOverlayMessage(Component.translatable("message.spacecraft.construction.cannot_place"));
			return;
		}
		BlockPos pos = cell.pos();
		BlockState state = cell.state();
		GridContext grid = StaticGridManager.get(level).contextAt(pos);
		// Mods de protection : chaque case occupée en plus de la case visée (couverte par le clic), avant tout prélèvement.
		if (!ShipProtection.allowUseOnCells(player, grid, pos, state, context.getClickedPos(), context.getHand())) {
			player.sendOverlayMessage(Component.translatable("message.spacecraft.construction.cannot_place"));
			return;
		}
		ConstructionService.PlaceResult result = ConstructionService.placeFrame(grid, pos, state,
			new PlayerComponentSource(player), player, stack);
		if (result.refused() != null) {
			// Limite de vaisseaux et de bases : ce bloc commencerait une nouvelle base, ou en ferait compter une (rien n'a été prélevé).
			player.sendOverlayMessage(result.refused());
		} else if (result.missing() != null) {
			player.sendOverlayMessage(Component.translatable("message.spacecraft.construction.no_component",
				Component.translatable(result.missing().getDescriptionId())));
		}
	}

	@Override
	public InteractionResult use(Level level, Player player, InteractionHand hand) {
		if (selectedBlock(player.getItemInHand(hand)) == null) {
			if (level.isClientSide()) {
				openPalette.accept(hand);
			}
			return InteractionResult.SUCCESS;
		}
		return InteractionResult.PASS;
	}

	/** Changer la sélection ne rejoue pas l'animation de rééquipement. */
	@Override
	public boolean allowComponentsUpdateAnimation(Player player, InteractionHand hand, ItemStack oldStack, ItemStack newStack) {
		return !oldStack.is(this) || !newStack.is(this);
	}

	// --- Sélection (serveur) ---------------------------------------------------------------------------

	/**
	 * Bloc que la pipette sélectionne pour l'état visé : le rideau d'une porte de hangar (caché) donne sa porte, avec la même
	 * orientation ; tout autre état est rendu tel quel. Même règle au serveur et au client.
	 */
	public static BlockState pickedState(BlockState state) {
		return state.getBlock() instanceof HangarShutterCurtainBlock ? HangarShutterCurtainBlock.caissonFor(state) : state;
	}

	/** Pipette : sélectionne ce bloc s'il est déclaré, en gardant l'orientation imposée si elle lui est permise ({@link #carried}). */
	public static void pick(ServerPlayer player, InteractionHand hand, Block block) {
		pick(player, hand, block.defaultBlockState(), false);
	}

	/**
	 * Pipette sur un état : comme {@link #pick(ServerPlayer, InteractionHand, Block)} ; un bloc à 24 orientations (forme d'armure,
	 * bloc à face et roulis…) copie aussi son orientation (ARMOR_SHAPES_DESIGN §5.5).
	 */
	public static void pick(ServerPlayer player, InteractionHand hand, BlockState state) {
		pick(player, hand, state, true);
	}

	private static void pick(ServerPlayer player, InteractionHand hand, BlockState state, boolean copyOrientation) {
		Block block = state.getBlock();
		Identifier id = BuiltInRegistries.BLOCK.getKey(block);
		if (BlockSuccessors.current(block) != block) {
			// Ancien bloc remplacé : son successeur, en pose automatique.
			select(player, hand, id, ConstructionSelectPayload.AUTO);
			return;
		}
		if (copyOrientation && block instanceof OrientedBlock oriented) {
			if (!select(player, hand, id, ConstructionSelectPayload.AUTO, (byte) oriented.orientationOf(state).ordinal())) {
				// Orientation refusée (face hors de la liste du bloc) : le bloc seul, en pose automatique.
				select(player, hand, id, ConstructionSelectPayload.AUTO);
			}
			return;
		}
		ConstructionSelection carried = carried(selection(player.getItemInHand(hand)), block);
		byte facing = carried.facing().map(direction -> (byte) direction.ordinal()).orElse(ConstructionSelectPayload.AUTO);
		byte orientation = carried.orientation().map(value -> (byte) value.ordinal()).orElse(ConstructionSelectPayload.AUTO);
		if (!select(player, hand, id, facing, orientation)) {
			select(player, hand, id, ConstructionSelectPayload.AUTO);
		}
	}

	/**
	 * Écrit la sélection sur l'outil tenu dans {@code hand} si tout est valide : l'objet est bien un outil de construction,
	 * le bloc existe, déclare une liste et n'est pas caché, l'orientation est automatique ou permise à un bloc orientable ({@link #imposableFacings} :
	 * propriété du bloc et liste). Sinon rien ne change (faux).
	 */
	public static boolean select(ServerPlayer player, InteractionHand hand, Identifier blockId, byte facing) {
		return select(player, hand, blockId, facing, ConstructionSelectPayload.AUTO);
	}

	/**
	 * Comme {@link #select(ServerPlayer, InteractionHand, Identifier, byte)}, avec une orientation parmi les 24
	 * ({@code ShapeOrientation}, −1 : pose automatique), acceptée seulement pour un bloc orientable ({@link OrientedBlock} : forme
	 * d'armure, porte de hangar, bloc à empreinte, bloc à face et roulis, panneau solaire) et ramenée à son représentant canonique ;
	 * refusée hors bornes, ou pour un bloc à face et roulis dont la face sort de sa liste ({@link #imposableFacings}). Un ancien bloc
	 * remplacé sélectionne son successeur, en pose automatique.
	 */
	public static boolean select(ServerPlayer player, InteractionHand hand, Identifier blockId, byte facing, byte orientation) {
		ItemStack stack = player.getItemInHand(hand);
		if (!(stack.getItem() instanceof ConstructionToolItem)) {
			return false;
		}
		Block block = BuiltInRegistries.BLOCK.getOptional(blockId).orElse(null);
		if (block != null && BlockSuccessors.current(block) != block) {
			return select(player, hand, BuiltInRegistries.BLOCK.getKey(BlockSuccessors.current(block)), ConstructionSelectPayload.AUTO,
				ConstructionSelectPayload.AUTO);
		}
		// Bloc caché (tête d'articulation, créée par sa base) : jamais sélectionné, même à la pipette (revue des raccourcis, I1).
		// Bloc de test : réservé au développement et aux opérateurs (relecture MULTICELL), même à la pipette.
		ConstructionDefinition def = block == null || !ConstructionDefinitions.isDeclared(block) || ConstructionDefinitions.isHidden(block)
			|| !ConstructionDefinitions.mayToolSelect(block, player) ? null : ConstructionDefinitions.get(block);
		if (def == null) {
			return false;
		}
		Optional<Direction> direction = Optional.empty();
		if (facing != ConstructionSelectPayload.AUTO) {
			if (facing < 0 || facing >= Direction.values().length) {
				return false;
			}
			Direction wanted = Direction.values()[facing];
			if (!imposableFacings(block).contains(wanted)) {
				return false;
			}
			direction = Optional.of(wanted);
		}
		Optional<ShapeOrientation> shapeOrientation = Optional.empty();
		if (orientation != ConstructionSelectPayload.AUTO) {
			if (!(block instanceof OrientedBlock oriented) || orientation < 0 || orientation >= ShapeOrientation.values().length) {
				return false;
			}
			ShapeOrientation wanted = oriented.canonicalOrientation(ShapeOrientation.byOrdinal(orientation));
			// Bloc à face et roulis : sa face doit être permise par sa liste, comme une face imposée.
			if (block instanceof FacingRollBlock && !imposableFacings(block).contains(wanted.north())) {
				return false;
			}
			shapeOrientation = Optional.of(wanted);
		}
		ConstructionSelection selection = new ConstructionSelection(blockId, direction, shapeOrientation);
		if (!selection.equals(selection(stack))) {
			stack.set(ModDataComponents.CONSTRUCTION_SELECTION, selection);
			player.sendOverlayMessage(Component.translatable("message.spacecraft.construction.selected", block.getName(),
				Component.translatable(shapeOrientation.isPresent() ? FORCED_ORIENTATION_KEY : facingKey(direction))));
		}
		return true;
	}

	/** Clé de traduction d'une orientation de forme imposée. */
	public static final String FORCED_ORIENTATION_KEY = "message.spacecraft.construction.facing.forced";

	/** Clé de traduction d'une orientation imposée (« auto » sinon). */
	public static String facingKey(Optional<Direction> facing) {
		return "message.spacecraft.construction.facing." + facing.map(Direction::getSerializedName).orElse("auto");
	}
}
