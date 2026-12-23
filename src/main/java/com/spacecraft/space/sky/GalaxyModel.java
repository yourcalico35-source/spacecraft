package com.spacecraft.space.sky;

/**
 * Modèle procédural de la Voie lactée (P6C_DESIGN, « Voie lactée ») : radiance du fond nébuleux dans une direction 3D, sans
 * dépendance à Minecraft. Tout est calculé à partir de la direction (bruits 3D sur la sphère) : aucune couture entre les faces
 * du cubemap, aucun motif répété.
 *
 * <p><b>Repère galactique</b> fixe dans le repère du monde (comme le Soleil et les étoiles de l'espace, qui ne tournent pas) :
 * centre galactique C à l'azimut {@value #CORE_AZIMUTH_DEG}° (0 au nord −Z, 90 à l'est +X) et {@value #CORE_ELEVATION_DEG}°
 * au-dessus de l'horizon, plan galactique incliné de {@value #PLANE_TILT_DEG}° sur l'horizontale (pôle nord galactique N à
 * {@value #PLANE_TILT_DEG}° du zénith), la bande montant du cœur vers le nord puis redescendant à l'est, à 25° du Soleil.
 * Longitude l (de C vers E = N × C), latitude b.
 *
 * <p><b>Composantes</b> (radiance linéaire, puis courbe de tons {@link #toneMap}) :
 * <ul>
 *   <li>disque : profil vertical sech² plus une aile large, épaisseur et ligne médiane qui varient le long de la bande, éclat
 *       qui décroît du centre vers l'anticentre, nuages d'étoiles (fBm log-normal, allongé le long du plan) et grain fin ;</li>
 *   <li>renflement du cœur : ellipse aplatie, profil exponentiel plus un halo gaussien ;</li>
 *   <li>poussière : bruit « ridgé » à domaine déformé (filaments), amas à grande échelle et grande faille le long de la ligne
 *       médiane côté l &gt; 0 ; absorption {@code exp(−τ·k)} plus forte en bleu (rougissement), lueur brune diffusée ;</li>
 *   <li>nébuleuses : trois couches de couleur le long de la bande (fBm seuillé, texture filamenteuse), quelques taches
 *       isolées, deux galaxies lointaines (spirale inclinée, petite spirale de face) ;</li>
 *   <li>voile : fond presque noir, très léger bruit coloré et cirrus à peine visibles hors de la bande.</li>
 * </ul>
 * Sans état modifiable après construction : {@link #radiance} et {@link #color} sont sûres depuis plusieurs fils.
 */
public final class GalaxyModel {
	/** Graine fixe : même ciel pour tout le monde. */
	public static final long SEED = 0x5E_6A1A_C71CL;
	public static final double CORE_AZIMUTH_DEG = 290.0;
	public static final double CORE_ELEVATION_DEG = 35.0;
	public static final double PLANE_TILT_DEG = 60.0;
	/** Exposition de la courbe de tons : {@code (1 − exp(−E·L))^(1/2,2)}. */
	static final double EXPOSURE = 1.0;

	/** Axes galactiques dans le repère du monde : centre (l = 0, b = 0), pôle nord (b = 90°), l = 90° (N × C). */
	private static final double[] CENTER;
	private static final double[] NORTH;
	private static final double[] EAST;

	static {
		CENTER = compass(CORE_AZIMUTH_DEG, CORE_ELEVATION_DEG);
		// Pôle : perpendiculaire à C, à PLANE_TILT du zénith. Dans le plan ⟂ C, de base (Y', C × Y') où Y' est le zénith projeté :
		// N = cos φ·Y' + sin φ·(C × Y'), N·Y = cos φ·|Y'| = cos(tilt). Signe de φ : la bande monte du cœur vers le nord.
		double[] up = {-CENTER[1] * CENTER[0], 1.0 - CENTER[1] * CENTER[1], -CENTER[1] * CENTER[2]};
		double upLength = Math.sqrt(dot(up, up));
		up = scale(up, 1.0 / upLength);
		double[] side = cross(CENTER, up);
		double cosPhi = Math.cos(Math.toRadians(PLANE_TILT_DEG)) / upLength;
		double phi = -Math.acos(Math.clamp(cosPhi, -1.0, 1.0));
		NORTH = normalize(new double[] {Math.cos(phi) * up[0] + Math.sin(phi) * side[0], Math.cos(phi) * up[1] + Math.sin(phi) * side[1],
			Math.cos(phi) * up[2] + Math.sin(phi) * side[2]});
		EAST = cross(NORTH, CENTER);
	}

