package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.BulletSystem;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.WeaponExplosions;
import com.spacecraft.combat.WeaponService;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.SESound;
import com.spacecraft.shield.ShieldGeneratorBlockEntity;
import com.spacecraft.shield.ShieldGuard;
import com.spacecraft.shield.ShieldSettings;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Générateur de bouclier (docs/SHIELD_FIELD_DESIGN.md) : ce qu'il arrête, ce qu'il laisse passer, qui il couvre, sa réserve et ce qu'un
 * rechargement en garde.
 */
public class ShieldGameTests {
	private static final String WEAPONS = "spacecraft-test:weapons";
	private static final BlockPos ORIGIN = new BlockPos(1, 4, 1);
	/** Batterie et générateur du vaisseau d'essai, sous sa plaque de blindage. */
	private static final BlockPos BATTERY = new BlockPos(1, 0, 1), GENERATOR = new BlockPos(2, 0, 1), SECOND = new BlockPos(3, 0, 1);
	/** Bloc de blindage visé, au bord ouest de la plaque. */
	private static final BlockPos TARGET = new BlockPos(0, 1, 1);

	/** Plaque de blindage 5 × 1 × 3, batterie pleine et générateur allumé dessous. */
	private static ShipEntity ship(GameTestHelper helper, BlockPos origin, boolean second) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 1, 0), new BlockPos(4, 1, 2), TopologyTests.armor());
		storage.setBlockState(BATTERY, ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(GENERATOR, ModBlocks.SHIELD_GENERATOR.defaultBlockState());
		if (second) {
			storage.setBlockState(SECOND, ModBlocks.SHIELD_GENERATOR.defaultBlockState());
		}
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		power(helper, ship, BATTERY);
		generator(helper, ship, GENERATOR).setEnabled(true);
		return ship;
	}

	private static void power(GameTestHelper helper, ShipEntity ship, BlockPos battery) {
		TopologyTests.hosted(helper, ship, battery, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
	}

	private static ShieldGeneratorBlockEntity generator(GameTestHelper helper, ShipEntity ship, BlockPos pos) {
		return TopologyTests.hosted(helper, ship, pos, ShieldGeneratorBlockEntity.class);
	}

	private static Vec3 at(ShipEntity ship, BlockPos local) {
		return ship.getTransform().toWorld(Vec3.atCenterOf(local));
	}

	private static void shoot(GameTestHelper helper, ShipEntity ship, BlockPos local, int count) {
		BulletSystem bullets = WeaponService.bullets(helper.getLevel());
		Vec3 from = at(ship, local).add(-0.9, 0.0, 0.0);
		for (int i = 0; i < count; i++) {
			helper.assertTrue(bullets.add(from, new Vec3(BlockDefinitions.GATLING.muzzleSpeed(), 0.0, 0.0), BlockDefinitions.GATLING, Shooter.natural(helper.getLevel())),
				"balle ajoutée");
		}
	}

	private static boolean intact(ShipEntity ship, BlockPos local) {
		ConstructionState state = ship.getStorage().getConstructionState(local);
		return !ship.getBlockState(local).isAir() && state == null;
	}

	/** Chargé, il arrête les balles et perd exactement leurs points ; coupé, la coque les prend. */
	@GameTest(environment = WEAPONS, maxTicks = 80)
	public void shieldStopsBulletsAndPaysForThem(GameTestHelper helper) {
		ShipEntity ship = ship(helper, ORIGIN, false);
		ShieldGeneratorBlockEntity shield = generator(helper, ship, GENERATOR);
		helper.startSequence()
			.thenExecuteAfter(6, () -> {
				shield.setCharge(1.0);
				helper.assertTrue(shield.isProtecting(), "bouclier levé");
				shoot(helper, ship, TARGET, 4);
			})
			.thenExecuteAfter(4, () -> {
				helper.assertTrue(intact(ship, TARGET), "coque intacte sous le bouclier");
				double spent = (1.0 - shield.charge()) * shield.capacity(), expected = 4.0 * BlockDefinitions.GATLING.blockDamage();
				helper.assertTrue(spent > 0.0 && spent <= expected * 1.01, "réserve prise : " + spent + " points pour au plus " + expected);
				helper.assertTrue(shield.pauseTicks() > 0, "la charge attend après un coup");
				shield.setEnabled(false);
			})
			.thenExecuteAfter(6, () -> shoot(helper, ship, TARGET, 4))
			.thenExecuteAfter(4, () -> {
				helper.assertFalse(intact(ship, TARGET), "bouclier coupé : la coque prend les balles");
				ship.discard();
			})
			.thenSucceed();
	}

	/** Un son de coup toutes les 4 ticks au plus, plus grave quand la réserve baisse ; puis il cède : un son au coup, un au générateur. */
	@GameTest(environment = "spacecraft-test:shield_sounds", maxTicks = 80)
	public void shieldSoundsStayFewUnderFire(GameTestHelper helper) {
		ShipEntity ship = ship(helper, ORIGIN, false);
		ShieldGeneratorBlockEntity shield = generator(helper, ship, GENERATOR);
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SPECTATOR, new BlockPos(2, 3, 1), "sons_bouclier");
		TestCleanups.always(helper, () -> probe.remove(helper));
		var fire = helper.startSequence().thenExecuteAfter(6, () -> {
			shield.setCharge(1.0);
			probe.reset();
		});
		int ticks = 16;
		for (int i = 0; i < ticks; i++) {
			fire.thenExecuteAfter(1, () -> helper.assertValueEqual(ShieldGuard.shot(ship, TARGET, 5.0F, Shooter.anonymous()), 0.0F, "coup arrêté"));
		}
		fire.thenIdle(5)
			.thenExecute(() -> {
				List<PacketProbe.Received> hits = BlockSoundGameTests.sounds(helper, probe, SESound.SHIELD_HIT);
				helper.assertTrue(hits.size() >= 3 && hits.size() <= ticks / 4 + 1, hits.size() + " sons pour " + ticks + " coups");
				for (int i = 0; i < hits.size(); i++) {
					ClientboundSoundPacket packet = (ClientboundSoundPacket) hits.get(i).packet();
					helper.assertValueEqual(packet.getVolume(), SESound.SHIELD_HIT.volume(), "volume d'un coup");
					helper.assertTrue(packet.getPitch() > 0.84F && packet.getPitch() <= 1.0F, "hauteur d'un coup : " + packet.getPitch());
					helper.assertTrue(i == 0 || hits.get(i).tick() - hits.get(i - 1).tick() >= 4L, "deux coups trop proches");
				}
				probe.reset();
				ShieldGuard.shot(ship, TARGET, 1_000_000.0F, Shooter.anonymous());
			})
			.thenIdle(6)
			.thenExecute(() -> {
				for (SESound sound : new SESound[] {SESound.SHIELD_BREAK, SESound.SHIELD_DOWN}) {
					List<PacketProbe.Received> played = BlockSoundGameTests.sounds(helper, probe, sound);
					helper.assertValueEqual(played.size(), 1, "sons " + sound);
					BlockSoundGameTests.assertAsInTheTable(helper, played, sound);
				}
				ship.discard();
			})
			.thenSucceed();
	}

	/** Un missile n'abîme aucun bloc d'un vaisseau au bouclier plein. */
	@GameTest(environment = WEAPONS, maxTicks = 60)
	public void shieldStopsMissileBlast(GameTestHelper helper) {
		ShipEntity ship = ship(helper, ORIGIN, false);
		ShieldGeneratorBlockEntity shield = generator(helper, ship, GENERATOR);
		int blocks = ship.getStorage().blockCount();
		helper.startSequence()
			.thenExecuteAfter(6, () -> {
				shield.setCharge(1.0);
				WeaponExplosions.explode(helper.getLevel(), null, at(ship, TARGET).add(0.0, 1.2, 0.0), BlockDefinitions.MISSILE, Shooter.natural(helper.getLevel()));
			})
			.thenExecuteAfter(10, () -> {
				helper.assertValueEqual(ship.getStorage().blockCount(), blocks, "blocs restants");
				helper.assertTrue(intact(ship, TARGET), "coque intacte");
				helper.assertTrue(shield.charge() < 1.0, "l'explosion coûte de la réserve");
				ship.discard();
			})
			.thenSucceed();
	}

	/** Réserve vidée : il cède, reste à terre vingt secondes, et ni un rechargement ni un second générateur n'abrègent cette pause. */
	@GameTest(environment = WEAPONS, maxTicks = 80)
	public void breakPauseSurvivesReloadAndTakeover(GameTestHelper helper) {
		ShipEntity ship = ship(helper, ORIGIN, true);
		ShieldGeneratorBlockEntity shield = generator(helper, ship, GENERATOR), second = generator(helper, ship, SECOND);
		CompoundTag[] saved = {null};
		ShipEntity[] loaded = {null};
		helper.startSequence()
			.thenExecuteAfter(6, () -> {
				shield.setCharge(0.2);
				float left = ShieldGuard.shot(ship, TARGET, 1_000_000.0F, Shooter.anonymous());
				helper.assertTrue(left > 900_000.0F, "le surplus atteint la coque : " + left);
				helper.assertFalse(shield.isProtecting(), "bouclier rompu");
				helper.assertTrue(shield.pauseTicks() >= 395, "pause de rupture : " + shield.pauseTicks());
				helper.assertValueEqual(ShieldGuard.shot(ship, TARGET, 10.0F, Shooter.anonymous()), 10.0F, "rompu, il ne prend plus rien");
			})
			.thenExecuteAfter(5, () -> {
				shield.setEnabled(false);
				second.setEnabled(true);
			})
			.thenExecuteAfter(25, () -> {
				helper.assertTrue(second.pauseTicks() > 300, "le second reprend la pause : " + second.pauseTicks());
				helper.assertValueEqual(second.charge(), 0.0, "charge du second");
				saved[0] = TopologyTests.save(helper, ship);
				ship.discard();
				loaded[0] = TopologyTests.read(helper, saved[0]);
				helper.assertTrue(helper.getLevel().addFreshEntity(loaded[0]), "vaisseau rechargé");
			})
			.thenExecuteAfter(8, () -> {
				ShieldGeneratorBlockEntity again = generator(helper, loaded[0], SECOND);
				helper.assertTrue(again.pauseTicks() > 280, "pause gardée au rechargement : " + again.pauseTicks());
				helper.assertValueEqual(again.charge(), 0.0, "charge après rechargement");
				loaded[0].discard();
			})
			.thenSucceed();
	}

	/** Rompu, rechargé, puis relayé par un second générateur resté coupé : la pause court toujours. Une charge illisible vaut zéro. */
	@GameTest(environment = WEAPONS, maxTicks = 80)
	public void breakPauseReachesIdleGenerators(GameTestHelper helper) {
		ShipEntity ship = ship(helper, ORIGIN, true);
		ShipEntity[] loaded = {null};
		helper.startSequence()
			.thenExecuteAfter(6, () -> {
				generator(helper, ship, GENERATOR).setCharge(0.2);
				ShieldGuard.shot(ship, TARGET, 1_000_000.0F, Shooter.anonymous());
				loaded[0] = TopologyTests.read(helper, TopologyTests.save(helper, ship));
				ship.discard();
				helper.assertTrue(helper.getLevel().addFreshEntity(loaded[0]), "vaisseau rechargé");
			})
			.thenExecuteAfter(4, () -> {
				generator(helper, loaded[0], GENERATOR).setEnabled(false);
				generator(helper, loaded[0], SECOND).setEnabled(true);
			})
			.thenExecuteAfter(25, () -> {
				ShieldGeneratorBlockEntity second = generator(helper, loaded[0], SECOND);
				helper.assertTrue(second.demand() > 0.0, "le second a pris le relais");
				helper.assertTrue(second.pauseTicks() > 300, "pause du second : " + second.pauseTicks());
				helper.assertValueEqual(second.charge(), 0.0, "charge du second");
				second.setCharge(Double.NaN);
				ShipEntity again = TopologyTests.read(helper, TopologyTests.save(helper, loaded[0]));
				helper.assertValueEqual(generator(helper, again, SECOND).charge(), 0.0, "charge illisible");
				loaded[0].discard();
			})
			.thenSucceed();
	}

	/** Charge et état gardés par un rechargement ; un seul générateur protège, l'autre attend sans rien consommer. */
	@GameTest(environment = WEAPONS, maxTicks = 60)
	public void chargeSurvivesReloadAndOnlyOneProtects(GameTestHelper helper) {
		ShipEntity ship = ship(helper, ORIGIN, true);
		generator(helper, ship, SECOND).setEnabled(true);
		ShipEntity[] loaded = {null};
		helper.startSequence()
			.thenExecuteAfter(25, () -> {
				ShieldGeneratorBlockEntity first = generator(helper, ship, GENERATOR), second = generator(helper, ship, SECOND);
				ShieldGeneratorBlockEntity leader = first.demand() > 0.0 ? first : second;
				helper.assertTrue(first.demand() > 0.0 != second.demand() > 0.0, "un seul consomme");
				leader.setCharge(1.0);
				helper.assertTrue(leader.isProtecting(), "le meneur protège");
				loaded[0] = TopologyTests.read(helper, TopologyTests.save(helper, ship));
				ship.discard();
				helper.assertTrue(helper.getLevel().addFreshEntity(loaded[0]), "vaisseau rechargé");
			})
			.thenExecuteAfter(6, () -> {
				double first = generator(helper, loaded[0], GENERATOR).charge(), second = generator(helper, loaded[0], SECOND).charge();
				helper.assertTrue(Math.max(first, second) > 0.99, "charge gardée : " + first + " et " + second);
				loaded[0].discard();
			})
			.thenSucceed();
	}

	/** Sans courant, il se vide et ne protège plus. */
	@GameTest(environment = WEAPONS, maxTicks = 520)
	public void starvedShieldFalls(GameTestHelper helper) {
		ShipEntity ship = ship(helper, ORIGIN, false);
		ShieldGeneratorBlockEntity shield = generator(helper, ship, GENERATOR);
		helper.startSequence()
			.thenExecuteAfter(6, () -> {
				shield.setCharge(1.0);
				TopologyTests.hosted(helper, ship, BATTERY, BatteryBlockEntity.class).setStored(0.0);
			})
			.thenExecuteAfter(100, () -> helper.assertTrue(shield.charge() < 0.85, "il se vide : " + shield.charge()))
			.thenWaitUntil(() -> helper.assertFalse(shield.isProtecting(), "encore levé : " + shield.charge()))
			.thenExecute(ship::discard)
			.thenSucceed();
	}

	/** Grandir garde les points, pas le pourcentage : fusionner un petit vaisseau chargé ne remplit pas un grand. */
	@GameTest(environment = WEAPONS, maxTicks = 60)
	public void growingKeepsPointsNotShare(GameTestHelper helper) {
		ShipEntity ship = ship(helper, ORIGIN, false);
		ShieldGeneratorBlockEntity shield = generator(helper, ship, GENERATOR);
		double[] points = {0.0};
		helper.startSequence()
			.thenExecuteAfter(6, () -> {
				shield.setCharge(0.5);
				shield.setEnabled(true);
				ShieldGuard.shot(ship, TARGET, 1.0F, Shooter.anonymous());
				points[0] = shield.charge() * shield.capacity();
				for (int x = 0; x < 5; x++) {
					for (int y = 2; y < 4; y++) {
						for (int z = 0; z < 3; z++) {
							ship.setBlockState(new BlockPos(x, y, z), TopologyTests.armor());
						}
					}
				}
			})
			.thenExecuteAfter(8, () -> {
				double now = shield.charge() * shield.capacity();
				helper.assertValueEqual(shield.capacity(), ShieldSettings.POINTS.get() + ShieldSettings.POINTS_PER_BLOCK.get() * 47.0, "réserve pleine");
				helper.assertTrue(Math.abs(now - points[0]) < 1.0, "points gardés : " + points[0] + " puis " + now);
				ship.discard();
			})
			.thenSucceed();
	}

	/** Explosion d'un bloc du vaisseau lui-même et propres tirs : de l'intérieur, le bouclier ne les arrête pas. Choc : à moitié prix. */
	@GameTest(environment = WEAPONS, maxTicks = 40)
	public void insideDamagePassesAndCrashIsShared(GameTestHelper helper) {
		ShipEntity ship = ship(helper, ORIGIN, false);
		ShieldGeneratorBlockEntity shield = generator(helper, ship, GENERATOR);
		helper.runAfterDelay(6, () -> {
			shield.setCharge(1.0);
			Vec3 at = Vec3.atCenterOf(TARGET);
			helper.assertValueEqual(ShieldGuard.blast(ship, ship, at, 50.0F), 50.0F, "sa propre explosion passe");
			helper.assertValueEqual(shield.charge(), 1.0, "sans rien coûter");
			helper.assertValueEqual(ShieldGuard.blast(ship, null, at, 50.0F), 0.0F, "une explosion du dehors est arrêtée");
			helper.assertTrue(shield.charge() < 1.0, "et coûte de la réserve");
			helper.assertValueEqual(ShieldGuard.crash(ship, at, 1000.0), 0.0, "l'énergie d'un choc est arrêtée");
			helper.assertValueEqual(ShieldGuard.crash(ship, at, 0.0), 0.0, "rien à arrêter");
			ship.discard();
			helper.succeed();
		});
	}

	/** Partie portée par un rotor : couverte par le même bouclier. */
	@GameTest(environment = WEAPONS, maxTicks = 80)
	public void articulatedPartIsCovered(GameTestHelper helper) {
		BlockPos generator = new BlockPos(0, 1, 2);
		ShipEntity ship = JointTests.shipWithBase(helper, new BlockPos(2, 2, 2), ModBlocks.ROTOR, Direction.UP, 1,
			storage -> storage.setBlockState(generator, ModBlocks.SHIELD_GENERATOR.defaultBlockState()));
		ShieldGeneratorBlockEntity shield = generator(helper, ship, generator);
		shield.setEnabled(true);
		helper.startSequence()
			.thenExecuteAfter(30, () -> {
				ShipEntity head = JointTests.requireHead(helper, JointTests.shipBase(helper, ship));
				shield.setCharge(1.0);
				helper.assertTrue(shield.isProtecting(), "bouclier levé");
				BlockPos cell = head.getStorage().bounds() == null ? BlockPos.ZERO : new BlockPos(head.getStorage().bounds().getCenter());
				helper.assertValueEqual(ShieldGuard.shot(head, cell, 20.0F, Shooter.anonymous()), 0.0F, "tir sur la tête du rotor arrêté");
				helper.assertTrue(shield.charge() < 1.0, "payé par la réserve du vaisseau");
				ship.setBlockState(generator, Blocks.AIR.defaultBlockState());
				helper.assertValueEqual(ShieldGuard.shot(head, cell, 20.0F, Shooter.anonymous()), 20.0F, "générateur retiré : plus rien, tout de suite");
				head.discard();
				ship.discard();
			})
			.thenSucceed();
	}

	/** Vaisseau amarré par connecteur : le bouclier du voisin ne le couvre pas. */
	@GameTest(environment = WEAPONS, maxTicks = 80)
	public void dockedNeighborIsNotCovered(GameTestHelper helper) {
		ShipBlockStorage storage = DockingTests.simpleA();
		storage.setBlockState(new BlockPos(0, 1, 0), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(0, 2, 0), ModBlocks.SHIELD_GENERATOR.defaultBlockState());
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(2, 3, 3), storage, DockingTests.simpleB(), new Vector3d(), 0.0);
		power(helper, pair.a(), new BlockPos(0, 1, 0));
		ShieldGeneratorBlockEntity shield = generator(helper, pair.a(), new BlockPos(0, 2, 0));
		shield.setEnabled(true);
		helper.startSequence()
			.thenExecuteAfter(3, () -> helper.assertValueEqual(
				DockingTests.docking(helper).lockForTests(pair.a(), DockingTests.CONNECTOR_A, pair.b(), DockingTests.CONNECTOR_B),
				DockingService.LockResult.LOCKED, "verrouillage"))
			.thenWaitUntil(() -> helper.assertTrue(DockingTests.cluster(pair.a()) != null, "pas encore amarrés"))
			.thenExecuteAfter(10, () -> {
				shield.setCharge(1.0);
				helper.assertValueEqual(ShieldGuard.shot(pair.a(), BlockPos.ZERO, 5.0F, Shooter.anonymous()), 0.0F, "le vaisseau au bouclier est couvert");
				helper.assertValueEqual(ShieldGuard.shot(pair.b(), BlockPos.ZERO, 5.0F, Shooter.anonymous()), 5.0F, "l'autre ne l'est pas");
				pair.a().discard();
				pair.b().discard();
			})
			.thenSucceed();
	}

	/** Blocs, objets et données d'un monde fait avec l'addon d'origine : lus comme les nôtres. */
	@GameTest
	public void addonWorldsAreConverted(GameTestHelper helper) {
		for (String name : List.of("shield_generator", "force_field_frame", "force_field")) {
			Identifier old = Identifier.fromNamespaceAndPath("shieldfield", name);
			Block ours = BuiltInRegistries.BLOCK.getValue(SpaceCraft.id(name));
			CompoundTag tag = new CompoundTag();
			tag.putString("Name", old.toString());
			BlockState read = BlockState.CODEC.parse(NbtOps.INSTANCE, tag).getOrThrow();
			helper.assertTrue(read.is(ours) && !read.isAir(), "bloc " + old + " lu comme " + read);
		}
		for (String name : List.of("shield_generator", "force_field_frame")) {
			Identifier old = Identifier.fromNamespaceAndPath("shieldfield", name);
			helper.assertTrue(BuiltInRegistries.ITEM.getValue(old) == BuiltInRegistries.ITEM.getValue(SpaceCraft.id(name)), "objet " + old);
			helper.assertTrue(BuiltInRegistries.BLOCK_ENTITY_TYPE.getValue(old) == BuiltInRegistries.BLOCK_ENTITY_TYPE.getValue(SpaceCraft.id(name)), "données " + old);
		}
		helper.succeed();
	}

	/** Dans le monde, le générateur ne fait rien et ne consomme rien. */
	@GameTest(environment = WEAPONS, maxTicks = 40)
	public void worldGeneratorIdles(GameTestHelper helper) {
		BlockPos pos = new BlockPos(2, 1, 2);
		helper.setBlock(pos, ModBlocks.SHIELD_GENERATOR);
		ShieldGeneratorBlockEntity shield = helper.getBlockEntity(pos, ShieldGeneratorBlockEntity.class);
		shield.setEnabled(true);
		helper.runAfterDelay(25, () -> {
			helper.assertValueEqual(shield.demand(), 0.0, "demande dans le monde");
			helper.assertValueEqual(shield.charge(), 0.0, "charge dans le monde");
			helper.succeed();
		});
	}
}
