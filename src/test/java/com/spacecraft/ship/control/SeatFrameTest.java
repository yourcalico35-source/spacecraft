package com.spacecraft.ship.control;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import java.util.EnumSet;
import java.util.Random;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/**
 * Repère du poste en 24 orientations (COCKPIT_L_DESIGN §4.3, lot 2) : les 6 directions de l'ancien {@code FACING} gardent leurs
 * quaternions bit à bit, leur œil et leurs commandes ; dans les 24 orientations, l'avant du poste va sur le nord de l'orientation,
 * son haut sur son haut, la rotation est celle de la base {@link ShapeOrientation#rotation()} et le lacet libre suit l'axe du haut.
 */
class SeatFrameTest {
	private static final double EPSILON = 1.0e-12;
	/** Positions de siège essayées (origine, coordonnées négatives et grandes). */
	private static final BlockPos[] SEATS = {BlockPos.ZERO, new BlockPos(2, 0, 5), new BlockPos(-7, 64, 13), new BlockPos(-30_000, -60, 29_999)};
	/**
	 * Yeux essayés (au-dessus, en arrière du centre) : ancien poste de pilotage d'une case (0,1 ; 0,15), siège de pilotage (assise à
	 * 7 px, œil assis à 1,03, dossier à 10,75 px, demi-torse de 0,117), poste de pilotage de 6 cases (lot 3).
	 */
	private static final double[][] EYES = {
		{0.1, 0.15},
		{7.0 / 16.0 + 1.03 - 0.5, 10.75 / 16.0 - 0.117 - 0.5},
		{SeatFrame.COCKPIT_EYE_UP, SeatFrame.COCKPIT_EYE_BACK},
	};

	/** Œil du poste de pilotage (COCKPIT_L_DESIGN §4.4) : assis comme au siège de pilotage, 1 px en arrière, dans la verrière. */
	@Test
	void cockpitEyeIsTheSeatedEyeInTheCanopy() {
		assertEquals(7.0 / 16.0 + 1.03 - 0.5, SeatFrame.COCKPIT_EYE_UP, 1.0e-15);
		assertEquals(0.9675, SeatFrame.COCKPIT_EYE_UP, 1.0e-12);
		assertEquals(1.0 / 16.0, SeatFrame.COCKPIT_EYE_BACK, 0.0);
		Vector3d eye = SeatFrame.eyeLocal(BlockPos.ZERO, ShapeOrientation.NORTH_UP, SeatFrame.COCKPIT_EYE_UP, SeatFrame.COCKPIT_EYE_BACK,
			new Vector3d());
		assertEquals(BlockPos.ZERO.above(), BlockPos.containing(eye.x, eye.y, eye.z), "œil dans la case de la verrière, au-dessus du siège");
		assertEquals(25.0 / 16.0 - 1.0, eye.z, 1.0e-12, "œil à z = 25 px de l'empreinte (le siège commence à z = 16 px)");
	}

	/** Rotation d'un siège tourné vers {@code facing} telle qu'elle était avant les 24 orientations (référence recopiée). */
	private static Quaterniond legacyRotation(Direction facing) {
		Quaterniond dest = new Quaterniond();
		return switch (facing) {
			case NORTH -> dest.identity();
			case SOUTH -> dest.rotationY(Math.PI);
			case EAST -> dest.rotationY(-Math.PI / 2.0);
			case WEST -> dest.rotationY(Math.PI / 2.0);
			case DOWN -> dest.rotationAxis(-Math.PI / 2.0, 1.0, 0.0, 0.0);
			case UP -> dest.rotationAxis(Math.PI / 2.0, 1.0, 0.0, 0.0);
		};
	}

	/** Les quarts de tour laissent des résidus de 1e-17, ramenés à 0 comme dans {@code SeatFrame}. */
	private static Vector3d legacyRound(Vector3d v) {
		v.x = Math.abs(v.x) < 1.0e-9 ? 0.0 : v.x;
		v.y = Math.abs(v.y) < 1.0e-9 ? 0.0 : v.y;
		v.z = Math.abs(v.z) < 1.0e-9 ? 0.0 : v.z;
		return v;
	}

	private static Vector3d step(Direction direction) {
		return new Vector3d(direction.getStepX(), direction.getStepY(), direction.getStepZ());
	}

	private static void assertBits(double expected, double actual, String message) {
		assertEquals(Double.doubleToLongBits(expected), Double.doubleToLongBits(actual), message + " : " + expected + " / " + actual);
	}

