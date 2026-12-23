package com.spacecraft.remote.autopilot;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Données du pilote automatique (revue du lot 5) : point courant qui suit les opérations (M-4), points relus bornés (M-1). */
class AutopilotDataTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
		A = point("A", 10.0);
		B = point("B", 20.0);
		C = point("C", 30.0);
	}

	private static Waypoint point(String name, double x) {
		return new Waypoint(name, Level.OVERWORLD, new Vec3(x, 70.0, 0.0));
	}

	private static Waypoint A;
	private static Waypoint B;
	private static Waypoint C;

	private static AutopilotData data(List<Waypoint> points, int index) {
		return new AutopilotData(true, AutopilotMode.ONE_WAY, 5.0, points, index, 1, Optional.empty(), Optional.empty(),
			Optional.of(UUID.randomUUID()));
	}

	/** Points en double [A, A, B], point courant au second A : il reste ce point-là quoi qu'on retire ou échange. */
	@Test
	void currentPointFollowsTheOperationWithDuplicates() {
		AutopilotData data = data(List.of(A, A, B), 1);
		AutopilotData removedB = data.removePoint(2);
		assertEquals(1, removedB.index(), "B retiré après le courant : rang gardé");
		AutopilotData removedFirst = data.removePoint(0);
		assertEquals(0, removedFirst.index(), "premier A retiré avant le courant : un rang plus haut");
		assertEquals(List.of(A, B), removedFirst.points());
		AutopilotData removedCurrent = data.removePoint(1);
		assertEquals(1, removedCurrent.index(), "courant retiré : le suivant prend sa place");
		assertSame(B, removedCurrent.current());
		AutopilotData swapped = data.swapPoints(1, 2);
		assertEquals(2, swapped.index(), "courant descendu : il suit son point");
		assertEquals(List.of(A, B, A), swapped.points());
		AutopilotData other = data.swapPoints(0, 1);
		assertEquals(0, other.index(), "échangé avec l'autre A : il suit son point");
		AutopilotData far = data(List.of(A, B, C), 0).swapPoints(1, 2);
		assertEquals(0, far.index(), "échange sans le courant : rang gardé");
	}

	/** Revue du lot 6 (M-7) : au retour d'un aller-retour, le courant retiré laisse la place au point d'avant (le premier : le suivant). */
	@Test
	void currentPointRemovedOnTheWayBackAimsAtThePrevious() {
		AutopilotData back = new AutopilotData(true, AutopilotMode.ROUND_TRIP, 5.0, List.of(A, B, C), 1, -1, Optional.empty(), Optional.empty(),
			Optional.of(UUID.randomUUID()));
		AutopilotData removed = back.removePoint(1);
		assertEquals(0, removed.index(), "retour : le point d'avant");
		assertSame(A, removed.current());
		assertEquals(-1, removed.direction(), "sens gardé");
		AutopilotData first = new AutopilotData(true, AutopilotMode.ROUND_TRIP, 5.0, List.of(A, B, C), 0, -1, Optional.empty(), Optional.empty(),
			Optional.of(UUID.randomUUID())).removePoint(0);
		assertEquals(0, first.index(), "premier retiré au retour : borné au nouveau premier");
		assertSame(B, first.current());
		AutopilotData after = new AutopilotData(true, AutopilotMode.ROUND_TRIP, 5.0, List.of(A, B, C), 1, -1, Optional.empty(), Optional.empty(),
			Optional.of(UUID.randomUUID())).removePoint(2);
		assertEquals(1, after.index(), "point non courant : rang gardé");
	}

	@Test
	void lastPointRemovedFallsBackToThePrevious() {
		AutopilotData data = data(List.of(A, B, C), 2).removePoint(2);
		assertEquals(1, data.index());
		assertSame(B, data.current());
	}

	@Test
	void invalidOperationsChangeNothing() {
		AutopilotData data = data(List.of(A, B), 0);
		assertNull(data.removePoint(2));
		assertNull(data.removePoint(-1));
		assertNull(data.swapPoints(0, 2));
		assertNull(data.swapPoints(-1, 0));
		assertNull(data.swapPoints(1, 1));
		assertNull(data(List.of(), 0).clearPoints());
		AutopilotData cleared = data.clearPoints();
		assertTrue(cleared.points().isEmpty());
		assertFalse(cleared.engaged(), "sans point : pas engagé");
	}

	/** Points relus non finis ou au-delà des bornes GPS : retirés, point courant gardé ; plus aucun point : pas engagé. */
	@Test
	void unreadablePointsAreDroppedOnRead() {
		Waypoint nan = new Waypoint("NaN", Level.OVERWORLD, new Vec3(Double.NaN, 70.0, 0.0));
		Waypoint far = new Waypoint("Loin", Level.OVERWORLD, new Vec3(4.0e7, 70.0, 0.0));
		Waypoint high = new Waypoint("Haut", Level.OVERWORLD, new Vec3(0.0, 2.0e5, 0.0));
		AutopilotData data = data(List.of(nan, A, far, B, high), 3);
		assertEquals(List.of(A, B), data.points());
		assertSame(B, data.current(), "le point courant reste B");
		assertTrue(data.engaged());
		AutopilotData none = data(List.of(nan, far), 1);
		assertTrue(none.points().isEmpty());
		assertFalse(none.engaged());
	}

	/** Points qui ne valent pas dans le niveau du drone retirés, point courant gardé. */
	@Test
	void retainPointsKeepsTheCurrentOne() {
		AutopilotData data = data(List.of(A, B, C), 2).retainPoints(point -> point != B);
		assertEquals(List.of(A, C), data.points());
		assertSame(C, data.current());
		AutopilotData same = data(List.of(A, B), 0);
		assertEquals(same, same.retainPoints(point -> true));
	}

	/** Engagé : noté sur le vaisseau d'engagement ; la coupure le garde. */
	@Test
	void engagementNotesTheShip() {
		UUID ship = UUID.randomUUID();
		AutopilotData engaged = AutopilotData.DEFAULT.add(A).engage(null, ship, true);
		assertEquals(Optional.of(ship), engaged.ship());
		assertEquals(Optional.of(ship), engaged.disengage(AutopilotStop.MANUAL).ship());
		assertEquals(Optional.empty(), engaged.engagedBy());
	}

	/**
	 * Revue du lot 7, I-a : l'attaque garde le mode de parcours et le point courant, la coupure les rend ; le mode de parcours est
	 * sauvegardé, et déduit du mode pour des données d'avant.
	 */
	@Test
	void attackKeepsTheRouteMode() {
		AutopilotData route = data(List.of(A, B, C), 1).withMode(AutopilotMode.ROUND_TRIP);
		AutopilotData attack = route.withMode(AutopilotMode.TARGET);
		assertEquals(AutopilotMode.TARGET, attack.mode());
		assertEquals(AutopilotMode.ROUND_TRIP, attack.routeMode(), "mode de parcours gardé pendant l'attaque");
		assertEquals(1, attack.index(), "point courant gardé");
		AutopilotData patrol = attack.withRouteMode(AutopilotMode.PATROL);
		assertEquals(AutopilotMode.TARGET, patrol.mode(), "l'attaque continue");
		assertEquals(AutopilotMode.PATROL, patrol.routeMode());
		AutopilotData cut = patrol.disengage(AutopilotStop.TARGET_LOST);
		assertFalse(cut.engaged());
		assertEquals(AutopilotMode.PATROL, cut.mode(), "coupée : mode de parcours rétabli");
		assertEquals(1, cut.index());
		assertEquals(AutopilotMode.PATROL, cut.engage(null, UUID.randomUUID(), false).mode(), "reprise : jamais le mode cible");

		Tag saved = AutopilotData.CODEC.encodeStart(NbtOps.INSTANCE, patrol).getOrThrow();
		assertEquals(patrol, AutopilotData.CODEC.parse(NbtOps.INSTANCE, saved).getOrThrow(), "relu tel quel");
		CompoundTag old = (CompoundTag) AutopilotData.CODEC.encodeStart(NbtOps.INSTANCE, route).getOrThrow();
		old.remove("route_mode");
		assertEquals(AutopilotMode.ROUND_TRIP, AutopilotData.CODEC.parse(NbtOps.INSTANCE, old).getOrThrow().routeMode(),
			"données d'avant : mode de parcours déduit du mode");
		assertTrue(AutopilotData.DEFAULT.routeMode() != AutopilotMode.TARGET);
	}
}
