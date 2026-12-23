package com.spacecraft.ship;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Codec;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.math.AxisRotation;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Résolution des relocalisations (P8_DESIGN §6.7, lot C) : une référence suit une scission si la région la couvre, une
 * fusion toujours (vaisseau entier), en chaîne (au plus 8 pas, jamais en remontant le temps) ; la date de dernière
 * résolution est notée et persistée ; une relocalisation de scission non résolue depuis 7 jours de jeu est oubliée, pas une
 * marque d'absorption (garde anti-duplication).
 */
class ShipRegistryResolveTest {
	private static final UUID A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
	private static final UUID B = UUID.fromString("00000000-0000-0000-0000-00000000000b");
	private static final UUID C = UUID.fromString("00000000-0000-0000-0000-00000000000c");

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static ShipRegistry.Relocation split(UUID from, UUID to, BoundingBox region, long time) {
		return new ShipRegistry.Relocation(from, to, 0, BlockPos.ZERO, Optional.of(region), 0L, time);
	}

	@Test
	void splitThenMergeChain() {
		ShipRegistry registry = new ShipRegistry();
		registry.addRelocation(split(A, B, new BoundingBox(0, 0, 0, 4, 2, 4), 100L));
		AxisRotation quarter = AxisRotation.ALL.get(5);
		BlockPos offset = new BlockPos(10, -3, 2);
		registry.markAbsorbed(B, C, quarter, offset, 0L, 200L);
		BlockPos station = new BlockPos(2, 1, 3);
		ShipRegistry.Resolution resolution = registry.resolve(A, station, 300L);
		assertNotNull(resolution);
		assertEquals(C, resolution.ship());
		assertEquals(2, resolution.hops());
		assertEquals(new LocalMapping(quarter, offset).apply(station), resolution.apply(station));
		// Hors de la région de la scission : rien ne s'applique.
		assertNull(registry.resolve(A, new BlockPos(9, 0, 0), 300L));
		// La fusion vaut pour tout le vaisseau absorbé.
		assertEquals(C, registry.resolve(B, new BlockPos(-50, 3, 7), 300L).ship());
	}

	@Test
	void chainNeverGoesBackInTime() {
		ShipRegistry registry = new ShipRegistry();
		// B absorbé par C (temps 100), puis plus tard une scission de A vers B (temps 200) : B n'existe plus à 200, mais une
		// référence vers A ne doit pas remonter vers l'absorption antérieure.
		registry.markAbsorbed(B, C, AxisRotation.IDENTITY, BlockPos.ZERO, 0L, 100L);
		registry.addRelocation(split(A, B, new BoundingBox(0, 0, 0, 2, 2, 2), 200L));
		ShipRegistry.Resolution resolution = registry.resolve(A, BlockPos.ZERO, 300L);
		assertNotNull(resolution);
		assertEquals(B, resolution.ship());
		assertEquals(1, resolution.hops());
	}

	@Test
	void chainIsBoundedAndCyclesStop() {
		ShipRegistry registry = new ShipRegistry();
		UUID previous = A;
		for (int i = 0; i < 20; i++) {
			UUID next = new UUID(1L, i);
			registry.markAbsorbed(previous, next, AxisRotation.IDENTITY, BlockPos.ZERO, 0L, 100L + i);
			previous = next;
		}
		ShipRegistry.Resolution resolution = registry.resolve(A, BlockPos.ZERO, 500L);
		assertEquals(ShipRegistry.MAX_RESOLUTION_HOPS, resolution.hops());
		// Cycle (A → B → A au même instant) : borné aussi.
		ShipRegistry cycle = new ShipRegistry();
		cycle.markAbsorbed(A, B, AxisRotation.IDENTITY, BlockPos.ZERO, 0L, 10L);
		cycle.markAbsorbed(B, A, AxisRotation.IDENTITY, BlockPos.ZERO, 0L, 10L);
		assertTrue(cycle.resolve(A, BlockPos.ZERO, 20L).hops() <= ShipRegistry.MAX_RESOLUTION_HOPS);
	}

	@Test
	void unresolvedSplitsAreForgottenAfterSevenDaysButNotAbsorptions() {
		ShipRegistry registry = new ShipRegistry();
		registry.addRelocation(split(A, B, new BoundingBox(0, 0, 0, 1, 1, 1), 0L));
		registry.addRelocation(split(A, C, new BoundingBox(5, 5, 5, 6, 6, 6), 0L));
		registry.markAbsorbed(C, B, AxisRotation.IDENTITY, BlockPos.ZERO, 3L, 0L);
		// La première est résolue au jour 5 : elle vit jusqu'au jour 12.
		long day = 24000L;
		assertEquals(B, registry.resolve(A, BlockPos.ZERO, 5 * day).ship());
		registry.forgetUnresolved(8 * day);
		assertEquals(2, registry.relocations().size(), "la scission non résolue depuis 8 jours est oubliée");
		assertNotNull(registry.resolve(A, BlockPos.ZERO, 8 * day), "la scission résolue au jour 5 reste");
		assertEquals(OptionalLong.of(3L), registry.absorbedEpoch(C), "la marque d'absorption reste");
		registry.forgetUnresolved(30 * day);
		assertEquals(1, registry.relocations().size());
		assertTrue(registry.relocations().getFirst().isWholeShip());
	}

	@Test
	void resolutionDateIsPersisted() {
		ShipRegistry registry = new ShipRegistry();
		registry.addRelocation(split(A, B, new BoundingBox(0, 0, 0, 1, 1, 1), 100L));
		registry.resolve(A, BlockPos.ZERO, 5000L);
		Tag tag = codec().encodeStart(NbtOps.INSTANCE, registry).getOrThrow();
		ShipRegistry decoded = codec().parse(NbtOps.INSTANCE, tag).getOrThrow();
		assertEquals(5000L, decoded.relocations().getFirst().resolved());
		assertEquals(100L, decoded.relocations().getFirst().gameTime());
	}

	private static Codec<ShipRegistry> codec() {
		return ShipRegistry.CODEC;
	}
}
