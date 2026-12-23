package com.spacecraft.content.block.ship;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.jspecify.annotations.Nullable;

/**
 * Points d'ancrage des effets de poussée d'un propulseur (THRUSTER_EFFECTS_DESIGN §5.1), déclarés à côté de la définition du bloc
 * ({@link ThrusterVisuals}) : bouches des panaches (les trois familles) et hélice (atmosphérique, en plus de sa bouche à flamme
 * blanche, THRUSTER_DAMAGE_DESIGN §4.3). Coordonnées dans le repère de la
 * maquette, en pixels (16 par case) : origine au coin ouest-bas-nord de l'empreinte, avant (sortie du flux) au nord ({@code z = 0}),
 * {@code x} vers l'est, {@code y} vers le haut, {@code z} en profondeur. Le repère du vaisseau s'en déduit par
 * {@link ThrusterAnchors#resolve}.
 *
 * <p>Validée à l'enregistrement du bloc ({@link #validated}) : une erreur de saisie fait échouer le chargement avec un message
 * unique qui liste tous les problèmes.
 */
public record ThrusterVisual(List<Nozzle> nozzles, @Nullable Rotor rotor) {
	/**
	 * Indice de teinte ({@code "tintindex"} des faces des gabarits) qui marque le moyeu et les pales de l'hélice des propulseurs
	 * atmosphériques (§4.2, « Convention pour les modèles ») : ces quads sont retirés du maillage d'un vaisseau et tournés par
	 * {@code AtmosphericRotorRenderer}. Aucune source de teinte n'est enregistrée : dans le monde, ils restent blancs.
	 */
	public static final int ROTOR_TINT = 9;
	/** Cadence d'image la plus basse pour laquelle une hélice ne doit pas paraître tourner à l'envers (images/s). */
	public static final double MIN_FRAME_RATE = 30.0;

	/** Forme d'une bouche : ronde (disque) ou carrée ({@code radius} = demi-côté). */
	public enum Shape {
		ROUND,
		SQUARE
	}

	/**
	 * Bouche : centre ({@code x}, {@code y}) sur la face avant, {@code z} = profondeur du fond de bouche (0 : au ras de l'avant),
	 * rayon (demi-côté si {@link Shape#SQUARE}), en pixels de la maquette.
	 */
	public record Nozzle(float x, float y, float z, float radius, Shape shape) {
	}

	/**
	 * Hélice : axe parallèle à l'avant passant par ({@code x}, {@code y}), rayon du disque balayé, {@code z} = profondeur de la lueur
	 * facultative (face du stator tournée vers les pales), vitesse angulaire à pleine poussée {@code maxOmega} (rad/s), nombre de pales {@code blades}
	 * (borne du repliement, {@link #maxOmega(int)}). Ses quads portent {@link #ROTOR_TINT}.
	 */
	public record Rotor(float x, float y, float z, float radius, float maxOmega, int blades) {
	}

	/**
	 * Vitesse angulaire maximale admise d'une hélice de {@code blades} pales (rad/s) : sous le repliement à
	 * {@link #MIN_FRAME_RATE} images/s, moins d'un demi-écart entre deux pales par image, {@code ω < π·30/n} (4 pales : 23,6 ;
	 * 6 : 15,7 ; 8 : 11,8).
	 */
	public static double maxOmega(int blades) {
		return Math.PI * MIN_FRAME_RATE / Math.max(1, blades);
	}

	public ThrusterVisual {
		nozzles = List.copyOf(nozzles);
	}

	/** Propulseur à panache d'une seule bouche. */
	public static ThrusterVisual nozzle(float x, float y, float z, float radius, Shape shape) {
		return new ThrusterVisual(List.of(new Nozzle(x, y, z, radius, shape)), null);
	}

	/** Hélice de {@code blades} pales seule, sans panache : refusée à l'enregistrement de tout propulseur ({@link #validated}). */
	public static ThrusterVisual rotor(float x, float y, float z, float radius, float maxOmega, int blades) {
		return new ThrusterVisual(List.of(), new Rotor(x, y, z, radius, maxOmega, blades));
	}

	/**
	 * Propulseur atmosphérique retourné (THRUSTER_DAMAGE_DESIGN §4.3) : une bouche à flamme blanche à l'avant et l'hélice derrière
	 * elle, dans la case du fond, contre la coque ({@code rotor.z > nozzle.z}, contrôlé par {@link #validated}).
	 */
	public static ThrusterVisual fan(Nozzle nozzle, Rotor rotor) {
		return new ThrusterVisual(List.of(nozzle), rotor);
	}

