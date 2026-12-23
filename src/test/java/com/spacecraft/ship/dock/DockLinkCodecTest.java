package com.spacecraft.ship.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.math.AxisRotation;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Liens d'amarrage (P8_DESIGN §5.2, étape B2) : aller-retour du codec (vaisseau et connecteur du monde), lecture
 * tolérante (une entrée illisible est écartée sans perdre les autres), lien réciproque, réindexation d'un partenaire
 * (scission : identité ; fusion : rotation axiale et décalage). Remorquage : mode et côté d'un lien de patin écrits seulement
 * s'ils diffèrent du défaut, anciens liens relus en verrouillage automatique.
 */
class DockLinkCodecTest {
	private static final UUID A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
	private static final UUID B = UUID.fromString("00000000-0000-0000-0000-00000000000b");
	private static final double EPS = 1.0e-12;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static DockLink shipLink() {
		LocalTransform transform = new LocalTransform(new Quaterniond().rotationY(Math.PI / 2), new Vector3d(3.0, -1.0, 7.0));
		return new DockLink(DockLink.Kind.CONNECTOR, new BlockPos(1, 2, 3), new Endpoint.ShipEndpoint(B), new BlockPos(-4, 0, 9), transform, true);
	}

	@Test
	void shipAndWorldLinksRoundTrip() {
		DockLink link = shipLink();
		Tag tag = DockLink.CODEC.encodeStart(NbtOps.INSTANCE, link).getOrThrow();
		DockLink read = DockLink.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow();
		assertEquals(link.kind(), read.kind());
		assertEquals(link.selfPos(), read.selfPos());
		assertEquals(link.other(), read.other());
		assertEquals(link.otherPos(), read.otherPos());
		assertTrue(read.axial());
		assertEquals(0.0, link.transform().maxDeviation(read.transform(), new Vector3d(-5), new Vector3d(5)), EPS);

		DockLink world = new DockLink(DockLink.Kind.CONNECTOR, new BlockPos(0, 0, 0), new Endpoint.WorldEndpoint(Level.NETHER, new BlockPos(10, 64, -3)),
			new BlockPos(10, 64, -3), LocalTransform.IDENTITY, false);
		DockLink worldRead = DockLink.CODEC.parse(NbtOps.INSTANCE, DockLink.CODEC.encodeStart(NbtOps.INSTANCE, world).getOrThrow()).getOrThrow();
		assertEquals(world.other(), worldRead.other());
		assertFalse(worldRead.axial());

		DockLink gear = new DockLink(DockLink.Kind.GEAR, new BlockPos(0, -1, 0), new Endpoint.ShipEndpoint(A), new BlockPos(2, 5, 2),
			new LocalTransform(new Quaterniond().rotationXYZ(0.1, 0.2, 0.3), new Vector3d(0.25, 6.0, -1.5)), false);
		DockLink gearRead = DockLink.CODEC.parse(NbtOps.INSTANCE, DockLink.CODEC.encodeStart(NbtOps.INSTANCE, gear).getOrThrow()).getOrThrow();
		assertEquals(DockLink.Kind.GEAR, gearRead.kind());
		assertEquals(0.0, gear.transform().maxDeviation(gearRead.transform(), new Vector3d(-5), new Vector3d(5)), 1.0e-9);
	}

	@Test
	void unreadableEntryIsSkippedWithoutLosingOthers() {
		ListTag links = new ListTag();
		links.add(DockLink.CODEC.encodeStart(NbtOps.INSTANCE, shipLink()).getOrThrow());
		CompoundTag broken = new CompoundTag();
		broken.putString("kind", "teleporter");
		links.add(broken);
		CompoundTag dock = new CompoundTag();
		dock.put("links", links);
		CompoundTag root = new CompoundTag();
		root.put(ShipDockState.NBT_KEY, dock);
		ShipDockState state = new ShipDockState();
		state.load(TagValueInput.create(ProblemReporter.DISCARDING, RegistryAccess.EMPTY, root));
		assertEquals(1, state.links().size(), "seule l'entrée valide se relit");
		// Réécrit avec le seul lien valide, relu à l'identique.
		TagValueOutput output = TagValueOutput.createWithoutContext(ProblemReporter.DISCARDING);
		state.save(output);
		ShipDockState again = new ShipDockState();
		again.load(TagValueInput.create(ProblemReporter.DISCARDING, RegistryAccess.EMPTY, output.buildResult()));
		assertEquals(state.links().getFirst().otherPos(), again.links().getFirst().otherPos());
		// Format inconnu (pas de liste « links ») : gardé et réécrit tel quel.
		CompoundTag future = new CompoundTag();
		future.putInt("version", 99);
		CompoundTag unknownRoot = new CompoundTag();
		unknownRoot.put(ShipDockState.NBT_KEY, future);
		ShipDockState unknown = new ShipDockState();
		unknown.load(TagValueInput.create(ProblemReporter.DISCARDING, RegistryAccess.EMPTY, unknownRoot));
		assertFalse(unknown.hasLinks());
		TagValueOutput rewritten = TagValueOutput.createWithoutContext(ProblemReporter.DISCARDING);
		unknown.save(rewritten);
		assertEquals(future, rewritten.buildResult().get(ShipDockState.NBT_KEY));
	}

