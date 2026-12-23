package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.AbstractWeaponBlockEntity;
import com.spacecraft.combat.BlastJobs;
import com.spacecraft.combat.CrashBlasts;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.VanillaBlockDamage;
import com.spacecraft.combat.WeaponSettings;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ChunkConstructionStore;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.CrashEffects;
import com.spacecraft.grid.construction.GridDamage;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.CrashInjuries;
import com.spacecraft.ship.collision.ShipImpact;
import com.spacecraft.ship.collision.ShipImpactListener;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.interact.ShipBlockGetter;
import com.spacecraft.ship.physics.RigidBodyState;
import com.spacecraft.ship.physics.ShipForceProvider;
import com.spacecraft.ship.physics.ShipForces;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.orbit.ShipTransfer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Dégâts de collision v2 (COLLISION_DAMAGE.md) : paliers de vitesse d'un petit vaisseau (3 × 3 × 3 armures légères, 27 blocs,
 * 13,5 t) et d'un grand (6 × 8 × 6, 288 blocs, 144 t) lâchés à plat sur de la pierre, gravité coupée pour maîtriser la vitesse ;
 * propagation au travers d'une coque et nez en armure lourde ; éperonnage entre vaisseaux ; occupant assis ; atterrissage doux
 * et vaisseau posé ; coût d'un crash du grand vaisseau à 100 m/s ; propagation répartie sur plusieurs ticks (lot
 * {@code crash_budget}) ; blocs volatils (lot {@code crash_blasts}). Les autres tests à gravité coupée forment le lot
 * {@code crash_damage}. Chaque palier journalise son bilan ({@code [Crash]}). Coques en blocs vanilla (chantier vanilla-armor) : elles
 * cèdent comme une armure un peu plus légère, la bedrock transmet le choc, le contenu des conteneurs est toujours lâché et le butin
 * des blocs à 30 %.
 *
 * <p>Les morceaux d'un vaisseau scindé par le choc sont comptés avec lui (tous les vaisseaux de la zone de test).
 */
public class CollisionDamageGameTests {
	/** Lot seul, gravité des vaisseaux coupée (objets récupérés des épaves : voir {@code SettingEnvironment}). */
	private static final String NO_GRAVITY = "spacecraft-test:crash_damage";
	private static final String CRASH_BLASTS = "spacecraft-test:crash_blasts";
	private static final String CRASH_BUDGET = "spacecraft-test:crash_budget";
	private static final String CRASH_RULES = "spacecraft-test:crash_rules";
	private static final String CRASH_PVP_OFF = "spacecraft-test:crash_pvp_off";
	private static final String CRASH_CHAIN = "spacecraft-test:crash_chain";
	private static final BlockPos SMALL_ORIGIN = new BlockPos(2, 3, 2);
	/**
	 * Grand vaisseau 6 × 8 × 6 au centre de la zone large ({@link TopologyTests#WIDE}) : son épave tourne après le choc, et ses coins
	 * (demi-diagonale 4,2 blocs) balayaient les murs de barrières de la zone de 8.
	 */
	private static final BlockPos LARGE_ORIGIN = new BlockPos(5, 10, 5);
	private static final String WIDE = TopologyTests.WIDE;

	/**
	 * Bilan d'un crash : blocs au départ, détruits, abîmés (entrée de construction), intégrité minimale restante (fraction),
	 * énergie rapportée et {@code ½·m·v²} (J), blocs vanilla usés.
	 */
	record Outcome(int blocks, int destroyed, int damaged, double minIntegrity, double energy, double kinetic, int worn) {
	}

	// --- Outils ---------------------------------------------------------------------------------

	private static void fill(GameTestHelper helper, int x0, int y0, int z0, int x1, int y1, int z1, Block block) {
		for (BlockPos pos : BlockPos.betweenClosed(x0, y0, z0, x1, y1, z1)) {
			helper.setBlock(pos, block);
		}
	}

	/** Sol de pierre en y = 0 sur toute l'emprise de la zone (8 × 8 ou 16 × 16). */
	private static void ground(GameTestHelper helper) {
		AABB zone = helper.getRelativeBounds();
		fill(helper, 0, 0, 0, (int) Math.round(zone.getXsize()) - 1, 0, (int) Math.round(zone.getZsize()) - 1, Blocks.STONE);
	}

