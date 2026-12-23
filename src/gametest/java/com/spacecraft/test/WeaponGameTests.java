package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.blueprint.BlueprintData;
import com.spacecraft.blueprint.GridCells;
import com.spacecraft.blueprint.ProjectionCompare;
import com.spacecraft.blueprint.ProjectionService;
import com.spacecraft.blueprint.ProjectorBlockEntity;
import com.spacecraft.combat.AbstractWeaponBlockEntity;
import com.spacecraft.combat.BulletSystem;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.TurretBlockEntity;
import com.spacecraft.combat.TurretTargeting;
import com.spacecraft.combat.WeaponBlockEntity;
import com.spacecraft.combat.WeaponExplosions;
import com.spacecraft.combat.WeaponService;
import com.spacecraft.combat.WeaponSettings;
import com.spacecraft.combat.WeaponSettingsData;
import com.spacecraft.combat.WeaponStatus;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.mech.JointHeadBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.ExplosionDamage;
import com.spacecraft.grid.conveyor.ConveyorConnectable;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionListService;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.ConstructResolver;
import com.spacecraft.logic.EquipService;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.TargetRights;
import com.spacecraft.logic.ToolbarService;
import com.spacecraft.logic.program.ProgrammableBlockEntity;
import com.spacecraft.network.ShipServerHandlers;
import com.spacecraft.network.payload.PilotInputPayload;
import com.spacecraft.network.payload.ToolbarTriggerPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.script.ScriptError;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.physics.BlockMass;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntSupplier;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.util.RandomSource;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Armes (P9_DESIGN §8, §18 « Lot 4 ») : contenu (listes, masses, faces de convoyeur, sauvegarde), munitions tirées des
 * cargos sans duplication, gatling équipée depuis la barre d'un poste qui tire en vol, balles qui abîment les blocs de
 * vaisseau par l'intégrité P4 jusqu'à la scission, règle PvP, tir ami, protections (zones protégées, vaisseaux protégés par
 * leur propriétaire), missile qui abîme un autre vaisseau (immobile : points exacts ; en mouvement), tourelles (ne tirent pas
 * à travers leur coque, abattent une cible hostile depuis un vaisseau en vol et depuis le monde, épargnent l'équipage et les
 * animaux), armes inactives par défaut sur un serveur dédié et activées par la commande, coût de 500 balles et de 20
 * tourelles, explosions vanilla (C5 sur les vaisseaux, W7 sur les blocs du monde). Branchements de la fusion (P9_DESIGN §8.9) :
 * gatling sur une tête de rotor (lot 1), salve d'un programme et actions refusées quand les armes sont désactivées (lot 6),
 * plan d'un vaisseau armé (lot 5).
 *
 * <p>Les tests qui tirent sont dans des lots isolés ({@code spacecraft-test:weapons*}) : leurs balles ne traversent jamais la
 * structure d'un autre lot, et chaque ligne de tir finit sur un mur d'obsidienne.
 */
public class WeaponGameTests {
	private static final String WEAPONS = "spacecraft-test:weapons";
	private static final String PERF = "spacecraft-test:weapons_perf";
	private static final String DEDICATED = "spacecraft-test:weapons_dedicated";
	private static final String PVP_OFF = "spacecraft-test:weapons_pvp_off";
	private static final String EXPLOSIONS = "spacecraft-test:weapons_explosions";
	private static final String WEAPONS_OFF = "spacecraft-test:weapons_off";
	private static final String PROTECTION = TopologyTests.PROTECTION;
	private static final int ROUNDS = BlockDefinitions.GATLING.roundsPerItem();

	/** « Mod de protection » de test : positions monde dont la casse est refusée à tout joueur. */
	private static final Set<BlockPos> DENIED = ConcurrentHashMap.newKeySet();

