package com.spacecraft.test.client;

import com.mojang.authlib.GameProfile;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.render.ship.ShipMeshCache;
import com.spacecraft.client.ship.ClientAttachment;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.comms.TransmitterBlockEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.space.AsteroidField;
import com.spacecraft.space.SpaceDimensions;
import com.spacecraft.space.earth.EarthLayouts;
import com.spacecraft.space.orbit.OrbitMapping;
import com.spacecraft.space.orbit.PlayerTransit;
import com.spacecraft.space.orbit.ShipTransfer;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Transition orbitale de bout en bout (P6B_DESIGN §3, étape 7 ; captures dans build/run/clientGameTest/screenshots),
 * commune au test solo et au test sur serveur dédié. Un vaisseau (coque d'armure lourde, poste de pilotage, propulseurs
 * ioniques vers le haut et vers le bas, gyroscope, batteries) est assemblé au sol près d'une balise GPS (« Base Alpha »).
 * Un second joueur (fictif, côté serveur) l'occupe aussi : le joueur réel est soit le pilote assis (le fictif est attaché à
 * pied sur le pont), soit le joueur attaché à pied (le fictif est assis au poste, amortisseurs coupés).
 *
 * <p>Le vaisseau est ensuite placé à y = 1150, montant à 25 m/s : il franchit y = 1200 et passe dans l'espace avec ses deux
 * occupants, sa vitesse conservée et son maillage réutilisé, au-dessus du point de la Terre qui correspond à son (x, z)
 * (face du dessus, P6C_DESIGN étape 5) ; puis il redescend dans la Terre (2 blocs de pénétration) et réapparaît dans
 * l'overworld à y ≈ 1168 − pénétration, à la verticale de son point de départ (à l'échelle de la carte près : 1 bloc de
 * dérive dans l'espace en fait 8 dans l'overworld).
 */
final class OrbitTransitScenario {
	/** Plancher du vaisseau ; le sol du monde plat de test est en y = −61. */
	static final int FLOOR_Y = -58;
	static final BlockPos BEACON = new BlockPos(0, -60, -30);
	private static final double START_Y = 1150.0;
	private static final double CLIMB_SPEED = 25.0;
	/** Écart horizontal toléré au retour (blocs d'overworld) : une dérive d'un bloc dans l'espace au 1:8 de la carte. */
	private static final double RETURN_TOLERANCE = 8.0;

	enum Role {
		/** Le joueur réel pilote (assis au poste) ; le fictif est attaché à pied. */
		PILOT,
		/** Le joueur réel est attaché à pied sur le pont ; le fictif est assis au poste. */
		WALKER
	}

	private final ClientGameTestContext context;
	private final TestServerContext server;
	private final Role role;
	private final String prefix;
	private int fakeId = -1;
	private UUID shipUuid;
	private Vec3 start;
	private Vec3 fakeFeet;
	private BlockPos cockpitLocal;

	OrbitTransitScenario(ClientGameTestContext context, TestServerContext server, Role role, String prefix) {
		this.context = context;
		this.server = server;
		this.role = role;
		this.prefix = prefix;
	}

	// --- Mise en place ---------------------------------------------------------------------------

