package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.ship.ShipMesh;
import com.spacecraft.client.render.ship.ShipMeshCompiler;
import com.spacecraft.client.render.ship.ShipSectionMesh;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.content.block.armor.ArmorMaterial;
import com.spacecraft.content.block.armor.ArmorShapeBlock;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.PerfShips;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Maillage asynchrone des vaisseaux (P8 lot F1, P8_DESIGN §9.2 et §15) sur le vaisseau de 5 000 blocs du banc
 * ({@link PerfShips#hull5000()}) :
 * <ol>
 *   <li>captures et géométrie identiques entre les chemins asynchrone et synchrone ;</li>
 *   <li>rafale de modifications à cheval sur les limites de section (armure ↔ verre, lanternes) pendant que le vaisseau
 *       tourne : aucun échec, contenu client identique au serveur, maillage final identique au bit près à un maillage refait
 *       de zéro (aucune course), captures pendant la rafale (aucune déchirure visible) ;</li>
 *   <li>rechargement des ressources (F3 + T) pendant un lot en vol : aucun échec, maillage refait, capture identique.</li>
 * </ol>
 */
public class ShipMeshAsyncClientGameTest implements FabricClientGameTest {
	private static final BlockPos ORIGIN = new BlockPos(0, -55, 20);
	private static final Vec3 EYE = new Vec3(-18.0, -34.0, 2.0);
	/** Écart toléré entre deux captures de la même scène (§15, F1 : 0,5 % des pixels au-delà de 6 par canal). */
	private static final double MAX_DIFFERENT_PERCENT = 0.5;
	private static final int PIXEL_TOLERANCE = 6;
	private static final int STRESS_TICKS = 80;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		try {
			run(context);
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> ShipMeshCompiler.setAsyncOverride(null));
		}
	}

	private void run(ClientGameTestContext context) {
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode spectator @a");
			int id = server.computeOnServer(s -> {
				ShipEntity ship = ShipEntity.create(s.overworld(), PerfShips.hull5000(), ORIGIN);
				if (!s.overworld().addFreshEntity(ship)) {
					throw new AssertionError("ajout du vaisseau refusé");
				}
				return ship.getId();
			});
			look(server, EYE, new Vec3(ORIGIN.getX() + 12.0, ORIGIN.getY() + 6.0, ORIGIN.getZ() + 16.0));
			context.waitFor(minecraft -> {
				ShipEntity ship = clientShip(minecraft, id);
				return ship != null && ship.getStorage().blockCount() == PerfShips.HULL_BLOCKS && mesh(ship).isSettled();
			}, 600);
			context.waitTicks(5);
			world.getConnection().waitForChunksRender();
			// Fondu d'apparition des sections de terrain (et des entités qu'elles portent) terminé avant de comparer des captures.
			context.waitTicks(40);

			asyncMatchesSync(context, server, id);
			stress(context, server, id);
			resourceReload(context, server, id);

			server.runOnServer(s -> {
				ShipEntity ship = ShipManager.get(s.overworld()).byId(id);
				if (ship != null) {
					ship.discard();
				}
			});
			context.waitTicks(5);
		}
	}

	/**
	 * Capture comparable : caméra replacée juste avant (dans la campagne complète, un test précédent peut laisser le joueur
	 * dériver d'une fraction de pixel entre deux captures).
	 */
	private static Path capture(ClientGameTestContext context, TestServerContext server, String name) {
		Vec3 target = new Vec3(ORIGIN.getX() + 12.0, ORIGIN.getY() + 6.0, ORIGIN.getZ() + 16.0);
		look(server, EYE, target);
		context.waitTicks(2);
		Vec3 d = target.subtract(EYE);
		float yaw = Math.round(Mth.atan2(-d.x, d.z) * Mth.RAD_TO_DEG * 100.0) / 100.0F;
		float pitch = Math.round(-Mth.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)) * Mth.RAD_TO_DEG * 100.0) / 100.0F;
		context.runOnClient(minecraft -> {
			// Caméra figée : souris libérée (elle ne tourne plus le joueur), orientation exacte, aucune vitesse.
			minecraft.mouseHandler.releaseMouse();
			minecraft.player.setDeltaMovement(Vec3.ZERO);
			minecraft.player.setYRot(yaw);
			minecraft.player.setXRot(pitch);
			minecraft.player.setOldPosAndRot();
		});
		return Shots.take(context, name);
	}

	/** Mêmes captures et même géométrie, section par section, entre le maillage asynchrone et le synchrone. */
	private static void asyncMatchesSync(ClientGameTestContext context, TestServerContext server, int id) {
		Path async = capture(context, server, "async_01_asynchrone");
		Long2ObjectOpenHashMap<ShipSectionMesh> asyncMeshes = context.computeOnClient(minecraft -> {
			ShipEntity ship = clientShip(minecraft, id);
			Long2ObjectOpenHashMap<ShipSectionMesh> copy = installed(ship);
			ShipMeshCompiler.setAsyncOverride(false);
			mesh(ship).markAllDirty(ship.getStorage());
			return copy;
		});
		context.waitFor(minecraft -> mesh(clientShip(minecraft, id)).isSettled(), 200);
		Path sync = capture(context, server, "async_02_synchrone");
		String geometry = context.computeOnClient(minecraft -> compareGeometry(asyncMeshes, installed(clientShip(minecraft, id))));
		context.runOnClient(minecraft -> ShipMeshCompiler.setAsyncOverride(true));
		ShipMeshes.Difference difference = ShipMeshes.compare(async, sync, PIXEL_TOLERANCE);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipMeshTest] asynchrone / synchrone : %.3f %% des pixels (écart max %d) ; géométrie : %s",
			difference.percent(), difference.maxDelta(), geometry));
		if (difference.percent() > MAX_DIFFERENT_PERCENT || !geometry.startsWith("identique")) {
			throw new AssertionError("Maillages asynchrone et synchrone différents : " + difference + ", " + geometry);
		}
	}

	/**
	 * Rafale : à chaque tick, six blocs tirés parmi ceux qui bordent les limites de section (x = 15/16, z = 15/16) passent
	 * d'armure à verre, de verre à forme d'armure (faces inclinées) puis de forme à armure, et toutes les dix ticks une lanterne apparaît ou disparaît près d'une limite (lumière
	 * interne refaite) ; le vaisseau tourne pendant ce temps.
	 */
	private static void stress(ClientGameTestContext context, TestServerContext server, int id) {
		List<BlockPos> targets = borderBlocks();
		BlockPos lantern = new BlockPos(15, 4, 15);
		server.runCommand(String.format(Locale.ROOT, "spacecraft ship spin %d 0.05 0.35 0.02", id));
		Random random = new Random(1234L);
		int[] batches = new int[2];
		batches[0] = context.computeOnClient(minecraft -> mesh(clientShip(minecraft, id)).installedBatches());
		for (int tick = 0; tick < STRESS_TICKS; tick++) {
			List<BlockPos> picks = new ArrayList<>();
			for (int i = 0; i < 6; i++) {
				picks.add(targets.get(random.nextInt(targets.size())));
			}
			boolean toggleLantern = tick % 10 == 0;
			server.runOnServer(s -> {
				ShipEntity ship = serverShip(s, id);
				for (BlockPos pos : picks) {
					BlockState current = ship.getStorage().getBlockState(pos);
					// Cycle armure → verre → forme d'armure (orientation selon la case : faces inclinées, ombrage par normale) → armure.
					BlockState next;
					if (current.is(Blocks.GLASS)) {
						ArmorShape shape = ArmorShape.values()[Math.floorMod(pos.hashCode(), ArmorShape.values().length)];
						ArmorShapeBlock block = (ArmorShapeBlock) ModBlocks.armorShape(ArmorMaterial.LIGHT, shape);
						next = block.oriented(block.defaultBlockState(), ShapeOrientation.byOrdinal(Math.floorMod(pos.hashCode() >> 3, 24)));
					} else if (current.getBlock() instanceof ArmorShapeBlock) {
						next = ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
					} else {
						next = Blocks.GLASS.defaultBlockState();
					}
					ship.setBlockState(pos, next);
				}
				if (toggleLantern) {
					BlockState current = ship.getStorage().getBlockState(lantern);
					ship.setBlockState(lantern, current.isAir() ? Blocks.LANTERN.defaultBlockState() : Blocks.AIR.defaultBlockState());
				}
			});
			context.waitTick();
			if (tick == 25 || tick == 55) {
				// Capture de l'image courante, sans attendre la fin des lots en vol.
				Shots.takeFromFrame(context, "async_03_rafale_" + tick);
			}
		}
		server.runCommand(String.format(Locale.ROOT, "spacecraft ship stop %d", id));
		// Le client reçoit les derniers changements, puis son maillage se stabilise.
		context.waitTicks(10);
		context.waitFor(minecraft -> mesh(clientShip(minecraft, id)).isSettled(), 100);
		String contents = compareContents(context, server, id);
		String result = context.computeOnClient(minecraft -> {
			ShipEntity ship = clientShip(minecraft, id);
			ShipMesh mesh = mesh(ship);
			Long2ObjectOpenHashMap<ShipSectionMesh> asyncMeshes = installed(ship);
			batches[1] = mesh.installedBatches();
			int rejected = mesh.rejectedSections();
			int failures = mesh.failures();
			// Référence : tout refait de zéro sur ce thread, avec le même contenu final.
			mesh.markAllDirty(ship.getStorage());
			mesh.rebuild(ship, minecraft.level, Long.MAX_VALUE);
			return String.format(Locale.ROOT, "%s ; lots installés %d, sections refusées (périmées) %d, échecs %d, lumière interne %d cases éclairées",
				compareGeometry(asyncMeshes, installed(ship)), batches[1] - batches[0], rejected, failures, mesh.light().litCells());
		});
		SpaceCraft.LOGGER.info("[ShipMeshTest] rafale de {} ticks en rotation : contenu {} ; maillage final {}", STRESS_TICKS, contents, result);
		if (!contents.startsWith("identique") || !result.startsWith("identique") || !result.contains("échecs 0")) {
			throw new AssertionError("Rafale : contenu " + contents + " ; maillage " + result);
		}
		context.runOnClient(minecraft -> {
			ShipEntity ship = clientShip(minecraft, id);
			mesh(ship).markAllDirty(ship.getStorage());
		});
		look(server, EYE, new Vec3(ORIGIN.getX() + 12.0, ORIGIN.getY() + 6.0, ORIGIN.getZ() + 16.0));
		context.waitTicks(3);
		Shots.take(context, "async_04_apres_rafale");
	}

	/** Rechargement des ressources (F3 + T) avec un lot en vol : aucun échec, maillage refait sur le nouvel atlas, même image. */
	private static void resourceReload(ClientGameTestContext context, TestServerContext server, int id) {
		Path before = capture(context, server, "async_05_avant_rechargement");
		AtomicReference<CompletableFuture<Void>> reload = new AtomicReference<>();
		int batchesBefore = context.computeOnClient(minecraft -> {
			ShipEntity ship = clientShip(minecraft, id);
			mesh(ship).markAllDirty(ship.getStorage());
			reload.set(minecraft.reloadResourcePacks());
			return mesh(ship).installedBatches();
		});
		context.waitFor(minecraft -> reload.get().isDone() && minecraft.gui.overlay() == null, 1200);
		context.waitTicks(5);
		context.waitFor(minecraft -> mesh(clientShip(minecraft, id)).isSettled(), 200);
		String state = context.computeOnClient(minecraft -> {
			ShipMesh mesh = mesh(clientShip(minecraft, id));
			return String.format(Locale.ROOT, "%d sections, %d lots installés depuis, %d échecs", mesh.sections().size(),
				mesh.installedBatches() - batchesBefore, mesh.failures());
		});
		Path after = capture(context, server, "async_06_apres_rechargement");
		ShipMeshes.Difference difference = ShipMeshes.compare(before, after, PIXEL_TOLERANCE);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipMeshTest] rechargement des ressources : %s ; avant/après %.3f %% des pixels (écart max %d)",
			state, difference.percent(), difference.maxDelta()));
		if (!state.endsWith(" 0 échecs") || state.startsWith("0 sections") || difference.percent() > MAX_DIFFERENT_PERCENT) {
			throw new AssertionError("Rechargement des ressources : " + state + ", " + difference);
		}
	}

	/** Blocs de la coque et des cloisons qui bordent les limites de section x = 16 et z = 16. */
	private static List<BlockPos> borderBlocks() {
		ShipBlockStorage layout = PerfShips.hull5000();
		List<BlockPos> blocks = new ArrayList<>();
		layout.forEachBlock((x, y, z, state) -> {
			boolean border = x == 15 || x == 16 || z == 15 || z == 16;
			if (border && (state.is(ModBlocks.LIGHT_ARMOR_BLOCK) || state.is(Blocks.GLASS))) {
				blocks.add(new BlockPos(x, y, z));
			}
		});
		blocks.sort((a, b) -> Long.compare(a.asLong(), b.asLong()));
		return blocks;
	}

	private static String compareContents(ClientGameTestContext context, TestServerContext server, int id) {
		List<String> serverBlocks = server.computeOnServer(s -> describe(serverShip(s, id).getStorage()));
		List<String> clientBlocks = context.computeOnClient(minecraft -> describe(clientShip(minecraft, id).getStorage()));
		if (serverBlocks.equals(clientBlocks)) {
			return "identique (" + clientBlocks.size() + " blocs)";
		}
		int differences = 0;
		for (int i = 0; i < Math.min(serverBlocks.size(), clientBlocks.size()); i++) {
			if (!serverBlocks.get(i).equals(clientBlocks.get(i))) {
				differences++;
			}
		}
		return "différent : serveur " + serverBlocks.size() + " blocs, client " + clientBlocks.size() + ", " + differences + " écarts";
	}

	private static List<String> describe(ShipBlockStorage storage) {
		List<String> blocks = new ArrayList<>();
		storage.forEachBlock((x, y, z, state) -> blocks.add(x + "," + y + "," + z + "=" + state));
		blocks.sort(String::compareTo);
		return blocks;
	}

	private static Long2ObjectOpenHashMap<ShipSectionMesh> installed(ShipEntity ship) {
		Long2ObjectOpenHashMap<ShipSectionMesh> copy = new Long2ObjectOpenHashMap<>();
		for (ShipSectionMesh section : mesh(ship).sections()) {
			copy.put(section.sectionKey(), section);
		}
		return copy;
	}

	private static String compareGeometry(Long2ObjectOpenHashMap<ShipSectionMesh> first, Long2ObjectOpenHashMap<ShipSectionMesh> second) {
		if (!first.keySet().equals(second.keySet())) {
			return "sections différentes : " + first.keySet() + " / " + second.keySet();
		}
		int quads = 0;
		for (ShipSectionMesh section : first.values()) {
			ShipSectionMesh other = second.get(section.sectionKey());
			if (!section.contentEquals(other)) {
				return "section " + BlockPos.of(section.sectionKey()) + " différente (" + section.quadCount() + " / " + other.quadCount() + " quads)";
			}
			quads += section.quadCount();
		}
		return "identique (" + first.size() + " sections, " + quads + " quads)";
	}

	private static ShipEntity clientShip(Minecraft minecraft, int id) {
		return minecraft.level == null ? null : ShipManager.get(minecraft.level).byId(id);
	}

	private static ShipEntity serverShip(MinecraftServer server, int id) {
		ServerLevel level = server.overworld();
		ShipEntity ship = ShipManager.get(level).byId(id);
		if (ship == null) {
			throw new AssertionError("vaisseau " + id + " introuvable côté serveur");
		}
		return ship;
	}

	private static ShipMesh mesh(ShipEntity ship) {
		return ((ClientShipState) ship.getClientExtension()).mesh();
	}

	private static void look(TestServerContext server, Vec3 eye, Vec3 target) {
		Vec3 d = target.subtract(eye);
		float yaw = (float) (Mth.atan2(-d.x, d.z) * Mth.RAD_TO_DEG);
		float pitch = (float) (-Mth.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)) * Mth.RAD_TO_DEG);
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f %.2f %.2f", eye.x, eye.y - 1.62, eye.z, yaw, pitch));
	}
}
