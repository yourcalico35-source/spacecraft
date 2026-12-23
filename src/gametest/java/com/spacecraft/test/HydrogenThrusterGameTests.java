package com.spacecraft.test;

import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.registry.ModBlocks;
import java.util.Set;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;

/**
 * Propulseur à hydrogène en relief (fiche 09) : 1×1×2 (cloche devant, dos et ses ports derrière), 24 orientations. Contrôles
 * communs ({@link ThrusterChecks}) : pose (face cliquée, regard oblique, 24 orientations), meulage et casse créative par chaque case
 * (liste rendue une fois), tuyère dans les 24 orientations, masse, terminal, désassemblage tourné, soudeuse sur une projection.
 * Propres au bloc : ports exactement au dos et aux quatre flancs de la case principale, jamais par la tuyère ; poussée exacte
 * (poussée maximale × carburant servi) avec l'H2 puisé par un port de flanc, sans couple, et H2 brûlé au débit du bloc ; aucune
 * volatilité (comme dans SE : rayon d'explosion nul dans les 24 orientations, détruit par des balles sans explosion, réservoir relié
 * intact).
 */
public class HydrogenThrusterGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	/** Port de flanc est de la case principale (dos, case (0, 0, 1) du modèle). */
	private static final ThrusterChecks.Port FLANK_PORT = new ThrusterChecks.Port(0, 0, 1, Direction.EAST);

	@GameTest(maxTicks = 40)
	public void placementFollowsTheClickedFace(GameTestHelper helper) {
		ThrusterChecks.placement(helper, ModBlocks.HYDROGEN_THRUSTER);
	}

	@GameTest(maxTicks = 40)
	public void grindingReturnsTheListOnce(GameTestHelper helper) {
		ThrusterChecks.grindingAnyCell(helper, ModBlocks.HYDROGEN_THRUSTER);
	}

	@GameTest(maxTicks = 40)
	public void creativeBreakRemovesTheThruster(GameTestHelper helper) {
		ThrusterChecks.creativeBreakAnyCell(helper, ModBlocks.HYDROGEN_THRUSTER);
	}

	/** Ports au dos (port peint de la platine) et aux quatre flancs (manchons), jamais par la tuyère, comme avant. */
	@GameTest(maxTicks = 40)
	public void portsAreTheBackAndTheFlanksNeverTheNozzle(GameTestHelper helper) {
		ThrusterChecks.ports(helper, ModBlocks.HYDROGEN_THRUSTER, Set.of(Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP,
			Direction.DOWN));
	}

	@GameTest(maxTicks = 40)
	public void nozzleIsTheTurnedModelFrontInEveryOrientation(GameTestHelper helper) {
		ThrusterChecks.nozzleInEveryOrientation(helper, ModBlocks.HYDROGEN_THRUSTER);
	}

	/** Poussée exacte et sans couple ; l'H2 vient d'un réservoir posé contre un port de flanc (est), sans électricité requise. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void thrustFromAFlankPortPushesOppositeTheNozzleWithoutTorque(GameTestHelper helper) {
		ThrusterChecks.thrustWithoutTorque(helper, ModBlocks.HYDROGEN_THRUSTER, mount -> {
			helper.setBlock(mount.east(), ModBlocks.HYDROGEN_TANK);
			helper.getBlockEntity(mount.east(), GasTankBlockEntity.class).setGasAmount(GasType.HYDROGEN, 1_000);
		});
	}

	/**
	 * Même port de flanc, vaisseau construit dans un stockage ({@link ThrusterChecks#thrustOfAnySize}) : poussée exacte, et l'H2
	 * brûlé est la commande servie au débit du bloc, 10 L/tick à plein régime ({@code BlockDefinitions#hydrogenFlow}).
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void burnsTheFlowOfItsThrust(GameTestHelper helper) {
		ThrusterChecks.thrustOfAnySize(helper, ModBlocks.HYDROGEN_THRUSTER, FLANK_PORT, true);
	}

	@GameTest(environment = NO_GRAVITY, maxTicks = 20)
	public void massIsTheDefinition(GameTestHelper helper) {
		ThrusterChecks.massSpread(helper, ModBlocks.HYDROGEN_THRUSTER);
	}

	@GameTest(maxTicks = 40)
	public void oneTerminalEntry(GameTestHelper helper) {
		ThrusterChecks.terminalEntry(helper, ModBlocks.HYDROGEN_THRUSTER);
	}

	@GameTest(environment = NO_GRAVITY, maxTicks = 40)
	public void turnedDisassemblyKeepsTheOrientation(GameTestHelper helper) {
		ThrusterChecks.turnedDisassembly(helper, ModBlocks.HYDROGEN_THRUSTER);
	}

	@GameTest(maxTicks = 200)
	public void shipWelderPlacesAProjectedThruster(GameTestHelper helper) {
		ThrusterChecks.welderProjection(helper, ModBlocks.HYDROGEN_THRUSTER);
	}

	/**
	 * Volatilité (comme dans SE, seuls les réservoirs d'H2 et les armes à missiles explosent) : dans les 24 orientations, empreinte
	 * 1×1×2 entière reposée à chaque fois et réservoir plein contre le port de flanc est, rayon d'explosion nul ; détruit par des balles,
	 * aucune explosion à sa place, aucune en attente ; le réservoir relié reste intact et garde son hydrogène
	 * ({@link ThrusterChecks#notVolatile}).
	 */
	@GameTest(environment = WeaponBlockDamageGameTests.BLOCKS_BLASTS, maxTicks = 40)
	public void notVolatileEvenWithAFullTankOnItsNetwork(GameTestHelper helper) {
		ThrusterChecks.notVolatile(helper, ModBlocks.HYDROGEN_THRUSTER, FLANK_PORT);
	}
}
