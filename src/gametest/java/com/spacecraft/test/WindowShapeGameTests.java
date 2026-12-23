package com.spacecraft.test;

import com.spacecraft.blueprint.composition.BlockRole;
import com.spacecraft.blueprint.composition.BlockRoles;
import com.spacecraft.content.block.armor.ArmorMaterial;
import com.spacecraft.content.block.armor.ArmorShapeBlock;
import com.spacecraft.content.block.armor.WindowShapeBlock;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.armor.shape.ShapeProfiles;
import com.spacecraft.content.blockentity.SolarPanelBlockEntity;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.GridMembership;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomStatus;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.collision.HullSampler;
import com.spacecraft.ship.collision.HullSamples;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.solar.SolarExposure;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;

/**
 * Formes en vitre blindée ({@link WindowShapeBlock}) : ce qui les distingue des formes d'armure. Solidité et transparence de la
 * fenêtre, faces cachées (verre contre verre dans les deux sens, armure toujours dessinée derrière une vitre), pièce étanche, soleil
 * au travers, construction à l'outil, coque. Pose, rotations, plans, désassemblage, masses et composants : {@link ArmorShapeGameTests},
 * dont les parcours couvrent les trois matériaux.
 */
public class WindowShapeGameTests {
	private static final BlockPos ROOM_MIN = new BlockPos(1, 1, 1);
	private static final BlockPos ROOM_MAX = new BlockPos(5, 5, 5);
	private static final BlockPos ROOM_CENTER = new BlockPos(3, 3, 3);

	private static BlockState shape(ArmorMaterial material, ArmorShape shape, ShapeOrientation orientation) {
		ArmorShapeBlock block = (ArmorShapeBlock) ModBlocks.armorShape(material, shape);
		return block.oriented(block.defaultBlockState(), orientation);
	}

	private static BlockState stage(BlockState state, BuildStage stage) {
		return state.setValue(BuildStage.PROPERTY, stage);
	}

	// --- Propriétés ---------------------------------------------------------------------------------

