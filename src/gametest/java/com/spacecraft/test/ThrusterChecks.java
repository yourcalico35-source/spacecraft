package com.spacecraft.test;

import com.spacecraft.combat.CrashBlasts;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.WeaponBlasts;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.logistics.ConveyorTubeBlock;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.multicell.FootprintPlacement;
import com.spacecraft.content.block.ship.FootprintThrusterBlock;
import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ChunkConstructionStore;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.logic.terminal.ConstructView;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.control.FlightModel;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.control.ShipController;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.physics.AtmosphereModel;
import com.spacecraft.ship.physics.BlockMass;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.tools.ToolVolume;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Contrôles communs des propulseurs à empreinte (fiches 07 à 09) : chaque méthode prend le bloc et mène un test entier dans la zone
 * de 8 × 8 × 8 (les vaisseaux en vol restent à distance des barrières). Toutes valent pour une empreinte sx × sy × sz quelconque
 * (petits 1×1×2, gros jusqu'à 4×3×4, {@code LargeThrusterGameTests}) : le bloc est posé de sorte que son empreinte, dans chaque
 * orientation, tienne dans la zone ; seule {@link #thrustWithoutTorque} (pont de 3 × 3 assemblé dans le monde) est réservée aux
 * petits, les gros passent par {@link #thrustOfAnySize}.
 */
final class ThrusterChecks {
	private ThrusterChecks() {
	}

	static void floor(GameTestHelper helper) {
		for (int x = 0; x < 8; x++) {
			for (int z = 0; z < 8; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
	}

	static void useOn(ServerPlayer player, BlockPos absolute, Direction face) {
		Vec3 hit = Vec3.atCenterOf(absolute).add(face.getStepX() * 0.5, face.getStepY() * 0.5, face.getStepZ() * 0.5);
		player.getMainHandItem().useOn(new UseOnContext(player, InteractionHand.MAIN_HAND, new BlockHitResult(hit, face, absolute, false)));
	}

	/** Case principale d'un propulseur d'orientation {@code orientation} dont l'empreinte posée a son coin minimal en {@code corner}. */
	static BlockPos fitted(Footprint footprint, ShapeOrientation orientation, BlockPos corner) {
		int[] box = footprint.bounds(orientation);
		return corner.offset(-box[0], -box[1], -box[2]);
	}

	/** Port d'un propulseur : case du modèle (x, y, z) et face du modèle. */
	record Port(int x, int y, int z, Direction face) {
	}

	/** Ports d'un propulseur dont tous les ports sont sur la case principale : {@code faces}, faces du modèle. */
	static Set<Port> onMain(Block block, Set<Direction> faces) {
		Footprint footprint = FootprintThrusters.footprint(block);
		int main = footprint.mainPart();
		Set<Port> ports = new java.util.HashSet<>();
		for (Direction face : faces) {
			ports.add(new Port(footprint.x(main), footprint.y(main), footprint.z(main), face));
		}
		return ports;
	}

	static AABB zone(GameTestHelper helper) {
		return new AABB(Vec3.atCenterOf(helper.absolutePos(BlockPos.ZERO)), Vec3.atCenterOf(helper.absolutePos(new BlockPos(7, 7, 7)))).inflate(3.0);
	}

	static void clearGroundItems(GameTestHelper helper) {
		helper.getLevel().getEntitiesOfClass(ItemEntity.class, zone(helper)).forEach(ItemEntity::discard);
	}

	/** Indice de la case avant (z = 0 du modèle) de la colonne de la case principale : la bouche qui fait face à la case principale. */
	static int frontOfMain(Footprint footprint) {
		int m = footprint.mainPart();
		return footprint.part(footprint.x(m), footprint.y(m), 0);
	}

	/** Case voisine du port {@code port} (case et face du modèle) d'un propulseur de case principale {@code main}. */
	static BlockPos beside(Footprint footprint, BlockPos main, ShapeOrientation orientation, Port port) {
		BlockPos cell = footprint.cell(main, orientation, footprint.part(port.x(), port.y(), port.z()));
		return cell.relative(orientation.rotation().apply(port.face()));
	}

	/** Toutes les cases d'un propulseur de platine {@code main}, orientation {@code orientation}, au palier {@code stage}. */
	static void assertWhole(GameTestHelper helper, Block block, BlockPos main, ShapeOrientation orientation, BuildStage stage, String what) {
		Footprint footprint = FootprintThrusters.footprint(block);
		for (int part = 0; part < footprint.parts(); part++) {
			BlockPos cell = footprint.cell(main, orientation, part);
			BlockState state = helper.getBlockState(cell);
			helper.assertTrue(FootprintThrusters.block(block).isCell(state, orientation, part), what + " : case " + part + " en " + cell.toShortString()
				+ " = " + state);
			helper.assertValueEqual(BuildStage.of(state), stage, what + " : palier de la case " + part);
		}
	}

	static void assertGone(GameTestHelper helper, Block block, BlockPos main, ShapeOrientation orientation, String what) {
		Footprint footprint = FootprintThrusters.footprint(block);
		for (int part = 0; part < footprint.parts(); part++) {
			BlockPos cell = footprint.cell(main, orientation, part);
			helper.assertTrue(helper.getBlockState(cell).isAir(), what + " : case " + part + " restée en " + cell.toShortString());
		}
	}

	private static void select(ServerPlayer player, Block block) {
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
		ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(block), ConstructionSelectPayload.AUTO);
	}

	private static void look(ServerPlayer player, float yaw, float pitch) {
		player.setYRot(yaw);
		player.setYHeadRot(yaw);
		player.setXRot(pitch);
	}

	// --- Pose ---------------------------------------------------------------------------------------------

	/**
	 * Pose : outil en survie contre la face sud d'une pierre (dos contre la face, tuyère au sud, squelette, une unité, entrée sur la
	 * case principale, résolue comme l'outil par {@link FootprintThrusters#mainAgainst} : la case visée pour un petit, la case
	 * principale de l'empreinte centrée sur elle pour un gros) ; même face visée en plongée et contre-plongée à 60°, de biais (lacet à
	 * 60° du nord) et de biais en plongée, à l'outil puis par l'objet : toujours {@code SOUTH_UP} ; en créatif sur le sol, les 24
	 * orientations imposées ; l'objet sur le sol pose le propulseur debout, tuyère en haut.
	 */
	static void placement(GameTestHelper helper, Block block) {
		floor(helper);
		FootprintThrusterBlock thruster = FootprintThrusters.block(block);
		Footprint footprint = FootprintThrusters.footprint(block);
		helper.assertValueEqual(footprint.z(footprint.mainPart()), footprint.sizeZ() - 1, "case principale = platine, sur la tranche du dos");
		BlockPos wall = new BlockPos(3, 2, 1);
		helper.setBlock(wall, Blocks.STONE);
		// Contre le mur, l'empreinte d'un gros tient entre x = 1 et 5, y = 1 et 3, z = 2 et 5 : à l'écart du joueur (z = 6).
		BlockPos main = FootprintThrusters.mainAgainst(block, wall.south(), Direction.SOUTH);
		// Attendu indépendant du solveur pour les 1×1×L : la platine occupe la case visée, contre le mur.
		boolean thin = footprint.sizeX() == 1 && footprint.sizeY() == 1;
		if (thin) {
			helper.assertValueEqual(main, wall.south(), "1×1×" + footprint.sizeZ() + " : platine contre le mur");
		}
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(3, 1, 6));
		try {
			look(player, 180.0F, 0.0F);
			select(player, block);
			Item first = ConstructionDefinitions.get(block).unit(0);
			ConstructionTests.give(player, first, 1);
			useOn(player, helper.absolutePos(wall), Direction.SOUTH);
			assertWhole(helper, block, main, ShapeOrientation.SOUTH_UP, BuildStage.FRAME, "survie, contre le mur");
			helper.assertValueEqual(ConstructionTests.count(player, first), 0, "une unité");
			helper.assertTrue(ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(main)) != null, "entrée sur la platine");
			helper.setBlock(main, Blocks.AIR);
			assertGone(helper, block, main, ShapeOrientation.SOUTH_UP, "retrait de la platine");

			player.setGameMode(GameType.CREATIVE);
			float[][] looks = {{180.0F, 60.0F}, {180.0F, -60.0F}, {240.0F, 0.0F}, {125.0F, 30.0F}};
			for (boolean tool : new boolean[] {true, false}) {
				for (float[] angles : looks) {
					String what = (tool ? "outil" : "objet") + ", lacet " + angles[0] + ", tangage " + angles[1];
					look(player, angles[0], angles[1]);
					if (tool) {
						select(player, block);
					} else {
						player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(block.asItem()));
					}
					useOn(player, helper.absolutePos(wall), Direction.SOUTH);
					assertWhole(helper, block, main, ShapeOrientation.SOUTH_UP, BuildStage.COMPLETE, what);
					helper.setBlock(main, Blocks.AIR);
					assertGone(helper, block, main, ShapeOrientation.SOUTH_UP, what + " : retrait");
				}
			}
			helper.setBlock(wall, Blocks.AIR);
			look(player, 180.0F, 0.0F);
			// Sur le sol, case visée (3, 1, 3) : l'empreinte centrée sur elle tient entre x, z = 1 et 5 et y = 1 et 4, à l'écart du joueur.
			BlockPos clicked = new BlockPos(3, 0, 3);
			select(player, block);
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				helper.assertTrue(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(block),
					ConstructionSelectPayload.AUTO, (byte) orientation.ordinal()), "orientation refusée : " + orientation);
				useOn(player, helper.absolutePos(clicked), Direction.UP);
				BlockState placed = helper.getBlockState(clicked.above());
				helper.assertTrue(placed.is(block) && FootprintBlock.orientation(placed) == orientation, orientation + " : " + placed);
				BlockPos placedMain = thruster.mainCell(placed, clicked.above());
				helper.assertValueEqual(placedMain, FootprintPlacement.solve(footprint, orientation, clicked.above(), Direction.UP).main(),
					orientation + " : case principale du solveur");
				assertWhole(helper, block, placedMain, orientation, BuildStage.COMPLETE, orientation.getSerializedName());
				helper.setBlock(placedMain, Blocks.AIR);
				assertGone(helper, block, placedMain, orientation, orientation + " retiré");
			}
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(block.asItem()));
			useOn(player, helper.absolutePos(clicked), Direction.UP);
			BlockPos upright = FootprintThrusters.mainAgainst(block, clicked.above(), Direction.UP);
			if (thin) {
				helper.assertValueEqual(upright, clicked.above(), "1×1×" + footprint.sizeZ() + " : platine sur le sol");
			}
			BlockState item = helper.getBlockState(upright);
			helper.assertTrue(item.is(block) && FootprintBlock.orientation(item) == ShapeOrientation.UP_NORTH, "objet sur le sol : " + item);
			helper.assertTrue(thruster.isMain(item), "objet sur le sol : platine contre le sol, en " + upright.toShortString());
			assertWhole(helper, block, upright, ShapeOrientation.UP_NORTH, BuildStage.COMPLETE, "objet de bloc");
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	// --- Conservation -------------------------------------------------------------------------------------

	/**
	 * Meulage (survie) par chacune des cases : tout le propulseur disparaît, la liste est rendue exactement une fois. Empreinte
	 * tuyère à l'ouest, coin minimal en (1, 1, 1) : elle tient jusqu'en (4, 4, 4), loin du joueur.
	 */
	static void grindingAnyCell(GameTestHelper helper, Block block) {
		ShapeOrientation orientation = ShapeOrientation.WEST_UP;
		Footprint footprint = FootprintThrusters.footprint(block);
		BlockPos main = fitted(footprint, orientation, new BlockPos(1, 1, 1));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 1, 6));
		try {
			Map<Item, Integer> list = ConstructionTests.listOf(block);
			for (int part = 0; part < footprint.parts(); part++) {
				player.getInventory().clearContent();
				helper.setBlock(main, FootprintThrusters.block(block).mainState(orientation));
				assertWhole(helper, block, main, orientation, BuildStage.COMPLETE, "pose avant le meulage par la case " + part);
				BlockPos cell = footprint.cell(main, orientation, part);
				GridContext context = ConstructionTests.context(helper, cell);
				ConstructionTests.grind(context, helper.absolutePos(cell), new PlayerComponentSource(player), player, 20_000);
				assertGone(helper, block, main, orientation, "meulage par la case " + part);
				helper.assertTrue(ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(main)) == null, "entrée restée (case " + part + ")");
				for (Map.Entry<Item, Integer> entry : list.entrySet()) {
					helper.assertValueEqual(ConstructionTests.count(player, entry.getKey()) + TopologyTests.droppedItems(helper, zone(helper), entry.getKey()),
						entry.getValue(), "rendu une fois par la case " + part + " : " + entry.getKey());
				}
				helper.assertValueEqual(ConstructionTests.count(player, block.asItem()) + TopologyTests.droppedItems(helper, zone(helper), block.asItem()), 0,
					"objet du bloc (case " + part + ")");
				clearGroundItems(helper);
			}
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * Casse créative de chacune des cases : tout le propulseur disparaît, sans objet. Empreinte debout, coin minimal en (1, 1, 1)
	 * (jusqu'en (4, 4, 3)) ; le joueur, en (3, 1, 5), est hors de l'empreinte et à portée de chaque case.
	 */
	static void creativeBreakAnyCell(GameTestHelper helper, Block block) {
		ShapeOrientation orientation = ShapeOrientation.UP_NORTH;
		Footprint footprint = FootprintThrusters.footprint(block);
		BlockPos main = fitted(footprint, orientation, new BlockPos(1, 1, 1));
		ServerPlayer creative = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(3, 1, 5));
		try {
			for (int part = 0; part < footprint.parts(); part++) {
				helper.setBlock(main, FootprintThrusters.block(block).mainState(orientation));
				assertWhole(helper, block, main, orientation, BuildStage.COMPLETE, "pose avant la casse de la case " + part);
				BlockPos cell = footprint.cell(main, orientation, part);
				creative.gameMode.handleBlockBreakAction(helper.absolutePos(cell), ServerboundPlayerActionPacket.Action.START_DESTROY_BLOCK,
					Direction.UP, helper.getLevel().getMaxY(), part + 1);
				assertGone(helper, block, main, orientation, "casse de la case " + part);
				helper.assertValueEqual(TopologyTests.droppedItems(helper, zone(helper), block.asItem()), 0, "objet du bloc lâché (case " + part + ")");
				clearGroundItems(helper);
			}
		} finally {
			ConstructionTests.remove(helper, creative);
		}
		helper.succeed();
	}

	// --- Ports, orientation --------------------------------------------------------------------------------------

	/** Ports tous sur la case principale ({@code modelPorts} : faces du modèle), voir {@link #portsAt}. */
	static void ports(GameTestHelper helper, Block block, Set<Direction> modelPorts) {
		portsAt(helper, block, onMain(block, modelPorts));
	}

	/**
	 * Ports : ceux de la définition sont exactement {@code expected} (case et face du modèle), tous sur la tranche du dos (z = profondeur
	 * − 1), jamais sur la face avant ; dans chacune des 24 orientations, un tube contre chacune des faces de l'enveloppe a un bras vers le
	 * propulseur exactement sur ces ports, jamais par la tuyère.
	 */
	static void portsAt(GameTestHelper helper, Block block, Set<Port> expected) {
		FootprintThrusterBlock thruster = FootprintThrusters.block(block);
		Footprint footprint = FootprintThrusters.footprint(block);
		int back = footprint.sizeZ() - 1;
		Set<Port> declared = new java.util.HashSet<>();
		for (int part = 0; part < footprint.parts(); part++) {
			for (Direction face : Direction.values()) {
				if (thruster.spec().hasPort(part, face)) {
					helper.assertValueEqual(footprint.z(part), back, "port hors de la tranche du dos : case " + part + ", " + face);
					helper.assertTrue(face != Direction.NORTH, "port sur la face avant : case " + part);
					declared.add(new Port(footprint.x(part), footprint.y(part), footprint.z(part), face));
				}
			}
		}
		helper.assertValueEqual(declared, expected, "ports déclarés");
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			BlockPos main = fitted(footprint, orientation, new BlockPos(1, 1, 1));
			helper.setBlock(main, thruster.mainState(orientation));
			assertWhole(helper, block, main, orientation, BuildStage.COMPLETE, orientation + " : pose");
			int arms = 0;
			for (int part = 0; part < footprint.parts(); part++) {
				BlockPos cell = footprint.cell(main, orientation, part);
				for (Direction modelFace : Direction.values()) {
					if (!footprint.onEnvelope(part, modelFace)) {
						continue;
					}
					Direction side = orientation.rotation().apply(modelFace);
					BlockPos tubePos = cell.relative(side);
					helper.setBlock(tubePos, ModBlocks.CONVEYOR_TUBE);
					boolean arm = helper.getBlockState(tubePos).getValue(ConveyorTubeBlock.PROPERTY_BY_DIRECTION.get(side.getOpposite()));
					boolean wanted = expected.contains(new Port(footprint.x(part), footprint.y(part), footprint.z(part), modelFace));
					helper.assertValueEqual(arm, wanted, orientation + " : bras du tube contre la case " + part + ", face du modèle " + modelFace);
					helper.assertTrue(!(modelFace == Direction.NORTH && arm), orientation + " : bras par la tuyère");
					arms += arm ? 1 : 0;
					helper.setBlock(tubePos, Blocks.AIR);
				}
			}
			helper.assertValueEqual(arms, expected.size(), orientation + " : bras vers les ports");
			helper.setBlock(main, Blocks.AIR);
			assertGone(helper, block, main, orientation, orientation + " : retrait");
		}
		helper.succeed();
	}

	/**
	 * Tuyère = avant tourné du modèle, dans les 24 orientations : la block entity (sur la case principale) rend
	 * {@code orientation.north()} ; la case avant de la colonne de la case principale est à profondeur − 1 cases d'elle dans cette
	 * direction ; toutes les cases rendent la même direction.
	 */
	static void nozzleInEveryOrientation(GameTestHelper helper, Block block) {
		FootprintThrusterBlock thruster = FootprintThrusters.block(block);
		Footprint footprint = FootprintThrusters.footprint(block);
		int m = footprint.mainPart();
		int frontOfMain = footprint.part(footprint.x(m), footprint.y(m), 0);
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			BlockPos main = fitted(footprint, orientation, new BlockPos(1, 1, 1));
			helper.setBlock(main, thruster.mainState(orientation));
			helper.assertValueEqual(helper.getBlockEntity(main, ThrusterBlockEntity.class).nozzle(), orientation.north(), orientation + " : tuyère");
			BlockPos front = main.relative(orientation.north(), footprint.z(m));
			helper.assertTrue(thruster.isCell(helper.getBlockState(front), orientation, frontOfMain), orientation + " : case avant");
			for (int part = 0; part < footprint.parts(); part++) {
				helper.assertValueEqual(SEBlock.facing(helper.getBlockState(footprint.cell(main, orientation, part))), orientation.north(),
					orientation + " : avant lu sur la case " + part);
			}
			helper.setBlock(main, Blocks.AIR);
		}
		helper.succeed();
	}

	// --- Poussée, couple, masse ---------------------------------------------------------------------------------

	/**
	 * En apesanteur, sans gyroscope : propulseur monté hors de l'axe (coin arrière-est du pont), tuyère au sud, alimenté par
	 * {@code supply} (batterie toujours présente ; réservoir d'H2 pour l'hydrogène). Poussée seulement vers le nord, égale à poussée
	 * maximale × efficacité dans l'air × énergie (électriques) ou × carburant servi (hydrogène : 1) ; une commande « avant » dosée pour
	 * environ 1 m/s fait avancer le vaisseau vers le nord sans dérive ni rotation, mesuré avant tout contact.
	 */
	static void thrustWithoutTorque(GameTestHelper helper, Block block, Consumer<BlockPos> supply) {
		ThrusterType type = FootprintThrusters.block(block).type();
		BlockDefinitions.ThrusterDefinition definition = FootprintThrusters.block(block).definition();
		for (int x = 2; x <= 4; x++) {
			for (int z = 2; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 2, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		Cockpits.place(helper, new BlockPos(3, 3, 2), Direction.NORTH);
		helper.setBlock(new BlockPos(2, 3, 2), ModBlocks.BATTERY);
		helper.getBlockEntity(new BlockPos(2, 3, 2), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		BlockPos mount = new BlockPos(4, 3, 4);
		helper.setBlock(mount, FootprintThrusters.state(block, Direction.SOUTH));
		for (BlockPos cell : FootprintThrusters.cells(block, mount, Direction.SOUTH)) {
			helper.assertTrue(helper.getBlockState(cell).is(block), "case du propulseur absente en " + cell.toShortString());
		}
		supply.accept(mount);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(3, 2, 3)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		Vector3d com = new Vector3d(ship.getCenterOfMass());
		BlockPos localMount = PressureTests.local(helper, ship, mount);
		helper.assertTrue(Math.abs(localMount.getX() + 0.5 - com.x) > 0.2 || Math.abs(localMount.getY() + 0.5 - com.y) > 0.2,
			"propulseur à monter hors de l'axe : centre de masse " + com + ", platine " + localMount.toShortString());
		float[] nudge = new float[1];
		helper.runAfterDelay(2, () -> {
			FlightModel model = ShipController.flightModel(ship);
			double max = definition.maxThrustN();
			double expected = type.usesHydrogen() ? max
				: max * type.efficiency(AtmosphereModel.density(helper.getLevel(), ship.getY()))
					* ShipController.powerFactor(ship.blockEntityHost().grid().power().lastReport());
			helper.assertTrue(expected > 0.0, "poussée attendue nulle");
			for (Direction direction : Direction.values()) {
				double thrust = model.maxThrust()[direction.ordinal()];
				double wanted = direction == Direction.NORTH ? expected : 0.0;
				helper.assertTrue(Math.abs(thrust - wanted) <= 1.0e-6 * expected, "poussée disponible vers " + direction + " : " + thrust + ", attendu "
					+ wanted);
			}
			// Commande dosée pour gagner environ 1 m/s en 4 ticks (0,2 s) : le vaisseau reste loin des barrières de la zone.
			nudge[0] = (float) Math.clamp(model.mass() / (0.2 * expected), 0.01, 1.0);
		});
		for (int tick = 3; tick <= 6; tick++) {
			helper.runAfterDelay(tick, () -> ship.applyPilotInput(new PilotInput(0, 0, nudge[0], 0, 0, 0), false));
		}
		helper.runAfterDelay(7, () -> {
			helper.assertValueEqual(ship.getCollisionBody().lastContactCount(), 0, "mesure à faire avant tout contact");
			helper.assertTrue(ship.getVelocity().z() < -0.3, "le vaisseau doit avancer vers le nord : " + ship.getVelocity());
			helper.assertTrue(Math.abs(ship.getVelocity().x()) < 1.0e-9 && Math.abs(ship.getVelocity().y()) < 1.0e-9, "dérive latérale : "
				+ ship.getVelocity());
			helper.assertTrue(ship.getAngularVelocity().length() < 1.0e-9, "propulseur hors de l'axe : rotation " + ship.getAngularVelocity());
			ship.discard();
			helper.succeed();
		});
	}

	/**
	 * Poussée d'un propulseur de toute taille, en apesanteur, sans gyroscope : vaisseau construit dans un stockage (plaque d'armure
	 * légère contre tout le dos du propulseur, poste et batterie pleine dans la plaque, propulseur tuyère au sud monté contre elle par
	 * {@link FootprintThrusters#mainAgainst}), apparu au-dessus des barrières (coin minimal en (1, 11, 1) : aucun contact possible).
	 * {@code tankOn} : réservoir d'H2 de 1 000 L posé contre cette face du modèle (case et face d'un port, ou non), ou aucun.
	 * <ul>
	 *   <li>{@code fed} : poussée disponible seulement vers le nord, égale à poussée maximale de la définition du bloc × efficacité dans
	 *       l'air × énergie (électriques) ou × carburant servi (hydrogène : 1) ; une commande « avant » dosée pour environ 1 m/s fait
	 *       avancer le vaisseau vers le nord sans dérive ni rotation, sans contact ; l'H2 brûlé est celui de la commande servie au
	 *       débit du bloc ({@link BlockDefinitions#hydrogenFlow} : 10 L/tick à plein régime pour le petit, 66,7 pour le gros) :
	 *       l'impulsion reçue valant Σ commande × poussée maximale × 0,05 s, masse × vitesse ÷ (poussée maximale × 0,05 s) × débit ;</li>
	 *   <li>sinon : aucune poussée disponible, le vaisseau ne bouge pas et le réservoir garde son H2.</li>
	 * </ul>
	 */
	static void thrustOfAnySize(GameTestHelper helper, Block block, @org.jspecify.annotations.Nullable Port tankOn, boolean fed) {
		FootprintThrusterBlock thruster = FootprintThrusters.block(block);
		Footprint footprint = thruster.spec().footprint();
		ThrusterType type = thruster.type();
		BlockDefinitions.ThrusterDefinition definition = thruster.definition();
		ShapeOrientation orientation = FootprintThrusters.orientation(Direction.SOUTH);
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockPos main = FootprintThrusters.mainAgainst(block, new BlockPos(0, 0, 1), Direction.SOUTH);
		FootprintThrusters.put(storage, block, main, Direction.SOUTH);
		// Plaque d'armure au nord du dos (z = 0), sur toute la section du propulseur.
		java.util.List<BlockPos> plate = new java.util.ArrayList<>();
		for (BlockPos cell : FootprintThrusters.cells(block, main, Direction.SOUTH)) {
			if (cell.getZ() == 1) {
				plate.add(cell.north());
			}
		}
		plate.sort(java.util.Comparator.<BlockPos>comparingInt(pos -> pos.getY()).thenComparingInt(pos -> pos.getX()));
		for (BlockPos pos : plate) {
			storage.setBlockState(pos, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		// Poste de 6 cases au nord de la plaque : sa masse arrière contre la plaque, le siège une case plus au nord.
		BlockPos seat = plate.get(0).north(2);
		BlockPos batteryPos = plate.get(plate.size() - 1).north();
		Cockpits.put(storage, seat, Direction.NORTH);
		// Plaque d'une case : batterie au-dessus de la verrière du poste (sa masse arrière prend la case devant la plaque).
		BlockPos battery = batteryPos.equals(seat.south()) ? seat.above(2) : batteryPos;
		storage.setBlockState(battery, ModBlocks.BATTERY.defaultBlockState());
		BlockPos tank = null;
		if (tankOn != null) {
			BlockPos cell = footprint.cell(main, orientation, footprint.part(tankOn.x(), tankOn.y(), tankOn.z()));
			tank = cell.relative(orientation.rotation().apply(tankOn.face()));
			helper.assertTrue(storage.getBlockState(tank.getX(), tank.getY(), tank.getZ()).isAir(), "réservoir dans le propulseur en " + tank.toShortString());
			storage.setBlockState(tank, ModBlocks.HYDROGEN_TANK.defaultBlockState());
		}
		var bounds = storage.bounds();
		ShipEntity ship = DockingTests.spawn(helper, storage, new BlockPos(1 - bounds.minX(), 11 - bounds.minY(), 1 - bounds.minZ()));
		TopologyTests.hosted(helper, ship, battery, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		GasTankBlockEntity tankEntity = tank == null ? null : TopologyTests.hosted(helper, ship, tank, GasTankBlockEntity.class);
		double litres = 1_000.0;
		if (tankEntity != null) {
			tankEntity.setGasAmount(com.spacecraft.grid.gas.GasType.HYDROGEN, litres);
		}
		ship.wakeUp();
		Vector3d start = new Vector3d(ship.getTransform().position());
		float[] nudge = {0.05F};
		helper.runAfterDelay(2, () -> {
			FlightModel model = ShipController.flightModel(ship);
			double max = definition.maxThrustN();
			double expected = !fed ? 0.0 : type.usesHydrogen() ? max
				: max * type.efficiency(AtmosphereModel.density(helper.getLevel(), ship.getY()))
					* ShipController.powerFactor(ship.blockEntityHost().grid().power().lastReport());
			helper.assertTrue(!fed || expected > 0.0, "poussée attendue nulle");
			for (Direction direction : Direction.values()) {
				double thrust = model.maxThrust()[direction.ordinal()];
				double wanted = direction == Direction.NORTH ? expected : 0.0;
				helper.assertTrue(Math.abs(thrust - wanted) <= 1.0e-6 * Math.max(1.0, expected), "poussée disponible vers " + direction + " : " + thrust
					+ ", attendu " + wanted);
			}
			if (fed) {
				// Commande dosée pour gagner environ 1 m/s en 4 ticks (0,2 s).
				nudge[0] = (float) Math.clamp(model.mass() / (0.2 * expected), 0.01, 1.0);
			}
		});
		for (int tick = 3; tick <= 6; tick++) {
			helper.runAfterDelay(tick, () -> ship.applyPilotInput(new PilotInput(0, 0, nudge[0], 0, 0, 0), false));
		}
		// Commande relâchée au tick 7 : une entrée reste tenue quelques ticks, la poussée (et l'H2 brûlé) s'arrête là.
		helper.runAfterDelay(7, () -> ship.applyPilotInput(new PilotInput(0, 0, 0, 0, 0, 0), false));
		helper.runAfterDelay(8, () -> {
			boolean burning = false;
			try {
				helper.assertValueEqual(ship.getCollisionBody().lastContactCount(), 0, "mesure à faire avant tout contact");
				if (fed) {
					helper.assertTrue(ship.getVelocity().z() < -0.3, "le vaisseau doit avancer vers le nord : " + ship.getVelocity());
					helper.assertTrue(Math.abs(ship.getVelocity().x()) < 1.0e-9 && Math.abs(ship.getVelocity().y()) < 1.0e-9, "dérive latérale : "
						+ ship.getVelocity());
					helper.assertTrue(ship.getAngularVelocity().length() < 1.0e-9, "rotation " + ship.getAngularVelocity());
					if (tankEntity != null) {
						// Bilan de l'H2 trois ticks plus tard : chaque commande est brûlée au tick qui la suit (ShipController#burnHydrogen).
						burning = true;
						helper.runAfterDelay(3, () -> {
							try {
								double commandTicks = ship.physicsMass() * -ship.getVelocity().z() / (definition.maxThrustN() * 0.05);
								double wanted = commandTicks * BlockDefinitions.hydrogenFlow(definition);
								double burnt = litres - tankEntity.litres();
								helper.assertTrue(Math.abs(burnt - wanted) <= 1.0e-3 * wanted, "H2 brûlé : " + burnt + " L, attendu " + wanted + " L ("
									+ commandTicks + " tick(s) à plein régime, débit " + BlockDefinitions.hydrogenFlow(definition) + " L/tick)");
							} finally {
								ship.discard();
							}
							helper.succeed();
						});
					}
				} else {
					helper.assertTrue(ship.getVelocity().length() < 1.0e-9, "sans carburant, aucune poussée : " + ship.getVelocity());
					helper.assertTrue(new Vector3d(ship.getTransform().position()).distance(start) < 1.0e-9, "sans carburant, le vaisseau a bougé");
					if (tankEntity != null) {
						helper.assertTrue(Math.abs(tankEntity.litres() - litres) < 1.0e-6, "H2 pris par un propulseur non relié : " + tankEntity.litres());
					}
				}
			} finally {
				if (!burning) {
					ship.discard();
				}
			}
			if (!burning) {
				helper.succeed();
			}
		});
	}

	/**
	 * Masse répartie : armure lourde et propulseur monté contre elle (dos contre sa face est, case principale par
	 * {@link FootprintThrusters#mainAgainst}) ; chaque case porte la masse de la définition du bloc divisée par le nombre de cases,
	 * comptée une fois ; centre de masse pondéré. Le vaisseau apparaît au-dessus des barrières (y = 10), mesuré au premier tick.
	 */
	static void massSpread(GameTestHelper helper, Block block) {
		ShipBlockStorage storage = new ShipBlockStorage();
		BlockState armor = ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState();
		storage.setBlockState(BlockPos.ZERO, armor);
		BlockPos main = FootprintThrusters.mainAgainst(block, BlockPos.ZERO.east(), Direction.EAST);
		FootprintThrusters.put(storage, block, main, Direction.EAST);
		int parts = FootprintThrusters.footprint(block).parts();
		double thrusterMass = FootprintThrusters.block(block).definition().massKg();
		double cells = 0.0;
		double moment = 0.0;
		for (BlockPos cell : FootprintThrusters.cells(block, main, Direction.EAST)) {
			double mass = BlockMass.of(storage.getBlockState(cell.getX(), cell.getY(), cell.getZ()));
			helper.assertTrue(Math.abs(mass - thrusterMass / parts) < 1.0e-9, "masse de la case " + cell.toShortString() + " : " + mass);
			cells += mass;
			moment += mass * (cell.getX() + 0.5);
		}
		helper.assertTrue(Math.abs(cells - thrusterMass) < 1.0e-9, "masse comptée une fois : " + cells);
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 10, 3));
		double armorMass = BlockMass.of(armor);
		double expectedX = (armorMass * 0.5 + moment) / (armorMass + thrusterMass);
		helper.assertTrue(Math.abs(ship.physicsMass() - (armorMass + thrusterMass)) < 1.0e-6, "masse totale : " + ship.physicsMass());
		helper.assertTrue(Math.abs(ship.getCenterOfMass().x() - expectedX) < 1.0e-6, "centre de masse en x : " + ship.getCenterOfMass().x() + ", attendu "
			+ expectedX);
		ship.discard();
		helper.succeed();
	}

	/** Une seule entrée au terminal pour toutes les cases. */
	static void terminalEntry(GameTestHelper helper, Block block) {
		BlockPos main = fitted(FootprintThrusters.footprint(block), FootprintThrusters.orientation(Direction.EAST), new BlockPos(1, 1, 1));
		helper.setBlock(main, FootprintThrusters.state(block, Direction.EAST));
		GridContext context = ConstructionTests.context(helper, main);
		long entries = ConstructView.snapshot(context, null, null).entries().stream().filter(entry -> entry.block() == block).count();
		helper.assertValueEqual(entries, 1L, "propulseurs au terminal");
		helper.succeed();
	}

	// --- À bord, projection, armes --------------------------------------------------------------------------------

	/**
	 * À bord, puis désassemblage tourné (lacet et basculement) : toutes les cases reviennent, orientation composée, rien au sol.
	 * Propulseur debout sur une rangée d'armures en z = 4 : tourné autour du centre de masse, même le gros hydrogène (4×3×4) reste
	 * entre z = 2 et 6, loin des murs de barrières.
	 */
	static void turnedDisassembly(GameTestHelper helper, Block block) {
		FootprintThrusterBlock thruster = FootprintThrusters.block(block);
		Footprint footprint = FootprintThrusters.footprint(block);
		for (int x = 2; x <= 4; x++) {
			helper.setBlock(new BlockPos(x, 2, 4), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		BlockPos mount = new BlockPos(3, 3, 4);
		helper.setBlock(mount, FootprintThrusters.state(block, Direction.UP));
		ShapeOrientation start = FootprintThrusters.orientation(Direction.UP);
		assertWhole(helper, block, mount, start, BuildStage.COMPLETE, "pose avant l'assemblage");
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(3, 2, 4)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos local = PressureTests.local(helper, ship, mount);
		for (int part = 0; part < footprint.parts(); part++) {
			helper.assertTrue(thruster.isCell(ship.getBlockState(footprint.cell(local, start, part)), start, part), "case " + part + " à bord");
		}
		Quaterniond turn = new Quaterniond().rotationY(-Math.PI / 2.0).rotateZ(Math.PI / 2.0);
		ship.setPose(ship.getTransform().position(), turn);
		AxisRotation rotation = AxisRotation.nearest(turn);
		ShipOperationResult back = ShipDisassembler.disassemble(ship);
		helper.assertTrue(back.success(), "désassemblage tourné refusé : " + back.message().getString());
		BlockPos found = null;
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(7, 7, 7))) {
			BlockState state = helper.getBlockState(pos);
			if (state.is(block) && thruster.isMain(state)) {
				found = pos.immutable();
			}
		}
		helper.assertTrue(found != null, "propulseur absent après le désassemblage");
		assertWhole(helper, block, found, start.then(rotation), BuildStage.COMPLETE, "après le désassemblage tourné");
		helper.assertTrue(helper.getLevel().getEntitiesOfClass(ItemEntity.class, zone(helper)).isEmpty(), "objet au sol après le désassemblage");
		helper.succeed();
	}

	/**
	 * Soudeuse de vaisseau et projection : soudeuse vers l'est, propulseur projeté tuyère à l'ouest, la case avant de la colonne de la
	 * case principale en face de la soudeuse ; des cases de la tranche avant tombent dans la sphère, la case principale (au dos, à
	 * profondeur − 1 cases) en reste dehors (vérifié sur la sphère de {@link ToolVolume}). Appuyé par un bloc sous cette case avant : la
	 * soudeuse pose toutes les cases pour une seule unité.
	 */
	static void welderProjection(GameTestHelper helper, Block block) {
		Footprint footprint = FootprintThrusters.footprint(block);
		BlockPos welderPos = new BlockPos(1, 4, 2);
		// Sphère de la soudeuse : rayon 1,5 autour d'un point 1,5 bloc devant le centre de sa face avant ; sur l'axe, seules les cases
		// x = 2 et 3 y sont (centres à 0,5 bloc), x = 4 est dehors (1,5). Case avant en x = 3, case principale profondeur − 1 plus à
		// l'est ; un gros s'étend de y = 4 à 6 et de z = 0 à 3.
		BlockPos front = welderPos.east(2);
		BlockPos main = front.east(footprint.sizeZ() - 1);
		ShapeOrientation orientation = FootprintThrusters.orientation(Direction.WEST);
		helper.assertValueEqual(footprint.cell(main, orientation, frontOfMain(footprint)), front, "case avant de la colonne de la case principale");
		BlockDefinitions.ShipToolDefinition tool = BlockDefinitions.SHIP_WELDER;
		List<BlockPos> sphere = ToolVolume.cells(ToolVolume.center(welderPos, Direction.EAST, tool.forward()), tool.radius());
		helper.assertTrue(!sphere.contains(main), "case principale " + main.toShortString() + " dans la sphère de la soudeuse");
		int inside = 0;
		for (int part = 0; part < footprint.parts(); part++) {
			inside += sphere.contains(footprint.cell(main, orientation, part)) ? 1 : 0;
		}
		helper.assertTrue(inside > 0 && sphere.contains(front), "case avant hors de la sphère (" + inside + " case(s) dedans)");
		BlockPos projectorPos = new BlockPos(6, 1, 6);
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		FootprintThrusters.put(storage, block, main.subtract(projectorPos), Direction.WEST);
		var plan = com.spacecraft.blueprint.BlueprintData.capture(java.util.UUID.randomUUID(), "Propulseur", java.util.UUID.randomUUID(), "Testeur",
			System.currentTimeMillis(), storage, state -> state.is(ModBlocks.PROJECTOR));
		helper.setBlock(front.below(), ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(projectorPos.west(), ModBlocks.BATTERY);
		BatteryBlockEntity projectorBattery = helper.getBlockEntity(projectorPos.west(), BatteryBlockEntity.class);
		projectorBattery.setStored(projectorBattery.capacity());
		helper.setBlock(projectorPos, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		helper.getBlockEntity(projectorPos, com.spacecraft.blueprint.ProjectorBlockEntity.class).setPlan(plan);
		helper.setBlock(welderPos.west(), ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(welderPos.west(), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		helper.setBlock(welderPos.below(), ModBlocks.SMALL_CARGO_CONTAINER);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(welderPos.below(), CargoContainerBlockEntity.class);
		Item first = ConstructionDefinitions.get(block).unit(0);
		cargo.setItem(0, new ItemStack(first, 1));
		helper.setBlock(welderPos, ModBlocks.SHIP_WELDER.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST));
		var welder = helper.getBlockEntity(welderPos, com.spacecraft.tools.ShipToolBlockEntity.class);
		welder.setPlacer(ShipToolGameTests.TOOL_OWNER);
		welder.setContinuous(true);
		helper.succeedWhen(() -> {
			assertWhole(helper, block, main, orientation, BuildStage.FRAME, "propulseur soudé depuis la projection");
			helper.assertValueEqual(TopologyTests.count(cargo, first), 0, "une unité prise");
		});
	}

	/**
	 * Une balle de gatling sur la case avant de la colonne de la case principale (bouche), tirée de l'ouest : dégâts comptés une fois,
	 * sur l'entrée de la platine (case principale) ; aucune autre case n'a d'entrée ; toutes les cases gardent le même palier.
	 * Tuyère à l'ouest, case principale en (6, 3, 3) : un gros s'étend jusqu'en x = 3, de y = 3 à 5 et de z = 1 à 4.
	 */
	static void bulletOnTheFrontCell(GameTestHelper helper, Block block) {
		Shooter shooter = WeaponBlockDamageGameTests.shooter(helper);
		Footprint footprint = FootprintThrusters.footprint(block);
		BlockPos main = new BlockPos(6, 3, 3);
		ShapeOrientation orientation = FootprintThrusters.orientation(Direction.WEST);
		helper.setBlock(main, FootprintThrusters.state(block, Direction.WEST));
		assertWhole(helper, block, main, orientation, BuildStage.COMPLETE, "pose");
		helper.getBlockEntity(main, SEBlockEntity.class).setPlacer(WeaponGameTests.GUN_OWNER);
		BlockPos front = footprint.cell(main, orientation, frontOfMain(footprint));
		helper.assertValueEqual(front, main.west(footprint.sizeZ() - 1), "case avant à l'ouest, face au tireur");
		float max = ConstructionDefinitions.get(block).maxIntegrity();
		helper.runAfterDelay(2, () -> WeaponBlockDamageGameTests.shootBlock(helper, shooter, front, 1));
		helper.runAfterDelay(5, () -> {
			float integrity = WeaponBlockDamageGameTests.integrity(helper, main);
			helper.assertTrue(Math.abs(integrity - (max - WeaponBlockDamageGameTests.BULLET)) < 0.05F, "intégrité du propulseur : " + integrity
				+ ", attendu " + (max - WeaponBlockDamageGameTests.BULLET));
			for (int part = 0; part < footprint.parts(); part++) {
				BlockPos cell = footprint.cell(main, orientation, part);
				helper.assertValueEqual(BuildStage.of(helper.getBlockState(cell)), BuildStage.of(helper.getBlockState(main)), "palier de la case " + part);
				helper.assertTrue(cell.equals(main) || ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(cell)) == null,
					"entrée sur la case " + part);
			}
			helper.succeed();
		});
	}

	/**
	 * Volatilité d'un propulseur à hydrogène (comme dans SE, seuls les réservoirs d'H2 et les armes à missiles explosent) : dans chacune
	 * des 24 orientations, l'empreinte entière posée (coin minimal en (1, 1, 1)) et un réservoir plein contre le port {@code port}, rayon
	 * d'explosion nul. Puis, tuyère à l'ouest et réservoir plein contre le même port, détruit par des balles tirées sur la case avant de
	 * la colonne de la case principale : toutes les cases disparaissent, aucune explosion à sa place ni en attente ; le réservoir relié
	 * reste intact et garde son hydrogène.
	 */
	static void notVolatile(GameTestHelper helper, Block block, Port port) {
		Shooter shooter = WeaponBlockDamageGameTests.shooter(helper);
		FootprintThrusterBlock thruster = FootprintThrusters.block(block);
		Footprint footprint = thruster.spec().footprint();
		helper.assertTrue(thruster.spec().hasPort(footprint.part(port.x(), port.y(), port.z()), port.face()), "pas de port en " + port);
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			BlockPos main = fitted(footprint, orientation, new BlockPos(1, 1, 1));
			helper.setBlock(main, thruster.mainState(orientation));
			assertWhole(helper, block, main, orientation, BuildStage.COMPLETE, orientation + " : empreinte entière");
			BlockPos tankPos = beside(footprint, main, orientation, port);
			helper.setBlock(tankPos, ModBlocks.HYDROGEN_TANK);
			GasTankBlockEntity tank = helper.getBlockEntity(tankPos, GasTankBlockEntity.class);
			tank.setGasAmount(com.spacecraft.grid.gas.GasType.HYDROGEN, tank.capacity());
			helper.assertValueEqual(CrashBlasts.blastRadius(helper.getBlockEntity(main, ThrusterBlockEntity.class)), 0.0F, orientation
				+ " : rayon d'explosion");
			helper.setBlock(tankPos, Blocks.AIR);
			helper.setBlock(main, Blocks.AIR);
			assertGone(helper, block, main, orientation, orientation + " : retrait");
		}
		ShapeOrientation orientation = FootprintThrusters.orientation(Direction.WEST);
		BlockPos main = new BlockPos(6, 2, 3);
		helper.setBlock(main, thruster.mainState(orientation));
		assertWhole(helper, block, main, orientation, BuildStage.COMPLETE, "tuyère à l'ouest");
		BlockPos tankPos = beside(footprint, main, orientation, port);
		helper.setBlock(tankPos, ModBlocks.HYDROGEN_TANK);
		GasTankBlockEntity tank = helper.getBlockEntity(tankPos, GasTankBlockEntity.class);
		tank.setGasAmount(com.spacecraft.grid.gas.GasType.HYDROGEN, tank.capacity());
		helper.getBlockEntity(main, SEBlockEntity.class).setPlacer(WeaponGameTests.GUN_OWNER);
		helper.getBlockEntity(tankPos, SEBlockEntity.class).setPlacer(WeaponGameTests.GUN_OWNER);
		BlockPos front = footprint.cell(main, orientation, frontOfMain(footprint));
		int bullets = (int) Math.ceil(ConstructionDefinitions.get(block).maxIntegrity() / WeaponBlockDamageGameTests.BULLET) + 3;
		double litres = tank.litres();
		Vec3 center = FootprintBlock.center(helper.getBlockState(main), helper.absolutePos(main));
		double reach = 0.5 * Math.sqrt(footprint.sizeX() * footprint.sizeX() + footprint.sizeY() * footprint.sizeY()
			+ footprint.sizeZ() * footprint.sizeZ()) + 1.0;
		helper.startSequence()
			.thenExecuteAfter(2, () -> WeaponBlockDamageGameTests.shootBlock(helper, shooter, front, bullets))
			.thenExecuteAfter(3, () -> {
				assertGone(helper, block, main, orientation, "propulseur détruit par " + bullets + " balles");
				helper.assertTrue(CrashBlasts.recentCenterNear(center, reach) == null, "explosion du propulseur");
				helper.assertValueEqual(WeaponBlasts.pending(helper.getLevel()), 0, "aucune explosion en attente");
				helper.assertTrue(helper.getBlockState(tankPos).is(ModBlocks.HYDROGEN_TANK), "réservoir relié détruit");
				helper.assertTrue(Math.abs(helper.getBlockEntity(tankPos, GasTankBlockEntity.class).litres() - litres) < 1.0e-6, "hydrogène du réservoir");
			})
			.thenSucceed();
	}
}
