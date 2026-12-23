package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.ship.ShipMesh;
import com.spacecraft.client.render.ship.ShipSectionMesh;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.ClientShipTopology;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.ship.MergeBlock;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.nio.file.Path;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Scission et fusion vues du client (P8_DESIGN §15, lot C ; captures dans build/run/clientGameTest/screenshots), gravité
 * coupée :
 * <ul>
 *   <li>{@code split_01_avant} : haltère (reste d'armure légère, pont et morceau d'armure lourde) qui tourne sur lui-même ;
 *       le pont est retiré côté serveur ; {@code split_02_coupe} juste après (deux vaisseaux côté client : le morceau, avec
 *       ses 18 blocs, et le reste, avec ses 48 ; indice de scission reçu) ; {@code split_03_separes} : les deux morceaux
 *       s'éloignent, chacun avec la vitesse de son centre ;</li>
 *   <li>{@code merge_01_alignes} : deux vaisseaux face à face par leurs blocs de fusion (faces allumées pendant le
 *       décompte) ; {@code merge_02_fusionnes} : un seul vaisseau côté client (l'absorbé retiré, ses blocs dans le
 *       survivant), indice de fusion reçu.</li>
 * </ul>
 * Continuité visuelle (C8, lot G) : le morceau reprend les maillages et le fil des poses du parent (aucune image sans
 * géométrie, aucun saut du point suivi d'un tick à l'autre ; maillage final identique à une reconstruction complète) ;
 * captures {@code split_04_repos_avant} et {@code split_05_repos_apres} (haltère immobile, juste avant et juste après la
 * coupe : seul le pont disparaît) ; à la fusion, le survivant émet les maillages hérités de l'absorbé jusqu'à ce que ses
 * propres sections soient prêtes (levés avant l'échéance de 2 s).
 */
public class ShipSplitMergeClientGameTest implements FabricClientGameTest {
	private static final BlockPos ORIGIN = new BlockPos(0, -54, 0);
	private static final BlockPos BRIDGE = new BlockPos(4, 1, 1);
	private static final BlockPos MERGE_ORIGIN = new BlockPos(0, -54, 14);
	private static final BlockPos S_BLOCK = new BlockPos(4, 0, 1);
	/** Point suivi du morceau (coin d'un bloc d'armure lourde, repère local commun, D8). */
	private static final BlockPos PIECE_POINT = new BlockPos(7, 1, 2);
	/** Écart par canal au-delà duquel un pixel compte comme différent, et part maximale de pixels différents au repos. */
	private static final int PIXEL_TOLERANCE = 8;
	private static final double MAX_REST_DIFFERENCE_PERCENT = 1.5;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode spectator @a");
			server.runOnServer(s -> ShipSettings.gravityEnabled = false);

			// --- Scission ---
			int whole = server.computeOnServer(ShipSplitMergeClientGameTest::spawnDumbbell);
			look(server, new Vec3(4.0, -47.0, 13.0), new Vec3(4.0, -53.0, 1.5));
			context.waitTicks(10);
			world.getConnection().waitForChunksRender();
			server.runOnServer(s -> ship(s, whole).setAngularVelocity(new Vector3d(0.0, 0.4, 0.0)));
			context.waitTicks(8);
			Shots.take(context, "split_01_avant");
			int adoptionsBefore = context.computeOnClient(minecraft -> ClientShipTopology.splitAdoptions);
			// Point du morceau suivi à chaque tick, avant et après la coupe (pose du tick, côté client).
			PoseTrack track = new PoseTrack();
			for (int tick = 0; tick < 4; tick++) {
				context.waitTick();
				sample(context, track, whole);
			}
			server.runOnServer(s -> ship(s, whole).setBlockState(BRIDGE, Blocks.AIR.defaultBlockState()));
			for (int tick = 0; tick < 12; tick++) {
				context.waitTick();
				sample(context, track, whole);
			}
			int child = waitServer(context, server, s -> childOf(s, whole), 10, "aucun morceau détaché");
			String continuity = checkContinuity(context, track, child, adoptionsBefore);
			String clientView = context.computeOnClient(minecraft -> {
				ShipEntity a = ShipManager.get(minecraft.level).byId(whole);
				ShipEntity b = ShipManager.get(minecraft.level).byId(child);
				if (a == null || b == null) {
					throw new AssertionError("le client ne voit pas les deux vaisseaux : " + a + " / " + b);
				}
				if (a.getStorage().blockCount() != 48 || b.getStorage().blockCount() != 18) {
					throw new AssertionError("blocs côté client : reste " + a.getStorage().blockCount() + ", morceau " + b.getStorage().blockCount());
				}
				// L'indice de scission est consommé par la reprise du parent (C8, vérifiée par checkContinuity).
				if (ClientShipTopology.splitHints == 0) {
					throw new AssertionError("aucun indice de scission reçu");
				}
				return String.format(Locale.ROOT, "reste %d blocs, morceau %d blocs", a.getStorage().blockCount(), b.getStorage().blockCount());
			});
			Shots.take(context, "split_02_coupe");
			context.waitTicks(40);
			world.getConnection().waitForChunksRender();
			Shots.take(context, "split_03_separes");
			double gap = server.computeOnServer(s -> new Vector3d(ship(s, whole).getTransform().position()).distance(ship(s, child).getTransform().position()));
			SpaceCraft.LOGGER.info("[ShipSplitMergeTest] scission vue du client : {} ; centres à {} bloc l'un de l'autre après 2 s ; {}", clientView,
				String.format(Locale.ROOT, "%.2f", gap), continuity);
			String rebuilt = compareWithRebuild(context, child);
			SpaceCraft.LOGGER.info("[ShipSplitMergeTest] maillage du morceau après reprise : {}", rebuilt);
			if (!rebuilt.startsWith("identique")) {
				throw new AssertionError("maillage repris du parent différent d'une reconstruction complète : " + rebuilt);
			}
			server.runOnServer(s -> {
				ship(s, whole).discard();
				ship(s, child).discard();
			});
			context.waitTicks(2);
			splitAtRest(context, world, server);

			// --- Fusion ---
			// La paire apparaît écartée d'un bloc (pas de décompte) : les compteurs du client sont lus avant que la fusion puisse
			// avoir lieu, quelle que soit la durée des captures (plus longue avec Sodium et Iris).
			int[] pair = server.computeOnServer(s -> spawnMergePair(s, 1.0));
			look(server, new Vec3(4.5, -49.0, 21.5), new Vec3(5.0, -53.5, 15.0));
			context.waitTicks(6);
			world.getConnection().waitForChunksRender();
			ShipMeshes.awaitSettled(context, 40);
			int[] inheritanceBefore = context.computeOnClient(minecraft -> new int[] {ShipMesh.inheritedHandovers, ShipMesh.inheritedReleased,
				ShipMesh.inheritedTimeouts, mesh(minecraft, pair[0]).framesWithoutGeometry()});
			server.runOnServer(s -> alignMergePair(ship(s, pair[0]), ship(s, pair[1]), 0.05));
			waitServer(context, server, s -> ship(s, pair[0]).getBlockState(S_BLOCK).getValue(MergeBlock.MERGE) == MergeBlock.MergeState.ALIGNING ? 1 : null, 10,
				"décompte de fusion jamais commencé");
			context.waitTicks(2);
			Shots.take(context, "merge_01_alignes");
			waitServer(context, server, s -> s.overworld().getEntity(pair[1]) == null ? 1 : null, 40, "fusion jamais faite");
			context.waitTicks(4);
			world.getConnection().waitForChunksRender();
			String inheritance = context.computeOnClient(minecraft -> String.format(Locale.ROOT,
				"maillages hérités : %d remise(s), %d levée(s) sections prêtes, %d à échéance, émis %d image(s) ; images sans géométrie du survivant %d → %d",
				ShipMesh.inheritedHandovers - inheritanceBefore[0], ShipMesh.inheritedReleased - inheritanceBefore[1],
				ShipMesh.inheritedTimeouts - inheritanceBefore[2], ShipMesh.lastInheritedFrames, inheritanceBefore[3],
				mesh(minecraft, pair[0]).framesWithoutGeometry()));
			SpaceCraft.LOGGER.info("[ShipSplitMergeTest] fusion, continuité : {}", inheritance);
			boolean inherited = context.computeOnClient(minecraft -> ShipMesh.inheritedHandovers == inheritanceBefore[0] + 1
				&& ShipMesh.inheritedReleased == inheritanceBefore[1] + 1 && ShipMesh.inheritedTimeouts == inheritanceBefore[2]
				&& mesh(minecraft, pair[0]).framesWithoutGeometry() == inheritanceBefore[3]);
			if (!inherited) {
				throw new AssertionError("fusion sans continuité visuelle : " + inheritance);
			}
			String merged = context.computeOnClient(minecraft -> {
				ShipEntity survivor = ShipManager.get(minecraft.level).byId(pair[0]);
				if (survivor == null || ShipManager.get(minecraft.level).byId(pair[1]) != null) {
					throw new AssertionError("côté client : survivant " + survivor + ", absorbé encore présent : " + ShipManager.get(minecraft.level).byId(pair[1]));
				}
				if (survivor.getStorage().blockCount() != pair[2]) {
					throw new AssertionError("blocs du survivant côté client : " + survivor.getStorage().blockCount() + " au lieu de " + pair[2]);
				}
				// L'indice de fusion est consommé par l'héritage des maillages de l'absorbé (C8, vérifié plus haut).
				if (ClientShipTopology.mergeHints == 0 || ClientShipTopology.mergeHandovers == 0) {
					throw new AssertionError("indice de fusion : " + ClientShipTopology.mergeHints + " reçu(s), " + ClientShipTopology.mergeHandovers
						+ " héritage(s)");
				}
				return survivor.getStorage().blockCount() + " blocs";
			});
			Shots.take(context, "merge_02_fusionnes");
			SpaceCraft.LOGGER.info("[ShipSplitMergeTest] fusion vue du client : survivant de {}", merged);
			server.runOnServer(s -> ship(s, pair[0]).discard());
			context.waitTicks(2);
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		}
	}

	private static void sample(ClientGameTestContext context, PoseTrack track, int parentId) {
		Object[] sample = context.computeOnClient(minecraft -> new Object[] {minecraft.level.getGameTime(), trackedPoint(minecraft, parentId)});
		track.add((Long) sample[0], (Vector3d) sample[1]);
	}

	/** Position monde (pose du tick, côté client) du point suivi, sur le vaisseau qui le porte (le morceau dès qu'il existe). */
	private static Vector3d trackedPoint(Minecraft minecraft, int parentId) {
		ShipEntity carrier = null;
		for (ShipEntity ship : ShipManager.get(minecraft.level).ships()) {
			if (!ship.getStorage().getBlockState(PIECE_POINT).isAir() && (carrier == null || ship.getId() != parentId)) {
				carrier = ship;
			}
		}
		if (carrier == null || !(carrier.getClientExtension() instanceof ClientShipState state)) {
			throw new AssertionError("aucun vaisseau ne porte le point suivi côté client");
		}
		return state.currentTransform().localToWorld(PIECE_POINT.getX() + 1.0, PIECE_POINT.getY() + 1.0, PIECE_POINT.getZ() + 1.0, new Vector3d());
	}

	/**
	 * Continuité de la scission vue du client : le morceau a repris les maillages du parent (aucune image sans géométrie, au plus
	 * 2 tolérées par la conception) et son fil de poses (le point suivi avance d'un tick à l'autre sans à-coup : variation du
	 * pas sous 0,03 bloc ; sans reprise, la première pose du morceau, la plus récente du serveur, le ferait sauter de plusieurs
	 * ticks de rotation, puis s'arrêter).
	 */
	private static String checkContinuity(ClientGameTestContext context, PoseTrack track, int child, int adoptionsBefore) {
		double worst = track.maxJerk();
		double meanStep = track.meanStep();
		String mesh = context.computeOnClient(minecraft -> {
			ShipMesh childMesh = mesh(minecraft, child);
			return String.format(Locale.ROOT, "reprises %d, sections gardées %d, images sans géométrie du morceau %d",
				ClientShipTopology.splitAdoptions - adoptionsBefore, ClientShipTopology.lastAdoptedSections, childMesh.framesWithoutGeometry());
		});
		int adoptions = context.computeOnClient(minecraft -> ClientShipTopology.splitAdoptions - adoptionsBefore);
		int blank = context.computeOnClient(minecraft -> mesh(minecraft, child).framesWithoutGeometry());
		String result = String.format(Locale.ROOT, "%s ; pas du point suivi %.4f bloc par tick en moyenne, variation maximale %.4f", mesh,
			meanStep, worst);
		if (adoptions != 1 || blank > 0) {
			throw new AssertionError("scission sans reprise du parent : " + result);
		}
		if (worst > 0.03) {
			throw new AssertionError("saut du morceau à la scission : " + result);
		}
		return result;
	}

	/**
	 * Haltère immobile : capture juste avant la coupe, puis à la première image où le client voit le morceau (sans attendre la
	 * fin des maillages) ; seul le pont doit avoir disparu.
	 */
	private static void splitAtRest(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		int whole = server.computeOnServer(ShipSplitMergeClientGameTest::spawnDumbbell);
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		context.waitTicks(40);
		Path before = Shots.take(context, "split_04_repos_avant");
		server.runOnServer(s -> ship(s, whole).setBlockState(BRIDGE, Blocks.AIR.defaultBlockState()));
		int child = waitServer(context, server, s -> childOf(s, whole), 10, "aucun morceau détaché (au repos)");
		for (int tick = 0; tick < 10 && !context.computeOnClient(minecraft -> ShipManager.get(minecraft.level).byId(child) != null); tick++) {
			context.waitTick();
		}
		Path after = Shots.takeFromFrame(context, "split_05_repos_apres");
		ShipMeshes.Difference difference = ShipMeshes.compare(before, after, PIXEL_TOLERANCE);
		int blank = context.computeOnClient(minecraft -> mesh(minecraft, child).framesWithoutGeometry());
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipSplitMergeTest] scission au repos : %.3f %% des pixels différents (écart max %d), "
			+ "images sans géométrie du morceau %d", difference.percent(), difference.maxDelta(), blank));
		if (blank > 0 || difference.percent() > MAX_REST_DIFFERENCE_PERCENT) {
			throw new AssertionError("scission au repos : " + difference + ", images sans géométrie " + blank);
		}
		server.runOnServer(s -> {
			ship(s, whole).discard();
			ship(s, child).discard();
		});
		context.waitTicks(2);
	}

	/** Maillage installé du vaisseau, comparé à une reconstruction complète faite sur le thread client (même contenu). */
	private static String compareWithRebuild(ClientGameTestContext context, int id) {
		context.waitFor(minecraft -> mesh(minecraft, id).isSettled(), 100);
		return context.computeOnClient(minecraft -> {
			ShipEntity ship = ShipManager.get(minecraft.level).byId(id);
			ShipMesh mesh = mesh(minecraft, id);
			Long2ObjectOpenHashMap<ShipSectionMesh> adopted = new Long2ObjectOpenHashMap<>();
			for (ShipSectionMesh section : mesh.sections()) {
				adopted.put(section.sectionKey(), section);
			}
			mesh.markAllDirty(ship.getStorage());
			mesh.rebuild(ship, minecraft.level, Long.MAX_VALUE);
			Long2ObjectOpenHashMap<ShipSectionMesh> rebuilt = new Long2ObjectOpenHashMap<>();
			for (ShipSectionMesh section : mesh.sections()) {
				rebuilt.put(section.sectionKey(), section);
			}
			if (!adopted.keySet().equals(rebuilt.keySet())) {
				return "sections différentes : " + adopted.keySet() + " / " + rebuilt.keySet();
			}
			int quads = 0;
			for (ShipSectionMesh section : adopted.values()) {
				if (!section.contentEquals(rebuilt.get(section.sectionKey()))) {
					return "section " + BlockPos.of(section.sectionKey()) + " différente";
				}
				quads += section.quadCount();
			}
			return "identique (" + adopted.size() + " section(s), " + quads + " quads)";
		});
	}

	private static ShipMesh mesh(Minecraft minecraft, int id) {
		ShipEntity ship = ShipManager.get(minecraft.level).byId(id);
		if (ship == null || !(ship.getClientExtension() instanceof ClientShipState state)) {
			throw new AssertionError("vaisseau " + id + " absent côté client");
		}
		return state.mesh();
	}

	/** Haltère : reste 4 × 3 × 4 d'armure légère, pont et morceau 3 × 2 × 3 d'armure lourde. */
	private static int spawnDumbbell(MinecraftServer server) {
		ServerLevel level = server.overworld();
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockState light = ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
		BlockState heavy = ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 3, 2, 3)) {
			storage.setBlockState(pos, light);
		}
		storage.setBlockState(BRIDGE, ModBlocks.WINDOW_BLOCK.defaultBlockState());
		for (BlockPos pos : BlockPos.betweenClosed(5, 0, 0, 7, 1, 2)) {
			storage.setBlockState(pos, heavy);
		}
		ShipEntity ship = ShipEntity.create(level, storage, ORIGIN);
		if (!level.addFreshEntity(ship)) {
			throw new AssertionError("vaisseau refusé");
		}
		return ship.getId();
	}

	/**
	 * Survivant (dalle 4 × 3 d'armure légère, bloc de fusion vers l'est) et absorbé (bloc de fusion vers l'ouest, plateau
	 * d'armure lourde) alignés à {@code gap} bloc ; renvoie leurs identifiants et le nombre total de blocs.
	 */
	private static int[] spawnMergePair(MinecraftServer server, double gap) {
		ServerLevel level = server.overworld();
		ShipBlockStorage s = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 3, 0, 2)) {
			s.setBlockState(pos, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		s.setBlockState(new BlockPos(1, 1, 1), ModBlocks.WINDOW_BLOCK.defaultBlockState());
		s.setBlockState(S_BLOCK, ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST));
		ShipBlockStorage a = new ShipBlockStorage();
		a.setBlockState(BlockPos.ZERO, ModBlocks.MERGE_BLOCK.defaultBlockState().setValue(SEBlock.FACING, Direction.WEST));
		for (BlockPos pos : BlockPos.betweenClosed(1, 0, -1, 2, 1, 1)) {
			a.setBlockState(pos, ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
		}
		ShipEntity survivor = ShipEntity.create(level, s, MERGE_ORIGIN);
		ShipEntity absorbed = ShipEntity.create(level, a, MERGE_ORIGIN.offset(5, 0, 1));
		if (!level.addFreshEntity(survivor) || !level.addFreshEntity(absorbed)) {
			throw new AssertionError("vaisseaux refusés");
		}
		alignMergePair(survivor, absorbed, gap);
		return new int[] {survivor.getId(), absorbed.getId(), s.blockCount() + a.blockCount()};
	}

	/** Pose exactement alignée de l'absorbé, puis {@code gap} bloc d'écart le long de l'axe des blocs de fusion. */
	private static void alignMergePair(ShipEntity survivor, ShipEntity absorbed, double gap) {
		LocalMapping mapping = LocalMapping.merge(AxisRotation.IDENTITY, BlockPos.ZERO, S_BLOCK, Direction.EAST);
		Vec3 center = mapping.apply(new Vec3(absorbed.getCenterOfMass().x(), absorbed.getCenterOfMass().y(), absorbed.getCenterOfMass().z()));
		Vector3d world = survivor.getTransform().localToWorld(center.x, center.y, center.z, new Vector3d()).add(gap, 0.0, 0.0);
		absorbed.setPose(world, new Quaterniond(survivor.getTransform().rotation()));
	}

	private static Integer childOf(MinecraftServer server, int parentId) {
		ShipEntity parent = ShipManager.get(server.overworld()).byId(parentId);
		if (parent == null) {
			return null;
		}
		for (ShipRegistry.Relocation relocation : ShipRegistry.get(server).relocationsFrom(parent.getUUID())) {
			if (server.overworld().getEntity(relocation.to()) instanceof ShipEntity child) {
				return child.getId();
			}
		}
		return null;
	}

	private static ShipEntity ship(MinecraftServer server, int id) {
		ShipEntity ship = ShipManager.get(server.overworld()).byId(id);
		if (ship == null) {
			throw new AssertionError("Vaisseau " + id + " introuvable");
		}
		return ship;
	}

	private static int waitServer(ClientGameTestContext context, TestServerContext server, java.util.function.Function<MinecraftServer, Integer> probe,
			int maxTicks, String failure) {
		for (int tick = 0; tick <= maxTicks; tick++) {
			Integer value = server.computeOnServer(probe::apply);
			if (value != null) {
				return value;
			}
			context.waitTick();
		}
		throw new AssertionError(failure);
	}

	/** Caméra (spectateur) en {@code eye}, tournée vers {@code target}. */
	private static void look(TestServerContext server, Vec3 eye, Vec3 target) {
		Vec3 d = target.subtract(eye);
		float yaw = (float) (Mth.atan2(-d.x, d.z) * Mth.RAD_TO_DEG);
		float pitch = (float) (-Mth.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)) * Mth.RAD_TO_DEG);
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f %.2f %.2f", eye.x, eye.y - 1.62, eye.z, yaw, pitch));
	}
}
