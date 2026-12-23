package com.spacecraft.client.space;

import com.spacecraft.space.slice.SpaceSliceLevels;
import com.spacecraft.space.slice.SpaceSlices;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

/**
 * Tranches de l'espace côté client (P6C_DESIGN, « Boucle verticale ») : la plage des tranches du serveur, refermée en boucle,
 * pour le voisinage des fantômes (au-dessous de la tranche la plus basse vient la plus haute). Le client ne connaît pas le
 * registre du serveur, mais il reçoit à la connexion la liste de ses niveaux ({@code ClientboundLoginPacket#levels},
 * {@link ClientPacketListener#levels()}) : même règle que la découverte du serveur ({@link SpaceSliceLevels#rangeOf}). La plage
 * est recalculée quand cette liste change (nouvelle connexion), lue sinon dans un cache : appelée à chaque image. Thread
 * client.
 */
public final class ClientSlices {
	private static @Nullable Set<ResourceKey<Level>> source;
	private static SpaceSlices.@Nullable Range range;

	private ClientSlices() {
	}

	/** Plage des tranches du serveur courant, ou null (pas de connexion, aucune tranche 0 chez le serveur). */
	public static SpaceSlices.@Nullable Range range() {
		ClientPacketListener connection = Minecraft.getInstance().getConnection();
		Set<ResourceKey<Level>> levels = connection == null ? null : connection.levels();
		if (levels == null) {
			return null;
		}
		if (levels != source) {
			range = SpaceSliceLevels.rangeOf(levels);
			source = levels;
		}
		return range;
	}

	/** Les deux tranches sont voisines chez le serveur courant (boucle verticale comprise). */
	public static boolean adjacent(int a, int b) {
		SpaceSlices.Range current = range();
		return current != null && current.adjacent(a, b);
	}

	/**
	 * Décalage vertical (blocs) à ajouter à un point de la tranche {@code from}, au y local {@code localY}, pour l'exprimer dans
	 * le repère de la tranche voisine {@code to} : {@code −côté·PITCH} ({@link SpaceSlices.Range#sideOf}, boucle comprise) ; 0
	 * dans la même tranche. Sans plage connue, par le Y global continu ({@link SpaceSlices#convertY}).
	 */
	public static double offset(int from, int to, double localY) {
		if (from == to) {
			return 0.0;
		}
		SpaceSlices.Range current = range();
		return current == null ? SpaceSlices.convertY(from, to, 0.0) : -current.sideOf(from, to, localY) * (double) SpaceSlices.PITCH;
	}
}
