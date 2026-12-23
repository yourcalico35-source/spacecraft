package com.spacecraft.test.client;

import com.mojang.authlib.GameProfile;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.ship.ClientAttachment;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.test.Cockpits;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.Camera;
import net.minecraft.client.CameraType;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

/**
 * Scénario de vie à bord commun au test solo et au test sur serveur dédié (captures dans
 * build/run/clientGameTest/screenshots) : un pont 7×7 aux murs de
 * 2 blocs (ouvert au sud), assemblé, gravité des vaisseaux coupée pour qu'il vole en ligne droite ; le joueur s'y
 * attache, reste immobile pendant que le vaisseau avance à 10 m/s et tourne à 0,5 rad/s (le pont ne bouge pas à
 * l'écran, le monde tourne), puis marche contre un mur et saute ; il s'assied dans un poste posé pour l'occasion et descend
 * (Maj) pendant un virage à 50 m/s ; enfin il sort par l'ouverture et saute hors du vaisseau en mouvement en gardant son élan.
 *
 * <p>À chaque tick : boîte locale libre (aucune traversée), au sol ⇒ pieds exactement sur le pont, sommet d'un saut
 * ≈ 1,25 bloc ; à la fin, positions locales client et serveur identiques et aucune correction serveur.
 */
final class ShipLifeScenario {
	/** Pont : plancher y = −56 (dessus en −55), x et z de −3 à 3 ; murs de 2 blocs sur les bords, sauf au sud (z = 3). */
	private static final int FLOOR_Y = -56;

	/** Vanilla ignore le premier mouvement de souris après la capture du curseur (à chaque entrée dans un monde). */
	private static boolean mouseUsed;

	private ShipLifeScenario() {
	}

	/** Pont construit et assemblé, joueur posé au centre et attaché (vérifié client et serveur). */
	static void setUp(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks) {
		mouseUsed = false;
		server.runCommand("time set noon");
		server.runCommand("weather clear");
		server.runCommand("gamerule advance_time false");
		server.runCommand("gamemode survival @a");
		server.runCommand("effect give @a minecraft:resistance infinite 4 true");
		buildDeck(server);
		context.waitTicks(3);
		server.runCommand("spacecraft ship assemble 0 " + FLOOR_Y + " 0");
		context.waitTicks(5);
		// Au centre du pont, regard vers le nord (mur du fond) et un peu vers le bas.
		server.runCommand("tp @a 0.5 " + (FLOOR_Y + 1) + " 0.5 180 20");
		context.waitTicks(10);
		waitForChunks.run();
		assertAttached(context, server, true, "posé sur le pont");
	}

	/** Plancher d'armure lourde, murs d'armure légère sur trois côtés, une fenêtre pour voir le monde tourner. */
	static void buildDeck(TestServerContext server) {
		server.runCommand("fill -3 " + FLOOR_Y + " -3 3 " + FLOOR_Y + " 3 spacecraft:heavy_armor_block");
		int wallMin = FLOOR_Y + 1;
		int wallMax = FLOOR_Y + 2;
		server.runCommand("fill -3 " + wallMin + " -3 3 " + wallMax + " -3 spacecraft:light_armor_block");
		server.runCommand("fill -3 " + wallMin + " -3 -3 " + wallMax + " 2 spacecraft:light_armor_block");
		server.runCommand("fill 3 " + wallMin + " -3 3 " + wallMax + " 2 spacecraft:light_armor_block");
		server.runCommand("setblock 0 " + wallMax + " -3 spacecraft:window_block");
	}

	// --- Phases ----------------------------------------------------------------------------------

	/** Immobile sur le pont pendant que le vaisseau avance et tourne : la position locale ne change pas. */
	static void standStillWhileRotating(ClientGameTestContext context, TestServerContext server, String shotPrefix) {
		server.runCommand("spacecraft ship velocity nearest 10 0 0");
		server.runCommand("spacecraft ship spin nearest 0 0.5 0");
		context.waitTicks(10);
		Vec3 start = localFeet(context);
		for (int shot = 0; shot < 3; shot++) {
			for (int tick = 0; tick < 12; tick++) {
				context.waitTick();
				checkTick(context, "immobile");
			}
			Shots.take(context, shotPrefix + "_0" + (2 + shot) + "_immobile_rotation");
		}
		Vec3 end = localFeet(context);
		log(context, server, "immobile en rotation");
		if (start.distanceTo(end) > 1.0e-6) {
			throw new AssertionError("Le joueur immobile a glissé sur le pont : " + start + " → " + end);
		}
		String camera = context.computeOnClient(ShipLifeScenario::checkCameraRigidity);
		if (camera != null) {
			throw new AssertionError(camera);
		}
		float legs = context.computeOnClient(minecraft -> minecraft.player.walkAnimation.speed());
		if (legs > 0.01F) {
			throw new AssertionError("Jambes animées alors que le joueur est immobile sur le vaisseau : " + legs);
		}
	}

