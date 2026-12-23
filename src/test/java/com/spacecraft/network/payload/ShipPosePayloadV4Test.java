package com.spacecraft.network.payload;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.control.ShipController;
import com.spacecraft.ship.control.ShipThrust;
import com.spacecraft.ship.math.ShipTransform;
import io.netty.buffer.Unpooled;
import it.unimi.dsi.fastutil.longs.Long2ByteMap;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import java.util.Random;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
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
 * Pose v4 (THRUSTER_EFFECTS_DESIGN §3.2, étape 3) : aller-retour exact de la poussée, 4 à 10 octets de plus que la pose v3 avec
 * {@code HAS_THRUST}, aucun sans ; les anciens constructeurs donnent une pose sans poussée, octet pour octet celle de la v3 ; le drapeau
 * suit la présence de la poussée. Listes des propulseurs muets et bridés : aller-retour et bornes.
 */
class ShipPosePayloadV4Test {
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
		return new ShipTransform(new Vector3d(-812.5, 140.25, 33.0), new Quaterniond(0.1, 0.7, 0.0, 0.7).normalize(), new Vector3d(2.5, 1.5, 4.0));
	}

	@Test
	void thrustRoundTripsAndCostsFourToTenBytes() {
		Random random = new Random(11L);
		int[] size = new int[1];
		for (int i = 0; i < 200; i++) {
			int wheelFlags = random.nextBoolean() ? ShipPosePayload.HAS_STEER : 0;
			double steer = random.nextDouble() * 2.0 - 1.0;
			ShipPosePayload v3 = new ShipPosePayload(9, 1000L + i, pose(), new Vec3(1.0, -2.0, 3.5), new Vec3(0.0, 0.25, 0.0), 77,
				ShipPosePayload.DAMPENERS, wheelFlags, steer);
			roundTrip(ShipPosePayload.CODEC, v3, size);
			int v3Size = size[0];
			double[] throttle = new double[6];
			for (int d = 0; d < 6; d++) {
				throttle[d] = random.nextInt(4) == 0 ? random.nextDouble() : 0.0;
			}
			ShipThrust thrust = ShipThrust.of(throttle, random.nextDouble(), random.nextDouble(), random.nextDouble());
			ShipPosePayload v4 = new ShipPosePayload(9, 1000L + i, pose(), new Vec3(1.0, -2.0, 3.5), new Vec3(0.0, 0.25, 0.0), 77,
				ShipPosePayload.DAMPENERS, wheelFlags, steer, thrust);
			assertTrue((v4.wheelFlags() & ShipPosePayload.HAS_THRUST) != 0, "drapeau posé");
			ShipPosePayload read = roundTrip(ShipPosePayload.CODEC, v4, size);
			assertEquals(thrust, read.thrust(), "poussée exacte");
			assertEquals(v4.wheelFlags(), read.wheelFlags());
			assertEquals(v4.steer(), read.steer(), 1.0e-4);
			int extra = size[0] - v3Size;
			assertTrue(extra >= 4 && extra <= 10, "surcoût de la v4 : " + extra + " octets");
			assertEquals(thrust.wireSize(), extra);
		}
	}

	@Test
	void oldConstructorsHaveNoThrust() {
		int[] size = new int[1];
		ShipPosePayload plain = new ShipPosePayload(4, 9L, pose(), Vec3.ZERO, Vec3.ZERO);
		assertNull(plain.thrust());
		assertEquals(0, plain.wheelFlags() & ShipPosePayload.HAS_THRUST);
		ShipPosePayload decoded = roundTrip(ShipPosePayload.CODEC, plain, size);
		assertNull(decoded.thrust(), "pose sans poussée");
		int v2Size = size[0];
		ShipPosePayload v3 = new ShipPosePayload(4, 9L, pose(), Vec3.ZERO, Vec3.ZERO, ShipPosePayload.NO_ACK, 0, 0, 0.0);
		roundTrip(ShipPosePayload.CODEC, v3, size);
		assertEquals(v2Size, size[0], "aucun octet de plus sans poussée");
		// Un drapeau HAS_THRUST demandé sans poussée est retiré (rien ne suit sur le fil).
		ShipPosePayload forged = new ShipPosePayload(4, 9L, pose(), Vec3.ZERO, Vec3.ZERO, 3, 0, ShipPosePayload.HAS_THRUST, 0.0);
		assertEquals(0, forged.wheelFlags() & ShipPosePayload.HAS_THRUST);
		assertNull(roundTrip(ShipPosePayload.CODEC, forged, size).thrust());
		assertEquals(v2Size, size[0]);
	}

	@Test
	void mutesRoundTripWithinBounds() {
		int[] size = new int[1];
		long[] positions = {new BlockPos(1, 2, 3).asLong(), new BlockPos(-40, 7, 900).asLong(), BlockPos.ZERO.relative(Direction.UP).asLong()};
		ShipThrusterMutesPayload read = roundTrip(ShipThrusterMutesPayload.CODEC, new ShipThrusterMutesPayload(12, positions), size);
		assertTrue(read.valid());
		assertEquals(12, read.shipId());
		assertEquals(positions.length, read.positions().length);
		for (int i = 0; i < positions.length; i++) {
			assertEquals(positions[i], read.positions()[i]);
		}
		ShipThrusterMutesPayload empty = roundTrip(ShipThrusterMutesPayload.CODEC, new ShipThrusterMutesPayload(12, new long[0]), size);
		assertTrue(empty.valid() && empty.positions().length == 0, "liste vide : tout redevient audible");
		ShipThrusterMutesPayload tooMany = new ShipThrusterMutesPayload(12, new long[5000]);
		assertFalse(tooMany.valid());
		assertEquals(0, roundTrip(ShipThrusterMutesPayload.CODEC, tooMany, size).positions().length, "hors bornes : rien n'est envoyé");
	}

	/** Propulseurs bridés à la suite des muets : aller-retour, liste vide d'un octet, bornes de la liste et du pourcentage. */
	@Test
	void limitsRoundTripWithinBounds() {
		int[] size = new int[1];
		long[] mutes = {new BlockPos(1, 2, 3).asLong()};
		roundTrip(ShipThrusterMutesPayload.CODEC, new ShipThrusterMutesPayload(12, mutes), size);
		int withoutLimits = size[0];
		assertEquals(1 + 1 + 8 + 1, withoutLimits, "aucun bridé : un octet");
		Long2ByteMap limits = new Long2ByteOpenHashMap();
		limits.put(new BlockPos(-40, 7, 900).asLong(), (byte) 1);
		limits.put(new BlockPos(5, -6, 7).asLong(), (byte) 99);
		ShipThrusterMutesPayload read = roundTrip(ShipThrusterMutesPayload.CODEC, new ShipThrusterMutesPayload(12, mutes, limits), size);
		assertTrue(read.valid());
		assertEquals(mutes[0], read.positions()[0]);
		assertEquals(limits, read.limits());
		assertEquals(withoutLimits + 2 * 9, size[0], "neuf octets par propulseur bridé");

		Long2ByteMap many = new Long2ByteOpenHashMap();
		for (int i = 0; i < ShipController.MAX_MUTES; i++) {
			many.put(i, (byte) 50);
		}
		assertEquals(many, roundTrip(ShipThrusterMutesPayload.CODEC, new ShipThrusterMutesPayload(12, new long[0], many), size).limits(), "liste pleine");
		many.put(ShipController.MAX_MUTES, (byte) 50);
		ShipThrusterMutesPayload tooMany = new ShipThrusterMutesPayload(12, mutes, many);
		assertFalse(tooMany.valid());
		ShipThrusterMutesPayload nothing = roundTrip(ShipThrusterMutesPayload.CODEC, tooMany, size);
		assertTrue(nothing.positions().length == 0 && nothing.limits().isEmpty(), "hors bornes : rien n'est envoyé");

		for (int percent : new int[] {0, 100, -1, Byte.MIN_VALUE}) {
			assertInvalid(1, percent, "limite de " + percent + " %");
		}
		assertInvalid(ShipController.MAX_MUTES + 1, 50, "liste trop longue annoncée");
		assertInvalid(-1, 50, "longueur négative");
	}

	/** Paquet forgé (un muet, {@code count} bridés annoncés, un seul écrit) : lu en entier, vide et invalide. */
	private static void assertInvalid(int count, int percent, String what) {
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
		buf.writeVarInt(12);
		buf.writeVarInt(1);
		buf.writeLong(BlockPos.ZERO.asLong());
		buf.writeVarInt(count);
		buf.writeLong(BlockPos.ZERO.asLong());
		buf.writeByte(percent);
		ShipThrusterMutesPayload read = ShipThrusterMutesPayload.CODEC.decode(buf);
		assertFalse(read.valid(), what);
		assertTrue(read.positions().length == 0 && read.limits().isEmpty(), what + " : rien de retenu");
		assertEquals(0, buf.readableBytes(), what + " : tampon entièrement lu");
	}
}
