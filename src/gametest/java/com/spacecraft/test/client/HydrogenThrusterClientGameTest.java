package com.spacecraft.test.client;

import static com.spacecraft.test.client.MultiCellClientGameTest.look;
import static com.spacecraft.test.client.MultiCellClientGameTest.pos;
import static com.spacecraft.test.client.MultiCellClientGameTest.shot;

import com.spacecraft.registry.ModBlocks;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

/**
 * Propulseur à hydrogène côté client (fiche 09 ; captures {@code h2_NN_*}) : modèles cuits des 24 × 4 états (gorge rouge-orangé au
 * fond de la cloche : 9 quads émissifs en case avant aux paliers complet et endommagé, aucun en case arrière ni au palier partiel),
 * budget, galerie commune ({@link ThrusterGallery}) et, en plus, un propulseur relié par un tube à chacun de ses cinq ports (dos
 * et quatre flancs). Avec {@code -PwithCompatMods=sodium,iris}, la même série.
 */
public class HydrogenThrusterClientGameTest implements FabricClientGameTest {
	@Override
	public void runTest(ClientGameTestContext context) {
		if (!ClientTestFilter.enabled(this)) {
			return;
		}
		ThrusterGallery.Config config = new ThrusterGallery.Config(ModBlocks.HYDROGEN_THRUSTER, "propulseur à hydrogène", "h2", new int[] {9, 0},
			new Tubes());
		ThrusterGallery.run(context, config, "hydrogen_thruster", "ion_thruster", "atmospheric_thruster");
	}

	/** Un tube sur chacun des cinq ports (dos et quatre flancs), tuyère au nord. */
	private static final class Tubes implements ThrusterGallery.Extra {
		private static final BlockPos AT = ThrusterGallery.EXTRA;

		@Override
		public void build(TestServerContext server) {
			server.runCommand("setblock " + pos(AT) + " spacecraft:hydrogen_thruster[orientation=north_up]");
			for (Direction side : new Direction[] {Direction.SOUTH, Direction.EAST, Direction.WEST, Direction.UP, Direction.DOWN}) {
				server.runCommand("setblock " + pos(AT.relative(side)) + " spacecraft:conveyor_tube");
			}
		}

		@Override
		public void shoot(ClientGameTestContext context, TestSingleplayerContext world) {
			Vec3 c = Vec3.atCenterOf(AT);
			look(world.getServer(), c.add(2.2, 1.6, -2.4), c);
			shot(context, world, "h2_14_tubes_avant");
			look(world.getServer(), c.add(-2.0, 1.4, 2.6), c);
			shot(context, world, "h2_15_tubes_dos");
		}
	}
}
