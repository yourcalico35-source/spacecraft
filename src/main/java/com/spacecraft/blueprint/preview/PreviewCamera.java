package com.spacecraft.blueprint.preview;

/**
 * Caméra de l'aperçu 3D des plans (P9_DESIGN §9.9) : lacet, tangage, zoom, rotation automatique, cadrage et cadence des rendus.
 * Pure (le temps, en millisecondes, est passé en argument), testée en JUnit ({@code PreviewCameraTest}). Fil du client.
 *
 * <p><b>Gestes.</b> Rotation automatique de {@value #AUTO_DEGREES_PER_SECOND}°/s, en pause pendant un glisser et
 * {@value #RESUME_DELAY_MS} ms après un geste (fin d'un glisser, cran de molette). Glisser : {@value #DRAG_DEGREES_PER_PIXEL}° par pixel d'interface, tangage borné entre
 * {@value #MIN_PITCH}° et {@value #MAX_PITCH}°. Molette : zoom ×{@value #ZOOM_STEP} par cran, entre {@value #MIN_ZOOM} et
 * {@value #MAX_ZOOM}. Double-clic (deux appuis en moins de {@value #DOUBLE_CLICK_MS} ms) : retour à la vue de départ.
 *
 * <p><b>Cadence.</b> La vue rendue ({@link #view}) ne change qu'une fois par tranche de temps : au plus {@value #FAST_HZ} rendus par
 * seconde, {@value #SLOW_HZ} pendant la rotation automatique d'un maillage de plus de {@value #HEAVY_QUADS} quads (un geste garde
 * {@value #FAST_HZ} Hz). Une vue qui ne bouge pas n'est pas rendue de nouveau : la texture est réutilisée.
 *
 * <p><b>Cadrage.</b> {@link #pixelsPerBlock} : la sphère qui entoure la boîte du plan occupe {@value #FILL} × 2 du côté de la vue
 * au zoom 1. Le plan entier reste donc visible quelle que soit sa forme et son orientation.
 */
public final class PreviewCamera {
	public static final float DEFAULT_YAW = 225.0F;
	public static final float DEFAULT_PITCH = 25.0F;
	public static final float MIN_PITCH = -60.0F;
	public static final float MAX_PITCH = 80.0F;
	public static final float MIN_ZOOM = 0.5F;
	public static final float MAX_ZOOM = 3.0F;
	public static final float ZOOM_STEP = 1.1F;
	public static final float DRAG_DEGREES_PER_PIXEL = 0.8F;
	public static final float AUTO_DEGREES_PER_SECOND = 18.0F;
	public static final long RESUME_DELAY_MS = 3_000L;
	public static final long DOUBLE_CLICK_MS = 250L;
	public static final int FAST_HZ = 30;
	public static final int SLOW_HZ = 10;
	public static final int HEAVY_QUADS = 60_000;
	/** Rayon de la sphère englobante, en fraction du côté de la vue, au zoom 1. */
	public static final float FILL = 0.42F;
	/** Pas de temps maximal de la rotation automatique : pas de saut après une pause (panneau caché, jeu figé). */
	static final long MAX_STEP_MS = 250L;

	/** Vue à rendre : lacet et tangage en degrés, zoom. */
	public record View(float yaw, float pitch, float zoom) {
	}

	private float yaw = DEFAULT_YAW;
	private float pitch = DEFAULT_PITCH;
	private float zoom = 1.0F;
	private boolean dragging;
	private long lastInteraction = Long.MIN_VALUE / 2;
	private long lastPress = Long.MIN_VALUE / 2;
	private long lastAdvance = Long.MIN_VALUE;
	private View rendered = new View(DEFAULT_YAW, DEFAULT_PITCH, 1.0F);
	private int renderedHz;
	private long renderedSlot = Long.MIN_VALUE;

	/** Rayon de la sphère qui entoure une boîte de {@code sx × sy × sz} blocs (au moins un demi-bloc). */
	public static float radius(int sx, int sy, int sz) {
		return Math.max(0.5F, 0.5F * (float) Math.sqrt((double) sx * sx + (double) sy * sy + (double) sz * sz));
	}

	/** Pixels par bloc pour une vue de {@code viewSize} px, une sphère englobante de rayon {@code radius} et le zoom {@code zoom}. */
	public static float pixelsPerBlock(float viewSize, float radius, float zoom) {
		return viewSize * FILL / Math.max(radius, 0.5F) * zoom;
	}

