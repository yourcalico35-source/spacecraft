package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.BulletSystem;
import com.spacecraft.combat.MissileEntity;
import com.spacecraft.combat.MissileGuidance;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.TurretAim;
import com.spacecraft.combat.TurretBlockEntity;
import com.spacecraft.combat.TurretGeometry;
import com.spacecraft.combat.TurretTargeting;
import com.spacecraft.combat.WeaponGeometry;
import com.spacecraft.combat.WeaponHolder;
import com.spacecraft.combat.WeaponService;
import com.spacecraft.combat.WeaponSettings;
import com.spacecraft.combat.WeaponStatus;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.AutoOrientation;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.BlockSuccessors;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.network.payload.ShipLocalMovePayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.physics.BlockMass;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.ObjIntConsumer;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.monster.cubemob.Slime;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Tourelles à leur vraie taille, 3 × 3 × 3 cases (BLOCS_GRANDE_TAILLE_DESIGN, lot 6) : mêmes arme, portée, puissance et masse que
 * l'ancienne ; tir au sol, contre un mur, sous un plafond et à bord d'un vaisseau qui avance et tourne, de −10° à +90°, chaque missile
 * éclatant sur sa cible ; une ancienne tourelle ne tire jamais moins qu'en 0.3.0, monstres près de sa butée compris ; monstres au pied, jusqu'au contact, et jusque sur la tête ; un bloc collé à l'empreinte
 * masque toujours, même à 200 m ; un tube bouché laisse tirer les autres, les six bouchés laissent la cible pour une autre ; vaisseau
 * étranger touché, vaisseau allié jamais ; munitions par les seuls ports ; endermen ignorés, joueurs invisibles visés, mobs laissés quand la
 * tourelle ne les vise pas. Un lot par test : la cible de l'un serait aussi
 * celle de l'autre. Départ des tirs dans toutes les directions : {@code TurretGeometryTest} (JUnit).
 */
public class SizedTurretGameTests {
	private static final String ROOM = "spacecraft-test:empty_32x24x32";
	private static final UUID OWNER = UUID.fromString("5e5e5e5e-0000-4000-8000-000000000006");
	private static final List<Block> TURRETS = List.of(ModBlocks.GATLING_TURRET_3X3X3, ModBlocks.MISSILE_TURRET_3X3X3);

	/** Cible d'un tir : lacet et tangage (degrés) dans le repère de la monture, distance au pivot. */
	private record Aim(double yaw, double pitch, double distance) {
	}

	private static final List<Aim> AIMS = List.of(new Aim(0.0, -10.0, 10.0), new Aim(180.0, 0.0, 10.0), new Aim(30.0, 30.0, 8.0),
		new Aim(-150.0, 60.0, 8.0), new Aim(0.0, 90.0, 8.0));

	/** Tourelle posée, batterie à son port de gauche, cargo chargé à celui de droite, et armure derrière sa monture. */
	private record Stand(TurretBlockEntity turret, CargoContainerBlockEntity cargo, List<BlockPos> blocks) {
		boolean intact(GameTestHelper helper) {
			return blocks.stream().allMatch(pos -> {
				BlockState state = helper.getBlockState(pos);
				return !state.isAir() && BuildStage.isComplete(state);
			});
		}
	}

	private static Stand stand(GameTestHelper helper, Block block, BlockPos main, ShapeOrientation orientation) {
		return stand(helper, block, main, orientation, false);
	}

	/** {@code back} : batterie et cargo côte à côte contre l'arrière, les flancs restent libres. */
	private static Stand stand(GameTestHelper helper, Block block, BlockPos main, ShapeOrientation orientation, boolean back) {
		List<BlockPos> blocks = new ArrayList<>();
		for (int x = 0; x < 3; x++) {
			for (int z = 0; z < 3; z++) {
				BlockPos behind = Footprints.outside(block, main, orientation, x, 0, z, Direction.DOWN);
				helper.setBlock(behind, ModBlocks.LIGHT_ARMOR_BLOCK);
				blocks.add(behind);
			}
		}
		Footprints.place(helper, block, main, orientation);
		blocks.addAll(Footprints.cells(block, main, orientation));
		BlockPos battery = back ? Footprints.outside(block, main, orientation, 0, 0, 2, Direction.SOUTH) : Footprints.outside(block, main, orientation, 0, 0, 1, Direction.WEST);
		helper.setBlock(battery, ModBlocks.BATTERY);
		BatteryBlockEntity cell = helper.getBlockEntity(battery, BatteryBlockEntity.class);
		cell.setStored(cell.capacity());
		BlockPos supply = back ? Footprints.outside(block, main, orientation, 1, 0, 2, Direction.SOUTH) : Footprints.outside(block, main, orientation, 2, 0, 1, Direction.EAST);
		helper.setBlock(supply, ModBlocks.SMALL_CARGO_CONTAINER);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(supply, CargoContainerBlockEntity.class);
		TurretBlockEntity turret = helper.getBlockEntity(main, TurretBlockEntity.class);
		// Un husk, avec son armure, prend deux missiles : deux piles pour cinq cibles.
		cargo.setItem(0, new ItemStack(turret.kind().ammo(), 8));
		cargo.setItem(1, new ItemStack(turret.kind().ammo(), 8));
		blocks.addAll(List.of(battery, supply));
		turret.setPlacer(OWNER);
		turret.setRange(TurretBlockEntity.MIN_RANGE);
		return new Stand(turret, cargo, blocks);
	}

	private static void remove(GameTestHelper helper, Stand stand) {
		stand.cargo().clearContent();
		stand.turret().clearContent();
		for (BlockPos pos : stand.blocks()) {
			helper.setBlock(pos, Blocks.AIR);
		}
	}

	/** Monstre immobile dont le centre est en {@code center} (monde). */
	private static LivingEntity still(GameTestHelper helper, EntityType<? extends Mob> type, Vec3 center, boolean invulnerable) {
		return still(helper, type, false, center, invulnerable);
	}

	private static LivingEntity still(GameTestHelper helper, EntityType<? extends Mob> type, boolean baby, Vec3 center, boolean invulnerable) {
		Mob mob = helper.spawn(type, helper.relativeVec(center));
		mob.setBaby(baby);
		mob.setNoAi(true);
		mob.setNoGravity(true);
		mob.setPersistenceRequired();
		mob.setInvulnerable(invulnerable);
		mob.setPos(center.x, center.y - mob.getBbHeight() / 2.0, center.z);
		return mob;
	}

	/** Point (monde) visé par ces angles depuis le pivot. */
	private static Vec3 point(TurretBlockEntity turret, Aim aim) {
		Vec3 dir = TurretAim.directionOf(turret.frame(), new TurretAim.Angles(Math.toRadians(aim.yaw()), Math.toRadians(aim.pitch())));
		return turret.gridContext().toWorld(turret.pivot().add(dir.scale(aim.distance())));
	}

	/**
	 * Tirs d'une tourelle sur une cible : aucun missile n'éclate ailleurs que sur elle tant qu'elle est debout, et pas plus de
	 * {@value #MOST_BULLETS} balles. L'état des blocs ne dirait rien : les règles des armes épargnent toujours la construction du tireur.
	 */
	private static final class Volley {
		private static final int MOST_BULLETS = 40;
		private final Set<MissileEntity> missiles = new HashSet<>();
		private @Nullable TurretBlockEntity turret;
		private @Nullable LivingEntity target;
		private long before;

		static Volley watch(GameTestHelper helper) {
			Volley volley = new Volley();
			helper.onEachTick(() -> volley.check(helper));
			return volley;
		}

		void start(TurretBlockEntity turret, LivingEntity target) {
			this.turret = turret;
			this.target = target;
			this.before = turret.shotsFired();
			missiles.clear();
		}

		private void check(GameTestHelper helper) {
			if (turret == null || target == null) {
				return;
			}
			missiles.addAll(turret.missilesInFlight());
			for (MissileEntity missile : missiles) {
				helper.assertTrue(missile.impact() == null || missile.impact().entity() == target, "missile éclaté sur " + missile.impact() + " au lieu de " + target);
			}
			helper.assertTrue(turret.kind().firesMissiles() || turret.shotsFired() - before <= MOST_BULLETS, turret.shotsFired() - before + " balles pour " + target);
			if (!target.isAlive()) {
				// Un missile parti avant sa mort finit où il peut.
				helper.assertTrue(turret.shotsFired() > before, target + " abattue sans la tourelle");
				turret = null;
			}
		}
	}

	/** Une cible après l'autre, chacune abattue, chaque missile sur elle ({@link Volley}). */
	private static GameTestSequence killAll(GameTestHelper helper, GameTestSequence sequence, Supplier<TurretBlockEntity> turret, List<Aim> aims, Volley volley) {
		LivingEntity[] target = new LivingEntity[1];
		for (Aim aim : aims) {
			long[] before = new long[1];
			sequence = sequence.thenExecute(() -> {
				target[0] = still(helper, EntityTypes.HUSK, point(turret.get(), aim), false);
				before[0] = turret.get().shotsFired();
				volley.start(turret.get(), target[0]);
			}).thenWaitUntil(() -> helper.assertTrue(!target[0].isAlive(), aim + " : cible debout, " + turret.get().status() + ", " + turret.get().shotsFired() + " coups, "
				+ turret.get().availableRounds() + " en réserve"))
				.thenExecuteAfter(4, () -> helper.assertTrue(turret.get().shotsFired() > before[0], aim + " : abattue par la tourelle"));
		}
		return sequence;
	}

	/** Chaque tourelle, l'une après l'autre, abat une cible dans chaque direction d'{@link #AIMS}. */
	private static void firesAllAround(GameTestHelper helper, BlockPos main, ShapeOrientation orientation) {
		GameTestSequence sequence = helper.startSequence();
		Volley volley = Volley.watch(helper);
		for (Block block : TURRETS) {
			Stand[] stand = new Stand[1];
			sequence = sequence.thenExecute(() -> stand[0] = stand(helper, block, main, orientation));
			sequence = killAll(helper, sequence, () -> stand[0].turret(), AIMS, volley);
			sequence = sequence.thenExecute(() -> remove(helper, stand[0])).thenIdle(5);
		}
		sequence.thenSucceed();
	}

	@GameTest(environment = "spacecraft-test:weapons_sized_floor", structure = ROOM, maxTicks = 900)
	public void sizedTurretsFireFromTheFloor(GameTestHelper helper) {
		firesAllAround(helper, new BlockPos(16, 5, 16), AutoOrientation.of(Direction.EAST, Direction.UP));
	}

	@GameTest(environment = "spacecraft-test:weapons_sized_wall", structure = ROOM, maxTicks = 900)
	public void sizedTurretsFireFromAWall(GameTestHelper helper) {
		firesAllAround(helper, new BlockPos(14, 12, 16), AutoOrientation.of(Direction.UP, Direction.EAST));
	}

	@GameTest(environment = "spacecraft-test:weapons_sized_ceiling", structure = ROOM, maxTicks = 900)
	public void sizedTurretsFireFromACeiling(GameTestHelper helper) {
		firesAllAround(helper, new BlockPos(16, 18, 16), AutoOrientation.of(Direction.EAST, Direction.DOWN));
	}

	// --- Au pied ----------------------------------------------------------------------------------------------------------

	/** Monstre debout sur le plan de pose, son centre à {@code height} de lui, à {@code distance} de l'axe de la tourelle, dans la direction {@code yaw}. */
	private record Foot(EntityType<? extends Mob> type, boolean baby, double yaw, double distance, double height) {
		Foot(EntityType<? extends Mob> type, double yaw, double distance, double height) {
			this(type, false, yaw, distance, height);
		}

		Vec3 center(TurretBlockEntity turret) {
			TurretAim.Frame frame = turret.frame();
			Vec3 mount = turret.pivot().subtract(frame.up().scale(1.0 + turret.geometry().pivotHeight()));
			Vec3 side = TurretAim.directionOf(frame, new TurretAim.Angles(Math.toRadians(yaw), 0.0));
			return turret.gridContext().toWorld(mount.add(frame.up().scale(height)).add(side.scale(distance)));
		}
	}

	private static final double HUSK = 1.95 / 2.0;
	/** À 5 et 3 m, vers l'avant, le côté et un coin, puis zombie, creeper et araignée collés à l'empreinte. */
	private static final List<Foot> AT_THE_FOOT = List.of(new Foot(EntityTypes.HUSK, 0.0, 5.0, HUSK), new Foot(EntityTypes.HUSK, 90.0, 3.0, HUSK),
		new Foot(EntityTypes.HUSK, 45.0, 3.0, HUSK), new Foot(EntityTypes.HUSK, 0.0, 1.85, HUSK), new Foot(EntityTypes.CREEPER, 180.0, 1.85, 1.7 / 2.0),
		new Foot(EntityTypes.SPIDER, 180.0, 2.25, 0.9 / 2.0));
	/** Petits monstres collés à l'empreinte, devant et derrière (batterie et cargo sont sur les flancs) : bébé zombie, araignée venimeuse, petit slime, poisson d'argent, endermite. */
	private static final List<Foot> SMALL_AT_THE_FOOT = List.of(new Foot(EntityTypes.HUSK, true, 0.0, 1.76, 0.98 / 2.0),
		new Foot(EntityTypes.CAVE_SPIDER, 180.0, 1.86, 0.5 / 2.0), new Foot(EntityTypes.SLIME, 0.0, 1.77, 0.52 / 2.0),
		new Foot(EntityTypes.SILVERFISH, 180.0, 1.71, 0.3 / 2.0), new Foot(EntityTypes.ENDERMITE, 0.0, 1.71, 0.3 / 2.0));

