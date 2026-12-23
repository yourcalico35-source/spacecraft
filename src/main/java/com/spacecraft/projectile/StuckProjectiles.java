package com.spacecraft.projectile;

import com.spacecraft.SpaceCraft;
import com.spacecraft.mixin.AbstractArrowAccessor;
import com.spacecraft.network.payload.EntityShipAttachPayload;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.EntityTrackingEvents;
import net.fabricmc.fabric.api.networking.v1.PlayerLookup;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Flèches et tridents plantés dans un vaisseau (serveur, docs/PROJECTILES_DESIGN.md §4). À l'impact ({@link #plant}, mixin C25,
 * après {@code AbstractArrow#onHitBlock} vanilla : plantée, immobile, son et tremblement), la flèche reçoit une attache
 * ({@link ShipAttachable} : la poussée des coques, les déplacements vanilla et la dérive dans le vide la laissent), une ancre
 * persistante ({@link ModAttachments#SHIP_STUCK}) et est diffusée aux clients ({@link EntityShipAttachPayload#STUCK}). Vanilla ne la
 * fait pas tomber tant qu'elle est tenue (C25, {@code shouldFall}) ; la disparition (1 200 ticks) et le ramassage restent vanilla.
 *
 * <p>En fin de tick (après la physique), chaque flèche tenue est replacée à la pose du vaisseau ; elle est relâchée :
 * <ul>
 *   <li>sans bruit, si elle passe en {@code noPhysics} (trident de Loyauté qui revient) ;</li>
 *   <li>en tombant ({@code startFalling}), quand son bloc n'a plus de forme de collision et qu'aucune scission ou fusion ne l'a
 *       emporté ailleurs ({@code ShipRegistry#resolve}, puis recherche du vaisseau qui porte maintenant le point) ;</li>
 *   <li>en tombant, quand son vaisseau manque depuis {@value #WAIT_TICKS} ticks (déchargé, changé de dimension, détruit).</li>
 * </ul>
 * Rechargée, une flèche ancrée attend son vaisseau ({@value #WAIT_TICKS} ticks au plus), puis s'y rattache si elle est à moins de
 * {@value #RESTORE_TOLERANCE} bloc du point attendu, sinon tombe.
 *
 * <p>Un vaisseau tient au plus {@value #MAX_PER_SHIP} flèches : au-delà, la plus anciennement tenue tombe (revue, M12 ; une flèche
 * emportée par une scission ou une fusion compte comme tenue à son arrivée).
 */
public final class StuckProjectiles {
	/** Attente bornée d'un vaisseau absent (ticks). */
	public static final int WAIT_TICKS = 200;
	/** Écart toléré entre la flèche rechargée et son point sur le vaisseau retrouvé (blocs), comme les entités embarquées. */
	public static final double RESTORE_TOLERANCE = 2.0;
	/** Flèches plantées au plus par vaisseau : au-delà, la plus ancienne tombe (revue, M12). */
	public static final int MAX_PER_SHIP = 256;
	/** Recul de la flèche hors de la face, repère local (comme vanilla : 0,05 par axe, dans le sens opposé au vol). */
	private static final double BACK_OFF = 0.05;

	private static final Map<ServerLevel, LevelState> LEVELS = new IdentityHashMap<>();

	private StuckProjectiles() {
	}

	/** Flèche tenue (ou en attente de son vaisseau). */
	private static final class Stuck {
		final AbstractArrow arrow;
		StuckAnchor anchor;
		/** Tick où le vaisseau a manqué pour la première fois (attente) ; {@code Long.MIN_VALUE} : présent. */
		long missingSince = Long.MIN_VALUE;
		/** Dernière pose de placement (rien à refaire si elle n'a pas changé). */
		@Nullable ShipTransform placedPose;
		/** Vaisseau qui la tient (null : rechargée, pas encore rattachée) ; gardé retiré pour lire la cause de son retrait. */
		@Nullable ShipEntity ship;
		/** Vaisseau (UUID) dont la file du plafond la compte, ou null. */
		@Nullable UUID listedIn;

		Stuck(AbstractArrow arrow, StuckAnchor anchor) {
			this.arrow = arrow;
			this.anchor = anchor;
		}
	}

	private static final class LevelState {
		final Map<AbstractArrow, Stuck> stuck = new IdentityHashMap<>();
		final List<Stuck> scratch = new ArrayList<>();
		/** Flèches tenues par vaisseau, de la plus ancienne à la plus récente (plafond {@link #MAX_PER_SHIP}). */
		final Map<UUID, ArrayDeque<Stuck>> byShip = new HashMap<>();
	}

	/** Inscription (initialisation du mod). */
	public static void register() {
		ServerTickEvents.END_LEVEL_TICK.register(StuckProjectiles::endLevelTick);
		ServerEntityEvents.ENTITY_LOAD.register(StuckProjectiles::onEntityLoad);
		ServerEntityEvents.ENTITY_UNLOAD.register(StuckProjectiles::onEntityUnload);
		EntityTrackingEvents.START_TRACKING.register(StuckProjectiles::onStartTracking);
		ServerLevelEvents.UNLOAD.register((server, level) -> LEVELS.remove(level));
	}

	// --- Consultation (tests) ----------------------------------------------------------------

	/** Vrai si la flèche est tenue par un vaisseau présent. */
	public static boolean isStuck(Entity entity) {
		ShipAttachment attachment = ShipAttachable.of(entity);
		return attachment != null && attachment.shipId >= 0 && entity.hasAttached(ModAttachments.SHIP_STUCK);
	}

	/** Vrai si la flèche est tenue, ou ancrée et en attente de son vaisseau : vanilla ne la fait pas tomber (C25). */
	public static boolean holds(AbstractArrow arrow) {
		return ShipAttachable.isAttached(arrow) || arrow.hasAttached(ModAttachments.SHIP_STUCK);
	}

	/** Nombre de flèches suivies dans le niveau (tenues et en attente). */
	public static int count(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		return state == null ? 0 : state.stuck.size();
	}

	// --- Impact ------------------------------------------------------------------------------

	/**
	 * Mixin C25, à la fin de {@code AbstractArrow#onHitBlock} (serveur) : la flèche, plantée par vanilla, est tenue par le vaisseau
	 * touché, reculée hors de la face dans son repère, orientée selon son vol relatif.
	 */
	public static void plant(AbstractArrow arrow, ShipBlockHitResult hit) {
		if (!(arrow.level() instanceof ServerLevel level) || arrow.isRemoved() || !((AbstractArrowAccessor) arrow).spacecraft$isInGround()) {
			return;
		}
		ShipEntity ship = hit.ship();
		if (ship.isRemoved()) {
			return;
		}
		Vec3 direction = hit.localDirection();
		Vec3 local = hit.localLocation().subtract(Math.signum(direction.x) * BACK_OFF, Math.signum(direction.y) * BACK_OFF,
			Math.signum(direction.z) * BACK_OFF);
		StuckAnchor anchor = new StuckAnchor(ship.getUUID(), local, direction, hit.localPos());
		LevelState state = LEVELS.computeIfAbsent(level, l -> new LevelState());
		Stuck previous = state.stuck.get(arrow);
		if (previous != null) {
			forget(state, previous);
		}
		Stuck stuck = new Stuck(arrow, anchor);
		state.stuck.put(arrow, stuck);
		bind(level, state, stuck, ship, hit.pose());
	}

	/**
	 * Tient la flèche par le vaisseau {@code ship} à l'ancre courante, placée à la pose {@code pose}, et diffuse l'état ; plafond du
	 * vaisseau appliqué ({@link #list}).
	 */
	private static void bind(ServerLevel level, LevelState state, Stuck stuck, ShipEntity ship, ShipTransform pose) {
		AbstractArrow arrow = stuck.arrow;
		StuckAnchor anchor = stuck.anchor;
		float yaw = StuckOrientation.yaw(anchor.localDirection());
		float pitch = StuckOrientation.pitch(anchor.localDirection());
		ShipAttachable.set(arrow, new ShipAttachment(ship.getId(), ship.getUUID(), anchor.local(), yaw, pitch));
		arrow.setAttached(ModAttachments.SHIP_STUCK, anchor);
		stuck.ship = ship;
		stuck.missingSince = Long.MIN_VALUE;
		stuck.placedPose = null;
		place(stuck, pose);
		send(arrow, payload(arrow, ship.getId(), anchor, level.getGameTime()));
		list(level, state, stuck, ship.getUUID());
	}

	/**
	 * Compte la flèche dans la file du vaisseau {@code ship} (à la fin, la plus récente) ; au-delà de {@value #MAX_PER_SHIP}, les
	 * plus anciennes tombent.
	 */
	private static void list(ServerLevel level, LevelState state, Stuck stuck, UUID ship) {
		if (ship.equals(stuck.listedIn)) {
			return;
		}
		unlist(state, stuck);
		ArrayDeque<Stuck> held = state.byShip.computeIfAbsent(ship, id -> new ArrayDeque<>());
		held.addLast(stuck);
		stuck.listedIn = ship;
		while (held.size() > MAX_PER_SHIP) {
			release(level, state, held.peekFirst(), true);
		}
	}

	/** Retire la flèche de la file de son vaisseau. */
	private static void unlist(LevelState state, Stuck stuck) {
		UUID ship = stuck.listedIn;
		if (ship == null) {
			return;
		}
		stuck.listedIn = null;
		ArrayDeque<Stuck> held = state.byShip.get(ship);
		if (held != null) {
			held.remove(stuck);
			if (held.isEmpty()) {
				state.byShip.remove(ship);
			}
		}
	}

	/** Oublie la flèche (retirée, déchargée, relâchée). */
	private static void forget(LevelState state, Stuck stuck) {
		state.stuck.remove(stuck.arrow, stuck);
		unlist(state, stuck);
	}

	/** Position et orientation monde de la flèche à la pose {@code pose}. */
	private static void place(Stuck stuck, ShipTransform pose) {
		if (pose.equals(stuck.placedPose)) {
			return;
		}
		AbstractArrow arrow = stuck.arrow;
		Vec3 world = pose.toWorld(stuck.anchor.local());
		arrow.setPos(world.x, world.y, world.z);
		arrow.setDeltaMovement(Vec3.ZERO);
		Vec3 direction = pose.toWorldDir(stuck.anchor.localDirection());
		float yaw = StuckOrientation.yaw(direction);
		float pitch = StuckOrientation.pitch(direction);
		arrow.setYRot(yaw);
		arrow.setXRot(pitch);
		arrow.yRotO = yaw;
		arrow.xRotO = pitch;
		stuck.placedPose = pose;
	}

	// --- Fin de tick -------------------------------------------------------------------------

	/** Après la physique (phase par défaut, comme les entités embarquées) : placement, relâche, réancrage, attente. */
	private static void endLevelTick(ServerLevel level) {
		LevelState state = LEVELS.get(level);
		if (state == null || state.stuck.isEmpty()) {
			return;
		}
		long start = System.nanoTime();
		long now = level.getGameTime();
		List<Stuck> all = state.scratch;
		all.addAll(state.stuck.values());
		try {
			for (Stuck stuck : all) {
				try {
					update(level, state, stuck, now);
				} catch (RuntimeException e) {
					// Une flèche en défaut ne bloque pas les autres : relâchée, signalée.
					SpaceCraft.LOGGER.error("Flèche plantée {} : mise à jour impossible, relâchée", stuck.arrow, e);
					release(level, state, stuck, true);
				}
			}
		} finally {
			all.clear();
			ShipProjectiles.addNanos(level, System.nanoTime() - start);
		}
	}

	private static void update(ServerLevel level, LevelState state, Stuck stuck, long now) {
		AbstractArrow arrow = stuck.arrow;
		if (state.stuck.get(arrow) != stuck) {
			// Relâchée plus tôt dans ce tick (plafond d'un vaisseau).
			return;
		}
		if (arrow.isRemoved() || arrow.level() != level) {
			forget(state, stuck);
			return;
		}
		if (arrow.isNoPhysics()) {
			// Trident de Loyauté : il revient de lui-même (il s'est déjà déplacé ce tick).
			release(level, state, stuck, false);
			return;
		}
		ShipEntity held = stuck.ship;
		ShipEntity ship = held != null && !held.isRemoved() ? held : usableShip(level, stuck.anchor.ship());
		if (ship == null) {
			missing(level, state, stuck, held, now);
			return;
		}
		if (ship.isUnreadable()) {
			// Vaisseau illisible (figé) : la flèche reste où elle est.
			return;
		}
		ShipAttachment attachment = ShipAttachable.of(arrow);
		if (ship != held || attachment == null || attachment.shipId != ship.getId()) {
			// Rechargée, vaisseau rechargé (nouvelle instance), ou attache retirée par ailleurs : reprise au même point si elle y est.
			restore(level, state, stuck, ship, stuck.anchor);
			return;
		}
		if (holdsArrow(ship.getStorage(), stuck.anchor.block())) {
			place(stuck, ship.getTransform());
			return;
		}
		// Bloc parti (cassé, détruit, désassemblé, emporté par une scission) : suivi ailleurs, sinon elle tombe.
		if (!relocated(level, state, stuck, now, false) && !searched(level, state, stuck, ship)) {
			release(level, state, stuck, true);
		}
	}

	/**
	 * Vaisseau absent. Retiré pour de bon (fusion, destruction, désassemblage, autre dimension) : la flèche suit son bloc ailleurs ou
	 * tombe. Déchargé (ou jamais vu : flèche rechargée), il peut revenir : attente bornée, puis relocalisation éventuelle, puis chute.
	 */
	private static void missing(ServerLevel level, LevelState state, Stuck stuck, @Nullable ShipEntity gone, long now) {
		Entity.RemovalReason reason = gone == null ? null : gone.getRemovalReason();
		boolean mayReturn = reason == null || reason == Entity.RemovalReason.UNLOADED_TO_CHUNK || reason == Entity.RemovalReason.UNLOADED_WITH_PLAYER;
		if (!mayReturn) {
			if (!relocated(level, state, stuck, now, false) && !searched(level, state, stuck, gone)) {
				release(level, state, stuck, true);
			}
			return;
		}
		if (stuck.missingSince == Long.MIN_VALUE) {
			stuck.missingSince = now;
		}
		if (now - stuck.missingSince >= WAIT_TICKS && !relocated(level, state, stuck, now, true)) {
			release(level, state, stuck, true);
		}
	}

	/** Vaisseau {@code id} s'il est chargé et utilisable, sinon null. */
	private static @Nullable ShipEntity usableShip(ServerLevel level, UUID id) {
		return level.getEntity(id) instanceof ShipEntity ship && !ship.isRemoved() && !ship.isStaleCopy() ? ship : null;
	}

	/** Le bloc local a-t-il une forme de collision (de quoi tenir une flèche) ? */
	private static boolean holdsArrow(ShipBlockStorage storage, BlockPos block) {
		BlockState state = storage.getBlockState(block.getX(), block.getY(), block.getZ());
		return !state.isAir() && !state.getCollisionShape(EmptyBlockGetter.INSTANCE, block).isEmpty();
	}

	/**
	 * Rechargée : rattachée au vaisseau retrouvé à l'ancre {@code anchor} si son bloc la tient et qu'elle est près de son point
	 * ({@value #RESTORE_TOLERANCE} bloc), sinon elle tombe.
	 */
	private static void restore(ServerLevel level, LevelState state, Stuck stuck, ShipEntity ship, StuckAnchor anchor) {
		ShipTransform pose = ship.getTransform();
		if (!holdsArrow(ship.getStorage(), anchor.block()) || pose.toWorld(anchor.local()).distanceTo(stuck.arrow.position()) > RESTORE_TOLERANCE) {
			release(level, state, stuck, true);
			return;
		}
		stuck.anchor = anchor;
		bind(level, state, stuck, ship, pose);
	}

	/**
	 * Le bloc a-t-il été emporté ailleurs par une relocalisation enregistrée (scission, fusion : {@code ShipRegistry#resolve},
	 * appelé seulement quand le bloc a quitté son vaisseau, ou que celui-ci a disparu) ? Rattachée au vaisseau d'arrivée si le bloc
	 * correspondant la tient ; {@code reloaded} : flèche rechargée, à moins de {@value #RESTORE_TOLERANCE} bloc de son nouveau point.
	 */
	private static boolean relocated(ServerLevel level, LevelState state, Stuck stuck, long now, boolean reloaded) {
		StuckAnchor anchor = stuck.anchor;
		ShipRegistry.Resolution resolution = ShipRegistry.get(level.getServer()).resolve(anchor.ship(), anchor.block(), now);
		ShipEntity target = resolution == null ? null : usableShip(level, resolution.ship());
		if (target == null || target.isUnreadable()) {
			return false;
		}
		StuckAnchor moved = new StuckAnchor(target.getUUID(), resolution.mapping().apply(anchor.local()),
			resolution.mapping().applyDirection(anchor.localDirection()), resolution.apply(anchor.block()));
		if (reloaded) {
			restore(level, state, stuck, target, moved);
			return true;
		}
		if (!holdsArrow(target.getStorage(), moved.block())) {
			return false;
		}
		stuck.anchor = moved;
		bind(level, state, stuck, target, target.getTransform());
		return true;
	}

	/**
	 * Repli de {@link #relocated} : un autre vaisseau porte-t-il maintenant, à sa pose de fin de tick, le point monde du bloc (à la
	 * dernière pose de placement) ? Rattachée à lui, même point et même direction monde.
	 */
	private static boolean searched(ServerLevel level, LevelState state, Stuck stuck, @Nullable ShipEntity previous) {
		ShipTransform last = stuck.placedPose;
		if (last == null) {
			return false;
		}
		StuckAnchor anchor = stuck.anchor;
		Vec3 center = last.toWorld(Vec3.atCenterOf(anchor.block()));
		for (ShipEntity candidate : ShipManager.get(level).intersecting(new AABB(center, center).inflate(0.5))) {
			if (candidate == previous || candidate.isRemoved() || candidate.isUnreadable() || candidate.isStaleCopy()) {
				continue;
			}
			ShipTransform pose = candidate.getTransform();
			BlockPos block = BlockPos.containing(pose.toLocal(center));
			if (holdsArrow(candidate.getStorage(), block)) {
				stuck.anchor = new StuckAnchor(candidate.getUUID(), pose.toLocal(last.toWorld(anchor.local())),
					pose.toLocalDir(last.toWorldDir(anchor.localDirection())), block);
				bind(level, state, stuck, candidate, pose);
				return true;
			}
		}
		return false;
	}

	/** Relâche : plus d'attache ni d'ancre, diffusion du détachement ; {@code fall} : elle tombe comme vanilla. */
	private static void release(ServerLevel level, LevelState state, Stuck stuck, boolean fall) {
		AbstractArrow arrow = stuck.arrow;
		forget(state, stuck);
		boolean wasAttached = ShipAttachable.isAttached(arrow);
		ShipAttachable.set(arrow, null);
		arrow.removeAttached(ModAttachments.SHIP_STUCK);
		if (fall && !arrow.isRemoved() && ((AbstractArrowAccessor) arrow).spacecraft$isInGround()) {
			((AbstractArrowAccessor) arrow).spacecraft$startFalling();
			arrow.hurtMarked = true;
		}
		if (wasAttached) {
			send(arrow, EntityShipAttachPayload.detached(arrow.getId(), level.getGameTime()));
		}
	}

	// --- Chargement, suivi ---------------------------------------------------------------------

	/** Flèche ancrée rechargée : elle attend son vaisseau (passe de fin de tick). */
	private static void onEntityLoad(Entity entity, ServerLevel level) {
		if (!(entity instanceof AbstractArrow arrow)) {
			return;
		}
		StuckAnchor anchor = arrow.getAttached(ModAttachments.SHIP_STUCK);
		if (anchor == null || ShipAttachable.isAttached(arrow)) {
			return;
		}
		LevelState state = LEVELS.computeIfAbsent(level, l -> new LevelState());
		state.stuck.put(arrow, new Stuck(arrow, anchor));
	}

	/** Déchargée ou retirée : oubliée (l'ancre reste sauvegardée avec elle). */
	private static void onEntityUnload(Entity entity, ServerLevel level) {
		if (entity instanceof AbstractArrow arrow) {
			LevelState state = LEVELS.get(level);
			Stuck stuck = state == null ? null : state.stuck.get(arrow);
			if (stuck != null) {
				forget(state, stuck);
			}
		}
	}

	/** Un joueur commence à suivre une flèche tenue : il reçoit son état. */
	private static void onStartTracking(Entity entity, ServerPlayer observer) {
		if (!(entity instanceof AbstractArrow arrow)) {
			return;
		}
		ShipAttachment attachment = ShipAttachable.of(arrow);
		StuckAnchor anchor = arrow.getAttached(ModAttachments.SHIP_STUCK);
		if (attachment != null && attachment.shipId >= 0 && anchor != null && ServerPlayNetworking.canSend(observer, EntityShipAttachPayload.TYPE)) {
			ServerPlayNetworking.send(observer, payload(arrow, attachment.shipId, anchor, arrow.level().getGameTime()));
		}
	}

	private static EntityShipAttachPayload payload(AbstractArrow arrow, int shipId, StuckAnchor anchor, long tick) {
		return EntityShipAttachPayload.stuck(arrow.getId(), shipId, tick, anchor.local(), StuckOrientation.yaw(anchor.localDirection()),
			StuckOrientation.pitch(anchor.localDirection()));
	}

	private static void send(Entity entity, EntityShipAttachPayload payload) {
		for (ServerPlayer observer : PlayerLookup.tracking(entity)) {
			if (ServerPlayNetworking.canSend(observer, EntityShipAttachPayload.TYPE)) {
				ServerPlayNetworking.send(observer, payload);
			}
		}
	}
}
