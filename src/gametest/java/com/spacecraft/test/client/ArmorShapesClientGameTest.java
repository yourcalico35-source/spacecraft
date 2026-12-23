package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.construction.ConstructionPaletteScreen;
import com.spacecraft.client.render.armor.ArmorShapeGeometry;
import com.spacecraft.client.render.ship.ShipMesh;
import com.spacecraft.client.render.ship.ShipSectionMesh;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.content.block.armor.ArmorMaterial;
import com.spacecraft.content.block.armor.ArmorShapeBlock;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeGeometry;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.armor.shape.ShapeProfiles;
import com.spacecraft.content.block.armor.shape.ShapeQuads;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Quaterniond;
import org.joml.Vector3fc;

/**
 * Formes d'armure, lot 1, côté client (ARMOR_SHAPES_DESIGN §8 et §9), captures dans {@code build/run/clientGameTest/screenshots} :
 * <ol>
 *   <li>parité des modèles : pour chaque état de chaque forme, les quads cuits (sommets et faces éliminées) sont ceux de la
 *       géométrie partagée tournée (1e-5) ;</li>
 *   <li>nuancier des formes (debout, couchées, retournées), avec et sans lumière lissée ;</li>
 *   <li>boîte chanfreinée 4 × 3 × 3 (arêtes en pentes, sommets en coins, pied des arêtes verticales en coins inversés) ;</li>
 *   <li>rampes 1×1 et 2×1, proue de vaisseau et toit à quatre pans ;</li>
 *   <li>paliers partiel, endommagé et squelette ; contour exact dans le monde ; aperçu fantôme orienté ; palette dépliée ;</li>
 *   <li>la boîte en vaisseau : immobile, tournée de 30° puis 45°, contour à bord, nombre de quads = valeur attendue
 *       (masquage complet entre formes) ;</li>
 *   <li>coût du maillage : 5 000 blocs dont 40 % de formes contre le même vaisseau en cubes (≤ 1,3×).</li>
 * </ol>
 */
