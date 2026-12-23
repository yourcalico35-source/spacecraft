package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.projectile.PearlLandings;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.CarriedEntities;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Perle de l'Ender contre les vaisseaux (docs/PROJECTILES_DESIGN.md, faille M-8 du BACKLOG) : elle ne fait jamais entrer le
 * lanceur dans une coque ; elle s'arrête sur la face touchée et le lanceur arrive devant cette face, jamais dans un bloc. Une cible
 * à l'intérieur (porte-armure embarqué) montre la faille : avant le correctif, la perle traversait la coque, touchait la cible et
 * le lanceur arrivait dans la cabine. Environnement « gravité des vaisseaux coupée », lot seul ({@code spacecraft-test:projectiles}).
 */
public class ProjectilePearlGameTests {
	private static final int BOX = 5;
	/** Pieds de la cible au centre du plancher de la boîte. */
	private static final Vec3 TARGET_FEET = new Vec3(2.5, 1.0, 2.5);

	/** Porte-armure posé (monde) aux pieds locaux {@code feet} du vaisseau, embarqué au contact du plancher. */
	private static ArmorStand target(GameTestHelper helper, ShipEntity ship, Vec3 feet) {
		ArmorStand stand = EntityTypes.ARMOR_STAND.create(helper.getLevel(), EntitySpawnReason.TRIGGERED);
		helper.assertTrue(stand != null, "porte-armure");
		Vec3 world = ship.getTransform().toWorld(feet.add(0.0, 0.05, 0.0));
		stand.snapTo(world.x, world.y, world.z, 0.0F, 0.0F);
		helper.assertTrue(helper.getLevel().addFreshEntity(stand), "ajout du porte-armure");
		return stand;
	}

	/** Perle lancée par {@code player} vers le point monde {@code aim}, à la vitesse vanilla (1,5 bloc par tick). */
	private static ThrownEnderpearl throwPearl(GameTestHelper helper, ServerPlayer player, Vec3 aim) {
		ThrownEnderpearl pearl = new ThrownEnderpearl(helper.getLevel(), player, new ItemStack(Items.ENDER_PEARL));
		Vec3 direction = aim.subtract(pearl.position());
		pearl.shoot(direction.x, direction.y, direction.z, 1.5F, 0.0F);
		helper.assertTrue(helper.getLevel().addFreshEntity(pearl), "ajout de la perle");
		return pearl;
	}

	/** Le joueur n'est ni dans un bloc du vaisseau, ni dans l'intérieur fermé. */
	private static void assertOutside(GameTestHelper helper, ShipEntity ship, ServerPlayer player, String when) {
		AABB box = player.getBoundingBox();
		helper.assertTrue(!ProjectileTests.touchesShipBlocks(ship, box), when + " : joueur dans un bloc du vaisseau, " + describe(ship, player));
		helper.assertTrue(!ProjectileTests.inInterior(ship, box, BOX), when + " : joueur entré dans la coque fermée, " + describe(ship, player));
	}

	/** La perle s'est arrêtée sur la coque : à l'arrivée, le joueur est à moins d'un bloc d'un bloc du vaisseau. */
	private static void assertBesideHull(GameTestHelper helper, ShipEntity ship, ServerPlayer player) {
		helper.assertTrue(ProjectileTests.touchesShipBlocks(ship, player.getBoundingBox().inflate(1.0)),
			"arrivée loin de la coque (la perle ne s'y est pas arrêtée) : " + describe(ship, player));
	}

	/**
	 * Perle retirée et son arrivée jugée : plus aucune arrivée de son lanceur dans la file du niveau. Une arrivée peut attendre un
	 * tick ou plus quand le budget du tick est épuisé (troisième contre-revue, M-3), par exemple quand plusieurs tests du lot jugent
	 * leurs perles au même tick. Par lanceur, pas la file entière : celles des autres tests du lot ne retardent pas le constat.
	 */
	private static boolean landed(GameTestHelper helper, @Nullable ThrownEnderpearl pearl) {
		return pearl != null && pearl.isRemoved() && (pearl.getOwner() == null || PearlLandings.pending(helper.getLevel(), pearl.getOwner()) == 0);
	}

	/** Comme {@link #landed}, en assertion (attente d'une séquence). */
	private static void assertLanded(GameTestHelper helper, @Nullable ThrownEnderpearl pearl) {
		helper.assertTrue(pearl != null && pearl.isRemoved(), "perle encore en vol");
		helper.assertTrue(landed(helper, pearl), "arrivée de perle encore en attente");
	}

	private static String describe(ShipEntity ship, ServerPlayer player) {
		Vec3 local = ship.getTransform().toLocal(player.position());
		return String.format(Locale.ROOT, "pieds locaux (%.3f, %.3f, %.3f)", local.x, local.y, local.z);
	}

