package com.spacecraft.ship.thrust;

import com.spacecraft.content.block.ship.ThrusterVisual;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;

/**
 * Géométrie d'un panache de propulseur (THRUSTER_EFFECTS_DESIGN §4.1), logique pure : triangles en couleurs de sommets (rendu additif,
 * {@code dragonRays} de 26.1, recopié par le client depuis 26.2 : test de profondeur sans écriture, faces arrière éliminées), dans le
 * repère local du vaisseau, autour d'une bouche d'origine {@code O}, d'axe de sortie {@code A} et de rayon {@code r}, vus d'une caméra
 * {@code C} (même repère).
 *
 * <ul>
 *   <li><b>Longueur</b> {@code L = r × k × (0,2 + 0,8·√I) × (1 + scintillement)}, {@code k} du style (6 ionique, 8 hydrogène) ; longueur
 *       et profil de gaine viennent de {@link ThrusterFlame}, commun au rendu et aux dégâts ;</li>
 *   <li><b>deux rubans orientés vers la caméra</b> (gaine sur toute la longueur en {@value #SEGMENTS} segments, cœur sur les 45 %
 *       premiers en {@value #CORE_SEGMENTS}) : plan contenant {@code A}, côté {@code S = A × V} ({@code V} : de la caméra au milieu du
 *       jet), trois colonnes de sommets (bords d'alpha nul, centre lumineux), 4 triangles par segment ; pondérés par
 *       {@code √(1 − (A·V)²)}, pleins dès 20° hors de l'axe ;</li>
 *   <li><b>disque de bouche</b> (lueur de tuyère vue de face) : éventail de {@value #FAN} triangles (4 pour une bouche carrée) dans
 *       le plan de la bouche, {@value #MOUTH_OFFSET} bloc devant le fond, tourné vers l'extérieur ;</li>
 *   <li><b>halo dans l'axe</b> : disque face caméra de rayon {@code 1,4·r}, alpha {@code ∝ I·|A·V|} (vue du jet de face ou de dos).</li>
 * </ul>
 * Occultation (THRUSTER_DAMAGE_DESIGN D14, lot F) : une longueur libre {@code F} donnée ({@code maxLength}) coupe le dessin des rubans
 * et du voile à {@code min(L, F)}, le profil (largeurs, couleurs, scintillement) et la direction de vue {@code V} (orientation et poids
 * des rubans, plan et poids du halo) restant ceux de la flamme de longueur {@code L} : la flamme coupée coïncide avec la flamme entière
 * jusqu'à la coupe ; disque de bouche et halo, au fond de la tuyère, ne changent pas.
 * Tous les triangles sont enroulés face à la caméra (ou vers l'extérieur pour le disque de bouche). Niveaux de détail : au-delà de
 * {@value #FAR_DISTANCE} blocs, le cœur seul sur {@value #FAR_SEGMENTS} segments ; au-delà de {@value #MAX_DISTANCE} blocs, si le rayon
 * apparent est sous {@value #MIN_APPARENT_RADIUS} ou si {@code I <} {@value #MIN_INTENSITY}, rien.
 */
public final class PlumeGeometry {
	/** Destination des sommets : position (repère local) et couleur ARGB ; trois sommets par triangle. */
	@FunctionalInterface
	public interface Sink {
		void vertex(float x, float y, float z, int argb);
	}