	/** Identifiants, solidité, tags et rôle de la fenêtre ; ni occlusion, ni ombre, ni vue bouchée, à tous les paliers. */
	@GameTest(maxTicks = 20)
	public void windowShapesBehaveLikeTheWindowBlock(GameTestHelper helper) {
		Block cube = ModBlocks.WINDOW_BLOCK;
		BlockPos pos = helper.absolutePos(BlockPos.ZERO);
		for (ArmorShape shape : ArmorShape.values()) {
			Block block = ModBlocks.armorShape(ArmorMaterial.WINDOW, shape);
			helper.assertTrue(block instanceof WindowShapeBlock, block + " : classe " + block.getClass());
			var id = BuiltInRegistries.BLOCK.getKey(block);
			helper.assertValueEqual(id.toString(), "spacecraft:window_" + shape.id(), "identifiant");
			helper.assertValueEqual(BlockRoles.of(id), BlockRole.ARMOR, block + " : rôle");
			helper.assertValueEqual(block.getExplosionResistance(), cube.getExplosionResistance(), block + " : résistance");
			helper.assertTrue(block.getLootTable().isEmpty(), block + " a une table de butin");
			for (BlockState state : block.getStateDefinition().getPossibleStates()) {
				helper.assertValueEqual(state.getDestroySpeed(helper.getLevel(), pos), cube.defaultBlockState().getDestroySpeed(helper.getLevel(), pos),
					state + " : dureté");
				helper.assertValueEqual(state.getSoundType(), cube.defaultBlockState().getSoundType(), state + " : son");
				helper.assertTrue(state.is(BlockTags.MINEABLE_WITH_PICKAXE) && !state.is(BlockTags.NEEDS_STONE_TOOL) && !state.is(BlockTags.NEEDS_IRON_TOOL),
					state + " : outils de la fenêtre");
				helper.assertTrue(state.is(GridMembership.GRID_MEMBER), state + " hors des grilles");
				helper.assertTrue(!state.canOcclude() && state.getOcclusionShape().isEmpty(), state + " occulte");
				helper.assertTrue(state.getLightDampening() == 0 && state.propagatesSkylightDown(), state + " retient la lumière");
				helper.assertValueEqual(state.getShadeBrightness(helper.getLevel(), pos), 1.0F, state + " : ombre");
				helper.assertTrue(state.getVisualShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO, CollisionContext.empty()).isEmpty(), state + " bouche la vue");
				helper.assertTrue(!state.isViewBlocking(helper.getLevel(), pos) && !state.isSuffocating(helper.getLevel(), pos)
					&& !state.isRedstoneConductor(helper.getLevel(), pos), state + " : étouffe, bouche la vue ou conduit");
				helper.assertTrue(!state.getCollisionShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).isEmpty(), state + " sans collision");
			}
		}
		helper.succeed();
	}

	// --- Faces cachées ------------------------------------------------------------------------------

	private static boolean glass(BlockState state) {
		return WindowShapeBlock.isGlass(state);
	}

	/** Profil exact d'une face : celui de la forme, plein pour un cube. */
	private static int profile(BlockState state, Direction direction) {
		return state.getBlock() instanceof ArmorShapeBlock ? ArmorShapeBlock.profile(state, direction) : ShapeProfiles.FULL;
	}

	/** Le cube et toutes les formes d'un matériau, dans toutes leurs orientations distinctes, complets. */
	private static List<BlockState> states(ArmorMaterial material) {
		List<BlockState> states = new ArrayList<>();
		states.add(ModBlocks.armorBlock(material).defaultBlockState());
		for (ArmorShape shape : ArmorShape.values()) {
			for (ShapeOrientation orientation : shape.canonicalOrientations()) {
				states.add(shape(material, shape, orientation));
			}
		}
		return states;
	}

	/**
	 * Vraie règle du jeu ({@code Block.shouldRenderFace}) pour toutes les paires (cube ou forme, orientation, face) où l'un des deux
	 * est en verre. Une face est cachée si, et seulement si, la face d'en face la couvre et ne la laisse pas voir : voisin en armure,
	 * ou verre contre verre. Une armure derrière une vitre est donc toujours dessinée, et le joint entre deux vitres jamais en trop.
	 */
	@GameTest(maxTicks = 40)
	public void glassFacesAreHiddenOnlyWhenCovered(GameTestHelper helper) {
		List<BlockState> glass = states(ArmorMaterial.WINDOW);
		List<BlockState> armor = states(ArmorMaterial.LIGHT);
		int glassHidden = compare(helper, glass, glass);
		int behindArmor = compare(helper, glass, armor);
		int armorHidden = compare(helper, armor, glass);
		helper.assertTrue(glassHidden > 0 && behindArmor > 0, "aucune face cachée : " + glassHidden + ", " + behindArmor);
		helper.assertValueEqual(armorHidden, 0, "faces d'armure cachées par une vitre");
		helper.succeed();
	}

	/** Compare le jeu à la règle attendue pour toutes les paires ; renvoie le nombre de faces cachées. */
	private static int compare(GameTestHelper helper, List<BlockState> selves, List<BlockState> neighbors) {
		int hidden = 0;
		for (BlockState self : selves) {
			for (BlockState neighbor : neighbors) {
				for (Direction direction : Direction.values()) {
					int mine = profile(self, direction);
					if (mine == ShapeProfiles.NONE) {
						continue;
					}
					boolean covered = ShapeProfiles.covers(profile(neighbor, direction.getOpposite()), mine);
					boolean expected = covered && (!glass(neighbor) || glass(self));
					boolean actual = !Block.shouldRenderFace(self, neighbor, direction);
					if (actual != expected) {
						throw helper.assertionException("face " + direction + " de " + self + " contre " + neighbor + " : " + (actual ? "cachée" : "dessinée")
							+ ", l'inverse attendu");
					}
					hidden += actual ? 1 : 0;
				}
			}
		}
		return hidden;
	}

	/**
	 * Tous les paliers, pour le cube et la pente : une vitre en construction ou abîmée ne cache rien et n'est jamais cachée par une
	 * autre vitre (règle du cube) ; une armure n'est cachée par aucune vitre ; un squelette ou un bloc partiel ne cache rien.
	 */
	@GameTest(maxTicks = 20)
	public void unfinishedGlassHidesNothing(GameTestHelper helper) {
		List<BlockState> glass = new ArrayList<>(List.of(ModBlocks.WINDOW_BLOCK.defaultBlockState()));
		List<BlockState> armor = new ArrayList<>(List.of(ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState()));
		for (ShapeOrientation orientation : ArmorShape.SLOPE_1X1.canonicalOrientations()) {
			glass.add(shape(ArmorMaterial.WINDOW, ArmorShape.SLOPE_1X1, orientation));
			armor.add(shape(ArmorMaterial.HEAVY, ArmorShape.SLOPE_1X1, orientation));
		}
		List<BlockState> all = new ArrayList<>(glass);
		all.addAll(armor);
		int hidden = 0;
		for (BlockState a : all) {
			for (BlockState b : all) {
				if (!glass(a) && !glass(b)) {
					continue;
				}
				for (BuildStage mine : BuildStage.values()) {
					for (BuildStage theirs : BuildStage.values()) {
						BlockState self = stage(a, mine);
						BlockState neighbor = stage(b, theirs);
						for (Direction direction : Direction.values()) {
							if (profile(self, direction) == ShapeProfiles.NONE || Block.shouldRenderFace(self, neighbor, direction)) {
								continue;
							}
							hidden++;
							boolean covered = ShapeProfiles.covers(profile(neighbor, direction.getOpposite()), profile(self, direction));
							boolean allowed = glass(neighbor) ? glass(self) && mine == BuildStage.COMPLETE && theirs == BuildStage.COMPLETE
								: BuildStage.isOperational(neighbor);
							helper.assertTrue(covered && allowed, "face " + direction + " de " + self + " cachée par " + neighbor);
						}
					}
				}
			}
		}
		helper.assertTrue(hidden > 0, "aucune face cachée");
		helper.succeed();
	}

	// --- Étanchéité ---------------------------------------------------------------------------------

	/** Pièce tout en vitre, dont la paroi est est faite de pentes en vitre, une face pleine vers l'intérieur (ouest). */
	private static void glassRoom(GameTestHelper helper) {
		PressureTests.shell(helper, ROOM_MIN, ROOM_MAX, ModBlocks.WINDOW_BLOCK);
		BlockState slope = shape(ArmorMaterial.WINDOW, ArmorShape.SLOPE_1X1, ShapeOrientation.fromBaseAndBack(Direction.DOWN, Direction.WEST));
		for (int y = ROOM_MIN.getY() + 1; y < ROOM_MAX.getY(); y++) {
			for (int z = ROOM_MIN.getZ() + 1; z < ROOM_MAX.getZ(); z++) {
				helper.setBlock(new BlockPos(ROOM_MAX.getX(), y, z), slope);
			}
		}
	}

	/** Les faces pleines d'une forme en vitre ferment une pièce comme celles d'une forme d'armure. */
	@GameTest(skyAccess = true)
	public void fullFacesOfGlassShapesSealARoom(GameTestHelper helper) {
		glassRoom(helper);
		Room room = PressureTests.compute(helper, ROOM_CENTER);
		helper.assertTrue(room != null && room.status() == RoomStatus.SEALED, "paroi de pentes en vitre non étanche : " + room);
		helper.assertValueEqual(room.volume(), 27, "volume");
		helper.succeed();
	}

	/** Un coin en vitre (aucune face pleine) à la place d'une pente laisse fuir, comme un coin d'armure ; la pente remise, la pièce tient. */
	@GameTest(skyAccess = true, maxTicks = 60)
	public void glassCornerLeaksAndPartialGlassToo(GameTestHelper helper) {
		glassRoom(helper);
		PressureTests.compute(helper, ROOM_CENTER);
		BlockPos wall = new BlockPos(ROOM_MAX.getX(), 3, 3);
		BlockState slope = helper.getBlockState(wall);
		helper.setBlock(wall, shape(ArmorMaterial.WINDOW, ArmorShape.CORNER, ShapeOrientation.NORTH_UP));
		helper.startSequence()
			.thenWaitUntil(() -> status(helper, RoomStatus.LEAKING, "un coin en vitre bouche la paroi"))
			.thenExecute(() -> helper.setBlock(wall, slope))
			.thenWaitUntil(() -> status(helper, RoomStatus.SEALED, "pente en vitre complète pas encore étanche"))
			.thenExecute(() -> helper.setBlock(wall, stage(slope, BuildStage.PARTIAL)))
			.thenWaitUntil(() -> status(helper, RoomStatus.LEAKING, "pente en vitre partielle encore étanche"))
			.thenSucceed();
	}

	private static void status(GameTestHelper helper, RoomStatus expected, String message) {
		Room room = PressureTests.roomAt(helper, ROOM_CENTER);
		helper.assertTrue(room != null && room.status() == expected, message + " : " + room);
	}

	// --- Soleil ---------------------------------------------------------------------------------------

	/**
	 * Overworld, soleil imposé : un panneau couvert par chacune des 12 formes en vitre, une face pleine contre le ciel quand la forme en
	 * a une, produit autant qu'à découvert ; sous une pente d'armure posée pareil, moins. À bord : le rayon de l'ombre propre passe à
	 * travers les formes en vitre et s'arrête sur un cube d'armure.
	 */
	@GameTest(environment = "spacecraft-test:solar_forced", skyAccess = true, maxTicks = 200)
	public void sunShinesThroughGlassShapes(GameTestHelper helper) {
		ShapeOrientation hanging = ShapeOrientation.fromBaseAndBack(Direction.UP, Direction.EAST);
		Map<BlockPos, ArmorShape> covered = new LinkedHashMap<>();
		BlockPos open = new BlockPos(6, 1, 6);
		BlockPos shaded = new BlockPos(4, 1, 6);
		for (ArmorShape shape : ArmorShape.values()) {
			int i = shape.ordinal();
			covered.put(new BlockPos(i % 4 * 2, 1, i / 4 * 2), shape);
		}
		for (Map.Entry<BlockPos, ArmorShape> entry : covered.entrySet()) {
			helper.setBlock(entry.getKey(), ModBlocks.SOLAR_PANEL);
			helper.setBlock(entry.getKey().above(), shape(ArmorMaterial.WINDOW, entry.getValue(), hanging));
		}
		helper.setBlock(open, ModBlocks.SOLAR_PANEL);
		helper.setBlock(shaded, ModBlocks.SOLAR_PANEL);
		helper.setBlock(shaded.above(), shape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1, hanging));

		BlockPos panel = BlockPos.ZERO;
		Vec3 origin = Vec3.atCenterOf(panel).add(0.0, 0.51, 0.0);
		for (ArmorShape shape : ArmorShape.values()) {
			for (ShapeOrientation orientation : shape.canonicalOrientations()) {
				ShipBlockStorage storage = new ShipBlockStorage();
				storage.setBlockState(panel, ModBlocks.SOLAR_PANEL.defaultBlockState());
				storage.setBlockState(panel.above(), shape(ArmorMaterial.WINDOW, shape, orientation));
				helper.assertTrue(SolarExposure.localRayClear(storage, origin, new Vec3(0.0, 1.0, 0.0)), shape + " " + orientation + " : ombre à bord");
				storage.setBlockState(panel.above(2), TopologyTests.armor());
				helper.assertTrue(!SolarExposure.localRayClear(storage, origin, new Vec3(0.0, 1.0, 0.0)), "un cube d'armure n'arrête plus le soleil");
			}
		}
		helper.succeedWhen(() -> {
			double full = exposure(helper, open);
			helper.assertTrue(full > 0.05, "panneau à découvert dans le noir : " + full);
			double shade = exposure(helper, shaded);
			helper.assertTrue(shade < full - 1.0e-3, "sous une pente d'armure, autant qu'à découvert : " + shade);
			for (Map.Entry<BlockPos, ArmorShape> entry : covered.entrySet()) {
				double value = exposure(helper, entry.getKey());
				helper.assertTrue(Math.abs(value - full) < 1.0e-6, "sous " + entry.getValue() + " en vitre : " + value + " au lieu de " + full);
			}
		});
	}

	private static double exposure(GameTestHelper helper, BlockPos pos) {
		return helper.getBlockEntity(pos, SolarPanelBlockEntity.class).exposure();
	}

	// --- Construction et coque ------------------------------------------------------------------------

	/** Pente en vitre posée à l'outil (une poutrelle), soudée (un verre pare-balles), puis meulée : tout est rendu. */
	@GameTest
	public void glassSlopeIsBuiltAndGroundWithTheTools(GameTestHelper helper) {
		BlockPos base = new BlockPos(2, 1, 2);
		BlockPos target = base.above();
		helper.setBlock(base, Blocks.STONE);
		Block slope = ModBlocks.armorShape(ArmorMaterial.WINDOW, ArmorShape.SLOPE_1X1);
		ShapeOrientation forced = ArmorShape.SLOPE_1X1.canonical(ShapeOrientation.UP_EAST);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(5, 1, 5));
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			helper.assertTrue(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(slope),
				ConstructionSelectPayload.AUTO, (byte) forced.ordinal()), "sélection refusée");
			ConstructionTests.give(player, ModItems.GIRDER, 1);
			ConstructionTests.give(player, ModItems.BULLETPROOF_GLASS, 1);
			BlockPos absoluteBase = helper.absolutePos(base);
			player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND,
				new BlockHitResult(Vec3.atCenterOf(absoluteBase).add(0.0, 0.5, 0.0), Direction.UP, absoluteBase, false)));
			helper.assertBlockPresent(slope, target);
			helper.assertValueEqual(ArmorShapeBlock.orientation(helper.getBlockState(target)), forced, "orientation imposée");
			helper.assertValueEqual(BuildStage.of(helper.getBlockState(target)), BuildStage.FRAME, "squelette");
			helper.assertValueEqual(ConstructionTests.count(player, ModItems.GIRDER), 0, "poutrelle posée");
			GridContext context = ConstructionTests.context(helper, target);
			PlayerComponentSource source = new PlayerComponentSource(player);
			ConstructionTests.weld(context, helper.absolutePos(target), source, 400);
			helper.assertValueEqual(BuildStage.of(helper.getBlockState(target)), BuildStage.COMPLETE, "soudée");
			helper.assertValueEqual(ConstructionTests.count(player, ModItems.BULLETPROOF_GLASS), 0, "verre pris");
			ConstructionTests.grind(context, helper.absolutePos(target), source, player, 2000);
			helper.assertBlockNotPresent(slope, target);
			helper.assertValueEqual(ConstructionTests.count(player, ModItems.GIRDER), 1, "poutrelle rendue");
			helper.assertValueEqual(ConstructionTests.count(player, ModItems.BULLETPROOF_GLASS), 1, "verre rendu");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/** Coque d'un vaisseau : une forme en vitre donne exactement les échantillons de la même forme en armure. */
	@GameTest(maxTicks = 20)
	public void glassShapesHaveTheHullOfArmorShapes(GameTestHelper helper) {
		for (ArmorShape shape : ArmorShape.values()) {
			List<String> glass = hull(ArmorMaterial.WINDOW, shape);
			helper.assertTrue(!glass.isEmpty(), shape + " sans coque");
			helper.assertValueEqual(glass, hull(ArmorMaterial.LIGHT, shape), shape + " : échantillons de coque");
		}
		helper.succeed();
	}

	/** Échantillons d'une forme posée à côté d'un cube du même matériau. */
	private static List<String> hull(ArmorMaterial material, ArmorShape shape) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, shape(material, shape, ShapeOrientation.NORTH_UP));
		storage.setBlockState(BlockPos.ZERO.north(), ModBlocks.armorBlock(material).defaultBlockState());
		HullSamples samples = HullSampler.sample(storage);
		List<String> points = new ArrayList<>();
		for (int i = 0; i < samples.size(); i++) {
			points.add(samples.x(i) + "," + samples.y(i) + "," + samples.z(i));
		}
		points.sort(null);
		return points;
	}
}