	void setUp(Runnable waitForChunks) {
		server.runCommand("time set noon");
		server.runCommand("weather clear");
		server.runCommand("gamerule advance_time false");
		server.runCommand("gamemode survival @a");
		server.runCommand("effect give @a minecraft:resistance infinite 4 true");
		buildShip();
		context.waitTicks(3);
		server.runCommand("spacecraft ship assemble 0 " + FLOOR_Y + " 0");
		context.waitTicks(5);
		// Joueur réel : au poste (pilote) ou debout sur le pont, au centre, regard vers le nord.
		if (role == Role.WALKER) {
			server.runCommand("tp @a 0.5 " + (FLOOR_Y + 1) + " 0.5 180 10");
		}
		context.waitTicks(5);
		String state = server.computeOnServer(minecraftServer -> {
			ServerLevel level = minecraftServer.overworld();
			ShipEntity ship = ShipManager.get(level).ships().iterator().next();
			shipUuid = ship.getUUID();
			start = ship.position();
			cockpitLocal = ship.seats().firstCockpit();
			ServerPlayer real = minecraftServer.getPlayerList().getPlayers().stream().filter(p -> p.getId() != fakeId).findFirst().orElseThrow();
			ServerPlayer fake = fakePlayer(minecraftServer, level);
			fakeId = fake.getId();
			// Sur le pont, colonne monde (−1, 1) : pieds au-dessus du plancher, en coordonnées locales.
			fakeFeet = ship.getTransform().toLocal(new Vec3(-0.5, FLOOR_Y + 1.0, 1.5));
			if (role == Role.PILOT) {
				ship.trySeat(real, cockpitLocal);
				if (!ServerShipAttachments.serverAttach(fake, ship, fakeFeet, 180.0F, 0.0F)) {
					return "attache du second joueur refusée";
				}
			} else {
				ship.trySeat(fake, cockpitLocal);
				// Le pilote fictif n'envoie aucune entrée : sans amortisseurs, la vitesse imposée n'est pas freinée.
				ship.control().setDampeners(false);
			}
			return "ok";
		});
		if (!state.equals("ok")) {
			throw new AssertionError(state);
		}
		context.waitTicks(10);
		waitForChunks.run();
		if (role == Role.PILOT) {
			assertPiloting(true);
		} else {
			context.waitFor(minecraft -> ClientAttachment.shipOf(minecraft.player) != null, 100);
		}
		// Balise de la base : nommée, portée 2 km, alimentée ; le HUD la montre une seconde plus tard.
		server.runOnServer(minecraftServer -> {
			if (minecraftServer.overworld().getBlockEntity(BEACON) instanceof TransmitterBlockEntity beacon) {
				beacon.configure(null, "Base Alpha", 2000, true);
			}
		});
		context.waitTicks(30);
	}

	private void buildShip() {
		int deck = FLOOR_Y + 1;
		server.runCommand("fill -2 " + FLOOR_Y + " -3 2 " + FLOOR_Y + " 3 spacecraft:heavy_armor_block");
		server.runCommand("setblock 0 " + deck + " -3 spacecraft:cockpit[orientation=north_up]");
		// Propulseurs ioniques de 2 cases (fiche 08) : deux poussent vers le haut (tuyère en bas), deux vers le bas. Platine à la place
		// d'une case du plancher, bouche là où était l'ancien propulseur d'une case : mêmes cases occupées hors du plancher.
		server.runCommand("setblock -1 " + FLOOR_Y + " 0 spacecraft:ion_thruster[orientation=down_north]");
		server.runCommand("setblock 1 " + FLOOR_Y + " 0 spacecraft:ion_thruster[orientation=down_north]");
		server.runCommand("setblock -2 " + FLOOR_Y + " 3 spacecraft:ion_thruster[orientation=up_north]");
		server.runCommand("setblock 2 " + FLOOR_Y + " 3 spacecraft:ion_thruster[orientation=up_north]");
		server.runCommand("setblock -2 " + deck + " 0 spacecraft:gyroscope");
		// Batterie avancée de 2×2×2 (REFONTE_BLOCS_PLAN D2 : huit fois l'ancienne d'une case, elle remplace les deux), case principale
		// (2, deck, 0) : cases x 2..3, z −1..0, sur deux niveaux.
		server.runCommand("setblock 2 " + deck + " 0 spacecraft:advanced_battery[orientation=west_up]");
		server.runCommand("setblock " + BEACON.getX() + " " + BEACON.getY() + " " + BEACON.getZ() + " spacecraft:beacon[facing=south]");
		// Batterie avancée de la balise, à l'est : sa boîte s'étend vers l'est et le sud (south_up l'aurait posée sur la balise).
		server.runCommand("setblock " + (BEACON.getX() + 1) + " " + BEACON.getY() + " " + BEACON.getZ() + " spacecraft:advanced_battery[orientation=north_up]");
		server.runOnServer(minecraftServer -> {
			ServerLevel level = minecraftServer.overworld();
			for (BlockPos pos : new BlockPos[] {new BlockPos(2, deck, 0), BEACON.east()}) {
				BatteryBlockEntity battery = TestBatteries.at(level, pos);
				battery.setStored(battery.capacity());
			}
		});
	}

