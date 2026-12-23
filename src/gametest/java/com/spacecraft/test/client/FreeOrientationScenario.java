package com.spacecraft.test.client;

import com.mojang.authlib.GameProfile;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.render.LevelEntityExtraction;
import com.spacecraft.client.ship.AttachedRendering;
import com.spacecraft.client.suit.BodyRendering;
import com.spacecraft.client.suit.ClientSuit;
import com.spacecraft.client.suit.FreeOrientation;
import com.spacecraft.core.TestHooks;
import com.spacecraft.network.payload.BodyOrientationPayload;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.space.SpaceDimensions;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitSettings;
import com.spacecraft.survival.SuitState;
import com.spacecraft.survival.orientation.BodyOrientation;
import com.spacecraft.survival.orientation.BodyOrientationState;
import com.spacecraft.survival.orientation.OrientationController;
import com.spacecraft.survival.orientation.ServerBodyOrientation;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.Camera;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import java.lang.reflect.Field;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.AbstractRecipeBookScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.gui.screens.recipebook.RecipeBookComponent;
import net.minecraft.world.inventory.RecipeBookType;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/**
 * Orientation libre en jetpack (P6, point 7), scénario commun au test solo et au test sur serveur dédié (captures dans
 * build/run/clientGameTest/screenshots) : survie, résistance, une pile de pierre en main, jetpack allumé, dans l'espace
 * (apesanteur), regard horizontal vers le sud.
 * <ul>
 *   <li>vol libre en 3 ticks au plus ; A (Q physique) tenu 20 ticks : roulis de 90° ± 6, avant inchangé, pile intacte ;
 *       E tenu 20 ticks : aucun écran ouvert, roulis nul ; A tenu 40 ticks : tête en bas, visée vanilla juste ; I ouvre
 *       l'inventaire, poupée droite, I le ferme ;</li>
 *   <li>souris tête en bas (vraie souris, mixin M6) : lacet monde −0,15° par unité ; Espace pousse vers le bas du monde, les
 *       amortisseurs arrêtent le joueur, positions client et serveur identiques ; au contact d'une surface, le jetpack
 *       porte (on ne marche pas) ;</li>
 *   <li>projection HUD : un point à droite passe en bas de l'écran après un roulis de 90° à gauche ;</li>
 *   <li>visée tête en bas : regard imposé ({@code lookAt}) avec roulis gardé, le bloc visé est cassé ;</li>
 *   <li>troisième personne : modèle tourné (donnée {@code BODY}), vue de face ;</li>
 *   <li>autre joueur (fictif) incliné : l'orientation injectée côté serveur arrive chez ce client et tourne son modèle ;
 *       l'orientation du joueur réel est suivie côté serveur à 1° près ;</li>
 *   <li>cas limites (étape 7) : {@code /tp} avec rotation (roulis gardé), spectateur (retour immédiat), vol créatif et eau
 *       (redressement), retour à l'overworld, mort en vol libre, reconnexion (serveur dédié) ; redressement en gravité
 *       (solo).</li>
 * </ul>
 */
final class FreeOrientationScenario {
	static final double SPACE_Y = 75.0;
	private static final int STACK = 64;

	private FreeOrientationScenario() {
	}

