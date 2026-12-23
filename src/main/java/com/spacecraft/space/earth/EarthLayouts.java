package com.spacecraft.space.earth;

import com.spacecraft.core.TestHooks;
import net.minecraft.server.MinecraftServer;

/**
 * Point d'accès unique à la disposition de la Terre d'un serveur (P6C_DESIGN §B, §G) : tout le code du jeu (transitions
 * orbitales, joueurs seuls, sortie de la Terre, commandes) la lit ici, jamais {@link EarthLayout#DEFAULT} ni
 * {@link EarthMapService#layout()} directement.
 *
 * <p>Ordre : la disposition imposée par un test ({@link TestHooks#earthLayout()}) ; sinon celle de la carte des biomes,
 * ancrée sur le point d'apparition persisté au premier calcul ({@link EarthMapService#layout()}, la même que celle envoyée
 * aux clients pour le ciel et le HUD : elle ne suit pas un {@code /setworldspawn}) ; avant son chargement (entités chargées
 * pendant la préparation des niveaux, avant {@code SERVER_STARTED}), la même ancre lue sans l'écrire
 * ({@link EarthMapService#persistedAnchor} : celle persistée, sinon le point d'apparition, même arrondi entier).
 */
public final class EarthLayouts {
	private EarthLayouts() {
	}

	/** Disposition de la Terre du serveur (thread serveur). */
	public static EarthLayout current(MinecraftServer server) {
		EarthLayout forced = TestHooks.earthLayout();
		if (forced != null) {
			return forced;
		}
		if (EarthMapService.isLoaded(server)) {
			return EarthMapService.layout();
		}
		EarthMapData.Anchor anchor = EarthMapService.persistedAnchor(server);
		return EarthLayout.DEFAULT.withAnchor(anchor.x(), anchor.z());
	}
}