	private final GalaxyPalette palette;
	private final GalaxyNoise bandNoise;
	private final GalaxyNoise cloudNoise;
	private final GalaxyNoise grainNoise;
	private final GalaxyNoise warpNoise;
	private final GalaxyNoise dustNoise;
	private final GalaxyNoise nebulaNoise;
	private final GalaxyNoise veilNoise;
	private final Spot[] spots;
	private final Galaxy[] galaxies;

	public GalaxyModel(GalaxyPalette palette) {
		this(palette, SEED);
	}

	public GalaxyModel(GalaxyPalette palette, long seed) {
		this.palette = palette;
		this.bandNoise = new GalaxyNoise(seed);
		this.cloudNoise = new GalaxyNoise(seed + 1);
		this.grainNoise = new GalaxyNoise(seed + 2);
		this.warpNoise = new GalaxyNoise(seed + 3);
		this.dustNoise = new GalaxyNoise(seed + 4);
		this.nebulaNoise = new GalaxyNoise(seed + 5);
		this.veilNoise = new GalaxyNoise(seed + 6);
		this.spots = new Spot[] {
			// Grand complexe d'émission dans la bande (type Carène), cœur rouge, bord bleu.
			new Spot(-38.0, -0.8, 4.5, palette.nebulaC, palette.nebulaA, 0.12),
			// Petites régions HII près du cœur (type Lagune, Aigle).
			new Spot(6.0, -1.4, 1.6, palette.nebulaC, palette.nebulaB, 0.16),
			new Spot(17.0, 0.9, 1.2, palette.nebulaC, palette.nebulaA, 0.12),
			// Région du Cygne, rouge.
			new Spot(78.0, 1.5, 4.0, palette.nebulaC, palette.nebulaC, 0.07),
			// Nébuleuses isolées hors de la bande : bleue (réflexion), grande violette diffuse, petite mixte.
			new Spot(-96.0, -15.0, 2.6, palette.nebulaA, palette.nebulaA, 0.05),
			new Spot(152.0, -19.0, 7.0, palette.nebulaB, palette.nebulaC, 0.02),
			new Spot(-150.0, 24.0, 3.2, palette.nebulaA, palette.nebulaB, 0.025)};
		this.galaxies = new Galaxy[] {new Galaxy(121.0, -21.5, 4.5, 76.0, 35.0, 0.070), new Galaxy(-62.0, 47.0, 1.8, 30.0, 110.0, 0.060)};
	}

	public GalaxyPalette palette() {
		return palette;
	}

	// --- Repère ----------------------------------------------------------------------------------------------------------

	/** Direction du monde (unitaire) d'après un azimut de boussole (0 nord −Z, 90 est +X) et une hauteur, en degrés. */
	public static double[] compass(double azimuthDeg, double elevationDeg) {
		double a = Math.toRadians(azimuthDeg);
		double e = Math.toRadians(elevationDeg);
		return new double[] {Math.sin(a) * Math.cos(e), Math.sin(e), -Math.cos(a) * Math.cos(e)};
	}

	/** Direction du monde du point galactique (l, b) en degrés. */
	public static double[] galacticToWorld(double lDeg, double bDeg) {
		double l = Math.toRadians(lDeg);
		double b = Math.toRadians(bDeg);
		double gx = Math.cos(b) * Math.cos(l);
		double gy = Math.sin(b);
		double gz = Math.cos(b) * Math.sin(l);
		return new double[] {gx * CENTER[0] + gy * NORTH[0] + gz * EAST[0], gx * CENTER[1] + gy * NORTH[1] + gz * EAST[1],
			gx * CENTER[2] + gy * NORTH[2] + gz * EAST[2]};
	}