	/** Mise en place : jetpack allumé dans l'espace, vol libre en 3 ticks au plus après l'arrivée. */
	static void setUp(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks) {
		server.runCommand("time set noon");
		server.runCommand("weather clear");
		server.runCommand("gamerule advance_time false");
		server.runCommand("gamemode survival @a");
		server.runCommand("effect give @a minecraft:resistance infinite 4 true");
		server.runCommand("clear @a");
		server.runCommand("item replace entity @a weapon.mainhand with minecraft:stone " + STACK);
		JetpackClientGameTest.toggleJetpack(context, server, true);
		server.runCommand("spacecraft space @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceDimensions.SPACE, 600);
		context.waitTicks(20);
		// Repères visuels devant le joueur (sud) : barre horizontale blanche, pilier rouge à gauche, bloc jaune en haut.
		int bar = (int) SPACE_Y - 2;
		server.runCommand("execute in spacecraft:space run fill -4 " + bar + " 10 4 " + bar + " 11 minecraft:white_concrete");
		server.runCommand("execute in spacecraft:space run fill 4 " + (bar + 1) + " 10 4 " + (bar + 6) + " 10 minecraft:red_concrete");
		server.runCommand("execute in spacecraft:space run setblock 3 " + (bar + 6) + " 10 minecraft:yellow_concrete");
		server.runCommand("execute in spacecraft:space run tp @a 0.5 " + SPACE_Y + " 0.5 0 0");
		context.waitTicks(2);
		waitForChunks.run();
		int ticks = 0;
		while (!context.computeOnClient(minecraft -> FreeOrientation.isFree())) {
			if (++ticks > 3) {
				throw new AssertionError("vol libre non engagé en apesanteur : " + state(context));
			}
			context.waitTick();
		}
		context.waitTicks(12);
		log(context, "vol libre engagé");
	}

	// --- Roulis ----------------------------------------------------------------------------------------

	/** A tenu 20 ticks : 90° ± 8, avant inchangé, pile intacte ; E tenu 20 ticks : aucun écran, 90° ± 8 rendus ; A 40 ticks : tête en bas. */
	static void rollKeys(ClientGameTestContext context, TestServerContext server, String prefix) {
		Vec3 forward = cameraForward(context);
		context.getInput().holdKeyFor(ModKeyMappings.ROLL_LEFT, 20);
		context.waitTick();
		double roll = roll(context);
		log(context, "roulis à gauche 20 ticks");
		expect(Math.abs(roll - 90.0) <= 8.0, "roulis après 20 ticks de A : " + roll);
		expect(cameraForward(context).dot(forward) > 0.9999, "l'avant a bougé pendant le roulis");
		expectStack(context, server, STACK, "A ne jette rien en vol libre");
		Shots.take(context, prefix + "_01_roulis_90");

		// Relatif : le roulis s'intègre par image et la touche est tenue par tick ; selon le rythme des images (serveur dédié),
		// chaque appui peut donner un tick de plus ou de moins (4,5°). On vérifie que E ramène de 90° ± 8.
		double beforeRight = roll(context);
		context.getInput().holdKeyFor(ModKeyMappings.ROLL_RIGHT, 20);
		context.waitTick();
		expect(context.computeOnClient(minecraft -> minecraft.gui.screen() == null), "E a ouvert un écran en vol libre");
		double afterRight = roll(context);
		expect(Math.abs(beforeRight - afterRight - 90.0) <= 8.0, "roulis rendu par E : " + beforeRight + " → " + afterRight);

		context.getInput().holdKeyFor(ModKeyMappings.ROLL_LEFT, 40);
		context.waitTick();
		log(context, "tête en bas");
		String error = context.computeOnClient(minecraft -> {
			Camera camera = minecraft.gameRenderer.mainCamera();
			LocalPlayer player = minecraft.player;
			Vec3 look = player.getLookAngle();
			Vector3fc f = camera.forwardVector();
			double dot = look.x * f.x() + look.y * f.y() + look.z * f.z();
			if (camera.upVector().y() > -0.95F) {
				return "caméra pas tête en bas : haut " + camera.upVector();
			}
			if (Math.abs(player.getXRot()) > 90.0F || dot < 0.9999) {
				return String.format(Locale.ROOT, "visée vanilla fausse : tangage %.2f, regard·avant %.6f", player.getXRot(), dot);
			}
			return null;
		});
		expect(error == null, error);
		expectStack(context, server, STACK, "pile intacte après les roulis");
		Shots.take(context, prefix + "_02_tete_en_bas");
		inventoryDoll(context, prefix + "_02b_inventaire");
	}

	/**
	 * L'inventaire s'ouvre par I en vol libre (ou à bord) ; pendant que l'écran est rendu sur de vraies images, la poupée est
	 * extraite hors de la fenêtre du niveau (compteur de K6) et aucune donnée {@code BODY} n'est posée (vue à la première
	 * personne : le joueur n'est pas extrait pour le niveau) ; le même appel que {@code InventoryScreen}
	 * ({@code createRenderState(joueur, 1)}) ne porte ni orientation libre ni orientation de vaisseau ; I le ferme.
	 */
	static void inventoryDoll(ClientGameTestContext context, String shot) {
		int skippedBefore = context.computeOnClient(minecraft -> LevelEntityExtraction.skippedOutsideLevel);
		int appliedBefore = context.computeOnClient(minecraft -> BodyRendering.applied);
		context.getInput().pressKey(ModKeyMappings.INVENTORY);
		context.waitTicks(5);
		expect(context.computeOnClient(minecraft -> minecraft.gui.screen() instanceof InventoryScreen), "I n'ouvre pas l'inventaire");
		int skipped = context.computeOnClient(minecraft -> LevelEntityExtraction.skippedOutsideLevel) - skippedBefore;
		int applied = context.computeOnClient(minecraft -> BodyRendering.applied) - appliedBefore;
		SpaceCraft.LOGGER.info("[FreeOrientationTest] inventaire ouvert : {} extraction(s) de la poupée hors du niveau, {} donnée(s) BODY posée(s)",
			skipped, applied);
		expect(skipped > 0, "poupée de l'inventaire jamais extraite hors de la fenêtre du niveau pendant les images");
		expect(applied == 0, "données BODY posées pendant que l'inventaire est rendu : " + applied);
		String doll = context.computeOnClient(minecraft -> {
			EntityRenderState state = minecraft.getEntityRenderDispatcher().getRenderer(minecraft.player).createRenderState(minecraft.player, 1.0F);
			BodyRendering.BodyRender body = state.getData(BodyRendering.BODY);
			Quaternionf ship = state.getData(AttachedRendering.SHIP_FRAME);
			return body == null && ship == null ? null : "poupée de l'inventaire tournée : BODY " + body + ", SHIP_FRAME " + ship;
		});
		expect(doll == null, doll);
		Shots.take(context, shot);
		context.getInput().pressKey(ModKeyMappings.INVENTORY);
		context.waitTicks(3);
		expect(context.computeOnClient(minecraft -> minecraft.gui.screen() == null), "I ne ferme pas l'inventaire");
	}

	/**
	 * Souris tête en bas, par la vraie souris ({@code moveCursor} : {@code MouseHandler#turnPlayer}, mixin M6) : 100 unités
	 * vers la droite tournent le regard monde de −15° (sensibilité par défaut : 1 unité = 0,15°). Le premier mouvement
	 * après la capture du curseur est ignoré par vanilla : un pas d'amorce le consomme.
	 */
	static void mouseUpsideDown(ClientGameTestContext context) {
		context.getInput().moveCursor(1.0, 0.0);
		context.waitTicks(2);
		double before = worldYaw(context);
		context.getInput().moveCursor(100.0, 0.0);
		context.waitTicks(2);
		double after = worldYaw(context);
		double delta = Mth.wrapDegrees(after - before);
		SpaceCraft.LOGGER.info("[FreeOrientationTest] souris tête en bas : lacet monde {} → {} ({})", before, after, delta);
		expect(Math.abs(delta + 15.0) <= 0.5, "lacet monde après la souris tête en bas : " + delta);
		expect(Math.abs(Math.abs(roll(context)) - 180.0) < 10.0, "toujours tête en bas : roulis " + roll(context));
	}

	private static double worldYaw(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> {
			Vector3fc f = minecraft.gameRenderer.mainCamera().forwardVector();
			return (double) AttachFrames.yawOf(new Vec3(f.x(), f.y(), f.z()));
		});
	}

