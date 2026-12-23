package com.spacecraft.test.client;

import com.mojang.authlib.GameProfile;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.camera.CameraHalo;
import com.spacecraft.client.camera.CameraSettings;
import com.spacecraft.client.camera.OrbitCamera;
import com.spacecraft.client.hud.HudPalette;
import com.spacecraft.client.render.ship.ShipLayerMesh;
import com.spacecraft.client.render.ship.ShipMeshSubmitter;
import com.spacecraft.client.render.ship.ShipSectionMesh;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.render.ship.ShipRenderStats;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import io.netty.channel.embedded.EmbeddedChannel;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.Method;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collection;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Function;
import javax.imageio.ImageIO;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3d;

/**
 * Halo de la caméra (CAMERA_DESIGN, lot 5, critères 5, 7 et 8), à la troisième personne avec la caméra orbitale du mod (F5 ;
 * elle ne se rapproche pas devant un obstacle : le recul vanilla, lui, s'arrêterait devant le mur et ne cacherait jamais le
 * joueur) :
 * <ul>
 *   <li>à pied : un mur de pierre posé entre la caméra et le joueur → « caché » en ≤ 6 ticks, ≥ 30 pixels ambre dans les
 *       64 px autour de sa projection ({@code halo_01}) ; mur retiré → éteint en ≤ 6 ticks, &lt; 5 pixels ambre
 *       ({@code halo_02}) ; un second joueur (fictif) derrière le même mur n'est jamais en contour ;</li>
 *   <li>à pied, caché par la raffinerie d'un vaisseau immobile (cases posées sans occlusion mais pleines,
 *       {@code CameraOccluders}) → « caché » en ≤ 6 ticks, pixels ambre ({@code halo_01b}) ; la caméra orbitale, à l'air libre,
 *       reste où le joueur l'a mise (elle ne traverse pas la tour) ; vaisseau retiré → éteint ;</li>
 *   <li>au poste de pilotage du petit vaisseau de {@code ShipPilotClientGameTest}, centré dans une section 16³ qu'une coque
 *       de pierre scelle ensuite (caméra orbitale au zoom ×1,9, à ≈ 26 blocs, hors de portée du graphe de visibilité des
 *       sections : un vaisseau derrière une montagne) → vaisseau « caché », contour soumis (compteur &gt; 0) et pixels ambre autour de sa projection
 *       ({@code halo_03}) ; le joueur assis n'est pas une cible ; avec Sodium, son élagage d'entités éliminerait ce vaisseau
 *       halo coupé et le garde halo allumé (M16) ;</li>
 *   <li>coût de la visibilité (≤ 100 µs par tick : médiane des ticks réels après 3 s de halo et moyenne à chaud ; 3 rayons
 *       à pied, 9 au poste, tous lancés quand la cible est cachée) ; émission du contour ≤ 2 × l'émission normale des
 *       couches solide et découpée, à chaud (mesure en jeu journalisée).</li>
 * </ul>
 * Délais d'allumage et d'extinction comptés depuis que le client voit les blocs posés ou retirés : la commande, le tick du
 * serveur intégré et l'envoi des sections (un à trois ticks, étrangers au halo) sont journalisés à part.
 * Mêmes assertions avec {@code -PwithCompatMods=sodium,iris} (captures par {@link Shots#take}) et avec Distant Horizons
 * ({@code -PwithCompatMods}). Le joueur à pied n'est jamais élagué par Sodium (il garde les entités dont le nom s'affiche,
 * {@code Player#shouldShowName} vaut toujours vrai) ; le vaisseau, si (d'où la section scellée).
 */
