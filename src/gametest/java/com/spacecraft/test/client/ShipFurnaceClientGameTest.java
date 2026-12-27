package com.spacecraft.test.client;

import com.spacecraft.client.ship.ClientAttachment;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.ShipBreakController;
import com.spacecraft.client.ship.ShipTargeting;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.grid.ShipFurnace;
import com.spacecraft.ship.math.ShipTransform;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.BlastFurnaceScreen;
import net.minecraft.client.gui.screens.inventory.CraftingScreen;
import net.minecraft.client.gui.screens.inventory.FurnaceScreen;
import net.minecraft.client.gui.screens.inventory.SmokerScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/**
 * Établi et fours de vanilla à bord, avec un vrai client (captures {@code fours_*}) : le joueur pose un établi et un four de sa main,
 * voit ses fours allumés, casse le sien pendant qu'il s'allume, puis, le vaisseau en vol, ouvre chacun des quatre écrans d'un clic
 * droit ; ils restent ouverts, la flèche de cuisson avance, le lingot se prend.
 */
public class ShipFurnaceClientGameTest implements FabricClientGameTest {
	private static final int FLOOR_Y = -60;
	private static final BlockPos FURNACE = new BlockPos(-1, FLOOR_Y + 1, -2);
	private static final BlockPos BLAST_FURNACE = new BlockPos(0, FLOOR_Y + 1, -2);
	private static final BlockPos SMOKER = new BlockPos(1, FLOOR_Y + 1, -2);
	/** Posés à la main par le joueur. */
	private static final BlockPos TABLE = new BlockPos(2, FLOOR_Y + 1, -1);
	private static final BlockPos PLACED = new BlockPos(-2, FLOOR_Y + 1, -1);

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
			server.runCommand("time set midnight");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamerule spawn_mobs false");
			server.runCommand("gamemode survival @a");
			server.runCommand("effect give @a minecraft:resistance infinite 4 true");
			buildShip(server);
			context.waitTicks(3);
			server.runCommand("spacecraft ship assemble 0 " + FLOOR_Y + " 0");
			server.runCommand("spacecraft ship anchor nearest on");
			server.runCommand("tp @a 0.5 " + (FLOOR_Y + 1) + " 1.6 180 15");
			context.waitTicks(20);
			world.getConnection().waitForChunksRender();
			if (!context.computeOnClient(minecraft -> ShipAttachable.isAttached(minecraft.player))) {
				throw new AssertionError("joueur non attaché sur le pont");
			}
			BlockPos furnace = context.computeOnClient(minecraft -> toLocal(minecraft.level, FURNACE));
			BlockPos blast = context.computeOnClient(minecraft -> toLocal(minecraft.level, BLAST_FURNACE));
			BlockPos smoker = context.computeOnClient(minecraft -> toLocal(minecraft.level, SMOKER));
			BlockPos table = context.computeOnClient(minecraft -> toLocal(minecraft.level, TABLE));
			BlockPos placed = context.computeOnClient(minecraft -> toLocal(minecraft.level, PLACED));

			place(context, server, "crafting_table", table);
			place(context, server, "furnace", placed);
			String facing = server.computeOnServer(s -> ship(s).getBlockState(placed).getValue(AbstractFurnaceBlock.FACING).toString());
			if (facing.equals(Direction.NORTH.toString()) || facing.equals(Direction.WEST.toString())) {
				throw new AssertionError("four posé dos au joueur : " + facing);
			}
			server.runCommand("item replace entity @a weapon.mainhand with minecraft:air");
			lookAt(context, blast);
			context.waitTicks(10);
			String lit = context.computeOnClient(minecraft -> {
				ShipEntity ship = ShipManager.get(minecraft.level).ships().iterator().next();
				return "" + ship.getBlockState(furnace).getValue(AbstractFurnaceBlock.LIT) + ship.getBlockState(blast).getValue(AbstractFurnaceBlock.LIT)
					+ ship.getBlockState(smoker).getValue(AbstractFurnaceBlock.LIT) + ship.getBlockState(placed).getValue(AbstractFurnaceBlock.LIT);
			});
			if (!lit.equals("truetruetruefalse")) {
				throw new AssertionError("fours allumés vus par le client : " + lit);
			}
			Shots.take(context, "fours_01_a_bord_de_nuit");

			breakWhileItLights(context, server, placed);

			ShipSettings.gravityEnabled = false;
			server.runCommand("spacecraft ship anchor nearest off");
			server.runCommand("spacecraft ship velocity nearest 0 2 0");
			context.waitTicks(10);
			server.runCommand("spacecraft ship velocity nearest 5 0 0");
			server.runCommand("spacecraft ship spin nearest 0 0.3 0");
			context.waitTicks(10);

