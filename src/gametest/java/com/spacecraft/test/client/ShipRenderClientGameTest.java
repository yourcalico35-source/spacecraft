package com.spacecraft.test.client;

import com.mojang.blaze3d.vertex.VertexConsumer;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.render.ship.ShipLayerMesh;
import com.spacecraft.client.render.ship.ShipSectionMesh;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.world.TestWorldSave;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.Container;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.phys.AABB;
import org.joml.Matrix4f;

/**
 * Vérification visuelle du rendu des vaisseaux (captures dans build/run/clientGameTest/screenshots), sous deux
 * angles : avant/après assemblage (doivent être identiques), en vol avec rotation, de nuit, après rechargement
 * du monde (identique à avant la fermeture) et après désassemblage. Vérifie aussi qu'aucun item n'est perdu
 * et mesure le coût du maillage d'un vaisseau d'environ 1000 blocs.
 *
 * <p>P8, lot G : l'origine des graines de modèle du serveur doit être celle du client ({@code ShipContentsPayload#seedOrigin}),
 * sans quoi les blocs à variantes aléatoires (rotations et miroir de la pierre, de l'herbe, de la terre, du netherrack)
 * changeaient d'aspect à l'assemblage. Aucun membre de grille par défaut n'a de telles variantes (un pack de données peut en
 * ajouter au tag) : un pavé de ces blocs est mis en vaisseau comme le ferait l'assemblage (même origine), captures
 * {@code ship_10_graines_monde} et {@code ship_11_graines_vaisseau} comparées.
 */
