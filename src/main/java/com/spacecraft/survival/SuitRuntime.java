package com.spacecraft.survival;

import net.minecraft.util.Mth;
import org.jspecify.annotations.Nullable;

/**
 * État exact de la combinaison d'un joueur, côté serveur (P5_DESIGN §5.3) : jauges en double, bascules, et ce que le
 * tick et le réseau doivent retenir d'un tick à l'autre (poussée annoncée, asphyxie, dernière synchronisation, limites
 * de débit des paquets). La comptabilité est pure (aucun accès au monde) : elle se teste sans Minecraft.
 *
 * <p>{@link #snapshot()} en tire l'instantané quantifié recopié dans l'attachement {@link SuitState} ;
 * {@link #syncDue} décide quand l'écrire (au plus tous les {@link #SYNC_INTERVAL} ticks, ou tout de suite sur un
 * changement d'état ou le franchissement d'un seuil de jauge).
 */
public final class SuitRuntime {
	/** Écriture de l'instantané au plus tous les 10 ticks hors changement d'état. */
	public static final int SYNC_INTERVAL = 10;
	/** Bascules acceptées au plus par seconde (20 ticks) ; au-delà elles sont acquittées sans effet. */
	public static final int MAX_FLIPS_PER_SECOND = 10;
	/** Paquets de commande traités au plus par tick ; les suivants sont ignorés. */
	public static final int MAX_PACKETS_PER_TICK = 4;
	/**
	 * Sons de bascule joués au plus par seconde : un client qui martèle les touches (jusqu'à {@link #MAX_FLIPS_PER_SECOND}
	 * bascules) n'inonde pas les joueurs proches de sons de casque et de jetpack.
	 */
	public static final int MAX_TOGGLE_SOUNDS_PER_SECOND = 3;
	private static final long NEVER = Long.MIN_VALUE / 2;

	double energy;
	double oxygen;
	double hydrogen;
	byte toggles;
	byte status;
	/** Dernière séquence de bascule appliquée (renvoyée au client dans l'instantané). */
	int lastSeq;

	float throttle;
	long throttleTick = NEVER;
	long lastJetEngagedTick = NEVER;
	/** Dernier tick où le jetpack portait le joueur en l'air, d'après le serveur seul ({@link SuitService#jetpackFlying}). */
	long lastAirborneTick = NEVER;
	int asphyxiaTicks;
	/** Air respirable au tick précédent : à l'arrivée, on le suppose (un joueur qui apparaît dans le vide ferme son casque). */
	boolean lastBreathable = true;
	long treatedTick = NEVER;
	long lastElectrolysisTick = NEVER;

	private @Nullable SuitState lastSnapshot;
	private long lastSyncTick = NEVER;
	private long packetTick = NEVER;
	private int packetsThisTick;
	private long flipWindowStart = NEVER;
	private int flipsInWindow;
	private long soundWindowStart = NEVER;
	private int soundsInWindow;

	/** Poussée observée en apesanteur moins poussée payée (axes·ticks) : au-delà d'une tolérance, elle est due. */
	private double thrustOwed;

	/** Compteur de remises à zéro anticheat (tests, débogage). */
	public int flyingResets;

	public SuitRuntime(SuitState state) {
		load(state);
		this.lastSnapshot = state;
	}

	/** Reprend les jauges et les bascules d'un instantané (bornées aux capacités courantes). */
	void load(SuitState state) {
		energy = Mth.clamp(state.energy(), 0.0, 1.0);
		oxygen = Mth.clamp(state.oxygen(), 0.0, SuitSettings.oxygenCapacity);
		hydrogen = Mth.clamp(state.hydrogen(), 0.0, SuitSettings.hydrogenCapacity);
		toggles = (byte) (state.toggles() & SuitState.TOGGLE_MASK);
	}

	// --- Lecture -----------------------------------------------------------------------------------------

	public double energy() {
		return energy;
	}

	public double oxygen() {
		return oxygen;
	}

	public double hydrogen() {
		return hydrogen;
	}

	public boolean has(byte toggle) {
		return (toggles & toggle) != 0;
	}

	public byte status() {
		return status;
	}

	public int lastSeq() {
		return lastSeq;
	}

	public double oxygenFraction() {
		return SuitSettings.oxygenCapacity > 0 ? oxygen / SuitSettings.oxygenCapacity : 0.0;
	}

	public double hydrogenFraction() {
		return SuitSettings.hydrogenCapacity > 0 ? hydrogen / SuitSettings.hydrogenCapacity : 0.0;
	}

