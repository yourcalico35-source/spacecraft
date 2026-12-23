package com.spacecraft.logic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.math.AxisRotation;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import org.joml.Quaterniond;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Identifiants stables à travers une scission puis une fusion simulées (P9_DESIGN §4.2, D7) : les blocs voyagent par leur
 * NBT (comme {@code copyBlocks}/{@code importBlocks} de P8), l'index de chaque grille retrouve les mêmes identifiants et
 * les mêmes groupes, sans réindexation ; une référence durable ({@link BlockLocator}) suit la relocalisation, soit tout de
 * suite ({@link BlockLocator#rekey} avec la {@link LocalMapping}), soit à la demande par la chaîne du registre
 * ({@code ShipRegistry#resolve}) : les deux donnent le même résultat. Un identifiant en double garde le premier bloc.
 */
class StableIdsTest {
	private static final UUID A = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
	private static final UUID B = UUID.fromString("00000000-0000-0000-0000-0000000000b2");
	private static final UUID C = UUID.fromString("00000000-0000-0000-0000-0000000000c3");
	private static final AxisRotation QUARTER = AxisRotation.nearest(new Quaterniond().rotateY(Math.PI / 2.0));

	/** Faux bloc : ses champs communs et sa position locale. */
	private record Node(CommonFields fields, BlockPos pos) {
		long id() {
			return fields.blockId();
		}
	}

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static BlockIndex<Node> index(List<Node> nodes) {
		return BlockIndex.build(nodes, Node::id, node -> node.fields().groups());
	}

	/** Copie d'un bloc par son NBT (seul chemin d'une scission ou d'une fusion), à une nouvelle position. */
	private static Node travel(Node node, BlockPos to) {
		TagValueOutput output = TagValueOutput.createWithoutContext(ProblemReporter.DISCARDING);
		node.fields().write(output);
		CompoundTag nbt = output.buildResult();
		CommonFields copy = new CommonFields();
		copy.read(TagValueInput.create(ProblemReporter.DISCARDING, RegistryAccess.EMPTY, nbt));
		return new Node(copy, to);
	}

	/** Vaisseau A : six blocs en ligne (x 0..5), groupes « Avant » / « Arrière », et « Portes » pour x = 1 et x = 4. */
	private static List<Node> shipA() {
		List<Node> nodes = new ArrayList<>();
		for (int x = 0; x < 6; x++) {
			CommonFields fields = new CommonFields();
			long id = 1000L + x;
			fields.ensureBlockId(() -> id);
			fields.addGroup(x < 3 ? "Avant" : "Arrière");
			if (x == 1 || x == 4) {
				fields.addGroup("Portes");
			}
			nodes.add(new Node(fields, new BlockPos(x, 0, 0)));
		}
		return nodes;
	}

	@Test
	void idsAndGroupsSurviveSplitThenMerge() {
		List<Node> a = shipA();
		BlockIndex<Node> before = index(a);
		assertEquals(6, before.size());
		assertEquals(2, before.group("Portes").size());

		// Scission : les blocs x ≥ 3 partent vers B, même repère local (identité), NBT recopié, retirés de A.
		List<Node> b = new ArrayList<>();
		for (Node node : List.copyOf(a)) {
			if (node.pos().getX() >= 3) {
				b.add(travel(node, LocalMapping.IDENTITY.apply(node.pos())));
				a.remove(node);
			}
		}
		BlockIndex<Node> indexA = index(a);
		BlockIndex<Node> indexB = index(b);
		assertNull(indexA.get(1004L), "parti de A");
		assertEquals(List.of(1001L), indexA.group("Portes").stream().map(Node::id).toList(), "A garde sa porte");
		Node door = indexB.get(1004L);
		assertNotNull(door, "même identifiant dans le morceau");
		assertEquals(new BlockPos(4, 0, 0), door.pos(), "même position locale");
		assertEquals(List.of("Arrière", "Portes"), door.fields().groups(), "mêmes groupes");
		assertEquals(3, indexB.group("Arrière").size());

		// Fusion de B dans C : quart de tour et décalage ; positions transformées, identifiants et groupes inchangés.
		LocalMapping merge = new LocalMapping(QUARTER, new BlockPos(10, 0, -2));
		List<Node> c = new ArrayList<>();
		for (Node node : b) {
			c.add(travel(node, merge.apply(node.pos())));
		}
		BlockIndex<Node> indexC = index(c);
		Node merged = indexC.get(1004L);
		assertNotNull(merged);
		assertEquals(merge.apply(new BlockPos(4, 0, 0)), merged.pos());
		assertEquals(List.of("Arrière", "Portes"), merged.fields().groups());
		assertEquals(indexB.groupNames(), indexC.groupNames());
	}

	@Test
	void locatorFollowsRelocationsBothWays() {
		long now = 100L;
		ShipRegistry registry = new ShipRegistry();
		registry.addRelocation(new ShipRegistry.Relocation(A, B, 0, BlockPos.ZERO, Optional.of(new BoundingBox(3, 0, 0, 5, 0, 0)), 0L, 10L));
		LocalMapping merge = new LocalMapping(QUARTER, new BlockPos(10, 0, -2));
		registry.addRelocation(new ShipRegistry.Relocation(B, C, QUARTER.index(), merge.offset(), Optional.empty(), 0L, 20L));

		BlockLocator door = new BlockLocator(new GridKey.Ship(A), new BlockPos(4, 0, 0), 1004L);
		BlockLocator stays = new BlockLocator(new GridKey.Ship(A), new BlockPos(1, 0, 0), 1001L);

		// Tout de suite, transaction par transaction (scission : partie déplacée seulement ; fusion : tout).
		BlockLocator eager = door.rekey(A, B, LocalMapping.IDENTITY, pos -> pos.getX() >= 3).rekey(B, C, merge, pos -> true);
		assertEquals(new BlockLocator(new GridKey.Ship(C), merge.apply(new BlockPos(4, 0, 0)), 1004L), eager);
		assertSame(stays, stays.rekey(A, B, LocalMapping.IDENTITY, pos -> pos.getX() >= 3), "resté dans A : inchangé");

		// À la demande, par la chaîne des relocalisations du registre : même résultat.
		ShipRegistry.Resolution resolution = registry.resolve(A, door.pos(), now);
		assertNotNull(resolution);
		assertEquals(C, resolution.ship());
		assertEquals(2, resolution.hops());
		assertEquals(eager.pos(), resolution.apply(door.pos()));
		assertNull(registry.resolve(A, stays.pos(), now), "hors de la région scindée : pas de relocalisation");
	}

	@Test
	void locatorAndKeysRoundTrip() {
		for (BlockLocator locator : List.of(new BlockLocator(new GridKey.Ship(B), new BlockPos(-3, 70, 12), 99L),
			new BlockLocator(new GridKey.World(Level.NETHER, new BlockPos(5, 64, -9)), new BlockPos(5, 64, -9), 0L))) {
			Tag tag = BlockLocator.CODEC.encodeStart(NbtOps.INSTANCE, locator).getOrThrow();
			assertEquals(locator, BlockLocator.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow());
		}
	}

	@Test
	void duplicateIdKeepsFirst() {
		List<Node> nodes = shipA();
		Node copy = travel(nodes.get(2), new BlockPos(9, 9, 9));
		nodes.add(copy);
		BlockIndex<Node> index = index(nodes);
		assertSame(nodes.get(2), index.get(1002L), "le premier trouvé est gardé");
		assertEquals(1, index.duplicates().size());
		assertEquals(1002L, index.duplicates().getLong(0));
		assertTrue(index.group("Avant").contains(copy), "la copie reste dans ses groupes");
		assertNull(index.get(0L), "identifiant nul jamais indexé");
	}
}
