package com.spacecraft.blueprint;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.spacecraft.blueprint.ProjectionLayers.Mode;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.block.Blocks;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/**
 * Couches d'une projection (P9_DESIGN §9.11) : nombre de couches et partage des cases sur les 24 rotations, bornes, cycle des
 * affichages, départ depuis « Tout », numéro gardé par un décalage, blocs en trop, sauvegarde et réseau. Les blocs de plusieurs cases, absents du registre
 * ici, sont vus par {@code MultiCellGameTests}.
 */
class ProjectionLayersTest {
	private static final int SIZE_X = 3;
	private static final int SIZE_Y = 5;
	private static final int SIZE_Z = 2;

	@BeforeAll
	static void bootstrap() {
		SharedConstants.tryDetectVersion();
		Bootstrap.bootStrap();
	}

	/** Pavé plein de 3 × 5 × 2 blocs, projeté en {@code origin}. */
	private static ProjectedPlan box(BlockPos origin, AxisRotation rotation) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < SIZE_X; x++) {
			for (int y = 0; y < SIZE_Y; y++) {
				for (int z = 0; z < SIZE_Z; z++) {
					storage.setBlockState(new BlockPos(x, y, z), Blocks.IRON_BLOCK.defaultBlockState());
				}
			}
		}
		BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "pavé", null, "", 0L, storage, state -> false);
		return new ProjectedPlan(plan, new BlueprintTransform(origin, rotation, BlockPos.ZERO));
	}

	private static Set<BlockPos> shown(ProjectedPlan projection, ProjectionLayers layers) {
		ProjectionLayers.Filter filter = layers.filter(projection);
		Set<BlockPos> cells = new HashSet<>();
		projection.forEachCell((gridPos, cell) -> {
			if (filter.cell(gridPos, cell)) {
				cells.add(gridPos.immutable());
			}
		});
		return cells;
	}

	@Test
	void layersShareTheCellsOnEveryRotation() {
		int total = SIZE_X * SIZE_Y * SIZE_Z;
		for (AxisRotation rotation : AxisRotation.ALL) {
			ProjectedPlan projection = box(new BlockPos(40, -20, 7), rotation);
			int count = ProjectionLayers.count(projection.gridBounds());
			BlockPos turned = rotation.apply(SIZE_X, SIZE_Y, SIZE_Z);
			assertEquals(Math.abs(turned.getY()), count, "couches, rotation " + rotation);
			Set<BlockPos> seen = new HashSet<>();
			for (int layer = 1; layer <= count; layer++) {
				Set<BlockPos> cells = shown(projection, new ProjectionLayers(Mode.SINGLE, layer));
				assertEquals(total / count, cells.size(), "cases de la couche " + layer + ", rotation " + rotation);
				int y = projection.gridBounds().minY() + layer - 1;
				assertTrue(cells.stream().allMatch(cell -> cell.getY() == y), "couche " + layer + " horizontale, comptée depuis le bas");
				seen.addAll(cells);
				assertEquals(seen, shown(projection, new ProjectionLayers(Mode.UP_TO, layer)), "jusqu'à la couche " + layer);
			}
			assertEquals(total, seen.size(), "chaque case est dans une couche");
			assertEquals(seen, shown(projection, ProjectionLayers.ALL), "tout");
			assertEquals(seen, shown(projection, new ProjectionLayers(Mode.ALL, 2)), "tout, quel que soit le numéro gardé");
		}
	}

	@Test
	void layerStaysBetweenTheFirstAndTheLast() {
		ProjectionLayers single = new ProjectionLayers(Mode.SINGLE, 4);
		assertEquals(5, single.moved(1, 5).layer());
		assertEquals(5, single.moved(5, 5).layer(), "arrêtée à la dernière");
		assertEquals(1, single.moved(-5, 5).layer(), "arrêtée à la première");
		assertEquals(new ProjectionLayers(Mode.UP_TO, 3), new ProjectionLayers(Mode.UP_TO, 4).moved(-1, 5), "affichage gardé");
		assertEquals(2, single.clamped(2).layer(), "plan tourné, moins de couches");
		assertEquals(1, single.clamped(0).layer(), "plan inconnu");
	}

	@Test
	void modesCycleAndKeepTheLayer() {
		ProjectionLayers layers = new ProjectionLayers(Mode.ALL, 3);
		for (Mode expected : new Mode[] {Mode.SINGLE, Mode.UP_TO, Mode.ALL}) {
			layers = layers.withMode(layers.mode().next());
			assertEquals(new ProjectionLayers(expected, 3), layers);
		}
	}

	@Test
	void movingFromAllShowsTheChosenLayerFirst() {
		assertEquals(new ProjectionLayers(Mode.SINGLE, 1), ProjectionLayers.ALL.moved(1, 5), "première couche au départ");
		assertEquals(new ProjectionLayers(Mode.SINGLE, 1), ProjectionLayers.ALL.moved(-1, 5));
		assertEquals(new ProjectionLayers(Mode.SINGLE, 4), new ProjectionLayers(Mode.ALL, 4).moved(5, 5), "numéro gardé");
	}

	@Test
	void offsetKeepsTheLayerOnTheSameBlocks() {
		ProjectionLayers layers = new ProjectionLayers(Mode.SINGLE, 2);
		BlockPos offset = new BlockPos(3, -7, 1);
		Set<BlockPos> moved = new HashSet<>();
		for (BlockPos cell : shown(box(BlockPos.ZERO, AxisRotation.IDENTITY), layers)) {
			moved.add(cell.offset(offset));
		}
		assertEquals(moved, shown(box(offset, AxisRotation.IDENTITY), layers));
	}

	@Test
	void savedAndSentAsTheyAre() {
		for (Mode mode : Mode.values()) {
			ProjectionLayers layers = new ProjectionLayers(mode, 7);
			assertEquals(layers, ProjectionLayers.CODEC.parse(JsonOps.INSTANCE, ProjectionLayers.CODEC.encodeStart(JsonOps.INSTANCE, layers).getOrThrow())
				.getOrThrow(), "sauvegarde");
			ByteBuf buf = Unpooled.buffer();
			ProjectionLayers.STREAM_CODEC.encode(buf, layers);
			assertEquals(layers, ProjectionLayers.STREAM_CODEC.decode(buf), "réseau");
			assertEquals(0, buf.readableBytes(), "paquet lu en entier");
		}
		for (String broken : new String[] {"{\"mode\":\"single\",\"layer\":0}", "{\"mode\":\"autre\",\"layer\":2}", "{\"mode\":\"single\"}"}) {
			assertTrue(ProjectionLayers.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString(broken)).isError(), broken);
		}
		ByteBuf unknown = Unpooled.buffer().writeByte(9).writeByte(3);
		assertEquals(new ProjectionLayers(Mode.ALL, 3), ProjectionLayers.STREAM_CODEC.decode(unknown), "affichage inconnu : tout");
	}

	@Test
	void extraBlockFollowsItsOwnHeight() {
		ProjectedPlan projection = box(new BlockPos(0, 10, 0), AxisRotation.IDENTITY);
		BlockPos third = new BlockPos(0, 12, 0);
		assertTrue(ProjectionLayers.ALL.filter(projection).extra(third));
		assertTrue(new ProjectionLayers(Mode.SINGLE, 3).filter(projection).extra(third));
		assertFalse(new ProjectionLayers(Mode.SINGLE, 2).filter(projection).extra(third));
		assertFalse(new ProjectionLayers(Mode.UP_TO, 2).filter(projection).extra(third));
		assertTrue(new ProjectionLayers(Mode.UP_TO, 4).filter(projection).extra(third));
	}
}