	/** Place libre, en litres ou en fraction d'énergie. */
	public double oxygenSpace() {
		return Math.max(0.0, SuitSettings.oxygenCapacity - oxygen);
	}

	public double hydrogenSpace() {
		return Math.max(0.0, SuitSettings.hydrogenCapacity - hydrogen);
	}

	public double energySpace() {
		return Math.max(0.0, 1.0 - energy);
	}

	// --- Bascules ------------------------------------------------------------------------------------------

	public void set(byte toggle, boolean on) {
		toggles = (byte) (on ? toggles | toggle : toggles & ~toggle);
	}

	public void flip(int mask) {
		toggles = (byte) ((toggles ^ mask) & SuitState.TOGGLE_MASK);
	}

	/**
	 * Paquet de commande reçu au tick {@code now} : faux au-delà de {@link #MAX_PACKETS_PER_TICK} dans le même tick
	 * (paquet à ignorer).
	 */
	boolean acceptPacket(long now) {
		if (packetTick != now) {
			packetTick = now;
			packetsThisTick = 0;
		}
		return ++packetsThisTick <= MAX_PACKETS_PER_TICK;
	}

	/**
	 * Bascules d'une séquence nouvelle : appliquées une seule fois par séquence (une réémission est sans effet), au plus
	 * {@link #MAX_FLIPS_PER_SECOND} par seconde (au-delà, acquittées sans effet : le client se recale sur l'instantané).
	 *
	 * @return les bascules réellement appliquées (0 si aucune)
	 */
	int applyFlips(int seq, int mask, long now) {
		mask &= SuitState.TOGGLE_MASK;
		if (mask == 0 || seq <= lastSeq) {
			return 0;
		}
		lastSeq = seq;
		if (now - flipWindowStart >= 20) {
			flipWindowStart = now;
			flipsInWindow = 0;
		}
		if (++flipsInWindow > MAX_FLIPS_PER_SECOND) {
			return 0;
		}
		flip(mask);
		return mask;
	}

	/** Un son de bascule peut-il être joué maintenant ? Au plus {@link #MAX_TOGGLE_SOUNDS_PER_SECOND} par seconde. */
	public boolean allowToggleSound(long now) {
		if (now - soundWindowStart >= 20) {
			soundWindowStart = now;
			soundsInWindow = 0;
		}
		return ++soundsInWindow <= MAX_TOGGLE_SOUNDS_PER_SECOND;
	}

	// --- Comptabilité ----------------------------------------------------------------------------------------

	/** Ajoute de l'énergie (fraction), bornée à la capacité ; renvoie ce qui a été accepté. */
	public double chargeEnergy(double fraction) {
		double accepted = Mth.clamp(fraction, 0.0, energySpace());
		energy += accepted;
		return accepted;
	}

	public double chargeOxygen(double litres) {
		double accepted = Mth.clamp(litres, 0.0, oxygenSpace());
		oxygen += accepted;
		return accepted;
	}

	public double chargeHydrogen(double litres) {
		double accepted = Mth.clamp(litres, 0.0, hydrogenSpace());
		hydrogen += accepted;
		return accepted;
	}

	/** Respiration : retire de l'oxygène (jamais sous 0) ; renvoie ce qui a été pris. */
	public double drawOxygen(double litres) {
		double taken = Mth.clamp(litres, 0.0, oxygen);
		oxygen -= taken;
		return taken;
	}

	/** Consommation du jetpack pour une poussée {@code throttle} (somme des axes, dans [0, 3]) pendant un tick. */
	public void burnJetpack(double throttle) {
		burn(Mth.clamp(throttle, 0.0, 3.0));
	}

	private void burn(double thrust) {
		hydrogen = Math.max(0.0, hydrogen - thrust * SuitSettings.jetpackHydrogenPerTick);
		energy = Math.max(0.0, energy - thrust * SuitSettings.jetpackEnergyPerTick);
	}

	/**
	 * Poussée (axes·ticks) que montre un déplacement accepté en apesanteur ({@code DriftGuard}), à comparer à la poussée payée
	 * ({@link #settleThrust}).
	 */
	public void oweThrust(double thrust) {
		thrustOwed = Math.min(SuitSettings.driftThrustDebt, thrustOwed + Math.max(0.0, thrust));
	}

