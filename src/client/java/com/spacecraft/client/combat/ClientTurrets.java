package com.spacecraft.client.combat;

import com.spacecraft.combat.TurretAim;
import com.spacecraft.network.payload.TurretStatePayload;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;

/**
 * Orientation des têtes de tourelle côté client (P9_DESIGN §8.5) : dernier état reçu ({@code TurretStatePayload}) par tourelle
 * (vaisseau, position de grille), interpolé sur l'intervalle d'envoi du serveur (2 ticks) depuis l'orientation affichée à la
 * réception : la tête tourne sans à-coups. Une tourelle sans nouvelles depuis {@value #FORGET_TICKS} ticks est oubliée (le
 * serveur envoie un battement par seconde). Fil du client.
 */
public final class ClientTurrets {
	/** Durée d'interpolation : l'intervalle d'envoi en mouvement. */
	private static final double LERP_TICKS = 2.0;
	private static final long FORGET_TICKS = 100;

	public record Key(int shipId, BlockPos pos) {
	}

	/** État d'une tourelle : départ et arrivée de l'interpolation (temps en ticks client fractionnaires). */
	public static final class State {
		float yaw0;
		float pitch0;
		float yaw1;
		float pitch1;
		double t0;
		double t1;
		boolean firing;
		long received;

		/** Lacet et tangage affichés au temps {@code time}. */
		public TurretAim.Angles at(double time) {
			double k = t1 > t0 ? Mth.clamp((time - t0) / (t1 - t0), 0.0, 1.0) : 1.0;
			double yaw = yaw0 + TurretAim.wrap(yaw1 - yaw0) * k;
			return new TurretAim.Angles(TurretAim.wrap(yaw), Mth.lerp(k, pitch0, pitch1));
		}

		public boolean firing() {
			return firing;
		}
	}

	private static final Map<Key, State> STATES = new HashMap<>();

	private ClientTurrets() {
	}

	static void accept(TurretStatePayload payload, double now, long tick) {
		for (TurretStatePayload.Entry entry : payload.entries()) {
			Key key = new Key(entry.shipId(), entry.pos());
			State state = STATES.get(key);
			if (state == null) {
				state = new State();
				state.yaw0 = entry.yaw();
				state.pitch0 = entry.pitch();
				state.t0 = now;
				STATES.put(key, state);
			} else {
				TurretAim.Angles shown = state.at(now);
				state.yaw0 = (float) shown.yaw();
				state.pitch0 = (float) shown.pitch();
				state.t0 = now;
			}
			state.yaw1 = entry.yaw();
			state.pitch1 = entry.pitch();
			state.t1 = now + LERP_TICKS;
			state.firing = entry.firing();
			state.received = tick;
		}
	}

	/** Tourelles d'un vaisseau ({@code shipId}), ou du monde ({@code TurretStatePayload#WORLD}). */
	public static List<Map.Entry<Key, State>> of(int shipId) {
		List<Map.Entry<Key, State>> result = new ArrayList<>();
		for (Map.Entry<Key, State> entry : STATES.entrySet()) {
			if (entry.getKey().shipId() == shipId) {
				result.add(entry);
			}
		}
		return result;
	}

	/** État d'une tourelle (tests), ou null. */
	public static State get(int shipId, BlockPos pos) {
		return STATES.get(new Key(shipId, pos));
	}

	static void prune(long tick) {
		Iterator<State> iterator = STATES.values().iterator();
		while (iterator.hasNext()) {
			State state = iterator.next();
			if (tick - state.received > FORGET_TICKS || tick < state.received) {
				iterator.remove();
			}
		}
	}

	static void clear() {
		STATES.clear();
	}
}
