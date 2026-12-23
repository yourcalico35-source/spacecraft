package com.spacecraft.client.render.space;

import com.spacecraft.client.space.ClientEarth;
import com.spacecraft.space.earth.EarthMapping;
import java.util.OptionalInt;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;

/**
 * Vaisseaux cachés par la Terre (P6C_DESIGN étape 13, revu avec le masque de profondeur du 2026-10-15), côté client. Le masque de
 * profondeur ({@link EarthDepthMask}) cache déjà au pixel près, sur le GPU, tout ce qui est derrière la Terre, vaisseaux et
 * fantômes compris. Ce test élague en plus, sur le CPU, les vaisseaux <b>entièrement</b> cachés (les huit coins de leur boîte de
 * rendu derrière le cube, {@link EarthMapping#hidesBox}, décalage de tranche compris) : ni maillage tenu à jour ni dessin pour
 * eux. Il ne contredit jamais le masque : un vaisseau à moitié derrière une arête est dessiné, et le masque n'en cache que la
 * partie derrière la Terre (avant le masque, ce test portait sur le centre de la boîte : le vaisseau disparaissait d'un coup).
 * Il reste aussi une garde si le masque est sans effet (pack de shaders Iris, non vérifié). Jamais quand la caméra est dans sa
 * boîte (son propre vaisseau, à bord). Coût : huit tests de dalles (moins d'une microseconde) par vaisseau visible. Appelé par
 * {@code ShipEntityRenderer#shouldRender} et par le dessin des vaisseaux fantômes. Thread de rendu.
 */
public final class EarthOcclusion {
	/** Tests faits et vaisseaux cachés depuis le lancement (tests, mesures). */
	public static long tests;
	public static long hidden;

	private EarthOcclusion() {
	}

	/**
	 * Le vaisseau de boîte de rendu {@code box} (repère local du niveau) est entièrement caché par la Terre pour une caméra en
	 * {@code (camX, camY, camZ)} ; toujours faux hors de l'espace.
	 */
	public static boolean hides(Level level, AABB box, double camX, double camY, double camZ) {
		OptionalInt slice = ClientEarth.slice(level);
		if (slice.isEmpty() || box.contains(camX, camY, camZ)) {
			return false;
		}
		tests++;
		boolean result = EarthMapping.hidesBox(ClientEarth.layout(), slice.getAsInt(), camX, camY, camZ, box.minX, box.minY, box.minZ, box.maxX,
			box.maxY, box.maxZ);
		if (result) {
			hidden++;
		}
		return result;
	}
}