	/** Segments de la gaine : 4 suffisent aux deux nœuds des diamants de choc (coût d'émission par image, 64 bouches ≤ 0,15 ms). */
	public static final int SEGMENTS = 4;
	/** Segments du cœur (court : 45 % de la longueur, il s'amincit d'un trait). */
	public static final int CORE_SEGMENTS = 2;
	public static final int FAR_SEGMENTS = 3;
	/** Triangles d'un éventail (disque de bouche ronde, halo) : 6 suffisent à ce rayon (lueur sans bord net) et allègent l'émission. */
	public static final int FAN = 6;
	public static final double FAR_DISTANCE = 128.0;
	public static final double MAX_DISTANCE = 256.0;
	public static final double MIN_APPARENT_RADIUS = 0.002;
	public static final double MIN_INTENSITY = 0.01;
	public static final double MOUTH_OFFSET = 0.02;
	/** Rayon du halo, en rayons de bouche. */
	public static final double HALO_RADIUS = 1.4;
	/** Marge de la portée d'élagage sur la longueur maximale. */
	public static final double REACH_MARGIN = 1.15;
	/** Part de la longueur couverte par le cœur. */
	public static final double CORE_LENGTH = 0.45;
	/** Demi-largeur du cœur, en rayons de bouche (bords transparents : la largeur perçue en est environ la moitié). */
	public static final double CORE_WIDTH = 0.45;
	/** En dessous de ce poids (rubans vus dans l'axe, halo vu de profil), la couche n'est pas émise. */
	private static final double MIN_WEIGHT = 0.02;
	private static final double MOUTH_ALPHA = 0.9;
	private static final double HALO_ALPHA = 0.85;
	/** Sinus de l'angle à l'axe au-delà duquel les rubans sont pleins (20°). */
	private static final double SIDE_FULL = Math.sin(Math.toRadians(20.0));
	/** Profils précalculés des rubans (pas de puissance ni de sinus par sommet) : {@value #SEGMENTS} et {@value #FAR_SEGMENTS} segments. */
	private static final Profile NEAR = new Profile(SEGMENTS);
	private static final Profile FAR = new Profile(FAR_SEGMENTS);
	private static final Profile CORE = new Profile(CORE_SEGMENTS);
	/** Cosinus et sinus des {@value #FAN} + 1 angles d'un éventail. */
	private static final double[] FAN_COS = new double[FAN + 1];
	private static final double[] FAN_SIN = new double[FAN + 1];

	static {
		for (int k = 0; k <= FAN; k++) {
			FAN_COS[k] = Math.cos(2.0 * Math.PI * k / FAN);
			FAN_SIN[k] = Math.sin(2.0 * Math.PI * k / FAN);
		}
	}

	/** Facteurs de largeur et d'alpha d'un ruban par rangée ({@code s = k / segments}). */
	private static final class Profile {
		final double[] s;
		final double[] coreWidth;
		final double[] coreAlpha;
		final double[] sheathWidth;
		final double[] shock;

		Profile(int segments) {
			s = new double[segments + 1];
			coreWidth = new double[segments + 1];
			coreAlpha = new double[segments + 1];
			sheathWidth = new double[segments + 1];
			shock = new double[segments + 1];
			for (int k = 0; k <= segments; k++) {
				double t = (double) k / segments;
				s[k] = t;
				coreWidth[k] = 0.35 + 0.65 * Math.sqrt(1.0 - t);
				coreAlpha[k] = Math.pow(1.0 - t, 0.7);
				sheathWidth[k] = ThrusterFlame.sheathProfile(t);
				// Deux nœuds de « diamants de choc » (étranglements au tiers et aux deux tiers) : modulation de largeur de 10 %.
				shock[k] = 1.0 + 0.10 * Math.sin(Math.PI * 3.0 * t);
			}
		}
	}

	private PlumeGeometry() {
	}

	/**
	 * Longueur du jet (blocs) d'une bouche de rayon {@code radius} à l'intensité {@code intensity}, scintillement {@code flicker} : la
	 * longueur commune {@link ThrusterFlame#length(double, double, double)} (nulle sous {@value #MIN_INTENSITY}) × {@code (1 + flicker)}.
	 */
	public static double length(PlumeStyle style, double radius, double intensity, double flicker) {
		return ThrusterFlame.length(style.lengthFactor(), radius, intensity) * (1.0 + flicker);
	}

	/** Longueur maximale : pleine poussée, scintillement à son maximum. */
	public static double maxLength(PlumeStyle style, double radius) {
		return length(style, radius, 1.0, style.flicker());
	}

	/** Portée d'élagage depuis l'origine de la bouche, le long de l'axe ({@code 1,15·Lmax}), plus le halo autour. */
	public static double reach(PlumeStyle style, double radius) {
		return REACH_MARGIN * maxLength(style, radius) + HALO_RADIUS * radius;
	}

