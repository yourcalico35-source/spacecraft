package com.spacecraft.test.client;

import com.spacecraft.registry.ModBlocks;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;

/**
 * Propulseur ionique côté client (fiche 08 ; captures {@code ion_NN_*}) : modèles cuits des 24 × 2 × 4 états (aux paliers
 * complet et endommagé, 17 quads émissifs dans la case avant et 4 dans la case arrière ; aucun au palier partiel), budget, galerie commune ({@link ThrusterGallery}). Avec
 * {@code -PwithCompatMods=sodium,iris}, la même série.
 */
public class IonThrusterClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		ThrusterGallery.run(context, new ThrusterGallery.Config(ModBlocks.ION_THRUSTER, "propulseur ionique", "ion", new int[] {17, 4}, null),
			"ion_thruster", "atmospheric_thruster", "small_reactor");
	}
}
