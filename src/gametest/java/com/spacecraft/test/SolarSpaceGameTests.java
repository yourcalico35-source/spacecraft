package com.spacecraft.test;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.SolarPanelBlockEntity;
import com.spacecraft.core.TestHooks;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.SpaceRules;
import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.solar.SolarBudget;
import com.spacecraft.space.solar.SolarExposure;
import java.util.List;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;

/**
 * Solaire (P6B_DESIGN §4, étape 9), soleil imposé à (0,6 ; 0,8 ; 0) par l'environnement {@code solar_forced} : ombre propre
 * d'un vaisseau (dans l'overworld), panneaux du vrai Nether, qui ne donnent rien, panneau d'une tranche de l'espace (jouée par le
 * Nether : rayon vers le soleil) éclairé puis à l'ombre d'un bloc, et plafond de rayons par tick. Ombre de la Terre (P6C_DESIGN §I, étape 10) :
 * environnement {@code earth_shadow} (même soleil, End = tranche 0, Nether = tranche −1, Terre de test {@link #SHADOW_EARTH}).
 */
public class SolarSpaceGameTests {
	private static final String SOLAR = "spacecraft-test:solar_forced";
	private static final String EARTH_SHADOW = "spacecraft-test:earth_shadow";
	/** Panneau de la tranche −1 (Nether, au-dessus du plafond de bedrock) : son rayon vers le soleil vise le centre de la Terre. */
	static final BlockPos BEHIND_EARTH = new BlockPos(-2228, 200, 8);
	/** Panneau de la tranche −1 à 48 blocs de côté, hors du prisme d'ombre (32 blocs de large) : mêmes conditions sinon. */
	static final BlockPos BESIDE_SHADOW = BEHIND_EARTH.offset(0, 0, 48);
	/** Panneau de la tranche 0 (End, dans le vide) entre la Terre et le soleil : la Terre est derrière lui. */
	static final BlockPos IN_FRONT = new BlockPos(841, 229, 8);
	/**
	 * Terre de test (h = 16) dans l'End qui joue la tranche 0, dans le vide entre l'île centrale et les îles extérieures. Le
	 * rayon de {@link #BEHIND_EARTH} part de (−2 227,5 ; 201,51 ; 8,5) dans la tranche −1, soit un Y global de −3 862,49 ; vers
	 * (0,6 ; 0,8 ; 0), il atteint y = 41,5 à 4 880 blocs, en x = 700,5 : le centre. Sans le décalage de tranche (y lu comme
	 * global), il passerait 3 048 blocs plus à l'est.
	 */
	static final EarthLayout SHADOW_EARTH = new EarthLayout(700.5, 41.5, 8.5, 16.0, 8.0, 0.0, 0.0);

	private static double exposure(ShipEntity ship, BlockPos local) {
		SEBlockEntity entity = ship.blockEntityHost().get(local);
		return entity instanceof SolarPanelBlockEntity panel ? panel.exposure() : -1.0;
	}

	/**
	 * Panneau de vaisseau avec un mur d'armure du côté du soleil : à l'ombre de sa propre coque (0) ; le vaisseau tourné de
	 * 180° autour de la verticale, le mur passe à l'ouest et le panneau est éclairé (seuil bas : la météo du monde de test
	 * n'est pas maîtrisée et atténue l'éclairement de l'overworld).
	 */
	@GameTest(environment = SOLAR, skyAccess = true, maxTicks = 200)
	public void shipPanelIsShadowedByItsOwnHull(GameTestHelper helper) {
		helper.setBlock(new BlockPos(2, 1, 2), ModBlocks.SOLAR_PANEL);
		for (int y = 1; y <= 4; y++) {
			helper.setBlock(new BlockPos(3, y, 2), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(2, 1, 2)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos panel = BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(helper.absolutePos(new BlockPos(2, 1, 2)))));
		helper.startSequence()
			.thenExecuteAfter(25, () -> helper.assertValueEqual(exposure(ship, panel), 0.0, "panneau à l'ombre de la coque"))
			.thenExecute(() -> ship.setPose(ship.getTransform().position(), new Quaterniond().rotationY(Math.PI)))
			.thenWaitUntil(() -> helper.assertTrue(exposure(ship, panel) > 0.1, "panneau éclairé après le demi-tour : " + exposure(ship, panel)))
			.thenExecute(ship::discard)
			.thenSucceed();
	}

