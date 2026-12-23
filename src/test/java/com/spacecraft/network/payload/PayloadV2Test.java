package com.spacecraft.network.payload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.math.ShipTransform;
import io.netty.buffer.Unpooled;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Payloads v2 posés au lot 0 de P8 (critère 0.4) : aller-retour des nouveaux champs (accusé et drapeaux de la pose,
 * numéro et drapeau de verrou de l'entrée pilote, état d'amarrage du HUD), valeurs par défaut des anciens constructeurs,
 * tampon entièrement lu.
 */
class PayloadV2Test {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static <T> T roundTrip(StreamCodec<RegistryFriendlyByteBuf, T> codec, T payload) {
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
		try {
			codec.encode(buf, payload);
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
	void shipPoseCarriesAckAndFlags() {
		ShipPosePayload sent = new ShipPosePayload(42, 1234567L, pose(), new Vec3(0.5, -1.25, 2.0), new Vec3(0.0, 0.125, 0.0), 41,
			ShipPosePayload.ASLEEP | ShipPosePayload.PARKED | ShipPosePayload.BELOW_WORLD);
		ShipPosePayload received = roundTrip(ShipPosePayload.CODEC, sent);
		assertEquals(42, received.entityId());
		assertEquals(1234567L, received.tick());
		assertEquals(41, received.ackSeq());
		assertEquals(sent.flags(), received.flags());
		assertTrue(received.hasFlag(ShipPosePayload.PARKED) && !received.hasFlag(ShipPosePayload.FROZEN));
		assertEquals(sent.velocity(), received.velocity());
		assertEquals(sent.angularVelocity(), received.angularVelocity());
		assertTrue(received.pose().position().equals(sent.pose().position()));
		assertTrue(received.pose().rotation().equals(sent.pose().rotation(), 1.0e-6));
	}

	@Test
	void shipPoseDefaultsHaveNoAck() {
		ShipPosePayload sent = new ShipPosePayload(7, 3L, pose(), Vec3.ZERO, Vec3.ZERO);
		assertEquals(ShipPosePayload.NO_ACK, sent.ackSeq());
		assertEquals(0, sent.flags());
		ShipPosePayload received = roundTrip(ShipPosePayload.CODEC, sent);
		assertEquals(ShipPosePayload.NO_ACK, received.ackSeq());
		assertEquals(0, received.flags());
	}

	@Test
	void pilotInputCarriesSequenceAndLock() {
		PilotInput input = new PilotInput(1.0F, -0.5F, 0.25F, 0.0F, -1.0F, 0.75F);
		PilotInputPayload sent = new PilotInputPayload(9, input, PilotInputPayload.FLAG_TOGGLE_LOCK | PilotInputPayload.FLAG_TOGGLE_DAMPENERS, 123456);
		PilotInputPayload received = roundTrip(PilotInputPayload.CODEC, sent);
		assertEquals(sent, received);
		assertTrue(received.toggleLock() && received.toggleDampeners());
		PilotInputPayload unnumbered = new PilotInputPayload(9, input, 0);
		assertEquals(0, unnumbered.seq());
		PilotInputPayload again = roundTrip(PilotInputPayload.CODEC, unnumbered);
		assertEquals(unnumbered, again);
		assertFalse(again.toggleLock());
	}

	@Test
	void pilotStatusCarriesDockState() {
		byte dock = (byte) (PilotStatusPayload.GEAR_LOCKED | PilotStatusPayload.CONTROLLED_BY_OTHER);
		PilotStatusPayload sent = new PilotStatusPayload(5, true, false, 0.5F, 1.0F, 0.04, 0.08, 12000.0, 9.81F, -1.0F, 0.5F, (byte) 2, dock);
		PilotStatusPayload received = roundTrip(PilotStatusPayload.CODEC, sent);
		assertEquals(sent, received);
		assertTrue(received.hasDockFlag(PilotStatusPayload.GEAR_LOCKED) && !received.hasDockFlag(PilotStatusPayload.CONNECTOR_READY));
	}
}
