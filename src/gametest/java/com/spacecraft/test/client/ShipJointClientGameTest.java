package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.logic.ClientTerminal;
import com.spacecraft.client.logic.TerminalScreen;
import com.spacecraft.client.ship.ClientDocking;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.joint.JointHeads;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.Stats;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.lwjgl.glfw.GLFW;

/**
 * Sous-grilles mécaniques côté client (P9_DESIGN §5.10, étape L1.6 ; captures {@code joint_*} dans
 * build/run/clientGameTest/screenshots) :
 * <ul>
 *   <li>rotor posé au sol portant un plateau, en rotation : face de la base et face arrière de la tête confondues dans les
 *       poses de rendu (écart < 1e-3 bloc, fractions d'image 0 à 0,75 ; capture {@code joint_01_rotor_sol}) ;</li>
 *   <li>rotor à bord d'un vaisseau qui monte, bras en rotation : même critère entre la pose de rendu de la base (vaisseau) et
 *       celle de la tête ({@code joint_02_rotor_vol}) ;</li>
 *   <li>piston étendu de 3 blocs : tube continu entre la face de la base et la tête ({@code joint_03_piston}) ;</li>
 *   <li>charnière levée à 60° avec son bras ({@code joint_04_charniere}) ;</li>
 *   <li>joueur debout sur le plateau qui tourne : attaché tout du long, dérive locale < 0,01 sur 200 ticks
 *       ({@code joint_05_joueur_plateau}) ;</li>
 *   <li>terminal de grille (lot 2, K) sur la batterie du rotor : trois bases listées, angle du rotor (45°) en valeur principale,
 *       détail du rotor ({@code joint_06_terminal}) ;</li>
 *   <li>convertisseur utilisé sur le plateau du rotor (P9_DESIGN §5.16) : debout, la dalle et ses trois bases deviennent un vaisseau ;
 *       accroupi, elles redeviennent des blocs. Les trois têtes restent les mêmes, liées, et le plateau posé sur sa base
 *       ({@code joint_07_converti_vaisseau}, {@code joint_08_converti_monde}).</li>
 * </ul>
 */
public class ShipJointClientGameTest implements FabricClientGameTest {
	private static final int SLAB_Y = -58;
	/** Œil du joueur créatif à côté du plateau, les pieds au-dessus de la dalle : il y tient, qu'il vole encore ou non. */
	private static final Vec3 SLAB_VIEW = new Vec3(3.5, -55.35, 3.5);
	private static final BlockPos ROTOR = new BlockPos(0, SLAB_Y + 1, 0);
	private static final BlockPos PISTON = new BlockPos(-7, SLAB_Y + 1, 0);
	private static final BlockPos HINGE = new BlockPos(-7, SLAB_Y + 1, 6);
	private static final BlockPos SHIP_ORIGIN = new BlockPos(10, -50, 0);
	private static final BlockPos SHIP_BASE = new BlockPos(1, 1, 1);

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			Runnable waitForChunks = () -> world.getConnection().waitForChunksRender();
			waitForChunks.run();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode spectator @a");
			server.runCommand("fill -10 " + SLAB_Y + " -4 4 " + SLAB_Y + " 9 spacecraft:heavy_armor_block");
			context.waitTicks(3);
			server.runOnServer(s -> {
				worldBase(s.overworld(), ROTOR, ModBlocks.ROTOR, Direction.UP);
				worldBase(s.overworld(), PISTON, ModBlocks.PISTON, Direction.UP);
				worldBase(s.overworld(), HINGE, ModBlocks.HINGE, Direction.UP);
			});
			int rotorHead = awaitHead(context, server, ROTOR);
			int pistonHead = awaitHead(context, server, PISTON);
			int hingeHead = awaitHead(context, server, HINGE);
			server.runOnServer(s -> buildRotorPlatform(s, rotorHead));
			server.runOnServer(s -> {
				ShipEntity head = ship(s, hingeHead);
				for (int z = 1; z <= 3; z++) {
					head.setBlockState(new BlockPos(0, 0, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				}
				head.setBlockState(new BlockPos(0, 1, 3), ModBlocks.WINDOW_BLOCK.defaultBlockState());
			});
			rotorOnTheGround(context, server, waitForChunks, rotorHead);
			pistonAndHinge(context, server, waitForChunks, pistonHead, hingeHead);
			server.runOnServer(s -> ShipSettings.gravityEnabled = false);
			rotorInFlight(context, server, waitForChunks);
			server.runOnServer(s -> ShipSettings.gravityEnabled = gravity);
			playerOnRotatingPlatform(context, server, waitForChunks, rotorHead);
			terminalListsJoints(context, server, waitForChunks);
			server.runOnServer(s -> ShipSettings.gravityEnabled = false);
			converterKeepsHeads(context, server, waitForChunks, new int[] {rotorHead, pistonHead, hingeHead});
		} finally {
			ShipSettings.gravityEnabled = gravity;
			context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
		}
	}