	/**
	 * Tick en apesanteur où {@code paid} (axes) vient d'être brûlé ({@link #burnJetpack}) : la poussée observée qui dépasse nettement ce qui
	 * a été payé est brûlée à son tour. Un client honnête annonce toujours au moins ce qu'il pousse : seuls des paquets groupés le mettent en
	 * retard, et il paie alors ce qu'il a réellement poussé. Réservoir vide : le reste attend la prochaine recharge.
	 */
	public void settleThrust(double paid) {
		thrustOwed = Math.max(-SuitSettings.driftThrustCredit, thrustOwed - paid);
		if (thrustOwed <= SuitSettings.driftThrustTolerance) {
			return;
		}
		double affordable = SuitSettings.jetpackHydrogenPerTick > 0.0 ? hydrogen / SuitSettings.jetpackHydrogenPerTick : thrustOwed;
		double due = Math.min(thrustOwed, affordable);
		burn(due);
		thrustOwed -= due;
	}

	/** Poussée due (axes·ticks), négative quand le joueur a payé d'avance (tests, débogage). */
	public double thrustOwed() {
		return thrustOwed;
	}

	/** Fixe une jauge (administration, tests), bornée à sa capacité. */
	public void setEnergy(double fraction) {
		energy = Mth.clamp(fraction, 0.0, 1.0);
	}

	public void setOxygen(double litres) {
		oxygen = Mth.clamp(litres, 0.0, SuitSettings.oxygenCapacity);
	}

	public void setHydrogen(double litres) {
		hydrogen = Mth.clamp(litres, 0.0, SuitSettings.hydrogenCapacity);
	}

	/** Outils (P4) : consomme {@code fraction} d'énergie si elle est disponible en entier. */
	public boolean tryConsumeEnergy(double fraction) {
		if (fraction < 0.0 || energy < fraction) {
			return false;
		}
		energy -= fraction;
		return true;
	}

	/** Jetpack allumé mais à court d'hydrogène ou d'énergie. */
	public boolean jetpackStarved() {
		return has(SuitState.JETPACK_ON) && (hydrogen <= 0.0 || energy <= 0.0);
	}

	/** Poussée annoncée par le client, valable {@link SuitSettings#throttleValidityTicks} ticks. */
	public float announcedThrottle(long now) {
		return now - throttleTick <= SuitSettings.throttleValidityTicks ? throttle : 0.0F;
	}

	void announceThrottle(float value, long now) {
		throttle = Mth.clamp(value, 0.0F, 3.0F);
		throttleTick = now;
	}

	// --- Instantané ------------------------------------------------------------------------------------------

	/** Instantané quantifié : énergie au 1/1000, gaz à 0,1 L ; séquence acquittée = dernière appliquée. */
	public SuitState snapshot() {
		return new SuitState(quantize(energy, 1000.0), quantize(oxygen, 10.0), quantize(hydrogen, 10.0), toggles, status, lastSeq);
	}

	/** Instantané exact (départ du joueur : sauvegarde sans perte). */
	public SuitState exactSnapshot() {
		return new SuitState((float) energy, (float) oxygen, (float) hydrogen, toggles, status, lastSeq);
	}

	private static float quantize(double value, double steps) {
		return (float) (Math.round(value * steps) / steps);
	}

	/**
	 * L'instantané {@code next} doit-il être écrit au tick {@code now} ? Jamais s'il est identique au dernier écrit ;
	 * tout de suite si les bascules, l'état ou l'acquittement changent, ou si une jauge franchit 0, 10 % ou 25 % ; sinon
	 * au plus tous les {@link #SYNC_INTERVAL} ticks.
	 */
	public boolean syncDue(SuitState next, long now) {
		SuitState last = lastSnapshot;
		if (last == null) {
			return true;
		}
		if (last.equals(next)) {
			return false;
		}
		if (last.toggles() != next.toggles() || last.status() != next.status() || last.ackSeq() != next.ackSeq()) {
			return true;
		}
		if (band(last.energy()) != band(next.energy()) || band(last.oxygenFraction()) != band(next.oxygenFraction())
			|| band(last.hydrogenFraction()) != band(next.hydrogenFraction())) {
			return true;
		}
		return now - lastSyncTick >= SYNC_INTERVAL;
	}

	/** Note l'instantané écrit au tick {@code now}. */
	public void synced(SuitState state, long now) {
		lastSnapshot = state;
		lastSyncTick = now;
	}

	/** Tranche de jauge : vide, critique, basse ou normale (seuils d'alerte et de recharge). */
	static int band(double fraction) {
		if (fraction <= 0.0) {
			return 0;
		}
		if (fraction < SuitSettings.criticalFraction) {
			return 1;
		}
		return fraction < SuitSettings.lowFraction ? 2 : 3;
	}
}