	/**
	 * Vaisseau au repos : la perle vise un porte-armure à l'intérieur d'une boîte fermée, depuis l'extérieur ; elle s'arrête sur la
	 * paroi et le lanceur arrive devant elle, dehors, hors de tout bloc.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 100)
	public void pearlStopsOnClosedHullAtRest(GameTestHelper helper) {
		ShipEntity ship = ProjectileTests.hollowShip(helper, BOX, new BlockPos(5, 1, 5));
		ArmorStand stand = target(helper, ship, TARGET_FEET);
		ShipTransform pose = ship.getTransform();
		ServerPlayer player = ProjectileTests.worldPlayer(helper, pose.toWorld(new Vec3(8.5, 1.0, 2.5)), 90.0F, 0.0F);
		Vec3 thrownFrom = player.position();
		ThrownEnderpearl[] pearl = new ThrownEnderpearl[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> pearl[0] = throwPearl(helper, player, stand.getBoundingBox().getCenter()))
			.thenWaitUntil(() -> assertLanded(helper, pearl[0]))
			.thenExecuteAfter(1, () -> {
				try {
					assertOutside(helper, ship, player, "arrivée");
					helper.assertTrue(player.position().distanceTo(thrownFrom) > 1.0, "le lanceur n'a pas été téléporté : " + player.position());
					assertBesideHull(helper, ship, player);
					Vec3 local = ship.getTransform().toLocal(player.position());
					helper.assertTrue(local.x > BOX - 1.0e-6, "arrivée devant la paroi touchée (x local ≥ 5) : " + describe(ship, player));
				} finally {
					ProjectileTests.remove(helper, player);
					stand.discard();
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Vaisseau qui monte à 20 m/s, cible embarquée à l'intérieur, perle lancée d'en dessous : elle rattrape le plancher et s'y arrête
	 * (avant le correctif, la coque la repoussait et elle retombait au sol) ; à chaque tick jusqu'à 10 ticks après l'arrivée, le
	 * lanceur n'est ni dans un bloc du vaisseau ni dans la coque fermée.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, skyAccess = true, maxTicks = 160)
	public void pearlNeverEntersRecedingClosedHull(GameTestHelper helper) {
		ShipEntity ship = ProjectileTests.hollowShip(helper, BOX, new BlockPos(5, 5, 5));
		ArmorStand stand = target(helper, ship, TARGET_FEET);
		ServerPlayer player = ProjectileTests.worldPlayer(helper, ship.getTransform().toWorld(new Vec3(2.5, -3.0, 2.5)), 0.0F, -90.0F);
		movingHullCase(helper, ship, stand, player, () -> ship.setVelocity(new Vector3d(0.0, 20.0, 0.0)), 0, false);
	}

	/**
	 * Vaisseau qui tourne sur lui-même à 1,5 rad/s, cible embarquée au centre, perle lancée de côté : à l'arrivée, le lanceur n'est
	 * dans aucun bloc ; la rotation est alors arrêtée et, jusqu'à 10 ticks plus tard, il reste hors de la coque fermée.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, skyAccess = true, maxTicks = 160)
	public void pearlNeverEntersRotatingClosedHull(GameTestHelper helper) {
		ShipEntity ship = ProjectileTests.hollowShip(helper, BOX, new BlockPos(5, 2, 5));
		ArmorStand stand = target(helper, ship, TARGET_FEET);
		ServerPlayer player = ProjectileTests.worldPlayer(helper, ship.getTransform().toWorld(new Vec3(9.0, 1.0, 2.5)), 90.0F, 0.0F);
		movingHullCase(helper, ship, stand, player, () -> ship.setAngularVelocity(new Vector3d(0.0, 1.5, 0.0)), 3, true);
	}

	/**
	 * Cible embarquée, mouvement du vaisseau, perle lancée {@code delay} ticks plus tard (0 : au même tick) ; à l'arrivée, joueur
	 * contre la coque ({@link #assertBesideHull}) ; contrôles de {@link #assertOutside} à l'arrivée et pendant les 10 ticks suivants.
	 */
	private static void movingHullCase(GameTestHelper helper, ShipEntity ship, ArmorStand stand, ServerPlayer player, Runnable motion,
		int delay, boolean stopOnLanding) {
		Vec3 thrownFrom = player.position();
		ThrownEnderpearl[] pearl = new ThrownEnderpearl[1];
		int[] afterLanding = {-1};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(CarriedEntities.isCarried(stand), "porte-armure pas encore embarqué"))
			.thenExecute(motion)
			.thenExecuteAfter(delay, () -> {
				pearl[0] = throwPearl(helper, player, stand.getBoundingBox().getCenter());
				helper.onEachTick(() -> {
					if (afterLanding[0] < 0 && landed(helper, pearl[0])) {
						afterLanding[0] = 0;
						assertOutside(helper, ship, player, "arrivée");
						assertBesideHull(helper, ship, player);
						if (stopOnLanding) {
							ship.setAngularVelocity(new Vector3d());
						}
					} else if (afterLanding[0] >= 0 && afterLanding[0] < 10) {
						afterLanding[0]++;
						assertOutside(helper, ship, player, "tick " + afterLanding[0] + " après l'arrivée");
					}
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(afterLanding[0] >= 10, "perle encore en vol, ou arrivée trop récente"))
			.thenExecute(() -> {
				try {
					helper.assertTrue(player.position().distanceTo(thrownFrom) > 1.0, "le lanceur n'a pas été téléporté : " + player.position());
				} finally {
					ProjectileTests.remove(helper, player);
					stand.discard();
					ship.discard();
				}
			})
			.thenSucceed();
	}

	// --- Lancer de l'intérieur, pont, pas de place, filet de sécurité -----------------------------

	/**
	 * Joueur attaché dans une boîte fermée de 7 (intérieur de 5) : la perle lancée vers la paroi intérieure s'y arrête et le lanceur
	 * arrive devant elle, dans la cabine, hors de tout bloc (5 points de dégâts : arrivée vanilla).
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 100)
	public void pearlFromInsideStopsOnInnerWall(GameTestHelper helper) {
		int size = 7;
		ShipEntity ship = ProjectileTests.hollowShip(helper, size, new BlockPos(4, 0, 4));
		ServerPlayer player = ProjectileTests.attachedPlayer(helper, ship, new Vec3(2.0, 1.0, 3.5), -90.0F);
		float health = player.getHealth();
		Vec3 aim = ship.getTransform().toWorld(new Vec3(size - 1.0, 2.4, 3.5));
		ThrownEnderpearl[] pearl = new ThrownEnderpearl[1];
		Vec3[] thrownFrom = new Vec3[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				thrownFrom[0] = player.position();
				pearl[0] = throwPearl(helper, player, aim);
			})
			.thenWaitUntil(() -> assertLanded(helper, pearl[0]))
			.thenExecuteAfter(1, () -> {
				try {
					AABB local = ship.getTransform().toLocalAabb(player.getBoundingBox());
					helper.assertTrue(!ProjectileTests.touchesShipBlocks(ship, player.getBoundingBox()), "joueur dans un bloc : " + describe(ship, player));
					helper.assertTrue(local.minX >= 1.0 && local.maxX <= size - 1.0 && local.minY >= 1.0 && local.maxY <= size - 1.0
						&& local.minZ >= 1.0 && local.maxZ <= size - 1.0, "joueur sorti de la cabine : " + local);
					helper.assertTrue(local.maxX > size - 2.0, "arrivée devant la paroi touchée : " + local);
					helper.assertTrue(player.position().distanceTo(thrownFrom[0]) > 1.0, "le lanceur n'a pas été téléporté");
					helper.assertTrue(player.getHealth() < health, "dégâts de la perle (arrivée vanilla) absents");
				} finally {
					ProjectileTests.remove(helper, player);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/** Pont de 7 × 7, au repos : la perle lancée d'au-dessus s'y pose et le lanceur y est attaché, debout sur le pont. */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 100)
	public void pearlOnDeckAttachesAtRest(GameTestHelper helper) {
		deckCase(helper, new BlockPos(4, 1, 4), new Vector3d());
	}

	/** Même pont filant à 10 m/s : le lanceur est attaché au pont et le reste. */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 100)
	public void pearlOnDeckAttachesMoving(GameTestHelper helper) {
		deckCase(helper, new BlockPos(8, 1, 4), new Vector3d(-10.0, 0.0, 0.0));
	}

