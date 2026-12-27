package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.BlueprintFiles;
import com.spacecraft.blueprint.BlueprintPart;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.mech.JointHeadBlock;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.paint.Paint;
import com.spacecraft.paint.PaintFinish;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.joint.JointKind;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import io.netty.buffer.Unpooled;
import java.io.IOException;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;

/**
 * Parties mobiles d'un plan (P9_DESIGN §9.12) avec les vrais blocs, que {@code BlueprintPartsTest} ne peut pas charger : grand piston, rotor sur
 * sa tête, peintures ; et leur copie dans un projecteur, tournée avec sa grille.
 */
public class BlueprintPartGameTests {
	private static final int ORANGE = Paint.of(0xD9480F, PaintFinish.STANDARD);
	private static final int BLUE = Paint.of(0x3366CC, PaintFinish.CHROME);
	private static final BlockPos PISTON = new BlockPos(1, 1, 0);
	private static final BlockPos ROTOR = new BlockPos(1, 0, 0);

	/** Plan d'une seule grille ; sa grille principale sert de partie à un autre plan. */
	private static BlueprintData plan(ShipBlockStorage storage) {
		return BlueprintData.capture(UUID.randomUUID(), "Bras", UUID.randomUUID(), "Testeur", 1L, storage, state -> state.is(ModBlocks.PROJECTOR));
	}

	/** Tête de {@code kind}, dans l'axe de l'état de sa base. */
	private static BlockState head(JointKind kind, BlockState base) {
		return FacingRollBlock.withOrientation(ModBlocks.jointHead(kind).defaultBlockState(), FacingRollBlock.orientation(base));
	}

	/** Projecteur et grand piston vers le haut ; sur sa tête, une armure peinte en {@code paint} et un rotor, qui porte une armure bleue. */
	private static BlueprintData sample(int paint) {
		ShipBlockStorage main = new ShipBlockStorage();
		main.setBlockState(BlockPos.ZERO, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		BlockState piston = ModBlocks.PISTON_1X1X2.defaultBlockState().setValue(FootprintBlock.ORIENTATION,
			FacingRollBlock.orientation(facing(ModBlocks.PISTON, Direction.UP, 1)));
		main.setBlockState(PISTON, piston);
		MultiCellBlock.secondaries(piston, PISTON).forEach(cell -> main.setBlockState(cell.pos(), cell.state()));
		main.setPaint(PISTON, BLUE);

		ShipBlockStorage arm = new ShipBlockStorage();
		arm.setBlockState(BlockPos.ZERO, head(JointKind.PISTON, piston));
		BlockState rotor = facing(ModBlocks.ROTOR, Direction.EAST, 2);
		arm.setBlockState(ROTOR, rotor);
		arm.setBlockState(new BlockPos(0, 1, 0), TopologyTests.armor());
		arm.setPaint(new BlockPos(0, 1, 0), paint);

		ShipBlockStorage tip = new ShipBlockStorage();
		tip.setBlockState(BlockPos.ZERO, head(JointKind.ROTOR, rotor));
		tip.setBlockState(new BlockPos(1, 0, 0), TopologyTests.armor());
		tip.setPaint(new BlockPos(1, 0, 0), BLUE);
		return plan(main).withParts(List.of(new BlueprintPart(0, PISTON, BlockPos.ZERO, 1.5, plan(arm).grid(0)),
			new BlueprintPart(1, ROTOR, BlockPos.ZERO, 0.25, plan(tip).grid(0))));
	}

	private static BlockState facing(Block block, Direction facing, int roll) {
		return block.defaultBlockState().setValue(SEBlock.FACING, facing).setValue(SEBlock.ROLL, roll);
	}

	private static void assertSample(GameTestHelper helper, BlueprintData expected, BlueprintData actual, String what) {
		helper.assertTrue(expected.sameAs(actual), what + " : même plan, " + actual);
		for (int index = 0; index <= expected.parts().size(); index++) {
			int grid = index;
			expected.grid(index).forEachBlock((x, y, z, state) -> {
				BlockPos cell = new BlockPos(x, y, z);
				helper.assertValueEqual(actual.grid(grid).getBlockState(cell), state, what + " : grille " + grid + ", case " + cell.toShortString());
				helper.assertValueEqual(actual.grid(grid).getPaint(cell), expected.grid(grid).getPaint(cell),
					what + " : peinture de la grille " + grid + ", case " + cell.toShortString());
			});
		}
	}

	/** Fichier d'échange et réseau : grand piston, rotor sur sa tête et peintures de chaque grille, relus à l'identique. */
	@GameTest
	public void paintedPartsRoundTrip(GameTestHelper helper) throws IOException {
		BlueprintData plan = sample(ORANGE);
		helper.assertValueEqual(plan.blockCount(), 3, "grille principale");
		helper.assertValueEqual(plan.totalBlockCount(), 8, "tout le plan");
		helper.assertValueEqual(plan.restOffset(1), new BlockPos(1, 2, 0), "tête du piston sur sa base");
		helper.assertValueEqual(plan.restOffset(2), new BlockPos(3, 2, 0), "tête du rotor devant sa base");
		BlueprintFiles.Read read = BlueprintFiles.decodeTransfer(BlueprintFiles.encodeTransfer(plan));
		helper.assertTrue(!read.repaired(), "rien de réparé");
		assertSample(helper, plan, read.data(), "échange");
		helper.assertValueEqual(read.data().grid(1).getPaint(0, 1, 0), ORANGE, "peinture du bras");
		FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.wrappedBuffer(plan.networkBytes()));
		assertSample(helper, plan, BlueprintData.read(buf), "réseau");
		helper.assertValueEqual(buf.readableBytes(), 0, "réseau : lu en entier");
		helper.assertTrue(!plan.sameAs(sample(BLUE).withId(plan.id())), "bras d'une autre couleur : un autre plan");
		helper.succeed();
	}

