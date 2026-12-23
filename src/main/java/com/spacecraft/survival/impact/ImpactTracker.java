package com.spacecraft.survival.impact;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Suivi des chocs d'un joueur dans un repère (le monde, ou le repère local d'un vaisseau), partie pure : un échantillon de
 * vitesse par position reçue (un tick client), les contacts trouvés par le serveur à la position reçue (blocs du monde, coques
 * de vaisseaux), et la variation de vitesse d'un choc.
 *
 * <ul>
 *   <li><b>Approche</b> d'un contact : {@link ImpactHistory#approach}, vitesse relative à la surface d'avant le contact (le
 *       tick du contact est souvent partiel : le joueur s'arrête en cours de tick), freinage possible déduit.</li>
 *   <li><b>Épisode</b> : un contact qui prolonge celui de l'échantillon précédent dans la même direction (appui, glissade,
 *       joueur collé à un mur, tick partiel suivi de l'arrêt) n'est pas un nouveau choc.</li>
 *   <li><b>Surface en mouvement</b> (coque d'un vaisseau qui bouge, vue par le client avec un retard que le serveur estime) :
 *       le choc n'est retenu qu'à l'échantillon suivant, si la vitesse relative à la coque a réellement chuté d'au moins
 *       {@link #CONFIRM_SHARE} de l'approche (le joueur a été arrêté ou emporté par la coque). Un client immobile n'envoie
 *       plus de position : l'appelant soumet alors un échantillon immobile. En approche d'une coque en mouvement, le joueur
 *       touche souvent d'abord une pose trop ancienne ou trop récente de l'historique : le choc n'est pas confirmé (il file
 *       toujours) et le contact suivant est réexaminé, jusqu'à l'arrêt réel.</li>
 *   <li><b>Choc</b> : somme vectorielle des approches des contacts du tick (un coin compte ses deux faces). Après un choc,
 *       l'historique repart de la vitesse d'après le choc (composante d'approche retirée) : le même élan ne compte qu'une fois.</li>
 *   <li><b>Part propre</b> (audit de sécurité du 2026-12-05, 4.H4) : le même choc compté avec l'approche qu'aurait eue le joueur
 *       contre une surface immobile (son propre élan, borné à l'approche) ; la différence vient de la coque qui bouge, dont le
 *       vaisseau ({@link Contact#source}) répond.</li>
 * </ul>
 */
public final class ImpactTracker {
	/** Part de l'approche qu'une coque en mouvement doit avoir retirée à l'échantillon suivant pour confirmer un choc. */
	public static final double CONFIRM_SHARE = 0.5;
	/** Indices d'épisode : 6 directions par repère. */
	public static final int EPISODES = 6;

	/**
	 * Contact trouvé à la position reçue.
	 *
	 * @param direction       direction unitaire de la boîte vers la surface, repère de l'échantillon
	 * @param surfaceVelocity vitesse de la surface (blocs/tick, même repère), nulle pour un bloc immobile
	 * @param episode         indice d'épisode (direction d'axe dominante, 0 à 5)
	 * @param moving          surface en mouvement : choc confirmé à l'échantillon suivant
	 * @param multiplier      facteur des dégâts de la surface (bloc de slime 0, botte de foin 0,2…)
	 * @param source          vaisseau de la coque en mouvement (UUID), ou null (bloc du monde, coque au repos)
	 */
	public record Contact(Vec3 direction, Vec3 surfaceVelocity, int episode, boolean moving, float multiplier, @Nullable UUID source) {
		public Contact(Vec3 direction, Vec3 surfaceVelocity, int episode, boolean moving, float multiplier) {
			this(direction, surfaceVelocity, episode, moving, multiplier, null);
		}
	}

	/**
	 * Choc d'un échantillon.
	 *
	 * @param speedChange    variation de vitesse (m/s)
	 * @param multiplier     facteur des dégâts de la surface la plus heurtée
	 * @param direction      direction du choc (unitaire, repère de l'échantillon)
	 * @param ownSpeedChange part propre de la variation de vitesse (m/s, au plus {@code speedChange}) : le même choc avec l'élan du
	 *                       joueur seul, contre des surfaces immobiles
	 * @param source         vaisseau en mouvement qui apporte la plus grande part du choc (UUID), ou null
	 */
	public record Impact(double speedChange, float multiplier, Vec3 direction, double ownSpeedChange, @Nullable UUID source) {
		public Impact(double speedChange, float multiplier, Vec3 direction) {
			this(speedChange, multiplier, direction, speedChange, null);
		}
	}

	/** Choc d'une coque en attente : approche relative, et part propre ({@link #ownApproach}). */
	private record Pending(Contact contact, double approach, double own, long sample) {
	}

	private final ImpactHistory history;
	private final long[] episodes = new long[EPISODES];
	private final List<Pending> pending = new ArrayList<>(2);
	private long sample;

	public ImpactTracker(int window) {
		history = new ImpactHistory(window);
		Arrays.fill(episodes, Long.MIN_VALUE);
	}

	/** Oublie tout (téléportation, changement de repère, correction) ; le prochain échantillon sert de départ. */
	public void reset() {
		history.clear();
		pending.clear();
		Arrays.fill(episodes, Long.MIN_VALUE);
	}

	/** Repart dans un nouveau repère avec une vitesse déjà convertie (attache, détachement), ou sans historique. */
	public void rebase(@Nullable Vec3 velocity) {
		reset();
		if (velocity != null) {
			history.push(velocity);
		}
	}

	/** Approche estimée de la surface (blocs/tick), à comparer au seuil d'examen avant de chercher le contact. */
	public double approach(Vec3 direction, Vec3 surfaceVelocity, double braking) {
		return history.approach(direction, surfaceVelocity, braking);
	}

	/** Dernière vitesse connue (blocs/tick, repère courant), ou null. */
	public @Nullable Vec3 lastVelocity() {
		return history.last();
	}

	public boolean hasHistory() {
		return !history.isEmpty();
	}

	/** Plus grande vitesse des échantillons gardés (blocs/tick) : borne de l'approche d'une surface immobile. */
	public double maxSpeed() {
		return history.maxSpeed();
	}

	/**
	 * Échantillon dont la décélération s'explique par le monde (toile d'araignée, fluide, échelle, bloc qui ralentit) : aucun
	 * choc, l'historique repart de lui.
	 */
	public void observeExplained(Vec3 velocity) {
		history.clear();
		pending.clear();
		history.push(velocity);
		sample++;
	}

	/**
	 * Échantillon {@code velocity} (blocs/tick) avec les contacts trouvés à sa position ; renvoie le choc retenu, ou null.
	 *
	 * @param braking freinage maximal sans contact par tick ({@link ImpactModel#braking})
	 */
	public @Nullable Impact observe(Vec3 velocity, List<Contact> contacts, double braking) {
		List<Contact> hits = new ArrayList<>(2);
		List<Double> approaches = new ArrayList<>(2);
		List<Double> owns = new ArrayList<>(2);
		// Chocs en attente d'une coque en mouvement, confirmés par cet échantillon (le suivant celui du contact).
		for (Pending waiting : pending) {
			if (waiting.sample != sample - 1) {
				continue;
			}
			Contact contact = waiting.contact;
			if (relative(velocity, contact) <= CONFIRM_SHARE * waiting.approach) {
				hits.add(contact);
				approaches.add(waiting.approach);
				owns.add(waiting.own);
			} else {
				// Pas confirmé (pose de la coque trop ancienne ou trop récente : le joueur file toujours) : l'épisode est
				// rendu, le contact suivant redevient un choc possible.
				episodes[Math.floorMod(contact.episode, EPISODES)] = Long.MIN_VALUE;
			}
		}
		pending.clear();
		double watched = ImpactModel.watchedApproach();
		for (Contact contact : contacts) {
			int episode = Math.floorMod(contact.episode, EPISODES);
			boolean continued = episodes[episode] == sample - 1 || episodes[episode] == sample;
			episodes[episode] = sample;
			if (continued) {
				continue;
			}
			double approach = history.approach(contact.direction, contact.surfaceVelocity, braking);
			if (approach < watched) {
				continue;
			}
			if (contact.moving) {
				pending.add(new Pending(contact, approach, ownApproach(contact, approach, braking), sample));
			} else {
				hits.add(contact);
				approaches.add(approach);
				owns.add(contact.source == null ? approach : ownApproach(contact, approach, braking));
			}
		}
		Impact impact = null;
		Vec3 after = velocity;
		if (!hits.isEmpty()) {
			Vec3 total = Vec3.ZERO;
			Vec3 ownTotal = Vec3.ZERO;
			double strongest = -1.0;
			float multiplier = 1.0F;
			double largestForeign = 0.0;
			UUID source = null;
			for (int i = 0; i < hits.size(); i++) {
				Contact contact = hits.get(i);
				double approach = approaches.get(i);
				double own = owns.get(i);
				total = total.add(contact.direction.scale(approach));
				ownTotal = ownTotal.add(contact.direction.scale(own));
				if (approach > strongest) {
					strongest = approach;
					multiplier = contact.multiplier;
				}
				if (contact.source != null && approach - own > largestForeign) {
					largestForeign = approach - own;
					source = contact.source;
				}
				// Vitesse d'après le choc : la composante d'approche relative est retirée (tick partiel compris).
				double toward = relative(after, contact);
				if (toward > 0.0) {
					after = after.subtract(contact.direction.scale(toward));
				}
			}
			double length = total.length();
			double speedChange = length * ImpactModel.TICKS_PER_SECOND;
			double ownSpeedChange = source == null ? speedChange : Math.min(speedChange, ownTotal.length() * ImpactModel.TICKS_PER_SECOND);
			impact = new Impact(speedChange, multiplier, length > 0.0 ? total.scale(1.0 / length) : Vec3.ZERO, ownSpeedChange, source);
			history.clear();
		}
		history.push(after);
		sample++;
		return impact;
	}

	/**
	 * Part propre de l'approche {@code approach} d'un contact (blocs/tick) : l'approche du joueur vers la même face si elle était
	 * immobile, bornée à {@code [0, approach]}. Égale à l'approche pour une surface immobile.
	 */
	private double ownApproach(Contact contact, double approach, double braking) {
		if (contact.surfaceVelocity.lengthSqr() == 0.0) {
			return approach;
		}
		double own = history.approach(contact.direction, Vec3.ZERO, braking);
		return Math.clamp(own, 0.0, approach);
	}

	/** Approche relative d'une vitesse vers la surface d'un contact (blocs/tick). */
	private static double relative(Vec3 velocity, Contact contact) {
		return velocity.subtract(contact.surfaceVelocity).dot(contact.direction);
	}

	/** Numéro du prochain échantillon (tests). */
	public long sample() {
		return sample;
	}

	/** Chocs de coque en attente de confirmation (tests). */
	public int pendingCount() {
		return pending.size();
	}
}
