package com.spacecraft.core;

import java.util.HashMap;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Limiteur de débit à fenêtres fixes, commun aux payloads et actions des joueurs (groupes, GPS personnels ;
 * docs/SOCIAL_DESIGN.md) : chaque clé a, pour chaque fenêtre {@link Window} (durée en ticks, nombre permis), un début et un
 * compte. Une demande passe si toutes les fenêtres de la clé ont encore de la place ; elle est alors comptée dans chacune
 * (« 8 par seconde et 60 par minute »). Une fenêtre repart quand sa durée est écoulée depuis son début, ou si l'horloge a
 * reculé (même correctif que {@code RateLimits#consume} : aucun début à {@code Long.MIN_VALUE}, donc aucun débordement).
 *
 * <p>Logique pure (JUnit) : l'horloge est passée à chaque appel ({@code MinecraftServer#getTickCount} côté serveur, qui
 * avance même niveau gelé). Pas de fil : à n'utiliser que depuis le fil du serveur. Les clés sont quelconques (UUID d'un
 * joueur, couple joueur et cible) ; {@link #forget} les retire (déconnexion).
 */
public final class RateLimiter {
	/** Fenêtre : au plus {@code limit} demandes par tranche de {@code ticks} ticks. */
	public record Window(long ticks, int limit) {
		public Window {
			if (ticks <= 0 || limit < 0) {
				throw new IllegalArgumentException("Fenêtre de débit invalide : " + limit + " / " + ticks + " ticks");
			}
		}

		public static Window perSecond(int limit) {
			return new Window(20L, limit);
		}

		public static Window perMinute(int limit) {
			return new Window(1_200L, limit);
		}
	}

	private final Window[] windows;
	/** Par clé : {début, compte} de chaque fenêtre, à la suite. */
	private final Map<Object, long[]> states = new HashMap<>();

	public RateLimiter(Window... windows) {
		if (windows.length == 0) {
			throw new IllegalArgumentException("Limiteur sans fenêtre");
		}
		this.windows = windows.clone();
	}

	/** La demande passe-t-elle ? Si oui, elle est comptée dans toutes les fenêtres de la clé. */
	public boolean tryAcquire(Object key, long now) {
		long[] state = states.computeIfAbsent(key, k -> fresh(now));
		roll(state, now);
		for (int i = 0; i < windows.length; i++) {
			if (state[2 * i + 1] >= windows[i].limit()) {
				return false;
			}
		}
		for (int i = 0; i < windows.length; i++) {
			state[2 * i + 1]++;
		}
		return true;
	}

	/** La demande passerait-elle maintenant (sans la compter) ? */
	public boolean wouldAllow(Object key, long now) {
		long[] state = states.get(key);
		if (state == null) {
			for (Window window : windows) {
				if (window.limit() <= 0) {
					return false;
				}
			}
			return true;
		}
		roll(state, now);
		for (int i = 0; i < windows.length; i++) {
			if (state[2 * i + 1] >= windows[i].limit()) {
				return false;
			}
		}
		return true;
	}

	/** Retire les clés qui satisfont {@code filter} (joueur déconnecté). */
	public void forget(Predicate<Object> filter) {
		states.keySet().removeIf(filter);
	}

	/**
	 * Oublie les clés dont toutes les fenêtres sont échues : elles repartiraient de zéro à la prochaine demande, rien ne change
	 * donc pour le joueur. Sert à borner la mémoire sans oublier un débit à la déconnexion (sinon se reconnecter le remettrait à
	 * zéro : revue de sécurité).
	 */
	public void purgeExpired(long now) {
		states.values().removeIf(state -> {
			for (int i = 0; i < windows.length; i++) {
				long start = state[2 * i];
				if (now >= start && now - start < windows[i].ticks()) {
					return false;
				}
			}
			return true;
		});
	}

	/** Tout oublier (arrêt du serveur, tests). */
	public void clear() {
		states.clear();
	}

	/** Nombre de clés suivies (tests). */
	public int size() {
		return states.size();
	}

	private long[] fresh(long now) {
		long[] state = new long[windows.length * 2];
		for (int i = 0; i < windows.length; i++) {
			state[2 * i] = now;
		}
		return state;
	}

	private void roll(long[] state, long now) {
		for (int i = 0; i < windows.length; i++) {
			long start = state[2 * i];
			if (now < start || now - start >= windows[i].ticks()) {
				state[2 * i] = now;
				state[2 * i + 1] = 0L;
			}
		}
	}
}
