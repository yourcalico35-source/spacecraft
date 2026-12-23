package com.spacecraft.ship.storage;

import java.util.List;

/**
 * Copie d'une partie des blocs d'un vaisseau ({@code ShipEntity#copyBlocks}), aux <b>mêmes positions locales</b> : état,
 * NBT de block entity (état vivant recopié avant) et entrée de construction de chaque bloc. Rien n'est retiré du vaisseau.
 *
 * @param storage stockage autonome des blocs copiés (NBT et construction compris) : contenu d'un morceau de scission
 *                ({@code ShipEntity.createFragment})
 * @param blocks  les mêmes blocs, un par un, dans l'ordre demandé : à transformer puis poser dans un autre vaisseau
 *                ({@code ShipEntity#importBlocks}, fusion)
 */
public record ExtractedBlocks(ShipBlockStorage storage, List<ImportedBlock> blocks) {
	public ExtractedBlocks {
		blocks = List.copyOf(blocks);
	}

	public int blockCount() {
		return blocks.size();
	}
}
