package com.spacecraft.test.client;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.FootprintEntityBlock;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.grid.construction.BuildStage;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

/**
 * État visible des blocs à empreinte refaits et installés (REFONTE_BLOCS_PLAN, lots M1 à M7), lu sur les modèles cuits : la relève de
 * {@link ProvisionalModels} une fois le modèle Blockbench installé. Pour chaque case, debout et basculée, aux paliers complet et
 * endommagé : les quads émissifs de chaque valeur de l'état sont exactement ceux du modèle validé ({@link Expected}, comptés sur les
 * gabarits découpés), tous sur la texture propre de la lueur (ou ses paliers) ; une valeur qui allume plus (ou moins) que le repos a un
 * modèle distinct de lui. Au palier partiel : le modèle du repos quelle que soit la valeur, sans aucun quad émissif.
 */
final class VisibleStateModels {
	/** Quads émissifs attendus sur la case {@code part} (indice de l'empreinte) pour la valeur de rang {@code rank} (repos : 0). */
	@FunctionalInterface
	interface Expected {
		int emissive(MultiCellSpec spec, int part, int rank);
	}

	private VisibleStateModels() {
	}

	/**
	 * Vérifie le bloc {@code block}, état visible {@code property} de valeurs {@code values} (repos en premier) ; {@code glow} : chemins
	 * des textures permises aux quads émissifs ({@code block/<bloc>_<rôle>} ; les paliers y ajoutent un suffixe). Renvoie le nombre
	 * total de quads émissifs vérifiés (paliers complet et endommagé, deux orientations), pour le journal.
	 */
	static <T extends Comparable<T>> int check(Minecraft minecraft, Block block, Property<T> property, List<T> values, List<String> glow,
		Expected expected) {
		if (!(block instanceof FootprintEntityBlock footprint)) {
			throw new AssertionError(block + " : pas un bloc à empreinte");
		}
		MultiCellSpec spec = footprint.spec();
		BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
		String name = BuiltInRegistries.BLOCK.getKey(block).getPath();
		int checked = 0;
		for (ShapeOrientation orientation : new ShapeOrientation[] {ShapeOrientation.NORTH_UP, ShapeOrientation.UP_SOUTH}) {
			BlockState main = footprint.mainState(orientation);
			for (int part = 0; part < spec.parts(); part++) {
				BlockState cell = footprint.cellState(main, part);
				String where = name + " " + orientation.getSerializedName() + " case " + part;
				for (BuildStage stage : new BuildStage[] {BuildStage.COMPLETE, BuildStage.DAMAGED}) {
					List<String> rest = null;
					for (int rank = 0; rank < values.size(); rank++) {
						BlockState state = cell.setValue(BuildStage.PROPERTY, stage).setValue(property, values.get(rank));
						List<BakedQuad> quads = ProvisionalModels.quads(models.get(state));
						List<BakedQuad> emissive = quads.stream().filter(quad -> quad.materialInfo().lightEmission() > 0).toList();
						int wanted = expected.emissive(spec, part, rank);
						String at = where + " " + stage + " " + property.getName() + "=" + values.get(rank);
						check(emissive.size() == wanted, at + " : " + emissive.size() + " quads émissifs, attendu " + wanted);
						for (BakedQuad quad : emissive) {
							String texture = quad.materialInfo().sprite().contents().name().getPath();
							check(glow.stream().anyMatch(texture::startsWith), at + " : quad émissif sur " + texture + " au lieu de " + glow);
						}
						checked += emissive.size();
						List<String> signature = BatteryClientGameTest.signature(quads);
						if (rank == 0) {
							rest = signature;
						} else if (wanted != expected.emissive(spec, part, 0)) {
							check(!signature.equals(rest), at + " : même modèle que le repos");
						}
					}
				}
				BlockState partial = cell.setValue(BuildStage.PROPERTY, BuildStage.PARTIAL);
				List<BakedQuad> rest = ProvisionalModels.quads(models.get(partial.setValue(property, values.getFirst())));
				check(rest.stream().noneMatch(quad -> quad.materialInfo().lightEmission() > 0), where + " partiel : quad émissif");
				for (T value : values) {
					check(BatteryClientGameTest.signature(ProvisionalModels.quads(models.get(partial.setValue(property, value))))
						.equals(BatteryClientGameTest.signature(rest)), where + " partiel : modèle du repos attendu (" + property.getName() + "=" + value + ")");
				}
			}
		}
		return checked;
	}

	private static void check(boolean condition, String message) {
		if (!condition) {
			throw new AssertionError(message);
		}
	}
}
