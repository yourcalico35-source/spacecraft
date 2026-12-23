package com.spacecraft.test;

import com.spacecraft.registry.ModBlocks;
import java.util.Set;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;

/**
 * Gros propulseurs à empreinte : grand atmosphérique 2×2×4 (fiche 07b), gros ionique 3×2×4 (fiche 08b), gros hydrogène 4×3×4 (fiche
 * 09b). Contrôles communs de toutes tailles ({@link ThrusterChecks}), les mêmes que pour les petits : pose (face cliquée, regard
 * oblique, 24 orientations, objet sur le sol), meulage et casse créative par chacune des cases (liste rendue une fois), ports exacts
 * dans les 24 orientations (aucun pour l'atmosphérique et l'ionique ; cinq sur la tranche du dos pour l'hydrogène), tuyère dans les
 * 24 orientations, masse de la définition du bloc répartie sur toutes les cases, une entrée au terminal, désassemblage tourné,
 * soudeuse sur une projection (case principale hors de la sphère), balle sur la bouche comptée une fois, poussée de la définition du
 * bloc sans couple sur un vaisseau apparu au-dessus des barrières. Hydrogène : un réservoir posé contre le port du dessus (case
 * (1, 2, 3)) l'alimente et l'H2 brûlé suit son débit (66,7 L/tick à plein régime), contre le dessus d'une case voisine sans port il
 * ne l'alimente pas ; aucune volatilité.
 */
