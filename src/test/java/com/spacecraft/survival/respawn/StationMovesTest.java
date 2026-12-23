package com.spacecraft.survival.respawn;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.survival.respawn.StationMoves.Place;
import com.spacecraft.survival.respawn.StationMoves.Spot;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Stations converties (base ↔ vaisseau) : dernière place par identifiant, plafond, sauvegarde ; lien d'avant l'identifiant relu. */
class StationMovesTest {
	private static final BlockPos BASE = new BlockPos(100, 64, -20);
	private static final BlockPos LOCAL = new BlockPos(3, 1, 2);

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static Spot world(BlockPos pos) {
		return new Spot(Place.world(Level.OVERWORLD, pos), pos.north(), 0.0F);
	}

	private static Spot aboard(long ship) {
		return new Spot(Place.aboard(new UUID(0, ship), LOCAL), LOCAL.above(), 90.0F);
	}

	@Test
	void eachStationKeepsItsLastPlaceOnly() {
		StationMoves moves = new StationMoves();
		moves.put(7, aboard(1));
		moves.put(8, aboard(2));
		moves.put(7, world(BASE));
		assertEquals(world(BASE), moves.get(7));
		assertEquals(aboard(2), moves.get(8));
		assertNull(moves.get(9));
		assertEquals(2, moves.size());
	}

	@Test
	void oldestConversionLeavesWhenFull() {
		StationMoves moves = new StationMoves();
		for (int i = 1; i <= StationMoves.MAX_STATIONS; i++) {
			moves.put(i, aboard(i));
		}
		// Reconvertie : elle redevient la plus récente, la suivante sort à sa place.
		moves.put(1, world(BASE));
		moves.put(-5, aboard(5));
		assertEquals(StationMoves.MAX_STATIONS, moves.size());
		assertNotNull(moves.get(1));
		assertNull(moves.get(2));
		assertNotNull(moves.get(3));
	}

	@Test
	void savedAndReadBack() {
		StationMoves moves = new StationMoves();
		moves.put(-123456789L, aboard(1));
		moves.put(42, new Spot(Place.world(Level.NETHER, BASE), BASE.above(), -90.0F));
		StationMoves read = StationMoves.CODEC.parse(NbtOps.INSTANCE, StationMoves.CODEC.encodeStart(NbtOps.INSTANCE, moves).getOrThrow()).getOrThrow();
		assertEquals(2, read.size());
		assertEquals(moves.get(-123456789L), read.get(-123456789L));
		assertEquals(moves.get(42), read.get(42));
	}

	/** Une entrée abîmée (ni dimension ni vaisseau) est oubliée sans perdre les autres, comme les relit le stockage de vanilla. */
	@Test
	void brokenEntryIsDroppedAlone() {
		StationMoves moves = new StationMoves();
		moves.put(1, aboard(1));
		moves.put(2, aboard(2));
		CompoundTag tag = (CompoundTag) StationMoves.CODEC.encodeStart(NbtOps.INSTANCE, moves).getOrThrow();
		tag.getListOrEmpty("stations").getCompoundOrEmpty(0).getCompoundOrEmpty("spot").getCompoundOrEmpty("place").remove("ship");
		StationMoves read = StationMoves.CODEC.parse(NbtOps.INSTANCE, tag).resultOrPartial().orElseThrow();
		assertNull(read.get(1));
		assertEquals(aboard(2), read.get(2));
	}

	@Test
	void linkSavedBeforeTheIdentifierIsStillRead() {
		RespawnLink link = new RespawnLink(RespawnLink.Kind.WORLD, Level.OVERWORLD, BASE, BASE.north(), 180.0F, Optional.empty(),
			Optional.of(GlobalPos.of(Level.OVERWORLD, BASE.north())), 77L);
		Tag tag = RespawnLink.CODEC.encodeStart(NbtOps.INSTANCE, link).getOrThrow();
		assertEquals(link, RespawnLink.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow());
		((CompoundTag) tag).remove("block_id");
		RespawnLink old = RespawnLink.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow();
		assertEquals(0L, old.station());
		assertTrue(old.lastConfig().isPresent() && old.stationPos().equals(BASE));
	}
}
