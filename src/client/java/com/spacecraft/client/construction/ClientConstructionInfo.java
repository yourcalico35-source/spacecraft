package com.spacecraft.client.construction;

import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.network.payload.ConstructionInfoPayload;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

/**
 * Client : dernier détail de construction reçu pour le bloc visé ({@link ConstructionInfoPayload}). Le serveur ne l'envoie
 * qu'au joueur qui vise le bloc avec un outil ; on le garde tant que la clé (vaisseau, position) correspond à la cible.
 */
public final class ClientConstructionInfo {
	private static @Nullable ConstructionInfoPayload last;

	private ClientConstructionInfo() {
	}

	static void accept(ConstructionInfoPayload payload) {
		last = payload;
	}

	public static void clear() {
		last = null;
	}

	/** État reçu pour ce bloc ({@code shipId} = {@link ConstructionInfoPayload#WORLD} pour le monde), ou null. */
	public static @Nullable ConstructionState get(int shipId, BlockPos pos) {
		ConstructionInfoPayload info = last;
		if (info == null || info.shipId() != shipId || !info.pos().equals(pos)) {
			return null;
		}
		return new ConstructionState(info.mounted(), info.integrity());
	}
}
