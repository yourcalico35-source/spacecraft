package com.spacecraft.pressure;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.network.payload.RoomDebugPayload;
import com.spacecraft.pressure.ship.RoomOxygenList;
import com.spacecraft.pressure.ship.ShipRoomManager;
import com.spacecraft.pressure.world.ChunkRoomOxygen;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.math.AxisRotation;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Codecs de la pressurisation (P7_DESIGN §16, étape 5) : superposition, état de pièce du joueur, O2 des chunks et des vaisseaux. */
class RoomCodecTest {
	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	@Test
	void debugPayloadRoundTripsWith4096Cells() {
		long[] cells = new long[RoomDebugPayload.MAX_CELLS];
		for (int i = 0; i < cells.length; i++) {
			cells[i] = BlockPos.asLong(i % 16, 64 + i / 256, (i / 16) % 16);
		}
		long[] breaches = {BlockPos.asLong(1, 2, 3), BlockPos.asLong(1, 2, 4)};
		RoomDebugPayload.RoomView view = new RoomDebugPayload.RoomView(12, 7, (byte) RoomStatus.SEALED.ordinal(), (byte) -1, 0.87F, 6525.0, 4096,
			cells, breaches);
		RoomDebugPayload payload = new RoomDebugPayload(42, false, new int[]{3, 5}, List.of(view));
		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), RegistryAccess.EMPTY);
		RoomDebugPayload.CODEC.encode(buf, payload);
		RoomDebugPayload copy = RoomDebugPayload.CODEC.decode(buf);
		assertEquals(42, copy.hostId());
		assertFalse(copy.clearAll());
		assertArrayEquals(new int[]{3, 5}, copy.removed());
		assertEquals(1, copy.rooms().size());
		RoomDebugPayload.RoomView read = copy.rooms().getFirst();
		assertEquals(12, read.id());
		assertEquals(7, read.version());
		assertEquals(0.87F, read.level());
		assertEquals(6525.0, read.litres());
		assertEquals(4096, read.volume());
		assertArrayEquals(cells, read.cells());
		assertArrayEquals(breaches, read.breaches());
		assertTrue(RoomDebugPayload.clear().clearAll());
	}

	@Test
	void roomAirStatusRoundTrips() {
		RoomAirStatus status = RoomAirStatus.of(new RoomAir(RoomAir.Kind.SEALED, 0.87F, true), false);
		assertEquals(87, status.percent());
		assertTrue(status.has(RoomAirStatus.SHIP));
		assertFalse(status.has(RoomAirStatus.BREATHABLE));
		ByteBuf buf = Unpooled.buffer();
		RoomAirStatus.STREAM_CODEC.encode(buf, status);
		assertEquals(status, RoomAirStatus.STREAM_CODEC.decode(buf));
		assertEquals(RoomAir.Kind.SEALED, status.airKind());
	}

	@Test
	void chunkRecordsRoundTripAndSkipBrokenElements() {
		ChunkRoomOxygen records = new ChunkRoomOxygen();
		assertTrue(records.put(BlockPos.asLong(1, 65, 1), 1971.0, false));
		assertFalse(records.put(BlockPos.asLong(1, 65, 1), 1971.0, false), "même valeur");
		records.put(BlockPos.asLong(-40, -10, 1_000_003), 12.5, false);
		ListTag list = (ListTag) ChunkRoomOxygen.CODEC.encodeStart(NbtOps.INSTANCE, records).getOrThrow();
		CompoundTag broken = new CompoundTag();
		broken.putLong("p", BlockPos.asLong(9, 9, 9));
		broken.put("o", StringTag.valueOf("plein"));
		list.add(broken);
		ChunkRoomOxygen copy = ChunkRoomOxygen.CODEC.parse(NbtOps.INSTANCE, list).getOrThrow();
		assertEquals(2, copy.size());
		assertEquals(1971.0, copy.get(BlockPos.asLong(1, 65, 1)));
		assertEquals(12.5, copy.get(BlockPos.asLong(-40, -10, 1_000_003)));
		assertTrue(copy.remove(BlockPos.asLong(1, 65, 1)));
		assertFalse(copy.remove(BlockPos.asLong(1, 65, 1)));
	}

	@Test
	void shipOxygenListRoundTrips() {
		RoomOxygenList list = new RoomOxygenList(List.of(new RoomOxygenList.Entry(BlockPos.asLong(0, 1, 2), 1620.0),
			new RoomOxygenList.Entry(BlockPos.asLong(5, 1, 2), 30.25)));
		Tag tag = RoomOxygenList.CODEC.encodeStart(NbtOps.INSTANCE, list).getOrThrow();
		assertEquals(list, RoomOxygenList.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow());
	}

	/** Règle d'étanchéité à l'écriture : absente d'une sauvegarde d'avant la 0.4.0, elle le reste tant que l'O2 n'est pas réécrit. */
	@Test
	void recordsRememberWhetherTheyPredateTheHalfFaceRule() {
		long seed = BlockPos.asLong(1, 65, 1);
		ListTag legacy = new ListTag();
		CompoundTag element = new CompoundTag();
		element.putLong("p", seed);
		element.putDouble("o", 1971.0);
		legacy.add(element);
		ChunkRoomOxygen records = ChunkRoomOxygen.CODEC.parse(NbtOps.INSTANCE, legacy).getOrThrow();
		assertTrue(records.isOld(seed));
		assertEquals(legacy, ChunkRoomOxygen.CODEC.encodeStart(NbtOps.INSTANCE, records).getOrThrow(), "réécrit à l'identique");
		assertFalse(records.put(seed, 1971.0, true), "réécrit sans changement");
		assertTrue(records.isOld(seed));
		assertTrue(records.put(seed, 1971.0, false), "réécrit avec la règle d'aujourd'hui");
		assertFalse(records.isOld(seed));
		ChunkRoomOxygen copy = ChunkRoomOxygen.CODEC.parse(NbtOps.INSTANCE, ChunkRoomOxygen.CODEC.encodeStart(NbtOps.INSTANCE, records).getOrThrow())
			.getOrThrow();
		assertFalse(copy.isOld(seed));

		CompoundTag ship = new CompoundTag();
		ship.putLong("seed", seed);
		ship.putDouble("litres", 1620.0);
		ListTag shipList = new ListTag();
		shipList.add(ship);
		RoomOxygenList list = RoomOxygenList.CODEC.parse(NbtOps.INSTANCE, shipList).getOrThrow();
		assertEquals(List.of(new RoomOxygenList.Entry(seed, 1620.0, true)), list.entries());
		assertEquals(shipList, RoomOxygenList.CODEC.encodeStart(NbtOps.INSTANCE, list).getOrThrow());
	}

	/** Fusion de vaisseaux : la graine change de repère, l'O2 d'avant la 0.4.0 reste à partager. */
	@Test
	void mappedOxygenRemembersItsRule() {
		RoomOxygenList list = new RoomOxygenList(List.of(new RoomOxygenList.Entry(BlockPos.asLong(0, 1, 2), 1620.0, true),
			new RoomOxygenList.Entry(BlockPos.asLong(5, 1, 2), 30.25)));
		RoomOxygenList mapped = ShipRoomManager.mapSeeds(list, new LocalMapping(AxisRotation.IDENTITY, new BlockPos(10, 0, -3)));
		assertEquals(List.of(new RoomOxygenList.Entry(BlockPos.asLong(10, 1, -1), 1620.0, true),
			new RoomOxygenList.Entry(BlockPos.asLong(15, 1, -1), 30.25)), mapped.entries());
	}

	/**
	 * Règle de respiration retenue (D8) : environnement OU pièce étanche ≥ 50 % ; pièce en attente dans un environnement
	 * irrespirable : valeur précédente (un environnement respirable l'emporte toujours).
	 */
	@Test
	void breathabilityCombinesEnvironmentAndRoom() {
		RoomAir half = new RoomAir(RoomAir.Kind.SEALED, 0.50F, false);
		RoomAir below = new RoomAir(RoomAir.Kind.SEALED, 0.49F, false);
		RoomAir leaking = new RoomAir(RoomAir.Kind.LEAKING, 0.0F, false);
		RoomAir pending = new RoomAir(RoomAir.Kind.PENDING, 0.0F, false);
		assertTrue(RoomAir.combine(true, RoomAir.NONE, false));
		assertTrue(RoomAir.combine(true, below, false), "environnement respirable : la pièce ne l'empêche pas");
		assertTrue(RoomAir.combine(false, half, false));
		assertFalse(RoomAir.combine(false, below, true));
		assertFalse(RoomAir.combine(false, leaking, true));
		assertTrue(RoomAir.combine(false, pending, true), "en attente : valeur précédente");
		assertFalse(RoomAir.combine(false, pending, false), "en attente : valeur précédente");
		assertTrue(RoomAir.combine(true, pending, false), "en attente à l'air libre : l'environnement l'emporte");
	}
}
