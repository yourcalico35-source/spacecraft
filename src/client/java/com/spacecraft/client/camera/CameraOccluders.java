package com.spacecraft.client.camera;

import com.spacecraft.content.block.ConstructibleBehaviour;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.ship.ControlSeat;
import com.spacecraft.content.block.ship.RemoteControlBlock;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRaycast;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Blocs de vaisseau qui arrêtent les rayons de la caméra orbitale ({@link CameraCollision} : collision, air libre) et du halo
 * ({@link CameraHalo}) : les blocs occultants ({@code canOcclude}), plus les blocs en relief du mod (à empreinte ou d'une case)
 * dont la forme de collision est un cube plein ({@code ConstructibleBehaviour#isReliefCube}). Ils sont posés sans occlusion
 * ({@code noOcclusion()}, pour l'éclairage de leurs faces en retrait) mais sont pleins : la caméra ne les traverse pas et le halo
 * montre la cible qu'ils cachent. Une case à collision réduite (plaque magnétique, demi-dalle du bloc de test) laisse passer, comme
 * une dalle de vaisseau sans occlusion ; les vitres (sans
 * occlusion, transparentes) laissent toujours voir. Même règle des deux côtés : derrière une raffinerie, la caméra ne se pose qu'à
 * l'air libre, comme derrière un mur d'armure.
 *
 * <p>Exception : un poste de commande à empreinte (le poste de pilotage de 6 cases, COCKPIT_L_DESIGN §4.5) n'arrête pas les
 * rayons, aucune de ses cases, comme l'ancien poste d'une case sans occlusion. Assis, la caméra vise le vaisseau piloté, qui n'est
 * jamais un obstacle : l'exception vaut pour les postes des autres vaisseaux et du porteur (marche à bord). Au sol, la même règle
 * passe par la forme visuelle vide du poste ({@code CockpitBlock#getVisualShape}) : assis à un poste de la grille du monde, la
 * caméra part du centre de ses cases. La caméra vanilla, elle, ne traverse que les postes du vaisseau piloté
 * ({@link #vanillaZoomHit}).
 */
public final class CameraOccluders {
	private CameraOccluders() {
	}

	/**
	 * Recul de la caméra vanilla (réglage {@code camera.mode = vanilla}, troisième personne) contre les vaisseaux : distance du premier
	 * bloc touché par le segment {@code [from, to]}, ou {@code +∞}. Seules les cases des postes de commande du vaisseau piloté
	 * ({@code piloted}, celui où le joueur est assis, ou null) ne l'arrêtent pas ; tous les autres blocs de vaisseau l'arrêtent comme
	 * avant : la coque du vaisseau piloté (CAMERA_DESIGN : au poste, le repli vanilla s'arrête sur la coque) et tout bloc d'un autre
	 * vaisseau, postes compris (la caméra ne passe pas par la verrière d'un vaisseau étranger pour en montrer l'intérieur fermé).
	 * Assis au poste de pilotage, le recul partait de l'œil, dans la verrière, et butait sur cette case même : 0 bloc, la caméra
	 * restait dans la tête du pilote ({@code CockpitBodyClientGameTest}).
	 */
	public static double vanillaZoomHit(Level level, Vec3 from, Vec3 to, @Nullable ShipEntity piloted) {
		double best = Double.POSITIVE_INFINITY;
		for (ShipEntity ship : ShipManager.get(level).ships()) {
			if (ship.isRemoved()) {
				continue;
			}
			ShipRaycast.Hit hit = ship == piloted ? ShipRaycast.clip(ship, from, to, CameraOccluders::stopsVanillaZoom)
				: ShipRaycast.clip(ship, from, to);
			if (hit != null) {
				best = Math.min(best, hit.distance());
			}
		}
		return best;
	}

	/**
	 * Un bloc du vaisseau piloté arrête-t-il le recul de la caméra vanilla ? Tout bloc, sauf les cases d'un poste de commande et les
	 * commandes à distance (vue déportée, lot 4 : le recul part de l'œil, juste devant la commande, et la traverse vers l'arrière).
	 */
	public static boolean stopsVanillaZoom(BlockState state) {
		return !(state.getBlock() instanceof ControlSeat) && !(state.getBlock() instanceof RemoteControlBlock);
	}

	/** Le bloc de vaisseau {@code state} arrête-t-il un rayon de la caméra ? */
	public static boolean occludes(BlockState state) {
		return state.canOcclude() || fullRelief(state);
	}

	/**
	 * Le bloc {@code state} (monde ou vaisseau) remplit-il sa case pour la caméra, qui ne doit pas s'y trouver ni partir de derrière
	 * lui ? Bloc plein opaque ({@code isSolidRender}), ou bloc en relief plein posé sans occlusion.
	 */
	static boolean fills(BlockState state) {
		return state.isSolidRender() || fullRelief(state);
	}

	/** Bloc en relief du mod (à empreinte ou d'une case) dont la collision est un cube plein, postes de commande exceptés. */
	private static boolean fullRelief(BlockState state) {
		return state.getBlock() instanceof SEBlock && !(state.getBlock() instanceof ControlSeat) && ConstructibleBehaviour.isReliefCube(state);
	}
}
