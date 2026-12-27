package com.spacecraft.content.block;

import com.mojang.serialization.MapCodec;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import java.util.function.BiConsumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Bloc du mod. Les interactions passent par {@link #useInGrid} avec un {@link GridContext}
 * (règle R1) : le {@code useWithoutItem} vanilla ne fait que déléguer, ce qui permet à un
 * vaisseau d'appeler la même logique avec son propre contexte.
 *
 * <p>Orientation : un bloc orientable déclare la propriété {@link #FACING} (6 directions) dans
 * {@code createBlockStateDefinition} ; la pose, la rotation et le miroir la gèrent alors ici.
 * La face avant regarde le joueur qui pose le bloc. Un {@link FacingRollBlock} (FACING_ROLL_DESIGN) déclare aussi {@link #ROLL}
 * (quarts de tour autour de la face : 24 orientations ; vérifié au démarrage) : pose « droite dans la vue », rotation et miroir de
 * l'orientation entière. Un état d'avant le roulis (propriété absente) est relu au roulis 0, l'état par défaut, dont le rendu est
 * celui d'avant.
 *
 * <p>Construction (P4) : tout {@code SEBlock} est {@link Constructible}. Il porte {@link BuildStage#PROPERTY} (les
 * sous-classes qui redéfinissent {@link #createBlockStateDefinition} <b>doivent</b> appeler {@code super}, vérifié au
 * démarrage), sa liste de composants vient de {@code ConstructionDefinitions} (définition de repli si elle n'est pas
 * déclarée), il est incassable à la main en survie et ses explosions ne rendent qu'une récupération partielle.
 */
public class SEBlock extends Block implements Constructible {
	public static final EnumProperty<Direction> FACING = BlockStateProperties.FACING;
	/**
	 * Roulis d'un {@link FacingRollBlock} autour de sa face avant ({@link FacingRoll}) ; 0 (premier état, celui de l'état par défaut) :
	 * rendu d'avant le roulis, valeur des états sauvegardés sans elle.
	 */
	public static final IntegerProperty ROLL = IntegerProperty.create("roll", 0, FacingRoll.ROLLS - 1);
	public static final MapCodec<SEBlock> CODEC = simpleCodec(SEBlock::new);

	public SEBlock(Properties properties) {
		super(properties);
		if (!stateDefinition.getProperties().contains(BuildStage.PROPERTY)) {
			throw new IllegalStateException(getClass().getName() + " (" + getDescriptionId()
				+ ") redéfinit createBlockStateDefinition sans appeler super : la propriété build_stage manque");
		}
		boolean roll = stateDefinition.getProperties().contains(ROLL);
		if (roll != (this instanceof FacingRollBlock) || roll && !stateDefinition.getProperties().contains(FACING)) {
			throw new IllegalStateException(getClass().getName() + " (" + getDescriptionId() + ") : la propriété roll va avec FacingRollBlock et facing"
				+ " (roll " + roll + ", FacingRollBlock " + (this instanceof FacingRollBlock) + ")");
		}
	}

	/** Palier de construction ; les sous-classes ajoutent leurs propriétés après {@code super.createBlockStateDefinition}. */
	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		builder.add(BuildStage.PROPERTY);
	}

	@Override
	protected MapCodec<? extends SEBlock> codec() {
		return CODEC;
	}

	/**
	 * Face avant d'un état (nord pour un bloc non orientable) ; bloc à empreinte (MULTICELL_DESIGN) : image du nord de son modèle
	 * ({@link FootprintBlock#front}).
	 */
	public static Direction facing(BlockState state) {
		if (state.hasProperty(FACING)) {
			return state.getValue(FACING);
		}
		return state.getBlock() instanceof FootprintBlock ? FootprintBlock.front(state) : Direction.NORTH;
	}

	/** Face avant vers le joueur ; {@link FacingRollBlock} : sa face ({@link FacingRollBlock#autoFront}), haut droit dans la vue du joueur. */
	@Override
	public BlockState getStateForPlacement(BlockPlaceContext context) {
		BlockState state = defaultBlockState();
		if (this instanceof FacingRollBlock rolled) {
			return FacingRollBlock.placed(state, rolled.autoFront(context), context);
		}
		return state.hasProperty(FACING) ? state.setValue(FACING, context.getNearestLookingDirection().getOpposite()) : state;
	}

	/** Squelette et bloc partiel n'occultent pas leurs voisins (textures ajourées). */
	@Override
	protected VoxelShape getOcclusionShape(BlockState state) {
		return ConstructibleBehaviour.occlusionShape(state, () -> super.getOcclusionShape(state));
	}

	/** Cube en relief : la lumière entre dans sa case ({@link ConstructibleBehaviour#lightDampening}). */
	@Override
	protected int getLightDampening(BlockState state) {
		return ConstructibleBehaviour.lightDampening(state, () -> super.getLightDampening(state));
	}

	@Override
	protected float getDestroyProgress(BlockState state, Player player, BlockGetter level, BlockPos pos) {
		return ConstructibleBehaviour.destroyProgress();
	}

	@Override
	protected InteractionResult useItemOn(ItemStack stack, BlockState state, Level level, BlockPos pos, Player player, InteractionHand hand,
		BlockHitResult hitResult) {
		return ConstructibleBehaviour.useItemOn(stack);
	}

	@Override
	protected void onExplosionHit(BlockState state, ServerLevel level, BlockPos pos, Explosion explosion, BiConsumer<ItemStack, BlockPos> onHit) {
		if (!ConstructibleBehaviour.onExplosionHit(state, level, pos, explosion, onHit)) {
			super.onExplosionHit(state, level, pos, explosion, onHit);
		}
	}

	/** Lacet vanilla ; {@link FacingRollBlock} : orientation entière tournée (le roulis d'une face verticale suit le lacet). */
	@Override
	protected BlockState rotate(BlockState state, Rotation rotation) {
		if (this instanceof FacingRollBlock rolled) {
			return rolled.rotated(state, ShapeOrientation.yaw(rotation));
		}
		return state.hasProperty(FACING) ? state.setValue(FACING, rotation.rotate(state.getValue(FACING))) : state;
	}

	@Override
	protected BlockState mirror(BlockState state, Mirror mirror) {
		if (this instanceof FacingRollBlock rolled) {
			return rolled.mirrored(state, mirror);
		}
		return state.hasProperty(FACING) ? state.rotate(mirror.getRotation(state.getValue(FACING))) : state;
	}

	/** Délègue à {@link #useInGrid} côté serveur ; côté client, se contente de prédire le résultat. */
	@Override
	protected final InteractionResult useWithoutItem(BlockState state, Level level, BlockPos pos, Player player, BlockHitResult hitResult) {
		if (!(level instanceof ServerLevel serverLevel)) {
			return isInteractive(state) ? InteractionResult.SUCCESS : InteractionResult.PASS;
		}
		return useInGrid(StaticGridManager.get(serverLevel).contextAt(pos), state, pos, player, hitResult);
	}

	/**
	 * Vrai si un clic droit à main vide fait quelque chose : prédiction côté client dans le monde, et choix entre utiliser
	 * le bloc et utiliser l'objet tenu quand on vise ce bloc à bord d'un vaisseau ({@code ShipInteractionRules}).
	 */
	public boolean isInteractive(BlockState state) {
		return false;
	}

	/**
	 * Interaction à main vide, côté serveur, dans le repère de la grille.
	 *
	 * @param gridPos position du bloc dans la grille (monde ou locale au vaisseau)
	 */
	public InteractionResult useInGrid(GridContext context, BlockState state, BlockPos gridPos, Player player, BlockHitResult hitResult) {
		return InteractionResult.PASS;
	}
}