	static {
		PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, blockEntity) -> !DENIED.contains(pos));
	}

	private static BlockState facing(Block block, Direction facing) {
		return block.defaultBlockState().setValue(SEBlock.FACING, facing);
	}

	/**
	 * Mur de bedrock en x = {@code x} (relatif), y de 0 à 6, z de 0 à 7 : fin de toutes les lignes de tir, insensible aux balles
	 * (l'obsidienne, comptée comme la pierre de l'End depuis le 2026-10-22, cède en 1,6 s de gatling).
	 */
	private static void backstop(GameTestHelper helper, int x) {
		for (int y = 0; y <= 6; y++) {
			for (int z = 0; z <= 7; z++) {
				helper.setBlock(new BlockPos(x, y, z), Blocks.BEDROCK);
			}
		}
	}

	/**
	 * Propriétaire par défaut des armes de test : sur le serveur de GameTest (multijoueur), un tireur sans propriétaire ni
	 * joueur à la gâchette n'endommage rien (revue finale, I4).
	 */
	static final UUID GUN_OWNER = UUID.fromString("5e5e5e5e-0000-4000-8000-000000000002");

	/**
	 * Arme fixe du monde vers l'est en {@code pos}, cargo à l'ouest avec {@code boxes} caisses de munitions, posée par
	 * {@link #GUN_OWNER}.
	 */
	private static WeaponBlockEntity worldGun(GameTestHelper helper, Block block, BlockPos pos, int boxes) {
		helper.setBlock(pos.west(), ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(pos, facing(block, Direction.EAST));
		if (boxes > 0) {
			helper.getBlockEntity(pos.west(), CargoContainerBlockEntity.class).setItem(0, new ItemStack(
				block == ModBlocks.MISSILE_LAUNCHER ? ModItems.MISSILE : ModItems.GATLING_AMMO, boxes));
		}
		WeaponBlockEntity weapon = helper.getBlockEntity(pos, WeaponBlockEntity.class);
		weapon.setPlacer(GUN_OWNER);
		return weapon;
	}

	/** Coups encore disponibles : cargo, emplacement et charge entamée (le bilan des munitions). */
	private static int rounds(CargoContainerBlockEntity cargo, AbstractWeaponBlockEntity weapon) {
		return (TopologyTests.count(cargo, ModItems.GATLING_AMMO) + weapon.ammoItems()) * ROUNDS + weapon.loadedRounds();
	}

	private static float integrity(GridContext context, BlockPos pos) {
		ConstructionState state = ConstructionService.read(context, pos);
		return state == null ? -1.0F : state.integrity();
	}

	private static float worldIntegrity(GameTestHelper helper, BlockPos relative) {
		ConstructionState state = ConstructionTests.read(helper, relative);
		return state == null ? -1.0F : state.integrity();
	}

	private static LivingEntity target(GameTestHelper helper, EntityType<? extends Mob> type, Vec3 relative) {
		Mob mob = helper.spawn(type, relative);
		mob.setNoAi(true);
		mob.setNoGravity(true);
		mob.setPersistenceRequired();
		return mob;
	}

	// --- L4.1 : contenu, réglages ------------------------------------------------------------------------------------

	/**
	 * Les trois armes : listes et intégrités de P9_DESIGN §14 (531/431, 621/521, 601/501), masses, block entities, bouche (ou
	 * monture) sans accès de convoyeur ; emplacement de munitions borné à 2 objets ; munitions, tir continu et réglages de la
	 * tourelle sauvegardés puis relus.
	 */
	@GameTest
	public void weaponBlocksAreDeclared(GameTestHelper helper) {
		Object[][] expected = {
			{ModBlocks.GATLING_GUN, 531.0F, 431.0F, 1000.0, Direction.EAST},
			{ModBlocks.MISSILE_LAUNCHER, 621.0F, 521.0F, 1500.0, Direction.EAST},
			{ModBlocks.GATLING_TURRET, 601.0F, 501.0F, 2000.0, Direction.UP}};
		int z = 1;
		for (Object[] row : expected) {
			Block block = (Block) row[0];
			ConstructionDefinition def = ConstructionDefinitions.get(block);
			helper.assertTrue(ConstructionDefinitions.isDeclared(block), "liste déclarée : " + block);
			helper.assertTrue(Math.abs(def.maxIntegrity() - (float) row[1]) < 1.0e-3, block + " : intégrité " + def.maxIntegrity());
			helper.assertTrue(Math.abs(def.criticalIntegrity() - (float) row[2]) < 1.0e-3, block + " : seuil " + def.criticalIntegrity());
			helper.assertValueEqual(BlockMass.of(block.defaultBlockState()), (double) row[3], block + " : masse");
			Direction front = (Direction) row[4];
			BlockPos pos = new BlockPos(1, 1, z);
			helper.setBlock(pos, facing(block, front));
			BlockState state = helper.getBlockState(pos);
			helper.assertTrue(!ConveyorConnectable.connects(state, front) && ConveyorConnectable.connects(state, front.getOpposite())
				&& ConveyorConnectable.connects(state, Direction.NORTH), block + " : convoyeurs par toutes les faces sauf l'avant");
			helper.assertTrue(helper.getBlockEntity(pos, AbstractWeaponBlockEntity.class) != null, "block entity");
			z += 2;
		}
		WeaponBlockEntity gun = helper.getBlockEntity(new BlockPos(1, 1, 1), WeaponBlockEntity.class);
		gun.setItem(0, new ItemStack(ModItems.GATLING_AMMO, 16));
		helper.assertValueEqual(gun.ammoItems(), 2, "emplacement borné à 2 caisses");
		gun.setContinuous(true);
		CompoundTag saved = gun.saveWithoutMetadata(helper.getLevel().registryAccess());
		saved.putInt(AbstractWeaponBlockEntity.ROUNDS_KEY, 57);
		gun.setContinuous(false);
		gun.clearContent();
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			gun.loadWithComponents(TagValueInput.create(reporter, helper.getLevel().registryAccess(), saved));
		}
		helper.assertTrue(gun.isContinuous() && gun.ammoItems() == 2 && gun.loadedRounds() == 57, "relu : tir continu, 2 caisses, 57 coups");
		helper.assertValueEqual(gun.availableRounds(), 2 * ROUNDS + 57, "coups disponibles");
		gun.setContinuous(false);
		TurretBlockEntity turret = helper.getBlockEntity(new BlockPos(1, 1, 5), TurretBlockEntity.class);
		turret.setRange(40.0);
		turret.setTargetShips(true);
		CompoundTag turretTag = turret.saveWithoutMetadata(helper.getLevel().registryAccess());
		turret.setRange(96.0);
		turret.setTargetShips(false);
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			turret.loadWithComponents(TagValueInput.create(reporter, helper.getLevel().registryAccess(), turretTag));
		}
		helper.assertTrue(turret.range() == 40.0 && turret.targetsShips() && !turret.targetsPlayers(), "tourelle relue");
		helper.assertTrue(turret.setRange(5.0) && turret.range() == TurretBlockEntity.MIN_RANGE, "portée bornée à 16");
		helper.assertTrue(WeaponSettings.active(false, false) && !WeaponSettings.active(true, false) && !WeaponSettings.active(false, true),
			"mode automatique : solo seulement");
		helper.succeed();
	}

	// --- L4.2 : armes fixes et munitions -------------------------------------------------------------------------------

	/**
	 * Gatling du monde en tir continu, cargo de 3 caisses : l'emplacement se remplit par les convoyeurs (2 caisses au plus),
	 * 10 coups par seconde, et à chaque tick le bilan tient : coups au cargo, dans l'emplacement, dans la charge entamée, plus
	 * les coups tirés = 300. À l'arrêt : « Prête », plus aucun tir.
	 */
	@GameTest(environment = WEAPONS, maxTicks = 140)
	public void gatlingConsumesAmmoFromConveyor(GameTestHelper helper) {
		backstop(helper, 6);
		BlockPos gunPos = new BlockPos(2, 1, 3);
		WeaponBlockEntity gun = worldGun(helper, ModBlocks.GATLING_GUN, gunPos, 3);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(gunPos.west(), CargoContainerBlockEntity.class);
		gun.setContinuous(true);
		int[] maxSlot = {0};
		helper.onEachTick(() -> {
			maxSlot[0] = Math.max(maxSlot[0], gun.ammoItems());
			helper.assertValueEqual(rounds(cargo, gun) + (int) gun.shotsFired(), 3 * ROUNDS, "bilan des coups");
		});
		long[] shotsAt = new long[1];
		helper.startSequence()
			.thenExecuteAfter(70, () -> {
				helper.assertTrue(gun.shotsFired() >= 29 && gun.shotsFired() <= 36, "cadence de 10 coups par seconde : " + gun.shotsFired());
				helper.assertValueEqual(maxSlot[0], 2, "emplacement rempli par les convoyeurs, borné à 2 caisses");
				helper.assertValueEqual(gun.status(), WeaponStatus.FIRING, "état");
				helper.assertValueEqual(PropertyRegistry.read(gun, "firing").orElse(-1), 1.0, "propriété firing");
				gun.setContinuous(false);
				shotsAt[0] = gun.shotsFired();
			})
			.thenExecuteAfter(10, () -> {
				helper.assertValueEqual(gun.shotsFired(), shotsAt[0], "plus de tir à l'arrêt");
				helper.assertValueEqual(gun.status(), WeaponStatus.READY, "prête");
				helper.assertValueEqual(PropertyRegistry.read(gun, "ammo").orElse(-1), (double) gun.availableRounds(), "propriété ammo");
				helper.assertBlockPresent(Blocks.BEDROCK, new BlockPos(6, 1, 3));
			})
			.thenSucceed();
	}

	/**
	 * Aucune duplication de munitions : après 50 coups, la sauvegarde garde la charge entamée ; l'arme retirée rend ses
	 * caisses intactes seulement (la charge entamée est perdue), et le total ne dépasse jamais ce qui a été chargé.
	 */
	@GameTest(environment = WEAPONS, maxTicks = 200)
	public void noAmmoDuplication(GameTestHelper helper) {
		backstop(helper, 6);
		BlockPos gunPos = new BlockPos(2, 1, 3);
		WeaponBlockEntity gun = worldGun(helper, ModBlocks.GATLING_GUN, gunPos, 3);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(gunPos.west(), CargoContainerBlockEntity.class);
		gun.setContinuous(true);
		helper.succeedWhen(() -> {
			helper.assertTrue(gun.shotsFired() >= 50, "50 coups tirés");
			gun.setContinuous(false);
			int fired = (int) gun.shotsFired();
			CompoundTag saved = gun.saveWithoutMetadata(helper.getLevel().registryAccess());
			helper.assertValueEqual(saved.getIntOr(AbstractWeaponBlockEntity.ROUNDS_KEY, -1), gun.loadedRounds(), "charge entamée sauvegardée");
			int before = rounds(cargo, gun);
			helper.assertValueEqual(before + fired, 3 * ROUNDS, "bilan avant retrait");
			SimpleContainer sink = new SimpleContainer(9);
			ConstructionService.remove(ConstructionTests.context(helper, gunPos), helper.absolutePos(gunPos),
				stack -> sink.addItem(stack));
			int boxes = TopologyTests.count(sink, ModItems.GATLING_AMMO) + TopologyTests.count(cargo, ModItems.GATLING_AMMO)
				+ TopologyTests.droppedItems(helper, new AABB(helper.absolutePos(gunPos)).inflate(3.0), ModItems.GATLING_AMMO);
			helper.assertTrue(boxes * ROUNDS <= 3 * ROUNDS - fired, "aucune caisse créée : " + boxes + " caisses après " + fired + " coups");
			helper.assertTrue(boxes * ROUNDS + ROUNDS > 3 * ROUNDS - fired, "seule la charge entamée est perdue");
		});
	}

	/**
	 * Barre d'outils → équiper les gatlings → tir tenu en vol. Vaisseau à 1 m/s (cargo de 3 caisses, deux gatlings vers l'est du
	 * groupe « Gatlings », poste) ; emplacement 1 « Équiper [Gatlings] ». Tir sans équipement : rien ; équipées, gâchette tenue
	 * 20 ticks (réaffirmée à chaque tick par la barre : idempotente) : au plus 11 coups par arme ; relâchée : plus rien. Les
	 * munitions viennent du cargo, au coup près.
	 */
	@GameTest(environment = WEAPONS, maxTicks = 200)
	public void gatlingFiresFromToolbarInFlight(GameTestHelper helper) {
		backstop(helper, 7);
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(new BlockPos(1, 0, 1), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		List<BlockPos> guns = List.of(new BlockPos(1, 0, 0), new BlockPos(1, 0, 2));
		guns.forEach(local -> storage.setBlockState(local, facing(ModBlocks.GATLING_GUN, Direction.EAST)));
		BlockPos seat = new BlockPos(1, 1, 1);
		Cockpits.put(storage, seat, Direction.EAST);
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(0, 2, 2));
		CargoContainerBlockEntity cargo = TopologyTests.hosted(helper, ship, new BlockPos(1, 0, 1), CargoContainerBlockEntity.class);
		cargo.setItem(0, new ItemStack(ModItems.GATLING_AMMO, 3));
		List<WeaponBlockEntity> weapons = guns.stream().map(local -> TopologyTests.hosted(helper, ship, local, WeaponBlockEntity.class)).toList();
		weapons.forEach(gun -> gun.addGroup("Gatlings"));
		CockpitBlockEntity cockpit = TopologyTests.hosted(helper, ship, seat, CockpitBlockEntity.class);
		ActionSlot equip = new ActionSlot(new ActionTarget.GroupRef("Gatlings"), EquipService.EQUIP);
		helper.assertValueEqual(ActionListService.validate(ConstructResolver.resolve(ship.gridContext()), cockpit, equip,
			new TargetRights(new Agent.BlockAgent(cockpit), helper.getLevel())), ActionListService.Outcome.CHANGED, "« Équiper [Gatlings] » accepté");
		cockpit.setToolbar(ActionList.EMPTY.with(0, Optional.of(equip)));
		ServerPlayer pilot = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 6, 2), "gunner-" + UUID.randomUUID().toString().substring(0, 6));
		RateLimits.forget(pilot);
		helper.assertValueEqual(ship.trySeat(pilot, seat), InteractionResult.SUCCESS, "pilote assis");
		ship.setVelocity(new Vector3d(1.0, 0.0, 0.0));
		int[] seq = {0};
		boolean[] fire = {true};
		helper.onEachTick(() -> ShipServerHandlers.onPilotInput(pilot,
			new PilotInputPayload(ship.getId(), PilotInput.ZERO, fire[0] ? PilotInputPayload.FLAG_FIRE : 0, ++seq[0])));
		long[] shots = new long[1];
		helper.startSequence()
			.thenExecuteAfter(15, () -> {
				helper.assertTrue(weapons.stream().allMatch(gun -> gun.shotsFired() == 0), "tir sans équipement : rien");
				helper.assertTrue(ToolbarService.onTrigger(pilot, new ToolbarTriggerPayload(ship.getId(), seat, 0)).accepted(), "équipées");
			})
			.thenExecuteAfter(20, () -> {
				for (WeaponBlockEntity gun : weapons) {
					helper.assertTrue(gun.shotsFired() >= 8 && gun.shotsFired() <= 11, "coups d'une gatling en 20 ticks : " + gun.shotsFired());
				}
				// Aucun recul : le tir ne change pas la vitesse (la prédiction du pilote, P8 lot E, n'est jamais contredite).
				helper.assertTrue(Math.abs(ship.getVelocity().x() - 1.0) < 1.0e-9 && ship.getAngularVelocity().length() < 1.0e-9,
					"en vol, vitesse inchangée par le tir : " + ship.getVelocity());
				fire[0] = false;
			})
			.thenExecuteAfter(4, () -> shots[0] = weapons.stream().mapToLong(AbstractWeaponBlockEntity::shotsFired).sum())
			.thenExecuteAfter(10, () -> {
				helper.assertValueEqual(weapons.stream().mapToLong(AbstractWeaponBlockEntity::shotsFired).sum(), shots[0], "relâchée : plus de tir");
				int left = TopologyTests.count(cargo, ModItems.GATLING_AMMO) * ROUNDS;
				for (WeaponBlockEntity gun : weapons) {
					left += gun.ammoItems() * ROUNDS + gun.loadedRounds();
					helper.assertValueEqual(gun.status(), WeaponStatus.READY, "prête");
				}
				helper.assertValueEqual(left + (int) shots[0], 3 * ROUNDS, "munitions tirées du cargo, au coup près");
				pilot.stopRiding();
				ConstructionTests.remove(helper, pilot);
				ship.discard();
			})
			.thenSucceed();
	}

	// --- L4.3 : balles ----------------------------------------------------------------------------------------------

	/**
	 * Balles contre une armure légère (200 points) : 6 coups la laissent à 20 points (squelette) ; le 7e la détruit et le
	 * vaisseau de trois armures en ligne se scinde en deux morceaux.
	 */
	@GameTest(environment = WEAPONS, maxTicks = 120)
	public void bulletsDamageShipBlocksAndSplit(GameTestHelper helper) {
		backstop(helper, 7);
		BlockPos gunPos = new BlockPos(1, 2, 3);
		WeaponBlockEntity gun = worldGun(helper, ModBlocks.GATLING_GUN, gunPos, 1);
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int z = -1; z <= 1; z++) {
			storage.setBlockState(new BlockPos(0, 0, z), TopologyTests.armor());
		}
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(4, 2, 3));
		BlockPos middle = BlockPos.ZERO;
		helper.startSequence()
			.thenExecuteAfter(12, () -> helper.assertTrue(gun.availableRounds() > 0, "chargée"))
			.thenExecuteFor(18, () -> {
				if (gun.shotsFired() < 6 && helper.getTick() % 3 == 0) {
					gun.shootOnce();
				}
			})
			.thenExecuteAfter(4, () -> {
				helper.assertValueEqual(gun.shotsFired(), 6L, "six coups");
				helper.assertTrue(Math.abs(integrity(ship.gridContext(), middle) - 20.0F) < 0.01F, "20 points restants : "
					+ integrity(ship.gridContext(), middle));
				helper.assertValueEqual(BuildStage.of(ship.getBlockState(middle)), BuildStage.FRAME, "réduite au squelette (10 %)");
				helper.assertValueEqual(ActionService.perform(gun.gridContext(), new Agent.BlockAgent(gun),
					new ActionSlot(new ActionTarget.BlockRef(gun.blockId()), "shoot_once")), ActionService.Result.OK, "action shoot_once");
			})
			.thenExecuteAfter(5, () -> {
				helper.assertValueEqual(gun.shotsFired(), 7L, "septième coup");
				helper.assertTrue(ship.getBlockState(middle).isAir(), "armure détruite au 7e coup");
				helper.assertValueEqual(TopologyTests.children(helper, ship).size(), 1, "scission en deux morceaux");
				TopologyTests.children(helper, ship).forEach(ShipEntity::discard);
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * PvP désactivé : un joueur dans la ligne de tir n'est pas blessé (la balle le traverse) ; le monstre derrière lui l'est.
	 */
	@GameTest(environment = PVP_OFF, maxTicks = 100)
	public void bulletsRespectPvpRule(GameTestHelper helper) {
		backstop(helper, 7);
		WeaponBlockEntity gun = worldGun(helper, ModBlocks.GATLING_GUN, new BlockPos(1, 1, 3), 1);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 1, 3), "victim-" + UUID.randomUUID().toString().substring(0, 6));
		LivingEntity husk = target(helper, EntityTypes.HUSK, new Vec3(5.5, 1.0, 3.5));
		helper.runAfterDelay(12, () -> gun.setContinuous(true));
		helper.runAfterDelay(50, () -> {
			gun.setContinuous(false);
			helper.assertTrue(gun.shotsFired() > 5, "tirs");
			helper.assertValueEqual(player.getHealth(), player.getMaxHealth(), "joueur épargné sans PvP");
			helper.assertTrue(!husk.isAlive() || husk.getHealth() < husk.getMaxHealth(), "monstre touché derrière lui");
			ConstructionTests.remove(helper, player);
			husk.discard();
			helper.succeed();
		});
	}

	/**
	 * Tir ami et PvP : la gatling d'un propriétaire épargne son propriétaire et un vaisseau qui lui appartient ; elle blesse un
	 * joueur étranger (PvP permis) ; une armure d'un vaisseau sans propriétaire est abîmée.
	 */
	@GameTest(environment = WEAPONS, maxTicks = 100)
	public void noFriendlyFireButStrangersHurt(GameTestHelper helper) {
		backstop(helper, 7);
		ServerPlayer owner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 1, 1), "owner-" + UUID.randomUUID().toString().substring(0, 6));
		ServerPlayer stranger = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 1, 3), "stranger-" + UUID.randomUUID().toString().substring(0, 6));
		List<WeaponBlockEntity> guns = new ArrayList<>();
		for (int z : new int[] {1, 3, 5}) {
			WeaponBlockEntity gun = worldGun(helper, ModBlocks.GATLING_GUN, new BlockPos(1, 1, z), 1);
			gun.setPlacer(owner.getUUID());
			guns.add(gun);
		}
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		ShipEntity friendly = TopologyTests.spawn(helper, storage, new BlockPos(4, 1, 5));
		friendly.setOwner(owner.getUUID(), owner.getScoreboardName());
		ShipBlockStorage storage2 = new ShipBlockStorage();
		storage2.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		ShipEntity unowned = TopologyTests.spawn(helper, storage2, new BlockPos(5, 3, 3));
		WeaponBlockEntity upper = worldGun(helper, ModBlocks.GATLING_GUN, new BlockPos(2, 3, 3), 1);
		guns.add(upper);
		helper.runAfterDelay(12, () -> guns.forEach(gun -> gun.setContinuous(true)));
		helper.runAfterDelay(40, () -> {
			guns.forEach(gun -> gun.setContinuous(false));
			helper.assertTrue(guns.stream().allMatch(gun -> gun.shotsFired() > 3), "toutes ont tiré");
			helper.assertValueEqual(owner.getHealth(), owner.getMaxHealth(), "propriétaire épargné (pas de tir ami)");
			helper.assertTrue(stranger.getHealth() < stranger.getMaxHealth() || stranger.isDeadOrDying(), "étranger blessé (PvP permis)");
			helper.assertTrue(integrity(friendly.gridContext(), BlockPos.ZERO) > 199.99F, "vaisseau allié intact");
			helper.assertTrue(unowned.getBlockState(BlockPos.ZERO).isAir() || !BuildStage.isComplete(unowned.getBlockState(BlockPos.ZERO)),
				"vaisseau sans propriétaire abîmé");
			ConstructionTests.remove(helper, owner);
			ConstructionTests.remove(helper, stranger);
			friendly.discard();
			unowned.discard();
			helper.succeed();
		});
	}

	// --- Protections ---------------------------------------------------------------------------------------------------

	/**
	 * Protections (environnement {@code ship_protection}) : une armure du monde dans une zone protégée (mod de protection de
	 * test) n'est pas abîmée ; un vaisseau protégé par un propriétaire étranger l'est (casser oui, fouiller non, 2026-10-21,
	 * docs/OWNERSHIP.md : la propriété ne protège plus contre la destruction ; avant, il fallait couper {@code
	 * respect_ship_protection}), comme un vaisseau sans propriétaire. L'explosion d'un missile épargne la zone protégée et abîme
	 * la case voisine.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 160)
	public void weaponsRespectProtections(GameTestHelper helper) {
		// Seul test d'armes de ce lot : le serveur de GameTest est dédié, les armes y sont activées pour lui (remis à la fin du lot).
		WeaponSettings.mode = WeaponSettings.Mode.ON;
		backstop(helper, 7);
		UUID owner = UUID.randomUUID();
		List<WeaponBlockEntity> guns = new ArrayList<>();
		for (int z : new int[] {1, 3, 5}) {
			WeaponBlockEntity gun = worldGun(helper, ModBlocks.GATLING_GUN, new BlockPos(1, 1, z), 1);
			gun.setPlacer(owner);
			guns.add(gun);
		}
		BlockPos claimed = new BlockPos(4, 1, 1);
		helper.setBlock(claimed, ModBlocks.LIGHT_ARMOR_BLOCK);
		BlockPos claimedAbs = helper.absolutePos(claimed);
		DENIED.add(claimedAbs);
		ShipBlockStorage protectedStorage = new ShipBlockStorage();
		protectedStorage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		ShipEntity protectedShip = TopologyTests.spawn(helper, protectedStorage, new BlockPos(4, 1, 3));
		protectedShip.setOwner(UUID.randomUUID(), "inconnu");
		ShipBlockStorage freeStorage = new ShipBlockStorage();
		freeStorage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		ShipEntity freeShip = TopologyTests.spawn(helper, freeStorage, new BlockPos(4, 1, 5));
		helper.startSequence()
			.thenExecuteAfter(12, () -> guns.forEach(gun -> gun.setContinuous(true)))
			.thenExecuteAfter(30, () -> {
				guns.forEach(gun -> gun.setContinuous(false));
				helper.assertTrue(guns.stream().allMatch(gun -> gun.shotsFired() > 3), "toutes ont tiré");
				helper.assertTrue(worldIntegrity(helper, claimed) > 199.99F, "armure en zone protégée intacte : " + worldIntegrity(helper, claimed));
				helper.assertTrue(protectedShip.getBlockState(BlockPos.ZERO).isAir() || !BuildStage.isComplete(protectedShip.getBlockState(BlockPos.ZERO)),
					"vaisseau protégé d'un non-allié intact : la propriété ne protège plus contre la destruction");
				helper.assertTrue(freeShip.getBlockState(BlockPos.ZERO).isAir() || !BuildStage.isComplete(freeShip.getBlockState(BlockPos.ZERO)),
					"vaisseau sans propriétaire abîmé");
			})
			.thenExecuteAfter(1, () -> {
				// Explosion de missile au ras de la zone protégée : elle est épargnée, la case voisine abîmée ; protection levée, la
				// zone l'est à son tour.
				BlockPos neighbour = new BlockPos(4, 2, 1);
				helper.setBlock(neighbour, ModBlocks.LIGHT_ARMOR_BLOCK);
				Shooter shooter = Shooter.of(guns.getFirst().gridContext(), guns.getFirst(), null);
				Vec3 center = Vec3.atCenterOf(helper.absolutePos(claimed)).add(-1.0, 0.5, 0.0);
				WeaponExplosions.explode(helper.getLevel(), null, center, BlockDefinitions.MISSILE, shooter);
				helper.assertTrue(worldIntegrity(helper, claimed) > 199.99F, "zone protégée épargnée par l'explosion");
				helper.assertTrue(!helper.getBlockState(neighbour).is(ModBlocks.LIGHT_ARMOR_BLOCK) || worldIntegrity(helper, neighbour) < 199.99F,
					"case voisine, hors zone, abîmée");
				Shooter free = Shooter.of(guns.getFirst().gridContext(), guns.getFirst(), null);
				DENIED.remove(claimedAbs);
				WeaponExplosions.explode(helper.getLevel(), null, center, BlockDefinitions.MISSILE, free);
				helper.assertTrue(!helper.getBlockState(claimed).is(ModBlocks.LIGHT_ARMOR_BLOCK) || worldIntegrity(helper, claimed) < 199.99F,
					"sans protection : abîmée");
			})
			.thenExecuteAfter(1, () -> {
				DENIED.remove(claimedAbs);
				protectedShip.discard();
				freeShip.discard();
			})
			.thenSucceed();
	}

	// --- L4.4 : missiles ----------------------------------------------------------------------------------------------

	/**
	 * Missile contre un cube 3 × 3 × 3 d'armures légères (vaisseau immobile, sans propriétaire) : chaque bloc perd
	 * {@code max(0, 1 − d/4) × 500} points (d : distance du centre de l'explosion au centre du bloc) ; au-delà de 200, il est
	 * détruit. Dégâts des armes sur tous les blocs (2026-10-21) : la terre au ras de l'impact (à ≈ 2 m du centre, ≈ 245 points
	 * pour 85 de résistance) est détruite et lâchée, au lieu de rester intacte comme avant (blocs vanilla immunisés).
	 */
	@GameTest(environment = WEAPONS, maxTicks = 100)
	public void missileDamagesOtherShipIntegrity(GameTestHelper helper) {
		backstop(helper, 7);
		WeaponBlockEntity launcher = worldGun(helper, ModBlocks.MISSILE_LAUNCHER, new BlockPos(1, 3, 3), 1);
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(2, 2, 2), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(4, 2, 2));
		BlockPos dirt = new BlockPos(3, 1, 3);
		helper.setBlock(dirt, Blocks.DIRT);
		helper.startSequence()
			.thenExecuteAfter(12, () -> helper.assertTrue(launcher.availableRounds() == 1 && launcher.shootOnce(), "missile chargé, tiré"))
			.thenExecuteAfter(12, () -> {
				helper.assertValueEqual(launcher.shotsFired(), 1L, "un missile");
				Vec3 center = WeaponExplosions.recentCenterNear(ship.getTransform().toWorld(new Vec3(1.5, 1.5, 1.5)), 4.0);
				helper.assertTrue(center != null, "explosion");
				Vec3 local = ship.getTransform().toLocal(center);
				helper.assertTrue(local.x < 0.0 && local.x > -0.6, "explosion devant la face touchée : " + local);
				int destroyed = 0;
				int damaged = 0;
				for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(2, 2, 2))) {
					float points = (float) (Math.max(0.0, 1.0 - local.distanceTo(Vec3.atCenterOf(pos)) / 4.0) * 500.0);
					BlockState state = ship.getBlockState(pos);
					if (points >= 200.0F - 0.01F) {
						helper.assertTrue(state.isAir(), "détruit en " + pos.toShortString() + " (" + points + " points)");
						destroyed++;
					} else {
						float left = integrity(ship.gridContext(), pos);
						helper.assertTrue(Math.abs(left - (200.0F - points)) < 0.05F, "intégrité en " + pos.toShortString() + " : " + left
							+ ", attendu " + (200.0F - points));
						damaged++;
					}
				}
				helper.assertTrue(destroyed >= 9 && damaged >= 3, "détruits " + destroyed + ", endommagés " + damaged);
				helper.assertTrue(helper.getBlockState(dirt).isAir(), "terre au ras de l'impact détruite par le souffle");
				helper.assertValueEqual(TopologyTests.droppedItems(helper, new AABB(helper.absolutePos(dirt)).inflate(3.0), Items.DIRT), 1,
					"terre lâchée");
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Missile contre un mur qui passe à 2 m/s devant le lanceur : le balayage relatif le touche, ses blocs sont abîmés. Le mur
	 * part à un bloc du mur de barrières z = −1 (il le touchait par sa face arrière) et finit à 0,8 bloc de celui de z = 8.
	 */
	@GameTest(environment = WEAPONS, maxTicks = 100)
	public void missileHitsMovingShip(GameTestHelper helper) {
		backstop(helper, 7);
		WeaponBlockEntity launcher = worldGun(helper, ModBlocks.MISSILE_LAUNCHER, new BlockPos(1, 3, 3), 1);
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(0, 2, 4), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(5, 2, 1));
		IntSupplier contacts = TopologyTests.worldContacts(helper, ship);
		helper.startSequence()
			.thenExecuteAfter(12, () -> {
				ship.setVelocity(new Vector3d(0.0, 0.0, 2.0));
				helper.assertTrue(launcher.shootOnce(), "tiré");
			})
			.thenExecuteAfter(12, () -> {
				if (contacts.getAsInt() > 0) {
					TopologyTests.children(helper, ship).forEach(ShipEntity::discard);
					ship.discard();
					helper.fail("vol libre attendu : " + contacts.getAsInt() + " contact(s) avec le monde pendant le passage");
				}
				helper.assertTrue(WeaponExplosions.recentCenterNear(ship.getTransform().toWorld(new Vec3(0.5, 1.5, 2.5)), 5.0) != null, "explosion");
				helper.assertTrue(ship.getVelocity().z() > 1.5 || ship.isRemoved(), "le mur bougeait");
				int hurt = 0;
				for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(0, 2, 4))) {
					if (!BuildStage.isComplete(ship.getBlockState(pos)) || ship.getBlockState(pos).isAir()) {
						hurt++;
					}
				}
				helper.assertTrue(hurt >= 3, "blocs abîmés : " + hurt);
				TopologyTests.children(helper, ship).forEach(ShipEntity::discard);
				ship.discard();
			})
			.thenSucceed();
	}

	// --- L4.5 : tourelles --------------------------------------------------------------------------------------------

	/**
	 * Tourelles : (1) à bord d'un vaisseau, une armure de sa propre coque devant la tête : la tourelle ne tire pas sur le monstre
	 * (pas de tir à travers sa coque) ; (2) l'armure retirée et le vaisseau en vol à 0,5 m/s, elle abat le monstre ; (3) une
	 * tourelle du monde (2 kW, munitions du cargo) abat un monstre qui file à 4 m/s ; elle a le droit de viser les joueurs et
	 * n'en vise aucun de l'équipage ; un villageois reste indemne.
	 */
	@GameTest(environment = WEAPONS, maxTicks = 400)
	public void turretsTargetHostilesRespectCrewAndHull(GameTestHelper helper) {
		backstop(helper, 7);
		UUID owner = UUID.randomUUID();
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(new BlockPos(0, 0, 0), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(1, 0, 0), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		storage.setBlockState(new BlockPos(2, 0, 0), facing(ModBlocks.GATLING_TURRET, Direction.UP));
		BlockPos hull = new BlockPos(3, 1, 0);
		storage.setBlockState(new BlockPos(3, 0, 0), TopologyTests.armor());
		storage.setBlockState(hull, TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(0, 2, 2));
		ship.setOwner(owner, "proprio");
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, BlockPos.ZERO, BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		TopologyTests.hosted(helper, ship, new BlockPos(1, 0, 0), CargoContainerBlockEntity.class).setItem(0, new ItemStack(ModItems.GATLING_AMMO, 2));
		TurretBlockEntity shipTurret = TopologyTests.hosted(helper, ship, new BlockPos(2, 0, 0), TurretBlockEntity.class);
		shipTurret.setRange(16.0);
		LivingEntity first = target(helper, EntityTypes.HUSK, new Vec3(5.5, 2.4, 2.5));

		BlockPos worldTurretPos = new BlockPos(1, 1, 6);
		helper.setBlock(worldTurretPos.west(), ModBlocks.BATTERY);
		helper.getBlockEntity(worldTurretPos.west(), BatteryBlockEntity.class).setStored(1.0);
		helper.setBlock(worldTurretPos.below(), ModBlocks.SMALL_CARGO_CONTAINER);
		helper.getBlockEntity(worldTurretPos.below(), CargoContainerBlockEntity.class).setItem(0, new ItemStack(ModItems.GATLING_AMMO, 2));
		helper.setBlock(worldTurretPos, facing(ModBlocks.GATLING_TURRET, Direction.UP));
		TurretBlockEntity worldTurret = helper.getBlockEntity(worldTurretPos, TurretBlockEntity.class);
		worldTurret.setPlacer(owner);
		worldTurret.setRange(16.0);
		worldTurret.setEnabled(false);
		helper.getBlockEntity(worldTurretPos.west(), BatteryBlockEntity.class).setStored(
			helper.getBlockEntity(worldTurretPos.west(), BatteryBlockEntity.class).capacity());
		LivingEntity villager = target(helper, EntityTypes.VILLAGER, new Vec3(4.5, 1.0, 4.5));
		LivingEntity[] second = new LivingEntity[1];
		ServerPlayer[] crew = new ServerPlayer[1];
		double[] lane = {3.5};
		double[] step = {0.2};
		helper.startSequence()
			.thenExecuteAfter(40, () -> {
				helper.assertValueEqual(shipTurret.shotsFired(), 0L, "pas de tir à travers sa propre coque");
				helper.assertTrue(first.isAlive() && first.getHealth() == first.getMaxHealth(), "monstre indemne derrière la coque");
				helper.assertTrue(shipTurret.status() == WeaponStatus.SEARCHING || shipTurret.status() == WeaponStatus.BLOCKED,
					"tourelle masquée : " + shipTurret.status());
				ship.gridContext().setBlockState(hull, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
				ship.setVelocity(new Vector3d(0.0, 0.0, 0.5));
			})
			.thenWaitUntil(() -> helper.assertTrue(!first.isAlive(), "monstre abattu par la tourelle du vaisseau en vol"))
			.thenExecute(() -> {
				helper.assertTrue(shipTurret.shotsFired() > 0, "la tourelle du vaisseau a tiré");
				ship.setVelocity(new Vector3d(0.0, 0.0, 0.0));
				shipTurret.setEnabled(false);
				worldTurret.setEnabled(true);
				crew[0] = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 1, 4), "proprio", owner);
				// Joueurs visables (réglage serveur et tourelle) : l'équipage ne l'est pas, un étranger si (vérifié dans ce tick,
				// avant tout tir : les autres tests du lot n'en voient rien).
				ServerPlayer stranger = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(5, 1, 4), "intrus-"
					+ UUID.randomUUID().toString().substring(0, 6));
				WeaponSettings.turretsTargetPlayers = true;
				worldTurret.setTargetPlayers(true);
				Shooter shooter = Shooter.of(worldTurret.gridContext(), worldTurret, null);
				Vec3 pivot = worldTurret.gridContext().toWorld(worldTurret.pivot());
				Vec3 up = worldTurret.gridContext().toWorldDir(worldTurret.facing().getUnitVec3());
				helper.assertTrue(!TurretTargeting.stillValid(helper.getLevel(), worldTurret, shooter, pivot, up, new TurretTargeting.EntityTarget(crew[0])),
					"équipage jamais visé");
				// Tir ami actif (réglage par défaut) : la tourelle ne vise pas non plus son équipage (le tir ami ne règle que les dégâts).
				// Basculé et rendu dans le même tick : aucun autre test du lot ne le voit.
				boolean friendlyFire = WeaponSettings.friendlyFire;
				WeaponSettings.friendlyFire = true;
				try {
					helper.assertTrue(!TurretTargeting.stillValid(helper.getLevel(), worldTurret, shooter, pivot, up, new TurretTargeting.EntityTarget(crew[0])),
						"équipage visé avec le tir ami actif");
				} finally {
					WeaponSettings.friendlyFire = friendlyFire;
				}
				helper.assertTrue(TurretTargeting.stillValid(helper.getLevel(), worldTurret, shooter, pivot, up, new TurretTargeting.EntityTarget(stranger)),
					"étranger visable quand c'est permis");
				WeaponSettings.turretsTargetPlayers = false;
				worldTurret.setTargetPlayers(false);
				ConstructionTests.remove(helper, stranger);
				second[0] = target(helper, EntityTypes.HUSK, new Vec3(lane[0], 1.9, 6.5));
			})
			.thenWaitUntil(() -> {
				// Le monstre file à 4 m/s entre x = 3,5 et 6,3.
				LivingEntity husk = second[0];
				if (husk.isAlive()) {
					lane[0] += step[0];
					if (lane[0] > 6.3 || lane[0] < 3.5) {
						step[0] = -step[0];
						lane[0] += 2.0 * step[0];
					}
					husk.setPos(helper.absoluteVec(new Vec3(lane[0], 1.9, 6.5)));
				}
				helper.assertTrue(!husk.isAlive(), "monstre à 4 m/s abattu par la tourelle du monde");
			})
			.thenExecute(() -> {
				helper.assertTrue(worldTurret.shotsFired() > 0, "la tourelle du monde a tiré");
				helper.assertValueEqual(crew[0].getHealth(), crew[0].getMaxHealth(), "équipage jamais visé");
				helper.assertValueEqual(villager.getHealth(), villager.getMaxHealth(), "villageois indemne");
				ConstructionTests.remove(helper, crew[0]);
				villager.discard();
				ship.discard();
			})
			.thenSucceed();
	}


	// --- Serveur dédié ---------------------------------------------------------------------------------------------------

	/**
	 * Serveur dédié (simulé) en mode automatique : la gatling équipée ne tire pas, état « désactivées », message au pilote,
	 * munitions intactes. {@code /spacecraft weapons mode on} l'active (règle gardée avec le monde) et elle tire ;
	 * {@code /spacecraft weapons reset} revient au mode automatique.
	 */
	@GameTest(environment = DEDICATED, maxTicks = 200)
	public void weaponsDisabledOnDedicatedByDefault(GameTestHelper helper) {
		backstop(helper, 7);
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(new BlockPos(0, 0, 0), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		storage.setBlockState(new BlockPos(1, 0, 0), facing(ModBlocks.GATLING_GUN, Direction.EAST));
		BlockPos seat = new BlockPos(0, 1, 0);
		Cockpits.put(storage, seat, Direction.EAST);
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 2, 3));
		CargoContainerBlockEntity cargo = TopologyTests.hosted(helper, ship, BlockPos.ZERO, CargoContainerBlockEntity.class);
		cargo.setItem(0, new ItemStack(ModItems.GATLING_AMMO, 1));
		WeaponBlockEntity gun = TopologyTests.hosted(helper, ship, new BlockPos(1, 0, 0), WeaponBlockEntity.class);
		CockpitBlockEntity cockpit = TopologyTests.hosted(helper, ship, seat, CockpitBlockEntity.class);
		cockpit.setToolbar(ActionList.EMPTY.with(0, Optional.of(new ActionSlot(new ActionTarget.BlockRef(gun.blockId()), EquipService.EQUIP))));
		ServerPlayer pilot = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(2, 6, 2), "pilot-" + UUID.randomUUID().toString().substring(0, 6));
		RateLimits.forget(pilot);
		helper.assertValueEqual(ship.trySeat(pilot, seat), InteractionResult.SUCCESS, "pilote assis");
		int[] seq = {0};
		helper.onEachTick(() -> ShipServerHandlers.onPilotInput(pilot,
			new PilotInputPayload(ship.getId(), PilotInput.ZERO, PilotInputPayload.FLAG_FIRE, ++seq[0])));
		ServerLevel level = helper.getLevel();
		helper.startSequence()
			.thenExecuteAfter(12, () -> {
				helper.assertTrue(!WeaponSettings.active(level.getServer()), "inactives par défaut sur serveur dédié");
				helper.assertTrue(ToolbarService.onTrigger(pilot, new ToolbarTriggerPayload(ship.getId(), seat, 0)).accepted(), "équipée");
			})
			.thenExecuteAfter(10, () -> {
				helper.assertValueEqual(gun.shotsFired(), 0L, "aucun tir");
				helper.assertValueEqual(gun.status(), WeaponStatus.DISABLED, "état « désactivées »");
				helper.assertTrue(WeaponService.noticed(pilot.getUUID()), "message « Armes désactivées sur ce serveur »");
				helper.assertValueEqual(rounds(cargo, gun), ROUNDS, "munitions intactes");
				level.getServer().getCommands().performPrefixedCommand(level.getServer().createCommandSourceStack(), "spacecraft weapons mode on");
				helper.assertValueEqual(WeaponSettings.mode, WeaponSettings.Mode.ON, "commande appliquée");
				helper.assertValueEqual(level.getServer().getDataStorage().computeIfAbsent(WeaponSettingsData.TYPE).rules().mode(),
					WeaponSettings.Mode.ON, "règle gardée avec le monde");
			})
			.thenExecuteAfter(10, () -> {
				helper.assertTrue(gun.shotsFired() >= 3, "activées par la commande : tir");
				level.getServer().getCommands().performPrefixedCommand(level.getServer().createCommandSourceStack(), "spacecraft weapons reset");
				helper.assertValueEqual(WeaponSettings.mode, WeaponSettings.Mode.AUTO, "retour au mode automatique");
				pilot.stopRiding();
				ConstructionTests.remove(helper, pilot);
				ship.discard();
			})
			.thenSucceed();
	}

	// --- Coût ------------------------------------------------------------------------------------------------------------

	/**
	 * Coût borné de beaucoup de projectiles : 25 balles par tick tirées vers le ciel pendant 80 ticks (≈ 500 en vol) ; pas des
	 * balles mesuré sur les 40 derniers ticks (cible 0,5 ms, borne 1,5 ms). Plafond : au-delà de {@code maxBullets}, l'ajout est
	 * refusé, et une gatling au plafond ne consomme aucune munition.
	 */
	@GameTest(environment = PERF, maxTicks = 160)
	public void manyBulletsCostBounded(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos gunPos = new BlockPos(2, 1, 3);
		WeaponBlockEntity gun = worldGun(helper, ModBlocks.GATLING_GUN, gunPos, 1);
		helper.setBlock(gunPos.east(), Blocks.BEDROCK);
		Shooter shooter = Shooter.anonymous();
		RandomSource random = RandomSource.create(5L);
		// Au-dessus du plafond de barrières qui enferme la structure du test : rien ne les arrête avant la fin de leur vie.
		Vec3 origin = helper.absoluteVec(new Vec3(4.5, 12.0, 4.5));
		List<Long> samples = new ArrayList<>();
		int[] max = {0};
		int savedCap = WeaponSettings.maxBullets;
		helper.startSequence()
			.thenExecuteFor(80, () -> {
				BulletSystem bullets = bullets(level);
				for (int i = 0; i < 25; i++) {
					Vec3 dir = com.spacecraft.combat.Spread.disperse(new Vec3(0, 1, 0), Math.toRadians(10.0), random);
					bullets.add(origin, dir.scale(400.0), BlockDefinitions.GATLING, shooter);
				}
				max[0] = Math.max(max[0], bullets.lastStepCount());
				if (bullets.lastStepCount() >= 400 && helper.getTick() > 40) {
					samples.add(bullets.lastStepNanos());
				}
			})
			.thenExecute(() -> {
				// ≈ 500 tirées, mais une balle qui entre dans un chunk absent s'éteint, et leur nombre dépend de la charge de la machine
				// (447 et 448 vus en suite complète) : 400 suffit à mesurer le coût (même seuil que l'échantillonnage).
				helper.assertTrue(max[0] >= 400, "≈ 500 balles en vol : " + max[0]);
				List<Long> sorted = samples.stream().sorted().toList();
				long median = sorted.get(sorted.size() / 2);
				SpaceCraft.LOGGER.info("[WeaponPerf] {} balles : pas médian {} ms, meilleur {} ms, pire {} ms sur {} ticks (cible 0,5 ms)", max[0],
					String.format(Locale.ROOT, "%.3f", median / 1.0e6), String.format(Locale.ROOT, "%.3f", sorted.getFirst() / 1.0e6),
					String.format(Locale.ROOT, "%.3f", sorted.getLast() / 1.0e6), sorted.size());
				helper.assertTrue(median < 1_500_000L, "pas des balles : " + median / 1.0e6 + " ms (borne 1,5 ms)");
				BulletSystem bullets = bullets(level);
				WeaponSettings.maxBullets = bullets.size();
				helper.assertTrue(!bullets.add(origin, new Vec3(0, 400, 0), BlockDefinitions.GATLING, shooter), "plafond : ajout refusé");
				// Plafond atteint pendant toute la suite (les balles en vol s'éteignent) : aucune place.
				WeaponSettings.maxBullets = 0;
				gun.setContinuous(true);
			})
			.thenExecuteAfter(15, () -> {
				helper.assertValueEqual(gun.shotsFired(), 0L, "au plafond, la gatling ne tire pas");
				helper.assertValueEqual(gun.availableRounds(), ROUNDS, "aucune munition consommée sans tir");
				gun.setContinuous(false);
				WeaponSettings.maxBullets = savedCap;
			})
			.thenSucceed();
	}

	private static BulletSystem bullets(ServerLevel level) {
		return WeaponService.bullets(level);
	}

	/**
	 * Coût de 20 tourelles alimentées en veille (recherche toutes les 10 ticks, étalée) : temps cumulé du combat des tourelles
	 * par tick, médiane sur 60 ticks (cible 0,3 ms, borne 0,9 ms).
	 */
	@GameTest(environment = PERF, maxTicks = 140)
	public void twentyTurretsBudget(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		List<TurretBlockEntity> turrets = new ArrayList<>();
		for (int x = 0; x < 5; x++) {
			for (int z = 0; z < 4; z++) {
				BlockPos pos = new BlockPos(1 + x, 1, 1 + z);
				helper.setBlock(pos, facing(ModBlocks.GATLING_TURRET, Direction.UP));
			}
		}
		helper.setBlock(new BlockPos(0, 1, 1), ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(new BlockPos(0, 1, 1), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		for (int x = 0; x < 5; x++) {
			for (int z = 0; z < 4; z++) {
				turrets.add(helper.getBlockEntity(new BlockPos(1 + x, 1, 1 + z), TurretBlockEntity.class));
			}
		}
		List<Long> samples = new ArrayList<>();
		helper.startSequence()
			.thenExecuteAfter(20, () -> battery.setStored(battery.capacity()))
			.thenExecuteFor(60, () -> samples.add(WeaponService.lastTurretNanos(level)))
			.thenExecute(() -> {
				helper.assertTrue(turrets.stream().allMatch(turret -> turret.status() == WeaponStatus.SEARCHING || turret.status() == WeaponStatus.NO_AMMO),
					"tourelles alimentées, en veille : " + turrets.getFirst().status());
				List<Long> sorted = samples.stream().sorted().toList();
				long median = sorted.get(sorted.size() / 2);
				SpaceCraft.LOGGER.info("[WeaponPerf] 20 tourelles : médiane {} ms, pire {} ms par tick (cible 0,3 ms)",
					String.format(Locale.ROOT, "%.3f", median / 1.0e6), String.format(Locale.ROOT, "%.3f", sorted.getLast() / 1.0e6));
				helper.assertTrue(median < 900_000L, "20 tourelles : " + median / 1.0e6 + " ms (borne 0,9 ms)");
			})
			.thenSucceed();
	}

	// --- L4.7 : explosions vanilla ----------------------------------------------------------------------------------------

	/**
	 * Explosions vanilla : (C5) une explosion de rayon 3 à côté d'un vaisseau d'armures (sans propriétaire) retire à chaque bloc
	 * {@code ExplosionDamage.points(d, 3)} points ; (W7) une explosion de rayon 2 contre un assembleur du monde lui retire
	 * {@code points(d, 2)} points : il reste, endommagé, au lieu d'être réduit à une récupération.
	 */
	@GameTest(environment = EXPLOSIONS, maxTicks = 60)
	public void vanillaExplosionsDamageIntegrity(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(0, 2, 2), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(4, 2, 2));
		Vec3 center = ship.getTransform().toWorld(new Vec3(-1.5, 1.5, 1.5));
		helper.runAfterDelay(2, () -> {
			level.explode(null, center.x, center.y, center.z, 3.0F, Level.ExplosionInteraction.TNT);
			Vec3 local = ship.getTransform().toLocal(center);
			for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(0, 2, 2))) {
				float points = ExplosionDamage.points(local.distanceTo(Vec3.atCenterOf(pos)), 3.0);
				BlockState state = ship.getBlockState(pos);
				if (points >= 200.0F - 0.01F) {
					helper.assertTrue(state.isAir(), "bloc de vaisseau détruit en " + pos.toShortString());
				} else if (points > 0.0F) {
					helper.assertTrue(Math.abs(integrity(ship.gridContext(), pos) - (200.0F - points)) < 0.05F, "intégrité en " + pos.toShortString()
						+ " : " + integrity(ship.gridContext(), pos) + ", attendu " + (200.0F - points));
				}
			}
			helper.assertTrue(ship.getBlockState(new BlockPos(0, 1, 1)).isAir() || !BuildStage.isComplete(ship.getBlockState(new BlockPos(0, 1, 1))),
				"le bloc le plus proche est abîmé");

			BlockPos assembler = new BlockPos(1, 1, 6);
			helper.setBlock(assembler, ModBlocks.ASSEMBLER);
			float max = ConstructionDefinitions.get(ModBlocks.ASSEMBLER).maxIntegrity();
			Vec3 near = Vec3.atCenterOf(helper.absolutePos(assembler)).add(1.0, 0.0, 0.0);
			level.explode(null, near.x, near.y, near.z, 2.0F, Level.ExplosionInteraction.TNT);
			float expected = max - ExplosionDamage.points(1.0, 2.0);
			helper.assertBlockPresent(ModBlocks.ASSEMBLER, assembler);
			BuildStage stage = BuildStage.of(helper.getBlockState(assembler));
			helper.assertTrue(stage == BuildStage.DAMAGED || stage == BuildStage.PARTIAL, "assembleur abîmé, pas détruit : " + stage);
			helper.assertTrue(Math.abs(worldIntegrity(helper, assembler) - expected) < 0.05F, "intégrité de l'assembleur : "
				+ worldIntegrity(helper, assembler) + ", attendu " + expected);
			helper.assertTrue(ConstructionSettings.explosionReach > 0.0, "réglage");
			TopologyTests.children(helper, ship).forEach(ShipEntity::discard);
			ship.discard();
			helper.succeed();
		});
	}

	// --- Branchements de la fusion avec les lots 1, 5 et 6 (P9_DESIGN §8.9) ------------------------------------------------

	/**
	 * Vitesses des balles parties de la bouche {@code muzzle} (monde) : balle encore à la bouche, ou avancée en ligne droite le
	 * long de sa vitesse depuis elle. Les balles des autres tests du lot partent de bouches lointaines.
	 */
	private static List<Vec3> bulletsFrom(ServerLevel level, Vec3 muzzle) {
		BulletSystem bullets = WeaponService.bullets(level);
		List<Vec3> found = new ArrayList<>();
		for (int i = 0; i < bullets.size(); i++) {
			Vec3 offset = bullets.position(i).subtract(muzzle);
			Vec3 velocity = bullets.velocity(i);
			if (offset.length() < 1.0e-6 || offset.length() < 45.0 && offset.normalize().dot(velocity.normalize()) > 1.0 - 1.0e-9) {
				found.add(velocity);
			}
		}
		return found;
	}

	/** Bouche (monde) d'une arme fixe et direction de son canon (monde), par la pose courante de sa grille. */
	private static Vec3[] muzzleAndBarrel(WeaponBlockEntity gun) {
		GridContext context = gun.gridContext();
		Vec3 dir = gun.facing().getUnitVec3();
		return new Vec3[] {context.toWorld(Vec3.atCenterOf(gun.gridPos()).add(dir.scale(0.6))), context.toWorldDir(dir).normalize()};
	}

	/**
	 * Lot 1 : une gatling posée sur la tête d'un rotor du monde (axe vertical, tourelle maison) tire dans le repère de la tête.
	 * À θ = 0 puis, le rotor arrêté exactement à 90°, toutes ses balles partent de sa bouche dans l'axe de son canon (dispersion
	 * de 0,6° au plus) ; à 90°, cet axe est horizontal et perpendiculaire à l'est d'origine.
	 */
	@GameTest(environment = WEAPONS, maxTicks = 300)
	public void gatlingOnRotorHeadFiresInHeadFrame(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		JointBaseBlockEntity base = JointTests.worldBase(helper, new BlockPos(3, 1, 3), ModBlocks.ROTOR, Direction.UP, 1);
		BlockPos onHead = new BlockPos(0, 1, 0);
		WeaponBlockEntity[] gun = new WeaponBlockEntity[1];
		int[] checked = {0};
		double[] worst = {0.0};
		double[] spin = {0.0};
		Runnable collect = () -> {
			Vec3[] muzzle = muzzleAndBarrel(gun[0]);
			for (Vec3 velocity : bulletsFrom(level, muzzle[0])) {
				double angle = Math.toDegrees(Math.acos(Math.min(1.0, velocity.normalize().dot(muzzle[1]))));
				worst[0] = Math.max(worst[0], angle);
				checked[0]++;
			}
		};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(JointTests.head(helper, base) != null
				&& JointTests.clusterJoint(JointTests.requireHead(helper, base)) != null, "groupe formé"))
			.thenExecute(() -> {
				ShipEntity head = JointTests.requireHead(helper, base);
				helper.assertTrue(head.getBlockState(BlockPos.ZERO).getBlock() instanceof JointHeadBlock, "tête en (0, 0, 0) de son vaisseau");
				head.setBlockState(onHead, facing(ModBlocks.GATLING_GUN, Direction.EAST));
			})
			.thenExecuteAfter(1, () -> {
				gun[0] = TopologyTests.hosted(helper, JointTests.requireHead(helper, base), onHead, WeaponBlockEntity.class);
				gun[0].setItem(0, new ItemStack(ModItems.GATLING_AMMO, 2));
				helper.assertTrue(gun[0].setContinuous(true), "tir continu à θ = 0");
			})
			.thenExecuteFor(8, collect)
			.thenExecute(() -> {
				helper.assertTrue(checked[0] >= 3, "balles suivies à θ = 0 : " + checked[0]);
				gun[0].setContinuous(false);
				base.setTarget(Math.PI / 2.0);
			})
			.thenExecuteFor(6, () -> spin[0] = Math.max(spin[0], JointTests.requireHead(helper, base).getAngularVelocity().length()))
			.thenWaitUntil(() -> helper.assertTrue(Math.abs(base.value() - Math.PI / 2.0) < 1.0e-9 && base.rate() == 0.0,
				"rotor arrêté à 90° : " + base.value()))
			.thenExecute(() -> {
				Vec3 barrel = muzzleAndBarrel(gun[0])[1];
				helper.assertTrue(Math.abs(barrel.dot(new Vec3(1, 0, 0))) < 1.0e-6 && Math.abs(barrel.y) < 1.0e-6,
					"canon tourné d'un quart de tour avec la tête : " + barrel);
				checked[0] = 0;
				helper.assertTrue(gun[0].setContinuous(true), "tir continu à θ = 90°");
			})
			.thenExecuteFor(8, collect)
			.thenExecute(() -> {
				helper.assertTrue(checked[0] >= 3, "balles suivies à θ = 90° : " + checked[0]);
				helper.assertTrue(worst[0] <= BlockDefinitions.GATLING.spreadDeg() + 0.01, "balles dans l'axe du canon de la tête : écart "
					+ worst[0] + "°");
				gun[0].setContinuous(false);
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT,
					"[Weapons] gatling sur rotor : écart maximal %.3f° à l'axe du canon (θ = 0 et 90°), |ω| de la tête en rotation %.4f rad/s",
					worst[0], spin[0]));
				JointTests.discardHead(helper, base);
			})
			.thenSucceed();
	}

	/** Banc d'essai des programmes : batterie, bloc programmable et deux gatlings du groupe « Canons » vers le mur (x = 7). */
	private record SalvoRig(ProgrammableBlockEntity program, WeaponBlockEntity first, WeaponBlockEntity second) {
	}

	private static SalvoRig salvoRig(GameTestHelper helper) {
		backstop(helper, 7);
		helper.setBlock(new BlockPos(1, 1, 3), ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(new BlockPos(1, 1, 3), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		helper.setBlock(new BlockPos(2, 1, 3), facing(ModBlocks.GATLING_GUN, Direction.EAST));
		helper.setBlock(new BlockPos(2, 1, 4), facing(ModBlocks.GATLING_GUN, Direction.EAST));
		WeaponBlockEntity first = helper.getBlockEntity(new BlockPos(2, 1, 3), WeaponBlockEntity.class);
		WeaponBlockEntity second = helper.getBlockEntity(new BlockPos(2, 1, 4), WeaponBlockEntity.class);
		helper.setBlock(new BlockPos(1, 1, 4), facing(ModBlocks.PROGRAMMABLE_BLOCK, Direction.NORTH));
		ProgrammableBlockEntity program = helper.getBlockEntity(new BlockPos(1, 1, 4), ProgrammableBlockEntity.class);
		ScriptError error = program.setSource(ProgramGameTests.EXAMPLE_WEAPONS);
		helper.assertTrue(error == null, "exemple « Salve » refusé : " + (error == null ? "" : error.getMessage()));
		first.setItem(0, new ItemStack(ModItems.GATLING_AMMO, 2));
		second.setItem(0, new ItemStack(ModItems.GATLING_AMMO, 1));
		first.addGroup("Canons");
		second.addGroup("Canons");
		return new SalvoRig(program, first, second);
	}

	private static double property(SEBlockEntity blockEntity, String id) {
		return PropertyRegistry.read(blockEntity, id).orElse(Double.NaN);
	}

	private static ActionService.Result act(SEBlockEntity source, WeaponBlockEntity target, String action) {
		return ActionService.perform(source.gridContext(), new Agent.BlockAgent(source),
			new ActionSlot(new ActionTarget.BlockRef(target.blockId()), action));
	}

	/**
	 * Lot 6 : l'exemple « Salve » du README joué par un bloc programmable : munitions lues par {@code ammo} (200 et 100 coups
	 * chargés), un seul {@code shoot_once} pour le groupe : un coup par gatling, pas plus ; {@code status} « prête » avant et
	 * après.
	 */
	@GameTest(environment = WEAPONS, maxTicks = 200)
	public void programFiresSalvo(GameTestHelper helper) {
		SalvoRig rig = salvoRig(helper);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(rig.program().canRun() && rig.first().status() == WeaponStatus.READY
				&& rig.second().status() == WeaponStatus.READY, "programme alimenté, armes prêtes"))
			.thenExecute(() -> {
				helper.assertValueEqual(property(rig.first(), "ammo"), 200.0, "coups chargés (1re)");
				helper.assertValueEqual(property(rig.second(), "ammo"), 100.0, "coups chargés (2e)");
				helper.assertValueEqual(property(rig.first(), "status"), (double) WeaponStatus.READY.ordinal(), "propriété status : prête");
				helper.assertTrue(rig.program().requestRun(""), "lancement");
			})
			.thenWaitUntil(() -> helper.assertTrue(rig.program().runs() == 1, "exécuté"))
			.thenExecute(() -> {
				helper.assertTrue(rig.program().error() == null, "sans erreur : " + rig.program().error());
				helper.assertValueEqual(rig.program().output(), List.of("Feu ! 300 coups chargés"), "sortie");
			})
			.thenWaitUntil(() -> helper.assertTrue(rig.first().shotsFired() == 1 && rig.second().shotsFired() == 1, "un coup chacune"))
			.thenExecuteAfter(4, () -> {
				helper.assertTrue(rig.first().shotsFired() == 1 && rig.second().shotsFired() == 1, "un seul coup chacune");
				helper.assertValueEqual(property(rig.first(), "ammo"), 199.0, "199 coups restants");
				helper.assertValueEqual(property(rig.second(), "ammo"), 99.0, "99 coups restants");
				helper.assertValueEqual(property(rig.first(), "firing"), 0.0, "ne tire plus");
				helper.assertValueEqual(property(rig.second(), "status"), (double) WeaponStatus.READY.ordinal(), "de nouveau prête");
			})
			.thenSucceed();
	}

	/**
	 * Armes désactivées sur le serveur ({@code WeaponSettings.mode = OFF}) : état « désactivées » dès le repos (propriété
	 * {@code status}, terminal) ; les actions qui feraient tirer sont refusées sans effet pour la logique, cesser le tir reste
	 * permis ; l'exemple « Salve » se termine sans erreur ni action ({@code act} rend faux) et le dit ; rien n'est tiré ni
	 * consommé.
	 */
	@GameTest(environment = WEAPONS_OFF, maxTicks = 200)
	public void weaponActionsRefusedWhenDisabled(GameTestHelper helper) {
		SalvoRig rig = salvoRig(helper);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(rig.program().canRun() && rig.first().status() == WeaponStatus.DISABLED,
				"programme alimenté, arme « désactivée » au repos"))
			.thenExecute(() -> {
				helper.assertTrue(!WeaponSettings.active(helper.getLevel().getServer()), "armes coupées");
				helper.assertValueEqual(property(rig.first(), "status"), (double) WeaponStatus.DISABLED.ordinal(), "propriété status");
				helper.assertValueEqual(rig.first().statusDetail().key(), WeaponStatus.DISABLED.translationKey(), "état détaillé");
				helper.assertTrue(rig.first().statusDetail().bad(), "en alerte");
				for (String action : List.of("shoot_on", "shoot_once", "shoot_toggle")) {
					helper.assertValueEqual(act(rig.program(), rig.first(), action), ActionService.Result.REFUSED, "action " + action + " refusée");
				}
				helper.assertTrue(!rig.first().isContinuous(), "tir continu inchangé");
				helper.assertTrue(act(rig.program(), rig.first(), "shoot_off").accepted(), "cesser le tir : permis");
				rig.second().setContinuous(true);
				helper.assertValueEqual(act(rig.program(), rig.second(), "shoot_toggle"), ActionService.Result.OK, "basculer vers l'arrêt : permis");
				helper.assertTrue(!rig.second().isContinuous(), "tir continu coupé");
				helper.assertTrue(rig.program().requestRun(""), "lancement");
			})
			.thenWaitUntil(() -> helper.assertTrue(rig.program().runs() == 1, "exécuté"))
			.thenExecuteAfter(5, () -> {
				helper.assertTrue(rig.program().error() == null, "sans erreur : " + rig.program().error());
				helper.assertValueEqual(rig.program().output(), List.of("Armes désactivées sur ce serveur"), "sortie");
				helper.assertTrue(rig.first().shotsFired() == 0 && rig.second().shotsFired() == 0, "aucun tir");
				helper.assertValueEqual(property(rig.first(), "ammo"), 200.0, "munitions intactes (1re)");
				helper.assertValueEqual(property(rig.second(), "ammo"), 100.0, "munitions intactes (2e)");
				helper.assertTrue(!rig.first().isContinuous() && !rig.second().isContinuous(), "aucune arme laissée en tir continu");
			})
			.thenSucceed();
	}

	/**
	 * Lot 5 : un plan garde les armes comme tout bloc constructible (orientation, palier complet) ; projetées, elles ne sont
	 * pas indicatives et une soudeuse peut en poser le squelette (gatling, lance-missiles, tourelle gatling et tourelle
	 * lance-missiles, autour du projecteur).
	 */
	@GameTest(maxTicks = 100)
	public void blueprintOfArmedShip(GameTestHelper helper) {
		Map<Block, Direction> weapons = Map.of(ModBlocks.GATLING_GUN, Direction.SOUTH, ModBlocks.MISSILE_LAUNCHER, Direction.EAST,
			ModBlocks.GATLING_TURRET, Direction.UP, ModBlocks.MISSILE_TURRET, Direction.UP);
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, facing(ModBlocks.PROJECTOR, Direction.NORTH));
		storage.setBlockState(new BlockPos(0, 0, 1), facing(ModBlocks.GATLING_GUN, Direction.SOUTH));
		storage.setBlockState(new BlockPos(1, 0, 0), facing(ModBlocks.MISSILE_LAUNCHER, Direction.EAST).setValue(BuildStage.PROPERTY, BuildStage.DAMAGED));
		storage.setBlockState(new BlockPos(0, 1, 0), facing(ModBlocks.GATLING_TURRET, Direction.UP));
		storage.setBlockState(new BlockPos(0, 0, -1), facing(ModBlocks.MISSILE_TURRET, Direction.UP));
		BlueprintData plan = BlueprintData.capture(UUID.randomUUID(), "Armé", UUID.randomUUID(), "Testeur", System.currentTimeMillis(),
			storage, state -> state.is(ModBlocks.PROJECTOR));
		helper.assertValueEqual(plan.blockCount(), 5, "projecteur et quatre armes");
		Map<Block, BlockState> captured = new java.util.HashMap<>();
		plan.forEachBlock((x, y, z, state) -> captured.put(state.getBlock(), state));
		weapons.forEach((block, dir) -> {
			BlockState state = captured.get(block);
			helper.assertTrue(state != null && SEBlock.facing(state) == dir && BuildStage.isComplete(state), "dans le plan : " + block + " → " + state);
			helper.assertTrue(GridCells.constructible(state) && ConstructionDefinitions.get(block).allowedFacings().contains(dir),
				"constructible par projection : " + block);
		});
		BlockPos batteryPos = new BlockPos(1, 1, 2);
		helper.setBlock(batteryPos, ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(batteryPos, BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		BlockPos projectorPos = batteryPos.east();
		helper.setBlock(projectorPos, facing(ModBlocks.PROJECTOR, Direction.NORTH));
		ProjectorBlockEntity projector = helper.getBlockEntity(projectorPos, ProjectorBlockEntity.class);
		projector.setPlan(plan);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(projector.isProjecting(), "projection active"))
			.thenExecute(() -> {
				ProjectionCompare.Report report = projector.refreshReport();
				helper.assertValueEqual(report.remaining(), 4, "quatre armes à construire");
				helper.assertValueEqual(report.indicative(), 0, "aucune case indicative");
				int[] buildable = {0};
				GridContext context = projector.gridContext();
				projector.projection().forEachCell((gridPos, cell) -> {
					Direction dir = weapons.get(cell.planState().getBlock());
					if (dir != null) {
						ProjectionService.Buildable build = ProjectionService.buildableAt(context, gridPos);
						helper.assertTrue(build != null && build.state().is(cell.planState().getBlock()) && SEBlock.facing(build.state()) == dir,
							"squelette posable par une soudeuse : " + cell.planState());
						buildable[0]++;
					}
				});
				helper.assertValueEqual(buildable[0], 4, "quatre armes projetées");
				projector.setPlan(null);
			})
			.thenSucceed();
	}
}