	/**
	 * Chaque monstre, seul devant une tourelle neuve, est tiré par la tourelle {@code block} : abattu par la gatling, et par les missiles à
	 * 3 m ou plus ; collé, un missile au moins le blesse. Chaque missile éclate sur lui ({@link Volley}).
	 */
	private static void firesAtTheFoot(GameTestHelper helper, Block block, BlockPos main, ShapeOrientation orientation, List<Foot> feet) {
		GameTestSequence sequence = helper.startSequence();
		Volley volley = Volley.watch(helper);
		boolean missile = block == ModBlocks.MISSILE_TURRET_3X3X3;
		for (Foot foot : feet) {
			Stand[] stand = new Stand[1];
			LivingEntity[] target = new LivingEntity[1];
			sequence = sequence.thenExecute(() -> {
				stand[0] = stand(helper, block, main, orientation);
				target[0] = still(helper, foot.type(), foot.baby(), foot.center(stand[0].turret()), false);
				volley.start(stand[0].turret(), target[0]);
			}).thenWaitUntil(() -> {
				TurretBlockEntity turret = stand[0].turret();
				helper.assertTrue(missile && foot.distance() < 3.0 ? target[0].getHealth() < target[0].getMaxHealth() || !target[0].isAlive() : !target[0].isAlive(),
					foot + " : " + target[0].getHealth() + " PV, " + turret.status() + ", " + turret.shotsFired() + " coups, tangage " + Math.toDegrees(turret.angles().pitch()));
			}).thenExecute(() -> {
				helper.assertTrue(stand[0].turret().shotsFired() > 0, foot + " : touché par la tourelle");
				volley.turret = null;
				target[0].discard();
				stand[0].turret().missilesInFlight().forEach(MissileEntity::discard);
				remove(helper, stand[0]);
			}).thenIdle(3);
		}
		sequence.thenSucceed();
	}

	/** Sol de bedrock de 15 × 15 cases sous la tourelle posée en {@code main}. */
	private static void ground(GameTestHelper helper, BlockPos main) {
		for (BlockPos pos : BlockPos.betweenClosed(main.offset(-7, -1, -7), main.offset(7, -1, 7))) {
			helper.setBlock(pos.immutable(), Blocks.BEDROCK);
		}
	}

	@GameTest(environment = "spacecraft-test:weapons_sized_foot_gatling", structure = ROOM, maxTicks = 900)
	public void sizedGatlingTurretReachesItsFoot(GameTestHelper helper) {
		BlockPos main = new BlockPos(16, 5, 16);
		ground(helper, main);
		firesAtTheFoot(helper, ModBlocks.GATLING_TURRET_3X3X3, main, AutoOrientation.of(Direction.EAST, Direction.UP), AT_THE_FOOT);
	}

	@GameTest(environment = "spacecraft-test:weapons_sized_foot_missile", structure = ROOM, maxTicks = 900)
	public void sizedMissileTurretReachesItsFoot(GameTestHelper helper) {
		BlockPos main = new BlockPos(16, 5, 16);
		ground(helper, main);
		firesAtTheFoot(helper, ModBlocks.MISSILE_TURRET_3X3X3, main, AutoOrientation.of(Direction.EAST, Direction.UP), AT_THE_FOOT);
	}

	/** Petits monstres collés au socle ({@link #SMALL_AT_THE_FOOT}) : leur centre est sous la butée de la gatling, pas leur boîte. */
	@GameTest(environment = "spacecraft-test:weapons_sized_small_gatling", structure = ROOM, maxTicks = 900)
	public void sizedGatlingTurretReachesSmallMonstersAtItsFoot(GameTestHelper helper) {
		BlockPos main = new BlockPos(16, 5, 16);
		ground(helper, main);
		firesAtTheFoot(helper, ModBlocks.GATLING_TURRET_3X3X3, main, AutoOrientation.of(Direction.EAST, Direction.UP), SMALL_AT_THE_FOOT);
	}

	@GameTest(environment = "spacecraft-test:weapons_sized_small_missile", structure = ROOM, maxTicks = 900)
	public void sizedMissileTurretReachesSmallMonstersAtItsFoot(GameTestHelper helper) {
		BlockPos main = new BlockPos(16, 5, 16);
		ground(helper, main);
		firesAtTheFoot(helper, ModBlocks.MISSILE_TURRET_3X3X3, main, AutoOrientation.of(Direction.EAST, Direction.UP), SMALL_AT_THE_FOOT);
	}