	/** Coordonnées galactiques (gx vers le centre, gy vers le pôle nord, gz vers l = 90°) d'une direction du monde. */
	public static double[] worldToGalactic(double x, double y, double z) {
		return new double[] {x * CENTER[0] + y * CENTER[1] + z * CENTER[2], x * NORTH[0] + y * NORTH[1] + z * NORTH[2],
			x * EAST[0] + y * EAST[1] + z * EAST[2]};
	}

	public static double[] center() {
		return CENTER.clone();
	}

	public static double[] north() {
		return NORTH.clone();
	}

	// --- Radiance --------------------------------------------------------------------------------------------------------

	/** Mémoire de travail d'un fil (une par fil : {@link #color} et {@link #radiance} ne l'allouent pas). */
	public static final class Sample {
		double l;
		double al;
		double bb;
		double hCore;
		double lon;
		double profile;
		double clouds;
		double tau;
		double qx;
		double qy;
		double qz;
		double py;
		final double[] rgb = new double[3];

		/** Radiance linéaire (rouge, vert, bleu) du dernier appel à {@link #radiance}. */
		public double[] rgb() {
			return rgb;
		}
	}

	/** Couleur affichée (ARGB opaque) dans la direction du monde (unitaire), {@code dither} dans [−1 ; 1] (±½ pas de 8 bits). */
	public int color(double x, double y, double z, double dither, Sample sample) {
		radiance(x, y, z, sample);
		double[] rgb = sample.rgb;
		toneMap(rgb);
		int r = quantize(rgb[0], dither);
		int g = quantize(rgb[1], dither);
		int b = quantize(rgb[2], dither);
		return 0xFF000000 | r << 16 | g << 8 | b;
	}

	/**
	 * Courbe de tons, en place : radiance linéaire → valeurs affichées dans [0 ; 1]. Saturation douce sur la luminance
	 * ({@code 1 − exp(−E·L)}) appliquée aux trois canaux dans la même proportion (la teinte est gardée : un cœur crème reste
	 * crème au lieu de blanchir), le dépassement d'un canal au-delà de 1 versé vers le blanc, puis gamma 2,2.
	 */
	public static void toneMap(double[] rgb) {
		double r = Math.max(0.0, rgb[0]);
		double g = Math.max(0.0, rgb[1]);
		double b = Math.max(0.0, rgb[2]);
		double luminance = 0.2126 * r + 0.7152 * g + 0.0722 * b;
		if (luminance > 1.0e-12) {
			double k = (1.0 - Math.exp(-EXPOSURE * luminance)) / luminance;
			r *= k;
			g *= k;
			b *= k;
		}
		double max = Math.max(r, Math.max(g, b));
		if (max > 1.0) {
			// Garder la luminance en ramenant le canal le plus fort à 1 et en relevant les autres (vers le blanc).
			double lum = Math.min(1.0, 0.2126 * r + 0.7152 * g + 0.0722 * b);
			double sr = r / max;
			double sg = g / max;
			double sb = b / max;
			double base = 0.2126 * sr + 0.7152 * sg + 0.0722 * sb;
			double t = base >= 1.0 ? 0.0 : Math.clamp((lum - base) / (1.0 - base), 0.0, 1.0);
			r = sr + (1.0 - sr) * t;
			g = sg + (1.0 - sg) * t;
			b = sb + (1.0 - sb) * t;
		}
		rgb[0] = Math.pow(r, 1.0 / 2.2);
		rgb[1] = Math.pow(g, 1.0 / 2.2);
		rgb[2] = Math.pow(b, 1.0 / 2.2);
	}

	private static int quantize(double value, double dither) {
		return Math.clamp((int) Math.floor(value * 255.0 + 0.5 + dither * 0.5), 0, 255);
	}