	/**
	 * Tranche de l'espace sans lumière du ciel (jouée par le Nether), au-dessus du plafond de bedrock : un panneau voit le soleil
	 * (0,8 à plat), puis passe à 0 quand un bloc de pierre coupe le rayon (recalcul lent : soleil fixe).
	 */
	@GameTest(environment = EARTH_SHADOW, maxTicks = 4000)
	public void panelWithoutSkyLightUsesARayToTheSun(GameTestHelper helper) {
		ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
		if (nether == null) {
			throw helper.assertionException("pas de Nether dans le serveur de test");
		}
		BlockPos panel = helper.absolutePos(new BlockPos(2, 0, 2)).atY(200);
		ChunkPos chunk = ChunkPos.containing(panel);
		nether.setChunkForced(chunk.x(), chunk.z(), true);
		// Génération tout de suite (comme les tests orbitaux) : les ticks du serveur de test s'enchaînent bien plus vite que la
		// génération asynchrone du Nether ; sans cela, l'attente dépendait de chunks déjà générés par d'autres tests voisins.
		OrbitGameTests.generate(nether, net.minecraft.world.phys.Vec3.atCenterOf(panel), 0);
		helper.startSequence()
			.thenWaitUntil(() -> {
				// Forçage reposé : un test voisin du même lot a pu le lever en finissant (setChunkForced n'a pas de compteur).
				nether.setChunkForced(chunk.x(), chunk.z(), true);
				if (!nether.isPositionEntityTicking(panel)) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(nether.isPositionEntityTicking(panel), "chunk du Nether pas encore prêt");
			})
			.thenExecute(() -> nether.setBlockAndUpdate(panel, ModBlocks.SOLAR_PANEL.defaultBlockState()))
			.thenWaitUntil(() -> {
				nether.setChunkForced(chunk.x(), chunk.z(), true);
				SolarPanelBlockEntity entity = nether.getBlockEntity(panel) instanceof SolarPanelBlockEntity p ? p : null;
				helper.assertTrue(entity != null && Math.abs(entity.exposure() - 0.8) < 1.0e-6, "panneau éclairé à 0,8 : "
					+ (entity == null ? "absent" : String.format(Locale.ROOT, "%.4f", entity.exposure())));
			})
			// Le rayon part du centre du dessus vers (0,6 ; 0,8) : il passe par la case (+3, +5).
			.thenExecute(() -> nether.setBlockAndUpdate(panel.offset(3, 5, 0), Blocks.STONE.defaultBlockState()))
			.thenWaitUntil(() -> {
				nether.setChunkForced(chunk.x(), chunk.z(), true);
				SolarPanelBlockEntity entity = (SolarPanelBlockEntity) nether.getBlockEntity(panel);
				helper.assertValueEqual(entity.exposure(), 0.0, "panneau à l'ombre de la pierre");
			})
			.thenExecute(() -> {
				nether.setBlockAndUpdate(panel.offset(3, 5, 0), Blocks.AIR.defaultBlockState());
				nether.setBlockAndUpdate(panel, Blocks.AIR.defaultBlockState());
				nether.setChunkForced(chunk.x(), chunk.z(), false);
			})
			.thenSucceed();
	}

