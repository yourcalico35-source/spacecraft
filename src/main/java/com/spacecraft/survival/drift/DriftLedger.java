package com.spacecraft.survival.drift;

import com.spacecraft.survival.SuitSettings;
import java.util.ArrayDeque;
import java.util.Iterator;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Livre de l'élan d'un joueur en apesanteur (P5_DESIGN §15, R2), pur (ni {@code Level} ni entité) : la vitesse que le serveur lui connaît,
 * ce qu'il a envoyé à son client pour la changer, et la petite réserve d'élan inexpliqué qu'il lui passe.
 *
 * <p><b>Un échantillon</b> est le déplacement d'un paquet de position accepté : un tick du client, quel que soit le rythme auquel le réseau
 * les livre. Sans jetpack ni gravité, un corps garde sa vitesse : le déplacement suivant est le précédent, ou moins (choc, freinage).
 * Seul le <em>gain</em> demande une explication ({@link #gain}) ; s'arrêter, ralentir ou dériver ne coûte jamais rien.
 *
 * <p><b>Les causes</b> ({@link #velocitySent}, {@link #impulseSent}, {@link #teleportSent}) sont notées à l'envoi, dans l'ordre. La
 * connexion garde l'ordre : le client les applique toutes, dans cet ordre, avec un retard inconnu. Un échantillon est donc essayé depuis la
 * vitesse connue, puis depuis celle d'après la première cause, la deuxième… Aucune estimation de latence n'entre dans ce choix.
 *
 * <p><b>Fin d'une cause</b> : pas une durée, que la latence, un client figé ou un réseau coupé dépasseraient. Chaque lot de causes est suivi
 * d'un repère ({@link #mark}) auquel le client répond ({@link #heard}) : avant sa réponse, elles peuvent encore arriver ; après, il les a
 * toutes appliquées, et ses {@value #HEARD_SAMPLES} déplacements suivants les montrent. D'ici là une vitesse posée reste admise (la
 * reprendre ne mène pas plus vite qu'elle), et une impulsion reconnue avant la réponse sert encore une fois : ce qu'elle semblait expliquer
 * venait peut-être d'ailleurs (un contact au même moment).
 *
 * <p><b>Aucune tolérance ne s'ajoute à elle-même.</b> Un client modifié peut rejouer à volonté ce qui rend une marge : la marge d'un départ
 * vaut autour d'une vitesse que le serveur connaît sans lui ({@link #start}, {@link #beside}), pas autour de la dernière qu'il a montrée ;
 * l'écart sans importance ({@link #NOISE}) n'augmente pas la vitesse connue ({@link #accept}) ; et la réserve, qui se remplit, ne mène pas
 * au-delà de {@link SuitSettings#driftUnknownSpeed}.
 */
public final class DriftLedger {
	/** Écart d'un échantillon à la vitesse connue qui n'est pas un gain (le client n'envoie pas un déplacement sous 2·10⁻⁴ bloc). */
	static final double NOISE = 2.5E-4;
	/** Même écart depuis une vitesse envoyée au client (paquet arrondi) ou une impulsion additionnée à sa propre vitesse. */
	static final double CAUSE_NOISE = 0.02;
	/** Marge (blocs/tick) sur la poussée maximale du jetpack. */
	static final double THRUST_MARGIN = 0.01;
	/** Causes en attente au plus : bien plus qu'un client en retard n'en laisse passer. */
	static final int MAX_CAUSES = 64;
	/** Déplacements où une cause peut encore se montrer, une fois que le client a dit l'avoir reçue. */
	static final int HEARD_SAMPLES = 4;
	/** Déplacements après le départ d'un vaisseau ou d'un siège où sa marge reste disponible ({@link #start}). */
	static final int MARGIN_SAMPLES = 100;
	/** Échantillons d'une demi-fenêtre de la plus grande vitesse récente ({@link #recentPeak}). */
	private static final int PEAK_SAMPLES = 100;

	/** La poussée du jetpack peut-elle mener de la vitesse {@code from} à la vitesse {@code to} en un tick (vitesse maximale) ? */
	@FunctionalInterface
	public interface Thrust {
		boolean reaches(Vec3 from, Vec3 to);
	}

	/** Vitesse envoyée au client. */
	private static final class Cause {
		final long tick;
		/** Vitesse posée, ou ajoutée sur les axes gardés ({@code keep}). */
		final Vec3 velocity;
		final boolean keepX;
		final boolean keepY;
		final boolean keepZ;
		/** Identifiant de la téléportation qui la porte, ou −1. */
		final int teleport;
		/** Téléportation après laquelle la vitesse du client n'est pas connue (vitesse tournée, position relative). */
		final boolean open;
		/** Repère envoyé après elle, 0 : aucun encore. */
		long mark;
		/** Déplacements reçus depuis que le client a répondu au repère, −1 : pas encore. */
		int heard = -1;
		/** Impulsion : elle a déjà expliqué un déplacement. */
		boolean used;

		Cause(long tick, Vec3 velocity, boolean keepX, boolean keepY, boolean keepZ, int teleport, boolean open) {
			this.tick = tick;
			this.velocity = velocity;
			this.keepX = keepX;
			this.keepY = keepY;
			this.keepZ = keepZ;
			this.teleport = teleport;
			this.open = open;
		}

		@Nullable Vec3 after(@Nullable Vec3 before) {
			if (open || before == null && (keepX || keepY || keepZ)) {
				return null;
			}
			return before == null ? velocity
				: new Vec3((keepX ? before.x : 0.0) + velocity.x, (keepY ? before.y : 0.0) + velocity.y, (keepZ ? before.z : 0.0) + velocity.z);
		}

		boolean adds() {
			return keepX || keepY || keepZ;
		}
	}

	private final ArrayDeque<Cause> causes = new ArrayDeque<>(4);
	/** Vitesse connue (blocs/tick) ; null : inconnue, le prochain échantillon la donne. */
	private @Nullable Vec3 velocity;
	/** Le client confirme une téléportation par un paquet à la position reçue : ce n'est pas un déplacement. */
	private boolean echo;
	/** Causes que l'échantillon pesé a rencontrées, et vitesse de départ qui l'explique le mieux. */
	private int matched;
	private @Nullable Vec3 base;
	/** Réserve d'élan inexpliqué (blocs/tick), et marge d'un détachement récent. */
	private double reserve = SuitSettings.driftUnexplainedSpeed;
	private long reserveTick = Long.MIN_VALUE;
	private double margin;
	private int marginSamples;
	/** Vitesses, connues du serveur seul, autour desquelles la marge vaut, et écart admis. */
	private @Nullable Vec3 anchor;
	private @Nullable Vec3 otherAnchor;
	private double span;
	/** Plus grande vitesse que donne l'échantillon pesé quand la dérive, un plafond ou une vitesse posée l'explique ; NaN : autre chose. */
	private double ceiling = Double.NaN;
	/** Plus grande vitesse des échantillons récents, par axe et en tout, en deux demi-fenêtres glissantes. */
	private double peakX;
	private double peakY;
	private double peakZ;
	private double peakSpeed;
	private double olderPeakX;
	private double olderPeakY;
	private double olderPeakZ;
	private double olderPeakSpeed;
	private int peakCount;

	// --- Causes ------------------------------------------------------------------------------------------

	/** Le serveur envoie au client sa vitesse ({@code ClientboundSetEntityMotionPacket}) : recul, souffle, autre mod… */
	public void velocitySent(Vec3 sent, long now) {
		add(new Cause(now, sent, false, false, false, -1, false));
	}

	/** Le serveur envoie une impulsion que le client ajoute à sa vitesse (explosion, charge de vent, canne à pêche). */
	public void impulseSent(Vec3 impulse, long now) {
		add(new Cause(now, impulse, true, true, true, -1, false));
	}

	/**
	 * Le serveur envoie une téléportation qui pose la vitesse, ou la garde et y ajoute {@code sent} sur les axes gardés ;
	 * {@code open} : la vitesse du client n'en sera pas connue.
	 */
	public void teleportSent(int id, Vec3 sent, boolean keepX, boolean keepY, boolean keepZ, boolean open, long now) {
		add(new Cause(now, sent, keepX, keepY, keepZ, id, open));
	}

	private void add(Cause cause) {
		if (!Double.isFinite(cause.velocity.lengthSqr())) {
			return;
		}
		if (causes.size() >= MAX_CAUSES) {
			causes.removeFirst();
		}
		causes.addLast(cause);
	}

	/** Des causes attendent-elles un repère ({@link #mark}) ? */
	public boolean needsMark() {
		return !causes.isEmpty() && causes.getLast().mark == 0;
	}

	/** Le repère {@code number} (croissant, au moins 1) part vers le client, après toutes les causes notées. */
	public void mark(long number) {
		for (Iterator<Cause> latest = causes.descendingIterator(); latest.hasNext();) {
			Cause cause = latest.next();
			if (cause.mark != 0) {
				return;
			}
			cause.mark = number;
		}
	}

	/** Le client répond au repère {@code number} : il a appliqué toutes les causes envoyées avant. */
	public void heard(long number) {
		for (Cause cause : causes) {
			if (cause.mark == 0 || cause.mark > number) {
				return;
			}
			cause.heard = Math.max(cause.heard, 0);
		}
	}

	/**
	 * Le client confirme la téléportation {@code id} : il a appliqué toutes les causes envoyées jusqu'à elle. Vrai si elle lui a laissé sa
	 * propre vitesse, qui a pu changer depuis son dernier déplacement accepté (ceux d'avant la confirmation sont ignorés).
	 */
	public boolean teleportConfirmed(int id) {
		boolean pending = false;
		for (Cause cause : causes) {
			if (cause.teleport == id) {
				pending = true;
				break;
			}
		}
		if (!pending) {
			return false;
		}
		Cause cause;
		do {
			cause = causes.removeFirst();
			velocity = cause.after(velocity);
		} while (cause.teleport != id);
		echo = true;
		return cause.adds();
	}

	/** Une téléportation envoyée attend-elle encore sa confirmation ? */
	public boolean awaitsTeleport() {
		for (Cause cause : causes) {
			if (cause.teleport != -1) {
				return true;
			}
		}
		return false;
	}

	/** Oublie les causes envoyées il y a plus de {@code ticks} ticks : le client n'y répondra plus. */
	public void expire(long now, int ticks) {
		while (!causes.isEmpty() && now - causes.getFirst().tick > ticks) {
			causes.removeFirst();
		}
	}

	/**
	 * Vitesse posée par une cause que le serveur suit lui-même (vaisseau ou siège quitté), à {@code margin} blocs/tick près pendant les
	 * {@value #MARGIN_SAMPLES} déplacements suivants. Les causes déjà reçues par le client y sont comprises.
	 */
	public void start(Vec3 from, double margin) {
		velocity = from;
		echo = false;
		causes.removeIf(cause -> cause.heard >= 0);
		otherAnchor = null;
		anchor(from, margin);
	}

	/**
	 * Le client a pu prendre la vitesse {@code from} sans qu'elle lui soit envoyée (vaisseau où il s'est cru attaché) : elle est admise à
	 * {@code margin} blocs/tick près, comme après un départ. La vitesse connue ne change pas.
	 */
	public void beside(Vec3 from, double margin) {
		otherAnchor = marginSamples > 0 ? anchor : null;
		anchor(from, margin);
	}

	private void anchor(Vec3 from, double margin) {
		anchor = from;
		span = margin;
		this.margin = margin;
		marginSamples = MARGIN_SAMPLES;
	}

	/** Vitesse inconnue (monture, vaisseau disparu) : le prochain échantillon la donne. */
	public void forget() {
		velocity = null;
		echo = false;
	}

	/** Vitesse connue (blocs/tick), ou null. */
	public @Nullable Vec3 velocity() {
		return velocity;
	}

	// --- Échantillons --------------------------------------------------------------------------------------

	/** Paquet qui confirme une téléportation, sans déplacement : vrai une fois, l'échantillon est à ignorer. */
	public boolean isEcho(Vec3 move) {
		boolean first = echo;
		echo = false;
		return first && move.lengthSqr() <= 1.0E-4;
	}

	/** Part de la vitesse {@code to} hors de l'intervalle [0, {@code from}] : ce qu'un corps qui dérive ou freine n'a pas. */
	static double gain(double to, double from) {
		if (from >= 0.0) {
			return to > from ? to - from : Math.min(to, 0.0);
		}
		return to < from ? to - from : Math.max(to, 0.0);
	}

	/** Norme du gain de {@code from} à {@code to}, chaque axe à {@code noise} près. */
	static double gain(Vec3 to, Vec3 from, double noise) {
		double x = Math.max(0.0, Math.abs(gain(to.x, from.x)) - noise);
		double y = Math.max(0.0, Math.abs(gain(to.y, from.y)) - noise);
		double z = Math.max(0.0, Math.abs(gain(to.z, from.z)) - noise);
		return x == 0.0 && y == 0.0 && z == 0.0 ? 0.0 : Math.sqrt(x * x + y * y + z * z);
	}

	/**
	 * Même gain, quand une force a pu ajouter à la vitesse de départ jusqu'à {@code pull}, dans son seul sens : nul si aucun axe ne dépasse
	 * {@code noise}, entier sinon. L'écart admis n'est jamais offert en plus d'un gain pris sur la réserve : il se cumulerait avec elle.
	 */
	private static double gain(Vec3 to, Vec3 from, Vec3 pull, double noise) {
		double x = gain(to.x, from.x, pull.x);
		double y = gain(to.y, from.y, pull.y);
		double z = gain(to.z, from.z, pull.z);
		return x <= noise && y <= noise && z <= noise ? 0.0 : Math.sqrt(x * x + y * y + z * z);
	}

	private static double gain(double to, double from, double pull) {
		double gain = Math.abs(gain(to, from));
		return pull == 0.0 || gain == 0.0 ? gain : Math.min(gain, Math.abs(gain(to, from + pull)));
	}

	/**
	 * Pèse un échantillon : vitesse (blocs/tick) qu'aucune cause connue n'explique, 0 s'il s'explique. Ne change pas la vitesse connue
	 * ({@link #accept}).
	 *
	 * @param pull   vitesse que la gravité résiduelle a pu ajouter en un tick, dans son sens
	 * @param thrust poussée possible, ou null sans jetpack
	 * @param cap    vitesse sous laquelle tout est admis (sortie d'un champ de gravité, vol plané), ou 0
	 */
	public double weigh(Vec3 move, Vec3 pull, @Nullable Thrust thrust, double cap) {
		matched = 0;
		base = velocity;
		ceiling = Double.NaN;
		double best = unexplained(velocity, move, pull, NOISE, thrust, cap);
		if (best <= 0.0 && velocity != null) {
			double top = Math.max(cap, Math.max(velocity.length(), velocity.add(pull).length()));
			if (cap > 0.0 && move.length() <= top + NOISE || gain(move, velocity, pull, NOISE) == 0.0) {
				ceiling = top;
			}
		}
		if (best <= 0.0 || causes.isEmpty()) {
			return best;
		}
		Vec3 from = velocity;
		int count = 0;
		for (Cause cause : causes) {
			if (cause.teleport != -1) {
				// Le client n'est pas au-delà : ses positions sont ignorées jusqu'à sa confirmation.
				break;
			}
			from = cause.after(from);
			count++;
			double left = unexplained(from, move, pull, NOISE + CAUSE_NOISE, thrust, cap);
			if (left < best) {
				best = left;
				matched = count;
				base = from;
				if (best <= 0.0) {
					if (from != null && !cause.adds() && (thrust == null || !thrust.reaches(from, move))) {
						// Vitesse posée, rendue par exemple après chaque refus : l'écart admis autour d'elle ne la fait pas monter non plus.
						ceiling = Math.max(cap, Math.max(from.length(), from.add(pull).length()));
					}
					break;
				}
			}
		}
		return best;
	}

	private static double unexplained(@Nullable Vec3 from, Vec3 move, Vec3 pull, double noise, @Nullable Thrust thrust, double cap) {
		if (from == null) {
			return Math.max(0.0, move.length() - SuitSettings.driftUnknownSpeed);
		}
		double gain = gain(move, from, pull, noise);
		if (gain == 0.0) {
			return 0.0;
		}
		if (cap > 0.0) {
			// Au-delà du plafond, tourner en gardant sa vitesse, oui ; accélérer, non.
			double allowed = Math.max(cap, from.length()) + noise;
			if (move.lengthSqr() <= allowed * allowed) {
				return 0.0;
			}
		}
		return thrust != null && thrust.reaches(from, move) ? Math.max(0.0, gain - maxThrust() - noise) : gain;
	}

	/** Changement de vitesse maximal du jetpack en un tick : les trois axes à pleine poussée. */
	static double maxThrust() {
		return SuitSettings.jetpackAcceleration * Math.sqrt(3.0) + THRUST_MARGIN;
	}

	/**
	 * Plus petit changement de vitesse (blocs/tick), gravité retirée, qui mène à {@code move} depuis la vitesse de départ de l'échantillon
	 * pesé ou depuis une vitesse que le client vient peut-être de recevoir : la poussée qu'il montre au moins.
	 */
	public double change(Vec3 move, Vec3 gravity) {
		if (base == null) {
			return 0.0;
		}
		Vec3 drift = move.subtract(gravity);
		double best = drift.distanceTo(base);
		Vec3 from = velocity;
		for (Cause cause : causes) {
			if (cause.teleport != -1) {
				break;
			}
			from = cause.after(from);
			if (from != null) {
				best = Math.min(best, drift.distanceTo(from));
			}
		}
		return best;
	}

	/** Vitesse de départ de l'échantillon pesé (après les causes qui l'expliquent), ou null si elle est inconnue. */
	public @Nullable Vec3 base() {
		return base;
	}

	/** Plus grande vitesse récente sur l'axe {@code axis} (0 à 2 : x, y, z). */
	double recentPeak(int axis) {
		return switch (axis) {
			case 0 -> Math.max(peakX, olderPeakX);
			case 1 -> Math.max(peakY, olderPeakY);
			default -> Math.max(peakZ, olderPeakZ);
		};
	}

	/** Plus grande vitesse récente, tous axes ensemble : les plus grandes de chaque axe n'ont pas eu lieu en même temps. */
	double recentSpeed() {
		return Math.max(peakSpeed, olderPeakSpeed);
	}

	/**
	 * L'échantillon pesé est accepté et donne la vitesse connue {@code kept} (sans l'éventuelle marche montée) ; les impulsions qui l'ont
	 * expliqué sont consommées, ou gardées pour une dernière fois si le client n'a pas encore dit les avoir reçues. Sans autre cause que la
	 * dérive ou une vitesse posée, l'écart passé pour du bruit ne s'ajoute pas à la vitesse connue : répété à chaque déplacement, il finirait
	 * par compter.
	 */
	public void accept(Vec3 kept) {
		if (kept.length() > ceiling) {
			kept = kept.scale(ceiling / kept.length());
		}
		for (Iterator<Cause> applied = causes.iterator(); matched > 0; matched--) {
			Cause cause = applied.next();
			if (cause.adds()) {
				if (cause.heard >= 0 || cause.used) {
					applied.remove();
				}
				cause.used = true;
			}
		}
		follow(kept);
	}

	/**
	 * Échantillon hors du régime jugé, dans un milieu où un corps ne va pas plus vite que {@code top} de lui-même : la vitesse connue le suit
	 * jusque-là, ou jusqu'à celle qu'il avait déjà ou qu'une cause lui donne.
	 */
	public void follow(Vec3 move, double top) {
		if (weigh(move, Vec3.ZERO, null, top) > 0.0) {
			double limit = base == null ? SuitSettings.driftUnknownSpeed : Math.max(top, base.length());
			if (move.length() > limit) {
				move = move.scale(limit / move.length());
			}
		}
		accept(move);
	}

	/** Échantillon hors du régime jugé : la vitesse connue le suit. */
	public void follow(Vec3 move) {
		matched = 0;
		ceiling = Double.NaN;
		echo = false;
		velocity = move;
		if (marginSamples > 0 && --marginSamples == 0) {
			margin = 0.0;
			anchor = null;
			otherAnchor = null;
		}
		if (!causes.isEmpty()) {
			causes.removeIf(cause -> cause.heard >= 0 && ++cause.heard >= HEARD_SAMPLES);
		}
		if (++peakCount > PEAK_SAMPLES) {
			peakCount = 1;
			olderPeakX = peakX;
			olderPeakY = peakY;
			olderPeakZ = peakZ;
			olderPeakSpeed = peakSpeed;
			peakX = 0.0;
			peakY = 0.0;
			peakZ = 0.0;
			peakSpeed = 0.0;
		}
		peakX = Math.max(peakX, Math.abs(move.x));
		peakY = Math.max(peakY, Math.abs(move.y));
		peakZ = Math.max(peakZ, Math.abs(move.z));
		peakSpeed = Math.max(peakSpeed, move.length());
	}

	// --- Réserve ---------------------------------------------------------------------------------------------

	/**
	 * Prend l'élan inexpliqué {@code speed} de l'échantillon pesé, {@code move}, dans la marge puis la réserve ; faux (rien n'est pris) s'il
	 * n'y en a pas assez. La marge ne vaut qu'autour des vitesses qui l'ont ouverte ; ni l'une ni l'autre ne porte un joueur au-delà de
	 * {@link SuitSettings#driftUnknownSpeed}, sauf s'il allait déjà plus vite.
	 *
	 * @param margined la marge peut servir (faux : ce n'est pas la vitesse qui est en trop)
	 */
	public boolean tolerate(double speed, Vec3 move, boolean margined, long now) {
		if (reserveTick != Long.MIN_VALUE) {
			double refill = SuitSettings.driftUnexplainedSpeed * Math.max(0L, now - reserveTick) / SuitSettings.driftUnexplainedRefillTicks;
			reserve = Math.min(SuitSettings.driftUnexplainedSpeed, reserve + refill);
		}
		reserveTick = now;
		if (move.length() > Math.max(SuitSettings.driftUnknownSpeed, base == null ? 0.0 : base.length()) + NOISE) {
			return false;
		}
		double fromMargin = margined ? Math.min(margin, speed - Math.min(speed, beyondMargin(move))) : 0.0;
		if (speed > reserve + fromMargin) {
			return false;
		}
		margin -= fromMargin;
		reserve -= speed - fromMargin;
		return true;
	}

	/** Ce qui, dans {@code move}, dépasse la marge autour de la vitesse la plus proche qui l'a ouverte ; infini sans marge. */
	private double beyondMargin(Vec3 move) {
		if (anchor == null || marginSamples == 0) {
			return Double.POSITIVE_INFINITY;
		}
		double away = gain(move, anchor, NOISE);
		if (otherAnchor != null) {
			away = Math.min(away, gain(move, otherAnchor, NOISE));
		}
		return Math.max(0.0, away - span);
	}
}
