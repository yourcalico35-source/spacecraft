package com.spacecraft.ship.dock;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.math.AxisRotation;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.storage.TagValueInput;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Recherche d'un lien par nature et case (audit de sécurité de la 0.3.0) : toujours la réponse d'un parcours de la liste. */
class ShipDockStateTest {
	private static final UUID[] OTHERS = {new UUID(0L, 2L), new UUID(0L, 3L)};
	private static final int SIDE = 3;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	private static BlockPos anyPos(Random random) {
		return new BlockPos(random.nextInt(SIDE), random.nextInt(SIDE), 0);
	}

	private static DockLink anyLink(Random random) {
		DockLink.Kind kind = random.nextBoolean() ? DockLink.Kind.CONNECTOR : DockLink.Kind.GEAR;
		return new DockLink(kind, anyPos(random), new Endpoint.ShipEndpoint(OTHERS[random.nextInt(OTHERS.length)]), anyPos(random),
			new LocalTransform(new Quaterniond(), new Vector3d()), false);
	}

	private static DockLink first(List<DockLink> links, Predicate<DockLink> filter) {
		return links.stream().filter(filter).findFirst().orElse(null);
	}

	/** Ajouts, retraits, réindexations et relectures au hasard, doublons d'une sauvegarde abîmée compris. */
	@Test
	void lookupsMatchTheList() {
		Random random = new Random(11);
		int found = 0;
		int reciprocals = 0;
		int duplicates = 0;
		for (int run = 0; run < 200; run++) {
			ShipDockState state = new ShipDockState();
			for (int step = 0; step < 40; step++) {
				switch (random.nextInt(8)) {
					case 0 -> {
						ListTag list = new ListTag();
						for (int i = 0; i < 6; i++) {
							list.add(DockLink.CODEC.encodeStart(NbtOps.INSTANCE, anyLink(random)).getOrThrow());
						}
						CompoundTag dock = new CompoundTag();
						dock.put("links", list);
						CompoundTag root = new CompoundTag();
						root.put(ShipDockState.NBT_KEY, dock);
						state.load(TagValueInput.create(ProblemReporter.DISCARDING, RegistryAccess.EMPTY, root));
					}
					case 1 -> state.rekey(OTHERS[0], OTHERS[1], new LocalMapping(AxisRotation.IDENTITY, new BlockPos(1, 0, 0)), link -> random.nextBoolean());
					case 2 -> {
						BlockPos pos = anyPos(random);
						state.removeLinks(link -> link.selfPos().equals(pos));
					}
					default -> state.addLink(anyLink(random));
				}
				List<DockLink> links = state.links();
				boolean twice = links.stream().map(link -> link.kind() + link.selfPos().toShortString()).distinct().count() < links.size();
				duplicates += twice ? 1 : 0;
				for (DockLink.Kind kind : List.of(DockLink.Kind.CONNECTOR, DockLink.Kind.GEAR)) {
					for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, SIDE, SIDE, 0)) {
						DockLink expected = first(links, link -> link.kind() == kind && link.selfPos().equals(pos));
						assertSame(expected, state.linkAt(kind, pos), kind + " en " + pos.toShortString());
						found += expected == null ? 0 : 1;
					}
				}
				DockLink carried = random.nextInt(4) == 0 || links.isEmpty() ? anyLink(random) : links.get(random.nextInt(links.size()));
				Endpoint partner = random.nextInt(4) == 0 ? new Endpoint.ShipEndpoint(OTHERS[0]) : carried.other();
				DockLink link = carried.reversed(partner);
				DockLink expected = first(links, candidate -> link.isReciprocal(candidate, partner));
				assertSame(expected, state.reciprocalOf(link, partner), "réciproque de " + link);
				reciprocals += expected == null ? 0 : 1;
			}
		}
		assertTrue(found > 1_000 && reciprocals > 500 && duplicates > 200, found + " liens, " + reciprocals + " réciproques, " + duplicates + " doublons");
	}
}
