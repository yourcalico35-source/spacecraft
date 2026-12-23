package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.mixin.AbstractArrowAccessor;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.entity.projectile.throwableitemprojectile.Snowball;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.construction.ExplosionDamage;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.animal.pig.Pig;
import com.spacecraft.projectile.StuckOrientation;
import com.spacecraft.projectile.StuckProjectiles;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.ShipAttachment;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.animal.chicken.Chicken;
import net.minecraft.world.entity.projectile.FireworkRocketEntity;
import net.minecraft.world.entity.projectile.arrow.ThrownTrident;
import net.minecraft.world.entity.projectile.hurtingprojectile.LargeFireball;
import net.minecraft.world.entity.projectile.hurtingprojectile.SmallFireball;
import net.minecraft.world.entity.projectile.hurtingprojectile.windcharge.WindCharge;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEgg;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownExperienceBottle;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownSplashPotion;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;
import net.minecraft.world.item.component.FireworkExplosion;
import net.minecraft.world.item.component.Fireworks;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3d;

/**
 * Projectiles vanilla contre les blocs des vaisseaux (docs/PROJECTILES_DESIGN.md) : flèches et tridents plantés qui suivent le
 * vaisseau, projectiles qui se brisent ou explosent sur la coque, joueur à l'abri derrière une coque, tir depuis un vaisseau en
 * mouvement. Environnement « gravité des vaisseaux coupée », lot seul ({@code spacecraft-test:projectiles}).
 */
public class ProjectileShipGameTests {
	/** Boîte creuse de 5 : intérieur de 3 × 3 × 3, joueur debout au centre du plancher. */
	private static final int BOX = 5;
	private static final Vec3 CENTER_FEET = new Vec3(2.5, 1.0, 2.5);
	/** Milieu du corps du joueur au centre (pieds + 0,9). */
	private static final Vec3 CENTER_BODY = new Vec3(2.5, 1.9, 2.5);

	// --- Flèches plantées ---------------------------------------------------------------------------------

	/** Mur d'armure 1 × 3 × 3 (x = 0 local), face ouest en x = 0. */
	private static final BlockPos WALL = new BlockPos(0, 2, 2);
	private static final Vec3 EAST = new Vec3(1.0, 0.0, 0.0);

