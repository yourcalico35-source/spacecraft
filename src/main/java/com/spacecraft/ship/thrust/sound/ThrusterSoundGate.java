package com.spacecraft.ship.thrust.sound;

import com.spacecraft.content.block.ship.ThrusterType;

/**
 * Porte de démarrage et d'arrêt d'une voix (THRUSTER_SOUNDS_DESIGN §4.4), logique pure : hystérésis sur la poussée lissée S, ON dès
 * {@value ThrusterSoundTuning#GATE_ON}, OFF quand S reste à {@value ThrusterSoundTuning#GATE_OFF} ou moins pendant
 * {@value ThrusterSoundTuning#GATE_OFF_TICKS} ticks consécutifs. Elle signale les sons ponctuels :
 * <ul>
 *   <li>{@link Event#START} (hydrogène seulement) au passage à ON : {@value ThrusterSoundTuning#REARM_TICKS} ticks au moins depuis le
 *       dernier passage à OFF, {@value ThrusterSoundTuning#START_INTERVAL_TICKS} depuis le dernier start, pas à la première
 *       observation, et un régime d'au moins {@value ThrusterSoundTuning#EVENT_MIN_REGIME}, atteint au passage ou dans les
 *       {@value ThrusterSoundTuning#START_WINDOW_TICKS} ticks qui suivent (le panache lissé monte en quelques ticks) ;</li>
 *   <li>{@link Event#STOP} (hydrogène et ionique) au passage à OFF : {@value ThrusterSoundTuning#STOP_INTERVAL_TICKS} ticks au moins
 *       depuis le dernier stop, et au moins {@value ThrusterSoundTuning#STOP_MIN_ACTIVE_TICKS} ticks de la phase ON à un régime d'au
 *       moins {@value ThrusterSoundTuning#EVENT_MIN_REGIME} (donc un pic de régime d'au moins autant). La traîne du panache ne compte
 *       pas : un clignotement ne s'éteint pas.</li>
 * </ul>
 * La première mise à jour adopte l'état sans événement : un vaisseau qui entre en pleine poussée ne s'« allume » pas. Un appel de
 * {@link #update} par tick, pour toutes les voix qui ont des propulseurs (audibles ou non), avec un compteur de ticks croissant.
 */
public final class ThrusterSoundGate {
	/** Son ponctuel à jouer après une mise à jour. */
	public enum Event {
		NONE,
		START,
		STOP
	}

	/** Tick « jamais » : loin dans le passé, sans débordement des différences. */
	private static final long NEVER = Long.MIN_VALUE / 4;

	private final boolean starts;
	private final boolean stops;
	private boolean observed;
	private boolean on;
	private int lowTicks;
	private int activeTicks;
	private long offSince = NEVER;
	private long lastStart = NEVER;
	private long lastStop = NEVER;
	private long startWindowEnd = NEVER;
	private double peakSum;
	private double peakRegime;

	/** Porte d'une voix de la famille {@code type} : start pour l'hydrogène, stop pour l'hydrogène et l'ionique. */
	public ThrusterSoundGate(ThrusterType type) {
		this.starts = hasStart(type);
		this.stops = hasStop(type);
	}

	/** Vrai si la famille a un son d'allumage (hydrogène). */
	public static boolean hasStart(ThrusterType type) {
		return type == ThrusterType.HYDROGEN;
	}

	/** Vrai si la famille a un son d'arrêt (hydrogène et ionique ; l'atmosphérique n'a que sa boucle). */
	public static boolean hasStop(ThrusterType type) {
		return type != ThrusterType.ATMOSPHERIC;
	}

	/**
	 * Avance la porte d'un tick. {@code sum} : S lissé de la voix (petits propulseurs, ≥ 0 ; non fini : 0). {@code regime} : régime
	 * lissé, ramené dans [0, 1]. {@code tick} : compteur de ticks croissant (un appel par tick). Renvoie le son ponctuel à jouer,
	 * {@link Event#NONE} le plus souvent.
	 */
	public Event update(double sum, double regime, long tick) {
		double s = sum > 0.0 && sum < Double.POSITIVE_INFINITY ? sum : 0.0;
		double r = regime > 0.0 ? Math.min(1.0, regime) : 0.0;
		if (!observed) {
			observed = true;
			on = s >= ThrusterSoundTuning.GATE_ON;
			if (on) {
				beginPhase(s, r);
			}
			return Event.NONE;
		}
		if (!on) {
			if (s < ThrusterSoundTuning.GATE_ON) {
				return Event.NONE;
			}
			on = true;
			beginPhase(s, r);
			if (starts && tick - offSince >= ThrusterSoundTuning.REARM_TICKS && tick - lastStart >= ThrusterSoundTuning.START_INTERVAL_TICKS) {
				if (r >= ThrusterSoundTuning.EVENT_MIN_REGIME) {
					lastStart = tick;
					return Event.START;
				}
				startWindowEnd = tick + ThrusterSoundTuning.START_WINDOW_TICKS;
			}
			return Event.NONE;
		}
		peakSum = Math.max(peakSum, s);
		peakRegime = Math.max(peakRegime, r);
		if (r >= ThrusterSoundTuning.EVENT_MIN_REGIME) {
			activeTicks++;
		}
		if (s <= ThrusterSoundTuning.GATE_OFF) {
			if (++lowTicks >= ThrusterSoundTuning.GATE_OFF_TICKS) {
				on = false;
				lowTicks = 0;
				offSince = tick;
				startWindowEnd = NEVER;
				if (stops && activeTicks >= ThrusterSoundTuning.STOP_MIN_ACTIVE_TICKS && tick - lastStop >= ThrusterSoundTuning.STOP_INTERVAL_TICKS) {
					lastStop = tick;
					return Event.STOP;
				}
				return Event.NONE;
			}
		} else {
			lowTicks = 0;
		}
		if (tick <= startWindowEnd && r >= ThrusterSoundTuning.EVENT_MIN_REGIME) {
			startWindowEnd = NEVER;
			lastStart = tick;
			return Event.START;
		}
		return Event.NONE;
	}

	/** Revient à l'état neuf : la prochaine mise à jour sera une première observation. */
	public void reset() {
		observed = false;
		on = false;
		lowTicks = 0;
		activeTicks = 0;
		offSince = NEVER;
		lastStart = NEVER;
		lastStop = NEVER;
		startWindowEnd = NEVER;
		peakSum = 0.0;
		peakRegime = 0.0;
	}

	/** Vrai si la porte est ouverte (la voix pousse). */
	public boolean on() {
		return on;
	}

	/** Vrai après la première mise à jour (jusqu'à {@link #reset}). */
	public boolean observed() {
		return observed;
	}

	/**
	 * Plus fort S de la phase ON en cours, ou de la dernière une fois la porte fermée (jusqu'au prochain passage à ON) : il donne le
	 * volume d'un {@link Event#STOP}. 0 avant toute phase ON.
	 */
	public double peakSum() {
		return peakSum;
	}

	/** Plus fort régime de la phase ON en cours, ou de la dernière (comme {@link #peakSum}). */
	public double peakRegime() {
		return peakRegime;
	}

	private void beginPhase(double sum, double regime) {
		lowTicks = 0;
		activeTicks = regime >= ThrusterSoundTuning.EVENT_MIN_REGIME ? 1 : 0;
		startWindowEnd = NEVER;
		peakSum = sum;
		peakRegime = regime;
	}
}
