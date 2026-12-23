package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.ship.ClientDocking;
import com.spacecraft.client.ship.ClientShipPrediction;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.Cockpits;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Amarrage de bout en bout, côté client (P8_DESIGN §15, B8), commun au test solo ({@link ShipDockingClientGameTest}) et à la
 * variante sur serveur dédié ({@link ShipDockingDedicatedClientGameTest}, lot G) : deux vaisseaux en apesanteur, connecteurs
 * face à face. Captures {@code <préfixe>01} (prêt : voyants ambre, vue extérieure), {@code 02} (au poste : ligne d'amarrage du
 * HUD « connecteur prêt »), touche P du pilote (verrouillé, sans ouvrir l'écran des interactions sociales qui partage la
 * touche), {@code 03} (verrouillé : voyants verts, B recalé ; gros plans {@code 01b} et {@code 03b}), {@code 04} (vol en
 * tandem : le groupe monte et tourne, B suit A). Pendant le vol, les faces des deux connecteurs restent confondues dans les
 * poses de rendu des deux vaisseaux (écart < 1e-3 bloc pour des fractions d'image de 0 à 0,75) : la pose du membre est dérivée
 * de celle du repère ({@code ClientDocking}).
 *
 * <p>Lot G (test croisé) : la prédiction du vaisseau piloté, active au poste de A avant le verrouillage, est coupée tant que A
 * est amarré, puis reprend au déverrouillage par la touche P ({@link #predictionAcrossDocking}).
 */
final class ShipDockingScenario {
	static final BlockPos ORIGIN_A = new BlockPos(0, -52, 0);
	static final BlockPos CONNECTOR_A = new BlockPos(3, 0, 1);
	static final BlockPos CONNECTOR_B = BlockPos.ZERO;
	static final BlockPos COCKPIT_A = new BlockPos(1, 1, 1);

	private ShipDockingScenario() {
	}

	/**
	 * Scénario complet. {@code waitForChunks} attend le rendu des chunks du client (solo ou connexion au serveur dédié) ;
	 * {@code prefix} préfixe les captures.
	 */
	static void run(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks, String prefix) {
		waitForChunks.run();
		server.runCommand("time set noon");
		server.runCommand("weather clear");
		server.runCommand("gamerule advance_time false");
		server.runCommand("gamemode spectator @a");
		int[] ids = server.computeOnServer(ShipDockingScenario::spawn);
		look(server, new Vec3(1.0, -49.5, 7.5), new Vec3(4.0, -52.0, 1.5));
		context.waitTicks(10);
		waitForChunks.run();
		waitServer(context, server, s -> DockingService.get(s.overworld()).isReady(ship(s, ids[0]), CONNECTOR_A), 60, "connecteurs jamais prêts : "
			+ server.computeOnServer(s -> describe(s, ids)));
		context.waitTicks(4);
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		Shots.take(context, prefix + "01_pret");
		closeUp(context, server, waitForChunks, prefix + "01b_pret_gros_plan");
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));

		// Au poste de A : HUD « connecteur prêt », prédiction active, puis touche P.
		server.runCommand("gamemode creative @a");
		seat(server, ids);
		context.waitTicks(10);
		waitForChunks.run();
		Shots.take(context, prefix + "02_poste_pret");
		awaitPrediction(context, true, 60, "prédiction inactive au poste de A avant le verrouillage");
		context.getInput().pressKey(ModKeyMappings.SHIP_LOCK);
		waitServer(context, server, s -> ship(s, ids[0]).dock().linkAt(DockLink.Kind.CONNECTOR, CONNECTOR_A) != null, 20,
			"la touche P n'a pas verrouillé");
		context.waitTicks(4);
		String screen = context.computeOnClient(minecraft -> minecraft.gui.screen() == null ? "aucun" : minecraft.gui.screen().getClass().getSimpleName());
		if (!screen.equals("aucun")) {
			throw new AssertionError("P pendant le pilotage a ouvert un écran : " + screen);
		}
		awaitPrediction(context, false, 20, "prédiction toujours active une fois A amarré");
		Shots.take(context, prefix + "02b_poste_verrouille");
		String state = server.computeOnServer(s -> describe(s, ids));
		SpaceCraft.LOGGER.info("[ShipDockingTest] {}verrouillé : {} ; prédiction : {}", prefix, state,
			context.computeOnClient(minecraft -> ClientShipPrediction.stats().cutReason()));

		// Sortie du poste, vue extérieure : voyants verts, B recalé contre A.
		context.getInput().holdKey(options -> options.keyShift);
		context.waitTicks(3);
		context.getInput().releaseKey(options -> options.keyShift);
		context.waitTicks(5);
		server.runCommand("gamemode spectator @a");
		look(server, new Vec3(1.0, -49.5, 7.5), new Vec3(4.0, -52.0, 1.5));
		context.waitTicks(8);
		waitForChunks.run();
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		Shots.take(context, prefix + "03_verrouille");
		closeUp(context, server, waitForChunks, prefix + "03b_verrouille_gros_plan");

		// Vol en tandem : le repère du groupe monte et tourne ; B suit, rigide à toute fraction d'image.
		server.runOnServer(s -> {
			ShipCluster cluster = ship(s, ids[0]).dock().cluster();
			if (cluster == null) {
				throw new AssertionError("groupe non formé");
			}
			cluster.frame().setVelocity(new Vector3d(0.0, 1.5, 0.0));
			cluster.frame().setAngularVelocity(new Vector3d(0.0, 0.5, 0.0));
		});
		look(server, new Vec3(0.0, -47.5, 7.0), new Vec3(3.5, -49.5, 1.0));
		double worst = 0.0;
		int samples = 0;
		for (int tick = 0; tick < 30; tick++) {
			context.waitTick();
			if (tick < 6) {
				continue;
			}
			double[] gap = context.computeOnClient(minecraft -> renderGaps(minecraft.level, ids));
			for (double value : gap) {
				worst = Math.max(worst, value);
				samples++;
			}
		}
		int frame = context.computeOnClient(minecraft -> ClientDocking.frameOf(ids[1]));
		double spin = server.computeOnServer(s -> ship(s, ids[1]).getAngularVelocity().length());
		if (spin < 0.4) {
			throw new AssertionError("le groupe devrait tourner pendant le vol : " + spin + " rad/s");
		}
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipDockingTest] %svol en tandem : écart maximal des faces en rendu %.3e bloc sur %d "
			+ "échantillons (repère client de B : %d, B tourne à %.3f rad/s)", prefix, worst, samples, frame, spin));
		if (frame != ids[0]) {
			throw new AssertionError("le client ne dérive pas B de son repère A : repère " + frame);
		}
		if (samples < 40 || worst > 1.0e-3) {
			throw new AssertionError("faces des connecteurs disjointes en rendu : écart " + worst + " sur " + samples + " échantillons");
		}
		waitForChunks.run();
		Shots.take(context, prefix + "04_tandem");
		server.runOnServer(s -> ship(s, ids[0]).dock().cluster().frame().stopMotion());
		context.waitTicks(5);
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		predictionAcrossDocking(context, server, ids, prefix);
	}

	/**
	 * Lot G : retour au poste de A, toujours amarré (prédiction coupée), puis déverrouillage par la touche P : la prédiction
	 * reprend (rebasage complet puis fondu depuis l'interpolation), B n'est plus dérivé de A.
	 */
	private static void predictionAcrossDocking(ClientGameTestContext context, TestServerContext server, int[] ids, String prefix) {
		server.runCommand("gamemode creative @a");
		seat(server, ids);
		context.waitTicks(20);
		boolean docked = server.computeOnServer(s -> ship(s, ids[0]).dock().cluster() != null);
		if (!docked) {
			throw new AssertionError("le groupe devrait encore être formé");
		}
		awaitPrediction(context, false, 20, "prédiction active alors que A est amarré");
		ClientShipPrediction.Stats cut = context.computeOnClient(minecraft -> {
			ClientShipPrediction.resetStats();
			return ClientShipPrediction.stats();
		});
		context.getInput().pressKey(ModKeyMappings.SHIP_LOCK);
		waitServer(context, server, s -> ship(s, ids[0]).dock().linkAt(DockLink.Kind.CONNECTOR, CONNECTOR_A) == null, 20,
			"la touche P n'a pas déverrouillé");
		// Écarte B pour qu'un verrouillage automatique ne le reprenne pas.
		server.runOnServer(s -> ship(s, ids[1]).setVelocity(new Vector3d(1.0, 0.0, 0.0)));
		int ticks = awaitPrediction(context, true, 60, "la prédiction ne reprend pas après le déverrouillage");
		context.waitTicks(10);
		ClientShipPrediction.Stats resumed = context.computeOnClient(minecraft -> ClientShipPrediction.stats());
		int frame = context.computeOnClient(minecraft -> ClientDocking.frameOf(ids[1]));
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipDockingTest] %sprédiction : coupée amarré (« %s »), reprise %d tick(s) après le "
			+ "déverrouillage (%d reprise(s), %d rebasage(s), %d correction(s), pas visible maximal %.4f bloc) ; repère client de B %d", prefix,
			cut.cutReason(), ticks, resumed.resumes(), resumed.rebases(), resumed.corrections(), resumed.maxVisibleCorrection(), frame));
		Shots.take(context, prefix + "05_deverrouille_poste");
		if (resumed.resumes() < 1 || frame != -1) {
			throw new AssertionError("reprise de la prédiction après le déverrouillage : " + resumed + ", repère de B " + frame);
		}
		if (resumed.maxVisibleCorrection() > 0.1) {
			throw new AssertionError("saut visible à la reprise de la prédiction : " + resumed.maxVisibleCorrection());
		}
		context.getInput().holdKey(options -> options.keyShift);
		context.waitTicks(3);
		context.getInput().releaseKey(options -> options.keyShift);
		context.waitTicks(5);
	}

	private static void seat(TestServerContext server, int[] ids) {
		String seated = server.computeOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			return String.valueOf(ship(s, ids[0]).trySeat(player, COCKPIT_A));
		});
		if (!seated.equals(InteractionResult.SUCCESS.toString())) {
			throw new AssertionError("le joueur doit s'asseoir au poste de A : " + seated);
		}
	}

	/** Attend que la prédiction du vaisseau piloté soit (ou ne soit plus) pleinement active ; renvoie le nombre de ticks. */
	private static int awaitPrediction(ClientGameTestContext context, boolean active, int maxTicks, String failure) {
		for (int tick = 0; tick <= maxTicks; tick++) {
			if (context.computeOnClient(ShipDockingScenario::predicting) == active) {
				return tick;
			}
			context.waitTick();
		}
		throw new AssertionError(failure + " : " + context.computeOnClient(minecraft -> ClientShipPrediction.stats()));
	}

	private static boolean predicting(Minecraft minecraft) {
		ShipEntity ship = minecraft.level == null ? null : PilotView.pilotedShip();
		return ship != null && ship.getClientExtension() instanceof ClientShipState state
			&& state.poseSource() == ClientShipState.OverrideSource.PREDICTION && ClientShipPrediction.isPredicting(ship.getId())
			&& ClientShipPrediction.stats().blend() >= 1.0;
	}

	/** Mise en place côté serveur : A (plateforme, poste tourné vers l'est, batterie, gyroscope, connecteur) et B en face. */
	private static int[] spawn(MinecraftServer server) {
		ServerLevel level = server.overworld();
		ShipBlockStorage a = new ShipBlockStorage();
		BlockState armor = ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
		for (int x = 0; x <= 2; x++) {
			for (int z = 0; z <= 2; z++) {
				a.setBlockState(new BlockPos(x, 0, z), armor);
			}
		}
		Cockpits.put(a, COCKPIT_A, Direction.EAST);
		a.setBlockState(new BlockPos(0, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		a.setBlockState(new BlockPos(0, 1, 2), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
		a.setBlockState(CONNECTOR_A, ModBlocks.CONNECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST));
		ShipBlockStorage b = new ShipBlockStorage();
		b.setBlockState(CONNECTOR_B, ModBlocks.CONNECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.WEST));
		for (int x = 1; x <= 2; x++) {
			for (int z = -1; z <= 1; z++) {
				b.setBlockState(new BlockPos(x, 0, z), armor);
			}
			b.setBlockState(new BlockPos(x, 1, 0), x == 2 ? ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState() : ModBlocks.WINDOW_BLOCK.defaultBlockState());
		}
		ShipEntity shipA = ShipEntity.create(level, a, ORIGIN_A);
		ShipEntity shipB = ShipEntity.create(level, b, ORIGIN_A.offset(4, 0, 1));
		if (!level.addFreshEntity(shipA) || !level.addFreshEntity(shipB)) {
			throw new AssertionError("vaisseaux refusés");
		}
		// B à 0,3 bloc du port de A, légèrement tourné : « prêt » mais pas encore en contact.
		shipB.setPose(new Vector3d(shipB.getTransform().position()).add(0.3, 0.03, 0.04),
			new org.joml.Quaterniond(shipB.getTransform().rotation()).rotateY(Math.toRadians(2.0)));
		((BatteryBlockEntity) shipA.blockEntityHost().get(new BlockPos(0, 1, 0))).setStored(BlockDefinitions.BATTERY.capacityMWh());
		return new int[] {shipA.getId(), shipB.getId()};
	}

	/** Écart, en rendu, entre les centres des faces des deux connecteurs, pour des fractions d'image 0, 0,25, 0,5, 0,75. */
	private static double[] renderGaps(ClientLevel level, int[] ids) {
		ShipEntity a = ShipManager.get(level).byId(ids[0]);
		ShipEntity b = ShipManager.get(level).byId(ids[1]);
		if (a == null || b == null || !(a.getClientExtension() instanceof ClientShipState stateA)
			|| !(b.getClientExtension() instanceof ClientShipState stateB)) {
			throw new AssertionError("vaisseaux absents côté client");
		}
		double[] gaps = new double[4];
		for (int i = 0; i < 4; i++) {
			float partial = i * 0.25F;
			Vector3d faceA = face(stateA.renderTransform(partial), CONNECTOR_A, Direction.EAST);
			Vector3d faceB = face(stateB.renderTransform(partial), CONNECTOR_B, Direction.WEST);
			gaps[i] = faceA.distance(faceB);
		}
		return gaps;
	}

	private static Vector3d face(ShipTransform pose, BlockPos local, Direction facing) {
		return pose.localToWorld(local.getX() + 0.5 + 0.5 * facing.getStepX(), local.getY() + 0.5 + 0.5 * facing.getStepY(),
			local.getZ() + 0.5 + 0.5 * facing.getStepZ(), new Vector3d());
	}

	private static ShipEntity ship(MinecraftServer server, int id) {
		ShipEntity ship = ShipManager.get(server.overworld()).byId(id);
		if (ship == null) {
			throw new AssertionError("vaisseau " + id + " introuvable");
		}
		return ship;
	}

	private static String describe(MinecraftServer server, int[] ids) {
		ShipEntity a = ship(server, ids[0]);
		ShipEntity b = ship(server, ids[1]);
		ShipTransform pa = a.getTransform();
		ShipTransform pb = b.getTransform();
		return String.format(Locale.ROOT, "A %s (%s), B %s (%s), faces à %.4f, groupe %s", pa.position(), a.getMotionState(), pb.position(),
			b.getMotionState(), face(pa, CONNECTOR_A, Direction.EAST).distance(face(pb, CONNECTOR_B, Direction.WEST)), a.dock().cluster());
	}

	private static void waitServer(ClientGameTestContext context, TestServerContext server, java.util.function.Predicate<MinecraftServer> condition,
			int maxTicks, String failure) {
		for (int tick = 0; tick < maxTicks; tick++) {
			if (server.computeOnServer(condition::test)) {
				return;
			}
			context.waitTick();
		}
		throw new AssertionError(failure);
	}

	/** Gros plan sur la jonction des connecteurs (voyants des flancs), depuis le sud et un peu au-dessus. */
	private static void closeUp(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks, String name) {
		look(server, new Vec3(3.2, -50.3, 3.6), new Vec3(4.1, -51.5, 1.5));
		context.waitTicks(4);
		waitForChunks.run();
		Shots.take(context, name);
		look(server, new Vec3(1.0, -49.5, 7.5), new Vec3(4.0, -52.0, 1.5));
	}

	/** Place la caméra (spectateur) en {@code eye}, tournée vers {@code target}. */
	private static void look(TestServerContext server, Vec3 eye, Vec3 target) {
		Vec3 d = target.subtract(eye);
		float yaw = (float) (Mth.atan2(-d.x, d.z) * Mth.RAD_TO_DEG);
		float pitch = (float) (-Mth.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)) * Mth.RAD_TO_DEG);
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f %.2f %.2f", eye.x, eye.y - 1.62, eye.z, yaw, pitch));
	}
}