	@Test
	void reversedLinkIsReciprocal() {
		DockLink link = shipLink();
		Endpoint self = new Endpoint.ShipEndpoint(A);
		DockLink reversed = link.reversed(self);
		assertTrue(link.isReciprocal(reversed, self));
		assertTrue(reversed.isReciprocal(link, link.other()));
		Vector3d p = new Vector3d(0.3, -2.0, 5.5);
		Vector3d back = reversed.transform().apply(link.transform().apply(p, new Vector3d()), new Vector3d());
		assertEquals(0.0, back.distance(p), EPS);
	}

	// --- Mode et côté des liens de patin (remorquage, P8_DESIGN §5.2) --------------------------------------------------

	private static DockLink grabLink() {
		return new DockLink(DockLink.Kind.GEAR, new BlockPos(0, -1, 0), new Endpoint.ShipEndpoint(B), new BlockPos(2, 5, 2),
			new LocalTransform(new Quaterniond().rotationXYZ(0.1, 0.2, 0.3), new Vector3d(0.25, 6.0, -1.5)), false, null,
			DockLink.LockMode.GRAB, DockLink.GearSide.PAD);
	}

	/** Lien de saisie (GRAB, côté patin) : mode et côté écrits ({@code "mode": "grab"}, {@code "side": "pad"}) et relus. */
	@Test
	void grabLinkRoundTrips() {
		DockLink link = grabLink();
		Tag tag = DockLink.CODEC.encodeStart(NbtOps.INSTANCE, link).getOrThrow();
		CompoundTag compound = (CompoundTag) tag;
		assertEquals("grab", compound.getStringOr("mode", ""));
		assertEquals("pad", compound.getStringOr("side", ""));
		DockLink read = DockLink.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow();
		assertEquals(DockLink.LockMode.GRAB, read.mode());
		assertEquals(DockLink.GearSide.PAD, read.side());
		assertEquals(link.selfPos(), read.selfPos());
		assertEquals(link.otherPos(), read.otherPos());
		assertEquals(0.0, link.transform().maxDeviation(read.transform(), new Vector3d(-5), new Vector3d(5)), 1.0e-9);
	}

	/** Lien de patin d'avant le remorquage (ni {@code mode} ni {@code side}) : relu en verrouillage automatique, côté inconnu. */
	@Test
	void oldGearLinkIsReadAsAutomatic() {
		CompoundTag tag = (CompoundTag) DockLink.CODEC.encodeStart(NbtOps.INSTANCE, grabLink()).getOrThrow();
		tag.remove("mode");
		tag.remove("side");
		DockLink read = DockLink.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow();
		assertEquals(DockLink.Kind.GEAR, read.kind());
		assertEquals(DockLink.LockMode.AUTO, read.mode());
		assertEquals(DockLink.GearSide.UNKNOWN, read.side());
	}

	/** Lien automatique : NBT inchangé (aucune clé {@code mode} ni {@code side}, les défauts ne sont pas écrits). */
	@Test
	void automaticLinkIsWrittenWithoutModeOrSide() {
		DockLink link = new DockLink(DockLink.Kind.GEAR, new BlockPos(0, -1, 0), new Endpoint.ShipEndpoint(A), new BlockPos(2, 5, 2),
			LocalTransform.IDENTITY, false);
		assertEquals(DockLink.LockMode.AUTO, link.mode());
		assertEquals(DockLink.GearSide.UNKNOWN, link.side());
		CompoundTag tag = (CompoundTag) DockLink.CODEC.encodeStart(NbtOps.INSTANCE, link).getOrThrow();
		assertFalse(tag.contains("mode"), "clé mode écrite : " + tag);
		assertFalse(tag.contains("side"), "clé side écrite : " + tag);
		DockLink padAuto = new DockLink(DockLink.Kind.GEAR, BlockPos.ZERO, new Endpoint.ShipEndpoint(A), BlockPos.ZERO, LocalTransform.IDENTITY,
			false, null, DockLink.LockMode.AUTO, DockLink.GearSide.PAD);
		CompoundTag padTag = (CompoundTag) DockLink.CODEC.encodeStart(NbtOps.INSTANCE, padAuto).getOrThrow();
		assertFalse(padTag.contains("mode"), "verrouillage automatique : pas de clé mode");
		assertEquals("pad", padTag.getStringOr("side", ""));
	}

	/** Valeur inconnue ({@code "mode": "foo"}, {@code "side": 3}) : défaut relu, le lien est gardé. */
	@Test
	void unknownModeOrSideFallsBackToDefaults() {
		CompoundTag tag = (CompoundTag) DockLink.CODEC.encodeStart(NbtOps.INSTANCE, grabLink()).getOrThrow();
		tag.putString("mode", "foo");
		tag.putInt("side", 3);
		DockLink read = DockLink.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow();
		assertEquals(DockLink.LockMode.AUTO, read.mode());
		assertEquals(DockLink.GearSide.UNKNOWN, read.side());
		assertEquals(new BlockPos(2, 5, 2), read.otherPos(), "lien gardé");
	}

