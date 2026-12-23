package com.spacecraft.content.block.ship;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.ship.control.SeatFrame;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Repli et cases d'un siège d'une case (relecture du lot 2 de COCKPIT_L_DESIGN) : {@link ControlSeat#orDefault} pour un état qui
 * n'est plus un poste, ordre des sondes de pièce et des sorties du siège de pilotage ({@link ControlSeatBlock} délègue à
 * {@link DetachedSeat#probesAround} et {@link DetachedSeat#exitsAround} avec son {@code FACING}), points d'extension par défaut.
 * Le poste de pilotage (bloc enregistré, 6 cases) est couvert par les GameTests {@code cockpit_game_tests_*}.
 */
class ControlSeatTest {
	private static final BlockPos SEAT = new BlockPos(-7, 64, 13);

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void orDefaultFallsBackToASingleCellSeatFacingTheStateFront() {
		BlockState air = Blocks.AIR.defaultBlockState();
		assertNull(ControlSeat.of(air));
		assertFalse(ControlSeat.isOperationalSeat(air));
		ControlSeat fallback = ControlSeat.orDefault(air);
		assertSame(DetachedSeat.INSTANCE, fallback);
		assertEquals(ShapeOrientation.NORTH_UP, fallback.seatOrientation(air), "état sans face avant : nord");
		assertEquals(SeatFrame.COCKPIT_EYE_UP, fallback.eyeUp(), 0.0);
		assertEquals(SeatFrame.COCKPIT_EYE_BACK, fallback.eyeBack(), 0.0);
		assertTrue(fallback.needsHeadroom());
		assertFalse(fallback.suppliesLifeSupport());
		assertEquals("message.spacecraft.cockpit.occupied", fallback.occupiedMessage());
		// Un état qui a une face avant (propriété FACING de six directions) : le repli s'y tourne (SeatFrame.orientationOf).
		for (Direction facing : Direction.values()) {
			BlockState observer = Blocks.OBSERVER.defaultBlockState().setValue(SEBlock.FACING, facing);
			assertSame(DetachedSeat.INSTANCE, ControlSeat.orDefault(observer));
			assertEquals(SeatFrame.orientationOf(facing), ControlSeat.orDefault(observer).seatOrientation(observer), facing.toString());
			assertEquals(DetachedSeat.exitsAround(SEAT, facing), ControlSeat.orDefault(observer).exitCandidates(SEAT, observer));
			assertEquals(DetachedSeat.probesAround(SEAT, facing), ControlSeat.orDefault(observer).roomProbes(SEAT, observer));
		}
		Vector eye = Vector.of(SeatFrame.eyeLocal(SEAT, air, new org.joml.Vector3d()));
		assertEquals(Vector.of(SeatFrame.eyeLocal(SEAT, ShapeOrientation.NORTH_UP, SeatFrame.COCKPIT_EYE_UP, SeatFrame.COCKPIT_EYE_BACK,
			new org.joml.Vector3d())), eye, "œil du repli : celui du poste de pilotage, vers le nord");
	}

	@Test
	void singleCellSeatProbesAboveThenInFront() {
		for (Direction facing : Direction.values()) {
			assertEquals(List.of(SEAT.above(), SEAT.relative(facing)), DetachedSeat.probesAround(SEAT, facing), facing.toString());
		}
	}

	@Test
	void singleCellSeatExitsFrontTwiceFrontRightLeftBack() {
		assertEquals(List.of(SEAT.north(), SEAT.north(2), SEAT.east(), SEAT.west(), SEAT.south()), DetachedSeat.exitsAround(SEAT, Direction.NORTH));
		assertEquals(List.of(SEAT.east(), SEAT.east(2), SEAT.south(), SEAT.north(), SEAT.west()), DetachedSeat.exitsAround(SEAT, Direction.EAST));
		assertEquals(List.of(SEAT.south(), SEAT.south(2), SEAT.west(), SEAT.east(), SEAT.north()), DetachedSeat.exitsAround(SEAT, Direction.SOUTH));
		assertEquals(List.of(SEAT.west(), SEAT.west(2), SEAT.north(), SEAT.south(), SEAT.east()), DetachedSeat.exitsAround(SEAT, Direction.WEST));
		// Siège tourné vers le haut ou le bas : l'avant des sorties est le nord.
		for (Direction vertical : new Direction[] {Direction.UP, Direction.DOWN}) {
			assertEquals(DetachedSeat.exitsAround(SEAT, Direction.NORTH), DetachedSeat.exitsAround(SEAT, vertical), vertical.toString());
		}
	}

	@Test
	void defaultExtensionPointsAreThoseOfASingleCellSeat() {
		BlockState air = Blocks.AIR.defaultBlockState();
		ControlSeat seat = ControlSeat.orDefault(air);
		assertEquals(SEAT.above(), seat.exitColumn(SEAT, air), "colonne de sortie : au-dessus du siège");
		assertEquals(List.of(), seat.worldExitCandidates(SEAT, air), "au sol : la recherche générique fait foi");
		assertEquals(List.of(SEAT.above(), SEAT), seat.worldTopExits(SEAT, air), "dessus : sur le siège, puis dans sa case");
		AABB box = seat.occupantBox(SEAT, air);
		assertEquals(new AABB(-7, 64, 13, -6, 66, 14), box, "boîte de la caméra au sol : le siège et la case du dessus");
		assertEquals(-6.5, box.getCenter().x, 0.0);
		assertEquals(65.0, box.getCenter().y, 0.0, "centre à 1 bloc au-dessus du bas du siège, comme avant");
		assertEquals(13.5, box.getCenter().z, 0.0);
	}

	/** Vecteur comparable par valeur (JOML compare déjà par valeur, mais garde le message lisible). */
	private record Vector(double x, double y, double z) {
		static Vector of(org.joml.Vector3d v) {
			return new Vector(v.x, v.y, v.z);
		}
	}
}
