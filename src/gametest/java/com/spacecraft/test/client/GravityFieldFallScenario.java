package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.hud.SuitHudElement;
import com.spacecraft.client.ship.ClientAttachment;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.life.GravityGeneratorBlockEntity;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.space.SpaceDimensions;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Joueur qui n'est pas à bord, jetpack éteint, dans le champ de gravité d'un vaisseau à <em>pont nu</em> (générateur encastré, batterie
 * dessous : rien ne dépasse), dans l'espace ; scénario commun au test solo et au test sur serveur dédié.
 * <ul>
 *   <li>immobile au-dessus du pont, vaisseau à plat, sur le flanc ou retourné : il tombe vers le pont, s'y pose et s'y attache, la
 *       combinaison affiche 1,00 g pendant toute la chute ({@code gravite_06} à {@code gravite_08}) ;</li>
 *   <li>collé au pont d'un vaisseau retourné ou sur le flanc, debout dans le monde : il s'y attache aussi ;</li>
 *   <li>debout sur un sol de station pris dans la boîte : saut vanilla ({@code gravite_09}) ;</li>
 *   <li>à bord d'un vaisseau lancé à 20 m/s, un saut assez haut pour le détacher le ramène sur le pont, au même endroit
 *       ({@code gravite_10}, {@code gravite_11}).</li>
 * </ul>
 * Jamais de correction de position, de revendication refusée ni de détachement forcé par le serveur.
 *
 * <p>Toutes les scènes sont jouées même si l'une échoue ; {@link #finish} réunit les échecs.
 */
final class GravityFieldFallScenario {
	private static final int DECK_Y = 70;
	/** Pont : x de 126 à 134, z de −4 à 4. Loin des autres champs du test solo. */
	private static final int SHIP_X = 130;
	/** Sol de station : x de 137 à 141, dans la boîte du champ (25 × 41 × 25 autour du générateur). */
	private static final int STATION_X = 139;
	private static final double HALF_HEIGHT = 0.9;

	private final ClientGameTestContext context;
	private final TestServerContext server;
	private final String prefix;
	private final List<String> failures = new ArrayList<>();
	private int shipId;

	GravityFieldFallScenario(ClientGameTestContext context, TestServerContext server, String prefix) {
		this.context = context;
		this.server = server;
		this.prefix = prefix;
	}

	/** Le joueur est déjà dans l'espace, jetpack éteint. */
	void run() {
		buildShip();
		scene("à plat", () -> fall(0.0, 5.0, "06_pont_nu_a_plat"));
		scene("sur le flanc", () -> fall(90.0, 5.0, "07_pont_nu_flanc"));
		scene("retourné", () -> fall(180.0, 5.0, "08_pont_nu_retourne"));
		scene("retourné, chute de 14 blocs", () -> fall(180.0, 14.0, null));
		scene("retourné, collé au pont", () -> fall(180.0, 0.02, null));
		// Le corps, debout dans le monde, est couché contre le pont : son milieu est à une demi-largeur du pont, pas à une demi-hauteur.
		scene("sur le flanc, collé au pont", () -> fall(90.0, 0.02 + 0.3 - HALF_HEIGHT, null));
		scene("sol de station", this::jumpOnStationFloor);
		scene("à 20 m/s, à plat", () -> jumpAboardMovingShip(0.0, "10_saut_20ms_a_plat"));
		scene("à 20 m/s, retourné", () -> jumpAboardMovingShip(180.0, "11_saut_20ms_retourne"));
	}