	/** Copie dans un projecteur : gardée avec ses parties, y compris quand la grille tourne ; sans tête, les parties sont comptées et attendent. */
	@GameTest(maxTicks = 100)
	public void projectorKeepsTheParts(GameTestHelper helper) {
		BlueprintData plan = sample(ORANGE);
		BlockPos pos = new BlockPos(3, 2, 3);
		helper.setBlock(pos.south(), ModBlocks.BATTERY);
		helper.getBlockEntity(pos.south(), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		helper.setBlock(pos, ModBlocks.PROJECTOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		helper.getBlockEntity(pos, ProjectorBlockEntity.class).setPlan(plan);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(helper.getBlockEntity(pos, ProjectorBlockEntity.class).isProjecting(), "projection active"))
			.thenExecute(() -> {
				ProjectorBlockEntity projector = helper.getBlockEntity(pos, ProjectorBlockEntity.class);
				helper.assertValueEqual(projector.refreshReport().total(), plan.totalBlockCount(), "cases de tout le plan");
				helper.assertValueEqual(projector.report().waitingParts(), 2, "parties en attente de leur tête");
				projector.projection().forEachCell((cell, projected) -> helper.assertTrue(!(projected.planState().getBlock() instanceof JointHeadBlock),
					"aucune tête sur la grille principale"));
				CompoundTag saved = projector.saveCustomOnly(helper.getLevel().registryAccess());
				for (AxisRotation rotation : AxisRotation.ALL) {
					CompoundTag turned = ProjectorBlockEntity.rotated(saved, Direction.NORTH, rotation);
					try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
						projector.loadCustomOnly(TagValueInput.create(reporter, helper.getLevel().registryAccess(), turned));
						helper.assertTrue(reporter.isEmpty(), "relu sans défaut, rotation " + rotation.index());
					}
					assertSample(helper, plan, projector.plan(), "projecteur, rotation " + rotation.index());
				}
				projector.setPlan(null);
			})
			.thenSucceed();
	}
}
