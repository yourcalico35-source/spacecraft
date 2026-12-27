package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.CrashBlasts;
import com.spacecraft.combat.MissileEntity;
import com.spacecraft.combat.MissileGuidance;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.TurretAim;
import com.spacecraft.combat.TurretBlockEntity;
import com.spacecraft.combat.TurretTargeting;
import com.spacecraft.combat.WeaponKind;
import com.spacecraft.combat.WeaponService;
import com.spacecraft.combat.WeaponSettings;
import com.spacecraft.combat.WeaponStatus;
import com.spacecraft.combat.WorldClip;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.network.payload.BlockConfigPayload;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.physics.BlockMass;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Tourelle lance-missiles (demande du joueur du 2026-10-22, P9_DESIGN §8.13) :
 * <ul>
 *   <li>contenu : liste de construction (762 / 662), masse, block entity {@code spacecraft:turret}, faces de convoyeur, munition
 *       (missile), réglage de portée borné à [16, 2 000] (800 par défaut, non sauvegardé), sauvegarde et compatibilité,
 *       propriétés logiques, rayon d'explosion une fois chargée ;</li>
 *   <li>tir automatique sur un monstre avec les missiles d'un cargo (missiles guidés vers lui, salve dosée, munitions comptées),
 *       sur un vaisseau étranger et jamais sur un vaisseau allié ni sur l'équipage ;</li>
 *   <li>endermen jamais visés, ni par elle ni par la tourelle gatling ; joueurs invisibles visés et blessés par les deux ;</li>
 *   <li>« Viser les mobs » (2026-12-26) : coupé, les deux tourelles laissent le monstre pour un joueur ou un vaisseau qu'elles ont le
 *       droit de viser ; actif sur une tourelle neuve ou d'avant le réglage, sauvegardé coupé, réglé par qui peut régler le bloc ;</li>
 *   <li>pas de tir sans munitions, sans énergie, sans ligne de vue (cage de bedrock), ni à travers sa propre coque ;</li>
 *   <li>recherche : un monstre en vue sous la butée basse de la tête est laissé pour un plus lointain qu'elle peut viser ; un
 *       monstre en vue derrière plus de six monstres masqués plus proches est trouvé (reprise de la recherche) ;</li>
 *   <li>loin des structures (lots seuls, chunks forcés) : portée respectée (monstre à 305 m ignoré par une tourelle réglée à
 *       300 m, abattu à 295 m ; missile sans cible éteint à 300 m), missile qui traverse des chunks chargés non simulés puis
 *       disparaît au bord des chunks chargés sans en charger, précision mesurée à 500, 1 000 et 2 000 m contre un vaisseau fixe
 *       puis en mouvement, coût de la recherche à 2 000 m dans un monde peuplé et de 100 missiles guidés en vol.</li>
 * </ul>
 */
public class MissileTurretGameTests {
	private static final String MISSILE = "spacecraft-test:weapons_missile";
	private static final String INVISIBLE = "spacecraft-test:weapons_invisible";
	private static final String MOBS = "spacecraft-test:weapons_mobs";
	private static final String RANGE = "spacecraft-test:weapons_missile_range";
	private static final String PERF = "spacecraft-test:weapons_missile_perf";
	/** Distance (blocs) entre la structure du test et sa zone de tir (vers +z : portée et précision ; vers −z : coût). */
	private static final int FAR = 3200;
	/** Hauteur des zones de tir au-dessus de la structure (en l'air : rien à heurter, place pour une cible qui monte et descend). */
	private static final int HEIGHT = 120;
	private static final UUID OWNER = UUID.fromString("5e5e5e5e-0000-4000-8000-000000000004");
	/** Hauteur relative des pieds d'un husk (1,95 m) centré à la hauteur du pivot d'une tourelle posée en y = 1. */
	private static final double PIVOT_FEET = 1.5 + 0.5 + TurretBlockEntity.PIVOT_HEIGHT - 1.95 / 2.0;

	private static BlockState turretState() {
		return ModBlocks.MISSILE_TURRET.defaultBlockState().setValue(SEBlock.FACING, Direction.UP);
	}

	/**
	 * Tourelle lance-missiles du monde en {@code pos} (relatif, monture vers le haut), posée par {@link #OWNER}, cargo de
	 * {@code missiles} missiles dessous, batterie pleine à l'ouest si {@code battery}.
	 */
	private static TurretBlockEntity turret(GameTestHelper helper, BlockPos pos, int missiles, boolean battery) {
		if (battery) {
			helper.setBlock(pos.west(), ModBlocks.BATTERY);
			BatteryBlockEntity cell = helper.getBlockEntity(pos.west(), BatteryBlockEntity.class);
			cell.setStored(cell.capacity());
		}
		helper.setBlock(pos.below(), ModBlocks.SMALL_CARGO_CONTAINER);
		if (missiles > 0) {
			helper.getBlockEntity(pos.below(), CargoContainerBlockEntity.class).setItem(0, new ItemStack(ModItems.MISSILE, missiles));
		}
		return placed(helper, pos, turretState());
	}

	/** Tourelle {@code state} en {@code pos}, posée par {@link #OWNER}, réglée à la plus petite portée. */
	private static TurretBlockEntity placed(GameTestHelper helper, BlockPos pos, BlockState state) {
		helper.setBlock(pos, state);
		TurretBlockEntity turret = helper.getBlockEntity(pos, TurretBlockEntity.class);
		turret.setPlacer(OWNER);
		turret.setRange(TurretBlockEntity.MIN_RANGE);
		return turret;
	}

	/** Monstre immobile (sans IA ni gravité, persistant), pieds au point relatif {@code relative}. */
	private static LivingEntity husk(GameTestHelper helper, Vec3 relative, boolean invulnerable) {
		return still(helper, EntityTypes.HUSK, relative, invulnerable);
	}

	private static LivingEntity still(GameTestHelper helper, EntityType<? extends Mob> type, Vec3 relative, boolean invulnerable) {
		Mob mob = helper.spawn(type, relative);
		mob.setNoAi(true);
		mob.setNoGravity(true);
		mob.setPersistenceRequired();
		mob.setInvulnerable(invulnerable);
		return mob;
	}

	/** Missiles restants d'une tourelle : cargo, emplacement et charge entamée. */
	private static int missilesLeft(CargoContainerBlockEntity cargo, TurretBlockEntity turret) {
		return TopologyTests.count(cargo, ModItems.MISSILE) + turret.ammoItems() + turret.loadedRounds();
	}

