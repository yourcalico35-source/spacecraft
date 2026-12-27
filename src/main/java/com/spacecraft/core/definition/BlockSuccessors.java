package com.spacecraft.core.definition;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.Block;
import org.jspecify.annotations.Nullable;

/**
 * Anciens blocs d'une case et leur successeur à la vraie taille (BLOCS_GRANDE_TAILLE_DESIGN §2). L'ancien garde identifiant, états et
 * contenu ; le successeur s'appelle {@code <ancien id>_<L>x<H>x<P>} ; les deux partagent un objet, sous l'ancien identifiant
 * ({@code SuccessorBlockItem}). Les couples sont inscrits par {@code ModBlocks}, avec les blocs.
 *
 * <p>Un couple est <b>activé</b> quand son nom est dans {@link #ACTIVE}, et de là seulement : l'objet pose alors le successeur, l'outil
 * de construction traduit les anciennes sélections, l'ancien bloc sort de la palette ({@code legacy}) et s'appelle « ancien modèle ».
 * Sinon l'ancien reste le bloc proposé et le successeur un bloc de test ({@code testOnly}). On active un couple une fois son lot
 * terminé (modèle, comportement, tests) ; on ne le désactive plus dès que des joueurs ont pu poser le successeur.
 */
public final class BlockSuccessors {
	/** Identifiants (sans espace de noms) des anciens blocs remplacés. */
	private static final Set<String> ACTIVE = Set.of("oxygen_tank", "hydrogen_tank", "oxygen_hydrogen_generator", "hydrogen_engine", "beacon",
		"antenna", "medical_room", "solar_panel", "advanced_solar_panel", "large_cargo_container", "ship_drill",
		"ship_welder", "ship_grinder", "missile_launcher", "landing_gear", "piston", "gatling_turret", "missile_turret");

	private static final Map<Block, Block> SUCCESSOR = new IdentityHashMap<>();
	private static final Map<Block, Block> PREDECESSOR = new IdentityHashMap<>();
	/** Anciens blocs remplacés (couples activés seulement). */
	private static final Set<Block> REPLACED = Collections.newSetFromMap(new IdentityHashMap<>());
	/** Anciens blocs, dans l'ordre d'inscription. */
	private static final List<Block> LEGACY = new ArrayList<>();

	private BlockSuccessors() {
	}

	/** Inscrit un couple ({@code ModBlocks}, à l'enregistrement des blocs) ; {@code name} : identifiant de l'ancien, sans espace de noms. */
	public static void register(String name, Block legacy, Block successor) {
		if (SUCCESSOR.putIfAbsent(legacy, successor) != null || PREDECESSOR.putIfAbsent(successor, legacy) != null) {
			throw new IllegalStateException("Couple inscrit deux fois : " + name);
		}
		LEGACY.add(legacy);
		if (isActive(name)) {
			REPLACED.add(legacy);
		}
	}

	/** Le couple de l'ancien bloc {@code name} est-il activé ? */
	public static boolean isActive(String name) {
		return ACTIVE.contains(name);
	}

	/** Bloc à poser et à proposer pour {@code block} : le successeur d'un ancien bloc remplacé, sinon {@code block} lui-même. */
	public static Block current(Block block) {
		return REPLACED.contains(block) ? SUCCESSOR.get(block) : block;
	}

	/** Successeur d'un ancien bloc, activé ou non ; null si {@code block} n'en a pas. */
	public static @Nullable Block successor(Block block) {
		return SUCCESSOR.get(block);
	}

	/** Ancien bloc d'une case dont {@code block} est le successeur, activé ou non ; null si {@code block} n'en est pas un. */
	public static @Nullable Block predecessor(Block block) {
		return PREDECESSOR.get(block);
	}

	/**
	 * Identifiant du type de {@code block}, celui que montrent et comparent programmes, éditeur et tri du terminal : un successeur a celui
	 * de son ancien bloc, l'un et l'autre étant le même bloc pour un joueur ({@code blocks("oxygen_tank")} rend les deux).
	 */
	public static Identifier typeId(Block block) {
		return BuiltInRegistries.BLOCK.getKey(PREDECESSOR.getOrDefault(block, block));
	}

	/** Le même bloc pour un joueur : {@code a} et {@code b} identiques, ou l'ancien et son successeur ({@link #typeId}). */
	public static boolean sameType(Block a, Block b) {
		return PREDECESSOR.getOrDefault(a, a) == PREDECESSOR.getOrDefault(b, b);
	}

	/** Tous les anciens blocs d'une case qui ont un successeur, activé ou non. */
	public static List<Block> legacyBlocks() {
		return List.copyOf(LEGACY);
	}
}
