package com.spacecraft.blueprint;

import com.spacecraft.blueprint.BlueprintFiles.Problem;
import com.spacecraft.blueprint.BlueprintSettings.Limits;
import com.spacecraft.paint.LegacyPainter;
import net.minecraft.nbt.CollectionTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import org.jspecify.annotations.Nullable;

/**
 * Forme et tailles du NBT brut d'un plan, contrôlées avant tout décodage : envoi d'un joueur ou d'un serveur, fichier du dossier, copie dans
 * un projecteur (données de bloc qu'un joueur en créatif peut écrire).
 *
 * <p>Pour un codec, un tableau d'octets est une liste comme une autre : un élément par octet, que le quota du NBT ne compte que pour un
 * octet et que la compression réduit à presque rien. Quinze Kio reçus à la place d'une liste suffisaient à saturer un tas de
 * 400 Mio ou à occuper le fil plus de 14 s (mesure du 2026-12-23). Les tailles sont donc lues par {@link CollectionTag#size}, quel que
 * soit le type du tableau : {@code getListOrEmpty} rendrait une liste vide.
 *
 * <p>Les bornes portent sur le plan entier : sections, palettes et sections peintes des parties mobiles s'ajoutent à celles de la grille
 * principale. Sinon, 32 parties prendraient chacune la mémoire d'un plan. Une instance par plan.
 */
final class BlueprintShape {
	/** Cases d'une section de 16³ : au plus autant d'états dans sa palette et d'entiers longs dans ses données. */
	private static final int SECTION_CELLS = 16 * 16 * 16;
	/** Éléments d'un identifiant (4 entiers), d'une position ou d'une ancre (3). */
	private static final int MAX_NUMBERS = 4;
	/** Un identifiant de bloc plus long n'existe pas ; un bloc inconnu garde le sien jusqu'à devenir de l'air. */
	private static final int MAX_BLOCK_NAME = 256;
	/** Une section peinte tient en 34 Kio au pire : 4 096 couleurs et 16 Kio de suites ({@code PaintSection}). */
	private static final int MAX_PAINTED_SECTION_BYTES = 64 << 10;

	/** Raison d'un refus ; le message ne cite jamais le contenu du plan. */
	record Defect(Problem problem, String message) {
	}

	private final Limits limits;
	/** Comptes cumulés de toutes les grilles déjà vues. */
	private int sections;
	private int paintedSections;
	private long states;

	private BlueprintShape(Limits limits) {
		this.limits = limits;
	}

	/** Premier défaut de forme ou de taille de {@code plan} dans les bornes {@code limits}, ou null. Ne dit pas si le plan est valide. */
	static @Nullable Defect find(CompoundTag plan, Limits limits) {
		return new BlueprintShape(limits).plan(plan);
	}

	private @Nullable Defect plan(CompoundTag plan) {
		for (String key : new String[] {"id", "author", "anchor"}) {
			if (size(plan.get(key)) > MAX_NUMBERS) {
				return tooLong(key, plan.get(key), MAX_NUMBERS);
			}
		}
		Defect main = grid(plan);
		if (main != null) {
			return main;
		}
		Defect legacy = legacyPaint(plan);
		return legacy != null ? legacy : parts(plan.get(BlueprintData.PARTS_KEY));
	}

	/** Blocs et peintures d'une grille : le plan lui-même pour la principale, ou une de ses parties mobiles. */
	private @Nullable Defect grid(CompoundTag grid) {
		Defect blocks = grid.get("blocks") instanceof CompoundTag tag ? blocks(tag) : null;
		return blocks != null ? blocks : paint(grid.get("paint"));
	}

	private @Nullable Defect parts(@Nullable Tag parts) {
		if (parts == null) {
			return null;
		}
		if (size(parts) > BlueprintSettings.MAX_PARTS) {
			return tooLong(BlueprintData.PARTS_KEY, parts, BlueprintSettings.MAX_PARTS);
		}
		if (!(parts instanceof CollectionTag list)) {
			return new Defect(Problem.CORRUPT, "parties mobiles hors d'une liste");
		}
		for (Tag element : list) {
			if (!(element instanceof CompoundTag part)) {
				return new Defect(Problem.CORRUPT, "partie mobile illisible");
			}
			for (String key : new String[] {"base", "head"}) {
				if (size(part.get(key)) > MAX_NUMBERS) {
					return tooLong(key, part.get(key), MAX_NUMBERS);
				}
			}
			Defect defect = grid(part);
			if (defect != null) {
				return defect;
			}
		}
		return null;
	}

