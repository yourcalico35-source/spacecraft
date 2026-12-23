package com.spacecraft.client.ship;

import com.spacecraft.network.payload.ShipJointValuesPayload;
import com.spacecraft.ship.physics.ShipPhysics;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.ArrayDeque;
import java.util.Iterator;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;

/**
 * Valeurs des articulations côté client (P9_DESIGN §5.10) : pour chaque articulation (identifiant d'exécution du serveur),
 * chronologie {@code (tick serveur, θ, θ̇)} reçue par {@link ShipJointValuesPayload} (et amorcée par la composition du
 * groupe). La valeur est échantillonnée au tick de lecture des poses ({@code ClientShipState#playbackTick}, même retard
 * que les poses) : interpolation linéaire entre deux échantillons, extrapolation par θ̇ au-delà du plus récent (au plus
 * {@value ClientShipState#MAX_EXTRAPOLATION_TICKS} ticks). {@code ClientDocking} compose avec elle les transformations des
 * membres : la tête reste exactement articulée sur sa base à toute fraction d'image. Thread du client.
 */
public final class ClientJoints {
	private static final int MAX_SAMPLES = 64;

	/** Échantillon d'une articulation. */
	private record Sample(long tick, double value, float rate) {
	}

	private static final Int2ObjectMap<ArrayDeque<Sample>> TIMELINES = new Int2ObjectOpenHashMap<>();

	private ClientJoints() {
	}

	/** Réception et nettoyage ; à appeler une fois à l'initialisation du client. */
	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(ShipJointValuesPayload.TYPE, (payload, context) -> accept(payload));
		ClientPlayConnectionEvents.JOIN.register((listener, sender, client) -> TIMELINES.clear());
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(TIMELINES::clear));
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> TIMELINES.clear());
	}

	public static void accept(ShipJointValuesPayload payload) {
		for (ShipJointValuesPayload.Entry entry : payload.entries()) {
			add(entry.jointId(), payload.tick(), entry.value(), entry.rate());
		}
	}

	/** Amorce la chronologie d'une articulation (composition du groupe : valeur au tick du payload). */
	public static void seed(int jointId, long tick, double value, float rate) {
		add(jointId, tick, value, rate);
	}

	/** Oublie une articulation (groupe dissous ou recomposé). */
	public static void forget(int jointId) {
		TIMELINES.remove(jointId);
	}

	/** Une chronologie existe pour cette articulation. */
	public static boolean known(int jointId) {
		return TIMELINES.containsKey(jointId);
	}

	private static void add(int jointId, long tick, double value, float rate) {
		ArrayDeque<Sample> samples = TIMELINES.computeIfAbsent(jointId, id -> new ArrayDeque<>());
		Sample sample = new Sample(tick, value, rate);
		Sample last = samples.peekLast();
		if (last == null || tick > last.tick()) {
			samples.addLast(sample);
		} else if (tick == last.tick()) {
			samples.pollLast();
			samples.addLast(sample);
		} else {
			// Arrivée désordonnée (rare) : insertion triée.
			ArrayDeque<Sample> sorted = new ArrayDeque<>(samples.size() + 1);
			boolean inserted = false;
			for (Sample existing : samples) {
				if (!inserted && tick <= existing.tick()) {
					sorted.addLast(sample);
					inserted = true;
					if (tick == existing.tick()) {
						continue;
					}
				}
				sorted.addLast(existing);
			}
			samples.clear();
			samples.addAll(sorted);
		}
		while (samples.size() > MAX_SAMPLES) {
			samples.removeFirst();
		}
	}

	/** Valeur de l'articulation au tick serveur (fractionnaire) {@code tick}, ou {@code fallback} sans échantillon. */
	public static double valueAt(int jointId, double tick, double fallback) {
		ArrayDeque<Sample> samples = TIMELINES.get(jointId);
		if (samples == null || samples.isEmpty() || Double.isNaN(tick)) {
			return fallback;
		}
		Sample newest = samples.peekLast();
		if (tick >= newest.tick()) {
			double ahead = Math.min(tick - newest.tick(), ClientShipState.MAX_EXTRAPOLATION_TICKS);
			return newest.value() + newest.rate() * ahead * ShipPhysics.TICK_SECONDS;
		}
		Sample after = null;
		Iterator<Sample> descending = samples.descendingIterator();
		while (descending.hasNext()) {
			Sample before = descending.next();
			if (before.tick() <= tick) {
				double t = (tick - before.tick()) / (double) (after.tick() - before.tick());
				return before.value() + (after.value() - before.value()) * t;
			}
			after = before;
		}
		return samples.peekFirst().value();
	}

	/** Vitesse articulaire la plus récente reçue (0 sans échantillon). */
	public static double rateAt(int jointId, double tick) {
		ArrayDeque<Sample> samples = TIMELINES.get(jointId);
		if (samples == null || samples.isEmpty()) {
			return 0.0;
		}
		Sample chosen = samples.peekFirst();
		for (Sample sample : samples) {
			if (sample.tick() <= tick) {
				chosen = sample;
			}
		}
		return chosen.rate();
	}
}