	/**
	 * Longueur dessinée d'une flamme de longueur {@code length} coupée à la longueur libre {@code maxLength} : {@code min(L, F)}, jamais
	 * négative ; {@code F} infinie ou NaN (inconnue) : pas de coupe.
	 */
	public static double drawnLength(double length, double maxLength) {
		return maxLength < length ? Math.max(0.0, maxLength) : length;
	}

	/** Panache entier (sans coupe) : {@code emit(…, maxLength = +∞)}. */
	public static int emit(Sink sink, PlumeStyle style, double ox, double oy, double oz, Direction axis, Direction up, double radius,
			ThrusterVisual.Shape shape, double intensity, double flicker, double time, float seed, double cx, double cy, double cz) {
		return emit(sink, style, ox, oy, oz, axis, up, radius, shape, intensity, flicker, time, seed, cx, cy, cz, Double.POSITIVE_INFINITY);
	}

	/**
	 * Émet le panache d'une bouche. Renvoie le nombre de triangles écrits (0 : rien à dessiner).
	 *
	 * @param intensity intensité lissée, dans [0, 1]
	 * @param flicker   scintillement relatif de l'image (déjà borné par le style)
	 * @param time      temps de l'image (s), pour le bruit de largeur
	 * @param seed      graine du propulseur
	 * @param maxLength longueur libre {@code F} (blocs, depuis l'origine de la bouche, le long de l'axe) : rubans coupés à
	 *                  {@code min(L, F)} ({@link #drawnLength}), profil calculé sur {@code L} ; infinie ou NaN : flamme entière
	 */
	public static int emit(Sink sink, PlumeStyle style, double ox, double oy, double oz, Direction axis, Direction up, double radius,
			ThrusterVisual.Shape shape, double intensity, double flicker, double time, float seed, double cx, double cy, double cz, double maxLength) {
		if (!(intensity >= MIN_INTENSITY) || radius <= 0.0) {
			return 0;
		}
		double dx = ox - cx;
		double dy = oy - cy;
		double dz = oz - cz;
		double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
		if (distance > MAX_DISTANCE || distance > 0.0 && radius / distance < MIN_APPARENT_RADIUS) {
			return 0;
		}
		double i = Math.min(1.0, intensity);
		double brightness = Math.sqrt(i);
		double ax = axis.getStepX();
		double ay = axis.getStepY();
		double az = axis.getStepZ();
		double length = length(style, radius, i, flicker);
		double drawn = drawnLength(length, maxLength);
		// V : de la caméra au milieu du jet entier (longueur L, même coupé : orientation des rubans, poids et halo ne dépendent pas
		// de F, rien ne saute quand F change) ; S = A × V (côté des rubans).
		double vx = ox + ax * length * 0.5 - cx;
		double vy = oy + ay * length * 0.5 - cy;
		double vz = oz + az * length * 0.5 - cz;
		double vLength = Math.sqrt(vx * vx + vy * vy + vz * vz);
		if (vLength < 1.0e-9) {
			vx = ax;
			vy = ay;
			vz = az;
		} else {
			vx /= vLength;
			vy /= vLength;
			vz /= vLength;
		}
		double along = ax * vx + ay * vy + az * vz;
		// Poids des rubans : √(1 − (A·V)²), plein dès 20° hors de l'axe (ils restent orientés vers la caméra, seul le cas dans
		// l'axe est dégénéré), nul dans l'axe où le halo prend le relais.
		double side = Math.min(1.0, Math.sqrt(Math.max(0.0, 1.0 - along * along)) / SIDE_FULL);
		double sx = ay * vz - az * vy;
		double sy = az * vx - ax * vz;
		double sz = ax * vy - ay * vx;
		double sLength = Math.sqrt(sx * sx + sy * sy + sz * sz);
		if (sLength < 1.0e-6) {
			sx = up.getStepX();
			sy = up.getStepY();
			sz = up.getStepZ();
		} else {
			sx /= sLength;
			sy /= sLength;
			sz /= sLength;
		}
		Emitter out = new Emitter(sink, cx, cy, cz);
		boolean far = distance > FAR_DISTANCE;
		if (far) {
			if (side >= MIN_WEIGHT) {
				ribbon(out, style, true, ox, oy, oz, ax, ay, az, sx, sy, sz, length * CORE_LENGTH, CORE_WIDTH * radius, brightness * side, FAR_SEGMENTS,
					time, seed, drawn);
			}
			return out.triangles;
		}
		if (side >= MIN_WEIGHT) {
			ribbon(out, style, false, ox, oy, oz, ax, ay, az, sx, sy, sz, length, style.sheathWidth() * radius, brightness * side, SEGMENTS, time, seed,
				drawn);
			ribbon(out, style, true, ox, oy, oz, ax, ay, az, sx, sy, sz, length * CORE_LENGTH, CORE_WIDTH * radius, brightness * side, CORE_SEGMENTS,
				time, seed, drawn);
		}
		mouth(out, style, ox + ax * MOUTH_OFFSET, oy + ay * MOUTH_OFFSET, oz + az * MOUTH_OFFSET, axis, up, radius, shape, brightness);
		double axial = Math.abs(along);
		if (axial >= MIN_WEIGHT) {
			halo(out, style, ox + ax * radius * 0.3, oy + ay * radius * 0.3, oz + az * radius * 0.3, vx, vy, vz, up, HALO_RADIUS * radius,
				brightness * axial);
		}
		return out.triangles;
	}

