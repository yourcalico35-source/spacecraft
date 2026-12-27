package com.spacecraft.test;

import com.mojang.authlib.GameProfile;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.network.payload.ShipLocalMovePayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.AttachSettings;
import com.spacecraft.ship.attach.HullPath;
import com.spacecraft.ship.attach.SafeArrival;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.NameAndId;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;

/**
 * Suffocation d'un joueur dans les blocs de son vaisseau (docs/SUFFOCATION_DESIGN.md) : un joueur honnête, simulé par
 * {@link AboardClientSim}, finit toujours à une place libre et sans blessure, ou peut se dégager seul. Chaque cause a son scénario,
 * avec le contrôle des déplacements actif (serveur) et coupé (équivalent du solo).
 */
public class SuffocationGameTests {
	private static final String CHECKED = TopologyTests.NO_GRAVITY;
	private static final String UNCHECKED = "spacecraft-test:hull_guard_unchecked";
	/** Sans gravité, ni pour le joueur ni pour les vaisseaux, comme dans l'espace ; puis air irrespirable. */
	private static final String WEIGHTLESS = "spacecraft-test:station_gravity";
	private static final String AIRLESS = "spacecraft-test:unbreathable_air";
	/** Coin de la pièce dans la zone de test : la dalle du monde est en y = 0, la coque flotte au-dessus. */
	private static final BlockPos ORIGIN = new BlockPos(4, 3, 4);
	/** Milieu de la pièce, et place contre ses murs du coin (0, 0), pieds locaux. */
	private static final Vec3 MIDDLE = new Vec3(3.5, 1.0, 3.5);
	private static final Vec3 CORNER = new Vec3(1.35, 1.0, 1.35);
	/** Dehors, au sol, loin de la coque. */
	private static final Vec3 AWAY = new Vec3(1.0, 1.0, 1.0);
	/** Moment de la téléportation de retour, et du verdict. */
	private static final int BACK = 45;
	/** Ticks entre la déconnexion et le retour. */
	private static final int ABSENCE = 20;
	private static final int VERDICT = BACK + 80;

	/** Vaisseau, joueur, client simulé et place enregistrée d'un scénario. */
	private static final class Scene {
		final GameTestHelper helper;
		ShipEntity ship;
		ServerPlayer player;
		AboardClientSim client;
		Vec3 home = Vec3.ZERO;
		/** Vie et ticks d'écrasement relevés au moment jugé. */
		float health;
		int crushTicks;
		/** Le vaisseau reste éveillé (vol stationnaire) au lieu de se garer. */
		boolean awake;
		/** Sans gravité : le client flotte. */
		boolean weightless;

		Scene(GameTestHelper helper) {
			this.helper = helper;
		}

		void removePlayer() {
			player.disconnect();
			helper.getLevel().getServer().getPlayerList().remove(player);
		}

		void remove() {
			if (player != null) {
				removePlayer();
			}
			if (ship != null) {
				ship.discard();
			}
		}

		/** Change le mode d'un joueur qui part en créatif ({@link TestPlayers.Probe}) ; les autres restent en survie. */
		void switchMode(GameType mode) {
			if (player instanceof TestPlayers.Probe probe) {
				probe.switchMode(mode);
			}
		}

		void mark() {
			health = player.getHealth();
			crushTicks = ServerShipAttachments.session(player).hullCrushTicks;
		}

		/** Déplace le vaisseau de {@code shift} et le tourne de {@code turn} autour du milieu de la pièce. */
		void move(Vec3 shift, Quaterniondc turn) {
			ShipTransform pose = ship.getTransform();
			Vec3 pivot = pose.toWorld(new Vec3(3.5, 2.0, 3.5));
			Quaterniond rotation = new Quaterniond(turn).mul(pose.rotation());
			Vector3d arm = rotation.transform(new Vector3d(3.5, 2.0, 3.5).sub(pose.centerOfMass()));
			ship.setPose(new Vector3d(pivot.x + shift.x, pivot.y + shift.y, pivot.z + shift.z).sub(arm), rotation);
		}

		void tick() {
			if (awake && ship != null && !ship.isRemoved()) {
				ship.wakeUp();
			}
			if (client != null) {
				client.weightless = weightless;
				client.tick();
			}
		}

		String state() {
			ShipAttachment attachment = ShipAttachable.of(player);
			ServerShipAttachments.Session session = ServerShipAttachments.session(player);
			return String.format(Locale.ROOT, "vie %.1f (avant %.1f), écrasé %d ticks, attaché %s, monde %s, dans la pièce %s, revendications %d (perdues %d), %s",
				player.getHealth(), health, session.hullCrushTicks - crushTicks, attachment == null ? "non" : attachment.feet.toString(),
				player.position().subtract(helper.absoluteVec(Vec3.ZERO)), inside(), client == null ? 0 : client.claims,
				client == null ? 0 : client.rejections, ship.isParked() ? "garé" : ship.isAsleep() ? "endormi" : "éveillé");
		}

		/** L'œil est-il dans le volume de la pièce ? */
		boolean inside() {
			Vec3 eye = ship.getTransform().toLocal(player.getEyePosition());
			return eye.x > 1.0 && eye.x < 6.0 && eye.z > 1.0 && eye.z < 6.0 && eye.y > 1.0 && eye.y < 3.0;
		}

		/** Libre : à bord, sa boîte locale ; sinon, sa boîte monde hors des blocs du monde et de tous les vaisseaux. */
		boolean free() {
			ShipAttachment attachment = ShipAttachable.of(player);
			if (attachment != null) {
				ShipEntity carrier = ShipManager.get(player.level()).byId(attachment.shipId);
				return carrier != null && ShipLocalCollider.isFree(carrier.getStorage(), AttachFrames.localBox(player, attachment.feet).deflate(1.0E-4));
			}
			for (ShipEntity other : ShipManager.get(player.level()).intersecting(player.getBoundingBox())) {
				if (HullPath.overlaps(other.getStorage(), other.getTransform(), player.getBoundingBox(), AttachSettings.contactSlack)) {
					return false;
				}
			}
			return helper.getLevel().noBlockCollision(null, player.getBoundingBox().deflate(1.0E-4));
		}

		void assertSafe(String label) {
			helper.assertTrue(player.isAlive(), label + " : mort ; " + state());
			helper.assertTrue(free(), label + " : dans un bloc ; " + state());
			helper.assertTrue(player.getHealth() >= health, label + " : blessé ; " + state());
			helper.assertValueEqual(ServerShipAttachments.session(player).hullCrushTicks - crushTicks, 0, label + " : ticks d'écrasement");
		}

		void assertAboard(String label) {
			assertSafe(label);
			ShipAttachment attachment = ShipAttachable.of(player);
			helper.assertTrue(attachment != null && attachment.shipId == ship.getId() && inside(), label + " : pas à bord ; " + state());
		}

		/** Sauf, et jamais dans la pièce fermée. */
		void assertOutside(String label) {
			assertSafe(label);
			helper.assertTrue(!inside() && !ShipAttachable.isAttached(player), label + " : entré dans la pièce ; " + state());
		}
	}

	// --- Montage --------------------------------------------------------------------------------

