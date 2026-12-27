package com.spacecraft.test.client;

import com.mojang.authlib.GameProfile;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.camera.CameraSettings;
import com.spacecraft.client.logic.ClientToolbar;
import com.spacecraft.client.ship.ClientSeat;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.seat.WorldSeatEntity;
import com.spacecraft.seat.WorldSeats;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.CameraType;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Siège de pilotage, côté client (captures dans build/run/clientGameTest/screenshots, préfixe {@code siege_}) :
 * <ul>
 *   <li>galerie, joueur spectateur : siège de face, de biais, de côté, de dos ; les quatre orientations ; paliers complet,
 *       partiel, endommagé et squelette ; un second joueur (fictif) assis à un siège du monde, vu de face, de côté et de biais
 *       (posture : assis sur l'assise, dos au dossier) ;</li>
 *   <li>cockpit sur mesure posé dans le monde (grille non assemblée : verrière de fenêtres, lampe, siège au nord) : assis,
 *       vue à la première personne (HUD du siège, barre d'outils), puis caméra orbitale à la troisième personne ;</li>
 *   <li>petit vaisseau (plancher, siège, propulseurs, batterie) assemblé : assis au siège, première personne et orbite ;</li>
 *   <li>l'objet du siège en main.</li>
 * </ul>
 * Côté client, contrôle que le joueur est assis à la monture du siège du monde (sans vaisseau), que la barre du siège est
 * active, puis assis au vaisseau.
 */
public class PilotSeatClientGameTest implements FabricClientGameTest {
	private static final int GROUND = -60;
	/** Galerie : siège isolé (vues de face, biais, côté, dos). */
	private static final BlockPos SOLO = new BlockPos(0, GROUND, 0);
	/** Rangée des quatre orientations, puis des paliers. */
	private static final BlockPos ROW = new BlockPos(6, GROUND, 0);
	private static final BlockPos STAGES = new BlockPos(6, GROUND, 6);
	/** Cockpit sur mesure du monde : siège au nord, plancher dessous. */
	private static final BlockPos BASE_SEAT = new BlockPos(0, GROUND + 1, 16);
	/** Vaisseau : siège au-dessus du plancher, en l'air. */
	private static final BlockPos SHIP_SEAT = new BlockPos(20, GROUND + 9, 16);
	/** Siège du mannequin (second joueur assis), à l'air libre. */
	private static final BlockPos MANNEQUIN_SEAT = new BlockPos(-8, GROUND, 4);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		ShipSettings.gravityEnabled = false;
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			context.runOnClient(minecraft -> {
				HudVisibility.hide(minecraft, true);
				CameraSettings.setMode(CameraSettings.Mode.ORBIT);
			});
			buildGallery(server);
			buildBase(server);
			buildShip(server);
			server.runCommand("gamemode spectator @a");
			context.waitTicks(5);
			world.getConnection().waitForChunksRender();

			gallery(context, world, server);
			mannequin(context, world, server);
			worldSeat(context, world, server);
			shipSeat(context, world, server);
			itemInHand(context, world, server);
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> {
				minecraft.options.setCameraType(CameraType.FIRST_PERSON);
				HudVisibility.hide(minecraft, false);
			});
		}
	}

	private static String pos(BlockPos pos) {
		return pos.getX() + " " + pos.getY() + " " + pos.getZ();
	}

	private static String seat(Direction facing) {
		return "spacecraft:pilot_seat[facing=" + facing.getSerializedName() + "]";
	}

	/** Place la caméra (joueur de test, spectateur) en {@code eye}, tournée vers {@code target} ; le mannequin ne bouge pas. */
	private static void look(TestServerContext server, Vec3 eye, Vec3 target) {
		Vec3 d = target.subtract(eye);
		float yaw = (float) (Mth.atan2(-d.x, d.z) * Mth.RAD_TO_DEG);
		float pitch = (float) (-Mth.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)) * Mth.RAD_TO_DEG);
		server.runCommand(String.format(Locale.ROOT, "tp @a[name=!Pilote] %.3f %.3f %.3f %.2f %.2f", eye.x, eye.y - 1.62, eye.z, yaw, pitch));
	}

	private static void shot(ClientGameTestContext context, TestSingleplayerContext world, String name) {
		context.waitTicks(4);
		world.getConnection().waitForChunksRender();
		Shots.take(context, name);
	}

	// --- Scènes --------------------------------------------------------------------------------------------

	private static void buildGallery(TestServerContext server) {
		server.runCommand("setblock " + pos(SOLO) + " " + seat(Direction.NORTH));
		Direction[] facings = {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST};
		for (int i = 0; i < facings.length; i++) {
			server.runCommand("setblock " + pos(ROW.east(2 * i)) + " " + seat(facings[i]));
		}
		String[] stages = {"complete", "partial", "damaged", "frame"};
		for (int i = 0; i < stages.length; i++) {
			server.runCommand("setblock " + pos(STAGES.east(2 * i)) + " spacecraft:pilot_seat[facing=north,build_stage=" + stages[i] + "]");
		}
		server.runCommand("setblock " + pos(MANNEQUIN_SEAT) + " " + seat(Direction.NORTH));
	}

	/**
	 * Cockpit sur mesure dans le monde : plancher 3 × 4 d'armure, siège au nord ; devant, un tableau de bord d'armure (minuterie
	 * au centre) surmonté de deux rangées de fenêtres ; plafond de fenêtres au-dessus de la tête ; parois d'armure à hauteur
	 * d'accoudoir de chaque côté, lampe intérieure à droite.
	 */
	private static void buildBase(TestServerContext server) {
		BlockPos floor = BASE_SEAT.below();
		server.runCommand("fill " + pos(floor.offset(-1, 0, -2)) + " " + pos(floor.offset(1, 0, 1)) + " spacecraft:light_armor_block");
		server.runCommand("fill " + pos(BASE_SEAT.offset(-1, 0, -2)) + " " + pos(BASE_SEAT.offset(1, 0, -2)) + " spacecraft:light_armor_block");
		server.runCommand("setblock " + pos(BASE_SEAT.offset(0, 0, -2)) + " spacecraft:timer_block[facing=south]");
		server.runCommand("fill " + pos(BASE_SEAT.offset(-1, 1, -2)) + " " + pos(BASE_SEAT.offset(1, 2, -2)) + " spacecraft:window_block");
		server.runCommand("fill " + pos(BASE_SEAT.offset(-1, 3, -2)) + " " + pos(BASE_SEAT.offset(1, 3, 0)) + " spacecraft:window_block");
		server.runCommand("fill " + pos(BASE_SEAT.offset(-1, 0, -1)) + " " + pos(BASE_SEAT.offset(-1, 0, 0)) + " spacecraft:light_armor_block");
		server.runCommand("setblock " + pos(BASE_SEAT.offset(1, 0, -1)) + " spacecraft:light_armor_block");
		server.runCommand("setblock " + pos(BASE_SEAT.east()) + " spacecraft:interior_light");
		server.runCommand("setblock " + pos(BASE_SEAT) + " " + seat(Direction.NORTH));
	}

	/**
	 * Vaisseau : plancher 3 × 4, siège au nord au milieu (côtés dégagés), batterie et gyroscope aux coins arrière, propulseurs à
	 * l'arrière et dessous.
	 */
	private static void buildShip(TestServerContext server) {
		BlockPos floor = SHIP_SEAT.below();
		server.runCommand("fill " + pos(floor.offset(-1, 0, -1)) + " " + pos(floor.offset(1, 0, 2)) + " spacecraft:light_armor_block");
		server.runCommand("setblock " + pos(SHIP_SEAT) + " " + seat(Direction.NORTH));
		server.runCommand("setblock " + pos(SHIP_SEAT.offset(-1, 0, 2)) + " spacecraft:battery");
		server.runCommand("setblock " + pos(SHIP_SEAT.offset(1, 0, 2)) + " spacecraft:gyroscope");
		server.runCommand("setblock " + pos(SHIP_SEAT.offset(0, 0, 2)) + " spacecraft:atmospheric_thruster[orientation=south_up]");
		server.runCommand("setblock " + pos(floor.below()) + " spacecraft:atmospheric_thruster[orientation=down_north]");
	}

	/**
	 * Second joueur (fictif, côté serveur) assis au siège du mannequin : sa posture vue de face, de côté et de biais, comme les
	 * autres joueurs le voient (le corps assis sur l'assise, le dos contre le dossier, les jambes devant).
	 */
	private static void mannequin(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runOnServer(s -> {
			ServerLevel level = s.overworld();
			CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(UUID.randomUUID(), "Pilote"), false);
			ServerPlayer pilot = new ServerPlayer(s, level, cookie.gameProfile(), cookie.clientInformation());
			Connection connection = new Connection(PacketFlow.SERVERBOUND);
			new EmbeddedChannel(connection);
			s.getPlayerList().placeNewPlayer(connection, pilot, cookie);
			pilot.setGameMode(GameType.CREATIVE);
			pilot.snapTo(MANNEQUIN_SEAT.getX() + 0.5, MANNEQUIN_SEAT.getY(), MANNEQUIN_SEAT.getZ() - 1.5, 180.0F, 0.0F);
			BlockState state = level.getBlockState(MANNEQUIN_SEAT);
			((SEBlock) state.getBlock()).useInGrid(StaticGridManager.get(level).contextAt(MANNEQUIN_SEAT), state, MANNEQUIN_SEAT, pilot,
				new BlockHitResult(Vec3.atCenterOf(MANNEQUIN_SEAT), Direction.UP, MANNEQUIN_SEAT, false));
			if (!(pilot.getVehicle() instanceof WorldSeatEntity)) {
				throw new AssertionError("Le mannequin n'est pas assis : " + pilot.getVehicle());
			}
		});
		context.waitTicks(10);
		boolean seated = context.computeOnClient(minecraft -> {
			for (var entity : minecraft.level.entitiesForRendering()) {
				if (entity instanceof net.minecraft.client.player.RemotePlayer remote && remote.getVehicle() instanceof WorldSeatEntity) {
					return true;
				}
			}
			return false;
		});
		if (!seated) {
			throw new AssertionError("Le client ne voit pas le mannequin assis");
		}
		Vec3 center = new Vec3(MANNEQUIN_SEAT.getX() + 0.5, MANNEQUIN_SEAT.getY() + 0.9, MANNEQUIN_SEAT.getZ() + 0.5);
		look(server, center.add(0.0, 0.4, -2.6), center);
		shot(context, world, "siege_17_assis_face");
		look(server, center.add(-2.6, 0.2, 0.0), center);
		shot(context, world, "siege_18_assis_cote");
		look(server, center.add(-1.8, 0.9, -1.9), center);
		shot(context, world, "siege_19_assis_biais");
		look(server, center.add(1.6, 0.9, 2.0), center);
		shot(context, world, "siege_20_assis_dos");
		server.runOnServer(s -> {
			for (ServerPlayer player : List.copyOf(s.getPlayerList().getPlayers())) {
				if (player.getGameProfile().name().equals("Pilote")) {
					player.stopRiding();
					s.getPlayerList().remove(player);
				}
			}
		});
	}

	/** Siège isolé sous quatre angles ; rangée des orientations ; paliers. */
	private static void gallery(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		Vec3 center = new Vec3(SOLO.getX() + 0.5, SOLO.getY() + 0.5, SOLO.getZ() + 0.5);
		look(server, center.add(0.0, 0.55, -1.75), center);
		shot(context, world, "siege_01_face");
		look(server, center.add(-1.45, 0.75, -1.35), center);
		shot(context, world, "siege_02_biais");
		look(server, center.add(-1.9, 0.3, 0.0), center);
		shot(context, world, "siege_03_cote");
		look(server, center.add(1.2, 0.75, 1.6), center);
		shot(context, world, "siege_04_dos");
		look(server, center.add(0.0, 2.0, -0.4), center);
		shot(context, world, "siege_05_dessus");
		look(server, center.add(-5.0, 2.4, -6.0), center);
		shot(context, world, "siege_06_loin");
		Vec3 row = new Vec3(ROW.getX() + 3.5, ROW.getY() + 0.5, ROW.getZ() + 0.5);
		look(server, row.add(-1.5, 3.0, -4.5), row);
		shot(context, world, "siege_07_orientations");
		Vec3 stages = new Vec3(STAGES.getX() + 3.5, STAGES.getY() + 0.5, STAGES.getZ() + 0.5);
		look(server, stages.add(-1.0, 2.2, -4.2), stages);
		shot(context, world, "siege_08_paliers");
	}

	/** Grille du monde : assis au siège, sans vaisseau ; première personne puis orbite. */
	private static void worldSeat(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		look(server, new Vec3(BASE_SEAT.getX() - 2.6, BASE_SEAT.getY() + 2.4, BASE_SEAT.getZ() + 3.2),
			new Vec3(BASE_SEAT.getX() + 0.5, BASE_SEAT.getY() + 0.8, BASE_SEAT.getZ() - 0.3));
		shot(context, world, "siege_09_cockpit_monde");
		server.runCommand("gamemode creative @a");
		context.waitTicks(2);
		String seated = server.computeOnServer(PilotSeatClientGameTest::sitInWorld);
		SpaceCraft.LOGGER.info("[PilotSeatTest] siège du monde : {}", seated);
		context.waitFor(minecraft -> ClientSeat.worldSeat() != null && ClientToolbar.active(), 100);
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			minecraft.options.setCameraType(CameraType.FIRST_PERSON);
			minecraft.gui.hud.getChat().clearMessages(false);
		});
		shot(context, world, "siege_10_monde_premiere_personne");
		// Six barres (0.4.0) : Ctrl + 4 montre la barre 4 du siège, vide ; un chiffre n'y déclenche rien.
		int triggers = context.computeOnClient(minecraft -> ClientToolbar.triggers);
		context.getInput().holdControl();
		context.getInput().pressKey(options -> options.keyHotbarSlots[3]);
		context.getInput().releaseControl();
		context.getInput().pressKey(options -> options.keyHotbarSlots[0]);
		context.waitTicks(2);
		int bar = context.computeOnClient(minecraft -> ClientToolbar.bar());
		if (bar != 3 || context.computeOnClient(minecraft -> ClientToolbar.triggers) != triggers) {
			throw new AssertionError("Ctrl + 4 puis 1 au siège du monde : barre " + (bar + 1) + " affichée, ou une action est partie");
		}
		shot(context, world, "siege_10a_monde_barre_4");
		context.runOnClient(minecraft -> minecraft.player.setXRot(40.0F));
		shot(context, world, "siege_10b_monde_regard_bas");
		context.runOnClient(minecraft -> minecraft.player.setXRot(0.0F));
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK));
		context.waitTicks(30);
		shot(context, world, "siege_11_monde_orbite");
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.THIRD_PERSON_FRONT));
		context.waitTicks(30);
		shot(context, world, "siege_12_monde_orbite_face");
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.FIRST_PERSON));
		server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().stopRiding());
		context.waitFor(minecraft -> ClientSeat.worldSeat() == null, 40);
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		server.runCommand("gamemode spectator @a");
	}

	/** Joueur assis au siège du monde, barre d'outils : lampe et minuterie. */
	private static String sitInWorld(MinecraftServer server) {
		ServerLevel level = server.overworld();
		ServerPlayer player = server.getPlayerList().getPlayers().getFirst();
		SEBlockEntity light = (SEBlockEntity) level.getBlockEntity(BASE_SEAT.east());
		SEBlockEntity timer = (SEBlockEntity) level.getBlockEntity(BASE_SEAT.offset(0, 0, -2));
		CockpitBlockEntity cockpit = (CockpitBlockEntity) level.getBlockEntity(BASE_SEAT);
		cockpit.setToolbar(ActionList.EMPTY.with(0, Optional.of(new ActionSlot(new ActionTarget.BlockRef(light.blockId()), "onoff")))
			.with(1, Optional.of(new ActionSlot(new ActionTarget.BlockRef(timer.blockId()), "start"))));
		// Assis sans clic : le joueur, dehors pour la photo, ne voit pas le siège (SeatSight).
		InteractionResult result = WorldSeats.trySeat(player, StaticGridManager.get(level).contextAt(BASE_SEAT), BASE_SEAT);
		if (!(player.getVehicle() instanceof WorldSeatEntity)) {
			throw new AssertionError("Pas assis au siège du monde : " + result + ", monture " + player.getVehicle());
		}
		return result + " œil " + player.getEyePosition();
	}

	/** Vaisseau assemblé, joueur au siège : première personne, orbite, puis le vaisseau vu de l'extérieur. */
	private static void shipSeat(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("spacecraft ship assemble " + pos(SHIP_SEAT));
		context.waitTicks(5);
		server.runCommand("gamemode creative @a");
		context.waitTicks(2);
		int shipId = server.computeOnServer(s -> {
			ShipEntity ship = ShipManager.get(s.overworld()).nearest(Vec3.atCenterOf(SHIP_SEAT), 4.0)
				.orElseThrow(() -> new AssertionError("Aucun vaisseau assemblé"));
			for (SEBlockEntity blockEntity : List.copyOf(ship.blockEntityHost().blockEntities())) {
				if (blockEntity instanceof BatteryBlockEntity battery) {
					battery.setStored(battery.capacity());
				}
			}
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			InteractionResult result = ship.trySeat(player, ship.seats().firstCockpit());
			if (result != InteractionResult.SUCCESS || player.getVehicle() != ship) {
				throw new AssertionError("Pas assis au siège du vaisseau : " + result);
			}
			return ship.getId();
		});
		context.waitFor(minecraft -> minecraft.player != null && minecraft.player.getVehicle() instanceof ShipEntity ship
			&& ship.getId() == shipId && ClientSeat.current() != null, 100);
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			minecraft.options.setCameraType(CameraType.FIRST_PERSON);
			minecraft.gui.hud.getChat().clearMessages(false);
		});
		context.waitTicks(10);
		shot(context, world, "siege_13_vaisseau_premiere_personne");
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.THIRD_PERSON_BACK));
		context.waitTicks(30);
		shot(context, world, "siege_14_vaisseau_orbite");
		context.runOnClient(minecraft -> minecraft.options.setCameraType(CameraType.FIRST_PERSON));
		server.runOnServer(s -> s.getPlayerList().getPlayers().getFirst().stopRiding());
		context.waitTicks(5);
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		server.runCommand("gamemode spectator @a");
		look(server, new Vec3(SHIP_SEAT.getX() - 3.0, SHIP_SEAT.getY() + 2.2, SHIP_SEAT.getZ() - 2.6),
			new Vec3(SHIP_SEAT.getX() + 0.5, SHIP_SEAT.getY() + 0.3, SHIP_SEAT.getZ() + 1.0));
		shot(context, world, "siege_15_vaisseau_exterieur");
	}

	/** L'objet du siège en main (première personne, barre vanilla). */
	private static void itemInHand(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("gamemode creative @a");
		server.runOnServer(s -> {
			ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
			player.getInventory().setItem(player.getInventory().getSelectedSlot(), new ItemStack(ModBlocks.PILOT_SEAT));
		});
		look(server, new Vec3(SOLO.getX() + 0.5, SOLO.getY() + 1.8, SOLO.getZ() - 4.0), new Vec3(SOLO.getX() + 0.5, SOLO.getY() + 1.0, SOLO.getZ() + 4.0));
		context.runOnClient(minecraft -> {
			HudVisibility.hide(minecraft, false);
			minecraft.gui.hud.getChat().clearMessages(false);
		});
		context.waitTicks(20);
		shot(context, world, "siege_16_objet_en_main");
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
	}
}