			open(context, furnace, FurnaceScreen.class, "fours_02_four_en_vol");
			takeIngot(context, server);
			close(context);
			open(context, blast, BlastFurnaceScreen.class, "fours_03_haut_fourneau_en_vol");
			close(context);
			open(context, smoker, SmokerScreen.class, "fours_04_fumoir_en_vol");
			close(context);
			open(context, table, CraftingScreen.class, null);
			server.runOnServer(s -> {
				for (int slot : new int[] {1, 2, 4, 5}) {
					player(s).containerMenu.getSlot(slot).set(new ItemStack(Items.OAK_PLANKS, 3));
				}
			});
			context.waitTicks(5);
			boolean result = context.computeOnClient(minecraft -> minecraft.player.containerMenu.getSlot(0).getItem().is(Items.CRAFTING_TABLE));
			if (!result) {
				throw new AssertionError("résultat de l'établi absent chez le client");
			}
			Shots.take(context, "fours_05_etabli_en_vol");
			close(context);
			int planks = context.computeOnClient(minecraft -> minecraft.player.getInventory().countItem(Items.OAK_PLANKS));
			if (planks != 12) {
				throw new AssertionError("planches rendues à la fermeture : " + planks);
			}
		} finally {
			ShipSettings.gravityEnabled = gravity;
		}
	}

	/** Pont 5 × 5, trois fours pleins au bord nord, tournés vers le sud. */
	private static void buildShip(TestServerContext server) {
		server.runCommand("fill -2 " + FLOOR_Y + " -2 2 " + FLOOR_Y + " 2 spacecraft:light_armor_block");
		fill(server, FURNACE, "furnace", "raw_iron");
		fill(server, BLAST_FURNACE, "blast_furnace", "raw_gold");
		fill(server, SMOKER, "smoker", "beef");
	}

	private static void fill(TestServerContext server, BlockPos pos, String block, String ingredient) {
		String at = String.format(Locale.ROOT, "%d %d %d", pos.getX(), pos.getY(), pos.getZ());
		server.runCommand("setblock " + at + " minecraft:" + block + "[facing=south]");
		server.runCommand("item replace block " + at + " container.0 with minecraft:" + ingredient + " 16");
		server.runCommand("item replace block " + at + " container.1 with minecraft:coal 8");
	}

	/** Pose {@code item} de la main du joueur sur le pont, en {@code local}. */
	private static void place(ClientGameTestContext context, TestServerContext server, String item, BlockPos local) {
		server.runCommand("item replace entity @a weapon.mainhand with minecraft:" + item);
		lookAtPoint(context, Vec3.atBottomCenterOf(local));
		context.waitTicks(3);
		context.getInput().pressKey(options -> options.keyUse);
		context.waitTicks(5);
		String found = server.computeOnServer(s -> ship(s).getBlockState(local).toString());
		if (!found.contains("minecraft:" + item)) {
			throw new AssertionError(item + " non posé à bord : " + found);
		}
	}

	/**
	 * Clic gauche tenu sur un four éteint (pioche en bois : 53 ticks), garni à mi-casse : il s'allume, la fissure ne revient pas en arrière,
	 * le four se casse à temps et tout revient au joueur.
	 */
	private static void breakWhileItLights(ClientGameTestContext context, TestServerContext server, BlockPos local) {
		server.runCommand("item replace entity @a weapon.mainhand with minecraft:wooden_pickaxe");
		lookAt(context, local);
		context.waitTicks(5);
		context.getInput().holdKey(options -> options.keyAttack);
		context.waitTicks(28);
		int before = crack(context, local);
		server.runOnServer(s -> {
			ShipFurnace furnace = ship(s).blockEntityHost().furnace(local);
			furnace.setItem(0, new ItemStack(Items.RAW_COPPER, 5));
			furnace.setItem(1, new ItemStack(Items.CHARCOAL, 3));
		});
		context.waitFor(minecraft -> {
			BlockState state = ShipManager.get(minecraft.level).ships().iterator().next().getBlockState(local);
			return state.is(Blocks.FURNACE) && state.getValue(AbstractFurnaceBlock.LIT);
		}, 10);
		context.waitTicks(2);
		int after = crack(context, local);
		if (before < 3 || after < before) {
			throw new AssertionError("fissure du four qui s'allume : étape " + before + ", puis " + after);
		}
		// Une casse repartie de zéro prendrait encore 53 ticks.
		context.waitFor(minecraft -> ShipManager.get(minecraft.level).ships().iterator().next().getBlockState(local).isAir(), 40);
		context.getInput().releaseKey(options -> options.keyAttack);
		context.waitTicks(3);
		String back = server.computeOnServer(s -> player(s).getInventory().countItem(Items.FURNACE) + " four, "
			+ player(s).getInventory().countItem(Items.RAW_COPPER) + " cuivre, " + player(s).getInventory().countItem(Items.CHARCOAL) + " charbon");
		if (!back.equals("1 four, 5 cuivre, 2 charbon")) {
			throw new AssertionError("rendu par la casse : " + back);
		}
		server.runCommand("clear @a");
	}

	/** Étape de la fissure que ce client dessine sur le bloc local, -1 sans fissure. */
	private static int crack(ClientGameTestContext context, BlockPos local) {
		return context.computeOnClient(minecraft -> ShipBreakController.cracks().stream().filter(crack -> crack.local().equals(local))
			.mapToInt(ShipBreakController.Crack::stage).max().orElse(-1));
	}

	/** Clic droit sur le bloc local : son écran s'ouvre et reste ouvert 30 ticks, vaisseau en vol. */
	private static void open(ClientGameTestContext context, BlockPos local, Class<? extends Screen> screen, String shot) {
		lookAt(context, local);
		context.waitTicks(2);
		String target = context.computeOnClient(minecraft -> {
			ShipRaycast.Hit hit = ShipTargeting.current();
			return hit == null ? "rien" : hit.localPos().equals(local) ? null : hit.localPos().toShortString();
		});
		if (target != null) {
			throw new AssertionError("visée de " + local.toShortString() + " : " + target);
		}
		context.getInput().pressKey(options -> options.keyUse);
		context.waitForScreen(screen);
		context.waitTicks(30);
		if (!context.computeOnClient(minecraft -> screen.isInstance(minecraft.gui.screen()))) {
			throw new AssertionError(screen.getSimpleName() + " refermé en vol");
		}
		if (shot != null) {
			Shots.take(context, shot);
		}
	}

	/** Attend un lingot (200 ticks au plus de cuisson), puis le prend d'un clic avec Maj. */
	private static void takeIngot(ClientGameTestContext context, TestServerContext server) {
		context.waitFor(minecraft -> minecraft.player.containerMenu.getSlot(2).getItem().is(Items.IRON_INGOT), 260);
		int ready = context.computeOnClient(minecraft -> {
			int count = minecraft.player.containerMenu.getSlot(2).getItem().getCount();
			minecraft.gameMode.handleContainerInput(minecraft.player.containerMenu.containerId, 2, 0, ContainerInput.QUICK_MOVE, minecraft.player);
			return count;
		});
		context.waitTicks(5);
		int taken = server.computeOnServer(s -> player(s).getInventory().countItem(Items.IRON_INGOT));
		if (taken != ready) {
			throw new AssertionError("lingots pris : " + taken + " sur " + ready);
		}
	}

	private static void close(ClientGameTestContext context) {
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(5);
	}

	// --- Outils ----------------------------------------------------------------------------------

	private static void lookAt(ClientGameTestContext context, BlockPos local) {
		lookAtPoint(context, Vec3.atCenterOf(local));
	}

	/** Regard vers un point local, par le regard local de l'attache (le vaisseau peut bouger). */
	private static void lookAtPoint(ClientGameTestContext context, Vec3 localPoint) {
		context.runOnClient(minecraft -> {
			LocalPlayer player = minecraft.player;
			ShipAttachment attachment = ShipAttachable.of(player);
			ShipEntity ship = ClientAttachment.shipOf(player);
			if (attachment == null || ship == null) {
				throw new AssertionError("joueur détaché du vaisseau");
			}
			ShipTransform pose = ((ClientShipState) ship.getClientExtension()).currentTransform();
			Vec3 direction = localPoint.subtract(attachment.feet.add(0.0, player.getEyeHeight(), 0.0));
			attachment.yaw = AttachFrames.yawOf(direction);
			attachment.pitch = AttachFrames.pitchOf(direction);
			ClientAttachment.applyWorldAngles(player, attachment, pose.rotation());
		});
	}

	private static BlockPos toLocal(Level level, BlockPos worldPos) {
		ShipEntity ship = ShipManager.get(level).ships().iterator().next();
		return BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(worldPos)));
	}

	private static ShipEntity ship(MinecraftServer server) {
		return ShipManager.get(server.overworld()).ships().iterator().next();
	}

	private static ServerPlayer player(MinecraftServer server) {
		return server.getPlayerList().getPlayers().getFirst();
	}
}