	// --- Scènes -------------------------------------------------------------------------------------------------------

	/** Rotor au sol en rotation : faces confondues en rendu, capture. */
	private static void rotorOnTheGround(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks, int headId) {
		look(server, new Vec3(6.0, -53.0, 7.0), new Vec3(0.5, -56.0, 0.5));
		server.runOnServer(s -> base(s, ROTOR).setVelocity(0.6));
		context.waitTicks(10);
		waitForChunks.run();
		double worst = 0.0;
		int samples = 0;
		Vector3d face = new Vector3d(ROTOR.getX() + 0.5, ROTOR.getY() + 1.0, ROTOR.getZ() + 0.5);
		for (int tick = 0; tick < 30; tick++) {
			context.waitTick();
			double[] gaps = context.computeOnClient(minecraft -> worldGaps(minecraft, headId, face));
			for (double gap : gaps) {
				worst = Math.max(worst, gap);
				samples++;
			}
		}
		double value = server.computeOnServer(s -> base(s, ROTOR).value());
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipJointTest] rotor au sol : écart des faces en rendu %.3e bloc sur %d échantillons, θ = %.3f rad",
			worst, samples, value));
		if (samples < 100 || worst > 1.0e-3) {
			throw new AssertionError("faces de la base et de la tête disjointes en rendu : " + worst + " (" + samples + " échantillons)");
		}
		if (value < 0.5) {
			throw new AssertionError("le rotor devrait tourner : θ = " + value);
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		Shots.take(context, "joint_01_rotor_sol");
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
	}

	/** Piston étendu de 3 blocs (tube continu) et charnière levée à 60° : captures. */
	private static void pistonAndHinge(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks, int pistonHead, int hingeHead) {
		server.runOnServer(s -> {
			JointBaseBlockEntity piston = base(s, PISTON);
			piston.setLimits(0.0, 3.0);
			piston.setVelocity(2.0);
			JointBaseBlockEntity hinge = base(s, HINGE);
			hinge.setTarget(Math.toRadians(-60.0));
		});
		waitServer(context, server, s -> Math.abs(base(s, PISTON).value() - 3.0) < 1.0e-9 && base(s, HINGE).rate() == 0.0
			&& Math.abs(base(s, HINGE).value() + Math.toRadians(60.0)) < 1.0e-9, 120, "piston et charnière pas en place");
		context.waitTicks(10);
		Vector3d face = new Vector3d(PISTON.getX() + 0.5, PISTON.getY() + 1.0, PISTON.getZ() + 0.5);
		double[] tube = context.computeOnClient(minecraft -> tubeCheck(minecraft, pistonHead, face));
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipJointTest] piston : extension de rendu %.4f, bout du tube à %.3e bloc de la face de la base",
			tube[0], tube[1]));
		if (Math.abs(tube[0] - 3.0) > 1.0e-3 || tube[1] > 1.0e-3) {
			throw new AssertionError("tube de piston discontinu : extension " + tube[0] + ", écart " + tube[1]);
		}
		look(server, new Vec3(-2.0, -54.0, 3.5), new Vec3(-7.0, -55.5, 2.5));
		context.waitTicks(6);
		waitForChunks.run();
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		Shots.take(context, "joint_03_piston");
		look(server, new Vec3(-2.0, -54.0, 10.0), new Vec3(-7.0, -55.5, 7.5));
		context.waitTicks(6);
		waitForChunks.run();
		Shots.take(context, "joint_04_charniere");
		finishedHead(context, server, waitForChunks, pistonHead, "joint_09_piston_tete_finie", new Vec3(1.6, 0.6, -2.6), new Vec3(0.0, -1.0, 0.0));
		finishedHead(context, server, waitForChunks, hingeHead, "joint_10_charniere_tete_finie", new Vec3(1.4, 0.8, -2.6), new Vec3(0.0, -0.4, 0.0));
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
	}

	/**
	 * Tête {@code headId} montrée finie (modèle en relief) le temps d'une capture, l'œil à {@code eye} de son centre ; la base la crée en
	 * squelette, elle y revient ensuite.
	 */
	private static void finishedHead(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks, int headId, String name,
		Vec3 eye, Vec3 target) {
		setHeadStage(server, headId, BuildStage.COMPLETE);
		Vec3 center = server.computeOnServer(s -> ship(s, headId).getTransform().toWorld(new Vec3(0.5, 0.5, 0.5)));
		look(server, center.add(eye), center.add(target));
		context.waitTicks(10);
		waitForChunks.run();
		Shots.take(context, name);
		setHeadStage(server, headId, BuildStage.FRAME);
	}

	static void setHeadStage(TestServerContext server, int headId, BuildStage stage) {
		server.runOnServer(s -> {
			ShipEntity head = ship(s, headId);
			head.setBlockState(BlockPos.ZERO, head.getBlockState(BlockPos.ZERO).setValue(BuildStage.PROPERTY, stage));
		});
	}

	/** Vaisseau qui monte, rotor en rotation portant un bras : faces confondues en rendu (vaisseau → tête), capture. */
	private static void rotorInFlight(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks) {
		int[] ids = server.computeOnServer(ShipJointClientGameTest::spawnShip);
		int headId = awaitShipHead(context, server, ids[0]);
		server.runOnServer(s -> {
			ShipEntity head = ship(s, headId);
			for (int x = 1; x <= 3; x++) {
				head.setBlockState(new BlockPos(x, 0, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			}
			head.setBlockState(new BlockPos(3, 1, 0), ModBlocks.WINDOW_BLOCK.defaultBlockState());
		});
		context.waitTicks(3);
		server.runOnServer(s -> {
			ShipEntity ship = ship(s, ids[0]);
			ship.dock().cluster().frame().setVelocity(new Vector3d(0.0, 0.4, 0.0));
			JointBaseBlockEntity base = (JointBaseBlockEntity) ship.blockEntityHost().get(SHIP_BASE);
			base.setVelocity(1.2);
		});
		look(server, new Vec3(17.0, -46.0, 8.0), new Vec3(11.5, -48.0, 1.5));
		context.waitTicks(8);
		waitForChunks.run();
		double worst = 0.0;
		int samples = 0;
		for (int tick = 0; tick < 30; tick++) {
			context.waitTick();
			double[] gaps = context.computeOnClient(minecraft -> shipGaps(minecraft, ids[0], headId));
			for (double gap : gaps) {
				worst = Math.max(worst, gap);
				samples++;
			}
		}
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipJointTest] rotor en vol : écart des faces en rendu %.3e bloc sur %d échantillons", worst,
			samples));
		if (samples < 100 || worst > 1.0e-3) {
			throw new AssertionError("faces disjointes en rendu (vaisseau en vol) : " + worst + " (" + samples + " échantillons)");
		}
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		Shots.take(context, "joint_02_rotor_vol");
		server.runOnServer(s -> {
			ship(s, ids[0]).dock().cluster().frame().stopMotion();
			((JointBaseBlockEntity) ship(s, ids[0]).blockEntityHost().get(SHIP_BASE)).setVelocity(0.0);
		});
		finishedHead(context, server, waitForChunks, headId, "joint_11_rotor_tete_finie", new Vec3(-1.6, 0.4, 2.4), new Vec3(0.0, -0.5, 0.0));
		finishedHead(context, server, waitForChunks, headId, "joint_12_rotor_tete_finie", new Vec3(1.6, 0.4, -2.4), new Vec3(0.0, -0.5, 0.0));
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
	}

	/** Joueur (survie) debout sur le plateau du rotor au sol qui tourne : attaché, sans dérive locale ; capture. */
	private static void playerOnRotatingPlatform(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks, int headId) {
		server.runOnServer(s -> base(s, ROTOR).setVelocity(0.0));
		context.waitTicks(3);
		server.runCommand("gamemode survival @a");
		server.runCommand("effect give @a minecraft:resistance infinite 4 true");
		Vec3 standing = server.computeOnServer(s -> {
			ShipEntity head = ship(s, headId);
			return head.getTransform().toWorld(new Vec3(1.5, 1.0, 1.5));
		});
		server.runCommand(String.format(Locale.ROOT, "tp @a %.3f %.3f %.3f 225 15", standing.x, standing.y + 0.05, standing.z));
		waitServer(context, server, s -> ServerShipAttachments.shipOf(s.getPlayerList().getPlayers().getFirst()) == ship(s, headId), 60,
			"le joueur ne s'attache pas au plateau");
		context.waitTicks(5);
		Vec3 feet = server.computeOnServer(s -> ShipAttachable.of(s.getPlayerList().getPlayers().getFirst()).feet);
		server.runOnServer(s -> base(s, ROTOR).setVelocity(0.5));
		double drift = 0.0;
		for (int tick = 0; tick < 200; tick++) {
			context.waitTick();
			Object[] state = server.computeOnServer(s -> {
				ServerPlayer player = s.getPlayerList().getPlayers().getFirst();
				ShipAttachment attachment = ShipAttachable.of(player);
				return new Object[] {ServerShipAttachments.shipOf(player) == ship(s, headId), attachment == null ? null : attachment.feet};
			});
			if (!(Boolean) state[0] || state[1] == null) {
				throw new AssertionError("joueur détaché du plateau au tick " + tick);
			}
			drift = Math.max(drift, ((Vec3) state[1]).distanceTo(feet));
			if (tick == 120) {
				waitForChunks.run();
				context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
				Shots.take(context, "joint_05_joueur_plateau");
				context.runOnClient(minecraft -> HudVisibility.hide(minecraft, false));
			}
		}
		double value = server.computeOnServer(s -> base(s, ROTOR).value());
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipJointTest] joueur sur le plateau : dérive locale %.4f bloc sur 200 ticks, θ = %.2f rad", drift,
			value));
		if (drift > 0.01) {
			throw new AssertionError("le joueur glisse sur le plateau : dérive " + drift);
		}
		server.runOnServer(s -> base(s, ROTOR).setVelocity(0.0));
		server.runCommand("gamemode spectator @a");
	}

	/**
	 * Terminal de grille (lot 2) ouvert par K sur la batterie du rotor : bases d'articulation listées avec leur angle (valeur
	 * principale {@code value}, en degrés), filtre « Rotor », détail du rotor et son état ({@code joint_06_terminal}).
	 */
	private static void terminalListsJoints(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks) {
		server.runOnServer(s -> {
			JointBaseBlockEntity rotor = base(s, ROTOR);
			rotor.setVelocity(Math.PI);
			rotor.setTarget(Math.toRadians(45.0));
		});
		// Rotor sans limite qui a fait des tours (test précédent) : il rejoint 45° par le chemin le plus court, sa valeur cumulée
		// garde les tours ; l'angle se lit dans un tour (revue finale, I8).
		waitServer(context, server, s -> Math.abs(base(s, ROTOR).turnValue() - Math.toRadians(45.0)) < 1.0e-3 && base(s, ROTOR).rate() == 0.0, 400,
			"le rotor n'atteint pas 45°");
		server.runCommand("gamemode creative @a");
		look(server, SLAB_VIEW, new Vec3(1.5, -56.5, 0.5));
		context.waitTicks(5);
		waitForChunks.run();
		context.getInput().lookAt(ROTOR.east());
		context.waitTicks(2);
		context.getInput().pressKey(ModKeyMappings.TERMINAL);
		context.waitForScreen(TerminalScreen.class);
		int containerId = context.computeOnClient(minecraft -> minecraft.player.containerMenu.containerId);
		context.waitFor(minecraft -> ClientTerminal.view(containerId).entries().stream()
			.anyMatch(entry -> entry.block() == ModBlocks.ROTOR && entry.mainProperty().equals("value")), 100);
		double angle = context.computeOnClient(minecraft -> ClientTerminal.view(containerId).entries().stream()
			.filter(entry -> entry.block() == ModBlocks.ROTOR).findFirst().map(entry -> (double) entry.mainValue()).orElse(Double.NaN));
		long joints = context.computeOnClient(minecraft -> ClientTerminal.view(containerId).entries().stream()
			.filter(entry -> entry.block() == ModBlocks.ROTOR || entry.block() == ModBlocks.PISTON || entry.block() == ModBlocks.HINGE).count());
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipJointTest] terminal : %d bases d'articulation, rotor à %.2f°", joints, angle));
		if (Math.abs(angle - 45.0) > 0.1 || joints != 3) {
			throw new AssertionError("terminal : rotor à " + angle + "° (45 attendu), " + joints + " bases (3 attendues)");
		}
		int[] origin = context.computeOnClient(minecraft -> new int[] {
			(minecraft.getWindow().getGuiScaledWidth() - 400) / 2, (minecraft.getWindow().getGuiScaledHeight() - 226) / 2});
		click(context, origin[0] + 30, origin[1] + 38);
		context.getInput().typeChars("Rotor");
		context.waitTicks(2);
		click(context, origin[0] + 40, origin[1] + 49 + 5);
		context.waitTicks(5);
		Shots.take(context, "joint_06_terminal");
		context.runOnClient(minecraft -> minecraft.player.closeContainer());
		context.waitTicks(5);
		server.runCommand("gamemode spectator @a");
	}

	/**
	 * Vrais clics droits du convertisseur sur le plateau du rotor (têtes {@code heads} : rotor, piston, charnière), boule de neige dans
	 * l'autre main : elle ne doit pas partir en plus. La dalle change d'état avec ses trois bases, les têtes restent liées.
	 */
	private static void converterKeepsHeads(ClientGameTestContext context, TestServerContext server, Runnable waitForChunks, int[] heads) {
		server.runCommand("gamemode creative @a");
		server.runCommand("item replace entity @a weapon.mainhand with spacecraft:grid_converter");
		server.runCommand("item replace entity @a weapon.offhand with minecraft:snowball");
		look(server, SLAB_VIEW, new Vec3(1.0, -55.5, 1.0));
		context.waitTicks(10);
		BlockPos[] bases = {ROTOR, PISTON, HINGE};

		context.getInput().pressKey(options -> options.keyUse);
		waitServer(context, server, s -> s.overworld().getBlockState(ROTOR).isAir(), 40, "clic debout sur une tête : la dalle n'est pas assemblée");
		int shipId = server.computeOnServer(s -> {
			DockLink link = ship(s, heads[0]).dock().linkAt(DockLink.Kind.JOINT, BlockPos.ZERO);
			Entity entity = link == null || link.other().shipOrNull() == null ? null : s.overworld().getEntity(link.other().shipOrNull());
			if (entity == null) {
				throw new AssertionError("tête du rotor décrochée à l'assemblage");
			}
			return entity.getId();
		});
		context.waitTicks(25);
		BlockPos origin = server.computeOnServer(s -> {
			ShipEntity ship = ship(s, shipId);
			for (int i = 0; i < bases.length; i++) {
				DockLink link = ship.dock().linkAt(DockLink.Kind.JOINT, bases[i].subtract(ship.getSeedOrigin()));
				if (link == null || !ship(s, heads[i]).getUUID().equals(link.other().shipOrNull()) || ship(s, heads[i]).dock().cluster() != ship.dock().cluster()) {
					throw new AssertionError("tête " + i + " décrochée 25 ticks après l'assemblage");
				}
			}
			return ship.getSeedOrigin();
		});
		double gap = context.computeOnClient(minecraft -> state(minecraft, shipId).renderTransform(0.5F)
			.localToWorld(ROTOR.getX() - origin.getX() + 0.5, ROTOR.getY() - origin.getY() + 1.0, ROTOR.getZ() - origin.getZ() + 0.5, new Vector3d())
			.distance(state(minecraft, heads[0]).renderTransform(0.5F).localToWorld(0.5, 0.0, 0.5, new Vector3d())));
		checkConverted(context, server, gap, "assemblage");
		waitForChunks.run();
		Shots.take(context, "joint_07_converti_vaisseau");

		context.getInput().holdKey(options -> options.keyShift);
		context.waitTicks(5);
		context.getInput().pressKey(options -> options.keyUse);
		waitServer(context, server, s -> ShipManager.get(s.overworld()).byId(shipId) == null, 40,
			"clic accroupi sur une tête : le vaisseau n'est pas désassemblé");
		context.getInput().releaseKey(options -> options.keyShift);
		context.waitTicks(25);
		server.runOnServer(s -> {
			for (int i = 0; i < bases.length; i++) {
				if (!ship(s, heads[i]).getUUID().equals(JointHeads.headShip(base(s, bases[i])))
						|| ship(s, heads[i]).dock().linkAt(DockLink.Kind.JOINT, BlockPos.ZERO) == null) {
					throw new AssertionError("tête " + i + " décrochée 25 ticks après le désassemblage");
				}
			}
		});
		Vector3d face = new Vector3d(ROTOR.getX() + 0.5, ROTOR.getY() + 1.0, ROTOR.getZ() + 0.5);
		checkConverted(context, server, context.computeOnClient(minecraft -> worldGaps(minecraft, heads[0], face)[2]), "désassemblage");
		waitForChunks.run();
		Shots.take(context, "joint_08_converti_monde");
		server.runCommand("gamemode spectator @a");
	}

	/** Après une conversion : plateau posé sur sa base en rendu, et aucune boule de neige lancée par l'autre main. */
	private static void checkConverted(ClientGameTestContext context, TestServerContext server, double gap, String step) {
		// Statistique du joueur : une boule lancée aurait déjà touché la coque et disparu.
		int thrown = server.computeOnServer(s -> s.getPlayerList().getPlayers().getFirst().getStats().getValue(Stats.ITEM_USED.get(Items.SNOWBALL)));
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipJointTest] convertisseur, %s : écart des faces en rendu %.3e bloc, boules de neige lancées : %d",
			step, gap, thrown));
		if (gap > 1.0e-3 || thrown > 0) {
			throw new AssertionError(step + " au convertisseur : écart des faces " + gap + ", boules de neige lancées : " + thrown);
		}
	}

	/** Clic gauche au point d'interface ({@code guiX}, {@code guiY}) (même calcul que {@code LogicClientGameTest}). */
	private static void click(ClientGameTestContext context, double guiX, double guiY) {
		double[] window = context.computeOnClient(minecraft -> new double[] {
			guiX * minecraft.getWindow().getScreenWidth() / minecraft.getWindow().getGuiScaledWidth(),
			guiY * minecraft.getWindow().getScreenHeight() / minecraft.getWindow().getGuiScaledHeight()});
		context.getInput().setCursorPos(window[0], window[1]);
		context.waitTick();
		context.getInput().pressMouse(GLFW.GLFW_MOUSE_BUTTON_LEFT);
		context.waitTicks(2);
	}

	// --- Mise en place (serveur) --------------------------------------------------------------------------------------

	/** Base posée sur la dalle, batterie chargée à l'est, petit cargo à l'ouest avec de quoi payer sa tête. */
	static void worldBase(ServerLevel level, BlockPos pos, Block block, Direction facing) {
		level.setBlockAndUpdate(pos, block.defaultBlockState().setValue(SEBlock.FACING, facing));
		level.setBlockAndUpdate(pos.east(), ModBlocks.BATTERY.defaultBlockState());
		level.setBlockAndUpdate(pos.west(), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		((BatteryBlockEntity) level.getBlockEntity(pos.east())).setStored(BlockDefinitions.BATTERY.capacityMWh());
		((CargoContainerBlockEntity) level.getBlockEntity(pos.west())).setItem(0, new ItemStack(ModItems.STEEL_PLATE, 2));
	}

	/** Plateau 5 × 5 sur la tête du rotor (sa couche), deux repères visuels. */
	private static void buildRotorPlatform(MinecraftServer server, int headId) {
		ShipEntity head = ship(server, headId);
		for (int x = -2; x <= 2; x++) {
			for (int z = -2; z <= 2; z++) {
				if (x != 0 || z != 0) {
					head.setBlockState(new BlockPos(x, 0, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				}
			}
		}
		head.setBlockState(new BlockPos(2, 1, -2), ModBlocks.WINDOW_BLOCK.defaultBlockState());
		head.setBlockState(new BlockPos(-2, 1, 2), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
	}

	/** Vaisseau : pont 3 × 3, rotor au centre (haut), batterie et cargo de part et d'autre ; renvoie son identifiant. */
	private static int[] spawnShip(MinecraftServer server) {
		ServerLevel level = server.overworld();
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x <= 2; x++) {
			for (int z = 0; z <= 2; z++) {
				storage.setBlockState(new BlockPos(x, 0, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
			}
		}
		storage.setBlockState(SHIP_BASE, ModBlocks.ROTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
		storage.setBlockState(new BlockPos(0, 1, 1), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(2, 1, 1), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		ShipEntity ship = ShipEntity.create(level, storage, SHIP_ORIGIN);
		if (!level.addFreshEntity(ship)) {
			throw new AssertionError("vaisseau refusé");
		}
		((BatteryBlockEntity) ship.blockEntityHost().get(new BlockPos(0, 1, 1))).setStored(BlockDefinitions.BATTERY.capacityMWh());
		((CargoContainerBlockEntity) ship.blockEntityHost().get(new BlockPos(2, 1, 1))).setItem(0, new ItemStack(ModItems.STEEL_PLATE, 2));
		return new int[] {ship.getId()};
	}

	static int awaitHead(ClientGameTestContext context, TestServerContext server, BlockPos basePos) {
		waitServer(context, server, s -> {
			UUID head = JointHeads.headShip(base(s, basePos));
			Entity entity = head == null ? null : s.overworld().getEntity(head);
			return entity instanceof ShipEntity ship && ship.dock().cluster() != null;
		}, 60, "tête jamais créée en " + basePos.toShortString());
		return server.computeOnServer(s -> s.overworld().getEntity(JointHeads.headShip(base(s, basePos))).getId());
	}

	private static int awaitShipHead(ClientGameTestContext context, TestServerContext server, int shipId) {
		waitServer(context, server, s -> {
			DockLink link = ship(s, shipId).dock().linkAt(DockLink.Kind.JOINT, SHIP_BASE);
			return link != null && ship(s, shipId).dock().cluster() != null;
		}, 60, "tête du vaisseau jamais créée");
		return server.computeOnServer(s -> s.overworld().getEntity(ship(s, shipId).dock().linkAt(DockLink.Kind.JOINT, SHIP_BASE).other().shipOrNull())
			.getId());
	}

	// --- Mesures (client) ---------------------------------------------------------------------------------------------

	/** Écart entre la face d'une base du monde ({@code face}) et la face arrière de la tête en rendu, fractions 0 à 0,75. */
	private static double[] worldGaps(Minecraft minecraft, int headId, Vector3d face) {
		ClientShipState head = state(minecraft, headId);
		double[] gaps = new double[4];
		for (int i = 0; i < 4; i++) {
			ShipTransform pose = head.renderTransform(i * 0.25F);
			gaps[i] = pose.localToWorld(0.5, 0.0, 0.5, new Vector3d()).distance(face);
		}
		return gaps;
	}

	/** Écart entre la face de la base (vaisseau) et la face arrière de la tête, dans leurs poses de rendu. */
	private static double[] shipGaps(Minecraft minecraft, int shipId, int headId) {
		ClientShipState ship = state(minecraft, shipId);
		ClientShipState head = state(minecraft, headId);
		double[] gaps = new double[4];
		for (int i = 0; i < 4; i++) {
			float partial = i * 0.25F;
			Vector3d baseFace = ship.renderTransform(partial).localToWorld(SHIP_BASE.getX() + 0.5, SHIP_BASE.getY() + 1.0, SHIP_BASE.getZ() + 0.5,
				new Vector3d());
			Vector3d headFace = head.renderTransform(partial).localToWorld(0.5, 0.0, 0.5, new Vector3d());
			gaps[i] = baseFace.distance(headFace);
		}
		return gaps;
	}

	/** Extension de rendu du piston et écart entre le bout du tube (monde) et la face de la base, pire des fractions d'image. */
	static double[] tubeCheck(Minecraft minecraft, int headId, Vector3d face) {
		ClientDocking.PistonHead head = ClientDocking.pistonHead(headId);
		if (head == null) {
			throw new AssertionError("tête de piston inconnue du client");
		}
		ClientShipState state = state(minecraft, headId);
		double value = 0.0;
		double worst = 0.0;
		LocalTransform toHead = head.joint().zero().inverse();
		for (int i = 0; i < 4; i++) {
			float partial = i * 0.25F;
			value = ClientDocking.renderValue(head, partial);
			Vector3d end = toHead.apply(new Vector3d(head.joint().axis().origin()).fma(-value, head.joint().axis().axis()), new Vector3d());
			worst = Math.max(worst, state.renderTransform(partial).localToWorld(end, new Vector3d()).distance(face));
		}
		return new double[] {value, worst};
	}

	private static ClientShipState state(Minecraft minecraft, int id) {
		ShipEntity ship = ShipManager.get(minecraft.level).byId(id);
		if (ship == null || !(ship.getClientExtension() instanceof ClientShipState state)) {
			throw new AssertionError("vaisseau " + id + " absent côté client");
		}
		return state;
	}

	// --- Outils ---------------------------------------------------------------------------------------------------------

	static JointBaseBlockEntity base(MinecraftServer server, BlockPos pos) {
		if (!(server.overworld().getBlockEntity(pos) instanceof JointBaseBlockEntity base)) {
			throw new AssertionError("base absente en " + pos.toShortString());
		}
		return base;
	}

	static ShipEntity ship(MinecraftServer server, int id) {
		ShipEntity ship = ShipManager.get(server.overworld()).byId(id);
		if (ship == null) {
			throw new AssertionError("vaisseau " + id + " introuvable");
		}
		return ship;
	}

	static void waitServer(ClientGameTestContext context, TestServerContext server, java.util.function.Predicate<MinecraftServer> condition,
			int maxTicks, String failure) {
		for (int tick = 0; tick < maxTicks; tick++) {
			if (server.computeOnServer(condition::test)) {
				return;
			}
			context.waitTick();
		}
		throw new AssertionError(failure);
	}

	/** Place la caméra (spectateur) en {@code eye}, tournée vers {@code target}. */
	private static void look(TestServerContext server, Vec3 eye, Vec3 target) {
		Vec3 d = target.subtract(eye);
		float yaw = (float) (Mth.atan2(-d.x, d.z) * Mth.RAD_TO_DEG);
		float pitch = (float) (-Mth.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)) * Mth.RAD_TO_DEG);
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f %.2f %.2f", eye.x, eye.y - 1.62, eye.z, yaw, pitch));
	}
}
