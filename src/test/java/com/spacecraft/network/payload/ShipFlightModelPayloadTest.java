package com.spacecraft.network.payload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.ship.control.FlightModel;
import io.netty.buffer.Unpooled;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import org.joml.Matrix3d;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Modèle de vol sur le fil avec le repère du poste en 24 orientations (COCKPIT_L_DESIGN §4.3, lot 2) : un octet, l'ordinal de
 * l'orientation ; un octet hors de 0..23 rend le modèle inutilisable (prédiction coupée). L'orientation compte dans l'égalité des
 * modèles et dans le renvoi au pilote.
 */
class ShipFlightModelPayloadTest {
	/** Octet de l'orientation : après {@code varint shipId} et {@code varLong tick} d'un octet chacun, 6 + 2 + 9 + 3 doubles. */
	private static final int ORIENTATION_OFFSET = 2 + 8 * (6 + 2 + 9 + 3);

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static FlightModel model(ShapeOrientation orientation, int flags) {
		double[] thrust = {1.0e5, 2.0e5, 3.0e5, 4.0e5, 5.0e5, 6.0e5};
		Matrix3d inertia = new Matrix3d(180_000.0, 4_000.0, -2_500.0, 4_000.0, 260_000.0, 1_200.0, -2_500.0, 1_200.0, 210_000.0);
		return new FlightModel(thrust, 9.0e4, 2.4e4, inertia, new Vector3d(2.4, -1.7, 3.1), orientation, flags, 0.5, 7);
	}

	private static RegistryFriendlyByteBuf encode(ShipFlightModelPayload payload) {
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
		ShipFlightModelPayload.CODEC.encode(buf, payload);
		return buf;
	}

	@Test
	void everyOrientationSurvivesTheWire() {
		int flags = FlightModel.ACTIVE | FlightModel.DAMPENERS | FlightModel.WHEELED;
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			FlightModel sent = model(orientation, flags);
			RegistryFriendlyByteBuf buf = encode(new ShipFlightModelPayload(3, 40L, sent));
			try {
				assertEquals(orientation.ordinal(), buf.getUnsignedByte(ORIENTATION_OFFSET), orientation + " : un octet, l'ordinal");
				ShipFlightModelPayload received = ShipFlightModelPayload.CODEC.decode(buf);
				assertEquals(0, buf.readableBytes(), "tampon entièrement lu");
				assertTrue(received.orientationValid(), orientation + " : orientation lisible");
				assertTrue(received.valid(), orientation + " : modèle utilisable");
				assertEquals(orientation, received.model().orientation());
				assertEquals(sent, received.model(), orientation + " : modèle identique");
				assertEquals(sent.hashCode(), received.model().hashCode());
				assertFalse(sent.differsNotably(received.model()), orientation + " : rien à renvoyer");
			} finally {
				buf.release();
			}
		}
	}

	@Test
	void orientationOutsideTheTwentyFourIsRejected() {
		for (int value : new int[] {ShapeOrientation.values().length, 0x7F, 0xFF}) {
			RegistryFriendlyByteBuf buf = encode(new ShipFlightModelPayload(3, 40L, model(ShapeOrientation.EAST_DOWN, FlightModel.ACTIVE)));
			try {
				buf.setByte(ORIENTATION_OFFSET, value);
				ShipFlightModelPayload received = ShipFlightModelPayload.CODEC.decode(buf);
				assertEquals(0, buf.readableBytes(), "tampon entièrement lu");
				assertFalse(received.orientationValid(), "octet " + value + " hors de 0..23");
				assertFalse(received.valid(), "octet " + value + " : prédiction coupée");
				assertEquals(ShapeOrientation.NORTH_UP, received.model().orientation(), "repli sur l'identité");
			} finally {
				buf.release();
			}
		}
	}

	@Test
	void orientationCountsInEqualityAndResend() {
		FlightModel north = model(ShapeOrientation.NORTH_UP, FlightModel.ACTIVE);
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			FlightModel other = model(orientation, FlightModel.ACTIVE);
			if (orientation == ShapeOrientation.NORTH_UP) {
				assertEquals(north, other);
				assertEquals(north.hashCode(), other.hashCode());
				assertFalse(other.differsNotably(north));
			} else {
				assertNotEquals(north, other, orientation + " : autre poste");
				assertTrue(other.differsNotably(north), orientation + " : changement de poste renvoyé au pilote");
			}
		}
	}
}
