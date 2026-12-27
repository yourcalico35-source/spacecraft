package com.spacecraft.survival.look;

/**
 * Ce qu'un joueur laisse voir de l'état de sa combinaison, tassé dans un octet : casque fermé, réserve d'oxygène (couleur des voyants),
 * poussée du jetpack (flammes) et vol au jetpack (pose du corps, avec ou sans tenue). SpaceCraft n'envoie l'instantané de la combinaison
 * qu'à son porteur ; cet octet va aux autres joueurs, seulement quand il change ({@code ModAttachments#SUIT_STATUS}). Méthodes statiques
 * sur l'octet : rien n'est alloué, ni à chaque tick au serveur, ni à chaque image chez le client.
 */
public final class SuitStatus {
	private static final int HELMET_CLOSED = 1;
	private static final int OXYGEN_SHIFT = 1;
	private static final int THRUSTING = 8;
	private static final int FLYING = 16;
	private static final double LOW = 0.25;
	private static final double CRITICAL = 0.10;
	/** Casque ouvert, oxygène plein, jetpack éteint : état tant que le serveur n'a rien dit. */
	public static final byte CALM = 0;
	/** Joueur sans tenue porté par son jetpack : le reste de son état ne se verrait pas. */
	public static final byte ONLY_FLYING = FLYING;

	/** Réserve d'oxygène, telle que la montrent les voyants. */
	public enum Oxygen {
		GOOD, LOW, CRITICAL;

		private static final Oxygen[] ALL = values();
	}

	private SuitStatus() {
	}

	/** @param openAir le joueur respire l'air du dehors : une réserve vide n'est pas un danger, pas d'alarme rouge */
	public static byte pack(boolean helmetClosed, double oxygenFraction, boolean asphyxia, boolean openAir, boolean thrusting) {
		Oxygen oxygen = asphyxia || oxygenFraction < CRITICAL && !openAir ? Oxygen.CRITICAL : oxygenFraction < LOW ? Oxygen.LOW : Oxygen.GOOD;
		return pack(helmetClosed, oxygen, thrusting);
	}

	public static byte pack(boolean helmetClosed, Oxygen oxygen, boolean thrusting) {
		return (byte) ((helmetClosed ? HELMET_CLOSED : 0) | oxygen.ordinal() << OXYGEN_SHIFT | (thrusting ? THRUSTING : 0));
	}

	/** Le même état, porté ou non par le jetpack. */
	public static byte withFlight(byte status, boolean flying) {
		return (byte) (flying ? status | FLYING : status & ~FLYING);
	}

	public static boolean helmetClosed(byte status) {
		return (status & HELMET_CLOSED) != 0;
	}

	public static Oxygen oxygen(byte status) {
		return Oxygen.ALL[Math.min(status >> OXYGEN_SHIFT & 3, Oxygen.ALL.length - 1)];
	}

	public static boolean thrusting(byte status) {
		return (status & THRUSTING) != 0;
	}

	/** Jetpack allumé et pieds en l'air : pose de vol ({@code JetpackPose}). */
	public static boolean flying(byte status) {
		return (status & FLYING) != 0;
	}

	/** Buée sur la vitre : casque fermé et presque plus d'oxygène. */
	public static boolean fogged(byte status) {
		return helmetClosed(status) && oxygen(status) == Oxygen.CRITICAL;
	}
}