	/** Espace 5 ticks tête en bas : vers le bas du monde ; amortisseurs : arrêt ; positions client et serveur identiques. */
	static void thrustUpsideDown(ClientGameTestContext context, TestServerContext server) {
		context.getInput().holdKey(options -> options.keyJump);
		context.waitTicks(5);
		Vec3 velocity = context.computeOnClient(minecraft -> minecraft.player.getDeltaMovement());
		context.getInput().releaseKey(options -> options.keyJump);
		SpaceCraft.LOGGER.info("[FreeOrientationTest] Espace tête en bas : vitesse {}", velocity);
		expect(velocity.y < -0.1, "Espace tête en bas ne pousse pas vers le bas du monde : " + velocity);
		context.waitTicks(30);
		double residual = context.computeOnClient(minecraft -> minecraft.player.getDeltaMovement().length());
		expect(residual < 1.0e-3, "les amortisseurs n'ont pas arrêté le joueur : " + residual);
		context.waitTicks(5);
		Vec3 client = context.computeOnClient(minecraft -> minecraft.player.position());
		Vec3 serverPosition = server.computeOnServer(s -> player(s).position());
		SpaceCraft.LOGGER.info("[FreeOrientationTest] position client {} / serveur {}", client, serverPosition);
		expect(client.distanceTo(serverPosition) < 0.1, "positions client et serveur différentes : " + client + " / " + serverPosition);
	}

	/** Projection HUD : roulis remis à 0, un point à droite (n.x > 0,3) passe en bas (n.y < −0,3) après 90° à gauche. */
	static void hudProjection(ClientGameTestContext context) {
		rollTo(context, 0.0);
		expect(Math.abs(roll(context)) <= 15.0, "roulis remis à zéro : " + roll(context));
		Vec3 point = context.computeOnClient(minecraft -> {
			Camera camera = minecraft.gameRenderer.mainCamera();
			Vec3 forward = new Vec3(camera.forwardVector().x(), camera.forwardVector().y(), camera.forwardVector().z());
			Vec3 left = new Vec3(camera.leftVector().x(), camera.leftVector().y(), camera.leftVector().z());
			return camera.position().add(forward.scale(5.0)).subtract(left.scale(3.0));
		});
		Vec3 upright = context.computeOnClient(minecraft -> minecraft.gameRenderer.projectPointToScreen(point));
		context.getInput().holdKeyFor(ModKeyMappings.ROLL_LEFT, 20);
		context.waitTick();
		Vec3 rolled = context.computeOnClient(minecraft -> minecraft.gameRenderer.projectPointToScreen(point));
		SpaceCraft.LOGGER.info("[FreeOrientationTest] projection d'un point à droite : {} puis {} (roulis {})", upright, rolled, roll(context));
		expect(upright.x > 0.3, "point à droite non projeté à droite : " + upright);
		expect(rolled.y < -0.3, "après un roulis de 90° à gauche, le point à droite n'est pas en bas : " + rolled);
	}

	/**
	 * Visée tête en bas (créatif sans vol) : une pierre devant, regard imposé sur elle ({@code lookAt}, roulis gardé), le
	 * lancer de rayon vanilla la touche, un clic gauche la casse.
	 */
	static void aimUpsideDown(ClientGameTestContext context, TestServerContext server, String prefix) {
		rollTo(context, 180.0);
		server.runCommand("gamemode creative @a");
		context.waitTicks(3);
		BlockPos target = context.computeOnClient(minecraft -> {
			Camera camera = minecraft.gameRenderer.mainCamera();
			Vec3 forward = new Vec3(camera.forwardVector().x(), camera.forwardVector().y(), camera.forwardVector().z());
			Vec3 left = new Vec3(camera.leftVector().x(), camera.leftVector().y(), camera.leftVector().z());
			return BlockPos.containing(minecraft.player.getEyePosition().add(forward.scale(3.5)).add(left.scale(0.8)));
		});
		server.runCommand("execute in spacecraft:space run setblock " + target.getX() + " " + target.getY() + " " + target.getZ() + " minecraft:stone");
		context.waitFor(minecraft -> !minecraft.level.getBlockState(target).isAir(), 40);
		double rollBefore = roll(context);
		context.getInput().lookAt(target);
		context.waitTicks(2);
		double rollAfter = roll(context);
		HitResult hit = context.computeOnClient(minecraft -> minecraft.hitResult);
		SpaceCraft.LOGGER.info("[FreeOrientationTest] visée tête en bas : roulis {} → {}, cible {}", rollBefore, rollAfter, hit);
		expect(Math.abs(Mth.wrapDegrees(rollAfter - rollBefore)) < 1.0, "regard imposé : roulis perdu " + rollBefore + " → "
			+ rollAfter);
		expect(Math.abs(Math.abs(rollAfter) - 180.0) < 30.0, "pas tête en bas : roulis " + rollAfter);
		expect(hit instanceof BlockHitResult block && hit.getType() == HitResult.Type.BLOCK && block.getBlockPos().equals(target),
			"le lancer de rayon ne touche pas la pierre visée : " + hit);
		Shots.take(context, prefix + "_03_visee");
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitFor(minecraft -> minecraft.level.getBlockState(target).isAir(), 5);
		for (int tick = 0; !server.computeOnServer(s -> s.getLevel(SpaceDimensions.SPACE).getBlockState(target).is(Blocks.AIR)); tick++) {
			expect(tick < 10, "la pierre visée n'est pas cassée côté serveur");
			context.waitTick();
		}
		expect(context.computeOnClient(minecraft -> minecraft.level.getBlockState(target).isAir()), "la pierre visée est revenue (casse refusée)");
		server.runCommand("gamemode survival @a");
		context.waitTicks(3);
		expect(context.computeOnClient(minecraft -> FreeOrientation.isFree()), "vol libre perdu en changeant de mode de jeu");
	}