	private static void assertClose(Vector3d expected, Vector3d actual, double tolerance, String message) {
		assertEquals(expected.x, actual.x, tolerance, message + " (x) : " + actual);
		assertEquals(expected.y, actual.y, tolerance, message + " (y) : " + actual);
		assertEquals(expected.z, actual.z, tolerance, message + " (z) : " + actual);
	}

	@Test
	void facingsMapToTheirOrientations() {
		assertEquals(ShapeOrientation.NORTH_UP, SeatFrame.orientationOf(Direction.NORTH));
		assertEquals(ShapeOrientation.SOUTH_UP, SeatFrame.orientationOf(Direction.SOUTH));
		assertEquals(ShapeOrientation.EAST_UP, SeatFrame.orientationOf(Direction.EAST));
		assertEquals(ShapeOrientation.WEST_UP, SeatFrame.orientationOf(Direction.WEST));
		assertEquals(ShapeOrientation.DOWN_NORTH, SeatFrame.orientationOf(Direction.DOWN));
		assertEquals(ShapeOrientation.UP_SOUTH, SeatFrame.orientationOf(Direction.UP));
		Set<ShapeOrientation> seen = EnumSet.noneOf(ShapeOrientation.class);
		for (Direction facing : Direction.values()) {
			assertEquals(facing, SeatFrame.orientationOf(facing).north(), "l'avant du poste est le FACING");
			seen.add(SeatFrame.orientationOf(facing));
		}
		assertEquals(6, seen.size(), "6 orientations distinctes");
	}

	@Test
	void legacyFacingsKeepTheirQuaternionsBitForBit() {
		for (Direction facing : Direction.values()) {
			Quaterniond expected = legacyRotation(facing);
			Quaterniond actual = SeatFrame.rotation(SeatFrame.orientationOf(facing), new Quaterniond());
			assertBits(expected.x, actual.x, facing + " x");
			assertBits(expected.y, actual.y, facing + " y");
			assertBits(expected.z, actual.z, facing + " z");
			assertBits(expected.w, actual.w, facing + " w");
		}
	}

	@Test
	void legacyFacingsKeepTheirEye() {
		for (Direction facing : Direction.values()) {
			ShapeOrientation orientation = SeatFrame.orientationOf(facing);
			for (BlockPos seat : SEATS) {
				for (double[] eye : EYES) {
					Vector3d expected = legacyRotation(facing).transform(new Vector3d(0.0, eye[0], eye[1]))
						.add(seat.getX() + 0.5, seat.getY() + 0.5, seat.getZ() + 0.5);
					Vector3d actual = SeatFrame.eyeLocal(seat, orientation, eye[0], eye[1], new Vector3d());
					assertClose(expected, actual, 1.0e-9, facing + " en " + seat.toShortString());
					assertEquals(expected, actual, facing + " : même œil, bit à bit");
				}
			}
		}
	}

	@Test
	void legacyFacingsKeepTheirCommands() {
		Random random = new Random(41L);
		for (Direction facing : Direction.values()) {
			ShapeOrientation orientation = SeatFrame.orientationOf(facing);
			for (int i = 0; i < 200; i++) {
				PilotInput input = i < 6 ? new PilotInput(i == 0 ? 1 : 0, i == 1 ? 1 : 0, i == 2 ? 1 : 0, i == 3 ? 1 : 0, i == 4 ? 1 : 0,
					i == 5 ? 1 : 0) : new PilotInput(random.nextInt(3) - 1, random.nextInt(3) - 1, random.nextInt(3) - 1,
					(float) random.nextGaussian(), (float) random.nextGaussian(), random.nextInt(3) - 1).sanitized();
				Vector3d move = legacyRound(legacyRotation(facing).transform(new Vector3d(input.right(), input.up(), -input.forward())));
				Vector3d turn = legacyRound(legacyRotation(facing).transform(new Vector3d(input.pitch(), -input.yaw(), -input.roll())));
				assertEquals(move, SeatFrame.moveToLocal(input, orientation, new Vector3d()), facing + " : translation de " + input);
				assertEquals(turn, SeatFrame.rotationToLocal(input, orientation, new Vector3d()), facing + " : rotation de " + input);
			}
		}
	}