	/** Le voile ({@link PlumeStyle#tint}) n'est pas émis au-delà (blocs), et s'efface sur les {@value #TINT_FADE} derniers : sans brouillard. */
	public static final double TINT_DISTANCE = 96.0;
	public static final double TINT_FADE = 32.0;

	/** Voile entier (sans coupe) : {@code emitTint(…, maxLength = +∞)}. */
	public static int emitTint(Sink sink, PlumeStyle style, double ox, double oy, double oz, Direction axis, double radius, double intensity,
			double flicker, double visibility, double cx, double cy, double cz) {
		return emitTint(sink, style, ox, oy, oz, axis, radius, intensity, flicker, visibility, cx, cy, cz, Double.POSITIVE_INFINITY);
	}

	/**
	 * Voile d'une bouche (style à voile seulement) : la forme de la gaine en quadrilatères (4 sommets chacun, mélange alpha, sans
	 * élimination des faces), {@value #FAR_SEGMENTS} segments, deux moitiés, du voile plein au centre à l'alpha nul aux bords et à la queue ;
	 * estompé au-delà de {@code TINT_DISTANCE − TINT_FADE} et multiplié par {@code visibility} (le type de rendu n'a pas de
	 * brouillard : l'appelant y passe {@code 1 − brouillard} au point, eau, brouillard épais et Cécité compris) ; coupé à
	 * {@code min(L, maxLength)} comme les rubans ({@link #drawnLength}). Renvoie le nombre de quadrilatères écrits.
	 */
	public static int emitTint(Sink sink, PlumeStyle style, double ox, double oy, double oz, Direction axis, double radius, double intensity,
			double flicker, double visibility, double cx, double cy, double cz, double maxLength) {
		if (!style.tinted() || !(intensity >= MIN_INTENSITY) || radius <= 0.0 || !(visibility > 0.0)) {
			return 0;
		}
		double distance = Math.sqrt((ox - cx) * (ox - cx) + (oy - cy) * (oy - cy) + (oz - cz) * (oz - cz));
		double fade = Math.clamp((TINT_DISTANCE - distance) / TINT_FADE, 0.0, 1.0);
		if (fade <= 0.0 || radius / Math.max(distance, 1.0e-6) < MIN_APPARENT_RADIUS) {
			return 0;
		}
		double i = Math.min(1.0, intensity);
		double ax = axis.getStepX();
		double ay = axis.getStepY();
		double az = axis.getStepZ();
		double length = length(style, radius, i, flicker);
		double drawn = drawnLength(length, maxLength);
		if (!(drawn > 0.0)) {
			return 0;
		}
		// V sur la flamme entière, comme les rubans ({@link #emit}).
		double vx = ox + ax * length * 0.5 - cx;
		double vy = oy + ay * length * 0.5 - cy;
		double vz = oz + az * length * 0.5 - cz;
		double vLength = Math.sqrt(vx * vx + vy * vy + vz * vz);
		if (vLength < 1.0e-9) {
			return 0;
		}
		vx /= vLength;
		vy /= vLength;
		vz /= vLength;
		double along = ax * vx + ay * vy + az * vz;
		double side = Math.min(1.0, Math.sqrt(Math.max(0.0, 1.0 - along * along)) / SIDE_FULL);
		if (side < MIN_WEIGHT) {
			return 0;
		}
		double sx = ay * vz - az * vy;
		double sy = az * vx - ax * vz;
		double sz = ax * vy - ay * vx;
		double sLength = Math.sqrt(sx * sx + sy * sy + sz * sz);
		sx /= sLength;
		sy /= sLength;
		sz /= sLength;
		double width = style.sheathWidth() * radius;
		double alpha = style.tintAlpha() * Math.sqrt(i) * side * fade * Math.min(1.0, visibility);
		int edge = style.tint() & 0x00FFFFFF;
		int quads = 0;
		for (int k = 1; k <= FAR_SEGMENTS; k++) {
			double s0 = FAR.s[k - 1];
			double s1 = FAR.s[k];
			double w0 = width * FAR.sheathWidth[k - 1];
			double w1 = width * FAR.sheathWidth[k];
			boolean cut = length * s1 > drawn;
			if (cut) {
				// Dernier quadrilatère arrêté à la coupe : bord interpolé sur celui du voile entier (même forme jusque-là).
				double f = Math.clamp((drawn / length - s0) / (s1 - s0), 0.0, 1.0);
				w1 = w0 + (w1 - w0) * f;
				s1 = s0 + (s1 - s0) * f;
			}
			int c0 = argb(alpha * (1.0 - s0), style.tint());
			int c1 = argb(alpha * (1.0 - s1), style.tint());
			double p0x = ox + ax * length * s0;
			double p0y = oy + ay * length * s0;
			double p0z = oz + az * length * s0;
			double p1x = ox + ax * length * s1;
			double p1y = oy + ay * length * s1;
			double p1z = oz + az * length * s1;
			for (int sign = -1; sign <= 1; sign += 2) {
				sink.vertex((float) p0x, (float) p0y, (float) p0z, c0);
				sink.vertex((float) (p0x + sx * w0 * sign), (float) (p0y + sy * w0 * sign), (float) (p0z + sz * w0 * sign), edge);
				sink.vertex((float) (p1x + sx * w1 * sign), (float) (p1y + sy * w1 * sign), (float) (p1z + sz * w1 * sign), edge);
				sink.vertex((float) p1x, (float) p1y, (float) p1z, c1);
				quads++;
			}
			if (cut) {
				break;
			}
		}
		return quads;
	}

