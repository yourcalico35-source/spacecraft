package com.spacecraft.client.space;

import com.spacecraft.SpaceCraft;
import com.spacecraft.network.payload.EarthLayoutPayload;
import com.spacecraft.network.payload.EarthMapPayload;
import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.earth.EarthMapFormat;
import com.spacecraft.space.slice.SpaceSliceLevels;
import java.util.OptionalInt;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

/**
 * Terre côté client (P6C_DESIGN §G, §H) : disposition et carte des biomes reçues du serveur, thread client. La carte est
 * décompressée à la réception, de façon bornée ({@link EarthMapFormat#decompress} : jamais plus que la taille attendue),
 * puis vérifiée (indices dans la palette) ; une carte invalide est ignorée (la précédente, ou la texture de repli, reste
 * affichée). {@link #revision()} change à chaque carte acceptée : les textures ({@code EarthTextures}) se refont alors.
 * Tout est oublié à la déconnexion.
 */
public final class ClientEarth {
	private static EarthLayout layout = EarthLayout.DEFAULT;
	private static int @Nullable [] palette;
	private static byte @Nullable [] raw;
	private static int revision;

	private ClientEarth() {
	}

	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(EarthLayoutPayload.TYPE, (payload, context) -> layout = payload.layout());
		ClientPlayNetworking.registerGlobalReceiver(EarthMapPayload.TYPE, (payload, context) -> accept(payload));
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(ClientEarth::clear));
	}

	/** Carte reçue : décompression bornée et vérification ; faux (et rien de changé) si elle est invalide. */
	public static boolean accept(EarthMapPayload payload) {
		try {
			byte[] decoded = EarthMapFormat.decompress(payload.compressed(), EarthMapFormat.RAW_SIZE);
			EarthMapFormat.validate(payload.palette(), decoded);
			palette = payload.palette().clone();
			raw = decoded;
			revision++;
			return true;
		} catch (IllegalArgumentException e) {
			SpaceCraft.LOGGER.warn("Carte de la Terre reçue invalide, ignorée : {}", e.getMessage());
			return false;
		}
	}

	public static void clear() {
		layout = EarthLayout.DEFAULT;
		palette = null;
		raw = null;
		revision++;
	}

	/** Disposition reçue du serveur ({@link EarthLayout#DEFAULT} avant réception). */
	public static EarthLayout layout() {
		return layout;
	}

	public static boolean hasMap() {
		return raw != null && palette != null;
	}

	/** Palette ARGB de la carte, ou null sans carte. Ne pas modifier. */
	public static int @Nullable [] palette() {
		return palette;
	}

	/** Octets bruts de la carte ({@link EarthMapFormat}), ou null sans carte. Ne pas modifier. */
	public static byte @Nullable [] raw() {
		return raw;
	}

	/** Numéro de version de la carte côté client : change à chaque carte acceptée et à la déconnexion. */
	public static int revision() {
		return revision;
	}

	/**
	 * Indice de tranche d'un niveau, vide hors de l'espace : {@link SpaceSliceLevels#indexOf} (nom de la clé, gardé par identité
	 * de clé : le client ne connaît que son niveau courant, pas le registre des tranches du serveur ; correspondance de test
	 * comprise, comme côté serveur). Appelé à chaque image : une lecture de table, sans analyse du nom.
	 */
	public static OptionalInt slice(Level level) {
		return SpaceSliceLevels.indexOf(level);
	}
}
