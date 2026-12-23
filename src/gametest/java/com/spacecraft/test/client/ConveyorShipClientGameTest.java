package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.logistics.ConveyorTubeBlock;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ComponentSource;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Réseau de tubes convoyeurs construit à bord comme en survie, vu du client (retour de jeu du 2026-10-22 : « le tube se
 * connecte mal », les ressources passent mais le tube est dessiné déconnecté ; captures dans
 * build/run/clientGameTest/screenshots). Sur le pont d'un vaisseau, côté serveur et par le contexte de grille (outil de
 * construction, soudeuse) : une ligne de cinq tubes posés en squelette puis soudés un par un, un cargo et une raffinerie posés
 * après les tubes des extrémités, une colonne de deux tubes surmontée d'une jonction, une branche posée puis retirée, un tube
 * laissé en squelette. Le vaisseau est ensuite incliné (comme sur la capture du joueur). Capture
 * {@code convoyeurs_01_vaisseau_incline}, puis vérification sur les blocs reçus par le client : chaque tube montre un bras
 * vers une face si et seulement si le réseau y voit une liaison, et le client a exactement les états du serveur.
 */
public class ConveyorShipClientGameTest implements FabricClientGameTest {
	private static final BlockPos ORIGIN = new BlockPos(0, -54, 0);