	/**
	 * Brouillard du rendu vanilla en un point relatif à la caméra (comme {@code total_fog_value} de {@code fog.glsl}) : le plus fort
	 * du brouillard d'environnement (distance sphérique) et de celui de la distance de vue (distance cylindrique), dans [0, 1].
	 */
	public static double fogValue(double x, double y, double z, double environmentalStart, double environmentalEnd, double renderDistanceStart,
			double renderDistanceEnd) {
		double spherical = Math.sqrt(x * x + y * y + z * z);
		double cylindrical = Math.max(Math.sqrt(x * x + z * z), Math.abs(y));
		return Math.max(linearFog(spherical, environmentalStart, environmentalEnd), linearFog(cylindrical, renderDistanceStart, renderDistanceEnd));
	}

	private static double linearFog(double distance, double start, double end) {
		if (distance <= start) {
			return 0.0;
		}
		return distance >= end ? 1.0 : (distance - start) / (end - start);
	}

	/** Nombre de triangles d'une bouche vue de profil (rubans, disque), hors halo : {@code 4 × (segments + segments du cœur) + disque}. */
	public static int sideTriangles(ThrusterVisual.Shape shape) {
		return 4 * (SEGMENTS + CORE_SEGMENTS) + (shape == ThrusterVisual.Shape.SQUARE ? 4 : FAN);
	}

