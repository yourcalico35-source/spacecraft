package com.spacecraft.ship.attach;

import com.spacecraft.SpaceCraft;
import com.spacecraft.core.TestHooks;
import com.spacecraft.network.payload.EntityShipAttachPayload;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.orbit.ShipTransfer;
import it.unimi.dsi.fastutil.ints.Int2IntOpenHashMap;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.EntityTrackingEvents;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Entités embarquées (P8, lot D, P8_DESIGN §7) : objets au sol et créatures posés sur le pont d'un vaisseau le suivent,
 * en translation comme en rotation, à travers une sauvegarde et un transit orbital. Généralisation de l'attache des
 * joueurs (P3, {@link ShipAttachment} porté par l'entité), mais <b>le serveur fait foi</b> : il simule l'entité dans le
 * repère local et la place dans le monde ; les clients la placent avec leur pose du vaisseau ({@code RemoteAttachments}).
 *
 * <p>Cycle d'un tick serveur :
 * <ol>
 *   <li>tick des entités : une créature embarquée fait son pas local à la place de {@code LivingEntity#travel} (mixin
 *       C4a, {@link #travelMob}) ; le monde ne déplace plus une entité embarquée ({@code Entity#move} annulé, C1d) ; un
 *       contact par le dessus d'une entité non attachée avec un vaisseau est noté (collisions M1,
 *       {@link AttachmentHooks#serverContact}) ;</li>
 *   <li>fin de tick du niveau, phase par défaut (après la physique des vaisseaux) : impulsions reçues absorbées, pas local
 *       des objets ({@link CarriedItemMotion}), détachements, placement {@code T(pieds)} avec la pose finale, diffusion
 *       ({@link EntityShipAttachPayload}, à chaque changement et au moins toutes les {@link AttachSettings#keepalive}
 *       ticks), ancre persistante ({@link CarriedAnchor}) ; puis attache des contacts du tick et des entités rechargées
 *       qui attendaient leur vaisseau.</li>
 * </ol>
 *
 * <p>Convention de {@code deltaMovement} (P3 §2.6) : vitesse <em>relative</em> au vaisseau, axes monde ; tout écart
 * avec la dernière valeur écrite est une impulsion reçue (recul, explosion, poussée d'une autre entité), ajoutée à la
 * vitesse locale. Pour un objet, la gravité et le frottement que {@code ItemEntity#tick} applique encore à
 * {@code deltaMovement} en sont retirés (vitesse relevée par C1d avant le frottement, gravité vanilla soustraite, seuil).
 *
 * <p>Plafonds par vaisseau ({@link ShipSettings#carriedItemsPerShip}, {@link ShipSettings#carriedMobsPerShip}) :
 * au-delà, pas d'attache, l'entité est poussée par la coque comme avant (P3). Tout s'exécute sur le thread serveur.
 */
public final class CarriedEntities {
	/** Impulsion minimale reçue par une créature (écart² avec la dernière vitesse écrite), comme pour les joueurs. */
	private static final double IMPULSE_MIN_SQ = 1.0E-10;
	/**
	 * Impulsion minimale reçue par un objet (écart², blocs/tick) : au-dessus de ce que la physique vanilla d'un objet
	 * ajoute encore d'elle-même (gravité dans un fluide du monde : 0,04 bloc/tick) ; une explosion donne au moins 0,1.
	 */
	private static final double ITEM_IMPULSE_MIN_SQ = 0.0025;
	/** Vitesse locale plafonnée (blocs/tick). */
	private static final double MAX_LOCAL_SPEED = 10.0;
	/** Rattachement après chargement : écart toléré entre la position monde sauvegardée et {@code T(pieds)}. */
	private static final double RESTORE_TOLERANCE = 2.0;
	/** Attente d'un vaisseau connu du registre à l'endroit attendu (déchargé, il revient avec son chunk). */
	private static final int REGISTERED_RESTORE_TIMEOUT = 6000;

	/** Raisons d'un détachement (journal et tests). */
	public enum Reason {
		/** Vaisseau retiré, vidé, illisible ou introuvable. */
		SHIP_GONE,
		DEAD,
		/** Devenue passager, ou monture d'un passager. */
		PASSENGER,
		/** Déplacée par un tiers (téléportation, commande, autre mod). */
		EXTERNAL_MOVE,
		/** Sortie des limites du vaisseau, sans appui dessous. */
		LEFT_SHIP,
		/** Tombée le long de la coque dans un bloc du monde. */
		WORLD_BLOCK,
		/** N'est plus embarquable (sans physique, tag). */
		INELIGIBLE
	}

	/** État serveur d'une entité embarquée. */
	private static final class Carried {
		final Entity entity;
		final CarriedRules.Kind kind;
		final int shipId;
		/** Pose avec laquelle l'entité a été placée la dernière fois (celle que le tick des entités a vue). */
		ShipTransform lastPose;
		/** La créature a fait son pas local pendant ce tick (C4a). */
		boolean stepped;
		@Nullable EntityShipAttachPayload lastBroadcast;
		long lastBroadcastTick = Long.MIN_VALUE / 2;
		@Nullable CarriedAnchor savedAnchor;

		Carried(Entity entity, CarriedRules.Kind kind, int shipId, ShipTransform pose) {
			this.entity = entity;
			this.kind = kind;
			this.shipId = shipId;
			this.lastPose = pose;
		}
	}

	/** Contact par le dessus noté pendant le tick des entités, avec la pose que la collision a vue. */
	private record Contact(ShipEntity ship, ShipTransform pose) {
	}

	/** Entité rechargée (ou dont le vaisseau s'est déchargé) qui attend son vaisseau, figée sur place. */
	private record Pending(CarriedAnchor anchor, long since, int timeout) {
	}

	/** Entités embarquées d'un niveau. */
	private static final class LevelState {
		final Map<Entity, Carried> carried = new LinkedHashMap<>();
		final Map<Entity, Contact> contacts = new LinkedHashMap<>();
		final Map<Entity, Pending> pending = new LinkedHashMap<>();
		/** Nombre d'objets et de créatures embarqués, par identifiant de vaisseau. */
		final Int2IntOpenHashMap items = new Int2IntOpenHashMap();
		final Int2IntOpenHashMap mobs = new Int2IntOpenHashMap();
		final List<Carried> scratch = new ArrayList<>();
		/** Temps passé dans les pas locaux des créatures pendant le tick, et coûts du dernier tick (ns) : total, pas locaux. */
		long travelNanos;
		long lastTickNanos;
		long lastTravelNanos;

		boolean isIdle() {
			return carried.isEmpty() && contacts.isEmpty() && pending.isEmpty();
		}

		Int2IntOpenHashMap counts(CarriedRules.Kind kind) {
			return kind == CarriedRules.Kind.ITEM ? items : mobs;
		}
	}

	private static final Map<ServerLevel, LevelState> LEVELS = new IdentityHashMap<>();
	/** Vrai pendant la téléportation d'une entité en transit : son arrivée ne déclenche ni attente ni attache d'apparition. */
	private static boolean transiting;

	/** Compteurs (tests, débogage). */
	public static int attaches;
	public static int detaches;
	public static int restores;
	public static int refusedByCap;
	/** Entités replacées ou décalées avec leur vaisseau translaté d'un coup ({@link #followShipMove}). */
	public static int followedShipMoves;
	public static @Nullable Reason lastDetachReason;

	private CarriedEntities() {
	}

	/** Inscription (initialisation du mod, depuis {@link ServerShipAttachments#register}). */
	public static void register() {
		AttachmentHooks.serverContact = CarriedEntities::onContact;
		ServerTickEvents.END_LEVEL_TICK.register(CarriedEntities::endLevelTick);
		ServerEntityEvents.ENTITY_LOAD.register(CarriedEntities::onEntityLoad);
		EntityTrackingEvents.START_TRACKING.register(CarriedEntities::onStartTracking);
		ServerLevelEvents.UNLOAD.register((server, level) -> LEVELS.remove(level));
		ShipTransfer.registerParticipant(new Transit());
	}

	private static LevelState state(ServerLevel level) {
		return LEVELS.computeIfAbsent(level, l -> new LevelState());
	}

	// --- Consultation (tests, débogage) ----------------------------------------------------------

	/** Vrai si l'entité est embarquée (attachée à un vaisseau présent, côté serveur). */
	public static boolean isCarried(Entity entity) {
		LevelState state = entity.level() instanceof ServerLevel level ? LEVELS.get(level) : null;
		return state != null && state.carried.containsKey(entity);
	}

	/** Vrai si l'entité attend son vaisseau (rechargée, ou vaisseau déchargé), figée sur place. */
	public static boolean isWaitingForShip(Entity entity) {
		LevelState state = entity.level() instanceof ServerLevel level ? LEVELS.get(level) : null;
		return state != null && state.pending.containsKey(entity);
	}

	/** Nombre d'entités de ce genre embarquées sur le vaisseau. */
	public static int count(ShipEntity ship, CarriedRules.Kind kind) {
		LevelState state = ship.level() instanceof ServerLevel level ? LEVELS.get(level) : null;
		return state == null || kind == CarriedRules.Kind.NONE ? 0 : state.counts(kind).get(ship.getId());
	}

	/** Entités embarquées sur le vaisseau. */
	public static List<Entity> carriedBy(ShipEntity ship) {
		List<Entity> result = new ArrayList<>();
		LevelState state = ship.level() instanceof ServerLevel level ? LEVELS.get(level) : null;
		if (state != null) {
			for (Carried c : state.carried.values()) {
				if (c.shipId == ship.getId()) {
					result.add(c.entity);
				}
			}
		}
		return result;
	}

	/** Coût du dernier tick pour ce niveau (ns) : fin de tick et pas locaux des créatures. */
	public static long lastTickNanos(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		return state == null ? 0L : state.lastTickNanos;
	}

	/** Part des pas locaux des créatures (C4a) dans le coût du dernier tick (ns). */
	public static long lastTravelNanos(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		return state == null ? 0L : state.lastTravelNanos;
	}

	// --- Événements ------------------------------------------------------------------------------

	/** Contact par le dessus (collisions M1, thread serveur) : l'attache est décidée en fin de tick. */
	static void onContact(Entity entity, ShipEntity ship) {
		if (entity instanceof Player || !(entity.level() instanceof ServerLevel level) || CarriedRules.kindOf(entity) == CarriedRules.Kind.NONE) {
			return;
		}
		Map<Entity, Contact> contacts = state(level).contacts;
		if (!contacts.containsKey(entity)) {
			contacts.put(entity, new Contact(ship, ship.getTransform()));
		}
	}

	/**
	 * Chargement ou apparition d'une entité : une entité sauvegardée à bord attend son vaisseau ; un objet qui apparaît
	 * dans les limites d'un vaisseau, dans une case libre, est attaché aussitôt.
	 */
	static void onEntityLoad(Entity entity, ServerLevel level) {
		if (transiting || entity instanceof Player || entity instanceof ShipEntity) {
			return;
		}
		CarriedAnchor anchor = entity.getAttached(ModAttachments.SHIP_CARRIED);
		if (anchor != null) {
			if (!ShipAttachable.isAttached(entity)) {
				beginWaiting(level, entity, anchor, restoreTimeout(level, entity, anchor));
			}
			return;
		}
		if (entity instanceof ItemEntity && ShipManager.get(level).size() > 0) {
			attachAtSpawn(level, entity);
		}
	}

	/** Un joueur commence à suivre une entité embarquée : il reçoit son état (sinon il la verrait à la position vanilla). */
	private static void onStartTracking(Entity entity, ServerPlayer observer) {
		if (entity instanceof Player) {
			return;
		}
		ShipAttachment attachment = ShipAttachable.of(entity);
		if (attachment != null && attachment.shipId >= 0 && isCarried(entity) && ServerPlayNetworking.canSend(observer, EntityShipAttachPayload.TYPE)) {
			ServerPlayNetworking.send(observer, payload(entity, attachment, entity.level().getGameTime()));
		}
	}

	/**
	 * Vaisseau retiré ({@link ServerShipAttachments#onShipRemoved}) : déchargé avec son chunk, ses entités encore chargées
	 * l'attendent, figées sur place ; sinon (détruit, supprimé, désassemblé, changé de dimension hors transit), elles
	 * sont détachées à sa pose courante, avec l'élan de leur point.
	 */
	static void onShipRemoved(ShipEntity ship) {
		if (!(ship.level() instanceof ServerLevel level)) {
			return;
		}
		LevelState state = LEVELS.get(level);
		if (state == null || state.carried.isEmpty()) {
			return;
		}
		Entity.RemovalReason reason = ship.getRemovalReason();
		boolean unloaded = reason == Entity.RemovalReason.UNLOADED_TO_CHUNK || reason == Entity.RemovalReason.UNLOADED_WITH_PLAYER;
		List<Carried> aboard = new ArrayList<>();
		for (Carried c : state.carried.values()) {
			if (c.shipId == ship.getId()) {
				aboard.add(c);
			}
		}
		for (Carried c : aboard) {
			ShipAttachment attachment = ShipAttachable.of(c.entity);
			if (c.entity.isRemoved() || attachment == null) {
				forget(state, c);
			} else if (unloaded) {
				forget(state, c);
				CarriedAnchor anchor = new CarriedAnchor(ship.getUUID(), attachment.feet, c.kind == CarriedRules.Kind.ITEM ? 0.0F : attachment.yaw);
				c.entity.setAttached(ModAttachments.SHIP_CARRIED, anchor);
				beginWaiting(level, c.entity, anchor, REGISTERED_RESTORE_TIMEOUT);
			} else {
				detach(level, state, c, Reason.SHIP_GONE, ship);
			}
		}
	}

	// --- Pas local des créatures (C4a) -----------------------------------------------------------

	/**
	 * Remplace {@code LivingEntity#travel} d'une créature embarquée (mixin C4a, serveur ; l'appelant annule le
	 * déplacement vanilla) : impulsions reçues, lacet local dérivé du lacet monde fixé par l'IA, puis
	 * {@link ShipLocalMotion#step} avec la gravité locale ({@link ShipLocalGravity}, champs de bord compris), la vitesse
	 * de l'IA et le saut demandé (C4b). Une créature qui attend son vaisseau reste immobile.
	 */
	public static void travelMob(LivingEntity mob, Vec3 input) {
		if (!(mob.level() instanceof ServerLevel level)) {
			return;
		}
		ShipAttachment attachment = ShipAttachable.of(mob);
		LevelState state = LEVELS.get(level);
		Carried carried = state == null || attachment == null || attachment.shipId < 0 ? null : state.carried.get(mob);
		ShipEntity ship = carried == null ? null : ShipManager.get(level).byId(attachment.shipId);
		if (ship == null || ship.isRemoved() || ship.isUnreadable()) {
			return;
		}
		long start = System.nanoTime();
		ShipTransform pose = ship.getTransform();
		absorbImpulse(mob, attachment, pose, IMPULSE_MIN_SQ);
		attachment.yaw = localYaw(pose, mob.getYRot());
		Vec3 before = attachment.feet;
		boolean wasOnGround = attachment.onGround;
		double fall = attachment.localFall;
		ShipLocalGravity.Felt felt = ShipLocalGravity.felt(ship, pose, mob, attachment.feet);
		ShipLocalMotion.Params params = MobMotionParams.params(MobMotionParams.read(mob), felt.gravity()).withField(felt.field());
		attachment.prevFeet = attachment.curFeet;
		ShipLocalMotion.step(ship.getStorage(), attachment, params, MobMotionParams.input(input, mob.isJumping()));
		attachment.curFeet = attachment.feet;
		attachment.velocity = clampSpeed(attachment.velocity);
		// Vitesse relative écrite tout de suite : une impulsion reçue plus tard dans le tick reste mesurable.
		Vec3 relative = pose.toWorldDir(attachment.velocity);
		mob.setDeltaMovement(relative);
		attachment.lastWrittenDelta = relative;
		carried.stepped = true;
		if (attachment.onGround && !wasOnGround) {
			// Chute locale (Entity#move l'aurait comptée dans le monde) : dégâts à l'atterrissage, calculés par vanilla.
			double total = fall + Math.max(0.0, before.y - attachment.feet.y);
			if (total > 0.0) {
				mob.causeFallDamage(total, 1.0F, mob.damageSources().fall());
			}
		}
		state.travelNanos += System.nanoTime() - start;
	}

	// --- Fin de tick ------------------------------------------------------------------------------

	static void endLevelTick(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		if (state == null) {
			return;
		}
		long start = System.nanoTime();
		if (!state.isIdle()) {
			long now = level.getGameTime();
			if (!state.carried.isEmpty()) {
				tickCarried(level, state, now);
			}
			if (!state.contacts.isEmpty()) {
				attachContacts(level, state);
			}
			if (!state.pending.isEmpty()) {
				tickWaiting(level, state, now);
			}
		}
		state.lastTravelNanos = state.travelNanos;
		state.lastTickNanos = System.nanoTime() - start + state.travelNanos;
		state.travelNanos = 0L;
	}

	/** Entités embarquées : validité, impulsions, pas local des objets, détachement, placement, diffusion, ancre. */
	private static void tickCarried(ServerLevel level, LevelState state, long now) {
		ShipManager ships = ShipManager.get(level);
		List<Carried> list = state.scratch;
		list.clear();
		list.addAll(state.carried.values());
		for (Carried c : list) {
			Entity entity = c.entity;
			ShipAttachment attachment = ShipAttachable.of(entity);
			if (entity.isRemoved() || attachment == null || attachment.shipId != c.shipId || entity.level() != level) {
				// Retirée (tuée, ramassée, fusionnée, déchargée avec son ancre, changée de dimension) : rien à placer.
				forget(state, c);
				continue;
			}
			ShipEntity ship = ships.byId(c.shipId);
			if (ship == null || ship.isRemoved() || ship.isUnreadable()) {
				detach(level, state, c, Reason.SHIP_GONE, null);
				continue;
			}
			Reason invalid = invalidReason(entity, attachment);
			if (invalid != null) {
				detach(level, state, c, invalid, invalid == Reason.EXTERNAL_MOVE ? null : ship);
				continue;
			}
			ShipTransform pose = ship.getTransform();
			if (c.kind == CarriedRules.Kind.ITEM) {
				absorbItemImpulse(entity, attachment, c.lastPose);
				if (!CarriedItemMotion.isResting(attachment) || (entity.tickCount + entity.getId()) % 4 == 0) {
					attachment.prevFeet = attachment.curFeet;
					ShipLocalGravity.Felt felt = ShipLocalGravity.felt(ship, pose, entity, attachment.feet);
					CarriedItemMotion.step(ship.getStorage(), attachment, new CarriedItemMotion.Params(entity.getBbWidth(), entity.getBbHeight(),
						felt.gravity(), felt.grip()));
					attachment.velocity = clampSpeed(attachment.velocity);
					attachment.curFeet = attachment.feet;
				}
			} else {
				// Impulsions reçues depuis la dernière écriture (après le pas local, ou depuis le placement si la créature
				// n'a pas tické).
				absorbImpulse(entity, attachment, c.lastPose, IMPULSE_MIN_SQ);
			}
			c.stepped = false;
			Reason leaving = leavingReason(level, entity, attachment, ship, pose);
			if (leaving != null) {
				detach(level, state, c, leaving, ship);
				continue;
			}
			place(c, attachment, pose);
			broadcastIfChanged(c, attachment, now);
			saveAnchor(c, attachment, ship);
		}
		list.clear();
	}

	/** Raison de détacher une entité dont l'état n'est plus valide, ou null. */
	private static @Nullable Reason invalidReason(Entity entity, ShipAttachment attachment) {
		if (!entity.isAlive() || entity instanceof LivingEntity living && living.isDeadOrDying()) {
			return Reason.DEAD;
		}
		if (entity.isPassenger() || entity.isVehicle()) {
			return Reason.PASSENGER;
		}
		double tolerance = AttachSettings.externalMoveTolerance;
		if (attachment.lastPlacedPosition != Vec3.ZERO && entity.position().distanceToSqr(attachment.lastPlacedPosition) > tolerance * tolerance) {
			return Reason.EXTERNAL_MOVE;
		}
		if (entity.noPhysics && !(entity instanceof ItemEntity)) {
			// Un objet passe noPhysics d'un tick à l'autre quand sa position monde est dans un bloc du monde : pas une créature.
			return Reason.INELIGIBLE;
		}
		return null;
	}

	/**
	 * Mêmes règles que P3 ({@code ClientAttachment#shouldDetach}), avec la boîte prévue au tick suivant : en l'air, hors des
	 * limites élargies de 0,5 sans bloc du vaisseau à moins de 2,5 dessous, ou en chute hors des limites exactes vers un
	 * bloc du monde.
	 */
	private static @Nullable Reason leavingReason(ServerLevel level, Entity entity, ShipAttachment attachment, ShipEntity ship, ShipTransform pose) {
		if (attachment.onGround) {
			return null;
		}
		AABB bounds = AttachFrames.localBounds(ship);
		if (bounds == null) {
			return Reason.LEFT_SHIP;
		}
		AABB predicted = AttachFrames.localBox(entity, attachment.feet.add(attachment.velocity));
		if (!predicted.intersects(bounds.inflate(AttachSettings.detachMargin))
			&& ShipLocalCollider.supportDistance(ship.getStorage(), predicted, AttachSettings.detachSupportDistance) >= AttachSettings.detachSupportDistance) {
			return Reason.LEFT_SHIP;
		}
		if (attachment.velocity.y < 0.0 && !predicted.intersects(bounds) && !level.noCollision(entity, pose.toWorldAabb(predicted))) {
			return Reason.WORLD_BLOCK;
		}
		return null;
	}

	/**
	 * Place l'entité dans le monde avec la pose courante : {@code T(pieds + h·ŷ) − h·ŷ} (h : œil d'une créature, 0 pour
	 * un objet), regard monde tourné avec le vaisseau, drapeaux de collision, vitesse relative (axes monde).
	 */
	private static void place(Carried c, ShipAttachment attachment, ShipTransform pose) {
		Entity entity = c.entity;
		double h = AttachFrames.anchorHeight(entity);
		Vec3 anchor = pose.toWorld(attachment.feet.add(0.0, h, 0.0));
		entity.setPos(anchor.x, anchor.y - h, anchor.z);
		attachment.lastPlacedPosition = entity.position();
		if (entity instanceof LivingEntity living) {
			if (!c.lastPose.rotation().equals(pose.rotation())) {
				// L'IA a fixé son regard dans le repère monde vu pendant le tick : il tourne avec le vaisseau.
				followRotation(living, c.lastPose, pose);
			}
			attachment.yaw = localYaw(pose, living.getYRot());
			attachment.headYaw = localYaw(pose, living.getYHeadRot());
			attachment.pitch = AttachFrames.pitchOf(pose.toLocalDir(AttachFrames.viewVector(living.getYRot(), living.getXRot())));
		}
		c.lastPose = pose;
		if (entity.onGround() != attachment.onGround) {
			entity.setOnGround(attachment.onGround);
		}
		entity.horizontalCollision = attachment.horizontalCollision;
		entity.verticalCollision = attachment.verticalCollision;
		Vec3 relative = pose.toWorldDir(attachment.velocity);
		entity.setDeltaMovement(relative);
		attachment.lastWrittenDelta = relative;
		attachment.preMoveDelta = null;
		entity.resetFallDistance();
	}

	/** Lacet, tête et corps d'une créature tournés de la pose {@code from} à la pose {@code to}. */
	private static void followRotation(LivingEntity living, ShipTransform from, ShipTransform to) {
		float body = carryYaw(living.yBodyRot, from, to);
		float head = carryYaw(living.getYHeadRot(), from, to);
		living.setYRot(carryYaw(living.getYRot(), from, to));
		living.setYBodyRot(body);
		living.setYHeadRot(head);
	}

	private static float carryYaw(float yaw, ShipTransform from, ShipTransform to) {
		Vec3 world = to.toWorldDir(from.toLocalDir(AttachFrames.viewVector(yaw, 0.0F)));
		return world.horizontalDistanceSqr() < 1.0E-12 ? yaw : AttachFrames.continuousYaw(yaw, AttachFrames.yawOf(world));
	}

	/** Lacet local (degrés) d'un lacet monde. */
	private static float localYaw(ShipTransform pose, float worldYaw) {
		Vec3 local = pose.toLocalDir(AttachFrames.viewVector(worldYaw, 0.0F));
		return local.horizontalDistanceSqr() < 1.0E-12 ? 0.0F : AttachFrames.yawOf(local);
	}

	/** Impulsion reçue par une créature : écart entre {@code deltaMovement} et la dernière valeur écrite. */
	private static void absorbImpulse(Entity entity, ShipAttachment attachment, ShipTransform frame, double minSq) {
		Vec3 delta = entity.getDeltaMovement().subtract(attachment.lastWrittenDelta);
		if (delta.lengthSqr() > minSq) {
			attachment.velocity = clampSpeed(attachment.velocity.add(frame.toLocalDir(delta)));
		}
	}

	/**
	 * Impulsion reçue par un objet : {@code ItemEntity#tick} ajoute encore la gravité vanilla à {@code deltaMovement}, puis
	 * le frottement après le déplacement (annulé par C1d, qui relève la vitesse juste avant) ; on retire la gravité, et un
	 * écart sous le seuil est ignoré. Rien quand vanilla pousse l'objet hors d'un bloc du monde ({@code noPhysics}).
	 */
	private static void absorbItemImpulse(Entity entity, ShipAttachment attachment, ShipTransform frame) {
		Vec3 observed = attachment.preMoveDelta != null ? attachment.preMoveDelta : entity.getDeltaMovement();
		attachment.preMoveDelta = null;
		if (entity.noPhysics) {
			return;
		}
		Vec3 delta = observed.subtract(attachment.lastWrittenDelta).add(0.0, entity.getGravity(), 0.0);
		if (delta.lengthSqr() > ITEM_IMPULSE_MIN_SQ) {
			attachment.velocity = clampSpeed(attachment.velocity.add(frame.toLocalDir(delta)));
		}
	}

	// --- Attache -------------------------------------------------------------------------------------

	/** Contacts par le dessus du tick : attache si l'entité est dans la zone du vaisseau (critère (b) de P3). */
	private static void attachContacts(ServerLevel level, LevelState state) {
		for (Map.Entry<Entity, Contact> entry : state.contacts.entrySet()) {
			Entity entity = entry.getKey();
			ShipEntity ship = entry.getValue().ship();
			if (entity.isRemoved() || ShipAttachable.isAttached(entity) || entity.level() != level || ship.isRemoved() || ship.isUnreadable()
				|| ship.level() != level) {
				continue;
			}
			CarriedRules.Kind kind = CarriedRules.eligibleKind(entity);
			if (kind != CarriedRules.Kind.NONE) {
				attachAtContact(level, state, entity, kind, ship, entry.getValue().pose());
			}
		}
		state.contacts.clear();
	}

	/**
	 * Attache au contact : pieds locaux par ancrage (œil d'une créature, pieds d'un objet) dans la pose que la collision a
	 * vue, relevés jusqu'à 0,6 bloc s'ils sont pris ; dans les limites, appui à 2 blocs au plus, inclinaison admise
	 * ({@link ShipLocalGravity#tiltAllowsAttach}) ; vitesse relative au point du vaisseau {@code v_l = Rᵀ·(v − v_point)}.
	 *
	 * <p>Sur un pont penché, l'ancrage place les pieds au-dessus du pont (objet sur le flanc : 0,125 bloc) ou dedans (créature
	 * retournée). Si rien ne dépasse du pont, au-dessus, c'est hors des limites : jamais embarquée, l'entité y resterait collée. Second
	 * essai dans ce cas : au bas de la boîte qui vient de toucher ({@link ShipTransform#toLocalAabb}, celle de la collision), donc posée
	 * sur le pont quelle que soit l'inclinaison.
	 */
	private static void attachAtContact(ServerLevel level, LevelState state, Entity entity, CarriedRules.Kind kind, ShipEntity ship, ShipTransform pose) {
		ShipBlockStorage storage = ship.getStorage();
		double h = AttachFrames.anchorHeight(entity);
		Vec3 anchorWorld = entity.position().add(0.0, h, 0.0);
		AABB bounds = AttachFrames.localBounds(ship);
		if (bounds == null) {
			return;
		}
		Vec3 feet = freeFeet(storage, entity, pose.toLocal(anchorWorld).subtract(0.0, h, 0.0));
		if (feet == null || !inBounds(feet, bounds)) {
			feet = freeFeet(storage, entity, pose.toLocalAabb(entity.getBoundingBox()).getBottomCenter());
		}
		if (feet == null || !inBounds(feet, bounds) || !ShipLocalGravity.tiltAllowsAttach(ship, pose, entity, feet)) {
			return;
		}
		double support = ShipLocalCollider.supportDistance(storage, AttachFrames.localBox(entity, feet), AttachSettings.supportDistance);
		if (support >= AttachSettings.supportDistance) {
			return;
		}
		if (!hasRoom(state, ship, kind)) {
			refusedByCap++;
			return;
		}
		Vec3 relative = entity.getDeltaMovement().subtract(AttachFrames.pointVelocityPerTick(ship, pose, anchorWorld));
		Vec3 local = pose.toLocalDir(relative);
		boolean onGround = support < 1.0E-6;
		if (onGround && local.y < 0.0) {
			local = new Vec3(local.x, 0.0, local.z);
		}
		attach(level, state, entity, kind, ship, pose, feet, local, onGround);
	}

	/**
	 * Attache à l'apparition (objet) : dans les limites d'un vaisseau, dans une case libre, inclinaison admise
	 * ({@link ShipLocalGravity#tiltAllowsAttach}). Sa vitesse est <em>relative</em> ({@code v_l = Rᵀ·v}) : un objet lâché par un
	 * joueur à bord d'un vaisseau à 100 m/s ne part pas en arrière.
	 */
	private static void attachAtSpawn(ServerLevel level, Entity entity) {
		CarriedRules.Kind kind = CarriedRules.eligibleKind(entity);
		ShipManager ships = ShipManager.get(level);
		AABB box = entity.getBoundingBox();
		if (kind == CarriedRules.Kind.NONE || !ships.anyIntersecting(box)) {
			return;
		}
		for (ShipEntity ship : ships.intersecting(box)) {
			if (ship.isRemoved() || ship.isUnreadable()) {
				continue;
			}
			ShipTransform pose = ship.getTransform();
			Vec3 feet = pose.toLocal(entity.position());
			AABB bounds = AttachFrames.localBounds(ship);
			AABB localBox = AttachFrames.localBox(entity, feet);
			if (bounds == null || !inBounds(feet, bounds) || !ShipLocalCollider.isFree(ship.getStorage(), localBox)
				|| !ShipLocalGravity.tiltAllowsAttach(ship, pose, entity, feet)
				|| ShipLocalCollider.supportDistance(ship.getStorage(), localBox, AttachSettings.supportDistance) >= AttachSettings.supportDistance) {
				// Sans bloc du vaisseau à moins de 2 blocs dessous (sous une arche, au-dessus d'une trappe), il tomberait à
				// travers le monde dans le repère du vaisseau : il tombe dans le monde, et s'attachera en touchant le pont.
				continue;
			}
			LevelState state = state(level);
			if (!hasRoom(state, ship, kind)) {
				refusedByCap++;
				return;
			}
			attach(level, state, entity, kind, ship, pose, feet, pose.toLocalDir(entity.getDeltaMovement()), false);
			return;
		}
	}

	/**
	 * Attache l'entité au vaisseau : pieds et vitesse exprimés dans le repère de {@code frame} (pose avec laquelle ils
	 * ont été mesurés), puis placement immédiat avec la pose courante et diffusion.
	 */
	private static void attach(ServerLevel level, LevelState state, Entity entity, CarriedRules.Kind kind, ShipEntity ship, ShipTransform frame,
		Vec3 feet, Vec3 localVelocity, boolean onGround) {
		float yaw = entity instanceof LivingEntity living ? localYaw(frame, living.getYRot()) : 0.0F;
		ShipAttachment attachment = new ShipAttachment(ship.getId(), ship.getUUID(), feet, yaw, 0.0F);
		attachment.velocity = clampSpeed(localVelocity);
		attachment.onGround = onGround;
		ShipAttachable.set(entity, attachment);
		Carried carried = new Carried(entity, kind, ship.getId(), frame);
		state.carried.put(entity, carried);
		state.counts(kind).addTo(ship.getId(), 1);
		entity.resetFallDistance();
		attaches++;
		place(carried, attachment, ship.getTransform());
		broadcastIfChanged(carried, attachment, level.getGameTime());
		saveAnchor(carried, attachment, ship);
		SpaceCraft.LOGGER.debug("{} embarqué sur le vaisseau {} en {}", entity, ship.getId(), feet);
	}

	/** Pieds relevés par pas de 0,05 jusqu'à 0,6 bloc jusqu'à une boîte libre, ou null. */
	private static @Nullable Vec3 freeFeet(ShipBlockStorage storage, Entity entity, Vec3 feet) {
		for (int step = 0; step <= 12; step++) {
			Vec3 candidate = feet.add(0.0, step * 0.05, 0.0);
			if (ShipLocalCollider.isFree(storage, AttachFrames.localBox(entity, candidate))) {
				return candidate;
			}
		}
		return null;
	}

	/** Pieds dans les limites locales des blocs, à 0,01 bloc près en hauteur : posés sur le bloc le plus haut, aux arrondis près. */
	private static boolean inBounds(Vec3 feet, AABB bounds) {
		return feet.x >= bounds.minX && feet.x <= bounds.maxX && feet.z >= bounds.minZ && feet.z <= bounds.maxZ && feet.y >= bounds.minY - 0.01
			&& feet.y <= bounds.maxY + 0.01;
	}

	private static boolean hasRoom(LevelState state, ShipEntity ship, CarriedRules.Kind kind) {
		int cap = kind == CarriedRules.Kind.ITEM ? ShipSettings.carriedItemsPerShip : ShipSettings.carriedMobsPerShip;
		return state.counts(kind).get(ship.getId()) < cap;
	}

	// --- Détachement -----------------------------------------------------------------------------

	/**
	 * Détache l'entité ; avec {@code placeAt} (son vaisseau, même en cours de retrait), elle est d'abord placée au point
	 * courant avec l'élan de ce point : {@code v_point + R·v_l}.
	 */
	private static void detach(ServerLevel level, LevelState state, Carried c, Reason reason, @Nullable ShipEntity placeAt) {
		Entity entity = c.entity;
		ShipAttachment attachment = ShipAttachable.of(entity);
		forget(state, c);
		ShipAttachable.set(entity, null);
		entity.removeAttached(ModAttachments.SHIP_CARRIED);
		if (placeAt != null && attachment != null && attachment.shipId == placeAt.getId()) {
			ShipTransform pose = placeAt.getTransform();
			double h = AttachFrames.anchorHeight(entity);
			Vec3 anchor = pose.toWorld(attachment.feet.add(0.0, h, 0.0));
			Vec3 velocity = AttachFrames.pointVelocityPerTick(placeAt, pose, anchor).add(pose.toWorldDir(attachment.velocity));
			entity.setPos(anchor.x, anchor.y - h, anchor.z);
			entity.setDeltaMovement(velocity);
			entity.hurtMarked = true;
		}
		send(entity, EntityShipAttachPayload.detached(entity.getId(), level.getGameTime()));
		detaches++;
		lastDetachReason = reason;
		TestHooks.detached(entity.getUUID(), reason);
		SpaceCraft.LOGGER.debug("{} débarqué du vaisseau {} : {}", entity, c.shipId, reason);
	}

	/** Oublie l'entité (compteurs compris), sans rien changer à l'entité elle-même. */
	private static void forget(LevelState state, Carried c) {
		if (state.carried.remove(c.entity) != null) {
			Int2IntOpenHashMap counts = state.counts(c.kind);
			if (counts.addTo(c.shipId, -1) <= 1) {
				counts.remove(c.shipId);
			}
		}
	}

	// --- Attente du vaisseau (chargement) --------------------------------------------------------

	/** L'entité attend son vaisseau, figée (attache provisoire sans vaisseau : C1d et C4a l'immobilisent). */
	private static void beginWaiting(ServerLevel level, Entity entity, CarriedAnchor anchor, int timeout) {
		if (CarriedRules.eligibleKind(entity) == CarriedRules.Kind.NONE) {
			entity.removeAttached(ModAttachments.SHIP_CARRIED);
			return;
		}
		ShipAttachable.set(entity, new ShipAttachment(-1, anchor.ship(), anchor.feet(), anchor.yaw(), 0.0F));
		state(level).pending.put(entity, new Pending(anchor, level.getGameTime(), timeout));
	}

	/**
	 * Délai d'attente d'après le registre des vaisseaux : long s'il place ce vaisseau dans ce niveau, à la pose qui redonne
	 * la position sauvegardée de l'entité (déchargé, il reviendra avec son chunk) ; nul s'il le place ailleurs (autre
	 * dimension, ou parti sans elle) ; celui de la reconnexion des joueurs s'il ne le connaît pas.
	 */
	private static int restoreTimeout(ServerLevel level, Entity entity, CarriedAnchor anchor) {
		ShipRegistry.Entry entry = ShipRegistry.get(level.getServer()).get(anchor.ship());
		if (entry == null) {
			return AttachSettings.restoreTimeout;
		}
		if (entry.dimension().equals(level.dimension())) {
			Vec3 expected = AttachFrames.worldPosition(entry.transform(), anchor.feet(), AttachFrames.anchorHeight(entity));
			if (expected.distanceToSqr(entity.position()) <= RESTORE_TOLERANCE * RESTORE_TOLERANCE) {
				return REGISTERED_RESTORE_TIMEOUT;
			}
		}
		return 0;
	}

	/** Entités qui attendent leur vaisseau : rattachées dès qu'il est chargé, libérées après le délai. */
	private static void tickWaiting(ServerLevel level, LevelState state, long now) {
		Iterator<Map.Entry<Entity, Pending>> iterator = state.pending.entrySet().iterator();
		while (iterator.hasNext()) {
			Map.Entry<Entity, Pending> entry = iterator.next();
			Entity entity = entry.getKey();
			Pending pending = entry.getValue();
			ShipAttachment attachment = ShipAttachable.of(entity);
			if (entity.isRemoved() || entity.level() != level || attachment == null || attachment.shipId >= 0) {
				// Retirée (déchargée de nouveau : son ancre est sauvegardée), ou déjà rattachée ailleurs.
				iterator.remove();
				continue;
			}
			if (level.getEntity(pending.anchor().ship()) instanceof ShipEntity ship && !ship.isRemoved() && !ship.isUnreadable() && !ship.isStaleCopy()) {
				iterator.remove();
				if (!restore(level, state, entity, ship, pending.anchor())) {
					release(entity);
				}
				continue;
			}
			if (now - pending.since() > pending.timeout()) {
				iterator.remove();
				release(entity);
			}
		}
	}

	/**
	 * Rattache une entité rechargée à son vaisseau, aux mêmes pieds : la pose courante doit redonner sa position
	 * sauvegardée (à {@link #RESTORE_TOLERANCE} près) et la boîte être libre.
	 */
	private static boolean restore(ServerLevel level, LevelState state, Entity entity, ShipEntity ship, CarriedAnchor anchor) {
		CarriedRules.Kind kind = CarriedRules.eligibleKind(entity);
		ShipTransform pose = ship.getTransform();
		ShipBlockStorage storage = ship.getStorage();
		AABB box = AttachFrames.localBox(entity, anchor.feet());
		Vec3 expected = AttachFrames.worldPosition(pose, anchor.feet(), AttachFrames.anchorHeight(entity));
		if (kind == CarriedRules.Kind.NONE || expected.distanceToSqr(entity.position()) > RESTORE_TOLERANCE * RESTORE_TOLERANCE
			|| !ShipLocalCollider.isFree(storage, box) || !hasRoom(state, ship, kind)) {
			SpaceCraft.LOGGER.debug("{} : pas de rattachement au vaisseau {} (position {}, attendue {})", entity, anchor.ship(), entity.position(), expected);
			return false;
		}
		if (entity instanceof LivingEntity living) {
			// Lacet local sauvegardé, ramené dans le monde par la pose courante.
			float yaw = AttachFrames.yawOf(pose.toWorldDir(AttachFrames.viewVector(anchor.yaw(), 0.0F)));
			living.setYRot(yaw);
			living.setYBodyRot(yaw);
			living.setYHeadRot(yaw);
		}
		attach(level, state, entity, kind, ship, pose, anchor.feet(), Vec3.ZERO, ShipLocalCollider.supportDistance(storage, box, 0.01) < 1.0E-6);
		restores++;
		return true;
	}

	/** Fin d'attente : l'entité reste à sa position monde, son ancre est oubliée. */
	private static void release(Entity entity) {
		ShipAttachable.set(entity, null);
		entity.removeAttached(ModAttachments.SHIP_CARRIED);
		SpaceCraft.LOGGER.debug("{} : vaisseau d'embarquement introuvable, laissée sur place", entity);
	}

	// --- Diffusion et persistance -----------------------------------------------------------------

	/** État local diffusé : pieds, regard local (créature), drapeau « au sol ». */
	private static EntityShipAttachPayload payload(Entity entity, ShipAttachment attachment, long tick) {
		boolean living = entity instanceof LivingEntity;
		return new EntityShipAttachPayload(entity.getId(), attachment.shipId, tick, attachment.feet, living ? attachment.yaw : 0.0F,
			living ? attachment.pitch : 0.0F, living ? attachment.headYaw : 0.0F, attachment.onGround ? EntityShipAttachPayload.ON_GROUND : 0);
	}

	/** Diffusion à chaque changement, et au moins toutes les {@link AttachSettings#keepalive} ticks. */
	private static void broadcastIfChanged(Carried c, ShipAttachment attachment, long now) {
		EntityShipAttachPayload previous = c.lastBroadcast;
		boolean changed = previous == null || !sameState(previous, c.entity, attachment);
		if (!changed && now - c.lastBroadcastTick < AttachSettings.keepalive) {
			// Chemin courant (objet au repos) : rien d'alloué.
			return;
		}
		EntityShipAttachPayload state = payload(c.entity, attachment, now);
		if (changed && previous != null && previous.shipId() == state.shipId() && previous.tick() < now - 1) {
			// Après une pause, l'état précédent valait jusqu'au tick dernier : le redater évite aux observateurs d'interpoler
			// le départ sur toute la durée de la pause.
			send(c.entity, new EntityShipAttachPayload(previous.entityId(), previous.shipId(), now - 1, previous.feet(), previous.yaw(),
				previous.pitch(), previous.headYaw(), previous.flags()));
		}
		send(c.entity, state);
		c.lastBroadcast = state;
		c.lastBroadcastTick = now;
	}

	/** Même état que celui diffusé (même construction que {@link #payload}). */
	private static boolean sameState(EntityShipAttachPayload sent, Entity entity, ShipAttachment attachment) {
		boolean living = entity instanceof LivingEntity;
		return sent.shipId() == attachment.shipId && sent.feet().equals(attachment.feet)
			&& sent.flags() == (attachment.onGround ? EntityShipAttachPayload.ON_GROUND : 0)
			&& (!living || sent.yaw() == attachment.yaw && sent.pitch() == attachment.pitch && sent.headYaw() == attachment.headYaw);
	}

	private static void send(Entity entity, EntityShipAttachPayload payload) {
		for (ServerPlayer observer : PlayerLookup.tracking(entity)) {
			if (ServerPlayNetworking.canSend(observer, EntityShipAttachPayload.TYPE)) {
				ServerPlayNetworking.send(observer, payload);
			}
		}
	}

	/** Ancre persistante ({@code spacecraft:ship_carried}) mise à jour quand elle change. */
	private static void saveAnchor(Carried c, ShipAttachment attachment, ShipEntity ship) {
		float yaw = c.kind == CarriedRules.Kind.ITEM ? 0.0F : attachment.yaw;
		CarriedAnchor saved = c.savedAnchor;
		if (saved == null || saved.yaw() != yaw || !saved.feet().equals(attachment.feet) || !saved.ship().equals(ship.getUUID())) {
			CarriedAnchor anchor = new CarriedAnchor(ship.getUUID(), attachment.feet, yaw);
			c.entity.setAttached(ModAttachments.SHIP_CARRIED, anchor);
			c.savedAnchor = anchor;
		}
	}

	private static Vec3 clampSpeed(Vec3 velocity) {
		double length = velocity.length();
		return length > MAX_LOCAL_SPEED ? velocity.scale(MAX_LOCAL_SPEED / length) : velocity;
	}


	// --- Vaisseau translaté d'un coup (sortie de la Terre) -----------------------------------------------

	/**
	 * Vaisseau translaté d'un coup dans son niveau, de {@code shift} ({@code EarthClearance} : sortie de la Terre), dans le tick
	 * même : ses entités embarquées sont replacées tout de suite au même point local de la nouvelle pose (le placement de fin de
	 * tick les y amènerait aussi, mais seulement si rien ne les touche d'ici là), et celles qui attendent encore ce vaisseau
	 * (rechargées, pas encore rattachées) sont décalées d'autant : leur rattachement compare leur position à {@code T(pieds)}
	 * avec la pose courante ({@link #RESTORE_TOLERANCE}), elles le retrouveront. Renvoie le nombre d'entités suivies. Le
	 * déplacement doit rester dans des chunks chargés (entités comprises) : une entité qui entrerait dans un chunk absent ne
	 * serait plus suivie.
	 */
	public static int followShipMove(ShipEntity ship, Vec3 shift) {
		if (!(ship.level() instanceof ServerLevel level)) {
			return 0;
		}
		LevelState state = LEVELS.get(level);
		if (state == null || state.carried.isEmpty() && state.pending.isEmpty()) {
			return 0;
		}
		int followed = 0;
		ShipTransform pose = ship.getTransform();
		long now = level.getGameTime();
		for (Carried c : List.copyOf(state.carried.values())) {
			ShipAttachment attachment = ShipAttachable.of(c.entity);
			if (c.shipId != ship.getId() || attachment == null || attachment.shipId != c.shipId || c.entity.isRemoved()) {
				continue;
			}
			place(c, attachment, pose);
			broadcastIfChanged(c, attachment, now);
			followed++;
		}
		for (Map.Entry<Entity, Pending> entry : state.pending.entrySet()) {
			Entity entity = entry.getKey();
			if (!entity.isRemoved() && entry.getValue().anchor().ship().equals(ship.getUUID())) {
				entity.setPos(entity.getX() + shift.x, entity.getY() + shift.y, entity.getZ() + shift.z);
				followed++;
			}
		}
		followedShipMoves += followed;
		return followed;
	}

	// --- Transferts entre vaisseaux (transit orbital ; scission et fusion, lot C) -----------------------

	/**
	 * Entité embarquée prise dans un transfert : instance, pieds, lacet (créature) et vitesse locaux, au sol. Les pieds
	 * sont dans le repère du vaisseau de départ ; un transfert qui change de repère (fusion) les transforme avant
	 * {@link #reattach}.
	 */
	public record Traveller(Entity entity, Vec3 feet, float yaw, Vec3 velocity, boolean onGround) {
	}

	/** Instantané des entités embarquées sur le vaisseau (vivantes, présentes), sans rien modifier. */
	public static List<Traveller> snapshot(ShipEntity ship) {
		List<Traveller> travellers = new ArrayList<>();
		LevelState state = ship.level() instanceof ServerLevel level ? LEVELS.get(level) : null;
		if (state != null) {
			for (Carried c : state.carried.values()) {
				ShipAttachment attachment = ShipAttachable.of(c.entity);
				if (c.shipId == ship.getId() && attachment != null && c.entity.isAlive() && !c.entity.isRemoved()) {
					travellers.add(new Traveller(c.entity, attachment.feet, attachment.yaw, attachment.velocity, attachment.onGround));
				}
			}
		}
		return travellers;
	}

	/**
	 * Libère sans déplacer (ni diffuser) les entités de l'instantané : elles ne sont plus embarquées, leur ancre persistante
	 * est retirée (elle n'est donc pas recopiée dans une nouvelle instance par {@code Entity#teleport}).
	 */
	public static void release(ShipEntity ship, List<Traveller> travellers) {
		LevelState state = ship.level() instanceof ServerLevel level ? LEVELS.get(level) : null;
		for (Traveller traveller : travellers) {
			Carried c = state == null ? null : state.carried.get(traveller.entity());
			if (c != null) {
				forget(state, c);
			}
			ShipAttachable.set(traveller.entity(), null);
			traveller.entity().removeAttached(ModAttachments.SHIP_CARRIED);
		}
	}

	/**
	 * Rattache une entité libérée au vaisseau {@code ship} (même niveau) aux pieds locaux donnés, avec sa vitesse locale,
	 * puis la place à {@code T(pieds)} : transit orbital (nouvelle instance), retour arrière, scission ou fusion (lot C).
	 * Faux si elle n'est plus embarquable, déjà attachée, si le plafond est atteint ou si sa boîte n'est pas libre.
	 */
	public static boolean reattach(Entity entity, ShipEntity ship, Vec3 feet, Vec3 localVelocity, boolean onGround) {
		if (!(entity.level() instanceof ServerLevel level) || ship.level() != level || ship.isRemoved()) {
			return false;
		}
		CarriedRules.Kind kind = CarriedRules.eligibleKind(entity);
		LevelState state = state(level);
		if (kind == CarriedRules.Kind.NONE || ShipAttachable.isAttached(entity) || !hasRoom(state, ship, kind)
			|| !ShipLocalCollider.isFree(ship.getStorage(), AttachFrames.localBox(entity, feet))) {
			return false;
		}
		attach(level, state, entity, kind, ship, ship.getTransform(), feet, localVelocity, onGround);
		restores++;
		return true;
	}

	/**
	 * Participant aux transitions orbitales ({@link ShipTransfer}, P8_DESIGN §7.7) : les entités embarquées sont libérées
	 * sans être déplacées avec les occupants, puis, à l'arrivée du vaisseau, téléportées au même point local
	 * ({@code T'(pieds)}, élan {@code v_point + R'·v_l}) et rattachées : {@code Entity#teleport} vers une autre dimension
	 * renvoie la nouvelle instance, c'est elle qui est rattachée. En cas d'échec du passage, elles reviennent sur le
	 * vaisseau de départ.
	 */
	private static final class Transit implements ShipTransfer.TransitParticipant<List<Traveller>> {
		@Override
		public @Nullable List<Traveller> snapshot(ShipEntity ship) {
			List<Traveller> travellers = CarriedEntities.snapshot(ship);
			return travellers.isEmpty() ? null : travellers;
		}

		@Override
		public void release(ShipEntity ship, List<Traveller> travellers) {
			CarriedEntities.release(ship, travellers);
		}

		@Override
		public void restore(ShipEntity newShip, List<Traveller> travellers) {
			ServerLevel dest = (ServerLevel) newShip.level();
			ShipTransform pose = newShip.getTransform();
			for (Traveller traveller : travellers) {
				Entity entity = traveller.entity();
				if (entity.isRemoved() || !entity.isAlive()) {
					continue;
				}
				double h = AttachFrames.anchorHeight(entity);
				Vec3 anchor = pose.toWorld(traveller.feet().add(0.0, h, 0.0));
				Vec3 velocity = AttachFrames.pointVelocityPerTick(newShip, pose, anchor).add(pose.toWorldDir(traveller.velocity()));
				float yaw = entity instanceof LivingEntity ? AttachFrames.yawOf(pose.toWorldDir(AttachFrames.viewVector(traveller.yaw(), 0.0F)))
					: entity.getYRot();
				Entity arrived;
				transiting = true;
				try {
					arrived = entity.teleport(new TeleportTransition(dest, anchor.subtract(0.0, h, 0.0), velocity, yaw, entity.getXRot(),
						TeleportTransition.DO_NOTHING));
				} finally {
					transiting = false;
				}
				if (arrived == null || arrived.isRemoved() || !reattach(arrived, newShip, traveller.feet(), traveller.velocity(), traveller.onGround())) {
					SpaceCraft.LOGGER.warn("Transition orbitale du vaisseau {} : {} n'a pas pu être rattachée en {}", newShip.getUUID(), entity,
						traveller.feet());
				}
			}
		}

		@Override
		public void rollback(ShipEntity ship, List<Traveller> travellers) {
			for (Traveller traveller : travellers) {
				Entity entity = traveller.entity();
				if (!entity.isRemoved() && !reattach(entity, ship, traveller.feet(), traveller.velocity(), traveller.onGround())) {
					SpaceCraft.LOGGER.warn("Transition orbitale annulée : {} n'a pas pu être rattachée au vaisseau {}", entity, ship.getUUID());
				}
			}
		}
	}
}