public class ShipRenderClientGameTest implements FabricClientGameTest {
	/** Écart par canal (0-255) au-delà duquel un pixel est compté comme différent. */
	private static final int PIXEL_TOLERANCE = 6;
	/**
	 * Part maximale des pixels différents entre le pavé dans le monde et en vaisseau (rendu d'entité : bords, occlusion ambiante
	 * et ombre portée diffèrent un peu ; des variantes changées touchent la plupart des faces du pavé).
	 */
	private static final double MAX_VARIANT_DIFFERENCE_PERCENT = 6.0;
	/** Vue A : trois quarts arrière, en surplomb. Vue B : trois quarts avant (laine, verres, fenêtre). */
	private static final String VIEW_A = "tp @a 12 -50 15 129.8 24";
	private static final String VIEW_B = "tp @a -5 -54 -8 -32 20";

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		// Test de rendu, pas de physique : sans cela la gravité ferait tomber le vaisseau assemblé au-dessus du sol
		// (comparaisons avant/après faussées) et la montée lente ne serait plus régulière.
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		try {
			runRenderTest(context);
		} finally {
			ShipSettings.gravityEnabled = gravity;
		}
	}

	private void runRenderTest(ClientGameTestContext context) {
		// Pas d'interface (chat des commandes, barre d'items) : captures comparables au pixel près.
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		TestWorldSave save;
		List<Path> stopped;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			save = world.getWorldSave();
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("gamemode spectator @a");
			server.runCommand(VIEW_A);
			context.waitTicks(5);
			buildShip(server);
			context.waitTicks(10);
			List<Path> before = capture(context, world, "01_avant_assemblage");

			server.runCommand("spacecraft ship assemble 0 -57 0");
			context.waitTicks(10);
			List<Path> after = capture(context, world, "02_apres_assemblage");
			compare(before, after, "avant/après assemblage");
			checkSeedOrigin(context, server, "après assemblage");
			logShips(context, "après assemblage");

			// Montée lente et rotation (surtout autour de la verticale, un peu de roulis).
			server.runCommand(VIEW_A);
			context.waitTick();
			server.runCommand("spacecraft ship velocity nearest 0 1 0");
			server.runCommand("spacecraft ship spin nearest 0.1 0.5 0");
			context.waitTicks(10);
			Shots.take(context, "ship_03_vol_0.5s_A");
			checkSmoothClimb(context);
			context.waitTicks(10);
			Shots.take(context, "ship_04_vol_1.5s_A");
			context.waitTicks(30);
			Shots.take(context, "ship_05_vol_3s_A");

			server.runCommand("spacecraft ship stop nearest");
			context.waitTicks(10);
			checkBlockDelta(context, world);
			stopped = capture(context, world, "06_arrete");
			logShips(context, "à l'arrêt");

			server.runCommand("time set midnight");
			context.waitTicks(5);
			capture(context, world, "07_nuit");
			server.runCommand("time set noon");
			context.waitTicks(5);
		}

		try (TestSingleplayerContext world = save.open()) {
			world.getConnection().waitForChunksRender();
			context.waitTicks(20);
			List<Path> reloaded = capture(context, world, "08_apres_rechargement");
			compare(stopped, reloaded, "avant fermeture/après rechargement");
			checkSeedOrigin(context, world.getServer(), "après rechargement");
			logShips(context, "après rechargement");

			world.getServer().runCommand("spacecraft ship disassemble nearest");
			context.waitTicks(10);
			capture(context, world, "09_apres_desassemblage");
			checkItems(world.getServer());

			benchmark(context, world);
			checkModelVariants(context, world);
		}
	}

	/**
	 * Fluidité côté client : à 1 m/s vers le haut, la hauteur de rendu échantillonnée à chaque demi-tick doit
	 * progresser régulièrement de 0,025 bloc (ni saut, ni arrêt), malgré le passage par le réseau.
	 */
	private static void checkSmoothClimb(ClientGameTestContext context) {
		List<Double> heights = new ArrayList<>();
		for (int tick = 0; tick < 10; tick++) {
			heights.addAll(context.computeOnClient(minecraft -> {
				ShipEntity ship = ShipManager.get(minecraft.level).ships().iterator().next();
				ClientShipState state = (ClientShipState) ship.getClientExtension();
				return List.of(state.renderTransform(0.0F).position().y(), state.renderTransform(0.5F).position().y());
			}));
			context.waitTick();
		}
		StringBuilder steps = new StringBuilder();
		boolean smooth = true;
		for (int i = 1; i < heights.size(); i++) {
			double step = heights.get(i) - heights.get(i - 1);
			steps.append(String.format(Locale.ROOT, "%.4f ", step));
			smooth &= step > 0.015 && step < 0.035;
		}
		SpaceCraft.LOGGER.info("[ShipRenderTest] pas de hauteur de rendu par demi-tick : {}", steps);
		if (!smooth) {
			throw new AssertionError("Mouvement client saccadé : " + steps);
		}
	}

	/**
	 * Delta de blocs : un bloc d'or ajouté côté serveur sur le toit (repère local) arrive au client au tick
	 * suivant et apparaît dans le maillage, puis disparaît quand on le retire.
	 */
	private static void checkBlockDelta(ClientGameTestContext context, TestSingleplayerContext world) {
		BlockPos local = new BlockPos(2, 3, 6);
		for (boolean add : new boolean[] {true, false}) {
			world.getServer().runOnServer(server -> {
				ShipEntity ship = ShipManager.get(server.overworld()).ships().iterator().next();
				ship.setBlockState(local, add ? Blocks.GOLD_BLOCK.defaultBlockState() : Blocks.AIR.defaultBlockState());
			});
			context.waitTicks(2);
			String clientState = context.computeOnClient(minecraft -> {
				ShipEntity ship = ShipManager.get(minecraft.level).ships().iterator().next();
				return ship.getStorage().getBlockState(local) + " / " + ship.getStorage().blockCount() + " blocs";
			});
			SpaceCraft.LOGGER.info("[ShipRenderTest] delta {} : client = {}", add ? "ajout" : "retrait", clientState);
			if (clientState.contains("gold_block") != add) {
				throw new AssertionError("Delta de bloc non reçu par le client : " + clientState);
			}
			if (add) {
				capture(context, world, "06_bloc_ajoute");
			}
		}
	}

	/** Capture sous les deux angles ; renvoie [A, B]. */
	private static List<Path> capture(ClientGameTestContext context, TestSingleplayerContext world, String name) {
		List<Path> paths = new ArrayList<>(2);
		for (String[] view : new String[][] {{VIEW_A, "A"}, {VIEW_B, "B"}}) {
			world.getServer().runCommand(view[0]);
			context.waitTicks(2);
			world.getConnection().waitForChunksRender();
			paths.add(Shots.take(context, "ship_" + name + "_" + view[1]));
		}
		return paths;
	}

	/**
	 * 79 blocs : plancher et flancs en armure légère, arrière, dorsale et queue en armure lourde (la queue
	 * traverse une limite de section locale), avant asymétrique (fenêtre blindée, laine rouge, vitrail bleu),
	 * verres sur le toit, tonneau garni sous le toit. Un coffre garni collé au flanc n'est pas membre de
	 * grille : il doit rester dans le monde, intact.
	 */
	private static void buildShip(TestServerContext server) {
		server.runCommand("fill -2 -57 -3 2 -57 3 spacecraft:light_armor_block");
		server.runCommand("fill -2 -56 -3 -2 -56 3 spacecraft:light_armor_block");
		server.runCommand("fill 2 -56 -3 2 -56 3 spacecraft:light_armor_block");
		server.runCommand("fill -1 -56 3 1 -56 3 spacecraft:heavy_armor_block");
		server.runCommand("fill 0 -56 4 0 -56 13 spacecraft:heavy_armor_block");
		server.runCommand("setblock -1 -56 -3 spacecraft:window_block");
		server.runCommand("setblock 0 -56 -3 minecraft:red_wool");
		server.runCommand("setblock 1 -56 -3 minecraft:light_blue_stained_glass");
		server.runCommand("fill 0 -55 -3 0 -55 3 spacecraft:heavy_armor_block");
		server.runCommand("fill -1 -55 1 1 -55 3 spacecraft:light_armor_block replace minecraft:air");
		server.runCommand("setblock -1 -55 -1 minecraft:glass");
		server.runCommand("setblock 1 -55 -1 minecraft:orange_stained_glass");
		server.runCommand("setblock 0 -56 1 minecraft:barrel[facing=up]{Items:[{Slot:0b,id:\"minecraft:diamond\",count:5},{Slot:4b,id:\"minecraft:iron_ingot\",count:33}]}");
		server.runCommand("setblock 3 -57 0 minecraft:chest[facing=east]{Items:[{Slot:3b,id:\"minecraft:apple\",count:4}]}");
	}

	/** Pavé de blocs à variantes aléatoires de modèle (lot G), loin du vaisseau principal. */
	private static final BlockPos SEED_PATCH = new BlockPos(-40, -50, -40);
	/** Caméra à la verticale du pavé : son ombre portée sur le sol (dans le monde seulement) reste cachée sous lui. */
	private static final String SEED_VIEW = "tp @a -37.0 -46.62 -38.0 180 90";

	/**
	 * Variantes aléatoires de modèle (P8, lot G) : un pavé 6 × 4 de pierre, terre, herbe et netherrack flottant sous la caméra,
	 * capturé dans le monde, puis retiré du monde et mis tel quel en vaisseau avec l'origine que lui donnerait l'assemblage
	 * (son coin minimal) ; même capture. Avec l'origine des graines du serveur, chaque bloc garde sa variante ; avec (0, 0, 0)
	 * côté client (avant le lot G), la plupart changeaient de rotation ou de miroir.
	 */
	private static void checkModelVariants(ClientGameTestContext context, TestSingleplayerContext world) {
		TestServerContext server = world.getServer();
		String[] rows = {"minecraft:stone", "minecraft:dirt", "minecraft:grass_block", "minecraft:netherrack"};
		for (int z = 0; z < rows.length; z++) {
			server.runCommand(String.format(Locale.ROOT, "fill %d %d %d %d %d %d %s", SEED_PATCH.getX(), SEED_PATCH.getY(), SEED_PATCH.getZ() + z,
				SEED_PATCH.getX() + 5, SEED_PATCH.getY(), SEED_PATCH.getZ() + z, rows[z]));
		}
		server.runCommand(SEED_VIEW);
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		context.waitTicks(40);
		Path inWorld = Shots.take(context, "ship_10_graines_monde");
		int shipId = server.computeOnServer(minecraftServer -> {
			ServerLevel level = minecraftServer.overworld();
			com.spacecraft.ship.storage.ShipBlockStorage storage = new com.spacecraft.ship.storage.ShipBlockStorage();
			for (BlockPos pos : BlockPos.betweenClosed(SEED_PATCH, SEED_PATCH.offset(5, 0, rows.length - 1))) {
				storage.setBlockState(pos.subtract(SEED_PATCH), level.getBlockState(pos));
				level.setBlock(pos, Blocks.AIR.defaultBlockState(), net.minecraft.world.level.block.Block.UPDATE_ALL);
			}
			ShipEntity ship = ShipEntity.create(level, storage, SEED_PATCH);
			if (!level.addFreshEntity(ship)) {
				throw new AssertionError("vaisseau du pavé refusé");
			}
			return ship.getId();
		});
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		ShipMeshes.awaitSettled(context, 40);
		context.waitTicks(40);
		Path asShip = Shots.take(context, "ship_11_graines_vaisseau");
		BlockPos clientSeed = context.computeOnClient(minecraft -> ShipManager.get(minecraft.level).byId(shipId).getSeedOrigin());
		ShipMeshes.Difference difference = ShipMeshes.compare(inWorld, asShip, PIXEL_TOLERANCE);
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipRenderTest] variantes de modèle monde/vaisseau : %.3f %% des pixels différents (écart "
			+ "max %d), origine des graines côté client %s", difference.percent(), difference.maxDelta(), clientSeed.toShortString()));
		if (!clientSeed.equals(SEED_PATCH) || difference.percent() > MAX_VARIANT_DIFFERENCE_PERCENT) {
			throw new AssertionError("Variantes de modèle changées à la mise en vaisseau : " + difference + ", origine client " + clientSeed);
		}
		server.runOnServer(minecraftServer -> ShipManager.get(minecraftServer.overworld()).byId(shipId).discard());
		context.waitTicks(2);
	}

	/**
	 * Origine des graines de modèle (P8, lot G) : celle du serveur arrive au client avec le contenu ; à l'assemblage, c'est la
	 * position monde du coin minimal des blocs, jamais (0, 0, 0) ici.
	 */
	private static void checkSeedOrigin(ClientGameTestContext context, TestServerContext server, String moment) {
		BlockPos serverSeed = server.computeOnServer(s -> ShipManager.get(s.overworld()).ships().iterator().next().getSeedOrigin());
		BlockPos clientSeed = context.computeOnClient(minecraft -> ShipManager.get(minecraft.level).ships().iterator().next().getSeedOrigin());
		SpaceCraft.LOGGER.info("[ShipRenderTest] origine des graines {} : serveur {}, client {}", moment, serverSeed.toShortString(),
			clientSeed.toShortString());
		if (!serverSeed.equals(clientSeed) || serverSeed.equals(BlockPos.ZERO)) {
			throw new AssertionError("Origine des graines de modèle " + moment + " : serveur " + serverSeed + ", client " + clientSeed);
		}
	}

	private static void logShips(ClientGameTestContext context, String moment) {
		String clientInfo = context.computeOnClient(minecraft -> {
			StringBuilder info = new StringBuilder();
			for (ShipEntity ship : ShipManager.get(minecraft.level).ships()) {
				info.append(String.format(Locale.ROOT, "[client] vaisseau %d : %d blocs, %d sections maillées, pose %s ; ",
					ship.getId(), ship.getStorage().blockCount(),
					ship.getClientExtension() instanceof ClientShipState state ? state.mesh().sections().size() : -1,
					ship.getTransform()));
			}
			return info.toString();
		});
		SpaceCraft.LOGGER.info("[ShipRenderTest] {} : {}", moment, clientInfo.isEmpty() ? "aucun vaisseau côté client" : clientInfo);
	}

	/** Diamants et lingots du tonneau, pommes du coffre : tout est là, rien n'est tombé par terre. */
	private static void checkItems(TestServerContext server) {
		String report = server.computeOnServer(minecraftServer -> {
			ServerLevel level = minecraftServer.overworld();
			int diamonds = 0, ingots = 0, apples = 0, barrels = 0, chests = 0;
			for (BlockPos pos : BlockPos.betweenClosed(-20, -60, -20, 20, -40, 20)) {
				BlockEntity blockEntity = level.getBlockEntity(pos);
				if (blockEntity instanceof Container container) {
					if (blockEntity instanceof ChestBlockEntity) {
						chests++;
					} else {
						barrels++;
					}
					diamonds += count(container, Items.DIAMOND);
					ingots += count(container, Items.IRON_INGOT);
					apples += count(container, Items.APPLE);
				}
			}
			int dropped = level.getEntitiesOfClass(ItemEntity.class, new AABB(-40, -64, -40, 40, 0, 40)).size();
			int ships = ShipManager.get(level).size();
			return String.format("tonneaux=%d coffres=%d diamants=%d lingots=%d pommes=%d items_au_sol=%d vaisseaux=%d",
				barrels, chests, diamonds, ingots, apples, dropped, ships);
		});
		SpaceCraft.LOGGER.info("[ShipRenderTest] contenu après désassemblage : {}", report);
		if (!report.equals("tonneaux=1 coffres=1 diamants=5 lingots=33 pommes=4 items_au_sol=0 vaisseaux=0")) {
			throw new AssertionError("Items perdus ou dupliqués : " + report);
		}
	}

	private static int count(Container container, Item item) {
		int total = 0;
		for (int slot = 0; slot < container.getContainerSize(); slot++) {
			ItemStack stack = container.getItem(slot);
			if (stack.is(item)) {
				total += stack.getCount();
			}
		}
		return total;
	}

	/**
	 * Cube 10×10×10 (1000 blocs) en couches alternées armure/verre, pour beaucoup de faces visibles :
	 * mesure la construction complète du maillage et une émission de tous les sommets.
	 */
	private static void benchmark(ClientGameTestContext context, TestSingleplayerContext world) {
		TestServerContext server = world.getServer();
		for (int y = 0; y < 10; y++) {
			String block = y % 2 == 0 ? "spacecraft:light_armor_block" : "minecraft:glass";
			server.runCommand("fill 30 " + (-55 + y) + " 30 39 " + (-55 + y) + " 39 " + block);
		}
		server.runCommand("spacecraft ship assemble 30 -55 30");
		context.waitTicks(10);
		String result = context.computeOnClient(minecraft -> {
			ShipEntity ship = ShipManager.get(minecraft.level).ships().stream()
				.filter(s -> s.getStorage().blockCount() == 1000).findFirst().orElseThrow();
			ClientShipState state = (ClientShipState) ship.getClientExtension();
			long best = Long.MAX_VALUE;
			for (int run = 0; run < 5; run++) {
				state.mesh().markAllDirty(ship.getStorage());
				state.mesh().rebuild(ship, minecraft.level, Long.MAX_VALUE);
				best = Math.min(best, state.mesh().lastBuildNanos());
			}
			int quads = 0;
			for (ShipSectionMesh mesh : state.mesh().sections()) {
				quads += mesh.quadCount();
			}
			CountingConsumer consumer = new CountingConsumer();
			// Ombrage vanilla par direction, sans ombrage, puis normales inclinées des formes d'armure (indices 7 et suivants).
			float[] shades = java.util.Arrays.copyOf(new float[] {0.5F, 1F, 0.8F, 0.8F, 0.6F, 0.6F, 1F}, ShipLayerMesh.SHADE_COUNT);
			java.util.Arrays.fill(shades, ShipLayerMesh.FIRST_SHAPE_NORMAL, ShipLayerMesh.SHADE_COUNT, 0.9F);
			long emitBest = Long.MAX_VALUE;
			int runs = 500;
			for (int run = 0; run < runs; run++) {
				long start = System.nanoTime();
				for (ShipSectionMesh mesh : state.mesh().sections()) {
					for (ChunkSectionLayer layer : ShipSectionMesh.LAYERS) {
						ShipLayerMesh layerMesh = mesh.layer(layer);
						if (layerMesh != null) {
							layerMesh.emit(new Matrix4f(), consumer, LightCoordsUtil.FULL_BRIGHT, shades);
						}
					}
				}
				emitBest = Math.min(emitBest, System.nanoTime() - start);
			}
			return String.format(Locale.ROOT, "1000 blocs, %d sections, %d quads : maillage complet %.2f ms, émission %.3f ms (%d sommets)",
				state.mesh().sections().size(), quads, best / 1.0e6, emitBest / 1.0e6, consumer.vertices / runs);
		});
		SpaceCraft.LOGGER.info("[ShipRenderTest] performance : {}", result);
		server.runCommand("spacecraft ship disassemble nearest");
	}

	/** Consommateur de sommets qui ne fait que compter (mesure du coût CPU de l'émission). */
	private static final class CountingConsumer implements VertexConsumer {
		long vertices;

		@Override
		public void addVertex(float x, float y, float z, int color, float u, float v, int overlayCoords, int lightCoords, float nx, float ny, float nz) {
			vertices++;
		}

		@Override
		public VertexConsumer addVertex(float x, float y, float z) {
			vertices++;
			return this;
		}

		@Override
		public VertexConsumer setColor(int r, int g, int b, int a) {
			return this;
		}

		@Override
		public VertexConsumer setColor(int color) {
			return this;
		}

		@Override
		public VertexConsumer setUv(float u, float v) {
			return this;
		}

		@Override
		public VertexConsumer setUv1(int u, int v) {
			return this;
		}

		@Override
		public VertexConsumer setUv2(int u, int v) {
			return this;
		}

		@Override
		public VertexConsumer setNormal(float x, float y, float z) {
			return this;
		}

		@Override
		public VertexConsumer setLineWidth(float width) {
			return this;
		}
	}

	/** Compare deux séries de captures, journalise l'écart et écrit les images des différences (amplifiées). */
	private static void compare(List<Path> first, List<Path> second, String label) {
		for (int i = 0; i < first.size(); i++) {
			compare(first.get(i), second.get(i), label + " (vue " + (char) ('A' + i) + ")");
		}
	}

	private static void compare(Path first, Path second, String label) {
		try {
			BufferedImage a = ImageIO.read(first.toFile());
			BufferedImage b = ImageIO.read(second.toFile());
			if (a.getWidth() != b.getWidth() || a.getHeight() != b.getHeight()) {
				SpaceCraft.LOGGER.warn("[ShipRenderTest] {} : tailles différentes", label);
				return;
			}
			BufferedImage diff = new BufferedImage(a.getWidth(), a.getHeight(), BufferedImage.TYPE_INT_RGB);
			long differing = 0;
			int maxDelta = 0;
			for (int y = 0; y < a.getHeight(); y++) {
				for (int x = 0; x < a.getWidth(); x++) {
					int pa = a.getRGB(x, y);
					int pb = b.getRGB(x, y);
					int delta = Math.max(Math.abs(((pa >> 16) & 0xFF) - ((pb >> 16) & 0xFF)),
						Math.max(Math.abs(((pa >> 8) & 0xFF) - ((pb >> 8) & 0xFF)), Math.abs((pa & 0xFF) - (pb & 0xFF))));
					maxDelta = Math.max(maxDelta, delta);
					if (delta > PIXEL_TOLERANCE) {
						differing++;
					}
					int shown = Math.min(255, delta * 8);
					diff.setRGB(x, y, shown << 16 | shown << 8 | shown);
				}
			}
			Path diffPath = first.resolveSibling("diff_" + first.getFileName().toString().replace(".png", "") + "__" + second.getFileName());
			ImageIO.write(diff, "png", diffPath.toFile());
			double percent = 100.0 * differing / ((long) a.getWidth() * a.getHeight());
			SpaceCraft.LOGGER.info("[ShipRenderTest] {} : {} pixels différents (> {}), soit {} %, écart max {}",
				label, differing, PIXEL_TOLERANCE, String.format(Locale.ROOT, "%.3f", percent), maxDelta);
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}
