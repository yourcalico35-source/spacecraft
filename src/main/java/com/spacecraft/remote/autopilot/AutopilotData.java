package com.spacecraft.remote.autopilot;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.gps.personal.GpsCoordinates;
import com.spacecraft.ship.ShipSettings;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.UUIDUtil;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Réglages et état du pilote automatique d'une commande à distance (REMOTE_CONTROL_DESIGN, lot 5, étape 9), sauvegardés dans son NBT
 * ({@link #CODEC}, clé {@code autopilot}) : engagé, mode, vitesse maximale (de {@value #MIN_SPEED} m/s à
 * {@code ShipSettings.maxLinearSpeed}), points ({@value #MAX_POINTS} au plus, avec leur dimension), point courant et sens, raison
 * de la dernière coupure, joueur qui l'a engagé (plafond d'un drone sans propriétaire, annonces) et vaisseau sur lequel il l'a été
 * (revue du lot 5, I-4 : des données copiées sur un autre vaisseau ne repartent pas). Immuable : chaque changement donne une nouvelle
 * valeur. Champs facultatifs à la lecture (ajouts futurs). Mode cible (lot 7) : la cible est le verrou de la commande, sauvegardé à
 * part ({@code RemoteControlBlockEntity#TARGET_LOCK_KEY}) ; il reste engagé sans point.
 *
 * <p>Mode de parcours (revue du lot 7, I-a) : {@code routeMode}, jamais {@link AutopilotMode#TARGET}, est celui que l'écran montre et
 * que reprend le pilote automatique ; {@code mode} vaut {@code TARGET} seulement pendant une attaque. Seule l'attaque engage le mode
 * cible ({@link #withMode} garde alors le mode de parcours) ; toute coupure ({@link #disengage}) rétablit le mode de parcours, et le
 * point courant n'a pas bougé : le parcours reprend où il en était.
 *
 * <p>Points relus (revue du lot 5, M-1) : un point aux coordonnées non finies ou hors des bornes des points GPS
 * ({@link GpsCoordinates#inBounds} : |x| et |z| ≤ 30 000 000, |y| ≤ 100 000) est retiré, le point courant gardé s'il reste ; les
 * bornes du niveau sont vérifiées par la commande, qui connaît son niveau.
 */
public record AutopilotData(boolean engaged, AutopilotMode mode, double speed, List<Waypoint> points, int index, int direction,
		Optional<AutopilotStop> stop, Optional<UUID> engagedBy, Optional<UUID> ship, AutopilotMode routeMode) {
	/** Points au plus dans un parcours. */
	public static final int MAX_POINTS = 32;
	public static final double MIN_SPEED = 1.0;
	public static final double DEFAULT_SPEED = 20.0;
	public static final AutopilotData DEFAULT = new AutopilotData(false, AutopilotMode.ONE_WAY, DEFAULT_SPEED, List.of(), 0, 1,
		Optional.empty(), Optional.empty(), Optional.empty(), AutopilotMode.ONE_WAY);

	public static final Codec<AutopilotData> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		Codec.BOOL.optionalFieldOf("engaged", false).forGetter(AutopilotData::engaged),
		AutopilotMode.CODEC.optionalFieldOf("mode", AutopilotMode.ONE_WAY).forGetter(AutopilotData::mode),
		Codec.DOUBLE.optionalFieldOf("speed", DEFAULT_SPEED).forGetter(AutopilotData::speed),
		Waypoint.CODEC.listOf().optionalFieldOf("points", List.of()).forGetter(AutopilotData::points),
		Codec.INT.optionalFieldOf("index", 0).forGetter(AutopilotData::index),
		Codec.INT.optionalFieldOf("direction", 1).forGetter(AutopilotData::direction),
		AutopilotStop.CODEC.optionalFieldOf("stop").forGetter(AutopilotData::stop),
		UUIDUtil.CODEC.optionalFieldOf("engaged_by").forGetter(AutopilotData::engagedBy),
		UUIDUtil.CODEC.optionalFieldOf("ship").forGetter(AutopilotData::ship),
		AutopilotMode.CODEC.optionalFieldOf("route_mode", AutopilotMode.ONE_WAY).forGetter(AutopilotData::routeMode)
	).apply(instance, AutopilotData::new));

	public AutopilotData {
		int kept = 0;
		int keptIndex = index;
		List<Waypoint> valid = new ArrayList<>(Math.min(points.size(), MAX_POINTS));
		for (int i = 0; i < points.size() && valid.size() < MAX_POINTS; i++) {
			Waypoint point = points.get(i);
			if (inBounds(point)) {
				valid.add(point);
				kept++;
			} else if (i < index) {
				keptIndex--;
			}
		}
		points = List.copyOf(valid);
		speed = clampSpeed(speed);
		index = points.isEmpty() ? 0 : Math.clamp(keptIndex, 0, points.size() - 1);
		direction = direction < 0 ? -1 : 1;
		// Le mode cible (lot 7) ne parcourt pas de points : il reste engagé sans eux.
		engaged = engaged && (kept > 0 || mode == AutopilotMode.TARGET);
		// Mode de parcours : jamais le mode cible ; celui du parcours hors d'une attaque.
		if (mode != AutopilotMode.TARGET) {
			routeMode = mode;
		} else if (routeMode == null || routeMode == AutopilotMode.TARGET) {
			routeMode = AutopilotMode.ONE_WAY;
		}
	}

	/** Mode de parcours déduit du mode ({@link AutopilotMode#ONE_WAY} pour le mode cible) : données d'avant la revue du lot 7, tests. */
	public AutopilotData(boolean engaged, AutopilotMode mode, double speed, List<Waypoint> points, int index, int direction,
			Optional<AutopilotStop> stop, Optional<UUID> engagedBy, Optional<UUID> ship) {
		this(engaged, mode, speed, points, index, direction, stop, engagedBy, ship, mode);
	}

	/** Coordonnées finies et dans les bornes des points GPS (y local d'une tranche compris). */
	public static boolean inBounds(Waypoint point) {
		Vec3 at = point.position();
		return GpsCoordinates.inBounds(at.x, at.y, at.z);
	}

	/** Vitesse bornée à {@code [MIN_SPEED, ShipSettings.maxLinearSpeed]} ; une valeur non finie devient la vitesse par défaut. */
	public static double clampSpeed(double speed) {
		double max = Math.max(MIN_SPEED, ShipSettings.maxLinearSpeed);
		return Double.isFinite(speed) ? Math.clamp(speed, MIN_SPEED, max) : Math.min(DEFAULT_SPEED, max);
	}

	/** Parcours courant. */
	public AutopilotPlan plan() {
		return new AutopilotPlan(mode, points.size(), index, direction);
	}

	/** Point visé, ou null sans point. */
	public @Nullable Waypoint current() {
		return points.isEmpty() ? null : points.get(index);
	}

	public AutopilotData withPlan(AutopilotPlan plan) {
		return new AutopilotData(engaged, mode, speed, points, plan.index(), plan.direction(), stop, engagedBy, ship, routeMode);
	}

	/**
	 * Engagé par {@code engager} (joueur, ou propriétaire d'un bloc qui l'engage ; vide : aucun) sur le vaisseau {@code onShip}
	 * (parcours repris au point courant, ou au premier s'il était fini).
	 */
	public AutopilotData engage(@Nullable UUID engager, UUID onShip, boolean restart) {
		AutopilotPlan plan = restart ? AutopilotPlan.start(mode, points.size()) : plan();
		return new AutopilotData(true, mode, speed, points, plan.index(), plan.direction(), Optional.empty(), Optional.ofNullable(engager),
			Optional.of(onShip), routeMode);
	}

	/**
	 * Coupé pour la raison {@code reason} ; une attaque coupée rend le mode de parcours (revue du lot 7, I-a), point courant et sens
	 * gardés.
	 */
	public AutopilotData disengage(AutopilotStop reason) {
		return new AutopilotData(false, mode == AutopilotMode.TARGET ? routeMode : mode, speed, points, index, direction, Optional.of(reason),
			engagedBy, ship, routeMode);
	}

	/**
	 * Mode {@code newMode} : un mode de parcours devient aussi le mode de parcours ; le mode cible (attaque) garde le mode de parcours,
	 * rétabli à la coupure.
	 */
	public AutopilotData withMode(AutopilotMode newMode) {
		return new AutopilotData(engaged, newMode, speed, points, index, direction, stop, engagedBy, ship,
			newMode == AutopilotMode.TARGET ? routeMode : newMode);
	}

	/** Mode de parcours {@code newRoute} (jamais le mode cible) ; pendant une attaque, elle continue et le reprendra à sa fin. */
	public AutopilotData withRouteMode(AutopilotMode newRoute) {
		return mode == AutopilotMode.TARGET ? new AutopilotData(engaged, mode, speed, points, index, direction, stop, engagedBy, ship, newRoute)
			: withMode(newRoute);
	}

	public AutopilotData withSpeed(double newSpeed) {
		return new AutopilotData(engaged, mode, newSpeed, points, index, direction, stop, engagedBy, ship, routeMode);
	}

	/** Nouveaux points, point courant au rang {@code newIndex} (borné), sens gardé. */
	private AutopilotData withPoints(List<Waypoint> newPoints, int newIndex) {
		return new AutopilotData(engaged, mode, speed, newPoints, newIndex, direction, stop, engagedBy, ship, routeMode);
	}

	/**
	 * Point de rang {@code removed} retiré (revue du lot 5, M-4 : le point courant suit l'opération, pas une recherche par valeur, qui
	 * se tromperait de point avec des points en double) : un point retiré avant le courant le décale d'un rang ; le courant retiré,
	 * le suivant dans le sens du trajet prend sa place : à l'aller, celui d'après (le dernier : le précédent) ; au retour d'un
	 * aller-retour, celui d'avant (revue du lot 6, M-7 ; le premier : celui qui le suit). Null si le rang n'existe pas.
	 */
	public @Nullable AutopilotData removePoint(int removed) {
		if (removed < 0 || removed >= points.size()) {
			return null;
		}
		List<Waypoint> next = new ArrayList<>(points);
		next.remove(removed);
		boolean back = removed == index && direction < 0;
		return withPoints(next, removed < index || back ? Math.max(0, index - 1) : index);
	}

	/** Points de rangs {@code a} et {@code b} échangés ; le point courant suit le sien. Null si un rang n'existe pas. */
	public @Nullable AutopilotData swapPoints(int a, int b) {
		if (a < 0 || a >= points.size() || b < 0 || b >= points.size() || a == b) {
			return null;
		}
		List<Waypoint> next = new ArrayList<>(points);
		next.set(b, next.set(a, next.get(b)));
		return withPoints(next, index == a ? b : index == b ? a : index);
	}

	/** Tous les points retirés ; null s'il n'y en avait pas. */
	public @Nullable AutopilotData clearPoints() {
		return points.isEmpty() ? null : withPoints(List.of(), 0);
	}

	/** Points du parcours qui ne valent pas dans le niveau du drone ({@code valid} faux) retirés, point courant gardé s'il reste. */
	public AutopilotData retainPoints(java.util.function.Predicate<Waypoint> valid) {
		AutopilotData data = this;
		for (int i = points.size() - 1; i >= 0; i--) {
			if (!valid.test(points.get(i))) {
				AutopilotData removed = data.removePoint(i);
				data = removed == null ? data : removed;
			}
		}
		return data;
	}

	/** Point ajouté à la fin ; null si le parcours est plein. */
	public @Nullable AutopilotData add(Waypoint point) {
		if (points.size() >= MAX_POINTS) {
			return null;
		}
		List<Waypoint> next = new ArrayList<>(points);
		next.add(point);
		return withPoints(next, index);
	}
}
