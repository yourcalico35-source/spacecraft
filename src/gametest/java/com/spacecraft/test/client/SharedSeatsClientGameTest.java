package com.spacecraft.test.client;

import static com.spacecraft.test.client.MultiCellClientGameTest.pos;

import com.mojang.authlib.GameProfile;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.construction.ConstructionPaletteScreen;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.ship.ClientSeat;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.seat.WorldSeats;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.control.SeatFrame;
import com.spacecraft.test.TestPlayers;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.joml.Vector3f;

/**
 * Sièges partagés, vus par le client d'un vrai joueur (captures {@code passager_NN_*} dans build/run/clientGameTest/screenshots) :
 * <ul>
 *   <li>au sol, siège passager à côté du siège de pilotage et cabine passager à côté du poste, occupés par un autre joueur, puis vus de
 *       la place du passager ; palette de construction et inventaire, en français ;</li>
 *   <li>à bord, un pilote et deux passagers (siège à gauche, cabine à droite) : à chaque arrivée et à chaque départ, le client garde chacun à son siège et le pilote à
 *       ses commandes ; le joueur réel, passager, regarde autour de lui sans faire bouger le vaisseau ;</li>
 *   <li>deux postes de pilotage, sans siège passager : même chose, et le suivant prend les commandes du pilote qui se lève.</li>
 * </ul>
 */
