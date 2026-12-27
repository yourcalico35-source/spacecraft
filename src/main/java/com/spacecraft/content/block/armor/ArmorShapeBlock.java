package com.spacecraft.content.block.armor;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.ConstructibleBehaviour;
import com.spacecraft.content.block.OrientedBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeGeometry;
import com.spacecraft.content.block.armor.shape.ShapeNormals;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.armor.shape.ShapeProfiles;
import com.spacecraft.content.block.armor.shape.ShapeSampling;
import com.spacecraft.content.block.armor.shape.ShapeVoxels;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.pressure.AirtightBlock;
import com.spacecraft.pressure.AirtightFace;
import com.spacecraft.ship.math.AxisRotation;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.pathfinder.PathComputationType;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Bloc d'armure de forme (ARMOR_SHAPES_DESIGN §5.2) : pente, coin, coin inversé, demi-bloc, pentes 2×1… en armure légère ou
 * lourde ; en vitre blindée, {@link WindowShapeBlock}. Constructible comme les autres blocs ({@link SEBlock} : palier, soudure, meulage). Une seule propriété
 * d'orientation pour toutes les formes, {@link #ORIENTATION} (24 valeurs, statique : {@code createBlockStateDefinition} est
 * appelé par le constructeur de {@code Block}, avant les champs) ; pose, rotation et miroir la ramènent au représentant
 * canonique de la forme. La géométrie vient de {@code content/block/armor/shape} : collision et contour en voxels de 1/8,
 * occlusion intérieure, masquage exact entre formes ({@link #skipRendering}), étanchéité des faces pleines.
 */
public class ArmorShapeBlock extends SEBlock implements AirtightBlock, OrientedBlock {
	public static final EnumProperty<ShapeOrientation> ORIENTATION = EnumProperty.create("orientation", ShapeOrientation.class);
	public static final MapCodec<ArmorShapeBlock> CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
		ArmorShape.CODEC.fieldOf("shape").forGetter(ArmorShapeBlock::shape),
		ArmorMaterial.CODEC.fieldOf("material").forGetter(ArmorShapeBlock::material),
		propertiesCodec()
	).apply(i, ArmorShapeBlock::new));

	private final ArmorShape shape;
	private final ArmorMaterial material;

	public ArmorShapeBlock(ArmorShape shape, ArmorMaterial material, Properties properties) {
		super(properties);
		this.shape = shape;
		this.material = material;
	}

	@Override
	protected MapCodec<? extends ArmorShapeBlock> codec() {
		return CODEC;
	}

	@Override
	protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
		super.createBlockStateDefinition(builder);
		builder.add(ORIENTATION);
	}

	public ArmorShape shape() {
		return shape;
	}

	public ArmorMaterial material() {
		return material;
	}

	public static ShapeOrientation orientation(BlockState state) {
		return state.getValue(ORIENTATION);
	}

	/** Géométrie exacte de l'état (repère du bloc). */
	public ShapeGeometry geometry(BlockState state) {
		return shape.geometry(orientation(state));
	}

	/** Même état à l'orientation canonique de sa forme ({@code /setblock} peut poser une orientation équivalente). */
	@Override
	public BlockState canonical(BlockState state) {
		ShapeOrientation orientation = orientation(state);
		ShapeOrientation canonical = shape.canonical(orientation);
		return canonical == orientation ? state : state.setValue(ORIENTATION, canonical);
	}

	@Override
	public ShapeOrientation orientationOf(BlockState state) {
		return orientation(state);
	}

	@Override
	public ShapeOrientation canonicalOrientation(ShapeOrientation orientation) {
		return shape.canonical(orientation);
	}

	/** Orientation (canonique) de la forme avec la base et le dos donnés. */
	@Override
	public BlockState oriented(BlockState state, ShapeOrientation orientation) {
		return state.setValue(ORIENTATION, shape.canonical(orientation));
	}

	/**
	 * Pose automatique (décision 2) : la base (face DOWN canonique) contre le support, opposée à la face cliquée ; le dos
	 * (face NORTH canonique) vers la première direction du regard d'un autre axe, la pente « s'éloigne » du joueur comme un
	 * escalier. {@code ShipPlaceContext} donne la face et le regard dans le repère local : la règle vaut à bord sans lire le
	 * monde.
	 */
	@Override
	public BlockState getStateForPlacement(BlockPlaceContext context) {
		return defaultBlockState().setValue(ORIENTATION, placementOrientation(shape, context.getClickedFace(), context.getNearestLookingDirections()));
	}

	/** Orientation canonique de la pose automatique, d'après la face cliquée et les directions du regard (de la plus proche). */
	public static ShapeOrientation placementOrientation(ArmorShape shape, Direction clickedFace, Direction[] looking) {
		Direction base = clickedFace.getOpposite();
		Direction back = null;
		for (Direction direction : looking) {
			if (direction.getAxis() != base.getAxis()) {
				back = direction;
				break;
			}
		}
		if (back == null) {
			back = base.getAxis() == Direction.Axis.Y ? Direction.NORTH : Direction.UP;
		}
		return shape.canonical(ShapeOrientation.fromBaseAndBack(base, back));
	}

	/** État tourné par une rotation axiale (désassemblage, fusion, plans), palier gardé, orientation canonique. */
	@Override
	public BlockState rotated(BlockState state, AxisRotation rotation) {
		return state.setValue(ORIENTATION, shape.canonical(orientation(state).then(rotation)));
	}

	@Override
	protected BlockState rotate(BlockState state, Rotation rotation) {
		return rotated(state, ShapeOrientation.yaw(rotation));
	}

	@Override
	protected BlockState mirror(BlockState state, Mirror mirror) {
		return state.setValue(ORIENTATION, shape.mirrored(orientation(state), mirror));
	}

	@Override
	protected VoxelShape getShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
		return ShapeVoxels.collision(shape, orientation(state));
	}

	@Override
	protected VoxelShape getCollisionShape(BlockState state, BlockGetter level, BlockPos pos, CollisionContext context) {
		return ShapeVoxels.collision(shape, orientation(state));
	}

	/** Voxels intérieurs (et plaques des faces pleines) ; vide au squelette et au palier partiel (textures ajourées). */
	@Override
	protected VoxelShape getOcclusionShape(BlockState state) {
		return ConstructibleBehaviour.occlusionShape(state, () -> ShapeVoxels.occlusion(shape, orientation(state)));
	}

	/**
	 * Cube plein : avec {@code clipWithInteractionOverride}, l'impact reste sur la vraie forme mais la face renvoyée est celle
	 * du cube par où le rayon entre (pose stable contre une face inclinée, au lieu de clignoter selon la marche touchée).
	 */
	@Override
	protected VoxelShape getInteractionShape(BlockState state, BlockGetter level, BlockPos pos) {
		return Shapes.block();
	}

	@Override
	protected boolean useShapeForLightOcclusion(BlockState state) {
		return true;
	}

	/**
	 * Comme les dalles et les escaliers : ni chemin à pied ni en vol à travers une forme (sa case n'est pas vide) ; dans l'eau
	 * seulement si l'état en contient (jamais : les formes ne sont pas immergeables).
	 */
	@Override
	protected boolean isPathfindable(BlockState state, PathComputationType type) {
		return type == PathComputationType.WATER && state.getFluidState().is(FluidTags.WATER);
	}

	/**
	 * Masquage exact par une forme opaque voisine (palier complet ou endommagé) : la face est cachée si le profil exact de la face
	 * voisine recouvre le sien. Une forme en vitre ne cache rien ici : l'armure derrière elle se voit au travers ; verre contre verre,
	 * {@link WindowShapeBlock#skipRendering}. Les autres cas suivent la règle vanilla sur les formes d'occlusion (sûre, prouvée par
	 * {@code ShapeCullingSoundnessTest}).
	 */
	@Override
	protected boolean skipRendering(BlockState state, BlockState adjacent, Direction direction) {
		if (adjacent.getBlock() instanceof ArmorShapeBlock other && !other.material.translucent() && BuildStage.isOperational(state)
			&& BuildStage.isOperational(adjacent)) {
			int mine = ShapeProfiles.profile(shape, orientation(state), direction);
			int theirs = ShapeProfiles.profile(other.shape, orientation(adjacent), direction.getOpposite());
			if (mine != ShapeProfiles.NONE && ShapeProfiles.covers(theirs, mine)) {
				return true;
			}
		}
		return super.skipRendering(state, adjacent, direction);
	}

	/** Faces étanches à elles seules : les faces pleines. */
	@Override
	public int airtightFaces(BlockState state) {
		return ShapeProfiles.fullFaceMask(shape, orientation(state));
	}

	/** Partie pleine exacte des autres faces (flanc d'une pente, tranche d'un demi-bloc) : elle ferme avec ce qui la complète. */
	@Override
	public @Nullable AirtightFace partialFace(BlockState state, Direction direction) {
		int profile = ShapeProfiles.profile(shape, orientation(state), direction);
		return profile == ShapeProfiles.NONE || profile == ShapeProfiles.FULL ? null : AirtightFace.of(ShapeProfiles.polygon(profile));
	}

	/** Profil exact de la face {@code direction} d'un état de forme, ou {@link ShapeProfiles#NONE} pour un autre bloc. */
	public static int profile(BlockState state, Direction direction) {
		return state.getBlock() instanceof ArmorShapeBlock block ? ShapeProfiles.profile(block.shape, orientation(state), direction) : ShapeProfiles.NONE;
	}

	/**
	 * Précalcule toutes les tables des formes (géométries orientées, voxels, profils, échantillons, normales) et journalise le
	 * temps pris (critère : ≤ 100 ms au démarrage). Appelé à l'initialisation du mod.
	 */
	public static void warmUp() {
		long start = System.nanoTime();
		int boxes = 0;
		for (ArmorShape shape : ArmorShape.values()) {
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				shape.geometry(orientation);
				boxes += ShapeVoxels.collision(shape, orientation).toAabbs().size();
				ShapeVoxels.occlusion(shape, orientation);
				ShapeSampling.samples(shape, orientation);
			}
		}
		int profiles = ShapeProfiles.count();
		int normals = ShapeNormals.count();
		SpaceCraft.LOGGER.info("Formes d'armure : {} formes, {} profils de face, {} normales inclinées, {} boîtes de collision, précalcul {} ms",
			ArmorShape.values().length, profiles, normals, boxes, String.format(java.util.Locale.ROOT, "%.1f", (System.nanoTime() - start) / 1.0e6));
	}
}
