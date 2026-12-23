package com.spacecraft.logic;

import com.spacecraft.access.AccessRules;
import com.spacecraft.access.BlockOwner;
import com.spacecraft.access.ContainerOwnership;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;

/**
 * Droit d'un joueur de lire le bilan d'une grille par {@code /spacecraft grid info} (énergie, convoyeurs : audit du
 * 2026-12-05, 6.B3). À bord, celui du vaisseau : son propriétaire et ses alliés (vaisseau public : tout le monde). Une grille du
 * monde n'a pas un propriétaire mais des poseurs (blocs collés les uns aux autres, docs/OWNERSHIP.md §2.6) : elle se lit par
 * qui est allié au poseur d'au moins un de ses blocs du mod (recherche arrêtée au premier), ou par tous si aucun de ses blocs
 * n'a de poseur (blocs publics : anciens blocs, automates d'autres mods).
 *
 * <p>Règle monotone, alignée sur le menu d'un bloc du mod (qui montre le bilan de sa grille à qui ouvre ce bloc) : ajouter des
 * blocs ne retire jamais un droit. Un étranger qui colle des blocs à la base d'un autre n'en prive pas le propriétaire ; il
 * en obtient la lecture, mais ses blocs se voient au terminal (blocs d'autrui, 2.B6). Les programmes lisent toujours la grille
 * de leur propre bloc ({@code grid("…")}). Protection inactive (solo) et opérateurs : tout. Thread du serveur.
 */
public final class GridRights {
	private GridRights() {
	}

	/** Le joueur peut-il lire le bilan de cette grille ({@code ship} : vaisseau qui la porte, ou null pour le monde) ? */
	public static boolean mayRead(Player player, @Nullable ShipEntity ship, BlockGrid grid) {
		if (!AccessRules.active(player.level().getServer()) || ShipOwnership.isOperator(player)) {
			return true;
		}
		if (ship != null) {
			return AccessRules.mayAccess(player, ship.owner(), ship.ownerName());
		}
		Map<UUID, Boolean> decided = new HashMap<>();
		boolean owned = false;
		for (SEBlockEntity blockEntity : grid.blockEntities()) {
			BlockOwner owner = blockEntity.isRemoved() ? null : ContainerOwnership.owner(blockEntity);
			if (owner == null) {
				continue;
			}
			owned = true;
			if (decided.computeIfAbsent(owner.id(), id -> AccessRules.mayAccess(player, id, owner.knownName()))) {
				return true;
			}
		}
		return !owned;
	}
}