	/**
	 * Structure de la bande au point galactique (gx, gy, gz) : ligne médiane, épaisseurs, éclat le long de la bande, profil
	 * vertical, nuages d'étoiles et, si {@code dust}, profondeur optique de la poussière.
	 */
	private void band(double gx, double gy, double gz, boolean dust, Sample s) {
		double b = Math.asin(Math.clamp(gy, -1.0, 1.0));
		double rho = Math.sqrt(gx * gx + gz * gz);
		double cl = rho > 1.0e-9 ? gx / rho : 1.0;
		double sl = rho > 1.0e-9 ? gz / rho : 0.0;
		double l = Math.atan2(sl, cl);
		double al = Math.abs(l);
		// Bruits le long de la bande : fonctions périodiques de l, évaluées sur un cercle.
		double a1 = bandNoise.noise(cl * 1.3, sl * 1.3, 0.5);
		double a2 = bandNoise.noise(cl * 3.1 + 10.0, sl * 3.1, 2.5);
		double a3 = bandNoise.noise(cl * 6.7 - 4.0, sl * 6.7, 4.5);
		double bb = b - (0.030 * a1 + 0.012 * a2);
		double hBase = 0.080 * (0.82 + 0.24 * a2 + 0.10 * a3);
		double hCore = hBase * (1.0 + 0.85 * Math.exp(-sq(al / 0.50)));
		double lon = (0.13 + 0.87 * Math.exp(-Math.pow(al / 1.15, 1.5))) * Math.max(0.3, 0.85 + 0.30 * a1 + 0.20 * a3);
		double sech = 1.0 / Math.cosh(Math.min(30.0, Math.abs(bb / hCore)));
		// Disque mince (sech²) et aile large d'épaisseur hBase : l'aile ne s'élargit pas au cœur (pas de colonne au-dessus).
		double profile = 0.72 * sech * sech + 0.28 * Math.exp(-Math.abs(bb) / (2.2 * hBase));
		s.l = l;
		s.al = al;
		s.bb = bb;
		s.hCore = hCore;
		s.lon = lon;
		s.profile = profile;
		s.clouds = 1.0;
		s.tau = 0.0;
		s.qx = gx;
		s.qy = gy;
		s.qz = gz;
		s.py = gy;
		if (profile > 2.0e-4) {
			double c1 = cloudNoise.fbm(gx, gy * 1.8, gz, 3.2, 4, 0.55);
			double c2 = cloudNoise.fbm(gx + 11.0, gy * 1.4, gz, 11.0, 4, 0.6);
			s.clouds = Math.exp(1.9 * c1 + 0.9 * c2);
		}
		if (!dust) {
			return;
		}
		double a4 = bandNoise.noise(cl * 5.3 + 3.0, sl * 5.3, 6.5);
		// La bande de poussière ondule autour de la ligne médiane et change de largeur : pas de « tube » sombre continu.
		double width = (0.60 + 0.25 * a2) * hBase + 0.010;
		double dustProfile = Math.exp(-sq((bb - 0.45 * hBase * a4) / width)) + 0.35 * Math.exp(-sq(bb / (2.4 * hBase)));
		double far = Math.exp(-Math.abs(bb) / 0.30);
		// Hors du plan, la poussière ne se voit que devant la lueur du disque : rien à calculer où elle est négligeable.
		if (dustProfile < 1.0e-3 && profile < 4.0e-3) {
			return;
		}
		// Domaine déformé et allongé le long du plan (×2 sur l'axe du pôle) : filaments qui suivent la bande en ondulant.
		double wx = warpNoise.fbm(gx + 3.1, gy, gz, 2.3, 3, 0.5);
		double wy = warpNoise.fbm(gx, gy + 7.7, gz, 2.3, 3, 0.5);
		double wz = warpNoise.fbm(gx, gy, gz - 5.3, 2.3, 3, 0.5);
		double qx = gx + 0.16 * wx;
		double qy = gy * 1.6 + 0.16 * wy;
		double qz = gz + 0.16 * wz;
		s.qx = qx;
		s.qy = qy;
		s.qz = qz;
		s.py = gy + 0.16 * wy;
		double clump = dustNoise.fbm(qx + 17.0, qy, qz, 1.6, 5, 0.55);
		double fine = dustNoise.fbm(qx, qy - 9.0, qz, 14.0, 5, 0.62);
		// Nuages sombres : enveloppe douce, cœur opaque, bords effilochés par le bruit fin ; filaments ridgés fins entre eux ;
		// grande faille côté l > 0.
		double d = clump + 0.30 * fine;
		double cloud = smooth(0.0, 0.32, d);
		double dense = smooth(0.14, 0.42, d);
		double fil = dustNoise.ridged(qx, qy, qz, 5.0, 6, 4);
		double filament = smooth(0.30, 0.75, fil) * (1.0 - cloud);
		double rift = Math.exp(-sq((bb - 0.010) / (0.022 + 0.012 * a3))) * window(l, -0.25, 1.30) * smooth(-0.4, 0.2, d);
		// Deux voies sombres longues de part et d'autre de la ligne médiane, de largeur et d'opacité variables, interrompues çà et
		// là : la bande se dédouble par endroits au lieu d'être semée d'îlots.
		double a5 = bandNoise.noise(cl * 9.1 - 7.0, sl * 9.1, 8.5);
		double a6 = bandNoise.noise(cl * 4.3 + 6.0, sl * 4.3, 10.5);
		double laneWidth = hBase * (0.24 + 0.12 * a3);
		double lanes = Math.exp(-sq((bb - hBase * (0.30 + 0.25 * a5)) / laneWidth)) * smooth(-0.25, 0.25, a6 + 0.4 * d)
			+ Math.exp(-sq((bb + hBase * (0.35 + 0.25 * a6)) / laneWidth)) * smooth(-0.15, 0.30, a5 + 0.4 * d);
		// Densité de colonne log-normale (milieu turbulent) : voile rougissant presque partout dans le plan, réseaux sombres
		// connexes là où le bruit monte, cœurs opaques.
		double column = Math.exp(2.4 * d);
		double tau = Math.min(1.0, dustProfile) * (0.32 * column + 3.0 * dense + 2.2 * filament) + 3.0 * rift
			+ 2.2 * lanes * (0.5 + 0.8 * smooth(-0.3, 0.3, fine)) * Math.min(1.0, 0.3 + s.lon);
		// Nuages sombres plus haut hors du plan (moins denses).
		tau += 0.9 * far * (1.0 - dustProfile) * smooth(0.25, 0.55, clump + 0.25 * fine);
		s.tau = tau;
	}