public class LargeThrusterGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	private static final String BLOCKS = WeaponBlockDamageGameTests.BLOCKS;
	private static final String BLASTS = WeaponBlockDamageGameTests.BLOCKS_BLASTS;
	/** Port du dessus du gros hydrogène ({@code MultiCellSpecs.LARGE_HYDROGEN_THRUSTER}), case et face du modèle. */
	private static final ThrusterChecks.Port HYDROGEN_TOP_PORT = new ThrusterChecks.Port(1, 2, 3, Direction.UP);
	/** Dessus de la case voisine du port du dessus, sans port. */
	private static final ThrusterChecks.Port HYDROGEN_TOP_NO_PORT = new ThrusterChecks.Port(2, 2, 3, Direction.UP);

	// --- Pose, conservation -------------------------------------------------------------------------------

	@GameTest(maxTicks = 40)
	public void largeAtmosphericPlacementFollowsTheClickedFace(GameTestHelper helper) {
		ThrusterChecks.placement(helper, ModBlocks.LARGE_ATMOSPHERIC_THRUSTER);
	}

	@GameTest(maxTicks = 40)
	public void largeAtmosphericGrindingAnyCellReturnsTheListOnce(GameTestHelper helper) {
		ThrusterChecks.grindingAnyCell(helper, ModBlocks.LARGE_ATMOSPHERIC_THRUSTER);
	}

	@GameTest(maxTicks = 40)
	public void largeAtmosphericCreativeBreakOfAnyCellRemovesTheWholeThruster(GameTestHelper helper) {
		ThrusterChecks.creativeBreakAnyCell(helper, ModBlocks.LARGE_ATMOSPHERIC_THRUSTER);
	}

	@GameTest(maxTicks = 40)
	public void largeIonPlacementFollowsTheClickedFace(GameTestHelper helper) {
		ThrusterChecks.placement(helper, ModBlocks.LARGE_ION_THRUSTER);
	}

	@GameTest(maxTicks = 40)
	public void largeIonGrindingAnyCellReturnsTheListOnce(GameTestHelper helper) {
		ThrusterChecks.grindingAnyCell(helper, ModBlocks.LARGE_ION_THRUSTER);
	}

	@GameTest(maxTicks = 40)
	public void largeIonCreativeBreakOfAnyCellRemovesTheWholeThruster(GameTestHelper helper) {
		ThrusterChecks.creativeBreakAnyCell(helper, ModBlocks.LARGE_ION_THRUSTER);
	}

	@GameTest(maxTicks = 40)
	public void largeHydrogenPlacementFollowsTheClickedFace(GameTestHelper helper) {
		ThrusterChecks.placement(helper, ModBlocks.LARGE_HYDROGEN_THRUSTER);
	}

	@GameTest(maxTicks = 40)
	public void largeHydrogenGrindingAnyCellReturnsTheListOnce(GameTestHelper helper) {
		ThrusterChecks.grindingAnyCell(helper, ModBlocks.LARGE_HYDROGEN_THRUSTER);
	}

	@GameTest(maxTicks = 40)
	public void largeHydrogenCreativeBreakOfAnyCellRemovesTheWholeThruster(GameTestHelper helper) {
		ThrusterChecks.creativeBreakAnyCell(helper, ModBlocks.LARGE_HYDROGEN_THRUSTER);
	}

	// --- À bord, projection, armes --------------------------------------------------------------------------------

	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void largeAtmosphericTurnedDisassemblyKeepsAllCells(GameTestHelper helper) {
		ThrusterChecks.turnedDisassembly(helper, ModBlocks.LARGE_ATMOSPHERIC_THRUSTER);
	}

	@GameTest(maxTicks = 200)
	public void largeAtmosphericShipWelderPlacesAProjectedThruster(GameTestHelper helper) {
		ThrusterChecks.welderProjection(helper, ModBlocks.LARGE_ATMOSPHERIC_THRUSTER);
	}

	@GameTest(environment = BLOCKS, maxTicks = 40)
	public void largeAtmosphericBulletOnTheMouthHitsTheBlockOnce(GameTestHelper helper) {
		ThrusterChecks.bulletOnTheFrontCell(helper, ModBlocks.LARGE_ATMOSPHERIC_THRUSTER);
	}

	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void largeIonTurnedDisassemblyKeepsAllCells(GameTestHelper helper) {
		ThrusterChecks.turnedDisassembly(helper, ModBlocks.LARGE_ION_THRUSTER);
	}

	@GameTest(maxTicks = 200)
	public void largeIonShipWelderPlacesAProjectedThruster(GameTestHelper helper) {
		ThrusterChecks.welderProjection(helper, ModBlocks.LARGE_ION_THRUSTER);
	}

	@GameTest(environment = BLOCKS, maxTicks = 40)
	public void largeIonBulletOnTheMouthHitsTheBlockOnce(GameTestHelper helper) {
		ThrusterChecks.bulletOnTheFrontCell(helper, ModBlocks.LARGE_ION_THRUSTER);
	}

	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void largeHydrogenTurnedDisassemblyKeepsAllCells(GameTestHelper helper) {
		ThrusterChecks.turnedDisassembly(helper, ModBlocks.LARGE_HYDROGEN_THRUSTER);
	}

	@GameTest(maxTicks = 200)
	public void largeHydrogenShipWelderPlacesAProjectedThruster(GameTestHelper helper) {
		ThrusterChecks.welderProjection(helper, ModBlocks.LARGE_HYDROGEN_THRUSTER);
	}

	@GameTest(environment = BLOCKS, maxTicks = 40)
	public void largeHydrogenBulletOnTheMouthHitsTheBlockOnce(GameTestHelper helper) {
		ThrusterChecks.bulletOnTheFrontCell(helper, ModBlocks.LARGE_HYDROGEN_THRUSTER);
	}

	/** Aucune volatilité, réservoir plein contre le port du dessus, dans les 24 orientations puis détruit par des balles. */
	@GameTest(environment = BLASTS, maxTicks = 40)
	public void largeHydrogenIsNotVolatile(GameTestHelper helper) {
		ThrusterChecks.notVolatile(helper, ModBlocks.LARGE_HYDROGEN_THRUSTER, HYDROGEN_TOP_PORT);
	}

	// --- Ports ---------------------------------------------------------------------------------------------

	@GameTest(maxTicks = 40)
	public void largeAtmosphericHasNoPort(GameTestHelper helper) {
		ThrusterChecks.portsAt(helper, ModBlocks.LARGE_ATMOSPHERIC_THRUSTER, Set.of());
	}

	@GameTest(maxTicks = 40)
	public void largeIonHasNoPort(GameTestHelper helper) {
		ThrusterChecks.portsAt(helper, ModBlocks.LARGE_ION_THRUSTER, Set.of());
	}

	/** Cinq ports sur la tranche du dos : dos et dessous de la case principale, flancs est et ouest, dessus ; jamais par la tuyère. */
	@GameTest(maxTicks = 40)
	public void largeHydrogenPortsAreOnTheBackSlice(GameTestHelper helper) {
		ThrusterChecks.portsAt(helper, ModBlocks.LARGE_HYDROGEN_THRUSTER, Set.of(new ThrusterChecks.Port(1, 0, 3, Direction.SOUTH),
			new ThrusterChecks.Port(3, 0, 3, Direction.EAST), new ThrusterChecks.Port(0, 0, 3, Direction.WEST), HYDROGEN_TOP_PORT,
			new ThrusterChecks.Port(1, 0, 3, Direction.DOWN)));
	}

	// --- Tuyère, masse, terminal ------------------------------------------------------------------------------

	@GameTest(maxTicks = 40)
	public void largeAtmosphericNozzleIsTheTurnedModelFront(GameTestHelper helper) {
		ThrusterChecks.nozzleInEveryOrientation(helper, ModBlocks.LARGE_ATMOSPHERIC_THRUSTER);
	}

	@GameTest(maxTicks = 40)
	public void largeIonNozzleIsTheTurnedModelFront(GameTestHelper helper) {
		ThrusterChecks.nozzleInEveryOrientation(helper, ModBlocks.LARGE_ION_THRUSTER);
	}

	@GameTest(maxTicks = 40)
	public void largeHydrogenNozzleIsTheTurnedModelFront(GameTestHelper helper) {
		ThrusterChecks.nozzleInEveryOrientation(helper, ModBlocks.LARGE_HYDROGEN_THRUSTER);
	}

	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void largeAtmosphericMassIsSpread(GameTestHelper helper) {
		ThrusterChecks.massSpread(helper, ModBlocks.LARGE_ATMOSPHERIC_THRUSTER);
	}

	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void largeIonMassIsSpread(GameTestHelper helper) {
		ThrusterChecks.massSpread(helper, ModBlocks.LARGE_ION_THRUSTER);
	}

	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void largeHydrogenMassIsSpread(GameTestHelper helper) {
		ThrusterChecks.massSpread(helper, ModBlocks.LARGE_HYDROGEN_THRUSTER);
	}

	@GameTest(maxTicks = 40)
	public void largeAtmosphericHasOneTerminalEntry(GameTestHelper helper) {
		ThrusterChecks.terminalEntry(helper, ModBlocks.LARGE_ATMOSPHERIC_THRUSTER);
	}

	@GameTest(maxTicks = 40)
	public void largeIonHasOneTerminalEntry(GameTestHelper helper) {
		ThrusterChecks.terminalEntry(helper, ModBlocks.LARGE_ION_THRUSTER);
	}

	@GameTest(maxTicks = 40)
	public void largeHydrogenHasOneTerminalEntry(GameTestHelper helper) {
		ThrusterChecks.terminalEntry(helper, ModBlocks.LARGE_HYDROGEN_THRUSTER);
	}

	// --- Poussée, carburant ------------------------------------------------------------------------------------

	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void largeAtmosphericPushesOppositeTheNozzle(GameTestHelper helper) {
		ThrusterChecks.thrustOfAnySize(helper, ModBlocks.LARGE_ATMOSPHERIC_THRUSTER, null, true);
	}

	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void largeIonPushesOppositeTheNozzle(GameTestHelper helper) {
		ThrusterChecks.thrustOfAnySize(helper, ModBlocks.LARGE_ION_THRUSTER, null, true);
	}

	/**
	 * Réservoir contre le port du dessus (1, 2, 3) : il alimente le propulseur, qui pousse de toute sa poussée et brûle l'H2 de sa
	 * commande à son débit (66,7 L/tick à plein régime, {@code BlockDefinitions#hydrogenFlow}).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void largeHydrogenIsFedThroughTheTopPort(GameTestHelper helper) {
		ThrusterChecks.thrustOfAnySize(helper, ModBlocks.LARGE_HYDROGEN_THRUSTER, HYDROGEN_TOP_PORT, true);
	}

	/** Réservoir contre le dessus de la case voisine (2, 2, 3), sans port : aucune poussée, l'H2 reste dans le réservoir. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void largeHydrogenIsNotFedBesideThePort(GameTestHelper helper) {
		ThrusterChecks.thrustOfAnySize(helper, ModBlocks.LARGE_HYDROGEN_THRUSTER, HYDROGEN_TOP_NO_PORT, false);
	}
}