public class CameraHaloClientGameTest implements FabricClientGameTest {
	/** Demi-côté (px) de la fenêtre de comptage autour de la projection du joueur (critère 5). */
	private static final int PLAYER_WINDOW = 64;
	/** Marge (px) autour de la boîte projetée du vaisseau. */
	private static final int SHIP_MARGIN = 24;
	/** Délai maximal (ticks) d'allumage et d'extinction (critère 5). */
	private static final int MAX_SWITCH_TICKS = 6;
	/** Coût maximal de la visibilité par tick (critère 8). */
	private static final double MAX_TICK_MICROS = 100.0;
	/**
	 * Coque qui scelle la section (0, −4, 0) (x et z de 0 à 15, y de −64 à −49) : couches des sections voisines au contact de ses
	 * faces (le sol plat, plein sous y = −60, ferme le bas ; sous y = −64, rien).
	 */
	private static final String[] SEALED_SECTION_SHELL = {
		"-1 -60 -1 -1 -48 16", "16 -60 -1 16 -48 16", "0 -60 -1 15 -48 -1", "0 -60 16 15 -48 16", "0 -48 0 15 -48 15"};
	private static final String SODIUM_RENDERER = "net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer";

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, true);
			CameraSettings.setMode(CameraSettings.Mode.ORBIT);
			CameraSettings.setHalo(true);
			OrbitCamera.resetOffsets();
		});
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamemode creative @a");
			// Regard au nord, un peu vers le bas : caméra derrière (au sud) et au-dessus.
			server.runCommand("tp @a 0.5 -60 0.5 180 15");
			context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK));
			context.waitTicks(10);
			world.getConnection().waitForChunksRender();
			settleOrbit(context);
			playerBehindWall(context, world, server);
			playerBehindShipRefinery(context, world, server);
			shipInSealedSection(context, world, server);
		} finally {
			context.runOnClient(minecraft -> {
				CameraSettings.setVehicleZoom(1.0);
				CameraSettings.flush();
				OrbitCamera.resetOffsets();
				minecraft.options.setCameraType(CameraType.FIRST_PERSON);
				HudVisibility.hide(minecraft, false);
			});
		}
	}

	/** Caméra orbitale active (sinon le recul vanilla rapprocherait la caméra devant le mur), ressorts sur leurs cibles. */
	private static void settleOrbit(ClientGameTestContext context) {
		context.runOnClient(minecraft -> OrbitCamera.settle());
		context.waitTicks(3);
		if (!context.computeOnClient(minecraft -> OrbitCamera.isActive())) {
			throw new AssertionError("la caméra orbitale du mod devrait être active à la troisième personne");
		}
	}

	/** Joueur à pied derrière un mur, puis mur retiré ; un second joueur derrière le mur n'est jamais en contour. */
	private static void playerBehindWall(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		boolean detached = context.computeOnClient(minecraft -> minecraft.gameRenderer.mainCamera().isDetached());
		if (!detached) {
			throw new AssertionError("la caméra devrait être détachée (troisième personne)");
		}
		Vec3 camera = context.computeOnClient(minecraft -> minecraft.gameRenderer.mainCamera().position());
		Vec3 eye = context.computeOnClient(minecraft -> minecraft.player.getEyePosition());
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[CameraHaloTest] caméra %s, œil %s, distance %.2f", camera, eye, camera.distanceTo(eye)));
		if (context.computeOnClient(minecraft -> CameraHalo.anyTarget())) {
			throw new AssertionError("halo allumé alors que rien ne cache le joueur");
		}

		// Second joueur (fictif, côté serveur) à côté du joueur de test, derrière le futur mur.
		int otherId = server.computeOnServer(minecraftServer -> {
			ServerLevel level = minecraftServer.overworld();
			CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(UUID.randomUUID(), "Voisin"), false);
			ServerPlayer other = new ServerPlayer(minecraftServer, level, cookie.gameProfile(), cookie.clientInformation());
			Connection connection = new Connection(PacketFlow.SERVERBOUND);
			new EmbeddedChannel(connection);
			minecraftServer.getPlayerList().placeNewPlayer(connection, other, cookie);
			other.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
			other.setGameMode(GameType.CREATIVE);
			other.teleport(new TeleportTransition(level, new Vec3(2.0, -60.0, 0.5), Vec3.ZERO, 180.0F, 0.0F, TeleportTransition.DO_NOTHING));
			return other.getId();
		});
		try {
			context.waitTicks(5);
			if (!context.computeOnClient(minecraft -> minecraft.level.getEntity(otherId) != null)) {
				throw new AssertionError("le second joueur devrait être connu du client");
			}

			// Mur de pierre perpendiculaire au segment caméra–œil, à mi-chemin.
			String wall = wall(camera, eye, 4.0, Math.max(camera.y, eye.y) + 2.0);
			server.runCommand("fill " + wall + " minecraft:stone");
			int seenAfter = waitForClientBlocks(context, false, corners(wall));
			int hiddenAfter = waitForTarget(context, true, minecraft -> minecraft.player, otherId);
			SpaceCraft.LOGGER.info("[CameraHaloTest] joueur caché → halo allumé en {} tick(s) après la vue du mur par le client ({} de plus "
				+ "depuis la commande)", hiddenAfter, seenAfter);
			if (hiddenAfter > MAX_SWITCH_TICKS) {
				throw new AssertionError("halo du joueur caché allumé en " + hiddenAfter + " ticks (attendu ≤ " + MAX_SWITCH_TICKS + ")");
			}
			world.getConnection().waitForChunksRender();
			assertNeverOutlined(context, otherId);
			// Chauffe (3 s de halo, comme une session) : les premiers ticks tournent dans l'interpréteur.
			for (int tick = 0; tick < 60; tick++) {
				context.waitTick();
				assertNeverOutlined(context, otherId);
			}
			long[] hiddenCost = measureCost(context, 40, otherId);
			Path hidden = Shots.take(context, "halo_01_joueur_cache");
			int amberHidden = amberAroundPlayer(context, hidden);
			SpaceCraft.LOGGER.info("[CameraHaloTest] joueur caché : {} pixels ambre dans ±{} px, coût en situation {}", amberHidden, PLAYER_WINDOW,
				describe(hiddenCost));
			if (amberHidden < 30) {
				throw new AssertionError("joueur caché : " + amberHidden + " pixels ambre autour de sa projection (attendu ≥ 30)");
			}
			assertCost("joueur caché (3 rayons)", hiddenCost, warmCost(context));

			// Mur retiré : le joueur est visible, le halo s'éteint.
			server.runCommand("fill " + wall + " minecraft:air");
			int clearedAfter = waitForClientBlocks(context, true, corners(wall));
			int visibleAfter = waitForTarget(context, false, minecraft -> minecraft.player, otherId);
			SpaceCraft.LOGGER.info("[CameraHaloTest] mur retiré → halo éteint en {} tick(s) après la vue du client ({} de plus depuis la "
				+ "commande)", visibleAfter, clearedAfter);
			if (visibleAfter > MAX_SWITCH_TICKS) {
				throw new AssertionError("halo du joueur visible éteint en " + visibleAfter + " ticks (attendu ≤ " + MAX_SWITCH_TICKS + ")");
			}
			world.getConnection().waitForChunksRender();
			Path visible = Shots.take(context, "halo_02_joueur_visible");
			int amberVisible = amberAroundPlayer(context, visible);
			SpaceCraft.LOGGER.info("[CameraHaloTest] joueur visible : {} pixels ambre dans ±{} px", amberVisible, PLAYER_WINDOW);
			if (amberVisible >= 5) {
				throw new AssertionError("joueur visible : " + amberVisible + " pixels ambre autour de sa projection (attendu < 5)");
			}
			assertNeverOutlined(context, otherId);
		} finally {
			server.runOnServer(minecraftServer -> {
				if (minecraftServer.overworld().getEntity(otherId) instanceof ServerPlayer other) {
					minecraftServer.getPlayerList().remove(other);
				}
			});
		}
	}

	/**
	 * Joueur à pied caché par la raffinerie (2×4×2) d'un vaisseau immobile posée à mi-chemin de la caméra (relecture de la raffinerie,
	 * point 7) : ses cases sont sans occlusion ({@code noOcclusion()}) mais pleines, elles masquent ({@code CameraOccluders}) ; halo
	 * allumé en ≤ 6 ticks ; la caméra, à l'air libre derrière l'obstacle, ne bouge pas (règle d'équité : elle ne traverse pas la tour et
	 * ne s'y pose pas) ; vaisseau retiré : halo éteint. Une vitre, elle, ne masque toujours pas.
	 */
	private static void playerBehindShipRefinery(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		String rules = context.computeOnClient(minecraft -> {
			boolean refinery = com.spacecraft.client.camera.CameraOccluders.occludes(com.spacecraft.registry.ModBlocks.REFINERY.defaultBlockState());
			boolean window = com.spacecraft.client.camera.CameraOccluders.occludes(com.spacecraft.registry.ModBlocks.WINDOW_BLOCK.defaultBlockState());
			return refinery && !window ? "" : "raffinerie " + refinery + ", vitre " + window;
		});
		if (!rules.isEmpty()) {
			throw new AssertionError("blocs de vaisseau qui masquent : " + rules);
		}
		Vec3 camera = context.computeOnClient(minecraft -> minecraft.gameRenderer.mainCamera().position());
		Vec3 eye = context.computeOnClient(minecraft -> minecraft.player.getEyePosition());
		double distance = camera.distanceTo(eye);
		Vec3 middle = camera.add(eye).scale(0.5);
		// Boîte de la tour (2 × 4 × 2, bouche au nord) à cheval sur le milieu du segment caméra–œil ; case principale (0,1,0).
		BlockPos min = BlockPos.containing(middle.x, middle.y - 2.0, middle.z);
		BlockPos main = min.above();
		boolean gravity = com.spacecraft.ship.ShipSettings.gravityEnabled;
		com.spacecraft.ship.ShipSettings.gravityEnabled = false;
		try {
			server.runCommand("setblock " + main.getX() + " " + main.getY() + " " + main.getZ() + " spacecraft:refinery[part="
				+ com.spacecraft.content.block.multicell.MultiCellSpecs.REFINERY.footprint().mainPart() + ",orientation=north_up]");
			server.runCommand("spacecraft ship assemble " + main.getX() + " " + main.getY() + " " + main.getZ());
			int seen = -1;
			for (int tick = 0; tick <= 40 && seen < 0; tick++) {
				if (context.computeOnClient(minecraft -> ShipManager.get(minecraft.level).size() > 0)) {
					seen = tick;
				} else {
					context.waitTick();
				}
			}
			if (seen < 0) {
				throw new AssertionError("le client ne voit pas le vaisseau de la raffinerie après 40 ticks");
			}
			int hiddenAfter = waitForTarget(context, true, minecraft -> minecraft.player, -1);
			SpaceCraft.LOGGER.info("[CameraHaloTest] joueur caché par une raffinerie de vaisseau → halo allumé en {} tick(s) ({} pour voir le vaisseau)",
				hiddenAfter, seen);
			if (hiddenAfter > MAX_SWITCH_TICKS) {
				throw new AssertionError("halo du joueur caché par la raffinerie allumé en " + hiddenAfter + " ticks (attendu ≤ " + MAX_SWITCH_TICKS + ")");
			}
			context.waitTicks(10);
			Vec3 cameraNow = context.computeOnClient(minecraft -> minecraft.gameRenderer.mainCamera().position());
			double now = cameraNow.distanceTo(context.computeOnClient(minecraft -> minecraft.player.getEyePosition()));
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[CameraHaloTest] caméra derrière la raffinerie : %.2f blocs de l'œil (%.2f avant)", now, distance));
			if (Math.abs(now - distance) > 0.3) {
				throw new AssertionError(String.format(Locale.ROOT, "la caméra a bougé derrière la raffinerie : %.2f blocs de l'œil au lieu de %.2f", now,
					distance));
			}
			world.getConnection().waitForChunksRender();
			Path hidden = Shots.take(context, "halo_01b_joueur_cache_raffinerie");
			int amber = amberAroundPlayer(context, hidden);
			SpaceCraft.LOGGER.info("[CameraHaloTest] joueur caché par la raffinerie : {} pixels ambre dans ±{} px", amber, PLAYER_WINDOW);
			if (amber < 30) {
				throw new AssertionError("joueur caché par la raffinerie : " + amber + " pixels ambre autour de sa projection (attendu ≥ 30)");
			}
		} finally {
			server.runOnServer(minecraftServer -> {
				for (ShipEntity ship : java.util.List.copyOf(ShipManager.get(minecraftServer.overworld()).ships())) {
					ship.discard();
				}
			});
			com.spacecraft.ship.ShipSettings.gravityEnabled = gravity;
		}
		int visibleAfter = waitForTarget(context, false, minecraft -> minecraft.player, -1);
		if (visibleAfter > 2 * MAX_SWITCH_TICKS) {
			throw new AssertionError("halo encore allumé après le retrait du vaisseau de la raffinerie");
		}
	}

	/**
	 * Pilote au poste d'un petit vaisseau flottant, centré dans la section 16³ (0, −4, 0) ; puis cette section est scellée par une
	 * coque de pierre posée dans les sections voisines (couches x = −1 et 16, z = −1 et 16, toit y = −48 ; le sol est déjà plein).
	 * La caméra orbitale, au zoom ×1,9 (≈ 26 blocs du centre, 12° au-dessus, derrière le poste), est dans la section (0, −4, 2),
	 * voisine d'aucune face de la section scellée (au zoom par défaut, ≈ 14 blocs, elle serait dans la voisine (0, −4, 1)) : le
	 * graphe de visibilité des sections (celui de Sodium) ne l'atteint plus, comme un vaisseau derrière une montagne. Contour du
	 * vaisseau ; avec Sodium, son élagage d'entités garderait le vaisseau seulement grâce à M16 (vérifié halo coupé puis remis).
	 */
	private static void shipInSealedSection(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("tp @p 8.5 -60 18.5 180 0");
		buildShip(server);
		context.waitTicks(5);
		server.runCommand("spacecraft ship assemble 8 -58 8");
		context.waitTicks(5);
		// Zoom ×1,9 : la caméra orbitale sort de la section scellée et de ses voisines par une face, à ≈ 26 blocs (z ≈ 34, y ≈ −50,6 :
		// à ≈ 2 blocs de la section (0, −4, 1) et ≈ 1,6 sous la borne y = −49). Avec les propulseurs de 1×1×2 (fiche 07), distance par
		// défaut ≈ 13,7 blocs (≈ 17,3 avec ceux de 3 cases, zoom ×1,6 ; ≈ 10,8 avec ceux d'une case, zoom ×2,5) ; à ×1,6, la
		// caméra resterait en (0, −4, 1) (z ≈ 30) ; à ×2,5, elle serait à 34 blocs, trop haut (y ≈ −48,9).
		context.runOnClient(minecraft -> CameraSettings.setVehicleZoom(1.9));
		String seated = server.computeOnServer(minecraftServer -> {
			ShipEntity ship = ShipManager.get(minecraftServer.overworld()).ships().iterator().next();
			ServerPlayer player = minecraftServer.getPlayerList().getPlayers().getFirst();
			return String.valueOf(ship.trySeat(player, ship.seats().firstCockpit()));
		});
		if (!seated.equals(String.valueOf(InteractionResult.SUCCESS))) {
			throw new AssertionError("le joueur de test doit prendre le poste : " + seated);
		}
		try {
			context.waitTicks(10);
			world.getConnection().waitForChunksRender();
			if (!context.computeOnClient(minecraft -> PilotView.isControlling())) {
				throw new AssertionError("le joueur de test devrait piloter");
			}
			settleOrbit(context);
			if (!context.computeOnClient(minecraft -> OrbitCamera.isVehicle()
				&& OrbitCamera.targetShipId() == ship(minecraft).getId())) {
				throw new AssertionError("au poste, la caméra orbitale devrait viser le vaisseau");
			}
			Vec3 camera = context.computeOnClient(minecraft -> minecraft.gameRenderer.mainCamera().position());
			Vec3 center = context.computeOnClient(CameraHaloClientGameTest::shipCenter);
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[CameraHaloTest] au poste : caméra %s (section %d %d %d), centre du vaisseau %s, distance %.2f",
				camera, Math.floorDiv((int) Math.floor(camera.x), 16), Math.floorDiv((int) Math.floor(camera.y), 16),
				Math.floorDiv((int) Math.floor(camera.z), 16), center, camera.distanceTo(center)));
			if (Math.floorDiv((int) Math.floor(camera.z), 16) < 2 || camera.y > -49.0) {
				throw new AssertionError("la caméra devrait être dans la section (0, −4, 2) au moins : " + camera);
			}
			if (context.computeOnClient(minecraft -> CameraHalo.anyTarget())) {
				throw new AssertionError("halo allumé alors que rien ne cache le vaisseau");
			}
			Path before = Shots.take(context, "halo_03a_vaisseau_visible");
			int amberBefore = amberAroundShip(context, before);
			CameraHalo.Stats start = context.computeOnClient(minecraft -> CameraHalo.stats());

			for (String shell : SEALED_SECTION_SHELL) {
				server.runCommand("fill " + shell + " minecraft:stone");
			}
			int seenAfter = waitForClientBlocks(context, false, shellCorners());
			int hiddenAfter = waitForTarget(context, true, CameraHaloClientGameTest::ship, -1);
			SpaceCraft.LOGGER.info("[CameraHaloTest] vaisseau caché → halo allumé en {} tick(s) après la vue de la coque par le client ({} de "
				+ "plus depuis les commandes)", hiddenAfter, seenAfter);
			if (hiddenAfter > MAX_SWITCH_TICKS) {
				throw new AssertionError("halo du vaisseau caché allumé en " + hiddenAfter + " ticks (attendu ≤ " + MAX_SWITCH_TICKS + ")");
			}
			if (context.computeOnClient(minecraft -> CameraHalo.isTarget(minecraft.player))) {
				throw new AssertionError("assis au poste, le joueur ne doit pas être une cible du halo (le vaisseau l'est)");
			}
			world.getConnection().waitForChunksRender();
			context.waitTicks(5);
			sodiumKeepsHiddenShip(context);
			// Chauffe : l'émission normale tourne depuis le début du monde, celle du contour vient de commencer.
			context.waitTicks(60);
			CameraHalo.Stats beforeCost = context.computeOnClient(minecraft -> CameraHalo.stats());
			context.runOnClient(minecraft -> ShipRenderStats.startRecording());
			long[] cost = measureCost(context, 40, -1);
			ShipRenderStats.Recording normal = context.computeOnClient(minecraft -> ShipRenderStats.stopRecording());
			CameraHalo.Stats afterCost = context.computeOnClient(minecraft -> CameraHalo.stats());
			double outlineEmit = (afterCost.outlineEmitNanos() - beforeCost.outlineEmitNanos()) / 1000.0;
			double normalEmit = Arrays.stream(normal.emit()).sum() / 1000.0;
			Path hidden = Shots.take(context, "halo_03_vaisseau_cache");
			int amberHidden = amberAroundShip(context, hidden);
			CameraHalo.Stats end = context.computeOnClient(minecraft -> CameraHalo.stats());
			long submits = end.outlineSubmits() - start.outlineSubmits();
			long quads = end.outlineQuads() - start.outlineQuads();
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[CameraHaloTest] vaisseau caché : %d pixels ambre (visible, avant la coque : %d), contour "
					+ "soumis %d fois (%d quads), coupé %d fois (plafond) et %d fois (pack) ; émission sur %d images : contour %.1f µs, normale "
					+ "%.1f µs (rapport %.2f) ; coût en situation %s",
				amberHidden, amberBefore, submits, quads, end.outlineOverBudget() - start.outlineOverBudget(),
				end.outlineShaderPack() - start.outlineShaderPack(), normal.frames(), outlineEmit, normalEmit,
				normalEmit > 0.0 ? outlineEmit / normalEmit : Double.NaN, describe(cost)));
			if (submits <= 0 || quads <= 0) {
				throw new AssertionError("vaisseau caché : contour jamais soumis (" + submits + " soumissions, " + quads + " quads)");
			}
			if (amberHidden < 30) {
				throw new AssertionError("vaisseau caché : " + amberHidden + " pixels ambre autour de sa projection (attendu ≥ 30)");
			}
			assertCost("vaisseau caché (9 rayons)", cost, warmCost(context));
			double[] warmEmit = context.computeOnClient(CameraHaloClientGameTest::warmEmission);
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[CameraHaloTest] émission à chaud (couches solide et découpée, %d quads) : normale "
				+ "%.2f µs, contour %.2f µs (rapport %.2f)", (int) warmEmit[2], warmEmit[0], warmEmit[1], warmEmit[1] / warmEmit[0]));
			if (warmEmit[0] <= 0.0 || warmEmit[1] > 2.0 * warmEmit[0]) {
				throw new AssertionError(String.format(Locale.ROOT, "émission du contour %.2f µs pour %.2f µs d'émission normale (attendu ≤ 2×)",
					warmEmit[1], warmEmit[0]));
			}
			for (String shell : SEALED_SECTION_SHELL) {
				server.runCommand("fill " + shell + " minecraft:air");
			}
			int clearedAfter = waitForClientBlocks(context, true, shellCorners());
			int visibleAfter = waitForTarget(context, false, CameraHaloClientGameTest::ship, -1);
			SpaceCraft.LOGGER.info("[CameraHaloTest] coque retirée → halo éteint en {} tick(s) après la vue du client ({} de plus depuis les "
				+ "commandes)", visibleAfter, clearedAfter);
			if (visibleAfter > MAX_SWITCH_TICKS) {
				throw new AssertionError("halo du vaisseau visible éteint en " + visibleAfter + " ticks (attendu ≤ " + MAX_SWITCH_TICKS + ")");
			}
		} finally {
			context.getInput().holdKey(options -> options.keyShift);
			context.waitTicks(3);
			context.getInput().releaseKey(options -> options.keyShift);
			context.waitTicks(5);
		}
	}

	/** Le vaisseau du niveau client (un seul dans ce test). */
	private static Entity ship(Minecraft minecraft) {
		return ShipManager.get(minecraft.level).ships().iterator().next();
	}

	/** Centre monde des bornes de blocs du vaisseau (pose du tick client). */
	private static Vec3 shipCenter(Minecraft minecraft) {
		ShipEntity ship = (ShipEntity) ship(minecraft);
		BoundingBox bounds = ship.getStorage().bounds();
		Vector3d center = ship.getTransform().localToWorld((bounds.minX() + bounds.maxX() + 1) * 0.5, (bounds.minY() + bounds.maxY() + 1) * 0.5,
			(bounds.minZ() + bounds.maxZ() + 1) * 0.5, new Vector3d());
		return new Vec3(center.x, center.y, center.z);
	}

	/**
	 * Arguments de {@code /fill} d'un mur d'un bloc d'épaisseur perpendiculaire à l'axe horizontal dominant du segment
	 * {@code a}–{@code b}, à mi-chemin, de demi-largeur {@code halfWidth}, du sol (y = −60) à {@code top}.
	 */
	private static String wall(Vec3 a, Vec3 b, double halfWidth, double top) {
		Vec3 middle = a.add(b).scale(0.5);
		int y0 = -60;
		int y1 = (int) Math.ceil(top);
		if (Math.abs(a.z - b.z) >= Math.abs(a.x - b.x)) {
			int z = (int) Math.floor(middle.z);
			return String.format(Locale.ROOT, "%d %d %d %d %d %d", (int) Math.floor(middle.x - halfWidth), y0, z,
				(int) Math.ceil(middle.x + halfWidth), y1, z);
		}
		int x = (int) Math.floor(middle.x);
		return String.format(Locale.ROOT, "%d %d %d %d %d %d", x, y0, (int) Math.floor(middle.z - halfWidth), x, y1,
			(int) Math.ceil(middle.z + halfWidth));
	}

	/** Coins des arguments {@code x0 y0 z0 x1 y1 z1} d'un {@code /fill}. */
	private static BlockPos[] corners(String fill) {
		String[] parts = fill.trim().split(" ");
		int[] c = new int[6];
		for (int i = 0; i < 6; i++) {
			c[i] = Integer.parseInt(parts[i]);
		}
		return new BlockPos[] {new BlockPos(c[0], c[1], c[2]), new BlockPos(c[3], c[4], c[5])};
	}

	/** Deux coins de chaque pan de la coque de la section scellée. */
	private static BlockPos[] shellCorners() {
		BlockPos[] all = new BlockPos[SEALED_SECTION_SHELL.length * 2];
		for (int i = 0; i < SEALED_SECTION_SHELL.length; i++) {
			BlockPos[] pair = corners(SEALED_SECTION_SHELL[i]);
			all[2 * i] = pair[0];
			all[2 * i + 1] = pair[1];
		}
		return all;
	}

	/**
	 * Attend que le client voie les blocs posés ({@code air} faux) ou retirés ({@code air} vrai) par une commande : la commande, le
	 * tick du serveur intégré et l'envoi des sections prennent un à quelques ticks, étrangers au halo. Renvoie le nombre de ticks.
	 */
	private static int waitForClientBlocks(ClientGameTestContext context, boolean air, BlockPos... positions) {
		for (int tick = 0; tick <= 40; tick++) {
			boolean seen = context.computeOnClient(minecraft -> {
				for (BlockPos pos : positions) {
					if (minecraft.level.getBlockState(pos).isAir() != air) {
						return false;
					}
				}
				return true;
			});
			if (seen) {
				return tick;
			}
			context.waitTick();
		}
		throw new AssertionError("le client ne voit pas les blocs " + (air ? "retirés" : "posés") + " après 40 ticks");
	}

	/** Cible attendue en contour (ou plus) : nombre de ticks d'attente, au plus 2 × le délai admis ; le second joueur n'y est jamais. */
	private static int waitForTarget(ClientGameTestContext context, boolean expected, Function<Minecraft, Entity> target,
		int otherId) {
		for (int tick = 1; tick <= 2 * MAX_SWITCH_TICKS; tick++) {
			context.waitTick();
			if (otherId >= 0) {
				assertNeverOutlined(context, otherId);
			}
			if (context.computeOnClient(minecraft -> CameraHalo.isTarget(target.apply(minecraft))) == expected) {
				return tick;
			}
		}
		return Integer.MAX_VALUE;
	}

	/** Un autre joueur n'est jamais une cible : ni brillant pour vanilla (M16), ni contour dans son état de rendu du niveau (K6). */
	private static void assertNeverOutlined(ClientGameTestContext context, int otherId) {
		String problem = context.computeOnClient(minecraft -> {
			Entity other = minecraft.level.getEntity(otherId);
			if (other == null) {
				return null;
			}
			if (CameraHalo.isTarget(other) || minecraft.shouldEntityAppearGlowing(other)) {
				return "second joueur brillant";
			}
			int outline = LevelRenderStates.create(minecraft, other, 1.0F).outlineColor;
			return outline != 0 ? String.format(Locale.ROOT, "second joueur en contour (couleur %08X)", outline) : null;
		});
		if (problem != null) {
			throw new AssertionError(problem);
		}
	}

	/** Temps de visibilité de chaque tick évalué pendant {@code ticks} ticks (ns). */
	private static long[] measureCost(ClientGameTestContext context, int ticks, int otherId) {
		context.runOnClient(minecraft -> CameraHalo.startRecording());
		for (int tick = 0; tick < ticks; tick++) {
			context.waitTick();
			if (otherId >= 0) {
				assertNeverOutlined(context, otherId);
			}
		}
		return context.computeOnClient(minecraft -> CameraHalo.stopRecording());
	}

	private static String describe(long[] nanos) {
		long[] sorted = nanos.clone();
		Arrays.sort(sorted);
		if (sorted.length == 0) {
			return "aucun tick évalué";
		}
		return String.format(Locale.ROOT, "%d ticks, moyenne %.1f µs, médiane %.1f µs, p95 %.1f µs, max %.1f µs", sorted.length,
			Arrays.stream(sorted).average().orElse(0.0) / 1000.0, sorted[sorted.length / 2] / 1000.0,
			sorted[Math.min(sorted.length - 1, (int) (sorted.length * 0.95))] / 1000.0, sorted[sorted.length - 1] / 1000.0);
	}

	/**
	 * Coût à chaud (µs) : 2 000 évaluations de suite sur le thread client, même état (cible toujours cachée, tous les rayons
	 * lancés) ; régime d'une session après compilation par le JIT, caches chauds.
	 */
	private static double warmCost(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> {
			for (int i = 0; i < 2_000; i++) {
				CameraHalo.tick(minecraft);
			}
			long start = System.nanoTime();
			for (int i = 0; i < 2_000; i++) {
				CameraHalo.tick(minecraft);
			}
			return (System.nanoTime() - start) / 2_000.0 / 1000.0;
		});
	}

	/**
	 * Émission à chaud des couches solide et découpée du vaisseau (thread client) : normale ({@code ShipLayerMesh#emit}, type « bloc
	 * en mouvement ») et contour ({@code emitOutline}, type {@code OUTLINE}), dans un vrai {@code BufferBuilder} de son format :
	 * 5 tours de 1 000 émissions, le premier pour la chauffe, puis le meilleur tour de chacune (la compilation C2 peut arriver
	 * en retard sous charge). En jeu, l'émission normale est compilée depuis le début du monde et celle du
	 * contour seulement depuis l'allumage : leur rapport dépend alors de la cadence d'images (de 0,34 à 1,64 observés).
	 *
	 * @return µs par image : normale, contour ; puis le nombre de quads
	 */
	private static double[] warmEmission(Minecraft minecraft) {
		ShipEntity ship = (ShipEntity) ship(minecraft);
		Collection<ShipSectionMesh> sections = ((ClientShipState) ship.getClientExtension()).mesh().sections();
		ChunkSectionLayer[] layers = {ChunkSectionLayer.SOLID, ChunkSectionLayer.CUTOUT};
		Matrix4f pose = new Matrix4f();
		float[] shades = new float[ShipLayerMesh.SHADE_COUNT];
		java.util.Arrays.fill(shades, 1.0F);
		int light = LightCoordsUtil.pack(0, 15);
		long bestNormal = Long.MAX_VALUE;
		long bestOutline = Long.MAX_VALUE;
		int quads = 0;
		try (ByteBufferBuilder bytes = new ByteBufferBuilder(1 << 20)) {
			for (int round = 0; round < 5; round++) {
				long normal = 0L;
				long outline = 0L;
				quads = 0;
				for (int i = 0; i < 1_000; i++) {
					for (ChunkSectionLayer layer : layers) {
						RenderType type = ShipMeshSubmitter.renderType(layer);
						RenderType outlineType = type.outline().orElseThrow();
						BufferBuilder buffer = new BufferBuilder(bytes, type.primitiveTopology(), type.format());
						long start = System.nanoTime();
						for (ShipSectionMesh section : sections) {
							ShipLayerMesh mesh = section.layer(layer);
							if (mesh != null) {
								mesh.emit(pose, buffer, light, shades);
								quads += i == 0 ? mesh.quadCount() : 0;
							}
						}
						normal += System.nanoTime() - start;
						closeMesh(buffer);
						buffer = new BufferBuilder(bytes, outlineType.primitiveTopology(), outlineType.format());
						start = System.nanoTime();
						for (ShipSectionMesh section : sections) {
							ShipLayerMesh mesh = section.layer(layer);
							if (mesh != null) {
								mesh.emitOutline(pose, buffer, HudPalette.AMBER);
							}
						}
						outline += System.nanoTime() - start;
						closeMesh(buffer);
					}
				}
				if (round > 0) {
					bestNormal = Math.min(bestNormal, normal);
					bestOutline = Math.min(bestOutline, outline);
				}
			}
		}
		return new double[] {bestNormal / 1_000.0 / 1_000.0, bestOutline / 1_000.0 / 1_000.0, quads};
	}

	private static void closeMesh(BufferBuilder buffer) {
		MeshData mesh = buffer.build();
		if (mesh != null) {
			mesh.close();
		}
	}

	/**
	 * Critère 8 : ≤ 100 µs par tick, en médiane des ticks réels (code encore interprété et caches froids à 20 Hz : mesure
	 * pessimiste ; moyenne, p95 et maximum, sensibles au JIT et au GC, journalisés) et en moyenne à chaud.
	 */
	private static void assertCost(String label, long[] nanos, double warmMicros) {
		if (nanos.length < 20) {
			throw new AssertionError(label + " : visibilité évaluée sur " + nanos.length + " ticks seulement");
		}
		long[] sorted = nanos.clone();
		Arrays.sort(sorted);
		double median = sorted[sorted.length / 2] / 1000.0;
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[CameraHaloTest] coût %s : médiane en situation %.1f µs, à chaud %.2f µs", label, median,
			warmMicros));
		if (median > MAX_TICK_MICROS || warmMicros > MAX_TICK_MICROS) {
			throw new AssertionError(String.format(Locale.ROOT, "%s : coût du halo %.1f µs en médiane, %.2f µs à chaud (attendu ≤ %.0f)",
				label, median, warmMicros, MAX_TICK_MICROS));
		}
	}

	/** Pixels ambre dans ±64 px autour de la projection du milieu du joueur. */
	private static int amberAroundPlayer(ClientGameTestContext context, Path image) {
		Vec3 ndc = context.computeOnClient(minecraft -> minecraft.gameRenderer.projectPointToScreen(
			minecraft.player.position().add(0.0, minecraft.player.getBbHeight() * 0.5, 0.0)));
		return amberPixels(image, ndc.x, ndc.y, ndc.x, ndc.y, PLAYER_WINDOW);
	}

	/** Pixels ambre dans la boîte projetée des bornes du vaisseau, élargie de 24 px. */
	private static int amberAroundShip(ClientGameTestContext context, Path image) {
		double[] box = context.computeOnClient(minecraft -> {
			ShipEntity ship = (ShipEntity) ship(minecraft);
			BoundingBox bounds = ship.getStorage().bounds();
			double[] ndc = {Double.MAX_VALUE, Double.MAX_VALUE, -Double.MAX_VALUE, -Double.MAX_VALUE};
			Vector3d corner = new Vector3d();
			for (int i = 0; i < 8; i++) {
				ship.getTransform().localToWorld((i & 1) == 0 ? bounds.minX() : bounds.maxX() + 1, (i & 2) == 0 ? bounds.minY() : bounds.maxY() + 1,
					(i & 4) == 0 ? bounds.minZ() : bounds.maxZ() + 1, corner);
				Vec3 projected = minecraft.gameRenderer.projectPointToScreen(new Vec3(corner.x, corner.y, corner.z));
				ndc[0] = Math.min(ndc[0], projected.x);
				ndc[1] = Math.min(ndc[1], projected.y);
				ndc[2] = Math.max(ndc[2], projected.x);
				ndc[3] = Math.max(ndc[3], projected.y);
			}
			return ndc;
		});
		return amberPixels(image, box[0], box[1], box[2], box[3], SHIP_MARGIN);
	}

	/**
	 * Pixels ambre (R &gt; 200, 140 ≤ G ≤ 200, B &lt; 80 : contour {@code 0xFFB000} après la post-chaîne) dans le rectangle des
	 * coordonnées normalisées {@code [x0, x1] × [y0, y1]} (y vers le haut), élargi de {@code margin} px et borné à l'image.
	 */
	private static int amberPixels(Path image, double x0, double y0, double x1, double y1, int margin) {
		try {
			BufferedImage picture = ImageIO.read(image.toFile());
			int width = picture.getWidth();
			int height = picture.getHeight();
			int minX = Math.max(0, (int) Math.floor((x0 + 1.0) * 0.5 * width) - margin);
			int maxX = Math.min(width - 1, (int) Math.ceil((x1 + 1.0) * 0.5 * width) + margin);
			int minY = Math.max(0, (int) Math.floor((1.0 - y1) * 0.5 * height) - margin);
			int maxY = Math.min(height - 1, (int) Math.ceil((1.0 - y0) * 0.5 * height) + margin);
			int count = 0;
			for (int y = minY; y <= maxY; y++) {
				for (int x = minX; x <= maxX; x++) {
					int rgb = picture.getRGB(x, y);
					int r = (rgb >> 16) & 0xFF;
					int g = (rgb >> 8) & 0xFF;
					int b = rgb & 0xFF;
					if (r > 200 && g >= 140 && g <= 200 && b < 80) {
						count++;
					}
				}
			}
			SpaceCraft.LOGGER.info("[CameraHaloTest] {} : fenêtre x {}–{}, y {}–{} sur {}×{}", image.getFileName(), minX, maxX, minY, maxY, width, height);
			return count;
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/**
	 * Petit vaisseau de {@code ShipPilotClientGameTest}, décalé de (8, 0, 8) pour tenir dans la section (0, −4, 0) : plancher 3×5
	 * en armure lourde, poste à l'avant (regard au nord), propulseurs sur les 6 directions, gyroscope, batterie chargée.
	 */
	private static void buildShip(TestServerContext server) {
		server.runCommand("fill 7 -58 6 9 -58 10 spacecraft:heavy_armor_block");
		server.runCommand("setblock 8 -57 6 spacecraft:cockpit[orientation=north_up]");
		server.runCommand("setblock 8 -57 10 spacecraft:atmospheric_thruster[orientation=south_up]");
		server.runCommand("setblock 7 -57 6 spacecraft:atmospheric_thruster[orientation=north_up]");
		// Propulseur du bas de 1×1×2 (fiche 07) : dos (case principale) au-dessus du plancher, ventilateur à la place du plancher
		// central, en 8 -58 8 (garde au sol d'un bloc de plus que l'ancien d'une case, en 8 -59 8).
		server.runCommand("setblock 8 -58 8 air");
		server.runCommand("setblock 8 -57 8 spacecraft:atmospheric_thruster[orientation=down_north]");
		server.runCommand("setblock 8 -56 8 spacecraft:atmospheric_thruster[orientation=up_north]");
		server.runCommand("setblock 6 -58 8 spacecraft:atmospheric_thruster[orientation=west_up]");
		server.runCommand("setblock 10 -58 8 spacecraft:atmospheric_thruster[orientation=east_up]");
		server.runCommand("setblock 7 -57 8 spacecraft:gyroscope");
		server.runCommand("setblock 9 -57 8 spacecraft:battery[orientation=south_up]");
		// Formes d'armure (ARMOR_SHAPES_DESIGN, lot 1) : pentes et coin à l'arrière du pont, le contour du halo suit leurs triangles.
		server.runCommand("setblock 7 -57 9 spacecraft:heavy_armor_slope_1x1[orientation=east_up]");
		server.runCommand("setblock 9 -57 9 spacecraft:heavy_armor_slope_1x1[orientation=west_up]");
		server.runCommand("setblock 7 -57 10 spacecraft:heavy_armor_slope_1x1[orientation=east_up]");
		server.runCommand("setblock 9 -57 10 spacecraft:heavy_armor_slope_1x1[orientation=west_up]");
		server.runCommand("setblock 9 -57 6 spacecraft:heavy_armor_corner");
		server.runOnServer(minecraftServer -> {
			TestBatteries.at(minecraftServer.overworld(), new BlockPos(9, -57, 8)).setStored(1.0);
		});
	}

	/**
	 * Avec Sodium (sinon rien) : son élagage d'entités ({@code SodiumWorldRenderer#isEntityVisible}) éliminerait le vaisseau de la
	 * section scellée halo coupé ; halo allumé (M16 : brillant), il le garde. Réflexion : aucune dépendance de compilation.
	 */
	private static void sodiumKeepsHiddenShip(ClientGameTestContext context) {
		if (!FabricLoader.getInstance().isModLoaded("sodium")) {
			return;
		}
		boolean withHalo = context.computeOnClient(minecraft -> sodiumEntityVisible(minecraft, ship(minecraft)));
		context.runOnClient(minecraft -> CameraHalo.setEnabled(false));
		boolean withoutHalo;
		try {
			withoutHalo = context.computeOnClient(minecraft -> sodiumEntityVisible(minecraft, ship(minecraft)));
		} finally {
			context.runOnClient(minecraft -> CameraHalo.setEnabled(true));
		}
		SpaceCraft.LOGGER.info("[CameraHaloTest] Sodium, vaisseau dans la section scellée : gardé halo coupé = {}, halo allumé = {}", withoutHalo,
			withHalo);
		if (withoutHalo) {
			throw new AssertionError("Sodium : le vaisseau de la section scellée devrait être élagué halo coupé (scénario sans effet ? "
				+ "élagage d'entités désactivé ?)");
		}
		if (!withHalo) {
			throw new AssertionError("Sodium élimine le vaisseau caché malgré le halo (M16) : repli @Pseudo nécessaire");
		}
		// Le halo repart de zéro (2 ticks cachés).
		if (waitForTarget(context, true, CameraHaloClientGameTest::ship, -1) > MAX_SWITCH_TICKS) {
			throw new AssertionError("halo du vaisseau non rallumé après l'avoir remis");
		}
	}

	private static boolean sodiumEntityVisible(Minecraft minecraft, Entity entity) {
		try {
			Class<?> type = Class.forName(SODIUM_RENDERER);
			Object renderer = type.getMethod("instanceNullable").invoke(null);
			if (renderer == null) {
				throw new IllegalStateException("Sodium chargé sans moteur de rendu du niveau");
			}
			Method visible = type.getMethod("isEntityVisible", EntityRenderer.class, Entity.class);
			return (Boolean) visible.invoke(renderer, minecraft.getEntityRenderDispatcher().getRenderer(entity), entity);
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException("API de Sodium introuvable", e);
		}
	}
}
