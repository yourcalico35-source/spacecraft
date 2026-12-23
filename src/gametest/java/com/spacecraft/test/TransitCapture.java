package com.spacecraft.test;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.CarriedEntities;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.space.orbit.ShipTransfer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.jspecify.annotations.Nullable;

/**
 * Participant de transit de test (P6c, étapes 5 et 6) : relève l'état des vaisseaux suivis à l'instant même du passage, au
 * départ (instantané de {@link ShipTransfer}, avant toute mutation) et à l'arrivée (après la rotation de repère, le placement
 * des occupants et des entités embarquées), dans le tick du transfert. Les assertions « à 1e-9 » comparent donc deux états
 * sans tick de physique entre eux : relu par le test au tick suivant, le vaisseau arrivé aurait déjà avancé, et l'ancien
 * n'existe plus. Filtré par UUID : les tests d'un lot tournent en parallèle ; à fermer en fin de test.
 */
final class TransitCapture implements ShipTransfer.TransitParticipant<TransitCapture.State>, AutoCloseable {
	/**
	 * État d'un vaisseau : niveau, centre de masse, boîte monde des blocs, vitesses (m/s, rad/s), orientation, et pieds
	 * locaux des entités embarquées présentes dans son niveau (à l'arrivée : déjà rattachées, le participant des entités
	 * embarquées étant inscrit avant).
	 */
	record State(ResourceKey<Level> level, Vec3 position, AABB box, Vec3 velocity, Vec3 angularVelocity, Quaterniond rotation,
		List<Vec3> carriedFeet) {
		static State of(ShipEntity ship) {
			ShipTransform pose = ship.getTransform();
			AABB bounds = AttachFrames.localBounds(ship);
			AABB box = bounds == null ? new AABB(ship.position(), ship.position()) : pose.toWorldAabb(bounds);
			List<Vec3> carried = new ArrayList<>();
			for (Entity entity : CarriedEntities.carriedBy(ship)) {
				ShipAttachment attachment = ShipAttachable.of(entity);
				if (attachment != null && entity.level() == ship.level() && !entity.isRemoved()) {
					carried.add(attachment.feet);
				}
			}
			return new State(ship.level().dimension(), ship.position(), box, AttachFrames.toVec3(ship.getVelocity()),
				AttachFrames.toVec3(ship.getAngularVelocity()), new Quaterniond(pose.rotation()), List.copyOf(carried));
		}
	}

	private final Set<UUID> watched = ConcurrentHashMap.newKeySet();
	private final Map<UUID, State> departures = new ConcurrentHashMap<>();
	private final Map<UUID, State> arrivals = new ConcurrentHashMap<>();
	/** Toutes les arrivées relevées de chaque vaisseau, dans l'ordre (passages successifs). */
	private final Map<UUID, List<State>> history = new ConcurrentHashMap<>();

	private TransitCapture() {
	}

	/** Suit ces vaisseaux (inscrit le participant). */
	static TransitCapture watch(UUID... ships) {
		TransitCapture capture = new TransitCapture();
		capture.watched.addAll(Set.of(ships));
		ShipTransfer.registerParticipant(capture);
		return capture;
	}

	/** Oublie les passages déjà relevés (le prochain sera celui qui compte). */
	void clear() {
		departures.clear();
		arrivals.clear();
		history.clear();
	}

	/** Arrivées relevées de ce vaisseau depuis le dernier {@link #clear()}, dans l'ordre : une par passage réussi. */
	List<State> arrivals(UUID ship) {
		List<State> states = history.get(ship);
		return states == null ? List.of() : List.copyOf(states);
	}

	@Nullable State departure(UUID ship) {
		return departures.get(ship);
	}

	@Nullable State arrival(UUID ship) {
		return arrivals.get(ship);
	}

	@Override
	public @Nullable State snapshot(ShipEntity ship) {
		if (!watched.contains(ship.getUUID())) {
			return null;
		}
		State state = State.of(ship);
		departures.put(ship.getUUID(), state);
		return state;
	}

	@Override
	public void restore(ShipEntity newShip, State snapshot) {
		State arrival = State.of(newShip);
		arrivals.put(newShip.getUUID(), arrival);
		history.computeIfAbsent(newShip.getUUID(), uuid -> new CopyOnWriteArrayList<>()).add(arrival);
	}

	@Override
	public void close() {
		ShipTransfer.unregisterParticipant(this);
	}
}
