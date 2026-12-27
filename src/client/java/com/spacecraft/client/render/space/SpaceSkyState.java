package com.spacecraft.client.render.space;

import com.spacecraft.client.space.ClientEarth;
import java.util.OptionalInt;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelExtractionContext;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.attribute.EnvironmentAttributes;

/**
 * Données du ciel de l'espace pour l'image en cours (P6C_DESIGN §H), relevées à {@code LevelRenderEvents.END_EXTRACTION}
 * ({@code LevelExtractionContext} : tous les états du niveau sont extraits, rien n'est encore dessiné) et lues par la passe
 * du ciel de la même image, sur le même thread de rendu. Hors de l'espace, {@link #active()} est faux et rien n'est
 * dessiné ni annulé.
 *
 * <p>Indice de tranche : déduit du nom de la clé du niveau ({@link ClientEarth#slice}). Les vues depuis les autres tranches et
 * depuis sous les blocs d'une tranche se font avec le vrai joueur (15 tranches, vide sous les blocs) : aucun crochet de test.
 * La Terre est placée d'après le Y global réel de la tranche courante : avec la boucle verticale, elle est sous soi en +7 et
 * au-dessus en −7, la bascule a lieu au passage de la boucle (une seule Terre).
 */
public final class SpaceSkyState {
	private static boolean active;
	private static int slice;
	private static double cameraX;
	private static double cameraY;
	private static double cameraZ;
	private static float depthFar;
	private static float sunAngle;

	private SpaceSkyState() {
	}

	/** {@code END_EXTRACTION} : niveau, caméra (position en double, distance de vue lointaine) et angle du soleil (radians). */
	public static void extract(LevelExtractionContext context) {
		OptionalInt index = ClientEarth.slice(context.level());
		active = index.isPresent();
		if (!active) {
			return;
		}
		slice = index.getAsInt();
		CameraRenderState camera = context.levelState().cameraRenderState;
		cameraX = camera.pos.x;
		cameraY = camera.pos.y;
		cameraZ = camera.pos.z;
		depthFar = camera.depthFar;
		// L'angle du niveau lui-même, celui du solaire : skyRenderState.sunAngle glisse pendant un tick depuis l'angle du monde quitté
		// (EnvironmentAttributeProbe), et chaque changement fait réécrire les tampons éclairés (SpaceSkyRenderer#ensureBuffers).
		sunAngle = context.level().environmentAttributes().getValue(EnvironmentAttributes.SUN_ANGLE, camera.pos) * Mth.DEG_TO_RAD;
	}

	/** L'image en cours est dans une tranche de l'espace. */
	public static boolean active() {
		return active;
	}

	public static int slice() {
		return slice;
	}

	public static double cameraX() {
		return cameraX;
	}

	public static double cameraY() {
		return cameraY;
	}

	public static double cameraZ() {
		return cameraZ;
	}

	public static float depthFar() {
		return depthFar;
	}

	/** Angle {@code visual/sun_angle} du niveau, en radians : fixe dans l'espace dès la première image. */
	public static float sunAngle() {
		return sunAngle;
	}
}
