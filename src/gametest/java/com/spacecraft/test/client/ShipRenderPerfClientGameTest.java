package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.ship.ShipMesh;
import com.spacecraft.client.render.ship.ShipMeshCompiler;
import com.spacecraft.client.render.ship.ShipRenderStats;
import com.spacecraft.client.render.ship.ShipSectionMesh;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.PerfShips;
import java.util.Arrays;
import java.util.Locale;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Banc de rendu des vaisseaux (P8 lot F, F0 ; P8_DESIGN §9.1 et §16) : pour un vaisseau de 1 000 blocs (cube en couches
 * armure/verre) puis de 5 000 blocs (coque 24 × 12 × 32 avec ponts et cloisons, {@link PerfShips}), sans pack de shaders :
 * <ul>
 *   <li>maillage complet synchrone (meilleur de 5) et mémoire des maillages ;</li>
 *   <li>coût processeur par image en régime établi : extraction + émission ({@link ShipRenderStats}) ;</li>
 *   <li>reconstruction complète pendant le rendu, chemins synchrone et asynchrone : images et durée jusqu'à un maillage à jour,
 *       coût du maillage sur le fil de rendu par image ;</li>
 *   <li>reconstruction après la modification d'un bloc (appliquée côté client, puis annulée), mêmes mesures.</li>
 * </ul>
 * Résultats journalisés {@code [ShipPerf]} ; les assertions gardent une marge ×3 sur les cibles (régressions grossières).
 */
