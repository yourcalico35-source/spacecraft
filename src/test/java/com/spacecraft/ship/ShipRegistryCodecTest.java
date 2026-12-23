package com.spacecraft.ship;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.mojang.serialization.Codec;
import com.spacecraft.ship.math.AxisRotation;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Registre des vaisseaux, format P8 (lot 0, critère 0.4) : un registre P5/P6b (table de vaisseaux seule) se relit sans
 * perte, les relocalisations font l'aller-retour, leurs champs absents prennent leurs valeurs par défaut, les plafonds de
 * {@value ShipRegistry#MAX_RELOCATIONS} scissions et de {@value ShipRegistry#MAX_ABSORPTIONS} marques d'absorption sont tenus à part
 * (audit du 2026-12-05, 5.B1) et des relocalisations illisibles ne coûtent pas la table.
 */
class ShipRegistryCodecTest {
	private static final UUID A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
	private static final UUID B = UUID.fromString("00000000-0000-0000-0000-00000000000b");

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Entrée de registre ; vitesse (champ P6c, revue) notée seulement pour un vaisseau nommé, absente sinon (registre d'avant). */
	private static ShipRegistry.Entry entry(double x, long epoch, boolean pending, Optional<String> name) {
		Optional<Vec3> velocity = name.isPresent() ? Optional.of(new Vec3(-2.5, 0.0, 7.25)) : Optional.empty();
		return new ShipRegistry.Entry(Level.OVERWORLD, new Vec3(x, 70.5, -3.25), List.of(0.0, 0.6, 0.0, 0.8), new Vec3(1.5, 0.5, 2.5), 1234L,
			name, epoch, pending, velocity);
	}

	private static Tag encode(ShipRegistry registry) {
		return ShipRegistry.CODEC.encodeStart(NbtOps.INSTANCE, registry).getOrThrow();
	}

	private static ShipRegistry decode(Tag tag) {
		return ShipRegistry.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow();
	}

	@Test
	void legacyRegistryIsReadWithoutLoss() {
		// Format P6b : table UUID → entrée, à la racine.
		Map<UUID, ShipRegistry.Entry> ships = new LinkedHashMap<>();
		ships.put(A, entry(10.0, 3L, true, Optional.of("Nef")));
		ships.put(B, entry(-4.0, 0L, false, Optional.empty()));
		Tag legacy = Codec.unboundedMap(UUIDUtil.STRING_CODEC, ShipRegistry.Entry.CODEC).encodeStart(NbtOps.INSTANCE, ships).getOrThrow();
		// Format P5 : entrée sans les champs P6b (nom, époque, attente).
		CompoundTag p5 = ((CompoundTag) legacy).getCompound(B.toString()).orElseThrow();
		p5.remove("transit_epoch");
		p5.remove("transit_pending");
		ShipRegistry registry = decode(legacy);
		assertEquals(2, registry.size());
		assertEquals(ships.get(A), registry.get(A));
		assertEquals(ships.get(B), registry.get(B));
		assertTrue(registry.relocations().isEmpty());
		// Réécrit au format P8, il se relit à l'identique.
		CompoundTag rewritten = (CompoundTag) encode(registry);
		assertTrue(rewritten.contains("ships"));
		ShipRegistry again = decode(rewritten);
		assertEquals(ships.get(A), again.get(A));
		assertEquals(ships.get(B), again.get(B));
	}

	@Test
	void emptyLegacyRegistryIsRead() {
		ShipRegistry registry = decode(new CompoundTag());
		assertEquals(0, registry.size());
		assertTrue(registry.relocations().isEmpty());
	}

	@Test
	void relocationsRoundTrip() {
		ShipRegistry registry = new ShipRegistry();
		ShipRegistry.Relocation split = new ShipRegistry.Relocation(A, B, 0, BlockPos.ZERO, Optional.of(new BoundingBox(1, 2, 3, 4, 5, 6)), 2L, 999L);
		registry.addRelocation(split);
		AxisRotation quarter = AxisRotation.ALL.get(7);
		registry.markAbsorbed(B, A, quarter, new BlockPos(5, -2, 7), 4L, 1000L);
		ShipRegistry decoded = decode(encode(registry));
		assertEquals(registry.relocations(), decoded.relocations());
		ShipRegistry.Relocation merge = decoded.relocations().get(1);
		assertTrue(merge.isWholeShip());
		assertFalse(decoded.relocations().get(0).isWholeShip());
		assertTrue(merge.axisRotation() == quarter);
		assertEquals(OptionalLong.of(4L), decoded.absorbedEpoch(B));
		assertEquals(OptionalLong.empty(), decoded.absorbedEpoch(A));
		assertEquals(List.of(split), decoded.relocationsFrom(A));
	}

	@Test
	void missingRelocationFieldsTakeDefaults() {
		CompoundTag relocation = new CompoundTag();
		relocation.store("from", UUIDUtil.CODEC, A);
		relocation.store("to", UUIDUtil.CODEC, B);
		ListTag list = new ListTag();
		list.add(relocation);
		CompoundTag root = new CompoundTag();
		root.put("ships", new CompoundTag());
		root.put("relocations", list);
		ShipRegistry.Relocation read = decode(root).relocations().getFirst();
		assertEquals(new ShipRegistry.Relocation(A, B, 0, BlockPos.ZERO, Optional.empty(), 0L, 0L), read);
		assertTrue(read.axisRotation() == AxisRotation.IDENTITY);
	}

	@Test
	void unreadableRelocationsDoNotCostTheShipTable() {
		Map<UUID, ShipRegistry.Entry> ships = Map.of(A, entry(1.0, 0L, false, Optional.empty()));
		CompoundTag root = new CompoundTag();
		root.put("ships", Codec.unboundedMap(UUIDUtil.STRING_CODEC, ShipRegistry.Entry.CODEC).encodeStart(NbtOps.INSTANCE, ships).getOrThrow());
		CompoundTag broken = new CompoundTag();
		broken.putString("from", "pas un UUID");
		ListTag list = new ListTag();
		list.add(broken);
		root.put("relocations", list);
		ShipRegistry registry = decode(root);
		assertEquals(ships.get(A), registry.get(A));
		assertTrue(registry.relocations().isEmpty());
	}

	/**
	 * Limite de vaisseaux (2026-12-09) : une entrée d'avant (sans propriétaire) se relit avec un propriétaire inconnu, pas une
	 * sous-grille ; elle se complète à la mise à jour suivante.
	 */
	@Test
	void entryWithoutOwnerFieldsHasAnUnknownOwner() {
		CompoundTag tag = (CompoundTag) ShipRegistry.Entry.CODEC.encodeStart(NbtOps.INSTANCE, entry(1.0, 2L, false, Optional.of("Nef")))
			.getOrThrow();
		assertFalse(tag.contains("owner"));
		tag.remove("owner_known");
		tag.remove("subgrid");
		ShipRegistry.Entry read = ShipRegistry.Entry.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow();
		assertTrue(read.owner().isEmpty());
		assertFalse(read.ownerKnown());
		assertFalse(read.subgrid());
		assertFalse(read.single(), "registre d'avant : compté jusqu'à la mise à jour suivante");
		assertEquals(entry(1.0, 2L, false, Optional.of("Nef")), read);
	}

	@Test
	void ownerAndSubgridRoundTrip() {
		ShipRegistry.Entry base = entry(-4.0, 1L, false, Optional.empty());
		ShipRegistry.Entry owned = new ShipRegistry.Entry(base.dimension(), base.position(), base.rotation(), base.centerOfMass(),
			base.gameTime(), base.name(), base.transitEpoch(), base.transitPending(), base.velocity(), Optional.of(A), true, true, true);
		Map<UUID, ShipRegistry.Entry> ships = new LinkedHashMap<>();
		ships.put(A, owned);
		ships.put(B, base);
		ShipRegistry registry = decode(Codec.unboundedMap(UUIDUtil.STRING_CODEC, ShipRegistry.Entry.CODEC).encodeStart(NbtOps.INSTANCE, ships)
			.getOrThrow());
		ShipRegistry again = decode(encode(registry));
		assertEquals(owned, again.get(A));
		assertEquals(Optional.of(A), again.get(A).owner());
		assertTrue(again.get(A).ownerKnown() && again.get(A).subgrid() && again.get(A).single());
		assertEquals(base, again.get(B));
		// Vaisseau sans propriétaire, noté : propriétaire connu (aucun), pas un registre d'avant.
		ShipRegistry.Entry publicShip = new ShipRegistry.Entry(base.dimension(), base.position(), base.rotation(), base.centerOfMass(),
			base.gameTime(), base.name(), base.transitEpoch(), base.transitPending(), base.velocity(), Optional.empty(), true, false, false);
		ShipRegistry.Entry read = ShipRegistry.Entry.CODEC.parse(NbtOps.INSTANCE,
			ShipRegistry.Entry.CODEC.encodeStart(NbtOps.INSTANCE, publicShip).getOrThrow()).getOrThrow();
		assertEquals(publicShip, read);
		// Propriétaire illisible : oublié sans perdre l'entrée.
		CompoundTag broken = (CompoundTag) ShipRegistry.Entry.CODEC.encodeStart(NbtOps.INSTANCE, owned).getOrThrow();
		broken.putString("owner", "pas un UUID");
		ShipRegistry.Entry lenient = ShipRegistry.Entry.CODEC.parse(NbtOps.INSTANCE, broken).getOrThrow();
		assertTrue(lenient.owner().isEmpty());
		assertEquals(owned.position(), lenient.position());
	}

	/** Une version antérieure du mod (codec à 9 champs) relit une entrée qui porte le propriétaire : champs inconnus ignorés. */
	@Test
	void previousVersionReadsNewEntries() {
		Codec<ShipRegistry.Entry> previous = com.mojang.serialization.codecs.RecordCodecBuilder.create(instance -> instance.group(
			Level.RESOURCE_KEY_CODEC.fieldOf("dimension").forGetter(ShipRegistry.Entry::dimension),
			Vec3.CODEC.fieldOf("position").forGetter(ShipRegistry.Entry::position),
			Codec.DOUBLE.listOf(4, 4).fieldOf("rotation").forGetter(ShipRegistry.Entry::rotation),
			Vec3.CODEC.fieldOf("center_of_mass").forGetter(ShipRegistry.Entry::centerOfMass),
			Codec.LONG.fieldOf("time").forGetter(ShipRegistry.Entry::gameTime),
			Codec.STRING.optionalFieldOf("name").forGetter(ShipRegistry.Entry::name),
			Codec.LONG.optionalFieldOf("transit_epoch", 0L).forGetter(ShipRegistry.Entry::transitEpoch),
			Codec.BOOL.optionalFieldOf("transit_pending", false).forGetter(ShipRegistry.Entry::transitPending),
			Vec3.CODEC.lenientOptionalFieldOf("velocity").forGetter(ShipRegistry.Entry::velocity)
		).apply(instance, ShipRegistry.Entry::new));
		ShipRegistry.Entry base = entry(3.0, 4L, true, Optional.of("Nef"));
		ShipRegistry.Entry owned = new ShipRegistry.Entry(base.dimension(), base.position(), base.rotation(), base.centerOfMass(),
			base.gameTime(), base.name(), base.transitEpoch(), base.transitPending(), base.velocity(), Optional.of(B), true, false, true);
		Tag tag = ShipRegistry.Entry.CODEC.encodeStart(NbtOps.INSTANCE, owned).getOrThrow();
		assertEquals(base, previous.parse(NbtOps.INSTANCE, tag).getOrThrow());
	}

	/** Relocalisation de scission (zone couverte), datée de {@code time}. */
	private static ShipRegistry.Relocation split(long time) {
		return new ShipRegistry.Relocation(A, B, 0, BlockPos.ZERO, Optional.of(new BoundingBox(0, 0, 0, 1, 1, 1)), time, time);
	}

	@Test
	void relocationsAreCapped() {
		ShipRegistry registry = new ShipRegistry();
		int total = ShipRegistry.MAX_RELOCATIONS + 44;
		for (int i = 0; i < total; i++) {
			registry.addRelocation(split(i));
		}
		List<ShipRegistry.Relocation> kept = registry.relocations();
		assertEquals(ShipRegistry.MAX_RELOCATIONS, kept.size());
		assertEquals(44L, kept.getFirst().epoch(), "les plus anciennes sortent");
		assertEquals(total - 1L, kept.getLast().epoch());
		assertEquals(ShipRegistry.MAX_RELOCATIONS, decode(encode(registry)).relocations().size());
	}

	@Test
	void absorptionMarksAreCappedApart() {
		ShipRegistry registry = new ShipRegistry();
		int total = ShipRegistry.MAX_ABSORPTIONS + 44;
		for (int i = 0; i < total; i++) {
			registry.addRelocation(new ShipRegistry.Relocation(A, B, 0, BlockPos.ZERO, Optional.empty(), i, i));
		}
		List<ShipRegistry.Relocation> kept = registry.relocations();
		assertEquals(ShipRegistry.MAX_ABSORPTIONS, kept.size());
		assertEquals(44L, kept.getFirst().epoch(), "les plus anciennes sortent");
		assertEquals(total - 1L, kept.getLast().epoch());
		assertEquals(ShipRegistry.MAX_ABSORPTIONS, decode(encode(registry)).relocations().size());
	}

	/**
	 * Audit de sécurité du 2026-12-05 (5.B1) : des scissions en nombre (débris d'un combat) n'évincent plus la marque d'absorption
	 * d'une fusion, garde contre la copie d'avant la fusion qui se rechargerait plus tard avec son chunk ; ni dans la session, ni
	 * après un aller-retour par le disque.
	 */
	@Test
	void splitsDoNotEvictAbsorptionMarks() {
		ShipRegistry registry = new ShipRegistry();
		registry.markAbsorbed(B, A, AxisRotation.IDENTITY, BlockPos.ZERO, 3L, 0L);
		for (int i = 1; i <= ShipRegistry.MAX_RELOCATIONS * 2; i++) {
			registry.addRelocation(split(i));
		}
		assertEquals(OptionalLong.of(3L), registry.absorbedEpoch(B), "marque d'absorption évincée par les scissions");
		assertEquals(ShipRegistry.MAX_RELOCATIONS + 1, registry.relocations().size());
		ShipRegistry decoded = decode(encode(registry));
		assertEquals(OptionalLong.of(3L), decoded.absorbedEpoch(B), "marque d'absorption perdue à la relecture");
		assertEquals(registry.relocations(), decoded.relocations());
	}

	/**
	 * Les deux listes, mêlées dans le temps, s'écrivent en une seule liste datée (format d'avant la séparation) et se relisent à
	 * l'identique : un ancien registre, où elles étaient mêlées, se relit sans perte.
	 */
	@Test
	void mixedRelocationsRoundTripInTimeOrder() {
		ShipRegistry registry = new ShipRegistry();
		registry.addRelocation(split(1L));
		registry.markAbsorbed(B, A, AxisRotation.IDENTITY, BlockPos.ZERO, 1L, 2L);
		registry.addRelocation(split(3L));
		registry.markAbsorbed(A, B, AxisRotation.IDENTITY, BlockPos.ZERO, 2L, 3L);
		List<ShipRegistry.Relocation> all = registry.relocations();
		assertEquals(List.of(1L, 2L, 3L, 3L), all.stream().map(ShipRegistry.Relocation::gameTime).toList());
		assertFalse(all.get(2).isWholeShip(), "à égalité de date, la scission d'abord");
		assertTrue(all.get(3).isWholeShip());
		ShipRegistry decoded = decode(encode(registry));
		assertEquals(all, decoded.relocations());
		assertEquals(OptionalLong.of(1L), decoded.absorbedEpoch(B));
		assertEquals(OptionalLong.of(2L), decoded.absorbedEpoch(A));
	}
}
