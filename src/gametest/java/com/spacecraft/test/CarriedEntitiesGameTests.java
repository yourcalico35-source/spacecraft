package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.core.TestHooks;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.CarriedAnchor;
import com.spacecraft.ship.attach.CarriedEntities;
import com.spacecraft.ship.attach.CarriedRules;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.orbit.ShipTransfer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.sheep.Sheep;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Entités embarquées (P8, lot D, P8_DESIGN §15) : objets et créatures posés sur un pont suivent le vaisseau qui accélère et
 * tourne ({@code T(pieds)} exact, aucune dérive locale), objet lâché à bord attaché à l'apparition avec une vitesse
 * relative, saut et recul d'une créature dans le repère du vaisseau, objet qui tombe du bord avec l'élan du point,
 * plafonds par vaisseau, rattachement après rechargement, transit orbital (et retour arrière), coût borné.
 *
 * <p>Environnement « gravité des vaisseaux coupée » : les vaisseaux flottent au-dessus de la structure ; les entités
 * gardent leur gravité (M3).
 */
public class CarriedEntitiesGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	private static final String CARRIED_PERF = "spacecraft-test:carried_perf";
	/** Pont posé en y = 2 (relatif) : dessus en y = 3 (monde), en y = 1 (local). */
	static final int DECK_Y = 2;
	private static final double LOCAL_DECK_TOP = 1.0;
	/**
	 * Hauteur (blocs) au-dessus de laquelle un vaisseau qui monte peut tourner sans toucher les murs de barrière de la zone
	 * de test (un pont de 7 × 7 qui tourne en balaie près de 10 de large).
	 */
	private static final double CLEAR_HEIGHT = 12.0;

	// --- Mise en place -------------------------------------------------------------------------

	/** Pont carré {@code size × size} d'armure légère, avec un muret de 2 blocs sur le pourtour si demandé. */
	static ShipEntity deck(GameTestHelper helper, int size, boolean walls) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int x = 0; x < size; x++) {
			for (int z = 0; z < size; z++) {
				storage.setBlockState(new BlockPos(x, 0, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				boolean rim = x == 0 || z == 0 || x == size - 1 || z == size - 1;
				if (walls && rim) {
					storage.setBlockState(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
					storage.setBlockState(new BlockPos(x, 2, z), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				}
			}
		}
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, helper.absolutePos(new BlockPos(0, DECK_Y, 0)));
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "ajout du vaisseau");
		return ship;
	}

	/** Objet d'une unité posé (relatif) en {@code pos}, sans vitesse. */
	static ItemEntity item(GameTestHelper helper, Vec3 pos) {
		return helper.spawnItem(Items.DIAMOND, pos);
	}

	/** Mouton sans IA de but (il tient debout, sa physique et ses contrôles tournent). */
	private static Sheep sheep(GameTestHelper helper, Vec3 pos) {
		return helper.spawnWithNoFreeWill(EntityTypes.SHEEP, pos);
	}

	private static ShipAttachment attachment(GameTestHelper helper, Entity entity) {
		ShipAttachment attachment = ShipAttachable.of(entity);
		helper.assertTrue(attachment != null && CarriedEntities.isCarried(entity), entity + " n'est pas embarqué");
		return attachment;
	}

	/** Écart entre la position monde de l'entité et {@code T(pieds)} (ancrage à l'œil d'une créature, aux pieds d'un objet). */
	private static double placementError(ShipEntity ship, Entity entity, ShipAttachment attachment) {
		Vec3 expected = AttachFrames.worldPosition(ship.getTransform(), attachment.feet, AttachFrames.anchorHeight(entity));
		return entity.position().distanceTo(expected);
	}

	/** Hauteur gagnée par le vaisseau depuis sa pose initiale. */
	private static double risen(GameTestHelper helper, ShipEntity ship) {
		return ship.getWorldBounds().minY - helper.absolutePos(new BlockPos(0, DECK_Y, 0)).getY();
	}

	/** Rotation lancée une fois le vaisseau au-dessus des murs de la zone de test (appelé à chaque tick). */
	private static void spinWhenClear(GameTestHelper helper, ShipEntity ship, double omega) {
		if (ship.getAngularVelocity().lengthSquared() == 0.0 && risen(helper, ship) > CLEAR_HEIGHT) {
			ship.setAngularVelocity(new Vector3d(0.0, omega, 0.0));
		}
	}

	private static float localYaw(ShipTransform pose, float worldYaw) {
		return AttachFrames.yawOf(pose.toLocalDir(AttachFrames.viewVector(worldYaw, 0.0F)));
	}

	// --- Suivre le vaisseau ------------------------------------------------------------------------

	/**
	 * Objet posé sur le pont (lâché de 0,5 bloc : attache au contact) ; le vaisseau accélère jusqu'à 50 m/s vers le haut
	 * et tourne à 0,5 rad/s dès qu'il a dépassé les murs de la zone de test, 400 ticks : à chaque fin de tick, position
	 * monde = {@code T(pieds)} à 1e-9 près, dérive locale < 0,01, toujours au sol.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 520)
	public void itemOnDeckFollows(GameTestHelper helper) {
		ShipEntity ship = deck(helper, 5, false);
		ItemEntity item = item(helper, new Vec3(2.5, DECK_Y + 1.5, 2.5));
		Vec3[] start = new Vec3[1];
		int[] tick = {0};
		double[] worst = new double[2];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(CarriedEntities.isCarried(item) && ShipAttachable.of(item).onGround, "objet pas encore posé"))
			.thenExecute(() -> {
				start[0] = attachment(helper, item).feet;
				helper.assertTrue(Math.abs(start[0].y - LOCAL_DECK_TOP) < 1.0e-9, "posé sur le pont : " + start[0]);
				helper.onEachTick(() -> {
					if (tick[0] > 400 || ship.isRemoved()) {
						return;
					}
					// Accélération (1 m/s par tick), puis 50 m/s ; rotation une fois au-dessus des murs.
					ship.setVelocity(new Vector3d(0.0, Math.min(50.0, tick[0] + 1.0), 0.0));
					spinWhenClear(helper, ship, 0.5);
					ShipAttachment attachment = attachment(helper, item);
					double error = placementError(ship, item, attachment);
					double drift = attachment.feet.distanceTo(start[0]);
					worst[0] = Math.max(worst[0], error);
					worst[1] = Math.max(worst[1], drift);
					helper.assertTrue(error < 1.0e-9, String.format(Locale.ROOT, "tick %d : objet à %.3e de T(pieds)", tick[0], error));
					helper.assertTrue(drift < 0.01, String.format(Locale.ROOT, "tick %d : dérive locale %.4f", tick[0], drift));
					helper.assertTrue(attachment.onGround && item.onGround(), "tick " + tick[0] + " : objet en l'air");
					tick[0]++;
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(tick[0] > 400, "400 ticks"))
			.thenExecute(() -> {
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[CarriedTest] objet sur le pont : écart %.2e, dérive %.2e sur %d ticks, vaisseau à y = %.0f",
					worst[0], worst[1], tick[0], ship.getY()));
				helper.assertTrue(risen(helper, ship) > 800.0, "le vaisseau a bien filé : " + ship.getY());
				helper.assertTrue(ship.getAngularVelocity().length() > 0.49, "le vaisseau tourne : " + ship.getAngularVelocity());
				item.discard();
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Mouton posé sur le pont (attache au contact), vaisseau qui accélère jusqu'à 20 m/s et tourne à 0,5 rad/s une fois
	 * au-dessus des murs, 200 ticks : position monde = {@code T(pieds + œil) − œil} à 1e-9 près, dérive locale < 0,01,
	 * lacet local constant (le regard tourne avec le vaisseau).
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 320)
	public void sheepOnDeckFollows(GameTestHelper helper) {
		ShipEntity ship = deck(helper, 7, true);
		Sheep sheep = sheep(helper, new Vec3(3.5, DECK_Y + 1.3, 3.5));
		Vec3[] start = new Vec3[1];
		float[] yaw0 = new float[1];
		int[] tick = {0};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(CarriedEntities.isCarried(sheep) && ShipAttachable.of(sheep).onGround, "mouton pas encore posé"))
			.thenExecuteAfter(5, () -> {
				start[0] = attachment(helper, sheep).feet;
				yaw0[0] = localYaw(ship.getTransform(), sheep.getYRot());
				helper.assertTrue(Math.abs(start[0].y - LOCAL_DECK_TOP) < 1.0e-9, "posé sur le pont : " + start[0]);
				helper.onEachTick(() -> {
					if (tick[0] > 200 || ship.isRemoved()) {
						return;
					}
					ship.setVelocity(new Vector3d(0.0, Math.min(20.0, (tick[0] + 1) * 0.5), 0.0));
					spinWhenClear(helper, ship, 0.5);
					ShipAttachment attachment = attachment(helper, sheep);
					double error = placementError(ship, sheep, attachment);
					double drift = attachment.feet.distanceTo(start[0]);
					float yawDrift = Mth.wrapDegrees(localYaw(ship.getTransform(), sheep.getYRot()) - yaw0[0]);
					helper.assertTrue(error < 1.0e-9, String.format(Locale.ROOT, "tick %d : mouton à %.3e de T(pieds)", tick[0], error));
					helper.assertTrue(drift < 0.01, String.format(Locale.ROOT, "tick %d : dérive locale %.4f", tick[0], drift));
					helper.assertTrue(Math.abs(yawDrift) < 1.0F, "tick " + tick[0] + " : le regard n'a pas tourné avec le vaisseau (" + yawDrift + "°)");
					helper.assertTrue(attachment.onGround && sheep.onGround(), "tick " + tick[0] + " : mouton en l'air");
					tick[0]++;
				});
			})
			.thenWaitUntil(() -> helper.assertTrue(tick[0] > 200, "200 ticks"))
			.thenExecute(() -> {
				helper.assertTrue(sheep.isAlive() && sheep.getHealth() == sheep.getMaxHealth(), "mouton blessé : " + sheep.getHealth());
				helper.assertTrue(ship.getAngularVelocity().length() > 0.49, "le vaisseau tourne : " + ship.getAngularVelocity());
				sheep.discard();
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Objet lâché à bord d'un vaisseau qui monte à 20 m/s (apparition dans ses limites) : attaché aussitôt, sa vitesse
	 * prise comme relative ({@code v_l = Rᵀ·v}) ; il retombe sur le pont et y reste, sans être laissé en arrière.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 120)
	public void droppedItemAboardAttaches(GameTestHelper helper) {
		ShipEntity ship = deck(helper, 5, true);
		ship.setVelocity(new Vector3d(0.0, 20.0, 0.0));
		ItemEntity[] dropped = new ItemEntity[1];
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				// Comme un joueur attaché qui lâche un objet : au-dessus du pont, élan relatif vers +X et vers le haut.
				Vec3 at = ship.getTransform().toWorld(new Vec3(1.5, LOCAL_DECK_TOP + 0.8, 2.5));
				ItemEntity item = new ItemEntity(helper.getLevel(), at.x, at.y, at.z, new ItemStack(Items.EMERALD));
				item.setDeltaMovement(0.1, 0.2, 0.0);
				helper.getLevel().addFreshEntity(item);
				dropped[0] = item;
				ShipAttachment attachment = attachment(helper, item);
				Vec3 expected = ship.getTransform().toLocalDir(new Vec3(0.1, 0.2, 0.0));
				helper.assertTrue(attachment.velocity.distanceTo(expected) < 1.0e-9, "vitesse locale à l'apparition : " + attachment.velocity
					+ " au lieu de " + expected);
			})
			.thenExecuteAfter(40, () -> {
				ItemEntity item = dropped[0];
				ShipAttachment attachment = attachment(helper, item);
				helper.assertTrue(attachment.onGround && Math.abs(attachment.feet.y - LOCAL_DECK_TOP) < 1.0e-9, "objet sur le pont : " + attachment.feet);
				helper.assertTrue(attachment.feet.x > 1.6 && attachment.feet.x < 4.0, "élan relatif conservé vers +X : " + attachment.feet);
				helper.assertTrue(placementError(ship, item, attachment) < 1.0e-9, "objet placé à T(pieds)");
				item.discard();
				ship.discard();
			})
			.thenSucceed();
	}

	// --- Créatures : saut et recul ------------------------------------------------------------------

	/**
	 * Un mouton embarqué sur un vaisseau qui monte et tourne saute (contrôle de saut de l'IA, C4b) : sommet local 1,2522
	 * comme un joueur, retombé sur le pont.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 200)
	public void mobJumpsAboard(GameTestHelper helper) {
		ShipEntity ship = deck(helper, 7, true);
		Sheep sheep = sheep(helper, new Vec3(3.5, DECK_Y + 1.3, 3.5));
		double[] apex = {0.0};
		boolean[] jumped = {false};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(CarriedEntities.isCarried(sheep) && ShipAttachable.of(sheep).onGround, "mouton pas encore posé"))
			.thenExecute(() -> ship.setVelocity(new Vector3d(0.0, 10.0, 0.0)))
			.thenWaitUntil(() -> helper.assertTrue(risen(helper, ship) > CLEAR_HEIGHT, "vaisseau pas encore au-dessus des murs"))
			.thenExecute(() -> ship.setAngularVelocity(new Vector3d(0.0, 0.3, 0.0)))
			.thenExecuteAfter(5, () -> {
				sheep.getJumpControl().jump();
				helper.onEachTick(() -> {
					ShipAttachment attachment = ShipAttachable.of(sheep);
					if (attachment != null && !ship.isRemoved()) {
						apex[0] = Math.max(apex[0], attachment.feet.y - LOCAL_DECK_TOP);
						jumped[0] |= !attachment.onGround;
					}
				});
			})
			.thenExecuteAfter(40, () -> {
				ShipAttachment attachment = attachment(helper, sheep);
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[CarriedTest] saut d'un mouton embarqué : sommet local %.4f", apex[0]));
				helper.assertTrue(jumped[0], "le mouton n'a pas sauté");
				helper.assertTrue(Math.abs(apex[0] - 1.2522) < 0.01, "sommet du saut : " + apex[0] + " (attendu 1,2522)");
				helper.assertTrue(attachment.onGround && Math.abs(attachment.feet.y - LOCAL_DECK_TOP) < 1.0e-9, "retombé sur le pont : " + attachment.feet);
				helper.assertTrue(placementError(ship, sheep, attachment) < 1.0e-9, "mouton placé à T(pieds)");
				sheep.discard();
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Recul d'un mouton frappé à bord d'un vaisseau qui monte et tourne : l'impulsion (relative, axes monde) entre dans la
	 * vitesse locale ; il recule dans le repère du vaisseau, dans la direction du coup, retombe sur le pont et reste
	 * embarqué (pas laissé en arrière).
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 200)
	public void mobKnockbackAboard(GameTestHelper helper) {
		ShipEntity ship = deck(helper, 7, true);
		Sheep sheep = sheep(helper, new Vec3(4.5, DECK_Y + 1.3, 3.5));
		Vec3[] before = new Vec3[1];
		Vec3[] direction = new Vec3[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(CarriedEntities.isCarried(sheep) && ShipAttachable.of(sheep).onGround, "mouton pas encore posé"))
			.thenExecute(() -> ship.setVelocity(new Vector3d(0.0, 10.0, 0.0)))
			.thenWaitUntil(() -> helper.assertTrue(risen(helper, ship) > CLEAR_HEIGHT, "vaisseau pas encore au-dessus des murs"))
			.thenExecute(() -> ship.setAngularVelocity(new Vector3d(0.0, 0.3, 0.0)))
			.thenExecuteAfter(10, () -> {
				before[0] = attachment(helper, sheep).feet;
				// Coup venant de +X monde : recul vers −X monde, donc vers Rᵀ·(−X) dans le repère du vaisseau.
				direction[0] = ship.getTransform().toLocalDir(new Vec3(-1.0, 0.0, 0.0));
				// 26.2 : le recul porte sa source et ses dégâts (sans effet sur le mouvement) ; source générique, sans dégât.
				sheep.knockback(0.4, 1.0, 0.0, helper.getLevel().damageSources().generic(), 0.0F);
			})
			.thenExecuteAfter(30, () -> {
				ShipAttachment attachment = attachment(helper, sheep);
				Vec3 moved = attachment.feet.subtract(before[0]);
				double along = moved.x * direction[0].x + moved.z * direction[0].z;
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[CarriedTest] recul à bord : %.3f bloc dans la direction du coup (déplacement %s)",
					along, moved));
				helper.assertTrue(along > 0.8, "recul trop faible ou dans la mauvaise direction : " + moved + ", direction " + direction[0]);
				helper.assertTrue(attachment.onGround && Math.abs(attachment.feet.y - LOCAL_DECK_TOP) < 1.0e-9, "retombé sur le pont : " + attachment.feet);
				helper.assertTrue(placementError(ship, sheep, attachment) < 1.0e-9, "mouton placé à T(pieds)");
				sheep.discard();
				ship.discard();
			})
			.thenSucceed();
	}

	// --- Détachement ------------------------------------------------------------------------------

	/**
	 * Objet poussé (impulsion) vers le bord d'un pont sans muret, vaisseau qui monte à 20 m/s : il glisse, tombe du bord,
	 * se détache ; sa vitesse monde est alors celle du point du vaisseau plus sa vitesse locale (il monte encore).
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 160)
	public void itemFallsOffEdgeDetaches(GameTestHelper helper) {
		ShipEntity ship = deck(helper, 3, false);
		ItemEntity item = item(helper, new Vec3(1.5, DECK_Y + 1.3, 1.5));
		Vec3[] lastLocal = new Vec3[1];
		Vec3[] atDetach = new Vec3[2];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(CarriedEntities.isCarried(item) && ShipAttachable.of(item).onGround, "objet pas encore posé"))
			.thenExecute(() -> {
				ship.setVelocity(new Vector3d(0.0, 20.0, 0.0));
				helper.onEachTick(() -> {
					if (atDetach[0] != null || item.isRemoved()) {
						return;
					}
					ShipAttachment attachment = ShipAttachable.of(item);
					if (attachment != null && CarriedEntities.isCarried(item)) {
						lastLocal[0] = attachment.velocity;
					} else {
						atDetach[0] = item.getDeltaMovement();
						atDetach[1] = AttachFrames.pointVelocityPerTick(ship, ship.getTransform(), item.position()).add(ship.getTransform().toWorldDir(lastLocal[0]));
					}
				});
			})
			.thenExecuteAfter(3, () -> {
				// Poussée vers +X (relative) : une impulsion reçue, comme une explosion.
				item.setDeltaMovement(item.getDeltaMovement().add(0.8, 0.0, 0.0));
			})
			.thenWaitUntil(() -> helper.assertTrue(atDetach[0] != null, "objet toujours embarqué"))
			.thenExecute(() -> {
				SpaceCraft.LOGGER.info("[CarriedTest] objet tombé du bord : vitesse monde {} (attendue ≈ {}), raison {}", atDetach[0], atDetach[1],
					CarriedEntities.lastDetachReason);
				helper.assertTrue(atDetach[0].distanceTo(atDetach[1]) < 0.1, "vitesse au détachement " + atDetach[0] + " au lieu de ≈ " + atDetach[1]);
				helper.assertTrue(atDetach[0].y > 0.5, "élan du vaisseau perdu (1 bloc/tick vers le haut) : " + atDetach[0]);
				helper.assertTrue(atDetach[0].x > 0.03, "élan de la glissade perdu (+X) : " + atDetach[0]);
				helper.assertTrue(item.getAttached(ModAttachments.SHIP_CARRIED) == null, "ancre non retirée");
				item.discard();
				ship.discard();
			})
			.thenSucceed();
	}

	/** Plafonds : 70 objets lâchés sur un pont (64 embarqués), 17 moutons (16 embarqués) ; les autres restent libres. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 120)
	public void capRespected(GameTestHelper helper) {
		ShipEntity ship = deck(helper, 7, true);
		List<ItemEntity> items = new ArrayList<>();
		List<Sheep> sheep = new ArrayList<>();
		for (int i = 0; i < 70; i++) {
			// Épées (piles d'une unité : jamais fusionnées), posées sur le pont, à l'intérieur du muret.
			items.add(helper.spawnItem(Items.DIAMOND_SWORD, new Vec3(1.5 + i % 5, DECK_Y + 1.0, 1.5 + (i / 5) % 5)));
		}
		for (int i = 0; i < 17; i++) {
			sheep.add(sheep(helper, new Vec3(1.5 + i % 5, DECK_Y + 1.2, 1.5 + (i / 5) % 4)));
		}
		helper.startSequence()
			.thenExecuteAfter(30, () -> {
				long carriedItems = items.stream().filter(CarriedEntities::isCarried).count();
				long carriedSheep = sheep.stream().filter(CarriedEntities::isCarried).count();
				helper.assertValueEqual(CarriedEntities.count(ship, CarriedRules.Kind.ITEM), ShipSettings.carriedItemsPerShip, "objets embarqués (compteur)");
				helper.assertValueEqual((int) carriedItems, ShipSettings.carriedItemsPerShip, "objets embarqués");
				helper.assertValueEqual(CarriedEntities.count(ship, CarriedRules.Kind.MOB), ShipSettings.carriedMobsPerShip, "moutons embarqués (compteur)");
				helper.assertValueEqual((int) carriedSheep, ShipSettings.carriedMobsPerShip, "moutons embarqués");
				items.forEach(Entity::discard);
				sheep.forEach(Entity::discard);
			})
			.thenExecuteAfter(1, () -> {
				helper.assertValueEqual(CarriedEntities.count(ship, CarriedRules.Kind.ITEM), 0, "compteur d'objets après leur retrait");
				helper.assertValueEqual(CarriedEntities.count(ship, CarriedRules.Kind.MOB), 0, "compteur de moutons après leur retrait");
				ship.discard();
			})
			.thenSucceed();
	}

	// --- Persistance ----------------------------------------------------------------------------------

	/**
	 * Rechargement (copie par le NBT, comme un chunk relu) : l'objet attend son vaisseau, figé sur place (aucune chute
	 * pendant 10 ticks alors que rien ne le porte) ; le vaisseau revient (même UUID) : l'objet est rattaché aux mêmes pieds.
	 * Puis l'objet seul est relu alors que son vaisseau est chargé : rattaché au tick suivant.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 120)
	public void carriedItemSurvivesReload(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ShipEntity ship = deck(helper, 5, false);
		ItemEntity item = item(helper, new Vec3(2.5, DECK_Y + 1.5, 1.5));
		Vec3[] feet = new Vec3[1];
		ItemEntity[] copy = new ItemEntity[2];
		ShipEntity[] shipCopy = new ShipEntity[1];
		Vec3[] frozenAt = new Vec3[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(CarriedEntities.isCarried(item) && ShipAttachable.of(item).onGround, "objet pas encore posé"))
			.thenExecute(() -> {
				feet[0] = attachment(helper, item).feet;
				CarriedAnchor anchor = item.getAttached(ModAttachments.SHIP_CARRIED);
				helper.assertTrue(anchor != null && anchor.ship().equals(ship.getUUID()) && anchor.feet().equals(feet[0]), "ancre persistante : " + anchor);
				// « Sauvegarde » de l'objet et du vaisseau, puis déchargement (retrait des deux).
				copy[0] = new ItemEntity(EntityTypes.ITEM, level);
				copy[0].restoreFrom(item);
				copy[0].setUUID(UUID.randomUUID());
				shipCopy[0] = new ShipEntity(ModEntities.SHIP, level);
				shipCopy[0].restoreFrom(ship);
				item.discard();
				ship.discard();
			})
			.thenExecuteAfter(1, () -> {
				// L'objet revient d'abord : son vaisseau n'est pas là, il l'attend figé.
				helper.assertTrue(level.addFreshEntity(copy[0]), "ajout de l'objet relu");
				helper.assertTrue(CarriedEntities.isWaitingForShip(copy[0]), "l'objet relu doit attendre son vaisseau");
				frozenAt[0] = copy[0].position();
			})
			.thenExecuteAfter(10, () -> {
				helper.assertTrue(CarriedEntities.isWaitingForShip(copy[0]), "toujours en attente");
				helper.assertTrue(copy[0].position().distanceTo(frozenAt[0]) < 1.0e-9, "objet en attente déplacé : " + frozenAt[0] + " → " + copy[0].position());
				helper.assertTrue(level.addFreshEntity(shipCopy[0]), "ajout du vaisseau relu");
			})
			.thenExecuteAfter(1, () -> {
				ShipAttachment attachment = attachment(helper, copy[0]);
				helper.assertTrue(attachment.shipId == shipCopy[0].getId(), "rattaché au vaisseau relu");
				helper.assertTrue(attachment.feet.distanceTo(feet[0]) < 1.0e-9, "mêmes pieds : " + attachment.feet + " au lieu de " + feet[0]);
				helper.assertTrue(placementError(shipCopy[0], copy[0], attachment) < 1.0e-9, "objet placé à T(pieds)");
				// Objet seul relu, vaisseau chargé : rattaché à la fin du tick.
				copy[1] = new ItemEntity(EntityTypes.ITEM, level);
				copy[1].restoreFrom(copy[0]);
				copy[1].setUUID(UUID.randomUUID());
				copy[0].discard();
				helper.assertTrue(level.addFreshEntity(copy[1]), "ajout de la seconde copie");
			})
			.thenExecuteAfter(1, () -> {
				ShipAttachment attachment = attachment(helper, copy[1]);
				helper.assertTrue(attachment.feet.distanceTo(feet[0]) < 1.0e-9, "mêmes pieds après la seconde relecture : " + attachment.feet);
				copy[1].discard();
				shipCopy[0].discard();
			})
			.thenSucceed();
	}

	/** Ancre vers un vaisseau inconnu : l'objet attend, figé, puis est libéré après le délai (ancre retirée), et tombe. */
	@GameTest(environment = NO_GRAVITY, maxTicks = 300)
	public void carriedItemWithoutItsShipIsReleased(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Vec3 at = helper.absoluteVec(new Vec3(2.5, 4.0, 2.5));
		ItemEntity item = new ItemEntity(level, at.x, at.y, at.z, new ItemStack(Items.DIAMOND));
		item.setDeltaMovement(Vec3.ZERO);
		item.setAttached(ModAttachments.SHIP_CARRIED, new CarriedAnchor(UUID.randomUUID(), new Vec3(1.0, 1.0, 1.0), 0.0F));
		helper.assertTrue(level.addFreshEntity(item), "ajout de l'objet");
		helper.assertTrue(CarriedEntities.isWaitingForShip(item), "l'objet doit attendre son vaisseau");
		helper.startSequence()
			.thenExecuteAfter(100, () -> {
				helper.assertTrue(CarriedEntities.isWaitingForShip(item) && item.position().distanceTo(at) < 1.0e-9, "en attente, figé : " + item.position());
			})
			.thenWaitUntil(() -> helper.assertTrue(!CarriedEntities.isWaitingForShip(item), "toujours en attente"))
			.thenExecute(() -> {
				helper.assertTrue(!ShipAttachable.isAttached(item) && item.getAttached(ModAttachments.SHIP_CARRIED) == null, "ancre non retirée");
			})
			.thenWaitUntil(() -> helper.assertTrue(item.getY() < at.y - 1.0, "l'objet libéré doit tomber : " + item.getY()))
			.thenExecute(item::discard)
			.thenSucceed();
	}

	// --- Transit orbital ---------------------------------------------------------------------------------

	/**
	 * Transit d'un vaisseau portant un objet et un mouton : échec simulé (rattachés à l'ancien vaisseau, mêmes pieds), puis
	 * passage réel vers le Nether : les nouvelles instances sont embarquées sur le nouveau vaisseau, aux mêmes pieds,
	 * placées à {@code T'(pieds)}.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 3000)
	public void carriedEntitiesFollowOrbitTransit(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		ShipEntity ship = deck(helper, 7, true);
		ItemEntity item = item(helper, new Vec3(2.5, DECK_Y + 1.5, 2.5));
		Sheep sheep = sheep(helper, new Vec3(4.5, DECK_Y + 1.3, 4.5));
		Vec3 destination = new Vec3(ship.getX(), 200.0, ship.getZ());
		Vec3[] feet = new Vec3[2];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(CarriedEntities.isCarried(item) && CarriedEntities.isCarried(sheep)
				&& ShipAttachable.of(item).onGround && ShipAttachable.of(sheep).onGround, "objet et mouton pas encore posés"))
			.thenExecute(() -> OrbitGameTests.forceNether(nether, destination, true))
			.thenWaitUntil(() -> helper.assertTrue(OrbitGameTests.netherReady(nether, destination), "chunks du Nether pas encore générés"))
			.thenExecute(() -> {
				feet[0] = attachment(helper, item).feet;
				feet[1] = attachment(helper, sheep).feet;
				TestHooks.failNextTransfer();
				helper.assertTrue(ShipTransfer.transfer(ship, nether, destination, null) == null, "le transfert aurait dû échouer");
				helper.assertTrue(attachment(helper, item).feet.equals(feet[0]) && attachment(helper, sheep).feet.equals(feet[1]),
					"retour arrière : embarqués aux mêmes pieds");
				helper.assertTrue(ShipAttachable.of(item).shipId == ship.getId(), "retour arrière : même vaisseau");
			})
			.thenExecute(() -> {
				ShipEntity moved = ShipTransfer.transfer(ship, nether, destination, null);
				helper.assertTrue(moved != null && moved.level() == nether, "transfert refusé");
				helper.assertTrue(item.isRemoved() && sheep.isRemoved(), "les anciennes instances doivent être retirées");
				List<Entity> aboard = CarriedEntities.carriedBy(moved);
				ItemEntity newItem = aboard.stream().filter(e -> e instanceof ItemEntity).map(ItemEntity.class::cast).findFirst().orElse(null);
				Sheep newSheep = aboard.stream().filter(e -> e instanceof Sheep).map(Sheep.class::cast).findFirst().orElse(null);
				helper.assertTrue(newItem != null && newSheep != null, "objet et mouton absents du nouveau vaisseau : " + aboard);
				helper.assertTrue(newItem.level() == nether && newSheep.level() == nether, "nouvelles instances dans le Nether");
				helper.assertTrue(newItem.getItem().is(Items.DIAMOND), "même objet");
				helper.assertTrue(ShipAttachable.of(newItem).feet.distanceTo(feet[0]) < 1.0e-9, "mêmes pieds (objet)");
				helper.assertTrue(ShipAttachable.of(newSheep).feet.distanceTo(feet[1]) < 1.0e-9, "mêmes pieds (mouton)");
				helper.assertTrue(placementError(moved, newItem, ShipAttachable.of(newItem)) < 1.0e-9, "objet placé à T'(pieds)");
				helper.assertTrue(placementError(moved, newSheep, ShipAttachable.of(newSheep)) < 1.0e-9, "mouton placé à T'(pieds)");
				CarriedAnchor anchor = newItem.getAttached(ModAttachments.SHIP_CARRIED);
				helper.assertTrue(anchor != null && anchor.ship().equals(moved.getUUID()), "ancre reposée à l'arrivée : " + anchor);
				newItem.discard();
				newSheep.discard();
				moved.discard();
				OrbitGameTests.forceNether(nether, destination, false);
			})
			.thenSucceed();
	}

	// --- Coût (P8_DESIGN §16) ----------------------------------------------------------------------------

	/**
	 * 64 objets et 16 moutons embarqués sur un vaisseau qui monte à 10 m/s en tournant à 0,5 rad/s : coût moyen par tick
	 * (fin de tick et pas locaux des créatures) sur 100 ticks après une chauffe, journalisé {@code [ShipPerf]} (cible 0,3 ms) ; le test
	 * échoue au-delà de trois fois la cible. Lot isolé ({@code carried_perf}).
	 */
	@GameTest(environment = CARRIED_PERF, skyAccess = true, maxTicks = 400)
	public void carriedCost(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		ShipEntity ship = deck(helper, 7, true);
		List<Entity> entities = new ArrayList<>();
		for (int i = 0; i < 64; i++) {
			entities.add(helper.spawnItem(Items.DIAMOND_SWORD, new Vec3(1.5 + i % 5, DECK_Y + 1.0, 1.5 + (i / 5) % 5)));
		}
		for (int i = 0; i < 16; i++) {
			entities.add(sheep(helper, new Vec3(1.5 + i % 4 * 1.2, DECK_Y + 1.2, 1.5 + (i / 4) * 1.2)));
		}
		long[] total = {0L, 0L};
		int[] measured = {0};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(entities.stream().allMatch(CarriedEntities::isCarried), "entités pas encore toutes embarquées"))
			.thenExecute(() -> ship.setVelocity(new Vector3d(0.0, 10.0, 0.0)))
			.thenWaitUntil(() -> helper.assertTrue(risen(helper, ship) > CLEAR_HEIGHT, "vaisseau pas encore au-dessus des murs"))
			.thenExecute(() -> ship.setAngularVelocity(new Vector3d(0.0, 0.5, 0.0)))
			// Chauffe (compilation à la volée), puis 100 ticks mesurés.
			.thenExecuteAfter(60, () -> helper.onEachTick(() -> {
				if (measured[0] < 100) {
					total[0] += CarriedEntities.lastTickNanos(level);
					total[1] += CarriedEntities.lastTravelNanos(level);
					measured[0]++;
				}
			}))
			.thenWaitUntil(() -> helper.assertTrue(measured[0] >= 100, "mesure en cours"))
			.thenExecute(() -> {
				double ms = total[0] / 1.0e6 / measured[0];
				double travelMs = total[1] / 1.0e6 / measured[0];
				long carried = entities.stream().filter(CarriedEntities::isCarried).count();
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipPerf] entités embarquées : %d (64 objets, 16 moutons), %.3f ms/tick (cible 0,3), "
					+ "dont pas locaux des moutons %.3f ms", carried, ms, travelMs));
				helper.assertValueEqual((int) carried, 80, "entités restées embarquées");
				helper.assertTrue(ms < 0.9, "coût des entités embarquées : " + ms + " ms/tick");
				entities.forEach(Entity::discard);
				ship.discard();
			})
			.thenSucceed();
	}
}