	public float yaw() {
		return yaw;
	}

	public float pitch() {
		return pitch;
	}

	public float zoom() {
		return zoom;
	}

	public boolean dragging() {
		return dragging;
	}

	/** Vue de départ (nouveau plan, double-clic) ; la pause de la rotation automatique n'est pas touchée. */
	public void reset() {
		yaw = DEFAULT_YAW;
		pitch = DEFAULT_PITCH;
		zoom = 1.0F;
	}

	/**
	 * Bouton gauche enfoncé dans la vue : début d'un glisser. Un second appui moins de {@value #DOUBLE_CLICK_MS} ms après le
	 * premier est un double-clic : la vue revient au départ et la méthode répond vrai.
	 */
	public boolean press(long nowMs) {
		boolean twice = nowMs - lastPress <= DOUBLE_CLICK_MS;
		lastPress = twice ? Long.MIN_VALUE / 2 : nowMs;
		dragging = true;
		lastInteraction = nowMs;
		if (twice) {
			reset();
		}
		return twice;
	}

	/** Glisser de ({@code dx}, {@code dy}) pixels d'interface ; sans effet hors d'un glisser. */
	public void drag(double dx, double dy, long nowMs) {
		if (!dragging) {
			return;
		}
		yaw = wrap(yaw + (float) dx * DRAG_DEGREES_PER_PIXEL);
		pitch = Math.clamp(pitch + (float) dy * DRAG_DEGREES_PER_PIXEL, MIN_PITCH, MAX_PITCH);
		lastInteraction = nowMs;
	}

	/** Bouton relâché : fin du glisser ; la rotation automatique reprend {@value #RESUME_DELAY_MS} ms plus tard. */
	public void release(long nowMs) {
		if (dragging) {
			dragging = false;
			lastInteraction = nowMs;
		}
	}

	/**
	 * Molette : {@code notches} crans (positif : rapprocher). C'est un geste : la rotation automatique s'arrête
	 * {@value #RESUME_DELAY_MS} ms, et la vue suit à {@value #FAST_HZ} Hz même pour un gros maillage.
	 */
	public void scroll(double notches, long nowMs) {
		if (notches != 0.0 && Double.isFinite(notches)) {
			zoom = Math.clamp(zoom * (float) Math.pow(ZOOM_STEP, notches), MIN_ZOOM, MAX_ZOOM);
			lastInteraction = nowMs;
		}
	}

	/** La rotation automatique tourne à {@code nowMs} : pas de glisser, et le dernier geste date d'au moins {@value #RESUME_DELAY_MS} ms. */
	public boolean autoRotating(long nowMs) {
		return !dragging && nowMs - lastInteraction >= RESUME_DELAY_MS;
	}

	/** Fait avancer la rotation automatique jusqu'à {@code nowMs} (pas borné à {@value #MAX_STEP_MS} ms). */
	public void advance(long nowMs) {
		long step = lastAdvance == Long.MIN_VALUE ? 0L : Math.clamp(nowMs - lastAdvance, 0L, MAX_STEP_MS);
		lastAdvance = nowMs;
		if (step > 0L && autoRotating(nowMs)) {
			// Au moment de la reprise, seule la part du pas qui suit la fin de la pause compte.
			long turning = Math.min(step, nowMs - (lastInteraction + RESUME_DELAY_MS));
			yaw = wrap(yaw + AUTO_DEGREES_PER_SECOND * turning / 1000.0F);
		}
	}

	/**
	 * Vue à rendre à {@code nowMs} pour un maillage de {@code quads} quads : la vue courante si elle a changé et que la tranche de
	 * temps de la cadence ({@value #FAST_HZ} ou {@value #SLOW_HZ} Hz) n'a pas encore eu son rendu, sinon la dernière vue rendue.
	 */
	public View view(long nowMs, int quads) {
		View current = new View(yaw, pitch, zoom);
		int hz = quads > HEAVY_QUADS && autoRotating(nowMs) ? SLOW_HZ : FAST_HZ;
		long slot = Math.floorDiv(nowMs * hz, 1000L);
		if (renderedSlot == Long.MIN_VALUE || !current.equals(rendered) && (hz != renderedHz || slot != renderedSlot)) {
			rendered = current;
			renderedHz = hz;
			renderedSlot = slot;
		}
		return rendered;
	}

	private static float wrap(float degrees) {
		float wrapped = degrees % 360.0F;
		return wrapped < 0.0F ? wrapped + 360.0F : wrapped;
	}
}