public class SharedSeatsClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	private static final int FLOOR = -58;
	private static final int SEAT_Y = FLOOR + 1;
	private static final String ALICE = "Alice";
	private static final UUID ALICE_ID = new UUID(0L, 6L);
	private static final BlockPos WORLD_PILOT_SEAT = new BlockPos(-1, GROUND, 40);
	private static final BlockPos WORLD_SEAT = new BlockPos(1, GROUND, 40);
	private static final BlockPos WORLD_COCKPIT = new BlockPos(8, GROUND, 40);
	private static final BlockPos WORLD_CABIN = new BlockPos(11, GROUND, 40);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		String language = context.computeOnClient(minecraft -> minecraft.getLanguageManager().getSelected());
		int scale = context.computeOnClient(minecraft -> minecraft.options.guiScale().get());
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			ThrusterGallery.freezeTime(server);
			server.runCommand("gamemode creative @a");
			BuildRotationClientGameTest.setLanguage(context, "fr_fr");
			onTheGround(context, world, server);
			items(context, server);
			aboard(context, world, server);
			twoCockpits(context, world, server);
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> {
				minecraft.options.setCameraType(CameraType.FIRST_PERSON);
				minecraft.options.guiScale().set(scale);
				minecraft.resizeGui();
				HudVisibility.hide(minecraft, false);
			});
			BuildRotationClientGameTest.setLanguage(context, language);
		}
	}

	// --- Au sol --------------------------------------------------------------------------------------------------------

	/** Sièges ouverts puis cabines, côte à côte ; Alice assise à la place du passager ; puis le joueur réel s'y assoit. */
	private static void onTheGround(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		look(server, new Vec3(-4.0, GROUND + 4.0, 34.0), Vec3.atCenterOf(WORLD_SEAT));
		context.waitTicks(10);
		server.runCommand("setblock " + pos(WORLD_PILOT_SEAT) + " spacecraft:pilot_seat[facing=north]");
		server.runCommand("setblock " + pos(WORLD_SEAT) + " spacecraft:passenger_seat[facing=north]");
		server.runCommand("setblock " + pos(WORLD_COCKPIT) + " spacecraft:cockpit[orientation=north_up]");
		server.runCommand("setblock " + pos(WORLD_CABIN) + " spacecraft:passenger_cabin[orientation=north_up]");
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		server.runCommand("gamemode spectator @a");
		Vec3 seats = new Vec3(0.5, GROUND + 0.6, 40.5);
		look(server, seats.add(0.5, 1.2, -2.9), seats);
		shot(context, world, "01_siege_de_pilotage_et_siege_passager_avant");
		look(server, seats.add(0.5, 1.3, 2.9), seats);
		shot(context, world, "02_siege_de_pilotage_et_siege_passager_arriere");
		server.runOnServer(s -> {
			ServerPlayer alice = join(s);
			alice.snapTo(WORLD_SEAT.getX() + 2.0, GROUND, WORLD_SEAT.getZ() + 0.5, 90.0F, 0.0F);
			CockpitGalleryClientGameTest.sit(s.overworld(), alice, WORLD_SEAT);
		});
		context.waitTicks(10);
		look(server, seats.add(3.0, 1.2, -2.4), Vec3.atCenterOf(WORLD_SEAT).add(0.0, 0.3, 0.0));
		shot(context, world, "03_siege_passager_occupe");
		server.runOnServer(s -> named(s, ALICE).stopRiding());
		context.waitTicks(WorldSeats.BOARDING_COOLDOWN_TICKS + 5);
		server.runOnServer(s -> CockpitGalleryClientGameTest.sit(s.overworld(), named(s, ALICE), WORLD_CABIN));
		context.waitTicks(10);
		Vec3 cabins = new Vec3(10.0, GROUND + 0.9, 40.5);
		look(server, cabins.add(4.0, 1.7, -4.2), cabins.add(0.4, 0.0, 0.0));
		shot(context, world, "04_poste_et_cabine_passager");
		server.runOnServer(SharedSeatsClientGameTest::leave);
		server.runCommand("gamemode creative @a");
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			minecraft.options.keyShift.setDown(false);
		});
		context.waitTicks(WorldSeats.BOARDING_COOLDOWN_TICKS + 5);
		viewFrom(context, world, server, WORLD_SEAT, "05_vue_du_siege_au_sol");
		viewFrom(context, world, server, WORLD_CABIN, "06_vue_de_la_cabine_au_sol");
	}

	/** Le joueur réel, assis à la place de passager {@code seat} de la grille du monde : sans commandes, vue droit devant. */
	private static void viewFrom(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server, BlockPos seat, String name) {
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.snapTo(seat.getX() + 2.0, GROUND, seat.getZ() + 0.5, 90.0F, 0.0F);
			CockpitGalleryClientGameTest.sit(s.overworld(), player, seat);
		});
		context.waitFor(minecraft -> ClientSeat.worldSeat() != null, 100);
		check(context.computeOnClient(minecraft -> ClientSeat.isSeated() && !ClientSeat.isAtControls()), name + " : assis sans commandes attendu");
		context.runOnClient(minecraft -> {
			minecraft.gui.hud.getChat().clearMessages(false);
			minecraft.player.setYRot(180.0F);
			minecraft.player.setXRot(12.0F);
		});
		// Le rappel « Appuyez sur Maj pour descendre » s'efface après 3 s environ.
		context.waitTicks(80);
		shot(context, world, name);
		server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().stopRiding());
		context.waitFor(minecraft -> ClientSeat.worldSeat() == null, 40);
		context.waitTicks(WorldSeats.BOARDING_COOLDOWN_TICKS + 5);
	}

	// --- Palette, inventaire --------------------------------------------------------------------------------------------

	private static void items(ClientGameTestContext context, TestServerContext server) {
		context.runOnClient(minecraft -> {
			minecraft.options.guiScale().set(1);
			minecraft.resizeGui();
		});
		server.runCommand("item replace entity @a weapon.mainhand with spacecraft:construction_tool");
		context.waitTicks(5);
		context.getInput().pressKey(options -> ModKeyMappings.CONSTRUCTION_PALETTE);
		context.waitForScreen(ConstructionPaletteScreen.class);
		context.waitTicks(3);
		List<String> lines = context.computeOnClient(minecraft -> {
			List<Component> tooltip = ((ConstructionPaletteScreen) minecraft.gui.screen()).tooltipOf(ModBlocks.PASSENGER_SEAT);
			return tooltip == null ? List.<String>of() : tooltip.stream().map(Component::getString).toList();
		});
		check(!lines.isEmpty() && lines.getFirst().equals("Siège passager"), "infobulle du siège passager : " + lines);
		check(context.computeOnClient(minecraft -> ((ConstructionPaletteScreen) minecraft.gui.screen()).cellCenter(ModBlocks.PASSENGER_CABIN)) != null,
			"cabine passager absente de la palette");
		double[] center = context.computeOnClient(minecraft -> ((ConstructionPaletteScreen) minecraft.gui.screen()).cellCenter(ModBlocks.PASSENGER_SEAT));
		check(center != null, "siège passager absent de la palette");
		ConstructionShortcutClientGameTest.moveTo(context, center);
		context.waitTicks(2);
		Shots.take(context, "passager_07_palette");
		context.setScreen(() -> null);
		context.runOnClient(minecraft -> {
			minecraft.options.guiScale().set(2);
			minecraft.resizeGui();
		});
		server.runCommand("gamemode survival @a");
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.getInventory().clearContent();
			player.getInventory().setItem(0, new ItemStack(ModBlocks.PILOT_SEAT.asItem()));
			player.getInventory().setItem(1, new ItemStack(ModBlocks.PASSENGER_SEAT.asItem()));
			player.getInventory().setItem(3, new ItemStack(ModBlocks.COCKPIT.asItem()));
			player.getInventory().setItem(4, new ItemStack(ModBlocks.PASSENGER_CABIN.asItem()));
		});
		context.waitTicks(10);
		context.runOnClient(minecraft -> minecraft.gui.setScreen(new InventoryScreen(minecraft.player)));
		context.getInput().setCursorPos(0.0, 0.0);
		context.waitTicks(6);
		Shots.take(context, "passager_08_inventaire");
		context.setScreen(() -> null);
		server.runCommand("clear @a");
		server.runCommand("gamemode creative @a");
		context.waitTicks(5);
	}

	// --- À bord ----------------------------------------------------------------------------------------------------------

	private static final BlockPos COCKPIT = new BlockPos(0, SEAT_Y, 0);
	/** Siège passager ouvert. */
	private static final BlockPos LEFT = new BlockPos(-2, SEAT_Y, 4);
	/** Cabine passager. */
	private static final BlockPos RIGHT = new BlockPos(2, SEAT_Y, 4);

	private static void aboard(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		look(server, new Vec3(-8.0, FLOOR + 6.0, -6.0), Vec3.atCenterOf(COCKPIT));
		context.waitTicks(10);
		server.runCommand("fill -3 " + FLOOR + " -2 3 " + FLOOR + " 6 spacecraft:light_armor_block");
		server.runCommand("setblock " + pos(COCKPIT) + " spacecraft:cockpit[orientation=north_up]");
		server.runCommand("setblock " + pos(LEFT) + " spacecraft:passenger_seat[facing=north]");
		server.runCommand("setblock " + pos(RIGHT) + " spacecraft:passenger_cabin[orientation=north_up]");
		context.waitTicks(5);
		server.runCommand("spacecraft ship assemble 0 " + FLOOR + " 0");
		context.waitTicks(10);
		// Position des sièges à bord : le vaisseau vient d'être assemblé sans tourner.
		BlockPos[] seats = server.computeOnServer(s -> {
			ShipEntity ship = ship(s.overworld());
			BlockPos cockpit = ship.seats().firstCockpit();
			BlockPos shift = cockpit.subtract(COCKPIT);
			return new BlockPos[] {cockpit, LEFT.offset(shift), RIGHT.offset(shift)};
		});
		String real = server.computeOnServer(s -> s.getPlayerList().getPlayers().getFirst().getGameProfile().name());
		server.runOnServer(s -> {
			join(s).snapTo(0.5, SEAT_Y, 2.5, 180.0F, 0.0F);
			CockpitGalleryClientGameTest.fakePilot(s).snapTo(0.5, SEAT_Y, 2.5, 180.0F, 0.0F);
		});
		context.waitTicks(WorldSeats.BOARDING_COOLDOWN_TICKS + 5);

		// Le joueur réel pilote ; deux passagers montent l'un après l'autre, puis l'un descend.
		sit(server, real, seats[0]);
		expect(context, server, real, "le joueur réel au poste", Map.of(real, seats[0]));
		check(!inputWhileForward(context, server).isZero(), "témoin : « avancer » tenu au poste n'arrive pas au serveur");
		sit(server, ALICE, seats[1]);
		expect(context, server, real, "Alice monte", Map.of(real, seats[0], ALICE, seats[1]));
		sit(server, CockpitGalleryClientGameTest.PILOT, seats[2]);
		expect(context, server, real, "second passager", Map.of(real, seats[0], ALICE, seats[1], CockpitGalleryClientGameTest.PILOT, seats[2]));
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.THIRD_PERSON_FRONT));
		shot(context, world, "09_pilote_et_deux_passagers");
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.FIRST_PERSON));
		server.runOnServer(s -> named(s, ALICE).stopRiding());
		expect(context, server, real, "Alice descend", Map.of(real, seats[0], CockpitGalleryClientGameTest.PILOT, seats[2]));

		// Le joueur réel devient passager : un autre pilote, les arrivées et les départs ne le sortent pas de son siège.
		server.runOnServer(s -> {
			named(s, real).stopRiding();
			named(s, CockpitGalleryClientGameTest.PILOT).stopRiding();
		});
		context.waitTicks(WorldSeats.BOARDING_COOLDOWN_TICKS + 5);
		sit(server, real, seats[1]);
		expect(context, server, null, "le joueur réel, passager, seul à bord", Map.of(real, seats[1]));
		sit(server, CockpitGalleryClientGameTest.PILOT, seats[0]);
		expect(context, server, CockpitGalleryClientGameTest.PILOT, "le pilote monte après lui",
			Map.of(real, seats[1], CockpitGalleryClientGameTest.PILOT, seats[0]));
		sit(server, ALICE, seats[2]);
		Map<String, BlockPos> full = Map.of(real, seats[1], CockpitGalleryClientGameTest.PILOT, seats[0], ALICE, seats[2]);
		expect(context, server, CockpitGalleryClientGameTest.PILOT, "vaisseau plein", full);
		context.runOnClient(minecraft -> minecraft.gui.hud.getChat().clearMessages(false));
		context.waitTicks(80);
		shot(context, world, "10_vue_du_passager_a_bord");

		// Commandes de vol tenues au clavier et souris par le passager : le vaisseau ne reçoit rien, son regard tourne.
		freeLook(context, server, "siège passager");
		shot(context, world, "11_regard_du_passager");

		// En vol et en rotation.
		server.runOnServer(s -> {
			ship(s.overworld()).setVelocity(new Vector3d(0.0, 1.5, 0.0));
			ship(s.overworld()).setAngularVelocity(new Vector3d(0.0, 0.5, 0.0));
		});
		context.waitTicks(30);
		expect(context, server, CockpitGalleryClientGameTest.PILOT, "en vol", full);
		shot(context, world, "12_passager_en_vol");
		server.runOnServer(s -> named(s, CockpitGalleryClientGameTest.PILOT).stopRiding());
		expect(context, server, null, "le pilote descend : aucun passager ne prend sa place", Map.of(real, seats[1], ALICE, seats[2]));
		server.runOnServer(s -> {
			named(s, real).stopRiding();
			leave(s);
			CockpitGalleryClientGameTest.removeFakePilot(s);
			ship(s.overworld()).discard();
		});
		context.waitTicks(WorldSeats.BOARDING_COOLDOWN_TICKS + 5);
	}

	/**
	 * Attend que le client ait la même occupation que le serveur, celle de {@code expected} (joueur → siège) ; chacun est affiché à
	 * l'œil de son siège, et seul {@code pilot} est aux commandes, des deux côtés (null : personne).
	 */
	private static void expect(ClientGameTestContext context, TestServerContext server, String pilot, String moment, Map<String, BlockPos> expected) {
		// Le temps que les paquets des passagers et de la table des sièges arrivent, dans un ordre ou dans l'autre.
		context.waitTicks(20);
		String wanted = new TreeMap<>(expected) + " pilote=" + pilot;
		String onServer = server.computeOnServer(s -> occupation(s.overworld()));
		String onClient = context.computeOnClient(minecraft -> occupation(minecraft.level));
		check(onServer.equals(wanted), moment + " : serveur " + onServer + ", attendu " + wanted);
		check(onClient.equals(wanted), moment + " : client " + onClient + ", attendu " + wanted);
		String real = context.computeOnClient(minecraft -> minecraft.player.getGameProfile().name());
		check(context.computeOnClient(minecraft -> PilotView.isPiloting()) == expected.containsKey(real), moment + " : joueur réel assis ou non");
		check(context.computeOnClient(minecraft -> PilotView.isControlling()) == real.equals(pilot), moment + " : joueur réel aux commandes ou non");
		BlockPos seat = expected.get(real);
		boolean cockpit = seat != null && server.computeOnServer(s -> ship(s.overworld()).seats().isCockpit(seat));
		check(context.computeOnClient(minecraft -> ClientSeat.isAtControls()) == cockpit, moment + " : joueur réel à un poste ou non");
		double gap = context.computeOnClient(minecraft -> eyeGap(minecraft.level));
		check(gap < 0.5, moment + " : un occupant est affiché hors de son siège, écart " + gap);
		SpaceCraft.LOGGER.info("[SharedSeats] {} : {}", moment, onClient);
	}

	/** Occupation vue de ce côté : joueur → siège, puis le pilote. */
	private static String occupation(Level level) {
		ShipEntity ship = ship(level);
		Map<String, BlockPos> seats = new TreeMap<>();
		String pilot = null;
		for (Player player : level.players()) {
			BlockPos seat = ship.seats().seatOf(player.getId());
			if (seat != null && player.getVehicle() == ship) {
				seats.put(player.getGameProfile().name(), seat);
			}
			if (ship.seats().controllerId() == player.getId()) {
				pilot = player.getGameProfile().name();
			}
		}
		return seats + " pilote=" + pilot;
	}

	/** Plus grand écart entre l'œil d'un occupant et celui de son siège. */
	private static double eyeGap(Level level) {
		ShipEntity ship = ship(level);
		double most = 0.0;
		for (Player player : level.players()) {
			BlockPos seat = ship.seats().seatOf(player.getId());
			if (seat != null) {
				Vector3d eye = ship.getTransform().localToWorld(SeatFrame.eyeLocal(seat, ship.getBlockState(seat), new Vector3d()), new Vector3d());
				most = Math.max(most, player.getEyePosition().distanceTo(new Vec3(eye.x, eye.y, eye.z)));
			}
		}
		return most;
	}

	// --- Deux postes de pilotage -------------------------------------------------------------------------------------------

	/**
	 * Deux postes, sans siège passager ({@code docs/OWNERSHIP.md} §2.6) : le premier assis garde les commandes, le second reste assis et
	 * regarde librement ; si le pilote se lève, le suivant prend les commandes. Le joueur réel est l'un, puis l'autre. Avant le
	 * 2026-12-22, son client perdait le premier assis à l'arrivée du second, et le dernier assis se croyait aux commandes.
	 */
	private static void twoCockpits(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		look(server, new Vec3(0.0, FLOOR + 3.0, 7.0), Vec3.atCenterOf(COCKPIT));
		server.runCommand("fill -4 " + FLOOR + " -3 4 " + (FLOOR + 3) + " 7 minecraft:air");
		server.runCommand("fill -3 " + FLOOR + " -2 3 " + FLOOR + " 3 spacecraft:light_armor_block");
		server.runCommand("setblock -2 " + SEAT_Y + " 0 spacecraft:cockpit[orientation=north_up]");
		server.runCommand("setblock 2 " + SEAT_Y + " 0 spacecraft:cockpit[orientation=north_up]");
		context.waitTicks(5);
		server.runCommand("spacecraft ship assemble 0 " + FLOOR + " 0");
		context.waitTicks(10);
		String real = server.computeOnServer(s -> {
			CockpitGalleryClientGameTest.fakePilot(s).snapTo(0.5, SEAT_Y, 1.5, 180.0F, 0.0F);
			return s.getPlayerList().getPlayers().getFirst().getGameProfile().name();
		});
		String other = CockpitGalleryClientGameTest.PILOT;
		BlockPos[] seats = server.computeOnServer(s -> {
			ShipEntity ship = ship(s.overworld());
			check(ship.seats().cockpitCount() == 2 && ship.seats().firstFreePassengerSeat() == null, "deux postes attendus, sans siège passager");
			BlockPos first = ship.seats().firstCockpit();
			for (int dx : new int[] {-4, 4}) {
				if (ship.seats().isCockpit(first.offset(dx, 0, 0))) {
					return new BlockPos[] {first, first.offset(dx, 0, 0)};
				}
			}
			throw new AssertionError("second poste introuvable");
		});
		context.waitTicks(WorldSeats.BOARDING_COOLDOWN_TICKS + 5);

		// Le joueur réel s'assoit le premier : il garde les commandes à l'arrivée du second, puis après son départ.
		sit(server, real, seats[0]);
		expect(context, server, real, "deux postes : le joueur réel seul", Map.of(real, seats[0]));
		sit(server, other, seats[1]);
		Map<String, BlockPos> both = Map.of(real, seats[0], other, seats[1]);
		expect(context, server, real, "deux postes : le second s'assoit", both);
		context.waitTicks(60);
		shot(context, world, "13_deux_postes_premier_assis");
		server.runOnServer(s -> named(s, real).stopRiding());
		expect(context, server, other, "deux postes : le premier se lève, le suivant prend les commandes", Map.of(other, seats[1]));
		context.waitTicks(WorldSeats.BOARDING_COOLDOWN_TICKS + 5);

		// Le joueur réel s'assoit le second : assis, sans les commandes, puis aux commandes quand le premier se lève.
		sit(server, real, seats[0]);
		expect(context, server, other, "deux postes : le joueur réel s'assoit le second", both);
		freeLook(context, server, "second poste");
		context.waitTicks(60);
		shot(context, world, "14_deux_postes_second_assis");
		server.runOnServer(s -> named(s, other).stopRiding());
		expect(context, server, real, "deux postes : le pilote se lève, le joueur réel prend les commandes", Map.of(real, seats[0]));
		server.runOnServer(s -> {
			named(s, real).stopRiding();
			CockpitGalleryClientGameTest.removeFakePilot(s);
			ship(s.overworld()).discard();
		});
		context.waitTicks(5);
	}

	/**
	 * Le joueur réel, assis sans les commandes, tient « avancer » et bouge la souris : son regard tourne, le vaisseau ne reçoit aucune
	 * entrée (le même geste au poste en donne une : témoin de {@link #aboard}).
	 */
	private static void freeLook(ClientGameTestContext context, TestServerContext server, String who) {
		Vector3f view = cameraForward(context);
		PilotInput input = inputWhileForward(context, server);
		check(input.isZero(), who + " : son occupant commande le vaisseau, " + input);
		double turned = Math.toDegrees(view.angle(cameraForward(context)));
		check(turned > 20.0, who + " : regard bloqué, tourné de " + turned + "°");
	}

	/** Entrée de pilotage du vaisseau, côté serveur, pendant que le joueur réel tient « avancer » et tourne la souris. */
	private static PilotInput inputWhileForward(ClientGameTestContext context, TestServerContext server) {
		context.getInput().holdKey(options -> options.keyUp);
		for (int tick = 0; tick < 8; tick++) {
			context.getInput().moveCursor(-60, 0);
			context.waitTick();
		}
		context.waitTicks(4);
		PilotInput input = server.computeOnServer(s -> ship(s.overworld()).control().inputAt(s.overworld().getGameTime()));
		context.getInput().releaseKey(options -> options.keyUp);
		context.waitTicks(5);
		return input;
	}

	private static Vector3f cameraForward(ClientGameTestContext context) {
		return context.computeOnClient(minecraft -> new Vector3f(0, 0, -1).rotate(minecraft.gameRenderer.mainCamera().rotation()));
	}

	// --- Aides ---------------------------------------------------------------------------------------------------------------

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}

	private static void shot(ClientGameTestContext context, TestSingleplayerContext world, String name) {
		context.waitTicks(4);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "passager_" + name);
	}

	private static void look(TestServerContext server, Vec3 eye, Vec3 target) {
		Vec3 d = target.subtract(eye);
		double yaw = Math.toDegrees(Math.atan2(-d.x, d.z));
		double pitch = -Math.toDegrees(Math.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)));
		server.runCommand(String.format(Locale.ROOT, "tp @a[name=!%s,name=!%s] %.3f %.3f %.3f %.2f %.2f", ALICE, CockpitGalleryClientGameTest.PILOT,
			eye.x, eye.y - 1.62, eye.z, yaw, pitch));
	}

	/** Alice, joueuse factice de plus, en créatif. */
	private static ServerPlayer join(MinecraftServer server) {
		return TestPlayers.online(server, server.overworld(), new Vec3(0.5, SEAT_Y, 2.5), new GameProfile(ALICE_ID, ALICE), GameType.CREATIVE);
	}

	private static void leave(MinecraftServer server) {
		ServerPlayer alice = named(server, ALICE);
		alice.stopRiding();
		server.getPlayerList().remove(alice);
	}

	private static ServerPlayer named(MinecraftServer server, String name) {
		return server.getPlayerList().getPlayers().stream().filter(player -> player.getGameProfile().name().equals(name)).findFirst()
			.orElseThrow(() -> new AssertionError("joueur absent : " + name));
	}

	private static ShipEntity ship(Level level) {
		Collection<ShipEntity> ships = ShipManager.get(level).ships();
		return ships.stream().filter(ship -> !ship.isRemoved()).findFirst().orElseThrow(() -> new AssertionError("aucun vaisseau"));
	}

	private static void sit(TestServerContext server, String name, BlockPos seat) {
		server.runOnServer(s -> {
			InteractionResult result = ship(s.overworld()).trySeat(named(s, name), seat);
			check(result == InteractionResult.SUCCESS, name + " ne s'assoit pas en " + seat.toShortString() + " : " + result);
		});
	}
}