	private static ServerPlayer fakePlayer(MinecraftServer minecraftServer, ServerLevel level) {
		CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(UUID.randomUUID(), "Equipier"), false);
		ServerPlayer player = new ServerPlayer(minecraftServer, level, cookie.gameProfile(), cookie.clientInformation());
		Connection connection = new Connection(PacketFlow.SERVERBOUND);
		new EmbeddedChannel(connection);
		minecraftServer.getPlayerList().placeNewPlayer(connection, player, cookie);
		return player;
	}

	/** Colonne d'arrivée dans l'espace : au-dessus du point de la Terre qui correspond au point de départ. */
	private ChunkPos arrivalChunk() {
		Vec3 arrival = server.computeOnServer(minecraftServer -> OrbitMapping.toSpace(EarthLayouts.current(minecraftServer),
			new Vec3(start.x, 1200.0, start.z), SpaceDimensions.SPACE).arrival());
		return ChunkPos.containing(BlockPos.containing(arrival));
	}

	/**
	 * Force les chunks de l'espace autour de la colonne d'arrivée (au-dessus de la Terre) et attend leur génération (le
	 * préchargement le ferait aussi).
	 */
	void pregenerateSpace() {
		ChunkPos chunk = arrivalChunk();
		server.runOnServer(minecraftServer -> {
			ServerLevel space = minecraftServer.getLevel(SpaceDimensions.SPACE);
			for (int dx = -2; dx <= 2; dx++) {
				for (int dz = -2; dz <= 2; dz++) {
					space.setChunkForced(chunk.x() + dx, chunk.z() + dz, true);
				}
			}
		});
		for (int tick = 0; tick < 2400; tick++) {
			boolean ready = server.computeOnServer(minecraftServer -> {
				ServerLevel space = minecraftServer.getLevel(SpaceDimensions.SPACE);
				for (int dx = -2; dx <= 2; dx++) {
					for (int dz = -2; dz <= 2; dz++) {
						if (space.getChunkSource().getChunkNow(chunk.x() + dx, chunk.z() + dz) == null
							|| !space.areEntitiesLoaded(ChunkPos.pack(chunk.x() + dx, chunk.z() + dz))) {
							return false;
						}
					}
				}
				return true;
			});
			if (ready) {
				return;
			}
			context.waitTick();
		}
		throw new AssertionError("chunks de l'espace non générés");
	}

	void releaseSpaceChunks() {
		ChunkPos chunk = arrivalChunk();
		server.runOnServer(minecraftServer -> {
			ServerLevel space = minecraftServer.getLevel(SpaceDimensions.SPACE);
			for (int dx = -2; dx <= 2; dx++) {
				for (int dz = -2; dz <= 2; dz++) {
					space.setChunkForced(chunk.x() + dx, chunk.z() + dz, false);
				}
			}
		});
	}

	/** Balise sur l'astéroïde de départ (vue au HUD depuis l'espace). */
	void placeSpaceBeacon() {
		server.runOnServer(minecraftServer -> {
			ServerLevel space = minecraftServer.getLevel(SpaceDimensions.SPACE);
			BlockPos top = new BlockPos(2, AsteroidField.START_CENTER_Y + 30, 2);
			while (top.getY() > AsteroidField.START_CENTER_Y - 30 && space.getBlockState(top.below()).isAir()) {
				top = top.below();
			}
			space.setBlockAndUpdate(top, com.spacecraft.registry.ModBlocks.BEACON.defaultBlockState());
			// Batterie d'une case : la batterie avancée (2×2×2) déborderait dans le relief de l'astéroïde.
			space.setBlockAndUpdate(top.east(), com.spacecraft.registry.ModBlocks.BATTERY.defaultBlockState());
			BatteryBlockEntity battery = TestBatteries.at(space, top.east());
			battery.setStored(battery.capacity());
			if (space.getBlockEntity(top) instanceof TransmitterBlockEntity beacon) {
				beacon.configure(null, "Astéroïde", 2000, true);
			}
		});
	}

	// --- Montée et descente ---------------------------------------------------------------------------

	/** Le vaisseau est placé à y = 1150, montant à 25 m/s ; le pilote réel tient « monter » jusqu'au passage. */
	void ascend() {
		server.runOnServer(minecraftServer -> {
			ShipEntity ship = ship(minecraftServer);
			// Saut de plus de 1000 blocs, équipage compris : une téléportation (sinon le joueur attaché, balayé, serait détaché).
			ship.teleportPose(new Vector3d(start.x, START_Y, start.z), new Quaterniond());
			ship.setVelocity(new Vector3d(0.0, CLIMB_SPEED, 0.0));
		});
		// La pose client suit avec 2 ou 3 ticks de retard (interpolation) : on laisse le HUD se mettre à jour.
		context.waitTicks(12);
		Shots.take(context, prefix + "_01_overworld_1150");
		if (role == Role.PILOT) {
			context.getInput().holdKey(options -> options.keyJump);
		}
		try {
			waitForDimension(SpaceDimensions.SPACE);
		} finally {
			if (role == Role.PILOT) {
				context.getInput().releaseKey(options -> options.keyJump);
			}
		}
		afterTransit(SpaceDimensions.SPACE, "_02_space_arrival");
	}

	/**
	 * Le pilote réel tient « descendre » (le pilote fictif : vitesse imposée) jusqu'à entrer dans la Terre par le dessus, sous
	 * le vaisseau, et revenir dans l'overworld.
	 */
	void descend() {
		if (role == Role.PILOT) {
			context.getInput().holdKey(ModKeyMappings.SHIP_DOWN);
		} else {
			server.runOnServer(minecraftServer -> ship(minecraftServer).setVelocity(new Vector3d(0.0, -CLIMB_SPEED, 0.0)));
		}
		try {
			waitForDimension(Level.OVERWORLD);
		} finally {
			if (role == Role.PILOT) {
				context.getInput().releaseKey(ModKeyMappings.SHIP_DOWN);
			}
		}
		afterTransit(Level.OVERWORLD, "_03_reentry");
		double[] where = server.computeOnServer(minecraftServer -> {
			ShipEntity ship = ship(minecraftServer);
			return new double[] {ship.getX(), ship.getY(), ship.getZ()};
		});
		SpaceCraft.LOGGER.info("[OrbitTransitTest] retour dans l'overworld en ({}, {}, {}), départ ({}, {})", where[0], where[1], where[2], start.x,
			start.z);
		if (Math.abs(where[0] - start.x) > RETURN_TOLERANCE || Math.abs(where[2] - start.z) > RETURN_TOLERANCE) {
			throw new AssertionError("Retour hors de la verticale du point de départ : " + where[0] + ", " + where[2]);
		}
		if (where[1] < 1000.0 || where[1] > 1200.0) {
			throw new AssertionError("Altitude de retour inattendue : " + where[1]);
		}
	}

	private void waitForDimension(ResourceKey<Level> dimension) {
		for (int tick = 0; tick < 1200; tick++) {
			boolean there = context.computeOnClient(minecraft -> minecraft.level != null && minecraft.level.dimension() == dimension);
			if (there) {
				return;
			}
			if (tick % 20 == 0) {
				log("en attente de " + dimension.identifier());
			}
			context.waitTick();
		}
		throw new AssertionError("Pas de passage vers " + dimension.identifier() + " : " + describe());
	}

	/**
	 * Après un passage : écran de chargement fermé, vaisseau connu du client, joueur réel rassis ou ré-attaché ; côté
	 * serveur, même UUID dans la nouvelle dimension, vitesse conservée, joueur fictif à sa place ; maillage réutilisé.
	 */
	private void afterTransit(ResourceKey<Level> dimension, String shot) {
		int hitsBefore = ShipMeshCache.hits;
		context.waitFor(minecraft -> minecraft.gui.screen() == null && minecraft.player != null, 400);
		if (role == Role.PILOT) {
			context.waitFor(minecraft -> PilotView.isPiloting(), 400);
		} else {
			context.waitFor(minecraft -> ClientAttachment.shipOf(minecraft.player) != null, 400);
		}
		String serverState = server.computeOnServer(minecraftServer -> {
			ShipEntity ship = ship(minecraftServer);
			if (ship == null || ship.level().dimension() != dimension) {
				return "vaisseau absent de " + dimension.identifier();
			}
			Vec3 before = ShipTransfer.lastVelocityBefore;
			Vec3 after = ShipTransfer.lastVelocityAfter;
			if (before.distanceTo(after) > 1.0e-6 || before.length() < 1.0) {
				return "vitesse non conservée : " + before + " → " + after;
			}
			ServerPlayer fake = fake(minecraftServer);
			if (fake == null || fake.level() != ship.level()) {
				return "second joueur resté en arrière";
			}
			if (role == Role.PILOT) {
				ShipAttachment attachment = ShipAttachable.of(fake);
				if (attachment == null || attachment.shipId != ship.getId() || attachment.feet.distanceTo(fakeFeet) > 1.0e-6) {
					return "second joueur non ré-attaché : " + attachment;
				}
			} else if (fake.getVehicle() != ship || !cockpitLocal.equals(ship.seats().seatOf(fake.getId()))) {
				return "pilote fictif non rassis";
			}
			ServerPlayer real = real(minecraftServer);
			if (role == Role.PILOT && (real.getVehicle() != ship || !cockpitLocal.equals(ship.seats().seatOf(real.getId())))) {
				return "pilote non rassis au même poste";
			}
			if (role == Role.WALKER && ServerShipAttachments.shipOf(real) != ship) {
				return "joueur réel non ré-attaché côté serveur";
			}
			return String.format(Locale.ROOT, "ok %.3f m/s, transfert %.2f ms", after.length(), ShipTransfer.lastDurationNanos / 1.0e6);
		});
		if (!serverState.startsWith("ok")) {
			throw new AssertionError("Après le passage vers " + dimension.identifier() + " : " + serverState);
		}
		// Le maillage repris de l'instance précédente (contenu identique : toutes les sections réutilisées).
		context.waitFor(minecraft -> ShipMeshCache.hits > hitsBefore, 200);
		if (ShipMeshCache.lastReusedSections != ShipMeshCache.lastTotalSections || ShipMeshCache.lastTotalSections == 0) {
			throw new AssertionError("Maillage non réutilisé : " + ShipMeshCache.lastReusedSections + " / " + ShipMeshCache.lastTotalSections);
		}
		log("arrivé (" + serverState + ", maillage " + ShipMeshCache.lastReusedSections + "/" + ShipMeshCache.lastTotalSections + " sections)");
		context.waitTicks(20);
		Shots.take(context, prefix + shot);
		// Vue extérieure : le vaisseau et ses occupants dans la nouvelle dimension. Le pilote, dans son poste, n'a pas de
		// recul : la caméra passe derrière le second joueur (sur le pont), le temps de la capture.
		context.runOnClient(minecraft -> {
			if (role == Role.PILOT && minecraft.level.getEntity(fakeId) != null) {
				minecraft.setCameraEntity(minecraft.level.getEntity(fakeId));
			}
			minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK);
		});
		context.waitTicks(4);
		Shots.take(context, prefix + shot + "_exterieur");
		context.runOnClient(minecraft -> {
			minecraft.setCameraEntity(minecraft.player);
			minecraft.options.setCameraType(CameraType.FIRST_PERSON);
		});
		context.waitTicks(2);
	}

	/**
	 * Joueur seul (P6B_DESIGN §3.7) : le pilote quitte le poste, vole en créatif à l'écart du vaisseau depuis y = 1196, monte
	 * jusqu'à passer dans l'espace (au-dessus de la Terre), puis redescend jusqu'à entrer dans la Terre et revenir dans
	 * l'overworld, au-dessus du même point.
	 */
	void soloFlightRoundTrip() {
		int before = server.computeOnServer(minecraftServer -> PlayerTransit.transits);
		Vec3 point = new Vec3(start.x + 12.0, 1196.0, start.z + 12.0);
		server.runOnServer(minecraftServer -> {
			ServerPlayer real = real(minecraftServer);
			real.stopRiding();
			real.setGameMode(GameType.CREATIVE);
		});
		context.waitTicks(3);
		server.runOnServer(minecraftServer -> {
			ServerPlayer real = real(minecraftServer);
			real.connection.teleport(point.x, point.y, point.z, 180.0F, 0.0F);
			real.getAbilities().flying = true;
			real.onUpdateAbilities();
		});
		context.waitTicks(10);
		context.getInput().holdKey(options -> options.keyJump);
		try {
			waitForDimension(SpaceDimensions.SPACE);
		} finally {
			context.getInput().releaseKey(options -> options.keyJump);
		}
		context.waitFor(minecraft -> minecraft.gui.screen() == null && minecraft.player != null, 400);
		context.waitTicks(10);
		Shots.take(context, prefix + "_04_solo_space");
		context.getInput().holdKey(options -> options.keyShift);
		try {
			waitForDimension(Level.OVERWORLD);
		} finally {
			context.getInput().releaseKey(options -> options.keyShift);
		}
		context.waitFor(minecraft -> minecraft.gui.screen() == null && minecraft.player != null, 400);
		context.waitTicks(10);
		Shots.take(context, prefix + "_05_solo_overworld");
		String result = server.computeOnServer(minecraftServer -> {
			ServerPlayer real = real(minecraftServer);
			int transits = PlayerTransit.transits - before;
			boolean above = Math.abs(real.getX() - point.x) < 2.0 && Math.abs(real.getZ() - point.z) < 2.0 && real.getY() > 1100.0 && real.getY() < 1200.0;
			return transits == 2 && above && real.isAlive() ? "ok" : "passages " + transits + ", position " + real.position();
		});
		if (!result.equals("ok")) {
			throw new AssertionError("Vol créatif aller-retour : " + result);
		}
		log("vol créatif aller-retour");
	}

	void tearDown() {
		server.runOnServer(minecraftServer -> {
			ServerPlayer fake = fake(minecraftServer);
			if (fake != null) {
				minecraftServer.getPlayerList().remove(fake);
			}
		});
	}

	// --- Outils ------------------------------------------------------------------------------------

	private @Nullable ShipEntity ship(MinecraftServer minecraftServer) {
		for (ServerLevel level : minecraftServer.getAllLevels()) {
			if (level.getEntity(shipUuid) instanceof ShipEntity ship && !ship.isRemoved()) {
				return ship;
			}
		}
		return null;
	}

	private @Nullable ServerPlayer fake(MinecraftServer minecraftServer) {
		return minecraftServer.getPlayerList().getPlayers().stream().filter(p -> p.getId() == fakeId || p.getScoreboardName().equals("Equipier"))
			.findFirst().orElse(null);
	}

	private ServerPlayer real(MinecraftServer minecraftServer) {
		return minecraftServer.getPlayerList().getPlayers().stream().filter(p -> !p.getScoreboardName().equals("Equipier")).findFirst().orElseThrow();
	}

	private void assertPiloting(boolean expected) {
		boolean piloting = context.computeOnClient(minecraft -> PilotView.isPiloting());
		if (piloting != expected) {
			throw new AssertionError(expected ? "Le joueur devrait piloter" : "Le joueur ne devrait plus piloter");
		}
	}

	private String describe() {
		return server.computeOnServer(minecraftServer -> {
			ShipEntity ship = ship(minecraftServer);
			return ship == null ? "vaisseau introuvable" : String.format(Locale.ROOT, "%s y=%.1f v=%s", ship.level().dimension().identifier(), ship.getY(),
				ship.getVelocity());
		});
	}

	private void log(String moment) {
		String client = context.computeOnClient(minecraft -> {
			Minecraft mc = minecraft;
			return mc.level == null || mc.player == null ? "client sans niveau" : String.format(Locale.ROOT, "client %s y=%.1f", mc.level.dimension().identifier(),
				mc.player.getY());
		});
		SpaceCraft.LOGGER.info("[OrbitTransitTest] {} : {} ; serveur {}", moment, client, describe());
	}
}