	/**
	 * Caméra rigide par rapport au pont : pour des fractions d'image 0 ; 0,25 ; 0,5 ; 0,75, la vraie mise à jour de la
	 * caméra (mixins compris) place l'œil, ramené dans le repère local par la pose de rendu du vaisseau, à moins de 1e-4
	 * de l'œil local ; et le regard monde dérivé (visée vanilla) suit l'axe avant de la caméra. Null si tout va bien.
	 */
	private static @Nullable String checkCameraRigidity(Minecraft minecraft) {
		Camera camera = minecraft.gameRenderer.mainCamera();
		LocalPlayer player = minecraft.player;
		ShipAttachment attachment = ShipAttachable.of(player);
		ShipEntity ship = ClientAttachment.shipOf(player);
		if (attachment == null || ship == null) {
			return "caméra : joueur non attaché";
		}
		ClientShipState state = (ClientShipState) ship.getClientExtension();
		Vec3 eyeLocal = attachment.feet.add(0.0, player.getEyeHeight(), 0.0);
		StringBuilder report = new StringBuilder();
		for (float partialTick : new float[] {0.0F, 0.25F, 0.5F, 0.75F}) {
			camera.update(fixedPartialTick(partialTick));
			Vec3 local = state.renderTransform(partialTick).toLocal(camera.position());
			double gap = local.distanceTo(eyeLocal);
			Vector3fc forward = camera.forwardVector();
			Vec3 view = player.getViewVector(partialTick);
			double dot = forward.x() * view.x + forward.y() * view.y + forward.z() * view.z;
			report.append(String.format(Locale.ROOT, " pt=%.2f écart=%.2e dot=%.7f;", partialTick, gap, dot));
			if (gap > 1.0e-4 || dot < 0.99999) {
				return "Caméra non rigide par rapport au pont :" + report;
			}
		}
		SpaceCraft.LOGGER.info("[ShipLifeTest] caméra rigide :{}", report);
		return null;
	}

	private static DeltaTracker fixedPartialTick(float partialTick) {
		return new DeltaTracker() {
			@Override
			public float getGameTimeDeltaTicks() {
				return 0.0F;
			}

			@Override
			public float getGameTimeDeltaPartialTick(boolean ignoreFrozenGame) {
				return partialTick;
			}

			@Override
			public float getRealtimeDeltaTicks() {
				return 0.0F;
			}
		};
	}