	/** Plafond de triangles d'une bouche (vue de biais, bouche ronde : rubans, disque et halo). */
	public static int maxTriangles() {
		return sideTriangles(ThrusterVisual.Shape.ROUND) + FAN;
	}

	/**
	 * Ruban face caméra le long de l'axe : {@code segments + 1} rangées de trois sommets (bords transparents, centre lumineux), largeur
	 * décroissante vers la queue ; gaine : du « milieu » à la « queue » (alpha nul au bout), cœur : du blanc du cœur au « milieu ».
	 * Coupé à {@code limit} (blocs depuis l'origine) : le segment qui la franchit s'y arrête, sa dernière rangée interpolée entre ses
	 * deux rangées (position, largeur, couleur : exactement le ruban entier à cet endroit), les suivants ne sont pas émis.
	 */
	private static void ribbon(Emitter out, PlumeStyle style, boolean core, double ox, double oy, double oz, double ax, double ay, double az,
			double sx, double sy, double sz, double length, double width, double weight, int segments, double time, float seed, double limit) {
		if (!(limit > 0.0)) {
			return;
		}
		Profile profile = segments == SEGMENTS ? NEAR : segments == FAR_SEGMENTS ? FAR : segments == CORE_SEGMENTS ? CORE : new Profile(segments);
		// Ruban plan : l'enroulement d'une moitié vaut pour tous ses triangles. Avec l'ordre (bord, centre, centre suivant), la normale de
		// la moitié de signe σ est ∝ −σ·(S × A) ; elle regarde la caméra si −σ·(S × A)·(C − O) > 0 (constant sur le plan).
		double nx = sy * az - sz * ay;
		double ny = sz * ax - sx * az;
		double nz = sx * ay - sy * ax;
		double toCamera = nx * (out.cx - ox) + ny * (out.cy - oy) + nz * (out.cz - oz);
		double previousX = 0.0;
		double previousY = 0.0;
		double previousZ = 0.0;
		double previousWidth = 0.0;
		int previousColor = 0;
		for (int k = 0; k <= segments; k++) {
			double s = profile.s[k];
			double px = ox + ax * length * s;
			double py = oy + ay * length * s;
			double pz = oz + az * length * s;
			double w;
			int color;
			if (core) {
				w = width * profile.coreWidth[k];
				color = argb(style.coreAlpha() * weight * profile.coreAlpha[k], lerp(style.core(), style.middle(), s));
			} else {
				w = width * profile.sheathWidth[k];
				if (style.shockDiamonds()) {
					w *= profile.shock[k];
				}
				int rgb = s < 0.35 ? lerp(style.middle(), style.sheath(), s / 0.35) : lerp(style.sheath(), style.tail(), (s - 0.35) / 0.65);
				color = argb(style.sheathAlpha() * weight * (1.0 - s), rgb);
			}
			// Bruit de largeur, propre au propulseur, qui varie à chaque image (sinus tabulé).
			w *= 1.0 + 0.06 * Mth.sin((float) (seed * 7.31 + k * 2.13 + time * (core ? 37.0 : 23.0)));
			boolean cut = k > 0 && length * s > limit;
			if (cut) {
				double f = Math.clamp((limit - length * profile.s[k - 1]) / (length * (s - profile.s[k - 1])), 0.0, 1.0);
				px = previousX + (px - previousX) * f;
				py = previousY + (py - previousY) * f;
				pz = previousZ + (pz - previousZ) * f;
				w = previousWidth + (w - previousWidth) * f;
				color = lerpArgb(previousColor, color, f);
			}
			if (k > 0) {
				int previousEdge = previousColor & 0x00FFFFFF;
				int edge = color & 0x00FFFFFF;
				// Moitié gauche : bord(k−1), centre(k−1), centre(k), bord(k) ; moitié droite de même.
				for (int sign = -1; sign <= 1; sign += 2) {
					boolean flip = -sign * toCamera <= 0.0;
					double e0x = previousX + sx * previousWidth * sign;
					double e0y = previousY + sy * previousWidth * sign;
					double e0z = previousZ + sz * previousWidth * sign;
					double e1x = px + sx * w * sign;
					double e1y = py + sy * w * sign;
					double e1z = pz + sz * w * sign;
					out.write(flip, e0x, e0y, e0z, previousEdge, previousX, previousY, previousZ, previousColor, px, py, pz, color);
					out.write(flip, e0x, e0y, e0z, previousEdge, px, py, pz, color, e1x, e1y, e1z, edge);
				}
			}
			previousX = px;
			previousY = py;
			previousZ = pz;
			previousWidth = w;
			previousColor = color;
			if (cut) {
				return;
			}
		}
	}