public class ShipRenderPerfClientGameTest implements FabricClientGameTest {
	private static final int WARMUP_FRAMES = 30;
	private static final int MEASURED_FRAMES = 120;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		try {
			runBench(context);
		} finally {
			ShipSettings.gravityEnabled = gravity;
		}
	}

	private void runBench(ClientGameTestContext context) {
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode spectator @a");
			context.waitTicks(5);

			bench(context, world, "1000 blocs (cube 10³ armure/verre)", PerfShips::cube1000, 1000,
				new BlockPos(0, -55, 20), new Vec3(-9.0, -43.0, 9.0), new BlockPos(5, 4, 5), 6.0);
			bench(context, world, "5000 blocs (coque 24×12×32, ponts et cloisons)", PerfShips::hull5000, PerfShips.HULL_BLOCKS,
				new BlockPos(0, -55, 20), new Vec3(-18.0, -34.0, 2.0), new BlockPos(16, 5, 12), 6.0);
		}
	}

	/**
	 * Mesures d'un vaisseau créé côté serveur (sans plafond d'assemblage) à {@code origin}, vu depuis {@code eye}.
	 * {@code probe} : bloc local modifié pour la mesure de reconstruction après une modification.
	 */
	private static void bench(ClientGameTestContext context, TestSingleplayerContext world, String label, Supplier<ShipBlockStorage> layout,
		int blocks, BlockPos origin, Vec3 eye, BlockPos probe, double frameBudgetMs) {
		TestServerContext server = world.getServer();
		int id = server.computeOnServer(s -> {
			ServerLevel level = s.overworld();
			ShipEntity ship = ShipEntity.create(level, layout.get(), origin);
			if (!level.addFreshEntity(ship)) {
				throw new AssertionError("ajout du vaisseau de référence refusé");
			}
			return ship.getId();
		});
		ShipBlockStorage reference = layout.get();
		Vec3 center = new Vec3(origin.getX(), origin.getY(), origin.getZ()).add(boundsCenter(reference));
		look(server, eye, center);
		context.waitFor(minecraft -> {
			ShipEntity ship = clientShip(minecraft, id);
			return ship != null && ship.getStorage().blockCount() == blocks && settled(state(ship).mesh());
		}, 600);
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "perf_" + blocks + "_blocs");

		// Maillage complet synchrone (meilleur de 5), quads, mémoire.
		String meshReport = context.computeOnClient(minecraft -> {
			ShipEntity ship = clientShip(minecraft, id);
			ShipMesh mesh = state(ship).mesh();
			long[] runs = new long[5];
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
			return String.format(Locale.ROOT, "%d sections, %d quads, maillage complet synchrone %.2f ms (médiane %.2f), mémoire %.0f Kio "
					+ "(dont lumière interne %.0f Kio, dernier calcul %.3f ms)", mesh.sections().size(), quads, runs[0] / 1.0e6, runs[2] / 1.0e6,
				mesh.memoryBytes() / 1024.0, mesh.light().memoryBytes() / 1024.0, mesh.lastLightComputeNanos() / 1.0e6);
		});
		SpaceCraft.LOGGER.info("[ShipPerf] rendu client, {} : {}", label, meshReport);

		// Régime établi : extraction + émission par image.
		context.waitTicks(WARMUP_FRAMES);
		long gcBefore = gcCount();
		context.runOnClient(minecraft -> ShipRenderStats.startRecording());
		context.waitTicks(MEASURED_FRAMES);
		ShipRenderStats.Recording steady = context.computeOnClient(minecraft -> ShipRenderStats.stopRecording());
		long gcs = gcCount() - gcBefore;
		double[] extract = millis(steady.extract());
		double[] emit = millis(steady.emit());
		double[] total = sum(extract, emit);
		long[] quads = steady.quads().clone();
		Arrays.sort(quads);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipPerf] rendu client, %s : par image (%d images, %d ticks, %d GC, quads émis %d à %d) "
				+ "extraction %s ; émission %s ; total %s (cible 2 ms pour 5 000 blocs)", label, steady.frames(), MEASURED_FRAMES, gcs,
			quads.length == 0 ? 0 : quads[0], quads.length == 0 ? 0 : quads[quads.length - 1], describe(extract), describe(emit), describe(total)));
		if (steady.frames() < MEASURED_FRAMES / 2) {
			throw new AssertionError("Trop peu d'images mesurées : " + steady.frames());
		}
		// Cible : 2 ms par image pour 5 000 blocs (§16), marge ×3.
		if (percentile(total, 0.5) > frameBudgetMs) {
			throw new AssertionError("Rendu du vaisseau de " + blocks + " blocs trop coûteux : " + describe(total));
		}

		// Reconstructions pendant le rendu, chemin synchrone (celui d'avant le lot F) puis asynchrone : tout le vaisseau, puis la
		// modification d'un bloc (côté client) et son retour à l'état d'origine.
		BlockState original = reference.getBlockState(probe);
		BlockState changed = original.isAir() ? Blocks.GLASS.defaultBlockState() : Blocks.AIR.defaultBlockState();
		try {
			for (boolean async : new boolean[] {false, true}) {
				context.runOnClient(minecraft -> ShipMeshCompiler.setAsyncOverride(async));
				String path = async ? "asynchrone" : "synchrone";
				Rebuild full = measureRebuild(context, id, minecraft -> {
					ShipEntity ship = clientShip(minecraft, id);
					state(ship).mesh().markAllDirty(ship.getStorage());
				});
				SpaceCraft.LOGGER.info("[ShipPerf] rendu client, {} : reconstruction complète, {} : {}", label, path, full);
				Rebuild edit = measureRebuild(context, id, minecraft -> setClientBlock(clientShip(minecraft, id), probe, changed));
				SpaceCraft.LOGGER.info("[ShipPerf] rendu client, {} : modification d'un bloc, {} : {}", label, path, edit);
				measureRebuild(context, id, minecraft -> setClientBlock(clientShip(minecraft, id), probe, original));
				if (async) {
					// Cibles (§16) : reconstruction complète prête en 1,5 s, fil de rendu ≤ 0,5 ms par image ; marge ×3.
					if (full.wallMs() > 4500.0) {
						throw new AssertionError("Reconstruction asynchrone complète trop lente : " + full);
					}
					if (full.meshP95() > 1.5 || edit.meshP95() > 1.5) {
						throw new AssertionError("Maillage asynchrone trop coûteux sur le fil de rendu : " + full + " / " + edit);
					}
				}
			}
		} finally {
			context.runOnClient(minecraft -> ShipMeshCompiler.setAsyncOverride(null));
		}
		String sync = context.computeOnClient(minecraft -> {
			ShipEntity ship = clientShip(minecraft, id);
			ShipMesh mesh = state(ship).mesh();
			setClientBlock(ship, probe, changed);
			mesh.rebuild(ship, minecraft.level, Long.MAX_VALUE);
			String result = String.format(Locale.ROOT, "%d sections en %.3f ms", mesh.lastBuiltSections(), mesh.lastBuildNanos() / 1.0e6);
			setClientBlock(ship, probe, original);
			mesh.rebuild(ship, minecraft.level, Long.MAX_VALUE);
			return result;
		});
		SpaceCraft.LOGGER.info("[ShipPerf] rendu client, {} : modification d'un bloc, reconstruction synchrone immédiate {}", label, sync);

		if (blocks >= PerfShips.HULL_BLOCKS) {
			// Lumière interne (F3) : douze lanternes posées d'un coup dans les compartiments (côté client), puis une seule retirée.
			long[] lanterns = new long[12];
			int count = 0;
			for (int x : new int[] {4, 12, 20}) {
				for (int z : new int[] {4, 12, 20, 28}) {
					lanterns[count++] = BlockPos.asLong(x, 4, z);
				}
			}
			BlockState[] lit = new BlockState[lanterns.length];
			BlockState[] air = new BlockState[lanterns.length];
			Arrays.fill(lit, Blocks.LANTERN.defaultBlockState());
			Arrays.fill(air, Blocks.AIR.defaultBlockState());
			Rebuild placed = measureRebuild(context, id, minecraft -> clientShip(minecraft, id).applyBlockChanges(lanterns, lit, new int[lanterns.length]));
			String field = context.computeOnClient(minecraft -> {
				ShipMesh mesh = state(clientShip(minecraft, id)).mesh();
				return String.format(Locale.ROOT, "%d cases éclairées, %.0f Kio", mesh.light().litCells(), mesh.light().memoryBytes() / 1024.0);
			});
			SpaceCraft.LOGGER.info("[ShipPerf] rendu client, {} : 12 lanternes posées (lumière interne {}) : {}", label, field, placed);
			Rebuild removed = measureRebuild(context, id, minecraft -> clientShip(minecraft, id).applyBlockChanges(new long[] {lanterns[5]},
				new BlockState[] {Blocks.AIR.defaultBlockState()}, new int[1]));
			SpaceCraft.LOGGER.info("[ShipPerf] rendu client, {} : une lanterne retirée : {}", label, removed);
			measureRebuild(context, id, minecraft -> clientShip(minecraft, id).applyBlockChanges(lanterns, air, new int[lanterns.length]));
		}

		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).byId(id);
			if (ship != null) {
				ship.discard();
			}
		});
		context.waitTicks(5);
	}

	/** Mesures d'une reconstruction pendant le rendu. */
	private record Rebuild(int frames, double wallMs, double meshMax, double meshP95, double meshMean, double extractMax, double batchMs,
		double snapshotMs, double lightMs) {
		@Override
		public String toString() {
			return String.format(Locale.ROOT, "à jour en %d images, %.1f ms (lot asynchrone %.1f ms, instantanés %.3f ms, lumière %.3f ms) ; maillage "
					+ "sur le fil de rendu par image max %.3f ms, p95 %.3f ms, moyenne %.3f ms ; extraction max %.3f ms", frames, wallMs, batchMs,
				snapshotMs, lightMs, meshMax, meshP95, meshMean, extractMax);
		}
	}

	/**
	 * Applique {@code change} sur le client, puis attend un maillage à jour ({@link ShipMesh#isSettled}) en comptant les images :
	 * durée, coût du maillage sur le fil de rendu par image, coût total de l'extraction.
	 */
	private static Rebuild measureRebuild(ClientGameTestContext context, int id, java.util.function.Consumer<Minecraft> change) {
		long start = context.computeOnClient(minecraft -> {
			ShipRenderStats.startRecording();
			change.accept(minecraft);
			return System.nanoTime();
		});
		long end = 0L;
		for (int tick = 0; tick < 400 && end == 0L; tick++) {
			context.waitTick();
			end = context.computeOnClient(minecraft -> settled(state(clientShip(minecraft, id)).mesh()) ? System.nanoTime() : 0L);
		}
		ShipRenderStats.Recording recording = context.computeOnClient(minecraft -> ShipRenderStats.stopRecording());
		if (end == 0L) {
			throw new AssertionError("Maillage jamais à jour après la reconstruction");
		}
		double[] timings = context.computeOnClient(minecraft -> {
			ShipMesh shipMesh = state(clientShip(minecraft, id)).mesh();
			return new double[] {shipMesh.lastBatchNanos() / 1.0e6, shipMesh.lastSnapshotNanos() / 1.0e6, shipMesh.lastLightComputeNanos() / 1.0e6};
		});
		double[] mesh = millis(recording.mesh());
		double[] extract = millis(recording.extract());
		return new Rebuild(recording.frames(), (end - start) / 1.0e6, max(mesh), percentile(mesh, 0.95), mean(mesh), max(extract), timings[0],
			timings[1], timings[2]);
	}

	private static void setClientBlock(ShipEntity ship, BlockPos local, BlockState state) {
		ship.applyBlockChanges(new long[] {local.asLong()}, new BlockState[] {state}, new int[1]);
	}

	static boolean settled(ShipMesh mesh) {
		return mesh.isSettled();
	}

	private static ShipEntity clientShip(Minecraft minecraft, int id) {
		return minecraft.level == null ? null : ShipManager.get(minecraft.level).byId(id);
	}

	private static ClientShipState state(ShipEntity ship) {
		return (ClientShipState) ship.getClientExtension();
	}

	private static Vec3 boundsCenter(ShipBlockStorage storage) {
		var bounds = storage.bounds();
		return new Vec3((bounds.minX() + bounds.maxX() + 1) * 0.5, (bounds.minY() + bounds.maxY() + 1) * 0.5, (bounds.minZ() + bounds.maxZ() + 1) * 0.5);
	}

	private static void look(TestServerContext server, Vec3 eye, Vec3 target) {
		Vec3 d = target.subtract(eye);
		float yaw = (float) (Mth.atan2(-d.x, d.z) * Mth.RAD_TO_DEG);
		float pitch = (float) (-Mth.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)) * Mth.RAD_TO_DEG);
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f %.2f %.2f", eye.x, eye.y - 1.62, eye.z, yaw, pitch));
	}

	// --- Statistiques ---------------------------------------------------------------------------

	private static long gcCount() {
		long count = 0L;
		for (java.lang.management.GarbageCollectorMXBean bean : java.lang.management.ManagementFactory.getGarbageCollectorMXBeans()) {
			count += Math.max(0L, bean.getCollectionCount());
		}
		return count;
	}


	private static double[] millis(long[] nanos) {
		double[] values = new double[nanos.length];
		for (int i = 0; i < nanos.length; i++) {
			values[i] = nanos[i] / 1.0e6;
		}
		return values;
	}

	private static double[] sum(double[] a, double[] b) {
		double[] values = new double[Math.min(a.length, b.length)];
		for (int i = 0; i < values.length; i++) {
			values[i] = a[i] + b[i];
		}
		return values;
	}

	static double percentile(double[] values, double p) {
		if (values.length == 0) {
			return 0.0;
		}
		double[] sorted = values.clone();
		Arrays.sort(sorted);
		return sorted[(int) Math.min(sorted.length - 1, Math.floor(p * sorted.length))];
	}

	static double max(double[] values) {
		return Arrays.stream(values).max().orElse(0.0);
	}

	static double mean(double[] values) {
		return Arrays.stream(values).average().orElse(0.0);
	}

	static String describe(double[] values) {
		return String.format(Locale.ROOT, "médiane %.3f ms, p75 %.3f ms, p95 %.3f ms, max %.3f ms", percentile(values, 0.5), percentile(values, 0.75),
			percentile(values, 0.95), max(values));
	}
}
