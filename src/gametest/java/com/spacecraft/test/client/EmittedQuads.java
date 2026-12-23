package com.spacecraft.test.client;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.renderer.v1.Renderer;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadEmitter;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadView;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Chemin des chunks du levier L2 (docs/MULTICELL_L2_DESIGN.md §3.4) : ce qu'un modèle émet par {@code emitQuads} (FRAPI : Indigo en
 * vanilla, Sodium sous compat), enregistré quad par quad par l'émetteur du moteur de rendu actif, puis comparé au bit près.
 * Chaque quad émis est relevé en entier : pour les 4 sommets, bits de la position, des UV, de la normale, couleur et lumière ; faces
 * (lumière, nominale, cachée), atlas, couche, type de rendu d'objet, émission, ombrage, occlusion ambiante, mode d'ombrage, animation,
 * teinte et étiquette.
 */
final class EmittedQuads {
	/** Un quad émis : valeurs numériques, et références comparées par identité (énumérations, types de rendu). */
	record Emitted(int[] data, Object[] refs) {
	}

	private EmittedQuads() {
	}

	/** Quads émis par {@code model.emitQuads} pour l'état {@code state}, hors monde ({@code EMPTY}, origine), dans l'ordre d'émission. */
	static List<Emitted> emit(BlockStateModel model, BlockState state, Predicate<@Nullable Direction> cullTest) {
		List<Emitted> out = new ArrayList<>();
		QuadEmitter emitter = Renderer.get().quadEmitter(quad -> out.add(record(quad)));
		model.emitQuads(emitter, BlockAndTintGetter.EMPTY, BlockPos.ZERO, state, RandomSource.create(42L), cullTest);
		return out;
	}

	private static Emitted record(QuadView quad) {
		int[] data = new int[4 * 10 + 8];
		int i = 0;
		for (int vertex = 0; vertex < 4; vertex++) {
			data[i++] = Float.floatToRawIntBits(quad.x(vertex));
			data[i++] = Float.floatToRawIntBits(quad.y(vertex));
			data[i++] = Float.floatToRawIntBits(quad.z(vertex));
			data[i++] = Float.floatToRawIntBits(quad.u(vertex));
			data[i++] = Float.floatToRawIntBits(quad.v(vertex));
			data[i++] = quad.color(vertex);
			data[i++] = quad.lightmap(vertex);
			boolean normal = quad.hasNormal(vertex);
			data[i++] = normal ? Float.floatToRawIntBits(quad.normalX(vertex)) : 0x7fc00001;
			data[i++] = normal ? Float.floatToRawIntBits(quad.normalY(vertex)) : 0x7fc00001;
			data[i++] = normal ? Float.floatToRawIntBits(quad.normalZ(vertex)) : 0x7fc00001;
		}
		data[i++] = ordinal(quad.lightFace());
		data[i++] = ordinal(quad.nominalFace());
		data[i++] = ordinal(quad.cullFace());
		data[i++] = quad.emissive() ? 1 : 0;
		data[i++] = quad.diffuseShade() ? 1 : 0;
		data[i++] = quad.animated() ? 1 : 0;
		data[i++] = quad.tintIndex();
		data[i] = quad.tag();
		Object[] refs = {quad.atlas(), quad.chunkLayer(), quad.itemRenderType(), quad.foilType(), quad.shadeMode(), quad.ambientOcclusion()};
		return new Emitted(data, refs);
	}

	private static int ordinal(@Nullable Direction direction) {
		return direction == null ? -1 : direction.ordinal();
	}

	/** Écarts entre deux émissions (même nombre de quads, puis quad à quad dans l'ordre) ; vide si identiques. */
	static List<String> compare(List<Emitted> expected, List<Emitted> actual) {
		List<String> gaps = new ArrayList<>();
		if (expected.size() != actual.size()) {
			gaps.add(expected.size() + " quads émis attendus, " + actual.size() + " obtenus");
		}
		for (int q = 0; q < Math.min(expected.size(), actual.size()); q++) {
			Emitted a = expected.get(q);
			Emitted b = actual.get(q);
			if (!Arrays.equals(a.data(), b.data())) {
				int field = Arrays.mismatch(a.data(), b.data());
				gaps.add("quad émis #" + q + " : champ " + field + ", " + Integer.toHexString(a.data()[field]) + " attendu, "
					+ Integer.toHexString(b.data()[field]) + " obtenu");
			}
			for (int r = 0; r < a.refs().length; r++) {
				if (a.refs()[r] != b.refs()[r]) {
					gaps.add("quad émis #" + q + " : référence " + r + ", " + a.refs()[r] + " attendue, " + b.refs()[r] + " obtenue");
				}
			}
		}
		return gaps;
	}
}