public class ArmorShapesClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	private static final int BOX_X = 20;
	private static final int SHIP_X = 120;
	/**
	 * Quads attendus de la boîte chanfreinée en vaisseau (comptés par {@link #expectedQuads} : faces partagées toutes masquées).
	 * Fixé ici pour qu'un changement de géométrie ou de masquage se voie.
	 */
	private static final int CHAMFERED_BOX_QUADS = 52;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode spectator @a");
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));

			modelParity(context);
			swatches(context, world, server);
			chamferedBox(context, world, server);
			assemblies(context, world, server);
			stages(context, world, server);
			outlineGhostAndPalette(context, world, server);
			ship(context, world, server);
			meshCost(context, world, server);
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> {
				HudVisibility.hide(minecraft, false);
				minecraft.options.ambientOcclusion().set(true);
			});
		}
	}

	// --- Parité modèle et géométrie ----------------------------------------------------------------------

	/** Quads cuits de chaque état (1 152 par matériau) = quads de la géométrie tournée, faces posées éliminées vers leur face du cube. */
	private static void modelParity(ClientGameTestContext context) {
		String report = context.computeOnClient(minecraft -> {
			int states = 0;
			int quads = 0;
			for (Block block : ModBlocks.ARMOR_SHAPES) {
				ArmorShapeBlock shapeBlock = (ArmorShapeBlock) block;
				for (BlockState state : block.getStateDefinition().getPossibleStates()) {
					BlockStateModel model = minecraft.getModelManager().getBlockStateModelSet().get(state);
					List<BlockStateModelPart> parts = new ArrayList<>();
					model.collectParts(RandomSource.create(0L), parts);
					Map<Direction, List<double[][]>> expected = expectedQuadsByFace(shapeBlock.shape(), ArmorShapeBlock.orientation(state));
					for (Direction cull : cullFaces()) {
						List<double[][]> want = expected.getOrDefault(cull, List.of());
						List<double[][]> got = new ArrayList<>();
						for (BlockStateModelPart part : parts) {
							for (BakedQuad quad : part.getQuads(cull)) {
								double[][] q = new double[4][];
								for (int i = 0; i < 4; i++) {
									Vector3fc p = quad.position(i);
									q[i] = new double[] {p.x(), p.y(), p.z()};
								}
								got.add(q);
							}
						}
						if (!sameQuads(want, got)) {
							throw new AssertionError("modèle de " + state + " : quads " + (cull == null ? "non éliminés" : "de la face " + cull)
								+ " différents de la géométrie (" + got.size() + " cuits, " + want.size() + " attendus)");
						}
						quads += got.size();
					}
					states++;
				}
			}
			return states + " états, " + quads + " quads comparés";
		});
		SpaceCraft.LOGGER.info("[ArmorShapesTest] parité modèle/géométrie : {}", report);
	}

	private static Direction[] cullFaces() {
		Direction[] faces = Arrays.copyOf(Direction.values(), 7);
		faces[6] = null;
		return faces;
	}

	/** Quads attendus, rangés par face éliminée (null : non éliminés). */
	private static Map<Direction, List<double[][]>> expectedQuadsByFace(ArmorShape shape, ShapeOrientation orientation) {
		Map<Direction, List<double[][]>> result = new HashMap<>();
		for (ShapeGeometry.Face face : shape.geometry(orientation).faces()) {
			result.computeIfAbsent(face.boundary(), key -> new ArrayList<>()).addAll(ShapeQuads.quads(face.vertices(), face.nearestDirection()));
		}
		List<double[][]> all = new ArrayList<>();
		result.values().forEach(all::addAll);
		if (all.size() != ArmorShapeGeometry.quads(shape, orientation).size()) {
			throw new AssertionError("découpage incohérent pour " + shape + " " + orientation);
		}
		return result;
	}

	/** Mêmes quads (sommets dans le même ordre, 1e-5), en multiensemble. */
	private static boolean sameQuads(List<double[][]> want, List<double[][]> got) {
		if (want.size() != got.size()) {
			return false;
		}
		boolean[] used = new boolean[got.size()];
		for (double[][] w : want) {
			boolean found = false;
			for (int j = 0; j < got.size() && !found; j++) {
				if (!used[j] && sameQuad(w, got.get(j))) {
					used[j] = true;
					found = true;
				}
			}
			if (!found) {
				return false;
			}
		}
		return true;
	}

	private static boolean sameQuad(double[][] a, double[][] b) {
		for (int i = 0; i < 4; i++) {
			for (int k = 0; k < 3; k++) {
				if (Math.abs(a[i][k] - b[i][k]) > 1.0e-5) {
					return false;
				}
			}
		}
		return true;
	}

	// --- Scènes du monde -------------------------------------------------------------------------------

	static BlockState shape(ArmorMaterial material, ArmorShape shape, ShapeOrientation orientation) {
		ArmorShapeBlock block = (ArmorShapeBlock) ModBlocks.armorShape(material, shape);
		return block.oriented(block.defaultBlockState(), orientation);
	}

	/** Orientation dont les faces pleines sont exactement celles données (pente, demi-bloc…). */
	static ShapeOrientation withFullFaces(ArmorShape shape, Direction... full) {
		int mask = 0;
		for (Direction direction : full) {
			mask |= 1 << direction.get3DDataValue();
		}
		for (ShapeOrientation orientation : shape.canonicalOrientations()) {
			if (ShapeProfiles.fullFaceMask(shape, orientation) == mask) {
				return orientation;
			}
		}
		throw new IllegalArgumentException("aucune orientation de " + shape + " avec les faces pleines " + Arrays.toString(full));
	}

	/** Orientation posée sur sa base (seule face pleine : le bas) qui contient le point donné (coin incliné : sommet de ce côté). */
	private static ShapeOrientation upright(ArmorShape shape, double x, double y, double z) {
		ShapeOrientation found = null;
		for (ShapeOrientation orientation : shape.canonicalOrientations()) {
			if (ShapeProfiles.fullFaceMask(shape, orientation) == 1 << Direction.DOWN.get3DDataValue() && shape.geometry(orientation).contains(x, y, z, 0.0)) {
				if (found != null) {
					throw new IllegalArgumentException("orientation posée de " + shape + " ambiguë autour de " + x + "," + y + "," + z);
				}
				found = orientation;
			}
		}
		if (found == null) {
			throw new IllegalArgumentException("aucune orientation posée de " + shape + " ne contient " + x + "," + y + "," + z);
		}
		return found;
	}

	/** Orientation dont la géométrie contient (ou non) le point donné, en coordonnées du bloc. */
	static ShapeOrientation containing(ArmorShape shape, double x, double y, double z, boolean inside) {
		for (ShapeOrientation orientation : shape.canonicalOrientations()) {
			if (shape.geometry(orientation).contains(x, y, z, 0.0) == inside) {
				boolean unique = true;
				for (ShapeOrientation other : shape.canonicalOrientations()) {
					if (other != orientation && shape.geometry(other).contains(x, y, z, 0.0) == inside) {
						unique = false;
						break;
					}
				}
				if (unique) {
					return orientation;
				}
			}
		}
		throw new IllegalArgumentException("orientation de " + shape + " ambiguë autour de " + x + "," + y + "," + z);
	}

	static void set(TestServerContext server, Map<BlockPos, BlockState> blocks) {
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			for (Map.Entry<BlockPos, BlockState> entry : blocks.entrySet()) {
				level.setBlock(entry.getKey(), entry.getValue(), 3);
			}
		});
	}

	static void view(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, double x, double y, double z,
		double tx, double ty, double tz) {
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f facing %.2f %.2f %.2f", x, y, z, tx, ty, tz));
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		context.waitTicks(2);
	}

	/**
	 * Capture : 1280 × 720 dans le rendu vanilla (formes lisibles) ; avec Sodium, capture de l'image normale ({@link Shots}). Le
	 * maillage des vaisseaux doit être à jour.
	 */
	static void shot(ClientGameTestContext context, String name) {
		if (net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("sodium")) {
			Shots.take(context, name);
			return;
		}
		ShipMeshes.awaitSettled(context, 20);
		context.takeScreenshot(net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions.of(name).withSize(1280, 720));
	}

	/**
	 * Place l'œil du joueur en {@code (x, y, z)} et le fait regarder le point donné (réglage du client : le réticule vise ce
	 * point), chat effacé.
	 */
	static void aim(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, double x, double y, double z,
		double tx, double ty, double tz) {
		server.runCommand(String.format(Locale.ROOT, "tp @a %.3f %.3f %.3f", x, y - 1.62, z));
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		context.runOnClient(minecraft -> {
			net.minecraft.world.phys.Vec3 eye = minecraft.player.getEyePosition();
			double dx = tx - eye.x, dy = ty - eye.y, dz = tz - eye.z;
			float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
			float pitch = (float) Math.toDegrees(-Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
			minecraft.player.setYRot(yaw);
			minecraft.player.setXRot(pitch);
			minecraft.player.yRotO = yaw;
			minecraft.player.xRotO = pitch;
			minecraft.gui.hud.getChat().clearMessages(false);
		});
		context.waitTicks(3);
	}

	/** Lumière lissée activée ou non (les sections sont refaites). */
	private static void smoothLighting(ClientGameTestContext context, TestSingleplayerContext world, boolean on) {
		context.runOnClient(minecraft -> minecraft.options.ambientOcclusion().set(on));
		context.waitTicks(3);
		world.getConnection().waitForChunksRender();
		context.waitTicks(3);
	}

	/** Nuancier : les six formes en légère debout, en lourde couchées (base à l'est), en légère retournées. */
	private static void swatches(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Map<BlockPos, BlockState> blocks = new HashMap<>();
		ArmorShape[] shapes = ArmorShape.values();
		for (int i = 0; i < shapes.length; i++) {
			ArmorShape s = shapes[i];
			// Lot 1 en rangées z = 0, 2, 4 ; lot 2 en rangées z = 7, 9, 11.
			int x = (i % 6) * 2;
			int z0 = i < 6 ? 0 : 7;
			blocks.put(new BlockPos(x, FLOOR_Y, z0), shape(ArmorMaterial.LIGHT, s, ShapeOrientation.NORTH_UP));
			blocks.put(new BlockPos(x, FLOOR_Y, z0 + 2), shape(ArmorMaterial.HEAVY, s, s.canonical(ShapeOrientation.fromBaseAndBack(Direction.EAST,
				Direction.NORTH))));
			blocks.put(new BlockPos(x, FLOOR_Y, z0 + 4), shape(ArmorMaterial.LIGHT, s, s.canonical(ShapeOrientation.fromBaseAndBack(Direction.UP,
				Direction.SOUTH))));
		}
		view(context, world, server, 5.5, FLOOR_Y + 3.5, 10.5, 5.5, FLOOR_Y, 2.5);
		set(server, blocks);
		view(context, world, server, 5.5, FLOOR_Y + 3.5, 10.5, 5.5, FLOOR_Y, 2.5);
		shot(context, "armor_01_nuancier");
		view(context, world, server, 5.5, FLOOR_Y + 3.0, -5.5, 5.5, FLOOR_Y, 3.0);
		shot(context, "armor_02_nuancier_dos");
		view(context, world, server, 5.5, FLOOR_Y + 3.5, 17.5, 5.5, FLOOR_Y, 9.5);
		shot(context, "armor_02b_nuancier_lot2");
		view(context, world, server, 12.5, FLOOR_Y + 2.5, 15.5, 6.0, FLOOR_Y, 8.5);
		shot(context, "armor_02c_nuancier_lot2_biais");
		smoothLighting(context, world, false);
		view(context, world, server, 5.5, FLOOR_Y + 3.5, 10.5, 5.5, FLOOR_Y, 2.5);
		shot(context, "armor_03_nuancier_sans_lumiere_lissee");
		smoothLighting(context, world, true);
	}

	/**
	 * Boîte chanfreinée 4 × 3 × 3 posée en {@code origin} : pied carré dont les quatre sommets sont des coins inversés (le pan
	 * coupé des arêtes verticales rejoint le pied), arêtes verticales en pentes, arêtes du dessus en pentes, sommets du dessus en
	 * coins, le reste en cubes.
	 */
	static Map<BlockPos, BlockState> chamferedBox(BlockPos origin, ArmorMaterial material) {
		Map<BlockPos, BlockState> blocks = new HashMap<>();
		Block cube = ModBlocks.armorBlock(material);
		int sx = 4, sy = 3, sz = 3;
		for (int x = 0; x < sx; x++) {
			for (int y = 0; y < sy; y++) {
				for (int z = 0; z < sz; z++) {
					boolean edgeX = x == 0 || x == sx - 1;
					boolean edgeZ = z == 0 || z == sz - 1;
					boolean top = y == sy - 1;
					Direction outX = x == 0 ? Direction.WEST : Direction.EAST;
					Direction outZ = z == 0 ? Direction.NORTH : Direction.SOUTH;
					BlockState state;
					if (edgeX && edgeZ && y == 0) {
						// Coin inversé : il manque le coin haut-extérieur, son pan rejoint la pente verticale au-dessus.
						double px = x == 0 ? 0.05 : 0.95;
						double pz = z == 0 ? 0.05 : 0.95;
						state = shape(material, ArmorShape.INV_CORNER, containing(ArmorShape.INV_CORNER, px, 0.95, pz, false));
					} else if (edgeX && edgeZ && top) {
						double px = x == 0 ? 0.9 : 0.1;
						double pz = z == 0 ? 0.9 : 0.1;
						state = shape(material, ArmorShape.CORNER, containing(ArmorShape.CORNER, px, 0.1, pz, true));
					} else if (edgeX && edgeZ) {
						state = shape(material, ArmorShape.SLOPE_1X1, withFullFaces(ArmorShape.SLOPE_1X1, outX.getOpposite(), outZ.getOpposite()));
					} else if (top && edgeX) {
						state = shape(material, ArmorShape.SLOPE_1X1, withFullFaces(ArmorShape.SLOPE_1X1, Direction.DOWN, outX.getOpposite()));
					} else if (top && edgeZ) {
						state = shape(material, ArmorShape.SLOPE_1X1, withFullFaces(ArmorShape.SLOPE_1X1, Direction.DOWN, outZ.getOpposite()));
					} else {
						state = cube.defaultBlockState();
					}
					blocks.put(origin.offset(x, y, z), state);
				}
			}
		}
		return blocks;
	}

	private static void chamferedBox(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		view(context, world, server, BOX_X + 7.0, FLOOR_Y + 3.5, 8.5, BOX_X + 4.5, FLOOR_Y + 1.0, 1.5);
		set(server, chamferedBox(new BlockPos(BOX_X, FLOOR_Y, 0), ArmorMaterial.LIGHT));
		set(server, chamferedBox(new BlockPos(BOX_X + 6, FLOOR_Y, 0), ArmorMaterial.HEAVY));
		view(context, world, server, BOX_X + 7.0, FLOOR_Y + 3.5, 8.5, BOX_X + 4.5, FLOOR_Y + 1.0, 1.5);
		shot(context, "armor_04_boites_chanfreinees");
		view(context, world, server, BOX_X + 5.5, FLOOR_Y + 2.5, 4.5, BOX_X + 2.0, FLOOR_Y + 1.0, 1.5);
		shot(context, "armor_05_boite_legere_pres");
		view(context, world, server, BOX_X - 3.0, FLOOR_Y + 4.0, -3.5, BOX_X + 2.0, FLOOR_Y + 1.0, 1.5);
		shot(context, "armor_06_boite_dos");
		smoothLighting(context, world, false);
		view(context, world, server, BOX_X + 7.0, FLOOR_Y + 3.5, 8.5, BOX_X + 4.5, FLOOR_Y + 1.0, 1.5);
		shot(context, "armor_07_boites_sans_lumiere_lissee");
		smoothLighting(context, world, true);
	}

	/** Rampes 1×1 et 2×1, proue de vaisseau (vers le nord) et toit à quatre pans sur un socle. */
	private static void assemblies(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Map<BlockPos, BlockState> blocks = new HashMap<>();
		int x0 = 40;
		// Rampe 1×1 montant vers le nord (z décroissant) sur trois niveaux, et rampe 2×1 à côté.
		BlockState slope = shape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1, ShapeOrientation.NORTH_UP);
		BlockState base = shape(ArmorMaterial.HEAVY, ArmorShape.SLOPE_2X1_BASE, ShapeOrientation.NORTH_UP);
		BlockState tip = shape(ArmorMaterial.HEAVY, ArmorShape.SLOPE_2X1_TIP, ShapeOrientation.NORTH_UP);
		Block light = ModBlocks.LIGHT_ARMOR_BLOCK;
		Block heavy = ModBlocks.HEAVY_ARMOR_BLOCK;
		for (int x = x0; x < x0 + 2; x++) {
			for (int level = 0; level < 3; level++) {
				int z = 6 - level;
				blocks.put(new BlockPos(x, FLOOR_Y + level, z), slope);
				for (int y = 0; y < level; y++) {
					blocks.put(new BlockPos(x, FLOOR_Y + y, z), light.defaultBlockState());
				}
			}
		}
		for (int x = x0 + 3; x < x0 + 5; x++) {
			for (int level = 0; level < 2; level++) {
				int z = 7 - 2 * level;
				blocks.put(new BlockPos(x, FLOOR_Y + level, z), tip);
				blocks.put(new BlockPos(x, FLOOR_Y + level, z - 1), base);
				for (int y = 0; y < level; y++) {
					blocks.put(new BlockPos(x, FLOOR_Y + y, z), heavy.defaultBlockState());
					blocks.put(new BlockPos(x, FLOOR_Y + y, z - 1), heavy.defaultBlockState());
				}
			}
		}
		// Proue : coque 3 × 2 × 4 vers le sud, nez effilé vers le nord.
		int bx = x0 + 8;
		for (int x = bx; x < bx + 3; x++) {
			for (int y = 0; y < 2; y++) {
				for (int z = 4; z < 8; z++) {
					blocks.put(new BlockPos(x, FLOOR_Y + y, z), light.defaultBlockState());
				}
			}
		}
		blocks.put(new BlockPos(bx + 1, FLOOR_Y, 3), light.defaultBlockState());
		blocks.put(new BlockPos(bx, FLOOR_Y, 3), shape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1, withFullFaces(ArmorShape.SLOPE_1X1, Direction.EAST,
			Direction.SOUTH)));
		blocks.put(new BlockPos(bx + 2, FLOOR_Y, 3), shape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1, withFullFaces(ArmorShape.SLOPE_1X1, Direction.WEST,
			Direction.SOUTH)));
		blocks.put(new BlockPos(bx + 1, FLOOR_Y + 1, 3), shape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1, withFullFaces(ArmorShape.SLOPE_1X1, Direction.DOWN,
			Direction.SOUTH)));
		blocks.put(new BlockPos(bx, FLOOR_Y + 1, 3), shape(ArmorMaterial.LIGHT, ArmorShape.CORNER, containing(ArmorShape.CORNER, 0.9, 0.1, 0.9, true)));
		blocks.put(new BlockPos(bx + 2, FLOOR_Y + 1, 3), shape(ArmorMaterial.LIGHT, ArmorShape.CORNER, containing(ArmorShape.CORNER, 0.1, 0.1, 0.9, true)));
		blocks.put(new BlockPos(bx + 1, FLOOR_Y, 2), shape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_2X1_BASE, ShapeOrientation.SOUTH_UP));
		blocks.put(new BlockPos(bx + 1, FLOOR_Y, 1), shape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_2X1_TIP, ShapeOrientation.SOUTH_UP));
		// Toit à quatre pans : socle 4 × 4, couronne de pentes (coins aux angles), sommet en quatre coins.
		int rx = x0 + 14;
		for (int x = rx; x < rx + 4; x++) {
			for (int z = 2; z < 6; z++) {
				blocks.put(new BlockPos(x, FLOOR_Y, z), heavy.defaultBlockState());
				boolean edgeX = x == rx || x == rx + 3;
				boolean edgeZ = z == 2 || z == 5;
				Direction inX = x == rx ? Direction.EAST : Direction.WEST;
				Direction inZ = z == 2 ? Direction.SOUTH : Direction.NORTH;
				BlockState roof;
				if (edgeX && edgeZ) {
					roof = shape(ArmorMaterial.LIGHT, ArmorShape.CORNER, containing(ArmorShape.CORNER, x == rx ? 0.9 : 0.1, 0.1, z == 2 ? 0.9 : 0.1, true));
				} else if (edgeX) {
					roof = shape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1, withFullFaces(ArmorShape.SLOPE_1X1, Direction.DOWN, inX));
				} else if (edgeZ) {
					roof = shape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1, withFullFaces(ArmorShape.SLOPE_1X1, Direction.DOWN, inZ));
				} else {
					roof = light.defaultBlockState();
					blocks.put(new BlockPos(x, FLOOR_Y + 2, z), shape(ArmorMaterial.LIGHT, ArmorShape.CORNER, containing(ArmorShape.CORNER,
						x == rx + 1 ? 0.9 : 0.1, 0.1, z == 3 ? 0.9 : 0.1, true)));
				}
				blocks.put(new BlockPos(x, FLOOR_Y + 1, z), roof);
			}
		}
		view(context, world, server, x0 + 6.0, FLOOR_Y + 3.0, 11.0, x0 + 2.5, FLOOR_Y + 1.0, 4.5);
		lot2Assemblies(blocks, x0 + 20);
		set(server, blocks);
		view(context, world, server, x0 + 6.0, FLOOR_Y + 3.0, 11.0, x0 + 2.5, FLOOR_Y + 1.0, 4.5);
		shot(context, "armor_08_rampes");
		view(context, world, server, x0 + 13.0, FLOOR_Y + 2.5, -1.5, x0 + 9.0, FLOOR_Y + 0.5, 3.5);
		shot(context, "armor_09_proue");
		view(context, world, server, x0 + 21.0, FLOOR_Y + 4.0, 9.0, x0 + 16.0, FLOOR_Y + 1.0, 4.0);
		shot(context, "armor_10_toit_quatre_pans");
		view(context, world, server, x0 + 27.0, FLOOR_Y + 4.0, 9.5, x0 + 22.0, FLOOR_Y + 1.0, 4.0);
		shot(context, "armor_10b_toit_en_croupe_lot2");
		view(context, world, server, x0 + 33.5, FLOOR_Y + 3.5, 7.5, x0 + 29.5, FLOOR_Y + 1.0, 2.5);
		shot(context, "armor_10c_noue");
		view(context, world, server, x0 + 38.5, FLOOR_Y + 3.0, 6.5, x0 + 38.5, FLOOR_Y + 0.5, 1.5);
		shot(context, "armor_10d_conversion_avant_apres");
	}

	/**
	 * Assemblages du lot 2, à partir de {@code x0} : toit en croupe exact (couronne de pentes, coins inclinés aux angles, faîte en
	 * quatre coins inclinés) ; noue entre deux appentis contre deux murs en équerre ; anciennes pentes (droite, angle extérieur,
	 * angle intérieur, en bas et en haut) et leur conversion juste au sud.
	 */
	private static void lot2Assemblies(Map<BlockPos, BlockState> blocks, int x0) {
		Block light = ModBlocks.LIGHT_ARMOR_BLOCK;
		Block heavy = ModBlocks.HEAVY_ARMOR_BLOCK;
		int rx = x0;
		for (int x = rx; x < rx + 4; x++) {
			for (int z = 2; z < 6; z++) {
				blocks.put(new BlockPos(x, FLOOR_Y, z), heavy.defaultBlockState());
				boolean edgeX = x == rx || x == rx + 3;
				boolean edgeZ = z == 2 || z == 5;
				Direction inX = x == rx ? Direction.EAST : Direction.WEST;
				Direction inZ = z == 2 ? Direction.SOUTH : Direction.NORTH;
				BlockState roof;
				if (edgeX && edgeZ) {
					// Coin incliné : sommet vers l'intérieur (pyramide dont les pans prolongent les pentes voisines).
					roof = shape(ArmorMaterial.LIGHT, ArmorShape.SLOPED_CORNER, upright(ArmorShape.SLOPED_CORNER, x == rx ? 0.95 : 0.05, 0.9,
						z == 2 ? 0.95 : 0.05));
				} else if (edgeX) {
					roof = shape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1, withFullFaces(ArmorShape.SLOPE_1X1, Direction.DOWN, inX));
				} else if (edgeZ) {
					roof = shape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1, withFullFaces(ArmorShape.SLOPE_1X1, Direction.DOWN, inZ));
				} else {
					roof = light.defaultBlockState();
					blocks.put(new BlockPos(x, FLOOR_Y + 2, z), shape(ArmorMaterial.LIGHT, ArmorShape.SLOPED_CORNER, upright(ArmorShape.SLOPED_CORNER,
						x == rx + 1 ? 0.95 : 0.05, 0.9, z == 3 ? 0.95 : 0.05)));
				}
				blocks.put(new BlockPos(x, FLOOR_Y + 1, z), roof);
			}
		}
		// Noue : murs au nord (z = 0) et à l'ouest (x = nx), appentis de pentes le long de chacun, noue dans l'angle.
		int nx = x0 + 7;
		for (int y = 0; y < 2; y++) {
			for (int i = 0; i < 5; i++) {
				blocks.put(new BlockPos(nx + i, FLOOR_Y + y, 0), heavy.defaultBlockState());
				blocks.put(new BlockPos(nx, FLOOR_Y + y, i), heavy.defaultBlockState());
			}
		}
		for (int i = 1; i < 5; i++) {
			for (int j = 1; j < 5; j++) {
				blocks.put(new BlockPos(nx + i, FLOOR_Y, j), light.defaultBlockState());
			}
		}
		blocks.put(new BlockPos(nx + 1, FLOOR_Y + 1, 1), shape(ArmorMaterial.LIGHT, ArmorShape.INV_SLOPED_CORNER,
			withFullFaces(ArmorShape.INV_SLOPED_CORNER, Direction.DOWN, Direction.WEST, Direction.NORTH)));
		for (int i = 2; i < 5; i++) {
			blocks.put(new BlockPos(nx + i, FLOOR_Y + 1, 1), shape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1,
				withFullFaces(ArmorShape.SLOPE_1X1, Direction.DOWN, Direction.NORTH)));
			blocks.put(new BlockPos(nx + 1, FLOOR_Y + 1, i), shape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_1X1,
				withFullFaces(ArmorShape.SLOPE_1X1, Direction.DOWN, Direction.WEST)));
		}
		// Conversion : anciennes pentes au nord (z = 0, 1), converties au sud (z = 2, 3), même x.
		int cx = x0 + 14;
		net.minecraft.world.level.block.state.properties.StairsShape[] stairs = {net.minecraft.world.level.block.state.properties.StairsShape.STRAIGHT,
			net.minecraft.world.level.block.state.properties.StairsShape.OUTER_LEFT, net.minecraft.world.level.block.state.properties.StairsShape.INNER_RIGHT};
		for (int i = 0; i < stairs.length; i++) {
			for (net.minecraft.world.level.block.state.properties.Half half : net.minecraft.world.level.block.state.properties.Half.values()) {
				int y = half == net.minecraft.world.level.block.state.properties.Half.BOTTOM ? FLOOR_Y : FLOOR_Y + 2;
				BlockState old = ModBlocks.LIGHT_ARMOR_SLOPE.defaultBlockState()
					.setValue(net.minecraft.world.level.block.StairBlock.FACING, Direction.NORTH)
					.setValue(net.minecraft.world.level.block.StairBlock.HALF, half)
					.setValue(net.minecraft.world.level.block.StairBlock.SHAPE, stairs[i]);
				blocks.put(new BlockPos(cx + i * 2, y, 0), old);
				blocks.put(new BlockPos(cx + i * 2, y, 3), com.spacecraft.content.block.armor.LegacySlopeConversion.convert(old));
			}
		}
	}

	/** Paliers : complet, partiel, endommagé, squelette (pente, coin, coin inversé, demi-bloc, pente 2×1), légère puis lourde. */
	private static void stages(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Map<BlockPos, BlockState> blocks = new HashMap<>();
		int x0 = 70;
		ArmorShape[] shapes = {ArmorShape.SLOPE_1X1, ArmorShape.CORNER, ArmorShape.INV_CORNER, ArmorShape.HALF_BLOCK, ArmorShape.SLOPE_2X1_BASE};
		BuildStage[] stages = BuildStage.values();
		for (int column = 0; column < shapes.length; column++) {
			for (int row = 0; row < stages.length; row++) {
				ArmorMaterial material = column % 2 == 0 ? ArmorMaterial.LIGHT : ArmorMaterial.HEAVY;
				BlockState state = shape(material, shapes[column], ShapeOrientation.SOUTH_UP).setValue(BuildStage.PROPERTY, stages[row]);
				blocks.put(new BlockPos(x0 + column * 2, FLOOR_Y, row * 2), state);
			}
		}
		view(context, world, server, x0 + 4.5, FLOOR_Y + 4.0, 10.5, x0 + 4.5, FLOOR_Y, 3.0);
		set(server, blocks);
		view(context, world, server, x0 + 4.5, FLOOR_Y + 4.0, 10.5, x0 + 4.5, FLOOR_Y, 3.0);
		shot(context, "armor_11_paliers");
	}

	/** Contour exact d'une pente visée ; aperçu fantôme de deux orientations imposées ; palette dépliée sur les formes. */
	private static void outlineGhostAndPalette(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		server.runCommand("gamemode creative @a");
		server.runOnServer(s -> {
			// Créatif en vol : la caméra reste où le tp la pose.
			player(s).getAbilities().flying = true;
			player(s).onUpdateAbilities();
		});
		BlockPos target = new BlockPos(0, FLOOR_Y, 0);
		aim(context, world, server, 1.6, FLOOR_Y + 1.5, 2.4, 0.5, FLOOR_Y + 0.45, 0.6);
		Shots.take(context, "armor_12_contour_monde");
		aim(context, world, server, 3.6, FLOOR_Y + 1.5, 4.4, 2.4, FLOOR_Y + 0.3, 2.5);
		Shots.take(context, "armor_12b_contour_coin");

		server.runCommand("item replace entity @a weapon.mainhand with spacecraft:construction_tool");
		Block slope = ModBlocks.armorShape(ArmorMaterial.LIGHT, ArmorShape.SLOPE_2X1_BASE);
		ShapeOrientation forced = ArmorShape.SLOPE_2X1_BASE.canonical(ShapeOrientation.WEST_UP);
		server.runOnServer(s -> ConstructionToolItem.select(player(s), InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(slope), (byte) -1,
			(byte) forced.ordinal()));
		aim(context, world, server, 4.5, FLOOR_Y + 1.8, 10.5, 4.5, FLOOR_Y - 0.5, 8.0);
		context.waitTicks(60);
		Shots.take(context, "armor_13_fantome_oriente_ouest");
		ShapeOrientation sideways = ArmorShape.SLOPE_2X1_BASE.canonical(ShapeOrientation.UP_EAST);
		server.runOnServer(s -> ConstructionToolItem.select(player(s), InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(slope), (byte) -1,
			(byte) sideways.ordinal()));
		context.waitTicks(60);
		// Touches de rotation à la Space Engineers, repère et légende : BuildRotationClientGameTest.
		Shots.take(context, "armor_14_fantome_couche");

		context.runOnClient(minecraft -> minecraft.gui.setScreen(new ConstructionPaletteScreen(InteractionHand.MAIN_HAND)));
		context.waitForScreen(ConstructionPaletteScreen.class);
		context.waitTicks(3);
		Shots.take(context, "armor_15_palette_formes");
		context.runOnClient(minecraft -> minecraft.gui.setScreen(null));
		server.runCommand("item replace entity @a weapon.mainhand with minecraft:air");
		server.runCommand("gamemode spectator @a");
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		context.waitTicks(3);
		SpaceCraft.LOGGER.info("[ArmorShapesTest] contour visé : {}", target);
	}

	// --- Vaisseau ---------------------------------------------------------------------------------------

	/**
	 * Quads attendus d'un vaisseau (modèle exact du masquage) : une face posée d'une forme est masquée contre un cube plein ou un
	 * profil voisin couvrant ; une face de cube contre un cube ou une face pleine de forme ; les faces inclinées sont toujours
	 * dessinées.
	 */
	static int expectedQuads(ShipBlockStorage storage) {
		int[] total = {0};
		storage.forEachBlock((x, y, z, state) -> {
			if (state.isAir()) {
				return;
			}
			if (state.getBlock() instanceof ArmorShapeBlock block) {
				for (ShapeGeometry.Face face : block.geometry(state).faces()) {
					Direction side = face.boundary();
					if (side != null) {
						BlockState neighbor = storage.getBlockState(x + side.getStepX(), y + side.getStepY(), z + side.getStepZ());
						int mine = ShapeProfiles.profile(block.shape(), ArmorShapeBlock.orientation(state), side);
						boolean culled = isCube(neighbor) || ShapeProfiles.covers(ArmorShapeBlock.profile(neighbor, side.getOpposite()), mine);
						if (culled) {
							continue;
						}
					}
					total[0] += ShapeQuads.quads(face.vertices(), face.nearestDirection()).size();
				}
				return;
			}
			for (Direction side : Direction.values()) {
				BlockState neighbor = storage.getBlockState(x + side.getStepX(), y + side.getStepY(), z + side.getStepZ());
				if (!isCube(neighbor) && ArmorShapeBlock.profile(neighbor, side.getOpposite()) != ShapeProfiles.FULL) {
					total[0]++;
				}
			}
		});
		return total[0];
	}

	private static boolean isCube(BlockState state) {
		return !state.isAir() && !(state.getBlock() instanceof ArmorShapeBlock) && Block.isShapeFullBlock(state.getOcclusionShape());
	}

	private static void ship(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		double cx = SHIP_X + 2.0, cy = FLOOR_Y + 5.5, cz = 1.5;
		// Le joueur d'abord : l'assemblage demande des chunks chargés.
		view(context, world, server, cx + 4.0, cy + 1.0, cz + 5.0, cx, cy - 1.0, cz);
		Map<BlockPos, BlockState> box = chamferedBox(new BlockPos(SHIP_X, FLOOR_Y + 4, 0), ArmorMaterial.LIGHT);
		set(server, box);
		context.waitTicks(3);
		server.runCommand(String.format(Locale.ROOT, "spacecraft ship assemble %d %d %d", SHIP_X + 1, FLOOR_Y + 5, 1));
		context.waitTicks(10);
		context.waitFor(minecraft -> !ShipManager.get(minecraft.level).ships().isEmpty(), 100);
		view(context, world, server, cx + 4.0, cy + 1.0, cz + 5.0, cx, cy - 1.0, cz);
		shot(context, "armor_16_vaisseau_immobile");
		int[] quads = context.computeOnClient(minecraft -> {
			ShipEntity ship = ShipManager.get(minecraft.level).ships().iterator().next();
			ShipMesh mesh = ((ClientShipState) ship.getClientExtension()).mesh();
			int count = 0;
			for (ShipSectionMesh section : mesh.sections()) {
				count += section.quadCount();
			}
			return new int[] {count, expectedQuads(ship.getStorage())};
		});
		SpaceCraft.LOGGER.info("[ArmorShapesTest] boîte chanfreinée en vaisseau : {} quads maillés, {} attendus (constante {})", quads[0], quads[1],
			CHAMFERED_BOX_QUADS);
		if (quads[0] != quads[1] || quads[1] != CHAMFERED_BOX_QUADS) {
			throw new AssertionError("quads de la boîte chanfreinée : " + quads[0] + " maillés, " + quads[1] + " attendus par le modèle de masquage, "
				+ CHAMFERED_BOX_QUADS + " fixés");
		}
		for (int degrees : new int[] {30, 45}) {
			int angle = degrees;
			server.runOnServer(s -> {
				ShipEntity ship = ShipManager.get(s.overworld()).ships().iterator().next();
				ship.setPose(ship.getTransform().position(), new Quaterniond().rotationYXZ(Math.toRadians(angle), Math.toRadians(angle / 2.0), 0.0));
			});
			context.waitTicks(10);
			shot(context, "armor_17_vaisseau_tourne_" + degrees);
		}
		// Contour d'un bloc du vaisseau (pente du dessus), interface affichée, en créatif (le spectateur ne vise rien).
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		server.runCommand("gamemode creative @a");
		server.runOnServer(s -> {
			player(s).getAbilities().flying = true;
			player(s).onUpdateAbilities();
		});
		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).ships().iterator().next();
			ship.setPose(ship.getTransform().position(), new Quaterniond());
		});
		context.waitTicks(10);
		aim(context, world, server, cx + 0.5, cy + 2.4, cz + 3.0, cx - 0.5, cy + 0.8, cz + 1.2);
		Shots.take(context, "armor_18_contour_vaisseau");
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		server.runCommand("gamemode spectator @a");
		server.runCommand("spacecraft ship disassemble nearest");
		context.waitTicks(5);
	}

	// --- Coût du maillage ---------------------------------------------------------------------------------

	/** Disposition du vaisseau de 5 000 blocs (25 × 8 × 25). */
	enum Layout {
		/** Cubes seuls. */
		CUBES,
		/** Coque de formes : chaque case de la surface (37 % des blocs) est une forme posée sur sa base, vers l'intérieur. */
		HULL,
		/** 40 % de formes tirées au hasard dans tout le volume, orientations quelconques (pire cas : des creux partout). */
		RANDOM
	}

	static ShipBlockStorage bigShip(Layout layout) {
		ShipBlockStorage storage = new ShipBlockStorage();
		java.util.Random random = new java.util.Random(2026_10_29L);
		List<ShapeOrientation> orientations = List.of(ShapeOrientation.values());
		int sx = 25, sy = 8, sz = 25;
		int index = 0;
		for (int x = 0; x < sx; x++) {
			for (int y = 0; y < sy; y++) {
				for (int z = 0; z < sz; z++) {
					BlockState state = ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
					ArmorShape shape = ArmorShape.values()[index++ % ArmorShape.values().length];
					if (layout == Layout.RANDOM && random.nextDouble() < 0.4) {
						state = shape(ArmorMaterial.LIGHT, shape, shape.canonical(orientations.get(random.nextInt(orientations.size()))));
					} else if (layout == Layout.HULL) {
						Direction out = y == sy - 1 ? Direction.UP : y == 0 ? Direction.DOWN : x == 0 ? Direction.WEST : x == sx - 1 ? Direction.EAST
							: z == 0 ? Direction.NORTH : z == sz - 1 ? Direction.SOUTH : null;
						if (out != null) {
							Direction back = out.getAxis() == Direction.Axis.Y ? Direction.Plane.HORIZONTAL.getRandomDirection(
								net.minecraft.util.RandomSource.create(index)) : Direction.UP;
							state = shape(ArmorMaterial.LIGHT, shape, shape.canonical(ShapeOrientation.fromBaseAndBack(out.getOpposite(), back)));
						}
					}
					storage.setBlockState(new BlockPos(x, y, z), state);
				}
			}
		}
		return storage;
	}

	/**
	 * Maillage complet (synchrone, meilleur de 7) de 5 000 blocs : cubes, coque de formes, formes au hasard. Le coût par quad
	 * doit rester celui des cubes (≤ 1,3×) : le surcoût vient de la géométrie visible en plus (faces inclinées, creux), pas
	 * de la cuisson ni de l'éclairage des formes.
	 */
	private static void meshCost(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Map<Layout, double[]> results = new java.util.EnumMap<>(Layout.class);
		for (Layout layout : Layout.values()) {
			view(context, world, server, 240.5, FLOOR_Y + 40.0, 40.5, 212.0, FLOOR_Y + 24.0, 12.0);
			server.runOnServer(s -> {
				ShipEntity ship = ShipEntity.create(s.overworld(), bigShip(layout), new BlockPos(200, FLOOR_Y + 20, 0));
				s.overworld().addFreshEntity(ship);
			});
			context.waitFor(minecraft -> !ShipManager.get(minecraft.level).ships().isEmpty(), 200);
			context.waitTicks(40);
			shot(context, "armor_19_cout_" + layout.name().toLowerCase(Locale.ROOT));
			results.put(layout, context.computeOnClient(minecraft -> {
				ShipEntity ship = ShipManager.get(minecraft.level).ships().iterator().next();
				ShipMesh mesh = ((ClientShipState) ship.getClientExtension()).mesh();
				long[] runs = new long[7];
				for (int run = 0; run < runs.length; run++) {
					mesh.markAllDirty(ship.getStorage());
					mesh.rebuild(ship, minecraft.level, Long.MAX_VALUE);
					runs[run] = mesh.lastBuildNanos();
				}
				Arrays.sort(runs);
				int quads = 0;
				for (ShipSectionMesh section : mesh.sections()) {
					quads += section.quadCount();
				}
				int[] shapes = {0};
				ship.getStorage().forEachBlock((x, y, z, state) -> shapes[0] += state.getBlock() instanceof ArmorShapeBlock ? 1 : 0);
				return new double[] {runs[0] / 1.0e6, runs[3] / 1.0e6, quads, shapes[0]};
			}));
			server.runOnServer(s -> ShipManager.get(s.overworld()).ships().forEach(ShipEntity::discard));
			context.waitTicks(5);
		}
		double[] cubes = results.get(Layout.CUBES);
		double cubePerQuad = cubes[0] / cubes[2];
		StringBuilder report = new StringBuilder();
		for (Map.Entry<Layout, double[]> entry : results.entrySet()) {
			double[] r = entry.getValue();
			report.append(String.format(Locale.ROOT, "%n  %s : %d formes, %.2f ms (médiane %.2f), %d quads, %.2f µs/quad, rapport total %.2f, par quad %.2f",
				entry.getKey(), (int) r[3], r[0], r[1], (int) r[2], 1000.0 * r[0] / r[2], r[0] / cubes[0], (r[0] / r[2]) / cubePerQuad));
		}
		SpaceCraft.LOGGER.info("[ArmorShapesTest] maillage complet de 5 000 blocs :{}", report);
		for (Layout layout : new Layout[] {Layout.HULL, Layout.RANDOM}) {
			double[] r = results.get(layout);
			double perQuad = (r[0] / r[2]) / cubePerQuad;
			if (perQuad > 1.3) {
				throw new AssertionError(String.format(Locale.ROOT, "%s : coût par quad %.2f fois celui des cubes (cible ≤ 1,3)", layout, perQuad));
			}
		}
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	@SuppressWarnings("unused")
	private static Minecraft minecraft() {
		return Minecraft.getInstance();
	}
}