	/**
	 * Un second joueur (joueur fictif côté serveur, attaché par le serveur) se tient sur le pont : le client le voit comme
	 * un joueur distant placé avec sa propre pose du vaisseau, immobile sur le pont pendant la rotation. Puis vue de soi en
	 * troisième personne, vaisseau incliné de 30° en roulis : le modèle suit le pont, sans ombre.
	 */
	static void remotePlayerAndThirdPerson(ClientGameTestContext context, TestServerContext server, String shotPrefix) {
		Vec3 remoteFeet = context.computeOnClient(minecraft -> ShipAttachable.of(minecraft.player).feet.add(-1.0, 0.0, -1.5));
		int remoteId = server.computeOnServer(s -> {
			ServerLevel level = s.overworld();
			CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(UUID.randomUUID(), "Passager"), false);
			ServerPlayer passenger = new ServerPlayer(s, level, cookie.gameProfile(), cookie.clientInformation());
			Connection connection = new Connection(PacketFlow.SERVERBOUND);
			new EmbeddedChannel(connection);
			s.getPlayerList().placeNewPlayer(connection, passenger, cookie);
			ShipEntity ship = ShipManager.get(level).ships().iterator().next();
			if (!ServerShipAttachments.serverAttach(passenger, ship, remoteFeet, 0.0F, 0.0F)) {
				throw new AssertionError("attache imposée du second joueur refusée");
			}
			return passenger.getId();
		});
		try {
			context.waitTicks(30);
			Vec3[] seen = new Vec3[3];
			for (int i = 0; i < 3; i++) {
				// Le joueur distant est placé avec la pose courante du vaisseau vue par ce client, à ses pieds locaux.
				String error = context.computeOnClient(minecraft -> {
					Entity remote = minecraft.level.getEntity(remoteId);
					ShipAttachment attachment = remote == null ? null : ShipAttachable.of(remote);
					ShipEntity ship = remote == null ? null : ClientAttachment.shipOf(minecraft.player);
					if (attachment == null || ship == null) {
						return "joueur distant non attaché côté client : " + remote;
					}
					ShipTransform pose = ((ClientShipState) ship.getClientExtension()).currentTransform();
					Vec3 expected = AttachFrames.worldPosition(pose, attachment.feet, remote.getEyeHeight());
					double gap = remote.position().distanceTo(expected);
					double local = attachment.feet.distanceTo(remoteFeet);
					return gap > 1.0e-6 || local > 1.0e-4 ? String.format(Locale.ROOT, "écart monde %.2e, local %.2e", gap, local) : null;
				});
				if (error != null) {
					throw new AssertionError(error);
				}
				seen[i] = context.computeOnClient(minecraft -> minecraft.level.getEntity(remoteId).position());
				float legs = context.computeOnClient(minecraft -> ((LivingEntity) minecraft.level.getEntity(remoteId)).walkAnimation.speed());
				if (legs > 0.01F) {
					throw new AssertionError("Jambes du joueur distant immobile animées : " + legs);
				}
				Shots.take(context, shotPrefix + "_remote_0" + (i + 1));
				context.waitTicks(15);
			}
			SpaceCraft.LOGGER.info("[ShipLifeTest] joueur distant vu en {} puis {} puis {} (monde, le vaisseau file et tourne)", seen[0], seen[1], seen[2]);

			// Vue de soi en troisième personne, roulis de 30° : rotation arrêtée, pose inclinée imposée.
			server.runCommand("spacecraft ship spin nearest 0 0 0");
			server.runOnServer(s -> {
				ShipEntity ship = ShipManager.get(s.overworld()).ships().iterator().next();
				// Roulis autour de l'axe du regard (le joueur regarde le nord local, −Z).
				ship.setPose(ship.getTransform().position(), new Quaterniond().rotationZ(Math.toRadians(30.0)));
			});
			context.waitTicks(10);
			Shots.take(context, shotPrefix + "_roulis_premiere_personne");
			context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.THIRD_PERSON_FRONT));
			context.waitTicks(5);
			Shots.take(context, shotPrefix + "_troisieme_personne_roulis");
			context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.FIRST_PERSON));
			context.waitTicks(2);
			checkTick(context, "roulis");
			// Retour à plat, rotation relancée pour la suite.
			server.runOnServer(s -> {
				ShipEntity ship = ShipManager.get(s.overworld()).ships().iterator().next();
				ship.setPose(ship.getTransform().position(), new Quaterniond());
			});
			server.runCommand("spacecraft ship spin nearest 0 0.5 0");
			context.waitTicks(10);
		} finally {
			server.runOnServer(s -> {
				ServerPlayer passenger = (ServerPlayer) s.overworld().getEntity(remoteId);
				if (passenger != null) {
					s.getPlayerList().remove(passenger);
				}
			});
		}
	}

	/** Marche vers le mur nord, glisse le long, saute trois fois ; jamais de traversée, sauts de 1,25 bloc. */
	static void walkAndJump(ClientGameTestContext context, TestServerContext server, String shotPrefix, int ticks) {
		double maxJump = 0.0;
		int jumps = 0;
		context.getInput().holdKey(options -> options.keyUp);
		// Virages alternés (+30°, −30°) : le joueur longe les murs sans jamais repartir vers l'ouverture sud.
		float expectedYaw = context.computeOnClient(minecraft -> ShipAttachable.of(minecraft.player).yaw);
		boolean firstMove = !mouseUsed;
		for (int tick = 0; tick < ticks; tick++) {
			if (tick % 30 == 20) {
				context.getInput().holdKey(options -> options.keyJump);
				jumps++;
			}
			if (tick % 30 == 22) {
				context.getInput().releaseKey(options -> options.keyJump);
			}
			if (tick % 60 >= 30 && tick % 60 < 36) {
				// Tourner le regard en marchant (souris ; le tout premier mouvement de la session est ignoré par vanilla) :
				// la marche suit le regard local.
				int direction = (tick / 60) % 2 == 0 ? 1 : -1;
				context.getInput().moveCursor(40 * direction, 0);
				if (firstMove) {
					firstMove = false;
				} else {
					expectedYaw += direction * 40 * 0.15F;
				}
				mouseUsed = true;
			}
			context.waitTick();
			TickState state = checkTick(context, "marche");
			maxJump = Math.max(maxJump, state.feet.y - localFloorTop(context));
			if (tick == 8 || tick == 95) {
				Shots.take(context, shotPrefix + (tick == 8 ? "_05_marche" : "_06_saut"));
			}
		}
		context.getInput().releaseKey(options -> options.keyUp);
		context.waitTicks(20);
		log(context, server, "après la marche (" + jumps + " sauts, sommet " + String.format(Locale.ROOT, "%.3f", maxJump) + ")");
		float yaw = context.computeOnClient(minecraft -> ShipAttachable.of(minecraft.player).yaw);
		if (Math.abs(yaw - expectedYaw) > 1.0F) {
			throw new AssertionError("La souris n'a pas tourné le regard local comme attendu : lacet " + yaw + ", attendu " + expectedYaw);
		}
		if (Math.abs(maxJump - 1.25) > 0.05) {
			throw new AssertionError("Sommet de saut local inattendu : " + maxJump + " (attendu 1,25 ± 0,05)");
		}
		compareWithServer(context, server);
	}

	/** Vitesse (m/s) et rotation (rad/s) du virage de {@link #seatExitInFlight} : un cercle de 33 blocs de rayon. */
	private static final double TURN_SPEED = 50.0;
	private static final double TURN_RATE = 1.5;

	/**
	 * Maj en vol à 50 m/s en virage (faille de la descente, treizième passage) : un poste de pilotage est posé dans le coin nord-ouest du
	 * pont, le joueur y est assis, le vaisseau vole en cercle (vitesse et rotation imposées à chaque tick), puis le vrai client appuie
	 * sur Maj 5 ticks. Le joueur descend et reste attaché au pont, jamais dans un bloc, pendant 40 ticks de virage ; une seule
	 * téléportation serveur depuis qu'il est assis (la descente), ni détachement imposé, ni revendication refusée ; à l'arrêt, pieds
	 * locaux identiques côté client et côté serveur. Le poste est retiré et le vol d'avant (10 m/s, 0,5 rad/s) rétabli. L'étape fait
	 * exactement deux téléportations serveur, la mise en selle et la descente, vérifiées ici ; elle les rend, et le test dédié les
	 * retranche de son bilan (aucune autre n'y est tolérée).
	 */
	static int seatExitInFlight(ClientGameTestContext context, TestServerContext server, String shotPrefix) {
		// Siège en (−2, pont + 1, −1) monde à l'assemblage, regard vers le nord : nez, verrière et masse arrière en x = −2, z de −2 à 0.
		BlockPos seat = server.computeOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).ships().iterator().next();
			BoundingBox bounds = ship.getStorage().bounds();
			return new BlockPos(bounds.minX() + 1, bounds.minY() + 1, bounds.minZ() + 2);
		});
		int[] before = server.computeOnServer(s -> {
			ServerShipAttachments.Session session = ServerShipAttachments.session(player(s));
			return new int[] {session.teleports, session.forcedDetaches, session.rejectedClaims};
		});
		long start = server.computeOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).ships().iterator().next();
			for (Map.Entry<BlockPos, BlockState> cell : Cockpits.states(seat, Direction.NORTH).entrySet()) {
				ship.setBlockState(cell.getKey(), cell.getValue());
			}
			// Assis aussitôt (le poste a pu être posé sur lui) : remise en selle imposée, sans délai d'embarquement.
			if (!ship.reseatAfterTransit(player(s), seat)) {
				throw new AssertionError("joueur pas assis dans le poste posé en " + seat.toShortString());
			}
			return (long) s.getTickCount();
		});
		context.waitTicks(5);
		boolean seated = context.computeOnClient(minecraft -> minecraft.player.getVehicle() instanceof ShipEntity);
		if (!seated) {
			throw new AssertionError("Le client ne se voit pas assis dans le poste");
		}
		int[] seatedCounts = server.computeOnServer(s -> {
			ServerShipAttachments.Session session = ServerShipAttachments.session(player(s));
			return new int[] {session.teleports, session.forcedDetaches, session.rejectedClaims};
		});
		for (int tick = 0; tick < 20; tick++) {
			steer(server, start);
			context.waitTick();
		}
		Shots.take(context, shotPrefix + "_seat_virage_assis");
		log(context, server, "assis, virage à 50 m/s");
		context.getInput().holdKey(options -> options.keyShift);
		for (int tick = 0; tick < 5; tick++) {
			steer(server, start);
			context.waitTick();
		}
		context.getInput().releaseKey(options -> options.keyShift);
		int attachedAt = -1;
		for (int tick = 0; tick < 60; tick++) {
			steer(server, start);
			context.waitTick();
			if (attachedAt < 0) {
				boolean attached = context.computeOnClient(minecraft -> ShipAttachable.isAttached(minecraft.player));
				if (attached) {
					attachedAt = tick;
				} else if (tick >= 20) {
					throw new AssertionError("Pas attaché au pont 20 ticks après la descente en vol");
				}
				continue;
			}
			checkTick(context, "descente en vol");
			if (tick - attachedAt == 10) {
				Shots.take(context, shotPrefix + "_seat_virage_descendu");
			}
		}
		// Vol d'avant rétabli, poste retiré (le joueur est descendu à l'est du siège).
		server.runCommand("spacecraft ship velocity nearest 10 0 0");
		server.runCommand("spacecraft ship spin nearest 0 0.5 0");
		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).ships().iterator().next();
			for (BlockPos cell : Cockpits.states(seat, Direction.NORTH).keySet()) {
				ship.setBlockState(cell, Blocks.AIR.defaultBlockState());
			}
		});
		context.waitTicks(10);
		assertAttached(context, server, true, "après la descente en vol");
		log(context, server, "après la descente en vol (" + attachedAt + " ticks pour l'attache)");
		compareWithServer(context, server);
		int[] after = server.computeOnServer(s -> {
			ServerShipAttachments.Session session = ServerShipAttachments.session(player(s));
			return new int[] {session.teleports, session.forcedDetaches, session.rejectedClaims};
		});
		if (after[0] - seatedCounts[0] != 1) {
			throw new AssertionError((after[0] - seatedCounts[0]) + " téléportation(s) serveur depuis la mise en selle (attendu : la descente seule)");
		}
		if (after[1] != seatedCounts[1] || after[2] != seatedCounts[2]) {
			throw new AssertionError("Détachement imposé (" + (after[1] - seatedCounts[1]) + ") ou revendication refusée (" + (after[2] - seatedCounts[2])
				+ ") pendant la descente en vol");
		}
		if (after[0] - before[0] != 2) {
			throw new AssertionError((after[0] - before[0]) + " téléportation(s) serveur pendant l'étape (attendu : la mise en selle et la descente)");
		}
		return after[0] - before[0];
	}

	/**
	 * Virage de {@link #seatExitInFlight} au tick serveur courant : vitesse horizontale de cap {@code ω·t}, rotation {@code ω} autour de la
	 * verticale, assiette tenue (le pont n'est pas symétrique : sa rotation autour de la verticale n'est pas un axe principal).
	 */
	private static void steer(TestServerContext server, long start) {
		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).ships().iterator().next();
			double heading = TURN_RATE * ShipPhysics.TICK_SECONDS * (s.getTickCount() - start);
			ship.setVelocity(new Vector3d(TURN_SPEED * Math.cos(heading), 0.0, -TURN_SPEED * Math.sin(heading)));
			Vector3d up = ship.getTransform().rotation().transform(new Vector3d(0.0, 1.0, 0.0), new Vector3d());
			Vector3d level = up.cross(new Vector3d(0.0, 1.0, 0.0), new Vector3d()).mul(5.0);
			ship.setAngularVelocity(new Vector3d(level.x, TURN_RATE + level.y, level.z));
		});
	}

	/**
	 * Rotation arrêtée, le vaisseau file vers l'est à 10 m/s : le joueur se tourne vers l'ouverture sud, y court et saute
	 * dehors. Détaché, il garde la vitesse du vaisseau (+X) puis la perd dans l'air (traînée vanilla).
	 */
	static void jumpOffTheMovingShip(ClientGameTestContext context, TestServerContext server, String shotPrefix) {
		server.runCommand("spacecraft ship spin nearest 0 0 0");
		// Orientation remise à l'identité : axes locaux = axes monde, l'ouverture sud regarde +Z, le vaisseau file vers +X.
		server.runOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).ships().iterator().next();
			ship.setPose(ship.getTransform().position(), new Quaterniond());
		});
		context.waitTicks(10);
		// Regard local vers le sud (+Z local), quelle que soit la rotation accumulée.
		context.runOnClient(minecraft -> {
			ShipAttachment attachment = ShipAttachable.of(minecraft.player);
			attachment.yaw = 0.0F;
			attachment.pitch = 10.0F;
		});
		context.waitTicks(2);
		Shots.take(context, shotPrefix + "_07_vers_ouverture");
		context.getInput().holdKey(options -> options.keyUp);
		context.getInput().holdKey(options -> options.keySprint);
		Vec3 detachVelocity = null;
		double shipSpeed = 10.0 / 20.0;
		for (int tick = 0; tick < 60 && detachVelocity == null; tick++) {
			if (tick == 12) {
				context.getInput().holdKey(options -> options.keyJump);
			}
			context.waitTick();
			detachVelocity = context.computeOnClient(minecraft -> ShipAttachable.isAttached(minecraft.player) ? null : minecraft.player.getDeltaMovement());
		}
		context.getInput().releaseKey(options -> options.keyJump);
		context.getInput().releaseKey(options -> options.keyUp);
		context.getInput().releaseKey(options -> options.keySprint);
		if (detachVelocity == null) {
			throw new AssertionError("Le joueur n'a pas quitté le vaisseau par l'ouverture");
		}
		SpaceCraft.LOGGER.info("[ShipLifeTest] vitesse monde au détachement : {}", detachVelocity);
		// Élan : la vitesse du vaisseau (+X) est conservée (à la traînée d'un tick près : × 0,91), la course (+Z) aussi.
		if (detachVelocity.x < shipSpeed * 0.80 || detachVelocity.x > shipSpeed * 1.05 || detachVelocity.z < 0.1) {
			throw new AssertionError("Élan perdu ou faux au détachement : " + detachVelocity + " (vaisseau " + shipSpeed + " bloc/tick en +X)");
		}
		double x0 = context.computeOnClient(minecraft -> minecraft.player.getX());
		context.waitTicks(5);
		double x1 = context.computeOnClient(minecraft -> minecraft.player.getX());
		context.waitTicks(30);
		// Vers l'est : le vaisseau s'éloigne, le joueur est resté au sol.
		Vec3 shipPosition = context.computeOnClient(minecraft -> ShipManager.get(minecraft.level).ships().iterator().next().position());
		context.getInput().lookAt(BlockPos.containing(shipPosition));
		context.waitTicks(3);
		Shots.take(context, shotPrefix + "_08_saut_dehors");
		log(context, server, "hors du vaisseau");
		if (x1 - x0 < 1.0) {
			throw new AssertionError("Trajectoire sans élan après le détachement : " + (x1 - x0) + " bloc en 5 ticks");
		}
		boolean serverAttached = server.computeOnServer(s -> ShipAttachable.isAttached(player(s)));
		if (serverAttached) {
			throw new AssertionError("Le serveur considère encore le joueur attaché");
		}
	}

	// --- Contrôles -------------------------------------------------------------------------------

	private record TickState(Vec3 feet, boolean onGround, boolean free) {
	}

	/** Contrôle d'un tick : attaché, boîte locale libre, au sol ⇒ pieds sur le pont. */
	private static TickState checkTick(ClientGameTestContext context, String phase) {
		TickState state = context.computeOnClient(minecraft -> {
			LocalPlayer player = minecraft.player;
			ShipAttachment attachment = ShipAttachable.of(player);
			ShipEntity ship = ClientAttachment.shipOf(player);
			if (attachment == null || ship == null) {
				return null;
			}
			boolean free = ShipLocalCollider.isFree(ship.getStorage(), AttachFrames.localBox(player, attachment.feet));
			return new TickState(attachment.feet, attachment.onGround, free);
		});
		if (state == null) {
			throw new AssertionError("Joueur détaché pendant la phase « " + phase + " »");
		}
		if (!state.free) {
			throw new AssertionError("Boîte locale dans un bloc du vaisseau (" + phase + ") : " + state.feet);
		}
		double top = localFloorTop(context);
		if (state.onGround && Math.abs(state.feet.y - top) > 1.0e-6) {
			throw new AssertionError("Au sol mais pas sur le pont (" + phase + ") : pieds " + state.feet + ", pont " + top);
		}
		return state;
	}

	private static Vec3 localFeet(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> ShipAttachable.of(minecraft.player).feet);
	}

	/** Dessus du plancher dans le repère local (bloc local minimal + 1). */
	private static double localFloorTop(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> {
			ShipEntity ship = ClientAttachment.shipOf(minecraft.player);
			return ship == null ? Double.NaN : ship.getStorage().bounds().minY() + 1.0;
		});
	}

	static void assertAttached(ClientGameTestContext context, TestServerContext server, boolean expected, String moment) {
		boolean client = context.computeOnClient(minecraft -> ShipAttachable.isAttached(minecraft.player));
		boolean serverSide = server.computeOnServer(s -> ShipAttachable.isAttached(player(s)));
		if (client != expected || serverSide != expected) {
			throw new AssertionError("Attache (" + moment + ") : client " + client + ", serveur " + serverSide + ", attendu " + expected);
		}
	}

	/** Positions locales client et serveur identiques (le joueur est immobile), aucune correction. */
	static void compareWithServer(ClientGameTestContext context, TestServerContext server) {
		Vec3 client = localFeet(context);
		Vec3 serverFeet = server.computeOnServer(s -> {
			ShipAttachment attachment = ShipAttachable.of(player(s));
			return attachment == null ? null : attachment.feet;
		});
		if (serverFeet == null || client.distanceTo(serverFeet) > 0.01) {
			throw new AssertionError("Position locale serveur " + serverFeet + " ≠ client " + client);
		}
		int corrections = server.computeOnServer(s -> ServerShipAttachments.session(player(s)).corrections);
		if (corrections != 0) {
			throw new AssertionError(corrections + " correction(s) serveur pendant la marche");
		}
	}

	static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	static void log(ClientGameTestContext context, TestServerContext server, String moment) {
		String client = context.computeOnClient(ShipLifeScenario::describeClient);
		String serverState = server.computeOnServer(s -> {
			ServerPlayer player = player(s);
			ShipAttachment attachment = ShipAttachable.of(player);
			ServerShipAttachments.Session session = ServerShipAttachments.session(player);
			ShipEntity ship = ShipManager.get(player.level()).ships().stream().findFirst().orElse(null);
			return String.format(Locale.ROOT, "attaché=%s pieds=%s monde=%s corrections=%d refus=%d téléport.=%d vaisseau v=%s ω=%s",
				attachment != null, attachment == null ? "-" : attachment.feet, player.position(), session.corrections, session.rejectedClaims,
				session.teleportsWhileAttached, ship == null ? "-" : ship.getVelocity(), ship == null ? "-" : ship.getAngularVelocity());
		});
		SpaceCraft.LOGGER.info("[ShipLifeTest] {} : client {} ; serveur {}", moment, client, serverState);
	}

	private static String describeClient(Minecraft minecraft) {
		LocalPlayer player = minecraft.player;
		@Nullable ShipAttachment attachment = ShipAttachable.of(player);
		return String.format(Locale.ROOT, "attaché=%s pieds=%s regard=(%.1f, %.1f) monde=%s vitesse=%s seq=%d/%d",
			attachment != null, attachment == null ? "-" : attachment.feet, attachment == null ? 0.0F : attachment.yaw,
			attachment == null ? 0.0F : attachment.pitch, player.position(), player.getDeltaMovement(), ClientAttachment.clientSeq(),
			ClientAttachment.serverSeqSeen());
	}
}