	/**
	 * Contrôle de vol vanilla, sur un serveur qui n'autorise pas le vol : une dérive de plus de 100 ticks, comptée en l'air, puis l'entrée
	 * par déplacement dans le champ (par le haut de la boîte) : le joueur reste connecté, tombe et se pose. Serveur dédié seulement : une
	 * partie solo autorise le vol.
	 */
	void longDriftIntoTheField() {
		scene("longue dérive, puis entrée dans le champ", () -> {
			expect(!server.computeOnServer(MinecraftServer::allowFlight), "le serveur de test autorise le vol : rien n'est jugé");
			pose(0.0);
			// Haut de la boîte du champ : 20,5 blocs au-dessus du milieu du générateur encastré, jugé au centre du joueur.
			double top = 20.0 - HALF_HEIGHT;
			double entry = deckTop() + top;
			double speed = 0.025;
			placeAbove(top + 115 * speed);
			// Assez lent pour que vanilla le compte en l'air (sous 0,03125 bloc par tick de descente).
			DriftWitness.launch(context, server, new Vec3(0.0, -speed, 0.0));
			int[] before = refusals();
			int drift = 0;
			while (drift < 200 && ZeroGravityDriftScenario.connected(context) && see().feet.y > entry) {
				context.waitTick();
				drift++;
			}
			Seen seen = null;
			int fall = 0;
			while (fall < 80 && ZeroGravityDriftScenario.connected(context) && (seen == null || !(seen.attached && seen.onGround))) {
				context.waitTick();
				fall++;
				seen = ZeroGravityDriftScenario.connected(context) ? see() : seen;
			}
			SpaceCraft.LOGGER.info("[FieldFallTest] dérive de {} ticks puis chute de {} ticks : connecté {}, {}", drift, fall,
				ZeroGravityDriftScenario.connected(context), seen);
			expect(ZeroGravityDriftScenario.connected(context), "expulsé après " + drift + " ticks de dérive");
			expect(drift > 100, "dérive trop courte pour juger : " + drift + " ticks");
			expect(seen != null && seen.attached && seen.onGround, "pas posé sur le pont : " + seen);
			expectNoRefusal(before, "longue dérive");
		});
	}

	/**
	 * À bord, générateur incliné (P6B_DESIGN §22), dans une salle vide de 5 × 18 × 18 : lâché en l'air à 45°, 90° et 180°, le joueur tombe
	 * tout droit dans le sens de la flèche, s'arrête contre le sol, le mur ou le plafond et y reste ; à 30°, il saute et retombe sur le pont.
	 * Le serveur accepte tout. Serveur dédié seulement : une partie solo ne juge pas les pas de son propriétaire.
	 */
	void fallsAboardUnderATiltedField() {
		shipId = buildHall();
		// Pieds par rapport au milieu du dessus du générateur, encastré au milieu du sol.
		scene("à bord, champ penché de 45°", () -> fallAboard(45, new Vec3(0.0, 14.0, -8.0)));
		scene("à bord, champ penché de 90°", () -> fallAboard(90, new Vec3(0.0, 8.0, -8.5)));
		scene("à bord, champ retourné", () -> fallAboard(180, new Vec3(0.0, 0.5, 2.0)));
		scene("à bord, saut sur le pont à 30°", this::jumpUnderATiltedField);
	}