	/**
	 * Le même visuel après contrôle pour un bloc de la famille {@code type} et d'empreinte {@code sx × sy × sz} cases (largeur, hauteur,
	 * profondeur) : chaque bouche a son centre dans la face avant, {@code 0 < r ≤} demi-largeur et demi-hauteur, son disque (son carré)
	 * entier dans la face, {@code centre ± r} dans {@code [0 ; 16·sx] × [0 ; 16·sy]}, et {@code 0 ≤ z < 16·sz} ;
	 * l'hélice tient dans la face, sa lueur dans la profondeur, au moins 2 pales et {@code 0 < ωmax <} {@link #maxOmega(int)}. Toute famille
	 * a au moins une bouche ; un atmosphérique a en plus une hélice, derrière chacune de ses bouches ({@code rotor.z > nozzle.z} : le
	 * ventilateur est contre la coque, la flamme blanche sort à l'avant) ; un ionique ou à hydrogène n'a pas d'hélice.
	 *
	 * @throws IllegalArgumentException un seul message, tous les problèmes
	 */
	public ThrusterVisual validated(ThrusterType type, int sx, int sy, int sz, String block) {
		List<String> problems = new ArrayList<>();
		float width = 16.0F * sx;
		float height = 16.0F * sy;
		float depth = 16.0F * sz;
		if (nozzles.isEmpty()) {
			problems.add("aucune bouche");
		}
		if (type == ThrusterType.ATMOSPHERIC && rotor == null) {
			problems.add("aucune hélice sur un propulseur atmosphérique");
		}
		if (type != ThrusterType.ATMOSPHERIC && rotor != null) {
			problems.add("hélice sur un propulseur " + type.name().toLowerCase(Locale.ROOT));
		}
		for (int i = 0; i < nozzles.size(); i++) {
			Nozzle nozzle = nozzles.get(i);
			String what = "bouche " + i;
			if (!finite(nozzle.x(), nozzle.y(), nozzle.z(), nozzle.radius())) {
				problems.add(what + " : valeur non finie");
				continue;
			}
			if (nozzle.x() <= 0.0F || nozzle.x() >= width || nozzle.y() <= 0.0F || nozzle.y() >= height) {
				problems.add(String.format(Locale.ROOT, "%s : centre (%.2f, %.2f) hors de la face avant %.0f × %.0f px", what, nozzle.x(),
					nozzle.y(), width, height));
			}
			if (nozzle.radius() <= 0.0F || nozzle.radius() > width / 2.0F || nozzle.radius() > height / 2.0F) {
				problems.add(String.format(Locale.ROOT, "%s : rayon %.2f px hors de ]0 ; %.1f]", what, nozzle.radius(), Math.min(width, height) / 2.0F));
			} else if (nozzle.x() - nozzle.radius() < 0.0F || nozzle.x() + nozzle.radius() > width || nozzle.y() - nozzle.radius() < 0.0F
				|| nozzle.y() + nozzle.radius() > height) {
				problems.add(String.format(Locale.ROOT, "%s : disque (%.2f, %.2f) de rayon %.2f px hors de la face avant %.0f × %.0f px", what,
					nozzle.x(), nozzle.y(), nozzle.radius(), width, height));
			}
			if (nozzle.z() < 0.0F || nozzle.z() >= depth) {
				problems.add(String.format(Locale.ROOT, "%s : profondeur %.2f px hors de [0 ; %.0f[", what, nozzle.z(), depth));
			}
			if (type == ThrusterType.ATMOSPHERIC && rotor != null && Float.isFinite(rotor.z()) && !(rotor.z() > nozzle.z())) {
				problems.add(String.format(Locale.ROOT, "%s : hélice en z %.2f px, pas derrière la bouche (z %.2f px)", what, rotor.z(), nozzle.z()));
			}
		}
		if (rotor != null) {
			if (!finite(rotor.x(), rotor.y(), rotor.z(), rotor.radius()) || !Float.isFinite(rotor.maxOmega())) {
				problems.add("hélice : valeur non finie");
			} else {
				if (rotor.radius() <= 0.0F || rotor.x() - rotor.radius() < 0.0F || rotor.x() + rotor.radius() > width
					|| rotor.y() - rotor.radius() < 0.0F || rotor.y() + rotor.radius() > height) {
					problems.add(String.format(Locale.ROOT, "hélice : disque (%.2f, %.2f) de rayon %.2f px hors de la face avant %.0f × %.0f px",
						rotor.x(), rotor.y(), rotor.radius(), width, height));
				}
				if (rotor.z() < 0.0F || rotor.z() >= depth) {
					problems.add(String.format(Locale.ROOT, "hélice : profondeur %.2f px hors de [0 ; %.0f[", rotor.z(), depth));
				}
				if (rotor.blades() < 2) {
					problems.add("hélice : " + rotor.blades() + " pale(s), au moins 2");
				} else if (rotor.maxOmega() <= 0.0F || rotor.maxOmega() >= maxOmega(rotor.blades())) {
					problems.add(String.format(Locale.ROOT, "hélice : ωmax %.2f rad/s hors de ]0 ; %.1f[ (%d pales, repliement à %.0f images/s)",
						rotor.maxOmega(), maxOmega(rotor.blades()), rotor.blades(), MIN_FRAME_RATE));
				}
			}
		}
		if (!problems.isEmpty()) {
			throw new IllegalArgumentException("Visuel de propulseur invalide pour " + block + " (" + sx + "×" + sy + "×" + sz + ") : "
				+ String.join(" ; ", problems));
		}
		return this;
	}

	private static boolean finite(float... values) {
		for (float value : values) {
			if (!Float.isFinite(value)) {
				return false;
			}
		}
		return true;
	}
}
