package com.spacecraft.test.client;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.resources.model.SimpleModelWrapper;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

/**
 * Comparaison au bit près de deux parts cuites (levier L2, docs/MULTICELL_L2_DESIGN.md §7), sans tolérance : par seau de face cachée
 * ({@code null} puis chaque direction) même nombre de quads et, dans l'ordre, mêmes bits des 4 positions
 * ({@code Float#floatToRawIntBits}), mêmes 4 UV empaquetées, même direction, <b>même instance</b> de {@code MaterialInfo} (internée par
 * le même baker) ; même ordre de {@code getAll()} ; même occlusion ambiante, même particule, mêmes drapeaux de matériau.
 */
final class QuadEquivalence {
	private static final @Nullable Direction[] SIDES = {null, Direction.DOWN, Direction.UP, Direction.NORTH, Direction.SOUTH, Direction.WEST,
		Direction.EAST};

	private QuadEquivalence() {
	}

	/** Écarts entre la part attendue (cuisson vanilla) et la part comparée ; liste vide si elles sont identiques. */
	static List<String> compare(BlockStateModelPart expected, BlockStateModelPart actual) {
		List<String> gaps = new ArrayList<>();
		for (Direction side : SIDES) {
			List<BakedQuad> wanted = expected.getQuads(side);
			List<BakedQuad> got = actual.getQuads(side);
			String bucket = side == null ? "sans face cachée" : side.getSerializedName();
			if (wanted.size() != got.size()) {
				gaps.add(bucket + " : " + wanted.size() + " quads attendus, " + got.size() + " obtenus");
			}
			for (int i = 0; i < Math.min(wanted.size(), got.size()); i++) {
				quad(bucket + " #" + i, wanted.get(i), got.get(i), gaps);
			}
		}
		if (expected instanceof SimpleModelWrapper wantedWrapper && actual instanceof SimpleModelWrapper gotWrapper) {
			List<BakedQuad> wanted = wantedWrapper.quads().getAll();
			List<BakedQuad> got = gotWrapper.quads().getAll();
			if (wanted.size() != got.size()) {
				gaps.add("getAll : " + wanted.size() + " quads attendus, " + got.size() + " obtenus");
			}
			for (int i = 0; i < Math.min(wanted.size(), got.size()); i++) {
				quad("getAll #" + i, wanted.get(i), got.get(i), gaps);
			}
		} else if (expected.getClass() != actual.getClass()) {
			gaps.add("type de part : " + expected.getClass().getName() + " attendu, " + actual.getClass().getName() + " obtenu");
		}
		if (expected.useAmbientOcclusion() != actual.useAmbientOcclusion()) {
			gaps.add("occlusion ambiante : " + expected.useAmbientOcclusion() + " attendue, " + actual.useAmbientOcclusion() + " obtenue");
		}
		if (!expected.particleMaterial().equals(actual.particleMaterial())) {
			gaps.add("particule : " + expected.particleMaterial() + " attendue, " + actual.particleMaterial() + " obtenue");
		}
		if (expected.materialFlags() != actual.materialFlags()) {
			gaps.add("drapeaux de matériau : " + expected.materialFlags() + " attendus, " + actual.materialFlags() + " obtenus");
		}
		return gaps;
	}

	private static void quad(String where, BakedQuad wanted, BakedQuad got, List<String> gaps) {
		for (int vertex = 0; vertex < BakedQuad.VERTEX_COUNT; vertex++) {
			Vector3fc a = wanted.position(vertex);
			Vector3fc b = got.position(vertex);
			if (Float.floatToRawIntBits(a.x()) != Float.floatToRawIntBits(b.x()) || Float.floatToRawIntBits(a.y()) != Float.floatToRawIntBits(b.y())
				|| Float.floatToRawIntBits(a.z()) != Float.floatToRawIntBits(b.z())) {
				gaps.add(String.format(Locale.ROOT, "%s sommet %d : position (%s, %s, %s) attendue, (%s, %s, %s) obtenue", where, vertex, a.x(), a.y(),
					a.z(), b.x(), b.y(), b.z()));
			}
			if (wanted.packedUV(vertex) != got.packedUV(vertex)) {
				gaps.add(String.format(Locale.ROOT, "%s sommet %d : UV %016x attendue, %016x obtenue", where, vertex, wanted.packedUV(vertex),
					got.packedUV(vertex)));
			}
		}
		if (wanted.direction() != got.direction()) {
			gaps.add(where + " : direction " + wanted.direction() + " attendue, " + got.direction() + " obtenue");
		}
		if (wanted.materialInfo() != got.materialInfo()) {
			gaps.add(where + " : MaterialInfo d'une autre instance, " + (wanted.materialInfo().equals(got.materialInfo()) ? "égale" : "différente")
				+ " (" + wanted.materialInfo() + " / " + got.materialInfo() + ")");
		}
	}
}
