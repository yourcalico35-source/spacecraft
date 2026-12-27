package com.spacecraft.space.gravity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.network.payload.ShipGravityFieldsPayload;
import com.spacecraft.ship.math.AxisRotation;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Angle de la gravité d'un générateur (P6B_DESIGN §22) : à 0°, les calculs d'avant au bit près ; à 90° et 180°, exactement une autre face ;
 * composition des deux angles, tours complets, grille tournée, paquet relu à l'identique, phrase de l'écran.
 */
class GravityPullTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static GravityPull of(ShapeOrientation orientation, int forward, int side) {
		return GravityPull.of(orientation.north().getOpposite(), orientation.up(), forward, side);
	}

	/** Mêmes nombres au bit près : un zéro négatif est refusé. */
	private static void assertExactly(Vec3 expected, Vec3 actual, String label) {
		assertEquals(expected, actual, label);
		for (double value : new double[] {actual.x, actual.y, actual.z}) {
			assertTrue(value != 0.0 || Double.doubleToRawLongBits(value) == 0L, label + " : zéro négatif dans " + actual);
		}
	}

	/** À 0°, les 24 poses du bloc tirent vers son dos, et la somme des champs est celle d'avant ce réglage, au bit près. */
	@Test
	void withoutTiltNothingChanges() {
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			Direction down = orientation.north().getOpposite();
			assertExactly(down.getUnitVec3(), of(orientation, 0, 0).vector(), orientation.toString());
		}
		Random random = new Random(26);
		for (int round = 0; round < 500; round++) {
			List<GravityFieldSpec> specs = new ArrayList<>();
			double gx = 0.0;
			double gy = 0.0;
			double gz = 0.0;
			double vertical = 0.0;
			for (int i = 0; i < 1 + random.nextInt(4); i++) {
				ShapeOrientation orientation = ShapeOrientation.values()[random.nextInt(24)];
				Direction down = orientation.north().getOpposite();
				float strength = Math.round((random.nextFloat() * 2.0F - 1.0F) * 20.0F) / 20.0F;
				specs.add(new GravityFieldSpec(BlockPos.ZERO, of(orientation, 0, 0), 2, 2, 2, strength, true));
				// Les lignes d'avant.
				gx += strength * down.getStepX();
				gy += strength * down.getStepY();
				gz += strength * down.getStepZ();
				vertical += down == Direction.DOWN ? strength : down == Direction.UP ? -strength : 0.0;
			}
			double length = Math.sqrt(gx * gx + gy * gy + gz * gz);
			double scale = length > 1.0 ? 1.0 / length : 1.0;
			Vector3d sum = new Vector3d();
			assertTrue(ArtificialGravity.addLocalSum(specs, 0.5, 0.5, 0.5, sum));
			assertEquals(new Vector3d().add(gx * scale, gy * scale, gz * scale), sum, "somme à bord, tirage " + round);
			assertEquals(Math.max(-1.0, Math.min(1.0, vertical)), ArtificialGravity.verticalSum(specs, 0.5, 0.5, 0.5), 0.0, "somme du monde, tirage " + round);
		}
	}

	/** 90° et 180° : exactement les autres faces, par l'avant comme par le côté. */
	@Test
	void quarterTurnsReachTheOtherFaces() {
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			GravityPull pull = of(orientation, 0, 0);
			Direction forward = orientation.up();
			Direction right = orientation.rotation().apply(Direction.WEST);
			assertEquals(right, pull.right(), "droite vue de la face, comme FaceFrame : " + orientation);
			assertExactly(forward.getUnitVec3(), of(orientation, 90, 0).vector(), "90° vers l'avant");
			assertExactly(forward.getOpposite().getUnitVec3(), of(orientation, -90, 0).vector(), "90° vers l'arrière");
			assertExactly(right.getUnitVec3(), of(orientation, 0, 90).vector(), "90° vers la droite");
			assertExactly(right.getOpposite().getUnitVec3(), of(orientation, 0, -90).vector(), "90° vers la gauche");
			assertExactly(orientation.north().getUnitVec3(), of(orientation, 180, 0).vector(), "180° par l'avant");
			assertExactly(orientation.north().getUnitVec3(), of(orientation, 0, 180).vector(), "180° par le côté");
			assertExactly(right.getUnitVec3(), of(orientation, 90, 90).vector(), "le côté passe après l'avant");
		}
	}

	/** Les deux angles : bas penché vers l'avant autour de l'axe de droite, puis le tout vers la droite ; toujours unitaire. */
	@Test
	void bothAnglesCompose() {
		Vec3 pull = GravityPull.of(Direction.DOWN, Direction.NORTH, 30, 0).vector();
		assertEquals(0.0, pull.distanceTo(new Vec3(0.0, -Math.cos(Math.toRadians(30.0)), -0.5)), 1.0e-12, "30° vers l'avant (nord) : " + pull);
		pull = GravityPull.of(Direction.DOWN, Direction.NORTH, 0, 30).vector();
		assertEquals(0.0, pull.distanceTo(new Vec3(0.5, -Math.cos(Math.toRadians(30.0)), 0.0)), 1.0e-12, "30° vers la droite (est) : " + pull);
		for (int forward = -180; forward <= 180; forward += 5) {
			for (int side = -180; side <= 180; side += 5) {
				Vec3 vector = GravityPull.of(Direction.DOWN, Direction.NORTH, forward, side).vector();
				assertEquals(1.0, vector.length(), 1.0e-15, "unitaire à " + forward + "°, " + side + "°");
				Vector3d reference = new Vector3d(0.0, -1.0, 0.0);
				// rotateX : le rotationX de Quaterniond est faux dans JOML 1.10.8 (cosinus écrit dans z).
				new Quaterniond().rotateX(Math.toRadians(forward)).transform(reference);
				Vector3d expected = reference.mul(Math.cos(Math.toRadians(side))).add(Math.sin(Math.toRadians(side)), 0.0, 0.0);
				assertEquals(0.0, expected.distance(vector.x, vector.y, vector.z), 1.0e-12, forward + "°, " + side + "° : " + vector + ", attendu " + expected);
			}
		}
	}

	@Test
	void anglesWrapAround() {
		assertEquals(0, GravityPull.wrap(360));
		assertEquals(180, GravityPull.wrap(180));
		assertEquals(180, GravityPull.wrap(-180));
		assertEquals(-175, GravityPull.wrap(185));
		assertEquals(5, GravityPull.wrap(-355));
		for (int degrees : new int[] {Integer.MIN_VALUE, -1_000_003, 1_000_003, Integer.MAX_VALUE}) {
			GravityPull pull = GravityPull.of(Direction.DOWN, Direction.NORTH, degrees, degrees);
			assertTrue(pull.forwardTilt() > -180 && pull.forwardTilt() <= 180, "ramené dans un tour : " + pull);
			assertEquals(1.0, pull.vector().length(), 1.0e-15);
		}
	}

	/** Grille tournée (24 rotations) : le bloc tourne, ses angles restent, et l'attraction tourne avec lui. */
	@Test
	void thePullTurnsWithTheBlock() {
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			Vec3 before = of(orientation, 35, -20).vector();
			for (AxisRotation rotation : AxisRotation.ALL) {
				Vector3d expected = rotation.transform(before.x, before.y, before.z, new Vector3d());
				Vec3 after = of(orientation.then(rotation), 35, -20).vector();
				assertEquals(0.0, expected.distance(after.x, after.y, after.z), 1.0e-15, orientation + " tourné par " + rotation);
			}
		}
	}

	/** Dans le monde : la part vers le bas, nulle à 90°, négative au-delà. */
	@Test
	void onlyTheDownwardShareActsInTheWorld() {
		int[] angles = {0, 60, 90, 120, 180};
		double[] shares = {1.0, 0.5, 0.0, -0.5, -1.0};
		for (int i = 0; i < angles.length; i++) {
			GravityPull pull = GravityPull.of(Direction.DOWN, Direction.EAST, angles[i], 0);
			assertEquals(shares[i], pull.downShare(), angles[i] % 90 == 0 ? 0.0 : 1.0e-15, angles[i] + "°");
			assertEquals(0.8F * shares[i], ArtificialGravity.vertical(new GravityFieldSpec(BlockPos.ZERO, pull, 1, 1, 1, 0.8F, true)), 1.0e-15);
		}
	}

	private static RegistryFriendlyByteBuf buffer() {
		return new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
	}

	/** Le paquet relu donne les mêmes champs, et le même vecteur au bit près : client et serveur calculent la même gravité. */
	@Test
	void thePayloadKeepsThePull() {
		List<GravityFieldSpec> fields = new ArrayList<>();
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			int i = orientation.ordinal();
			fields.add(new GravityFieldSpec(new BlockPos(i, -i, 3 * i), of(orientation, 15 * i - 170, 180 - 7 * i), 1 + i, 32, 5, -0.35F, i % 2 == 0));
		}
		RegistryFriendlyByteBuf buf = buffer();
		ShipGravityFieldsPayload.CODEC.encode(buf, new ShipGravityFieldsPayload(12, fields));
		ShipGravityFieldsPayload read = ShipGravityFieldsPayload.CODEC.decode(buf);
		assertTrue(read.valid());
		assertEquals(0, buf.readableBytes(), "paquet lu en entier");
		assertEquals(fields, read.fields());
		for (int i = 0; i < fields.size(); i++) {
			assertExactly(fields.get(i).pull().vector(), read.fields().get(i).pull().vector(), "vecteur du champ " + i);
		}
	}

	/** Paquet forgé : avant du bloc dans l'axe de son bas, angles démesurés : une direction unitaire quand même. */
	@Test
	void aForgedPullStaysAUnitVector() {
		RegistryFriendlyByteBuf buf = buffer();
		buf.writeVarInt(12);
		buf.writeVarInt(1);
		buf.writeLong(0L);
		buf.writeByte(Direction.UP.get3DDataValue());
		buf.writeByte(Direction.DOWN.get3DDataValue());
		buf.writeShort(Short.MIN_VALUE);
		buf.writeShort(Short.MAX_VALUE);
		buf.writeByte(3);
		buf.writeByte(3);
		buf.writeByte(3);
		buf.writeFloat(1.0F);
		buf.writeBoolean(true);
		ShipGravityFieldsPayload read = ShipGravityFieldsPayload.CODEC.decode(buf);
		GravityPull pull = read.fields().getFirst().pull();
		assertFalse(pull.forward().getAxis() == pull.down().getAxis(), "avant perpendiculaire au bas : " + pull);
		assertEquals(1.0, pull.vector().length(), 1.0e-15);
	}

	@Test
	void straightPullsAreShared() {
		assertSame(GravityPull.straight(Direction.WEST), GravityPull.straight(Direction.WEST));
		assertEquals(Direction.WEST.getUnitVec3(), GravityPull.straight(Direction.WEST).vector());
	}

	/** Phrase réduite à ses clés et à ses nombres : « tilted(down, 30, forward) ». */
	private static String read(Component text) {
		TranslatableContents contents = (TranslatableContents) text.getContents();
		String key = contents.getKey().substring(contents.getKey().lastIndexOf('.') + 1);
		if (contents.getArgs().length == 0) {
			return key;
		}
		List<String> args = new ArrayList<>();
		for (Object arg : contents.getArgs()) {
			args.add(arg instanceof Component component ? read(component) : arg.toString());
		}
		return key + "(" + String.join(", ", args) + ")";
	}

	private static String floor(int forward, int side) {
		return read(GravityPullText.of(GravityPull.of(Direction.DOWN, Direction.NORTH, forward, side), 1.0F));
	}

	@Test
	void thePullIsSaidInWords() {
		assertEquals("straight(down)", floor(0, 0));
		assertEquals("tilted(down, 30, forward)", floor(30, 0));
		assertEquals("tilted(down, 45, backward)", floor(-45, 0));
		assertEquals("tilted(forward, 40, down)", floor(50, 0));
		assertEquals("straight(forward)", floor(90, 0));
		assertEquals("tilted(backward, 30, up)", floor(-120, 0));
		assertEquals("tilted(up, 20, forward)", floor(160, 0));
		assertEquals("straight(up)", floor(180, 0));
		assertEquals("straight(up)", floor(0, 180));
		assertEquals("tilted(down, 15, left)", floor(0, -15));
		assertEquals("tilted_twice(down, 30, forward, 20, right)", floor(30, 20));
		assertEquals("tilted(right, 20, down)", floor(0, 70));
		assertEquals("between(right, 20, down, forward)", floor(30, 70));
		assertEquals("between(right, 45, down, forward)", floor(45, 45), "la droite est plus proche que le bas (0,71 contre 0,5)");
		assertEquals("tilted(down, 45, right)", floor(0, 45), "aussi proches : le bas d'abord");
		assertEquals("tilted_twice(down, 45, forward, 35, right)", floor(45, 35));
		assertEquals("straight(left)", floor(30, -90));
		assertEquals("tilted(up, 30, right)", floor(0, 150));
		GravityPull floor = GravityPull.of(Direction.DOWN, Direction.NORTH, 30, 20);
		assertEquals("tilted_twice(up, 30, backward, 20, left)", read(GravityPullText.of(floor, -1.0F)), "intensité négative : l'opposé");
		assertEquals("none", read(GravityPullText.of(floor, 0.0F)));
		// Bloc couché, sans roulis : son avant est en haut.
		GravityPull wall = GravityPull.of(Direction.SOUTH, Direction.UP, 0, 0);
		assertEquals("straight(back_face)", read(GravityPullText.of(wall, 1.0F)));
		assertEquals("tilted(back_face, 30, down)", read(GravityPullText.of(GravityPull.of(Direction.SOUTH, Direction.UP, -30, 0), 1.0F)));
		assertEquals("straight(front_face)", read(GravityPullText.of(wall, -1.0F)));
	}

	/** Dans toutes les poses et à tous les angles, la direction nommée la première est bien la plus proche du vecteur. */
	@Test
	void theFirstWordIsTheNearestDirection() {
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			for (int forward = -175; forward <= 180; forward += 5) {
				for (int side = -175; side <= 180; side += 5) {
					GravityPull pull = of(orientation, forward, side);
					String text = read(GravityPullText.of(pull, 1.0F));
					String first = text.substring(text.indexOf('(') + 1).split("[,)]")[0];
					Direction named = switch (first) {
						case "down" -> Direction.DOWN;
						case "up" -> Direction.UP;
						case "forward" -> pull.forward();
						case "backward" -> pull.forward().getOpposite();
						case "right" -> pull.right();
						case "left" -> pull.right().getOpposite();
						case "back_face" -> pull.down();
						default -> pull.down().getOpposite();
					};
					double share = pull.vector().dot(named.getUnitVec3());
					double nearest = Arrays.stream(Direction.values()).mapToDouble(direction -> pull.vector().dot(direction.getUnitVec3())).max().orElseThrow();
					assertTrue(share > nearest - 1.0e-9, orientation + ", " + forward + "°, " + side + "° : " + text + " (" + share + ", au mieux " + nearest + ")");
				}
			}
		}
	}
}