	private static void deckCase(GameTestHelper helper, BlockPos origin, Vector3d velocity) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(6, 0, 6), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		ServerPlayer player = ProjectileTests.worldPlayer(helper, ship.getTransform().toWorld(new Vec3(1.5, 4.0, 3.5)), -90.0F, 60.0F);
		float health = player.getHealth();
		ThrownEnderpearl[] pearl = new ThrownEnderpearl[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				ship.setVelocity(velocity);
				pearl[0] = throwPearl(helper, player, ship.getTransform().toWorld(new Vec3(3.5, 1.0, 3.5)));
			})
			.thenWaitUntil(() -> assertLanded(helper, pearl[0]))
			.thenExecuteAfter(1, () -> {
				ShipAttachment attachment = ShipAttachable.of(player);
				helper.assertTrue(attachment != null && attachment.shipId == ship.getId(), "lanceur non attaché au pont : " + describe(ship, player));
				helper.assertTrue(Math.abs(attachment.feet.y - 1.0) < 0.05, "pieds locaux hors du pont : " + attachment.feet);
				helper.assertTrue(player.getHealth() < health, "dégâts de la perle absents");
			})
			.thenExecuteAfter(5, () -> {
				try {
					ShipAttachment attachment = ShipAttachable.of(player);
					helper.assertTrue(attachment != null && attachment.shipId == ship.getId(), "lanceur détaché du pont");
					helper.assertTrue(!ProjectileTests.touchesShipBlocks(ship, player.getBoundingBox()), "joueur dans le pont : " + describe(ship, player));
				} finally {
					ProjectileTests.remove(helper, player);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Tunnel d'un bloc de section fermé au bout : la perle y entre et touche le fond ; aucune boîte de joueur n'y tient, ni debout ni
	 * accroupi, ni en reculant : pas de téléportation, pas de dégâts, la perle est perdue.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 100)
	public void pearlNoRoomNoTeleport(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(6, 2, 2), TopologyTests.armor());
		for (int x = 0; x < 6; x++) {
			storage.setBlockState(new BlockPos(x, 1, 1), net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
		}
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(6, 2, 6));
		ShipTransform pose = ship.getTransform();
		// Pieds tels que la perle (œil − 0,1) parte à mi-hauteur du tunnel, juste devant son entrée.
		ServerPlayer player = ProjectileTests.worldPlayer(helper, pose.toWorld(new Vec3(-0.6, 1.5 - 1.52, 1.5)), -90.0F, 0.0F);
		float health = player.getHealth();
		Vec3 before = player.position();
		ThrownEnderpearl[] pearl = new ThrownEnderpearl[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> pearl[0] = throwPearl(helper, player, pose.toWorld(new Vec3(6.0, 1.65, 1.5))))
			.thenWaitUntil(() -> assertLanded(helper, pearl[0]))
			.thenExecuteAfter(2, () -> {
				try {
					Vec3 last = ship.getTransform().toLocal(pearl[0].position());
					helper.assertTrue(last.x > 3.0 && last.y > 1.0 && last.y < 2.0, "la perle n'a pas atteint le fond du tunnel : " + last);
					helper.assertTrue(player.position().distanceTo(before) < 1.0e-6, "téléporté sans place libre : " + describe(ship, player));
					helper.assertTrue(player.getHealth() == health, "dégâts sans arrivée");
				} finally {
					ProjectileTests.remove(helper, player);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Filet de sécurité : la perle passe sous une dalle de vaisseau et touche un porte-armure du monde (impact vanilla) ; l'arrivée
	 * vanilla ({@code oldPosition}) mettrait la tête du lanceur dans la dalle : il arrive à la place libre la plus proche le long du
	 * chemin de la perle, hors de tout bloc.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 100)
	public void pearlVanillaHitBesideHullLandsFree(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 0, 0), new BlockPos(1, 0, 3), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(6, 3, 4));
		ArmorStand stand = EntityTypes.ARMOR_STAND.create(helper.getLevel(), EntitySpawnReason.TRIGGERED);
		helper.assertTrue(stand != null, "porte-armure");
		Vec3 standFeet = helper.absoluteVec(new Vec3(6.5, 0.0, 6.0));
		stand.snapTo(standFeet.x, standFeet.y, standFeet.z, 0.0F, 0.0F);
		helper.assertTrue(helper.getLevel().addFreshEntity(stand), "ajout du porte-armure");
		ServerPlayer player = ProjectileTests.worldPlayer(helper, helper.absoluteVec(new Vec3(13.5, 0.1, 6.0)), 90.0F, 0.0F);
		float health = player.getHealth();
		Vec3 before = player.position();
		ThrownEnderpearl[] pearl = new ThrownEnderpearl[1];
		Vec3[] lastStart = new Vec3[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				pearl[0] = throwPearl(helper, player, standFeet.add(0.0, 1.75, 0.0));
				helper.onEachTick(() -> {
					if (!pearl[0].isRemoved()) {
						lastStart[0] = pearl[0].position();
					}
				});
			})
			.thenWaitUntil(() -> assertLanded(helper, pearl[0]))
			.thenExecuteAfter(1, () -> {
				try {
					AABB vanillaArrival = player.getBoundingBox().move(lastStart[0].subtract(player.position()));
					helper.assertTrue(ProjectileTests.touchesShipBlocks(ship, vanillaArrival), "cas mal construit : l'arrivée vanilla ne recoupe pas la dalle");
					helper.assertTrue(player.position().distanceTo(before) > 1.0, "le lanceur n'a pas été téléporté");
					helper.assertTrue(!ProjectileTests.touchesShipBlocks(ship, player.getBoundingBox()), "joueur dans la dalle : " + describe(ship, player));
					helper.assertTrue(player.getHealth() < health, "dégâts de la perle absents");
				} finally {
					ProjectileTests.remove(helper, player);
					stand.discard();
					ship.discard();
				}
			})
			.thenSucceed();
	}

	// --- Lanceur hors du vaisseau, perle née dans la cabine (revue, C1) ; interstices (I1) --------------------

	/** Boîte fermée de 7 : intérieur de 5 × 5 × 5 ({@code [1, 6]} en local). */
	private static final int CABIN = 7;
	/** Pieds locaux du lanceur une fois sorti (le vaisseau est passé) : dehors, à l'ouest de la boîte. */
	private static final Vec3 OUTSIDE_FEET = new Vec3(-2.5, 1.0, 3.5);

	/**
	 * Lanceur non attaché dont l'œil est dans la cabine à la pose serveur (vaisseau qui passe sur lui : {@code HullGuard} tolère le
	 * retard de la pose annoncée) : la perle part de la cabine vers le plancher intérieur. Le lanceur, sorti aussitôt, ne doit pas y
	 * être ramené ni attaché. Avant le correctif : arrivée sur le pont intérieur, attaché dans la cabine.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 100)
	public void pearlFromCabinByOutsiderNeverLandsInside(GameTestHelper helper) {
		ShipEntity ship = ProjectileTests.hollowShip(helper, CABIN, new BlockPos(4, 0, 4));
		outsiderCase(helper, ship, new Vec3(2.0, 1.0, 3.5), ship.getTransform().toWorld(new Vec3(5.0, 1.0, 3.5)), true, null);
	}

	/**
	 * Même lanceur, l'œil dans la paroi ouest : avant le correctif, le premier tick sautait la case de départ et la perle traversait
	 * la cabine jusqu'au plancher.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 100)
	public void pearlFromEyeInWallNeverLandsInside(GameTestHelper helper) {
		ShipEntity ship = ProjectileTests.hollowShip(helper, CABIN, new BlockPos(4, 0, 4));
		outsiderCase(helper, ship, new Vec3(0.5, 1.0, 3.5), ship.getTransform().toWorld(new Vec3(5.5, 1.0, 3.5)), false, null);
	}

	/**
	 * Même lanceur, la perle touche une entité dans la cabine (impact vanilla) : le filet de sécurité ne laissait passer que les
	 * arrivées qui recoupent des blocs ; la cabine est libre, il arrivait dedans.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 100)
	public void pearlHittingEntityInCabinNeverLandsInside(GameTestHelper helper) {
		ShipEntity ship = ProjectileTests.hollowShip(helper, CABIN, new BlockPos(4, 0, 4));
		ArmorStand stand = target(helper, ship, new Vec3(4.5, 1.0, 3.5));
		outsiderCase(helper, ship, new Vec3(1.5, 1.0, 3.5), stand.getBoundingBox().getCenter(), true, stand);
	}

	/**
	 * Lanceur non attaché dans la cabine, perle lancée vers {@code aim} (monde), puis lanceur sorti à {@link #OUTSIDE_FEET} au même
	 * tick. Une fois la perle retirée : lanceur ni attaché au vaisseau, ni dans la cabine, ni dans un bloc. {@code reachesCabin} :
	 * la perle doit avoir volé dans la cabine (cas bien construit).
	 */
	private static void outsiderCase(GameTestHelper helper, ShipEntity ship, Vec3 feet, Vec3 aim, boolean reachesCabin,
		@Nullable ArmorStand stand) {
		outsiderCase(helper, ship, feet, aim, reachesCabin, stand, () -> {
		});
	}

	/** Comme {@link #outsiderCase(GameTestHelper, ShipEntity, Vec3, Vec3, boolean, ArmorStand)}, avec un nettoyage de plus. */
	private static void outsiderCase(GameTestHelper helper, ShipEntity ship, Vec3 feet, Vec3 aim, boolean reachesCabin,
		@Nullable ArmorStand stand, Runnable cleanup) {
		ServerPlayer player = ProjectileTests.worldPlayer(helper, ship.getTransform().toWorld(feet), -90.0F, 0.0F);
		ThrownEnderpearl[] pearl = new ThrownEnderpearl[1];
		Vec3[] lastLocal = new Vec3[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(stand == null || CarriedEntities.isCarried(stand), "porte-armure pas encore embarqué"))
			.thenExecute(() -> {
				helper.assertTrue(!ShipAttachable.isAttached(player), "cas mal construit : lanceur attaché");
				pearl[0] = throwPearl(helper, player, aim);
				lastLocal[0] = ship.getTransform().toLocal(pearl[0].position());
				helper.assertTrue(ProjectileTests.interior(CABIN).contains(lastLocal[0]) || !reachesCabin && lastLocal[0].x > 0.0 && lastLocal[0].x < 1.0,
					"cas mal construit : départ de la perle " + lastLocal[0]);
				// Le vaisseau est passé : le lanceur est dehors.
				Vec3 out = ship.getTransform().toWorld(OUTSIDE_FEET);
				player.snapTo(out.x, out.y, out.z, -90.0F, 0.0F);
				helper.onEachTick(() -> {
					if (!pearl[0].isRemoved()) {
						lastLocal[0] = ship.getTransform().toLocal(pearl[0].position());
					}
				});
			})
			.thenWaitUntil(() -> assertLanded(helper, pearl[0]))
			.thenExecuteAfter(1, () -> {
				try {
					if (reachesCabin) {
						helper.assertTrue(ProjectileTests.interior(CABIN).contains(lastLocal[0]), "cas mal construit : la perle n'a pas volé dans la cabine, "
							+ lastLocal[0]);
					}
					assertNotInCabin(helper, ship, player);
				} finally {
					ProjectileTests.remove(helper, player);
					if (stand != null) {
						stand.discard();
					}
					ship.discard();
					cleanup.run();
				}
			})
			.thenSucceed();
	}

	/** Lanceur ni attaché au vaisseau, ni dans la cabine fermée, ni dans un bloc. */
	private static void assertNotInCabin(GameTestHelper helper, ShipEntity ship, ServerPlayer player) {
		ShipAttachment attachment = ShipAttachable.of(player);
		helper.assertTrue(attachment == null || attachment.shipId != ship.getId(), "lanceur attaché au vaisseau : " + describe(ship, player));
		helper.assertTrue(!ProjectileTests.inInterior(ship, player.getBoundingBox(), CABIN), "lanceur entré dans la cabine : " + describe(ship, player));
		helper.assertTrue(!ProjectileTests.touchesShipBlocks(ship, player.getBoundingBox()), "lanceur dans un bloc : " + describe(ship, player));
	}

	/**
	 * Vaisseau téléporté sur une perle en vol (lanceur dehors, dans le monde) : la perle se retrouve dans la cabine et touche la
	 * paroi intérieure ; le lanceur ne doit pas y arriver.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.ROOMY, maxTicks = 100)
	public void pearlCaughtByTeleportedShipNeverLandsInside(GameTestHelper helper) {
		ShipEntity ship = ProjectileTests.hollowShip(helper, CABIN, new BlockPos(12, 0, 20));
		ServerPlayer player = ProjectileTests.worldPlayer(helper, helper.absoluteVec(new Vec3(2.5, 1.0, 6.5)), -90.0F, 0.0F);
		ThrownEnderpearl[] pearl = new ThrownEnderpearl[1];
		Vec3[] lastLocal = new Vec3[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				pearl[0] = throwPearl(helper, player, player.getEyePosition().add(10.0, 0.4, 0.0));
				helper.onEachTick(() -> {
					if (!pearl[0].isRemoved()) {
						lastLocal[0] = ship.getTransform().toLocal(pearl[0].position());
					}
				});
			})
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(!pearl[0].isRemoved(), "perle déjà retirée");
				ShipTransform pose = ship.getTransform();
				Vec3 offset = pearl[0].position().subtract(pose.toWorld(new Vec3(1.5, 2.0, 3.5)));
				Vector3d position = new Vector3d(pose.position()).add(offset.x, offset.y, offset.z);
				ship.teleportPose(position, pose.rotation());
				lastLocal[0] = ship.getTransform().toLocal(pearl[0].position());
			})
			.thenWaitUntil(() -> assertLanded(helper, pearl[0]))
			.thenExecuteAfter(1, () -> {
				try {
					helper.assertTrue(ProjectileTests.interior(CABIN).contains(lastLocal[0]), "cas mal construit : la perle n'a pas volé dans la cabine, "
						+ lastLocal[0]);
					assertNotInCabin(helper, ship, player);
				} finally {
					ProjectileTests.remove(helper, player);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Fenêtre de barreaux embarqués (deux poteaux seuls, sans liaison : interstices de 7/16) dans la paroi ouest d'une cabine fermée :
	 * la perle d'un lanceur dehors passe par l'interstice et touche la paroi est. Le joueur ne passerait pas : il ne doit pas
	 * arriver dans la cabine.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 100)
	public void pearlThroughEmbeddedBarsNeverLandsInside(GameTestHelper helper) {
		ShipBlockStorage storage = ProjectileTests.hollowBox(CABIN);
		storage.setBlockState(new BlockPos(0, 2, 3), Blocks.IRON_BARS.defaultBlockState());
		storage.setBlockState(new BlockPos(0, 3, 3), Blocks.IRON_BARS.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(6, 0, 4));
		ServerPlayer player = ProjectileTests.worldPlayer(helper, ship.getTransform().toWorld(new Vec3(-3.0, 1.0, 3.2)), -90.0F, 0.0F);
		ThrownEnderpearl[] pearl = new ThrownEnderpearl[1];
		Vec3[] lastLocal = new Vec3[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				pearl[0] = throwPearl(helper, player, ship.getTransform().toWorld(new Vec3(CABIN - 1.0, 3.0, 3.2)));
				helper.onEachTick(() -> {
					if (!pearl[0].isRemoved()) {
						lastLocal[0] = ship.getTransform().toLocal(pearl[0].position());
					}
				});
			})
			.thenWaitUntil(() -> assertLanded(helper, pearl[0]))
			.thenExecuteAfter(1, () -> {
				try {
					helper.assertTrue(ProjectileTests.interior(CABIN).contains(lastLocal[0]), "cas mal construit : la perle n'est pas passée entre les barreaux, "
						+ lastLocal[0]);
					assertNotInCabin(helper, ship, player);
				} finally {
					ProjectileTests.remove(helper, player);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Pont de 11 × 7 portant une pièce fermée (x de 5 à 10) dont la porte coulissante de 2 blocs est entrouverte (phase 1 : passage
	 * de 6/16, porte arrêtée) ; le lanceur, attaché au pont devant la pièce, lance la perle par l'entrebâillement vers le fond. Il
	 * est à bord, mais la pièce n'est pas reliée à sa place par un passage où il tiendrait : il ne doit pas y arriver.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 100)
	public void pearlThroughHalfOpenDoorNeverLandsInRoom(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(10, 0, 6), TopologyTests.armor());
		for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(5, 1, 0), new BlockPos(10, 4, 6))) {
			if (pos.getX() == 5 || pos.getX() == 10 || pos.getZ() == 0 || pos.getZ() == 6 || pos.getY() == 4) {
				storage.setBlockState(pos, TopologyTests.armor());
			}
		}
		BlockState door = ModBlocks.SLIDING_DOOR.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST).setValue(SlidingDoorBlock.OPEN, true)
			.setValue(SlidingDoorBlock.PHASE, 1);
		BlockPos lower = new BlockPos(5, 1, 3);
		storage.setBlockState(lower, door);
		storage.setBlockState(lower.above(), door);
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(2, 1, 4));
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		helper.assertTrue(ServerShipAttachments.serverAttach(player, ship, new Vec3(2.5, 1.0, 3.5), -90.0F, 0.0F, Vec3.ZERO, true), "attache refusée");
		ThrownEnderpearl[] pearl = new ThrownEnderpearl[1];
		Vec3[] lastLocal = new Vec3[1];
		AABB room = new AABB(6.0, 1.0, 1.0, 10.0, 4.0, 6.0);
		helper.startSequence()
			.thenExecute(() -> {
				// Porte arrêtée à mi-course : ni ouverture ni fermeture pendant le test.
				for (BlockPos half : List.of(lower, lower.above())) {
					if (ship.blockEntityAt(half) instanceof SEBlockEntity entity) {
						entity.setEnabled(false);
					}
				}
			})
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(ship.getBlockState(lower).getValue(SlidingDoorBlock.PHASE) == 1, "cas mal construit : la porte a bougé");
				pearl[0] = throwPearl(helper, player, ship.getTransform().toWorld(new Vec3(10.0, 2.4, 3.5)));
				helper.onEachTick(() -> {
					if (!pearl[0].isRemoved()) {
						lastLocal[0] = ship.getTransform().toLocal(pearl[0].position());
					}
				});
			})
			.thenWaitUntil(() -> assertLanded(helper, pearl[0]))
			.thenExecuteAfter(1, () -> {
				try {
					helper.assertTrue(ship.getBlockState(lower).getValue(SlidingDoorBlock.PHASE) == 1, "cas mal construit : la porte a bougé");
					helper.assertTrue(room.contains(lastLocal[0]), "cas mal construit : la perle n'est pas passée par la porte, " + lastLocal[0]);
					AABB local = ship.getTransform().toLocalAabb(player.getBoundingBox());
					helper.assertTrue(!local.intersects(room.deflate(1.0e-3)), "lanceur entré dans la pièce fermée : " + describe(ship, player));
					helper.assertTrue(!ProjectileTests.touchesShipBlocks(ship, player.getBoundingBox()), "lanceur dans un bloc : " + describe(ship, player));
				} finally {
					ProjectileTests.remove(helper, player);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	// --- Cabine fermée par un autre vaisseau ou par le monde (contre-revue, K1) ----------------------------------------

	/**
	 * Boîte fermée de 7 dont la paroi ouest a une porte de 1 × 3 (x = 0, y de 1 à 3, z = 3) : l'unique ouverture de la cabine. Assez
	 * haute pour que la boîte réduite centrée sur un joueur debout au plancher, ou sur l'arrivée vanilla d'une perle qui touche une
	 * entité de la cabine, y passe.
	 */
	private static ShipBlockStorage cabinWithDoor() {
		ShipBlockStorage storage = ProjectileTests.hollowBox(CABIN);
		for (int y = 1; y <= 3; y++) {
			storage.setBlockState(new BlockPos(0, y, 3), Blocks.AIR.defaultBlockState());
		}
		return storage;
	}

	/** Origine (relative) de la cabine à porte des tests K1. */
	private static final BlockPos DOOR_CABIN = new BlockPos(4, 0, 4);

	/**
	 * Second vaisseau, une dalle d'armure de 1 × 5 × 3 posée contre la porte de la cabine (x local −1, y de 0 à 4, z de 2 à 4) : il
	 * ferme le couloir, comme une station contre laquelle un chasseur est amarré, sas ouvert.
	 */
	private static ShipEntity doorStopper(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(0, 4, 2), TopologyTests.armor());
		return TopologyTests.spawn(helper, storage, DOOR_CABIN.offset(-1, 0, 2));
	}

	/** Mur du monde (pierre) contre la porte de la cabine, en x local −1 : blocs posés, à retirer en fin de test. */
	private static List<BlockPos> worldWallAgainstDoor(GameTestHelper helper, ShipEntity cabin) {
		ShipTransform pose = cabin.getTransform();
		List<BlockPos> wall = new ArrayList<>();
		for (int y = 0; y <= 4; y++) {
			for (int z = 2; z <= 4; z++) {
				Vec3 center = pose.toWorld(new Vec3(-0.5, y + 0.5, z + 0.5));
				BlockPos pos = BlockPos.containing(center);
				helper.assertTrue(center.distanceTo(Vec3.atCenterOf(pos)) < 1.0e-6, "cas mal construit : cabine hors de la grille du monde, " + center);
				helper.getLevel().setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
				wall.add(pos);
			}
		}
		return wall;
	}

	/**
	 * Lanceur non attaché dans la cabine (pose serveur en retard, comme C1) ; la seule ouverture donne sur la coque d'un second
	 * vaisseau. Perle vers le plancher : la sortie par la porte touchait la coque de l'autre vaisseau, que seul le vaisseau de la
	 * cabine était balayé ; l'arrivée était jugée reliée à l'extérieur et le lanceur attaché dans la cabine.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 100)
	public void pearlFromCabinClosedByShipNeverLandsInside(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, cabinWithDoor(), DOOR_CABIN);
		ShipEntity stopper = doorStopper(helper);
		outsiderCase(helper, ship, new Vec3(2.0, 1.0, 3.5), ship.getTransform().toWorld(new Vec3(5.0, 1.0, 3.5)), true, null, stopper::discard);
	}

	/** Même cabine fermée par un second vaisseau, la perle touche une entité de la cabine (filet de sécurité). */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 100)
	public void pearlHittingEntityInCabinClosedByShipNeverLandsInside(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, cabinWithDoor(), DOOR_CABIN);
		ShipEntity stopper = doorStopper(helper);
		ArmorStand stand = target(helper, ship, new Vec3(4.5, 1.0, 3.5));
		outsiderCase(helper, ship, new Vec3(1.5, 1.0, 3.5), stand.getBoundingBox().getCenter(), true, stand, stopper::discard);
	}

	/**
	 * Lanceur non attaché dans la cabine, dont la seule ouverture donne sur un mur du monde : la sortie par la porte ne regardait pas
	 * les blocs du monde.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 100)
	public void pearlFromCabinClosedByWorldNeverLandsInside(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, cabinWithDoor(), DOOR_CABIN);
		List<BlockPos> wall = worldWallAgainstDoor(helper, ship);
		outsiderCase(helper, ship, new Vec3(2.0, 1.0, 3.5), ship.getTransform().toWorld(new Vec3(5.0, 1.0, 3.5)), true, null,
			() -> wall.forEach(pos -> helper.getLevel().setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState())));
	}

	/** Même cabine fermée par un mur du monde, la perle touche une entité de la cabine (filet de sécurité). */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 100)
	public void pearlHittingEntityInCabinClosedByWorldNeverLandsInside(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, cabinWithDoor(), DOOR_CABIN);
		List<BlockPos> wall = worldWallAgainstDoor(helper, ship);
		ArmorStand stand = target(helper, ship, new Vec3(4.5, 1.0, 3.5));
		outsiderCase(helper, ship, new Vec3(1.5, 1.0, 3.5), stand.getBoundingBox().getCenter(), true, stand,
			() -> wall.forEach(pos -> helper.getLevel().setBlockAndUpdate(pos, Blocks.AIR.defaultBlockState())));
	}

	/**
	 * Contre-cas de K1 : la porte de la cabine donne dans les bornes d'un second vaisseau, deux piliers de part et d'autre du couloir
	 * (x local −1, z = 0 et z = 6), mais le couloir est libre. La sortie traverse ces bornes sans toucher, les quitte et quitte la
	 * cabine : l'arrivée sur le plancher est acceptée. Lanceur sorti après le lancer, comme les cas K1 : seule la sortie relie la place.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 100)
	public void pearlFromCabinThroughFreeBoundsOfAnotherShipLands(GameTestHelper helper) {
		ShipEntity ship = TopologyTests.spawn(helper, cabinWithDoor(), DOOR_CABIN);
		ShipBlockStorage pillars = new ShipBlockStorage();
		TopologyTests.box(pillars, BlockPos.ZERO, new BlockPos(0, 4, 0), TopologyTests.armor());
		TopologyTests.box(pillars, new BlockPos(0, 0, 6), new BlockPos(0, 4, 6), TopologyTests.armor());
		ShipEntity other = TopologyTests.spawn(helper, pillars, DOOR_CABIN.offset(-1, 0, 0));
		ServerPlayer player = ProjectileTests.worldPlayer(helper, ship.getTransform().toWorld(new Vec3(2.0, 1.0, 3.5)), -90.0F, 0.0F);
		ThrownEnderpearl[] pearl = new ThrownEnderpearl[1];
		helper.startSequence()
			.thenExecute(() -> {
				helper.assertTrue(!ShipAttachable.isAttached(player), "cas mal construit : lanceur attaché");
				pearl[0] = throwPearl(helper, player, ship.getTransform().toWorld(new Vec3(5.0, 1.0, 3.5)));
				Vec3 out = ship.getTransform().toWorld(OUTSIDE_FEET);
				player.snapTo(out.x, out.y, out.z, -90.0F, 0.0F);
			})
			.thenWaitUntil(() -> assertLanded(helper, pearl[0]))
			.thenExecuteAfter(1, () -> {
				try {
					ShipAttachment attachment = ShipAttachable.of(player);
					helper.assertTrue(attachment != null && attachment.shipId == ship.getId(), "lanceur pas arrivé sur le plancher de la cabine : "
						+ describe(ship, player));
					helper.assertTrue(ProjectileTests.interior(CABIN).contains(attachment.feet), "arrivée hors de la cabine : pieds " + attachment.feet);
					helper.assertTrue(ShipLocalCollider.isFree(ship.getStorage(), AttachFrames.localBox(player, attachment.feet)),
						"lanceur dans un bloc : pieds " + attachment.feet);
				} finally {
					ProjectileTests.remove(helper, player);
					ship.discard();
					other.discard();
				}
			})
			.thenSucceed();
	}

	// --- Équipage seul « à bord » (troisième contre-revue, C-1 ; M-2) -----------------------------------------------------

	/** Propriétaire étranger : le lanceur n'est pas de l'équipage du vaisseau. */
	private static void ownedByOther(ShipEntity ship) {
		ship.setOwner(UUID.randomUUID(), "Proprio");
	}

	/**
	 * C-1 : un joueur ennemi, attaché honnêtement au pont d'un vaisseau X (y = 3), jette une perle par une aération à barreaux
	 * (paroi sud, x = 5) dans la pièce R sous le pont. L'écoutille de R (case du pont (5, 3, 3)) est fermée par la tête d'un piston
	 * de X (sous-grille, base en (6, 4, 3) tournée vers l'ouest, tête en (5, 4, 3)). Le couloir « à bord » passait par l'écoutille
	 * sans voir la tête : l'ennemi arrivait dans R. Il n'a aucun droit « à bord » sur un vaisseau dont il n'est pas l'équipage : la
	 * perle est jugée comme lancée du dehors, et R est fermée.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.ROOMY, maxTicks = 200)
	public void pearlByEnemyOnDeckNeverEntersRoomClosedByPistonHead(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 3, 0), new BlockPos(9, 3, 6), TopologyTests.armor());
		TopologyTests.box(storage, new BlockPos(3, 0, 1), new BlockPos(7, 0, 5), TopologyTests.armor());
		for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(3, 1, 1), new BlockPos(7, 2, 5))) {
			if (pos.getX() == 3 || pos.getX() == 7 || pos.getZ() == 1 || pos.getZ() == 5) {
				storage.setBlockState(pos, TopologyTests.armor());
			}
		}
		storage.setBlockState(new BlockPos(5, 1, 1), Blocks.IRON_BARS.defaultBlockState());
		storage.setBlockState(new BlockPos(5, 2, 1), Blocks.IRON_BARS.defaultBlockState());
		storage.setBlockState(new BlockPos(5, 3, 3), Blocks.AIR.defaultBlockState());
		BlockPos baseCell = new BlockPos(6, 4, 3);
		storage.setBlockState(baseCell, JointTests.base(ModBlocks.PISTON, Direction.WEST));
		storage.setBlockState(new BlockPos(6, 4, 4), ModBlocks.BATTERY.defaultBlockState());
		storage.setBlockState(new BlockPos(6, 4, 2), ModBlocks.SMALL_CARGO_CONTAINER.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(6, 1, 6));
		TopologyTests.hosted(helper, ship, new BlockPos(6, 4, 4), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		TopologyTests.hosted(helper, ship, new BlockPos(6, 4, 2), CargoContainerBlockEntity.class).setItem(0, new ItemStack(ModItems.STEEL_PLATE, 4));
		JointBaseBlockEntity base = TopologyTests.hosted(helper, ship, baseCell, JointBaseBlockEntity.class);
		ownedByOther(ship);
		ServerPlayer player = ProjectileTests.attachedPlayer(helper, ship, new Vec3(4.5, 4.0, 3.5), -90.0F);
		AABB room = new AABB(4.0, 1.0, 2.0, 7.0, 3.0, 5.0);
		ThrownEnderpearl[] pearl = new ThrownEnderpearl[1];
		Vec3[] lastLocal = new Vec3[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(JointTests.head(helper, base) != null, "tête du piston pas encore apparue"))
			.thenExecute(() -> {
				ShipEntity head = JointTests.requireHead(helper, base);
				JointTests.weldHead(head);
				Vec3 headCell = ship.getTransform().toLocal(head.getTransform().toWorld(new Vec3(0.5, 0.5, 0.5)));
				helper.assertTrue(headCell.distanceTo(new Vec3(5.5, 4.5, 3.5)) < 0.05, "cas mal construit : tête du piston en " + headCell);
				helper.assertTrue(!ShipOwnership.mayPilot(player, ship), "cas mal construit : le lanceur est de l'équipage");
				ShipTransform pose = ship.getTransform();
				ThrownEnderpearl thrown = new ThrownEnderpearl(helper.getLevel(), player, new ItemStack(Items.ENDER_PEARL));
				pearl[0] = thrown;
				helper.assertTrue(helper.getLevel().addFreshEntity(thrown), "ajout de la perle");
				// Lancée par lui, elle passe par l'aération (interstice x de 5,5625 à 6) et touche le plancher de R sous l'écoutille.
				thrown.setNoGravity(true);
				Vec3 vent = pose.toWorld(new Vec3(5.6, 1.9, 0.6));
				thrown.snapTo(vent.x, vent.y, vent.z, 0.0F, 0.0F);
				thrown.setDeltaMovement(pose.toWorldDir(new Vec3(0.0, -0.9, 2.9).normalize()));
				lastLocal[0] = pose.toLocal(thrown.position());
				helper.onEachTick(() -> {
					if (!pearl[0].isRemoved()) {
						lastLocal[0] = ship.getTransform().toLocal(pearl[0].position());
					}
				});
			})
			.thenWaitUntil(() -> assertLanded(helper, pearl[0]))
			.thenExecuteAfter(1, () -> {
				try {
					helper.assertTrue(room.contains(lastLocal[0]), "cas mal construit : la perle n'est pas entrée dans R, " + lastLocal[0]);
					ShipAttachment attachment = ShipAttachable.of(player);
					boolean attached = attachment != null && attachment.shipId == ship.getId();
					AABB local = attached ? AttachFrames.localBox(player, attachment.feet) : ship.getTransform().toLocalAabb(player.getBoundingBox());
					String where = attached ? "attache, pieds " + attachment.feet : describe(ship, player);
					helper.assertTrue(!local.intersects(room.deflate(1.0e-3)), "ennemi entré dans R par l'écoutille fermée : " + where);
					helper.assertTrue(ShipLocalCollider.isFree(ship.getStorage(), local), "lanceur dans un bloc : " + where);
				} finally {
					ProjectileTests.remove(helper, player);
					JointTests.discardHead(helper, base);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * C-1, contre-cas : le propriétaire, attaché dans une cabine fermée de son vaisseau, y arrive toujours (couloir « à bord »).
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 100)
	public void pearlFromCrewInClosedCabinOfOwnShipLands(GameTestHelper helper) {
		ShipEntity ship = ProjectileTests.hollowShip(helper, CABIN, new BlockPos(4, 0, 4));
		ServerPlayer player = ProjectileTests.attachedPlayer(helper, ship, new Vec3(2.0, 1.0, 3.5), -90.0F);
		ship.setOwner(player.getUUID(), player.getScoreboardName());
		Vec3 aim = ship.getTransform().toWorld(new Vec3(CABIN - 1.0, 2.4, 3.5));
		ThrownEnderpearl[] pearl = new ThrownEnderpearl[1];
		Vec3[] thrownFrom = new Vec3[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(ShipOwnership.mayPilot(player, ship), "cas mal construit : le propriétaire n'est pas de l'équipage");
				thrownFrom[0] = player.position();
				pearl[0] = throwPearl(helper, player, aim);
			})
			.thenWaitUntil(() -> assertLanded(helper, pearl[0]))
			.thenExecuteAfter(1, () -> {
				try {
					AABB local = ship.getTransform().toLocalAabb(player.getBoundingBox());
					helper.assertTrue(player.position().distanceTo(thrownFrom[0]) > 1.0, "le propriétaire n'a pas été téléporté : " + describe(ship, player));
					helper.assertTrue(ProjectileTests.interior(CABIN).contains(local.getCenter()), "arrivée hors de la cabine : " + local);
					helper.assertTrue(!ProjectileTests.touchesShipBlocks(ship, player.getBoundingBox()), "joueur dans un bloc : " + describe(ship, player));
				} finally {
					ProjectileTests.remove(helper, player);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/** C-1, contre-cas : un ennemi attaché au pont ouvert d'un vaisseau y arrive normalement (sortie vers le haut). */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 100)
	public void pearlByEnemyOnOpenDeckLands(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(6, 0, 6), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(4, 1, 4));
		ownedByOther(ship);
		ServerPlayer player = ProjectileTests.attachedPlayer(helper, ship, new Vec3(1.5, 1.0, 3.5), -90.0F);
		ThrownEnderpearl[] pearl = new ThrownEnderpearl[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(!ShipOwnership.mayPilot(player, ship), "cas mal construit : le lanceur est de l'équipage");
				pearl[0] = throwPearl(helper, player, ship.getTransform().toWorld(new Vec3(4.5, 1.0, 3.5)));
			})
			.thenWaitUntil(() -> assertLanded(helper, pearl[0]))
			.thenExecuteAfter(1, () -> {
				try {
					ShipAttachment attachment = ShipAttachable.of(player);
					helper.assertTrue(attachment != null && attachment.shipId == ship.getId(), "ennemi non attaché au pont : " + describe(ship, player));
					helper.assertTrue(Math.abs(attachment.feet.y - 1.0) < 0.05 && attachment.feet.x > 3.0, "arrivée ailleurs que sur le pont visé : "
						+ attachment.feet);
				} finally {
					ProjectileTests.remove(helper, player);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * M-2 : tunnel de 62 blocs (intérieur de 3 de large et 2 de haut, fermé à l'ouest, ouvert à l'est) sur un vaisseau tourné de
	 * 1e-7 rad autour de la verticale. La perle tombe sur le plancher près du fond ; la seule sortie, vers l'est, fait 60 blocs et
	 * dérive de 6e-6 bloc dans le monde. L'arrivée est acceptée, et sa sortie ne prend pas plus de cases qu'une sortie alignée : au
	 * plus {@value #LONG_EXIT_CELLS} pour l'arrivée entière. Zone de 72 blocs : le monde des tests n'est que de la roche hors des
	 * zones. Lot seul ({@code projectiles_pearl_cells}) : le compteur de cases est global.
	 */
	@GameTest(environment = ProjectileTests.PEARL_CELLS, structure = ProjectileTests.LONG, maxTicks = 100)
	public void pearlLongQuasiAlignedExitAccepted(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(TUNNEL - 1, 3, 4), TopologyTests.armor());
		for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(1, 1, 1), new BlockPos(TUNNEL - 1, 2, 3))) {
			storage.setBlockState(pos, Blocks.AIR.defaultBlockState());
		}
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(6, 1, 3));
		ship.teleportPose(ship.getTransform().position(), new Quaterniond().rotateY(1.0e-7));
		ServerPlayer player = ProjectileTests.worldPlayer(helper, ship.getTransform().toWorld(new Vec3(-2.5, 1.0, 2.5)), -90.0F, 0.0F);
		ThrownEnderpearl[] pearl = new ThrownEnderpearl[1];
		PearlLandings.LandingCost[] before = new PearlLandings.LandingCost[1];
		Vec3[] lastLocal = new Vec3[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				ShipTransform pose = ship.getTransform();
				ThrownEnderpearl thrown = new ThrownEnderpearl(helper.getLevel(), player, new ItemStack(Items.ENDER_PEARL));
				pearl[0] = thrown;
				helper.assertTrue(helper.getLevel().addFreshEntity(thrown), "ajout de la perle");
				Vec3 spot = pose.toWorld(new Vec3(2.5, 2.6, 2.5));
				thrown.snapTo(spot.x, spot.y, spot.z, 0.0F, 0.0F);
				thrown.setDeltaMovement(pose.toWorldDir(new Vec3(0.0, -1.0, 0.0)));
				before[0] = PearlLandings.landingCost();
				helper.onEachTick(() -> {
					if (!pearl[0].isRemoved()) {
						lastLocal[0] = ship.getTransform().toLocal(pearl[0].position());
					}
				});
			})
			.thenWaitUntil(() -> assertLanded(helper, pearl[0]))
			.thenExecuteAfter(1, () -> {
				try {
					PearlLandings.LandingCost after = PearlLandings.landingCost();
					long cells = after.cells() - before[0].cells();
					SpaceCraft.LOGGER.info("[ProjectilePerf] sortie de {} blocs, vaisseau tourné de 1e-7 rad : {} cases pour {} arrivée(s)", TUNNEL - 2,
						cells, after.landings() - before[0].landings());
					ShipAttachment attachment = ShipAttachable.of(player);
					helper.assertTrue(attachment != null && attachment.shipId == ship.getId(), "arrivée au fond du tunnel refusée : " + describe(ship, player)
						+ ", perle vue pour la dernière fois en " + lastLocal[0]);
					helper.assertTrue(Math.abs(attachment.feet.y - 1.0) < 0.05 && attachment.feet.x < 4.0, "arrivée ailleurs qu'au fond : pieds "
						+ attachment.feet);
					helper.assertTrue(after.landings() - before[0].landings() == 1, "cas mal construit : " + (after.landings() - before[0].landings())
						+ " arrivées jugées");
					helper.assertTrue(cells <= LONG_EXIT_CELLS, "sortie quasi alignée : " + cells + " cases (borne " + LONG_EXIT_CELLS + ")");
				} finally {
					ProjectileTests.remove(helper, player);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/** Longueur du tunnel de {@link #pearlLongQuasiAlignedExitAccepted} (x de 0 à 61). */
	private static final int TUNNEL = 62;
	/** Cases au plus pour l'arrivée au fond du tunnel : 1 890 mesurées d'une seule boîte du monde, 4 014 d'une boîte par bloc. */
	private static final long LONG_EXIT_CELLS = 2048L;

	// --- Passage « à bord » (contre-revue, I-a ; mineur 5) -------------------------------------------------------------

	/**
	 * Vaisseau couché à 90° de roulis (le haut du monde est l'axe local −X) : pont de x 4 à 9, pièce fermée de x 5 à 9 dont la paroi
	 * sud a un poteau de barreaux (x = 7, y = 2, z = 1). Un intrus attaché au pont, adossé à la paroi ouest W de la pièce (x = 5), lance
	 * une perle qui passe entre les barreaux et touche la paroi nord. Son point de départ, l'œil moins 0,1 bloc vers le bas du monde,
	 * est 0,1 bloc dans W : le passage « à bord » partait de là, ignorait W et menait dans la pièce. Il ne doit pas y arriver.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.ROOMY, maxTicks = 100)
	public void pearlFromRolledDeckNeverCrossesWallBehindThrower(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(4, 0, 0), new BlockPos(9, 0, 6), TopologyTests.armor());
		for (BlockPos pos : BlockPos.betweenClosed(new BlockPos(5, 1, 1), new BlockPos(9, 4, 5))) {
			if (pos.getX() == 5 || pos.getX() == 9 || pos.getZ() == 1 || pos.getZ() == 5 || pos.getY() == 4) {
				storage.setBlockState(pos, TopologyTests.armor());
			}
		}
		storage.setBlockState(new BlockPos(7, 2, 1), Blocks.IRON_BARS.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(12, 3, 12));
		ship.teleportPose(ship.getTransform().position(), new Quaterniond().rotateZ(-Math.PI / 2.0));
		ServerPlayer player = ProjectileTests.attachedPlayer(helper, ship, new Vec3(4.69, 1.0, 3.5), 90.0F);
		AABB room = new AABB(6.0, 1.0, 2.0, 9.0, 4.0, 5.0);
		ThrownEnderpearl[] pearl = new ThrownEnderpearl[1];
		Vec3[] lastLocal = new Vec3[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				ShipTransform pose = ship.getTransform();
				ThrownEnderpearl thrown = new ThrownEnderpearl(helper.getLevel(), player, new ItemStack(Items.ENDER_PEARL));
				pearl[0] = thrown;
				Vec3 from = pose.toLocal(thrown.position());
				// Boîte réduite de 0,6 centrée sur le départ : elle déborde dans W (x ≥ 5).
				helper.assertTrue(from.x + 0.3 > 5.0 + 0.05, "cas mal construit : départ (œil − 0,1 vers le bas du monde) trop loin de W, " + from);
				helper.assertTrue(helper.getLevel().addFreshEntity(thrown), "ajout de la perle");
				// Lancée par lui, elle file vers la fenêtre : on la pose devant les barreaux (interstice x de 7 à 7,4375).
				Vec3 window = pose.toWorld(new Vec3(7.1, 2.5, 0.4));
				thrown.snapTo(window.x, window.y, window.z, 0.0F, 0.0F);
				thrown.setDeltaMovement(pose.toWorldDir(new Vec3(0.0, 0.0, 1.5)));
				lastLocal[0] = pose.toLocal(thrown.position());
				helper.onEachTick(() -> {
					if (!pearl[0].isRemoved()) {
						lastLocal[0] = ship.getTransform().toLocal(pearl[0].position());
					}
				});
			})
			.thenWaitUntil(() -> assertLanded(helper, pearl[0]))
			.thenExecuteAfter(1, () -> {
				try {
					helper.assertTrue(room.contains(lastLocal[0]), "cas mal construit : la perle n'est pas passée entre les barreaux, " + lastLocal[0]);
					// Boîte locale de l'attache : la boîte du monde d'un joueur attaché suit le haut du monde (axe local −X) et traverse W
					// sans qu'il ait bougé.
					ShipAttachment attachment = ShipAttachable.of(player);
					boolean attached = attachment != null && attachment.shipId == ship.getId();
					AABB local = attached ? AttachFrames.localBox(player, attachment.feet) : ship.getTransform().toLocalAabb(player.getBoundingBox());
					String where = attached ? "attache, pieds " + attachment.feet : describe(ship, player);
					helper.assertTrue(!local.intersects(room.deflate(1.0e-3)), "lanceur entré dans la pièce fermée à travers W : " + where);
					helper.assertTrue(ShipLocalCollider.isFree(ship.getStorage(), local), "lanceur dans un bloc : " + where);
				} finally {
					ProjectileTests.remove(helper, player);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Joueur attaché dans la cabine fermée de 7, perle vieille de 150 ticks (lancée depuis longtemps : elle a pu tourner autour du
	 * vaisseau) : sa place au lancer n'a plus cours, l'arrivée dans la cabine fermée est refusée. Mineur 5 de la contre-revue.
	 */
	@GameTest(environment = ProjectileTests.ENV, structure = ProjectileTests.WIDE, maxTicks = 100)
	public void pearlOnBoardPassageExpiresWithAge(GameTestHelper helper) {
		ShipEntity ship = ProjectileTests.hollowShip(helper, CABIN, new BlockPos(4, 0, 4));
		ServerPlayer player = ProjectileTests.attachedPlayer(helper, ship, new Vec3(2.0, 1.0, 3.5), -90.0F);
		float health = player.getHealth();
		ThrownEnderpearl[] pearl = new ThrownEnderpearl[1];
		Vec3[] thrownFrom = new Vec3[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				thrownFrom[0] = player.position();
				pearl[0] = throwPearl(helper, player, ship.getTransform().toWorld(new Vec3(CABIN - 1.0, 2.4, 3.5)));
				pearl[0].tickCount = 150;
			})
			.thenWaitUntil(() -> assertLanded(helper, pearl[0]))
			.thenExecuteAfter(1, () -> {
				try {
					helper.assertTrue(player.position().distanceTo(thrownFrom[0]) < 0.1, "lanceur téléporté par une perle de 150 ticks : " + describe(ship, player));
					helper.assertTrue(player.getHealth() == health, "dégâts sans arrivée");
				} finally {
					ProjectileTests.remove(helper, player);
					ship.discard();
				}
			})
			.thenSucceed();
	}
}
