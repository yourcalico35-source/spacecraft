package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ChunkConstructionStore;
import com.spacecraft.grid.construction.ComponentSource;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.control.ShipController;
import java.util.LinkedHashMap;
import java.util.Map;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Construction et vaisseaux (P4_DESIGN §3.6, §5, §13 étapes 3 et 5) : l'assemblage et le désassemblage déplacent les
 * entrées de construction sans perte ni reste dans les chunks ; un vaisseau couché portant des squelettes se désassemble ;
 * un poste de pilotage incomplet refuse de s'asseoir ; un train incomplet ne compte pas pour le garage ; un propulseur
 * sous son seuil ne pousse pas.
 */
public class ConstructionShipGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";

	private static ShipEntity assemble(GameTestHelper helper, BlockPos relative) {
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(relative));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		return result.ship();
	}

	/** Pose un bloc dans un palier donné et lui impose un état de construction. */
	private static void place(GameTestHelper helper, BlockPos relative, BlockState state, ConstructionState construction) {
		helper.setBlock(relative, state.setValue(BuildStage.PROPERTY, BuildStage.PARTIAL));
		ConstructionService.set(ConstructionTests.context(helper, relative), helper.absolutePos(relative), construction);
	}

	/**
	 * Raffinerie, tube et armure incomplets sur un pont : assemblés, leurs entrées sont dans la table du vaisseau (valeurs
	 * exactes) et plus dans les chunks ; désassemblés sur place, elles reviennent dans les chunks. La raffinerie fait 2×4×2 cases
	 * (case principale (1,3,2), empreinte x 1–2, y 2–5, z 2–3) : une seule entrée, sur sa case principale.
	 */
	@GameTest(environment = NO_GRAVITY)
	public void assemblyAndDisassemblyMoveTheEntries(GameTestHelper helper) {
		for (int x = 1; x <= 4; x++) {
			helper.setBlock(new BlockPos(x, 1, 2), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		Map<BlockPos, ConstructionState> entries = new LinkedHashMap<>();
		entries.put(new BlockPos(1, 3, 2), new ConstructionState(6, 412.5F));
		entries.put(new BlockPos(3, 2, 2), new ConstructionState(2, 30.0F));
		entries.put(new BlockPos(4, 2, 2), new ConstructionState(2, 150.0F));
		place(helper, new BlockPos(1, 3, 2), ModBlocks.REFINERY.defaultBlockState(), entries.get(new BlockPos(1, 3, 2)));
		place(helper, new BlockPos(3, 2, 2), ModBlocks.CONVEYOR_TUBE.defaultBlockState(), entries.get(new BlockPos(3, 2, 2)));
		place(helper, new BlockPos(4, 2, 2), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState(), entries.get(new BlockPos(4, 2, 2)));
		ServerLevel level = helper.getLevel();
		ShipEntity ship = assemble(helper, new BlockPos(1, 1, 2));
		for (Map.Entry<BlockPos, ConstructionState> entry : entries.entrySet()) {
			BlockPos world = helper.absolutePos(entry.getKey());
			BlockPos local = BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(world)));
			helper.assertValueEqual(ship.getConstructionState(local), entry.getValue(), "entrée à bord de " + entry.getKey());
			helper.assertTrue(ChunkConstructionStore.get(level, world) == null, "entrée restée dans le chunk en " + entry.getKey());
		}
		helper.assertValueEqual(ship.getStorage().constructionCount(), entries.size(), "entrées à bord");
		ShipOperationResult result = ShipDisassembler.disassemble(ship);
		helper.assertTrue(result.success(), "désassemblage refusé : " + result.message().getString());
		for (Map.Entry<BlockPos, ConstructionState> entry : entries.entrySet()) {
			helper.assertValueEqual(ChunkConstructionStore.get(level, helper.absolutePos(entry.getKey())), entry.getValue(),
				"entrée revenue dans le chunk en " + entry.getKey());
		}
		helper.succeed();
	}

	/** Un vaisseau couché sur le flanc (90° autour de X) avec un squelette se désassemble : le palier est une propriété neutre. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void tiltedShipWithFramesDisassembles(GameTestHelper helper) {
		helper.setBlock(new BlockPos(3, 3, 3), ModBlocks.LIGHT_ARMOR_BLOCK);
		place(helper, new BlockPos(4, 3, 3), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState(), new ConstructionState(3, 300.0F));
		ShipEntity ship = assemble(helper, new BlockPos(3, 3, 3));
		ship.setPose(ship.getTransform().position(), new Quaterniond().rotationX(Math.PI / 2.0));
		ShipOperationResult result = ShipDisassembler.disassemble(ship);
		helper.assertTrue(result.success(), "désassemblage basculé refusé : " + result.message().getString());
		int frames = 0;
		for (BlockPos pos : BlockPos.betweenClosed(helper.absolutePos(new BlockPos(0, 0, 0)), helper.absolutePos(new BlockPos(7, 7, 7)))) {
			BlockState state = helper.getLevel().getBlockState(pos);
			if (state.is(ModBlocks.HEAVY_ARMOR_BLOCK)) {
				frames++;
				helper.assertValueEqual(ChunkConstructionStore.get(helper.getLevel(), pos), new ConstructionState(3, 300.0F), "entrée suivie");
			}
		}
		helper.assertValueEqual(frames, 1, "armure lourde posée");
		helper.succeed();
	}

	/** Un poste incomplet n'est pas un siège ; soudé, il le devient et accepte le joueur. */
	@GameTest(environment = NO_GRAVITY)
	public void incompleteCockpitRefusesToSeat(GameTestHelper helper) {
		for (int x = 1; x <= 3; x++) {
			helper.setBlock(new BlockPos(x, 1, 2), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		place(helper, new BlockPos(2, 2, 2), Cockpits.state(Direction.NORTH),
			new ConstructionState(9, 300.0F));
		ShipEntity ship = assemble(helper, new BlockPos(1, 1, 2));
		BlockPos cockpit = BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(helper.absolutePos(new BlockPos(2, 2, 2)))));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(2, 2, 4));
		try {
			helper.assertTrue(!ship.seats().isCockpit(cockpit), "poste incomplet compté comme siège");
			helper.assertValueEqual(ship.trySeat(player, cockpit), InteractionResult.FAIL, "assis dans un poste incomplet");
			GridContext context = ship.gridContext();
			ConstructionService.weld(context, cockpit, ComponentSource.CREATIVE, 1000.0F);
			helper.assertTrue(ship.seats().isCockpit(cockpit), "poste soudé non compté");
			helper.assertValueEqual(ship.trySeat(player, cockpit), InteractionResult.SUCCESS, "siège refusé une fois complet");
			player.stopRiding();
		} finally {
			ConstructionTests.remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/** Trains d'atterrissage en squelette : aucun ne compte pour le garage ; soudés, ils comptent. */
	@GameTest(environment = NO_GRAVITY)
	public void incompleteLandingGearDoesNotCount(GameTestHelper helper) {
		for (int x = 2; x <= 4; x++) {
			helper.setBlock(new BlockPos(x, 4, 3), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		place(helper, new BlockPos(2, 3, 3), ModBlocks.LANDING_GEAR.defaultBlockState().setValue(SEBlock.FACING, Direction.DOWN),
			new ConstructionState(2, 150.0F));
		place(helper, new BlockPos(4, 3, 3), ModBlocks.LANDING_GEAR.defaultBlockState().setValue(SEBlock.FACING, Direction.DOWN),
			new ConstructionState(2, 150.0F));
		ShipEntity ship = assemble(helper, new BlockPos(3, 4, 3));
		try {
			helper.assertValueEqual(ship.getCollisionBody().hull().gearCount(), 0, "trains incomplets comptés");
			for (BlockPos relative : new BlockPos[] {new BlockPos(2, 3, 3), new BlockPos(4, 3, 3)}) {
				BlockPos local = BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(helper.absolutePos(relative))));
				ConstructionService.weld(ship.gridContext(), local, ComponentSource.CREATIVE, 1000.0F);
			}
			helper.assertValueEqual(ship.getCollisionBody().hull().gearCount(), 2, "trains soudés non comptés");
		} finally {
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Vaisseau avec poste, batterie chargée et propulseur atmosphérique sous son seuil critique : aucune poussée disponible
	 * ni demande ; soudé au-dessus du seuil, il pousse.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void nonFunctionalThrusterGivesNoThrust(GameTestHelper helper) {
		Cockpits.place(helper, new BlockPos(2, 2, 2), Direction.NORTH);
		helper.setBlock(new BlockPos(3, 2, 2), ModBlocks.BATTERY);
		helper.getBlockEntity(new BlockPos(3, 2, 2), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		// Seuil : 630 (troisième moteur monté) ; 600 est dessous. Contre le dos du poste de 6 cases (masse arrière en (2, 2, 3)).
		place(helper, new BlockPos(2, 2, 4), AtmoThrusters.state(Direction.SOUTH), new ConstructionState(11, 600.0F));
		ShipEntity ship = assemble(helper, new BlockPos(2, 2, 2));
		BlockPos thruster = BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(helper.absolutePos(new BlockPos(2, 2, 4)))));
		ShipController controller = new ShipController();
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> {
				SEBlockEntity blockEntity = ship.blockEntityHost().get(thruster);
				helper.assertTrue(blockEntity != null && !blockEntity.isFunctional(), "propulseur fonctionnel sous le seuil");
				helper.assertValueEqual(controller.maxLinearAcceleration(ship), 0.0, "poussée d'un propulseur sous le seuil");
				ConstructionService.set(ship.gridContext(), thruster, new ConstructionState(12, 631.0F));
				helper.assertTrue(blockEntity.isFunctional(), "propulseur non fonctionnel au-dessus du seuil");
			})
			.thenIdle(2)
			.thenExecute(() -> {
				helper.assertTrue(controller.maxLinearAcceleration(ship) > 0.0, "aucune poussée au-dessus du seuil");
				ship.discard();
			})
			.thenSucceed();
	}
}