	/** Radiance linéaire (rouge, vert, bleu) dans la direction du monde (unitaire), rangée dans {@link Sample#rgb()}. */
	public void radiance(double x, double y, double z, Sample s) {
		double gx = x * CENTER[0] + y * CENTER[1] + z * CENTER[2];
		double gy = x * NORTH[0] + y * NORTH[1] + z * NORTH[2];
		double gz = x * EAST[0] + y * EAST[1] + z * EAST[2];
		band(gx, gy, gz, true, s);
		double bb = s.bb;
		double hCore = s.hCore;
		double tau = s.tau;

		// --- Disque : lueur des étoiles, nuages, grain fin (étoiles non résolues).
		double disk = 0.0;
		double grain = 1.0;
		if (s.profile > 2.0e-4) {
			// Amas d'étoiles (log-normal, 0,5 à 2°) et points fins (≈ 1 texel) : la bande est granuleuse sans être un sel uniforme.
			double g1 = grainNoise.fbm(gx, gy, gz, 40.0, 3, 0.6);
			double speck = Math.max(0.0, grainNoise.noise(gx * 260.0, gy * 260.0, gz * 260.0) - 0.2);
			speck = speck * speck * speck * 5.0;
			double clump = Math.exp(0.8 * g1);
			grain = 0.80 * clump + speck * clump;
			disk = 0.28 * s.lon * s.profile * s.clouds * grain;
		}
		// --- Renflement du cœur, modulé par les nuages.
		double rb = Math.sqrt(s.l * s.l + sq(bb / 0.75));
		double bulge = 0.0;
		if (rb < 1.0) {
			bulge = (0.45 * Math.exp(-rb / 0.08) + 0.30 * Math.exp(-sq(rb / 0.22))) * (0.55 + 0.45 * Math.pow(s.clouds, 0.6)) * (0.85 + 0.15 * grain);
		}

		double t = smooth(0.0, 2.4, s.al);
		double r = disk * lerp(palette.diskInner[0], palette.diskOuter[0], t) + bulge * palette.core[0];
		double g = disk * lerp(palette.diskInner[1], palette.diskOuter[1], t) + bulge * palette.core[1];
		double bl = disk * lerp(palette.diskInner[2], palette.diskOuter[2], t) + bulge * palette.core[2];
		if (tau > 0.0) {
			r *= Math.exp(-tau * palette.reddening[0]);
			g *= Math.exp(-tau * palette.reddening[1]);
			bl *= Math.exp(-tau * palette.reddening[2]);
			double glow = (1.0 - Math.exp(-tau)) * Math.exp(-tau) * (0.010 * s.lon * s.profile * s.clouds + 0.02 * bulge);
			r += glow * palette.dust[0];
			g += glow * palette.dust[1];
			bl += glow * palette.dust[2];
		}

		// --- Nébuleuses le long de la bande : franges (A, B) de part et d'autre, régions Hα (C) dans le plan.
		double nebulaMask = Math.exp(-sq(bb / (2.2 * hCore))) * (0.35 + 0.65 * Math.min(1.0, s.lon)) * palette.nebulaGain;
		if (nebulaMask > 1.0e-3) {
			// Domaine déformé mais isotrope (pas étiré le long du plan comme la poussière) : formes de nuages, pas de traînées.
			double px = s.qx;
			double py = s.py;
			double pz = s.qz;
			double texture = 0.40 + 0.9 * dustNoise.ridged(px + 9.0, py - 3.0, pz, 8.0, 4, 2);
			double absorb = Math.exp(-0.5 * tau);
			double na = smooth(0.0, 0.55, nebulaNoise.fbm(px, py, pz, 2.4, 6, 0.58));
			double nb = smooth(0.05, 0.60, nebulaNoise.fbm(px + 31.0, py, pz, 2.0, 6, 0.58));
			double nc = smooth(0.10, 0.55, nebulaNoise.fbm(px, py + 47.0, pz, 3.4, 6, 0.58));
			double edge = 0.35 + 0.65 * smooth(0.3, 1.4, Math.abs(bb) / hCore);
			double ka = 0.16 * na * na * edge;
			double kb = 0.11 * nb * nb * edge;
			double kc = 0.14 * nc * nc * Math.exp(-sq(bb / (1.2 * hCore)));
			double k = nebulaMask * texture * absorb;
			r += k * (ka * palette.nebulaA[0] + kb * palette.nebulaB[0] + kc * palette.nebulaC[0]);
			g += k * (ka * palette.nebulaA[1] + kb * palette.nebulaB[1] + kc * palette.nebulaC[1]);
			bl += k * (ka * palette.nebulaA[2] + kb * palette.nebulaB[2] + kc * palette.nebulaC[2]);
		}

		// --- Taches de nébuleuse et galaxies lointaines.
		for (Spot spot : spots) {
			double c = gx * spot.gx + gy * spot.gy + gz * spot.gz;
			if (c > spot.cosReach) {
				double dist = Math.acos(Math.min(1.0, c));
				double radius = spot.radius * (1.0 + 0.55 * nebulaNoise.fbm(gx + spot.gx * 3.0, gy, gz, 9.0, 4, 0.55));
				double f = Math.exp(-2.2 * sq(dist / radius)) * (0.40 + 0.9 * dustNoise.ridged(gx * 1.7, gy * 1.7, gz * 1.7, 14.0, 4, 2));
				double m = smooth(0.15, 1.0, dist / spot.radius);
				double gain = spot.intensity * f * palette.nebulaGain * Math.exp(-0.5 * tau);
				r += gain * lerp(spot.inner[0], spot.outer[0], m);
				g += gain * lerp(spot.inner[1], spot.outer[1], m);
				bl += gain * lerp(spot.inner[2], spot.outer[2], m);
			}
		}
		for (Galaxy galaxy : galaxies) {
			double c = gx * galaxy.gx + gy * galaxy.gy + gz * galaxy.gz;
			if (c > galaxy.cosReach) {
				double eu = gx * galaxy.ux + gy * galaxy.uy + gz * galaxy.uz;
				double ev = gx * galaxy.vx + gy * galaxy.vy + gz * galaxy.vz;
				double pu = (eu * galaxy.cosPa - ev * galaxy.sinPa) / galaxy.size;
				double pv = (eu * galaxy.sinPa + ev * galaxy.cosPa) / (galaxy.size * galaxy.cosIncl);
				double rr = Math.sqrt(pu * pu + pv * pv);
				double theta = Math.atan2(pv, pu);
				double arms = 0.55 + 0.45 * Math.cos(2.0 * theta - 5.0 * Math.log(rr + 0.04));
				double diskLight = Math.exp(-rr / 0.22) * arms * (0.8 + 0.4 * grainNoise.noise(pu * 9.0, pv * 9.0, galaxy.gx));
				double core = Math.exp(-sq(rr / 0.06));
				double gain = galaxy.intensity;
				r += gain * (diskLight * palette.diskOuter[0] + 2.2 * core * palette.core[0]);
				g += gain * (diskLight * palette.diskOuter[1] + 2.2 * core * palette.core[1]);
				bl += gain * (diskLight * palette.diskOuter[2] + 2.2 * core * palette.core[2]);
			}
		}

		// --- Voile du fond et cirrus.
		double veil = 0.00016 * (0.55 + 0.45 * veilNoise.fbm(gx, gy, gz, 1.4, 3, 0.5));
		double cirrus = Math.max(0.0, veilNoise.fbm(gx + 5.0, gy, gz, 3.0, 5, 0.6) - 0.05);
		cirrus = 0.00035 * cirrus * cirrus;
		r += veil * palette.veil[0] + cirrus * palette.dust[0];
		g += veil * palette.veil[1] + cirrus * palette.dust[1];
		bl += veil * palette.veil[2] + cirrus * palette.dust[2];

		s.rgb[0] = r;
		s.rgb[1] = g;
		s.rgb[2] = bl;
	}