	/** Disque de bouche, tourné vers l'extérieur ({@code +A}) : centre du cœur, bord du « milieu ». */
	private static void mouth(Emitter out, PlumeStyle style, double mx, double my, double mz, Direction axis, Direction up, double radius,
			ThrusterVisual.Shape shape, double brightness) {
		double ux = up.getStepX();
		double uy = up.getStepY();
		double uz = up.getStepZ();
		double ax = axis.getStepX();
		double ay = axis.getStepY();
		double az = axis.getStepZ();
		// E = A × U.
		double ex = ay * uz - az * uy;
		double ey = az * ux - ax * uz;
		double ez = ax * uy - ay * ux;
		int center = argb(MOUTH_ALPHA * brightness, style.core());
		int rim = argb(0.45 * brightness, style.middle());
		double r = radius * 0.95;
		if (shape == ThrusterVisual.Shape.SQUARE) {
			double[][] corners = {{1, 1}, {-1, 1}, {-1, -1}, {1, -1}};
			for (int k = 0; k < 4; k++) {
				double[] a = corners[k];
				double[] b = corners[(k + 1) % 4];
				// Coins dans le sens (U + E) → (E − U) → … : normale ∝ U × E = A, tournée vers l'extérieur.
				out.write(false, mx, my, mz, center, mx + (ux * a[0] + ex * a[1]) * r, my + (uy * a[0] + ey * a[1]) * r,
					mz + (uz * a[0] + ez * a[1]) * r, rim, mx + (ux * b[0] + ex * b[1]) * r, my + (uy * b[0] + ey * b[1]) * r,
					mz + (uz * b[0] + ez * b[1]) * r, rim);
			}
			return;
		}
		fan(out, mx, my, mz, ux, uy, uz, ex, ey, ez, r, center, rim, ax, ay, az);
	}

	/** Halo face caméra (plan perpendiculaire à {@code V}), du centre coloré au bord transparent. */
	private static void halo(Emitter out, PlumeStyle style, double hx, double hy, double hz, double vx, double vy, double vz, Direction up,
			double radius, double weight) {
		// Base du plan : P = V × U (ou une autre perpendiculaire), Q = V × P.
		double px = vy * up.getStepZ() - vz * up.getStepY();
		double py = vz * up.getStepX() - vx * up.getStepZ();
		double pz = vx * up.getStepY() - vy * up.getStepX();
		double pLength = Math.sqrt(px * px + py * py + pz * pz);
		if (pLength < 1.0e-6) {
			px = vy * 0.0 - vz * 1.0;
			py = vz * 0.0 - vx * 0.0;
			pz = vx * 1.0 - vy * 0.0;
			pLength = Math.sqrt(px * px + py * py + pz * pz);
			if (pLength < 1.0e-6) {
				px = 1.0;
				py = 0.0;
				pz = 0.0;
				pLength = 1.0;
			}
		}
		px /= pLength;
		py /= pLength;
		pz /= pLength;
		double qx = vy * pz - vz * py;
		double qy = vz * px - vx * pz;
		double qz = vx * py - vy * px;
		int center = argb(HALO_ALPHA * weight, lerp(style.middle(), style.halo(), 0.4));
		int rim = style.halo() & 0x00FFFFFF;
		fan(out, hx, hy, hz, px, py, pz, qx, qy, qz, radius, center, rim, Double.NaN, 0.0, 0.0);
	}