	/** Troisième personne : donnée BODY ≈ q·rotY(π), pivot à la hauteur d'œil ; vue de dos puis de face. */
	static void thirdPerson(ClientGameTestContext context, String prefix) {
		int appliedBefore = context.computeOnClient(minecraft -> BodyRendering.applied);
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK));
		context.waitTicks(3);
		int applied = context.computeOnClient(minecraft -> BodyRendering.applied) - appliedBefore;
		expect(applied > 0, "aucune donnée BODY posée pendant l'extraction du niveau en troisième personne");
		String error = context.computeOnClient(minecraft -> {
			LocalPlayer player = minecraft.player;
			EntityRenderState state = LevelRenderStates.create(minecraft, player, 1.0F);
			BodyRendering.BodyRender body = state.getData(BodyRendering.BODY);
			if (body == null) {
				return "aucune donnée BODY en troisième personne";
			}
			Quaterniond q = new Quaterniond(FreeOrientation.orientation()).rotateY(Math.PI);
			double dot = Math.abs(q.x * body.rotation().x + q.y * body.rotation().y + q.z * body.rotation().z + q.w * body.rotation().w);
			if (dot < 0.9999) {
				return "rotation du modèle ≠ q·rotY(π) : " + body.rotation() + " / " + q + " (h = " + FreeOrientation.headShare() + ")";
			}
			if (Math.abs(body.pivot() - player.getEyeHeight()) > 1.0e-6) {
				return "pivot ≠ hauteur d'œil : " + body.pivot();
			}
			return null;
		});
		expect(error == null, error);
		Shots.take(context, prefix + "_05_troisieme_personne");
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.THIRD_PERSON_FRONT));
		context.waitTicks(3);
		Shots.take(context, prefix + "_05b_vue_de_face");
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.FIRST_PERSON));
		context.waitTicks(2);
	}

	// --- Autres joueurs --------------------------------------------------------------------------------

	/**
	 * Second joueur fictif « Equipier » dans l'espace, jetpack allumé, devant le joueur : une orientation (roulis 90°, tangage
	 * 30°) injectée côté serveur arrive chez ce client en 5 ticks au plus et tourne son modèle ; l'orientation du joueur
	 * réel est suivie côté serveur à 1° près.
	 */
	static void remotePlayer(ClientGameTestContext context, TestServerContext server, String prefix) {
		rollTo(context, 0.0);
		context.waitTicks(5);
		Vec3 spot = context.computeOnClient(minecraft -> {
			Vec3 look = minecraft.player.getLookAngle();
			return minecraft.player.position().add(look.x * 4.0, 0.0, look.z * 4.0);
		});
		float facing = context.computeOnClient(minecraft -> minecraft.player.getYRot() + 180.0F);
		int remoteId = server.computeOnServer(s -> {
			ServerLevel space = s.getLevel(SpaceDimensions.SPACE);
			CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(UUID.randomUUID(), "Equipier"), false);
			ServerPlayer mate = new ServerPlayer(s, space, cookie.gameProfile(), cookie.clientInformation());
			Connection connection = new Connection(PacketFlow.SERVERBOUND);
			new EmbeddedChannel(connection);
			s.getPlayerList().placeNewPlayer(connection, mate, cookie);
			mate.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
			mate.setGameMode(GameType.SURVIVAL);
			mate.teleport(new TeleportTransition(space, spot, Vec3.ZERO, facing, 0.0F, TeleportTransition.DO_NOTHING));
			SuitService.runtime(mate).set(SuitState.JETPACK_ON, true);
			return mate.getId();
		});
		Quaterniond expected = BodyOrientation.fromLook(facing, 30.0, 90.0, new Quaterniond());
		try {
			context.waitFor(minecraft -> minecraft.level.getEntity(remoteId) != null, 100);
			context.waitTicks(5);
			server.runOnServer(s -> {
				ServerPlayer mate = mate(s, remoteId);
				ServerBodyOrientation.onPayload(mate, new BodyOrientationPayload(-1, (float) expected.x, (float) expected.y, (float) expected.z,
					(float) expected.w, 0.0F, BodyOrientationPayload.ACTIVE));
			});
			int waited = 0;
			while (context.computeOnClient(minecraft -> minecraft.level.getEntity(remoteId).getAttached(ModAttachments.BODY_ORIENTATION) == null)) {
				if (++waited > 5) {
					throw new AssertionError("orientation de l'autre joueur non reçue en 5 ticks");
				}
				context.waitTick();
			}
			context.waitTicks(2);
			String error = context.computeOnClient(minecraft -> {
				Entity remote = minecraft.level.getEntity(remoteId);
				EntityRenderState state = LevelRenderStates.create(minecraft, remote, 1.0F);
				BodyRendering.BodyRender body = state.getData(BodyRendering.BODY);
				if (body == null) {
					return "aucune donnée BODY sur l'autre joueur";
				}
				Quaterniond q = new Quaterniond(expected).rotateY(Math.PI);
				Quaternionf r = body.rotation();
				double dot = Math.abs(q.x * r.x + q.y * r.y + q.z * r.z + q.w * r.w);
				return dot < 0.9999 ? "modèle de l'autre joueur ≠ orientation injectée : " + r + " / " + q : null;
			});
			expect(error == null, error);
			Shots.take(context, prefix + "_06_autre_joueur_incline");

			// Orientation du joueur réel suivie côté serveur (corps entier : h = 0, corps = regard), renvoyée au plus tard
			// tous les 10 ticks ; le serveur ne la rediffuse qu'au-delà d'un degré d'écart.
			context.getInput().holdKeyFor(ModKeyMappings.ROLL_LEFT, 10);
			context.waitTicks(12);
			Quaterniond local = context.computeOnClient(minecraft -> new Quaterniond(FreeOrientation.orientation()));
			BodyOrientationState own = server.computeOnServer(s -> player(s).getAttached(ModAttachments.BODY_ORIENTATION));
			expect(own != null, "orientation du joueur réel absente côté serveur");
			Quaterniond seen = new Quaterniond(own.x(), own.y(), own.z(), own.w());
			double gap = BodyOrientation.angle(local, seen);
			SpaceCraft.LOGGER.info("[FreeOrientationTest] orientation du joueur réel vue par le serveur à {}° près", gap);
			expect(gap <= 1.0 + 1.0e-3, "orientation du joueur réel côté serveur à " + gap + "°");
		} finally {
			server.runOnServer(s -> {
				ServerPlayer mate = mate(s, remoteId);
				if (mate != null) {
					s.getPlayerList().remove(mate);
				}
			});
		}
	}

	/**
	 * I pendant une saisie : livre de recettes ouvert dans l'inventaire, recherche focalisée (T) ; I ne ferme pas l'écran, la
	 * recherche reçoit le « i » tapé.
	 */
	static void inventoryKeyWhileTyping(ClientGameTestContext context) {
		context.runOnClient(minecraft -> minecraft.player.getRecipeBook().setOpen(RecipeBookType.CRAFTING, true));
		context.getInput().pressKey(ModKeyMappings.INVENTORY);
		context.waitTicks(3);
		expect(context.computeOnClient(minecraft -> minecraft.gui.screen() instanceof InventoryScreen), "I n'ouvre pas l'inventaire");
		context.getInput().pressKey(options -> options.keyChat);
		context.waitTicks(2);
		expect("".equals(recipeSearch(context)), "recherche du livre de recettes non focalisée ou non vide : " + recipeSearch(context));
		context.getInput().pressKey(ModKeyMappings.INVENTORY);
		context.getInput().typeChars("i");
		context.waitTicks(3);
		String search = recipeSearch(context);
		boolean open = context.computeOnClient(minecraft -> minecraft.gui.screen() instanceof InventoryScreen);
		SpaceCraft.LOGGER.info("[FreeOrientationTest] I pendant la recherche du livre de recettes : écran ouvert {}, recherche « {} »", open, search);
		expect(open, "I a fermé l'inventaire pendant la saisie de la recherche");
		expect("i".equals(search), "la recherche n'a pas reçu le « i » : « " + search + " »");
		context.runOnClient(minecraft -> {
			minecraft.gui.setScreen(null);
			minecraft.player.getRecipeBook().setOpen(RecipeBookType.CRAFTING, false);
		});
		context.waitTicks(2);
	}

	/** Texte de la recherche du livre de recettes de l'écran ouvert (champs privés de vanilla, lus par réflexion), ou null. */
	private static @Nullable String recipeSearch(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> {
			try {
				Field component = AbstractRecipeBookScreen.class.getDeclaredField("recipeBookComponent");
				component.setAccessible(true);
				Object book = component.get(minecraft.gui.screen());
				Field box = RecipeBookComponent.class.getDeclaredField("searchBox");
				box.setAccessible(true);
				EditBox searchBox = (EditBox) box.get(book);
				return searchBox == null || !searchBox.isFocused() ? null : searchBox.getValue();
			} catch (ReflectiveOperationException | ClassCastException e) {
				return null;
			}
		});
	}

	// --- Contact d'une surface (point 8 de la revue) ------------------------------------------------------

	/**
	 * En apesanteur, jetpack allumé, plaqué sur un plateau (C tenu) : le jetpack porte le joueur (poussée annoncée), on ne
	 * marche pas ; avancer donne la poussée du jetpack (0,12 bloc/tick²), bien au-delà de la marche.
	 */
	static void contactWithJetpack(ClientGameTestContext context, TestServerContext server) {
		rollTo(context, 0.0);
		BlockPos feet = context.computeOnClient(minecraft -> minecraft.player.blockPosition());
		String platform = (feet.getX() - 2) + " " + (feet.getY() - 2) + " " + (feet.getZ() - 2) + " " + (feet.getX() + 2) + " " + (feet.getY() - 2) + " "
			+ (feet.getZ() + 2);
		server.runCommand("execute in spacecraft:space run fill " + platform + " minecraft:stone");
		context.waitTicks(2);
		// C tenu : le joueur est plaqué sur le plateau (sans gravité, au repos, rien ne l'y presse : « au sol » serait faux).
		context.getInput().holdKey(ModKeyMappings.SHIP_DOWN);
		context.waitFor(minecraft -> minecraft.player.onGround(), 80);
		context.waitTicks(3);
		String contact = context.computeOnClient(minecraft -> {
			LocalPlayer player = minecraft.player;
			return player.onGround() && FreeOrientation.isFree() && ClientSuit.jetpackEngaged(player) && ClientSuit.engaged() ? null
				: "au contact : sol " + player.onGround() + ", libre " + FreeOrientation.isFree() + ", jetpack " + ClientSuit.jetpackEngaged(player)
					+ ", poussée annoncée " + ClientSuit.engaged();
		});
		expect(contact == null, contact);
		context.getInput().holdKey(options -> options.keyUp);
		context.waitTicks(5);
		double speed = context.computeOnClient(minecraft -> minecraft.player.getDeltaMovement().horizontalDistance());
		boolean stillOnGround = context.computeOnClient(minecraft -> minecraft.player.onGround());
		context.getInput().releaseKey(options -> options.keyUp);
		context.getInput().releaseKey(ModKeyMappings.SHIP_DOWN);
		expect(stillOnGround, "le joueur a quitté le plateau pendant l'avance");
		SpaceCraft.LOGGER.info("[FreeOrientationTest] au contact d'un plateau, 5 ticks d'avance : {} bloc/tick", speed);
		expect(speed > 0.3, "au contact, avancer marche au lieu de pousser : " + speed + " bloc/tick");
		context.waitTicks(30);
		expect(context.computeOnClient(minecraft -> minecraft.player.getDeltaMovement().length()) < 1.0e-3, "amortisseurs : arrêt attendu");
		server.runCommand("execute in spacecraft:space run fill " + platform + " minecraft:air");
		context.waitTicks(2);
	}

	// --- Cas limites (étape 7) ------------------------------------------------------------------------

	/** {@code /tp} avec rotation : le regard imposé est repris, roulis gardé. */
	static void externalRotation(ClientGameTestContext context, TestServerContext server) {
		rollTo(context, 60.0);
		double rollBefore = roll(context);
		server.runCommand("execute as @a at @s run tp @s ~ ~ ~ 90 10");
		context.waitTicks(3);
		BodyOrientation.Angles angles = context.computeOnClient(minecraft -> FreeOrientation.angles());
		SpaceCraft.LOGGER.info("[FreeOrientationTest] /tp avec rotation : lacet {}, tangage {}, roulis {} → {}", angles.yaw(), angles.pitch(), rollBefore,
			angles.roll());
		expect(Math.abs(Mth.wrapDegrees(angles.yaw() - 90.0)) < 0.5 && Math.abs(angles.pitch() - 10.0) < 0.5, "regard du /tp non repris : " + angles);
		expect(Math.abs(Mth.wrapDegrees(angles.roll() - rollBefore)) < 1.0, "roulis perdu au /tp : " + rollBefore + " → " + angles.roll());
	}

	/**
	 * Sorties : spectateur (retour immédiat au regard vanilla), vol créatif et eau (redressement puis regard vanilla) ;
	 * le vol libre revient ensuite.
	 */
	static void exits(ClientGameTestContext context, TestServerContext server) {
		rollTo(context, 90.0);
		server.runCommand("gamemode spectator @a");
		context.waitFor(minecraft -> minecraft.player.isSpectator(), 40);
		context.waitTick();
		expect(mode(context) == OrientationController.Mode.VANILLA, "spectateur : retour immédiat attendu, " + state(context));
		server.runCommand("gamemode survival @a");
		context.waitFor(minecraft -> FreeOrientation.isFree(), 40);

		rollTo(context, 90.0);
		server.runCommand("gamemode creative @a");
		context.waitTicks(3);
		context.runOnClient(minecraft -> {
			minecraft.player.getAbilities().flying = true;
			minecraft.player.onUpdateAbilities();
		});
		expectRighting(context, "vol créatif");
		context.runOnClient(minecraft -> {
			minecraft.player.getAbilities().flying = false;
			minecraft.player.onUpdateAbilities();
		});
		server.runCommand("gamemode survival @a");
		context.waitFor(minecraft -> FreeOrientation.isFree(), 40);

		rollTo(context, 90.0);
		// Cage de verre remplie d'eau autour du joueur (l'eau ne s'écoule pas dans le vide).
		server.runCommand("execute in spacecraft:space as @a at @s run fill ~-2 ~-2 ~-2 ~2 ~3 ~2 minecraft:glass hollow");
		server.runCommand("execute in spacecraft:space as @a at @s run fill ~-1 ~-1 ~-1 ~1 ~2 ~1 minecraft:water");
		expectRighting(context, "eau");
		server.runCommand("execute in spacecraft:space as @a at @s run fill ~-3 ~-3 ~-3 ~3 ~4 ~3 minecraft:air");
		context.waitFor(minecraft -> FreeOrientation.isFree(), 60);
		log(context, "après les sorties");
	}

	private static void expectRighting(ClientGameTestContext context, String cause) {
		context.waitTicks(2);
		expect(mode(context) == OrientationController.Mode.RIGHTING, cause + " : redressement attendu, " + state(context));
		int ticks = 0;
		while (mode(context) != OrientationController.Mode.VANILLA) {
			expect(++ticks <= 25, cause + " : pas de retour au regard vanilla en 25 ticks, " + state(context));
			context.waitTick();
		}
		float up = context.computeOnClient(minecraft -> minecraft.gameRenderer.mainCamera().upVector().y());
		SpaceCraft.LOGGER.info("[FreeOrientationTest] {} : redressé en {} ticks, haut.y {}", cause, ticks, up);
	}

	/**
	 * {@code spacecraft space return} en vol libre : retour à l'overworld en regard vanilla, plus d'orientation diffusée ;
	 * puis retour dans l'espace, vol libre de nouveau.
	 */
	static void spaceReturn(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks) {
		rollTo(context, 45.0);
		float[] look = context.computeOnClient(minecraft -> new float[] {minecraft.player.getYRot(), minecraft.player.getXRot()});
		server.runCommand("spacecraft space return @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() != SpaceDimensions.SPACE, 600);
		context.waitTicks(10);
		float[] after = context.computeOnClient(minecraft -> new float[] {minecraft.player.getYRot(), minecraft.player.getXRot()});
		SpaceCraft.LOGGER.info("[FreeOrientationTest] retour à l'overworld : regard ({}, {}) → ({}, {}), {}", look[0], look[1], after[0], after[1],
			state(context));
		// La commande téléporte au point d'apparition avec son propre regard (contrairement au passage orbital, PlayerTransit,
		// qui garde lacet et tangage) : seul le retour au regard vanilla est attendu.
		expect(mode(context) == OrientationController.Mode.VANILLA, "retour à l'overworld : regard vanilla attendu");
		expect(Math.abs(after[1]) <= 90.0F, "regard vanilla valide au retour");
		boolean gone = server.computeOnServer(s -> player(s).getAttached(ModAttachments.BODY_ORIENTATION) == null);
		expect(gone, "orientation encore diffusée après le retour à l'overworld");
		server.runCommand("spacecraft space @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceDimensions.SPACE, 600);
		context.waitTicks(20);
		server.runCommand("execute in spacecraft:space run tp @a 0.5 " + SPACE_Y + " 0.5 0 0");
		context.waitTicks(2);
		waitForChunks.run();
		context.waitFor(minecraft -> FreeOrientation.isFree(), 40);
	}

	/** Mort en vol libre : regard vanilla tout de suite ; après la réapparition, rien n'est diffusé par le serveur. */
	static void deathInFreeFlight(ClientGameTestContext context, TestServerContext server) {
		rollTo(context, 90.0);
		server.runCommand("kill @a");
		context.waitFor(minecraft -> minecraft.player != null && minecraft.player.isDeadOrDying(), 100);
		context.waitTick();
		expect(mode(context) == OrientationController.Mode.VANILLA, "mort : regard vanilla attendu, " + state(context));
		context.waitTicks(25);
		context.runOnClient(minecraft -> minecraft.player.respawn());
		context.waitFor(minecraft -> minecraft.player != null && minecraft.player.isAlive(), 200);
		context.runOnClient(minecraft -> minecraft.gui.setScreen(null));
		context.waitTicks(10);
		expect(mode(context) == OrientationController.Mode.VANILLA, "réapparu : regard vanilla attendu, " + state(context));
		boolean none = server.computeOnServer(s -> player(s).getAttached(ModAttachments.BODY_ORIENTATION) == null);
		expect(none, "orientation diffusée après la réapparition");
		log(context, "réapparu");
	}

	/**
	 * Reconnexion (serveur dédié) : le roulis est perdu (rien n'est persistant) ; le vol libre reprend depuis le regard
	 * sauvegardé, roulis nul.
	 */
	static void afterReconnection(ClientGameTestContext context, TestServerContext server, float[] look) {
		context.waitFor(minecraft -> minecraft.player != null && FreeOrientation.isFree(), 200);
		context.waitTicks(5);
		BodyOrientation.Angles angles = context.computeOnClient(minecraft -> FreeOrientation.angles());
		SpaceCraft.LOGGER.info("[FreeOrientationTest] reconnexion : regard sauvegardé ({}, {}), repris {}", look[0], look[1], angles);
		expect(Math.abs(angles.roll()) < 1.0, "reconnexion : roulis non nul " + angles.roll());
		expect(Math.abs(Mth.wrapDegrees(angles.yaw() - look[0])) < 1.0 && Math.abs(angles.pitch() - look[1]) < 1.0,
			"reconnexion : regard sauvegardé non repris " + angles);
	}

	// --- Redressement (solo) ---------------------------------------------------------------------------

	/**
	 * Redressement : gravité rendue (crochet de test, solo seulement) en plein roulis : retour au regard vanilla en 25 ticks
	 * au plus, caméra droite ; A tenu ne roule plus et jette un objet ; l'orientation diffusée par le serveur disparaît.
	 */
	static void righting(ClientGameTestContext context, TestServerContext server, String prefix) {
		rollTo(context, 90.0);
		TestHooks.setNaturalGravity(1.0);
		try {
			int ticks = 0;
			while (mode(context) != OrientationController.Mode.VANILLA) {
				if (++ticks > 25) {
					throw new AssertionError("pas de retour au regard vanilla en 25 ticks : " + state(context));
				}
				context.waitTick();
			}
			log(context, "redressé en " + ticks + " ticks");
			context.waitTick();
			float up = context.computeOnClient(minecraft -> minecraft.gameRenderer.mainCamera().upVector().y());
			expect(up > 0.999F, "caméra pas droite après le redressement : haut.y = " + up);
			boolean vanillaModel = context.computeOnClient(minecraft -> minecraft.getEntityRenderDispatcher().getRenderer(minecraft.player)
				.createRenderState(minecraft.player, 1.0F).getData(BodyRendering.BODY) == null);
			expect(vanillaModel, "donnée BODY encore présente au regard vanilla (part de tête 1, roulis nul)");
			context.getInput().holdKeyFor(ModKeyMappings.ROLL_LEFT, 5);
			context.waitTicks(5);
			float upAfterA = context.computeOnClient(minecraft -> minecraft.gameRenderer.mainCamera().upVector().y());
			expect(upAfterA > 0.999F, "A roule encore en gravité : haut de la caméra " + upAfterA);
			expectStack(context, server, STACK - 1, "A jette un objet hors vol libre");
			Shots.take(context, prefix + "_04_redresse");
			context.waitTicks(5);
			boolean gone = server.computeOnServer(s -> player(s).getAttached(ModAttachments.BODY_ORIENTATION) == null);
			expect(gone, "orientation du joueur réel encore diffusée après le retour au regard vanilla");
		} finally {
			TestHooks.setNaturalGravity(Double.NaN);
		}
	}

	// --- Vol prolongé (serveur dédié) ------------------------------------------------------------------

	/** {@code ticks} ticks de vol libre : roulis alternés, poussées, souris ; le joueur reste connecté. */
	static void longFlight(ClientGameTestContext context, int ticks) {
		for (int tick = 0; tick < ticks; tick += 40) {
			int phase = tick / 40 % 4;
			switch (phase) {
				case 0 -> context.getInput().holdKey(ModKeyMappings.ROLL_LEFT);
				case 1 -> context.getInput().holdKey(options -> options.keyUp);
				case 2 -> context.getInput().holdKey(ModKeyMappings.ROLL_RIGHT);
				default -> context.getInput().holdKey(options -> options.keyDown);
			}
			for (int step = 0; step < 4; step++) {
				context.waitTicks(5);
				double direction = phase < 2 ? 1.0 : -1.0;
				context.getInput().moveCursor(20.0 * direction, 10.0 * direction);
			}
			switch (phase) {
				case 0 -> context.getInput().releaseKey(ModKeyMappings.ROLL_LEFT);
				case 1 -> context.getInput().releaseKey(options -> options.keyUp);
				case 2 -> context.getInput().releaseKey(ModKeyMappings.ROLL_RIGHT);
				default -> context.getInput().releaseKey(options -> options.keyDown);
			}
			context.waitTicks(20);
			expect(connected(context), "déconnecté pendant le vol libre (tick " + tick + ")");
			expect(context.computeOnClient(minecraft -> FreeOrientation.isFree()), "vol libre perdu (tick " + tick + ") : " + state(context));
		}
		log(context, "après " + ticks + " ticks de vol libre");
	}

	// --- Outils ----------------------------------------------------------------------------------------

	/** Roulis vers {@code target} (degrés) avec A ou E, tenue arrondie au tick (4,5° par tick). */
	static void rollTo(ClientGameTestContext context, double target) {
		double delta = Mth.wrapDegrees(target - roll(context));
		int ticks = (int) Math.round(Math.abs(delta) / SuitSettings.rollDegreesPerTick);
		if (ticks > 0) {
			context.getInput().holdKeyFor(delta > 0.0 ? ModKeyMappings.ROLL_LEFT : ModKeyMappings.ROLL_RIGHT, ticks);
		}
		context.waitTick();
	}

	static ServerPlayer player(MinecraftServer server) {
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			if (!"Equipier".equals(player.getGameProfile().name())) {
				return player;
			}
		}
		throw new AssertionError("joueur réel introuvable");
	}

	private static @Nullable ServerPlayer mate(MinecraftServer server, int id) {
		return server.getLevel(SpaceDimensions.SPACE).getEntity(id) instanceof ServerPlayer mate ? mate : null;
	}

	static int teleports(TestServerContext server) {
		return server.computeOnServer(s -> ServerShipAttachments.session(player(s)).teleports);
	}

	static double roll(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> FreeOrientation.angles().roll());
	}

	static Vec3 cameraForward(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> {
			Vector3fc f = minecraft.gameRenderer.mainCamera().forwardVector();
			return new Vec3(f.x(), f.y(), f.z());
		});
	}

	static OrientationController.Mode mode(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> FreeOrientation.mode());
	}

	/** Pile en main du joueur réel côté serveur (et client) : {@code expected} pierres. */
	static void expectStack(ClientGameTestContext context, TestServerContext server, int expected, String message) {
		int client = context.computeOnClient(minecraft -> minecraft.player.getMainHandItem().getCount());
		int serverCount = server.computeOnServer(s -> player(s).getMainHandItem().getCount());
		expect(client == expected && serverCount == expected, message + " : client " + client + ", serveur " + serverCount);
	}

	static String state(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> {
			LocalPlayer player = minecraft.player;
			BodyOrientation.Angles angles = FreeOrientation.angles();
			return String.format(Locale.ROOT, "mode %s, lacet %.2f, tangage %.2f, roulis %.2f, h %.2f, gravité %.5f, position %s, vitesse %s",
				FreeOrientation.mode(), angles.yaw(), angles.pitch(), angles.roll(), FreeOrientation.headShare(), player.getGravity(),
				player.position(), player.getDeltaMovement());
		});
	}

	static void log(ClientGameTestContext context, String phase) {
		SpaceCraft.LOGGER.info("[FreeOrientationTest] {} : {}", phase, state(context));
	}

	static void expect(boolean condition, @Nullable String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	static boolean connected(ClientGameTestContext context) {
		return context.computeOnClient((Minecraft minecraft) -> minecraft.getConnection() != null && minecraft.player != null && minecraft.level != null);
	}
}
