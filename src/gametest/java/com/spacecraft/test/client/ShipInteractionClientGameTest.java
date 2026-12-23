package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.ship.ClientAttachment;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.ShipTargeting;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.math.ShipTransform;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Interaction à bord, de bout en bout côté client (captures dans build/run/clientGameTest/screenshots). Un vaisseau posé
 * au sol (ancré), pont 5×5 avec une dalle en guise de rampe, un cargo, un bloc de laine et un mur derrière lequel se
 * trouve un bloc de pierre du monde :
 * <ol>
 *   <li>le joueur monte la rampe depuis le sol sans sauter et se retrouve attaché sur le pont ;</li>
 *   <li>il vise la laine (contour du vaisseau), la casse à la main (butin dans l'inventaire), pose un bloc de pierre ;</li>
 *   <li>visant le mur, la cible vanilla est un « raté » : la pierre du monde derrière n'est pas atteignable ;</li>
 *   <li>vaisseau en vol (5 m/s, rotation), il ouvre le cargo : le menu reste ouvert ;</li>
 *   <li>vaisseau arrêté, accroupi avec le convertisseur de grille, il vise le vaisseau et le désassemble (clic droit).</li>
 * </ol>
 */
public class ShipInteractionClientGameTest implements FabricClientGameTest {
	/** Plancher du vaisseau posé sur l'herbe (dessus de l'herbe en y = −60). */
	private static final int FLOOR_Y = -60;
	private static final BlockPos WOOL = new BlockPos(2, FLOOR_Y + 1, -1);
	private static final BlockPos CARGO = new BlockPos(-2, FLOOR_Y + 1, -1);
	private static final BlockPos WALL = new BlockPos(0, FLOOR_Y + 1, -2);
	private static final BlockPos BEHIND_WALL = new BlockPos(0, FLOOR_Y + 1, -4);
	/** Position locale du cargo, relevée vaisseau immobile. */
	private static BlockPos cargoLocal = BlockPos.ZERO;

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
			buildShip(server);
			context.waitTicks(3);
			server.runCommand("spacecraft ship assemble 0 " + FLOOR_Y + " 0");
			server.runCommand("spacecraft ship anchor nearest on");
			context.waitTicks(5);
			// Positions locales des blocs repères (le vaisseau bougera ensuite).
			cargoLocal = context.computeOnClient(minecraft -> toLocal(minecraft.level, CARGO));

			boardByRamp(context, world, server);
			breakAndPlace(context, server);
			hullHidesTheWorld(context);
			openCargoInFlight(context, server);
			disassembleWithConverter(context, world, server);
		} finally {
			ShipSettings.gravityEnabled = gravity;
		}
	}

	/** Pont 5×5, dalle-rampe au sud, cargo et laine, mur de 3 × 2 blocs au nord ; pierre du monde derrière le mur. */
	private static void buildShip(TestServerContext server) {
		server.runCommand("fill -2 " + FLOOR_Y + " -2 2 " + FLOOR_Y + " 2 spacecraft:light_armor_block");
		server.runCommand("setblock 0 " + FLOOR_Y + " 3 minecraft:stone_brick_slab");
		server.runCommand("setblock " + pos(CARGO) + " spacecraft:small_cargo_container[facing=south]");
		server.runCommand("setblock " + pos(WOOL) + " minecraft:white_wool");
		server.runCommand("fill -1 " + (FLOOR_Y + 1) + " -2 1 " + (FLOOR_Y + 2) + " -2 spacecraft:heavy_armor_block");
		server.runCommand("fill " + pos(BEHIND_WALL) + " " + pos(BEHIND_WALL.above()) + " minecraft:stone");
		server.runCommand("item replace block " + pos(CARGO) + " container.0 with minecraft:iron_ingot 7");
	}

	/** Depuis le sol, face au nord, le joueur avance : il monte la dalle puis le pont (marches de 0,5) et s'y attache. */
	private static void boardByRamp(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("tp @a 0.5 " + FLOOR_Y + " 6.5 180 15");
		context.waitTicks(10);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "interaction_01_rampe");
		context.getInput().holdKey(options -> options.keyUp);
		boolean jumped = false;
		for (int tick = 0; tick < 45; tick++) {
			context.waitTick();
			jumped |= context.computeOnClient(minecraft -> minecraft.player.input.keyPresses.jump());
		}
		context.getInput().releaseKey(options -> options.keyUp);
		context.waitTicks(10);
		String state = context.computeOnClient(minecraft -> {
			ShipAttachment attachment = ShipAttachable.of(minecraft.player);
			ShipEntity ship = ClientAttachment.shipOf(minecraft.player);
			if (attachment == null || ship == null) {
				return "non attaché, position " + minecraft.player.position();
			}
			double deck = ship.getStorage().bounds().minY() + 1.0;
			return Math.abs(attachment.feet.y - deck) < 1.0e-6 ? null : "pieds " + attachment.feet + " au lieu du pont " + deck;
		});
		if (jumped || state != null) {
			throw new AssertionError("Montée par la rampe : " + (jumped ? "saut détecté" : state));
		}
		Shots.take(context, "interaction_02_sur_le_pont");
	}

	/** Vise la laine (contour), la casse à la main (butin dans l'inventaire), puis pose un bloc de pierre sur le pont. */
	private static void breakAndPlace(ClientGameTestContext context, TestServerContext server) {
		lookAt(context, Vec3.atCenterOf(WOOL));
		context.waitTicks(2);
		assertTarget(context, WOOL, "laine");
		Shots.take(context, "interaction_03_contour");
		context.getInput().holdKey(options -> options.keyAttack);
		boolean broken = false;
		for (int tick = 0; tick < 60 && !broken; tick++) {
			context.waitTick();
			if (tick == 10) {
				Shots.take(context, "interaction_04_fissures");
			}
			broken = server.computeOnServer(s -> shipBlock(s, WOOL).isAir());
		}
		context.getInput().releaseKey(options -> options.keyAttack);
		int wool = server.computeOnServer(s -> player(s).getInventory().countItem(Items.WOOL.pick(DyeColor.WHITE)));
		if (!broken || wool != 1) {
			throw new AssertionError("Casse de la laine à bord : cassée " + broken + ", laine en inventaire " + wool);
		}
		context.waitTicks(5);

		// Pose : pierre tenue, clic droit sur le dessus du pont, là où était la laine.
		server.runCommand("item replace entity @a weapon.mainhand with minecraft:stone 4");
		lookAt(context, Vec3.atCenterOf(WOOL.below()).add(0.0, 0.5, 0.0));
		context.waitTicks(2);
		context.getInput().pressKey(options -> options.keyUse);
		context.waitTicks(5);
		boolean placed = server.computeOnServer(s -> shipBlock(s, WOOL).is(Blocks.STONE));
		int stone = server.computeOnServer(s -> player(s).getMainHandItem().getCount());
		if (!placed || stone != 3) {
			throw new AssertionError("Pose de pierre à bord : posée " + placed + ", reste en main " + stone);
		}
		Shots.take(context, "interaction_05_pose");
	}

	/** Visant le mur du vaisseau, la cible vanilla est un raté : le bloc de pierre du monde derrière n'est pas atteignable. */
	private static void hullHidesTheWorld(ClientGameTestContext context) {
		lookAt(context, Vec3.atCenterOf(BEHIND_WALL));
		context.waitTicks(2);
		String vanilla = context.computeOnClient(minecraft -> {
			HitResult hit = minecraft.hitResult;
			return hit == null ? "aucune" : hit.getType() + (hit instanceof BlockHitResult block ? " " + block.getBlockPos() : "");
		});
		// Le rayon descend vers la pierre : il touche la rangée haute du mur.
		assertTarget(context, WALL.above(), "mur");
		if (!vanilla.startsWith("MISS")) {
			throw new AssertionError("La cible vanilla traverse la coque : " + vanilla);
		}
	}

	/** Vaisseau en vol (5 m/s, 0,3 rad/s, gravité des vaisseaux coupée) : le cargo s'ouvre et son menu reste ouvert. */
	private static void openCargoInFlight(ClientGameTestContext context, TestServerContext server) {
		ShipSettings.gravityEnabled = false;
		server.runCommand("spacecraft ship anchor nearest off");
		server.runCommand("spacecraft ship velocity nearest 0 2 0");
		context.waitTicks(10);
		server.runCommand("spacecraft ship velocity nearest 5 0 0");
		server.runCommand("spacecraft ship spin nearest 0 0.3 0");
		context.waitTicks(10);
		server.runCommand("item replace entity @a weapon.mainhand with minecraft:air");
		lookAtLocal(context, cargoLocal);
		context.waitTicks(2);
		assertLocalTarget(context, cargoLocal, "cargo");
		context.getInput().pressKey(options -> options.keyUse);
		context.waitForScreen(ContainerScreen.class);
		context.waitTicks(30);
		boolean open = context.computeOnClient(minecraft -> minecraft.gui.screen() instanceof ContainerScreen);
		if (!open) {
			throw new AssertionError("Le menu du cargo s'est fermé en vol");
		}
		Shots.take(context, "interaction_06_cargo_en_vol");
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(2);
	}

	/**
	 * Vaisseau arrêté : accroupi, convertisseur de grille en main, le joueur vise un bloc du vaisseau et fait un clic
	 * droit : le convertisseur reçoit l'utilisation (le clic n'est pas intercepté) et désassemble le vaisseau visé.
	 */
	private static void disassembleWithConverter(ClientGameTestContext context, TestSingleplayerContext world, TestServerContext server) {
		server.runCommand("spacecraft ship stop nearest");
		context.waitTicks(30);
		server.runCommand("item replace entity @a weapon.mainhand with spacecraft:grid_converter");
		lookAtLocal(context, cargoLocal);
		context.waitTicks(2);
		context.getInput().holdKey(options -> options.keyShift);
		context.waitTicks(3);
		context.getInput().pressKey(options -> options.keyUse);
		context.waitTicks(5);
		context.getInput().releaseKey(options -> options.keyShift);
		int ships = server.computeOnServer(s -> ShipManager.get(s.overworld()).size());
		boolean attached = context.computeOnClient(minecraft -> ShipAttachable.isAttached(minecraft.player));
		if (ships != 0 || attached) {
			throw new AssertionError("Désassemblage au convertisseur en visant le vaisseau : vaisseaux restants " + ships + ", attaché " + attached);
		}
		context.waitTicks(5);
		world.getConnection().waitForChunksRender();
		Shots.take(context, "interaction_07_desassemble");
		Vec3 position = context.computeOnClient(minecraft -> minecraft.player.position());
		SpaceCraft.LOGGER.info("[ShipInteractionTest] désassemblé au convertisseur ; joueur en {}", position);
	}

	// --- Outils ----------------------------------------------------------------------------------

	/**
	 * Oriente le regard vers un point monde. Attaché, c'est le regard <em>local</em> qui fait foi (le regard monde en est
	 * dérivé à chaque image) : on l'écrit dans l'attache.
	 */
	private static void lookAt(ClientGameTestContext context, Vec3 target) {
		context.runOnClient(minecraft -> {
			LocalPlayer player = minecraft.player;
			Vec3 direction = target.subtract(player.getEyePosition());
			ShipAttachment attachment = ShipAttachable.of(player);
			ShipEntity ship = ClientAttachment.shipOf(player);
			if (attachment != null && ship != null) {
				ShipTransform pose = ((ClientShipState) ship.getClientExtension()).currentTransform();
				Vec3 local = pose.toLocalDir(direction);
				attachment.yaw = AttachFrames.yawOf(local);
				attachment.pitch = AttachFrames.pitchOf(local);
				ClientAttachment.applyWorldAngles(player, attachment, pose.rotation());
			} else {
				player.setYRot(AttachFrames.yawOf(direction));
				player.setXRot(AttachFrames.pitchOf(direction));
			}
		});
	}

	/** Regard vers le centre d'un bloc local, placé avec la pose courante du vaisseau (qui peut bouger). */
	private static void lookAtLocal(ClientGameTestContext context, BlockPos local) {
		Vec3 target = context.computeOnClient(minecraft -> {
			ShipEntity ship = ShipManager.get(minecraft.level).ships().iterator().next();
			return ((ClientShipState) ship.getClientExtension()).currentTransform().toWorld(Vec3.atCenterOf(local));
		});
		lookAt(context, target);
	}

	/** Le bloc de vaisseau visé est celui qui a été assemblé depuis la position monde {@code worldPos} (vaisseau immobile). */
	private static void assertTarget(ClientGameTestContext context, BlockPos worldPos, String what) {
		assertLocalTarget(context, context.computeOnClient(minecraft -> toLocal(minecraft.level, worldPos)), what);
	}

	private static void assertLocalTarget(ClientGameTestContext context, BlockPos expected, String what) {
		String error = context.computeOnClient(minecraft -> {
			ShipRaycast.Hit hit = ShipTargeting.current();
			if (hit == null) {
				return "aucun bloc de vaisseau visé";
			}
			return hit.localPos().equals(expected) ? null : "bloc visé " + hit.localPos() + " au lieu de " + expected;
		});
		if (error != null) {
			throw new AssertionError("Visée du " + what + " : " + error);
		}
	}

	private static BlockPos toLocal(Level level, BlockPos worldPos) {
		ShipEntity ship = ShipManager.get(level).ships().iterator().next();
		return BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(worldPos)));
	}

	private static BlockState shipBlock(MinecraftServer server, BlockPos worldPos) {
		ShipEntity ship = ShipManager.get(server.overworld()).ships().iterator().next();
		return ship.getBlockState(BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(worldPos))));
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}

	private static String pos(BlockPos pos) {
		return String.format(Locale.ROOT, "%d %d %d", pos.getX(), pos.getY(), pos.getZ());
	}
}
