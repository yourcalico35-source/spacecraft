package com.spacecraft.test.client;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.ship.ThrusterVisual;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.registry.ModBlocks;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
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

/**
 * Propulseur atmosphérique côté client (fiche 07, modèle retourné ; captures {@code atm_NN_*}) : 1×1×2, dos rond à l'avant (flamme
 * blanche), ventilateur dans la case du fond (case principale), contre la coque. D'abord le rotor des deux atmosphériques (petit et
 * grand, fiche 07b) : dans les 24 orientations et aux paliers complet, partiel et endommagé, les quads marqués {@code tintindex}
 * {@value ThrusterVisual#ROTOR_TINT} (cône, moyeu et pales, redessinés en rotation par {@code AtmosphericRotorRenderer}) sont présents,
 * en même nombre dans chaque orientation, et tous dans les cases de la tranche du fond, celle de la case principale (z = 1 pour le
 * petit, z = 3 pour le grand) ; aucun au palier squelette (cage commune). Puis les modèles cuits des 24 × 2 × 4 états (aucune texture
 * manquante, seules celles du bloc et les communes, aucun quad émissif), le budget et la galerie commune ({@link ThrusterGallery}).
 * Avec {@code -PwithCompatMods=sodium,iris}, la même série.
 */
public class AtmosphericThrusterClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		context.runOnClient(minecraft -> {
			rotorQuadsAreInTheBackSlice(minecraft, ModBlocks.ATMOSPHERIC_THRUSTER);
			rotorQuadsAreInTheBackSlice(minecraft, ModBlocks.LARGE_ATMOSPHERIC_THRUSTER);
		});
		ThrusterGallery.run(context, new ThrusterGallery.Config(ModBlocks.ATMOSPHERIC_THRUSTER, "propulseur atmosphérique", "atm", new int[] {0, 0},
			null), "atmospheric_thruster", "ion_thruster", "small_reactor");
	}

	/**
	 * Quads du rotor ({@code tintindex} {@value ThrusterVisual#ROTOR_TINT}) d'un atmosphérique retourné, dans ses modèles cuits :
	 * présents aux paliers complet, partiel et endommagé, même total dans les 24 orientations, aucun hors de la tranche du fond (celle de
	 * la case principale, contre la coque) ; aucun au squelette.
	 */
	static void rotorQuadsAreInTheBackSlice(Minecraft minecraft, Block block) {
		BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
		FootprintBlock footprintBlock = (FootprintBlock) block;
		Footprint footprint = footprintBlock.spec().footprint();
		String id = BuiltInRegistries.BLOCK.getKey(block).getPath();
		int back = footprint.sizeZ() - 1;
		ThrusterGallery.check(footprint.z(footprint.mainPart()) == back, id + " : case principale hors de la tranche du fond");
		int reference = -1;
		for (ShapeOrientation orientation : ShapeOrientation.values()) {
			BlockState main = block.defaultBlockState().setValue(FootprintBlock.ORIENTATION, orientation);
			for (BuildStage stage : BuildStage.values()) {
				int total = 0;
				for (int part = 0; part < footprint.parts(); part++) {
					BlockState state = footprintBlock.cellState(main, part).setValue(BuildStage.PROPERTY, stage);
					int tinted = 0;
					for (BakedQuad quad : quads(models.get(state))) {
						tinted += quad.materialInfo().tintIndex() == ThrusterVisual.ROTOR_TINT ? 1 : 0;
					}
					String what = id + " " + orientation.getSerializedName() + " " + stage.getSerializedName() + " case " + part;
					ThrusterGallery.check(tinted == 0 || footprint.z(part) == back && stage != BuildStage.FRAME, what + " : " + tinted
						+ " quads du rotor hors de la tranche du fond (z = " + back + ")");
					total += tinted;
				}
				String what = id + " " + orientation.getSerializedName() + " " + stage.getSerializedName();
				if (stage == BuildStage.FRAME) {
					ThrusterGallery.check(total == 0, what + " : " + total + " quads du rotor dans le squelette");
					continue;
				}
				ThrusterGallery.check(total > 0, what + " : aucun quad du rotor");
				if (reference < 0) {
					reference = total;
				}
				ThrusterGallery.check(total == reference, what + " : " + total + " quads du rotor au lieu de " + reference);
			}
		}
		SpaceCraft.LOGGER.info("[PropulseurAtmo] {} : {} quads du rotor (tintindex {}), tous dans la tranche du fond (z = {}), 24 orientations, 3 paliers",
			id, reference, ThrusterVisual.ROTOR_TINT, back);
	}

	private static List<BakedQuad> quads(BlockStateModel model) {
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
}
