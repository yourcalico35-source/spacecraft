package com.spacecraft.test.client;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.grid.construction.BuildStage;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

/**
 * Gabarits provisoires des blocs à empreinte refaits (REFONTE_BLOCS_PLAN, lot J ; {@code tools/multicell_models.py debug}), lus sur
 * les modèles cuits, en attendant leurs modèles dessinés. Chaque case est un cube de débogage ({@value #DEBUG_TEXTURE}, faces
 * extérieures seules ; une case intérieure n'a aucun quad). Sur une case <b>visuelle</b>, chaque valeur de l'état visible a son
 * modèle, de {@code light_emission} croissante sur tous ses quads : le repos (première valeur) n'émet rien, la valeur de rang
 * {@code r} sur {@code n} émet {@code round(15 r / (n − 1))}. Une case non visuelle garde le modèle du repos. Paliers complet et
 * endommagé (même gabarit : pas de texture de palier) ; au palier partiel, le modèle du repos quelle que soit la valeur. Toutes les
 * cases, debout et basculées.
 */
final class ProvisionalModels {
	/** Texture des gabarits provisoires. */
	static final String DEBUG_TEXTURE = "block/multicell_debug";

	private ProvisionalModels() {
	}

	/** Vérifie la convention sur le bloc {@code block}, état visible {@code property} de valeurs {@code values} (repos en premier). */
	static <T extends Comparable<T>> void check(Minecraft minecraft, Block block, Property<T> property, List<T> values) {
		if (!(block instanceof FootprintEntityBlock footprint)) {
			throw new AssertionError(block + " : pas un bloc à empreinte");
		}
		MultiCellSpec spec = footprint.spec();
		BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
		String name = BuiltInRegistries.BLOCK.getKey(block).getPath();
		int n = values.size();
		for (ShapeOrientation orientation : new ShapeOrientation[] {ShapeOrientation.NORTH_UP, ShapeOrientation.UP_SOUTH}) {
			BlockState main = footprint.mainState(orientation);
			for (int part = 0; part < spec.parts(); part++) {
				BlockState cell = footprint.cellState(main, part);
				boolean visual = spec.visualCell(part);
				String where = name + " " + orientation.getSerializedName() + " case " + part;
				for (BuildStage stage : new BuildStage[] {BuildStage.COMPLETE, BuildStage.DAMAGED}) {
					Set<List<String>> distinct = new HashSet<>();
					for (int rank = 0; rank < n; rank++) {
						BlockState state = cell.setValue(BuildStage.PROPERTY, stage).setValue(property, values.get(rank));
						List<BakedQuad> quads = quads(models.get(state));
						int expected = visual ? Math.round(15.0F * rank / (n - 1)) : 0;
						for (BakedQuad quad : quads) {
							check(quad.materialInfo().lightEmission() == expected, where + " " + stage + " " + property.getName() + "=" + values.get(rank)
								+ " : émission " + quad.materialInfo().lightEmission() + ", attendu " + expected);
							check(quad.materialInfo().sprite().contents().name().getPath().equals(DEBUG_TEXTURE), where + " : texture "
								+ quad.materialInfo().sprite().contents().name() + " au lieu du gabarit provisoire");
						}
						distinct.add(BatteryClientGameTest.signature(quads));
					}
					check(distinct.size() == (visual ? n : 1), where + " " + stage + " : " + distinct.size() + " modèles distincts, attendu "
						+ (visual ? n : 1));
				}
				BlockState partial = cell.setValue(BuildStage.PROPERTY, BuildStage.PARTIAL);
				List<BakedQuad> rest = quads(models.get(partial.setValue(property, values.getFirst())));
				check(rest.stream().noneMatch(quad -> quad.materialInfo().lightEmission() > 0), where + " partiel : quad émissif");
				for (T value : values) {
					check(BatteryClientGameTest.signature(quads(models.get(partial.setValue(property, value)))).equals(BatteryClientGameTest.signature(rest)),
						where + " partiel : modèle du repos attendu (" + property.getName() + "=" + value + ")");
				}
			}
		}
	}

	/** Quads d'un modèle cuit (graine fixe), sans et avec face. */
	static List<BakedQuad> quads(BlockStateModel model) {
		List<BlockStateModelPart> parts = new ArrayList<>();
		model.collectParts(RandomSource.create(42L), parts);
		List<BakedQuad> quads = new ArrayList<>();
		for (BlockStateModelPart part : parts) {
			quads.addAll(part.getQuads(null));
			for (Direction side : Direction.values()) {
				quads.addAll(part.getQuads(side));
			}
		}
		return quads;
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
