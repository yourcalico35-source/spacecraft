package com.spacecraft.content.block.door;

import com.spacecraft.access.AccessRules;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.MultiCellBlock;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

/**
 * Propriété des groupes de portes (audit de sécurité du 2026-12-05, 2.H1 ; docs/OWNERSHIP.md §2.2) : un groupe de portes
 * coulissantes, de portes de hangar ({@link DoorGroups}) ou de caissons de hangar ({@link HangarShutterGroups}) ne prend jamais
 * une porte du monde dont le poseur, connu, n'est pas allié au poseur de la porte d'origine ({@link AccessRules#ownersAllied} :
 * même joueur, même équipe ou même groupe du mod ; protection inactive, comme en solo : toutes). Sans ce filtre, un étranger qui
 * colle sa porte à celle d'autrui commandait les deux (ouverture, longueur du rideau, redstone, blocs logiques).
 * <ul>
 *   <li>Une porte sans poseur (posée avant la propriété, par commande ou par un automate) reste un membre public de tout
 *       groupe : les anciens mondes gardent leurs groupes.</li>
 *   <li>Une porte d'origine sans poseur ne prend, protection active, que des portes publiques.</li>
 *   <li>À bord, toutes les portes sont au propriétaire du vaisseau : aucun filtre.</li>
 * </ul>
 * Réponses gardées par poseur le temps d'un parcours. Thread du serveur.
 */
final class DoorOwners {
	/** À bord d'un vaisseau : tout membre est admis. */
	private static final DoorOwners ALL = new DoorOwners(null, null, null);

	private final @Nullable GridContext context;
	private final @Nullable UUID origin;
	private final @Nullable String originName;
	private final Map<UUID, Boolean> answers = new HashMap<>(2);

	private DoorOwners(@Nullable GridContext context, @Nullable UUID origin, @Nullable String originName) {
		this.context = context;
		this.origin = origin;
		this.originName = originName;
	}

	/** Filtre d'un groupe dont la porte d'origine est en {@code start}. */
	static DoorOwners of(GridContext context, BlockPos start) {
		if (context.isShip()) {
			return ALL;
		}
		SEBlockEntity door = entity(context, start);
		return new DoorOwners(context, door == null ? null : door.placer(), door == null ? null : door.placerName());
	}

	/** La porte dont {@code cell} est une case peut-elle entrer dans le groupe ? */
	boolean admits(BlockPos cell) {
		if (context == null) {
			return true;
		}
		SEBlockEntity door = entity(context, cell);
		UUID placer = door == null ? null : door.placer();
		if (placer == null || placer.equals(origin)) {
			return true;
		}
		Boolean known = answers.get(placer);
		if (known == null) {
			known = AccessRules.ownersAllied(context.level(), origin, originName, placer, door.placerName());
			answers.put(placer, known);
		}
		return known;
	}

	/** Block entity de la porte dont {@code cell} est une case (case principale d'une porte de 2 blocs), ou null. */
	private static @Nullable SEBlockEntity entity(GridContext context, BlockPos cell) {
		return context.getBlockEntity(MultiCellBlock.owner(context, cell)) instanceof SEBlockEntity door ? door : null;
	}
}