	private static ShipEntity armorShip(GameTestHelper helper, BlockPos max, BlockPos origin) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, max, TopologyTests.armor());
		return TopologyTests.spawn(helper, storage, origin);
	}

	/** Flèche sans tireur tirée vers l'est (local) sur le point local {@code aim} de la face ouest, depuis {@code distance} blocs. */
	private static Arrow arrowAt(GameTestHelper helper, ShipEntity ship, Vec3 aim, double distance) {
		ShipTransform pose = ship.getTransform();
		return ProjectileTests.arrow(helper, pose.toWorld(aim.subtract(distance, 0.0, 0.0)), pose.toWorldDir(EAST), ProjectileTests.BOW_SPEED);
	}

	/** Tous les blocs de [0, max] sont là, intacts (aucun point d'intégrité perdu). */
	private static void assertIntact(GameTestHelper helper, ShipEntity ship, BlockPos max, String what) {
		float full = ConstructionDefinitions.get(ModBlocks.LIGHT_ARMOR_BLOCK).maxIntegrity();
		for (BlockPos pos : BlockPos.betweenClosed(BlockPos.ZERO, max)) {
			helper.assertTrue(ship.getBlockState(pos).is(ModBlocks.LIGHT_ARMOR_BLOCK), what + " : bloc " + pos.toShortString() + " retiré");
			ConstructionState state = ConstructionService.read(ship.gridContext(), pos);
			helper.assertTrue(state == null || state.integrity() >= full - 1.0e-3F,
				what + " : intégrité perdue en " + pos.toShortString() + " : " + (state == null ? "?" : state.integrity()));
		}
	}

	/** Position locale de la flèche plantée (pieds de son attache). */
	private static Vec3 stuckLocal(GameTestHelper helper, AbstractArrow arrow) {
		ShipAttachment attachment = ShipAttachable.of(arrow);
		helper.assertTrue(attachment != null, "flèche non tenue");
		return attachment.feet;
	}

	/** Flèche plantée dans la face ouest (x = 0) : à 0,06 au plus de la face, jamais au-delà. */
	private static void assertOnWestFace(GameTestHelper helper, Vec3 local, int maxY, int maxZ) {
		helper.assertTrue(Math.abs(local.x) <= 0.06, "flèche loin de la face touchée ou enfoncée : " + describe(local));
		helper.assertTrue(local.y >= -0.06 && local.y <= maxY + 0.06 && local.z >= -0.06 && local.z <= maxZ + 0.06,
			"flèche hors de la face : " + describe(local));
	}

	/** Écart entre la flèche et {@code pose.toWorld(pieds)}, et angle (degrés) entre sa direction et celle de son attache. */
	private static double[] placementError(ShipEntity ship, AbstractArrow arrow) {
		ShipAttachment attachment = ShipAttachable.of(arrow);
		if (attachment == null) {
			return new double[] {Double.POSITIVE_INFINITY, 180.0};
		}
		ShipTransform pose = ship.getTransform();
		double gap = arrow.position().distanceTo(pose.toWorld(attachment.feet));
		Vec3 expected = pose.toWorldDir(StuckOrientation.direction(attachment.yaw, attachment.pitch)).normalize();
		Vec3 actual = StuckOrientation.direction(arrow.getYRot(), arrow.getXRot()).normalize();
		return new double[] {gap, Math.toDegrees(Math.acos(Math.min(1.0, expected.dot(actual))))};
	}

	/** Au repos : plantée dans la face touchée, enfoncée de 0,06 au plus, aucun point d'intégrité perdu. */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 60)
	public void arrowPlantsInShipAtRest(GameTestHelper helper) {
		ShipEntity ship = armorShip(helper, WALL, new BlockPos(9, 1, 6));
		Arrow[] arrow = new Arrow[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> arrow[0] = arrowAt(helper, ship, new Vec3(0.0, 1.5, 1.5), 6.0))
			.thenWaitUntil(() -> helper.assertTrue(planted(arrow[0], ship), "flèche pas encore plantée"))
			.thenExecuteAfter(2, () -> {
				try {
					assertOnWestFace(helper, stuckLocal(helper, arrow[0]), 3, 3);
					helper.assertTrue(placementError(ship, arrow[0])[0] < 1.0e-6, "flèche hors de sa place");
					assertIntact(helper, ship, WALL, "flèche");
				} finally {
					arrow[0].discard();
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/** Mur 1 × 3 × 9 qui file à 20 m/s de travers : la flèche se plante sur la face réellement touchée, sans toucher le monde. */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.ROOMY, maxTicks = 60)
	public void arrowPlantsInShipCrossingAt20mps(GameTestHelper helper) {
		BlockPos max = new BlockPos(0, 2, 8);
		ShipEntity ship = armorShip(helper, max, new BlockPos(12, 1, 4));
		movingArrowCase(helper, ship, max, new Vector3d(0.0, 0.0, 20.0), new Vec3(0.0, 1.5, 5.5), 6.0);
	}

	/** Mur 1 × 3 × 3 qui fonce à 20 m/s vers la flèche : plantée sur la face ouest, jamais au-delà. */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.ROOMY, maxTicks = 60)
	public void arrowPlantsInShipClosingAt20mps(GameTestHelper helper) {
		ShipEntity ship = armorShip(helper, WALL, new BlockPos(20, 1, 12));
		movingArrowCase(helper, ship, WALL, new Vector3d(-20.0, 0.0, 0.0), new Vec3(0.0, 1.5, 1.5), 9.0);
	}

	private static void movingArrowCase(GameTestHelper helper, ShipEntity ship, BlockPos max, Vector3d velocity, Vec3 aim, double distance) {
		Arrow[] arrow = new Arrow[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				ship.setVelocity(velocity);
				arrow[0] = arrowAt(helper, ship, aim, distance);
				helper.onEachTick(() -> {
					AbstractArrow a = arrow[0];
					helper.assertTrue(!((AbstractArrowAccessor) a).spacecraft$isInGround() || ShipAttachable.of(a) != null,
						"flèche plantée dans le monde : " + a.position());
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(planted(arrow[0], ship), "flèche pas encore plantée"))
			.thenExecute(ship::stopMotion)
			.thenExecuteAfter(2, () -> {
				try {
					assertOnWestFace(helper, stuckLocal(helper, arrow[0]), max.getY() + 1, max.getZ() + 1);
					helper.assertTrue(placementError(ship, arrow[0])[0] < 1.0e-6, "flèche hors de sa place");
					assertIntact(helper, ship, max, "flèche");
				} finally {
					arrow[0].discard();
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/** Barre de 9 qui tourne à 3 rad/s : la flèche visée sur son axe se plante sur une face, enfoncée de 0,06 au plus. */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.ROOMY, maxTicks = 60)
	public void arrowPlantsInRotatingShip(GameTestHelper helper) {
		BlockPos max = new BlockPos(0, 0, 8);
		ShipEntity ship = armorShip(helper, max, new BlockPos(14, 2, 10));
		Arrow[] arrow = new Arrow[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				ship.setAngularVelocity(new Vector3d(0.0, 3.0, 0.0));
				Vec3 axis = ship.getTransform().toWorld(new Vec3(0.5, 0.5, 4.5));
				arrow[0] = ProjectileTests.arrow(helper, axis.add(-7.0, 0.0, 0.0), EAST, ProjectileTests.BOW_SPEED);
			})
			.thenWaitUntil(() -> helper.assertTrue(planted(arrow[0], ship), "flèche pas encore plantée"))
			.thenExecuteAfter(2, () -> {
				try {
					Vec3 local = stuckLocal(helper, arrow[0]);
					AABB bar = new AABB(0.0, 0.0, 0.0, 1.0, 1.0, 9.0);
					double depth = Math.min(Math.min(Math.min(local.x - bar.minX, bar.maxX - local.x), Math.min(local.y - bar.minY, bar.maxY - local.y)),
						Math.min(local.z - bar.minZ, bar.maxZ - local.z));
					helper.assertTrue(depth <= 0.06, "flèche enfoncée de " + depth + " : " + describe(local));
					helper.assertTrue(bar.inflate(0.06).contains(local), "flèche loin de la barre : " + describe(local));
					double[] error = placementError(ship, arrow[0]);
					helper.assertTrue(error[0] < 1.0e-6 && error[1] < 1.0, "flèche hors de sa place : écart " + error[0] + ", angle " + error[1]);
					assertIntact(helper, ship, max, "flèche");
				} finally {
					arrow[0].discard();
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Flèche plantée, puis 60 ticks de translation (5 m/s) et de rotation (1 rad/s) : chaque tick, à {@code pose.toWorld(local)}
	 * à 1e-6 près, direction tournée avec le vaisseau, toujours plantée ; ramassée par un joueur à la fin.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.ROOMY, maxTicks = 140)
	public void plantedArrowFollowsShip(GameTestHelper helper) {
		ShipEntity ship = armorShip(helper, WALL, new BlockPos(6, 2, 12));
		Arrow[] arrow = new Arrow[1];
		double[] worst = new double[2];
		int[] followed = new int[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> arrow[0] = arrowAt(helper, ship, new Vec3(0.0, 1.5, 1.5), 5.0))
			.thenWaitUntil(() -> helper.assertTrue(planted(arrow[0], ship), "flèche pas encore plantée"))
			.thenExecute(() -> {
				ship.setVelocity(new Vector3d(5.0, 0.0, 0.0));
				ship.setAngularVelocity(new Vector3d(0.0, 1.0, 0.0));
				helper.onEachTick(() -> {
					if (followed[0] >= 60 || arrow[0].isRemoved()) {
						return;
					}
					helper.assertTrue(planted(arrow[0], ship), "flèche plus plantée au tick " + followed[0]);
					double[] error = placementError(ship, arrow[0]);
					worst[0] = Math.max(worst[0], error[0]);
					worst[1] = Math.max(worst[1], error[1]);
					followed[0]++;
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(followed[0] >= 60, "60 ticks pas encore écoulés"))
			.thenExecute(() -> {
				ship.stopMotion();
				helper.assertTrue(worst[0] < 1.0e-6, "écart à la pose : " + worst[0]);
				helper.assertTrue(worst[1] < 1.0, "direction non tournée avec le vaisseau : " + worst[1] + "°");
				helper.assertTrue(ship.getTransform().toLocal(arrow[0].position()).distanceTo(stuckLocal(helper, arrow[0])) < 1.0e-6, "point local");
			})
			.thenExecuteAfter(1, () -> {
				ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
				try {
					arrow[0].pickup = AbstractArrow.Pickup.ALLOWED;
					arrow[0].playerTouch(player);
					helper.assertTrue(arrow[0].isRemoved(), "flèche plantée non ramassée");
					helper.assertTrue(player.getInventory().countItem(Items.ARROW) == 1, "flèche absente de l'inventaire");
				} finally {
					ProjectileTests.remove(helper, player);
					arrow[0].discard();
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/** Bloc retiré sous la flèche plantée : elle est relâchée et tombe. */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 80)
	public void plantedArrowFallsWhenBlockRemoved(GameTestHelper helper) {
		ShipEntity ship = armorShip(helper, WALL, new BlockPos(9, 2, 6));
		Arrow[] arrow = new Arrow[1];
		double[] before = new double[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> arrow[0] = arrowAt(helper, ship, new Vec3(0.0, 1.5, 1.5), 6.0))
			.thenWaitUntil(() -> helper.assertTrue(planted(arrow[0], ship), "flèche pas encore plantée"))
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(BlockPos.containing(stuckLocal(helper, arrow[0]).add(0.1, 0.0, 0.0)).equals(new BlockPos(0, 1, 1)),
					"flèche plantée ailleurs qu'au bloc du milieu : " + describe(stuckLocal(helper, arrow[0])));
				before[0] = arrow[0].getY();
				ship.setBlockState(new BlockPos(0, 1, 1), Blocks.AIR.defaultBlockState());
			})
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(ShipAttachable.of(arrow[0]) == null, "flèche encore tenue après le retrait de son bloc");
				helper.assertTrue(!((AbstractArrowAccessor) arrow[0]).spacecraft$isInGround(), "flèche encore plantée dans le vide");
			})
			.thenExecuteAfter(8, () -> {
				try {
					helper.assertTrue(arrow[0].getY() < before[0] - 0.3, "la flèche ne tombe pas : " + before[0] + " → " + arrow[0].getY());
				} finally {
					arrow[0].discard();
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Mur scindé (le bloc de jonction retiré) : la flèche plantée dans la petite partie reste plantée dans le vaisseau qui la
	 * porte désormais, et le suit.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.ROOMY, maxTicks = 120)
	public void plantedArrowFollowsSplitChild(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(0, 2, 4), TopologyTests.armor());
		storage.setBlockState(new BlockPos(0, 1, 5), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(0, 0, 6), new BlockPos(0, 2, 7), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(12, 2, 10));
		Arrow[] arrow = new Arrow[1];
		ShipEntity[] holder = new ShipEntity[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> arrow[0] = arrowAt(helper, ship, new Vec3(0.0, 1.5, 7.0), 6.0))
			.thenWaitUntil(() -> helper.assertTrue(planted(arrow[0], ship), "flèche pas encore plantée"))
			.thenExecuteAfter(2, () -> ship.setBlockState(new BlockPos(0, 1, 5), Blocks.AIR.defaultBlockState()))
			.thenWaitUntil(() -> {
				helper.assertTrue(!TopologyTests.children(helper, ship).isEmpty(), "pas encore scindé");
				ShipAttachment attachment = ShipAttachable.of(arrow[0]);
				helper.assertTrue(attachment != null, "flèche relâchée par la scission");
				ShipEntity carrier = ShipManager.get(helper.getLevel()).byId(attachment.shipId);
				helper.assertTrue(carrier != null && !carrier.isRemoved(), "vaisseau de la flèche absent");
				helper.assertTrue(carrier.getStorage().blockCount() == 6, "flèche tenue par la grande partie : " + carrier.getStorage().blockCount());
				holder[0] = carrier;
			})
			.thenExecute(() -> holder[0].setVelocity(new Vector3d(0.0, 0.0, 5.0)))
			.thenExecuteAfter(10, () -> {
				try {
					helper.assertTrue(planted(arrow[0], holder[0]), "flèche plus plantée dans la partie scindée");
					helper.assertTrue(placementError(holder[0], arrow[0])[0] < 1.0e-6, "flèche ne suit pas la partie scindée");
					helper.assertTrue(ProjectileTests.touchesShipBlocks(holder[0], arrow[0].getBoundingBox().inflate(0.1)), "flèche loin de ses blocs");
				} finally {
					holder[0].stopMotion();
					arrow[0].discard();
					TopologyTests.children(helper, ship).forEach(ShipEntity::discard);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Rechargement (copie par le NBT, comme un chunk relu) : la flèche relue sans son vaisseau l'attend, plantée et immobile ; le
	 * vaisseau relu (même UUID), elle y est replantée au même point local.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 100)
	public void plantedArrowRestoredAfterReload(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ShipEntity ship = armorShip(helper, WALL, new BlockPos(9, 2, 6));
		Arrow[] arrow = new Arrow[2];
		ShipEntity[] shipCopy = new ShipEntity[1];
		Vec3[] local = new Vec3[1];
		Vec3[] frozenAt = new Vec3[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> arrow[0] = arrowAt(helper, ship, new Vec3(0.0, 1.5, 1.5), 6.0))
			.thenWaitUntil(() -> helper.assertTrue(planted(arrow[0], ship), "flèche pas encore plantée"))
			.thenExecuteAfter(2, () -> {
				local[0] = stuckLocal(helper, arrow[0]);
				helper.assertTrue(arrow[0].getAttached(ModAttachments.SHIP_STUCK) != null, "ancre persistante absente");
				arrow[1] = new Arrow(EntityTypes.ARROW, level);
				arrow[1].restoreFrom(arrow[0]);
				arrow[1].setUUID(UUID.randomUUID());
				shipCopy[0] = new ShipEntity(ModEntities.SHIP, level);
				shipCopy[0].restoreFrom(ship);
				arrow[0].discard();
				ship.discard();
			})
			.thenExecuteAfter(1, () -> {
				helper.assertTrue(level.addFreshEntity(arrow[1]), "ajout de la flèche relue");
				frozenAt[0] = arrow[1].position();
			})
			.thenExecuteAfter(10, () -> {
				helper.assertTrue(((AbstractArrowAccessor) arrow[1]).spacecraft$isInGround(), "la flèche relue n'attend pas plantée");
				helper.assertTrue(arrow[1].position().distanceTo(frozenAt[0]) < 1.0e-9, "flèche en attente déplacée");
				helper.assertTrue(level.addFreshEntity(shipCopy[0]), "ajout du vaisseau relu");
			})
			.thenExecuteAfter(2, () -> {
				try {
					helper.assertTrue(planted(arrow[1], shipCopy[0]), "flèche pas replantée dans le vaisseau relu");
					helper.assertTrue(stuckLocal(helper, arrow[1]).distanceTo(local[0]) < 1.0e-9, "autre point local");
					helper.assertTrue(placementError(shipCopy[0], arrow[1])[0] < 1.0e-6, "flèche hors de sa place");
				} finally {
					arrow[1].discard();
					shipCopy[0].discard();
				}
			})
			.thenSucceed();
	}

	/** Trident à Loyauté : planté dans la coque, puis relâché sans bruit, il revient vers son lanceur. */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 100)
	public void tridentPlantsAndLoyaltyReturns(GameTestHelper helper) {
		ShipEntity ship = armorShip(helper, WALL, new BlockPos(10, 2, 6));
		ShipTransform pose = ship.getTransform();
		ServerPlayer player = ProjectileTests.worldPlayer(helper, pose.toWorld(new Vec3(-6.0, 0.0, 1.5)), -90.0F, 0.0F);
		ThrownTrident[] trident = new ThrownTrident[1];
		double[] plantedDistance = new double[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				ItemStack stack = new ItemStack(Items.TRIDENT);
				stack.enchant(helper.getLevel().registryAccess().lookupOrThrow(Registries.ENCHANTMENT).getOrThrow(Enchantments.LOYALTY), 3);
				trident[0] = new ThrownTrident(helper.getLevel(), player, stack);
				Vec3 direction = ship.getTransform().toWorld(new Vec3(0.0, 1.5, 1.5)).subtract(trident[0].position());
				trident[0].shoot(direction.x, direction.y, direction.z, 2.5F, 0.0F);
				helper.assertTrue(helper.getLevel().addFreshEntity(trident[0]), "ajout du trident");
			})
			.thenWaitUntil(() -> helper.assertTrue(planted(trident[0], ship), "trident pas encore planté"))
			.thenExecute(() -> {
				assertOnWestFace(helper, stuckLocal(helper, trident[0]), 3, 3);
				plantedDistance[0] = trident[0].distanceTo(player);
			})
			.thenWaitUntil(() -> helper.assertTrue(ShipAttachable.of(trident[0]) == null && trident[0].isNoPhysics(), "trident pas encore rappelé"))
			.thenWaitUntil(() -> helper.assertTrue(trident[0].isRemoved() || trident[0].distanceTo(player) < plantedDistance[0] - 2.0,
				"le trident ne revient pas : " + trident[0].distanceTo(player)))
			.thenExecute(() -> {
				trident[0].discard();
				ProjectileTests.remove(helper, player);
				assertIntact(helper, ship, WALL, "trident");
				ship.discard();
			})
			.thenSucceed();
	}

	// --- Projectiles qui se brisent ou explosent ---------------------------------------------------------

	/** Boule de neige et œuf se brisent sur la face touchée (position de l'impact), sans rien abîmer. */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 60)
	public void snowballAndEggBreakOnHull(GameTestHelper helper) {
		ShipEntity ship = armorShip(helper, WALL, new BlockPos(10, 2, 6));
		Projectile[] shots = new Projectile[2];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				ShipTransform pose = ship.getTransform();
				Vec3 snowFrom = pose.toWorld(new Vec3(-4.0, 2.0, 0.5));
				Vec3 eggFrom = pose.toWorld(new Vec3(-4.0, 2.0, 2.5));
				shots[0] = new Snowball(helper.getLevel(), snowFrom.x, snowFrom.y, snowFrom.z, new ItemStack(Items.SNOWBALL));
				shots[1] = new ThrownEgg(helper.getLevel(), eggFrom.x, eggFrom.y, eggFrom.z, new ItemStack(Items.EGG));
				for (Projectile shot : shots) {
					Vec3 direction = pose.toWorldDir(EAST);
					shot.shoot(direction.x, direction.y, direction.z, 1.5F, 0.0F);
					helper.assertTrue(helper.getLevel().addFreshEntity(shot), "ajout de " + shot);
				}
			})
			.thenWaitUntil(() -> helper.assertTrue(shots[0].isRemoved() && shots[1].isRemoved(), "pas encore brisés"))
			.thenExecute(() -> {
				try {
					for (Projectile shot : shots) {
						Vec3 local = ship.getTransform().toLocal(shot.position());
						helper.assertTrue(Math.abs(local.x) < 1.0e-3 && local.y > 0.0 && local.y < 3.0, shot.getType() + " brisé ailleurs que sur la face : "
							+ describe(local));
					}
					assertIntact(helper, ship, WALL, "boule de neige et œuf");
				} finally {
					AABB around = ship.getBoundingBox().inflate(4.0);
					helper.getLevel().getEntitiesOfClass(Chicken.class, around).forEach(Chicken::discard);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/** Boule de feu de ghast : explose sur la face ; le bloc touché perd les points d'une explosion de TNT de même rayon. */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 60)
	public void ghastFireballDamagesHullLikeTnt(GameTestHelper helper) {
		ShipEntity ship = armorShip(helper, WALL, new BlockPos(10, 2, 6));
		LargeFireball[] fireball = new LargeFireball[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> fireball[0] = fireballAt(helper, ship))
			.thenWaitUntil(() -> helper.assertTrue(fireball[0].isRemoved(), "boule de feu encore en vol"))
			.thenExecute(() -> {
				try {
					Vec3 local = ship.getTransform().toLocal(fireball[0].position());
					helper.assertTrue(Math.abs(local.x) < 1.0e-3, "explosion ailleurs que sur la face : " + describe(local));
					BlockPos struck = new BlockPos(0, 1, 1);
					float full = ConstructionDefinitions.get(ModBlocks.LIGHT_ARMOR_BLOCK).maxIntegrity();
					float points = ExplosionDamage.points(local.distanceTo(Vec3.atCenterOf(struck)), 1.0);
					helper.assertTrue(points > 0.0F, "cas mal construit : l'explosion n'atteint pas le bloc");
					if (points >= full - 0.01F) {
						helper.assertTrue(ship.getBlockState(struck).isAir(), "bloc touché pas détruit");
					} else {
						ConstructionState state = ConstructionService.read(ship.gridContext(), struck);
						helper.assertTrue(state != null && Math.abs(state.integrity() - (full - points)) < 0.05F, "intégrité du bloc touché : "
							+ (state == null ? "?" : state.integrity()) + ", attendu " + (full - points));
					}
				} finally {
					TopologyTests.children(helper, ship).forEach(ShipEntity::discard);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/** Règle {@code mob_griefing} fausse : la boule de feu de ghast explose sur la coque sans l'abîmer (comme la TNT : KEEP). */
	@GameTest(environment = ProjectileTests.NO_GRIEFING, structure = ProjectileTests.WIDE, maxTicks = 60)
	public void ghastFireballSparesHullWithoutMobGriefing(GameTestHelper helper) {
		ShipEntity ship = armorShip(helper, WALL, new BlockPos(10, 2, 6));
		LargeFireball[] fireball = new LargeFireball[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> fireball[0] = fireballAt(helper, ship))
			.thenWaitUntil(() -> helper.assertTrue(fireball[0].isRemoved(), "boule de feu encore en vol"))
			.thenExecute(() -> {
				try {
					Vec3 local = ship.getTransform().toLocal(fireball[0].position());
					helper.assertTrue(Math.abs(local.x) < 1.0e-3, "explosion ailleurs que sur la face : " + describe(local));
					assertIntact(helper, ship, WALL, "boule de feu sans mob_griefing");
				} finally {
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/** Boule de feu de ghast (puissance 1) lancée vers l'est sur le centre de la face ouest. */
	private static LargeFireball fireballAt(GameTestHelper helper, ShipEntity ship) {
		ShipTransform pose = ship.getTransform();
		Vec3 from = pose.toWorld(new Vec3(-5.0, 1.5, 1.5));
		LargeFireball fireball = new LargeFireball(EntityTypes.FIREBALL, helper.getLevel());
		fireball.snapTo(from.x, from.y, from.z, 0.0F, 0.0F);
		fireball.setDeltaMovement(pose.toWorldDir(EAST).scale(0.8));
		helper.assertTrue(helper.getLevel().addFreshEntity(fireball), "ajout de la boule de feu");
		return fireball;
	}

	/** Boule de feu de blaze : se brise sur la coque sans poser de feu dans le monde, sans rien abîmer. */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 60)
	public void blazeFireballLightsNoFireOnHull(GameTestHelper helper) {
		ShipEntity ship = armorShip(helper, WALL, new BlockPos(10, 2, 6));
		SmallFireball[] fireball = new SmallFireball[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				ShipTransform pose = ship.getTransform();
				Vec3 from = pose.toWorld(new Vec3(-5.0, 1.5, 1.5));
				fireball[0] = new SmallFireball(helper.getLevel(), from.x, from.y, from.z, pose.toWorldDir(EAST));
				fireball[0].setDeltaMovement(pose.toWorldDir(EAST).scale(0.8));
				helper.assertTrue(helper.getLevel().addFreshEntity(fireball[0]), "ajout de la boule de feu");
			})
			.thenWaitUntil(() -> helper.assertTrue(fireball[0].isRemoved(), "boule de feu encore en vol"))
			.thenExecute(() -> {
				try {
					Vec3 impact = fireball[0].position();
					helper.assertTrue(Math.abs(ship.getTransform().toLocal(impact).x) < 1.0e-3, "brisée ailleurs que sur la face");
					for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(impact).offset(-3, -3, -3), BlockPos.containing(impact).offset(3, 3, 3))) {
						helper.assertTrue(!helper.getLevel().getBlockState(pos).is(Blocks.FIRE), "feu posé en " + pos.toShortString());
					}
					assertIntact(helper, ship, WALL, "boule de feu de blaze");
				} finally {
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/** Charge de vent : éclate sur la coque, un quart de bloc devant la face, sans rien abîmer. */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 60)
	public void windChargeBurstsOnHullWithoutDamage(GameTestHelper helper) {
		ShipEntity ship = armorShip(helper, WALL, new BlockPos(10, 2, 6));
		WindCharge[] charge = new WindCharge[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				ShipTransform pose = ship.getTransform();
				// Départ à −5,3 : l'impact tombe au milieu d'un pas de vol, pas sur sa fin.
				Vec3 from = pose.toWorld(new Vec3(-5.3, 1.5, 1.5));
				charge[0] = new WindCharge(helper.getLevel(), from.x, from.y, from.z, pose.toWorldDir(EAST));
				charge[0].setDeltaMovement(pose.toWorldDir(EAST).scale(1.0));
				helper.assertTrue(helper.getLevel().addFreshEntity(charge[0]), "ajout de la charge de vent");
			})
			.thenWaitUntil(() -> helper.assertTrue(charge[0].isRemoved(), "charge de vent encore en vol"))
			.thenExecute(() -> {
				try {
					Vec3 local = ship.getTransform().toLocal(charge[0].position());
					helper.assertTrue(Math.abs(local.x) < 1.0e-3, "éclatée ailleurs que sur la face : " + describe(local) + String.format(Locale.ROOT, " (x = %.6f)", local.x));
					assertIntact(helper, ship, WALL, "charge de vent");
				} finally {
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/** Potion jetée : se brise sur la face, sans rien abîmer. */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 60)
	public void splashPotionBreaksOnHull(GameTestHelper helper) {
		ShipEntity ship = armorShip(helper, WALL, new BlockPos(10, 2, 6));
		ThrownSplashPotion[] potion = new ThrownSplashPotion[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				ShipTransform pose = ship.getTransform();
				Vec3 from = pose.toWorld(new Vec3(-4.0, 2.2, 1.5));
				potion[0] = new ThrownSplashPotion(helper.getLevel(), from.x, from.y, from.z,
					PotionContents.createItemStack(Items.SPLASH_POTION, Potions.WATER));
				Vec3 direction = pose.toWorldDir(EAST);
				potion[0].shoot(direction.x, direction.y, direction.z, 1.0F, 0.0F);
				helper.assertTrue(helper.getLevel().addFreshEntity(potion[0]), "ajout de la potion");
			})
			.thenWaitUntil(() -> helper.assertTrue(potion[0].isRemoved(), "potion encore en vol"))
			.thenExecute(() -> {
				try {
					Vec3 local = ship.getTransform().toLocal(potion[0].position());
					helper.assertTrue(Math.abs(local.x) < 1.0e-3 && local.y > 0.0 && local.y < 3.0, "brisée ailleurs que sur la face : " + describe(local));
					assertIntact(helper, ship, WALL, "potion");
				} finally {
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Fusée de feu d'artifice (tirée comme par une arbalète) sur une boîte fermée : elle explose sur la face, un joueur dehors à
	 * côté de l'impact est touché, le joueur attaché dans la boîte est épargné (la coque coupe la ligne de vue). Le départ est
	 * réglé pour qu'un pas de vol de la fusée, sans arrêt sur la coque, finisse dans la cabine.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 60)
	public void fireworkExplodesOnHullAndSparesCrewInside(GameTestHelper helper) {
		ShipEntity ship = ProjectileTests.hollowShip(helper, BOX, new BlockPos(8, 1, 5));
		ServerPlayer crew = ProjectileTests.attachedPlayer(helper, ship, CENTER_FEET, 90.0F);
		ShipTransform pose = ship.getTransform();
		ServerPlayer outside = ProjectileTests.worldPlayer(helper, pose.toWorld(new Vec3(-1.5, 1.0, 4.5)), 0.0F, 0.0F);
		float crewHealth = crew.getHealth();
		float outsideHealth = outside.getHealth();
		FireworkRocketEntity[] rocket = new FireworkRocketEntity[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				ItemStack stack = new ItemStack(Items.FIREWORK_ROCKET);
				stack.set(DataComponents.FIREWORKS, new Fireworks(1, List.of(FireworkExplosion.DEFAULT)));
				Vec3 from = ship.getTransform().toWorld(new Vec3(-6.7, 1.9, 2.5));
				rocket[0] = new FireworkRocketEntity(helper.getLevel(), stack, from.x, from.y, from.z, true);
				Vec3 direction = ship.getTransform().toWorldDir(EAST);
				rocket[0].shoot(direction.x, direction.y, direction.z, 1.6F, 0.0F);
				helper.assertTrue(helper.getLevel().addFreshEntity(rocket[0]), "ajout de la fusée");
			})
			.thenWaitUntil(() -> helper.assertTrue(rocket[0].isRemoved(), "fusée encore en vol"))
			.thenExecute(() -> {
				try {
					Vec3 local = ship.getTransform().toLocal(rocket[0].position());
					// Boîte de la fusée (0,25) arrêtée contre la face par les collisions des coques : centre à 0,125 devant elle.
					helper.assertTrue(local.x <= 1.0e-6 && local.x > -0.2, "fusée explosée ailleurs que sur la face : " + describe(local));
					helper.assertTrue(outside.getHealth() < outsideHealth, "joueur dehors, à côté de l'impact, pas touché");
					helper.assertTrue(crew.getHealth() == crewHealth, String.format(Locale.ROOT, "équipage touché à travers la coque : %.1f → %.1f",
						crewHealth, crew.getHealth()));
				} finally {
					ProjectileTests.remove(helper, crew);
					ProjectileTests.remove(helper, outside);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	// --- Joueur à l'abri derrière une coque ------------------------------------------------------------

	/**
	 * Vaisseau au repos : une flèche tirée de l'extérieur droit sur un joueur attaché dans une boîte fermée se plante dans la paroi ;
	 * le joueur n'est pas touché.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 60)
	public void arrowThroughHullNeverHitsPlayerInsideAtRest(GameTestHelper helper) {
		ShipEntity ship = ProjectileTests.hollowShip(helper, BOX, new BlockPos(6, 1, 5));
		shelteredPlayerCase(helper, ship, () -> {
			ShipTransform pose = ship.getTransform();
			return new Vec3[] {pose.toWorld(new Vec3(-4.0, CENTER_BODY.y, CENTER_BODY.z)), pose.toWorldDir(new Vec3(1.0, 0.0, 0.0))};
		}, null);
	}

	/**
	 * Vaisseau qui s'éloigne à 20 m/s (vers le haut) : flèche tirée d'en dessous vers le joueur debout sur le plancher ; elle rattrape
	 * la coque et s'y plante, le joueur n'est pas touché.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, skyAccess = true, maxTicks = 60)
	public void arrowThroughHullNeverHitsPlayerInsideReceding(GameTestHelper helper) {
		ShipEntity ship = ProjectileTests.hollowShip(helper, BOX, new BlockPos(6, 4, 5));
		shelteredPlayerCase(helper, ship, () -> {
			ShipTransform pose = ship.getTransform();
			return new Vec3[] {pose.toWorld(new Vec3(CENTER_FEET.x, -2.5, CENTER_FEET.z)), new Vec3(0.0, 1.0, 0.0)};
		}, () -> ship.setVelocity(new Vector3d(0.0, 20.0, 0.0)));
	}

	/** Vaisseau qui tourne sur lui-même à 3 rad/s : flèche tirée vers le joueur au centre, plantée dans une paroi qui tourne. */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, skyAccess = true, maxTicks = 60)
	public void arrowThroughHullNeverHitsPlayerInsideRotating(GameTestHelper helper) {
		ShipEntity ship = ProjectileTests.hollowShip(helper, BOX, new BlockPos(6, 2, 5));
		shelteredPlayerCase(helper, ship, () -> {
			ShipTransform pose = ship.getTransform();
			Vec3 target = pose.toWorld(CENTER_BODY);
			Vec3 from = target.add(-6.5, 0.0, 0.0);
			return new Vec3[] {from, target.subtract(from)};
		}, () -> ship.setAngularVelocity(new Vector3d(0.0, 3.0, 0.0)));
	}

	/**
	 * Joueur attaché au centre de la boîte, mouvement éventuel du vaisseau, puis flèche ({@code shot} : départ et direction monde) :
	 * 20 ticks plus tard, santé intacte et flèche plantée dans le vaisseau.
	 */
	private static void shelteredPlayerCase(GameTestHelper helper, ShipEntity ship, java.util.function.Supplier<Vec3[]> shot, Runnable motion) {
		ServerPlayer player = ProjectileTests.attachedPlayer(helper, ship, CENTER_FEET, 90.0F);
		float health = player.getHealth();
		Arrow[] arrow = new Arrow[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				if (motion != null) {
					motion.run();
				}
				Vec3[] fromAndDirection = shot.get();
				arrow[0] = ProjectileTests.arrow(helper, fromAndDirection[0], fromAndDirection[1], ProjectileTests.BOW_SPEED);
			})
			.thenExecuteAfter(20, () -> {
				try {
					helper.assertTrue(player.getHealth() == health, String.format(Locale.ROOT, "joueur touché à travers la coque : santé %.1f → %.1f",
						health, player.getHealth()));
					helper.assertTrue(!arrow[0].isRemoved(), "flèche retirée (elle a touché quelqu'un)");
					helper.assertTrue(planted(arrow[0], ship), "flèche non plantée dans le vaisseau : " + arrow[0].position());
				} finally {
					ProjectileTests.remove(helper, player);
					arrow[0].discard();
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Tireur non attaché dont l'œil est dans la paroi ouest d'une boîte fermée (vaisseau qui passe sur lui, revue C1/I4) : la flèche
	 * tirée vers le joueur attaché au centre s'arrête dans la paroi, il n'est pas touché. Avant le correctif, le premier tick sautait
	 * la case de départ pour tout vaisseau et la flèche traversait la cabine.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 60)
	public void arrowFromEyeInWallNeverHitsCrew(GameTestHelper helper) {
		ShipEntity ship = ProjectileTests.hollowShip(helper, BOX, new BlockPos(6, 1, 5));
		ServerPlayer crew = ProjectileTests.attachedPlayer(helper, ship, CENTER_FEET, 90.0F);
		float health = crew.getHealth();
		ServerPlayer shooter = ProjectileTests.worldPlayer(helper, ship.getTransform().toWorld(new Vec3(0.5, 1.0, 2.5)), -90.0F, 0.0F);
		Arrow[] arrow = new Arrow[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				ShipTransform pose = ship.getTransform();
				Arrow shot = new Arrow(helper.getLevel(), shooter, new ItemStack(Items.ARROW), null);
				Vec3 start = pose.toLocal(shot.position());
				helper.assertTrue(start.x > 0.0 && start.x < 1.0, "cas mal construit : départ hors de la paroi, " + describe(start));
				Vec3 direction = pose.toWorld(CENTER_BODY).subtract(shot.position());
				shot.shoot(direction.x, direction.y, direction.z, ProjectileTests.BOW_SPEED, 0.0F);
				helper.assertTrue(helper.getLevel().addFreshEntity(shot), "ajout de la flèche");
				arrow[0] = shot;
				// Le vaisseau est passé : le tireur est dehors.
				Vec3 out = pose.toWorld(new Vec3(-3.0, 1.0, 2.5));
				shooter.snapTo(out.x, out.y, out.z, -90.0F, 0.0F);
			})
			.thenExecuteAfter(20, () -> {
				try {
					helper.assertTrue(crew.getHealth() == health, String.format(Locale.ROOT, "équipage touché depuis la paroi : santé %.1f → %.1f", health,
						crew.getHealth()));
				} finally {
					ProjectileTests.remove(helper, crew);
					ProjectileTests.remove(helper, shooter);
					if (arrow[0] != null) {
						arrow[0].discard();
					}
					ship.discard();
				}
			})
			.thenSucceed();
	}

	// --- Tir depuis un vaisseau en mouvement --------------------------------------------------------

	/**
	 * Pont de 13 × 7 qui monte à 10 m/s (le plafond de barrières du test interdit 20 m/s en montée) ; un joueur attaché debout près
	 * d'un bout tire vers l'autre : flèche d'arc ({@code shootFromRotation}, mixin C26), flèche d'arbalète ({@code shoot} seul,
	 * apparition) et boule de neige légèrement levée. Chacun part avec le tir plus la vitesse du point du vaisseau et quitte le pont
	 * sans s'y planter ni s'y briser ; sans l'élan hérité, le pont qui monte rattrapait la flèche d'arc au-dessus de lui.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.ROOMY, maxTicks = 60)
	public void projectilesFromMovingShipClearOwnHull(GameTestHelper helper) {
		launchCase(helper, new Vector3d(0.0, 10.0, 0.0), false);
	}

	/** Même pont, à 20 m/s à l'horizontale (de travers par rapport au tir), tireur attaché debout. */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.ROOMY, maxTicks = 60)
	public void projectilesFromShipMovingSidewaysClearOwnHull(GameTestHelper helper) {
		launchCase(helper, new Vector3d(0.0, 0.0, 20.0), false);
	}

	/** Pont qui monte à 10 m/s, tireur assis au siège de pilotage (porteur : sa monture). */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.ROOMY, maxTicks = 60)
	public void projectilesFromMovingShipSeatedClearOwnHull(GameTestHelper helper) {
		launchCase(helper, new Vector3d(0.0, 10.0, 0.0), true);
	}

	/** Pont à 20 m/s à l'horizontale, tireur assis. */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.ROOMY, maxTicks = 60)
	public void projectilesFromShipMovingSidewaysSeatedClearOwnHull(GameTestHelper helper) {
		launchCase(helper, new Vector3d(0.0, 0.0, 20.0), true);
	}

	private static void launchCase(GameTestHelper helper, Vector3d velocity, boolean seated) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(12, 0, 6), TopologyTests.armor());
		BlockPos seat = new BlockPos(11, 1, 3);
		if (seated) {
			storage.setBlockState(seat, ModBlocks.PILOT_SEAT.defaultBlockState().setValue(SEBlock.FACING, Direction.WEST));
		}
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(6, 1, 4));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		if (seated) {
			helper.assertTrue(ship.trySeat(player, seat) == InteractionResult.SUCCESS, "joueur pas assis");
		} else {
			// Debout sur le pont (au sol, comme le client l'annonce) : vanilla ne garde alors que l'horizontale de getKnownMovement.
			helper.assertTrue(ServerShipAttachments.serverAttach(player, ship, new Vec3(11.5, 1.0, 3.5), 90.0F, 0.0F, Vec3.ZERO, true),
				"attache refusée");
		}
		Projectile[] shots = new Projectile[3];
		String[] names = {"flèche d'arc", "flèche d'arbalète", "boule de neige"};
		Vec3[] lastLocal = new Vec3[3];
		helper.startSequence()
			.thenExecuteAfter(2, () -> ship.setVelocity(velocity))
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(seated ? player.getVehicle() == ship : player.onGround(), seated ? "joueur plus assis" : "joueur pas au sol");
				Arrow bow = new Arrow(helper.getLevel(), player, new ItemStack(Items.ARROW), null);
				bow.shootFromRotation(player, 0.0F, 90.0F, 0.0F, ProjectileTests.BOW_SPEED, 0.0F);
				Arrow crossbow = new Arrow(helper.getLevel(), player, new ItemStack(Items.ARROW), null);
				crossbow.shoot(-1.0, 0.0, 0.0, ProjectileTests.BOW_SPEED, 0.0F);
				Snowball snowball = new Snowball(helper.getLevel(), player, new ItemStack(Items.SNOWBALL));
				snowball.shootFromRotation(player, -5.0F, 90.0F, 0.0F, 1.5F, 0.0F);
				shots[0] = bow;
				shots[1] = crossbow;
				shots[2] = snowball;
				Vec3 point = new Vec3(velocity.x, velocity.y, velocity.z).scale(1.0 / 20.0);
				double pitch = Math.toRadians(5.0);
				Vec3[] fired = {new Vec3(-ProjectileTests.BOW_SPEED, 0.0, 0.0), new Vec3(-ProjectileTests.BOW_SPEED, 0.0, 0.0),
					new Vec3(-1.5 * Math.cos(pitch), 1.5 * Math.sin(pitch), 0.0)};
				for (int i = 0; i < shots.length; i++) {
					helper.assertTrue(helper.getLevel().addFreshEntity(shots[i]), "ajout : " + names[i]);
					lastLocal[i] = ship.getTransform().toLocal(shots[i].position());
					Vec3 expected = fired[i].add(point);
					Vec3 actual = shots[i].getDeltaMovement();
					helper.assertTrue(actual.distanceTo(expected) < 1.0e-3, String.format(Locale.ROOT,
						"%s : vitesse au départ (%.4f, %.4f, %.4f), attendue tir + vitesse du point (%.4f, %.4f, %.4f)", names[i], actual.x,
						actual.y, actual.z, expected.x, expected.y, expected.z));
				}
				helper.onEachTick(() -> {
					for (int i = 0; i < shots.length; i++) {
						Projectile shot = shots[i];
						if (shot.isRemoved() || shot.level() != helper.getLevel()) {
							continue;
						}
						lastLocal[i] = ship.getTransform().toLocal(shot.position());
						helper.assertTrue(!(shot instanceof AbstractArrow arrow) || !planted(arrow, ship),
							names[i] + " plantée dans le vaisseau du tireur, " + describe(lastLocal[i]));
					}
				});
			})
			.thenExecuteAfter(10, () -> {
				try {
					for (int i = 0; i < shots.length; i++) {
						helper.assertTrue(lastLocal[i].x < 0.0, names[i] + " arrêtée au-dessus du pont du tireur, " + describe(lastLocal[i]));
					}
				} finally {
					for (Projectile shot : shots) {
						if (shot != null) {
							shot.discard();
						}
					}
					player.stopRiding();
					ProjectileTests.remove(helper, player);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	// --- Dégâts entre membres d'équipage (revue, I3) ------------------------------------------------------

	/** Dégâts d'une flèche d'arc bandé à fond (3 blocs par tick, dégâts de base 2) après deux ticks de vol : {@code ceil(2,97 × 2)}. */
	private static final float CREW_SHOT_DAMAGE = 6.0F;

	/** Pont au repos : la flèche d'un membre d'équipage sur un autre, à 4 blocs, fait {@value #CREW_SHOT_DAMAGE} points de dégâts. */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.ROOMY, maxTicks = 60)
	public void arrowBetweenCrewAtRestDamage(GameTestHelper helper) {
		crewShotCase(helper, new Vector3d());
	}

	/**
	 * Même tir sur un pont à 100 m/s dans le sens du tir : mêmes dégâts qu'au repos. Avant le correctif, vanilla comptait la vitesse
	 * dans le monde, élan hérité compris (environ 8 blocs par tick) : 16 points.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.ROOMY, maxTicks = 60)
	public void arrowBetweenCrewAt100mpsDamageAsAtRest(GameTestHelper helper) {
		crewShotCase(helper, new Vector3d(100.0, 0.0, 0.0));
	}

	private static void crewShotCase(GameTestHelper helper, Vector3d velocity) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(6, 0, 4), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 1, 14));
		ServerPlayer shooter = ShipAttachGameTests.survivalPlayer(helper);
		helper.assertTrue(ServerShipAttachments.serverAttach(shooter, ship, new Vec3(0.5, 1.0, 2.5), -90.0F, 0.0F, Vec3.ZERO, true), "attache du tireur");
		ServerPlayer target = ShipAttachGameTests.survivalPlayer(helper);
		helper.assertTrue(ServerShipAttachments.serverAttach(target, ship, new Vec3(4.5, 1.0, 2.5), 90.0F, 0.0F, Vec3.ZERO, true), "attache de la cible");
		float health = target.getHealth();
		float[] damage = {-1.0F};
		Arrow[] arrow = new Arrow[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> ship.setVelocity(velocity))
			.thenExecuteAfter(1, () -> {
				Arrow shot = new Arrow(helper.getLevel(), shooter, new ItemStack(Items.ARROW), null);
				shot.shootFromRotation(shooter, 0.0F, -90.0F, 0.0F, ProjectileTests.BOW_SPEED, 0.0F);
				helper.assertTrue(helper.getLevel().addFreshEntity(shot), "ajout de la flèche");
				arrow[0] = shot;
				helper.onEachTick(() -> {
					if (damage[0] < 0.0F && target.getHealth() < health) {
						damage[0] = health - target.getHealth();
						ship.setVelocity(new Vector3d());
					}
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(damage[0] >= 0.0F, "cible pas encore touchée"))
			.thenExecute(() -> {
				try {
					helper.assertTrue(Math.abs(damage[0] - CREW_SHOT_DAMAGE) < 1.0e-3, String.format(Locale.ROOT,
						"dégâts entre membres d'équipage : %.1f, attendus %.1f (comme au repos)", damage[0], CREW_SHOT_DAMAGE));
				} finally {
					if (arrow[0] != null) {
						arrow[0].discard();
					}
					ProjectileTests.remove(helper, shooter);
					ProjectileTests.remove(helper, target);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	// --- Projectile hors passerelle (revue, I2) ----------------------------------------------------------

	/** Projectile d'un autre mod : il se déplace seul, sans lancer de rayon par la passerelle des coques. */
	private static final class RogueSnowball extends Snowball {
		RogueSnowball(Level level, Vec3 at) {
			super(EntityTypes.SNOWBALL, level);
			setPos(at);
			setNoGravity(true);
		}

		@Override
		public void tick() {
			baseTick();
			setPos(position().add(getDeltaMovement()));
		}
	}

	/**
	 * Un projectile qui ne passe jamais par la passerelle reste poussé hors des coques ({@code ShipPusher}) : un mur qui avance à
	 * 4 m/s rattrape une boule de neige immobile, elle reste devant sa face. Avant le correctif, tout projectile était laissé à la
	 * passerelle et le mur la traversait.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 80)
	public void projectileOutsideGatewayStillPushedOut(GameTestHelper helper) {
		ShipEntity ship = armorShip(helper, WALL, new BlockPos(3, 2, 6));
		Vec3 at = ship.getTransform().toWorld(new Vec3(1.4, 1.5, 1.5));
		RogueSnowball rogue = new RogueSnowball(helper.getLevel(), at);
		helper.assertTrue(helper.getLevel().addFreshEntity(rogue), "ajout de la boule de neige");
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				Vec3 push = ship.getTransform().toWorldDir(EAST).scale(4.0);
				ship.setVelocity(new Vector3d(push.x, push.y, push.z));
			})
			.thenExecuteAfter(30, () -> {
				try {
					Vec3 local = ship.getTransform().toLocal(rogue.position());
					helper.assertTrue(!rogue.isRemoved(), "boule de neige retirée");
					helper.assertTrue(local.x > 1.0, "le mur a traversé la boule de neige : " + describe(local));
					helper.assertTrue(!ProjectileTests.touchesShipBlocks(ship, rogue.getBoundingBox().deflate(1.0e-3)),
						"boule de neige dans le mur : " + describe(local));
				} finally {
					rogue.discard();
					ship.discard();
				}
			})
			.thenSucceed();
	}

	// --- Entités nées à l'impact (revue, M6) --------------------------------------------------------------

	/**
	 * Œuf et fiole d'expérience lancés contre un bloc épais de 4 qui fonce sur eux à 60 m/s (3 blocs par tick) : l'œuf est retiré au
	 * point d'impact à la pose de fin de tick (sur la face), les orbes naissent là et restent devant la face. Avant le correctif,
	 * ils naissaient au point de la pose d'avant, trois blocs dans la coque à la fin du tick.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 60)
	public void eggAndBottleSpawnAtUpdatedImpactPoint(GameTestHelper helper) {
		BlockPos max = new BlockPos(3, 2, 2);
		ShipEntity ship = armorShip(helper, max, new BlockPos(10, 2, 6));
		Projectile[] shots = new Projectile[2];
		boolean[] stopped = {false};
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				ShipTransform pose = ship.getTransform();
				Vec3 eggFrom = pose.toWorld(new Vec3(-3.0, 1.5, 0.5));
				Vec3 bottleFrom = pose.toWorld(new Vec3(-3.0, 1.5, 2.5));
				shots[0] = new ThrownEgg(helper.getLevel(), eggFrom.x, eggFrom.y, eggFrom.z, new ItemStack(Items.EGG));
				shots[1] = new ThrownExperienceBottle(helper.getLevel(), bottleFrom.x, bottleFrom.y, bottleFrom.z, new ItemStack(Items.EXPERIENCE_BOTTLE));
				Vec3 direction = pose.toWorldDir(EAST);
				for (Projectile shot : shots) {
					shot.shoot(direction.x, direction.y, direction.z, 1.5F, 0.0F);
					helper.assertTrue(helper.getLevel().addFreshEntity(shot), "ajout de " + shot);
				}
				Vec3 closing = direction.scale(-60.0);
				ship.setVelocity(new Vector3d(closing.x, closing.y, closing.z));
				helper.onEachTick(() -> {
					if (!stopped[0] && shots[0].isRemoved() && shots[1].isRemoved()) {
						stopped[0] = true;
						ship.setVelocity(new Vector3d());
					}
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(stopped[0], "œuf ou fiole encore en vol"))
			.thenExecuteAfter(2, () -> {
				AABB around = ship.getBoundingBox().inflate(6.0);
				List<ExperienceOrb> orbs = helper.getLevel().getEntitiesOfClass(ExperienceOrb.class, around);
				try {
					ShipTransform pose = ship.getTransform();
					Vec3 egg = pose.toLocal(shots[0].position());
					helper.assertTrue(Math.abs(egg.x) < 1.0e-2, "œuf retiré ailleurs que sur la face à la pose de fin de tick : " + describe(egg));
					helper.assertTrue(!orbs.isEmpty(), "aucune orbe d'expérience");
					for (ExperienceOrb orb : orbs) {
						Vec3 local = pose.toLocal(orb.position());
						helper.assertTrue(local.x < 1.0e-2, "orbe d'expérience dans la coque ou derrière : " + describe(local));
					}
				} finally {
					orbs.forEach(ExperienceOrb::discard);
					helper.getLevel().getEntitiesOfClass(Chicken.class, around).forEach(Chicken::discard);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	// --- Plafond des flèches plantées (revue, M12) ---------------------------------------------------------

	/**
	 * {@value StuckProjectiles#MAX_PER_SHIP} + 4 flèches plantées au même tick dans un mur de 6 × 6 : le vaisseau en tient
	 * {@value StuckProjectiles#MAX_PER_SHIP}, les quatre premières plantées tombent.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 60)
	public void plantedArrowsCappedPerShip(GameTestHelper helper) {
		BlockPos max = new BlockPos(0, 5, 5);
		ShipEntity ship = armorShip(helper, max, new BlockPos(10, 1, 5));
		int count = StuckProjectiles.MAX_PER_SHIP + 4;
		List<Arrow> arrows = new ArrayList<>();
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				for (int i = 0; i < count; i++) {
					Vec3 aim = new Vec3(0.0, 0.25 + (i % 11) * 0.5, 0.25 + (i / 11 % 11) * 0.5);
					arrows.add(arrowAt(helper, ship, aim, 1.0));
				}
			})
			.thenExecuteAfter(5, () -> {
				try {
					int held = 0;
					for (Arrow arrow : arrows) {
						if (planted(arrow, ship)) {
							held++;
						}
					}
					helper.assertTrue(held == StuckProjectiles.MAX_PER_SHIP, "flèches tenues par le vaisseau : " + held + ", plafond "
						+ StuckProjectiles.MAX_PER_SHIP);
					for (int i = 0; i < 4; i++) {
						helper.assertTrue(!planted(arrows.get(i), ship), "flèche n° " + i + " (des plus anciennes) encore tenue");
					}
				} finally {
					arrows.forEach(Arrow::discard);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	// --- Contre-revue : mineurs 1, 3, 4 et 6 -------------------------------------------------------------------

	/**
	 * Joueur attaché debout sur un pont, un bloc posé à hauteur de son œil (mineur 1) : sa flèche part dans ce bloc et s'y arrête.
	 * Seul un occupant assis, dont l'œil est dans le bloc du siège, voit la case de départ sautée.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 60)
	public void arrowFromHeadInBlockStopsForStandingCrew(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(6, 0, 4), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(1, 1, 5));
		ServerPlayer shooter = ShipAttachGameTests.survivalPlayer(helper);
		helper.assertTrue(ServerShipAttachments.serverAttach(shooter, ship, new Vec3(1.5, 1.0, 2.5), -90.0F, 0.0F, Vec3.ZERO, true), "attache du tireur");
		Arrow[] arrow = new Arrow[1];
		BlockPos[] head = new BlockPos[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				ShipTransform pose = ship.getTransform();
				Arrow shot = new Arrow(helper.getLevel(), shooter, new ItemStack(Items.ARROW), null);
				head[0] = BlockPos.containing(pose.toLocal(shot.position()));
				ship.setBlockState(head[0], TopologyTests.armor());
				shot.shootFromRotation(shooter, 0.0F, -90.0F, 0.0F, ProjectileTests.BOW_SPEED, 0.0F);
				helper.assertTrue(helper.getLevel().addFreshEntity(shot), "ajout de la flèche");
				arrow[0] = shot;
			})
			.thenExecuteAfter(4, () -> {
				try {
					Vec3 local = ship.getTransform().toLocal(arrow[0].position());
					helper.assertTrue(local.x < head[0].getX() + 1.0, "flèche sortie du bloc de la tête (case de départ sautée pour un occupant debout), "
						+ describe(local));
				} finally {
					arrow[0].discard();
					ProjectileTests.remove(helper, shooter);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Potion jetée de lenteur contre une coque qui fonce sur elle à 60 m/s (mineur 3) : l'éclaboussure part du point d'impact à la pose
	 * de fin de tick, comme les poussins et le nuage. Un cochon à 2,5 blocs devant la face à cette pose est touché ; centrée sur le point
	 * d'impact à la pose du début du tick (3 blocs plus loin, dans la coque), elle ne l'atteignait pas.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 60)
	public void splashPotionCentredAtUpdatedImpactPoint(GameTestHelper helper) {
		ShipEntity ship = armorShip(helper, new BlockPos(3, 2, 2), new BlockPos(10, 2, 6));
		Pig[] pig = new Pig[1];
		ThrownSplashPotion[] potion = new ThrownSplashPotion[1];
		boolean[] stopped = {false};
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				ShipTransform pose = ship.getTransform();
				pig[0] = EntityTypes.PIG.create(helper.getLevel(), EntitySpawnReason.TRIGGERED);
				helper.assertTrue(pig[0] != null, "cochon");
				pig[0].setNoAi(true);
				Vec3 pigFeet = pose.toWorld(new Vec3(-5.5, 0.5, 1.5));
				pig[0].snapTo(pigFeet.x, pigFeet.y, pigFeet.z, 0.0F, 0.0F);
				helper.assertTrue(helper.getLevel().addFreshEntity(pig[0]), "ajout du cochon");
				Vec3 from = pose.toWorld(new Vec3(-3.0, 1.5, 1.5));
				potion[0] = new ThrownSplashPotion(helper.getLevel(), from.x, from.y, from.z,
					PotionContents.createItemStack(Items.SPLASH_POTION, Potions.SLOWNESS));
				Vec3 direction = pose.toWorldDir(EAST);
				potion[0].shoot(direction.x, direction.y, direction.z, 1.5F, 0.0F);
				helper.assertTrue(helper.getLevel().addFreshEntity(potion[0]), "ajout de la potion");
				Vec3 closing = direction.scale(-60.0);
				ship.setVelocity(new Vector3d(closing.x, closing.y, closing.z));
				helper.onEachTick(() -> {
					if (!stopped[0] && potion[0].isRemoved()) {
						stopped[0] = true;
						ship.setVelocity(new Vector3d());
					}
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(stopped[0], "potion encore en vol"))
			.thenExecuteAfter(1, () -> {
				try {
					Vec3 local = ship.getTransform().toLocal(potion[0].position());
					helper.assertTrue(Math.abs(local.x) < 1.0e-2, "potion brisée ailleurs que sur la face à la pose de fin de tick : " + describe(local));
					helper.assertTrue(pig[0].hasEffect(MobEffects.SLOWNESS), "cochon devant la face épargné : éclaboussure centrée ailleurs que sur l'impact à "
						+ "la pose de fin de tick");
				} finally {
					pig[0].discard();
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Tolérance de la charge de vent partie d'une face : le point de test de {@code VoxelShape#clip}. Un départ pile sur la face est
	 * jugé à {@code from + 0,001·(to − from)} ; dans la forme, l'impact est rendu là, « à l'intérieur ». Pas d'un bloc par tick :
	 * 0,001 bloc dans la face.
	 */
	private static final double CLIP_TEST_POINT = 1.0e-3;

	/**
	 * Charge de vent partie de −5,0 (mineur 6) : son pas de vol finit pile sur la face (cas d'égalité). Elle éclate sur la face, à 1e-3
	 * près (bord compris), au plus un tick après l'avoir atteinte : jamais deux ticks en vie contre la coque.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 60)
	public void windChargeBurstsOnHullFromStepBoundary(GameTestHelper helper) {
		ShipEntity ship = armorShip(helper, WALL, new BlockPos(10, 2, 6));
		WindCharge[] charge = new WindCharge[1];
		int[] atFace = {0};
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				ShipTransform pose = ship.getTransform();
				Vec3 from = pose.toWorld(new Vec3(-5.0, 1.5, 1.5));
				charge[0] = new WindCharge(helper.getLevel(), from.x, from.y, from.z, pose.toWorldDir(EAST));
				charge[0].setDeltaMovement(pose.toWorldDir(EAST).scale(1.0));
				helper.assertTrue(helper.getLevel().addFreshEntity(charge[0]), "ajout de la charge de vent");
				helper.onEachTick(() -> {
					if (!charge[0].isRemoved() && ship.getTransform().toLocal(charge[0].position()).x >= -1.0e-3) {
						atFace[0]++;
					}
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(charge[0].isRemoved(), "charge de vent encore en vol"))
			.thenExecute(() -> {
				try {
					Vec3 local = ship.getTransform().toLocal(charge[0].position());
					helper.assertTrue(atFace[0] <= 1, "charge en vie contre la coque pendant " + atFace[0] + " ticks (au plus un)");
					helper.assertTrue(Math.abs(local.x) <= CLIP_TEST_POINT + 1.0e-9, "éclatée ailleurs que sur la face : " + describe(local)
						+ String.format(Locale.ROOT, " (x = %.9f)", local.x));
					assertIntact(helper, ship, WALL, "charge de vent");
				} finally {
					ship.discard();
				}
			})
			.thenSucceed();
	}

	private static String describe(Vec3 local) {
		return String.format(Locale.ROOT, "position locale (%.3f, %.3f, %.3f)", local.x, local.y, local.z);
	}

	/** Flèche plantée dans ce vaisseau : en terre (vanilla) et tenue par lui. */
	static boolean planted(AbstractArrow arrow, ShipEntity ship) {
		var attachment = ShipAttachable.of(arrow);
		return ((AbstractArrowAccessor) arrow).spacecraft$isInGround() && attachment != null && attachment.shipId == ship.getId();
	}
}