	@Test
	void everyOrientationSendsFrontToNorthAndUpToUp() {
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			Quaterniond rotation = SeatFrame.rotation(orientation, new Quaterniond());
			assertEquals(1.0, rotation.lengthSquared(), EPSILON, orientation + " : quaternion unitaire");
			assertClose(step(orientation.north()), rotation.transform(new Vector3d(0.0, 0.0, -1.0)), EPSILON, orientation + " : avant");
			assertClose(step(orientation.up()), rotation.transform(new Vector3d(0.0, 1.0, 0.0)), EPSILON, orientation + " : haut");
			for (Direction direction : Direction.values()) {
				assertClose(step(orientation.rotation().apply(direction)), rotation.transform(step(direction)), EPSILON,
					orientation + " : image de " + direction + " comme la base de l'orientation");
			}
			Vector3d any = new Vector3d(0.3, -1.7, 2.9);
			assertClose(orientation.rotation().transform(any.x, any.y, any.z, new Vector3d()), rotation.transform(new Vector3d(any)), EPSILON,
				orientation + " : vecteur quelconque");
		}
	}

	@Test
	void everyOrientationMapsPilotCommandsToItsAxes() {
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			Vector3d right = step(orientation.rotation().apply(Direction.EAST));
			assertClose(step(orientation.north()), SeatFrame.moveToLocal(new PilotInput(0, 0, 1, 0, 0, 0), orientation, new Vector3d()), EPSILON,
				orientation + " : avant");
			assertClose(step(orientation.up()), SeatFrame.moveToLocal(new PilotInput(0, 1, 0, 0, 0, 0), orientation, new Vector3d()), EPSILON,
				orientation + " : haut");
			assertClose(right, SeatFrame.moveToLocal(new PilotInput(1, 0, 0, 0, 0, 0), orientation, new Vector3d()), EPSILON,
				orientation + " : droite");
			// Tangage vers le haut autour de la droite (+X), lacet à droite autour du bas (−Y), roulis à droite autour de l'avant (−Z).
			assertClose(right, SeatFrame.rotationToLocal(new PilotInput(0, 0, 0, 1, 0, 0), orientation, new Vector3d()), EPSILON,
				orientation + " : tangage");
			assertClose(step(orientation.base()), SeatFrame.rotationToLocal(new PilotInput(0, 0, 0, 0, 1, 0), orientation, new Vector3d()),
				EPSILON, orientation + " : lacet");
			assertClose(step(orientation.north()), SeatFrame.rotationToLocal(new PilotInput(0, 0, 0, 0, 0, 1), orientation, new Vector3d()),
				EPSILON, orientation + " : roulis");
		}
	}

	@Test
	void eyeFollowsTheOrientation() {
		BlockPos seat = new BlockPos(-7, 64, 13);
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			Vector3d expected = step(orientation.up()).mul(0.9).add(step(orientation.north()).mul(-0.25)).add(-6.5, 64.5, 13.5);
			assertClose(expected, SeatFrame.eyeLocal(seat, orientation, 0.9, 0.25, new Vector3d()), EPSILON, orientation + " : œil");
		}
	}

	@Test
	void yawAxisIsTheAxisOfUp() {
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			int expected = switch (orientation.up().getAxis()) {
				case X -> 0;
				case Y -> 1;
				case Z -> 2;
			};
			assertEquals(expected, ShipController.yawAxis(orientation), orientation + " : axe du haut");
			Vector3d up = SeatFrame.rotation(orientation, new Quaterniond()).transform(new Vector3d(0.0, 1.0, 0.0));
			assertEquals(1.0, Math.abs(up.get(ShipController.yawAxis(orientation))), EPSILON, orientation + " : le lacet tourne autour du haut");
		}
		for (Direction facing : Direction.values()) {
			assertEquals(facing.getAxis() == Direction.Axis.Y ? 2 : 1, ShipController.yawAxis(SeatFrame.orientationOf(facing)),
				facing + " : même axe qu'avec FACING");
		}
	}

	// --- Lacet de l'occupant (ShipEntity#positionRider) -----------------------------------------------------------

	/** Ancienne règle, recopiée : lacet de l'avant, ou du haut sous 1e-6 de composante horizontale. */
	private static double legacyRiderYaw(Vector3d f, Vector3d u) {
		if (Math.hypot(f.x, f.z) < 1.0e-6) {
			double sign = f.y > 0.0 ? -1.0 : 1.0;
			return Math.toDegrees(Math.atan2(-sign * u.x, sign * u.z));
		}
		return Math.toDegrees(Math.atan2(-f.x, f.z));
	}

	private static double riderYaw(Vector3d f, Vector3d u) {
		return SeatFrame.riderYaw(f.x, f.y, f.z, u.x, u.y, u.z);
	}

	/** Écart de deux lacets ramené dans [0 ; 180]. */
	private static double yawGap(double a, double b) {
		return Math.abs(com.spacecraft.camera.OrbitMath.wrapDegrees(a - b));
	}

	/**
	 * Les 24 orientations sur un vaisseau de niveau, avec le bruit de pose des quarts de tour : même lacet que l'ancienne règle, bit à
	 * bit (avant horizontal : celui de l'avant ; vertical : celui du haut). Puis tout avant à au moins 0,05 de composante horizontale.
	 */
	@Test
	void riderYawKeepsTheHistoricalValues() {
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			Quaterniond rotation = SeatFrame.rotation(orientation, new Quaterniond());
			Vector3d f = rotation.transform(new Vector3d(0.0, 0.0, -1.0));
			Vector3d u = rotation.transform(new Vector3d(0.0, 1.0, 0.0));
			assertEquals((float) legacyRiderYaw(f, u), (float) riderYaw(f, u), 0.0F, orientation + " : lacet");
		}
		Random random = new Random(7L);
		for (int i = 0; i < 10_000; i++) {
			Quaterniond rotation = new Quaterniond().rotateXYZ(random.nextDouble() * 7.0, random.nextDouble() * 7.0, random.nextDouble() * 7.0);
			Vector3d f = rotation.transform(new Vector3d(0.0, 0.0, -1.0));
			Vector3d u = rotation.transform(new Vector3d(0.0, 1.0, 0.0));
			if (Math.hypot(f.x, f.z) >= SeatFrame.VERTICAL_FRONT_BLEND) {
				assertEquals(legacyRiderYaw(f, u), riderYaw(f, u), 0.0, "avant horizontal : lacet de l'avant");
			}
		}
	}

	/**
	 * Poste tourné vers le ciel (haut au nord), avant penché de moins de 1e-4 rad dans toutes les directions (vaisseau qui tangue
	 * au repos) : le lacet reste à moins de 1° de celui du haut. L'ancienne règle suivait la direction du bruit (jusqu'à 180°).
	 */
	@Test
	void riderYawIgnoresTheNoiseOfAVerticalFront() {
		Vector3d f0 = new Vector3d(0.0, 1.0, 0.0);
		Vector3d u0 = new Vector3d(0.0, 0.0, -1.0);
		double reference = riderYaw(f0, u0);
		double legacyWorst = 0.0;
		for (int k = 0; k < 360; k++) {
			double phi = Math.toRadians(k);
			for (double tilt : new double[] {2.0e-6, 1.0e-5, 1.0e-4}) {
				Quaterniond wobble = new Quaterniond().rotationAxis(tilt, Math.cos(phi), 0.0, Math.sin(phi));
				Vector3d f = wobble.transform(new Vector3d(f0));
				Vector3d u = wobble.transform(new Vector3d(u0));
				assertTrue(yawGap(riderYaw(f, u), reference) < 1.0, "penché de " + tilt + " rad vers " + k + "° : " + riderYaw(f, u));
				legacyWorst = Math.max(legacyWorst, yawGap(legacyRiderYaw(f, u), reference));
			}
		}
		assertTrue(legacyWorst > 90.0, "l'ancienne règle aurait dû suivre le bruit : " + legacyWorst);
	}

	/**
	 * Même poste penché sur le côté (autour de l'axe nord-sud) de 0 à 0,06 rad : le lacet passe de celui du haut à celui de l'avant
	 * (90° plus loin) sans saut, par pas de 1e-4 rad : jamais plus de 1° d'un pas au suivant.
	 */
	@Test
	void riderYawBlendsWithoutJumps() {
		Vector3d f0 = new Vector3d(0.0, 1.0, 0.0);
		Vector3d u0 = new Vector3d(0.0, 0.0, -1.0);
		double previous = riderYaw(f0, u0);
		double worst = 0.0;
		for (int step = 1; step <= 600; step++) {
			Quaterniond tilt = new Quaterniond().rotationAxis(step * 1.0e-4, 0.0, 0.0, 1.0);
			Vector3d f = tilt.transform(new Vector3d(f0));
			Vector3d u = tilt.transform(new Vector3d(u0));
			double yaw = riderYaw(f, u);
			worst = Math.max(worst, yawGap(yaw, previous));
			previous = yaw;
		}
		assertTrue(worst < 1.0, "saut de lacet de " + worst + "° d'un pas au suivant");
		Quaterniond end = new Quaterniond().rotationAxis(0.06, 0.0, 0.0, 1.0);
		Vector3d f = end.transform(new Vector3d(f0));
		assertEquals(Math.toDegrees(Math.atan2(-f.x, f.z)), previous, 0.0, "au-delà de 0,05 : lacet de l'avant");
	}
}