	/** Borne de {@link #starDensity}. */
	public static final double STAR_DENSITY_MAX = 2.5;

	/**
	 * Densité relative d'étoiles dans la direction du monde (unitaire), pour le catalogue : profil du disque, éclat le long de
	 * la bande, nuages d'étoiles et transmission de la poussière ({@code exp(−τ)}). Presque 0 loin de la bande, de l'ordre de 1
	 * dans les nuages du disque intérieur, au plus {@value #STAR_DENSITY_MAX}.
	 */
	public double starDensity(double x, double y, double z, Sample s) {
		double gx = x * CENTER[0] + y * CENTER[1] + z * CENTER[2];
		double gy = x * NORTH[0] + y * NORTH[1] + z * NORTH[2];
		double gz = x * EAST[0] + y * EAST[1] + z * EAST[2];
		band(gx, gy, gz, true, s);
		if (s.profile < 1.0e-3) {
			return 0.0;
		}
		double lon = 0.35 + 0.65 * Math.min(1.0, s.lon);
		return Math.min(STAR_DENSITY_MAX, lon * s.profile * Math.min(2.5, s.clouds) * Math.exp(-s.tau));
	}

	// --- Outils ----------------------------------------------------------------------------------------------------------

	/** Fenêtre douce : 1 entre {@code from} et {@code to} (radians), raccords de 0,25 rad. */
	private static double window(double l, double from, double to) {
		return smooth(from - 0.25, from, l) * (1.0 - smooth(to, to + 0.25, l));
	}

