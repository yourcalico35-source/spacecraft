package com.spacecraft.remote;

import com.spacecraft.ship.ShipEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Ancre d'une vue déportée (REMOTE_CONTROL_DESIGN, lot 3 ; complément D13 §3) : ce que regarde un joueur dont le corps reste ailleurs.
 * {@link RemoteView} centre sur son œil le suivi des chunks et des entités du joueur, et l'ordre d'envoi des chunks.
 *
 * <p>Plusieurs ancres peuvent viser le même joueur : la vue suit la première dans l'ordre de {@link Kind} (une caméra ouverte
 * depuis une session distante l'emporte sur le drone, et la vue revient au drone quand elle se ferme). Ancres : le drone
 * ({@link Drone}, lot 3) et la caméra ({@link Camera}, lot 6 : vue locale ; la vue liée par antenne du lot 6B prendra le genre
 * {@link Kind#LINKED_CAMERA}), sans toucher aux mixins.
 */
public interface ViewAnchor {
	/** Genres d'ancre, par priorité décroissante : la vue suit la première présente. */
	enum Kind {
		/** Caméra liée par antenne (lot 6B) : elle passe avant le drone de la session. */
		LINKED_CAMERA,
		/**
		 * Caméra de la construction du poste ou du drone (vue locale, lot 6, {@link Camera}) : elle passe avant le drone, même si elle
		 * est à bord du vaisseau du joueur (gros vaisseaux : la vue et les envois filtrés suivent la caméra).
		 */
		LOCAL_CAMERA,
		/** Drone d'une session distante ({@link Drone}). */
		DRONE;

		static final Kind[] VALUES = values();
	}

	Kind kind();

	/** Niveau de l'ancre : une vue ne vaut que si le corps du joueur est dans ce niveau. */
	Level level();

	/** Œil de l'ancre (position monde), ou null si elle ne vaut plus (vaisseau retiré) : la vue revient alors au corps. */
	@Nullable Vec3 eye();

	/**
	 * Drone d'une session distante : l'œil est le centre de sa commande à distance {@code control} (position locale), suivi dans la
	 * pose serveur du vaisseau. Le centre de la case suffit : la vue se compte en chunks et en sections.
	 */
	record Drone(ShipEntity ship, BlockPos control) implements ViewAnchor {
		public Drone {
			control = control.immutable();
		}

		@Override
		public Kind kind() {
			return Kind.DRONE;
		}

		@Override
		public Level level() {
			return ship.level();
		}

		@Override
		public @Nullable Vec3 eye() {
			return ship.isRemoved() ? null : ship.getTransform().toWorld(Vec3.atCenterOf(control));
		}
	}

	/**
	 * Caméra (lot 6) : l'œil est celui de la caméra ({@code eyeLocal}, repère de sa grille), suivi dans la pose serveur de son
	 * vaisseau {@code ship} ; null pour une caméra du monde, dont l'œil est fixe. {@code kind} : {@link Kind#LOCAL_CAMERA} ou
	 * {@link Kind#LINKED_CAMERA}.
	 */
	record Camera(Kind kind, Level level, @Nullable ShipEntity ship, BlockPos pos, Vec3 eyeLocal) implements ViewAnchor {
		public Camera {
			if (kind == Kind.DRONE) {
				throw new IllegalArgumentException("Une caméra n'est pas une ancre de drone");
			}
			pos = pos.immutable();
		}

		@Override
		public @Nullable Vec3 eye() {
			if (ship == null) {
				return eyeLocal;
			}
			return ship.isRemoved() ? null : ship.getTransform().toWorld(eyeLocal);
		}
	}
}