	/**
	 * Éventail de {@value #FAN} triangles autour d'un centre, dans le plan ({@code P}, {@code Q}) ; tourné vers {@code n} s'il est
	 * donné, sinon vers la caméra.
	 */
	private static void fan(Emitter out, double cx, double cy, double cz, double px, double py, double pz, double qx, double qy, double qz,
			double radius, int center, int rim, double nx, double ny, double nz) {
		// Éventail plan, angles croissants de P vers Q : normale ∝ P × Q pour tous ses triangles, à tourner vers n ou vers la caméra.
		double fx = py * qz - pz * qy;
		double fy = pz * qx - px * qz;
		double fz = px * qy - py * qx;
		boolean flip = Double.isNaN(nx) ? fx * (out.cx - cx) + fy * (out.cy - cy) + fz * (out.cz - cz) < 0.0 : fx * nx + fy * ny + fz * nz < 0.0;
		double previousX = cx + px * radius;
		double previousY = cy + py * radius;
		double previousZ = cz + pz * radius;
		for (int k = 1; k <= FAN; k++) {
			double c = FAN_COS[k] * radius;
			double s = FAN_SIN[k] * radius;
			double x = cx + px * c + qx * s;
			double y = cy + py * c + qy * s;
			double z = cz + pz * c + qz * s;
			out.write(flip, cx, cy, cz, center, previousX, previousY, previousZ, rim, x, y, z, rim);
			previousX = x;
			previousY = y;
			previousZ = z;
		}
	}

	private static int argb(double alpha, int rgb) {
		int a = (int) (Math.clamp(alpha, 0.0, 1.0) * 255.0 + 0.5);
		return a << 24 | rgb & 0x00FFFFFF;
	}

	/** Mélange linéaire de deux couleurs ARGB, canal par canal (comme l'interpolation des couleurs de sommets). */
	static int lerpArgb(int from, int to, double t) {
		double u = Math.clamp(t, 0.0, 1.0);
		int a = (int) Math.round((from >>> 24) * (1.0 - u) + (to >>> 24) * u);
		return a << 24 | lerp(from, to, u);
	}

	/** Mélange linéaire de deux couleurs RGB. */
	static int lerp(int from, int to, double t) {
		double u = Math.clamp(t, 0.0, 1.0);
		int r = (int) Math.round(((from >> 16) & 0xFF) * (1.0 - u) + ((to >> 16) & 0xFF) * u);
		int g = (int) Math.round(((from >> 8) & 0xFF) * (1.0 - u) + ((to >> 8) & 0xFF) * u);
		int b = (int) Math.round((from & 0xFF) * (1.0 - u) + (to & 0xFF) * u);
		return r << 16 | g << 8 | b;
	}

	/** Écrit les triangles dans le sens voulu (enroulement décidé une fois par moitié de ruban ou par éventail). */
	private static final class Emitter {
		private final Sink sink;
		final double cx;
		final double cy;
		final double cz;
		int triangles;

		Emitter(Sink sink, double cx, double cy, double cz) {
			this.sink = sink;
			this.cx = cx;
			this.cy = cy;
			this.cz = cz;
		}

		void write(boolean flip, double ax, double ay, double az, int ca, double bx, double by, double bz, int cb, double qx, double qy,
				double qz, int cq) {
			sink.vertex((float) ax, (float) ay, (float) az, ca);
			if (flip) {
				sink.vertex((float) qx, (float) qy, (float) qz, cq);
				sink.vertex((float) bx, (float) by, (float) bz, cb);
			} else {
				sink.vertex((float) bx, (float) by, (float) bz, cb);
				sink.vertex((float) qx, (float) qy, (float) qz, cq);
			}
			triangles++;
		}
	}
}
