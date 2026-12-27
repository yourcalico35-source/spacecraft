package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.BulletSystem;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.TurretAim;
import com.spacecraft.combat.TurretBlockEntity;
import com.spacecraft.combat.TurretTargeting;
import com.spacecraft.combat.WeaponService;
import com.spacecraft.combat.WeaponSettings;
import com.spacecraft.combat.WeaponStatus;
import com.spacecraft.combat.WorldClip;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Tourelle gatling à portée réglable jusqu'à 1 000 m (demande du joueur du 2026-10-22, P9_DESIGN §8.12) :
 * <ul>
 *   <li>réglage borné à [16, 1 000] (méthode, schéma de l'écran générique, sauvegarde) ; 96 m pour une tourelle neuve et pour une
 *       tourelle sauvegardée sans clé {@code range} ; balles de la portée réglée ;</li>
 *   <li>tirs à longue distance (lot seul {@code weapons_range}, à {@value #FAR} blocs des structures de test, chunks de la ligne
 *       de tir forcés) : réglée à 300 m, elle touche un monstre à 250 m et ses balles s'éteignent avant 300 m (un ghast témoin à
 *       320 m, dans le cône de dispersion, reste indemne) ; réglée à 1 000 m, elle anticipe un ghast qui file à 2 m/s à 900 m
 *       (2,25 s de vol) et le touche ;</li>
 *   <li>coût de la recherche à 1 000 m (lot seul {@code weapons_range_perf}) dans un monde peuplé : ≈ 300 entités et 6
 *       vaisseaux chargés jusqu'à 900 m, toutes les cibles masquées (pire cas : 6 lignes de vue longues par recherche).</li>
 * </ul>
 * Les cibles sont posées loin des autres tests : à 1 000 m, une tourelle verrait les monstres de tout le reste du lot.
 */
public class TurretRangeGameTests {
	private static final String RANGE = "spacecraft-test:weapons_range";
	private static final String RANGE_PERF = "spacecraft-test:weapons_range_perf";
	/** Distance (blocs) entre la structure du test et la zone de tir : aucune cible étrangère à 1 km. */
	private static final int FAR = 2400;
	private static final int HEIGHT = 48;
	private static final UUID OWNER = UUID.fromString("5e5e5e5e-0000-4000-8000-000000000003");

	private static BlockState turretState() {
		return ModBlocks.GATLING_TURRET.defaultBlockState().setValue(SEBlock.FACING, Direction.UP);
	}

	// --- Réglage et sauvegarde -------------------------------------------------------------------------------------------

	/**
	 * Portée : 96 m neuve (aucune clé sauvegardée), réglable de 16 à 1 000 par la méthode et par le schéma de l'écran (au mètre près,
	 * hors bornes refusé), boutons −/+ par 10 m posés sur les dizaines ; sauvegarde relue (750), compatibilité : sans clé → 96,
	 * ancienne portée (40) gardée, valeur hors bornes ramenée à 1 000 ; les balles de la tourelle parcourent sa portée.
	 */
	@GameTest
	public void rangeSettingBoundedAndSaved(GameTestHelper helper) {
		BlockPos pos = new BlockPos(1, 1, 1);
		helper.setBlock(pos, turretState());
		TurretBlockEntity turret = helper.getBlockEntity(pos, TurretBlockEntity.class);
		helper.assertValueEqual(turret.range(), 96.0, "portée d'une tourelle neuve");
		helper.assertValueEqual(TurretBlockEntity.DEFAULT_RANGE, 96.0, "portée par défaut");
		helper.assertValueEqual(TurretBlockEntity.MAX_RANGE, 1000.0, "portée maximale");
		CompoundTag fresh = turret.saveWithoutMetadata(helper.getLevel().registryAccess());
		helper.assertTrue(!fresh.contains(TurretBlockEntity.RANGE_KEY), "portée par défaut non sauvegardée : " + fresh);

		helper.assertTrue(turret.setRange(1000.0) && turret.range() == 1000.0, "réglée à 1 000 m");
		helper.assertTrue(!turret.setRange(1500.0) && turret.range() == 1000.0, "bornée à 1 000 m");
		helper.assertTrue(turret.setRange(5.0) && turret.range() == TurretBlockEntity.MIN_RANGE, "bornée à 16 m");
		helper.assertTrue(!turret.setRange(Double.NaN) && turret.range() == TurretBlockEntity.MIN_RANGE, "NaN refusé");
		helper.assertValueEqual(turret.shotRange(), TurretBlockEntity.MIN_RANGE, "balles de la portée réglée");

		// Schéma de l'écran générique (et de tout réglage par BlockConfigPayload) : au mètre près, hors bornes refusé.
		helper.assertValueEqual(configure(turret, 1000.0), Optional.of(1000.0), "1 000 m accepté");
		helper.assertValueEqual(configure(turret, 250.4), Optional.of(250.0), "ramené au mètre");
		helper.assertValueEqual(configure(turret, 1001.0), Optional.empty(), "au-delà de 1 000 m : refusé");
		helper.assertValueEqual(configure(turret, 15.0), Optional.empty(), "sous 16 m : refusé");
		helper.assertValueEqual(turret.range(), 250.0, "portée réglée par le schéma");
		var field = turret.schema().field(TurretBlockEntity.FIELD_RANGE);
		helper.assertTrue(field != null, "champ de portée");
		helper.assertValueEqual(field.nudge(96.0, 1, false), 100.0, "+ depuis 96 : 100");
		helper.assertValueEqual(field.nudge(96.0, -1, false), 90.0, "− depuis 96 : 90");
		helper.assertValueEqual(field.nudge(100.0, 1, true), 200.0, "Maj + : 100 m de plus");
		helper.assertValueEqual(field.nudge(995.0, 1, true), 1000.0, "borné à 1 000");
		helper.assertValueEqual(field.nudge(20.0, -1, false), 16.0, "borné à 16");

		turret.setRange(750.0);
		CompoundTag saved = turret.saveWithoutMetadata(helper.getLevel().registryAccess());
		turret.setRange(300.0);
		load(helper, turret, saved);
		helper.assertValueEqual(turret.range(), 750.0, "750 m relus");
		CompoundTag legacy = saved.copy();
		legacy.remove(TurretBlockEntity.RANGE_KEY);
		load(helper, turret, legacy);
		helper.assertValueEqual(turret.range(), 96.0, "sauvegarde sans clé : 96 m");
		legacy.putDouble(TurretBlockEntity.RANGE_KEY, 40.0);
		load(helper, turret, legacy);
		helper.assertValueEqual(turret.range(), 40.0, "ancienne portée gardée");
		legacy.putDouble(TurretBlockEntity.RANGE_KEY, 5000.0);
		load(helper, turret, legacy);
		helper.assertValueEqual(turret.range(), 1000.0, "portée hors bornes ramenée à 1 000 m");
		helper.succeed();
	}

	/** Réglage de la portée comme par l'écran : validé par le schéma, puis appliqué ; portée retenue, ou vide si refusé. */
	private static Optional<Double> configure(TurretBlockEntity turret, double value) {
		return turret.schema().validate(TurretBlockEntity.FIELD_RANGE, new ConfigValue.Num(value)).map(normalized -> {
			turret.configure(null, TurretBlockEntity.FIELD_RANGE, normalized);
			return turret.range();
		});
	}

	private static void load(GameTestHelper helper, TurretBlockEntity turret, CompoundTag tag) {
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			turret.loadWithComponents(TagValueInput.create(reporter, helper.getLevel().registryAccess(), tag));
		}
	}

	// --- Tirs à longue distance -----------------------------------------------------------------------------------------

	/**
	 * Tourelle du monde à {@value #FAR} blocs de la structure, tir vers l'est le long d'une rangée de chunks forcés :
	 * <ol>
	 *   <li>dernier pas raccourci : deux balles de portée 250 m (12,5 ticks à 400 m/s) tirées droit, sans dispersion, sur un monstre
	 *       à 245 m (touché) et sur un autre à 255 m (indemne : un dernier pas entier les mènerait à 260 m) ;</li>
	 *   <li>portée 300 m : un monstre à 250 m est touché ; aucune balle n'est jamais vue au-delà de 301 m du pivot (bouche à 1 m),
	 *       elles dépassent 260 m (au-delà de la cible), et un ghast témoin à 320 m, derrière la cible dans le cône de dispersion
	 *       (≈ 45 % des balles le toucheraient), reste indemne ;</li>
	 *   <li>portée 1 000 m : un ghast à 900 m qui file à 2 m/s en travers est visé au point d'interception exact
	 *       ({@link TurretAim#intercept}, 2,25 s de vol : ≈ 0,29° d'avance) et touché.</li>
	 * </ol>
	 */
	@GameTest(environment = RANGE, maxTicks = 3000)
	public void longRangeShots(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos turretPos = helper.absolutePos(BlockPos.ZERO).offset(FAR, HEIGHT, 0);
		List<ChunkPos> line = new ArrayList<>();
		for (int x = (turretPos.getX() - 16) >> 4; x <= (turretPos.getX() + 960) >> 4; x++) {
			line.add(new ChunkPos(x, turretPos.getZ() >> 4));
		}
		force(level, line, true);
		TurretBlockEntity[] turret = new TurretBlockEntity[1];
		Vec3[] pivot = new Vec3[1];
		LivingEntity[] near = new LivingEntity[1];
		LivingEntity[] witness = new LivingEntity[1];
		LivingEntity[] far = new LivingEntity[1];
		LivingEntity[] lastStep = new LivingEntity[2];
		double[] maxBullet = {0.0};
		long[] shotsAtStart = {0L};
		// Phase 1 : balles observées ; phase 2 : ghast en mouvement et anticipation mesurée.
		int[] phase = {0};
		double[] lane = {0.0};
		double[] step = {0.1};
		int[] sameDirection = {0};
		List<Double> aimErrors = new ArrayList<>();
		List<Double> leads = new ArrayList<>();
		helper.onEachTick(() -> {
			if (phase[0] == 1 && pivot[0] != null) {
				BulletSystem bullets = WeaponService.bullets(level);
				for (int i = 0; i < bullets.size(); i++) {
					maxBullet[0] = Math.max(maxBullet[0], bullets.position(i).distanceTo(pivot[0]));
				}
			} else if (phase[0] == 2 && far[0] != null && far[0].isAlive()) {
				// Mesure avant de déplacer : la tourelle a visé la position courante (fin du tick du niveau).
				Vec3 center = far[0].getBoundingBox().getCenter();
				if (turret[0].status() == WeaponStatus.FIRING && sameDirection[0] >= 5) {
					Vec3 velocity = new Vec3(0.0, 0.0, step[0] * 20.0);
					Vec3 aim = TurretAim.intercept(pivot[0], Vec3.ZERO, center, velocity, turret[0].definition().muzzleSpeed());
					aimErrors.add(Math.toDegrees(TurretAim.angleBetween(turret[0].barrel(), aim.subtract(pivot[0]))));
					leads.add(Math.toDegrees(TurretAim.angleBetween(aim.subtract(pivot[0]), center.subtract(pivot[0]))));
				}
				lane[0] += step[0];
				sameDirection[0]++;
				if (Math.abs(lane[0]) > 8.0) {
					step[0] = -step[0];
					lane[0] += 2.0 * step[0];
					sameDirection[0] = 0;
				}
				Vec3 feet = far[0].position();
				far[0].setPos(feet.x, feet.y, turretPos.getZ() + 0.5 + lane[0]);
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(level, line, turretPos), "chunks de la ligne de tir pas encore chargés"))
			.thenExecute(() -> {
				turret[0] = worldTurret(level, turretPos, 6);
				turret[0].setEnabled(false);
				pivot[0] = turret[0].gridContext().toWorld(turret[0].pivot());
				Shooter shooter = Shooter.of(turret[0].gridContext(), turret[0], null);
				for (int i = 0; i < 2; i++) {
					lastStep[i] = spawn(level, EntityTypes.HUSK, new Vec3(turretPos.getX() + 245.5 + 10.0 * i, pivot[0].y - 0.975, turretPos.getZ() + 0.5 + 3.0 * i));
					Vec3 dir = lastStep[i].getBoundingBox().getCenter().subtract(pivot[0]).normalize();
					helper.assertTrue(WeaponService.bullets(level).add(pivot[0], dir.scale(400.0), BlockDefinitions.GATLING_TURRET, shooter, 250.0),
						"balle ajoutée");
				}
			})
			.thenWaitUntil(() -> helper.assertTrue(WeaponService.bullets(level).size() == 0, "balles de 250 m encore en vol"))
			.thenExecute(() -> {
				helper.assertTrue(lastStep[0].getHealth() < lastStep[0].getMaxHealth(), "monstre à 245 m touché par une balle de 250 m");
				helper.assertValueEqual(lastStep[1].getHealth(), lastStep[1].getMaxHealth(), "monstre à 255 m hors de portée de la balle");
				lastStep[0].discard();
				lastStep[1].discard();
				turret[0].setRange(300.0);
				turret[0].setEnabled(true);
				// Cible à 250 m, centre à la hauteur du pivot ; témoin à 320 m derrière elle (hors portée : jamais visé).
				near[0] = spawn(level, EntityTypes.HUSK, new Vec3(turretPos.getX() + 250.5, pivot[0].y - 0.975, turretPos.getZ() + 0.5));
				// 200 PV : 40 balles (4 PV chacune) ne la tuent jamais, la tourelle tire donc ses 40 coups (témoin).
				AttributeInstance health = near[0].getAttribute(Attributes.MAX_HEALTH);
				if (health != null) {
					health.setBaseValue(200.0);
				}
				near[0].setHealth(200.0F);
				witness[0] = spawn(level, EntityTypes.GHAST, new Vec3(turretPos.getX() + 322.5, pivot[0].y - 2.0, turretPos.getZ() + 0.5));
				phase[0] = 1;
			})
			.thenWaitUntil(() -> helper.assertTrue(near[0].getHealth() < near[0].getMaxHealth() && turret[0].shotsFired() >= 40,
				"cible à 250 m pas encore touchée : " + turret[0].status() + ", " + turret[0].shotsFired() + " coups"))
			.thenExecute(() -> turret[0].setEnabled(false))
			.thenWaitUntil(() -> helper.assertTrue(WeaponService.bullets(level).size() == 0, "balles encore en vol"))
			.thenExecute(() -> {
				SpaceCraft.LOGGER.info("[TurretRange] 300 m : {} coups, balle la plus lointaine vue à {} m du pivot, témoin à 320 m : {} PV/{}",
					turret[0].shotsFired(), String.format(Locale.ROOT, "%.1f", maxBullet[0]), witness[0].getHealth(), witness[0].getMaxHealth());
				helper.assertTrue(maxBullet[0] <= 301.0, "balle vue au-delà de la portée : " + maxBullet[0] + " m");
				helper.assertTrue(maxBullet[0] >= 260.0, "les balles dépassent la cible : " + maxBullet[0] + " m");
				helper.assertValueEqual(witness[0].getHealth(), witness[0].getMaxHealth(), "témoin à 320 m indemne");
				near[0].discard();
				witness[0].discard();
				phase[0] = 2;
				turret[0].setRange(1000.0);
				far[0] = spawn(level, EntityTypes.GHAST, new Vec3(turretPos.getX() + 900.5, pivot[0].y - 2.0, turretPos.getZ() + 0.5));
				shotsAtStart[0] = turret[0].shotsFired();
				turret[0].setEnabled(true);
			})
			.thenWaitUntil(() -> helper.assertTrue(far[0].getHealth() < far[0].getMaxHealth(),
				"ghast à 900 m pas encore touché : " + turret[0].status() + ", " + (turret[0].shotsFired() - shotsAtStart[0]) + " coups"))
			.thenExecute(() -> {
				long shots = turret[0].shotsFired() - shotsAtStart[0];
				List<Double> errors = aimErrors.stream().sorted().toList();
				List<Double> sortedLeads = leads.stream().sorted().toList();
				helper.assertTrue(errors.size() >= 5, "visée mesurée en tir : " + errors.size() + " ticks");
				double error = errors.get(errors.size() / 2);
				double lead = sortedLeads.get(sortedLeads.size() / 2);
				SpaceCraft.LOGGER.info("[TurretRange] 900 m : touché après {} coups ; écart au point d'interception {}° (pire {}°), avance {}° sur {} ticks",
					shots, String.format(Locale.ROOT, "%.4f", error), String.format(Locale.ROOT, "%.4f", errors.getLast()),
					String.format(Locale.ROOT, "%.3f", lead), errors.size());
				helper.assertTrue(error < 0.05, "canon sur le point d'interception : " + error + "°");
				helper.assertTrue(lead > 0.2 && lead < 0.4, "avance pour 2,25 s de vol à 2 m/s : " + lead + "°");
				far[0].discard();
				turret[0].setEnabled(false);
				phase[0] = 0;
			})
			.thenWaitUntil(() -> helper.assertTrue(WeaponService.bullets(level).size() == 0, "balles encore en vol"))
			.thenExecute(() -> {
				clearTurret(level, turretPos);
				force(level, line, false);
			})
			.thenSucceed();
	}

	// --- Coût de la recherche -------------------------------------------------------------------------------------------

	/**
	 * Coût de la recherche de cible à 1 000 m dans un monde peuplé, loin des autres tests : 24 camps (chunks forcés) sur des cercles
	 * de 150, 400, 650 et 900 m, chacun avec 8 vaches et 3 monstres (anneau de 400 m : un vaisseau d'un étranger à la place des
	 * monstres) masqués par un mur de bedrock tourné vers les tourelles ; près des tourelles, 40 vaches et 10 monstres en cage ; un
	 * camp « en ligne » à 900 m vers l'est (6 monstres derrière un mur), relié aux tourelles par une bande de 3 rangées de chunks
	 * forcés. Aucune cible n'est visible : chaque recherche fait ses 6 lignes de vue vers les 6 cibles admises les plus proches.
	 * Hors de la bande, une ligne de vue s'arrête au premier chunk non chargé (cible masquée, coût faible) : seul le camp en ligne
	 * donne des lignes de vue de 900 m entières, comme dans un monde chargé d'un seul tenant.
	 * <ol>
	 *   <li>{@link TurretTargeting#find} appelé directement (médiane sur 200 appels) : 96 m ; 1 000 m, toutes les cibles (les plus
	 *       proches en cage : lignes de vue courtes) ; 1 000 m, seul le camp en ligne (6 lignes de vue de 900 m à travers des chunks
	 *       chargés : pire cas) ; 1 000 m, aucune cible admise (requête et filtres seuls). Une ligne de vue de 900 m seule est aussi
	 *       mesurée ;</li>
	 *   <li>20 tourelles réglées à 1 000 m (recherche toutes les 10 ticks, étalée), seul le camp en ligne : temps cumulé du combat
	 *       des tourelles par tick, médiane sur 60 ticks.</li>
	 * </ol>
	 */
	@GameTest(environment = RANGE_PERF, maxTicks = 1600)
	public void searchCostAt1000m(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos center = helper.absolutePos(BlockPos.ZERO).offset(-FAR, HEIGHT, 0);
		List<ChunkPos> chunks = new ArrayList<>();
		// Bande de la tourelle au camp en ligne (3 rangées : les rayons des 20 tourelles y restent).
		for (int x = (center.getX() - 16) >> 4; x <= (center.getX() + 940) >> 4; x++) {
			for (int dz = -1; dz <= 1; dz++) {
				chunks.add(new ChunkPos(x, (center.getZ() >> 4) + dz));
			}
		}
		List<Vec3> camps = new ArrayList<>();
		double[] radii = {150.0, 400.0, 650.0, 900.0};
		for (int ring = 0; ring < radii.length; ring++) {
			for (int k = 0; k < 6; k++) {
				// Décalés de 15° : aucun camp d'anneau sur la ligne du camp en ligne (son mur la couperait).
				double angle = Math.toRadians(60.0 * k + 30.0 * ring + 15.0);
				int cx = (int) Math.floor((center.getX() + radii[ring] * Math.cos(angle)) / 16.0);
				int cz = (int) Math.floor((center.getZ() + radii[ring] * Math.sin(angle)) / 16.0);
				chunks.add(new ChunkPos(cx, cz));
				camps.add(new Vec3(cx * 16 + 8.5, center.getY() + 0.0, cz * 16 + 8.5));
			}
		}
		Vec3 lineCamp = new Vec3(center.getX() + 900.5, center.getY(), center.getZ() + 1.5);
		force(level, chunks, true);
		List<Entity> spawned = new ArrayList<>();
		// Cibles admises (masquées) par groupe : cage, anneaux de 150, 400 (vaisseaux), 650 et 900 m, camp en ligne.
		List<List<Entity>> hostiles = new ArrayList<>();
		for (int i = 0; i <= radii.length + 1; i++) {
			hostiles.add(new ArrayList<>());
		}
		List<TurretBlockEntity> turrets = new ArrayList<>();
		List<Long> samples = new ArrayList<>();
		UUID stranger = UUID.randomUUID();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(level, chunks, center), "chunks des camps pas encore chargés"))
			.thenExecute(() -> {
				WeaponSettings.turretsTargetShips = true;
				BlockPos batteryPos = center.offset(-1, 0, 0);
				level.setBlock(batteryPos, ModBlocks.BATTERY.defaultBlockState(), Block.UPDATE_ALL);
				for (int x = 0; x < 5; x++) {
					for (int z = 0; z < 4; z++) {
						BlockPos pos = center.offset(x, 0, z);
						level.setBlock(pos, turretState(), Block.UPDATE_ALL);
						if (level.getBlockEntity(pos) instanceof TurretBlockEntity turret) {
							turret.setPlacer(OWNER);
							turret.setRange(1000.0);
							turret.setTargetShips(true);
							turrets.add(turret);
						}
					}
				}
				if (level.getBlockEntity(batteryPos) instanceof BatteryBlockEntity battery) {
					battery.setStored(battery.capacity());
				}
				// Près des tourelles : 40 vaches, et 10 monstres dans une cage de bedrock (masqués de près).
				for (int i = 0; i < 40; i++) {
					spawned.add(spawn(level, EntityTypes.COW, new Vec3(center.getX() - 12.5 + (i % 8) * 3.0, center.getY(), center.getZ() - 12.5 + (i / 8) * 2.0)));
				}
				BlockPos cage = center.offset(8, 0, 8);
				for (BlockPos pos : BlockPos.betweenClosed(cage.offset(-3, -1, -3), cage.offset(3, 4, 3))) {
					level.setBlock(pos, Blocks.BEDROCK.defaultBlockState(), Block.UPDATE_CLIENTS);
				}
				for (BlockPos pos : BlockPos.betweenClosed(cage.offset(-2, 0, -2), cage.offset(2, 3, 2))) {
					level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
				}
				for (int i = 0; i < 10; i++) {
					hostiles.getFirst().add(spawn(level, EntityTypes.HUSK, new Vec3(cage.getX() - 1.5 + (i % 4), cage.getY(), cage.getZ() - 1.5 + (i / 4))));
				}
				// Camps : mur de bedrock à 4,5 m devant (vers les tourelles ; épaissi en x et en z : pas de fente en biais), puis vaches
				// et monstres (ou un vaisseau) derrière, tout dans le chunk forcé du camp.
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
						spawned.add(spawn(level, EntityTypes.COW, camp.add(side.scale(-2.0 + (i % 4) * 1.3)).add(dir.scale(-1.0 - (i / 4) * 1.5))));
					}
					boolean shipCamp = c >= 6 && c < 12;
					if (shipCamp) {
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
							hostiles.get(c / 6 + 1).add(spawn(level, EntityTypes.HUSK, camp.add(side.scale(-1.0 + i))));
						}
					}
				}
				// Camp en ligne à 900 m vers l'est : mur plein (x = camp − 5, 9 de large, 8 de haut), 6 monstres derrière.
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
				Vec3 up = probe.gridContext().toWorldDir(probe.facing().getUnitVec3());
				Vec3 muzzle = probe.gridContext().toWorld(probe.pivot().add(probe.barrel().scale(TurretBlockEntity.BARREL_LENGTH)));
				int loaded = level.getEntitiesOfClass(LivingEntity.class, new AABB(pivot, pivot).inflate(1000.0)).size();
				helper.assertTrue(loaded >= 250, "monde peuplé : " + loaded + " entités vivantes à 1 km");
				// Le rayon vers le camp en ligne traverse 900 m de chunks chargés et s'arrête sur son mur.
				Vec3 lineTarget = hostiles.getLast().getFirst().getBoundingBox().getCenter();
				WorldClip.Result clip = WorldClip.clip(level, muzzle, lineTarget);
				helper.assertTrue(!clip.unloaded() && clip.hit() != null && clip.hit().getLocation().x > lineCamp.x - 7.0,
					"ligne de vue de 900 m arrêtée par le mur du camp en ligne : " + (clip.hit() == null ? "rien" : clip.hit().getLocation())
						+ (clip.unloaded() ? " (chunk non chargé)" : ""));
				double sight = sightCost(level, muzzle, lineTarget);
				double near = measure(helper, level, probe, shooter, pivot, muzzle, 96.0, "96 m, monstres en cage à 10 m", loaded);
				double all = measure(helper, level, probe, shooter, pivot, muzzle, 1000.0, "1 000 m, toutes les cibles (cage à 10 m)", loaded);
				for (int group = 0; group < hostiles.size() - 1; group++) {
					hostiles.get(group).forEach(Entity::discard);
					hostiles.get(group).clear();
				}
				double worst = measure(helper, level, probe, shooter, pivot, muzzle, 1000.0, "1 000 m, camp en ligne seul (6 lignes de vue de 900 m)",
					loaded);
				probe.setTargetMobs(false);
				double without = measure(helper, level, probe, shooter, pivot, muzzle, 1000.0, "1 000 m, camp en ligne seul, mobs coupés", loaded);
				probe.setTargetMobs(true);
				// Mémoire des cibles masquées : après une recherche, les 6 monstres à 900 m sont écartés pendant 45 ticks.
				probe.sightMemory().clear();
				helper.assertTrue(TurretTargeting.find(level, probe, shooter, pivot, up, muzzle) == null, "camp en ligne masqué");
				helper.assertValueEqual(probe.sightMemory().size(), 6, "6 cibles masquées retenues");
				long start = System.nanoTime();
				helper.assertTrue(TurretTargeting.find(level, probe, shooter, pivot, up, muzzle) == null, "camp en ligne toujours masqué");
				double remembered = (System.nanoTime() - start) / 1.0e6;
				SpaceCraft.LOGGER.info("[TurretRangePerf] recherche suivante, cibles masquées retenues : {} ms",
					String.format(Locale.ROOT, "%.4f", remembered));
				hostiles.getLast().forEach(Entity::discard);
				hostiles.getLast().clear();
				double idle = measure(helper, level, probe, shooter, pivot, muzzle, 1000.0, "1 000 m, aucune cible admise (vaches seules)", loaded);
				SpaceCraft.LOGGER.info("[TurretRangePerf] ligne de vue de 900 m à travers des chunks chargés : médiane {} ms",
					String.format(Locale.ROOT, "%.4f", sight));
				// Bornes : 1 ms par recherche (mesuré le 2026-10-22 : 0,02 à 0,1 ms selon le cas).
				for (double median : new double[] {near, all, worst, without, idle}) {
					helper.assertTrue(median < 1.0, "recherche : " + median + " ms (borne 1 ms ; 96 m " + near + ", toutes " + all + ", pire cas "
						+ worst + ", mobs coupés " + without + ", vide " + idle + ")");
				}
				// 20 tourelles dans le pire cas : seul le camp en ligne (monstres recréés).
				spawnLineCamp(level, lineCamp, hostiles.getLast());
				spawned.addAll(hostiles.getLast());
			})
			.thenExecuteAfter(20, () -> {
				helper.assertTrue(turrets.stream().allMatch(turret -> turret.status() == WeaponStatus.SEARCHING || turret.status() == WeaponStatus.NO_AMMO),
					"tourelles alimentées, sans cible visible : " + turrets.getFirst().status());
			})
			.thenExecuteFor(60, () -> samples.add(WeaponService.lastTurretNanos(level)))
			.thenExecute(() -> {
				List<Long> sorted = samples.stream().sorted().toList();
				long median = sorted.get(sorted.size() / 2);
				SpaceCraft.LOGGER.info("[TurretRangePerf] 20 tourelles à 1 000 m, camp en ligne seul (pire cas) : médiane {} ms, pire {} ms par tick",
					String.format(Locale.ROOT, "%.3f", median / 1.0e6), String.format(Locale.ROOT, "%.3f", sorted.getLast() / 1.0e6));
				helper.assertTrue(median < 1_500_000L, "20 tourelles à 1 000 m : " + median / 1.0e6 + " ms (borne 1,5 ms)");
				for (Entity entity : spawned) {
					entity.discard();
				}
				for (TurretBlockEntity turret : turrets) {
					turret.setEnabled(false);
				}
				force(level, chunks, false);
			})
			.thenSucceed();
	}

	/** Six monstres du camp en ligne, derrière son mur. */
	private static void spawnLineCamp(ServerLevel level, Vec3 camp, List<Entity> into) {
		for (int i = 0; i < 6; i++) {
			into.add(spawn(level, EntityTypes.HUSK, camp.add(i / 3, 0.0, -1.5 + (i % 3) * 1.5)));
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
		List<Long> sorted = times.stream().sorted().toList();
		return sorted.get(sorted.size() / 2) / 1.0e6;
	}

	/**
	 * Médiane (ms) de 200 appels de {@link TurretTargeting#find} à la portée {@code range}, après 50 appels de chauffe, mémoire des
	 * cibles masquées vidée avant chaque appel (coût d'une recherche sans elle) ; aucune cible ne doit être trouvée (toutes
	 * masquées).
	 */
	private static double measure(GameTestHelper helper, ServerLevel level, TurretBlockEntity probe, Shooter shooter, Vec3 pivot, Vec3 muzzle,
		double range, String label, int loaded) {
		double saved = probe.range();
		probe.setRange(range);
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
		probe.setRange(saved);
		List<Long> sorted = times.stream().sorted().toList();
		double median = sorted.get(sorted.size() / 2) / 1.0e6;
		SpaceCraft.LOGGER.info("[TurretRangePerf] recherche à {} : médiane {} ms, p90 {} ms, pire {} ms ({} entités vivantes à 1 km)", label,
			String.format(Locale.ROOT, "%.4f", median), String.format(Locale.ROOT, "%.4f", sorted.get(sorted.size() * 9 / 10) / 1.0e6),
			String.format(Locale.ROOT, "%.4f", sorted.getLast() / 1.0e6), loaded);
		return median;
	}

	// --- Outils ------------------------------------------------------------------------------------------------------------

	/** Force (ou rend) des chunks ; forcés, ils sont générés tout de suite (mise en place de test seulement). */
	static void force(ServerLevel level, List<ChunkPos> chunks, boolean force) {
		for (ChunkPos chunk : chunks) {
			level.setChunkForced(chunk.x(), chunk.z(), force);
			if (force) {
				level.getChunk(chunk.x(), chunk.z());
			}
		}
	}

	/** Chunks chargés avec leurs entités, et la position {@code ticking} simulée ; sinon, laisse travailler les fils de chargement. */
	static boolean ready(ServerLevel level, List<ChunkPos> chunks, BlockPos ticking) {
		for (ChunkPos chunk : chunks) {
			if (level.getChunkSource().getChunkNow(chunk.x(), chunk.z()) == null || !level.areEntitiesLoaded(ChunkPos.pack(chunk.x(), chunk.z()))) {
				OrbitGameTests.letLoadersWork();
				return false;
			}
		}
		if (!level.isPositionEntityTicking(ticking)) {
			OrbitGameTests.letLoadersWork();
			return false;
		}
		return true;
	}

	/** Tourelle du monde en {@code pos} (monture vers le haut), batterie pleine à l'ouest, cargo de {@code boxes} caisses dessous. */
	private static TurretBlockEntity worldTurret(ServerLevel level, BlockPos pos, int boxes) {
		level.setBlock(pos.west(), ModBlocks.BATTERY.defaultBlockState(), Block.UPDATE_ALL);
		level.setBlock(pos.below(), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState(), Block.UPDATE_ALL);
		level.setBlock(pos, turretState(), Block.UPDATE_ALL);
		if (!(level.getBlockEntity(pos.west()) instanceof BatteryBlockEntity battery)
			|| !(level.getBlockEntity(pos.below()) instanceof CargoContainerBlockEntity cargo)
			|| !(level.getBlockEntity(pos) instanceof TurretBlockEntity turret)) {
			throw new IllegalStateException("tourelle de test incomplète en " + pos.toShortString());
		}
		battery.setStored(battery.capacity());
		cargo.setItem(0, new ItemStack(ModItems.GATLING_AMMO, boxes));
		turret.setPlacer(OWNER);
		return turret;
	}

	private static void clearTurret(ServerLevel level, BlockPos pos) {
		for (BlockPos at : List.of(pos, pos.west(), pos.below())) {
			level.setBlock(at, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
		}
	}

	/** Créature immobile (sans IA ni gravité, persistante), pieds en {@code feet}. */
	static Mob spawn(ServerLevel level, EntityType<? extends Mob> type, Vec3 feet) {
		Mob mob = type.create(level, EntitySpawnReason.COMMAND);
		if (mob == null) {
			throw new IllegalStateException("créature non créée : " + type);
		}
		mob.snapTo(feet.x, feet.y, feet.z, 0.0F, 0.0F);
		mob.setNoAi(true);
		mob.setNoGravity(true);
		mob.setPersistenceRequired();
		if (!level.addFreshEntity(mob)) {
			throw new IllegalStateException("créature refusée : " + type);
		}
		return mob;
	}
}