	/** Ancienne tourelle {@code block} d'une case, au sol : batterie à l'ouest, cargo chargé dessous. */
	private static Stand oldStand(GameTestHelper helper, Block block, BlockPos main) {
		helper.setBlock(main.west(), ModBlocks.BATTERY);
		BatteryBlockEntity cell = helper.getBlockEntity(main.west(), BatteryBlockEntity.class);
		cell.setStored(cell.capacity());
		helper.setBlock(main.below(), ModBlocks.SMALL_CARGO_CONTAINER);
		CargoContainerBlockEntity cargo = helper.getBlockEntity(main.below(), CargoContainerBlockEntity.class);
		helper.setBlock(main, block.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
		TurretBlockEntity turret = helper.getBlockEntity(main, TurretBlockEntity.class);
		cargo.setItem(0, new ItemStack(turret.kind().ammo(), 8));
		turret.setPlacer(OWNER);
		return new Stand(turret, cargo, List.of(main, main.west(), main.below()));
	}

	/**
	 * Gatling en butée basse, la nouvelle puis l'ancienne, poissons d'argent à 20 et 15 m : à 1,9° sous la butée, dans la tolérance de tir, il
	 * est abattu (la ligne du canon passe à un demi-bloc au-dessus de lui) ; à 4° sous elle, il n'est ni visé ni tiré, et ne retient pas la
	 * tourelle devant une cible plus lointaine.
	 */
	@GameTest(environment = "spacecraft-test:weapons_sized_stop", structure = ROOM, maxTicks = 700)
	public void gatlingTurretsHitWhatTheyAimAtTheirLowStop(GameTestHelper helper) {
		BlockPos main = new BlockPos(16, 17, 16);
		GameTestSequence sequence = helper.startSequence();
		for (boolean sized : new boolean[] {true, false}) {
			String name = sized ? "nouvelle" : "ancienne";
			double distance = sized ? 20.0 : 15.0;
			Stand[] stand = new Stand[1];
			LivingEntity[] target = new LivingEntity[2];
			long[] before = new long[1];
			sequence = sequence.thenExecute(() -> {
				stand[0] = sized ? stand(helper, ModBlocks.GATLING_TURRET_3X3X3, main, AutoOrientation.of(Direction.EAST, Direction.UP))
					: oldStand(helper, ModBlocks.GATLING_TURRET, main);
				TurretBlockEntity turret = stand[0].turret();
				turret.setRange(24.0);
				target[0] = still(helper, EntityTypes.SILVERFISH, point(turret, new Aim(0.0, Math.toDegrees(turret.geometry().minPitch()) - 1.9, distance)), false);
			}).thenWaitUntil(() -> helper.assertTrue(!target[0].isAlive(), name + ", sous la butée, dans la tolérance : " + target[0].getHealth() + " PV, "
				+ stand[0].turret().status() + ", " + stand[0].turret().shotsFired() + " coups"))
				.thenExecute(() -> {
					TurretBlockEntity turret = stand[0].turret();
					helper.assertTrue(turret.shotsFired() > 0L && turret.shotsFired() <= 30L, name + ", coups pour un poisson d'argent immobile : " + turret.shotsFired());
					before[0] = turret.shotsFired();
					target[0] = still(helper, EntityTypes.SILVERFISH, point(turret, new Aim(0.0, Math.toDegrees(turret.geometry().minPitch()) - 4.0, distance)), false);
				})
				.thenExecuteFor(40, () -> helper.assertTrue(stand[0].turret().target() == null && stand[0].turret().shotsFired() == before[0],
					name + ", hors de portée du canon : " + stand[0].turret().target()))
				.thenExecute(() -> target[1] = still(helper, EntityTypes.HUSK, point(stand[0].turret(), new Aim(180.0, 0.0, 12.0)), false))
				.thenWaitUntil(() -> helper.assertTrue(!target[1].isAlive(), name + ", cible lointaine debout, " + stand[0].turret().status()))
				.thenExecute(() -> {
					helper.assertValueEqual(target[0].getHealth(), target[0].getMaxHealth(), name + " : poisson d'argent sous la butée");
					target[0].discard();
					remove(helper, stand[0]);
				})
				.thenIdle(5);
		}
		sequence.thenSucceed();
	}

	/**
	 * Cible dont l'interception passe sans cesse sous le tir le plus bas (elle descend de 53 à 58°, trois ticks sur quatre) : la tourelle
	 * lance-missiles, qui ne peut pas la toucher, la laisse pour une autre, plus lointaine, et l'abat.
	 */
	@GameTest(environment = "spacecraft-test:weapons_sized_diving", structure = ROOM, maxTicks = 300)
	public void aTargetDivingBelowTheStopIsLeftForAnother(GameTestHelper helper) {
		Stand stand = stand(helper, ModBlocks.MISSILE_TURRET_3X3X3, new BlockPos(16, 12, 16), AutoOrientation.of(Direction.EAST, Direction.UP));
		TurretBlockEntity turret = stand.turret();
		LivingEntity diving = still(helper, EntityTypes.SILVERFISH, point(turret, new Aim(0.0, -53.0, 14.0)), true);
		LivingEntity[] other = new LivingEntity[1];
		int[] tick = {0};
		helper.onEachTick(() -> {
			Vec3 at = point(turret, new Aim(0.0, -53.0 - 5.0 / 3.0 * (tick[0]++ % 4), 14.0));
			diving.setPos(at.x, at.y - diving.getBbHeight() / 2.0, at.z);
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(turret.target() != null, "pas encore visée"))
			.thenExecute(() -> other[0] = still(helper, EntityTypes.HUSK, point(turret, new Aim(180.0, 0.0, 15.0)), false))
			.thenWaitUntil(() -> helper.assertTrue(!other[0].isAlive(), "l'autre cible est debout : " + turret.status() + ", cible " + turret.target()))
			.thenExecute(() -> {
				diving.discard();
				turret.missilesInFlight().forEach(MissileEntity::discard);
				remove(helper, stand);
			})
			.thenSucceed();
	}

	// --- Près de la butée, en mouvement -------------------------------------------------------------------------------------

	/** Husk sans volonté dont le centre est en {@code center} (monde) ; il avance de la vitesse donnée à chaque tick ({@link #drive}). */
	private static LivingEntity driven(GameTestHelper helper, Vec3 center, boolean invulnerable) {
		return driven(helper, EntityTypes.HUSK, center, invulnerable);
	}

	private static LivingEntity driven(GameTestHelper helper, EntityType<? extends Mob> type, Vec3 center, boolean invulnerable) {
		Mob mob = (Mob) still(helper, type, center, invulnerable);
		mob.removeAllGoals(goal -> true);
		mob.setNoAi(false);
		return mob;
	}

	/** Vitesse (m/s) du prochain tick. Pas un déplacement imposé : la tourelle lit la vitesse d'une entité sur son propre tick. */
	private static void drive(LivingEntity mob, Vec3 velocity) {
		mob.setDeltaMovement(velocity.scale(0.05));
	}

	/**
	 * Tir d'une tourelle d'une case en 0.3.0, gatling ou lance-missiles, rejoué à côté de la vraie, sur les mêmes cibles, toutes en vue : la
	 * plus proche dont le centre n'est pas sous la butée (à la tolérance de tir près), gardée tant qu'il ne l'est pas ; tir à moins de cette
	 * tolérance de l'interception de ce centre.
	 */
	private static final class OldRule {
		private final TurretBlockEntity turret;
		private final List<LivingEntity> targets;
		private TurretAim.Angles angles;
		private @Nullable LivingEntity target;
		private @Nullable Vec3 last;
		private int firing;

		OldRule(TurretBlockEntity turret, List<LivingEntity> targets, TurretAim.Angles angles) {
			this.turret = turret;
			this.targets = targets;
			this.angles = angles;
		}

		private double pitch(Vec3 pivot, LivingEntity entity) {
			return TurretAim.anglesOf(turret.frame(), WeaponGeometry.toGridDir(turret.gridContext(), entity.getBoundingBox().getCenter().subtract(pivot))).pitch();
		}

		/** Fin d'un tick, les cibles et la tourelle là où elle les a vues. */
		void tick(long now) {
			Vec3 pivot = turret.gridContext().toWorld(turret.pivot());
			double lowest = Math.toRadians(-10.0 - turret.profile().fireToleranceDegrees());
			if (target != null && (!target.isAlive() || pitch(pivot, target) < lowest)) {
				target = null;
			}
			int phase = Math.floorMod(Long.hashCode(turret.gridPos().asLong()) * 31, 1 << 10);
			if (target == null && Math.floorMod(now + phase, WeaponSettings.turretSearchInterval) == 0) {
				target = targets.stream().filter(entity -> entity.isAlive() && pitch(pivot, entity) >= lowest)
					.min(Comparator.comparingDouble(entity -> entity.getBoundingBox().getCenter().distanceToSqr(pivot))).orElse(null);
				last = null;
			}
			if (target == null) {
				return;
			}
			Vec3 center = target.getBoundingBox().getCenter();
			Vec3 velocity = last == null ? WeaponGeometry.entityVelocity(target) : center.subtract(last).scale(20.0);
			last = center;
			Vec3 own = WeaponGeometry.pointVelocity(turret.gridContext(), turret.pivot());
			BlockDefinitions.WeaponDefinition weapon = turret.definition();
			Vec3 aim = turret.kind().firesMissiles()
				? MissileGuidance.aimPoint(pivot, own, center, velocity, weapon.muzzleSpeed(), weapon.accel(), weapon.maxSpeed(), 30.0)
				: TurretAim.intercept(pivot, own, center, velocity, weapon.muzzleSpeed());
			Vec3 wanted = WeaponGeometry.toGridDir(turret.gridContext(), aim.subtract(pivot));
			angles = TurretAim.step(angles, TurretAim.anglesOf(turret.frame(), wanted), BlockDefinitions.TURRET_TURN_RATE / 20.0, Math.toRadians(-10.0));
			if (Math.toDegrees(TurretAim.angleBetween(TurretAim.directionOf(turret.frame(), angles), wanted)) < turret.profile().fireToleranceDegrees()) {
				firing++;
			}
		}
	}

	/** Ticks de tir de la tourelle depuis sa construction, et ceux de la même en 0.3.0 (tourelles d'une case seulement). */
	private static final class Firing {
		private final TurretBlockEntity turret;
		private final @Nullable OldRule old;
		private int ticks;
		/** Ticks où la tourelle suit une autre cible que celle de la 0.3.0. */
		private int apart;
		/** Ce que faisait la tourelle aux ticks où seule celle de la 0.3.0 tirait. */
		private final List<String> missed = new ArrayList<>();
		private int counted;

		/** {@code angles} : la tête, avant le premier tick compté. */
		Firing(TurretBlockEntity turret, List<LivingEntity> targets, TurretAim.Angles angles) {
			this.turret = turret;
			this.old = turret.geometry().sized() ? null : new OldRule(turret, targets, angles);
		}

		void tick(long now) {
			ticks += turret.status() == WeaponStatus.FIRING ? 1 : 0;
			counted++;
			if (old != null) {
				int before = old.firing;
				old.tick(now);
				if (old.firing > before && turret.status() != WeaponStatus.FIRING) {
					missed.add("tick " + counted + " " + turret.status());
				}
				apart += old.target != null && !(turret.target() instanceof TurretTargeting.EntityTarget locked && locked.entity() == old.target) ? 1 : 0;
			}
		}

		void atLeastAsBefore(GameTestHelper helper, String scene, int least) {
			SpaceCraft.LOGGER.info("[SizedTurret] {} : {} ticks de tir{}", scene, ticks, old == null ? "" : ", 0.3.0 : " + old.firing
				+ (apart == 0 ? "" : ", autre cible qu'elle " + apart + " ticks") + (missed.isEmpty() ? "" : ", sans tirer au " + missed));
			helper.assertTrue(ticks >= least, scene + " : " + ticks + " ticks de tir, au moins " + least + " attendus");
			helper.assertTrue(old == null || ticks >= old.firing, scene + " : " + ticks + " ticks de tir, " + (old == null ? 0 : old.firing) + " en 0.3.0, sans tirer au " + missed);
		}
	}

	/**
	 * Trois husks vers l'est, le centre à {@code depth} m sous le pivot : les deux plus proches à {@code near} m, sous la butée par leur centre
	 * mais pas par le haut de leur corps ; le troisième plus loin, à {@code far} m, tout entier au-dessus, dans la direction du plus proche.
	 */
	private static List<Vec3> underTheStop(TurretBlockEntity turret, double depth, double near, double far) {
		Vec3 pivot = turret.gridContext().toWorld(turret.pivot());
		double nearest = near - 0.6 * near / 18.5;
		return List.of(pivot.add(near, -depth, 1.1), pivot.add(nearest, -depth, -1.1), pivot.add(far, -depth, -1.1 * far / nearest));
	}

	/** {@link #underTheStop(TurretBlockEntity, double, double, double)}, 4 m sous une tourelle d'une case : butée à −12° (gatling) ou −10,5°. */
	private static List<Vec3> underTheStop(TurretBlockEntity turret) {
		return turret.kind().firesMissiles() ? underTheStop(turret, 4.0, 21.2, 26.5) : underTheStop(turret, 4.0, 18.5, 25.0);
	}

	private static String old(Block block) {
		return block == ModBlocks.MISSILE_TURRET ? "ancienne lance-missiles" : "ancienne gatling";
	}

	/** Assez de points de vie pour que la salve d'une tourelle lance-missiles ne soit jamais retenue. */
	private static LivingEntity sturdy(LivingEntity mob) {
		mob.getAttribute(Attributes.MAX_HEALTH).setBaseValue(1024.0);
		mob.setHealth(1024.0F);
		return mob;
	}

	/** Fin de {@link #sturdy} : vulnérable, 20 points de vie. */
	private static void mortal(LivingEntity mob) {
		mob.setInvulnerable(false);
		mob.setHealth(20.0F);
	}

	/**
	 * Une scène rejouée {@value #COUNT} fois, à chaque décalage possible avec la recherche de la tourelle : arrêtée, elle attend que
	 * {@code reset} remette tout en place ({@value #SETTLE} ticks), puis {@code run} tourne à chaque tick.
	 */
	private static final class Passes {
		static final int COUNT = 10;
		static final int SETTLE = 11;
		/** Un tick de plus qu'un multiple de l'intervalle de recherche : dix passages, dix décalages. */
		static final int LENGTH = 71;
		private final GameTestHelper helper;
		private final String scene;
		private final TurretBlockEntity turret;
		private final Container cargo;
		private final List<LivingEntity> husks;
		private final IntConsumer reset;
		private final Runnable run;
		private int least = 30;
		private boolean same;
		private TurretAim.Angles head = TurretAim.Angles.ZERO;
		private @Nullable Firing firing;
		private long shots;
		private int tick;

		/** {@code reset} reçoit le nombre de ticks qui lui restent. */
		Passes(GameTestHelper helper, String scene, TurretBlockEntity turret, Container cargo, List<LivingEntity> husks, IntConsumer reset, Runnable run) {
			this.helper = helper;
			this.scene = scene;
			this.turret = turret;
			this.cargo = cargo;
			this.husks = husks;
			this.reset = reset;
			this.run = run;
		}

		/** Aucune cible ne passe sous la butée : la tourelle suit à chaque tick celle de la 0.3.0, et tire {@code least} ticks au moins. */
		Passes sameTargets(int least) {
			this.least = least;
			this.same = true;
			return this;
		}

		/** Fin d'un tick ; après le dernier passage, la scène continue sans être remise en place. */
		void tick() {
			int pass = tick / LENGTH;
			int at = tick++ % LENGTH;
			if (pass >= COUNT) {
				run.run();
				return;
			}
			if (at < SETTLE) {
				if (at == 0) {
					turret.setEnabled(false);
					cargo.setItem(0, new ItemStack(turret.kind().ammo(), 8));
					firing = null;
				}
				reset.accept(SETTLE - at);
				if (at == SETTLE - 1) {
					turret.setEnabled(true);
					shots = turret.shotsFired();
					head = turret.angles();
				}
				return;
			}
			// L'ancienne règle part du premier tick où la tourelle combat.
			if (firing == null && turret.status() != WeaponStatus.OFF && turret.status() != WeaponStatus.NO_POWER) {
				firing = new Firing(turret, husks, head);
			}
			if (firing != null) {
				firing.tick(helper.getLevel().getGameTime());
			}
			run.run();
			if (at == LENGTH - 1) {
				helper.assertTrue(firing != null, scene + ", passage " + (pass + 1) + " : " + turret.status());
				firing.atLeastAsBefore(helper, scene + ", passage " + (pass + 1), least);
				helper.assertTrue(!same || firing.apart == 0, scene + ", passage " + (pass + 1) + " : autre cible qu'en 0.3.0 pendant " + firing.apart + " ticks");
			}
		}

		/** Coups tirés depuis le début du dernier passage. */
		long shots() {
			return turret.shotsFired() - shots;
		}
	}

	/** Les husks reviennent, sans vitesse, le centre en {@code places} (monde). */
	private static void putBack(List<LivingEntity> husks, List<Vec3> places) {
		for (int i = 0; i < husks.size(); i++) {
			LivingEntity husk = husks.get(i);
			husk.setPos(places.get(i).x, places.get(i).y - husk.getBbHeight() / 2.0, places.get(i).z);
			drive(husk, Vec3.ZERO);
		}
	}

	/** Les deux premiers husks marchent vers la tourelle, à {@code speed} m/s. */
	private static void walkTo(TurretBlockEntity turret, List<LivingEntity> husks, double speed) {
		Vec3 pivot = turret.gridContext().toWorld(turret.pivot());
		for (LivingEntity husk : husks.subList(0, 2)) {
			Vec3 way = pivot.subtract(husk.getBoundingBox().getCenter()).multiply(1.0, 0.0, 1.0);
			drive(husk, way.normalize().scale(speed));
		}
	}

	/**
	 * Tourelle perchée, l'ancienne gatling, la nouvelle, puis l'ancienne lance-missiles : deux husks approchent sous sa butée, un troisième est
	 * plus loin. Pendant 60 ticks, invulnérables, ils ne la font jamais taire (une ancienne : au moins autant de ticks de tir qu'en 0.3.0,
	 * dix fois, à chaque décalage possible avec la recherche) ; puis les trois meurent. Avant,
	 * l'anticipation passait sous la butée dès qu'ils approchaient, et la tourelle alternait entre les deux premiers sans jamais tirer.
	 */
	@GameTest(environment = "spacecraft-test:weapons_sized_approach", structure = ROOM, maxTicks = 3600)
	public void approachingMonstersUnderTheStopAreFiredAt(GameTestHelper helper) {
		GameTestSequence sequence = helper.startSequence();
		Runnable[] eachTick = {() -> { }};
		helper.onEachTick(() -> eachTick[0].run());
		for (Block block : List.of(ModBlocks.GATLING_TURRET, ModBlocks.GATLING_TURRET_3X3X3, ModBlocks.MISSILE_TURRET)) {
			boolean sized = block == ModBlocks.GATLING_TURRET_3X3X3;
			String name = sized ? "nouvelle gatling" : old(block);
			Stand[] stand = new Stand[1];
			List<LivingEntity> husks = new ArrayList<>();
			Passes[] passes = new Passes[1];
			// Assez lents pour rester dans la bande que seul le haut du corps dépasse.
			double[] speed = {sized ? 0.2 : 1.0};
			sequence = sequence.thenExecute(() -> {
				stand[0] = sized ? stand(helper, block, new BlockPos(8, 17, 16), AutoOrientation.of(Direction.EAST, Direction.UP))
					: oldStand(helper, block, new BlockPos(3, 17, 16));
				TurretBlockEntity turret = stand[0].turret();
				turret.setRange(40.0);
				List<Vec3> places = sized ? underTheStop(turret, 8.0, 7.9, 14.0) : underTheStop(turret);
				places.forEach(place -> husks.add(sturdy(driven(helper, place, true))));
				passes[0] = new Passes(helper, name + ", deux husks sous la butée", turret, stand[0].cargo(), husks, left -> putBack(husks, places),
					() -> walkTo(turret, husks, speed[0]));
				eachTick[0] = passes[0]::tick;
			}).thenExecuteAfter(Passes.COUNT * Passes.LENGTH, () -> {
				speed[0] = 0.2;
				husks.forEach(SizedTurretGameTests::mortal);
			}).thenWaitUntil(() -> helper.assertTrue(husks.stream().noneMatch(LivingEntity::isAlive), name + ", encore debout : "
				+ husks.stream().filter(LivingEntity::isAlive).count() + ", " + stand[0].turret().status()))
				.thenExecute(() -> {
					helper.assertTrue(passes[0].shots() <= 90L, name + " : " + passes[0].shots() + " coups");
					eachTick[0] = () -> { };
					remove(helper, stand[0]);
				}).thenIdle(5);
		}
		sequence.thenSucceed();
	}

	/**
	 * Cible seule qui plonge sous la butée puis remonte s'y stabiliser, dix fois, à chaque décalage possible avec la recherche : la tête la suit
	 * sans la lâcher, et tire au plus 4 ticks après son retour. Avant, la recherche qui la trouvait trop basse l'abandonnait, et la tête avec.
	 */
	@GameTest(environment = "spacecraft-test:weapons_sized_plunge", structure = ROOM, maxTicks = 1200)
	public void aLoneTargetIsFollowedThroughItsDive(GameTestHelper helper) {
		int down = 24;
		int up = 14;
		// Un tick de plus qu'un multiple de l'intervalle de recherche : dix plongeons, dix décalages.
		int period = 51;
		GameTestSequence sequence = helper.startSequence();
		Runnable[] eachTick = {() -> { }};
		helper.onEachTick(() -> eachTick[0].run());
		for (boolean sized : new boolean[] {false, true}) {
			String name = sized ? "nouvelle gatling" : "ancienne gatling";
			Stand[] stand = new Stand[1];
			LivingEntity[] husk = new LivingEntity[1];
			Firing[] firing = new Firing[1];
			sequence = sequence.thenExecute(() -> {
				stand[0] = sized ? stand(helper, ModBlocks.GATLING_TURRET_3X3X3, new BlockPos(12, 18, 16), AutoOrientation.of(Direction.EAST, Direction.UP))
					: oldStand(helper, ModBlocks.GATLING_TURRET, new BlockPos(5, 17, 16));
				TurretBlockEntity turret = stand[0].turret();
				turret.setRange(40.0);
				Vec3 pivot = turret.gridContext().toWorld(turret.pivot());
				// Le centre, de 3,2 à 6,8 m sous le pivot, à 20 m (au plus 5,4 m à portée) ; de 9 à 12,6 m, à 10 m (au plus 11,5 m).
				husk[0] = driven(helper, pivot.add(sized ? 10.0 : 20.0, sized ? -9.0 : -3.2, 0.0), true);
			}).thenWaitUntil(() -> helper.assertTrue(stand[0].turret().status() == WeaponStatus.FIRING, name + " : pas encore de tir, " + stand[0].turret().status()))
				.thenExecute(() -> {
					TurretBlockEntity turret = stand[0].turret();
					int[] tick = {0};
					int[] back = {0};
					double top = husk[0].getY();
					firing[0] = new Firing(turret, List.of(husk[0]), turret.angles());
					eachTick[0] = () -> {
						firing[0].tick(helper.getLevel().getGameTime());
						int at = tick[0]++ % period;
						Vec3 pivot = turret.gridContext().toWorld(turret.pivot());
						Vec3 mount = turret.gridContext().toWorldDir(turret.frame().up());
						boolean valid = TurretTargeting.stillValid(helper.getLevel(), turret, Shooter.of(turret.gridContext(), turret, null), pivot, mount,
							new TurretTargeting.EntityTarget(husk[0]));
						back[0] = at > down && valid ? back[0] + 1 : 0;
						helper.assertTrue(back[0] <= 4 || turret.status() == WeaponStatus.FIRING, name + ", plongeon " + (tick[0] / period + 1) + " : revenue depuis "
							+ back[0] + " ticks, " + turret.status() + ", cible " + turret.target());
						// Descente et remontée à 3 m/s, pause à mi-hauteur, puis retour au départ pendant les derniers ticks.
						double speed = at < down ? -3.0 : at < down + up ? 3.0 : at >= period - 5 ? (top - husk[0].getY()) * 20.0 / (period - at) : 0.0;
						drive(husk[0], new Vec3(0.0, speed, 0.0));
					};
				}).thenExecuteAfter(period * 10, () -> {
					firing[0].atLeastAsBefore(helper, name + ", dix plongeons", period * 10 / 3);
					eachTick[0] = () -> { };
					husk[0].discard();
					remove(helper, stand[0]);
				}).thenIdle(5);
		}
		sequence.thenSucceed();
	}

	/**
	 * À bord d'un vaisseau qui avance vers deux husks immobiles sous la butée, un troisième plus loin : le mouvement de la tourelle vaut celui de
	 * ses cibles. Une ancienne tourelle tire autant qu'en 0.3.0, dix fois, à chaque décalage possible avec la recherche, puis abat les trois.
	 */
	private static void firesMovingForward(GameTestHelper helper, Block block) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(2, 0, 2), TopologyTests.armor());
		BlockPos supply = new BlockPos(1, 1, 1);
		BlockPos main = supply.above();
		storage.setBlockState(supply, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		storage.setBlockState(main, block.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
		storage.setBlockState(main.west(), ModBlocks.BATTERY.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 15, 15));
		TestCleanups.always(helper, ship::discard);
		ship.setOwner(OWNER, "canonnier");
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, main.west(), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		TurretBlockEntity turret = TopologyTests.hosted(helper, ship, main, TurretBlockEntity.class);
		turret.setRange(40.0);
		List<LivingEntity> husks = new ArrayList<>();
		underTheStop(turret).forEach(place -> husks.add(sturdy(driven(helper, place, true))));
		Vector3d home = new Vector3d(ship.getTransform().position());
		double[] speed = {1.0};
		Passes passes = new Passes(helper, old(block) + " à bord, deux husks sous la butée", turret,
			TopologyTests.hosted(helper, ship, supply, CargoContainerBlockEntity.class), husks, left -> {
				// Retour au départ, à l'arrêt pour le dernier tick ; les husks là où ils étaient pour elle.
				ship.setVelocity(left == 1 ? new Vector3d() : new Vector3d(home).sub(ship.getTransform().position()).mul(20.0 / (left - 1)));
				ship.setAngularVelocity(new Vector3d());
				putBack(husks, underTheStop(turret));
			}, () -> {
				ship.setVelocity(new Vector3d(speed[0], 0.0, 0.0));
				ship.setAngularVelocity(new Vector3d());
				// Le souffle d'un missile ne les déplace pas.
				husks.forEach(husk -> drive(husk, Vec3.ZERO));
			});
		helper.onEachTick(passes::tick);
		helper.startSequence()
			.thenExecuteAfter(Passes.COUNT * Passes.LENGTH, () -> {
				speed[0] = 0.2;
				husks.forEach(SizedTurretGameTests::mortal);
			})
			.thenWaitUntil(() -> helper.assertTrue(husks.stream().noneMatch(LivingEntity::isAlive), "encore debout : "
				+ husks.stream().filter(LivingEntity::isAlive).map(husk -> husk.getHealth() + " PV à " + husk.getBoundingBox().getCenter()
					.subtract(turret.gridContext().toWorld(turret.pivot()))).toList() + ", " + turret.status() + ", " + turret.shotsFired() + " coups"))
			.thenSucceed();
	}

	@GameTest(environment = "spacecraft-test:weapons_sized_forward", structure = ROOM, maxTicks = 1200)
	public void aShipMovingForwardFiresUnderItsStop(GameTestHelper helper) {
		firesMovingForward(helper, ModBlocks.GATLING_TURRET);
	}

	@GameTest(environment = "spacecraft-test:weapons_sized_forward_missile", structure = ROOM, maxTicks = 1200)
	public void aShipMovingForwardFiresMissilesUnderItsStop(GameTestHelper helper) {
		firesMovingForward(helper, ModBlocks.MISSILE_TURRET);
	}

	// --- Au sol, avec la gravité --------------------------------------------------------------------------------------------

	/** Monstre d'une scène au sol : ses pieds, par rapport à ceux de la tourelle, et ce qu'il fait au tick donné depuis le départ. */
	private record Walker(EntityType<? extends Mob> type, Vec3 feet, ObjIntConsumer<LivingEntity> step) {
	}

	private static final ObjIntConsumer<LivingEntity> STAY = (mob, tick) -> { };

	/** Saut d'un slime, sur place, tous les {@code period} ticks. */
	private static ObjIntConsumer<LivingEntity> hop(int period) {
		return (mob, tick) -> {
			if (tick % period == 0 && mob.onGround()) {
				drive(mob, new Vec3(0.0, 8.4, 0.0));
			}
		};
	}

	/** Vers le sud à 2 m/s, pendant 25 ticks : au bout d'un mètre, il descend la marche. */
	private static final ObjIntConsumer<LivingEntity> STEP_DOWN = (mob, tick) -> drive(mob, new Vec3(0.0, mob.getDeltaMovement().y * 20.0, tick < 25 ? 2.0 : 0.0));

	/**
	 * Ancienne tourelle au sol, monstres soumis à la gravité, le centre toujours au-dessus de sa butée : deux slimes qui sautent sur place de part
	 * et d'autre ; un husk qui descend une marche et un slime ; un slime proche et un husk bien plus loin. Dix fois chacun, à chaque décalage
	 * possible avec la recherche, elle suit la cible de la 0.3.0 et tire autant. Avant, une chute était prolongée jusque sous le sol : la
	 * tourelle passait à l'autre cible, même lointaine.
	 */
	private static void firesAtHoppers(GameTestHelper helper, Block block) {
		BlockPos main = new BlockPos(16, 5, 5);
		for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(2, 4, 2), new BlockPos(30, 4, 30))) {
			helper.setBlock(pos.immutable(), Blocks.BEDROCK);
		}
		for (BlockPos pos : BlockPos.betweenClosed(main.offset(-1, -1, 8), main.offset(1, -1, 12))) {
			helper.setBlock(pos.immutable(), Blocks.AIR);
			helper.setBlock(pos.below(), Blocks.BEDROCK);
		}
		Stand stand = oldStand(helper, block, main);
		TurretBlockEntity turret = stand.turret();
		turret.setRange(40.0);
		Vec3 ground = Vec3.atBottomCenterOf(helper.absolutePos(main));
		GameTestSequence sequence = helper.startSequence();
		Runnable[] eachTick = {() -> { }};
		helper.onEachTick(() -> eachTick[0].run());
		Walker slime = new Walker(EntityTypes.SLIME, new Vec3(-8.0, 0.0, 0.0), hop(16));
		Map<String, List<Walker>> scenes = new LinkedHashMap<>();
		scenes.put("deux slimes qui sautent", List.of(slime, new Walker(EntityTypes.SLIME, new Vec3(9.0, 0.0, 0.0), hop(19))));
		scenes.put("un husk qui descend une marche et un slime", List.of(new Walker(EntityTypes.HUSK, new Vec3(0.0, 0.0, 7.0), STEP_DOWN),
			new Walker(EntityTypes.SLIME, new Vec3(-10.0, 0.0, 0.0), hop(16))));
		scenes.put("un slime et un husk trois fois plus loin", List.of(slime, new Walker(EntityTypes.HUSK, new Vec3(0.0, 0.0, 24.0), STAY)));
		scenes.forEach((scene, walkers) -> {
			List<LivingEntity> mobs = new ArrayList<>();
			sequence.thenExecute(() -> {
				List<Vec3> places = new ArrayList<>();
				for (Walker walker : walkers) {
					Mob mob = (Mob) driven(helper, walker.type(), ground.add(walker.feet()), true);
					mob.setNoGravity(false);
					if (mob instanceof Slime cube) {
						cube.setSize(2, true);
					}
					Vec3 feet = ground.add(walker.feet());
					mob.setPos(feet.x, feet.y, feet.z);
					places.add(mob.getBoundingBox().getCenter());
					mobs.add(sturdy(mob));
				}
				int[] tick = new int[1];
				eachTick[0] = new Passes(helper, old(block) + ", " + scene, turret, stand.cargo(), mobs, left -> {
					putBack(mobs, places);
					tick[0] = 0;
				}, () -> {
					for (int i = 0; i < mobs.size(); i++) {
						walkers.get(i).step().accept(mobs.get(i), tick[0]);
					}
					tick[0]++;
				}).sameTargets(15)::tick;
			}).thenExecuteAfter(Passes.COUNT * Passes.LENGTH, () -> {
				eachTick[0] = () -> { };
				mobs.forEach(LivingEntity::discard);
				turret.missilesInFlight().forEach(MissileEntity::discard);
			}).thenIdle(3);
		});
		sequence.thenSucceed();
	}

	@GameTest(environment = "spacecraft-test:weapons_sized_hoppers_gatling", structure = ROOM, maxTicks = 2400)
	public void anOldGatlingTurretFiresAtHoppersAsBefore(GameTestHelper helper) {
		firesAtHoppers(helper, ModBlocks.GATLING_TURRET);
	}

	@GameTest(environment = "spacecraft-test:weapons_sized_hoppers_missile", structure = ROOM, maxTicks = 2400)
	public void anOldMissileTurretFiresAtHoppersAsBefore(GameTestHelper helper) {
		firesAtHoppers(helper, ModBlocks.MISSILE_TURRET);
	}

	// --- Cible gardée -------------------------------------------------------------------------------------------------------

	private static boolean follows(TurretBlockEntity turret, LivingEntity target) {
		return turret.target() instanceof TurretTargeting.EntityTarget locked && locked.entity() == target;
	}

	/** La tourelle attend {@code target} sous sa butée : elle la suit, sans la dire « sur une cible », dans l'état {@code status}. */
	private static void waitsFor(GameTestHelper helper, TurretBlockEntity turret, LivingEntity target, WeaponStatus status) {
		helper.assertTrue(follows(turret, target), "cible sous la butée lâchée : " + turret.target());
		helper.assertTrue(!turret.hasTarget(), "« sur une cible » qu'elle ne peut pas tirer");
		helper.assertValueEqual(turret.shownStatus(), status, "état affiché");
	}

	/**
	 * Joueur étranger suivi, seul, puis passé sous la butée de l'ancienne gatling : gardé, sans être annoncé comme une cible ; lâché dès qu'il
	 * passe en créatif ou devient allié du propriétaire, et jamais repris tant qu'il l'est. Sans munitions, la tourelle le dit.
	 */
	@GameTest(environment = "spacecraft-test:weapons_sized_kept", structure = ROOM, maxTicks = 900)
	public void aPlayerKeptUnderTheStopIsDroppedOnceAllied(GameTestHelper helper) {
		boolean before = WeaponSettings.turretsTargetPlayers;
		WeaponSettings.turretsTargetPlayers = true;
		String id = UUID.randomUUID().toString().substring(0, 6);
		Scoreboard scoreboard = helper.getLevel().getScoreboard();
		PlayerTeam team = scoreboard.addPlayerTeam("allies-" + id);
		scoreboard.addPlayerToTeam("canonnier-" + id, team);
		GameType[] mode = {GameType.SURVIVAL};
		BlockPos main = new BlockPos(16, 17, 16);
		ServerPlayer player = ConstructionTests.player(helper, () -> mode[0], main.offset(12, 0, 0), "intrus-" + id);
		TestCleanups.always(helper, () -> {
			WeaponSettings.turretsTargetPlayers = before;
			ConstructionTests.remove(helper, player);
			scoreboard.removePlayerTeam(team);
		});
		sturdy(player);
		Stand[] stand = new Stand[1];
		double[] pitch = {-5.0};
		Runnable place = () -> {
			if (stand[0].turret().isRemoved()) {
				return;
			}
			Vec3 at = point(stand[0].turret(), new Aim(0.0, pitch[0], 12.0));
			player.snapTo(at.x, at.y - player.getBbHeight() / 2.0, at.z, 0.0F, 0.0F);
			player.setHealth(player.getMaxHealth());
		};
		Consumer<Boolean> build = loaded -> {
			stand[0] = oldStand(helper, ModBlocks.GATLING_TURRET, main);
			if (!loaded) {
				stand[0].cargo().clearContent();
			}
			stand[0].turret().setPlacer(OWNER, "canonnier-" + id);
			stand[0].turret().setRange(40.0);
			stand[0].turret().setTargetPlayers(true);
			pitch[0] = -5.0;
		};
		build.accept(true);
		helper.onEachTick(place);
		GameTestSequence sequence = helper.startSequence();
		long[] shots = new long[1];
		for (boolean creative : new boolean[] {true, false}) {
			String how = creative ? "en créatif" : "allié";
			sequence = sequence.thenWaitUntil(() -> helper.assertTrue(follows(stand[0].turret(), player) && stand[0].turret().status() == WeaponStatus.FIRING
				&& stand[0].turret().hasTarget(), "joueur pas encore tiré : " + stand[0].turret().status()))
				.thenExecute(() -> pitch[0] = -30.0)
				.thenIdle(3)
				.thenExecute(() -> shots[0] = stand[0].turret().shotsFired())
				.thenExecuteFor(25, () -> waitsFor(helper, stand[0].turret(), player, WeaponStatus.SEARCHING))
				.thenExecute(() -> {
					if (creative) {
						mode[0] = GameType.CREATIVE;
					} else {
						scoreboard.addPlayerToTeam(player.getScoreboardName(), team);
					}
				})
				.thenIdle(2)
				.thenExecuteFor(5, () -> helper.assertTrue(stand[0].turret().target() == null, how + ", encore suivi sous la butée"))
				.thenExecute(() -> pitch[0] = -5.0)
				.thenExecuteFor(25, () -> helper.assertTrue(stand[0].turret().target() == null && stand[0].turret().shotsFired() == shots[0], how + ", visé ou tiré"))
				.thenExecute(() -> {
					if (creative) {
						mode[0] = GameType.SURVIVAL;
					} else {
						scoreboard.removePlayerFromTeam(player.getScoreboardName(), team);
					}
				});
		}
		sequence.thenExecute(() -> remove(helper, stand[0]))
			.thenIdle(2)
			.thenExecute(() -> build.accept(false))
			.thenWaitUntil(() -> helper.assertTrue(stand[0].turret().hasTarget() && stand[0].turret().shownStatus() == WeaponStatus.NO_AMMO,
				"sans munitions, sur une cible : " + stand[0].turret().shownStatus()))
			.thenExecute(() -> pitch[0] = -30.0)
			.thenIdle(3)
			.thenExecuteFor(25, () -> waitsFor(helper, stand[0].turret(), player, WeaponStatus.NO_AMMO))
			.thenSucceed();
	}

	/**
	 * Ancienne gatling perchée, un husk dont seul le haut du corps dépasse la butée, un autre plus loin, tout entier au-dessus, mais derrière
	 * un mur : elle tire sur le premier tant que le mur est là, sur le second dès qu'il tombe. Seul et passé sous la butée, le premier est
	 * attendu tant qu'il est en vue, et lâché derrière un mur.
	 */
	@GameTest(environment = "spacecraft-test:weapons_sized_behind_wall", structure = ROOM, maxTicks = 500)
	public void aMaskedTargetNeverTakesThePlaceOfAVisibleOne(GameTestHelper helper) {
		Stand stand = oldStand(helper, ModBlocks.GATLING_TURRET, new BlockPos(3, 17, 16));
		TurretBlockEntity turret = stand.turret();
		turret.setRange(40.0);
		Vec3 pivot = turret.gridContext().toWorld(turret.pivot());
		Vec3 low = new Vec3(18.5, -4.0, 0.0);
		Vec3 deep = new Vec3(18.5, -9.0, 0.0);
		Vec3 high = new Vec3(24.0, -4.0, 9.0);
		LivingEntity near = still(helper, EntityTypes.HUSK, pivot.add(low), true);
		LivingEntity far = still(helper, EntityTypes.HUSK, pivot.add(high), true);
		BlockPos origin = helper.absolutePos(BlockPos.ZERO);
		BlockPos farWall = BlockPos.containing(pivot.add(high.scale(0.8))).subtract(origin);
		BlockPos deepWall = BlockPos.containing(pivot.add(deep.scale(0.6))).subtract(origin);
		wall(helper, farWall, Blocks.BEDROCK);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(follows(turret, near) && turret.status() == WeaponStatus.FIRING, "pas encore tiré : " + turret.status() + ", " + turret.target()))
			.thenExecuteFor(45, () -> helper.assertTrue(follows(turret, near) && turret.status() == WeaponStatus.FIRING,
				"quitté pour une cible masquée : " + turret.status() + ", " + turret.target()))
			.thenExecute(() -> wall(helper, farWall, Blocks.AIR))
			.thenExecuteAfter(25, () -> helper.assertTrue(follows(turret, far), "le mur tombé, " + turret.target()))
			.thenExecute(far::discard)
			.thenWaitUntil(() -> helper.assertTrue(follows(turret, near) && turret.status() == WeaponStatus.FIRING, "pas repris : " + turret.status()))
			.thenExecute(() -> near.setPos(near.getX(), pivot.y + deep.y - near.getBbHeight() / 2.0, near.getZ()))
			.thenIdle(2)
			.thenExecuteFor(25, () -> waitsFor(helper, turret, near, WeaponStatus.SEARCHING))
			.thenExecute(() -> wall(helper, deepWall, Blocks.BEDROCK))
			.thenExecuteAfter(12, () -> helper.assertTrue(turret.target() == null, "encore suivi, sous la butée et derrière un mur"))
			.thenExecute(() -> {
				wall(helper, deepWall, Blocks.AIR);
				near.setPos(near.getX(), pivot.y + low.y - near.getBbHeight() / 2.0, near.getZ());
			})
			.thenWaitUntil(() -> helper.assertTrue(follows(turret, near) && turret.status() == WeaponStatus.FIRING, "remonté, pas repris : " + turret.status()))
			.thenSucceed();
	}

	/** Cube de 3 × 3 × 3 blocs autour de {@code center}. */
	private static void wall(GameTestHelper helper, BlockPos center, Block block) {
		for (BlockPos pos : BlockPos.betweenClosed(center.offset(-1, -1, -1), center.offset(1, 1, 1))) {
			helper.setBlock(pos.immutable(), block);
		}
	}

	/** Un monstre passé dans une autre dimension, aux mêmes coordonnées, n'est plus une cible. */
	@GameTest(structure = "spacecraft-test:empty_16x8x16")
	public void aTargetInAnotherWorldIsNotHeld(GameTestHelper helper) {
		TurretBlockEntity turret = oldStand(helper, ModBlocks.GATLING_TURRET, new BlockPos(3, 2, 8)).turret();
		Vec3 pivot = turret.gridContext().toWorld(turret.pivot());
		Vec3 at = point(turret, new Aim(0.0, 0.0, 5.0));
		for (boolean here : new boolean[] {true, false}) {
			ServerLevel level = here ? helper.getLevel() : helper.getLevel().getServer().getLevel(Level.NETHER);
			Mob husk = EntityTypes.HUSK.create(level, EntitySpawnReason.COMMAND);
			husk.setPos(at.x, at.y - husk.getBbHeight() / 2.0, at.z);
			helper.assertValueEqual(TurretTargeting.stillValid(helper.getLevel(), turret, Shooter.of(turret.gridContext(), turret, null), pivot,
				turret.gridContext().toWorldDir(turret.frame().up()), new TurretTargeting.EntityTarget(husk)), here, "admis, dans " + level.dimension());
		}
		helper.succeed();
	}

	/** Vaisseau étranger dont la coque est à portée, pas le centre : pris et gardé (avant : pris, puis lâché, à chaque recherche). La coque hors de portée : jamais pris. */
	@GameTest(environment = "spacecraft-test:weapons_sized_half", structure = ROOM, maxTicks = 200)
	public void aShipIsInRangeByItsHull(GameTestHelper helper) {
		boolean before = WeaponSettings.turretsTargetShips;
		WeaponSettings.turretsTargetShips = true;
		TurretBlockEntity turret = oldStand(helper, ModBlocks.GATLING_TURRET, new BlockPos(3, 5, 16)).turret();
		turret.setRange(TurretBlockEntity.MIN_RANGE);
		turret.setTargetShips(true);
		Vec3 pivot = turret.gridContext().toWorld(turret.pivot());
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(6, 1, 1), TopologyTests.armor());
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, BlockPos.containing(pivot.add(17.5, 1.0, -1.0)));
		TestCleanups.always(helper, () -> {
			WeaponSettings.turretsTargetShips = before;
			ship.discard();
		});
		ship.setOwner(UUID.randomUUID(), "étranger");
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "ajout du vaisseau");
		TurretTargeting.Target whole = new TurretTargeting.ShipTarget(ship);
		helper.startSequence()
			.thenExecuteFor(25, () -> helper.assertTrue(turret.target() == null && turret.shotsFired() == 0L, "pris hors de portée : " + turret.target()))
			.thenExecute(() -> {
				turret.setRange(19.0);
				double center = whole.position().distanceTo(pivot);
				double hull = Math.sqrt(ship.getWorldBounds().distanceToSqr(pivot));
				helper.assertTrue(hull < turret.range() && center > turret.range(), "coque à " + hull + " m, centre à " + center + " m");
			})
			.thenWaitUntil(() -> helper.assertTrue(whole.equals(turret.target()), "à portée, pas encore pris"))
			.thenExecuteFor(30, () -> helper.assertTrue(whole.equals(turret.target()), "à portée, lâché : " + turret.target()))
			.thenSucceed();
	}

	/** Vitesse lue d'un joueur, à pied puis debout sur un vaisseau en route où il marche : son déplacement d'un tick à l'autre, jamais zéro. */
	@GameTest(environment = TopologyTests.NO_GRAVITY, structure = ROOM, maxTicks = 60)
	public void aPlayerSpeedIsItsRealOne(GameTestHelper helper) {
		ServerPlayer walker = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer rider = ShipAttachGameTests.survivalPlayer(helper);
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(4, 12, 16));
		TestCleanups.always(helper, () -> {
			ConstructionTests.remove(helper, walker);
			ConstructionTests.remove(helper, rider);
			ship.discard();
		});
		Vec3 start = helper.absoluteVec(new Vec3(4.0, 4.0, 4.0));
		walker.snapTo(start.x, start.y, start.z, 0.0F, 0.0F);
		Vec3 deck = new Vec3(2.5, 1.0, 1.0);
		MovementSecurityGameTests.attach(helper, ship, rider, deck);
		Vec3[] last = new Vec3[2];
		int[] tick = {0};
		helper.onEachTick(() -> {
			int now = tick[0]++;
			Vec3[] here = {walker.position(), rider.position()};
			for (int i = 0; i < 2 && now > 4; i++) {
				Vec3 real = here[i].subtract(last[i]).scale(20.0);
				Vec3 read = WeaponGeometry.entityVelocity(i == 0 ? walker : rider);
				helper.assertTrue(real.length() > 1.5 && read.distanceTo(real) < 0.05, (i == 0 ? "à pied" : "à bord") + ", tick " + now + " : " + read + " m/s lus, "
					+ real + " réels");
			}
			System.arraycopy(here, 0, last, 0, 2);
			walker.connection.handleMovePlayer(new ServerboundMovePlayerPacket.Pos(start.add(0.2 * (now + 1), 0.0, 0.0), false, false));
			ship.setVelocity(new Vector3d(3.0, 0.0, 0.0));
			ship.setAngularVelocity(new Vector3d());
			MovementSecurityGameTests.send(rider, ship, deck.add(0.0, 0.0, 0.1 * (now + 1)), new Vec3(0.0, 0.0, 0.1), ShipLocalMovePayload.ON_GROUND);
		});
		helper.runAfterDelay(25, helper::succeed);
	}

	/** Contre un mur, un zombie collé à la paroi et à l'empreinte est tiré par les deux tourelles. */
	@GameTest(environment = "spacecraft-test:weapons_sized_foot_wall", structure = ROOM, maxTicks = 600)
	public void sizedTurretsReachAZombieAgainstTheirWall(GameTestHelper helper) {
		BlockPos main = new BlockPos(14, 12, 16);
		ShapeOrientation orientation = AutoOrientation.of(Direction.UP, Direction.EAST);
		GameTestSequence sequence = helper.startSequence();
		for (Block block : TURRETS) {
			Stand[] stand = new Stand[1];
			LivingEntity[] target = new LivingEntity[1];
			sequence = sequence.thenExecute(() -> {
				stand[0] = stand(helper, block, main, orientation, true);
				target[0] = still(helper, EntityTypes.HUSK, new Foot(EntityTypes.HUSK, 90.0, 1.81, 0.3).center(stand[0].turret()), false);
			}).thenWaitUntil(() -> helper.assertTrue(target[0].getHealth() < target[0].getMaxHealth() || !target[0].isAlive(),
				SizedMachineGameTests.name(block) + " : " + stand[0].turret().shotsFired() + " coups, " + stand[0].turret().status()))
				.thenExecute(() -> {
					helper.assertTrue(stand[0].turret().shotsFired() > 0 && stand[0].intact(helper), SizedMachineGameTests.name(block) + " : touché par la tourelle, intacte");
					target[0].discard();
					stand[0].turret().missilesInFlight().forEach(MissileEntity::discard);
					remove(helper, stand[0]);
				}).thenIdle(3);
		}
		sequence.thenSucceed();
	}

	/**
	 * Petit monstre posé sur la tête de la gatling, puis au-dessus de son socle, plus près de l'axe que la sortie de l'empreinte : abattu. Sur
	 * une dalle mince au-dessus de la tête : jamais tiré à travers elle, abattu une fois la dalle retirée.
	 */
	@GameTest(environment = "spacecraft-test:weapons_sized_head", structure = ROOM, maxTicks = 600)
	public void sizedGatlingTurretKillsWhatClimbsOnIt(GameTestHelper helper) {
		BlockPos main = new BlockPos(16, 5, 16);
		ShapeOrientation orientation = AutoOrientation.of(Direction.EAST, Direction.UP);
		Block block = ModBlocks.GATLING_TURRET_3X3X3;
		Stand stand = stand(helper, block, main, orientation);
		TurretBlockEntity turret = stand.turret();
		double half = 0.3 / 2.0;
		LivingEntity[] target = new LivingEntity[1];
		GameTestSequence sequence = helper.startSequence();
		// Haut de la tête à 44 px de la face de pose ; au-dessus du pupitre, à 1,3 bloc de l'axe.
		for (Foot foot : List.of(new Foot(EntityTypes.SILVERFISH, 0.0, 0.0, 44.0 / 16.0 + half), new Foot(EntityTypes.SILVERFISH, 90.0, 0.6, 44.0 / 16.0 + half),
			new Foot(EntityTypes.SILVERFISH, 0.0, 1.3, 1.65))) {
			sequence = sequence.thenExecute(() -> target[0] = still(helper, foot.type(), foot.center(turret), false))
				.thenWaitUntil(() -> helper.assertTrue(!target[0].isAlive(), foot + " : " + target[0].getHealth() + " PV, " + turret.status() + ", " + turret.shotsFired() + " coups"))
				.thenExecute(() -> helper.assertTrue(stand.intact(helper), foot + " : tourelle abîmée"));
		}
		BlockPos slab = Footprints.outside(block, main, orientation, 1, 2, 1, Direction.UP);
		long[] before = new long[1];
		sequence.thenExecute(() -> {
			helper.setBlock(slab, Blocks.SMOOTH_STONE_SLAB);
			before[0] = turret.shotsFired();
			target[0] = still(helper, EntityTypes.SILVERFISH, new Foot(EntityTypes.SILVERFISH, 0.0, 0.0, 3.5 + half).center(turret), false);
		}).thenExecuteFor(50, () -> helper.assertTrue(turret.target() == null && turret.shotsFired() == before[0], "visé à travers la dalle : " + turret.target()))
			.thenExecute(() -> helper.setBlock(slab, Blocks.AIR))
			.thenWaitUntil(() -> helper.assertTrue(!target[0].isAlive(), "dalle retirée : " + target[0].getHealth() + " PV, " + turret.status()))
			.thenExecute(() -> remove(helper, stand))
			.thenSucceed();
	}

	/**
	 * Monstres plus proches que le départ d'un missile, sur la tête et sur le socle : le missile naîtrait derrière eux, il ne part pas. La
	 * tourelle les laisse pour une cible plus lointaine, et tous ses missiles vont vers elle.
	 */
	@GameTest(environment = "spacecraft-test:weapons_sized_behind", structure = ROOM, maxTicks = 300)
	public void missilesNeverStartBehindTheirTarget(GameTestHelper helper) {
		Stand stand = stand(helper, ModBlocks.MISSILE_TURRET_3X3X3, new BlockPos(16, 5, 16), AutoOrientation.of(Direction.EAST, Direction.UP));
		TurretBlockEntity turret = stand.turret();
		List<LivingEntity> close = List.of(
			still(helper, EntityTypes.SILVERFISH, new Foot(EntityTypes.SILVERFISH, 0.0, 0.0, 44.0 / 16.0 + 0.15).center(turret), true),
			still(helper, EntityTypes.SILVERFISH, new Foot(EntityTypes.SILVERFISH, 90.0, 1.3, 1.65).center(turret), true));
		LivingEntity[] far = new LivingEntity[1];
		Set<Integer> seen = new HashSet<>();
		helper.onEachTick(() -> {
			for (MissileEntity missile : turret.missilesInFlight()) {
				if (seen.add(missile.getId())) {
					helper.assertTrue(missile.guidance() instanceof TurretTargeting.EntityTarget locked && locked.entity() == far[0], "missile vers " + missile.guidance());
				}
			}
		});
		helper.startSequence()
			.thenExecuteFor(50, () -> {
				helper.assertTrue(turret.target() == null, "cible trop proche retenue : " + turret.target());
				helper.assertValueEqual(turret.shotsFired(), 0L, "missiles tirés à bout portant");
			})
			.thenExecute(() -> far[0] = still(helper, EntityTypes.HUSK, point(turret, new Aim(180.0, 5.0, 11.0)), false))
			.thenWaitUntil(() -> helper.assertTrue(!far[0].isAlive(), "cible lointaine debout, " + turret.status()))
			.thenExecute(() -> {
				helper.assertTrue(stand.intact(helper), "tourelle abîmée");
				close.forEach(LivingEntity::discard);
				remove(helper, stand);
			})
			.thenSucceed();
	}

	/**
	 * Cible qui passe plus près que le départ d'un missile entre le dernier contrôle de vue et le tir, à chaque décalage possible de ce
	 * contrôle : le missile, qui naîtrait derrière elle, ne part pas. La tourelle, vide, garde sa cible en vue à 3,5 m ; la cible s'approche
	 * sur la même ligne, contre la tête, au tick où une munition arrive.
	 */
	@GameTest(environment = "spacecraft-test:weapons_sized_closing", structure = ROOM, maxTicks = 900)
	public void missilesHoldWhenTheirTargetClosesIn(GameTestHelper helper) {
		Stand stand = stand(helper, ModBlocks.MISSILE_TURRET_3X3X3, new BlockPos(16, 5, 16), AutoOrientation.of(Direction.EAST, Direction.UP));
		stand.cargo().clearContent();
		TurretBlockEntity turret = stand.turret();
		Vec3 pivot = turret.gridContext().toWorld(turret.pivot());
		Vec3 near = new Foot(EntityTypes.SILVERFISH, 0.0, 1.3, 1.65).center(turret);
		Vec3 far = pivot.add(near.subtract(pivot).normalize().scale(3.5));
		LivingEntity target = still(helper, EntityTypes.SILVERFISH, far, true);
		GameTestSequence sequence = helper.startSequence();
		for (int delay = 0; delay < 12; delay++) {
			int wait = 8 + delay;
			sequence = sequence.thenExecute(() -> {
				turret.clearContent();
				target.setPos(far.x, far.y - target.getBbHeight() / 2.0, far.z);
			}).thenWaitUntil(() -> helper.assertTrue(turret.target() != null && turret.status() == WeaponStatus.NO_AMMO, "cible en vue, tourelle vide : " + turret.status()))
				.thenExecuteAfter(wait, () -> {
					helper.assertTrue(turret.status() == WeaponStatus.NO_AMMO, "toujours en vue : " + turret.status());
					target.setPos(near.x, near.y - target.getBbHeight() / 2.0, near.z);
					turret.setItem(0, new ItemStack(turret.kind().ammo(), 1));
				})
				.thenExecuteFor(12, () -> helper.assertValueEqual(turret.shotsFired(), 0L, "missiles nés derrière leur cible, décalage " + wait));
		}
		sequence.thenExecute(() -> target.setPos(far.x, far.y - target.getBbHeight() / 2.0, far.z))
			.thenWaitUntil(() -> helper.assertTrue(turret.shotsFired() > 0L, "la cible éloignée, elle tire : " + turret.status()))
			.thenExecute(() -> {
				target.discard();
				turret.missilesInFlight().forEach(MissileEntity::discard);
				remove(helper, stand);
			})
			.thenSucceed();
	}

	// --- Masques ----------------------------------------------------------------------------------------------------------

	/**
	 * Bloc collé à l'empreinte, sur la ligne de tir : jamais de tir, ni vers une cible à 12 m derrière un mur, ni vers une cible à 200 m
	 * au-dessus d'un toit que le canon traverse (le test vanilla d'un départ dans un bloc se fait à un millième du segment : à 200 m, il en
	 * serait déjà sorti). Le bloc retiré, la tourelle tire.
	 */
	@GameTest(environment = "spacecraft-test:weapons_sized_mask", structure = ROOM, skyAccess = true, maxTicks = 900)
	public void aTouchingBlockAlwaysMasks(GameTestHelper helper) {
		BlockPos main = new BlockPos(16, 3, 16);
		ShapeOrientation orientation = AutoOrientation.of(Direction.EAST, Direction.UP);
		GameTestSequence sequence = helper.startSequence();
		for (Block block : TURRETS) {
			Stand[] stand = new Stand[1];
			LivingEntity[] target = new LivingEntity[1];
			sequence = sequence.thenExecute(() -> stand[0] = stand(helper, block, main, orientation));
			for (boolean roof : new boolean[] {false, true}) {
				String where = SizedMachineGameTests.name(block) + (roof ? ", toit" : ", mur");
				List<BlockPos> masks = new ArrayList<>();
				for (int x = 0; x < 3; x++) {
					for (int i = roof ? 0 : 1; i < 3; i++) {
						masks.add(roof ? Footprints.outside(block, main, orientation, x, 2, i, Direction.UP) : Footprints.outside(block, main, orientation, x, i, 0, Direction.NORTH));
					}
				}
				long[] before = new long[1];
				sequence = sequence.thenExecute(() -> {
					masks.forEach(mask -> helper.setBlock(mask, ModBlocks.LIGHT_ARMOR_BLOCK));
					TurretBlockEntity turret = stand[0].turret();
					turret.setRange(roof ? 300.0 : TurretBlockEntity.MIN_RANGE);
					before[0] = turret.shotsFired();
					target[0] = still(helper, EntityTypes.HUSK, point(turret, roof ? new Aim(0.0, 90.0, 200.0) : new Aim(0.0, 0.0, 12.0)), true);
				}).thenExecuteFor(60, () -> {
					helper.assertValueEqual(stand[0].turret().shotsFired(), before[0], where + " : coups tirés à travers un bloc collé");
					helper.assertTrue(masks.stream().allMatch(mask -> BuildStage.isComplete(helper.getBlockState(mask))), where + " : bloc collé abîmé");
				}).thenExecute(() -> masks.forEach(mask -> helper.setBlock(mask, Blocks.AIR)))
					.thenWaitUntil(() -> helper.assertTrue(stand[0].turret().shotsFired() > before[0], where + " : ne tire pas, la vue dégagée, " + stand[0].turret().status()))
					.thenExecute(() -> {
						helper.assertTrue(stand[0].intact(helper), where + " : tourelle abîmée");
						target[0].discard();
						stand[0].turret().missilesInFlight().forEach(MissileEntity::discard);
					}).thenIdle(5);
			}
			sequence = sequence.thenExecute(() -> remove(helper, stand[0])).thenIdle(5);
		}
		sequence.thenSucceed();
	}

	/** Les trois tubes de gauche bouchés par un bloc : les missiles sortent des tubes de droite, et le bloc reste intact. */
	@GameTest(environment = "spacecraft-test:weapons_sized_tubes", structure = ROOM, maxTicks = 400)
	public void blockedTubesGiveTheirTurn(GameTestHelper helper) {
		BlockPos main = new BlockPos(16, 3, 16);
		ShapeOrientation orientation = AutoOrientation.of(Direction.EAST, Direction.UP);
		Block block = ModBlocks.MISSILE_TURRET_3X3X3;
		Stand stand = stand(helper, block, main, orientation);
		List<BlockPos> masks = List.of(Footprints.outside(block, main, orientation, 0, 1, 0, Direction.NORTH), Footprints.outside(block, main, orientation, 0, 2, 0, Direction.NORTH));
		masks.forEach(mask -> helper.setBlock(mask, ModBlocks.LIGHT_ARMOR_BLOCK));
		LivingEntity target = still(helper, EntityTypes.HUSK, point(stand.turret(), new Aim(0.0, 0.0, 14.0)), true);
		Vec3 pivot = stand.turret().gridContext().toWorld(stand.turret().pivot());
		Set<Integer> seen = new HashSet<>();
		Set<Long> tubes = new HashSet<>();
		helper.onEachTick(() -> {
			for (MissileEntity missile : stand.turret().missilesInFlight()) {
				if (seen.add(missile.getId())) {
					Vec3 out = missile.position().subtract(pivot);
					helper.assertTrue(out.dot(stand.turret().frame().right()) > 1.0, "missile sorti à droite : " + out);
					helper.assertTrue(out.dot(stand.turret().frame().forward()) > 1.5, "missile parti hors de l'empreinte : " + out);
					tubes.add(Math.round(out.dot(stand.turret().frame().up()) * 10.0));
				}
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(stand.turret().shotsFired() >= 4L, "quatre missiles, " + stand.turret().status()))
			.thenExecuteAfter(5, () -> {
				helper.assertValueEqual(tubes.size(), 3, "les trois tubes de droite servent");
				helper.assertTrue(stand.intact(helper), "tourelle abîmée");
				helper.assertTrue(masks.stream().allMatch(mask -> BuildStage.isComplete(helper.getBlockState(mask))), "bloc devant les tubes abîmé");
				target.discard();
				remove(helper, stand);
			})
			.thenSucceed();
	}

	/**
	 * Les six tubes bouchés vers une cible que l'axe, lui, voit : la tourelle ne la retient pas et abat une cible dégagée plus lointaine ; les
	 * blocs retirés, elle tire sur la première.
	 */
	@GameTest(environment = "spacecraft-test:weapons_sized_masked", structure = ROOM, maxTicks = 500)
	public void aTargetNoTubeSeesIsLeftForAnother(GameTestHelper helper) {
		BlockPos main = new BlockPos(16, 3, 16);
		ShapeOrientation orientation = AutoOrientation.of(Direction.EAST, Direction.UP);
		Block block = ModBlocks.MISSILE_TURRET_3X3X3;
		Stand stand = stand(helper, block, main, orientation);
		TurretBlockEntity turret = stand.turret();
		List<BlockPos> masks = new ArrayList<>();
		for (int x : new int[] {0, 2}) {
			for (int y = 0; y < 3; y++) {
				masks.add(Footprints.outside(block, main, orientation, x, y, 0, Direction.NORTH));
			}
		}
		masks.forEach(mask -> helper.setBlock(mask, ModBlocks.LIGHT_ARMOR_BLOCK));
		LivingEntity masked = still(helper, EntityTypes.HUSK, point(turret, new Aim(0.0, 0.0, 10.0)), true);
		Vec3 pivot = turret.gridContext().toWorld(turret.pivot());
		LivingEntity[] clear = new LivingEntity[1];
		helper.startSequence()
			.thenExecuteFor(50, () -> {
				helper.assertTrue(TurretTargeting.lineOfSight(helper.getLevel(), pivot.add(turret.gridContext().toWorldDir(turret.frame().forward()).scale(1.49)),
					masked.getBoundingBox().getCenter(), null), "l'axe voit la cible");
				helper.assertValueEqual(turret.shotsFired(), 0L, "missiles tirés dans les blocs");
			})
			.thenExecute(() -> clear[0] = still(helper, EntityTypes.HUSK, point(turret, new Aim(90.0, 0.0, 12.0)), false))
			.thenWaitUntil(() -> {
				helper.assertTrue(!(turret.target() instanceof TurretTargeting.EntityTarget locked) || locked.entity() != masked, "cible masquée retenue");
				helper.assertTrue(!clear[0].isAlive(), "cible dégagée debout, " + turret.status());
			})
			.thenExecute(() -> {
				helper.assertTrue(masks.stream().allMatch(mask -> BuildStage.isComplete(helper.getBlockState(mask))) && stand.intact(helper), "blocs abîmés");
				masks.forEach(mask -> helper.setBlock(mask, Blocks.AIR));
			})
			.thenWaitUntil(() -> helper.assertTrue(turret.target() instanceof TurretTargeting.EntityTarget locked && locked.entity() == masked
				&& !turret.missilesInFlight().isEmpty(), "première cible dégagée, " + turret.status()))
			.thenExecute(() -> {
				turret.missilesInFlight().forEach(MissileEntity::discard);
				masked.discard();
				remove(helper, stand);
			})
			.thenSucceed();
	}

	// --- Vaisseaux ----------------------------------------------------------------------------------------------------------

	/** Vaisseau allié en vue, seul : jamais visé. Vaisseau étranger plus loin : touché, l'allié reste intact. */
	@GameTest(environment = "spacecraft-test:weapons_sized_stranger", structure = ROOM, maxTicks = 600)
	public void sizedTurretsFireAtStrangerShipsNeverAtAllies(GameTestHelper helper) {
		boolean before = WeaponSettings.turretsTargetShips;
		WeaponSettings.turretsTargetShips = true;
		List<ShipEntity> ships = new ArrayList<>();
		TestCleanups.always(helper, () -> {
			WeaponSettings.turretsTargetShips = before;
			ships.forEach(ShipEntity::discard);
		});
		GameTestSequence sequence = helper.startSequence();
		for (Block block : TURRETS) {
			Stand[] stand = new Stand[1];
			ShipEntity[] pair = new ShipEntity[2];
			sequence = sequence.thenExecute(() -> {
				stand[0] = stand(helper, block, new BlockPos(16, 5, 16), AutoOrientation.of(Direction.EAST, Direction.UP));
				stand[0].turret().setTargetShips(true);
				pair[0] = plate(helper, point(stand[0].turret(), new Aim(90.0, 10.0, 8.0)), OWNER);
				ships.add(pair[0]);
			}).thenExecuteFor(50, () -> {
				helper.assertTrue(stand[0].turret().target() == null, "vaisseau allié visé : " + stand[0].turret().target());
				helper.assertValueEqual(stand[0].turret().shotsFired(), 0L, "tir sur un vaisseau allié");
			}).thenExecute(() -> {
				pair[1] = plate(helper, point(stand[0].turret(), new Aim(-90.0, 10.0, 11.0)), UUID.randomUUID());
				ships.add(pair[1]);
			}).thenWaitUntil(() -> helper.assertTrue(pair[1].isRemoved() || !whole(pair[1]), SizedMachineGameTests.name(block) + " : vaisseau étranger intact, "
				+ stand[0].turret().status() + ", " + stand[0].turret().shotsFired() + " coups")).thenExecute(() -> {
					helper.assertTrue(whole(pair[0]), "vaisseau allié abîmé");
					stand[0].turret().missilesInFlight().forEach(MissileEntity::discard);
					TopologyTests.children(helper, pair[1]).forEach(ShipEntity::discard);
					pair[0].discard();
					pair[1].discard();
					remove(helper, stand[0]);
				}).thenIdle(5);
		}
		sequence.thenSucceed();
	}

	/** Vaisseau de 2 × 2 × 2 armures dont le centre est en {@code center} (monde). */
	private static ShipEntity plate(GameTestHelper helper, Vec3 center, UUID owner) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(1, 1, 1), TopologyTests.armor());
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, BlockPos.containing(center.subtract(1.0, 1.0, 1.0)));
		ship.setOwner(owner, owner.equals(OWNER) ? "canonnier" : "étranger");
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "ajout du vaisseau");
		return ship;
	}

	/** Les huit armures présentes, à pleine intégrité ? */
	private static boolean whole(ShipEntity ship) {
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, new BlockPos(1, 1, 1))) {
			ConstructionState state = ship.gridContext() == null || ship.getBlockState(pos).isAir() ? null : ConstructionService.read(ship.gridContext(), pos);
			if (state == null || state.integrity() < ConstructionDefinitions.get(ship.getBlockState(pos).getBlock()).maxIntegrity() - 0.01F) {
				return false;
			}
		}
		return true;
	}

	// --- À bord -------------------------------------------------------------------------------------------------------------

	/**
	 * À bord d'un vaisseau : rien tant qu'un mât de sa coque est collé devant la tête ; le mât retiré, le vaisseau avance à 2 m/s en tournant
	 * sur lui-même, et la tourelle abat ses cibles, chaque missile sur elles ({@link Volley}) : aucun n'éclate sur le vaisseau.
	 */
	private static void firesAboard(GameTestHelper helper, Block block) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		BlockPos main = new BlockPos(2, 1, 2);
		BlockPos supply = main.below();
		BlockPos power = new BlockPos(4, 1, 2);
		storage.setBlockState(supply, ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		// Avant à l'ouest : port est du modèle au nord ; la batterie touche le port du dos.
		ShapeOrientation orientation = AutoOrientation.of(Direction.WEST, Direction.UP);
		Footprints.put(storage, block, main, orientation);
		storage.setBlockState(power, ModBlocks.BATTERY.defaultBlockState());
		List<BlockPos> mast = List.of(new BlockPos(2, 1, 4), new BlockPos(2, 2, 4), new BlockPos(2, 3, 4), new BlockPos(1, 3, 4), new BlockPos(3, 3, 4), new BlockPos(1, 2, 4),
			new BlockPos(3, 2, 4));
		mast.forEach(pos -> storage.setBlockState(pos, TopologyTests.armor()));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(18, 6, 6));
		TestCleanups.always(helper, ship::discard);
		ship.setOwner(OWNER, "canonnier");
		BatteryBlockEntity battery = TopologyTests.hosted(helper, ship, power, BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		TurretBlockEntity turret = TopologyTests.hosted(helper, ship, main, TurretBlockEntity.class);
		TopologyTests.hosted(helper, ship, supply, CargoContainerBlockEntity.class).setItem(0, new ItemStack(turret.kind().ammo(), 8));
		turret.setRange(TurretBlockEntity.MIN_RANGE + 8.0);
		// Droit devant le mât, au sud du vaisseau, puis plus haut une fois en route.
		LivingEntity[] target = {still(helper, EntityTypes.HUSK, turret.gridContext().toWorld(turret.pivot()).add(0.0, 0.0, 11.0), false)};
		Volley volley = Volley.watch(helper);
		helper.startSequence()
			.thenExecuteFor(60, () -> helper.assertValueEqual(turret.shotsFired(), 0L, "coups tirés à travers sa coque, " + turret.status()))
			.thenExecute(() -> {
				helper.assertTrue(turret.powered() && turret.availableRounds() > 0, "tourelle à bord alimentée et chargée : " + turret.status());
				mast.forEach(pos -> ship.gridContext().setBlockState(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL));
				volley.start(turret, target[0]);
				ship.setVelocity(new Vector3d(-2.0, 0.0, 0.0));
				ship.setAngularVelocity(new Vector3d(0.0, 0.6, 0.0));
			})
			.thenWaitUntil(() -> helper.assertTrue(!target[0].isAlive(), "cible debout, " + turret.status()))
			.thenExecuteAfter(4, () -> {
				target[0] = still(helper, EntityTypes.HUSK, turret.gridContext().toWorld(turret.pivot()).add(6.0, 8.0, 0.0), false);
				volley.start(turret, target[0]);
			})
			.thenWaitUntil(() -> helper.assertTrue(!target[0].isAlive(), "seconde cible debout, " + turret.status()))
			.thenSucceed();
	}

	@GameTest(environment = "spacecraft-test:weapons_sized_ship", structure = ROOM, maxTicks = 500)
	public void sizedGatlingTurretAboardAMovingShip(GameTestHelper helper) {
		firesAboard(helper, ModBlocks.GATLING_TURRET_3X3X3);
	}

	@GameTest(environment = "spacecraft-test:weapons_sized_ship_missile", structure = ROOM, maxTicks = 500)
	public void sizedMissileTurretAboardAMovingShip(GameTestHelper helper) {
		firesAboard(helper, ModBlocks.MISSILE_TURRET_3X3X3);
	}

	// --- Comme l'ancienne ---------------------------------------------------------------------------------------------------

	/** Même arme (dégâts, cadence, vitesse, dispersion), mêmes réglages et bornes, même consommation et même masse que l'ancienne. */
	@GameTest(structure = "spacecraft-test:empty_16x8x16")
	public void sizedTurretsKeepTheOldFigures(GameTestHelper helper) {
		int x = 2;
		for (Block block : TURRETS) {
			Block old = BlockSuccessors.predecessor(block);
			BlockPos oldPos = new BlockPos(x, 1, 2);
			BlockPos main = new BlockPos(x, 1, 7);
			helper.setBlock(oldPos, old);
			Footprints.place(helper, block, main, ShapeOrientation.NORTH_UP);
			TurretBlockEntity before = helper.getBlockEntity(oldPos, TurretBlockEntity.class);
			TurretBlockEntity after = helper.getBlockEntity(main, TurretBlockEntity.class);
			String name = SizedMachineGameTests.name(block);
			helper.assertTrue(((WeaponHolder) block).kind() == ((WeaponHolder) old).kind() && after.kind() == before.kind(), name + " : arme");
			helper.assertTrue(after.definition() == before.definition(), name + " : dégâts, cadence et vitesse");
			helper.assertTrue(after.profile() == before.profile() && after.schema() == before.schema(), name + " : portée, tolérance, réglages");
			helper.assertValueEqual(after.range(), before.range(), name + " : portée d'une tourelle neuve");
			helper.assertValueEqual(after.maxDemand(), before.maxDemand(), name + " : consommation");
			helper.assertTrue(Math.abs(BlockMass.whole(block) - BlockMass.whole(old)) < 1.0e-6, name + " : masse " + BlockMass.whole(block));
			helper.assertTrue(after.geometry().sized() && !before.geometry().sized(), name + " : géométrie");
			helper.assertTrue(after.pivot().distanceTo(Vec3.atCenterOf(helper.absolutePos(main)).add(0.0, 0.5 + 22.0 / 16.0, 0.0)) < 1.0e-9, name + " : pivot " + after.pivot());
			helper.assertTrue(before.pivot().distanceTo(Vec3.atCenterOf(helper.absolutePos(oldPos)).add(0.0, 0.5 + TurretBlockEntity.PIVOT_HEIGHT, 0.0)) < 1.0e-9,
				name + " : pivot de l'ancienne " + before.pivot());
			x += 6;
		}
		helper.succeed();
	}

	/** Munitions et énergie : le cargo collé à une face sans port ne sert à rien, le même à un port remplit la tourelle. */
	@GameTest(structure = "spacecraft-test:empty_16x8x16", maxTicks = 100)
	public void ammunitionComesThroughThePortsOnly(GameTestHelper helper) {
		List<Runnable> checks = new ArrayList<>();
		int x = 3;
		for (Block block : TURRETS) {
			for (boolean port : new boolean[] {false, true}) {
				BlockPos main = new BlockPos(port ? 11 : 4, 1, x);
				Footprints.place(helper, block, main, ShapeOrientation.NORTH_UP);
				BlockPos supply = Footprints.outside(block, main, ShapeOrientation.NORTH_UP, 2, 0, port ? 1 : 0, Direction.EAST);
				helper.setBlock(supply, ModBlocks.SMALL_CARGO_CONTAINER);
				TurretBlockEntity turret = helper.getBlockEntity(main, TurretBlockEntity.class);
				helper.getBlockEntity(supply, CargoContainerBlockEntity.class).setItem(0, new ItemStack(turret.kind().ammo(), 8));
				checks.add(() -> helper.assertValueEqual(turret.ammoItems() > 0, port, SizedMachineGameTests.name(block) + (port ? " : au port" : " : face sans port")));
			}
			x += 7;
		}
		helper.runAfterDelay(60, () -> {
			checks.forEach(Runnable::run);
			helper.succeed();
		});
	}

	/** Endermen en vue et seuls : ignorés. Un husk plus loin : abattu, l'enderman intact. */
	@GameTest(environment = "spacecraft-test:weapons_sized_rules", structure = ROOM, maxTicks = 600)
	public void sizedTurretsIgnoreEndermen(GameTestHelper helper) {
		GameTestSequence sequence = helper.startSequence();
		for (Block block : TURRETS) {
			Stand[] stand = new Stand[1];
			LivingEntity[] mobs = new LivingEntity[2];
			sequence = sequence.thenExecute(() -> {
				stand[0] = stand(helper, block, new BlockPos(16, 5, 16), AutoOrientation.of(Direction.EAST, Direction.UP));
				mobs[0] = still(helper, EntityTypes.ENDERMAN, point(stand[0].turret(), new Aim(180.0, 5.0, 7.0)), false);
			}).thenExecuteFor(50, () -> {
				helper.assertTrue(stand[0].turret().target() == null, "enderman visé : " + stand[0].turret().target());
				helper.assertValueEqual(stand[0].turret().shotsFired(), 0L, "tir sur un enderman");
			}).thenExecute(() -> mobs[1] = still(helper, EntityTypes.HUSK, point(stand[0].turret(), new Aim(0.0, 5.0, 11.0)), false))
				.thenWaitUntil(() -> helper.assertTrue(!mobs[1].isAlive(), "husk debout, " + stand[0].turret().status()))
				.thenExecute(() -> {
					helper.assertValueEqual(mobs[0].getHealth(), mobs[0].getMaxHealth(), "enderman indemne");
					mobs[0].discard();
					remove(helper, stand[0]);
				}).thenIdle(5);
		}
		sequence.thenSucceed();
	}

	/**
	 * « Viser les mobs » (demande du joueur du 2026-12-26), un monstre seul en vue de chaque tourelle chargée et alimentée. Coupé d'avance : ni
	 * visé ni tiré. Remis : tiré. Coupé en plein tir : lâché dès le tick de combat suivant, plus aucun coup, et un missile déjà parti va
	 * jusqu'à lui. Remis encore : tiré de nouveau.
	 */
	@GameTest(environment = "spacecraft-test:weapons_sized_mobs", structure = ROOM, maxTicks = 900)
	public void turretsLeaveMobsAloneWhenToldTo(GameTestHelper helper) {
		GameTestSequence sequence = helper.startSequence();
		for (Block block : TURRETS) {
			Stand[] stand = new Stand[1];
			LivingEntity[] husk = new LivingEntity[1];
			long[] shots = new long[1];
			List<MissileEntity> flying = new ArrayList<>();
			String name = SizedMachineGameTests.name(block);
			Runnable leftAlone = () -> {
				TurretBlockEntity turret = stand[0].turret();
				helper.assertTrue(turret.target() == null && !turret.hasTarget(), name + " : mob visé, " + turret.target());
				helper.assertValueEqual(turret.shotsFired(), shots[0], name + " : coups tirés");
			};
			Runnable firedAt = () -> {
				TurretBlockEntity turret = stand[0].turret();
				helper.assertTrue(follows(turret, husk[0]) && turret.shotsFired() > shots[0]
					&& (!turret.kind().firesMissiles() || !turret.missilesInFlight().isEmpty()), name + " : mob pas encore tiré, " + turret.status());
			};
			sequence = sequence.thenExecute(() -> {
				stand[0] = stand(helper, block, new BlockPos(16, 5, 16), AutoOrientation.of(Direction.EAST, Direction.UP));
				helper.assertTrue(stand[0].turret().targetsMobs(), name + " : une tourelle neuve vise les mobs");
				helper.assertTrue(stand[0].turret().setTargetMobs(false), name + " : réglage coupé");
				husk[0] = sturdy(still(helper, EntityTypes.HUSK, point(stand[0].turret(), new Aim(0.0, 5.0, 11.0)), false));
			}).thenExecuteFor(50, leftAlone).thenExecute(() -> {
				helper.assertValueEqual(stand[0].turret().status(), WeaponStatus.SEARCHING, name + " : chargée, alimentée, sans cible");
				helper.assertValueEqual(husk[0].getHealth(), husk[0].getMaxHealth(), name + " : mob indemne");
				stand[0].turret().setTargetMobs(true);
			}).thenWaitUntil(firedAt).thenExecute(() -> {
				flying.addAll(stand[0].turret().missilesInFlight());
				shots[0] = stand[0].turret().shotsFired();
				stand[0].turret().setTargetMobs(false);
			}).thenIdle(1).thenExecuteFor(50, () -> {
				leftAlone.run();
				for (MissileEntity missile : flying) {
					helper.assertTrue(missile.isRemoved() || missile.guidance() instanceof TurretTargeting.EntityTarget locked && locked.entity() == husk[0],
						"missile parti avant la coupure : verrou perdu en vol, " + missile.guidance());
				}
			}).thenExecute(() -> {
				for (MissileEntity missile : flying) {
					helper.assertTrue(missile.impact() != null && missile.impact().entity() == husk[0], "missile parti avant la coupure : " + missile.impact());
				}
				stand[0].turret().setTargetMobs(true);
			}).thenWaitUntil(firedAt).thenExecute(() -> {
				stand[0].turret().missilesInFlight().forEach(MissileEntity::discard);
				husk[0].discard();
				remove(helper, stand[0]);
			}).thenIdle(5);
		}
		sequence.thenSucceed();
	}

	/** Étranger invisible, joueurs permis par le serveur et par la tourelle : visé et blessé par les deux. */
	@GameTest(environment = "spacecraft-test:weapons_sized_invisible", structure = ROOM, maxTicks = 600)
	public void sizedTurretsFireAtInvisiblePlayers(GameTestHelper helper) {
		boolean before = WeaponSettings.turretsTargetPlayers;
		WeaponSettings.turretsTargetPlayers = true;
		TestCleanups.always(helper, () -> WeaponSettings.turretsTargetPlayers = before);
		BlockPos feet = new BlockPos(26, 7, 16);
		helper.setBlock(feet.below(), Blocks.BEDROCK);
		ServerPlayer intruder = ConstructionTests.player(helper, GameType.SURVIVAL, feet, "intrus-" + UUID.randomUUID().toString().substring(0, 6));
		TestCleanups.always(helper, () -> ConstructionTests.remove(helper, intruder));
		intruder.addEffect(new MobEffectInstance(MobEffects.INVISIBILITY, MobEffectInstance.INFINITE_DURATION));
		intruder.setInvisible(true);
		GameTestSequence sequence = helper.startSequence().thenIdle(20);
		for (Block block : TURRETS) {
			Stand[] stand = new Stand[1];
			sequence = sequence.thenExecute(() -> {
				intruder.setHealth(intruder.getMaxHealth());
				stand[0] = stand(helper, block, new BlockPos(16, 5, 16), AutoOrientation.of(Direction.EAST, Direction.UP));
			}).thenExecuteFor(20, () -> helper.assertValueEqual(stand[0].turret().shotsFired(), 0L, "tir sans que la tourelle vise les joueurs"))
				.thenExecute(() -> stand[0].turret().setTargetPlayers(true))
				.thenWaitUntil(() -> {
					TurretTargeting.Target target = stand[0].turret().target();
					helper.assertTrue(target == null || target instanceof TurretTargeting.EntityTarget locked && locked.entity() == intruder, "cible " + target);
					helper.assertTrue(intruder.isInvisible() && intruder.getHealth() < intruder.getMaxHealth(), "joueur invisible pas encore blessé, " + stand[0].turret().status());
				}).thenExecute(() -> {
					helper.assertTrue(stand[0].intact(helper), "tourelle abîmée");
					remove(helper, stand[0]);
				}).thenIdle(20);
		}
		sequence.thenSucceed();
	}

	/** Balles : chacune naît hors de l'empreinte, devant la bouche, dans l'axe du canon ; aucune à l'intérieur. */
	@GameTest(environment = "spacecraft-test:weapons_sized_bullets", structure = ROOM, maxTicks = 200)
	public void bulletsStartOutsideTheFootprint(GameTestHelper helper) {
		BlockPos main = new BlockPos(16, 5, 16);
		ShapeOrientation orientation = AutoOrientation.of(Direction.EAST, Direction.UP);
		Stand stand = stand(helper, ModBlocks.GATLING_TURRET_3X3X3, main, orientation);
		TurretBlockEntity turret = stand.turret();
		LivingEntity target = still(helper, EntityTypes.HUSK, point(turret, new Aim(-45.0, 10.0, 7.0)), true);
		AABB footprint = AABB.encapsulatingFullBlocks(helper.absolutePos(main.offset(-1, 0, -1)), helper.absolutePos(main.offset(1, 2, 1)));
		int[] seen = new int[1];
		helper.onEachTick(() -> {
			BulletSystem bullets = WeaponService.bullets(helper.getLevel());
			for (int i = 0; i < bullets.size(); i++) {
				helper.assertTrue(!footprint.contains(bullets.position(i)), "balle dans l'empreinte : " + bullets.position(i));
				seen[0]++;
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(turret.shotsFired() >= 20L, "vingt balles, " + turret.status()))
			.thenExecute(() -> {
				helper.assertTrue(seen[0] > 0, "aucune balle vue");
				TurretGeometry geometry = turret.geometry();
				double departure = geometry.departure(turret.frame(), Vec3.ZERO, turret.barrel());
				helper.assertTrue(departure > 2.0 && !footprint.contains(turret.pivot().add(turret.barrel().scale(departure))), "départ par le coin : " + departure);
				helper.assertTrue(footprint.contains(turret.muzzle()), "bouche dans l'empreinte : " + turret.muzzle());
				helper.assertTrue(stand.intact(helper), "tourelle abîmée");
				target.discard();
				remove(helper, stand);
			})
			.thenSucceed();
	}
}
