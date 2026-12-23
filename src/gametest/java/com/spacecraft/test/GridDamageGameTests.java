package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ChunkConstructionStore;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.GridDamage;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.collision.ShipImpact;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Dégâts de choc (P4_DESIGN §7, étape 10), sur le modèle de {@code ShipCollisionGameTests}, gravité des vaisseaux coupée
 * pour maîtriser la vitesse d'impact : à 3 m/s rien ; à 15 m/s l'armure du dessous est endommagée ; à 40 m/s sous un
 * vaisseau lourd elle est détruite et ne rend qu'une récupération ; un bloc de station heurté prend sa part des dégâts.
 */
public class GridDamageGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";

	private static void fill(GameTestHelper helper, int x0, int y0, int z0, int x1, int y1, int z1, Block block) {
		for (BlockPos pos : BlockPos.betweenClosed(x0, y0, z0, x1, y1, z1)) {
			helper.setBlock(pos, block);
		}
	}

	private static ShipEntity assemble(GameTestHelper helper, BlockPos relative) {
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(relative));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		return result.ship();
	}

	/** Positions locales des blocs du vaisseau assemblés depuis les positions relatives données (avant tout mouvement). */
	private static List<BlockPos> locals(GameTestHelper helper, ShipEntity ship, int y, int x0, int x1, int z0, int z1) {
		List<BlockPos> locals = new ArrayList<>();
		for (BlockPos pos : BlockPos.betweenClosed(x0, y, z0, x1, y, z1)) {
			locals.add(BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(helper.absolutePos(pos)))));
		}
		return locals;
	}

	/** Atterrissage à 3 m/s, sous la vitesse sûre : aucun dégât. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 120)
	public void slowLandingDoesNoDamage(GameTestHelper helper) {
		fill(helper, 0, 0, 0, 7, 0, 7, Blocks.STONE);
		fill(helper, 2, 4, 2, 4, 4, 4, ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipEntity ship = assemble(helper, new BlockPos(3, 4, 3));
		ship.setVelocity(new Vector3d(0.0, -3.0, 0.0));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ship.getVelocity().y() > -1.0, "pas encore posé"))
			.thenIdle(5)
			.thenExecute(() -> {
				helper.assertValueEqual(ship.getStorage().constructionCount(), 0, "entrées de dégâts");
				ship.getStorage().forEachBlock((x, y, z, state) ->
					helper.assertValueEqual(BuildStage.of(state), BuildStage.COMPLETE, "palier après l'atterrissage"));
				ship.discard();
			})
			.thenSucceed();
	}

	/** Choc à 15 m/s d'un vaisseau léger : l'armure du dessous est endommagée (palier, intégrité réduite), rien n'est détruit. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 120)
	public void impactAt15DamagesTheUnderside(GameTestHelper helper) {
		fill(helper, 0, 0, 0, 7, 0, 7, Blocks.STONE);
		fill(helper, 2, 6, 2, 4, 6, 4, ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipEntity ship = assemble(helper, new BlockPos(3, 6, 3));
		List<BlockPos> bottom = locals(helper, ship, 6, 2, 4, 2, 4);
		ship.setVelocity(new Vector3d(0.0, -15.0, 0.0));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ship.getStorage().constructionCount() > 0, "aucun dégât enregistré"))
			.thenIdle(2)
			.thenExecute(() -> {
				int damaged = 0;
				for (BlockPos local : bottom) {
					BlockState state = ship.getBlockState(local);
					helper.assertTrue(state.is(ModBlocks.LIGHT_ARMOR_BLOCK), "armure détruite à 15 m/s en " + local);
					ConstructionState entry = ship.getConstructionState(local);
					if (entry != null) {
						damaged++;
						helper.assertValueEqual(BuildStage.of(state), BuildStage.DAMAGED, "palier d'une armure abîmée");
						helper.assertTrue(entry.integrity() < 200.0F && entry.integrity() > 100.0F, "intégrité " + entry.integrity());
					}
				}
				helper.assertTrue(damaged > 0, "aucune armure endommagée");
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Choc à 40 m/s sous un vaisseau lourd (armure lourde au-dessus) : l'armure légère du dessous est détruite ; seule une
	 * récupération tombe (au plus une plaque par bloc : 30 % de 2 unités, arrondi stochastique).
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 120)
	public void impactAt40DestroysTheUndersideWithSalvageOnly(GameTestHelper helper) {
		fill(helper, 0, 0, 0, 7, 0, 7, Blocks.STONE);
		fill(helper, 2, 5, 2, 4, 5, 4, ModBlocks.LIGHT_ARMOR_BLOCK);
		fill(helper, 2, 6, 2, 4, 7, 4, ModBlocks.HEAVY_ARMOR_BLOCK);
		ShipEntity ship = assemble(helper, new BlockPos(3, 5, 3));
		List<BlockPos> bottom = locals(helper, ship, 5, 2, 4, 2, 4);
		ship.setVelocity(new Vector3d(0.0, -40.0, 0.0));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(bottom.stream().allMatch(local -> ship.getBlockState(local).isAir()),
				"armure du dessous encore présente"))
			.thenIdle(2)
			.thenExecute(() -> {
				int plates = 0;
				for (ItemEntity item : helper.getLevel().getEntitiesOfClass(ItemEntity.class, ship.getWorldBounds().inflate(4.0))) {
					helper.assertTrue(item.getItem().is(ModItems.STEEL_PLATE), "objet inattendu : " + item.getItem());
					plates += item.getItem().getCount();
				}
				helper.assertTrue(plates <= bottom.size(), "récupération supérieure aux unités : " + plates);
				ship.getStorage().forEachBlock((x, y, z, state) ->
					helper.assertTrue(state.is(ModBlocks.HEAVY_ARMOR_BLOCK), "bloc restant inattendu : " + state));
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Un vaisseau lancé à 15 m/s contre une station (armure du monde) : le bloc de station heurté est endommagé. Le vaisseau a un
	 * propriétaire : depuis les dégâts de collision v2 (COLLISION_DAMAGE.md §2.10), un vaisseau sans propriétaire ni pilote
	 * n'abîme pas les blocs du monde sur un serveur multijoueur (règle des armes), et le serveur de GameTest en est un.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 120)
	public void stationBlockTakesItsShare(GameTestHelper helper) {
		fill(helper, 6, 1, 1, 6, 4, 6, ModBlocks.LIGHT_ARMOR_BLOCK);
		fill(helper, 1, 2, 2, 2, 2, 4, ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipEntity ship = assemble(helper, new BlockPos(1, 2, 3));
		ship.setOwner(java.util.UUID.randomUUID(), "station-crasher");
		ship.setVelocity(new Vector3d(15.0, 0.0, 0.0));
		helper.startSequence()
			.thenWaitUntil(() -> {
				int hit = 0;
				for (BlockPos pos : BlockPos.betweenClosed(6, 2, 2, 6, 2, 4)) {
					if (ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(pos)) != null) {
						hit++;
						helper.assertTrue(!BuildStage.isComplete(helper.getBlockState(pos)), "palier complet malgré une entrée");
					}
				}
				helper.assertTrue(hit > 0, "aucun bloc de station endommagé");
			})
			.thenExecute(ship::discard)
			.thenSucceed();
	}

	/**
	 * Budget (P4_DESIGN §14) : 500 impacts dans un tick sur un pont de 100 blocs (5 par bloc, quelques points chacun) ; la
	 * répartition et l'application des dégâts sont mesurées après un échauffement. Borne large (8 ms pour le premier passage,
	 * qui change 100 paliers et crée le suivi des chocs de la v2 : 5,08 ms vu en suite complète le 2026-10-21 ; 2 ms en régime
	 * établi) contre les à-coups de la machine de test ; la mesure est journalisée.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true)
	public void fiveHundredImpactsFitTheBudget(GameTestHelper helper) {
		fill(helper, 0, 4, 0, 9, 4, 9, ModBlocks.HEAVY_ARMOR_BLOCK);
		ShipEntity ship = assemble(helper, new BlockPos(0, 4, 0));
		try {
			List<ShipImpact> impacts = new ArrayList<>();
			var bounds = ship.getStorage().bounds();
			for (int i = 0; i < 500; i++) {
				int x = bounds.minX() + i % 10;
				int z = bounds.minZ() + (i / 10) % 10;
				Vec3 local = new Vec3(x + 0.25 + 0.1 * (i / 100), bounds.minY(), z + 0.5);
				impacts.add(new ShipImpact(local, ship.getTransform().toWorld(local), new Vec3(0.0, 1.0, 0.0), 600.0, 12.0));
			}
			GridDamage.applyImpacts(helper.getLevel(), ship, impacts.subList(0, 50));
			long start = System.nanoTime();
			GridDamage.applyImpacts(helper.getLevel(), ship, impacts);
			double first = (System.nanoTime() - start) / 1.0e6;
			// Régime établi : blocs déjà endommagés (plus de changement de palier), meilleur de 20 passages.
			double steady = Double.MAX_VALUE;
			for (int pass = 0; pass < 20; pass++) {
				long passStart = System.nanoTime();
				GridDamage.applyImpacts(helper.getLevel(), ship, impacts);
				steady = Math.min(steady, (System.nanoTime() - passStart) / 1.0e6);
			}
			SpaceCraft.LOGGER.info("[GridDamageTest] 500 impacts : {} ms (100 paliers changés), {} ms en régime établi",
				String.format(Locale.ROOT, "%.3f", first), String.format(Locale.ROOT, "%.3f", steady));
			helper.assertTrue(first < 8.0 && steady < 2.0, "500 impacts en " + first + " ms puis " + steady + " ms");
			helper.assertTrue(ship.getStorage().constructionCount() > 0, "aucun dégât appliqué");
		} finally {
			ship.discard();
		}
		helper.succeed();
	}
}
