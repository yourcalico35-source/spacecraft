package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.hud.SuitAlerts;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.pressure.ClientRoomDebug;
import com.spacecraft.client.suit.ClientSuit;
import com.spacecraft.content.block.door.HangarDoorBlock;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.pressure.PressureService;
import com.spacecraft.pressure.PressureSettings;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomAir;
import com.spacecraft.pressure.RoomAirStatus;
import com.spacecraft.pressure.RoomStatus;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.space.SpaceDimensions;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitState;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.util.Util;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Pressurisation côté client (P7_DESIGN §16, étapes 5 et 6), avec captures (build/run/clientGameTest/screenshots) :
 * <ol>
 *   <li>superposition de débogage d'une pièce du monde à 87 %, derrière une paroi vitrée, avec son étiquette ;</li>
 *   <li>superposition d'une pièce de vaisseau tourné de 30° et lancé à 5 m/s, collée aux blocs ;</li>
 *   <li>pièce qui fuit (vitre retirée) en rouge, avec le marqueur de brèche et sa position ; même marqueur à travers deux murs,
 *       puis derrière un vaisseau tourné ;</li>
 *   <li>ligne de HUD « pièce pressurisée 87 % » dans la pièce ;</li>
 *   <li>portes coulissantes aux phases 0 à 3 ; porte ouverte au clic et traversée sans accroc ;</li>
 *   <li>porte coulissante à bord d'un vaisseau : fermée, en cours d'ouverture, ouverte ;</li>
 *   <li>porte de hangar (étape 11) : grille de 4 × 3 fermée, en cours d'ouverture, ouverte (caisson en haut), traversée à
 *       pied ;</li>
 *   <li>dans l'espace (fusion avec P5) : salle remplie par sa bouche depuis un réservoir d'oxygène, casque rouvert sans
 *       dégât, HUD de combinaison avec la ligne de pièce ; brèche (barreaux au plafond : l'air passe, pas le joueur) : souffle
 *       qui pousse le joueur vers la brèche (nuages), casque refermé seul, alerte « pièce dépressurisée ».</li>
 * </ol>
 */
public class PressureClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	/** Pièce du monde : coquille (0, −60, 10)–(6, −56, 16), paroi avant vitrée, intérieur 5 × 3 × 5. */
	private static final BlockPos ROOM_CENTER = new BlockPos(3, -58, 13);
	/** Pièce de vaisseau : coquille (30, −59, 10)–(36, −55, 16). */
	private static final BlockPos SHIP_ROOM_CENTER = new BlockPos(33, -57, 13);
	/** Mur des portes, en z = 10. */
	private static final int DOOR_WALL_X = 50;
	/** Salle de l'espace : coquille (20, 90, 20)–(24, 94, 24), baie vitrée au nord, bouche au sud, réservoir derrière. */
	private static final BlockPos SPACE_ROOM_CENTER = new BlockPos(22, 92, 22);
	private static final BlockPos SPACE_VENT_TANK = new BlockPos(22, 91, 25);
	private static final BlockPos SPACE_BATTERY = new BlockPos(23, 91, 25);
	/** Mur de la porte de hangar, en z = 10, x de 90 à 97 ; porte de 4 × 3 en x de 92 à 95. */
	private static final int HANGAR_X = 92;

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode survival @a");
			server.runCommand("effect give @a minecraft:resistance infinite 4 true");
			server.runCommand("execute as @a run spacecraft pressure debug on");

			worldRoom(context, world, server);
			leakingRoom(context, server);
			hud(context, server);
			shipRoom(context, world, server);
			doorPhases(context, world, server);
			walkThroughDoor(context, server);
			doorOnBoard(context, world, server);
			hangarDoor(context, world, server);
			spaceRoom(context, server);
		} finally {
			ShipSettings.gravityEnabled = gravity;
		}
	}

	// --- Scènes ------------------------------------------------------------------------------------

	/** Pièce vitrée remplie à 87 % par commande ; une bouche (sans réserve d'O2 avant P5) entretient la pièce. */
	private static void worldRoom(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("fill 0 -60 10 6 -56 16 spacecraft:light_armor_block hollow");
		server.runCommand("fill 1 -59 10 5 -57 10 minecraft:glass");
		server.runCommand("setblock 3 -58 16 spacecraft:air_vent[facing=north]");
		context.waitTicks(5);
		server.runCommand("spacecraft room fill 87 " + pos(ROOM_CENTER));
		server.runCommand("tp @a 3.5 " + FLOOR_Y + " 2.5 0 8");
		context.waitTicks(30);
		world.getConnection().waitForChunksRender();
		Room room = server.computeOnServer(s -> worldRoom(s, ROOM_CENTER));
		if (room == null || room.status() != RoomStatus.SEALED || room.volume() != 75 || Math.abs(room.level() - 0.87F) > 1.0e-6) {
			throw new AssertionError("Pièce du monde : " + room);
		}
		int shown = context.computeOnClient(minecraft -> ClientRoomDebug.roomCount());
		if (shown < 1) {
			throw new AssertionError("Superposition vide côté client");
		}
		Shots.takeFromFrame(context, "pressure_01_monde_87");
	}

	/** Vitre retirée : la pièce fuit (rouge, marqueur de brèche devant le trou) ; rebouchée : étanche, vide. */
	private static void leakingRoom(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("setblock 3 -58 10 minecraft:air");
		context.waitTicks(20);
		Room room = server.computeOnServer(s -> worldRoom(s, ROOM_CENTER));
		if (room == null || room.status() != RoomStatus.LEAKING) {
			throw new AssertionError("Pièce percée : " + room);
		}
		Shots.takeFromFrame(context, "pressure_03_fuite");
		server.runCommand("setblock 3 -58 10 minecraft:glass");
		// Trou dans la paroi est, vu de l'ouest : deux murs opaques devant, le marqueur et sa position restent visibles.
		server.runCommand("setblock 6 -58 13 minecraft:air");
		server.runCommand("tp @a -5.5 " + FLOOR_Y + " 13.5 -90 0");
		context.waitTicks(20);
		Shots.takeFromFrame(context, "pressure_18_breche_derriere_les_murs");
		server.runCommand("setblock 6 -58 13 spacecraft:light_armor_block");
		server.runCommand("tp @a 3.5 " + FLOOR_Y + " 2.5 0 8");
		context.waitTicks(10);
		Room sealed = server.computeOnServer(s -> worldRoom(s, ROOM_CENTER));
		if (sealed == null || sealed.status() != RoomStatus.SEALED || sealed.oxygen() != 0.0) {
			throw new AssertionError("Pièce rebouchée : " + sealed);
		}
	}

	/** Dans la pièce remplie à 87 % : ligne de HUD, et air de pièce vu par le serveur. */
	private static void hud(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("spacecraft room fill 87 " + pos(ROOM_CENTER));
		server.runCommand("tp @a 3.5 -59 14.5 180 15");
		context.waitTicks(15);
		RoomAirStatus status = context.computeOnClient(minecraft -> minecraft.player.getAttached(ModAttachments.ROOM_AIR));
		if (status == null || status.airKind() != RoomAir.Kind.SEALED || status.percent() != 87) {
			throw new AssertionError("État de pièce synchronisé : " + status);
		}
		RoomAir air = server.computeOnServer(s -> PressureService.airAt(player(s)));
		if (air.kind() != RoomAir.Kind.SEALED || !air.breathable()) {
			throw new AssertionError("Air de pièce : " + air);
		}
		Shots.take(context, "pressure_04_hud_piece");
	}

	/** Coquille vitrée assemblée en vaisseau, remplie à 87 %, tournée de 30° et lancée à 5 m/s. */
	private static void shipRoom(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("fill 30 -59 10 36 -55 16 spacecraft:light_armor_block hollow");
		server.runCommand("fill 31 -58 10 35 -56 10 minecraft:glass");
		context.waitTicks(3);
		server.runCommand("spacecraft ship assemble 30 -59 10");
		context.waitTicks(5);
		ShipSettings.gravityEnabled = false;
		server.runCommand("spacecraft room fill 87 " + pos(SHIP_ROOM_CENTER));
		server.runOnServer(s -> {
			ShipEntity ship = ship(s);
			ship.setPose(new Vector3d(ship.getTransform().position()).add(0.0, 1.5, 0.0), new Quaterniond().rotationY(Math.toRadians(30.0)));
		});
		server.runCommand("tp @a 33.5 " + FLOOR_Y + " 1.5 0 8");
		context.waitTicks(25);
		world.getConnection().waitForChunksRender();
		server.runCommand("spacecraft ship velocity nearest 5 0 0");
		context.waitTicks(8);
		Shots.takeFromFrame(context, "pressure_02_vaisseau_tourne_lance");
		String state = server.computeOnServer(s -> {
			ShipEntity ship = ship(s);
			Room room = ship.rooms().roomAt(BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(SHIP_ROOM_CENTER))));
			return room + " v=" + ship.getVelocity().length();
		});
		log(server, "pièce de vaisseau en mouvement : " + state);
		server.runCommand("spacecraft ship stop nearest");
		Room room = server.computeOnServer(s -> ship(s).rooms().rooms().stream().filter(Room::isSealed).findFirst().orElse(null));
		if (room == null || Math.abs(room.level() - 0.87F) > 1.0e-6 || room.volume() != 75) {
			throw new AssertionError("Pièce de vaisseau : " + room);
		}
		server.runOnServer(s -> {
			ShipEntity ship = ship(s);
			long center = ship.rooms().rooms().stream().filter(Room::isSealed).findFirst().orElseThrow().seed();
			ship.setBlockState(BlockPos.of(center).offset(2, 1, 5), Blocks.AIR.defaultBlockState());
		});
		context.waitTicks(12);
		Shots.takeFromFrame(context, "pressure_19_breche_a_bord");
	}

	/** Quatre portes figées ({@code /tick freeze}) aux phases 0 à 3, côte à côte dans un mur d'armure. */
	private static void doorPhases(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		int x0 = DOOR_WALL_X;
		server.runCommand("fill " + x0 + " " + FLOOR_Y + " 10 " + (x0 + 8) + " -57 10 spacecraft:light_armor_block");
		server.runCommand("tick freeze");
		for (int phase = 0; phase <= SlidingDoorBlock.OPEN_PHASE; phase++) {
			int x = x0 + 1 + phase * 2;
			String state = "spacecraft:sliding_door[facing=south,phase=" + phase + ",open=" + (phase > 0) + "]";
			server.runCommand("setblock " + x + " " + FLOOR_Y + " 10 " + state);
			server.runCommand("setblock " + x + " " + (FLOOR_Y + 1) + " 10 " + state);
		}
		server.runCommand("tp @a " + (x0 + 4.5) + " " + FLOOR_Y + " 5.5 0 5");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "pressure_05_portes_phases_0_a_3");
		server.runCommand("tick unfreeze");
		context.waitTicks(15);
	}

	/** Clic sur la porte fermée (phase 0) : ouverte en 9 ticks ; le joueur la traverse en marchant. */
	private static void walkThroughDoor(ClientGameTestContext context, TestServerContext server) {
		BlockPos door = new BlockPos(DOOR_WALL_X + 1, FLOOR_Y, 10);
		server.runCommand("tp @a " + (door.getX() + 0.5) + " " + FLOOR_Y + " 7.5 0 20");
		context.waitTicks(5);
		lookAt(context, Vec3.atCenterOf(door));
		context.waitTicks(2);
		context.getInput().pressKey(options -> options.keyUse);
		context.waitTicks(14);
		int phase = server.computeOnServer(s -> s.overworld().getBlockState(door).getValue(SlidingDoorBlock.PHASE));
		if (phase != SlidingDoorBlock.OPEN_PHASE) {
			throw new AssertionError("Porte non ouverte au clic : phase " + phase);
		}
		Shots.take(context, "pressure_06_porte_ouverte");
		double before = context.computeOnClient(minecraft -> minecraft.player.getZ());
		context.runOnClient(minecraft -> {
			minecraft.player.setYRot(0.0F);
			minecraft.player.setXRot(10.0F);
		});
		context.getInput().holdKey(options -> options.keyUp);
		context.waitTicks(30);
		context.getInput().releaseKey(options -> options.keyUp);
		context.waitTicks(5);
		double after = context.computeOnClient(minecraft -> minecraft.player.getZ());
		log(server, String.format(Locale.ROOT, "traversée de la porte : z %.2f -> %.2f", before, after));
		if (after < 11.5) {
			throw new AssertionError("Le joueur n'a pas traversé la porte ouverte : z " + before + " → " + after);
		}
		Shots.take(context, "pressure_07_porte_traversee");
	}

	/** Porte de deux blocs dans la paroi d'une coquille assemblée : ouverte par le contexte du vaisseau, phases à bord. */
	private static void doorOnBoard(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("spacecraft ship delete nearest");
		server.runCommand("fill 70 -59 10 76 -55 16 spacecraft:light_armor_block hollow");
		server.runCommand("setblock 73 -58 10 spacecraft:sliding_door[facing=north]");
		server.runCommand("setblock 73 -57 10 spacecraft:sliding_door[facing=north]");
		context.waitTicks(3);
		server.runCommand("spacecraft ship assemble 70 -59 10");
		context.waitTicks(5);
		server.runOnServer(s -> {
			ShipEntity ship = ship(s);
			ship.setPose(new Vector3d(ship.getTransform().position()).add(0.0, 1.0, 0.0), new Quaterniond().rotationY(Math.toRadians(-20.0)));
		});
		server.runCommand("tp @a 73.5 " + FLOOR_Y + " 4.5 0 0");
		context.waitTicks(20);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "pressure_08_vaisseau_porte_fermee");
		server.runOnServer(s -> {
			ShipEntity ship = ship(s);
			BlockPos local = shipDoor(ship);
			var state = ship.getBlockState(local);
			((SlidingDoorBlock) state.getBlock()).useInGrid(ship.gridContext(), state, local, player(s),
				new BlockHitResult(Vec3.atCenterOf(local), Direction.NORTH, local, false));
		});
		context.waitTicks(5);
		log(server, "phase à bord après 5 ticks : " + server.computeOnServer(PressureClientGameTest::shipDoorPhase));
		Shots.take(context, "pressure_09_vaisseau_porte_en_mouvement");
		context.waitTicks(10);
		int phase = server.computeOnServer(PressureClientGameTest::shipDoorPhase);
		if (phase != SlidingDoorBlock.OPEN_PHASE) {
			throw new AssertionError("Porte de bord non ouverte : phase " + phase);
		}
		Shots.take(context, "pressure_10_vaisseau_porte_ouverte");
	}

	/**
	 * Porte de hangar de 4 × 3 dans un mur d'armure : fermée, en cours d'ouverture (clic), ouverte (rideau levé, caisson sur la
	 * rangée du haut) ; le joueur la franchit à pied (aucune collision sous le caisson).
	 */
	private static void hangarDoor(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("spacecraft ship delete nearest");
		server.runCommand("fill 90 " + FLOOR_Y + " 10 97 -56 10 spacecraft:light_armor_block");
		server.runCommand("fill " + HANGAR_X + " " + FLOOR_Y + " 10 " + (HANGAR_X + 3) + " " + (FLOOR_Y + 2) + " 10 spacecraft:hangar_door[facing=south]");
		server.runCommand("tp @a 93.5 " + FLOOR_Y + " 6.5 0 5");
		context.waitTicks(25);
		world.getConnection().waitForChunksRender();
		boolean housing = server.computeOnServer(s -> s.overworld().getBlockState(new BlockPos(HANGAR_X, FLOOR_Y + 2, 10)).getValue(HangarDoorBlock.HOUSING));
		if (!housing) {
			throw new AssertionError("Caisson absent de la rangée du haut de la porte de hangar");
		}
		Shots.take(context, "pressure_13_hangar_fermee");
		BlockPos clicked = new BlockPos(HANGAR_X + 1, FLOOR_Y + 1, 10);
		lookAt(context, Vec3.atCenterOf(clicked));
		context.waitTicks(2);
		context.getInput().pressKey(options -> options.keyUse);
		context.waitTicks(PressureSettings.hangarDoorPhaseTicks + 4);
		Shots.take(context, "pressure_14_hangar_en_mouvement");
		context.waitTicks(3 * PressureSettings.hangarDoorPhaseTicks);
		int phase = server.computeOnServer(s -> s.overworld().getBlockState(clicked).getValue(SlidingDoorBlock.PHASE));
		if (phase != SlidingDoorBlock.OPEN_PHASE) {
			throw new AssertionError("Porte de hangar non ouverte au clic : phase " + phase);
		}
		context.runOnClient(minecraft -> {
			minecraft.player.setYRot(0.0F);
			minecraft.player.setXRot(-5.0F);
		});
		context.waitTicks(5);
		Shots.take(context, "pressure_15_hangar_ouverte");
		double before = context.computeOnClient(minecraft -> minecraft.player.getZ());
		context.getInput().holdKey(options -> options.keyUp);
		context.waitTicks(40);
		context.getInput().releaseKey(options -> options.keyUp);
		context.waitTicks(5);
		double after = context.computeOnClient(minecraft -> minecraft.player.getZ());
		log(server, String.format(Locale.ROOT, "traversée de la porte de hangar : z %.2f -> %.2f", before, after));
		if (after < 11.5) {
			throw new AssertionError("Le joueur n'a pas franchi la porte de hangar ouverte : z " + before + " → " + after);
		}
		context.runOnClient(minecraft -> {
			minecraft.player.setYRot(180.0F);
			minecraft.player.setXRot(5.0F);
		});
		context.waitTicks(5);
		Shots.take(context, "pressure_16_hangar_franchie");
	}

	/**
	 * Dans l'espace (P7 étapes 7 et 8, branchées sur P5) : la bouche remplit la salle depuis un vrai réservoir d'oxygène ;
	 * casque rouvert (J), on respire l'air de la pièce sans dégât, et le HUD de combinaison montre « Environnement : Vide »
	 * puis « Pièce pressurisée 100 % ». Plafond percé (barreaux : l'air passe, pas le joueur) : la pièce fuit, le souffle
	 * pousse le joueur vers la brèche (étape 9), le casque se ferme seul, alerte « pièce dépressurisée ».
	 */
	private static void spaceRoom(ClientGameTestContext context, TestServerContext server) {
		server.runCommand("spacecraft space @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() == SpaceDimensions.SPACE, 600);
		context.waitTicks(20);
		// En apesanteur, au-dessus de l'astéroïde de départ (aucun astéroïde aléatoire à moins de 56 blocs de son centre) : le
		// joueur flotte là où la salle se construit autour de lui ; « hollow » vide l'intérieur.
		String in = "execute in spacecraft:space run ";
		server.runCommand(in + "tp @a 22.5 91 22.5 180 5");
		context.waitTicks(20);
		server.runCommand(in + "fill 20 90 20 24 94 24 spacecraft:light_armor_block hollow");
		server.runCommand(in + "fill 21 91 20 23 93 20 minecraft:glass");
		server.runCommand(in + "setblock 22 91 24 spacecraft:air_vent[facing=north]");
		server.runCommand(in + "setblock 22 91 25 spacecraft:oxygen_tank[facing=north]");
		server.runCommand(in + "setblock 23 91 25 spacecraft:battery[orientation=north_up]");
		server.runCommand(in + "tp @a 22.5 91 22.5 180 5");
		context.waitTicks(3);
		server.runOnServer(s -> {
			ServerLevel space = s.getLevel(SpaceDimensions.SPACE);
			((BatteryBlockEntity) space.getBlockEntity(SPACE_BATTERY)).setStored(BlockDefinitions.BATTERY.capacityMWh());
			((GasTankBlockEntity) space.getBlockEntity(SPACE_VENT_TANK)).setGasAmount(GasType.OXYGEN, BlockDefinitions.OXYGEN_TANK.capacityLitres());
		});
		for (int i = 0; i < 40 && !spaceRoomFull(server); i++) {
			context.waitTicks(10);
		}
		if (!spaceRoomFull(server)) {
			throw new AssertionError("Salle de l'espace non pressurisée : " + server.computeOnServer(s -> spaceRoom(s)));
		}
		if (!server.computeOnServer(s -> SuitService.runtime(player(s)).has(SuitState.HELMET_CLOSED))) {
			throw new AssertionError("Casque ouvert à l'arrivée dans l'espace");
		}
		float health = context.computeOnClient(minecraft -> minecraft.player.getHealth());
		context.getInput().pressKey(ModKeyMappings.HELMET);
		context.waitTicks(40);
		boolean breathing = server.computeOnServer(s -> {
			byte status = SuitService.runtime(player(s)).status();
			return !SuitService.runtime(player(s)).has(SuitState.HELMET_CLOSED) && (status & SuitState.BREATHABLE) != 0
				&& (status & SuitState.ASPHYXIA) == 0;
		});
		RoomAirStatus status = context.computeOnClient(minecraft -> minecraft.player.getAttached(ModAttachments.ROOM_AIR));
		if (!breathing || status == null || status.airKind() != RoomAir.Kind.SEALED || status.percent() != 100 || status.has(RoomAirStatus.BREATHABLE)) {
			throw new AssertionError("Respiration casque ouvert dans la salle : " + breathing + ", " + status);
		}
		if (context.computeOnClient(minecraft -> minecraft.player.getHealth()) < health) {
			throw new AssertionError("Dégâts casque ouvert dans la salle pressurisée");
		}
		Shots.take(context, "pressure_11_espace_salle_casque_ouvert");

		double feetBefore = context.computeOnClient(minecraft -> minecraft.player.getY());
		context.runOnClient(minecraft -> minecraft.player.setXRot(-80.0F));
		server.runCommand(in + "setblock 22 94 22 minecraft:iron_bars");
		context.waitTicks(8);
		Shots.take(context, "pressure_17_espace_souffle");
		context.waitTicks(22);
		double feetAfter = context.computeOnClient(minecraft -> minecraft.player.getY());
		log(server, String.format(Locale.ROOT, "souffle dans la salle de l'espace : pieds y %.3f -> %.3f", feetBefore, feetAfter));
		if (feetAfter - feetBefore < 0.3) {
			throw new AssertionError(String.format(Locale.ROOT, "Joueur non poussé vers la brèche du plafond : y %.3f → %.3f", feetBefore, feetAfter));
		}
		context.runOnClient(minecraft -> minecraft.player.setXRot(5.0F));
		Room leaking = server.computeOnServer(s -> spaceRoom(s));
		boolean closed = server.computeOnServer(s -> SuitService.runtime(player(s)).has(SuitState.HELMET_CLOSED));
		boolean predicted = context.computeOnClient(minecraft -> ClientSuit.has(minecraft.player, SuitState.HELMET_CLOSED));
		if (leaking == null || leaking.status() != RoomStatus.LEAKING || !closed || !predicted) {
			throw new AssertionError("Brèche : pièce " + leaking + ", casque serveur " + closed + ", client " + predicted);
		}
		SuitAlerts.Alert alert = context.computeOnClient(minecraft -> SuitAlerts.current(minecraft.player));
		if (alert != SuitAlerts.Alert.ROOM_DEPRESSURIZED) {
			throw new AssertionError("Alerte attendue ROOM_DEPRESSURIZED, affichée " + alert);
		}
		context.waitFor(minecraft -> {
			long millis = Util.getMillis();
			return (millis / 250L) % 2L == 0L && millis % 250L < 90L;
		}, 100);
		Shots.take(context, "pressure_12_espace_breche_alerte");
		server.runCommand("spacecraft space return @a");
		context.waitFor(minecraft -> minecraft.level != null && minecraft.level.dimension() != SpaceDimensions.SPACE, 600);
		context.waitTicks(20);
	}

	private static @Nullable Room spaceRoom(MinecraftServer server) {
		return PressureService.world(server.getLevel(SpaceDimensions.SPACE)).roomAt(SPACE_ROOM_CENTER);
	}

	private static boolean spaceRoomFull(TestServerContext server) {
		return server.computeOnServer(s -> {
			Room room = spaceRoom(s);
			return room != null && room.status() == RoomStatus.SEALED && room.oxygen() >= room.capacity() - 1.0e-6;
		});
	}

	// --- Outils -------------------------------------------------------------------------------------

	private static int shipDoorPhase(MinecraftServer server) {
		ShipEntity ship = ship(server);
		return ship.getBlockState(shipDoor(ship)).getValue(SlidingDoorBlock.PHASE);
	}

	/** Bloc du bas de la porte de bord (position locale). */
	private static BlockPos shipDoor(ShipEntity ship) {
		BlockPos[] found = new BlockPos[1];
		ship.getStorage().forEachBlock((x, y, z, state) -> {
			if (state.getBlock() instanceof SlidingDoorBlock && (found[0] == null || y < found[0].getY())) {
				found[0] = new BlockPos(x, y, z);
			}
		});
		if (found[0] == null) {
			throw new AssertionError("Aucune porte à bord");
		}
		return found[0];
	}

	private static @Nullable Room worldRoom(MinecraftServer server, BlockPos cell) {
		return PressureService.world(server.overworld()).computeNow(cell.asLong(), server.overworld().getGameTime());
	}

	private static ShipEntity ship(MinecraftServer server) {
		return ShipManager.get(server.overworld()).ships().iterator().next();
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static void lookAt(ClientGameTestContext context, Vec3 target) {
		context.runOnClient(minecraft -> {
			Vec3 direction = target.subtract(minecraft.player.getEyePosition());
			minecraft.player.setYRot(AttachFrames.yawOf(direction));
			minecraft.player.setXRot(AttachFrames.pitchOf(direction));
		});
	}

	private static void log(TestServerContext server, String message) {
		server.runOnServer(s -> SpaceCraft.LOGGER.info("[PressureClientTest] {}", message));
	}

	private static String pos(BlockPos pos) {
		return String.format(Locale.ROOT, "%d %d %d", pos.getX(), pos.getY(), pos.getZ());
	}
}