	private static ShipBlockStorage box(int sx, int sy, int sz, Block block) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, sx - 1, sy - 1, sz - 1)) {
			storage.setBlockState(pos.immutable(), block.defaultBlockState());
		}
		return storage;
	}

	private static ShipEntity spawn(GameTestHelper helper, ShipBlockStorage storage, BlockPos origin) {
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, helper.absolutePos(origin));
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "ajout du vaisseau");
		return ship;
	}

	/** Vaisseaux de la zone de test (le vaisseau et ses morceaux), jusqu'à 24 blocs au-dessus. */
	private static List<ShipEntity> pieces(GameTestHelper helper) {
		AABB zone = helper.getBounds().inflate(0.0, 24.0, 0.0);
		return List.copyOf(ShipManager.get(helper.getLevel()).intersecting(zone));
	}

	private static Outcome outcome(GameTestHelper helper, int blocks, double energy, double kinetic) {
		int[] counts = new int[3];
		double[] minIntegrity = {1.0};
		for (ShipEntity piece : pieces(helper)) {
			counts[2] += piece.getStorage().vanillaWearCount();
			piece.getStorage().forEachBlock((x, y, z, state) -> {
				counts[0]++;
				ConstructionState entry = piece.getConstructionState(new BlockPos(x, y, z));
				if (entry != null) {
					counts[1]++;
					minIntegrity[0] = Math.min(minIntegrity[0], entry.integrity() / maxIntegrity(state));
				}
			});
		}
		return new Outcome(blocks, blocks - counts[0], counts[1], minIntegrity[0], energy, kinetic, counts[2]);
	}

	private static double maxIntegrity(BlockState state) {
		ConstructionDefinition def = ConstructionDefinitions.get(state);
		return def == null ? 1.0 : def.maxIntegrity();
	}

	/**
	 * Retire les vaisseaux de la zone, et d'abord les objets lâchés par les blocs détruits : posés sur l'épave, ils y sont
	 * embarqués, et retirer le vaisseau sous eux compterait des débarquements que lisent d'autres tests du lot.
	 */
	private static void discardAll(GameTestHelper helper) {
		AABB zone = helper.getBounds().inflate(0.0, 24.0, 0.0);
		for (ItemEntity item : helper.getLevel().getEntitiesOfClass(ItemEntity.class, zone)) {
			item.discard();
		}
		for (ShipEntity piece : pieces(helper)) {
			piece.discard();
		}
	}

	private static String uniqueName(String prefix) {
		return prefix + "-" + UUID.randomUUID().toString().substring(0, 6);
	}

	/**
	 * Lâche à plat, sur un sol de pierre, un pavé d'armure légère {@code sx × sy × sz} à {@code speed} m/s ; après 30 ticks,
	 * journalise le bilan et le passe à {@code check}. L'énergie rapportée aux écouteurs de chocs est relevée (formule de
	 * {@link GridDamage}) pour la comparer à {@code ½·m·v²}.
	 */
	private static void crash(GameTestHelper helper, String label, int sx, int sy, int sz, BlockPos origin, double speed, Consumer<Outcome> check) {
		crash(helper, label, ModBlocks.LIGHT_ARMOR_BLOCK, sx, sy, sz, origin, speed, check);
	}

	/** Même crash, pavé du bloc {@code block}. */
	private static void crash(GameTestHelper helper, String label, Block block, int sx, int sy, int sz, BlockPos origin, double speed,
		Consumer<Outcome> check) {
		ground(helper);
		ShipEntity ship = spawn(helper, box(sx, sy, sz, block), origin);
		int blocks = sx * sy * sz;
		double kinetic = 0.5 * ship.getMass() * speed * speed;
		double[] energy = {0.0};
		ShipImpactListener listener = (target, impacts) -> {
			if (target == ship) {
				double impulse = 0.0;
				double reference = 0.0;
				for (ShipImpact impact : impacts) {
					impulse += impact.impulse();
					reference = Math.max(reference, impact.approachSpeed());
				}
				energy[0] += GridDamage.dissipatedEnergy(impulse, reference, ConstructionSettings.impactSafeSpeed);
			}
		};
		ShipImpactListener.register(listener);
		ship.setVelocity(new Vector3d(0.0, -speed, 0.0));
		helper.runAfterDelay(30, () -> {
			ShipImpactListener.LISTENERS.remove(listener);
			Outcome result = outcome(helper, blocks, energy[0], kinetic);
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Crash] %s à %.0f m/s : %d/%d blocs détruits, %d abîmés, %d usés, intégrité min %.0f %%, "
					+ "E = %.3g J (%.0f %% de ½mv²)", label, speed, result.destroyed(), blocks, result.damaged(), result.worn(), 100.0 * result.minIntegrity(),
				result.energy(), kinetic > 0.0 ? 100.0 * result.energy() / kinetic : 0.0));
			try {
				check.accept(result);
			} finally {
				discardAll(helper);
			}
			helper.succeed();
		});
	}

	private static void small(GameTestHelper helper, double speed, Consumer<Outcome> check) {
		crash(helper, "petit vaisseau", 3, 3, 3, SMALL_ORIGIN, speed, check);
	}

	private static void large(GameTestHelper helper, double speed, Consumer<Outcome> check) {
		crash(helper, "grand vaisseau", 6, 8, 6, LARGE_ORIGIN, speed, check);
	}

	// --- Paliers : petit vaisseau ---------------------------------------------------------------

	/** 5 m/s (vitesse sûre) : aucun dégât. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 60)
	public void smallAt5IsUnharmed(GameTestHelper helper) {
		small(helper, 5.0, r -> {
			helper.assertValueEqual(r.destroyed(), 0, "blocs détruits");
			helper.assertValueEqual(r.damaged(), 0, "blocs abîmés");
		});
	}

	/** 10 m/s : éraflures sur les blocs de contact, rien de détruit. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 60)
	public void smallAt10Scratches(GameTestHelper helper) {
		small(helper, 10.0, r -> {
			helper.assertValueEqual(r.destroyed(), 0, "blocs détruits");
			helper.assertTrue(r.damaged() > 0 && r.damaged() <= 9, "blocs de contact abîmés : " + r.damaged());
			helper.assertTrue(r.minIntegrity() > 0.85, "éraflure seulement : " + r.minIntegrity());
		});
	}

	/** 20 m/s : éraflures marquées sur les blocs de contact, rien de détruit. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 60)
	public void smallAt20DentsTheContactLayer(GameTestHelper helper) {
		small(helper, 20.0, r -> {
			helper.assertValueEqual(r.destroyed(), 0, "blocs détruits");
			helper.assertTrue(r.damaged() > 0 && r.minIntegrity() < 0.9 && r.minIntegrity() > 0.4, "abîmés " + r.damaged() + ", intégrité "
				+ r.minIntegrity());
		});
	}

	/** 40 m/s : la couche de contact est détruite, la couche suivante abîmée. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 60)
	public void smallAt40LosesTheContactLayer(GameTestHelper helper) {
		small(helper, 40.0, r -> {
			helper.assertTrue(r.destroyed() >= 9 && r.destroyed() <= 18, "couche de contact détruite : " + r.destroyed());
			helper.assertTrue(r.damaged() > 0, "pénétration au-delà de la couche de contact");
		});
	}

	/** 70 m/s : la plus grande partie du petit vaisseau est détruite. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 60)
	public void smallAt70IsMostlyDestroyed(GameTestHelper helper) {
		small(helper, 70.0, r -> helper.assertTrue(r.destroyed() >= 14, "plus de la moitié détruite : " + r.destroyed()));
	}

	/** 100 m/s (chute depuis l'arrivée d'une descente) : le petit vaisseau est pulvérisé. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 60)
	public void smallAt100IsPulverized(GameTestHelper helper) {
		small(helper, 100.0, r -> helper.assertTrue(r.destroyed() >= 24, "pulvérisé : " + r.destroyed() + "/27"));
	}

	// --- Paliers : grand vaisseau ---------------------------------------------------------------

	/** 10 m/s : éraflures sur la face de contact. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void largeAt10Scratches(GameTestHelper helper) {
		large(helper, 10.0, r -> {
			helper.assertValueEqual(r.destroyed(), 0, "blocs détruits");
			helper.assertTrue(r.damaged() > 0 && r.damaged() <= 36, "face de contact abîmée : " + r.damaged());
			helper.assertTrue(r.minIntegrity() > 0.6, "éraflure : " + r.minIntegrity());
		});
	}

	/** 20 m/s : face de contact très abîmée, pas encore détruite. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void largeAt20DentsTheContactLayer(GameTestHelper helper) {
		large(helper, 20.0, r -> {
			helper.assertValueEqual(r.destroyed(), 0, "blocs détruits");
			helper.assertTrue(r.damaged() > 0 && r.damaged() <= 36, "face de contact abîmée : " + r.damaged());
		});
	}

	/** 40 m/s : couche de contact détruite et 1 à 3 couches de pénétration. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void largeAt40Penetrates(GameTestHelper helper) {
		large(helper, 40.0, r -> helper.assertTrue(r.destroyed() >= 36 && r.destroyed() <= 144,
			"couche de contact et 1 à 3 couches : " + r.destroyed()));
	}

	/** 70 m/s : une large zone d'impact, pas tout le vaisseau. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void largeAt70LosesALargeImpactZone(GameTestHelper helper) {
		large(helper, 70.0, r -> helper.assertTrue(r.destroyed() >= 100 && r.destroyed() <= 250, "large zone d'impact : " + r.destroyed()));
	}

	/** 100 m/s : la plus grande partie du grand vaisseau est détruite, le haut subsiste. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void largeAt100IsWrecked(GameTestHelper helper) {
		large(helper, 100.0, r -> helper.assertTrue(r.destroyed() >= 150 && r.destroyed() <= 280, "épave : " + r.destroyed()));
	}

	// --- Propagation ----------------------------------------------------------------------------

	/**
	 * Deux piliers 2 × 10 × 2 lâchés à 50 m/s, l'un tout en armure légère, l'autre avec une couche d'armure lourde au contact :
	 * le surplus traverse le pilier léger couche par couche puis s'arrête (le haut reste intact) ; derrière le nez lourd,
	 * moins d'armures légères sont détruites.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void surplusCrossesTheHullAndStops(GameTestHelper helper) {
		ground(helper);
		// Zone large, piliers au centre : en basculant après le choc, le pilier lourd s'appuyait sur le mur de barrières x = 8.
		ShipEntity light = spawn(helper, box(2, 10, 2, ModBlocks.LIGHT_ARMOR_BLOCK), new BlockPos(5, 3, 7));
		ShipBlockStorage noseStorage = box(2, 10, 2, ModBlocks.LIGHT_ARMOR_BLOCK);
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 1, 0, 1)) {
			noseStorage.setBlockState(pos.immutable(), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
		}
		ShipEntity heavy = spawn(helper, noseStorage, new BlockPos(9, 3, 7));
		light.setVelocity(new Vector3d(0.0, -50.0, 0.0));
		heavy.setVelocity(new Vector3d(0.0, -50.0, 0.0));
		// Bilan au tick 10, crash et propagation finis : ensuite les piliers basculent, et le haut du lourd (8 blocs) atteignait le mur
		// de barrières de la zone (à 4,85 m/s au tick ≈ 25), même dans la zone large.
		helper.runAfterDelay(10, () -> {
			helper.assertTrue(!GridDamage.hasPendingCrash(light) && !GridDamage.hasPendingCrash(heavy), "propagation des crashs terminée");
			int[] lightLayers = layers(light);
			int[] heavyLayers = layers(heavy);
			int lightLost = 0;
			int heavyLightLost = 0;
			for (int y = 0; y < 10; y++) {
				lightLost += 4 - lightLayers[y];
				if (y > 0) {
					heavyLightLost += 4 - heavyLayers[y];
				}
			}
			SpaceCraft.LOGGER.info("[Crash] piliers à 50 m/s : léger {} blocs perdus (couches {}), nez lourd : {} armures légères perdues derrière "
				+ "(couches {})", lightLost, Arrays.toString(lightLayers), heavyLightLost, Arrays.toString(heavyLayers));
			helper.assertTrue(lightLayers[0] == 0 && lightLayers[1] == 0, "les deux premières couches du pilier léger sont détruites");
			for (int y = 6; y < 10; y++) {
				helper.assertValueEqual(lightLayers[y], 4, "couche " + y + " intacte (énergie épuisée)");
				for (BlockPos pos : BlockPos.betweenClosed(0, y, 0, 1, y, 1)) {
					helper.assertTrue(light.getConstructionState(pos) == null, "couche " + y + " sans dégât");
				}
			}
			helper.assertTrue(heavyLightLost < lightLost - 1, "le nez lourd protège : " + heavyLightLost + " contre " + lightLost);
			discardAll(helper);
			helper.succeed();
		});
	}

	/** Blocs restants par couche locale y (pilier 2 × 10 × 2). */
	private static int[] layers(ShipEntity ship) {
		int[] counts = new int[10];
		ship.getStorage().forEachBlock((x, y, z, state) -> {
			if (y >= 0 && y < 10) {
				counts[y]++;
			}
		});
		return counts;
	}

	// --- Chocs entre vaisseaux ------------------------------------------------------------------

	/**
	 * Éperonnage frontal à 100 m/s de vitesse relative (deux pavés 3 × 3 × 3 à ±50 m/s) : chacun perd sa face avant, aucun
	 * n'est entièrement détruit ; l'effet d'explosion est joué.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 60)
	public void rammingWrecksBothShips(GameTestHelper helper) {
		ShipEntity a = spawn(helper, box(3, 3, 3, ModBlocks.LIGHT_ARMOR_BLOCK), new BlockPos(0, 12, 2));
		ShipEntity b = spawn(helper, box(3, 3, 3, ModBlocks.LIGHT_ARMOR_BLOCK), new BlockPos(5, 12, 2));
		long effects = CrashEffects.played();
		a.setVelocity(new Vector3d(50.0, 0.0, 0.0));
		b.setVelocity(new Vector3d(-50.0, 0.0, 0.0));
		helper.runAfterDelay(20, () -> {
			int lostA = 27 - a.getStorage().blockCount();
			int lostB = 27 - b.getStorage().blockCount();
			SpaceCraft.LOGGER.info("[Crash] éperonnage à 100 m/s relatifs : A perd {} blocs, B {}", lostA, lostB);
			helper.assertTrue(lostA >= 5 && lostB >= 5, "les deux vaisseaux perdent leur face avant : A " + lostA + ", B " + lostB);
			helper.assertTrue(lostA < 27 && lostB < 27, "aucun n'est entièrement détruit");
			helper.assertTrue(CrashEffects.played() > effects, "effet d'explosion joué");
			discardAll(helper);
			helper.succeed();
		});
	}

	// --- Occupants ------------------------------------------------------------------------------

	/** Occupant assis (survie) dans un pavé 3 × 3 × 3 lâché à {@code speed} m/s ; {@code check} le reçoit après le choc. */
	private static void seatedCrash(GameTestHelper helper, double speed, Consumer<ServerPlayer> check) {
		ground(helper);
		ShipBlockStorage storage = box(3, 3, 3, ModBlocks.LIGHT_ARMOR_BLOCK);
		BlockPos cockpit = new BlockPos(1, 1, 1);
		// Poste de 6 cases noyé dans le pavé : il remplace le centre et les 5 armures de son nez, son pare-brise, sa verrière et sa
		// masse arrière.
		Cockpits.replace(storage, cockpit, Direction.NORTH);
		ShipEntity ship = spawn(helper, storage, SMALL_ORIGIN);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("crash"));
		helper.assertTrue(ship.trySeat(player, cockpit) == InteractionResult.SUCCESS, "le joueur doit s'asseoir");
		ship.setVelocity(new Vector3d(0.0, -speed, 0.0));
		helper.runAfterDelay(20, () -> {
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Crash] occupant assis à %.0f m/s : %.1f points de vie, mort %s", speed, player.getHealth(),
				player.isDeadOrDying()));
			try {
				check.accept(player);
			} finally {
				ConstructionTests.remove(helper, player);
				discardAll(helper);
			}
			helper.succeed();
		});
	}

	/** 8 m/s : l'occupant est indemne. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 60)
	public void seatedPlayerSurvivesAGentleBump(GameTestHelper helper) {
		seatedCrash(helper, 8.0, player -> helper.assertTrue(player.getHealth() >= player.getMaxHealth(), "indemne : " + player.getHealth()));
	}

	/** 18 m/s : blessé (quelques points de vie), vivant. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 60)
	public void seatedPlayerIsHurtByAHardLanding(GameTestHelper helper) {
		seatedCrash(helper, 18.0, player -> helper.assertTrue(!player.isDeadOrDying() && player.getHealth() < player.getMaxHealth() - 1.0F
			&& player.getHealth() > 8.0F, "blessé mais vivant : " + player.getHealth()));
	}

	/** 100 m/s : tué. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 60)
	public void seatedPlayerDiesInA100Crash(GameTestHelper helper) {
		seatedCrash(helper, 100.0, player -> helper.assertTrue(player.isDeadOrDying(), "tué : " + player.getHealth()));
	}

	// --- Sécurité ---------------------------------------------------------------------------------

	/** Grand vaisseau posé à la vitesse sûre (5 m/s) : aucun dégât. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 60)
	public void largeLandingAtSafeSpeedDoesNoDamage(GameTestHelper helper) {
		large(helper, 5.0, r -> {
			helper.assertValueEqual(r.destroyed(), 0, "blocs détruits");
			helper.assertValueEqual(r.damaged(), 0, "blocs abîmés");
		});
	}

	/**
	 * Vaisseau posé doucement, gravité active : il se pose et reste au sol sans le moindre dégât (contacts de repos jamais
	 * comptés comme chocs).
	 */
	@GameTest(skyAccess = true, maxTicks = 160)
	public void restingShipNeverWearsOut(GameTestHelper helper) {
		ground(helper);
		ShipEntity ship = spawn(helper, box(6, 3, 6, ModBlocks.LIGHT_ARMOR_BLOCK), new BlockPos(1, 1, 1));
		ship.setVelocity(new Vector3d(0.0, -0.1, 0.0));
		helper.runAfterDelay(120, () -> {
			helper.assertValueEqual(ship.getStorage().constructionCount(), 0, "entrées de dégâts d'un vaisseau posé");
			ship.getStorage().forEachBlock((x, y, z, state) ->
				helper.assertValueEqual(BuildStage.of(state), BuildStage.COMPLETE, "palier d'un bloc posé"));
			helper.assertTrue(ship.getVelocity().length() < 0.05, "posé : " + ship.getVelocity().length());
			discardAll(helper);
			helper.succeed();
		});
	}

	// --- Coques en blocs vanilla (chantier vanilla-armor) -------------------------------------------

	/** Blocs détruits et blocs vanilla usés des vaisseaux de la zone dont le centre est du côté {@code west} (x relatif < 8) ou non. */
	private static int[] sideOutcome(GameTestHelper helper, int blocks, boolean west) {
		int[] result = {blocks, 0};
		double middle = helper.absoluteVec(new Vec3(8.0, 0.0, 0.0)).x;
		for (ShipEntity piece : pieces(helper)) {
			if ((piece.getX() < middle) == west) {
				result[0] -= piece.getStorage().blockCount();
				result[1] += piece.getStorage().vanillaWearCount();
			}
		}
		return result;
	}

	/**
	 * Coque en planches contre coque d'armure légère, même pavé 3 × 3 × 3 et même masse (13,5 t), lâchées côte à côte à 20 puis à
	 * 40 m/s : les planches (180 points à 5 kJ, 0,9 MJ par bloc) perdent au moins autant de blocs que l'armure (200 points) et plus
	 * d'un bloc y est usé ou détruit.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 120)
	public void vanillaHullYieldsLikeLighterArmor(GameTestHelper helper) {
		ground(helper);
		double[] speeds = {20.0, 40.0};
		int[] round = {0};
		ShipEntity[] ships = new ShipEntity[2];
		Runnable launch = () -> {
			ships[0] = spawn(helper, box(3, 3, 3, Blocks.OAK_PLANKS), new BlockPos(2, 3, 6));
			ships[1] = spawn(helper, box(3, 3, 3, ModBlocks.LIGHT_ARMOR_BLOCK), new BlockPos(11, 3, 6));
			helper.assertTrue(Math.abs(ships[0].getMass() - ships[1].getMass()) < 1.0, "même masse : " + ships[0].getMass() + " et "
				+ ships[1].getMass());
			for (ShipEntity ship : ships) {
				ship.setVelocity(new Vector3d(0.0, -speeds[round[0]], 0.0));
			}
		};
		Runnable measure = () -> {
			int[] planks = sideOutcome(helper, 27, true);
			int[] armor = sideOutcome(helper, 27, false);
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Crash] coque en planches contre armure légère à %.0f m/s : planches %d détruites, %d usées ; "
				+ "armure %d détruites", speeds[round[0]], planks[0], planks[1], armor[0]));
			try {
				helper.assertTrue(planks[0] >= armor[0], "planches : au moins autant de blocs détruits que l'armure (" + planks[0] + " contre "
					+ armor[0] + ")");
				helper.assertTrue(planks[0] + planks[1] > 1, "planches : plus d'un bloc usé ou détruit (" + planks[0] + " + " + planks[1] + ")");
			} finally {
				discardAll(helper);
			}
			round[0]++;
		};
		helper.startSequence()
			.thenExecute(launch)
			.thenExecuteAfter(30, measure)
			.thenExecuteAfter(2, launch)
			.thenExecuteAfter(30, measure)
			.thenSucceed();
	}

	/** Pavé de pierre (54 t) posé à 15 m/s : au moins un bloc usé ou détruit. Avant le chantier vanilla-armor, la pierre de bord était intacte. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 60)
	public void stoneShipNowWearsOnCrash(GameTestHelper helper) {
		crash(helper, "petit vaisseau en pierre", Blocks.STONE, 3, 3, 3, SMALL_ORIGIN, 15.0,
			r -> helper.assertTrue(r.worn() + r.destroyed() >= 1, "pierre usée ou détruite : " + r.worn() + " usés, " + r.destroyed() + " détruits"));
	}

	/**
	 * Bloc immunisé à bord : pavé de planches à fond de bedrock écrasé par en dessous (1 MJ, choc de synthèse) : la bedrock reste
	 * intacte et sans usure, elle transmet le choc aux planches de derrière, usées ou détruites.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 40)
	public void immuneVanillaBlocksStillTransmit(GameTestHelper helper) {
		ShipBlockStorage storage = box(3, 3, 3, Blocks.OAK_PLANKS);
		for (int x = 0; x < 3; x++) {
			for (int z = 0; z < 3; z++) {
				storage.setBlockState(new BlockPos(x, 0, z), Blocks.BEDROCK.defaultBlockState());
			}
		}
		ShipEntity ship = spawn(helper, storage, SMALL_ORIGIN);
		helper.runAfterDelay(2, () -> {
			try {
				helper.assertTrue(VanillaBlockDamage.shipResistance(Blocks.BEDROCK.defaultBlockState(), new ShipBlockGetter(ship.getStorage()),
					new BlockPos(1, 0, 1)) < 0.0F, "bedrock immunisée à bord");
				crushBottomCenter(helper, ship, 1.0e6);
				BlockPos nose = new BlockPos(1, 0, 1);
				BlockPos behind = new BlockPos(1, 1, 1);
				helper.assertTrue(ship.getBlockState(nose).is(Blocks.BEDROCK), "bedrock intacte");
				helper.assertValueEqual(ship.getVanillaWear(nose), 0.0F, "bedrock sans usure");
				helper.assertTrue(ship.getBlockState(behind).isAir() || ship.getVanillaWear(behind) > 0.0F, "planche derrière la bedrock usée ou détruite : "
					+ ship.getVanillaWear(behind));
			} finally {
				discardAll(helper);
			}
			helper.succeed();
		});
	}

	/** Dix piles différentes, cinq objets chacune. */
	private static final List<Item> STACKS = List.of(Items.COBBLESTONE, Items.DIRT, Items.IRON_INGOT, Items.GOLD_INGOT, Items.DIAMOND, Items.EMERALD,
		Items.COAL, Items.REDSTONE, Items.LAPIS_LAZULI, Items.QUARTZ);

	/**
	 * Pavé de planches avec un coffre plein de {@link #STACKS} au centre de sa face du dessous, écrasé par en dessous (2 MJ, choc de
	 * synthèse) ; {@code tileDrops} faux : règle {@code doTileDrops} fausse le temps de l'appel (synchrone : aucun autre test ne
	 * s'exécute entre-temps). Objets au sol comptés par {@code check}.
	 */
	private static void crushChest(GameTestHelper helper, boolean tileDrops, Consumer<AABB> check) {
		ServerLevel level = helper.getLevel();
		ShipBlockStorage storage = box(3, 3, 3, Blocks.OAK_PLANKS);
		BlockPos chestPos = new BlockPos(1, 0, 1);
		storage.setBlockState(chestPos, Blocks.CHEST.defaultBlockState());
		ShipEntity ship = spawn(helper, storage, SMALL_ORIGIN);
		helper.runAfterDelay(2, () -> {
			try {
				ChestBlockEntity chest = (ChestBlockEntity) ship.blockEntityAt(chestPos);
				for (int slot = 0; slot < STACKS.size(); slot++) {
					chest.setItem(slot, new ItemStack(STACKS.get(slot), 5));
				}
				ship.storeInertBlockEntity(chest);
				boolean drops = level.getGameRules().get(GameRules.BLOCK_DROPS);
				level.getGameRules().set(GameRules.BLOCK_DROPS, tileDrops, level.getServer());
				try {
					crushBottomCenter(helper, ship, 2.0e6);
				} finally {
					level.getGameRules().set(GameRules.BLOCK_DROPS, drops, level.getServer());
				}
				helper.assertTrue(ship.getBlockState(chestPos).isAir(), "coffre écrasé");
				check.accept(helper.getBounds().inflate(4.0, 24.0, 4.0));
			} finally {
				discardAll(helper);
			}
			helper.succeed();
		});
	}

	/**
	 * Coffre de bord écrasé par un choc : ses dix piles sont toutes lâchées (contenu à 100 %), le coffre lui-même au plus une fois
	 * (butin du bloc à 30 %, {@link ConstructionSettings#destroySalvageRatio}).
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 40)
	public void vanillaCrashDropsSalvageAndContents(GameTestHelper helper) {
		crushChest(helper, true, area -> {
			for (Item item : STACKS) {
				helper.assertValueEqual(TopologyTests.droppedItems(helper, area, item), 5, "pile lâchée : " + item);
			}
			helper.assertTrue(TopologyTests.droppedItems(helper, area, Items.CHEST) <= 1, "coffre lâché au plus une fois");
		});
	}

	/** Même choc, {@code doTileDrops} faux : le contenu du coffre est lâché quand même, ni coffre ni planche. */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 40)
	public void vanillaCrashWithoutTileDropsKeepsContents(GameTestHelper helper) {
		crushChest(helper, false, area -> {
			for (Item item : STACKS) {
				helper.assertValueEqual(TopologyTests.droppedItems(helper, area, item), 5, "pile lâchée sans doTileDrops : " + item);
			}
			helper.assertValueEqual(TopologyTests.droppedItems(helper, area, Items.CHEST), 0, "sans doTileDrops : pas de coffre");
			helper.assertValueEqual(TopologyTests.droppedItems(helper, area, Items.OAK_PLANKS), 0, "sans doTileDrops : pas de planche");
		});
	}

	// --- Coût -------------------------------------------------------------------------------------

	/**
	 * Coût (COLLISION_DAMAGE.md §2.4) : les chocs du crash du grand vaisseau à 100 m/s sont relevés puis rejoués sur deux
	 * répliques immobiles ({@link GridDamage#applyImpacts} : graines, propagation, destructions, récupération, effet) : la
	 * première avec le budget par tick ({@link ConstructionSettings#impactBlocksPerTick}, coût d'un tick), la seconde sans
	 * budget (crash entier en un appel). Durées journalisées, bornes larges contre les à-coups de la machine de test.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 80)
	public void largeCrashAt100CostIsBounded(GameTestHelper helper) {
		largeCrashCost(helper, ModBlocks.LIGHT_ARMOR_BLOCK, "grand vaisseau");
	}

	/**
	 * Même mesure de coût pour un grand vaisseau en planches (chantier vanilla-armor) : chaque bloc vanilla absorbe, cède et lâche son
	 * butin à 30 % dans le budget du choc ; mêmes bornes.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 80)
	public void largeVanillaCrashAt100CostIsBounded(GameTestHelper helper) {
		largeCrashCost(helper, Blocks.OAK_PLANKS, "grand vaisseau en planches");
	}

	private static void largeCrashCost(GameTestHelper helper, Block block, String label) {
		ground(helper);
		ShipEntity ship = spawn(helper, box(6, 8, 6, block), LARGE_ORIGIN);
		List<ShipImpact> recorded = new ArrayList<>();
		ShipImpactListener listener = (target, impacts) -> {
			if (target == ship) {
				// Rejoués sur les répliques : sans vaisseau désigné (le vaisseau qui les reçoit).
				for (ShipImpact impact : impacts) {
					recorded.add(new ShipImpact(impact.localPoint(), impact.worldPoint(), impact.normal(), impact.impulse(), impact.approachSpeed()));
				}
			}
		};
		ShipImpactListener.register(listener);
		ship.setVelocity(new Vector3d(0.0, -100.0, 0.0));
		helper.runAfterDelay(20, () -> {
			ShipImpactListener.LISTENERS.remove(listener);
			int realLost = 288 - ship.getStorage().blockCount();
			discardAll(helper);
			helper.assertTrue(!recorded.isEmpty(), "aucun choc relevé");
			// Répliques immobiles en l'air (aucun contact ; l'original est retiré) : mêmes positions locales que l'original.
			ShipEntity bounded = spawn(helper, box(6, 8, 6, block), LARGE_ORIGIN.above(2));
			long start = System.nanoTime();
			GridDamage.applyImpacts(helper.getLevel(), bounded, recorded);
			double tickMs = (System.nanoTime() - start) / 1.0e6;
			int boundedLost = 288 - bounded.getStorage().blockCount();
			discardAll(helper);
			ShipEntity whole = spawn(helper, box(6, 8, 6, block), LARGE_ORIGIN.above(2));
			int budget = ConstructionSettings.impactBlocksPerTick;
			double wholeMs;
			// Budget levé le temps d'un appel synchrone : aucun autre test ne s'exécute entre-temps (thread du serveur).
			ConstructionSettings.impactBlocksPerTick = Integer.MAX_VALUE;
			try {
				start = System.nanoTime();
				GridDamage.applyImpacts(helper.getLevel(), whole, recorded);
				wholeMs = (System.nanoTime() - start) / 1.0e6;
			} finally {
				ConstructionSettings.impactBlocksPerTick = budget;
			}
			int wholeLost = 288 - whole.getStorage().blockCount();
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Crash] coût du crash du %s à 100 m/s (%d chocs) : tick borné à %d blocs "
				+ "%.2f ms (%d détruits), crash entier %.2f ms (%d détruits ; crash réel : %d)", label, recorded.size(), budget, tickMs, boundedLost,
				wholeMs, wholeLost, realLost));
			discardAll(helper);
			helper.assertTrue(wholeLost >= 150, "crash entier rejoué : " + wholeLost + " blocs détruits");
			helper.assertTrue(tickMs < 60.0, "tick borné du crash en " + tickMs + " ms");
			helper.assertTrue(wholeMs < 150.0, "crash entier en " + wholeMs + " ms");
			helper.succeed();
		});
	}

	/**
	 * Budget réduit ({@value SettingEnvironment#CRASH_BUDGET} blocs par tick, lot {@code crash_budget}) : le crash du grand
	 * vaisseau à 70 m/s se propage sur plusieurs ticks (file de {@link GridDamage}), jusqu'au même ordre de dégâts qu'en un tick.
	 */
	@GameTest(environment = CRASH_BUDGET, structure = WIDE, skyAccess = true, maxTicks = 100)
	public void crashPropagationSpreadsOverSeveralTicks(GameTestHelper helper) {
		ground(helper);
		ShipEntity ship = spawn(helper, box(6, 8, 6, ModBlocks.LIGHT_ARMOR_BLOCK), LARGE_ORIGIN);
		ship.setVelocity(new Vector3d(0.0, -70.0, 0.0));
		int[] pendingTicks = {0};
		helper.onEachTick(() -> {
			if (GridDamage.hasPendingCrash(ship)) {
				pendingTicks[0]++;
			}
		});
		helper.runAfterDelay(60, () -> {
			int lost = 288 - ship.getStorage().blockCount();
			SpaceCraft.LOGGER.info("[Crash] budget de {} blocs par tick : crash à 70 m/s réparti sur {} ticks, {} blocs détruits",
				SettingEnvironment.CRASH_BUDGET, pendingTicks[0], lost);
			helper.assertTrue(pendingTicks[0] >= 3, "propagation répartie sur plusieurs ticks : " + pendingTicks[0]);
			helper.assertTrue(!GridDamage.hasPendingCrash(ship), "propagation terminée");
			helper.assertTrue(lost >= 100, "dégâts comparables au crash en un tick : " + lost);
			discardAll(helper);
			helper.succeed();
		});
	}

	// --- Blocs volatils (lot crash_blasts) --------------------------------------------------------

	/** Pavé 3 × 3 × 3 d'armure légère avec {@code volatileBlock} au centre de sa face du dessous (local (1, 0, 1)). */
	private static ShipEntity volatileShip(GameTestHelper helper, Block volatileBlock) {
		ShipBlockStorage storage = box(3, 3, 3, ModBlocks.LIGHT_ARMOR_BLOCK);
		storage.setBlockState(new BlockPos(1, 0, 1), volatileBlock.defaultBlockState());
		return spawn(helper, storage, SMALL_ORIGIN);
	}

	/** Choc synthétique d'énergie {@code energy} (J) sous le bloc local (1, 0, 1), de bas en haut. */
	private static void crushBottomCenter(GameTestHelper helper, ShipEntity ship, double energy) {
		double approach = 50.0;
		double impulse = 2.0 * energy / (approach - ConstructionSettings.impactSafeSpeed * ConstructionSettings.impactSafeSpeed / approach);
		Vec3 local = new Vec3(1.5, 0.0, 1.5);
		GridDamage.applyImpacts(helper.getLevel(), ship, List.of(new ShipImpact(local, ship.getTransform().toWorld(local), new Vec3(0.0, 1.0, 0.0),
			impulse, approach)));
	}

	private static Vec3 bottomCenter(ShipEntity ship) {
		return ship.getTransform().toWorld(new Vec3(1.5, 0.5, 1.5));
	}

	/**
	 * Réservoir d'hydrogène plein écrasé : il explose, le vaisseau entier y passe. L'explosion part en fin de tick, ses dégâts en
	 * tranches ({@link BlastJobs}) : le bilan attend que la file soit vide.
	 */
	@GameTest(environment = CRASH_BLASTS, skyAccess = true, maxTicks = 40)
	public void fullHydrogenTankExplodesWhenCrushed(GameTestHelper helper) {
		ShipEntity ship = volatileShip(helper, ModBlocks.HYDROGEN_TANK);
		Vec3[] center = new Vec3[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				GasTankBlockEntity tank = (GasTankBlockEntity) ship.blockEntityHost().get(new BlockPos(1, 0, 1));
				tank.setGasAmount(GasType.HYDROGEN, tank.capacity());
				center[0] = bottomCenter(ship);
				crushBottomCenter(helper, ship, 6.5e6);
			})
			.thenWaitUntil(() -> helper.assertTrue(BlastJobs.idle(helper.getLevel()), "explosion en cours"))
			.thenExecute(() -> {
				int lost = 27 - ship.getStorage().blockCount();
				SpaceCraft.LOGGER.info("[Crash] réservoir d'hydrogène plein écrasé : {} blocs détruits", lost);
				discardAll(helper);
				helper.assertTrue(CrashBlasts.recentCenterNear(center[0], 0.5) != null, "le réservoir plein doit exploser");
				helper.assertTrue(lost >= 20, "l'explosion détruit le vaisseau : " + lost + " blocs");
			})
			.thenSucceed();
	}

	/** Réservoir d'hydrogène vide écrasé : pas d'explosion (même une fois la file des explosions vidée), dégâts du choc seuls. */
	@GameTest(environment = CRASH_BLASTS, skyAccess = true, maxTicks = 40)
	public void emptyHydrogenTankDoesNotExplode(GameTestHelper helper) {
		ShipEntity ship = volatileShip(helper, ModBlocks.HYDROGEN_TANK);
		Vec3[] center = new Vec3[1];
		boolean[] tankGone = {false};
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				center[0] = bottomCenter(ship);
				crushBottomCenter(helper, ship, 6.5e6);
				tankGone[0] = ship.getBlockState(new BlockPos(1, 0, 1)).isAir();
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(BlastJobs.idle(helper.getLevel()), "explosion en cours"))
			.thenExecute(() -> {
				int lost = 27 - ship.getStorage().blockCount();
				discardAll(helper);
				helper.assertTrue(tankGone[0], "le réservoir écrasé est détruit");
				helper.assertTrue(CrashBlasts.recentCenterNear(center[0], 0.5) == null, "un réservoir vide n'explose pas");
				helper.assertTrue(lost <= 4, "dégâts du choc seuls : " + lost + " blocs");
			})
			.thenSucceed();
	}

	/** Lance-missiles chargé écrasé : ses missiles explosent, et ne sont pas lâchés en plus. */
	@GameTest(environment = CRASH_BLASTS, skyAccess = true, maxTicks = 40)
	public void loadedMissileLauncherExplodesWhenCrushed(GameTestHelper helper) {
		ShipEntity ship = volatileShip(helper, ModBlocks.MISSILE_LAUNCHER);
		helper.runAfterDelay(2, () -> {
			AbstractWeaponBlockEntity launcher = (AbstractWeaponBlockEntity) ship.blockEntityHost().get(new BlockPos(1, 0, 1));
			launcher.setItem(0, new ItemStack(ModItems.MISSILE, 2));
			helper.assertValueEqual(launcher.availableRounds(), 2, "missiles chargés");
			Vec3 center = bottomCenter(ship);
			crushBottomCenter(helper, ship, 4.5e6);
			int lost = 27 - ship.getStorage().blockCount();
			// Les missiles explosent : aucun n'est lâché en plus (pas de duplication).
			int missiles = 0;
			for (ItemEntity item : helper.getLevel().getEntitiesOfClass(ItemEntity.class, helper.getBounds().inflate(4.0, 24.0, 4.0))) {
				if (item.getItem().is(ModItems.MISSILE)) {
					missiles += item.getItem().getCount();
				}
			}
			discardAll(helper);
			helper.assertTrue(CrashBlasts.recentCenterNear(center, 0.5) != null, "le lance-missiles chargé doit exploser");
			helper.assertTrue(lost >= 15, "l'explosion abîme le vaisseau : " + lost + " blocs");
			helper.assertValueEqual(missiles, 0, "missiles lâchés par un lance-missiles qui a explosé");
			helper.succeed();
		});
	}

	/** Vrai crash à 100 m/s d'un vaisseau au réservoir d'hydrogène plein : le réservoir explose au point d'impact. */
	@GameTest(environment = CRASH_BLASTS, skyAccess = true, maxTicks = 60)
	public void crashAt100DetonatesAFullTank(GameTestHelper helper) {
		ground(helper);
		ShipEntity ship = volatileShip(helper, ModBlocks.HYDROGEN_TANK);
		helper.runAfterDelay(2, () -> {
			GasTankBlockEntity tank = (GasTankBlockEntity) ship.blockEntityHost().get(new BlockPos(1, 0, 1));
			tank.setGasAmount(GasType.HYDROGEN, tank.capacity());
			ship.setVelocity(new Vector3d(0.0, -100.0, 0.0));
		});
		helper.runAfterDelay(25, () -> {
			Vec3 impact = helper.absoluteVec(new Vec3(3.5, 1.5, 3.5));
			discardAll(helper);
			helper.assertTrue(CrashBlasts.recentCenterNear(impact, 2.5) != null, "le réservoir plein explose au crash");
			helper.succeed();
		});
	}

	// --- Revue : poussée continue, obstacles immobiles, rotation, éperonnage --------------------------------

	/** Poussée de test (émule des propulseurs) : force monde par vaisseau, borne d'accélération déclarée, tient éveillé. */
	private static final Map<ShipEntity, Vector3d> THRUST = new WeakHashMap<>();

	static {
		ShipForces.register(new ShipForceProvider() {
			@Override
			public void accumulate(ShipEntity ship, RigidBodyState state, Vector3d force, Vector3d torque, double dt) {
				Vector3d thrust = THRUST.get(ship);
				if (thrust != null) {
					force.add(thrust);
				}
			}

			@Override
			public boolean keepsAwake(ShipEntity ship) {
				return THRUST.containsKey(ship);
			}

			@Override
			public double maxLinearAcceleration(ShipEntity ship) {
				Vector3d thrust = THRUST.get(ship);
				return thrust == null || !(ship.getMass() > 0.0) ? 0.0 : thrust.length() / ship.getMass();
			}
		});
	}

	/** Pavé 3 × 1 × 3 d'armure légère surmonté d'un poste de pilotage en (1, 1, 1). */
	private static ShipBlockStorage seatShip() {
		ShipBlockStorage storage = box(3, 1, 3, ModBlocks.LIGHT_ARMOR_BLOCK);
		Cockpits.put(storage, new BlockPos(1, 1, 1), Direction.NORTH);
		return storage;
	}

	private static ServerPlayer seat(GameTestHelper helper, ShipEntity ship, String name) {
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName(name));
		helper.assertTrue(ship.trySeat(player, new BlockPos(1, 1, 1)) == InteractionResult.SUCCESS, name + " doit s'asseoir");
		return player;
	}

	/**
	 * Propulseurs à fond (200 m/s², soit 10 m/s par sous-pas) contre un obstacle pendant 100 ticks, pilote assis : ni dégât ni
	 * blessure (un appui poussé n'est jamais un choc, COLLISION_DAMAGE.md §2.1).
	 */
	private static void thrustAgainst(GameTestHelper helper, String label, Vector3d direction, ShipEntity ship, ShipEntity... others) {
		ServerPlayer pilot = seat(helper, ship, "push");
		THRUST.put(ship, new Vector3d(direction).normalize(200.0 * ship.getMass()));
		helper.runAfterDelay(100, () -> {
			THRUST.remove(ship);
			try {
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Crash] poussée de 200 m/s² contre %s pendant 100 ticks : %d entrée(s) de dégâts, %d bloc(s), "
					+ "pilote %.1f PV", label, ship.getStorage().constructionCount(), ship.getStorage().blockCount(), pilot.getHealth()));
				helper.assertValueEqual(ship.getStorage().constructionCount(), 0, "dégâts du vaisseau qui pousse");
				// 9 armures et les 6 cases du poste de pilotage (COCKPIT_L_DESIGN : 6 cases au lieu d'une).
				helper.assertValueEqual(ship.getStorage().blockCount(), 15, "blocs du vaisseau qui pousse");
				for (ShipEntity other : others) {
					helper.assertValueEqual(other.getStorage().constructionCount(), 0, "dégâts de l'obstacle poussé");
				}
				helper.assertTrue(pilot.getHealth() >= pilot.getMaxHealth(), "pilote blessé par une poussée : " + pilot.getHealth());
			} finally {
				ConstructionTests.remove(helper, pilot);
				discardAll(helper);
			}
			helper.succeed();
		});
	}

	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 140)
	public void thrustAgainstTheGroundDoesNoHarm(GameTestHelper helper) {
		ground(helper);
		thrustAgainst(helper, "le sol", new Vector3d(0.0, -1.0, 0.0), spawn(helper, seatShip(), new BlockPos(2, 1, 2)));
	}

	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 140)
	public void thrustAgainstAWallDoesNoHarm(GameTestHelper helper) {
		fill(helper, 6, 0, 0, 6, 7, 7, Blocks.STONE);
		thrustAgainst(helper, "un mur", new Vector3d(1.0, 0.0, 0.0), spawn(helper, seatShip(), new BlockPos(3, 3, 2)));
	}

	/** Contre une épave ancrée (obstacle de masse infinie : libre, elle partirait heurter les parois de la structure). */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 140)
	public void thrustAgainstAWreckDoesNoHarm(GameTestHelper helper) {
		ShipEntity wreck = spawn(helper, box(2, 3, 3, ModBlocks.LIGHT_ARMOR_BLOCK), new BlockPos(5, 3, 2));
		wreck.setAnchored(true);
		thrustAgainst(helper, "une épave", new Vector3d(1.0, 0.0, 0.0), spawn(helper, seatShip(), new BlockPos(2, 3, 2)), wreck);
	}

	/**
	 * Station ancrée légère (4,5 t) accostée à 3 m/s par un vaisseau lourd (89 t, avec propriétaire : ses règles permettent de
	 * blesser) : l'occupant assis de la station est indemne (obstacle de masse infinie : pas d'estimation par l'impulsion).
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 80)
	public void anchoredStationCrewSurvivesASlowHeavyBump(GameTestHelper helper) {
		ShipEntity station = spawn(helper, seatShip(), new BlockPos(4, 3, 2));
		station.setAnchored(true);
		ServerPlayer crew = seat(helper, station, "station");
		ShipEntity heavy = spawn(helper, box(3, 3, 3, ModBlocks.HEAVY_ARMOR_BLOCK), new BlockPos(0, 2, 2));
		heavy.setOwner(UUID.randomUUID(), "heavy-docker");
		heavy.setVelocity(new Vector3d(3.0, 0.0, 0.0));
		helper.runAfterDelay(40, () -> {
			try {
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Crash] station ancrée accostée à 3 m/s par 89 t : occupant %.1f PV", crew.getHealth()));
				helper.assertTrue(crew.getHealth() >= crew.getMaxHealth(), "occupant de la station blessé : " + crew.getHealth());
			} finally {
				ConstructionTests.remove(helper, crew);
				discardAll(helper);
			}
			helper.succeed();
		});
	}

	/** Accostage à 2 m/s entre deux vaisseaux occupés : les deux pilotes sont indemnes. */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 80)
	public void slowDockingBumpSparesBothCrews(GameTestHelper helper) {
		// Zone large : poussé par A, B allait toucher le mur de barrières x = 8 (et A partait contre le mur x = −1).
		ShipEntity a = spawn(helper, seatShip(), new BlockPos(4, 3, 6));
		ShipEntity b = spawn(helper, seatShip(), new BlockPos(8, 3, 6));
		ServerPlayer pilotA = seat(helper, a, "dockA");
		ServerPlayer pilotB = seat(helper, b, "dockB");
		a.setOwner(UUID.randomUUID(), "docker");
		a.setVelocity(new Vector3d(2.0, 0.0, 0.0));
		helper.runAfterDelay(40, () -> {
			try {
				helper.assertTrue(pilotA.getHealth() >= pilotA.getMaxHealth() && pilotB.getHealth() >= pilotB.getMaxHealth(),
					"pilotes blessés par un accostage à 2 m/s : " + pilotA.getHealth() + ", " + pilotB.getHealth());
				helper.assertValueEqual(a.getStorage().constructionCount() + b.getStorage().constructionCount(), 0, "dégâts d'un accostage à 2 m/s");
			} finally {
				ConstructionTests.remove(helper, pilotA);
				ConstructionTests.remove(helper, pilotB);
				discardAll(helper);
			}
			helper.succeed();
		});
	}

	/**
	 * Rotation régulière (3 rad/s) : la variation de vitesse vue par un occupant à 30 m du centre est nulle (bras de levier
	 * fixe) ; l'ancienne mesure (deux points différents) aurait vu le terme centripète {@code ω²·r·dt} = 13,5 m/s.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 40)
	public void steadySpinIsNotADeceleration(GameTestHelper helper) {
		ShipEntity ship = spawn(helper, box(3, 1, 3, ModBlocks.LIGHT_ARMOR_BLOCK), new BlockPos(2, 30, 2));
		ship.setAngularVelocity(new Vector3d(0.0, 3.0, 0.0));
		helper.runAfterDelay(6, () -> {
			Vector3dc center = ship.getTransform().position();
			Vec3 far = new Vec3(center.x() + 30.0, center.y(), center.z());
			double change = CrashInjuries.speedChange(helper.getLevel(), ship, far);
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Crash] rotation régulière à 3 rad/s : Δv à 30 m = %.4f m/s (terme centripète d'un tick "
				+ "%.1f m/s)", change, 9.0 * 30.0 * 0.05));
			discardAll(helper);
			helper.assertTrue(change < 0.5, "rotation régulière vue comme un choc : " + change);
			helper.succeed();
		});
	}

	/**
	 * Tête de rotor qui démarre à la vitesse maximale puis s'arrête net : la variation de vitesse vue par un occupant de la tête
	 * (mesurée sur le corps du groupe, le mouvement interne de l'articulation exclu) reste nulle.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 400)
	public void rotorStartAndStopIsNotADeceleration(GameTestHelper helper) {
		ShipEntity ship = JointTests.shipWithBase(helper, new BlockPos(2, 3, 2), ModBlocks.ROTOR, Direction.UP, 1);
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		int[] phase = {0};
		double[] worst = {0.0};
		helper.onEachTick(() -> {
			ShipEntity head = JointTests.head(helper, base);
			if (head == null || JointTests.clusterJoint(head) == null) {
				return;
			}
			phase[0]++;
			if (phase[0] == 1) {
				base.setVelocity(1000.0);
			} else if (phase[0] == 20) {
				base.setVelocity(0.0);
			}
			if (phase[0] > 1) {
				Vector3dc center = head.getTransform().position();
				Vec3 rim = new Vec3(center.x() + 1.5, center.y(), center.z() + 1.5);
				worst[0] = Math.max(worst[0], CrashInjuries.speedChange(helper.getLevel(), GridDamage.frameOf(head), rim));
			}
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(phase[0] >= 30, "rotor pas encore arrêté : " + phase[0]);
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Crash] tête de rotor (démarrage, arrêt net) : Δv maximal vu par un occupant %.4f m/s", worst[0]));
			helper.assertTrue(worst[0] < 0.5, "démarrage ou arrêt du rotor vu comme un choc : " + worst[0]);
			ShipEntity head = JointTests.head(helper, base);
			if (head != null) {
				head.discard();
			}
			discardAll(helper);
		});
	}

	/** Train d'atterrissage posé à 4,4 m/s (chute d'un bloc, gravité active) : aucun dégât. */
	@GameTest(skyAccess = true, maxTicks = 100)
	public void landingOnGearsDoesNoHarm(GameTestHelper helper) {
		ground(helper);
		ShipBlockStorage storage = box(3, 1, 3, ModBlocks.LIGHT_ARMOR_BLOCK);
		for (int[] corner : new int[][] {{0, 0}, {2, 0}, {0, 2}, {2, 2}}) {
			storage.setBlockState(new BlockPos(corner[0], 0, corner[1]),
				ModBlocks.LANDING_GEAR.defaultBlockState().setValue(SEBlock.FACING, Direction.DOWN));
		}
		ShipEntity ship = spawn(helper, storage, new BlockPos(2, 2, 2));
		double[] fastest = {0.0};
		ShipImpactListener listener = (target, impacts) -> {
			if (target == ship) {
				for (ShipImpact impact : impacts) {
					fastest[0] = Math.max(fastest[0], impact.approachSpeed());
				}
			}
		};
		ShipImpactListener.register(listener);
		helper.runAfterDelay(60, () -> {
			ShipImpactListener.LISTENERS.remove(listener);
			if (ship.getStorage().constructionCount() > 0) {
				ship.getStorage().forEachBlock((x, y, z, state) -> {
					if (ship.getConstructionState(new BlockPos(x, y, z)) != null) {
						SpaceCraft.LOGGER.warn("[Crash] atterrissage sur les trains : bloc abîmé {} en {}, {}, {} (approche maximale {} m/s)", state, x, y, z,
							fastest[0]);
					}
				});
			}
			helper.assertValueEqual(ship.getStorage().constructionCount(), 0, "dégâts d'un atterrissage sur les trains");
			discardAll(helper);
			helper.succeed();
		});
	}

	/** Vaisseaux d'un éperonnage : A l'éperonneur, B l'éperonné, et le pilote assis de B (ou null). */
	private record Ramming(ShipEntity a, ShipEntity b, @Nullable ServerPlayer pilot) {
	}

	/**
	 * A (armure lourde, 89 t, propriétaire en ligne) lancé à 40 m/s vers le haut contre B (armure légère, à l'arrêt, éveillé ;
	 * propriétaire distinct si {@code ownVictim}, pilote assis si {@code seatVictim}) ; {@code check} reçoit le résultat 20 ticks
	 * plus tard. Vers le haut : B projeté part vers le ciel, sans traverser la zone d'un autre test ; A et B sont retirés à la fin.
	 */
	private static void ram(GameTestHelper helper, boolean ownVictim, boolean seatVictim, Consumer<Ramming> check) {
		ServerPlayer rammerOwner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("rammer"));
		ShipEntity a = spawn(helper, box(3, 3, 3, ModBlocks.HEAVY_ARMOR_BLOCK), new BlockPos(2, 12, 2));
		// Pilote au centre d'un pavé 3 × 3 × 3 : son poste survit au choc (sinon il tomberait et la chute écraserait la source).
		ShipBlockStorage victim = box(3, 3, 3, ModBlocks.LIGHT_ARMOR_BLOCK);
		if (seatVictim) {
			// Poste de 6 cases noyé dans le pavé : il remplace le centre et les 5 armures de son nez, son pare-brise, sa verrière et
			// sa masse arrière.
			Cockpits.replace(victim, new BlockPos(1, 1, 1), Direction.NORTH);
		}
		ShipEntity b = spawn(helper, victim, new BlockPos(2, 17, 2));
		a.setOwner(rammerOwner.getUUID(), rammerOwner.getScoreboardName());
		ServerPlayer victimOwner = ownVictim ? ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("victim")) : null;
		if (victimOwner != null) {
			b.setOwner(victimOwner.getUUID(), victimOwner.getScoreboardName());
		}
		ServerPlayer pilot = seatVictim ? seat(helper, b, "rammed") : null;
		// B éveillé (sinon il peut servir de mur au premier tick du choc), presque immobile.
		b.setVelocity(new Vector3d(0.0, -0.2, 0.0));
		a.setVelocity(new Vector3d(0.0, 40.0, 0.0));
		helper.runAfterDelay(20, () -> {
			try {
				check.accept(new Ramming(a, b, pilot));
			} finally {
				ConstructionTests.remove(helper, rammerOwner);
				if (victimOwner != null) {
					ConstructionTests.remove(helper, victimOwner);
				}
				if (pilot != null) {
					ConstructionTests.remove(helper, pilot);
				}
				a.discard();
				b.discard();
				discardAll(helper);
			}
			helper.succeed();
		});
	}

	/**
	 * Lot {@code crash_rules} (protection active) : un vaisseau protégé éperonné par un autre joueur (non allié) est abîmé,
	 * l'éperonneur aussi. Casser oui, fouiller non (2026-10-21, docs/OWNERSHIP.md) : la propriété ne protège plus contre la
	 * destruction ; avant, le vaisseau protégé était épargné.
	 */
	@GameTest(environment = CRASH_RULES, skyAccess = true, maxTicks = 60)
	public void rammingAProtectedShipDamagesIt(GameTestHelper helper) {
		ram(helper, true, false, r -> {
			int rammerHits = r.a().getStorage().constructionCount() + 27 - r.a().getStorage().blockCount();
			int victimHits = r.b().getStorage().constructionCount() + 27 - r.b().getStorage().blockCount();
			SpaceCraft.LOGGER.info("[Crash] éperonnage d'un vaisseau protégé à 40 m/s par 89 t : éperonneur {} bloc(s) touché(s), éperonné {}", rammerHits,
				victimHits);
			helper.assertTrue(rammerHits > 0, "l'éperonneur répond de ses propres dégâts");
			helper.assertTrue(victimHits > 0, "vaisseau protégé d'un non-allié intact : la propriété ne protège plus contre la destruction");
		});
	}

	/** PvP permis : le pilote d'un vaisseau éperonné à 40 m/s par 89 t est blessé (tué), l'éperonneur étant l'attaquant. */
	@GameTest(environment = CRASH_RULES, skyAccess = true, maxTicks = 60)
	public void rammedPilotIsHurtByTheRammer(GameTestHelper helper) {
		ram(helper, false, true, r -> {
			ServerPlayer pilot = r.pilot();
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Crash] pilote éperonné à 40 m/s, PvP permis : %.1f PV, attaquant %s", pilot.getHealth(),
				pilot.getLastDamageSource() == null ? null : pilot.getLastDamageSource().getEntity()));
			helper.assertTrue(pilot.getHealth() < pilot.getMaxHealth() - 1.0F, "pilote éperonné indemne : " + pilot.getHealth());
			helper.assertTrue(pilot.getLastDamageSource() != null && pilot.getLastDamageSource().getEntity() instanceof ServerPlayer attacker
				&& attacker.getUUID().equals(r.a().owner()), "l'éperonneur doit être l'attaquant");
		});
	}

	/** PvP interdit (lot {@code crash_pvp_off}) : le pilote d'un vaisseau éperonné par un autre joueur est indemne. */
	@GameTest(environment = CRASH_PVP_OFF, skyAccess = true, maxTicks = 60)
	public void rammedPilotIsSparedWithoutPvp(GameTestHelper helper) {
		ram(helper, false, true, r -> helper.assertTrue(r.pilot().getHealth() >= r.pilot().getMaxHealth(),
			"pilote blessé sans PvP : " + r.pilot().getHealth()));
	}

	/** Joueurs à qui les protections du monde refusent tout ({@code PlayerBlockBreakEvents.BEFORE}) : zone revendiquée par un autre. */
	private static final Set<UUID> CLAIM_DENIED = ConcurrentHashMap.newKeySet();
	/** Joueurs à qui les protections du monde refusent une boîte du monde (centre de la case dedans) : zone revendiquée par un autre. */
	private static final Map<UUID, AABB> CLAIM_ZONES = new ConcurrentHashMap<>();

	static {
		PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, blockEntity) -> {
			AABB zone = CLAIM_ZONES.get(player.getUUID());
			return !CLAIM_DENIED.contains(player.getUUID()) && (zone == null || !zone.contains(Vec3.atCenterOf(pos)));
		});
	}

	/**
	 * Éperonnage suivi d'un crash de l'éperonné seul : vaisseaux, pilote assis de B (ou null), plus grande approche de B contre le
	 * plafond (m/s).
	 */
	private record RammedCrash(ShipEntity a, ShipEntity b, @Nullable ServerPlayer pilot, double ceilingSpeed) {
	}

	/**
	 * Audit 4.H3 : comme {@link #ram}, sous un plafond de {@code ceiling} (y = 23 et 24, toute l'emprise, 3 blocs au-dessus de B).
	 * A est retiré dès que B est projeté (après les dégâts du tick, appliqués en fin de tick du niveau) : B s'écrase seul contre le
	 * plafond, un crash « à soi » avant la correction. {@code denyRammer} : les protections du monde
	 * refusent tout au propriétaire de A (zone revendiquée par la victime). {@code check} reçoit le résultat 20 ticks plus tard ; le
	 * plafond est retiré à la fin.
	 */
	private static void ramIntoCeiling(GameTestHelper helper, Block ceiling, boolean ownVictim, boolean seatVictim, boolean denyRammer,
			Consumer<RammedCrash> check) {
		fill(helper, 0, 23, 0, 7, 24, 7, ceiling);
		ServerPlayer rammerOwner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("rammer"));
		if (denyRammer) {
			CLAIM_DENIED.add(rammerOwner.getUUID());
		}
		ShipEntity a = spawn(helper, box(3, 3, 3, ModBlocks.HEAVY_ARMOR_BLOCK), new BlockPos(2, 12, 2));
		ShipBlockStorage victim = box(3, 3, 3, ModBlocks.LIGHT_ARMOR_BLOCK);
		if (seatVictim) {
			Cockpits.replace(victim, new BlockPos(1, 1, 1), Direction.NORTH);
		}
		ShipEntity b = spawn(helper, victim, new BlockPos(2, 17, 2));
		a.setOwner(rammerOwner.getUUID(), rammerOwner.getScoreboardName());
		ServerPlayer victimOwner = ownVictim ? ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("victim")) : null;
		if (victimOwner != null) {
			b.setOwner(victimOwner.getUUID(), victimOwner.getScoreboardName());
		}
		ServerPlayer pilot = seatVictim ? seat(helper, b, "rammed") : null;
		boolean[] contact = {false};
		double[] ceilingSpeed = {0.0};
		ShipImpactListener listener = (target, impacts) -> {
			if (target == b) {
				for (ShipImpact impact : impacts) {
					if (a.getUUID().equals(impact.otherShip())) {
						contact[0] = true;
					} else if (impact.otherShip() == null) {
						ceilingSpeed[0] = Math.max(ceilingSpeed[0], impact.approachSpeed());
					}
				}
			}
		};
		ShipImpactListener.register(listener);
		// Le premier contact est spéculatif (B à peine poussé) : A n'est retiré qu'une fois B projeté.
		helper.onEachTick(() -> {
			if (contact[0] && b.getVelocity().y() > 10.0 && !a.isRemoved()) {
				a.discard();
			}
		});
		b.setVelocity(new Vector3d(0.0, -0.2, 0.0));
		a.setVelocity(new Vector3d(0.0, 40.0, 0.0));
		helper.runAfterDelay(20, () -> {
			ShipImpactListener.LISTENERS.remove(listener);
			try {
				check.accept(new RammedCrash(a, b, pilot, ceilingSpeed[0]));
			} finally {
				CLAIM_DENIED.remove(rammerOwner.getUUID());
				ConstructionTests.remove(helper, rammerOwner);
				if (victimOwner != null) {
					ConstructionTests.remove(helper, victimOwner);
				}
				if (pilot != null) {
					ConstructionTests.remove(helper, pilot);
				}
				a.discard();
				b.discard();
				discardAll(helper);
				fill(helper, 0, 23, 0, 7, 24, 7, Blocks.AIR);
			}
			helper.succeed();
		});
	}

	/**
	 * Audit 4.H3, PvP interdit (lot {@code crash_pvp_off}) : le vaisseau éperonné, projeté seul contre un plafond de pierre, épargne
	 * son pilote. Il subit les suites de l'éperonnage avec l'éperonneur, qui n'a pas le droit de blesser ; avant la correction, ce
	 * second choc était un crash « à soi », sans PvP qui tienne.
	 */
	@GameTest(environment = CRASH_PVP_OFF, skyAccess = true, maxTicks = 60)
	public void rammedShipCrashSparesItsPilotWithoutPvp(GameTestHelper helper) {
		ramIntoCeiling(helper, Blocks.STONE, false, true, false, r -> {
			ServerPlayer pilot = r.pilot();
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Crash] éperonné projeté contre un plafond à %.1f m/s, PvP interdit : pilote %.1f PV",
				r.ceilingSpeed(), pilot.getHealth()));
			helper.assertTrue(r.ceilingSpeed() > 20.0, "l'éperonné doit s'écraser seul contre le plafond : " + r.ceilingSpeed() + " m/s");
			helper.assertTrue(pilot.getHealth() >= pilot.getMaxHealth(), "pilote blessé par les suites d'un éperonnage sans PvP : " + pilot.getHealth());
		});
	}

	/**
	 * Audit 4.H3, éperonnage refusé : l'éperonneur n'a aucun droit (protections du monde) ; le vaisseau éperonné, projeté seul
	 * contre la station de son propriétaire (armure posée dans le monde, où ce dernier a tous les droits), n'abîme ni la station ni
	 * lui-même. Avant la correction, ce crash était « à soi », au nom du propriétaire : sa base cédait au vaisseau qu'on y projetait.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 60)
	public void refusedRammingSparesTheVictimsStation(GameTestHelper helper) {
		ramIntoCeiling(helper, ModBlocks.LIGHT_ARMOR_BLOCK, true, false, true, r -> {
			int station = 0;
			for (BlockPos pos : BlockPos.betweenClosed(0, 23, 0, 7, 24, 7)) {
				if (!helper.getBlockState(pos).is(ModBlocks.LIGHT_ARMOR_BLOCK) || ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(pos)) != null) {
					station++;
				}
			}
			int victim = r.b().getStorage().constructionCount() + 27 - r.b().getStorage().blockCount();
			SpaceCraft.LOGGER.info("[Crash] éperonné projeté contre la station de son propriétaire à {} m/s, éperonneur sans droit : {} bloc(s) de "
				+ "station touché(s), {} de l'éperonné", String.format(Locale.ROOT, "%.1f", r.ceilingSpeed()), station, victim);
			helper.assertTrue(r.ceilingSpeed() > 20.0, "l'éperonné doit s'écraser seul contre la station : " + r.ceilingSpeed() + " m/s");
			helper.assertValueEqual(station, 0, "blocs de station abîmés par le vaisseau qu'on y a projeté");
			helper.assertValueEqual(victim, 0, "blocs de l'éperonné abîmés là où l'éperonneur n'a aucun droit");
		});
	}

	/** Blocs de station du plafond (y = {@code y0} et {@code y0 + 1}, toute l'emprise) changés ou abîmés (entrée de construction). */
	private static int stationHits(GameTestHelper helper, int y0) {
		int hits = 0;
		for (BlockPos pos : BlockPos.betweenClosed(0, y0, 0, 7, y0 + 1, 7)) {
			if (!helper.getBlockState(pos).is(ModBlocks.LIGHT_ARMOR_BLOCK) || ChunkConstructionStore.get(helper.getLevel(), helper.absolutePos(pos)) != null) {
				hits++;
			}
		}
		return hits;
	}

	/** Blocs d'un pavé de {@code blocks} blocs touchés : abîmés (entrée de construction) ou perdus. */
	private static int hits(ShipEntity ship, int blocks) {
		return ship.getStorage().constructionCount() + blocks - ship.getStorage().blockCount();
	}

	/** Le bloc local {@code local} du vaisseau est-il abîmé (entrée de construction) ou perdu ? */
	private static boolean hit(ShipEntity ship, BlockPos local) {
		return ship.getConstructionState(local) != null || ship.getBlockState(local).isAir();
	}

	/**
	 * Audit 4.H3, « billard » en file de cinq (revue du lot A) : A (armure lourde, 89 t, propriétaire en ligne sans aucun droit ici)
	 * pousse à 40 m/s une file de cinq pavés de la victime (armure légère, 2 blocs d'écart) contre la station de la victime (plafond
	 * d'armure posé dans le monde, où elle a tous les droits). Chaque pavé éperonne le suivant ; entre vaisseaux de la victime, aucun
	 * n'est un tiers, mais chacun subit les suites de l'éperonnage de A, transmises à plat d'un pavé au suivant : ni la station ni les
	 * pavés ne sont abîmés, et le dernier répond de ses chocs avec A seul. Avant la revue, le premier pavé arrêtait la transmission (son
	 * propriétaire est l'allié de celui du suivant) et le dernier s'écrasait « à soi » contre la base ; avant le lot A, une file de plus
	 * de quatre vaisseaux n'aurait rien transmis non plus.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 100)
	public void billiardOfFiveShipsSparesTheVictimsStation(GameTestHelper helper) {
		int count = 5;
		int ceiling = 17 + 5 * (count - 1) + 6;
		fill(helper, 0, ceiling, 0, 7, ceiling + 1, 7, ModBlocks.LIGHT_ARMOR_BLOCK);
		ServerPlayer rammerOwner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("rammer"));
		ServerPlayer victimOwner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("victim"));
		CLAIM_DENIED.add(rammerOwner.getUUID());
		ShipEntity a = spawn(helper, box(3, 3, 3, ModBlocks.HEAVY_ARMOR_BLOCK), new BlockPos(2, 12, 2));
		a.setOwner(rammerOwner.getUUID(), rammerOwner.getScoreboardName());
		List<ShipEntity> victims = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			ShipEntity victim = spawn(helper, box(3, 3, 3, ModBlocks.LIGHT_ARMOR_BLOCK), new BlockPos(2, 17 + 5 * i, 2));
			victim.setOwner(victimOwner.getUUID(), victimOwner.getScoreboardName());
			victim.setVelocity(new Vector3d(0.0, -0.2, 0.0));
			victims.add(victim);
		}
		ShipEntity last = victims.getLast();
		double[] ceilingSpeed = {0.0};
		ShipImpactListener listener = (target, impacts) -> {
			if (target == last) {
				for (ShipImpact impact : impacts) {
					if (impact.otherShip() == null) {
						ceilingSpeed[0] = Math.max(ceilingSpeed[0], impact.approachSpeed());
					}
				}
			}
		};
		ShipImpactListener.register(listener);
		a.setVelocity(new Vector3d(0.0, 40.0, 0.0));
		helper.runAfterDelay(40, () -> {
			ShipImpactListener.LISTENERS.remove(listener);
			try {
				int station = stationHits(helper, ceiling);
				int victim = 0;
				for (ShipEntity ship : victims) {
					victim += hits(ship, 27);
				}
				List<Shooter> guards = GridDamage.blameOf(helper.getLevel(), last).guards();
				SpaceCraft.LOGGER.info("[Crash] billard de {} vaisseaux contre la station de la victime ({} m/s au plafond), éperonneur sans droit : {} bloc(s) "
					+ "de station touché(s), {} des vaisseaux poussés ; éperonneurs du dernier : {}", count, String.format(Locale.ROOT, "%.1f",
					ceilingSpeed[0]), station, victim, guards.stream().map(Shooter::owner).toList());
				helper.assertTrue(ceilingSpeed[0] > 10.0, "le dernier vaisseau doit heurter la station : " + ceilingSpeed[0] + " m/s");
				helper.assertTrue(guards.size() == 1 && rammerOwner.getUUID().equals(guards.getFirst().owner()),
					"le dernier vaisseau doit répondre de ses chocs avec l'éperonneur d'origine seul : " + guards.stream().map(Shooter::owner).toList());
				helper.assertValueEqual(station, 0, "blocs de station abîmés par une file de vaisseaux qu'on y a poussée");
				helper.assertValueEqual(victim, 0, "blocs des vaisseaux poussés abîmés là où l'éperonneur n'a aucun droit");
			} finally {
				CLAIM_DENIED.remove(rammerOwner.getUUID());
				ConstructionTests.remove(helper, rammerOwner);
				ConstructionTests.remove(helper, victimOwner);
				a.discard();
				victims.forEach(ShipEntity::discard);
				discardAll(helper);
				fill(helper, 0, ceiling, 0, 7, ceiling + 1, 7, Blocks.AIR);
			}
			helper.succeed();
		});
	}

	/**
	 * Le vaisseau répond-il de ses chocs avec l'éperonneur {@code rammer} (premier de ses éperonneurs, audit 4.H3) ? Lu dans son propre
	 * niveau (il a pu changer de dimension).
	 */
	private static boolean blamedOn(GameTestHelper helper, ShipEntity ship, UUID rammer) {
		List<Shooter> guards = GridDamage.blameOf((ServerLevel) ship.level(), ship).guards();
		return !guards.isEmpty() && rammer.equals(guards.getFirst().owner());
	}

	/**
	 * Éperonnage de synthèse du vaisseau {@code victim} par {@code rammer}, à l'arrêt sous lui (normale vers le haut) : un choc d'une
	 * faible impulsion ; la victime, qui monte ou ne bouge pas, approchait moins vite : elle est éperonnée (audit 4.H3).
	 */
	private static void syntheticRam(GameTestHelper helper, ShipEntity victim, ShipEntity rammer) {
		Vec3 local = new Vec3(1.5, 0.0, 1.5);
		GridDamage.applyImpacts(helper.getLevel(), victim, List.of(new ShipImpact(local, victim.getTransform().toWorld(local), new Vec3(0.0, 1.0, 0.0),
			1.0e3, 10.0, null, rammer.getUUID())));
	}

	/**
	 * Audit 4.H3, durée des suites (revue du lot A) : un vaisseau éperonné (deux dalles 3 × 1 × 3 reliées par un bloc) dérive à
	 * 10 m/s sur sa lancée, gravité coupée, sans commande : il répond encore de ses chocs avec l'éperonneur bien après les 5 s de la
	 * fenêtre fixe. Scindé pendant sa dérive, ses deux morceaux aussi (le morceau détaché est une nouvelle entité). Arrêté plus de 2 s,
	 * le morceau du bas en sort (celui du haut s'éloigne : aucun nouveau choc entre eux) ; une commande de pilote fait sortir l'autre.
	 * Avant la revue, les suites tombaient à 5 s, et le morceau naissait sans éperonneur.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 240)
	public void driftingRammedShipAndItsPiecesKeepTheBlame(GameTestHelper helper) {
		ServerPlayer rammerOwner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("rammer"));
		ServerPlayer victimOwner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("victim"));
		// Aucun droit pour l'éperonneur : le vaisseau éperonné reste entier (pas de scission due au choc).
		CLAIM_DENIED.add(rammerOwner.getUUID());
		ShipEntity a = spawn(helper, box(3, 3, 3, ModBlocks.HEAVY_ARMOR_BLOCK), new BlockPos(2, 12, 2));
		a.setOwner(rammerOwner.getUUID(), rammerOwner.getScoreboardName());
		ShipBlockStorage dumbbell = box(3, 1, 3, ModBlocks.LIGHT_ARMOR_BLOCK);
		BlockPos bridge = new BlockPos(1, 1, 1);
		dumbbell.setBlockState(bridge, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		for (BlockPos pos : BlockPos.betweenClosed(0, 2, 0, 2, 2, 2)) {
			dumbbell.setBlockState(pos.immutable(), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		ShipEntity b = spawn(helper, dumbbell, new BlockPos(2, 17, 2));
		b.setOwner(victimOwner.getUUID(), victimOwner.getScoreboardName());
		UUID rammer = rammerOwner.getUUID();
		boolean[] contact = {false};
		long[] launched = {-1L};
		ShipEntity[] piece = {null};
		ShipEntity[] lower = {null};
		ShipEntity[] upper = {null};
		ShipImpactListener listener = (target, impacts) -> {
			if (target == b) {
				for (ShipImpact impact : impacts) {
					contact[0] |= a.getUUID().equals(impact.otherShip());
				}
			}
		};
		ShipImpactListener.register(listener);
		helper.onEachTick(() -> {
			if (contact[0] && launched[0] < 0L && b.getVelocity().y() > 10.0) {
				// B projeté : A retiré, B ramené à une dérive de 10 m/s vers le ciel (plus de 5 s sans rien heurter).
				a.discard();
				b.setVelocity(new Vector3d(0.0, 10.0, 0.0));
				b.setAngularVelocity(new Vector3d());
				launched[0] = helper.getLevel().getGameTime();
			}
		});
		b.setVelocity(new Vector3d(0.0, -0.2, 0.0));
		a.setVelocity(new Vector3d(0.0, 40.0, 0.0));
		Runnable cleanup = () -> {
			ShipImpactListener.LISTENERS.remove(listener);
			CLAIM_DENIED.remove(rammer);
			ConstructionTests.remove(helper, rammerOwner);
			ConstructionTests.remove(helper, victimOwner);
			a.discard();
			b.discard();
			if (piece[0] != null) {
				piece[0].discard();
			}
			discardAll(helper);
		};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(launched[0] >= 0L, "B pas encore projeté par A"))
			.thenIdle(5)
			.thenExecute(() -> {
				helper.assertTrue(blamedOn(helper, b, rammer), "B doit subir les suites de l'éperonnage juste après le choc");
				TopologyTests.removeAndSplit(b, bridge);
				piece[0] = TopologyTests.onlyChild(helper, b);
			})
			.thenIdle(ConstructionSettings.rammingBlameTicks + 20)
			.thenExecute(() -> {
				long elapsed = helper.getLevel().getGameTime() - launched[0];
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Crash] éperonné en dérive depuis %d ticks : B %.1f m/s (suites %b), morceau %.1f m/s "
					+ "(suites %b)", elapsed, b.getVelocity().length(), blamedOn(helper, b, rammer), piece[0].getVelocity().length(),
					blamedOn(helper, piece[0], rammer)));
				helper.assertTrue(b.getVelocity().length() > ConstructionSettings.impactSafeSpeed, "B doit dériver plus vite que la vitesse sûre : "
					+ b.getVelocity().length());
				helper.assertTrue(blamedOn(helper, b, rammer), "B, en dérive depuis " + elapsed + " ticks, ne subit plus les suites de l'éperonnage");
				helper.assertTrue(blamedOn(helper, piece[0], rammer), "le morceau détaché de B ne subit pas les suites de l'éperonnage");
				// Le morceau du bas s'arrête : celui du haut s'éloigne, aucun nouveau choc entre eux.
				boolean pieceBelow = piece[0].getTransform().position().y() < b.getTransform().position().y();
				lower[0] = pieceBelow ? piece[0] : b;
				upper[0] = pieceBelow ? b : piece[0];
				lower[0].setVelocity(new Vector3d());
				lower[0].setAngularVelocity(new Vector3d());
			})
			.thenIdle(ConstructionSettings.rammingBlameRestTicks + 3)
			.thenExecute(() -> {
				helper.assertFalse(blamedOn(helper, lower[0], rammer), "morceau à l'arrêt depuis plus de 2 s : les suites doivent cesser");
				helper.assertTrue(blamedOn(helper, upper[0], rammer), "morceau toujours en dérive : il doit garder les suites");
				upper[0].control().setInput(new PilotInput(0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F), helper.getLevel().getGameTime());
			})
			.thenIdle(2)
			.thenExecute(() -> {
				try {
					helper.assertFalse(blamedOn(helper, upper[0], rammer), "commande de pilote reçue : les suites doivent cesser");
				} finally {
					cleanup.run();
				}
			})
			.thenSucceed();
	}

	/**
	 * Audit 4.H3, fin du vol sur sa lancée (contre-revue du lot A) : cinq vaisseaux de la victime, éperonnés ensemble (chocs de
	 * synthèse) par un vaisseau sans aucun droit, dérivent à 3 m/s, gravité coupée. Passé la fenêtre fixe de 5 s : le témoin, qui
	 * dérive toujours, répond encore de ses chocs avec l'éperonneur ; celui qui a reçu une commande de pilote, non ; celui qui s'est
	 * arrêté deux ticks puis est reparti, si ; celui qui reste à l'arrêt plus de 2 s, non. Le cinquième, passé à l'éperonneur
	 * (même propriétaire, donc allié), n'en répond plus avec lui dès le choc suivant : les éperonneurs sont relus contre celui qui
	 * conduit maintenant. Avant la contre-revue, un seul relevé sous 5 m/s y mettait fin pour de bon, et une dérive lente aussi.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 200)
	public void coastEndsOnPilotCommandOrLastingRest(GameTestHelper helper) {
		ServerPlayer rammerOwner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("rammer"));
		ServerPlayer victimOwner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("victim"));
		// Aucun droit pour l'éperonneur : les vaisseaux éperonnés restent intacts.
		CLAIM_DENIED.add(rammerOwner.getUUID());
		ShipEntity rammer = spawn(helper, box(3, 3, 3, ModBlocks.HEAVY_ARMOR_BLOCK), new BlockPos(6, 2, 11));
		rammer.setOwner(rammerOwner.getUUID(), rammerOwner.getScoreboardName());
		List<BlockPos> origins = List.of(new BlockPos(0, 10, 1), new BlockPos(4, 10, 1), new BlockPos(8, 10, 1), new BlockPos(12, 10, 1),
			new BlockPos(0, 10, 6));
		List<ShipEntity> victims = new ArrayList<>();
		for (BlockPos origin : origins) {
			ShipEntity victim = spawn(helper, box(3, 1, 3, ModBlocks.LIGHT_ARMOR_BLOCK), origin);
			victim.setOwner(victimOwner.getUUID(), victimOwner.getScoreboardName());
			victims.add(victim);
		}
		ShipEntity drifting = victims.get(0);
		ShipEntity commanded = victims.get(1);
		ShipEntity paused = victims.get(2);
		ShipEntity resting = victims.get(3);
		ShipEntity handedOver = victims.get(4);
		UUID blamed = rammerOwner.getUUID();
		Vector3d drift = new Vector3d(0.0, 3.0, 0.0);
		Runnable cleanup = () -> {
			CLAIM_DENIED.remove(blamed);
			ConstructionTests.remove(helper, rammerOwner);
			ConstructionTests.remove(helper, victimOwner);
			rammer.discard();
			victims.forEach(ShipEntity::discard);
			discardAll(helper);
		};
		helper.startSequence()
			.thenIdle(1)
			.thenExecute(() -> victims.forEach(victim -> victim.setVelocity(drift)))
			.thenIdle(2)
			.thenExecute(() -> {
				for (ShipEntity victim : victims) {
					syntheticRam(helper, victim, rammer);
					helper.assertTrue(blamedOn(helper, victim, blamed), "vaisseau éperonné sans suites juste après le choc");
				}
			})
			.thenIdle(3)
			.thenExecute(() -> {
				commanded.control().setInput(new PilotInput(0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F), helper.getLevel().getGameTime());
				resting.setVelocity(new Vector3d());
				handedOver.setOwner(rammerOwner.getUUID(), rammerOwner.getScoreboardName());
				helper.assertFalse(blamedOn(helper, handedOver, blamed), "vaisseau passé à l'éperonneur : il répond encore de ses chocs avec lui");
			})
			// Passé la fenêtre fixe : un arrêt de deux ticks.
			.thenIdle(ConstructionSettings.rammingBlameTicks + 2)
			.thenExecute(() -> paused.setVelocity(new Vector3d()))
			.thenIdle(2)
			.thenExecute(() -> paused.setVelocity(drift))
			.thenIdle(5)
			.thenExecute(() -> {
				try {
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Crash] fin de la lancée, %d ticks après l'éperonnage : témoin %b (%.1f m/s), commande %b, "
						+ "arrêt bref %b (%.1f m/s), repos %b", ConstructionSettings.rammingBlameTicks + 12, blamedOn(helper, drifting, blamed),
						drifting.getVelocity().length(), blamedOn(helper, commanded, blamed), blamedOn(helper, paused, blamed),
						paused.getVelocity().length(), blamedOn(helper, resting, blamed)));
					helper.assertTrue(blamedOn(helper, drifting, blamed), "vaisseau en dérive lente, sans commande : il doit garder les suites");
					helper.assertFalse(blamedOn(helper, commanded, blamed), "commande de pilote reçue : les suites doivent cesser");
					helper.assertTrue(blamedOn(helper, paused, blamed), "arrêt de deux ticks : les suites ne doivent pas cesser");
					helper.assertFalse(blamedOn(helper, resting, blamed), "à l'arrêt depuis plus de 2 s : les suites doivent cesser");
				} finally {
					cleanup.run();
				}
			})
			.thenSucceed();
	}

	/**
	 * Audit 4.H3, changement de dimension (contre-revue du lot A) : le vaisseau éperonné, en dérive à 3 m/s, passe dans le Nether
	 * ({@link ShipTransfer}, recréé avec le même UUID) : il y répond encore de ses chocs avec l'éperonneur, et toujours après la fenêtre
	 * fixe (son vol sur sa lancée est suivi dans le Nether). Avant, l'entrée gardait l'ancienne dimension : le crash qui suivait une
	 * transition orbitale comptait « à soi ».
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 3000)
	public void rammedShipKeepsTheBlameAcrossDimensions(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		ServerPlayer rammerOwner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("rammer"));
		ServerPlayer victimOwner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("victim"));
		CLAIM_DENIED.add(rammerOwner.getUUID());
		ShipEntity rammer = spawn(helper, box(3, 3, 3, ModBlocks.HEAVY_ARMOR_BLOCK), new BlockPos(2, 2, 2));
		rammer.setOwner(rammerOwner.getUUID(), rammerOwner.getScoreboardName());
		ShipEntity victim = spawn(helper, box(3, 1, 3, ModBlocks.LIGHT_ARMOR_BLOCK), new BlockPos(2, 10, 2));
		victim.setOwner(victimOwner.getUUID(), victimOwner.getScoreboardName());
		UUID blamed = rammerOwner.getUUID();
		Vec3 destination = new Vec3(victim.getX(), 200.0, victim.getZ());
		ShipEntity[] moved = {null};
		Runnable cleanup = () -> {
			CLAIM_DENIED.remove(blamed);
			ConstructionTests.remove(helper, rammerOwner);
			ConstructionTests.remove(helper, victimOwner);
			rammer.discard();
			victim.discard();
			if (moved[0] != null) {
				moved[0].discard();
			}
			OrbitGameTests.forceNether(nether, destination, false);
			discardAll(helper);
		};
		OrbitGameTests.forceNether(nether, destination, true);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(nether, destination), "chunks du Nether pas encore générés"))
			.thenExecute(() -> victim.setVelocity(new Vector3d(0.0, 3.0, 0.0)))
			.thenIdle(2)
			.thenExecute(() -> {
				syntheticRam(helper, victim, rammer);
				helper.assertTrue(blamedOn(helper, victim, blamed), "vaisseau éperonné sans suites juste après le choc");
			})
			.thenIdle(3)
			.thenExecute(() -> {
				moved[0] = ShipTransfer.transfer(victim, nether, destination, null);
				if (moved[0] == null || moved[0].level() != nether) {
					cleanup.run();
					throw helper.assertionException("transfert vers le Nether refusé");
				}
				if (!blamedOn(helper, moved[0], blamed)) {
					cleanup.run();
					throw helper.assertionException("vaisseau éperonné passé dans le Nether : il ne subit plus les suites de l'éperonnage");
				}
			})
			.thenIdle(ConstructionSettings.rammingBlameTicks + 10)
			.thenExecute(() -> {
				try {
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Crash] éperonné passé dans le Nether : %.1f m/s, suites %b", moved[0].getVelocity().length(),
						blamedOn(helper, moved[0], blamed)));
					helper.assertTrue(blamedOn(helper, moved[0], blamed), "vaisseau en dérive dans le Nether après la fenêtre fixe : il doit garder les suites");
				} finally {
					cleanup.run();
				}
			})
			.thenSucceed();
	}

	/**
	 * Audit 4.B8 (protections du monde à chaque bloc touché) : barre de 10 × 1 × 3 de la victime éperonnée par en dessous (chocs de
	 * synthèse) à ses deux bouts ; les protections refusent à l'éperonneur la moitié ouest de la barre. Le bout est est abîmé, le bout
	 * ouest non, quel que soit l'ordre des chocs. Avant le lot A, la réponse au premier point de contact (le bout est) valait pour tous.
	 */
	@GameTest(environment = NO_GRAVITY, structure = WIDE, skyAccess = true, maxTicks = 20)
	public void rammingChecksProtectionsAtEveryBlock(GameTestHelper helper) {
		ServerPlayer rammerOwner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("rammer"));
		ServerPlayer victimOwner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("victim"));
		ShipEntity bar = spawn(helper, box(10, 1, 3, ModBlocks.LIGHT_ARMOR_BLOCK), new BlockPos(3, 12, 6));
		bar.setOwner(victimOwner.getUUID(), victimOwner.getScoreboardName());
		ShipEntity rammer = spawn(helper, box(3, 3, 3, ModBlocks.HEAVY_ARMOR_BLOCK), new BlockPos(6, 4, 6));
		rammer.setOwner(rammerOwner.getUUID(), rammerOwner.getScoreboardName());
		helper.runAfterDelay(1, () -> {
			try {
				// Moitié ouest de la barre (cases locales x = 0 à 4) refusée à l'éperonneur, mesurée sur la pose du moment.
				CLAIM_ZONES.put(rammerOwner.getUUID(), new AABB(bar.getTransform().toWorld(new Vec3(-1.0, -2.0, -2.0)),
					bar.getTransform().toWorld(new Vec3(5.0, 3.0, 5.0))));
				// L'éperonneur monte à 30 m/s, la barre est à l'arrêt : il approche plus vite, c'est lui qui éperonne.
				rammer.setVelocity(new Vector3d(0.0, 30.0, 0.0));
				bar.setVelocity(new Vector3d());
				double approach = 30.0;
				double energy = 2.0e5;
				double impulse = 2.0 * energy / (approach - ConstructionSettings.impactSafeSpeed * ConstructionSettings.impactSafeSpeed / approach);
				List<ShipImpact> impacts = new ArrayList<>();
				for (Vec3 local : List.of(new Vec3(9.5, 0.0, 1.5), new Vec3(0.5, 0.0, 1.5))) {
					impacts.add(new ShipImpact(local, bar.getTransform().toWorld(local), new Vec3(0.0, 1.0, 0.0), impulse, approach, null, rammer.getUUID()));
				}
				GridDamage.applyImpacts(helper.getLevel(), bar, impacts);
				boolean east = hit(bar, new BlockPos(9, 0, 1));
				boolean west = hit(bar, new BlockPos(0, 0, 1));
				SpaceCraft.LOGGER.info("[Crash] éperonnage d'une barre à moitié protégée : bout est touché {}, bout ouest (protégé) touché {}", east, west);
				helper.assertTrue(east, "le bout est de la barre, où l'éperonneur a tous les droits, doit être abîmé");
				helper.assertFalse(west, "le bout ouest de la barre, protégé contre l'éperonneur, est abîmé");
			} finally {
				CLAIM_ZONES.remove(rammerOwner.getUUID());
				ConstructionTests.remove(helper, rammerOwner);
				ConstructionTests.remove(helper, victimOwner);
				bar.discard();
				rammer.discard();
				discardAll(helper);
			}
			helper.succeed();
		});
	}

	/**
	 * Audit 4.H3, remorquage : le remorqueur de C (poste de pilotage, il conduit le groupe) amarré au cargo de la victime (plus lourd,
	 * repère du groupe) ; les protections du monde refusent tout à C. Choc de synthèse du groupe contre le sol, sous un bloc de chacun :
	 * le remorqueur est abîmé (crash « à soi »), le cargo non (règles des armes de C). Avant le lot A, tout le groupe s'écrasait au nom
	 * de son repère : remorquer le vaisseau d'autrui contre le sol l'abîmait sans aucune règle.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 60)
	public void towedShipFollowsTheTugsWeaponRules(GameTestHelper helper) {
		ServerPlayer tugOwner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("tug"));
		ServerPlayer cargoOwner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("cargo"));
		CLAIM_DENIED.add(tugOwner.getUUID());
		ShipBlockStorage cargoBlocks = DockingTests.simpleA();
		cargoBlocks.setBlockState(new BlockPos(-1, 0, 0), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
		ShipBlockStorage tugBlocks = DockingTests.simpleB();
		Cockpits.put(tugBlocks, new BlockPos(1, 1, 0), Direction.NORTH);
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 11, 3), cargoBlocks, tugBlocks, new Vector3d(0.2, 0.0, 0.0), 0.0);
		ShipEntity cargo = pair.a();
		ShipEntity tug = pair.b();
		cargo.setOwner(cargoOwner.getUUID(), cargoOwner.getScoreboardName());
		tug.setOwner(tugOwner.getUUID(), tugOwner.getScoreboardName());
		Runnable cleanup = () -> {
			CLAIM_DENIED.remove(tugOwner.getUUID());
			ConstructionTests.remove(helper, tugOwner);
			ConstructionTests.remove(helper, cargoOwner);
			cargo.discard();
			tug.discard();
			discardAll(helper);
		};
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> helper.assertValueEqual(DockingTests.docking(helper).lockForTests(cargo, DockingTests.CONNECTOR_A, tug,
				DockingTests.CONNECTOR_B), DockingService.LockResult.LOCKED, "verrouillage"))
			.thenWaitUntil(() -> helper.assertTrue(GridDamage.frameOf(tug) == cargo && GridDamage.driverOf(cargo) == tug,
				"groupe pas encore formé, ou le remorqueur ne le conduit pas"))
			.thenExecute(() -> {
				try {
					double approach = 30.0;
					double energy = 2.0e5;
					double impulse = 2.0 * energy / (approach - ConstructionSettings.impactSafeSpeed * ConstructionSettings.impactSafeSpeed / approach);
					Vec3 cargoPoint = new Vec3(0.5, 0.0, 0.5);
					Vec3 tugPoint = new Vec3(1.5, 0.0, 0.5);
					List<ShipImpact> impacts = List.of(
						new ShipImpact(cargoPoint, cargo.getTransform().toWorld(cargoPoint), new Vec3(0.0, 1.0, 0.0), impulse, approach, cargo, null),
						new ShipImpact(tugPoint, tug.getTransform().toWorld(tugPoint), new Vec3(0.0, 1.0, 0.0), impulse, approach, tug, null));
					GridDamage.applyImpacts(helper.getLevel(), cargo, impacts);
					boolean tugHit = hit(tug, new BlockPos(1, 0, 0));
					boolean cargoHit = hit(cargo, BlockPos.ZERO);
					SpaceCraft.LOGGER.info("[Crash] groupe remorqué contre le sol, remorqueur sans droit : remorqueur touché {}, cargo touché {}", tugHit,
						cargoHit);
					helper.assertTrue(tugHit, "le remorqueur, qui conduit le groupe, doit répondre de sa propre part");
					helper.assertFalse(cargoHit, "le cargo d'un autre, remorqué là où le remorqueur n'a aucun droit, est abîmé");
				} finally {
					cleanup.run();
				}
			})
			.thenSucceed();
	}

	/**
	 * Audit 4.B9 et revue du lot A (budget réduit : le choc dure plusieurs ticks). Vaisseau de la victime éperonné par celui d'un autre
	 * joueur (chocs de synthèse), puis heurtant le monde pendant que son choc se propage : il subit les suites de l'éperonnage, et le
	 * choc garde le vaisseau de l'éperonneur (toujours abîmé par ses souffles). Deuxième vaisseau, éperonné par un vaisseau de la même
	 * victime avec le tir ami (aucune suite entre alliés) : son choc contre le monde, « à soi », garde l'éperonneur pour tireur des
	 * souffles. Avant, chaque tick réécrivait ces deux champs.
	 */
	@GameTest(environment = CRASH_BUDGET, structure = WIDE, skyAccess = true, maxTicks = 40)
	public void crashKeepsItsRammerUntilItEnds(GameTestHelper helper) {
		ServerPlayer rammerOwner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("rammer"));
		ServerPlayer victimOwner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), uniqueName("victim"));
		ShipEntity victim = spawn(helper, box(6, 8, 6, ModBlocks.LIGHT_ARMOR_BLOCK), new BlockPos(1, 10, 1));
		ShipEntity rammer = spawn(helper, box(3, 3, 3, ModBlocks.HEAVY_ARMOR_BLOCK), new BlockPos(2, 4, 2));
		ShipEntity allyVictim = spawn(helper, box(6, 8, 6, ModBlocks.LIGHT_ARMOR_BLOCK), new BlockPos(9, 10, 9));
		ShipEntity allyRammer = spawn(helper, box(3, 3, 3, ModBlocks.HEAVY_ARMOR_BLOCK), new BlockPos(10, 4, 10));
		victim.setOwner(victimOwner.getUUID(), victimOwner.getScoreboardName());
		allyVictim.setOwner(victimOwner.getUUID(), victimOwner.getScoreboardName());
		allyRammer.setOwner(victimOwner.getUUID(), victimOwner.getScoreboardName());
		rammer.setOwner(rammerOwner.getUUID(), rammerOwner.getScoreboardName());
		helper.runAfterDelay(1, () -> {
			boolean friendlyFire = WeaponSettings.friendlyFire;
			try {
				rammer.setVelocity(new Vector3d(0.0, 30.0, 0.0));
				allyRammer.setVelocity(new Vector3d(0.0, 30.0, 0.0));
				victim.setVelocity(new Vector3d());
				allyVictim.setVelocity(new Vector3d());
				crashAfterRamming(helper, victim, rammer);
				ShipEntity keptRammer = GridDamage.pendingCrashRammer(victim);
				Shooter keptBlame = GridDamage.pendingCrashBlame(victim);
				// Tir ami le temps des chocs de synthèse seulement (même tick, aucun autre test ne tourne entre-temps).
				WeaponSettings.friendlyFire = true;
				crashAfterRamming(helper, allyVictim, allyRammer);
				WeaponSettings.friendlyFire = friendlyFire;
				Shooter allyBlame = GridDamage.pendingCrashBlame(allyVictim);
				SpaceCraft.LOGGER.info("[Crash] choc gardé après un tick contre le monde : éperonneur {} (attendu {}), tireur {} ; entre alliés, tireur {}",
					keptRammer == null ? null : keptRammer.getUUID(), rammer.getUUID(), keptBlame == null ? null : keptBlame.owner(),
					allyBlame == null ? null : allyBlame.identity());
				helper.assertTrue(keptRammer == rammer, "le choc doit garder le vaisseau de l'éperonneur : " + keptRammer);
				helper.assertTrue(keptBlame != null && !keptBlame.guards().isEmpty() && rammerOwner.getUUID().equals(keptBlame.guards().getFirst().owner()),
					"tireur des souffles : le vaisseau restreint par l'éperonneur attendu");
				helper.assertTrue(allyBlame != null && allyBlame.excludesShip(allyRammer.getUUID()),
					"un tick « à soi » a effacé l'éperonneur du choc entre alliés");
			} finally {
				WeaponSettings.friendlyFire = friendlyFire;
				ConstructionTests.remove(helper, rammerOwner);
				ConstructionTests.remove(helper, victimOwner);
				victim.discard();
				rammer.discard();
				allyVictim.discard();
				allyRammer.discard();
				discardAll(helper);
			}
			helper.succeed();
		});
	}

	/**
	 * Chocs de synthèse : {@code rammer} heurte par en dessous le bloc local (2, 0, 2) de {@code victim}, puis {@code victim} heurte
	 * le monde sous le bloc local (3, 0, 3), dans le même tick ; le choc doit encore se propager ensuite (budget réduit).
	 */
	private static void crashAfterRamming(GameTestHelper helper, ShipEntity victim, ShipEntity rammer) {
		double approach = 30.0;
		double energy = 6.0e7;
		double impulse = 2.0 * energy / (approach - ConstructionSettings.impactSafeSpeed * ConstructionSettings.impactSafeSpeed / approach);
		Vec3 rammed = new Vec3(2.5, 0.0, 2.5);
		Vec3 ground = new Vec3(3.5, 0.0, 3.5);
		GridDamage.applyImpacts(helper.getLevel(), victim, List.of(new ShipImpact(rammed, victim.getTransform().toWorld(rammed), new Vec3(0.0, 1.0, 0.0),
			impulse, approach, null, rammer.getUUID())));
		helper.assertTrue(GridDamage.hasPendingCrash(victim), "le choc de l'éperonnage doit durer plusieurs ticks (budget réduit)");
		GridDamage.applyImpacts(helper.getLevel(), victim, List.of(new ShipImpact(ground, victim.getTransform().toWorld(ground), new Vec3(0.0, 1.0, 0.0),
			impulse, approach)));
		helper.assertTrue(GridDamage.hasPendingCrash(victim), "le choc doit encore se propager");
	}

	/**
	 * Lot {@code crash_chain} (seul : compteur global) : 25 réservoirs d'hydrogène pleins écrasés d'un coup n'explosent pas plus
	 * de {@value CrashBlasts#MAX_BLASTS} fois pour ce choc, réparties sur plusieurs ticks (budget) ; aucun bloc ne reste.
	 */
	@GameTest(environment = CRASH_CHAIN, skyAccess = true, maxTicks = 80)
	public void chainOfTanksIsCappedPerCrash(GameTestHelper helper) {
		ShipEntity ship = spawn(helper, box(5, 1, 5, ModBlocks.HYDROGEN_TANK), new BlockPos(1, 3, 1));
		long before = CrashBlasts.detonated();
		helper.runAfterDelay(2, () -> {
			List<ShipImpact> impacts = new ArrayList<>();
			for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 4, 0, 4)) {
				GasTankBlockEntity tank = (GasTankBlockEntity) ship.blockEntityHost().get(pos.immutable());
				tank.setGasAmount(GasType.HYDROGEN, tank.capacity());
				Vec3 local = new Vec3(pos.getX() + 0.5, 0.0, pos.getZ() + 0.5);
				impacts.add(new ShipImpact(local, ship.getTransform().toWorld(local), new Vec3(0.0, 1.0, 0.0), 1.0e6, 60.0));
			}
			GridDamage.applyImpacts(helper.getLevel(), ship, impacts);
		});
		helper.runAfterDelay(40, () -> {
			long blasts = CrashBlasts.detonated() - before;
			SpaceCraft.LOGGER.info("[Crash] 25 réservoirs pleins écrasés : {} explosion(s)", blasts);
			discardAll(helper);
			helper.assertValueEqual(blasts, (long) CrashBlasts.MAX_BLASTS, "explosions d'un choc");
			helper.succeed();
		});
	}
	/**
	 * Vaisseaux nés en chevauchement (créés, rechargés ou transférés dans un obstacle) : l'un enfoncé d'un demi-bloc dans le sol,
	 * l'autre d'un bloc dans un vaisseau, chacun lancé à 10 m/s vers son obstacle : ils en sortent sans le moindre dégât, ni
	 * pour eux ni pour le vaisseau chevauché (un chevauchement n'est jamais un choc, COLLISION_DAMAGE.md §2.1).
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 60)
	public void shipsBornOverlappingSeparateWithoutDamage(GameTestHelper helper) {
		fill(helper, 0, 0, 0, 3, 0, 7, Blocks.STONE);
		ShipEntity sunk = spawn(helper, box(2, 2, 2, ModBlocks.LIGHT_ARMOR_BLOCK), new BlockPos(1, 1, 3));
		Vector3d sunkCenter = new Vector3d(sunk.getTransform().position()).sub(0.0, 0.5, 0.0);
		sunk.setPose(sunkCenter, new Quaterniond());
		sunk.setVelocity(new Vector3d(0.0, -10.0, 0.0));
		ShipEntity host = spawn(helper, box(2, 3, 3, ModBlocks.LIGHT_ARMOR_BLOCK), new BlockPos(6, 3, 2));
		host.setAnchored(true);
		ShipEntity intruder = spawn(helper, box(2, 3, 3, ModBlocks.LIGHT_ARMOR_BLOCK), new BlockPos(5, 3, 2));
		intruder.setVelocity(new Vector3d(10.0, 0.0, 0.0));
		helper.runAfterDelay(20, () -> {
			int entries = sunk.getStorage().constructionCount() + host.getStorage().constructionCount() + intruder.getStorage().constructionCount();
			int blocks = sunk.getStorage().blockCount() + host.getStorage().blockCount() + intruder.getStorage().blockCount();
			SpaceCraft.LOGGER.info("[Crash] vaisseaux nés en chevauchement, lancés à 10 m/s vers l'obstacle : {} entrée(s) de dégâts, {} bloc(s) sur 44",
				entries, blocks);
			discardAll(helper);
			helper.assertValueEqual(entries, 0, "dégâts d'un chevauchement");
			helper.assertValueEqual(blocks, 44, "blocs après un chevauchement");
			helper.succeed();
		});
	}
}