	private static void load(GameTestHelper helper, TurretBlockEntity turret, CompoundTag tag) {
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			turret.loadWithComponents(TagValueInput.create(reporter, helper.getLevel().registryAccess(), tag));
		}
	}

	/** Portée réglée comme par l'écran : validée par le schéma, puis appliquée ; portée retenue, ou vide si refusée. */
	private static Optional<Double> configure(TurretBlockEntity turret, double value) {
		return turret.schema().validate(TurretBlockEntity.FIELD_RANGE, new ConfigValue.Num(value)).map(normalized -> {
			turret.configure(null, TurretBlockEntity.FIELD_RANGE, normalized);
			return turret.range();
		});
	}

	/** Vaisseau de {@code size}³ blocs {@code state}, centre au point monde {@code center}, propriétaire {@code owner}. */
	private static ShipEntity cube(ServerLevel level, BlockState state, int size, Vec3 center, UUID owner, String name) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(size - 1, size - 1, size - 1), state);
		double half = size / 2.0;
		ShipEntity ship = ShipEntity.create(level, storage, BlockPos.containing(center.x - half, center.y - half, center.z - half));
		ship.setOwner(owner, name);
		if (!level.addFreshEntity(ship)) {
			throw new IllegalStateException("vaisseau refusé : " + name);
		}
		return ship;
	}

	/** Tous les blocs du vaisseau intacts (complets, à pleine intégrité) ? */
	private static boolean intact(ShipEntity ship, int size) {
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(size - 1, size - 1, size - 1))) {
			BlockState state = ship.getBlockState(pos);
			ConstructionState construction = ship.gridContext() == null ? null : ConstructionService.read(ship.gridContext(), pos);
			if (!BuildStage.isComplete(state) || construction == null
				|| construction.integrity() < ConstructionDefinitions.get(state.getBlock()).maxIntegrity() - 0.01F) {
				return false;
			}
		}
		return true;
	}

	// --- Contenu et réglages ---------------------------------------------------------------------------------------------

	/**
	 * Contenu : liste de construction à la SE (acier ×4, construction ×3, grille ×1, gros tube ×2, moteur ×3, ordinateur ×2 :
	 * 762 points, seuil 662), 3 t, 5 kW, block entity commune aux tourelles, monture sans convoyeur, munition missile (emplacement
	 * de 2) ; portée de 800 m neuve (non sauvegardée), bornée à [16, 2 000] par la méthode et par le schéma de l'écran, relue (1 500,
	 * sans clé → 800, 5 000 → 2 000) ; la tourelle gatling garde ses bornes ; propriétés {@code ammo}, {@code has_target},
	 * {@code status} ; chargée, elle est volatile (rayon 3,5 m avec un missile, 4 avec deux).
	 */
	@GameTest
	public void missileTurretIsDeclared(GameTestHelper helper) {
		Block block = ModBlocks.MISSILE_TURRET;
		ConstructionDefinition def = ConstructionDefinitions.get(block);
		helper.assertTrue(ConstructionDefinitions.isDeclared(block), "liste déclarée");
		helper.assertTrue(Math.abs(def.maxIntegrity() - 762.0F) < 1.0e-3 && Math.abs(def.criticalIntegrity() - 662.0F) < 1.0e-3,
			"intégrité " + def.maxIntegrity() + " / " + def.criticalIntegrity());
		helper.assertTrue(def.totalOf(ModItems.STEEL_PLATE) == 4 && def.totalOf(ModItems.CONSTRUCTION_COMPONENT) == 3
			&& def.totalOf(ModItems.METAL_GRID) == 1 && def.totalOf(ModItems.LARGE_STEEL_TUBE) == 2 && def.totalOf(ModItems.MOTOR) == 3
			&& def.totalOf(ModItems.COMPUTER) == 2, "composants à la SE");
		helper.assertValueEqual(BlockMass.of(block.defaultBlockState()), 3000.0, "masse");
		helper.assertValueEqual(BlockDefinitions.MISSILE_TURRET.idleMW(), 0.005, "5 kW");
		helper.assertTrue(ModBlocks.WEAPONS.contains(ModBlocks.MISSILE_TURRET_3X3X3) && !ModBlocks.WEAPONS.contains(block),
			"palette et onglet des armes : le successeur, une seule fois");
		helper.assertTrue(ModBlockEntities.TURRET.isValid(turretState()), "block entity spacecraft:turret");

		BlockPos pos = new BlockPos(2, 1, 2);
		helper.setBlock(pos, turretState());
		BlockState state = helper.getBlockState(pos);
		helper.assertTrue(!ConveyorConnectable.connects(state, Direction.UP) && ConveyorConnectable.connects(state, Direction.DOWN)
			&& ConveyorConnectable.connects(state, Direction.NORTH), "convoyeurs par toutes les faces sauf la monture");
		TurretBlockEntity turret = helper.getBlockEntity(pos, TurretBlockEntity.class);
		helper.assertValueEqual(turret.kind(), WeaponKind.MISSILE_TURRET, "arme");
		helper.assertTrue(turret.canPlaceItem(0, new ItemStack(ModItems.MISSILE)) && !turret.canPlaceItem(0, new ItemStack(ModItems.GATLING_AMMO)),
			"munition : missile");
		turret.setItem(0, new ItemStack(ModItems.MISSILE, 8));
		helper.assertValueEqual(turret.ammoItems(), 2, "emplacement borné à 2 missiles");
		helper.assertValueEqual(turret.range(), 800.0, "portée d'une tourelle neuve");
		CompoundTag fresh = turret.saveWithoutMetadata(helper.getLevel().registryAccess());
		helper.assertTrue(!fresh.contains(TurretBlockEntity.RANGE_KEY), "portée par défaut non sauvegardée : " + fresh);
		helper.assertTrue(turret.setRange(2000.0) && turret.range() == 2000.0, "réglée à 2 000 m");
		helper.assertTrue(!turret.setRange(2500.0) && turret.range() == 2000.0, "bornée à 2 000 m");
		helper.assertTrue(turret.setRange(3.0) && turret.range() == TurretBlockEntity.MIN_RANGE, "bornée à 16 m");
		helper.assertTrue(!turret.setRange(Double.NaN), "NaN refusé");
		helper.assertValueEqual(turret.shotRange(), TurretBlockEntity.MIN_RANGE, "missiles de la portée réglée");
		helper.assertValueEqual(configure(turret, 2000.0), Optional.of(2000.0), "2 000 m accepté par l'écran");
		helper.assertValueEqual(configure(turret, 2001.0), Optional.empty(), "au-delà de 2 000 m : refusé");
		helper.assertValueEqual(configure(turret, 15.0), Optional.empty(), "sous 16 m : refusé");
		var field = turret.schema().field(TurretBlockEntity.FIELD_RANGE);
		helper.assertTrue(field != null && field.max() == 2000.0 && field.min() == 16.0, "champ de portée [16, 2 000]");
		helper.assertValueEqual(field.nudge(1995.0, 1, true), 2000.0, "boutons bornés à 2 000");
		turret.setRange(1500.0);
		turret.setTargetShips(true);
		CompoundTag saved = turret.saveWithoutMetadata(helper.getLevel().registryAccess());
		turret.setRange(300.0);
		turret.setTargetShips(false);
		load(helper, turret, saved);
		helper.assertTrue(turret.range() == 1500.0 && turret.targetsShips() && turret.ammoItems() == 2, "relue : 1 500 m, vaisseaux, 2 missiles");
		CompoundTag legacy = saved.copy();
		legacy.remove(TurretBlockEntity.RANGE_KEY);
		load(helper, turret, legacy);
		helper.assertValueEqual(turret.range(), 800.0, "sans clé : 800 m");
		legacy.putDouble(TurretBlockEntity.RANGE_KEY, 5000.0);
		load(helper, turret, legacy);
		helper.assertValueEqual(turret.range(), 2000.0, "hors bornes : ramenée à 2 000 m");

		// La tourelle gatling garde ses bornes (portée de 96 m, au plus 1 000 m).
		BlockPos gatlingPos = new BlockPos(5, 1, 2);
		helper.setBlock(gatlingPos, ModBlocks.GATLING_TURRET.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
		TurretBlockEntity gatling = helper.getBlockEntity(gatlingPos, TurretBlockEntity.class);
		helper.assertTrue(gatling.kind() == WeaponKind.GATLING_TURRET && gatling.range() == 96.0, "tourelle gatling : 96 m par défaut");
		helper.assertTrue(gatling.setRange(1500.0) && gatling.range() == 1000.0, "tourelle gatling : au plus 1 000 m");

		for (String property : List.of("ammo", "has_target", "status")) {
			helper.assertTrue(PropertyRegistry.find(ModBlockEntities.TURRET, property) != null, "propriété " + property);
			helper.assertTrue(PropertyRegistry.read(turret, property).isPresent(), "propriété lue : " + property);
		}
		turret.clearContent();
		turret.consumeAmmunition();
		helper.assertValueEqual(CrashBlasts.blastRadius(turret), 0.0F, "vide : pas volatile");
		turret.setItem(0, new ItemStack(ModItems.MISSILE, 1));
		helper.assertValueEqual(CrashBlasts.blastRadius(turret), 3.5F, "un missile : rayon 3,5");
		turret.setItem(0, new ItemStack(ModItems.MISSILE, 2));
		helper.assertValueEqual(CrashBlasts.blastRadius(turret), 4.0F, "deux missiles : rayon 4");
		helper.succeed();
	}

	// --- Tir automatique -----------------------------------------------------------------------------------------------------

	/**
	 * Monstre à 7 m d'une tourelle du monde (batterie, cargo de 3 missiles) : elle le vise et tire jusqu'à l'abattre ; chaque
	 * missile est guidé vers lui et parcourt au plus la portée réglée ; salve dosée (jamais plus d'un missile en vol vers un
	 * monstre de 20 PV) ; munitions comptées au missile près (cargo, emplacement, charge entamée et coups tirés = 3).
	 */
	@GameTest(environment = MISSILE, maxTicks = 300)
	public void firesAtMonsterWithCargoMissiles(GameTestHelper helper) {
		TurretBlockEntity turret = turret(helper, new BlockPos(1, 1, 1), 3, true);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(new BlockPos(1, 0, 1), CargoContainerBlockEntity.class);
		LivingEntity target = husk(helper, new Vec3(6.5, 4.0, 6.5), false);
		int[] maxInFlight = {0};
		boolean[] guided = {false};
		double[] maxDistance = {0.0};
		helper.onEachTick(() -> {
			List<MissileEntity> flying = turret.missilesInFlight();
			maxInFlight[0] = Math.max(maxInFlight[0], flying.size());
			for (MissileEntity missile : flying) {
				if (missile.guidance() instanceof TurretTargeting.EntityTarget locked && locked.entity() == target) {
					guided[0] = true;
				}
				maxDistance[0] = Math.max(maxDistance[0], missile.maxDistance());
			}
			int fired = (int) turret.shotsFired();
			helper.assertValueEqual(missilesLeft(cargo, turret) + fired, 3, "bilan des missiles");
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(!target.isAlive(), "monstre pas encore abattu : " + turret.status() + ", " + turret.shotsFired()
				+ " missiles"))
			.thenExecuteAfter(5, () -> {
				helper.assertTrue(turret.shotsFired() >= 1, "la tourelle a tiré");
				helper.assertTrue(guided[0], "missile guidé vers le monstre");
				helper.assertValueEqual(maxDistance[0], turret.range(), "missiles de la portée réglée");
				helper.assertValueEqual(maxInFlight[0], 1, "salve dosée : un missile en vol à la fois contre 20 PV");
				helper.assertValueEqual(missilesLeft(cargo, turret), 3 - (int) turret.shotsFired(), "munitions consommées depuis le cargo");
			})
			.thenSucceed();
	}

	/**
	 * Enderman en vue, seul, à quelques blocs des deux tourelles chargées et alimentées : ni la gatling ni le lance-missiles ne le vise
	 * ni ne tire. Un autre monstre arrive, plus loin : les deux tirent sur lui.
	 */
	@GameTest(environment = MISSILE, maxTicks = 300)
	public void turretsIgnoreEndermen(GameTestHelper helper) {
		TurretBlockEntity missiles = turret(helper, new BlockPos(1, 1, 1), 3, true);
		// Même batterie pleine, même cargo ; munitions de gatling.
		BlockPos gatlingPos = new BlockPos(1, 1, 6);
		turret(helper, gatlingPos, 0, true);
		helper.getBlockEntity(gatlingPos.below(), CargoContainerBlockEntity.class).setItem(0, new ItemStack(ModItems.GATLING_AMMO, 2));
		TurretBlockEntity gatling = placed(helper, gatlingPos, ModBlocks.GATLING_TURRET.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
		LivingEntity enderman = still(helper, EntityTypes.ENDERMAN, new Vec3(4.5, 1.0, 3.5), true);
		LivingEntity[] husk = new LivingEntity[1];
		helper.startSequence()
			.thenExecuteAfter(80, () -> {
				for (TurretBlockEntity turret : List.of(missiles, gatling)) {
					Vec3 muzzle = turret.gridContext().toWorld(turret.muzzle());
					helper.assertTrue(TurretTargeting.lineOfSight(helper.getLevel(), muzzle, enderman.getBoundingBox().getCenter(), null), "enderman en vue");
					helper.assertValueEqual(turret.status(), WeaponStatus.SEARCHING, "chargée, alimentée, sans cible");
					helper.assertTrue(turret.target() == null && turret.shotsFired() == 0L, "enderman ignoré : " + turret.target() + ", " + turret.shotsFired());
				}
				husk[0] = husk(helper, new Vec3(6.5, 4.0, 3.5), true);
			})
			.thenWaitUntil(() -> {
				for (TurretBlockEntity turret : List.of(missiles, gatling)) {
					helper.assertTrue(turret.shotsFired() >= 1L, "pas encore de tir : " + turret.status());
					helper.assertTrue(turret.target() instanceof TurretTargeting.EntityTarget locked && locked.entity() == husk[0], "cible : " + turret.target());
				}
			})
			.thenExecute(() -> {
				missiles.setEnabled(false);
				gatling.setEnabled(false);
			})
			.thenSucceed();
	}

	/**
	 * Joueur invisible (demande du joueur du 2026-12-23) : l'effet d'invisibilité ne protège pas des tourelles. Un étranger invisible,
	 * seul en vue des deux tourelles chargées et alimentées, permises sur les joueurs par le serveur et par leur réglage : la gatling et
	 * le lance-missiles le visent, tirent sur lui et le blessent. Lot seul : son joueur serait une cible pour les tourelles des autres.
	 */
	@GameTest(environment = INVISIBLE, maxTicks = 300)
	public void turretsFireAtInvisiblePlayers(GameTestHelper helper) {
		WeaponSettings.turretsTargetPlayers = true;
		TurretBlockEntity missiles = turret(helper, new BlockPos(1, 1, 1), 3, true);
		BlockPos gatlingPos = new BlockPos(1, 1, 6);
		turret(helper, gatlingPos, 0, true);
		helper.getBlockEntity(gatlingPos.below(), CargoContainerBlockEntity.class).setItem(0, new ItemStack(ModItems.GATLING_AMMO, 2));
		TurretBlockEntity gatling = placed(helper, gatlingPos, ModBlocks.GATLING_TURRET.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
		List<TurretBlockEntity> turrets = List.of(gatling, missiles);
		turrets.forEach(turret -> {
			turret.setTargetPlayers(true);
			turret.setEnabled(false);
		});
		BlockPos feet = new BlockPos(6, 2, 4);
		helper.setBlock(feet.below(), Blocks.BEDROCK);
		ServerPlayer intruder = ConstructionTests.player(helper, GameType.SURVIVAL, feet, "intrus-" + UUID.randomUUID().toString().substring(0, 6));
		intruder.addEffect(new MobEffectInstance(MobEffects.INVISIBILITY, MobEffectInstance.INFINITE_DURATION));
		intruder.setInvisible(true);
		// Une tourelle à la fois : chacune doit viser et blesser à elle seule.
		var sequence = helper.startSequence().thenIdle(20);
		for (TurretBlockEntity turret : turrets) {
			sequence = sequence.thenExecute(() -> {
				intruder.setHealth(intruder.getMaxHealth());
				turret.setEnabled(true);
			}).thenWaitUntil(() -> {
				helper.assertTrue(intruder.isInvisible(), "joueur invisible");
				helper.assertTrue(turret.shotsFired() >= 1L, turret.kind() + " : pas encore de tir : " + turret.status());
				helper.assertTrue(turret.target() == null || turret.target() instanceof TurretTargeting.EntityTarget locked && locked.entity() == intruder,
					turret.kind() + " : cible " + turret.target());
				helper.assertTrue(intruder.getHealth() < intruder.getMaxHealth(), turret.kind() + " : joueur invisible pas encore blessé");
			}).thenExecute(() -> turret.setEnabled(false)).thenIdle(20);
		}
		sequence.thenExecute(() -> {
			WeaponSettings.turretsTargetPlayers = false;
			ConstructionTests.remove(helper, intruder);
		}).thenSucceed();
	}

	/**
	 * « Viser les mobs » coupé en pleine visée (demande du joueur du 2026-12-26), un monstre, un joueur étranger puis un vaisseau étranger en vue,
	 * du plus proche au plus loin. Chaque tourelle suit et tire le monstre ; coupée, elle le laisse et tire le joueur, que son réglage permet ;
	 * passée des joueurs aux vaisseaux, elle tire le vaisseau ; remise sur les mobs, elle tire de nouveau le monstre. À aucun tick elle ne suit
	 * le monstre quand le réglage est coupé. Une tourelle à la fois.
	 */
	@GameTest(environment = MOBS, maxTicks = 600)
	public void turretsWithoutMobsStillTargetPlayersAndShips(GameTestHelper helper) {
		WeaponSettings.turretsTargetPlayers = true;
		WeaponSettings.turretsTargetShips = true;
		TurretBlockEntity missiles = turret(helper, new BlockPos(1, 1, 1), 8, true);
		BlockPos gatlingPos = new BlockPos(1, 1, 6);
		turret(helper, gatlingPos, 0, true);
		helper.getBlockEntity(gatlingPos.below(), CargoContainerBlockEntity.class).setItem(0, new ItemStack(ModItems.GATLING_AMMO, 4));
		TurretBlockEntity gatling = placed(helper, gatlingPos, ModBlocks.GATLING_TURRET.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
		List<TurretBlockEntity> turrets = List.of(gatling, missiles);
		turrets.forEach(turret -> turret.setEnabled(false));
		LivingEntity mob = husk(helper, new Vec3(3.5, 4.5, 3.5), true);
		BlockPos feet = new BlockPos(6, 2, 4);
		helper.setBlock(feet.below(), Blocks.BEDROCK);
		ServerPlayer intruder = ConstructionTests.player(helper, GameType.SURVIVAL, feet, "intrus-" + UUID.randomUUID().toString().substring(0, 6));
		intruder.getAttribute(Attributes.MAX_HEALTH).setBaseValue(1024.0);
		ShipEntity stranger = cube(helper.getLevel(), Blocks.BEDROCK.defaultBlockState(), 2, helper.absoluteVec(new Vec3(6.0, 6.0, 3.0)), UUID.randomUUID(), "étranger");
		TestCleanups.always(helper, () -> {
			WeaponSettings.turretsTargetPlayers = false;
			WeaponSettings.turretsTargetShips = false;
			ConstructionTests.remove(helper, intruder);
			stranger.discard();
		});
		helper.onEachTick(() -> turrets.forEach(turret -> helper.assertTrue(turret.targetsMobs()
			|| !(turret.target() instanceof TurretTargeting.EntityTarget locked && locked.entity() == mob), turret.kind() + " : mob gardé, réglage coupé")));
		var sequence = helper.startSequence().thenIdle(20);
		for (TurretBlockEntity turret : turrets) {
			long[] shots = new long[1];
			Consumer<Object> firesAt = wanted -> {
				Object target = switch (turret.target()) {
					case TurretTargeting.EntityTarget entity -> entity.entity();
					case TurretTargeting.ShipTarget ship -> ship.ship();
					case null -> null;
				};
				helper.assertTrue(target == wanted && turret.shotsFired() > shots[0], turret.kind() + " : pas encore de tir sur " + wanted + ", cible " + target
					+ ", " + turret.status());
			};
			sequence = sequence.thenExecute(() -> {
				intruder.setHealth(intruder.getMaxHealth());
				turret.setTargetPlayers(true);
				turret.setEnabled(true);
			}).thenWaitUntil(() -> firesAt.accept(mob)).thenExecute(() -> {
				intruder.setHealth(intruder.getMaxHealth());
				shots[0] = turret.shotsFired();
				turret.setTargetMobs(false);
			}).thenWaitUntil(() -> {
				firesAt.accept(intruder);
				helper.assertTrue(intruder.getHealth() < intruder.getMaxHealth(), turret.kind() + " : joueur pas encore blessé");
			}).thenExecute(() -> {
				shots[0] = turret.shotsFired();
				turret.setTargetPlayers(false);
				turret.setTargetShips(true);
			}).thenWaitUntil(() -> firesAt.accept(stranger)).thenExecute(() -> {
				shots[0] = turret.shotsFired();
				turret.setTargetShips(false);
				turret.setTargetMobs(true);
			}).thenWaitUntil(() -> firesAt.accept(mob)).thenExecute(() -> turret.setEnabled(false)).thenIdle(20);
		}
		sequence.thenSucceed();
	}

	/**
	 * « Viser les mobs », pour chaque tourelle : actif et non sauvegardé sur une tourelle neuve ; coupé, sauvegardé et relu ; une sauvegarde d'avant le
	 * réglage, sans la clé, le relit actif. Réglé par l'écran comme les autres : par le poseur ; pas par un étranger (écran refusé, paquet forgé sans
	 * effet) ni par le poseur dans une zone protégée.
	 */
	@GameTest
	public void mobTargetingIsSavedAndNeedsRights(GameTestHelper helper) {
		ServerPlayer owner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 1, 4), "poseur-" + UUID.randomUUID().toString().substring(0, 6));
		ServerPlayer stranger = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(4, 1, 4), "intrus-" + UUID.randomUUID().toString().substring(0, 6));
		List<BlockPos> claims = new ArrayList<>();
		TestCleanups.always(helper, () -> {
			CameraLinkGameTests.DENIED_USE.removeAll(claims);
			for (ServerPlayer player : List.of(owner, stranger)) {
				player.closeContainer();
				ConstructionTests.remove(helper, player);
			}
		});
		int x = 2;
		for (Block block : List.of(ModBlocks.GATLING_TURRET, ModBlocks.MISSILE_TURRET)) {
			BlockPos pos = new BlockPos(x, 1, 2);
			x += 3;
			TurretBlockEntity turret = placed(helper, pos, block.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
			turret.setPlacer(owner.getUUID(), owner.getScoreboardName());
			turret.setTargetPlayers(true);
			helper.assertTrue(turret.targetsMobs(), "une tourelle neuve vise les mobs");
			CompoundTag legacy = turret.saveWithoutMetadata(helper.getLevel().registryAccess());
			helper.assertTrue(!legacy.contains(TurretBlockEntity.MOBS_KEY), "réglage d'usine non sauvegardé : " + legacy);

			BlockConfigService.resetRate(owner);
			BlockConfigService.resetRate(stranger);
			helper.assertTrue(!BlockConfigService.open(stranger, turret.gridContext(), turret.gridPos()), "écran ouvert par un étranger");
			helper.assertValueEqual(configureMobs(stranger, false), BlockConfigService.Outcome.NO_MENU, "paquet forgé par un étranger");
			helper.assertTrue(turret.targetsMobs(), "réglage changé par un étranger");
			helper.assertTrue(BlockConfigService.open(owner, turret.gridContext(), turret.gridPos()), "écran du poseur");
			BlockPos claimed = helper.absolutePos(pos);
			claims.add(claimed);
			CameraLinkGameTests.DENIED_USE.add(claimed);
			helper.assertValueEqual(configureMobs(owner, false), BlockConfigService.Outcome.DENIED, "zone protégée");
			helper.assertTrue(turret.targetsMobs(), "réglage changé dans une zone protégée");
			CameraLinkGameTests.DENIED_USE.remove(claimed);
			helper.assertValueEqual(configureMobs(owner, false), BlockConfigService.Outcome.CHANGED, "coupé par le poseur");
			helper.assertTrue(!turret.targetsMobs() && turret.targetsPlayers() && !turret.targetsShips(), "seul « Viser les mobs » a changé");
			helper.assertValueEqual(turret.configValue(TurretBlockEntity.FIELD_MOBS), new ConfigValue.Bool(false), "valeur montrée à l'écran");
			helper.assertValueEqual(configureMobs(owner, false), BlockConfigService.Outcome.UNCHANGED, "déjà coupé");

			CompoundTag saved = turret.saveWithoutMetadata(helper.getLevel().registryAccess());
			helper.assertValueEqual(saved.getBoolean(TurretBlockEntity.MOBS_KEY), Optional.of(false), "réglage coupé sauvegardé");
			load(helper, turret, legacy);
			helper.assertTrue(turret.targetsMobs() && turret.targetsPlayers(), "sauvegarde d'avant le réglage : mobs visés");
			load(helper, turret, saved);
			helper.assertTrue(!turret.targetsMobs() && turret.targetsPlayers(), "réglage coupé relu");
			helper.assertValueEqual(configureMobs(owner, true), BlockConfigService.Outcome.CHANGED, "remis par le poseur");
			helper.assertTrue(turret.targetsMobs(), "mobs visés de nouveau");
		}
		helper.succeed();
	}

	/** « Viser les mobs » reçu de ce joueur, comme depuis son écran ouvert. */
	private static BlockConfigService.Outcome configureMobs(ServerPlayer player, boolean value) {
		return BlockConfigService.onConfig(player, new BlockConfigPayload(player.containerMenu.containerId, TurretBlockEntity.FIELD_MOBS,
			new ConfigValue.Bool(value)));
	}

	/**
	 * Vaisseaux et équipage (cibles « joueurs » et « vaisseaux » permises par le serveur et la tourelle) : un vaisseau allié (même
	 * propriétaire), plus proche, et le propriétaire à pied, en vue, ne sont jamais visés (aucun tir en 40 ticks, et
	 * {@link TurretTargeting#find} les écarte) ; un étranger à pied serait visable ; un vaisseau d'un étranger posé ensuite est
	 * visé et touché, l'allié et l'équipage restent indemnes.
	 */
	@GameTest(environment = MISSILE, maxTicks = 300)
	public void firesAtStrangerShipNeverAtCrewOrAllies(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		WeaponSettings.turretsTargetShips = true;
		WeaponSettings.turretsTargetPlayers = true;
		TurretBlockEntity turret = turret(helper, new BlockPos(4, 1, 1), 3, true);
		turret.setTargetShips(true);
		turret.setTargetPlayers(true);
		ShipEntity ally = cube(level, TopologyTests.armor(), 2, helper.absoluteVec(new Vec3(1.0, 4.0, 5.0)), OWNER, "allié");
		ServerPlayer crew = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 3), "proprio", OWNER);
		ShipEntity[] stranger = new ShipEntity[1];
		helper.startSequence()
			.thenExecuteAfter(40, () -> {
				helper.assertValueEqual(turret.shotsFired(), 0L, "ni l'allié ni l'équipage ne sont visés");
				helper.assertValueEqual(turret.status(), WeaponStatus.SEARCHING, "en veille");
				Shooter shooter = Shooter.of(turret.gridContext(), turret, null);
				Vec3 pivot = turret.gridContext().toWorld(turret.pivot());
				Vec3 up = turret.gridContext().toWorldDir(turret.facing().getUnitVec3());
				helper.assertTrue(!TurretTargeting.stillValid(level, turret, shooter, pivot, up, new TurretTargeting.EntityTarget(crew)), "équipage");
				helper.assertTrue(!TurretTargeting.stillValid(level, turret, shooter, pivot, up, new TurretTargeting.ShipTarget(ally)), "allié");
				ServerPlayer intruder = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(6, 1, 3), "intrus-"
					+ UUID.randomUUID().toString().substring(0, 6));
				helper.assertTrue(TurretTargeting.stillValid(level, turret, shooter, pivot, up, new TurretTargeting.EntityTarget(intruder)),
					"un étranger à pied serait visable");
				ConstructionTests.remove(helper, intruder);
				stranger[0] = cube(level, TopologyTests.armor(), 2, helper.absoluteVec(new Vec3(7.0, 4.0, 6.0)), UUID.randomUUID(), "étranger");
				Vec3 muzzle = turret.gridContext().toWorld(turret.muzzle());
				TurretTargeting.Target found = TurretTargeting.find(level, turret, shooter, pivot, up, muzzle);
				helper.assertTrue(found instanceof TurretTargeting.ShipTarget ship && ship.ship() == stranger[0],
					"l'allié, plus proche, est écarté : " + found);
			})
			.thenWaitUntil(() -> helper.assertTrue(!intact(stranger[0], 2) || stranger[0].isRemoved(), "vaisseau étranger pas encore touché : "
				+ turret.status() + ", " + turret.shotsFired() + " missiles"))
			.thenExecuteAfter(10, () -> {
				helper.assertTrue(intact(ally, 2), "vaisseau allié indemne");
				helper.assertValueEqual(crew.getHealth(), crew.getMaxHealth(), "équipage indemne");
				ConstructionTests.remove(helper, crew);
				TopologyTests.children(helper, stranger[0]).forEach(ShipEntity::discard);
				stranger[0].discard();
				ally.discard();
			})
			.thenSucceed();
	}

	/**
	 * Pas de tir sans munitions ni énergie ni ligne de vue, contre un monstre invulnérable en vue : (A) cargo vide → « sans
	 * munitions » ; (B) sans batterie → « sans énergie » ; (C) chargée et alimentée, la tête dans une cage de bedrock → en veille.
	 * Aucun missile en 60 ticks ; la cage retirée, (C) tire.
	 */
	@GameTest(environment = MISSILE, maxTicks = 300)
	public void holdsFireWithoutAmmoPowerOrSight(GameTestHelper helper) {
		TurretBlockEntity empty = turret(helper, new BlockPos(1, 1, 1), 0, true);
		TurretBlockEntity unpowered = turret(helper, new BlockPos(1, 1, 6), 2, false);
		BlockPos cagedPos = new BlockPos(6, 1, 1);
		TurretBlockEntity caged = turret(helper, cagedPos, 2, true);
		List<BlockPos> cage = new ArrayList<>();
		for (BlockPos pos : BlockPos.betweenClosed(cagedPos.offset(-1, 1, -1), cagedPos.offset(1, 2, 1))) {
			if (!pos.equals(cagedPos.above())) {
				cage.add(pos.immutable());
			}
		}
		cage.forEach(pos -> helper.setBlock(pos, Blocks.BEDROCK));
		husk(helper, new Vec3(4.5, 4.0, 4.5), true);
		AABB area = helper.getBounds();
		helper.startSequence()
			.thenExecuteAfter(60, () -> {
				helper.assertValueEqual(empty.status(), WeaponStatus.NO_AMMO, "cargo vide");
				helper.assertValueEqual(unpowered.status(), WeaponStatus.NO_POWER, "sans batterie");
				helper.assertTrue(caged.status() == WeaponStatus.SEARCHING || caged.status() == WeaponStatus.BLOCKED, "en cage : " + caged.status());
				helper.assertTrue(empty.shotsFired() == 0 && unpowered.shotsFired() == 0 && caged.shotsFired() == 0, "aucun tir");
				helper.assertTrue(helper.getLevel().getEntitiesOfClass(MissileEntity.class, area).isEmpty(), "aucun missile");
				cage.forEach(pos -> helper.setBlock(pos, Blocks.AIR));
			})
			.thenWaitUntil(() -> helper.assertTrue(caged.shotsFired() >= 1, "la cage retirée, la tourelle tire : " + caged.status()))
			.thenExecute(() -> caged.setEnabled(false))
			.thenSucceed();
	}

	/**
	 * Butée basse (−10°) : tourelle perchée à 3 m, un monstre en vue au sol sous elle (−34°, du côté du canon au repos : rien entre
	 * eux), plus proche, et un autre à sa hauteur, plus loin. Le premier n'est ni retenu ni gardé ({@link TurretTargeting#stillValid} le refuse) : la tourelle tire sur le
	 * second. Avant, elle retenait le plus proche en vue, le suivait en butée sans jamais atteindre la tolérance de tir, et restait
	 * ainsi à jamais (premier échec de {@link #precisionAt500To2000m} : monstre resté au sol 123 m sous un couloir, à −14,7°).
	 */
	@GameTest(environment = MISSILE, maxTicks = 200)
	public void skipsTargetBelowPitchLimit(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		TurretBlockEntity turret = turret(helper, new BlockPos(1, 4, 6), 2, true);
		LivingEntity below = husk(helper, new Vec3(1.5, 1.0, 1.5), true);
		LivingEntity reachable = husk(helper, new Vec3(6.5, 4.0, 1.5), true);
		boolean[] guidedBelow = {false};
		helper.onEachTick(() -> {
			for (MissileEntity missile : turret.missilesInFlight()) {
				guidedBelow[0] |= missile.guidance() instanceof TurretTargeting.EntityTarget locked && locked.entity() == below;
			}
		});
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				Vec3 pivot = turret.gridContext().toWorld(turret.pivot());
				Vec3 up = turret.gridContext().toWorldDir(turret.facing().getUnitVec3());
				Vec3 muzzle = turret.gridContext().toWorld(turret.muzzle());
				Vec3 belowCenter = below.getBoundingBox().getCenter();
				helper.assertTrue(belowCenter.distanceTo(pivot) < reachable.getBoundingBox().getCenter().distanceTo(pivot), "le monstre du dessous est le plus proche");
				helper.assertTrue(TurretTargeting.lineOfSight(level, muzzle, belowCenter, null), "le monstre du dessous est en vue");
				Shooter shooter = Shooter.of(turret.gridContext(), turret, null);
				helper.assertTrue(!TurretTargeting.stillValid(level, turret, shooter, pivot, up, new TurretTargeting.EntityTarget(below)),
					"hors d'atteinte : pas gardé");
				helper.assertTrue(TurretTargeting.stillValid(level, turret, shooter, pivot, up, new TurretTargeting.EntityTarget(reachable)),
					"l'autre est atteignable");
			})
			.thenWaitUntil(() -> helper.assertTrue(turret.shotsFired() >= 1, "pas de tir sur le monstre atteignable : " + turret.status() + ", cible "
				+ turret.target()))
			.thenExecute(() -> {
				helper.assertTrue(turret.target() instanceof TurretTargeting.EntityTarget locked && locked.entity() == reachable, "cible : " + turret.target());
				helper.assertTrue(!guidedBelow[0], "aucun missile vers le monstre hors d'atteinte");
				turret.setEnabled(false);
			})
			.thenSucceed();
	}

	/**
	 * Reprise de la recherche : neuf monstres derrière un mur de bedrock (masqués, admis et atteignables : à hauteur du pivot, loin de
	 * la butée), plus proches qu'un monstre en vue. À moins de
	 * 200 m, une cible masquée redevient vérifiable à la recherche suivante : chaque recherche revérifiait les six plus proches et
	 * n'allait jamais plus loin. La recherche qui en manque reprend désormais après la dernière vérifiée : le monstre en vue est
	 * trouvé à la deuxième recherche et visé.
	 */
	@GameTest(environment = MISSILE, maxTicks = 200)
	public void findsVisibleTargetBehindManyMasked(GameTestHelper helper) {
		TurretBlockEntity turret = turret(helper, new BlockPos(1, 1, 1), 2, true);
		for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(2, 1, 0), new BlockPos(2, 3, 3))) {
			helper.setBlock(pos, Blocks.BEDROCK);
		}
		List<LivingEntity> masked = new ArrayList<>();
		for (int x = 3; x <= 5; x++) {
			for (int z = 0; z <= 2; z++) {
				masked.add(husk(helper, new Vec3(x + 0.5, PIVOT_FEET, z + 0.5), true));
			}
		}
		LivingEntity visible = husk(helper, new Vec3(1.5, PIVOT_FEET, 6.5), true);
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				Vec3 pivot = turret.gridContext().toWorld(turret.pivot());
				Vec3 up = turret.gridContext().toWorldDir(turret.facing().getUnitVec3());
				Vec3 muzzle = turret.gridContext().toWorld(turret.muzzle());
				Shooter shooter = Shooter.of(turret.gridContext(), turret, null);
				double visibleDistance = visible.getBoundingBox().getCenter().distanceTo(pivot);
				for (LivingEntity husk : masked) {
					Vec3 center = husk.getBoundingBox().getCenter();
					helper.assertTrue(center.distanceTo(pivot) < visibleDistance, "monstres masqués plus proches");
					helper.assertTrue(TurretTargeting.stillValid(helper.getLevel(), turret, shooter, pivot, up, new TurretTargeting.EntityTarget(husk)),
						"masqué admis et atteignable : " + center);
					helper.assertTrue(!TurretTargeting.lineOfSight(helper.getLevel(), muzzle, center, null), "masqué : " + center);
				}
				helper.assertTrue(TurretTargeting.lineOfSight(helper.getLevel(), muzzle, visible.getBoundingBox().getCenter(), null), "en vue");
			})
			.thenWaitUntil(() -> helper.assertTrue(turret.target() instanceof TurretTargeting.EntityTarget locked && locked.entity() == visible,
				"monstre en vue pas encore trouvé : " + turret.status() + ", " + turret.sightMemory().size() + " masqués retenus"))
			.thenWaitUntil(() -> helper.assertTrue(turret.shotsFired() >= 1, "pas encore de tir : " + turret.status()))
			.thenExecute(() -> turret.setEnabled(false))
			.thenSucceed();
	}

	/**
	 * Tourelle lance-missiles à bord : une armure de sa propre coque devant la tête, elle ne tire pas sur le monstre (pas de tir à
	 * travers sa coque) ; l'armure retirée, elle l'abat (sa propre construction n'est jamais abîmée par ses missiles).
	 */
	@GameTest(environment = MISSILE, maxTicks = 300)
	public void noFireThroughOwnHull(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(new BlockPos(0, 0, 0), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(1, 0, 0), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		storage.setBlockState(new BlockPos(2, 0, 0), turretState());
		BlockPos hull = new BlockPos(3, 1, 0);
		storage.setBlockState(new BlockPos(3, 0, 0), TopologyTests.armor());
		storage.setBlockState(hull, TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(0, 2, 2));
		ship.setOwner(OWNER, "proprio");
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, BlockPos.ZERO, BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		TopologyTests.hosted(helper, ship, new BlockPos(1, 0, 0), CargoContainerBlockEntity.class).setItem(0, new ItemStack(ModItems.MISSILE, 3));
		TurretBlockEntity turret = TopologyTests.hosted(helper, ship, new BlockPos(2, 0, 0), TurretBlockEntity.class);
		turret.setRange(TurretBlockEntity.MIN_RANGE);
		LivingEntity target = husk(helper, new Vec3(5.5, 2.4, 2.5), false);
		helper.startSequence()
			.thenExecuteAfter(40, () -> {
				helper.assertValueEqual(turret.shotsFired(), 0L, "pas de tir à travers sa propre coque");
				helper.assertValueEqual(target.getHealth(), target.getMaxHealth(), "monstre indemne derrière la coque");
				ship.gridContext().setBlockState(hull, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
			})
			.thenWaitUntil(() -> helper.assertTrue(!target.isAlive(), "monstre pas encore abattu : " + turret.status()))
			.thenExecuteAfter(5, () -> {
				helper.assertTrue(turret.shotsFired() >= 1, "tiré");
				helper.assertTrue(ship.getBlockState(new BlockPos(3, 0, 0)).is(ModBlocks.LIGHT_ARMOR_BLOCK)
					&& BuildStage.isComplete(ship.getBlockState(new BlockPos(3, 0, 0))), "sa propre coque n'est pas abîmée");
				ship.discard();
			})
			.thenSucceed();
	}

	// --- Portée et précision (loin des structures, chunks forcés) ------------------------------------------------------------

	/** Couloir de chunks forcés vers +x depuis {@code start}, sur {@code length} blocs (une rangée de chunks). */
	private static List<ChunkPos> lane(BlockPos start, int length) {
		List<ChunkPos> chunks = new ArrayList<>();
		for (int x = (start.getX() - 16) >> 4; x <= (start.getX() + length + 32) >> 4; x++) {
			chunks.add(new ChunkPos(x, start.getZ() >> 4));
		}
		return chunks;
	}

	/** Point de départ d'un couloir : au milieu de sa rangée de chunks (les missiles dispersés y restent). */
	private static BlockPos laneStart(BlockPos near) {
		return new BlockPos(near.getX(), near.getY(), (near.getZ() >> 4) * 16 + 8);
	}

	/**
	 * Tourelle lance-missiles du monde en {@code pos} (absolu, monture vers le haut), batterie pleine à l'ouest, cargo de
	 * {@code missiles} missiles dessous, posée par {@link #OWNER} ; arrêtée (le test la met en marche).
	 */
	private static TurretBlockEntity farTurret(ServerLevel level, BlockPos pos, int missiles) {
		level.setBlock(pos.west(), ModBlocks.BATTERY.defaultBlockState(), Block.UPDATE_ALL);
		level.setBlock(pos.below(), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(), Block.UPDATE_ALL);
		level.setBlock(pos, turretState(), Block.UPDATE_ALL);
		if (!(level.getBlockEntity(pos.west()) instanceof BatteryBlockEntity battery)
			|| !(level.getBlockEntity(pos.below()) instanceof CargoContainerBlockEntity cargo)
			|| !(level.getBlockEntity(pos) instanceof TurretBlockEntity turret)) {
			throw new IllegalStateException("tourelle de test incomplète en " + pos.toShortString());
		}
		battery.setStored(battery.capacity());
		cargo.setItem(0, new ItemStack(ModItems.MISSILE, missiles));
		turret.setPlacer(OWNER);
		turret.setEnabled(false);
		return turret;
	}

	private static void clearFarTurret(ServerLevel level, BlockPos pos) {
		for (BlockPos at : List.of(pos, pos.west(), pos.below())) {
			level.setBlock(at, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
		}
	}

	/**
	 * Portée respectée (tourelle réglée à 300 m, couloir de chunks forcés) : un monstre à 305 m est ignoré (aucun tir en 60
	 * ticks), le même à 295 m est abattu ; un missile dont la cible disparaît juste après le tir file tout droit et s'éteint à
	 * 300 m de parcours sans exploser (jamais vu au-delà de 300,7 m du pivot : bouche et tube compris).
	 */
	@GameTest(environment = RANGE, maxTicks = 1200)
	public void rangeRespected(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos turretPos = laneStart(helper.absolutePos(BlockPos.ZERO).offset(0, HEIGHT, FAR));
		List<ChunkPos> chunks = lane(turretPos, 330);
		TurretRangeGameTests.force(level, chunks, true);
		TurretBlockEntity[] turret = new TurretBlockEntity[1];
		Vec3[] pivot = new Vec3[1];
		Mob[] target = new Mob[1];
		MissileEntity[] orphan = new MissileEntity[1];
		double[] farthest = {0.0};
		helper.onEachTick(() -> {
			if (orphan[0] != null && !orphan[0].isRemoved()) {
				farthest[0] = Math.max(farthest[0], orphan[0].position().distanceTo(pivot[0]));
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(TurretRangeGameTests.ready(level, chunks, turretPos), "chunks du couloir pas encore chargés"))
			.thenExecute(() -> {
				turret[0] = farTurret(level, turretPos, 6);
				turret[0].setRange(300.0);
				pivot[0] = turret[0].gridContext().toWorld(turret[0].pivot());
				target[0] = TurretRangeGameTests.spawn(level, EntityTypes.HUSK, new Vec3(turretPos.getX() + 305.5, pivot[0].y - 0.975, turretPos.getZ() + 0.5));
				turret[0].setEnabled(true);
			})
			.thenExecuteAfter(60, () -> {
				helper.assertValueEqual(turret[0].shotsFired(), 0L, "monstre à 305 m ignoré");
				helper.assertValueEqual(turret[0].status(), WeaponStatus.SEARCHING, "en veille");
				target[0].setPos(turretPos.getX() + 295.5, target[0].getY(), target[0].getZ());
			})
			.thenWaitUntil(() -> helper.assertTrue(!target[0].isAlive(), "monstre à 295 m pas encore abattu : " + turret[0].status() + ", "
				+ turret[0].shotsFired() + " missiles"))
			.thenWaitUntil(() -> helper.assertTrue(turret[0].missilesInFlight().isEmpty(), "missiles encore en vol"))
			.thenExecute(() -> target[0] = TurretRangeGameTests.spawn(level, EntityTypes.HUSK,
				new Vec3(turretPos.getX() + 290.5, pivot[0].y - 0.975, turretPos.getZ() + 0.5)))
			.thenWaitUntil(() -> {
				List<MissileEntity> flying = turret[0].missilesInFlight();
				helper.assertTrue(!flying.isEmpty(), "pas encore de missile vers le monstre à 290 m");
				// Cible disparue juste après le tir : le missile perd son verrou et file tout droit.
				orphan[0] = flying.getFirst();
				target[0].discard();
				turret[0].setEnabled(false);
			})
			.thenWaitUntil(() -> helper.assertTrue(orphan[0].isRemoved(), "missile orphelin encore en vol"))
			.thenExecute(() -> {
				SpaceCraft.LOGGER.info("[MissileTurret] portée 300 m : missile orphelin éteint après {} m de parcours, vu au plus à {} m du pivot",
					String.format(Locale.ROOT, "%.2f", orphan[0].traveled()), String.format(Locale.ROOT, "%.2f", farthest[0]));
				helper.assertTrue(orphan[0].impact() == null, "éteint sans exploser : " + orphan[0].impact());
				helper.assertTrue(orphan[0].guidance() == null, "verrou perdu");
				helper.assertTrue(Math.abs(orphan[0].traveled() - 300.0) < 1.0e-6, "parcours de 300 m exactement : " + orphan[0].traveled());
				helper.assertTrue(farthest[0] <= 300.7 && farthest[0] > 280.0, "jamais au-delà de la portée : " + farthest[0] + " m");
				clearFarTurret(level, turretPos);
				TurretRangeGameTests.force(level, chunks, false);
			})
			.thenSucceed();
	}

	/**
	 * Missile qui sort des chunks simulés (P9_DESIGN §8.13) : tiré vers l'est dans deux chunks forcés, il continue de voler dans
	 * l'anneau de chunks chargés mais non simulés qui les borde (il s'y figeait avant le 2026-10-22), puis disparaît sans exploser
	 * au pas qui entrerait dans le premier chunk non chargé, qui ne l'est pas davantage après.
	 */
	@GameTest(environment = RANGE, maxTicks = 600)
	public void missileFliesThroughUnsimulatedChunksThenVanishes(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos lane = laneStart(helper.absolutePos(BlockPos.ZERO).offset(0, HEIGHT, FAR + 1600));
		int cx = lane.getX() >> 4;
		int cz = lane.getZ() >> 4;
		BlockPos start = new BlockPos(cx * 16 + 4, lane.getY(), lane.getZ());
		List<ChunkPos> forced = List.of(new ChunkPos(cx, cz), new ChunkPos(cx + 1, cz));
		TurretRangeGameTests.force(level, forced, true);
		MissileEntity[] missile = new MissileEntity[1];
		Vec3[] last = new Vec3[1];
		int[] unsimulatedSteps = {0};
		int[] firstUnloaded = {Integer.MAX_VALUE};
		helper.onEachTick(() -> {
			MissileEntity flying = missile[0];
			if (flying == null || flying.isRemoved()) {
				return;
			}
			Vec3 pos = flying.position();
			BlockPos at = BlockPos.containing(pos);
			if (!level.isPositionEntityTicking(at) && level.getChunkSource().getChunkNow(at.getX() >> 4, at.getZ() >> 4) != null && last[0] != null
				&& pos.x > last[0].x + 1.0) {
				unsimulatedSteps[0]++;
			}
			last[0] = pos;
		});
		helper.startSequence()
			.thenWaitUntil(() -> {
				helper.assertTrue(TurretRangeGameTests.ready(level, forced, start), "chunks forcés pas encore chargés");
				// L'anneau voisin (chargé, non simulé) avec ses entités ; le premier chunk non chargé au-delà.
				int x = cx + 2;
				while (level.getChunkSource().getChunkNow(x, cz) != null) {
					helper.assertTrue(level.areEntitiesLoaded(ChunkPos.pack(x, cz)), "entités de l'anneau pas encore chargées");
					x++;
				}
				helper.assertTrue(x >= cx + 3 && !level.isPositionEntityTicking(new BlockPos((cx + 2) * 16 + 8, start.getY(), start.getZ())),
					"anneau chargé non simulé attendu : premier chunk non chargé " + x);
				firstUnloaded[0] = x;
			})
			.thenExecute(() -> {
				missile[0] = MissileEntity.launch(level, Vec3.atCenterOf(start), new Vec3(50.0, 0.0, 0.0), BlockDefinitions.MISSILE, Shooter.anonymous());
				helper.assertTrue(missile[0] != null, "missile lancé");
			})
			.thenWaitUntil(() -> helper.assertTrue(missile[0].isRemoved(), "missile encore en vol"))
			.thenExecute(() -> {
				SpaceCraft.LOGGER.info("[MissileTurret] missile sorti des chunks simulés : {} pas dans des chunks chargés non simulés, disparu à x = {} "
					+ "(premier chunk non chargé à x = {}) après {} m", unsimulatedSteps[0], String.format(Locale.ROOT, "%.1f", last[0].x - start.getX()),
					firstUnloaded[0] * 16 - start.getX(), String.format(Locale.ROOT, "%.1f", missile[0].traveled()));
				helper.assertTrue(unsimulatedSteps[0] >= 2, "vole dans les chunks chargés non simulés : " + unsimulatedSteps[0] + " pas");
				helper.assertTrue(missile[0].impact() == null, "disparu sans exploser");
				helper.assertTrue(missile[0].traveled() < BlockDefinitions.MISSILE.range(), "avant sa portée");
				helper.assertTrue(last[0].x < firstUnloaded[0] * 16, "jamais entré dans un chunk non chargé : x = " + last[0].x);
				helper.assertTrue(level.getChunkSource().getChunkNow(firstUnloaded[0], cz) == null, "chunk suivant toujours non chargé");
				TurretRangeGameTests.force(level, forced, false);
			})
			.thenSucceed();
	}

	/** Un couloir de mesure de précision : tourelle, cible, missiles suivis, coups au but. */
	private static final class Lane {
		final double distance;
		final BlockPos turretPos;
		final List<ChunkPos> chunks;
		TurretBlockEntity turret;
		ShipEntity target;
		final Set<MissileEntity> missiles = new LinkedHashSet<>();
		long shotsAtStart;
		final List<String> results = new ArrayList<>();
		final int[] hits = new int[2];
		final int[] fired = new int[2];

		Lane(double distance, BlockPos turretPos) {
			this.distance = distance;
			this.turretPos = turretPos;
			this.chunks = lane(turretPos, (int) distance + 16);
		}

		Vec3 targetCenter(Vec3 pivot) {
			return new Vec3(turretPos.getX() + distance + 0.5, pivot.y, turretPos.getZ() + 0.5);
		}

		/** Missiles en vol de la tourelle notés (à chaque tick : un missile vit au moins 2,7 s). */
		void collect() {
			if (turret != null) {
				missiles.addAll(turret.missilesInFlight());
			}
		}

		/**
		 * Tourelle en défaut (message d'échec) : statut, missiles tirés, cible suivie (la sienne, celle d'un autre couloir, un autre
		 * vaisseau ou une entité), position relative et écart du canon. Le premier échec de ce test (2026-11, « 0 missiles,
		 * TRACKING ») ne disait pas qu'elle visait un monstre resté au sol sous le couloir.
		 */
		String describe(List<Lane> all) {
			TurretTargeting.Target tracked = turret.target();
			String status = turret.status() + ", " + (turret.shotsFired() - shotsAtStart) + " missiles" + (turret.powered() ? "" : ", non alimentée");
			if (tracked == null) {
				return status + ", aucune cible";
			}
			Vec3 rel = tracked.position().subtract(turret.gridContext().toWorld(turret.pivot()));
			String who = switch (tracked) {
				case TurretTargeting.ShipTarget ship when ship.ship() == target -> "sa cible";
				case TurretTargeting.ShipTarget ship -> all.stream().filter(other -> other.target == ship.ship()).findFirst()
					.map(other -> "cible du couloir " + (int) other.distance).orElse("vaisseau " + ship.ship().ownerName());
				case TurretTargeting.EntityTarget entity -> "entité " + entity.entity();
			};
			return String.format(Locale.ROOT, "%s, vise %s à (%.1f, %.1f, %.1f), écart %.2f°", status, who, rel.x, rel.y, rel.z,
				Math.toDegrees(TurretAim.angleBetween(turret.barrel(), rel)));
		}

		/** Missiles tirés et tous retombés (explosés ou éteints). */
		boolean done(int shots) {
			return turret.shotsFired() - shotsAtStart >= shots && missiles.stream().allMatch(Entity::isRemoved);
		}

		/** Bilan d'une phase : coups au but sur la cible (vaisseau touché), autres impacts, missiles éteints. */
		void score(int phase) {
			int hit = 0;
			int other = 0;
			int lost = 0;
			for (MissileEntity missile : missiles) {
				MissileEntity.Impact impact = missile.impact();
				if (impact == null) {
					lost++;
				} else if (impact.ship() == target) {
					hit++;
				} else {
					other++;
				}
			}
			hits[phase] = hit;
			fired[phase] = missiles.size();
			results.add(String.format(Locale.ROOT, "%s : %d/%d au but (autres impacts %d, éteints %d)", phase == 0 ? "fixe" : "en mouvement", hit,
				missiles.size(), other, lost));
			missiles.clear();
		}
	}

	/**
	 * Précision mesurée (P9_DESIGN §8.13) : trois couloirs parallèles de chunks forcés, à 500, 1 000 et 2 000 m (séparés de 320 m :
	 * entre eux, des chunks non chargés masquent les cibles voisines), une tourelle réglée juste au-delà de sa cible, un vaisseau
	 * d'un étranger de 3 × 3 × 3 blocs de bedrock (intouchable : il encaisse tous les coups sans changer de forme) ; six missiles
	 * contre la cible fixe, puis six contre la même cible qui monte à 10 m/s (en travers de la ligne de tir, dans la rangée de
	 * chunks du couloir). Coup au but : impact du missile sur le vaisseau visé.
	 */
	@GameTest(environment = RANGE, maxTicks = 3000)
	public void precisionAt500To2000m(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos base = helper.absolutePos(BlockPos.ZERO).offset(0, HEIGHT, FAR);
		int shots = 6;
		double climb = 10.0;
		List<Lane> lanes = new ArrayList<>();
		double[] distances = {500.0, 1000.0, 2000.0};
		for (int i = 0; i < distances.length; i++) {
			lanes.add(new Lane(distances[i], laneStart(base.offset(0, 0, 320 * (i + 1)))));
		}
		List<ChunkPos> chunks = new ArrayList<>();
		lanes.forEach(lane -> chunks.addAll(lane.chunks));
		TurretRangeGameTests.force(level, chunks, true);
		UUID stranger = UUID.randomUUID();
		BlockState bedrock = Blocks.BEDROCK.defaultBlockState();
		helper.onEachTick(() -> lanes.forEach(Lane::collect));
		helper.startSequence()
			.thenWaitUntil(() -> {
				for (Lane lane : lanes) {
					helper.assertTrue(TurretRangeGameTests.ready(level, lane.chunks, lane.turretPos), "chunks des couloirs pas encore chargés");
				}
			})
			.thenExecute(() -> {
				WeaponSettings.turretsTargetShips = true;
				for (Lane lane : lanes) {
					lane.turret = farTurret(level, lane.turretPos, shots);
					lane.turret.setRange(lane.distance + 20.0);
					lane.turret.setTargetShips(true);
					Vec3 pivot = lane.turret.gridContext().toWorld(lane.turret.pivot());
					lane.target = cube(level, bedrock, 3, lane.targetCenter(pivot), stranger, "cible-" + (int) lane.distance);
					lane.shotsAtStart = lane.turret.shotsFired();
					lane.turret.setEnabled(true);
				}
			})
			.thenWaitUntil(() -> {
				for (Lane lane : lanes) {
					helper.assertTrue(lane.done(shots), "cible fixe à " + lane.distance + " m : " + lane.describe(lanes));
				}
			})
			.thenExecute(() -> {
				for (Lane lane : lanes) {
					lane.score(0);
					// Phase en mouvement : la même cible, partie d'en dessous, monte à 10 m/s pendant les tirs et le vol.
					double duration = shots + MissileGuidance.interceptTime(new Vec3(lane.distance, 0.0, 0.0), Vec3.ZERO, 50.0, 300.0, 200.0, 60.0) + 3.0;
					Vec3 pivot = lane.turret.gridContext().toWorld(lane.turret.pivot());
					lane.target.discard();
					lane.target = cube(level, bedrock, 3, lane.targetCenter(pivot).add(0.0, -climb * duration / 2.0, 0.0), stranger,
						"cible-mobile-" + (int) lane.distance);
					lane.target.setVelocity(new Vector3d(0.0, climb, 0.0));
					if (level.getBlockEntity(lane.turretPos.below()) instanceof CargoContainerBlockEntity cargo) {
						cargo.setItem(0, new ItemStack(ModItems.MISSILE, shots));
					}
					lane.shotsAtStart = lane.turret.shotsFired();
				}
			})
			.thenWaitUntil(() -> {
				for (Lane lane : lanes) {
					helper.assertTrue(lane.done(shots), "cible mobile à " + lane.distance + " m : " + lane.describe(lanes));
				}
			})
			.thenExecute(() -> {
				StringBuilder table = new StringBuilder();
				for (Lane lane : lanes) {
					lane.score(1);
					table.append(String.format(Locale.ROOT, "%n  %4.0f m : %s ; %s", lane.distance, lane.results.get(0), lane.results.get(1)));
				}
				SpaceCraft.LOGGER.info("[MissileTurret] Précision (vaisseau de 3 × 3 × 3 m, guidage {}°/s, dispersion {}°, cible mobile à {} m/s) :{}",
					String.format(Locale.ROOT, "%.0f", Math.toDegrees(BlockDefinitions.MISSILE_GUIDANCE_TURN_RATE)), BlockDefinitions.MISSILE_TURRET.spreadDeg(),
					String.format(Locale.ROOT, "%.0f", climb), table);
				for (Lane lane : lanes) {
					for (int phase = 0; phase < 2; phase++) {
						helper.assertTrue(lane.fired[phase] == shots, lane.distance + " m : " + lane.fired[phase] + " missiles suivis");
						helper.assertTrue(lane.hits[phase] >= shots - 1, lane.distance + " m, " + lane.results.get(phase));
					}
					lane.turret.setEnabled(false);
					lane.target.discard();
					clearFarTurret(level, lane.turretPos);
				}
				TurretRangeGameTests.force(level, chunks, false);
			})
			.thenSucceed();
	}

	// --- Coût ----------------------------------------------------------------------------------------------------------------

	/**
	 * Coût à 2 000 m dans un monde peuplé, loin des autres tests (P9_DESIGN §8.13), sur le modèle de
	 * {@code TurretRangeGameTests#searchCostAt1000m} : 24 camps (chunks forcés) sur des cercles de 300, 800, 1 300 et 1 900 m, chacun
	 * avec 8 vaches et 3 monstres (anneau de 800 m : un vaisseau d'un étranger à la place des monstres) masqués par un mur de bedrock ;
	 * près des tourelles, 40 vaches et 10 monstres en cage ; un camp « en ligne » à 1 900 m vers l'est (6 monstres derrière un mur),
	 * relié aux tourelles par une rangée de chunks forcés. Aucune cible n'est visible.
	 * <ol>
	 *   <li>{@link TurretTargeting#find} appelé directement (médiane sur 200 appels, mémoire vidée) : toutes les cibles ; le camp en
	 *       ligne seul (6 lignes de vue de 1 900 m : pire cas) ; aucune cible admise ; une ligne de vue de 1 900 m seule ;</li>
	 *   <li>20 tourelles lance-missiles réglées à 2 000 m, camp en ligne seul : temps du combat des tourelles par tick (médiane sur 60
	 *       ticks) ;</li>
	 *   <li>100 missiles guidés en vol vers un vaisseau à 1 500 m dans la rangée forcée : fin de tick des armes (impacts tracés) par
	 *       tick, médiane tant qu'il en vole au moins 80 ; coût d'un calcul d'interception du guidage (100 000 appels).</li>
	 * </ol>
	 */
	@GameTest(environment = PERF, maxTicks = 2400)
	public void searchAndFlightCostAt2000m(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos center = laneStart(helper.absolutePos(BlockPos.ZERO).offset(0, 48, -FAR));
		// Rangée forcée de 48 m à l'ouest des tourelles (vaches, cage) jusqu'au camp en ligne à 1 900 m à l'est.
		List<ChunkPos> chunks = new ArrayList<>(lane(center.offset(-48, 0, 0), 1988));
		List<Vec3> camps = new ArrayList<>();
		double[] radii = {300.0, 800.0, 1300.0, 1900.0};
		for (int ring = 0; ring < radii.length; ring++) {
			for (int k = 0; k < 6; k++) {
				double angle = Math.toRadians(60.0 * k + 30.0 * ring + 15.0);
				int cx = (int) Math.floor((center.getX() + radii[ring] * Math.cos(angle)) / 16.0);
				int cz = (int) Math.floor((center.getZ() + radii[ring] * Math.sin(angle)) / 16.0);
				chunks.add(new ChunkPos(cx, cz));
				camps.add(new Vec3(cx * 16 + 8.5, center.getY(), cz * 16 + 8.5));
			}
		}
		Vec3 lineCamp = new Vec3(center.getX() + 1900.5, center.getY(), center.getZ() + 0.5);
		TurretRangeGameTests.force(level, chunks, true);
		List<Entity> spawned = new ArrayList<>();
		List<List<Entity>> hostiles = new ArrayList<>();
		for (int i = 0; i <= radii.length + 1; i++) {
			hostiles.add(new ArrayList<>());
		}
		List<TurretBlockEntity> turrets = new ArrayList<>();
		List<Long> samples = new ArrayList<>();
		List<Long> flightSamples = new ArrayList<>();
		List<MissileEntity> missiles = new ArrayList<>();
		ShipEntity[] flightTarget = new ShipEntity[1];
		UUID stranger = UUID.randomUUID();
		double[] measures = new double[6];
		int[] maxFlying = {0};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(TurretRangeGameTests.ready(level, chunks, center), "chunks des camps pas encore chargés"))
			.thenExecute(() -> {
				WeaponSettings.turretsTargetShips = true;
				BlockPos batteryPos = center.offset(-1, 0, 0);
				level.setBlock(batteryPos, ModBlocks.BATTERY.defaultBlockState(), Block.UPDATE_ALL);
				for (int x = 0; x < 5; x++) {
					for (int z = -2; z < 2; z++) {
						BlockPos pos = center.offset(x, 0, z);
						level.setBlock(pos, turretState(), Block.UPDATE_ALL);
						if (level.getBlockEntity(pos) instanceof TurretBlockEntity turret) {
							turret.setPlacer(OWNER);
							turret.setRange(2000.0);
							turret.setTargetShips(true);
							turrets.add(turret);
						}
					}
				}
				if (level.getBlockEntity(batteryPos) instanceof BatteryBlockEntity battery) {
					battery.setStored(battery.capacity());
				}
				// Près des tourelles, dans la rangée forcée et derrière elles (ouest) : rien ne coupe les lignes de vue vers l'est.
				for (int i = 0; i < 40; i++) {
					spawned.add(TurretRangeGameTests.spawn(level, EntityTypes.COW,
						new Vec3(center.getX() - 30.5 + (i % 8) * 3.0, center.getY(), center.getZ() - 6.5 + (i / 8) * 3.0)));
				}
				BlockPos cage = center.offset(-40, 0, 0);
				for (BlockPos pos : BlockPos.betweenClosed(cage.offset(-3, -1, -3), cage.offset(3, 4, 3))) {
					level.setBlock(pos, Blocks.BEDROCK.defaultBlockState(), Block.UPDATE_CLIENTS);
				}
				for (BlockPos pos : BlockPos.betweenClosed(cage.offset(-2, 0, -2), cage.offset(2, 3, 2))) {
					level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
				}
				for (int i = 0; i < 10; i++) {
					hostiles.getFirst().add(TurretRangeGameTests.spawn(level, EntityTypes.HUSK,
						new Vec3(cage.getX() - 1.5 + (i % 4), cage.getY(), cage.getZ() - 1.5 + (i / 4))));
				}
				Vec3 eye = Vec3.atCenterOf(center).add(0.0, 1.0, 0.0);
				for (int c = 0; c < camps.size(); c++) {
					Vec3 camp = camps.get(c);
					Vec3 dir = new Vec3(eye.x - camp.x, 0.0, eye.z - camp.z).normalize();
					Vec3 side = new Vec3(-dir.z, 0.0, dir.x);
					for (double u = -3.0; u <= 3.0; u += 0.5) {
						for (int v = -3; v <= 4; v++) {
							BlockPos at = BlockPos.containing(camp.add(dir.scale(4.5)).add(side.scale(u)).add(0.0, v, 0.0));
							for (BlockPos pos : List.of(at, at.east(), at.south())) {
								level.setBlock(pos, Blocks.BEDROCK.defaultBlockState(), Block.UPDATE_CLIENTS);
							}
						}
					}
					for (int i = 0; i < 8; i++) {
						spawned.add(TurretRangeGameTests.spawn(level, EntityTypes.COW, camp.add(side.scale(-2.0 + (i % 4) * 1.3)).add(dir.scale(-1.0 - (i / 4) * 1.5))));
					}
					if (c >= 6 && c < 12) {
						ShipBlockStorage storage = new ShipBlockStorage();
						for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 1, 1, 1)) {
							storage.setBlockState(pos.immutable(), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
						}
						ShipEntity ship = ShipEntity.create(level, storage, BlockPos.containing(camp.add(0.0, 0.5, 0.0)));
						ship.setOwner(stranger, "cible-" + c);
						helper.assertTrue(level.addFreshEntity(ship), "vaisseau ajouté");
						hostiles.get(c / 6 + 1).add(ship);
					} else {
						for (int i = 0; i < 3; i++) {
							hostiles.get(c / 6 + 1).add(TurretRangeGameTests.spawn(level, EntityTypes.HUSK, camp.add(side.scale(-1.0 + i))));
						}
					}
				}
				BlockPos wall = BlockPos.containing(lineCamp).offset(-5, 0, 0);
				for (BlockPos pos : BlockPos.betweenClosed(wall.offset(0, -3, -4), wall.offset(0, 4, 4))) {
					level.setBlock(pos, Blocks.BEDROCK.defaultBlockState(), Block.UPDATE_CLIENTS);
				}
				spawnLineCamp(level, lineCamp, hostiles.getLast());
				hostiles.forEach(spawned::addAll);
			})
			.thenExecuteAfter(5, () -> {
				TurretBlockEntity probe = turrets.getFirst();
				Shooter shooter = Shooter.of(probe.gridContext(), probe, null);
				Vec3 pivot = probe.gridContext().toWorld(probe.pivot());
				Vec3 muzzle = probe.gridContext().toWorld(probe.muzzle());
				int loaded = level.getEntitiesOfClass(LivingEntity.class, new AABB(pivot, pivot).inflate(2000.0)).size();
				helper.assertTrue(loaded >= 250, "monde peuplé : " + loaded + " entités vivantes à 2 km");
				Vec3 lineTarget = hostiles.getLast().getFirst().getBoundingBox().getCenter();
				WorldClip.Result clip = WorldClip.clip(level, muzzle, lineTarget);
				helper.assertTrue(!clip.unloaded() && clip.hit() != null && clip.hit().getLocation().x > lineCamp.x - 7.0,
					"ligne de vue de 1 900 m arrêtée par le mur du camp en ligne : " + (clip.hit() == null ? "rien" : clip.hit().getLocation())
						+ (clip.unloaded() ? " (chunk non chargé)" : ""));
				measures[0] = sightCost(level, muzzle, lineTarget);
				measures[1] = measure(helper, level, probe, shooter, pivot, muzzle, "2 000 m, toutes les cibles (cage à 10 m)", loaded);
				for (int group = 0; group < hostiles.size() - 1; group++) {
					hostiles.get(group).forEach(Entity::discard);
					hostiles.get(group).clear();
				}
				measures[2] = measure(helper, level, probe, shooter, pivot, muzzle, "2 000 m, camp en ligne seul (6 lignes de vue de 1 900 m)", loaded);
				hostiles.getLast().forEach(Entity::discard);
				hostiles.getLast().clear();
				measures[3] = measure(helper, level, probe, shooter, pivot, muzzle, "2 000 m, aucune cible admise (vaches seules)", loaded);
				SpaceCraft.LOGGER.info("[MissileTurretPerf] ligne de vue de 1 900 m à travers des chunks chargés : médiane {} ms",
					String.format(Locale.ROOT, "%.4f", measures[0]));
				for (int i = 1; i <= 3; i++) {
					helper.assertTrue(measures[i] < 1.0, "recherche : " + measures[i] + " ms (borne 1 ms)");
				}
				spawnLineCamp(level, lineCamp, hostiles.getLast());
				spawned.addAll(hostiles.getLast());
			})
			.thenExecuteAfter(20, () -> helper.assertTrue(turrets.stream().allMatch(turret -> turret.status() == WeaponStatus.SEARCHING
				|| turret.status() == WeaponStatus.NO_AMMO), "tourelles alimentées, sans cible visible : " + turrets.getFirst().status()))
			.thenExecuteFor(60, () -> samples.add(WeaponService.lastTurretNanos(level)))
			.thenExecute(() -> {
				List<Long> sorted = samples.stream().sorted().toList();
				measures[4] = sorted.get(sorted.size() / 2) / 1.0e6;
				SpaceCraft.LOGGER.info("[MissileTurretPerf] 20 tourelles à 2 000 m, camp en ligne seul (pire cas) : médiane {} ms, pire {} ms par tick",
					String.format(Locale.ROOT, "%.3f", measures[4]), String.format(Locale.ROOT, "%.3f", sorted.getLast() / 1.0e6));
				helper.assertTrue(measures[4] < 1.5, "20 tourelles à 2 000 m : " + measures[4] + " ms (borne 1,5 ms)");
				turrets.forEach(turret -> turret.setEnabled(false));
				flightTarget[0] = cube(level, Blocks.BEDROCK.defaultBlockState(), 3, new Vec3(center.getX() + 1500.5, center.getY() + 10.5,
					center.getZ() + 0.5), stranger, "cible-vol");
			})
			.thenExecuteFor(10, () -> {
				TurretBlockEntity probe = turrets.getFirst();
				Shooter shooter = Shooter.of(probe.gridContext(), probe, null);
				Vec3 from = new Vec3(center.getX() + 6.5, center.getY() + 10.5, center.getZ() + 0.5);
				TurretTargeting.Target target = new TurretTargeting.ShipTarget(flightTarget[0]);
				for (int i = 0; i < 10; i++) {
					Vec3 dir = new Vec3(1.0, 0.0, (i - 4.5) * 0.0005).normalize();
					MissileEntity missile = MissileEntity.launch(level, from.add(0.0, 0.0, (i - 4.5) * 0.3), dir.scale(50.0), BlockDefinitions.MISSILE_TURRET,
						shooter, 2000.0, target);
					helper.assertTrue(missile != null, "missile lancé");
					missiles.add(missile);
				}
			})
			.thenExecuteFor(100, () -> {
				int flying = (int) missiles.stream().filter(missile -> !missile.isRemoved()).count();
				maxFlying[0] = Math.max(maxFlying[0], flying);
				if (flying >= 80) {
					flightSamples.add(WeaponService.lastTickNanos(level));
				}
			})
			.thenExecute(() -> {
				helper.assertTrue(maxFlying[0] >= 95 && flightSamples.size() >= 40, "100 missiles en vol : " + maxFlying[0] + ", " + flightSamples.size() + " ticks");
				helper.assertTrue(missiles.stream().allMatch(missile -> missile.isRemoved() || missile.guidance() != null), "tous guidés en vol");
				List<Long> sorted = flightSamples.stream().sorted().toList();
				measures[5] = sorted.get(sorted.size() / 2) / 1.0e6;
				double guidance = guidanceCost();
				SpaceCraft.LOGGER.info("[MissileTurretPerf] {} missiles guidés en vol : fin de tick des armes médiane {} ms, pire {} ms sur {} ticks ; "
					+ "calcul d'interception du guidage {} µs", maxFlying[0], String.format(Locale.ROOT, "%.3f", measures[5]),
					String.format(Locale.ROOT, "%.3f", sorted.getLast() / 1.0e6), sorted.size(), String.format(Locale.ROOT, "%.3f", guidance));
				helper.assertTrue(measures[5] < 3.0, "100 missiles en vol : " + measures[5] + " ms (borne 3 ms)");
				helper.assertTrue(guidance < 2.0, "guidage : " + guidance + " µs (borne 2 µs)");
			})
			.thenWaitUntil(() -> helper.assertTrue(missiles.stream().allMatch(Entity::isRemoved), "missiles encore en vol"))
			.thenExecute(() -> {
				long hits = missiles.stream().filter(missile -> missile.impact() != null && missile.impact().ship() == flightTarget[0]).count();
				SpaceCraft.LOGGER.info("[MissileTurretPerf] {} missiles sur 100 au but à 1 500 m", hits);
				helper.assertTrue(hits >= 95, "missiles au but : " + hits);
				spawned.forEach(Entity::discard);
				flightTarget[0].discard();
				for (TurretBlockEntity turret : turrets) {
					level.setBlock(turret.getBlockPos(), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
				}
				TurretRangeGameTests.force(level, chunks, false);
			})
			.thenSucceed();
	}

	/** Six monstres du camp en ligne, derrière son mur. */
	private static void spawnLineCamp(ServerLevel level, Vec3 camp, List<Entity> into) {
		for (int i = 0; i < 6; i++) {
			into.add(TurretRangeGameTests.spawn(level, EntityTypes.HUSK, camp.add(i / 3, 0.0, -1.5 + (i % 3) * 1.5)));
		}
	}

	/** Médiane (ms) de 200 lignes de vue {@code from} → {@code to}, après 50 de chauffe. */
	private static double sightCost(ServerLevel level, Vec3 from, Vec3 to) {
		List<Long> times = new ArrayList<>();
		for (int i = 0; i < 250; i++) {
			long start = System.nanoTime();
			TurretTargeting.lineOfSight(level, from, to, null);
			long elapsed = System.nanoTime() - start;
			if (i >= 50) {
				times.add(elapsed);
			}
		}
		return times.stream().sorted().toList().get(times.size() / 2) / 1.0e6;
	}

	/** Médiane (ms) de 200 appels de {@link TurretTargeting#find}, mémoire des cibles masquées vidée ; aucune cible visible. */
	private static double measure(GameTestHelper helper, ServerLevel level, TurretBlockEntity probe, Shooter shooter, Vec3 pivot, Vec3 muzzle,
		String label, int loaded) {
		Vec3 up = probe.gridContext().toWorldDir(probe.facing().getUnitVec3());
		List<Long> times = new ArrayList<>();
		for (int i = 0; i < 250; i++) {
			probe.sightMemory().clear();
			long start = System.nanoTime();
			TurretTargeting.Target found = TurretTargeting.find(level, probe, shooter, pivot, up, muzzle);
			long elapsed = System.nanoTime() - start;
			helper.assertTrue(found == null, "toutes les cibles sont masquées (" + label + ") : " + found);
			if (i >= 50) {
				times.add(elapsed);
			}
		}
		List<Long> sorted = times.stream().sorted().toList();
		double median = sorted.get(sorted.size() / 2) / 1.0e6;
		SpaceCraft.LOGGER.info("[MissileTurretPerf] recherche à {} : médiane {} ms, p90 {} ms, pire {} ms ({} entités vivantes à 2 km)", label,
			String.format(Locale.ROOT, "%.4f", median), String.format(Locale.ROOT, "%.4f", sorted.get(sorted.size() * 9 / 10) / 1.0e6),
			String.format(Locale.ROOT, "%.4f", sorted.getLast() / 1.0e6), loaded);
		return median;
	}

	/** Coût moyen (µs) d'un calcul d'interception du guidage (cible en travers à 1 500 m, missile en croisière), 100 000 appels. */
	private static double guidanceCost() {
		double sink = 0.0;
		for (int i = 0; i < 20_000; i++) {
			sink += MissileGuidance.interceptTime(new Vec3(1500.0, i * 1.0e-3, 3.0), new Vec3(0.0, 10.0, 5.0), 200.0, 300.0, 200.0, 60.0);
		}
		long start = System.nanoTime();
		for (int i = 0; i < 100_000; i++) {
			sink += MissileGuidance.interceptTime(new Vec3(1500.0 - i * 1.0e-3, 2.0, 3.0), new Vec3(0.0, 10.0, 5.0), 200.0, 300.0, 200.0, 60.0);
		}
		double micros = (System.nanoTime() - start) / 1.0e3 / 100_000;
		if (Double.isNaN(sink)) {
			throw new IllegalStateException("interception impossible");
		}
		return micros;
	}
}