	/** Source de composants inépuisable mais non créative : squelette à la pose, soudure par paliers. */
	private static final ComponentSource STOCKED = new ComponentSource() {
		@Override
		public boolean tryTake(Item item) {
			return true;
		}

		@Override
		public boolean canAccept(Item item) {
			return true;
		}

		@Override
		public void reserve(Item item) {
		}

		@Override
		public void commit() {
		}

		@Override
		public boolean infinite() {
			return false;
		}

		@Override
		public boolean receivesItems() {
			return false;
		}
	};

	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		boolean gravity = ShipSettings.gravityEnabled;
		context.runOnClient(minecraft -> HudVisibility.hide(minecraft, true));
		try (TestSingleplayerContext world = context.worldBuilder().create()) {
			TestServerContext server = world.getServer();
			world.getConnection().waitForChunksRender();
			server.runCommand("time set noon");
			server.runCommand("weather clear");
			server.runCommand("gamerule advance_time false");
			server.runCommand("gamemode spectator @a");
			server.runOnServer(s -> ShipSettings.gravityEnabled = false);
			int id = server.computeOnServer(ConveyorShipClientGameTest::buildShip);
			context.waitTicks(5);
			// Incliné comme sur la capture du joueur, une fois le vaisseau suivi par le client.
			server.runOnServer(s -> {
				ShipEntity ship = ship(s, id);
				ship.setPose(ship.getTransform().position(), new Quaterniond().rotationZ(Math.toRadians(28.0)).rotateX(Math.toRadians(-16.0)));
				ship.setVelocity(new Vector3d());
				ship.setAngularVelocity(new Vector3d());
			});
			look(server, new Vec3(3.5, -47.5, 11.0), new Vec3(3.0, -51.5, 2.0));
			context.waitTicks(20);
			world.getConnection().waitForChunksRender();
			Shots.take(context, "convoyeurs_01_vaisseau_incline");
			look(server, new Vec3(7.5, -48.5, 7.0), new Vec3(3.0, -51.5, 2.0));
			context.waitTicks(10);
			world.getConnection().waitForChunksRender();
			Shots.take(context, "convoyeurs_02_gros_plan");

			List<String> serverStates = server.computeOnServer(s -> describeTubes(ship(s, id).getStorage()));
			String report = context.computeOnClient(minecraft -> {
				ShipEntity ship = ShipManager.get(minecraft.level).byId(id);
				if (ship == null) {
					return "le client ne voit pas le vaisseau";
				}
				List<String> problems = mismatches(ship.getStorage());
				List<String> clientStates = describeTubes(ship.getStorage());
				if (!clientStates.equals(serverStates)) {
					problems.add("états des tubes du client différents de ceux du serveur :\n    client " + clientStates + "\n    serveur " + serverStates);
				}
				return problems.isEmpty() ? null : String.join("\n  ", problems);
			});
			if (report != null) {
				throw new AssertionError("Bras des tubes vus du client :\n  " + report);
			}
			SpaceCraft.LOGGER.info("[ConveyorShipTest] {} tubes cohérents côté client (bras ⇔ liaisons, mêmes états que le serveur)", serverStates.size());
			server.runOnServer(s -> ship(s, id).discard());
		} finally {
			ShipSettings.gravityEnabled = gravity;
		}
	}

	/** Pont 7 × 5 d'armure légère, puis le réseau posé et soudé à bord dans l'ordre d'un joueur. */
	private static int buildShip(MinecraftServer server) {
		ServerLevel level = server.overworld();
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 6, 0, 4)) {
			storage.setBlockState(pos, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		ShipEntity ship = ShipEntity.create(level, storage, ORIGIN);
		if (!level.addFreshEntity(ship)) {
			throw new AssertionError("vaisseau refusé");
		}
		GridContext grid = ship.gridContext();
		for (int x = 1; x <= 5; x++) {
			build(ship, grid, new BlockPos(x, 1, 2), tube(), true);
		}
		build(ship, grid, new BlockPos(0, 1, 2), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(), true);
		// Raffinerie de 2×4×2 (fiche 02) tournée face à l'ouest : son port du bas de la façade (case (1,0,0)) en (6, 1, 2), contre le
		// dernier tube ; posée par sa case principale, comme l'outil.
		var refinery = (com.spacecraft.content.block.machine.MultiCellMachineBlock) ModBlocks.REFINERY;
		var facingWest = com.spacecraft.content.block.armor.shape.ShapeOrientation.WEST_UP;
		var cells = refinery.spec().footprint();
		BlockPos refineryMain = new BlockPos(6, 1, 2).subtract(cells.offset(facingWest, cells.part(1, 0, 0)));
		build(ship, grid, refineryMain, refinery.mainState(facingWest), true);
		build(ship, grid, new BlockPos(3, 2, 2), tube(), true);
		build(ship, grid, new BlockPos(3, 3, 2), tube(), true);
		build(ship, grid, new BlockPos(3, 4, 2), ModBlocks.CONVEYOR_JUNCTION.defaultBlockState(), true);
		build(ship, grid, new BlockPos(1, 1, 3), tube(), true);
		ship.setBlockState(new BlockPos(1, 1, 3), Blocks.AIR.defaultBlockState());
		build(ship, grid, new BlockPos(5, 1, 3), tube(), false);
		return ship.getId();
	}

	private static BlockState tube() {
		return ModBlocks.CONVEYOR_TUBE.defaultBlockState();
	}

	/** Pose en squelette (forme de pose lue dans le vaisseau, comme l'outil de construction), puis soudure complète si demandé. */
	private static void build(ShipEntity ship, GridContext grid, BlockPos pos, BlockState state, boolean weld) {
		BlockState placed = state.getBlock() instanceof ConveyorTubeBlock
			? ConveyorTubeBlock.withConnections(state, side -> ship.getBlockState(pos.relative(side))) : state;
		if (!ConstructionService.placeFrame(grid, pos, placed, STOCKED, null, ItemStack.EMPTY).placed()) {
			throw new AssertionError("pose refusée en " + pos.toShortString());
		}
		for (int tick = 0; weld && tick < 4000 && !BuildStage.isComplete(ship.getBlockState(pos)); tick++) {
			ConstructionService.weld(grid, pos, STOCKED, 50.0F);
		}
	}

	/** Écarts « bras affiché ⇔ liaison du réseau » des tubes du stockage (règle des constructeurs de réseaux). */
	private static List<String> mismatches(ShipBlockStorage storage) {
		List<String> problems = new ArrayList<>();
		storage.forEachBlock((x, y, z, state) -> {
			if (!(state.getBlock() instanceof ConveyorTubeBlock)) {
				return;
			}
			BlockPos pos = new BlockPos(x, y, z);
			for (Direction side : Direction.values()) {
				BlockState neighbour = storage.getBlockState(pos.relative(side));
				boolean linked = ConveyorConnectable.connects(state, side) && ConveyorConnectable.connects(neighbour, side.getOpposite());
				if (state.getValue(ConveyorTubeBlock.PROPERTY_BY_DIRECTION.get(side)) != linked) {
					problems.add(String.format(Locale.ROOT, "tube %s (%s) côté %s : bras %s, voisin %s", pos.toShortString(),
						BuildStage.of(state).getSerializedName(), side.getSerializedName(), linked ? "absent" : "affiché", neighbour.isAir() ? "air"
							: BuiltInRegistries.BLOCK.getKey(neighbour.getBlock()).getPath()));
				}
			}
		});
		return problems;
	}

	/** États des tubes, triés par position (comparaison client / serveur). */
	private static List<String> describeTubes(ShipBlockStorage storage) {
		List<String> states = new ArrayList<>();
		storage.forEachBlock((x, y, z, state) -> {
			if (state.getBlock() instanceof ConveyorTubeBlock) {
				states.add(new BlockPos(x, y, z).toShortString() + "=" + state);
			}
		});
		states.sort(String::compareTo);
		return states;
	}

	private static ShipEntity ship(MinecraftServer server, int id) {
		ShipEntity ship = ShipManager.get(server.overworld()).byId(id);
		if (ship == null) {
			throw new AssertionError("Vaisseau " + id + " introuvable");
		}
		return ship;
	}

	/** Caméra (spectateur) en {@code eye}, tournée vers {@code target}. */
	private static void look(TestServerContext server, Vec3 eye, Vec3 target) {
		Vec3 d = target.subtract(eye);
		float yaw = (float) (Mth.atan2(-d.x, d.z) * Mth.RAD_TO_DEG);
		float pitch = (float) (-Mth.atan2(d.y, Math.sqrt(d.x * d.x + d.z * d.z)) * Mth.RAD_TO_DEG);
		server.runCommand(String.format(Locale.ROOT, "tp @a %.2f %.2f %.2f %.2f %.2f", eye.x, eye.y - 1.62, eye.z, yaw, pitch));
	}
}
