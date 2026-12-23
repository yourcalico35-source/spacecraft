package com.spacecraft.network.payload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.ship.control.FlightModel;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.wheel.WheelParams;
import com.spacecraft.ship.wheel.WheelSet;
import com.spacecraft.ship.wheel.WheelSize;
import io.netty.buffer.Unpooled;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Payloads des roues (WHEELS_DESIGN, lot R3) : pose v3 (frein à main, braquage quantifié, rien de plus sans roue), roues d'un
 * vaisseau (spécifications identiques à celles du serveur après le fil, réglages exacts), modèle de vol avec l'énergie et la version
 * des roues (absents sans roue).
 */
class PayloadWheelsTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static <T> T roundTrip(StreamCodec<RegistryFriendlyByteBuf, T> codec, T payload, int[] size) {
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
		try {
			codec.encode(buf, payload);
			size[0] = buf.readableBytes();
			T decoded = codec.decode(buf);
			assertEquals(0, buf.readableBytes(), "tampon entièrement lu");
			return decoded;
		} finally {
			buf.release();
		}
	}

	private static ShipTransform pose() {
		return new ShipTransform(new Vector3d(12.5, 70.25, -3.0), new Quaterniond(0.0, 0.6, 0.0, 0.8), new Vector3d(1.5, 0.5, 2.5));
	}

	@Test
	void poseV3CarriesHandbrakeAndSteer() {
		int[] size = new int[1];
		ShipPosePayload plain = roundTrip(ShipPosePayload.CODEC, new ShipPosePayload(4, 9L, pose(), Vec3.ZERO, Vec3.ZERO, 3,
			ShipPosePayload.DAMPENERS), size);
		int plainSize = size[0];
		assertEquals(0, plain.wheelFlags());
		assertEquals(0.0, plain.steer());
		assertFalse(plain.handbrake());

		ShipPosePayload sent = new ShipPosePayload(4, 9L, pose(), Vec3.ZERO, Vec3.ZERO, 3, ShipPosePayload.DAMPENERS,
			ShipPosePayload.HANDBRAKE | ShipPosePayload.HAS_STEER, -0.375);
		ShipPosePayload received = roundTrip(ShipPosePayload.CODEC, sent, size);
		assertEquals(plainSize + 2, size[0], "braquage en short");
		assertTrue(received.handbrake());
		assertEquals(sent.flags(), received.flags());
		assertEquals(-0.375, received.steer(), 1.0 / 32767.0);
		assertEquals(1.0, roundTrip(ShipPosePayload.CODEC, new ShipPosePayload(4, 9L, pose(), Vec3.ZERO, Vec3.ZERO, 3, 0,
			ShipPosePayload.HAS_STEER, 7.0), size).steer(), 0.0, "braquage borné à [−1, 1]");
		assertEquals(0.0, new ShipPosePayload(4, 9L, pose(), Vec3.ZERO, Vec3.ZERO, 3, 0, 0, 0.5).steer(), 0.0, "sans HAS_STEER : nul");
	}

	@Test
	void wheelsPayloadGivesTheServerSpecs() {
		WheelParams tuned = WheelParams.defaults(WheelSize.MEDIUM).withStrengthPct(65, WheelSize.MEDIUM).withHeight(0.15, WheelSize.MEDIUM)
			.withTravel(0.45, WheelSize.MEDIUM).withMaxSpeed(17.3, WheelSize.MEDIUM).withMaxSteerDeg(22.5, WheelSize.MEDIUM)
			.withInvertSteering(true).withHandbrake(false).withPropulsionOverridePct(-40, WheelSize.MEDIUM);
		List<ShipWheelsPayload.Wheel> wheels = List.of(
			new ShipWheelsPayload.Wheel(new BlockPos(0, 0, 0), WheelSize.SMALL, Direction.WEST, true, true, WheelParams.defaults(WheelSize.SMALL)),
			new ShipWheelsPayload.Wheel(new BlockPos(-3, 2, 17), WheelSize.MEDIUM, Direction.EAST, true, false, tuned),
			new ShipWheelsPayload.Wheel(new BlockPos(5, -1, 4), WheelSize.LARGE, Direction.SOUTH, false, true, WheelParams.defaults(WheelSize.LARGE)));
		ShipWheelsPayload sent = new ShipWheelsPayload(11, 7, wheels);
		int[] size = new int[1];
		ShipWheelsPayload received = roundTrip(ShipWheelsPayload.CODEC, sent, size);
		assertTrue(received.valid());
		assertEquals(7, received.version());
		assertEquals(wheels, received.wheels(), "réglages exacts (doubles) après le fil");
		assertTrue(size[0] <= 3 + 3 * ShipWheelsPayload.WHEEL_BYTES, "taille : " + size[0]);
		List<WheelSet.Spec> specs = received.specs();
		assertEquals(2, specs.size(), "roues physiques seulement");
		assertEquals(sent.specs(), specs, "mêmes spécifications que le serveur");
		assertFalse(specs.get(1).propulsion(), "roue qui ne travaille pas : ni propulsion ni braquage");
		assertEquals(0.0, specs.get(1).propulsionOverride());
		assertEquals(1, received.specWheelIndices()[1]);
		double[] bounds = received.localBounds();
		assertTrue(bounds != null && bounds[1] < -0.4, "volumes balayés sous le vaisseau");
	}

	/** Roues hors service du HUD : arrêtée (physique, sans marche), abîmée (non physique), les deux ; une roue saine ne compte pas. */
	@Test
	void outOfServiceCountsStoppedAndBrokenWheels() {
		WheelParams params = WheelParams.defaults(WheelSize.SMALL);
		ShipWheelsPayload.Wheel healthy = new ShipWheelsPayload.Wheel(new BlockPos(0, 0, 0), WheelSize.SMALL, Direction.WEST, true, true, params);
		ShipWheelsPayload.Wheel stopped = new ShipWheelsPayload.Wheel(new BlockPos(2, 0, 0), WheelSize.SMALL, Direction.EAST, true, false, params);
		ShipWheelsPayload.Wheel broken = new ShipWheelsPayload.Wheel(new BlockPos(0, 0, 4), WheelSize.SMALL, Direction.WEST, false, true, params);
		ShipWheelsPayload.Wheel both = new ShipWheelsPayload.Wheel(new BlockPos(2, 0, 4), WheelSize.SMALL, Direction.EAST, false, false, params);
		assertEquals(0, new ShipWheelsPayload(1, 1, List.of(healthy)).outOfService());
		assertEquals(3, new ShipWheelsPayload(1, 1, List.of(healthy, stopped, broken, both)).outOfService());
		assertEquals(0, new ShipWheelsPayload(1, 1, List.of()).outOfService());
	}

	@Test
	void wheelsPayloadNeverReturnsOutOfBoundsValues() {
		// Réglages hors bornes sur le fil (paquet forgé) : ramenés dans les bornes de la taille à la lecture.
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
		try {
			buf.writeVarInt(3).writeVarInt(1).writeVarInt(1);
			buf.writeLong(BlockPos.ZERO.asLong()).writeByte(WheelSize.LARGE.ordinal()).writeByte(Direction.EAST.get3DDataValue()).writeByte(3);
			buf.writeByte(-100).writeByte(127).writeByte(120).writeByte(-1).writeByte(0xFF).writeByte(127).writeByte(-128);
			buf.writeDouble(Double.NaN).writeDouble(1.0e9).writeDouble(1.0e9).writeDouble(-5.0);
			ShipWheelsPayload read = ShipWheelsPayload.CODEC.decode(buf);
			assertEquals(0, buf.readableBytes());
			WheelParams params = read.wheels().getFirst().params();
			assertEquals(WheelParams.MIN_STRENGTH_PCT, params.strengthPct());
			assertEquals(100, params.dampingPct());
			assertEquals(0.0, params.height());
			assertEquals(0.90, params.travel(), 1.0e-12);
			assertEquals(100, params.frictionPct());
			assertEquals(0, params.powerPct());
			assertEquals(40.0, params.maxSpeed());
			assertEquals(0.0, params.maxSteerDeg());
			assertEquals(100, params.propulsionOverridePct());
			assertEquals(-100, params.steeringOverridePct());
		} finally {
			buf.release();
		}
	}

	@Test
	void warmStartRoundTripsAsFloats() {
		double[] lambdas = {1.0, 1234.5678, -0.125, 30000.0 / 7.0, 0.0, 0.0, 99.0, 0.5, -0.25, 1.0e-3};
		ShipWheelWarmStartPayload sent = new ShipWheelWarmStartPayload(5, 77L, 2, 0.05 / 3.0, lambdas);
		int[] size = new int[1];
		ShipWheelWarmStartPayload received = roundTrip(ShipWheelWarmStartPayload.CODEC, sent, size);
		assertTrue(received.valid());
		assertEquals(77L, received.tick());
		assertEquals(2, received.version());
		assertEquals(0.05 / 3.0, received.previousStep(), 0.0, "durée du sous-pas exacte");
		for (int i = 0; i < lambdas.length; i++) {
			assertEquals((float) lambdas[i], received.warmStart()[i], 0.0, "valeur " + i + " en float");
		}
		assertFalse(new ShipWheelWarmStartPayload(5, 77L, 2, 0.05, new double[7]).valid(), "5 valeurs par roue");
		assertEquals(0, roundTrip(ShipWheelWarmStartPayload.CODEC, new ShipWheelWarmStartPayload(5, 77L, 2, 0.05,
			new double[ShipWheelWarmStartPayload.MAX_VALUES + 5]), size).warmStart().length, "au-delà de 64 roues : rien n'est envoyé");
	}

	@Test
	void flightModelCarriesWheelEnergyAndVersion() {
		double[] thrust = {1.0, 2.0, 3.0, 4.0, 5.0, 6.0};
		FlightModel plain = new FlightModel(thrust, 10.0, 1000.0, new Matrix3d(), new Vector3d(1, 2, 3), ShapeOrientation.NORTH_UP, FlightModel.ACTIVE);
		int[] size = new int[1];
		ShipFlightModelPayload plainReceived = roundTrip(ShipFlightModelPayload.CODEC, new ShipFlightModelPayload(3, 40L, plain), size);
		int plainSize = size[0];
		assertEquals(plain, plainReceived.model());
		FlightModel wheeled = new FlightModel(thrust, 10.0, 1000.0, new Matrix3d(), new Vector3d(1, 2, 3), ShapeOrientation.NORTH_UP,
			FlightModel.ACTIVE | FlightModel.WHEELED | FlightModel.WHEELS_TOUCHING, 0.75, 300);
		ShipFlightModelPayload received = roundTrip(ShipFlightModelPayload.CODEC, new ShipFlightModelPayload(3, 40L, wheeled), size);
		assertEquals(wheeled, received.model());
		assertTrue(size[0] > plainSize, "énergie et version des roues sur le fil");
		assertTrue(received.model().wheelsTouching());
		assertTrue(wheeled.differsNotably(new FlightModel(thrust, 10.0, 1000.0, new Matrix3d(), new Vector3d(1, 2, 3), ShapeOrientation.NORTH_UP,
			wheeled.flags(), 0.75, 301)), "version des roues changée : renvoi");
		assertFalse(new FlightModel(thrust, 10.0, 1000.0, new Matrix3d(), new Vector3d(1, 2, 3), ShapeOrientation.NORTH_UP, wheeled.flags(), 2.0, 300)
			.isValid(), "énergie hors de [0, 1]");
	}
}