	static double smooth(double edge0, double edge1, double x) {
		double t = Math.clamp((x - edge0) / (edge1 - edge0), 0.0, 1.0);
		return t * t * (3.0 - 2.0 * t);
	}

	private static double lerp(double a, double b, double t) {
		return a + (b - a) * t;
	}

	private static double sq(double v) {
		return v * v;
	}

	static double dot(double[] a, double[] b) {
		return a[0] * b[0] + a[1] * b[1] + a[2] * b[2];
	}

	static double[] cross(double[] a, double[] b) {
		return new double[] {a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0]};
	}

	static double[] scale(double[] a, double k) {
		return new double[] {a[0] * k, a[1] * k, a[2] * k};
	}

	static double[] normalize(double[] a) {
		return scale(a, 1.0 / Math.sqrt(dot(a, a)));
	}

	/** Point galactique (l, b) en degrés, en coordonnées galactiques (gx, gy, gz). */
	private static double[] galactic(double lDeg, double bDeg) {
		double l = Math.toRadians(lDeg);
		double b = Math.toRadians(bDeg);
		return new double[] {Math.cos(b) * Math.cos(l), Math.sin(b), Math.cos(b) * Math.sin(l)};
	}

	/** Tache de nébuleuse : centre (l, b), rayon (degrés), couleurs du cœur et du bord, intensité (radiance linéaire). */
	private static final class Spot {
		final double gx;
		final double gy;
		final double gz;
		final double radius;
		final double cosReach;
		final double[] inner;
		final double[] outer;
		final double intensity;

		Spot(double lDeg, double bDeg, double radiusDeg, double[] inner, double[] outer, double intensity) {
			double[] c = galactic(lDeg, bDeg);
			this.gx = c[0];
			this.gy = c[1];
			this.gz = c[2];
			this.radius = Math.toRadians(radiusDeg);
			this.cosReach = Math.cos(Math.min(Math.PI, 3.0 * this.radius));
			this.inner = inner;
			this.outer = outer;
			this.intensity = intensity;
		}
	}

	/**
	 * Galaxie lointaine : centre (l, b), demi-grand axe (degrés), inclinaison (0 de face) et angle de position (degrés),
	 * intensité ; disque exponentiel à deux bras logarithmiques et bulbe.
	 */
	private static final class Galaxy {
		final double gx;
		final double gy;
		final double gz;
		final double ux;
		final double uy;
		final double uz;
		final double vx;
		final double vy;
		final double vz;
		final double size;
		final double cosIncl;
		final double cosPa;
		final double sinPa;
		final double cosReach;
		final double intensity;

		Galaxy(double lDeg, double bDeg, double sizeDeg, double inclinationDeg, double positionAngleDeg, double intensity) {
			double[] c = galactic(lDeg, bDeg);
			this.gx = c[0];
			this.gy = c[1];
			this.gz = c[2];
			double[] reference = Math.abs(c[1]) < 0.9 ? new double[] {0.0, 1.0, 0.0} : new double[] {1.0, 0.0, 0.0};
			double[] u = normalize(cross(reference, c));
			double[] v = cross(c, u);
			this.ux = u[0];
			this.uy = u[1];
			this.uz = u[2];
			this.vx = v[0];
			this.vy = v[1];
			this.vz = v[2];
			this.size = Math.toRadians(sizeDeg);
			this.cosIncl = Math.cos(Math.toRadians(inclinationDeg));
			this.cosPa = Math.cos(Math.toRadians(positionAngleDeg));
			this.sinPa = Math.sin(Math.toRadians(positionAngleDeg));
			this.cosReach = Math.cos(1.6 * this.size);
			this.intensity = intensity;
		}
	}
}
