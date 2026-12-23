package com.spacecraft.test;

import com.spacecraft.registry.ModBlocks;
import java.util.Set;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

/**
 * Propulseur ionique à empreinte (fiche 08) : 1×1×2, bouche quadrillée en case 0, platine (case principale) en case 1. Contrôles
 * communs ({@link ThrusterChecks}) : pose à l'outil et par l'objet (face cliquée, regard oblique, 24 orientations) ; meulage et
 * casse créative de chaque case (liste rendue une fois) ; aucun port ; tuyère dans les 24 orientations ; poussée opposée à la
 * tuyère au centre de masse (efficacité ionique dans l'air × énergie, aucune rotation), masse répartie ; une entrée au terminal ; à
 * bord puis désassemblage tourné ; soudeuse sur une projection vue par la case avant ; une balle sur la bouche comptée une fois.
 */
public class IonThrusterGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";

	@GameTest(maxTicks = 40)
	public void placementFollowsTheClickedFace(GameTestHelper helper) {
		ThrusterChecks.placement(helper, ModBlocks.ION_THRUSTER);
	}

	@GameTest(maxTicks = 40)
	public void grindingAnyCellReturnsTheListOnce(GameTestHelper helper) {
		ThrusterChecks.grindingAnyCell(helper, ModBlocks.ION_THRUSTER);
	}

	@GameTest(maxTicks = 40)
	public void creativeBreakOfAnyCellRemovesTheWholeThruster(GameTestHelper helper) {
		ThrusterChecks.creativeBreakAnyCell(helper, ModBlocks.ION_THRUSTER);
	}

	/** Aucun port : un propulseur ionique n'est relié qu'au réseau électrique (comme avant, comme dans SE). */
	@GameTest(maxTicks = 40)
	public void noConveyorConnectsOnAnyFace(GameTestHelper helper) {
		ThrusterChecks.ports(helper, ModBlocks.ION_THRUSTER, Set.of());
	}

	@GameTest(maxTicks = 40)
	public void nozzleIsTheTurnedModelFrontInEveryOrientation(GameTestHelper helper) {
		ThrusterChecks.nozzleInEveryOrientation(helper, ModBlocks.ION_THRUSTER);
	}

	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void thrustPushesOppositeTheNozzleWithoutTorque(GameTestHelper helper) {
		ThrusterChecks.thrustWithoutTorque(helper, ModBlocks.ION_THRUSTER, mount -> {
		});
	}

	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void massIsSpreadOverBothCells(GameTestHelper helper) {
		ThrusterChecks.massSpread(helper, ModBlocks.ION_THRUSTER);
	}

	@GameTest(maxTicks = 40)
	public void oneTerminalEntry(GameTestHelper helper) {
		ThrusterChecks.terminalEntry(helper, ModBlocks.ION_THRUSTER);
	}

	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void turnedDisassemblyKeepsBothCells(GameTestHelper helper) {
		ThrusterChecks.turnedDisassembly(helper, ModBlocks.ION_THRUSTER);
	}

	@GameTest(maxTicks = 200)
	public void shipWelderPlacesAProjectedThrusterSeenThroughTheFrontCell(GameTestHelper helper) {
		ThrusterChecks.welderProjection(helper, ModBlocks.ION_THRUSTER);
	}

	@GameTest(environment = WeaponBlockDamageGameTests.BLOCKS, maxTicks = 40)
	public void bulletOnTheMouthHitsTheBlockOnce(GameTestHelper helper) {
		ThrusterChecks.bulletOnTheFrontCell(helper, ModBlocks.ION_THRUSTER);
	}
}
