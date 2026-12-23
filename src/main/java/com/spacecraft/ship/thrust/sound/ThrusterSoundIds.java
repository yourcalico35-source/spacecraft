package com.spacecraft.ship.thrust.sound;

import com.spacecraft.content.block.ship.ThrusterType;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Noms des sons des propulseurs (THRUSTER_SOUNDS_DESIGN §4.1), table pure : (famille, sorte, variante) vers (chemin de
 * l'événement, chemin du fichier, clé du sous-titre). Lue par {@code ModSounds} (registre), le datagen ({@code ModSoundsProvider},
 * {@code sounds.json}) et le test des ressources ; ni registre ni client ici.
 * <ul>
 *   <li>événement : {@code thruster.<famille>.<sorte>[_vacuum]}, par exemple {@code thruster.hydrogen.loop_vacuum} ;</li>
 *   <li>fichier : {@code thruster/<famille>_<sorte>[_vacuum]}, sous {@code assets/spacecraft/sounds/}, sans l'extension {@code .ogg} ;</li>
 *   <li>sous-titre : {@code subtitles.spacecraft.thruster.<famille>} pour la boucle, {@code ….<famille>.<sorte>} pour un son
 *   ponctuel, sur la version normale seulement. La variante {@code _vacuum} (étouffée, transmise par la coque) n'en a pas : jouée
 *   relative à l'auditeur, en (0, 0, 0), elle afficherait un sous-titre sans direction, et dans le vide, où elle joue seule, un
 *   allumage ou une coupure du vaisseau à bord n'a donc pas de sous-titre. La boucle garde le sien, porté par son jumeau normal :
 *   démarré avec la paire, même à volume nul, il l'affiche 3 s, vers les propulseurs.</li>
 * </ul>
 * Boucle pour les trois familles ; allumage pour l'hydrogène seul ; coupure pour l'hydrogène et l'ionique. Les gros propulseurs
 * n'ont pas d'événement à part : la hauteur suffit. Soit {@value #EVENTS} événements.
 */
public final class ThrusterSoundIds {
	/** Sorte de son d'une famille. */
	public enum Kind {
		/** Boucle tenue tant que la famille pousse. */
		LOOP,
		/** Allumage, joué au passage à ON de la porte. */
		START,
		/** Coupure, jouée au passage à OFF de la porte. */
		STOP;

		/** Nom dans les chemins ({@code loop}, {@code start}, {@code stop}). */
		public String path() {
			return name().toLowerCase(Locale.ROOT);
		}
	}

	/**
	 * Un événement sonore : sa famille, sa sorte, sa variante ({@code vacuum} : étouffée par la coque) et ses noms, sans l'espace de
	 * noms {@code spacecraft} ; {@code subtitle} est null pour une variante étouffée.
	 */
	public record Entry(ThrusterType type, Kind kind, boolean vacuum, String event, String file, @Nullable String subtitle) {
		/** Rang de l'entrée dans les tables indexées par {@link #slot(ThrusterType, Kind, boolean)}. */
		public int slot() {
			return ThrusterSoundIds.slot(type, kind, vacuum);
		}
	}

	/** Suffixe des variantes étouffées (événements et fichiers). */
	public static final String VACUUM_SUFFIX = "_vacuum";
	/** Dossier des fichiers, sous {@code assets/spacecraft/sounds/}. */
	public static final String FOLDER = "thruster";
	/** Nombre d'événements : 6 sons (3 boucles, 1 allumage, 2 coupures) × 2 variantes. */
	public static final int EVENTS = 12;
	/** Taille des tables indexées par {@link #slot(ThrusterType, Kind, boolean)} (cases vides comprises). */
	public static final int SLOTS = ThrusterType.values().length * Kind.values().length * 2;

	private static final @Nullable Entry[] TABLE = new Entry[SLOTS];
	/** Les {@value #EVENTS} entrées, par famille, puis sorte, puis normale avant étouffée. */
	public static final List<Entry> ALL;
	/** Les 6 clés de sous-titre, celles des versions normales, dans l'ordre de {@link #ALL}. */
	public static final List<String> SUBTITLES;

	static {
		List<Entry> all = new ArrayList<>();
		Set<String> subtitles = new LinkedHashSet<>();
		for (ThrusterType type : ThrusterType.values()) {
			for (Kind kind : Kind.values()) {
				if (!exists(type, kind)) {
					continue;
				}
				for (boolean vacuum : new boolean[] {false, true}) {
					String subtitle = vacuum ? null : subtitleKey(type, kind);
					Entry entry = new Entry(type, kind, vacuum, eventPath(type, kind, vacuum), filePath(type, kind, vacuum), subtitle);
					TABLE[entry.slot()] = entry;
					all.add(entry);
					if (subtitle != null) {
						subtitles.add(subtitle);
					}
				}
			}
		}
		if (all.size() != EVENTS) {
			throw new IllegalStateException("sons des propulseurs : " + all.size() + " événements au lieu de " + EVENTS);
		}
		ALL = Collections.unmodifiableList(all);
		SUBTITLES = List.copyOf(subtitles);
	}

	private ThrusterSoundIds() {
	}

	/** La famille a un son de cette sorte : boucle pour toutes, allumage pour l'hydrogène, coupure sauf pour l'atmosphérique. */
	public static boolean exists(ThrusterType type, Kind kind) {
		return switch (kind) {
			case LOOP -> true;
			case START -> type == ThrusterType.HYDROGEN;
			case STOP -> type != ThrusterType.ATMOSPHERIC;
		};
	}

	/** Entrée de (famille, sorte, variante), ou null si la famille n'a pas ce son (allumage atmosphérique ou ionique, coupure atmosphérique). */
	public static @Nullable Entry of(ThrusterType type, Kind kind, boolean vacuum) {
		return TABLE[slot(type, kind, vacuum)];
	}

	/** Rang de (famille, sorte, variante) dans une table de {@link #SLOTS} cases (18) : {@code (famille × 3 + sorte) × 2 + variante}. */
	public static int slot(ThrusterType type, Kind kind, boolean vacuum) {
		return (type.ordinal() * Kind.values().length + kind.ordinal()) * 2 + (vacuum ? 1 : 0);
	}

	/** Nom de la famille dans les chemins ({@code hydrogen}, {@code atmospheric}, {@code ion}). */
	public static String family(ThrusterType type) {
		return type.name().toLowerCase(Locale.ROOT);
	}

	private static String eventPath(ThrusterType type, Kind kind, boolean vacuum) {
		return FOLDER + "." + family(type) + "." + kind.path() + (vacuum ? VACUUM_SUFFIX : "");
	}

	private static String filePath(ThrusterType type, Kind kind, boolean vacuum) {
		return FOLDER + "/" + family(type) + "_" + kind.path() + (vacuum ? VACUUM_SUFFIX : "");
	}

	private static String subtitleKey(ThrusterType type, Kind kind) {
		return "subtitles.spacecraft." + FOLDER + "." + family(type) + (kind == Kind.LOOP ? "" : "." + kind.path());
	}
}
