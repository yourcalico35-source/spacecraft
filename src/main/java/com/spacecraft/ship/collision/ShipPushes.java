package com.spacecraft.ship.collision;

import com.spacecraft.ship.ShipEntity;
import java.util.Map;
import java.util.UUID;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Impulsions que les vaisseaux se donnent en se touchant, appuis compris : pousser doucement n'est jamais un choc ({@link ShipImpact}),
 * mais finit par lancer le vaisseau poussé. Relevées par le solveur d'îlot seulement quand quelqu'un les écoute, et seulement pour un corps
 * que la physique déplace.
 */
public final class ShipPushes {
	/** Lecteur des poussées, appelé pendant la physique : copie seulement. */
	@FunctionalInterface
	public interface Listener {
		/** Le vaisseau-repère {@code ship} a reçu ce tick {@code impulse} (N·s, repère du monde, frottement compris) du repère {@code pusher}. */
		void onPush(ShipEntity ship, UUID pusher, Vector3dc impulse);
	}

	private static volatile @Nullable Listener listener;

	private ShipPushes() {
	}

	/** Écoute les poussées à partir du prochain sous-pas, ou ne les relève plus ({@code null}). */
	public static void listen(@Nullable Listener next) {
		listener = next;
	}

	static boolean wanted() {
		return listener != null;
	}

	/** Remet les poussées du tick de ce corps à leur lecteur ; {@code drainImpacts} les efface ensuite. */
	static void dispatch(CollisionBody body, @Nullable ShipEntity ship) {
		Listener reader = listener;
		if (reader == null || ship == null || body.pushes.isEmpty()) {
			return;
		}
		for (Map.Entry<UUID, Vector3d> entry : body.pushes.entrySet()) {
			reader.onPush(ship, entry.getKey(), entry.getValue());
		}
	}
}