	private @Nullable Defect blocks(CompoundTag blocks) {
		// Jamais écrites dans un plan ; le codec les décoderait en entier avant de les jeter.
		if (blocks.contains("block_entities") || blocks.contains("construction")) {
			return new Defect(Problem.CORRUPT, "entités de blocs ou construction dans un plan");
		}
		sections += size(blocks.get("sections"));
		if (sections > limits.maxSections()) {
			return new Defect(Problem.TOO_SPREAD, sections + " sections (au plus " + limits.maxSections() + ")");
		}
		if (!(blocks.get("sections") instanceof CollectionTag list)) {
			return null;
		}
		for (Tag element : list) {
			if (!(element instanceof CompoundTag section)) {
				continue;
			}
			if (size(section.get("pos")) > MAX_NUMBERS) {
				return tooLong("pos", section.get("pos"), MAX_NUMBERS);
			}
			if (section.get("states") instanceof CompoundTag container) {
				for (String key : new String[] {"palette", "data"}) {
					if (size(container.get(key)) > SECTION_CELLS) {
						return tooLong(key, container.get(key), SECTION_CELLS);
					}
				}
				if (!namesBlocks(container.get("palette"))) {
					return new Defect(Problem.CORRUPT, "état sans identifiant de bloc lisible dans une palette");
				}
				states += size(container.get("palette"));
			}
		}
		// Chaque état d'une palette occupe au moins une case : un bloc, ou l'air, une fois par section.
		long maxStates = (long) limits.maxBlocks() + limits.maxSections();
		return states > maxStates ? new Defect(Problem.TOO_MANY_BLOCKS, states + " états dans les palettes (au plus " + maxStates + ")") : null;
	}

	/**
	 * Chaque état porte-t-il un identifiant de bloc (connu ou non) ? Pour tout autre contenu, le codec des palettes écrit aussitôt
	 * l'élément entier en toutes lettres dans son message : six caractères par octet d'un tableau.
	 */
	private static boolean namesBlocks(@Nullable Tag palette) {
		if (palette instanceof CollectionTag list) {
			for (Tag element : list) {
				if (!(element instanceof CompoundTag state) || !(state.get("Name") instanceof StringTag name) || name.value().length() > MAX_BLOCK_NAME) {
					return false;
				}
			}
		}
		return true;
	}

	/** Une section peinte prend 16 Kio une fois décodée, quelle que soit sa taille ici. */
	private @Nullable Defect paint(@Nullable Tag paint) {
		paintedSections += size(paint);
		if (paintedSections > limits.maxSections()) {
			return new Defect(Problem.TOO_SPREAD, paintedSections + " sections peintes (au plus " + limits.maxSections() + ")");
		}
		if (paint instanceof CollectionTag list) {
			for (Tag element : list) {
				if (element.sizeInBytes() > MAX_PAINTED_SECTION_BYTES) {
					return new Defect(Problem.CORRUPT, "section peinte de " + element.sizeInBytes() + " octets (au plus " + MAX_PAINTED_SECTION_BYTES + ")");
				}
			}
		}
		return null;
	}

	private static @Nullable Defect legacyPaint(CompoundTag plan) {
		if (plan.get(LegacyPainter.KEY) instanceof CompoundTag core && core.get("m") instanceof CompoundTag marks) {
			for (String key : new String[] {"p", "v"}) {
				if (size(marks.get(key)) > BlueprintData.HARD_MAX_BLOCKS) {
					return tooLong(key, marks.get(key), BlueprintData.HARD_MAX_BLOCKS);
				}
			}
		}
		return null;
	}

	private static Defect tooLong(String key, @Nullable Tag tag, int max) {
		return new Defect(Problem.CORRUPT, "« " + key + " » : " + size(tag) + " éléments (au plus " + max + ")");
	}

	private static int size(@Nullable Tag tag) {
		return tag instanceof CollectionTag list ? list.size() : 0;
	}
}
