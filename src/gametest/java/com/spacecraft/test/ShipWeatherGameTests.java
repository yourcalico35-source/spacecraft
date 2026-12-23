package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.weather.ShipRainColumns;
import com.spacecraft.ship.weather.ShipRainShelter;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.locks.LockSupport;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * La pluie et la neige s'arrêtent sous les vaisseaux (chantier « weather », mixins C22 {@code Level#precipitationAt} et C23
 * {@code ServerLevel#tickPrecipitation}) : un toit de vaisseau abrite comme un toit du monde, à l'arrêt, à 20 m/s en tournant et
 * incliné de 30° ; on n'est pas mouillé, le feu n'est pas éteint, le trident Impulsion ne part pas, l'enderman n'est pas blessé ; ni
 * neige, ni glace, ni chaudron rempli sous la coque, et le vaisseau au repos ne se réveille pas ; rien ne change dans l'espace ;
 * coût borné.
 *
 * <p>Environnement {@code weather_rain} : pluie (vanilla) et gravité des vaisseaux coupée (ils flottent sans retomber). Zone large
 * ({@code empty_16x8x16}), ciel ouvert. Le test de coût a son propre lot ({@code weather_cost}, même pluie, même gravité coupée) :
 * voir {@link #shelterCostStaysBounded}.
 */
public class ShipWeatherGameTests {
	private static final String RAIN = "spacecraft-test:weather_rain";
	/** Lot seul du test de coût : pluie, gravité des vaisseaux coupée, vaisseaux laissés par les lots précédents retirés. */
	private static final String COST = "spacecraft-test:weather_cost";
	private static final String SPACE_SLICES = "spacecraft-test:space_slices";
	private static final String WIDE = TopologyTests.WIDE;
	/** Centre local de la cabine ({@link #cabin()}) et point local à 3 blocs hors de sa paroi nord (z = 0). */
	private static final Vec3 CABIN_CENTER = new Vec3(2.5, 1.5, 2.5);
	private static final Vec3 OUTSIDE = new Vec3(2.5, 1.5, -3.5);
	/** Ticks de vol vérifiés à 20 m/s. */
	private static final int FLIGHT_TICKS = 40;

	// --- Mise en place -----------------------------------------------------------------------------------------------------

	/** Cabine fermée de 5 × 4 × 5 d'armure légère : plancher (y = 0), murs (y = 1 et 2), toit (y = 3). Intérieur 3 × 2 × 3. */
	static ShipBlockStorage cabin() {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < 5; x++) {
			for (int y = 0; y < 4; y++) {
				for (int z = 0; z < 5; z++) {
					if (x == 0 || x == 4 || y == 0 || y == 3 || z == 0 || z == 4) {
						storage.setBlockState(x, y, z, TopologyTests.armor());
					}
				}
			}
		}
		return storage;
	}

	/** Pluie à pleine intensité tout de suite : l'environnement la lance, vanilla la fait monter de 0,01 par tick. */
	private static void fullRain(GameTestHelper helper) {
		helper.getLevel().setRainLevel(1.0F);
		helper.assertTrue(helper.getLevel().isRaining(), "il ne pleut pas dans l'environnement weather_rain");
	}

	private static boolean raining(GameTestHelper helper, BlockPos relative) {
		return helper.getLevel().isRainingAt(helper.absolutePos(relative));
	}

	private static void command(GameTestHelper helper, String command) {
		MinecraftServer server = helper.getLevel().getServer();
		server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSuppressedOutput(), command);
	}

	/** Biome de toute la zone de test (sol compris). */
	private static void fillBiome(GameTestHelper helper, String biome) {
		BlockPos min = helper.absolutePos(new BlockPos(-1, -1, -1));
		BlockPos max = helper.absolutePos(new BlockPos(16, 8, 16));
		command(helper, String.format(Locale.ROOT, "fillbiome %d %d %d %d %d %d %s", min.getX(), min.getY(), min.getZ(), max.getX(), max.getY(),
			max.getZ(), biome));
	}

	// --- À l'arrêt ---------------------------------------------------------------------------------------------------------

	/**
	 * Cabine en vol stationnaire (plancher à 4 blocs du sol) et cabine posée : ni pluie au centre de la cabine, ni au sol sous le
	 * vaisseau en vol, ni sur le plancher du vaisseau posé ; pluie à 3 blocs à côté et au-dessus des toits.
	 */
	@GameTest(environment = RAIN, structure = WIDE, skyAccess = true, maxTicks = 100)
	public void cabinAndGroundBelowStayDry(GameTestHelper helper) {
		fullRain(helper);
		ShipEntity hovering = TopologyTests.spawn(helper, cabin(), new BlockPos(1, 4, 1));
		ShipEntity landed = TopologyTests.spawn(helper, cabin(), new BlockPos(9, 0, 9));
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				fullRain(helper);
				helper.assertFalse(raining(helper, new BlockPos(3, 5, 3)), "pluie au centre de la cabine");
				helper.assertFalse(raining(helper, new BlockPos(3, 6, 3)), "pluie à hauteur de tête dans la cabine");
				helper.assertFalse(raining(helper, new BlockPos(3, 0, 3)), "pluie au sol sous le vaisseau en vol stationnaire");
				helper.assertFalse(raining(helper, new BlockPos(5, 0, 5)), "pluie sous le coin du vaisseau en vol");
				helper.assertFalse(raining(helper, new BlockPos(11, 1, 11)), "pluie sur le plancher du vaisseau posé");
				helper.assertFalse(raining(helper, new BlockPos(11, 0, 11)), "pluie dans le plancher du vaisseau posé");
				helper.assertTrue(raining(helper, new BlockPos(8, 5, 3)), "pas de pluie à 3 blocs à côté du vaisseau en vol");
				helper.assertTrue(raining(helper, new BlockPos(3, 8, 3)), "pas de pluie au-dessus du toit");
				helper.assertTrue(raining(helper, new BlockPos(11, 1, 6)), "pas de pluie à 3 blocs à côté du vaisseau posé");
				helper.assertTrue(raining(helper, new BlockPos(11, 4, 11)), "pas de pluie sur le toit du vaisseau posé");
				hovering.discard();
				landed.discard();
			})
			.thenSucceed();
	}

	// --- En vol --------------------------------------------------------------------------------------------------------------

	/** Cabine en vol à 20 m/s en tournant à 0,5 rad/s, au-dessus de la zone de test : le centre reste abrité, le dehors non. */
	@GameTest(environment = RAIN, structure = WIDE, skyAccess = true, maxTicks = 200)
	public void movingAndSpinningCabinStaysDry(GameTestHelper helper) {
		fullRain(helper);
		ShipEntity ship = TopologyTests.spawn(helper, cabin(), new BlockPos(5, 14, 5));
		flight(helper, ship, "droit");
	}

	/** Même vol, la cabine inclinée de 30° en roulis ({@link ShipEntity#setPose}) : mêmes assertions, avant le départ compris. */
	@GameTest(environment = RAIN, structure = WIDE, skyAccess = true, maxTicks = 200)
	public void tiltedCabinStaysDry(GameTestHelper helper) {
		fullRain(helper);
		ShipEntity ship = TopologyTests.spawn(helper, cabin(), new BlockPos(5, 14, 5));
		ship.setPose(ship.getTransform().position(), new Quaterniond().rotateZ(Math.toRadians(30.0)));
		flight(helper, ship, "incliné de 30°");
	}

	/**
	 * {@value #FLIGHT_TICKS} ticks à 20 m/s en x et 0,5 rad/s autour de y : à chaque tick, le centre local de la cabine ramené dans le
	 * monde par la pose du serveur est abrité ; un point local à 3 blocs hors de la coque ne l'est pas.
	 */
	private static void flight(GameTestHelper helper, ShipEntity ship, String what) {
		int[] tick = {0};
		double[] startX = new double[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				fullRain(helper);
				check(helper, ship, what + ", au départ");
				startX[0] = ship.getX();
				helper.onEachTick(() -> {
					if (tick[0] >= FLIGHT_TICKS || ship.isRemoved()) {
						return;
					}
					ship.setVelocity(new Vector3d(20.0, 0.0, 0.0));
					ship.setAngularVelocity(new Vector3d(0.0, 0.5, 0.0));
					check(helper, ship, what + ", tick " + tick[0]);
					tick[0]++;
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(tick[0] >= FLIGHT_TICKS, FLIGHT_TICKS + " ticks de vol"))
			.thenExecute(() -> {
				double flown = ship.getX() - startX[0];
				helper.assertTrue(flown > 0.6 * FLIGHT_TICKS, what + " : le vaisseau n'a pas volé (" + flown + " blocs)");
				ship.discard();
			})
			.thenSucceed();
	}

	private static void check(GameTestHelper helper, ShipEntity ship, String what) {
		ShipTransform pose = ship.getTransform();
		BlockPos inside = BlockPos.containing(pose.toWorld(CABIN_CENTER));
		BlockPos outside = BlockPos.containing(pose.toWorld(OUTSIDE));
		helper.assertFalse(helper.getLevel().isRainingAt(inside), what + " : pluie dans la cabine en " + inside.toShortString());
		helper.assertTrue(helper.getLevel().isRainingAt(outside), what + " : pas de pluie à 3 blocs de la coque en " + outside.toShortString());
	}

	// --- Effets ------------------------------------------------------------------------------------------------------------

	/**
	 * Sous un vaisseau en vol stationnaire : un cochon en feu brûle encore 5 ticks plus tard (à côté, la pluie l'éteint) ; un enderman
	 * et un joueur ne sont pas « sous la pluie » (à côté, si) et l'enderman n'est pas blessé ; le trident Impulsion échoue (à côté, il
	 * se charge).
	 */
	@GameTest(environment = RAIN, structure = WIDE, skyAccess = true, maxTicks = 100)
	public void effectsOfRainStopUnderShips(GameTestHelper helper) {
		fullRain(helper);
		ShipEntity ship = TopologyTests.spawn(helper, cabin(), new BlockPos(1, 4, 1));
		ServerLevel level = helper.getLevel();
		Pig[] pigs = new Pig[2];
		EnderMan[] enderman = new EnderMan[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				fullRain(helper);
				pigs[0] = helper.spawnWithNoFreeWill(EntityTypes.PIG, new Vec3(3.5, 0.0, 3.5));
				pigs[1] = helper.spawnWithNoFreeWill(EntityTypes.PIG, new Vec3(12.5, 0.0, 12.5));
				for (Pig pig : pigs) {
					pig.igniteForSeconds(30.0F);
				}
				enderman[0] = helper.spawnWithNoFreeWill(EntityTypes.ENDERMAN, new Vec3(4.5, 0.0, 2.5));
				EnderMan beside = helper.spawnWithNoFreeWill(EntityTypes.ENDERMAN, new Vec3(12.5, 0.0, 8.5));
				helper.assertFalse(enderman[0].isInWaterOrRain(), "enderman sous le vaisseau : sous la pluie");
				helper.assertTrue(beside.isInWaterOrRain(), "enderman à côté : pas sous la pluie");
				// Blessé et téléporté au tick suivant : retiré tout de suite.
				beside.discard();

				ItemStack trident = new ItemStack(Items.TRIDENT);
				trident.enchant(level.registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.RIPTIDE), 3);
				Player under = helper.makeMockPlayer(GameType.SURVIVAL);
				under.setPos(helper.absoluteVec(new Vec3(2.5, 0.0, 2.5)));
				under.setItemInHand(InteractionHand.MAIN_HAND, trident.copy());
				Player outside = helper.makeMockPlayer(GameType.SURVIVAL);
				outside.setPos(helper.absoluteVec(new Vec3(12.5, 0.0, 4.5)));
				outside.setItemInHand(InteractionHand.MAIN_HAND, trident.copy());
				helper.assertFalse(under.isInWaterOrRain(), "joueur sous le vaisseau : mouillé");
				helper.assertTrue(outside.isInWaterOrRain(), "joueur à côté : pas mouillé");
				InteractionResult refused = Items.TRIDENT.use(level, under, InteractionHand.MAIN_HAND);
				InteractionResult charged = Items.TRIDENT.use(level, outside, InteractionHand.MAIN_HAND);
				helper.assertTrue(refused == InteractionResult.FAIL, "trident Impulsion sous le vaisseau : " + refused);
				helper.assertTrue(charged == InteractionResult.CONSUME, "trident Impulsion à côté : " + charged);
				under.discard();
				outside.discard();
			})
			.thenExecuteAfter(5, () -> {
				helper.assertTrue(pigs[0].isOnFire(), "le cochon sous le vaisseau a été éteint par la pluie");
				helper.assertFalse(pigs[1].isOnFire(), "le cochon à côté brûle encore sous la pluie");
			})
			.thenExecuteAfter(5, () -> {
				helper.assertTrue(enderman[0].isAlive() && enderman[0].getHealth() == enderman[0].getMaxHealth(),
					"enderman sous le vaisseau blessé : " + enderman[0].getHealth());
				for (Pig pig : pigs) {
					pig.discard();
				}
				enderman[0].discard();
				ship.discard();
			})
			.thenSucceed();
	}

	// --- Le monde sous un vaisseau ---------------------------------------------------------------------------------------------

	/** Vaisseau au repos, plancher à 2 blocs du sol (un bloc d'air dessous), endormi. */
	private static ShipEntity restingCabin(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, cabin(), new BlockPos(1, 2, 1));
		ship.stopMotion();
		return ship;
	}

	/**
	 * 400 tirages de {@code tickPrecipitation} par colonne : le chaudron sous un vaisseau au repos reste vide, celui d'à côté se remplit
	 * (échec avec une probabilité de 0,95⁴⁰⁰, environ 1e-9) ; le vaisseau reste endormi.
	 */
	@GameTest(environment = RAIN, structure = WIDE, skyAccess = true, maxTicks = 200)
	public void cauldronUnderShipStaysEmpty(GameTestHelper helper) {
		fullRain(helper);
		ServerLevel level = helper.getLevel();
		BlockPos under = new BlockPos(3, 0, 3);
		BlockPos beside = new BlockPos(12, 0, 12);
		helper.setBlock(under, Blocks.CAULDRON);
		helper.setBlock(beside, Blocks.CAULDRON);
		ShipEntity ship = restingCabin(helper);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ship.isAsleep(), "vaisseau pas encore endormi"))
			.thenExecute(() -> {
				fullRain(helper);
				for (int i = 0; i < 400; i++) {
					level.tickPrecipitation(helper.absolutePos(under));
					level.tickPrecipitation(helper.absolutePos(beside));
				}
				helper.assertTrue(helper.getBlockState(under).is(Blocks.CAULDRON), "chaudron sous le vaisseau rempli : " + helper.getBlockState(under));
				helper.assertTrue(helper.getBlockState(beside).is(Blocks.WATER_CAULDRON), "chaudron à côté vide : " + helper.getBlockState(beside));
				helper.assertTrue(ship.isAsleep(), "le vaisseau s'est réveillé");
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Plaines enneigées ({@code fillbiome}) sur un sol de pierre, deux sources d'eau : 400 tirages de {@code tickPrecipitation} par
	 * colonne ; sous le vaisseau au repos, ni glace ni couche de neige (le vaisseau reste endormi, M11) ; à côté, glace et neige.
	 */
	@GameTest(environment = RAIN, structure = WIDE, skyAccess = true, maxTicks = 200)
	public void noSnowNorIceUnderShips(GameTestHelper helper) {
		fullRain(helper);
		ServerLevel level = helper.getLevel();
		fillBiome(helper, "minecraft:snowy_plains");
		for (int x = 0; x < 16; x++) {
			for (int z = 0; z < 16; z++) {
				helper.setBlock(new BlockPos(x, 0, z), Blocks.STONE);
			}
		}
		BlockPos waterUnder = new BlockPos(3, 0, 3);
		BlockPos waterBeside = new BlockPos(12, 0, 12);
		BlockPos groundUnder = new BlockPos(2, 0, 4);
		BlockPos groundBeside = new BlockPos(11, 0, 13);
		helper.setBlock(waterUnder, Blocks.WATER);
		helper.setBlock(waterBeside, Blocks.WATER);
		ShipEntity ship = restingCabin(helper);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ship.isAsleep(), "vaisseau pas encore endormi"))
			.thenExecute(() -> {
				fullRain(helper);
				Biome.Precipitation precipitation = level.getBiome(helper.absolutePos(groundBeside.above())).value()
					.getPrecipitationAt(helper.absolutePos(groundBeside.above()), level.getSeaLevel());
				helper.assertTrue(precipitation == Biome.Precipitation.SNOW, "fillbiome : il ne neige pas (" + precipitation + ")");
				for (int i = 0; i < 400; i++) {
					for (BlockPos column : new BlockPos[] {waterUnder, waterBeside, groundUnder, groundBeside}) {
						level.tickPrecipitation(helper.absolutePos(column));
					}
				}
				helper.assertTrue(helper.getBlockState(waterUnder).is(Blocks.WATER), "eau gelée sous le vaisseau : " + helper.getBlockState(waterUnder));
				helper.assertTrue(helper.getBlockState(groundUnder.above()).isAir(), "neige sous le vaisseau : " + helper.getBlockState(groundUnder.above()));
				helper.assertTrue(helper.getBlockState(waterBeside).is(Blocks.ICE), "eau à côté non gelée : " + helper.getBlockState(waterBeside));
				helper.assertTrue(helper.getBlockState(groundBeside.above()).is(Blocks.SNOW), "pas de neige à côté : " + helper.getBlockState(groundBeside.above()));
				helper.assertTrue(ship.isAsleep(), "le vaisseau s'est réveillé");
				ship.discard();
				fillBiome(helper, "minecraft:plains");
			})
			.thenSucceed();
	}

	// --- Espace --------------------------------------------------------------------------------------------------------------

	/**
	 * Dans une tranche de l'espace (l'End, environnement {@code space_slices}, site 13 de {@link SpaceSites}), pluie forcée à 1 :
	 * {@code isRainingAt} reste faux autour d'une cabine et ses requêtes n'atteignent jamais les vaisseaux (C22 sort sur la réponse
	 * vanilla, C23 sur {@code canHaveWeather}).
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void nothingReachesShipsInSpace(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		BlockPos site = SpaceSites.site(13);
		SpaceSites.prepare(helper, end, site)
			.thenExecute(() -> {
				ShipEntity ship = ShipEntity.create(end, cabin(), site);
				helper.assertTrue(end.addFreshEntity(ship), "ajout du vaisseau dans l'End");
				end.setRainLevel(1.0F);
				try {
					long queries = ShipRainShelter.queries(false);
					long casts = ShipRainShelter.casts(false);
					for (int dx = -4; dx <= 8; dx++) {
						for (int dy = -3; dy <= 6; dy++) {
							BlockPos pos = site.offset(dx, dy, 2);
							helper.assertFalse(end.isRainingAt(pos), "pluie dans l'espace en " + pos.toShortString());
						}
						end.tickPrecipitation(site.offset(dx, 0, 2));
					}
					helper.assertTrue(ShipRainShelter.queries(false) == queries && ShipRainShelter.casts(false) == casts,
						"requêtes de l'espace arrivées jusqu'aux vaisseaux : " + (ShipRainShelter.queries(false) - queries));
				} finally {
					end.setRainLevel(0.0F);
					ship.discard();
				}
				SpaceSites.release(end, site, site.offset(-4, -3, -4), site.offset(8, 6, 8));
			})
			.thenSucceed();
	}

	// --- Grands vaisseaux éloignés (revue I2) --------------------------------------------------------------------------------

	/** Grands vaisseaux éloignés : rayon englobant au-delà de {@link ShipManager#LARGE_RADIUS}. */
	private static final int LARGE_SHIPS = 20;

	/** Colonne d'armure de 140 blocs de haut : rayon englobant d'environ 70 blocs, sur une seule colonne de chunks. */
	private static ShipBlockStorage tallMast() {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int y = 0; y < 140; y++) {
			storage.setBlockState(0, y, 0, TopologyTests.armor());
		}
		return storage;
	}

	/**
	 * Revue I2 : vingt grands vaisseaux (rayon au-delà de 64 blocs) à plus de 180 blocs ne coûtent rien aux requêtes de C22 et C23.
	 * Près d'une petite cabine, une requête ne rend que les vaisseaux dont la boîte recoupe sa colonne (au plus 2, un vaisseau d'un
	 * test voisin pouvant passer) ; loin de tout, aucun candidat ni rayon, et C23 ne lit pas la carte des hauteurs.
	 */
	@GameTest(environment = RAIN, structure = WIDE, skyAccess = true, maxTicks = 400)
	public void distantLargeShipsCostNothing(GameTestHelper helper) {
		fullRain(helper);
		ServerLevel level = helper.getLevel();
		List<ShipEntity> masts = new ArrayList<>();
		List<LongSet> forced = new ArrayList<>();
		for (int i = 0; i < LARGE_SHIPS; i++) {
			BlockPos origin = helper.absolutePos(new BlockPos(200 + 48 * (i % 5), 10, 200 + 48 * (i / 5)));
			forced.add(TopologyTests.forceChunks(level, origin, origin));
			ShipEntity mast = ShipEntity.create(level, tallMast(), origin);
			helper.assertTrue(level.addFreshEntity(mast), "ajout du grand vaisseau " + i);
			masts.add(mast);
		}
		ShipEntity cabin = TopologyTests.spawn(helper, cabin(), new BlockPos(1, 4, 1));
		Runnable cleanup = () -> {
			for (ShipEntity mast : masts) {
				mast.discard();
			}
			cabin.discard();
			for (LongSet chunks : forced) {
				TopologyTests.releaseChunks(level, chunks);
			}
		};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ShipManager.get(level).largeCount() >= LARGE_SHIPS,
				"grands vaisseaux rangés : " + ShipManager.get(level).largeCount()))
			.thenExecute(() -> {
				try {
					fullRain(helper);
					int sheltered = 0;
					long candidates = ShipRainShelter.candidates(false);
					long casts = ShipRainShelter.casts(false);
					int near = 0;
					for (int x = 1; x <= 12; x++) {
						for (int z = 1; z <= 5; z++) {
							near++;
							if (ShipRainShelter.sheltersPrecipitation(level, helper.absolutePos(new BlockPos(x, 1, z)))) {
								sheltered++;
							}
						}
					}
					long nearCandidates = ShipRainShelter.candidates(false) - candidates;
					long nearCasts = ShipRainShelter.casts(false) - casts;
					helper.assertTrue(sheltered == 25, "sous la cabine : " + sheltered + " positions abritées au lieu de 25");
					helper.assertTrue(nearCandidates <= 2L * near && nearCasts <= nearCandidates, near + " requêtes près de la cabine : "
						+ nearCandidates + " candidats, " + nearCasts + " rayons");
					candidates = ShipRainShelter.candidates(false);
					casts = ShipRainShelter.casts(false);
					for (int i = 0; i < 100; i++) {
						BlockPos far = helper.absolutePos(new BlockPos(i % 10, 5, -150 - i / 10));
						helper.assertFalse(ShipRainShelter.sheltersPrecipitation(level, far), "abrité loin de tout vaisseau");
						helper.assertFalse(ShipRainShelter.coversSurface(level, far), "surface couverte loin de tout vaisseau");
					}
					long farCandidates = ShipRainShelter.candidates(false) - candidates;
					long farCasts = ShipRainShelter.casts(false) - casts;
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipWeatherTest] %d grands vaisseaux éloignés : %d requêtes près de la cabine, "
						+ "%d candidats et %d rayons ; 200 requêtes loin de tout, %d candidats et %d rayons", LARGE_SHIPS, near, nearCandidates, nearCasts,
						farCandidates, farCasts));
					helper.assertTrue(farCandidates == 0 && farCasts == 0, "200 requêtes loin de tout : " + farCandidates + " candidats, " + farCasts
						+ " rayons");
				} finally {
					cleanup.run();
				}
			})
			.thenSucceed();
	}

	// --- Coût ----------------------------------------------------------------------------------------------------------------

	private static final int TRIALS = 9;
	private static final int WARMUP_REBUILDS = 5;
	private static final int WARMUP_UPDATES = 400;
	private static final int WARMUP_PASSES = 100;
	/**
	 * Attente entre le chargement des chunks forcés et la première mesure (génération et lumière encore en cours) : au moins
	 * {@value #SETTLE_TICKS} ticks et {@value #SETTLE_MS} ms. Le serveur de GameTest n'attend pas entre deux ticks
	 * ({@code GameTestServer#waitUntilNextTick}) : dans un lot seul, un tick dure environ 0,03 ms (relevé le 2026-12-16), et un
	 * écart compté en ticks seuls ne durerait presque rien. L'attente se compte donc en temps ({@link #awaitElapsed}), chaque tick
	 * d'attente dormant au plus 1 ms, comme un serveur ordinaire attend le tick suivant : environ un tick par milliseconde.
	 */
	private static final int SETTLE_TICKS = 20;
	private static final long SETTLE_MS = 1000L;
	/**
	 * Séries de mesures : {@value #TRIALS} essais de chaque grandeur, une série par tick, au moins {@value #SERIES_GAP} ticks et
	 * {@value #SERIES_GAP_MS} ms d'écart (voir {@link #SETTLE_MS}), environ 10 s en tout. Sur une machine chargée, 14 à 85 % des séries
	 * sont ralenties, jusqu'à 27 de suite (relevé le 2026-12-22) : 20 séries ne suffisaient pas à en trouver une au calme par moitié.
	 */
	private static final int SERIES = 80;
	private static final int SERIES_GAP = 5;
	private static final long SERIES_GAP_MS = 100L;
	/** Rechauffe en tête de chaque série (caches refroidis par l'écart), non mesurée : passes de requêtes, cartes, mises à jour. */
	private static final int SERIES_WARMUP = 10;
	private static final int SERIES_WARMUP_REBUILDS = 2;
	private static final int SERIES_WARMUP_UPDATES = 20;
	/**
	 * Budgets (ms), alarme grossière : les compteurs du test (rayons, candidats, reconstructions) sont les gardes exactes. Comparés à
	 * {@link CostLots#cost} sur {@value #SERIES} séries de {@value #TRIALS} essais : voir {@link #shelterCostStaysBounded}. Fixés
	 * le 2026-12-16 après la revue I2, sous les plafonds du plan : pour les requêtes, environ 1,5 fois la médiane au calme (1 000
	 * requêtes autour 0,095 à 0,100 ms, loin 0,023 à 0,029 ms), avec plus de marge pour un bloc (0,0008 à 0,0019 ms) et la carte (0,14 à
	 * 0,63 ms). Sous la charge d'autres programmes, les médianes de série doublent ou triplent (autour 0,29 ms, loin 0,12 ms) : sans
	 * effet tant que cette charge laisse une série au calme dans chaque moitié.
	 */
	private static final double REBUILD_MS = 1.0;
	private static final double UPDATE_MS = 0.005;
	private static final double AROUND_MS = 0.15;
	private static final double FAR_MS = 0.04;

	/** Appels {@code isRainingAt} (vanilla et mixin) ; positions sèches comptées dans {@code dry[slot]}. Nanosecondes. */
	private static long queries(ServerLevel level, List<BlockPos> positions, int[] dry, int slot) {
		int count = 0;
		long start = System.nanoTime();
		for (int i = 0; i < positions.size(); i++) {
			if (!level.isRainingAt(positions.get(i))) {
				count++;
			}
		}
		long nanos = System.nanoTime() - start;
		dry[slot] = count;
		return nanos;
	}

	/** Ce qu'ajoute C22 quand vanilla répond « pluie » ; positions abritées comptées dans {@code dry[slot]}. Nanosecondes. */
	private static long modQueries(ServerLevel level, List<BlockPos> positions, int[] dry, int slot) {
		int count = 0;
		long start = System.nanoTime();
		for (int i = 0; i < positions.size(); i++) {
			if (ShipRainShelter.sheltersPrecipitation(level, positions.get(i))) {
				count++;
			}
		}
		long nanos = System.nanoTime() - start;
		dry[slot] = count;
		return nanos;
	}

	/**
	 * Coût : reconstruction de la carte d'un vaisseau de 5 000 blocs ({@link PerfShips#hull5000()}), mise à jour pour un bloc du toit
	 * retiré ou reposé, et ce qu'ajoute C22 à une passe de 1 000 requêtes autour de ce vaisseau (la moitié abritées) et à une passe de
	 * 1 000 requêtes loin de tout vaisseau. Budgets : voir {@link #REBUILD_MS} (docs/ARCHITECTURE.md §7, « Météo sous les vaisseaux »).
	 *
	 * <p><b>Mesure (2026-12-16, après la fusion).</b> Dans la suite complète, la médiane de 9 essais pris d'un coup, au premier tick
	 * après le chargement des chunks, au milieu des 8 autres tests du lot {@code weather_rain}, dépassait par moments le budget
	 * « loin » (0,043 à 0,048 ms pour 0,04) alors que les compteurs restaient exacts (0 candidat, 0 rayon) : la seule fenêtre de
	 * mesure, quelques millisecondes, tombait sur la génération des chunks des tests voisins (20 mâts de 140 blocs compris), sur un
	 * ramasse-miettes ou sur un autre processus, et vanilla ralentissait alors autant que le mod. Désormais :
	 * <ul>
	 *   <li>lot seul ({@code weather_cost}) : aucun voisin dont les chunks se génèrent pendant la mesure, et les vaisseaux laissés par
	 *       les lots précédents sont retirés à la mise en place (sinon l'un d'eux peut flotter près des positions « loin », ce qui
	 *       contredit le cas mesuré, « loin de tout vaisseau ») ;</li>
	 *   <li>au moins {@value #SETTLE_TICKS} ticks et {@value #SETTLE_MS} ms d'attente après le chargement des chunks forcés, puis une
	 *       chauffe complète (JIT) qui vérifie aussi les compteurs ;</li>
	 *   <li>{@value #SERIES} séries, une par tick, à au moins {@value #SERIES_GAP} ticks et {@value #SERIES_GAP_MS} ms d'écart (le
	 *       serveur de GameTest enchaîne les ticks sans attendre : compté en ticks seuls, l'écart ne durerait presque rien ; voir
	 *       {@link #SETTLE_MS}). Chaque
	 *       série se rechauffe brièvement, puis mesure {@value #TRIALS} essais de chaque grandeur ; le résultat comparé au budget est,
	 *       pour chaque grandeur, la plus petite médiane de série de chaque moitié, la plus grande des deux ({@link CostLots}).</li>
	 * </ul>
	 * Les grandeurs mesurées sont les mêmes (une reconstruction, une mise à jour, une passe de 1 000 requêtes, mêmes positions, mêmes
	 * budgets ; chaque échantillon chronométré d'un bloc, sans division).
	 *
	 * <p><b>Règle (2026-12-22).</b> La médiane de 9 séries échouait encore (0,044 ms pour 0,04), même avec le test lancé seul : il
	 * suffisait de 5 séries prises pendant que d'autres programmes occupaient la machine (Minecraft ouvert à côté). Dans ces séries,
	 * « loin » passe d'environ 0,024 à 0,044 ms ou plus ; un parcours de mémoire sans aucun appel au mod ralentit autant, un calcul sans
	 * mémoire de 5 % seulement : cela vient de la machine (sans doute la mémoire cache du processeur, partagée), pas du mod. Ce
	 * ralentissement va et vient ; il doit maintenant couvrir toute une moitié des {@value #SERIES} séries, environ 5 s, pour faire
	 * échouer le test. Un vrai surcoût est dans toutes les séries, un coût qui grimpe en route dans toute la seconde moitié ;
	 * retirer et reposer un bloc, deux chemins différents, sont jugés à part pour que chacun soit dans toutes les séries. Écart avoué : un surcoût qui manque à une seule série de chaque moitié passe.
	 *
	 * <p>Chaque série revérifie aussi les compteurs (une reconstruction par carte neuve, aucune pour une mise à jour, 0 candidat et
	 * 0 rayon loin) : le cas mesuré ne change pas en route. Les médianes de chaque série, et celles d'{@code isRainingAt} (vanilla
	 * compris) prises dans les mêmes fenêtres, sont écrites au journal : un échec où vanilla ralentit autant que le mod vient de la
	 * machine, pas du mod.
	 */
	@GameTest(environment = COST, structure = WIDE, skyAccess = true, maxTicks = 20000)
	public void shelterCostStaysBounded(GameTestHelper helper) {
		fullRain(helper);
		ServerLevel level = helper.getLevel();
		// Coque de 24 × 12 × 32 (x 0 à 23, y 40 à 51, z 70 à 101) : « autour », à y = 30, une moitié sous elle, l'autre de 4 à 11 blocs
		// à côté (mêmes colonnes de l'index) ; « loin », au-dessus de la zone, à 55 blocs au moins (une colonne de l'index fait 32).
		BlockPos origin = new BlockPos(0, 40, 70);
		BlockPos chunksFrom = helper.absolutePos(new BlockPos(-2, 0, -2));
		BlockPos chunksTo = helper.absolutePos(new BlockPos(40, 0, 104));
		LongSet forced = TopologyTests.forceChunks(level, chunksFrom, chunksTo);
		ShipEntity ship = TopologyTests.spawn(helper, PerfShips.hull5000(), origin);
		List<BlockPos> around = new ArrayList<>();
		List<BlockPos> far = new ArrayList<>();
		for (int i = 0; i < 500; i++) {
			around.add(helper.absolutePos(new BlockPos(2 + i % 20, 30, 72 + (i / 20) % 28)));
			around.add(helper.absolutePos(new BlockPos(27 + i % 8, 30, 72 + (i / 8) % 28)));
		}
		for (int i = 0; i < 1000; i++) {
			far.add(helper.absolutePos(new BlockPos(i % 16, 30 + (i / 256), (i / 16) % 16)));
		}
		boolean[] released = {false};
		Runnable cleanup = () -> {
			if (!released[0]) {
				released[0] = true;
				ship.discard();
				TopologyTests.releaseChunks(level, forced);
			}
		};
		// Mise à jour par le journal : un bloc du toit (sommet de sa colonne, relue en entier) retiré puis reposé, sur une copie.
		ShipBlockStorage copy = PerfShips.hull5000();
		ShipRainColumns updated = new ShipRainColumns();
		BlockPos roof = new BlockPos(PerfShips.HULL_X / 2, PerfShips.HULL_Y - 1, PerfShips.HULL_Z / 2);
		BlockState roofState = copy.getBlockState(roof);
		// Un CostLots par grandeur, un lot par série : carte, bloc retiré, bloc reposé, mod autour, mod loin, isRainingAt autour,
		// isRainingAt loin ; à part, les bornes relues avant chaque mise à jour.
		List<CostLots> series = new ArrayList<>();
		for (int i = 0; i < 7; i++) {
			series.add(new CostLots(SERIES, TRIALS));
		}
		CostLots boundsSeries = new CostLots(SERIES, 2 * TRIALS);
		int[] dry = new int[4];
		// Dernier repère d'attente (nanoTime) ; début de la première série (nanoTime, tick).
		long[] mark = new long[1];
		long[] spread = new long[2];
		GameTestSequence sequence = helper.startSequence()
			.thenWaitUntil(() -> {
				for (BlockPos corner : new BlockPos[] {chunksFrom, chunksTo}) {
					helper.assertTrue(level.isLoaded(corner) && level.isPositionEntityTicking(corner), "chunks pas encore chargés");
				}
				mark[0] = System.nanoTime();
			})
			.thenIdle(SETTLE_TICKS)
			.thenWaitUntil(() -> awaitElapsed(helper, mark[0], SETTLE_MS, "attente après le chargement"))
			.thenExecute(() -> guarded(cleanup, () -> {
				// Chauffe complète (JIT), non mesurée, et compteurs.
				fullRain(helper);
				rebuilds(helper, ship.getStorage(), WARMUP_REBUILDS, null);
				updated.sync(copy);
				updated.ensureAxis(1);
				helper.assertTrue(updated.rebuilds() == 1, "carte de la copie : " + updated.rebuilds() + " reconstructions");
				updates(helper, copy, updated, roof, roofState, WARMUP_UPDATES, null, null, null);
				// Requêtes. Coût du mod mesuré directement (ShipRainShelter#sheltersPrecipitation, ce qu'ajoute C22 quand vanilla répond
				// « pluie ») ; coût total d'isRainingAt (vanilla compris) relevé pour information.
				for (int pass = 0; pass < WARMUP_PASSES; pass++) {
					modQueries(level, around, dry, 0);
					modQueries(level, far, dry, 1);
					queries(level, around, dry, 2);
					queries(level, far, dry, 3);
				}
				// Compteurs (déterministes, contrairement aux millisecondes) : une passe « autour » lance exactement un rayon par position
				// abritée et ne rend que la coque pour elles (les 500 voisines ne la recoupent pas) ; une passe « loin », rien.
				long casts = ShipRainShelter.casts(false);
				long candidates = ShipRainShelter.candidates(false);
				modQueries(level, around, dry, 0);
				long aroundCasts = ShipRainShelter.casts(false) - casts;
				long aroundCandidates = ShipRainShelter.candidates(false) - candidates;
				casts = ShipRainShelter.casts(false);
				candidates = ShipRainShelter.candidates(false);
				modQueries(level, far, dry, 1);
				long farCasts = ShipRainShelter.casts(false) - casts;
				long farCandidates = ShipRainShelter.candidates(false) - candidates;
				helper.assertTrue(aroundCasts == 500 && aroundCandidates == 500, "passe autour : " + aroundCasts + " rayons et "
					+ aroundCandidates + " candidats au lieu de 500 et 500");
				helper.assertTrue(farCasts == 0 && farCandidates == 0, "passe loin : " + farCasts + " rayons et " + farCandidates
					+ " candidats au lieu de 0");
				helper.assertTrue(dry[0] == 500 && dry[2] == 500, "autour du vaisseau : " + dry[0] + " et " + dry[2] + " positions abritées au lieu de 500");
				helper.assertTrue(dry[1] == 0 && dry[3] == 0, "loin de tout vaisseau : " + dry[1] + " et " + dry[3] + " positions abritées au lieu de 0");
				// Diagnostic : vaisseaux du niveau et entrées de l'index vues par les positions « loin » avant le test des boîtes.
				ShipManager manager = ShipManager.get(level);
				List<ShipEntity> entries = new ArrayList<>();
				long indexEntries = 0;
				for (BlockPos pos : far) {
					entries.clear();
					manager.collectNear(pos.getX(), pos.getZ(), pos.getX() + 1.0, pos.getZ() + 1.0, entries);
					indexEntries += entries.size();
				}
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipWeatherTest] coût : %d vaisseau(x) dans le niveau, %d entrées de l'index "
					+ "pour les 1 000 positions loin", manager.size(), indexEntries));
				mark[0] = System.nanoTime();
			}));
		for (int index = 0; index < SERIES; index++) {
			int number = index + 1;
			sequence = sequence.thenIdle(SERIES_GAP)
				.thenWaitUntil(() -> awaitElapsed(helper, mark[0], SERIES_GAP_MS, "écart entre deux séries"))
				.thenExecute(() -> guarded(cleanup, () -> {
					if (number == 1) {
						spread[0] = System.nanoTime();
						spread[1] = helper.getTick();
					}
					fullRain(helper);
					// Rechauffe brève (caches refroidis par l'écart), puis TRIALS essais de chaque grandeur.
					rebuilds(helper, ship.getStorage(), SERIES_WARMUP_REBUILDS, null);
					updates(helper, copy, updated, roof, roofState, SERIES_WARMUP_UPDATES, null, null, null);
					for (int pass = 0; pass < SERIES_WARMUP; pass++) {
						modQueries(level, around, dry, 0);
						modQueries(level, far, dry, 1);
						queries(level, around, dry, 2);
						queries(level, far, dry, 3);
					}
					List<Long> rebuild = new ArrayList<>();
					List<Long> removal = new ArrayList<>();
					List<Long> placement = new ArrayList<>();
					List<Long> bounds = new ArrayList<>();
					rebuilds(helper, ship.getStorage(), TRIALS, rebuild);
					updates(helper, copy, updated, roof, roofState, 2 * TRIALS, removal, placement, bounds);
					List<Long> aroundNanos = new ArrayList<>();
					List<Long> farNanos = new ArrayList<>();
					List<Long> aroundTotal = new ArrayList<>();
					List<Long> farTotal = new ArrayList<>();
					long farCasts = 0;
					long farCandidates = 0;
					for (int trial = 0; trial < TRIALS; trial++) {
						aroundNanos.add(modQueries(level, around, dry, 0));
						long casts = ShipRainShelter.casts(false);
						long candidates = ShipRainShelter.candidates(false);
						farNanos.add(modQueries(level, far, dry, 1));
						farCasts += ShipRainShelter.casts(false) - casts;
						farCandidates += ShipRainShelter.candidates(false) - candidates;
						aroundTotal.add(queries(level, around, dry, 2));
						farTotal.add(queries(level, far, dry, 3));
					}
					helper.assertTrue(farCasts == 0 && farCandidates == 0, "série " + number + ", passes loin : " + farCasts + " rayons et "
						+ farCandidates + " candidats au lieu de 0");
					helper.assertTrue(dry[0] == 500 && dry[1] == 0, "série " + number + " : " + dry[0] + " positions abritées autour, " + dry[1] + " loin");
					helper.assertTrue(updated.rebuilds() == 1, "série " + number + " : la mise à jour d'un bloc a refait toute la carte");
					List<List<Long>> measured = List.of(rebuild, removal, placement, aroundNanos, farNanos, aroundTotal, farTotal);
					for (int i = 0; i < measured.size(); i++) {
						measured.get(i).forEach(series.get(i)::add);
					}
					bounds.forEach(boundsSeries::add);
					mark[0] = System.nanoTime();
				}));
		}
		sequence.thenExecute(() -> {
			if (released[0]) {
				// La dernière série vient d'échouer (la séquence passe quand même ici) : lots incomplets, l'échec est déjà relevé.
				return;
			}
			try {
				double[] ms = new double[series.size()];
				for (int i = 0; i < ms.length; i++) {
					ms[i] = series.get(i).cost() / 1.0e6;
				}
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipWeatherTest] coût (%d séries de %d essais) : carte de 5 000 blocs "
					+ "%.3f ms, un bloc retiré %.4f ms, reposé %.4f ms (bornes du stockage relues avant : %.4f ms) ; mod pour 1 000 requêtes : autour "
					+ "%.3f ms, loin %.3f ms ; 1 000 isRainingAt, vanilla compris : autour %.3f ms, loin %.3f ms ; médianes des séries en µs : carte %s, "
					+ "bloc retiré %s, bloc reposé %s, autour %s, loin %s, vanilla autour %s, vanilla loin %s ; étalées sur %d ms et %d ticks", SERIES,
					TRIALS, ms[0], ms[1], ms[2], boundsSeries.cost() / 1.0e6, ms[3], ms[4], ms[5], ms[6], series.get(0).medians(),
					series.get(1).medians(), series.get(2).medians(), series.get(3).medians(), series.get(4).medians(), series.get(5).medians(),
					series.get(6).medians(), (mark[0] - spread[0]) / 1_000_000L, helper.getTick() - spread[1]));
				helper.assertTrue(ms[0] <= REBUILD_MS, "carte de 5 000 blocs : " + ms[0] + " ms (médianes des séries en µs : " + series.get(0).medians() + ")");
				helper.assertTrue(ms[1] <= UPDATE_MS, "mise à jour d'un bloc retiré : " + ms[1] + " ms (médianes des séries en µs : "
					+ series.get(1).medians() + ")");
				helper.assertTrue(ms[2] <= UPDATE_MS, "mise à jour d'un bloc reposé : " + ms[2] + " ms (médianes des séries en µs : "
					+ series.get(2).medians() + ")");
				helper.assertTrue(ms[3] <= AROUND_MS, "1 000 requêtes autour du vaisseau : " + ms[3] + " ms (médianes des séries en µs : "
					+ series.get(3).medians() + ")");
				helper.assertTrue(ms[4] <= FAR_MS, "1 000 requêtes loin de tout vaisseau : " + ms[4] + " ms (médianes des séries en µs : "
					+ series.get(4).medians() + ")");
			} finally {
				cleanup.run();
			}
		}).thenSucceed();
	}

	/**
	 * {@code count} cartes refaites de zéro pour {@code storage} (axe vertical, celui des vaisseaux droits), chacune vérifiée (une
	 * reconstruction, aucune mise à jour) ; nanosecondes de chacune ajoutées à {@code nanos} si non null.
	 */
	private static void rebuilds(GameTestHelper helper, ShipBlockStorage storage, int count, @Nullable List<Long> nanos) {
		for (int trial = 0; trial < count; trial++) {
			ShipRainColumns columns = new ShipRainColumns();
			long start = System.nanoTime();
			columns.sync(storage);
			columns.ensureAxis(1);
			long elapsed = System.nanoTime() - start;
			if (nanos != null) {
				nanos.add(elapsed);
			}
			helper.assertTrue(columns.rebuilds() == 1 && columns.incrementalUpdates() == 0,
				"carte neuve : " + columns.rebuilds() + " reconstructions, " + columns.incrementalUpdates() + " mises à jour");
		}
	}

	/**
	 * {@code count} mises à jour de {@code columns} par le journal de {@code copy} : le bloc {@code roof} retiré puis reposé, en
	 * alternance, chacune vérifiée (une mise à jour, aucune reconstruction). Les bornes du stockage, qu'un bloc retiré ou posé oblige
	 * à relire en entier, sont relues avant la mesure : le vaisseau les relit lui-même au changement suivant de sa boîte monde
	 * ({@code ShipEntity#getWorldBounds}), mixin ou non. Nanosecondes de chaque mise à jour ajoutées à {@code removal} (bloc retiré, sa
	 * colonne est relue) ou {@code placement} (bloc reposé), et de chaque relecture des bornes à {@code bounds}, si non null ;
	 * {@code count} pair : autant de retraits que de poses.
	 */
	private static void updates(GameTestHelper helper, ShipBlockStorage copy, ShipRainColumns columns, BlockPos roof, BlockState roofState,
		int count, @Nullable List<Long> removal, @Nullable List<Long> placement, @Nullable List<Long> bounds) {
		long rebuildsBefore = columns.rebuilds();
		long incrementalBefore = columns.incrementalUpdates();
		for (int trial = 0; trial < count; trial++) {
			boolean placed = copy.getBlockState(roof).isAir();
			copy.setBlockState(roof, placed ? roofState : Blocks.AIR.defaultBlockState());
			long boundsStart = System.nanoTime();
			copy.bounds();
			long start = System.nanoTime();
			columns.sync(copy);
			long elapsed = System.nanoTime() - start;
			if (removal != null && placement != null && bounds != null) {
				(placed ? placement : removal).add(elapsed);
				bounds.add(start - boundsStart);
			}
		}
		helper.assertTrue(columns.rebuilds() == rebuildsBefore, "la mise à jour d'un bloc a refait toute la carte");
		helper.assertTrue(columns.incrementalUpdates() - incrementalBefore == count,
			"mises à jour par le journal : " + (columns.incrementalUpdates() - incrementalBefore) + " au lieu de " + count);
	}

	/**
	 * Pour {@code thenWaitUntil} : réussit une fois {@code ms} millisecondes écoulées depuis {@code since} ({@code nanoTime}) ;
	 * sinon le tick dort jusqu'à 1 ms puis échoue (on attend encore). Voir {@link #SETTLE_MS}.
	 */
	private static void awaitElapsed(GameTestHelper helper, long since, long ms, String what) {
		long left = ms * 1_000_000L - (System.nanoTime() - since);
		if (left > 0L) {
			LockSupport.parkNanos(Math.min(left, 1_000_000L));
		}
		helper.assertTrue(System.nanoTime() - since >= ms * 1_000_000L, what);
	}

	/** Exécute une étape ; si elle échoue, rend le vaisseau et les chunks avant de laisser passer l'échec. */
	private static void guarded(Runnable cleanup, Runnable step) {
		try {
			step.run();
		} catch (RuntimeException | Error failure) {
			cleanup.run();
			throw failure;
		}
	}
}
