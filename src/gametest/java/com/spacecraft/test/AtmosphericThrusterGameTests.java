package com.spacecraft.test;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.interact.ShipInteractionService;
import java.util.Set;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Propulseur atmosphérique à empreinte (fiche 07) : 1×1×2, avant (ventilateur, sortie du flux) en case 0, dos (case principale) en
 * case 1. Contrôles communs ({@link ThrusterChecks}) : pose à l'outil et par l'objet (face cliquée, regard oblique, 24 orientations) ;
 * meulage et casse créative de chaque case (liste rendue une fois) ; aucun port ; tuyère dans les 24 orientations ; poussée opposée à
 * la tuyère au centre de masse (efficacité atmosphérique × énergie, aucune rotation), masse répartie ; une entrée au terminal ; à bord
 * puis désassemblage tourné ; soudeuse sur une projection vue par la case avant ; une balle sur le ventilateur comptée une fois. Propres
 * au bloc : repli de {@code FACE_OUT} sur le regard (dalle, herbe), pose à l'outil sur un vaisseau tourné, pose à bord gênée par un
 * joueur proche non attaché.
 */
public class AtmosphericThrusterGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";

	private static Footprint footprint() {
		return AtmoThrusters.block().spec().footprint();
	}

	private static void assertWhole(GameTestHelper helper, BlockPos main, ShapeOrientation orientation, BuildStage stage, String what) {
		ThrusterChecks.assertWhole(helper, AtmoThrusters.block(), main, orientation, stage, what);
	}

	private static void assertGone(GameTestHelper helper, BlockPos main, ShapeOrientation orientation, String what) {
		ThrusterChecks.assertGone(helper, AtmoThrusters.block(), main, orientation, what);
	}

	private static void floor(GameTestHelper helper) {
		ThrusterChecks.floor(helper);
	}

	private static void useOn(ServerPlayer player, BlockPos absolute, Direction face) {
		ThrusterChecks.useOn(player, absolute, face);
	}

	// --- Pose ---------------------------------------------------------------------------------------------

	@GameTest(maxTicks = 40)
	public void placementFollowsTheClickedFace(GameTestHelper helper) {
		ThrusterChecks.placement(helper, ModBlocks.ATMOSPHERIC_THRUSTER);
	}

	/**
	 * {@code FACE_OUT} suit la face cliquée, pas le regard (relecture, point 1) : pierre au nord, clic sur sa face sud en regardant à
	 * 60° vers le bas, à 60° vers le haut, de biais (lacet à 60° du nord), et de biais en plongée ; à l'outil puis par l'objet, le
	 * dos se pose contre la face et la tuyère sort au sud ({@code SOUTH_UP}) à chaque fois (avant : debout le long du mur, ou
	 * tourné vers l'est). Repli sur le regard quand la face n'est pas pleine (dessus d'une dalle basse) ou que le bloc cliqué est
	 * remplacé (herbe) : couché, tuyère vers le joueur.
	 */
	@GameTest(maxTicks = 40)
	public void faceOutFollowsTheClickedFaceWhateverTheLook(GameTestHelper helper) {
		floor(helper);
		BlockPos wall = new BlockPos(3, 2, 1);
		helper.setBlock(wall, Blocks.STONE);
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(3, 1, 6));
		try {
			float[][] looks = {{180.0F, 60.0F}, {180.0F, -60.0F}, {240.0F, 0.0F}, {125.0F, 30.0F}};
			for (boolean tool : new boolean[] {true, false}) {
				for (float[] look : looks) {
					String what = (tool ? "outil" : "objet") + ", lacet " + look[0] + ", tangage " + look[1];
					player.setYRot(look[0]);
					player.setYHeadRot(look[0]);
					player.setXRot(look[1]);
					if (tool) {
						player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
						ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(AtmoThrusters.block()),
							ConstructionSelectPayload.AUTO);
					} else {
						player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(AtmoThrusters.block().asItem()));
					}
					useOn(player, helper.absolutePos(wall), Direction.SOUTH);
					assertWhole(helper, wall.south(), ShapeOrientation.SOUTH_UP, BuildStage.COMPLETE, what);
					helper.setBlock(wall.south(), Blocks.AIR);
					assertGone(helper, wall.south(), ShapeOrientation.SOUTH_UP, what + " : retrait");
				}
			}
			// Repli sur le regard : dalle basse (dessus à mi-hauteur, face non pleine), puis herbe (bloc remplacé), regard horizontal au nord.
			player.setYRot(180.0F);
			player.setYHeadRot(180.0F);
			player.setXRot(0.0F);
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(AtmoThrusters.block().asItem()));
			BlockPos slab = new BlockPos(5, 1, 3);
			helper.setBlock(slab, Blocks.STONE_SLAB);
			useOn(player, helper.absolutePos(slab), Direction.UP);
			BlockState onSlab = helper.getBlockState(slab.above());
			helper.assertTrue(onSlab.is(AtmoThrusters.block()) && FootprintBlock.orientation(onSlab) == ShapeOrientation.SOUTH_UP,
				"dalle basse : repli sur le regard attendu, " + onSlab);
			helper.setBlock(AtmoThrusters.block().mainCell(onSlab, slab.above()), Blocks.AIR);
			BlockPos grass = new BlockPos(1, 1, 3);
			helper.setBlock(grass, Blocks.SHORT_GRASS);
			useOn(player, helper.absolutePos(grass), Direction.UP);
			BlockState onGrass = helper.getBlockState(grass);
			helper.assertTrue(onGrass.is(AtmoThrusters.block()) && FootprintBlock.orientation(onGrass) == ShapeOrientation.SOUTH_UP,
				"herbe remplacée : repli sur le regard attendu, " + onGrass);
		} finally {
			ConstructionTests.remove(helper, player);
		}
		helper.succeed();
	}

	/**
	 * À l'outil, sur un vaisseau tourné de 90° (relecture, points 1 et 6) : joueur attaché sur le pont, qui vise la face arrière
	 * (est local) du dernier bloc du pont en regardant à 60° vers le bas, puis de biais (lacet local à 55° de l'est, tangage 20°) :
	 * le dos se pose contre la face, le corps s'étend vers l'est local ({@code EAST_UP}), toutes les cases en squelette, une unité.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void toolOnATurnedShipFollowsTheClickedFace(GameTestHelper helper) {
		ShipEntity ship = ShipInteractGameTests.deck(helper, 6, null, null);
		ship.setPose(ship.getTransform().position(), new Quaterniond().rotationY(Math.PI / 2.0));
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, new BlockPos(1, 2, 3));
		try {
			var bounds = ship.getStorage().bounds();
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(AtmoThrusters.block()),
				ConstructionSelectPayload.AUTO);
			Item first = ConstructionDefinitions.get(AtmoThrusters.block()).unit(0);
			float[][] looks = {{-90.0F, 60.0F}, {-35.0F, 20.0F}};
			for (int i = 0; i < looks.length; i++) {
				BlockPos clicked = new BlockPos(bounds.maxX(), bounds.minY(), bounds.minZ() + 2 * i);
				ShipInteractGameTests.attach(helper, ship, player, Vec3.atBottomCenterOf(clicked.above().west()), looks[i][0], looks[i][1]);
				ConstructionTests.give(player, first, 1);
				ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, clicked, Direction.EAST, ShipInteractPayload.Action.PLACE));
				String what = "lacet local " + looks[i][0] + ", tangage " + looks[i][1];
				BlockState placed = ship.getBlockState(clicked.east());
				helper.assertTrue(placed.is(AtmoThrusters.block()) && AtmoThrusters.block().isMain(placed), what + " : dos (case principale) attendu, " + placed);
				helper.assertValueEqual(FootprintBlock.orientation(placed), ShapeOrientation.EAST_UP, what + " : orientation locale");
				for (int part = 0; part < footprint().parts(); part++) {
					BlockState cell = ship.getBlockState(footprint().cell(clicked.east(), ShapeOrientation.EAST_UP, part));
					helper.assertTrue(AtmoThrusters.block().isCell(cell, ShapeOrientation.EAST_UP, part) && BuildStage.of(cell) == BuildStage.FRAME,
						what + " : case " + part + " = " + cell);
				}
				helper.assertValueEqual(ConstructionTests.count(player, first), 0, what + " : une unité");
			}
		} finally {
			ConstructionTests.remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Pose à bord gênée par un joueur proche non attaché (relecture, point 3), comme {@code isUnobstructed} dans le monde : joueur
	 * debout dans le monde, à l'est du pont ; un bloc d'armure dont la case le chevaucherait est refusé, puis posé une fois le joueur
	 * écarté ; à l'outil, un propulseur dont le ventilateur (case secondaire) le chevaucherait est refusé aussi.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void nearbyUnattachedPlayerBlocksPlacementOnBoard(GameTestHelper helper) {
		ShipEntity ship = ShipInteractGameTests.deck(helper, 4, null, null);
		ServerPlayer builder = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(2, 3, 6), "atmo-builder-" + java.util.UUID.randomUUID().toString().substring(0, 6));
		ServerPlayer bystander = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(5, 1, 3), "atmo-witness-" + java.util.UUID.randomUUID().toString().substring(0, 6));
		try {
			helper.assertTrue(!com.spacecraft.ship.attach.ShipAttachable.isAttached(bystander), "le témoin ne doit pas être attaché");
			BlockPos deckEnd = ShipInteractGameTests.local(helper, ship, new BlockPos(4, 1, 3));
			BlockPos target = deckEnd.east();
			builder.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModBlocks.LIGHT_ARMOR_BLOCK, 4));
			ShipInteractionService.handle(builder, ShipInteractGameTests.action(ship, deckEnd, Direction.EAST, ShipInteractPayload.Action.PLACE));
			helper.assertTrue(ship.getBlockState(target).isAir(), "bloc posé dans le témoin : " + ship.getBlockState(target));
			builder.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
			ConstructionToolItem.select(builder, InteractionHand.MAIN_HAND, BuiltInRegistries.BLOCK.getKey(AtmoThrusters.block()),
				ConstructionSelectPayload.AUTO);
			Vec3 propellerSpot = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(4 + AtmoThrusters.length(), 1, 3)));
			bystander.snapTo(propellerSpot.x, propellerSpot.y, propellerSpot.z, 0.0F, 0.0F);
			ShipInteractionService.handle(builder, ShipInteractGameTests.action(ship, deckEnd, Direction.EAST, ShipInteractPayload.Action.PLACE));
			helper.assertTrue(ship.getBlockState(target).isAir() && ship.getBlockState(target.east(AtmoThrusters.length() - 1)).isAir(),
				"propulseur posé dans le témoin (case du ventilateur) : " + ship.getBlockState(target));
			Vec3 aside = Vec3.atBottomCenterOf(helper.absolutePos(new BlockPos(6, 1, 7)));
			bystander.snapTo(aside.x, aside.y, aside.z, 0.0F, 0.0F);
			builder.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModBlocks.LIGHT_ARMOR_BLOCK, 4));
			ShipInteractionService.handle(builder, ShipInteractGameTests.action(ship, deckEnd, Direction.EAST, ShipInteractPayload.Action.PLACE));
			helper.assertTrue(ship.getBlockState(target).is(ModBlocks.LIGHT_ARMOR_BLOCK), "témoin écarté : bloc posé, " + ship.getBlockState(target));
		} finally {
			ConstructionTests.remove(helper, builder);
			ConstructionTests.remove(helper, bystander);
			ship.discard();
		}
		helper.succeed();
	}

	// --- Conservation, ports, tuyère ------------------------------------------------------------------------

	@GameTest(maxTicks = 40)
	public void grindingAnyCellReturnsTheListOnce(GameTestHelper helper) {
		ThrusterChecks.grindingAnyCell(helper, ModBlocks.ATMOSPHERIC_THRUSTER);
	}

	@GameTest(maxTicks = 40)
	public void creativeBreakOfAnyCellRemovesTheWholeThruster(GameTestHelper helper) {
		ThrusterChecks.creativeBreakAnyCell(helper, ModBlocks.ATMOSPHERIC_THRUSTER);
	}

	/** Aucun port : un propulseur atmosphérique n'est pas un bloc de convoyeur (ni dans SE ni dans le mod). */
	@GameTest(maxTicks = 40)
	public void noConveyorConnectsOnAnyFace(GameTestHelper helper) {
		ThrusterChecks.ports(helper, ModBlocks.ATMOSPHERIC_THRUSTER, Set.of());
	}

	@GameTest(maxTicks = 40)
	public void nozzleIsTheTurnedModelFrontInEveryOrientation(GameTestHelper helper) {
		ThrusterChecks.nozzleInEveryOrientation(helper, ModBlocks.ATMOSPHERIC_THRUSTER);
	}

	@GameTest(environment = WeaponBlockDamageGameTests.BLOCKS, maxTicks = 40)
	public void bulletOnTheFanCellHitsTheBlockOnce(GameTestHelper helper) {
		ThrusterChecks.bulletOnTheFrontCell(helper, ModBlocks.ATMOSPHERIC_THRUSTER);
	}

	// --- Poussée, masse, terminal ----------------------------------------------------------------------------

	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void thrustPushesOppositeTheNozzleWithoutTorque(GameTestHelper helper) {
		ThrusterChecks.thrustWithoutTorque(helper, ModBlocks.ATMOSPHERIC_THRUSTER, mount -> {
		});
	}

	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void massIsSpreadOverBothCells(GameTestHelper helper) {
		ThrusterChecks.massSpread(helper, ModBlocks.ATMOSPHERIC_THRUSTER);
	}

	@GameTest(maxTicks = 40)
	public void oneTerminalEntry(GameTestHelper helper) {
		ThrusterChecks.terminalEntry(helper, ModBlocks.ATMOSPHERIC_THRUSTER);
	}

	// --- À bord, projection --------------------------------------------------------------------------------------

	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void turnedDisassemblyKeepsAllCells(GameTestHelper helper) {
		ThrusterChecks.turnedDisassembly(helper, ModBlocks.ATMOSPHERIC_THRUSTER);
	}

	@GameTest(maxTicks = 200)
	public void shipWelderPlacesAProjectedThrusterSeenThroughTheFrontCell(GameTestHelper helper) {
		ThrusterChecks.welderProjection(helper, ModBlocks.ATMOSPHERIC_THRUSTER);
	}
}