	/** Mode et côté n'ont de sens que pour un patin : un connecteur (ou une articulation) est ramené aux défauts, même relu. */
	@Test
	void nonGearLinkIsNormalized() {
		DockLink connector = new DockLink(DockLink.Kind.CONNECTOR, BlockPos.ZERO, new Endpoint.ShipEndpoint(B), BlockPos.ZERO,
			LocalTransform.IDENTITY, true, null, DockLink.LockMode.GRAB, DockLink.GearSide.DECK);
		assertEquals(DockLink.LockMode.AUTO, connector.mode());
		assertEquals(DockLink.GearSide.UNKNOWN, connector.side());
		CompoundTag tag = (CompoundTag) DockLink.CODEC.encodeStart(NbtOps.INSTANCE, connector).getOrThrow();
		tag.putString("mode", "manual");
		tag.putString("side", "deck");
		DockLink read = DockLink.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow();
		assertEquals(DockLink.LockMode.AUTO, read.mode());
		assertEquals(DockLink.GearSide.UNKNOWN, read.side());
		DockLink nulls = new DockLink(DockLink.Kind.GEAR, BlockPos.ZERO, new Endpoint.ShipEndpoint(B), BlockPos.ZERO, LocalTransform.IDENTITY,
			false, null, null, null);
		assertEquals(DockLink.LockMode.AUTO, nulls.mode());
		assertEquals(DockLink.GearSide.UNKNOWN, nulls.side());
	}

	/** Lien inversé : même mode, côtés échangés (inconnu reste inconnu) ; réindexation : mode et côté gardés. */
	@Test
	void reversedAndRemappedLinksKeepModeAndSide() {
		DockLink link = grabLink();
		DockLink reversed = link.reversed(new Endpoint.ShipEndpoint(A));
		assertEquals(DockLink.LockMode.GRAB, reversed.mode());
		assertEquals(DockLink.GearSide.DECK, reversed.side());
		assertEquals(DockLink.GearSide.PAD, reversed.reversed(new Endpoint.ShipEndpoint(B)).side());
		DockLink unknown = new DockLink(DockLink.Kind.GEAR, BlockPos.ZERO, new Endpoint.ShipEndpoint(B), BlockPos.ZERO, LocalTransform.IDENTITY, false);
		assertEquals(DockLink.GearSide.UNKNOWN, unknown.reversed(new Endpoint.ShipEndpoint(A)).side());
		LocalMapping mapping = new LocalMapping(AxisRotation.ALL.get(5), new BlockPos(10, -2, 4));
		DockLink remapped = link.remapSelf(mapping);
		assertEquals(DockLink.LockMode.GRAB, remapped.mode());
		assertEquals(DockLink.GearSide.PAD, remapped.side());
		assertEquals(mapping.apply(link.selfPos()), remapped.selfPos());
		DockLink rekeyed = reversed.rekeyOther(new Endpoint.ShipEndpoint(UUID.fromString("00000000-0000-0000-0000-0000000000cc")), mapping);
		assertEquals(DockLink.LockMode.GRAB, rekeyed.mode());
		assertEquals(DockLink.GearSide.DECK, rekeyed.side());
	}

	@Test
	void rekeyFollowsPartnerMapping() {
		DockLink link = shipLink();
		ShipDockState state = new ShipDockState();
		state.addLink(link);
		// Scission : identité, nouvel UUID.
		UUID child = UUID.fromString("00000000-0000-0000-0000-0000000000cc");
		assertEquals(1, state.rekey(B, child, LocalMapping.IDENTITY));
		DockLink split = state.links().getFirst();
		assertEquals(new Endpoint.ShipEndpoint(child), split.other());
		assertEquals(link.otherPos(), split.otherPos());
		assertEquals(0.0, split.transform().maxDeviation(link.transform(), new Vector3d(-3), new Vector3d(3)), EPS);
		// Fusion : rotation axiale et décalage ; un point continu de l'ancien repère suit l'application.
		LocalMapping mapping = new LocalMapping(AxisRotation.ALL.get(5), new BlockPos(10, -2, 4));
		UUID survivor = UUID.fromString("00000000-0000-0000-0000-0000000000dd");
		assertEquals(1, state.rekey(child, survivor, mapping));
		DockLink merged = state.links().getFirst();
		assertEquals(mapping.apply(link.otherPos()), merged.otherPos());
		Vector3d p = new Vector3d(1.25, 2.5, 3.75);
		Vector3d oldOther = link.transform().apply(p, new Vector3d());
		net.minecraft.world.phys.Vec3 expected = mapping.apply(new net.minecraft.world.phys.Vec3(oldOther.x, oldOther.y, oldOther.z));
		Vector3d actual = merged.transform().apply(p, new Vector3d());
		assertEquals(0.0, actual.distance(expected.x, expected.y, expected.z), 1.0e-9);
		assertEquals(0, state.rekey(B, child, LocalMapping.IDENTITY), "plus aucun lien vers l'ancien UUID");
	}
}