	/**
	 * Le vrai Nether (il ne joue aucune tranche de l'espace), au-dessus du plafond de bedrock, le soleil imposé étant pourtant au-dessus
	 * de l'horizon : un panneau posé et un panneau à bord d'un vaisseau, face vers le haut, ne reçoivent et ne produisent rien après leur
	 * calcul, et aucun rayon n'est lancé. Les mêmes conditions donnent 0,8 dans une tranche de l'espace
	 * ({@link #panelWithoutSkyLightUsesARayToTheSun}).
	 */
	@GameTest(environment = SOLAR, maxTicks = 4000)
	public void netherPanelsGiveNothing(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		helper.assertFalse(SpaceRules.isSpaceLike(nether), "le Nether ne joue pas l'espace dans cet environnement");
		BlockPos ground = helper.absolutePos(new BlockPos(2, 0, 2)).atY(200);
		BlockPos aboard = ground.offset(4, 0, 0);
		Vec3 point = Vec3.atCenterOf(ground);
		OrbitGameTests.forceNether(nether, point, true);
		ShipEntity[] ship = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> {
				OrbitGameTests.forceNether(nether, point, true);
				if (!nether.isPositionEntityTicking(ground) || !nether.isPositionEntityTicking(aboard)) {
					OrbitGameTests.letLoadersWork();
					throw helper.assertionException("chunks du Nether pas encore prêts");
				}
			})
			.thenExecute(() -> {
				nether.setBlockAndUpdate(ground, ModBlocks.SOLAR_PANEL.defaultBlockState());
				ShipBlockStorage storage = new ShipBlockStorage();
				storage.setBlockState(BlockPos.ZERO, ModBlocks.SOLAR_PANEL.defaultBlockState());
				ship[0] = ShipEntity.create(nether, storage, aboard);
				helper.assertTrue(nether.addFreshEntity(ship[0]), "ajout du vaisseau");
			})
			.thenExecuteFor(30, () -> OrbitGameTests.forceNether(nether, point, true))
			.thenExecute(() -> {
				helper.assertTrue(TestHooks.sunDirection() != null && TestHooks.sunDirection().y > 0.0, "soleil imposé au-dessus de l'horizon");
				SolarPanelBlockEntity placed = (SolarPanelBlockEntity) nether.getBlockEntity(ground);
				SolarPanelBlockEntity hosted = TopologyTests.hosted(helper, ship[0], BlockPos.ZERO, SolarPanelBlockEntity.class);
				for (SolarPanelBlockEntity panel : List.of(placed, hosted)) {
					String name = panel == placed ? "panneau posé" : "panneau à bord";
					helper.assertTrue(panel.computed(), name + " : jamais calculé");
					helper.assertValueEqual(panel.exposure(), 0.0, name + " : éclairement");
					helper.assertValueEqual(panel.availableOutput(), 0.0, name + " : production");
				}
				helper.assertValueEqual(SolarExposure.exposure(nether, Vec3.atCenterOf(ground).add(0.0, 0.5, 0.0), new Vec3(0.0, 1.0, 0.0), null, ground,
					Direction.UP), 0.0F, "calcul direct");
				helper.assertValueEqual(SolarExposure.raysNeeded(nether, false) + SolarExposure.raysNeeded(nether, true), 0, "aucun rayon");
			})
			.thenExecute(() -> {
				ship[0].discard();
				nether.setBlockAndUpdate(ground, Blocks.AIR.defaultBlockState());
				OrbitGameTests.forceNether(nether, point, false);
			})
			.thenSucceed();
	}

	/**
	 * Plafond de rayons : 300 panneaux à bord d'un vaisseau (un rayon chacun) demandent leur premier calcul au même tick ;
	 * jamais plus de 128 rayons par tick dans le niveau, et tous finissent par être calculés.
	 */
	@GameTest(environment = SOLAR, maxTicks = 200)
	public void solarRaysAreCappedPerTick(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < 20; x++) {
			for (int z = 0; z < 15; z++) {
				storage.setBlockState(new BlockPos(x, 0, z), ModBlocks.SOLAR_PANEL.defaultBlockState());
			}
		}
		// Centre de masse (≈ +10, +7,5) au-dessus de la structure, dont les chunks sont forcés par le test : un vaisseau endormi
		// et inoccupé ne pose aucun ticket, et dans un chunk voisin non « entity ticking » (selon l'origine, tirée au hasard à
		// chaque campagne) il ne tiquerait pas, ni ses panneaux.
		BlockPos origin = helper.absolutePos(new BlockPos(-6, 0, -4)).atY(1400);
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, origin);
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "ajout du vaisseau");
		int refusedBefore = SolarBudget.refused;
		int[] maxUsed = new int[1];
		helper.onEachTick(() -> maxUsed[0] = Math.max(maxUsed[0], SolarBudget.used(helper.getLevel())));
		helper.succeedWhen(() -> {
			helper.assertTrue(maxUsed[0] <= SolarBudget.MAX_RAYS_PER_TICK, "plafond dépassé : " + maxUsed[0]);
			int lit = 0;
			int missing = 0;
			int dark = 0;
			for (int x = 0; x < 20; x++) {
				for (int z = 0; z < 15; z++) {
					double exposure = exposure(ship, new BlockPos(x, 0, z));
					if (exposure > 0.1) {
						lit++;
					} else if (exposure < 0.0) {
						missing++;
					} else {
						dark++;
					}
				}
			}
			if (lit != 300) {
				ServerLevel level = helper.getLevel();
				throw helper.assertionException(String.format(Locale.ROOT,
					"panneaux calculés %d/300 (sans block entity %d, sombres %d) ; vaisseau retiré %s, tické %s, en %s ; soleil imposé %s ; "
						+ "pluie %.2f, orage %.2f ; refus %d", lit, missing, dark, ship.isRemoved(), level.isPositionEntityTicking(ship.blockPosition()),
					ship.blockPosition().toShortString(), TestHooks.sunDirection(), level.getRainLevel(1.0F), level.getThunderLevel(1.0F),
					SolarBudget.refused - refusedBefore));
			}
			helper.assertTrue(SolarBudget.refused > refusedBefore, "le plafond aurait dû retarder des calculs");
			ship.discard();
		});
	}

	/**
	 * Ombre de la Terre (étape 10) : panneau de la tranche −1 derrière la Terre par rapport au soleil (rayon de 4,9 km jusqu'à
	 * l'End qui joue la tranche 0) à 0 ; le même à 48 blocs de côté reçoit l'incidence (0,8 à plat) ; un panneau de la tranche
	 * 0 entre la Terre et le soleil aussi. Le calcul direct ({@link SolarExposure#exposure}) donne les mêmes valeurs ; le test de
	 * la Terre n'est pas un rayon du budget (toujours un rayon par panneau, plafond de 128 inchangé).
	 */
	@GameTest(environment = EARTH_SHADOW, maxTicks = 4000)
	public void earthShadowsPanelsBehindItFromEverySlice(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		ServerLevel end = helper.getLevel().getServer().getLevel(Level.END);
		if (end == null) {
			throw helper.assertionException("pas d'End dans le serveur de test");
		}
		helper.assertTrue(SpaceRules.isSpaceLike(nether) && SpaceRules.isSpaceLike(end), "End et Nether jouent des tranches");
		helper.assertValueEqual(SolarBudget.MAX_RAYS_PER_TICK, 128, "plafond de rayons");
		helper.assertValueEqual(SolarExposure.raysNeeded(nether, false), 1, "un rayon de voxels par panneau, la Terre n'en coûte pas");
		record Panel(ServerLevel level, BlockPos pos, double expected, String name) {
			SolarPanelBlockEntity entity() {
				return level.getBlockEntity(pos) instanceof SolarPanelBlockEntity panel ? panel : null;
			}

			double direct() {
				return SolarExposure.exposure(level, Vec3.atCenterOf(pos).add(0.0, 0.5, 0.0), new Vec3(0.0, 1.0, 0.0), null, pos, Direction.UP);
			}
		}
		List<Panel> panels = List.of(new Panel(nether, BEHIND_EARTH, 0.0, "derrière la Terre (tranche −1)"),
			new Panel(nether, BESIDE_SHADOW, 0.8, "à côté de l'ombre (tranche −1)"), new Panel(end, IN_FRONT, 0.8, "devant la Terre (tranche 0)"));
		for (Panel panel : panels) {
			ChunkPos chunk = ChunkPos.containing(panel.pos());
			panel.level().setChunkForced(chunk.x(), chunk.z(), true);
			OrbitGameTests.generate(panel.level(), Vec3.atCenterOf(panel.pos()), 0);
		}
		helper.startSequence()
			.thenWaitUntil(() -> {
				for (Panel panel : panels) {
					if (!panel.level().isPositionEntityTicking(panel.pos())) {
						OrbitGameTests.letLoadersWork();
						throw helper.assertionException("chunk pas encore prêt : " + panel.name());
					}
				}
			})
			.thenExecute(() -> panels.forEach(panel -> panel.level().setBlockAndUpdate(panel.pos(), ModBlocks.SOLAR_PANEL.defaultBlockState())))
			// Les panneaux éclairés prouvent le premier calcul (le panneau à l'ombre vaut 0 avant comme après) ; posés au même
			// tick, dans le même niveau que le panneau à l'ombre pour l'un d'eux, ils sont calculés au même tick que lui.
			.thenWaitUntil(() -> {
				for (Panel panel : panels) {
					SolarPanelBlockEntity entity = panel.entity();
					helper.assertTrue(entity != null && Math.abs(entity.exposure() - panel.expected()) < 1.0e-6, panel.name() + " : attendu "
						+ panel.expected() + ", " + (entity == null ? "absent" : String.format(Locale.ROOT, "%.4f", entity.exposure())));
				}
			})
			.thenExecuteAfter(5, () -> {
				for (Panel panel : panels) {
					helper.assertTrue(Math.abs(panel.entity().exposure() - panel.expected()) < 1.0e-6, panel.name() + " : valeur gardée");
					helper.assertTrue(Math.abs(panel.direct() - panel.expected()) < 1.0e-6, panel.name() + " : calcul direct "
						+ String.format(Locale.ROOT, "%.4f", panel.direct()));
				}
			})
			.thenExecute(() -> {
				for (Panel panel : panels) {
					panel.level().setBlockAndUpdate(panel.pos(), Blocks.AIR.defaultBlockState());
					ChunkPos chunk = ChunkPos.containing(panel.pos());
					panel.level().setChunkForced(chunk.x(), chunk.z(), false);
				}
			})
			.thenSucceed();
	}
}