	/** Pièce fermée de 7 × 4 × 7, intérieur de 5 × 2 × 5 : le plafond est à 20 cm de la tête. */
	private static ShipBlockStorage room() {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(6, 3, 6), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(1, 1, 1), new BlockPos(5, 2, 5), Blocks.AIR.defaultBlockState());
		return storage;
	}

	private static Scene scene(GameTestHelper helper) {
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(15, 0, 15))) {
			helper.setBlock(pos, Blocks.STONE);
		}
		Scene scene = new Scene(helper);
		scene.ship = TopologyTests.spawn(helper, room(), ORIGIN);
		scene.player = ShipAttachGameTests.survivalPlayer(helper);
		helper.onEachTick(scene::tick);
		return scene;
	}

	/** Reconnexion comme vanilla ({@code PrepareSpawnTask}) : le joueur relu de sa sauvegarde (position, ancre, vie) avant d'être placé. */
	@SuppressWarnings("removal")
	private static ServerPlayer returning(GameTestHelper helper, UUID id) {
		ServerLevel level = helper.getLevel();
		CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(id, "test-mock-survival"), false);
		ServerPlayer player = new ServerPlayer(level.getServer(), level, cookie.gameProfile(), cookie.clientInformation()) {
			@Override
			public GameType gameMode() {
				return GameType.SURVIVAL;
			}
		};
		CompoundTag saved = level.getServer().getPlayerList().loadPlayerData(new NameAndId(cookie.gameProfile())).orElse(null);
		helper.assertTrue(saved != null, "montage : joueur sauvegardé");
		player.load(TagValueInput.create(ProblemReporter.DISCARDING, level.getServer().registryAccess(), saved));
		Connection connection = new Connection(PacketFlow.SERVERBOUND);
		new EmbeddedChannel(connection);
		level.getServer().getPlayerList().placeNewPlayer(connection, player, cookie);
		player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
		player.setGameMode(GameType.SURVIVAL);
		return player;
	}

	private static void board(Scene scene, Vec3 feet) {
		scene.helper.assertTrue(ServerShipAttachments.serverAttach(scene.player, scene.ship, feet, 0.0F, 0.0F), "montage : attache");
		scene.client = new AboardClientSim(scene.helper, scene.player, 3.0);
	}

	private static void teleport(Scene scene, Vec3 to) {
		scene.player.teleportTo(scene.helper.getLevel(), to.x, to.y, to.z, Set.of(), 0.0F, 0.0F, false);
	}

	private static void verdict(Scene scene, int tick, Runnable check) {
		scene.helper.runAfterDelay(tick, () -> {
			try {
				check.run();
			} finally {
				scene.remove();
			}
			scene.helper.succeed();
		});
	}

	/**
	 * Le joueur enregistre sa place debout à bord ({@code feet} locaux), part, le vaisseau change ({@code change}), puis une
	 * téléportation à la position exacte enregistrée le ramène, comme un {@code /home}.
	 */
	private static Scene home(GameTestHelper helper, Vec3 feet, boolean awake, Consumer<Scene> change, Consumer<Scene> check) {
		return home(scene(helper), feet, awake, change, check);
	}

	private static Scene home(Scene scene, Vec3 feet, boolean awake, Consumer<Scene> change, Consumer<Scene> check) {
		GameTestHelper helper = scene.helper;
		scene.awake = awake;
		helper.runAfterDelay(5, () -> board(scene, feet));
		helper.runAfterDelay(15, () -> {
			helper.assertTrue(ShipAttachable.isAttached(scene.player), "montage : à bord ; " + scene.state());
			scene.home = scene.player.position();
			scene.switchMode(GameType.CREATIVE);
			teleport(scene, helper.absoluteVec(AWAY));
		});
		helper.runAfterDelay(25, () -> change.accept(scene));
		helper.runAfterDelay(BACK, () -> {
			helper.assertTrue(!ShipAttachable.isAttached(scene.player) && scene.free(), "montage : dehors ; " + scene.state());
			scene.mark();
			scene.switchMode(GameType.SURVIVAL);
			teleport(scene, scene.home);
		});
		verdict(scene, VERDICT, () -> check.accept(scene));
		return scene;
	}

	private static Quaterniond yaw(double degrees) {
		return new Quaterniond().rotationY(Math.toRadians(degrees));
	}

	private static Quaterniond roll(double degrees) {
		return new Quaterniond().rotationZ(Math.toRadians(degrees));
	}

	private static Consumer<Scene> moved(double x, double y, double z) {
		return scene -> scene.move(new Vec3(x, y, z), new Quaterniond());
	}

	private static Consumer<Scene> turned(Quaterniondc rotation) {
		return scene -> scene.move(Vec3.ZERO, rotation);
	}

	// --- Cause 1 : téléportation vers une place enregistrée à bord ------------------------------

	/** Vaisseau immobile : le témoin. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void homeAboardAStillShip(GameTestHelper helper) {
		home(helper, MIDDLE, false, scene -> {
		}, scene -> scene.assertAboard("immobile"));
	}

	/** Vaisseau remonté de 5 cm : le plancher recoupe les pieds. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void homeAboardAShipRaisedALittle(GameTestHelper helper) {
		home(helper, MIDDLE, false, moved(0.0, 0.05, 0.0), scene -> scene.assertAboard("remonté de 5 cm"));
	}

	@GameTest(environment = UNCHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void homeAboardAShipRaisedALittleUnchecked(GameTestHelper helper) {
		home(helper, MIDDLE, false, moved(0.0, 0.05, 0.0), scene -> scene.assertAboard("remonté de 5 cm, solo"));
	}

	/** Le même, en vol stationnaire (éveillé). */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void homeAboardAHoveringShipRaisedALittle(GameTestHelper helper) {
		home(helper, MIDDLE, true, moved(0.0, 0.05, 0.0), scene -> scene.assertAboard("remonté de 5 cm, éveillé"));
	}

	/** Vaisseau descendu de 30 cm : le plafond recoupe la tête. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void homeAboardALoweredShip(GameTestHelper helper) {
		home(helper, MIDDLE, false, moved(0.0, -0.3, 0.0), scene -> scene.assertAboard("descendu de 30 cm"));
	}

	@GameTest(environment = UNCHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void homeAboardALoweredShipUnchecked(GameTestHelper helper) {
		home(helper, MIDDLE, false, moved(0.0, -0.3, 0.0), scene -> scene.assertAboard("descendu de 30 cm, solo"));
	}

	/** Vaisseau remonté de 80 cm : les jambes dans le plancher. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void homeAboardAShipRaisedByAlmostABlock(GameTestHelper helper) {
		home(helper, MIDDLE, false, moved(0.0, 0.8, 0.0), scene -> scene.assertAboard("remonté de 80 cm"));
	}

	/** Vaisseau tourné de 30 degrés sur place, joueur dans un coin de la pièce : le mur le recoupe. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void homeAboardATurnedShip(GameTestHelper helper) {
		home(helper, CORNER, false, turned(yaw(30.0)), scene -> scene.assertSafe("tourné"));
	}

	@GameTest(environment = UNCHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void homeAboardATurnedShipUnchecked(GameTestHelper helper) {
		home(helper, CORNER, false, turned(yaw(30.0)), scene -> scene.assertSafe("tourné, solo"));
	}

	/** Vaisseau penché de 20 degrés depuis, garé puis éveillé. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void homeAboardATiltedShip(GameTestHelper helper) {
		home(helper, MIDDLE, false, turned(roll(20.0)), scene -> scene.assertAboard("penché"));
	}

	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void homeAboardAHoveringTiltedShip(GameTestHelper helper) {
		home(helper, MIDDLE, true, turned(roll(20.0)), scene -> scene.assertAboard("penché, éveillé"));
	}

	@GameTest(environment = UNCHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void homeAboardAHoveringTiltedShipUnchecked(GameTestHelper helper) {
		home(helper, MIDDLE, true, turned(roll(20.0)), scene -> scene.assertAboard("penché, éveillé, solo"));
	}

	/**
	 * Parti en créatif, revenu en survie dans le tick de la téléportation : le garde des coques, sans contrôle d'un créatif, avait gardé la
	 * place qu'il quittait, exactement celle où il revient, et prenait ce retour pour une correction de position.
	 */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void homeAfterACreativeTrip(GameTestHelper helper) {
		Scene scene = scene(helper);
		scene.removePlayer();
		scene.player = TestPlayers.probe(helper, GameType.SURVIVAL, BlockPos.containing(AWAY), TestPlayers.uniqueName("creatif"), false);
		home(scene, MIDDLE, false, turned(roll(20.0)), back -> back.assertAboard("parti en créatif"));
	}

	/** Vaisseau parti de trois blocs de côté : son mur est sur la place enregistrée. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void homeInTheWallOfAShiftedShip(GameTestHelper helper) {
		home(helper, MIDDLE, false, moved(3.0, 0.0, 0.0), scene -> scene.assertSafe("décalé de trois blocs"));
	}

	/** Vaisseau pas encore chargé à l'arrivée : il apparaît sur le joueur peu après, remonté de 5 cm. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void homeBeforeTheShipIsLoaded(GameTestHelper helper) {
		homeBeforeTheShipIsLoaded(helper, "chargé après");
	}

	@GameTest(environment = UNCHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void homeBeforeTheShipIsLoadedUnchecked(GameTestHelper helper) {
		homeBeforeTheShipIsLoaded(helper, "chargé après, solo");
	}

	private static void homeBeforeTheShipIsLoaded(GameTestHelper helper, String label) {
		Scene scene = home(helper, MIDDLE, false, gone -> gone.ship.discard(), arrived -> arrived.assertAboard(label));
		helper.runAfterDelay(BACK + 2, () -> {
			scene.ship = TopologyTests.spawn(helper, room(), ORIGIN);
			scene.move(new Vec3(0.0, 0.05, 0.0), new Quaterniond());
		});
	}

	// --- Cause 2 : connexion ----------------------------------------------------------------------

	/**
	 * Le joueur se déconnecte à bord sans être attaché (détaché juste avant : aucune ancre), le vaisseau change, il revient à sa
	 * position sauvegardée.
	 */
	private static void reconnected(GameTestHelper helper, String label, boolean attached, Consumer<Scene> change) {
		reconnected(helper, label, attached, change, scene -> scene.assertAboard(label));
	}

	private static void reconnected(GameTestHelper helper, String label, boolean attached, Consumer<Scene> change, Consumer<Scene> check) {
		Scene scene = scene(helper);
		helper.runAfterDelay(5, () -> board(scene, MIDDLE));
		helper.runAfterDelay(20, () -> {
			helper.assertTrue(ShipAttachable.isAttached(scene.player), "montage : à bord ; " + scene.state());
			if (!attached) {
				ServerShipAttachments.forceDetach(scene.player, ServerShipAttachments.Reason.OBSTRUCTED, true);
			}
			UUID id = scene.player.getUUID();
			Vec3 left = scene.player.position();
			scene.client = null;
			scene.removePlayer();
			change.accept(scene);
			// Absent assez longtemps pour que le mouvement du vaisseau soit sorti de la vue de son client.
			helper.runAfterDelay(ABSENCE, () -> {
				scene.player = returning(helper, id);
				helper.assertTrue(scene.player.position().distanceTo(left) < 1.0, "montage : position sauvegardée " + left + ", au retour "
					+ scene.player.position());
				scene.client = new AboardClientSim(helper, scene.player, 3.0);
				scene.mark();
			});
		});
		verdict(scene, 100 + ABSENCE, () -> check.accept(scene));
	}

	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 150)
	public void reconnectedAttachedAboardARaisedShip(GameTestHelper helper) {
		reconnected(helper, "reconnecté, attaché, remonté", true, moved(0.0, 0.05, 0.0));
	}

	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 150)
	public void reconnectedDetachedAboardARaisedShip(GameTestHelper helper) {
		reconnected(helper, "reconnecté, détaché, remonté", false, moved(0.0, 0.05, 0.0));
	}

	@GameTest(environment = UNCHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 150)
	public void reconnectedDetachedAboardARaisedShipUnchecked(GameTestHelper helper) {
		reconnected(helper, "reconnecté, détaché, remonté, solo", false, moved(0.0, 0.05, 0.0));
	}

	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 150)
	public void reconnectedDetachedAboardALoweredShip(GameTestHelper helper) {
		reconnected(helper, "reconnecté, détaché, descendu", false, moved(0.0, -0.3, 0.0));
	}

	// --- Cause 4 : perte d'attache ----------------------------------------------------------------

	/** Détaché par le serveur à bord d'un vaisseau penché : le corps droit dans le monde recoupe la coque. */
	private static void detached(GameTestHelper helper, String label, double degrees, boolean awake) {
		Scene scene = scene(helper);
		scene.awake = awake;
		helper.runAfterDelay(2, () -> scene.move(Vec3.ZERO, roll(degrees)));
		helper.runAfterDelay(5, () -> board(scene, MIDDLE));
		helper.runAfterDelay(20, () -> {
			helper.assertTrue(ShipAttachable.isAttached(scene.player), "montage : à bord ; " + scene.state());
			scene.mark();
			ServerShipAttachments.forceDetach(scene.player, ServerShipAttachments.Reason.OBSTRUCTED, true);
		});
		verdict(scene, 90, () -> scene.assertAboard(label));
	}

	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 120)
	public void detachedAboardAHoveringTiltedShip(GameTestHelper helper) {
		detached(helper, "détaché, penché, éveillé", 20.0, true);
	}

	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 120)
	public void detachedAboardAParkedTiltedShip(GameTestHelper helper) {
		detached(helper, "détaché, penché, garé", 20.0, false);
	}

	@GameTest(environment = UNCHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 120)
	public void detachedAboardAHoveringTiltedShipUnchecked(GameTestHelper helper) {
		detached(helper, "détaché, penché, éveillé, solo", 20.0, true);
	}

	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 120)
	public void detachedAboardAFlatHoveringShip(GameTestHelper helper) {
		detached(helper, "détaché, à plat, éveillé", 0.0, true);
	}

	// --- Cause 1, suite : autre monde, vaisseau d'un inconnu ---------------------------------------

	/** Retour depuis une autre dimension, vaisseau remonté de 5 cm. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void homeFromAnotherDimension(GameTestHelper helper) {
		Scene scene = home(helper, MIDDLE, false, moved(0.0, 0.05, 0.0), arrived -> arrived.assertAboard("depuis le Nether"));
		helper.runAfterDelay(BACK - 10, () -> {
			ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
			scene.player.teleportTo(nether, 0.5, 200.0, 0.5, Set.of(), 0.0F, 0.0F, false);
			scene.client = null;
			ShipAttachGameTests.acceptTeleport(scene.player);
		});
		helper.runAfterDelay(BACK, () -> scene.client = new AboardClientSim(helper, scene.player, 3.0));
	}

	/** Vaisseau verrouillé d'un inconnu, remonté de 5 cm : le joueur finit dehors, jamais dans la pièce fermée. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void homeAboardAStrangersShipEndsOutside(GameTestHelper helper) {
		home(helper, MIDDLE, false, scene -> {
			scene.ship.setOwner(UUID.randomUUID(), "Inconnu");
			scene.move(new Vec3(0.0, 0.05, 0.0), new Quaterniond());
		}, scene -> scene.assertOutside("vaisseau d'un inconnu"));
	}

	// --- Cause 2, suite : place occupée, départ assis -------------------------------------------------

	/** La place de l'ancre est occupée par un bloc posé pendant l'absence du joueur. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 330)
	public void reconnectedWhereABlockWasBuilt(GameTestHelper helper) {
		Scene scene = scene(helper);
		helper.runAfterDelay(5, () -> board(scene, MIDDLE));
		helper.runAfterDelay(20, () -> {
			UUID id = scene.player.getUUID();
			scene.client = null;
			scene.removePlayer();
			scene.ship.setBlockState(new BlockPos(3, 1, 3), TopologyTests.armor());
			scene.ship.setBlockState(new BlockPos(3, 2, 3), TopologyTests.armor());
			scene.player = returning(helper, id);
			scene.client = new AboardClientSim(helper, scene.player, 3.0);
			scene.mark();
		});
		verdict(scene, 300, () -> scene.assertAboard("place occupée"));
	}

	/** Le pilote se déconnecte assis ; le vaisseau change pendant son absence. */
	private static void leftSeated(GameTestHelper helper, String label, Consumer<Scene> change) {
		Scene scene = scene(helper);
		BlockPos seat = new BlockPos(3, 1, 3);
		helper.runAfterDelay(3, () -> scene.ship.setBlockState(seat, ModBlocks.PILOT_SEAT.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH)));
		helper.runAfterDelay(6, () -> helper.assertTrue(scene.ship.trySeat(scene.player, seat) == InteractionResult.SUCCESS, "montage : assis"));
		helper.runAfterDelay(20, () -> {
			helper.assertTrue(scene.player.isPassenger(), "montage : assis");
			UUID id = scene.player.getUUID();
			scene.removePlayer();
			change.accept(scene);
			scene.player = returning(helper, id);
			scene.client = new AboardClientSim(helper, scene.player, 3.0);
			scene.mark();
		});
		verdict(scene, 100, () -> scene.assertAboard(label));
	}

	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 130)
	public void leftSeatedAndTheShipRose(GameTestHelper helper) {
		leftSeated(helper, "parti assis, remonté", moved(0.0, 0.05, 0.0));
	}

	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 130)
	public void leftSeatedAndTheShipTilted(GameTestHelper helper) {
		leftSeated(helper, "parti assis, penché", turned(roll(20.0)));
	}

	// --- Cause 4, suite : porté contre la roche --------------------------------------------------------

	/**
	 * Vaisseau retourné, son plafond à un centimètre de la roche : le corps du joueur tient dans la pièce, mais sa boîte droite dans le
	 * monde dépasse sous la coque. {@code drive} : ce qui l'amène contre un nouveau bloc.
	 */
	private static void upsideDownOverRock(GameTestHelper helper, String label, Consumer<Scene> drive) {
		overRock(helper, label, 180.0, 0.01, drive);
	}

	/** Vaisseau tourné de {@code degrees} sur le flanc, remonté de {@code up}, au-dessus de deux couches de roche. */
	private static void overRock(GameTestHelper helper, String label, double degrees, double up, Consumer<Scene> drive) {
		Scene scene = scene(helper);
		helper.runAfterDelay(2, () -> {
			for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(0, 1, 0), new BlockPos(15, 2, 15))) {
				helper.setBlock(pos, Blocks.STONE);
			}
			scene.move(new Vec3(0.0, up, 0.0), roll(degrees));
		});
		helper.runAfterDelay(5, () -> board(scene, MIDDLE));
		helper.runAfterDelay(15, () -> {
			helper.assertTrue(ShipAttachable.isAttached(scene.player), "montage : à bord ; " + scene.state());
			scene.mark();
			drive.accept(scene);
		});
		verdict(scene, 90, () -> scene.assertAboard(label));
	}

	/** Le joueur marche dans la pièce. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 120)
	public void walkingUpsideDownOverRock(GameTestHelper helper) {
		upsideDownOverRock(helper, "marche à l'envers contre la roche", scene -> scene.client.walk = new Vec3(0.05, 0.0, 0.0));
	}

	/** Le vaisseau glisse au ras de la roche. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 120)
	public void carriedUpsideDownOverRock(GameTestHelper helper) {
		upsideDownOverRock(helper, "porté à l'envers au ras de la roche", scene -> scene.ship.setVelocity(new Vector3d(0.5, 0.0, 0.0)));
	}

	// --- Cause 5 : bloc sur le corps du joueur ------------------------------------------------------------

	/** Des blocs apparaissent sur un joueur attaché (construction, porte), puis il est détaché. */
	private static void builtOver(GameTestHelper helper, String label, boolean detach, Consumer<Scene> build) {
		Scene scene = scene(helper);
		helper.runAfterDelay(5, () -> board(scene, MIDDLE));
		helper.runAfterDelay(15, () -> {
			scene.mark();
			build.accept(scene);
		});
		if (detach) {
			helper.runAfterDelay(50, () -> ServerShipAttachments.forceDetach(scene.player, ServerShipAttachments.Reason.TOO_MANY_CORRECTIONS, true));
		}
		helper.runAfterDelay(80, () -> scene.client.walk = new Vec3(0.1, 0.0, 0.0));
		verdict(scene, 120, () -> scene.assertAboard(label));
	}

	private static void pillar(Scene scene) {
		scene.ship.setBlockState(new BlockPos(3, 1, 3), TopologyTests.armor());
		scene.ship.setBlockState(new BlockPos(3, 2, 3), TopologyTests.armor());
	}

	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 150)
	public void blocksBuiltOnAnAttachedPlayer(GameTestHelper helper) {
		builtOver(helper, "blocs posés, attaché", false, SuffocationGameTests::pillar);
	}

	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 150)
	public void blocksBuiltOnAPlayerThenDetached(GameTestHelper helper) {
		builtOver(helper, "blocs posés puis détaché", true, SuffocationGameTests::pillar);
	}

	/** Deux tubes convoyeurs posés de part et d'autre : leurs bras poussent à travers le joueur. */
	private static void tubes(Scene scene) {
		for (int z = 1; z <= 5; z++) {
			scene.ship.setBlockState(new BlockPos(3, 1, z), ModBlocks.CONVEYOR_TUBE.defaultBlockState());
		}
	}

	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 150)
	public void tubesBuiltOnAnAttachedPlayer(GameTestHelper helper) {
		builtOver(helper, "tubes posés, attaché", false, SuffocationGameTests::tubes);
	}

	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 150)
	public void tubesBuiltOnAPlayerThenDetached(GameTestHelper helper) {
		builtOver(helper, "tubes posés puis détaché", true, SuffocationGameTests::tubes);
	}

	/** Vaisseau couché sur le flanc, son mur bas au ras de la roche : le joueur marche dans la pièce. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 120)
	public void walkingOnItsSideOverRock(GameTestHelper helper) {
		overRock(helper, "marche sur le flanc contre la roche", 90.0, 1.01, scene -> scene.client.walk = new Vec3(0.0, 0.0, 0.05));
	}

	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 120)
	public void carriedOnItsSideOverRock(GameTestHelper helper) {
		overRock(helper, "porté sur le flanc au ras de la roche", 90.0, 1.01, scene -> scene.ship.setVelocity(new Vector3d(0.0, 0.0, 0.5)));
	}

	/**
	 * Vaisseau minier penché dans sa galerie : la roche touche presque la coque. Le corps du joueur, dans l'angle bas de la pièce, tient à
	 * bord ; sa boîte droite dépasse de la coque.
	 */
	private static void inATunnel(GameTestHelper helper, String label, double degrees, Consumer<Scene> drive, Consumer<Scene> check) {
		Scene scene = scene(helper);
		helper.runAfterDelay(2, () -> {
			scene.move(new Vec3(0.0, 2.0, 0.0), roll(degrees));
			ShipTransform pose = scene.ship.getTransform();
			for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(0, 1, 2), new BlockPos(15, 12, 13))) {
				if (HullPath.overlaps(scene.ship.getStorage(), pose, new AABB(helper.absolutePos(pos)), 0.0)
					|| inside(pose, helper.absoluteVec(Vec3.atCenterOf(pos)))) {
					continue;
				}
				helper.setBlock(pos, Blocks.STONE);
			}
		});
		helper.runAfterDelay(5, () -> board(scene, new Vec3(5.65, 1.0, 3.5)));
		helper.runAfterDelay(15, () -> {
			helper.assertTrue(ShipAttachable.isAttached(scene.player), "montage : à bord ; " + scene.state());
			scene.mark();
			drive.accept(scene);
		});
		verdict(scene, 110, () -> check.accept(scene));
	}

	private static boolean inside(ShipTransform pose, Vec3 world) {
		Vec3 local = pose.toLocal(world);
		return local.x > 0.0 && local.x < 7.0 && local.y > 0.0 && local.y < 4.0 && local.z > 0.0 && local.z < 7.0;
	}

	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 140)
	public void walkingAboardATiltedMinerInItsTunnel(GameTestHelper helper) {
		inATunnel(helper, "marche dans un mineur penché", -40.0, scene -> scene.client.walk = new Vec3(0.0, 0.0, 0.05),
			scene -> scene.assertAboard("marche dans un mineur penché"));
	}

	/** Détaché là (correction, sommeil…) : la roche empêche la revendication du client. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 140)
	public void detachedAboardATiltedMinerInItsTunnel(GameTestHelper helper) {
		inATunnel(helper, "détaché dans un mineur penché", -40.0, scene -> ServerShipAttachments.forceDetach(scene.player,
			ServerShipAttachments.Reason.TOO_MANY_CORRECTIONS, true), scene -> scene.assertAboard("détaché dans un mineur penché"));
	}

	/** Reconnexion au même endroit : la restauration ne doit pas laisser le joueur dans la coque. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 140)
	public void reconnectedAboardATiltedMinerInItsTunnel(GameTestHelper helper) {
		inATunnel(helper, "reconnecté dans un mineur penché", -40.0, SuffocationGameTests::reconnect,
			scene -> scene.assertAboard("reconnecté dans un mineur penché"));
	}

	private static void reconnect(Scene scene) {
		UUID id = scene.player.getUUID();
		scene.client = null;
		scene.removePlayer();
		scene.player = returning(scene.helper, id);
		scene.client = new AboardClientSim(scene.helper, scene.player, 3.0);
		scene.mark();
	}

	/** Le plancher a disparu pendant l'absence : restauration refusée, vaisseau penché ; le joueur ne reste pas dans la coque. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 150)
	public void reconnectedWhereTheFloorIsGone(GameTestHelper helper) {
		reconnected(helper, "plancher retiré", true, scene -> {
			scene.move(Vec3.ZERO, roll(20.0));
			scene.ship.setBlockState(new BlockPos(3, 0, 3), Blocks.AIR.defaultBlockState());
		}, scene -> scene.assertSafe("plancher retiré"));
	}

	/** Déplacé d'un demi-bloc par un autre mod (sans téléportation) à bord d'un vaisseau penché. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 120)
	public void nudgedAboardATiltedShip(GameTestHelper helper) {
		Scene scene = scene(helper);
		helper.runAfterDelay(2, () -> scene.move(Vec3.ZERO, roll(20.0)));
		helper.runAfterDelay(5, () -> board(scene, MIDDLE));
		helper.runAfterDelay(20, () -> {
			scene.mark();
			Vec3 to = scene.player.position().add(0.0, 0.0, 1.5);
			scene.player.setPos(to.x, to.y, to.z);
		});
		verdict(scene, 90, () -> scene.assertAboard("déplacé par un autre mod"));
	}

	/** Un inconnu, à bord d'un vaisseau verrouillé, y est détaché : il y reste, il y était. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 120)
	public void strangerDetachedAboardStaysAboard(GameTestHelper helper) {
		Scene scene = scene(helper);
		helper.runAfterDelay(2, () -> {
			scene.ship.setOwner(UUID.randomUUID(), "Inconnu");
			scene.move(Vec3.ZERO, roll(20.0));
		});
		helper.runAfterDelay(5, () -> board(scene, MIDDLE));
		helper.runAfterDelay(20, () -> {
			scene.mark();
			ServerShipAttachments.forceDetach(scene.player, ServerShipAttachments.Reason.TOO_MANY_CORRECTIONS, true);
		});
		verdict(scene, 90, () -> scene.assertAboard("inconnu détaché à bord"));
	}

	// --- Cause 1, suite : latence ------------------------------------------------------------------------

	/** Vaisseau remonté de 5 cm, client à 300 ms : téléportations confirmées et vaisseaux vus six ticks en retard. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void homeAboardAShipRaisedALittleWithLatency(GameTestHelper helper) {
		Scene scene = home(helper, MIDDLE, false, moved(0.0, 0.05, 0.0), arrived -> arrived.assertAboard("remonté de 5 cm, 300 ms"));
		helper.runAfterDelay(BACK - 5, () -> {
			scene.client = new AboardClientSim(helper, scene.player, 6.0);
			scene.client.confirmDelay = 6;
		});
	}

	// --- Cause 6 : scission -----------------------------------------------------------------------------------

	/**
	 * La pièce se détache d'une masse plus lourde, le joueur debout dedans, appuyé contre un mur (moins que le jeu de contact dans le mur,
	 * que ses pas admettent) : il reste à bord du morceau.
	 */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 120)
	public void roomSplitOffWithAPlayerAgainstItsWall(GameTestHelper helper) {
		Scene scene = scene(helper);
		scene.ship.discard();
		ShipBlockStorage storage = room();
		storage.setBlockState(new BlockPos(3, 4, 3), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(0, 5, 0), new BlockPos(6, 9, 6), TopologyTests.armor());
		scene.ship = TopologyTests.spawn(helper, storage, ORIGIN);
		helper.runAfterDelay(5, () -> board(scene, new Vec3(1.3, 1.0, 3.5)));
		ShipEntity whole = scene.ship;
		helper.runAfterDelay(15, () -> {
			ShipAttachable.of(scene.player).feet = new Vec3(1.2995, 1.0, 3.5);
			scene.mark();
			whole.setBlockState(new BlockPos(3, 4, 3), Blocks.AIR.defaultBlockState());
		});
		helper.runAfterDelay(40, () -> {
			for (ShipEntity ship : ShipManager.get(helper.getLevel()).intersecting(new AABB(helper.absolutePos(ORIGIN)).inflate(3.0))) {
				if (ship != whole) {
					scene.ship = ship;
				}
			}
			helper.assertTrue(scene.ship != whole, "montage : pas de scission");
		});
		verdict(scene, 90, () -> {
			try {
				scene.assertAboard("pièce détachée, contre un mur");
			} finally {
				whole.discard();
			}
		});
	}

	/** Ancre enfoncée de moins que le jeu de contact dans un mur : la place vaut encore à la reconnexion. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 330)
	public void reconnectedAgainstAWall(GameTestHelper helper) {
		Scene scene = scene(helper);
		helper.runAfterDelay(5, () -> board(scene, new Vec3(1.3, 1.0, 3.5)));
		helper.runAfterDelay(20, () -> {
			scene.client = null;
			ShipAttachable.of(scene.player).feet = new Vec3(1.2995, 1.0, 3.5);
		});
		helper.runAfterDelay(22, () -> {
			helper.assertTrue(ShipAttachable.isAttached(scene.player), "montage : à bord ; " + scene.state());
			reconnect(scene);
		});
		helper.runAfterDelay(60, () -> helper.assertTrue(ShipAttachable.isAttached(scene.player), "contre un mur : pas rendu à bord ; " + scene.state()));
		verdict(scene, 300, () -> scene.assertAboard("reconnecté contre un mur"));
	}

	// --- Formes partielles : tubes ----------------------------------------------------------------------------

	/** Pièce traversée par deux lignes de tubes, au sol (z = 2) et à hauteur de tête (z = 4). */
	private static Scene tubeRoom(GameTestHelper helper, String label, Vec3 feet, Consumer<Scene> drive) {
		Scene scene = scene(helper);
		helper.runAfterDelay(2, () -> {
			for (int x = 1; x <= 5; x++) {
				scene.ship.setBlockState(new BlockPos(x, 1, 2), ModBlocks.CONVEYOR_TUBE.defaultBlockState());
				scene.ship.setBlockState(new BlockPos(x, 2, 4), ModBlocks.CONVEYOR_TUBE.defaultBlockState());
			}
		});
		helper.runAfterDelay(30, () -> {
			board(scene, feet);
			scene.mark();
			drive.accept(scene);
		});
		verdict(scene, 160, () -> scene.assertAboard(label));
		return scene;
	}

	/** À pied : frôle la ligne basse, bute contre elle, puis la longe. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 190)
	public void walkingAgainstTubes(GameTestHelper helper) {
		Scene scene = tubeRoom(helper, "à pied contre des tubes", new Vec3(1.35, 1.0, 3.3), walker -> walker.client.walk = new Vec3(0.05, 0.0, -0.1));
		helper.runAfterDelay(100, () -> scene.client.walk = new Vec3(-0.05, 0.0, 0.1));
	}

	/** En apesanteur : passe entre les deux lignes, les heurte, puis retombe sur la ligne basse. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 190)
	public void floatingBetweenTubes(GameTestHelper helper) {
		Scene scene = tubeRoom(helper, "en apesanteur entre des tubes", new Vec3(1.35, 1.1, 3.2), flyer -> {
			flyer.client.weightless = true;
			flyer.client.walk = new Vec3(0.08, 0.0, 0.03);
		});
		helper.runAfterDelay(70, () -> scene.client.walk = new Vec3(-0.08, 0.0, -0.06));
		helper.runAfterDelay(110, () -> scene.client.weightless = false);
	}

	/** Détaché contre la ligne basse, vaisseau penché : sa boîte droite recoupe les tubes. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 190)
	public void detachedAgainstTubesAboardATiltedShip(GameTestHelper helper) {
		Scene scene = tubeRoom(helper, "détaché contre des tubes, penché", new Vec3(3.5, 1.0, 3.2), still -> {
		});
		helper.runAfterDelay(20, () -> scene.move(Vec3.ZERO, new Quaterniond().rotationX(Math.toRadians(-25.0))));
		helper.runAfterDelay(50, () -> ServerShipAttachments.forceDetach(scene.player, ServerShipAttachments.Reason.TOO_MANY_CORRECTIONS, true));
	}

	// --- Vrai écrasement --------------------------------------------------------------------------------------------

	/**
	 * Règle de l'utilisateur gardée : un vaisseau qui se pose sur un joueur l'écrase, même téléporté là peu avant ; il n'est ni sorti ni
	 * monté à bord.
	 */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 120)
	public void aShipLandingAfterATeleportStillCrushes(GameTestHelper helper) {
		Scene scene = scene(helper);
		double ground = helper.absoluteVec(new Vec3(0.0, 1.0, 0.0)).y;
		Vec3 under = helper.absoluteVec(new Vec3(7.5, 1.0, 7.5));
		helper.runAfterDelay(10, () -> {
			teleport(scene, under);
			ShipAttachGameTests.acceptTeleport(scene.player);
			scene.mark();
		});
		helper.runAfterDelay(20, () -> scene.ship.setVelocity(new Vector3d(0.0, -4.0, 0.0)));
		boolean[] landed = {false};
		helper.onEachTick(() -> {
			double bottom = scene.ship.isRemoved() ? Double.MAX_VALUE : scene.ship.getTransform().toWorld(Vec3.ZERO).y;
			if (!landed[0] && bottom <= ground + 0.2 + 1.0E-6) {
				landed[0] = true;
				scene.ship.setVelocity(new Vector3d());
				scene.ship.setPose(new Vector3d(scene.ship.getTransform().position()).add(0.0, ground - bottom, 0.0), scene.ship.getTransform().rotation());
			}
		});
		verdict(scene, 90, () -> {
			helper.assertTrue(landed[0], "montage : pas posé ; " + scene.state());
			helper.assertTrue(scene.player.getHealth() < scene.health && !ShipAttachable.isAttached(scene.player), "pas écrasé ; " + scene.state());
			helper.assertTrue(scene.player.position().distanceTo(under) < 0.1, "écrasé, déplacé ; " + scene.state());
		});
	}

	// --- Sécurité et journal ------------------------------------------------------------------------------------------

	/** Une mort par étouffement laisse une ligne de journal : vaisseau, bloc, raison du garde, ce qui l'a amené là. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 120)
	public void aDeathInAHullIsLogged(GameTestHelper helper) {
		Scene scene = scene(helper);
		double ground = helper.absoluteVec(new Vec3(0.0, 1.0, 0.0)).y;
		int ship = scene.ship.getId();
		String[] line = {null};
		helper.runAfterDelay(10, () -> {
			teleport(scene, helper.absoluteVec(new Vec3(7.5, 1.0, 7.5)));
			ShipAttachGameTests.acceptTeleport(scene.player);
			scene.player.setHealth(1.0F);
		});
		helper.runAfterDelay(20, () -> scene.ship.setVelocity(new Vector3d(0.0, -4.0, 0.0)));
		helper.onEachTick(() -> {
			double bottom = scene.ship.isRemoved() ? Double.MAX_VALUE : scene.ship.getTransform().toWorld(Vec3.ZERO).y;
			if (bottom <= ground + 0.2 + 1.0E-6 && bottom > ground + 1.0E-6) {
				scene.ship.setVelocity(new Vector3d());
				scene.ship.setPose(new Vector3d(scene.ship.getTransform().position()).add(0.0, ground - bottom, 0.0), scene.ship.getTransform().rotation());
			}
			String last = SafeArrival.lastDeath();
			if (last != null && last.contains("écrasé par le vaisseau " + ship + ",")) {
				line[0] = last;
			}
		});
		verdict(scene, 90, () -> {
			helper.assertTrue(!scene.player.isAlive(), "montage : pas mort ; " + scene.state());
			helper.assertTrue(line[0] != null, "pas de ligne de journal, dernière : " + SafeArrival.lastDeath());
			for (String part : new String[] {"non attaché", "spacecraft:light_armor_block en ", "vaisseau arrivé sur lui", "téléportation il y a "}) {
				helper.assertTrue(line[0].contains(part), "« " + part + " » absent : " + line[0]);
			}
		});
	}

	/** Place le vaisseau pour que son point local {@code local} soit au point {@code at} de la zone de test, à l'orientation donnée. */
	private static void put(Scene scene, Vec3 local, Vec3 at, Quaterniondc rotation) {
		Vec3 world = scene.helper.absoluteVec(at);
		Vector3d arm = rotation.transform(new Vector3d(local.x, local.y, local.z).sub(scene.ship.getTransform().centerOfMass()), new Vector3d());
		scene.ship.setPose(new Vector3d(world.x, world.y, world.z).sub(arm), rotation);
	}

	/**
	 * Plaque dressée, le joueur debout dessus, son corps à l'horizontale vers les x croissants, au ras du sol : sa boîte droite entre dans le
	 * sol. {@code feet} : place de ses pieds dans la zone de test. Client muet.
	 */
	private static Scene lyingOnAPlate(GameTestHelper helper, Vec3 feet) {
		Scene scene = scene(helper);
		scene.ship.discard();
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		scene.ship = TopologyTests.spawn(helper, storage, new BlockPos(4, 8, 4));
		Vec3 local = new Vec3(4.45, 1.0, 2.5);
		helper.runAfterDelay(4, () -> put(scene, local, feet, roll(-90.0)));
		helper.runAfterDelay(6, () -> {
			helper.assertTrue(ServerShipAttachments.serverAttach(scene.player, scene.ship, local, 0.0F, 0.0F), "montage : attache");
			ShipAttachable.of(scene.player).onGround = true;
			helper.assertTrue(ShipAttachable.of(scene.player).wedged, "montage : boîte droite hors du sol ; " + scene.state());
			scene.mark();
		});
		return scene;
	}

	private static void assertFreeOfWorld(Scene scene, String label) {
		scene.helper.assertTrue(scene.helper.getLevel().noBlockCollision(null, scene.player.getBoundingBox().deflate(AttachSettings.contactSlack)),
			label + " : dans un bloc du monde ; " + scene.state());
	}

	/** Lancé tête la première contre un mur d'un bloc, d'un tick à l'autre au-delà : arrêté devant, jamais posé derrière. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 60)
	public void lyingPlayerThrownAtAWallStaysBeforeIt(GameTestHelper helper) {
		Scene scene = lyingOnAPlate(helper, new Vec3(8.9, 1.55, 7.5));
		helper.runAfterDelay(8, () -> {
			for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(12, 1, 0), new BlockPos(12, 8, 15))) {
				helper.setBlock(pos, Blocks.STONE);
			}
		});
		double wall = helper.absoluteVec(new Vec3(12.0, 0.0, 0.0)).x;
		boolean[] thrown = {false};
		helper.runAfterDelay(12, () -> {
			helper.assertTrue(ShipAttachable.isAttached(scene.player) && scene.player.getEyePosition().x < wall, "montage : devant le mur ; " + scene.state());
			put(scene, new Vec3(4.45, 1.0, 2.5), new Vec3(11.9, 1.55, 7.5), roll(-90.0));
			thrown[0] = true;
		});
		helper.onEachTick(() -> {
			if (thrown[0] && !scene.player.hasDisconnected()) {
				helper.assertTrue(scene.player.getEyePosition().x < wall, "passé derrière le mur ; " + scene.state());
			}
		});
		verdict(scene, 30, () -> {
			helper.assertTrue(!ShipAttachable.isAttached(scene.player), "encore à bord ; " + scene.state());
			assertFreeOfWorld(scene, "arrêté devant le mur");
		});
	}

	/**
	 * Debout sur un pont qui passe sous un mur, un panneau derrière lui ; d'un tick à l'autre, sa place à bord est entièrement derrière le
	 * mur. Arrêté devant, puis serré contre le mur par le panneau : jamais rendu à cette place, qu'il n'a jamais atteinte.
	 */
	private static void pushedAgainstAWall(GameTestHelper helper, boolean silent) {
		Scene scene = scene(helper);
		scene.ship.discard();
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(8, 0, 4), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(0, 1, 0), new BlockPos(0, 3, 4), TopologyTests.armor());
		scene.ship = TopologyTests.spawn(helper, storage, new BlockPos(5, 2, 5));
		put(scene, Vec3.ZERO, new Vec3(6.5, 1.0, 5.0), new Quaterniond());
		for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(10, 2, 0), new BlockPos(10, 8, 15))) {
			helper.setBlock(pos, Blocks.STONE);
		}
		double wall = helper.absoluteVec(new Vec3(10.0, 0.0, 0.0)).x;
		helper.runAfterDelay(5, () -> {
			board(scene, new Vec3(3.0, 1.0, 2.5));
			if (silent) {
				scene.client = null;
			}
		});
		boolean[] thrown = {false};
		helper.runAfterDelay(12, () -> {
			helper.assertTrue(ShipAttachable.isAttached(scene.player) && scene.player.getEyePosition().x < wall, "montage : devant le mur ; " + scene.state());
			put(scene, Vec3.ZERO, new Vec3(8.7, 1.0, 5.0), new Quaterniond());
			thrown[0] = true;
		});
		helper.onEachTick(() -> {
			if (thrown[0] && !scene.player.hasDisconnected()) {
				helper.assertTrue(scene.player.getEyePosition().x < wall, "passé derrière le mur ; " + scene.state());
			}
		});
		verdict(scene, 60, () -> helper.assertTrue(ServerShipAttachments.session(scene.player).lastForcedReason == ServerShipAttachments.Reason.OBSTRUCTED,
			"montage : pas arrêté par le mur ; " + scene.state()));
	}

	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 90)
	public void pushedAgainstAWallByItsOwnShip(GameTestHelper helper) {
		pushedAgainstAWall(helper, false);
	}

	/** Le même, client muet : aucune téléportation confirmée. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 90)
	public void pushedAgainstAWallSilently(GameTestHelper helper) {
		pushedAgainstAWall(helper, true);
	}

	/** Le vaisseau disparaît sous un joueur dont la boîte droite entrait dans le sol : posé debout dessus, jamais dedans. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 60)
	public void shipGoneUnderALyingPlayer(GameTestHelper helper) {
		Scene scene = lyingOnAPlate(helper, new Vec3(8.9, 1.55, 7.5));
		Vec3[] eye = {null};
		helper.runAfterDelay(10, () -> {
			helper.assertTrue(ShipAttachable.of(scene.player).wedged, "montage : boîte droite hors du sol ; " + scene.state());
			eye[0] = scene.player.getEyePosition();
			scene.ship.discard();
		});
		helper.runAfterDelay(12, () -> {
			helper.assertTrue(!ShipAttachable.isAttached(scene.player), "montage : encore à bord ; " + scene.state());
			assertFreeOfWorld(scene, "vaisseau disparu");
			helper.assertTrue(scene.player.getBoundingBox().inflate(0.1).contains(eye[0]), "vaisseau disparu : posé loin de son œil ; " + scene.state());
		});
		verdict(scene, 30, () -> assertFreeOfWorld(scene, "vaisseau disparu, ensuite"));
	}

	/** Le vaisseau est désassemblé sous un joueur dont la boîte droite entrait dans le sol : debout dessus, son œil au même endroit. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 60)
	public void shipDisassembledUnderALyingPlayer(GameTestHelper helper) {
		Scene scene = lyingOnAPlate(helper, new Vec3(8.9, 1.55, 7.5));
		helper.runAfterDelay(10, () -> {
			Vec3 eye = scene.player.getEyePosition();
			ShipOperationResult result = ShipDisassembler.disassemble(scene.ship);
			helper.assertTrue(result.success(), "montage : " + result.message().getString());
			assertFreeOfWorld(scene, "désassemblé");
			helper.assertTrue(scene.player.getBoundingBox().contains(eye), "désassemblé : posé loin de son œil ; " + scene.state());
		});
		verdict(scene, 30, () -> assertFreeOfWorld(scene, "désassemblé, ensuite"));
	}

	/** Le même, dans un passage d'un bloc de haut où il ne tient pas debout : il gêne le désassemblage, rien ne change. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 60)
	public void noDisassemblyWithAPlayerInACrawlSpace(GameTestHelper helper) {
		for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(8, 2, 4), new BlockPos(14, 3, 11))) {
			helper.setBlock(pos, Blocks.STONE);
		}
		Scene scene = lyingOnAPlate(helper, new Vec3(6.9, 1.5, 7.5));
		helper.runAfterDelay(10, () -> {
			Vec3 before = scene.player.position();
			helper.assertTrue(!ShipDisassembler.disassemble(scene.ship).success(), "désassemblé ; " + scene.state());
			helper.assertTrue(!scene.ship.isRemoved() && ShipAttachable.isAttached(scene.player) && scene.player.position().equals(before),
				"refusé, mais le joueur a bougé ; " + scene.state());
			scene.ship.discard();
		});
		verdict(scene, 30, () -> assertFreeOfWorld(scene, "désassemblage refusé, vaisseau disparu"));
	}

	/**
	 * Engagé dans un passage d'un bloc de haut, le joueur quitte le vaisseau : allongé dans le passage, son œil au même endroit, jamais dans
	 * son sol ni son plafond. {@code byItself} : il part de lui-même, donc là où son client s'est posé ({@code TerrainBody#uprightPlace}) :
	 * debout au bord du passage. Cette place touche encore son corps : libres tous les deux, aucune paroi ne les sépare.
	 */
	private static void leavingInACrawlSpace(GameTestHelper helper, String label, boolean byItself, Consumer<Scene> leave) {
		for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(8, 2, 4), new BlockPos(14, 3, 11))) {
			helper.setBlock(pos, Blocks.STONE);
		}
		Scene scene = lyingOnAPlate(helper, new Vec3(6.9, 1.5, 7.5));
		helper.runAfterDelay(10, () -> {
			Vec3 eye = scene.player.getEyePosition();
			AABB body = AttachFrames.localBox(scene.player, ShipAttachable.of(scene.player).feet);
			int teleports = ServerShipAttachments.session(scene.player).teleports;
			leave.accept(scene);
			helper.assertTrue(!ShipAttachable.isAttached(scene.player), label + " : encore à bord ; " + scene.state());
			assertFreeOfWorld(scene, label);
			AABB box = scene.player.getBoundingBox();
			// Vaisseau couché de 90° : la boîte ramenée à bord est exacte.
			helper.assertTrue(byItself ? scene.ship.getTransform().toLocalAabb(box).intersects(body) : box.contains(eye),
				label + " : posé loin de son " + (byItself ? "corps" : "œil") + " ; " + scene.state());
			helper.assertTrue(!byItself || ServerShipAttachments.session(scene.player).teleports == teleports, label + " : client corrigé ; " + scene.state());
		});
		verdict(scene, 30, () -> assertFreeOfWorld(scene, label + ", ensuite"));
	}

	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 60)
	public void detachedInACrawlSpace(GameTestHelper helper) {
		leavingInACrawlSpace(helper, "détaché dans un passage bas", false,
			scene -> ServerShipAttachments.forceDetach(scene.player, ServerShipAttachments.Reason.TOO_MANY_CORRECTIONS, true));
	}

	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 60)
	public void leavingByItselfInACrawlSpace(GameTestHelper helper) {
		leavingInACrawlSpace(helper, "parti de lui-même dans un passage bas", true, scene -> {
			ServerShipAttachments.Session session = ServerShipAttachments.session(scene.player);
			ServerShipAttachments.onLocalMove(scene.player, new ShipLocalMovePayload(session.lastClientSeq() + 1, session.serverSeq(), -1,
				helper.getLevel().getGameTime(), ShipAttachable.of(scene.player).feet, Vec3.ZERO, 0.0F, 0.0F, 0));
		});
	}

	/** Téléporté sur place (fruit de chorus sans destination). */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 60)
	public void teleportedInPlaceInACrawlSpace(GameTestHelper helper) {
		leavingInACrawlSpace(helper, "téléporté sur place dans un passage bas", false, scene -> teleport(scene, scene.player.position()));
	}

	/** Une téléportation d'à peine quelques centimètres (descente de monture) sous un vaisseau qui l'écrase n'en sort pas. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 120)
	public void aSmallTeleportUnderALandedShipStillCrushes(GameTestHelper helper) {
		Scene scene = scene(helper);
		double ground = helper.absoluteVec(new Vec3(0.0, 1.0, 0.0)).y;
		Vec3 under = helper.absoluteVec(new Vec3(7.5, 1.0, 7.5));
		helper.runAfterDelay(10, () -> {
			teleport(scene, under);
			ShipAttachGameTests.acceptTeleport(scene.player);
			scene.mark();
		});
		helper.runAfterDelay(20, () -> scene.ship.setVelocity(new Vector3d(0.0, -4.0, 0.0)));
		helper.onEachTick(() -> {
			double bottom = scene.ship.isRemoved() ? Double.MAX_VALUE : scene.ship.getTransform().toWorld(Vec3.ZERO).y;
			if (bottom <= ground + 0.2 + 1.0E-6 && bottom > ground + 1.0E-6) {
				scene.ship.setVelocity(new Vector3d());
				scene.ship.setPose(new Vector3d(scene.ship.getTransform().position()).add(0.0, ground - bottom, 0.0), scene.ship.getTransform().rotation());
			}
		});
		int[] crushed = {0};
		helper.runAfterDelay(50, () -> {
			crushed[0] = ServerShipAttachments.session(scene.player).hullCrushTicks;
			helper.assertTrue(crushed[0] > 0, "montage : pas écrasé ; " + scene.state());
			teleport(scene, under.add(0.1, 0.0, 0.0));
			ShipAttachGameTests.acceptTeleport(scene.player);
		});
		verdict(scene, 90, () -> {
			helper.assertTrue(ServerShipAttachments.session(scene.player).hullCrushTicks > crushed[0] + 20, "plus écrasé ; " + scene.state());
			helper.assertTrue(!ShipAttachable.isAttached(scene.player) && scene.player.position().distanceTo(under) < 0.3, "sorti ; " + scene.state());
		});
	}

	/** Vaisseau verrouillé d'un inconnu, garé au ras du sol : la sortie la plus courte est bouchée, la téléportation est annulée. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void homeAboardAStrangersGroundedShipIsUndone(GameTestHelper helper) {
		home(helper, MIDDLE, false, scene -> {
			for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(3, 1, 3), new BlockPos(12, 2, 12))) {
				helper.setBlock(pos, Blocks.STONE);
			}
			scene.ship.setOwner(UUID.randomUUID(), "Inconnu");
			scene.move(new Vec3(0.0, 0.05, 0.0), new Quaterniond());
		}, scene -> {
			scene.assertOutside("vaisseau d'un inconnu, au sol");
			helper.assertTrue(scene.player.position().distanceTo(helper.absoluteVec(AWAY)) < 1.0, "pas revenu d'où il venait ; " + scene.state());
		});
	}

	/** Le vaisseau d'un inconnu en plein ciel : rien sous ses côtés, la téléportation est annulée plutôt que de lâcher le joueur dans le vide. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void homeAboardAStrangersHighShipIsUndone(GameTestHelper helper) {
		Scene scene = home(helper, MIDDLE, false, there -> {
			there.ship.setOwner(UUID.randomUUID(), "Inconnu");
			there.move(new Vec3(0.0, 0.05, 0.0), new Quaterniond());
		}, there -> {
			there.assertOutside("vaisseau d'un inconnu, en plein ciel");
			helper.assertTrue(there.player.position().distanceTo(helper.absoluteVec(AWAY)) < 1.0, "pas revenu d'où il venait ; " + there.state());
		});
		helper.runAfterDelay(2, () -> scene.move(new Vec3(0.0, 24.0, 0.0), new Quaterniond()));
	}

	// --- Relecture : téléportations d'un joueur déjà écrasé, places dangereuses ----------------------------------------

	/** Le vaisseau descend et se pose, son dessous à {@code bottom} (hauteur dans la zone de test). */
	private static void land(Scene scene, double bottom) {
		GameTestHelper helper = scene.helper;
		double ground = helper.absoluteVec(new Vec3(0.0, bottom, 0.0)).y;
		helper.runAfterDelay(20, () -> scene.ship.setVelocity(new Vector3d(0.0, -4.0, 0.0)));
		helper.onEachTick(() -> {
			double at = scene.ship.isRemoved() ? Double.MAX_VALUE : scene.ship.getTransform().toWorld(Vec3.ZERO).y;
			if (at <= ground + 0.2 + 1.0E-6 && at > ground + 1.0E-6) {
				scene.ship.setVelocity(new Vector3d());
				scene.ship.setPose(new Vector3d(scene.ship.getTransform().position()).add(0.0, ground - at, 0.0), scene.ship.getTransform().rotation());
			}
		});
	}

	/**
	 * Écrasé {@code ticks} ticks sous son vaisseau posé, en {@code under}, le joueur se téléporte à la place qu'il avait notée à bord : le
	 * vaisseau s'est posé 5 cm plus haut qu'alors.
	 */
	private static void homeAboardTheShipOnHim(GameTestHelper helper, Vec3 under, int ticks, String label) {
		Scene scene = scene(helper);
		helper.runAfterDelay(10, () -> {
			teleport(scene, helper.absoluteVec(under));
			ShipAttachGameTests.acceptTeleport(scene.player);
			scene.mark();
		});
		land(scene, 1.05);
		boolean[] home = {false};
		helper.onEachTick(() -> {
			if (!home[0] && ServerShipAttachments.session(scene.player).hullCrushTicks >= ticks) {
				home[0] = true;
				teleport(scene, helper.absoluteVec(new Vec3(7.5, 2.0, 7.5)));
				scene.client = new AboardClientSim(helper, scene.player, 3.0);
				scene.mark();
			}
		});
		verdict(scene, 125, () -> {
			helper.assertTrue(home[0], "montage : pas écrasé ; " + scene.state());
			scene.assertAboard(label);
		});
	}

	/** Le réflexe d'un joueur coincé sous son vaisseau : {@code /home} à bord. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 150)
	public void homeAboardTheShipThatCrushesHim(GameTestHelper helper) {
		homeAboardTheShipOnHim(helper, new Vec3(4.8, 1.0, 4.8), 20, "coincé sous un coin");
	}

	/** De même alors que le vaisseau vient de se poser : son client le voit encore descendre. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 150)
	public void homeAboardTheShipThatJustLandedOnHim(GameTestHelper helper) {
		homeAboardTheShipOnHim(helper, new Vec3(4.8, 1.0, 4.8), 3, "coincé à l'instant");
	}

	@GameTest(environment = UNCHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 150)
	public void homeAboardTheShipThatCrushesHimUnchecked(GameTestHelper helper) {
		homeAboardTheShipOnHim(helper, new Vec3(4.8, 1.0, 4.8), 20, "coincé sous un coin, solo");
	}

	/** Petit vaisseau : la place notée est juste au-dessus de l'endroit où il est coincé. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 150)
	public void homeAboardTheSmallShipThatCrushesHim(GameTestHelper helper) {
		homeAboardTheShipOnHim(helper, new Vec3(7.5, 1.0, 7.5), 20, "coincé juste dessous");
	}

	/** Une téléportation au loin et une autre qui le ramène, avant la fin du tick : il n'est jamais parti, le vaisseau l'écrase toujours. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 120)
	public void aRoundTripUnderALandedShipStillCrushes(GameTestHelper helper) {
		Scene scene = scene(helper);
		Vec3 under = helper.absoluteVec(new Vec3(4.8, 1.0, 4.8));
		helper.runAfterDelay(10, () -> {
			teleport(scene, under);
			ShipAttachGameTests.acceptTeleport(scene.player);
			scene.mark();
		});
		land(scene, 1.0);
		int[] crushed = {0};
		helper.runAfterDelay(50, () -> {
			crushed[0] = ServerShipAttachments.session(scene.player).hullCrushTicks;
			helper.assertTrue(crushed[0] > 0, "montage : pas écrasé ; " + scene.state());
			teleport(scene, helper.absoluteVec(new Vec3(14.0, 1.0, 14.0)));
			teleport(scene, under);
			ShipAttachGameTests.acceptTeleport(scene.player);
		});
		verdict(scene, 90, () -> {
			helper.assertTrue(ServerShipAttachments.session(scene.player).hullCrushTicks > crushed[0] + 20, "plus écrasé ; " + scene.state());
			helper.assertTrue(!ShipAttachable.isAttached(scene.player) && scene.player.position().distanceTo(under) < 0.1, "sorti ; " + scene.state());
		});
	}

	/** Vaisseau d'un inconnu au-dessus de la hauteur de construction, sans départ connu : il y a une sortie, dehors. */
	@GameTest(environment = WEIGHTLESS, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void homeAboardAStrangersShipAboveTheWorld(GameTestHelper helper) {
		Scene scene = home(helper, MIDDLE, false, there -> {
			there.ship.setOwner(UUID.randomUUID(), "Inconnu");
			there.move(new Vec3(0.0, 0.05, 0.0), new Quaterniond());
		}, there -> {
			there.assertOutside("vaisseau d'un inconnu, au-dessus du monde");
			helper.assertTrue(there.player.getY() > helper.getLevel().getMaxY() && there.player.position().distanceTo(there.home) < 5.0,
				"pas dehors, à côté ; " + there.state());
		});
		scene.weightless = true;
		double up = helper.getLevel().getMaxY() + 20.0 - helper.absoluteVec(Vec3.ZERO).y;
		helper.runAfterDelay(2, () -> scene.move(new Vec3(0.0, up, 0.0), new Quaterniond()));
		helper.runAfterDelay(BACK - 10, () -> {
			ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
			scene.player.teleportTo(nether, 0.5, 200.0, 0.5, Set.of(), 0.0F, 0.0F, false);
			scene.client = null;
			ShipAttachGameTests.acceptTeleport(scene.player);
		});
		helper.runAfterDelay(BACK, () -> scene.client = new AboardClientSim(helper, scene.player, 3.0));
	}

	/**
	 * Sans contrôle des déplacements (partie solo), une dalle du monde sous la coque : la sortie la plus courte la traverserait. La
	 * téléportation est annulée.
	 */
	@GameTest(environment = UNCHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void neverOutThroughTheWorldUnchecked(GameTestHelper helper) {
		home(helper, MIDDLE, false, scene -> {
			for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(6, 3, 6), new BlockPos(8, 3, 8))) {
				helper.setBlock(pos, Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP));
			}
			scene.ship.setOwner(UUID.randomUUID(), "Inconnu");
			scene.move(new Vec3(0.0, 0.05, 0.0), new Quaterniond());
		}, scene -> {
			scene.assertOutside("dalle sous la coque, solo");
			helper.assertTrue(scene.player.position().distanceTo(helper.absoluteVec(AWAY)) < 1.0, "sorti au travers d'une dalle ; " + scene.state());
		});
	}

	/** Vaisseau d'un inconnu en plein ciel, rejoint depuis le milieu des airs : {@code later} après l'arrivée, puis verdict à {@code tick}. */
	private static void homeFromMidAir(GameTestHelper helper, String label, int tick, Runnable later) {
		Vec3 air = helper.absoluteVec(new Vec3(1.5, 14.0, 1.5));
		Scene scene = scene(helper);
		helper.runAfterDelay(2, () -> {
			scene.move(new Vec3(0.0, 24.0, 0.0), new Quaterniond());
			scene.ship.setOwner(UUID.randomUUID(), "Inconnu");
		});
		Vec3 inside = helper.absoluteVec(new Vec3(7.5, 27.95, 7.5));
		helper.runAfterDelay(20, () -> {
			teleport(scene, air);
			scene.mark();
			teleport(scene, inside);
			scene.client = new AboardClientSim(helper, scene.player, 3.0);
		});
		helper.runAfterDelay(tick - 40, later);
		verdict(scene, tick, () -> {
			helper.assertTrue(scene.player.isAlive() && scene.player.getHealth() >= scene.health
				&& ServerShipAttachments.session(scene.player).hullCrushTicks == scene.crushTicks, label + " : blessé ; " + scene.state());
			helper.assertTrue(!ShipAttachable.isAttached(scene.player) && scene.player.position().distanceTo(inside) < 0.3,
				label + " : pas resté là, sans dégâts ; " + scene.state());
		});
	}

	/** Rien de libre à côté, et le départ était en plein vol : il n'y est pas rendu, il attend sur place, sans dégâts. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 130)
	public void homeFromMidAirIsNotUndone(GameTestHelper helper) {
		homeFromMidAir(helper, "parti en plein vol", 100, () -> {
		});
	}

	/** Le départ devient sûr bien plus tard : la téléportation n'est plus annulée. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 320)
	public void anOldTeleportIsNotUndone(GameTestHelper helper) {
		homeFromMidAir(helper, "départ sûr trop tard", 290, () -> helper.setBlock(new BlockPos(1, 13, 1), Blocks.STONE));
	}

	/**
	 * Vaisseau d'un inconnu au-dessus d'un bassin de trois blocs d'eau, relevé de {@code up}, rejoint depuis le milieu des airs : la sortie
	 * la plus courte est dessous. Sans client : posé quelque part, il n'en bouge plus. Jugé avant les 60 ticks où, armes coupées, il serait
	 * posé à côté.
	 */
	private static void overWater(GameTestHelper helper, double up, Consumer<Scene> check) {
		Scene scene = scene(helper);
		for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(2, 1, 2), new BlockPos(13, 3, 13))) {
			boolean wall = pos.getX() == 2 || pos.getX() == 13 || pos.getZ() == 2 || pos.getZ() == 13;
			helper.setBlock(pos.immutable(), wall ? Blocks.STONE : Blocks.WATER);
		}
		scene.home = helper.absoluteVec(new Vec3(7.5, 3.95 + up, 7.5));
		helper.runAfterDelay(2, () -> {
			scene.move(new Vec3(0.0, up, 0.0), new Quaterniond());
			scene.ship.setOwner(UUID.randomUUID(), "Inconnu");
			scene.ship.setParked(true);
		});
		helper.runAfterDelay(20, () -> {
			teleport(scene, helper.absoluteVec(new Vec3(1.0, 14.0, 1.0)));
			scene.mark();
			teleport(scene, scene.home);
			ShipAttachGameTests.acceptTeleport(scene.player);
		});
		helper.onEachTick(() -> HullGuardGameTests.acceptTeleport(scene.player));
		verdict(scene, 65, () -> {
			helper.assertTrue(scene.player.isAlive() && ServerShipAttachments.session(scene.player).hullCrushTicks == scene.crushTicks
				&& !ShipAttachable.isAttached(scene.player), "blessé ou à bord ; " + scene.state());
			helper.assertTrue(helper.getLevel().getFluidState(BlockPos.containing(scene.player.getEyePosition())).isEmpty(),
				"posé la tête sous l'eau ; " + scene.state());
			check.accept(scene);
		});
	}

	/** Sous la coque, il aurait la tête sous l'eau : pas de sortie là, il attend sur place, sans dégâts. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 110)
	public void neverOutUnderwater(GameTestHelper helper) {
		overWater(helper, 0.0, scene -> helper.assertTrue(scene.player.position().distanceTo(scene.home) < 0.3, "pas resté là ; " + scene.state()));
	}

	/** Trois blocs plus haut, il tombe à l'eau la tête à l'air : une sortie comme une autre. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 110)
	public void outAboveTheWater(GameTestHelper helper) {
		overWater(helper, 3.0, scene -> helper.assertTrue(scene.free() && scene.player.position().distanceTo(helper.absoluteVec(new Vec3(7.5, 4.2, 7.5))) < 0.2,
			"pas sorti au-dessus de l'eau ; " + scene.state()));
	}

	/** Sans gravité, dans le vaisseau d'un inconnu : rendu d'où il vient, plutôt que lâché dans le vide à côté. */
	@GameTest(environment = WEIGHTLESS, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void homeAboardAStrangersShipInSpaceIsUndone(GameTestHelper helper) {
		undone(helper, "sans gravité").weightless = true;
	}

	/** De même quand l'air est irrespirable dehors. */
	@GameTest(environment = AIRLESS, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 160)
	public void homeAboardAStrangersShipWithoutAirIsUndone(GameTestHelper helper) {
		undone(helper, "sans air");
	}

	private static Scene undone(GameTestHelper helper, String label) {
		Scene scene = home(helper, MIDDLE, false, there -> {
			there.ship.setOwner(UUID.randomUUID(), "Inconnu");
			there.move(new Vec3(0.0, 0.05, 0.0), new Quaterniond());
			there.ship.setParked(true);
		}, there -> {
			helper.assertTrue(there.ship.getTransform().toWorld(MIDDLE).distanceTo(there.home) < 0.1, label + " : montage, vaisseau parti ; " + there.state());
			there.assertOutside(label);
			helper.assertTrue(there.player.position().distanceTo(helper.absoluteVec(AWAY)) < 1.0, label + " : pas revenu d'où il venait ; " + there.state());
		});
		scene.ship.setParked(true);
		return scene;
	}

	/** Huit joueurs reviennent ensemble là où un bloc a été posé : quatre recherches au plus par tick, et tous finissent à bord. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 200)
	public void severalPlayersBackWhereABlockWasBuilt(GameTestHelper helper) {
		Scene scene = scene(helper);
		List<ServerPlayer> crew = new ArrayList<>();
		for (int i = 0; i < 8; i++) {
			crew.add(ShipAttachGameTests.survivalPlayer(helper));
		}
		boolean[] back = {false};
		int[] searches = new int[crew.size()];
		int[] most = {0};
		helper.runAfterDelay(5, () -> {
			for (ServerPlayer player : crew) {
				helper.assertTrue(ServerShipAttachments.serverAttach(player, scene.ship, MIDDLE, 0.0F, 0.0F), "montage : attache");
			}
		});
		helper.runAfterDelay(20, () -> {
			for (ServerPlayer player : crew) {
				player.disconnect();
				helper.getLevel().getServer().getPlayerList().remove(player);
			}
			scene.ship.setBlockState(new BlockPos(3, 1, 3), TopologyTests.armor());
			scene.ship.setBlockState(new BlockPos(3, 2, 3), TopologyTests.armor());
			crew.replaceAll(player -> returning(helper, player.getUUID()));
			back[0] = true;
		});
		helper.onEachTick(() -> {
			if (!back[0]) {
				return;
			}
			int now = 0;
			for (int i = 0; i < searches.length; i++) {
				int done = ServerShipAttachments.session(crew.get(i)).arrivalSearches;
				if (done > searches[i]) {
					now++;
				}
				searches[i] = done;
			}
			most[0] = Math.max(most[0], now);
		});
		helper.runAfterDelay(150, () -> {
			try {
				int total = Arrays.stream(searches).sum();
				helper.assertTrue(most[0] >= 1 && most[0] <= 4 && Arrays.stream(searches).allMatch(count -> count >= 1),
					"recherches : jusqu'à " + most[0] + " joueurs au même tick, " + total + " en tout, " + Arrays.toString(searches));
				for (ServerPlayer player : crew) {
					ShipAttachment attachment = ShipAttachable.of(player);
					helper.assertTrue(attachment != null && attachment.shipId == scene.ship.getId() && player.getHealth() >= player.getMaxHealth()
						&& ShipLocalCollider.isFree(scene.ship.getStorage(), AttachFrames.localBox(player, attachment.feet).deflate(1.0E-4)),
						"pas à bord, à une place libre : " + (attachment == null ? "non attaché" : attachment.feet.toString()));
				}
			} finally {
				for (ServerPlayer player : crew) {
					player.disconnect();
					helper.getLevel().getServer().getPlayerList().remove(player);
				}
				scene.remove();
			}
			helper.succeed();
		});
	}

	/** Un bloc apparaît à la place de sortie du siège entre la descente et la fin du tick : attaché à côté, jamais dans le bloc. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 100)
	public void seatExitTakenInTheSameTick(GameTestHelper helper) {
		Scene scene = scene(helper);
		BlockPos seat = new BlockPos(3, 1, 3);
		helper.runAfterDelay(3, () -> scene.ship.setBlockState(seat, ModBlocks.PILOT_SEAT.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH)));
		helper.runAfterDelay(6, () -> helper.assertTrue(scene.ship.trySeat(scene.player, seat) == InteractionResult.SUCCESS, "montage : assis"));
		helper.runAfterDelay(20, () -> {
			helper.assertTrue(scene.player.isPassenger(), "montage : assis");
			scene.player.stopRiding();
			BlockPos exit = BlockPos.containing(scene.ship.getTransform().toLocal(scene.player.position()).add(0.0, 0.1, 0.0));
			scene.ship.setBlockState(exit, TopologyTests.armor());
			scene.ship.setBlockState(exit.above(), TopologyTests.armor());
			helper.assertTrue(!scene.free(), "montage : sortie occupée ; " + scene.state());
			scene.client = new AboardClientSim(helper, scene.player, 3.0);
			scene.mark();
		});
		helper.runAfterDelay(22, () -> helper.assertTrue(ShipAttachable.isAttached(scene.player), "pas attaché aussitôt ; " + scene.state()));
		verdict(scene, 70, () -> scene.assertAboard("sortie de siège occupée"));
	}

	/** Détaché à bord d'un vaisseau penché qui avance : le plafond de sa propre cabine ne l'écrase pas. */
	@GameTest(environment = CHECKED, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = 120)
	public void detachedAboardAFlyingTiltedShip(GameTestHelper helper) {
		Scene scene = scene(helper);
		helper.runAfterDelay(2, () -> scene.move(Vec3.ZERO, roll(20.0)));
		helper.runAfterDelay(5, () -> board(scene, MIDDLE));
		helper.runAfterDelay(10, () -> scene.ship.setVelocity(new Vector3d(0.0, 3.0, 0.0)));
		helper.runAfterDelay(20, () -> {
			helper.assertTrue(ShipAttachable.isAttached(scene.player), "montage : à bord ; " + scene.state());
			scene.mark();
			ServerShipAttachments.forceDetach(scene.player, ServerShipAttachments.Reason.TOO_MANY_CORRECTIONS, true);
		});
		verdict(scene, 90, () -> scene.assertAboard("détaché, penché, en vol"));
	}
}
