package com.spacecraft.blueprint;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;

/**
 * Plans partagés en mémoire (revue finale de P9, I6) : un plan est immuable, et chaque projecteur en garde une copie dans son
 * NBT ; relue, cette copie est remplacée par l'instance déjà vivante du même plan ({@link BlueprintData#sameAs}) — celle de
 * la bibliothèque ou d'un autre projecteur —, si bien que cent projecteurs chargés du même plan n'en gardent qu'un en
 * mémoire. Références faibles : un plan que plus personne ne tient est oublié. Sûr entre fils (client intégré et serveur).
 */
public final class SharedPlans {
	/** Nettoyage des références mortes toutes les {@value #SWEEP_EVERY} insertions. */
	private static final int SWEEP_EVERY = 64;

	private static final Map<UUID, WeakReference<BlueprintData>> PLANS = new HashMap<>();
	private static int insertions;

	private SharedPlans() {
	}

	/** L'instance partagée de ce plan : celle déjà connue si c'est le même plan, sinon {@code plan}, qui devient la référence. */
	public static synchronized BlueprintData intern(BlueprintData plan) {
		WeakReference<BlueprintData> known = PLANS.get(plan.id());
		BlueprintData live = known == null ? null : known.get();
		if (live != null && live.sameAs(plan)) {
			return live;
		}
		PLANS.put(plan.id(), new WeakReference<>(plan));
		if (++insertions % SWEEP_EVERY == 0) {
			for (Iterator<WeakReference<BlueprintData>> it = PLANS.values().iterator(); it.hasNext(); ) {
				if (it.next().get() == null) {
					it.remove();
				}
			}
		}
		return plan;
	}

	/** Plans encore vivants (tests). */
	public static synchronized int size() {
		int count = 0;
		for (WeakReference<BlueprintData> reference : PLANS.values()) {
			if (reference.get() != null) {
				count++;
			}
		}
		return count;
	}
}