	/** Sol, plafond et mur du fond (+Z), quatre poutres : limites de 7 × 20 × 20 blocs, l'avant du générateur vers le fond. */
	private int buildHall() {
		int x = SHIP_X + 80;
		String fill = "execute in spacecraft:space run fill ";
		String armor = " spacecraft:light_armor_block";
		server.runCommand(String.format(Locale.ROOT, "execute in spacecraft:space run tp @a %d.5 %d.0 10.5 0 0", x, DECK_Y + 40));
		context.waitTicks(20);
		server.runCommand(fill + (x - 3) + " " + DECK_Y + " 0 " + (x + 3) + " " + DECK_Y + " 19" + armor);
		server.runCommand(fill + (x - 3) + " " + (DECK_Y + 19) + " 0 " + (x + 3) + " " + (DECK_Y + 19) + " 19" + armor);
		server.runCommand(fill + (x - 3) + " " + (DECK_Y + 1) + " 19 " + (x + 3) + " " + (DECK_Y + 18) + " 19" + armor);
		for (int side : new int[] {-3, 3}) {
			server.runCommand(fill + (x + side) + " " + (DECK_Y + 1) + " 0 " + (x + side) + " " + (DECK_Y + 18) + " 0" + armor);
		}
		BlockPos generator = new BlockPos(x, DECK_Y, 10);
		server.runOnServer(s -> {
			space(s).setBlockAndUpdate(generator, ModBlocks.GRAVITY_GENERATOR.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
			space(s).setBlockAndUpdate(generator.below(), ModBlocks.BATTERY.defaultBlockState());
			BatteryBlockEntity battery = TestBatteries.at(space(s), generator.below());
			battery.setStored(battery.capacity());
			((GravityGeneratorBlockEntity) space(s).getBlockEntity(generator)).configure(12, 20, 12, 1.0F, true);
		});
		context.waitTicks(3);
		server.runCommand("execute in spacecraft:space run spacecraft ship assemble " + x + " " + DECK_Y + " 0");
		context.waitTicks(20);
		return server.computeOnServer(s -> {
			ShipEntity ship = ShipManager.get(space(s)).nearest(new Vec3(x, DECK_Y + 9, 10.0), 24.0).orElseThrow();
			ship.setAnchored(true);
			expect(ship.gravityFields().specs().size() == 1, "salle : champs " + ship.gravityFields().specs());
			return ship.getId();
		});
	}

	/** Incline le champ de la salle, puis met le joueur à bord, immobile, les pieds à {@code place} du dessus du générateur. Renvoie ses pieds. */
	private Vec3 boardHall(int degrees, Vec3 place, boolean onGround) {
		server.runOnServer(s -> {
			ShipEntity ship = ship(s);
			((GravityGeneratorBlockEntity) ship.blockEntityHost().get(ship.gravityFields().specs().getFirst().center())).configureTilt(degrees, 0);
		});
		context.waitTicks(10);
		return server.computeOnServer(s -> {
			ShipEntity ship = ship(s);
			var spec = ship.gravityFields().specs().getFirst();
			expect(spec.active() && spec.pull().forwardTilt() == degrees, "champ de la salle : " + spec);
			Vec3 feet = Vec3.atBottomCenterOf(spec.center()).add(0.0, 1.0, 0.0).add(place);
			expect(ServerShipAttachments.serverAttach(player(s), ship, feet, 0.0F, 20.0F, Vec3.ZERO, onGround), "attache refusée en " + feet);
			return feet;
		});
	}

	/** Attend que le client se voie à sa nouvelle place : jusque-là, il est encore à celle de la scène précédente. */
	private void waitAboard(Vec3 feet) {
		context.waitFor(minecraft -> {
			ShipAttachment attachment = ShipAttachable.of(minecraft.player);
			return attachment != null && attachment.shipId == shipId && attachment.feet.distanceTo(feet) < 1.0;
		}, 40);
	}

	private void fallAboard(int degrees, Vec3 place) {
		String label = "à bord, champ penché de " + degrees + "°";
		int[] before = refusals();
		Vec3 from = boardHall(degrees, place, false);
		Vec3 way = new Vec3(0.0, -Math.cos(Math.toRadians(degrees)), Math.sin(Math.toRadians(degrees)));
		waitAboard(from);
		double aside = 0.0;
		double judged = 0.0;
		double fastest = 0.0;
		Seen seen = see();
		long start = seen.tick;
		Vec3 last = seen.feet;
		int still = 0;
		while (seen.tick - start < 80 && still < 5) {
			expect(seen.attached, label + " : détaché en " + seen.feet);
			Vec3 moved = seen.feet.subtract(from);
			double along = moved.dot(way);
			// Avant de toucher quoi que ce soit : les trois chutes ont plus de 14 blocs.
			if (along < 14.0) {
				judged = Math.max(judged, along);
				aside = Math.max(aside, moved.subtract(way.scale(along)).length());
			}
			fastest = Math.max(fastest, seen.feet.distanceTo(last));
			context.waitTick();
			last = seen.feet;
			seen = see();
			still = seen.feet.distanceTo(last) < 1.0e-6 && along > 1.0 ? still + 1 : 0;
		}
		Vec3 stopped = seen.feet;
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[FieldFallTest] %s : %.2f blocs jugés, écart à la flèche %.6f, %.2f blocs/tick au plus, arrêté en %s (parti de %s)",
			label, judged, aside, fastest, stopped, from));
		expect(judged > 9.0, label + " : chute de " + judged + " blocs seulement");
		expect(aside < 1.0e-3, label + " : la chute s'écarte de la flèche de " + aside + " bloc(s)");
		expect(still >= 5, label + " : pas arrêté, " + stopped);
		// Plus longtemps que ce que le serveur permet sans appui (80 ticks).
		context.waitTicks(120);
		Seen end = see();
		expect(end.attached && end.feet.distanceTo(stopped) < 1.0e-3, label + " : pas resté en place, " + stopped + " → " + end);
		Vec3 onServer = server.computeOnServer(s -> {
			ShipAttachment held = ShipAttachable.of(player(s));
			return held == null ? null : held.feet;
		});
		expect(onServer != null && onServer.distanceTo(end.feet) < 1.0e-3, label + " : place du serveur " + onServer + ", du client " + end.feet);
		expectNoRefusal(before, label);
	}

	private void jumpUnderATiltedField() {
		String label = "à bord, saut sur le pont à 30°";
		int[] before = refusals();
		Vec3 from = boardHall(30, new Vec3(0.0, 0.0, -7.0), true);
		waitAboard(from);
		context.waitTicks(20);
		Seen settled = see();
		context.waitTicks(20);
		Seen standing = see();
		expect(standing.attached && standing.onGround && standing.feet.distanceTo(settled.feet) < 1.0e-6, label + " : ne tient pas debout, " + settled + " → " + standing);
		context.getInput().holdKey(options -> options.keyJump);
		context.waitTicks(2);
		context.getInput().releaseKey(options -> options.keyJump);
		double apex = 0.0;
		boolean left = false;
		Seen seen = see();
		long start = seen.tick;
		while (seen.tick - start < 40 && !(left && seen.onGround)) {
			left |= !seen.onGround;
			apex = Math.max(apex, seen.feet.y - standing.feet.y);
			context.waitTick();
			seen = see();
		}
		context.waitTicks(10);
		Seen end = see();
		double drift = end.feet.z - standing.feet.z;
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[FieldFallTest] %s : sommet %.3f, retombé après %d ticks, %.2f blocs plus bas dans la pente", label, apex,
			seen.tick - start, drift));
		expect(apex > 1.2 && apex < 1.4, label + " : sommet " + apex);
		expect(end.attached && end.onGround && Math.abs(end.feet.y - standing.feet.y) < 1.0e-3, label + " : pas retombé sur le pont, " + end);
		expect(drift > 1.0 && drift < 4.0, label + " : déplacé de " + drift);
		expectNoRefusal(before, label);
	}

	/** Échoue si une scène a échoué. */
	void finish() {
		if (!failures.isEmpty()) {
			throw new AssertionError(failures.size() + " scène(s) en échec :\n" + String.join("\n", failures));
		}
	}

	private void scene(String name, Runnable body) {
		try {
			body.run();
			SpaceCraft.LOGGER.info("[FieldFallTest] {} : réussi", name);
		} catch (AssertionError e) {
			SpaceCraft.LOGGER.error("[FieldFallTest] {} : ÉCHEC, {}", name, e.getMessage());
			failures.add(name + " : " + e.getMessage());
		}
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static ServerLevel space(MinecraftServer server) {
		return server.getLevel(SpaceDimensions.SPACE);
	}

	private ShipEntity ship(MinecraftServer server) {
		return ShipManager.get(space(server)).byId(shipId);
	}

	private void buildShip() {
		String fill = "execute in spacecraft:space run fill ";
		server.runCommand(String.format(Locale.ROOT, "execute in spacecraft:space run tp @a %d %d 0.5 0 0", SHIP_X, DECK_Y + 60));
		context.waitTicks(20);
		server.runCommand(fill + (SHIP_X - 4) + " " + DECK_Y + " -4 " + (SHIP_X + 4) + " " + DECK_Y + " 4 spacecraft:light_armor_block");
		BlockPos generator = new BlockPos(SHIP_X + 3, DECK_Y, 3);
		server.runOnServer(s -> {
			space(s).setBlockAndUpdate(generator, ModBlocks.GRAVITY_GENERATOR.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
			space(s).setBlockAndUpdate(generator.below(), ModBlocks.BATTERY.defaultBlockState());
			BatteryBlockEntity battery = TestBatteries.at(space(s), generator.below());
			battery.setStored(battery.capacity());
			((GravityGeneratorBlockEntity) space(s).getBlockEntity(generator)).configure(12, 20, 12, 1.0F, true);
		});
		context.waitTicks(3);
		server.runCommand("execute in spacecraft:space run spacecraft ship assemble " + SHIP_X + " " + DECK_Y + " 0");
		context.waitTicks(10);
		shipId = server.computeOnServer(s -> {
			ShipEntity ship = ShipManager.get(space(s)).nearest(new Vec3(SHIP_X, DECK_Y, 0.0), 16.0).orElseThrow();
			ship.setAnchored(true);
			return ship.getId();
		});
		// Sol de station, du monde, à côté du vaisseau.
		server.runCommand(fill + (STATION_X - 2) + " " + DECK_Y + " -2 " + (STATION_X + 2) + " " + DECK_Y + " 2 minecraft:white_concrete");
	}

	/** Joueur loin de tout champ, vaisseau tourné de {@code degrees} autour de Z, à l'arrêt. */
	private void pose(double degrees) {
		server.runCommand(String.format(Locale.ROOT, "execute in spacecraft:space run tp @a %d %d 0.5 0 0", SHIP_X, DECK_Y + 60));
		context.waitTicks(10);
		server.runOnServer(s -> {
			ShipEntity ship = ship(s);
			ship.setVelocity(new Vector3d());
			ship.setAnchored(true);
			ship.setPose(new Vector3d(ship.getTransform().position()), new Quaterniond().rotationZ(Math.toRadians(degrees)));
			expect(ship.gravityFields().activeCount() == 1, "champ de bord inactif");
		});
		context.waitTicks(20);
	}

	/** Dessus du pont (repère local). */
	private double deckTop() {
		return server.computeOnServer(s -> ship(s).getStorage().bounds().maxY() + 1.0);
	}

	/** Pose le joueur immobile, centre à {@code gap} blocs plus une demi-taille au-dessus du milieu du pont ; vrai une fois vu du client. */
	private void placeAbove(double gap) {
		Vec3 at = server.computeOnServer(s -> {
			ShipEntity ship = ship(s);
			var bounds = ship.getStorage().bounds();
			Vec3 center = new Vec3((bounds.minX() + bounds.maxX() + 1) / 2.0, bounds.maxY() + 1.0 + gap + HALF_HEIGHT, (bounds.minZ() + bounds.maxZ() + 1) / 2.0);
			Vec3 feet = ship.getTransform().toWorld(center).subtract(0.0, HALF_HEIGHT, 0.0);
			// Regard de biais vers le pont, qui se voit alors sur les captures.
			Vec3 look = ship.getTransform().toWorldDir(new Vec3(0.0, -1.0, 0.7));
			player(s).teleportTo(space(s), feet.x, feet.y, feet.z, Set.of(), AttachFrames.yawOf(look), AttachFrames.pitchOf(look), true);
			return feet;
		});
		context.waitFor(minecraft -> minecraft.player.position().distanceTo(at) < 2.0, 40);
	}

	/** Compteurs d'anticheat et d'attache : tout doit rester à zéro pendant une scène. */
	private int[] refusals() {
		int[] onServer = server.computeOnServer(s -> {
			ServerShipAttachments.Session session = ServerShipAttachments.session(player(s));
			return new int[] {session.teleports, session.corrections, session.rejectedClaims, session.forcedDetaches};
		});
		int[] onClient = context.computeOnClient(minecraft -> new int[] {ClientAttachment.correctionsReceived, ClientAttachment.rejectionsReceived,
			ClientAttachment.forcedDetachesReceived});
		return new int[] {onServer[0], onServer[1], onServer[2], onServer[3], onClient[0], onClient[1], onClient[2]};
	}

	private void expectNoRefusal(int[] before, String label) {
		int[] after = refusals();
		String[] names = {"téléportation(s) serveur", "correction(s) serveur", "revendication(s) refusée(s)", "détachement(s) forcé(s)",
			"correction(s) reçue(s)", "refus reçu(s)", "détachement(s) reçu(s)"};
		StringBuilder report = new StringBuilder();
		for (int i = 0; i < after.length; i++) {
			if (after[i] != before[i]) {
				report.append(' ').append(after[i] - before[i]).append(' ').append(names[i]);
			}
		}
		expect(report.isEmpty(), label + " :" + report);
	}

	/**
	 * Joueur vu du client : attaché, posé, gravité affichée, pieds dans le repère du vaisseau (même non attaché). Hors du vaisseau, le
	 * joueur a déjà fait son pas du tick, que la pose du vaisseau ne rattrape qu'au suivant : comparé à la pose avancée d'un tick.
	 */
	private record Seen(boolean attached, boolean onGround, double shown, Vec3 feet, long tick) {
	}

	private Seen see() {
		return context.computeOnClient(minecraft -> {
			ShipAttachment attachment = ShipAttachable.of(minecraft.player);
			ShipEntity ship = ShipManager.get(minecraft.level).byId(shipId);
			Vec3 middle = minecraft.player.position().add(0.0, HALF_HEIGHT, 0.0);
			Vec3 carried = AttachFrames.pointVelocityPerTick(ship, ship.getTransform(), middle);
			Vec3 center = ship.getTransform().toLocal(middle.subtract(carried)).subtract(0.0, HALF_HEIGHT, 0.0);
			return new Seen(attachment != null && attachment.shipId == shipId, attachment != null ? attachment.onGround : minecraft.player.onGround(),
				SuitHudElement.gravity(minecraft.player), attachment != null ? attachment.feet : center, minecraft.level.getGameTime());
		});
	}

	/** Immobile à {@code gap} blocs du pont : posé, attaché, en moins de 60 ticks, 1,00 g affiché tout du long. */
	private void fall(double degrees, double gap, String shot) {
		String label = String.format(Locale.ROOT, "vaisseau penché de %.0f°, à %.2f blocs du pont", degrees, gap);
		pose(degrees);
		double deckTop = deckTop();
		placeAbove(gap);
		int[] before = refusals();
		Seen seen = see();
		long start = seen.tick;
		double least = Double.MAX_VALUE;
		double most = 0.0;
		boolean shotTaken = shot == null;
		while (seen.tick - start < 60 && !(seen.attached && seen.onGround)) {
			least = Math.min(least, seen.shown);
			most = Math.max(most, seen.shown);
			if (!shotTaken && seen.tick - start >= 6) {
				shotTaken = true;
				Shots.take(context, prefix + "_" + shot + "_chute");
			}
			context.waitTick();
			seen = see();
		}
		long ticks = seen.tick - start;
		boolean landed = seen.attached && seen.onGround;
		context.waitTicks(10);
		if (shot != null) {
			Shots.take(context, prefix + "_" + shot);
		}
		Seen end = see();
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[FieldFallTest] %s : attaché %s, posé %s après %d ticks, %.3f à %.3f g affichés, pieds %s", label,
			end.attached, end.onGround, ticks, least, most, end.feet));
		expect(landed && end.attached, label + " : pas posé sur le pont en 60 ticks, pieds locaux " + end.feet + ", pont à " + deckTop);
		expect(Math.abs(end.feet.y - deckTop) < 1.0e-3, label + " : pas sur le pont, pieds locaux " + end.feet + ", pont à " + deckTop);
		expect(Math.abs(least - 1.0) < 5.0e-3 && Math.abs(most - 1.0) < 5.0e-3, label + " : gravité affichée de " + least + " à " + most + " g");
		expectNoRefusal(before, label);
	}

	/** Debout sur un sol du monde pris dans la boîte du champ, vaisseau à plat : ni attaché, ni dérive, saut vanilla. */
	private void jumpOnStationFloor() {
		pose(0.0);
		server.runCommand(String.format(Locale.ROOT, "execute in spacecraft:space run tp @a %d.5 %d.5 0.5 0 10", STATION_X, DECK_Y + 1));
		context.waitFor(minecraft -> minecraft.player.getY() < DECK_Y + 5, 40);
		context.waitTicks(20);
		int[] before = refusals();
		double standing = context.computeOnClient(minecraft -> minecraft.player.getY());
		expect(Math.abs(standing - (DECK_Y + 1)) < 1.0e-3, "sol de station : pas posé, y = " + standing);
		double shown = see().shown;
		expect(Math.abs(shown - 1.0) < 5.0e-3, "sol de station : " + shown + " g affichés");
		context.getInput().holdKey(options -> options.keyJump);
		context.waitTicks(2);
		context.getInput().releaseKey(options -> options.keyJump);
		double apex = standing;
		boolean attached = false;
		for (int tick = 0; tick < 25; tick++) {
			apex = Math.max(apex, context.computeOnClient(minecraft -> minecraft.player.getY()));
			attached |= context.computeOnClient(minecraft -> ShipAttachable.isAttached(minecraft.player));
			if (tick == 4) {
				Shots.take(context, prefix + "_09_saut_station");
			}
			context.waitTick();
		}
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[FieldFallTest] sol de station : sommet du saut %.3f", apex - standing));
		expect(!attached, "sol de station : attaché au vaisseau voisin");
		expect(apex - standing > 1.15 && apex - standing < 1.35, "sol de station : sommet du saut " + (apex - standing));
		expectNoRefusal(before, "sol de station");
	}

	/**
	 * Vaisseau lancé à 20 m/s, joueur debout sur le pont ; saut renforcé (≈ 5 blocs) : il se détache, retombe et se rattache, sans avoir
	 * dérivé par rapport au pont.
	 */
	private void jumpAboardMovingShip(double degrees, String shot) {
		String label = String.format(Locale.ROOT, "vaisseau penché de %.0f° à 20 m/s", degrees);
		// Embarqué à plat, puis le vaisseau tourne avec lui : seul le saut est jugé ici, pas l'attache sur un pont penché.
		pose(0.0);
		double deckTop = deckTop();
		placeAbove(0.5);
		context.waitTicks(20);
		server.runOnServer(s -> {
			ShipEntity ship = ship(s);
			ship.setPose(new Vector3d(ship.getTransform().position()), new Quaterniond().rotationZ(Math.toRadians(degrees)));
		});
		context.waitTicks(20);
		server.runOnServer(s -> {
			ShipEntity ship = ship(s);
			ship.setAnchored(false);
			ship.wakeUp();
			ship.setVelocity(new Vector3d(0.0, 0.0, 20.0));
		});
		server.runCommand("effect give @a minecraft:jump_boost infinite 4 true");
		context.waitTicks(20);
		Seen standing = see();
		expect(standing.attached && standing.onGround, label + " : joueur pas posé avant le saut, " + standing);
		int[] before = refusals();
		context.getInput().holdKey(options -> options.keyJump);
		context.waitTicks(2);
		context.getInput().releaseKey(options -> options.keyJump);
		double apex = 0.0;
		double drift = 0.0;
		boolean detached = false;
		Seen seen = see();
		long start = seen.tick;
		boolean shotTaken = false;
		while (seen.tick - start < 60 && !(detached && seen.attached && seen.onGround)) {
			detached |= !seen.attached;
			apex = Math.max(apex, seen.feet.y - deckTop);
			drift = Math.max(drift, seen.feet.subtract(standing.feet).horizontalDistance());
			if (!shotTaken && !seen.attached) {
				shotTaken = true;
				Shots.take(context, prefix + "_" + shot);
			}
			context.waitTick();
			seen = see();
		}
		double landed = seen.feet.subtract(standing.feet).horizontalDistance();
		double speed = server.computeOnServer(s -> ship(s).getVelocity().length());
		server.runCommand("effect clear @a minecraft:jump_boost");
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[FieldFallTest] %s : sommet %.2f, détaché %s, reposé %s après %d ticks, écart au pont %.3f en vol et %.3f reposé, vaisseau à %.1f m/s",
			label, apex, detached, seen.attached && seen.onGround, seen.tick - start, drift, landed, speed));
		expect(Math.abs(speed - 20.0) < 1.0, label + " : vitesse du vaisseau " + speed);
		expect(detached && apex > 2.5, label + " : saut trop bas pour se détacher, " + apex);
		expect(seen.attached && seen.onGround, label + " : pas revenu sur le pont en 60 ticks, pieds locaux " + seen.feet);
		expect(Math.max(drift, landed) < 0.05, label + " : dérive de " + drift + " bloc(s) en vol et " + landed + " reposé, par rapport au pont");
		expectNoRefusal(before, label);
	}

	private static void expect(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
