package com.spacecraft.space.earth;

import com.spacecraft.space.earth.EarthMapping.OverworldPoint;
import com.spacecraft.space.earth.EarthMapping.SurfacePoint;
import java.io.ByteArrayOutputStream;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;

/**
 * Format de la carte des biomes de la Terre (P6C_DESIGN §G), partie pure commune au serveur (calcul, cache) et au client
 * (décodage, textures) : résolution des faces, correspondance texel ↔ Overworld, compression et décompression bornée.
 *
 * <p><b>Texels.</b> Chaque face a une grille carrée de {@link #resolution} texels ; le texel {@code (i, j)} couvre les
 * coordonnées de face {@code u ∈ [−h + i·c ; −h + (i+1)·c]} et {@code v ∈ [−h + j·c ; −h + (j+1)·c]} avec {@code c = 2h/N}
 * (u vers la droite, v vers le bas, comme {@link EarthFace} : nord en haut sur le dessus). Il prend le biome de l'Overworld
 * sous son centre ({@link #texelToOverworld}). Dessus 512² (32 blocs d'Overworld par texel), autres faces 256² (64 blocs
 * sur les côtés, 128 sous la Terre) : 589 824 échantillons.
 *
 * <p><b>Octets bruts.</b> Un octet par texel, indice dans la palette (≤ {@value #MAX_PALETTE} couleurs ARGB) ; faces dans
 * l'ordre de {@link EarthFace} (dessus, est, ouest, sud, nord, dessous), lignes j puis colonnes i. Compressés par Deflate
 * pour le cache et le réseau ; la décompression ({@link #decompress}) n'écrit jamais plus que la taille attendue et refuse
 * un flux plus long, plus court ou tronqué (données reçues d'un serveur : à traiter comme hostiles).
 *
 * <p>Java pur, sans état, sûr entre fils.
 */
public final class EarthMapFormat {
	/** Version du format (octets bruts, palette, ordre des faces) : un changement invalide les caches. */
	public static final int VERSION = 1;
	/** Résolution du dessus (texels par côté). */
	public static final int TOP_RESOLUTION = 512;
	/** Résolution des faces latérales et du dessous (texels par côté). */
	public static final int SIDE_RESOLUTION = 256;
	/** Couleurs au plus dans la palette (un octet par texel). */
	public static final int MAX_PALETTE = 256;
	/** Taille des octets bruts : 512² + 5 × 256². */
	public static final int RAW_SIZE = rawSize(TOP_RESOLUTION, SIDE_RESOLUTION);
	/**
	 * Taille maximale des octets compressés acceptée (cache, réseau) : 2 Mio moins une marge pour l'en-tête du paquet.
	 * Deflate ne dépasse jamais les octets bruts de plus de quelques octets par bloc de 16 Kio : la carte y tient toujours.
	 */
	public static final int MAX_COMPRESSED = (1 << 21) - (1 << 16);

	private static final EarthFace[] FACES = EarthFace.values();

	private EarthMapFormat() {
	}

	/** Texel d'une face : colonne {@code i} (u), ligne {@code j} (v). */
	public record Texel(EarthFace face, int i, int j) {
	}

	// --- Disposition des octets ----------------------------------------------------------------------------------------

	/** Résolution d'une face (texels par côté). */
	public static int resolution(EarthFace face) {
		return face == EarthFace.TOP ? TOP_RESOLUTION : SIDE_RESOLUTION;
	}

	/** Taille des octets bruts pour ces résolutions. */
	public static int rawSize(int top, int side) {
		return top * top + 5 * side * side;
	}

	/** Position du premier octet de la face dans les octets bruts. */
	public static int offset(EarthFace face) {
		int offset = 0;
		for (EarthFace other : FACES) {
			if (other == face) {
				return offset;
			}
			int n = resolution(other);
			offset += n * n;
		}
		throw new IllegalArgumentException("Face inconnue : " + face);
	}

	/** Position de l'octet du texel dans les octets bruts. */
	public static int index(EarthFace face, int i, int j) {
		int n = resolution(face);
		if (i < 0 || i >= n || j < 0 || j >= n) {
			throw new IndexOutOfBoundsException("Texel hors de la face " + face + " : " + i + ", " + j);
		}
		return offset(face) + j * n + i;
	}

	// --- Texel ↔ Overworld ---------------------------------------------------------------------------------------------

	/** Coordonnée de face (u ou v, blocs depuis le centre de la face) du centre du texel d'indice {@code index}. */
	public static double texelCenter(EarthLayout layout, int resolution, int index) {
		double cell = 2.0 * layout.halfSize() / resolution;
		return -layout.halfSize() + (index + 0.5) * cell;
	}

	/** Point de l'Overworld (x, z) sous le centre du texel : celui dont le biome colore le texel. */
	public static OverworldPoint texelToOverworld(EarthLayout layout, EarthFace face, int i, int j) {
		int n = resolution(face);
		return texelToOverworld(layout, face, n, i, j);
	}

	/** {@link #texelToOverworld(EarthLayout, EarthFace, int, int)} pour une résolution quelconque (tests, cartes réduites). */
	public static OverworldPoint texelToOverworld(EarthLayout layout, EarthFace face, int resolution, int i, int j) {
		double u = texelCenter(layout, resolution, i);
		double v = texelCenter(layout, resolution, j);
		return EarthMapping.toOverworld(layout, face, EarthMapping.surfacePoint(layout, face, u, v));
	}

	/**
	 * Texel qui montre un point (x, z) de l'Overworld (borné au carré de la carte) : inverse de {@link #texelToOverworld} au
	 * texel près. Un point exactement sur une frontière de texels prend le texel du côté positif ; le bord extérieur de la face
	 * est rendu au dernier texel.
	 */
	public static Texel overworldToTexel(EarthLayout layout, double x, double z) {
		SurfacePoint point = EarthMapping.toEarth(layout, x, z);
		EarthFace face = point.face();
		int n = resolution(face);
		double px = point.position().x;
		double py = point.position().y;
		double pz = point.position().z;
		return new Texel(face, texelIndex(layout, n, EarthMapping.faceU(layout, face, px, py, pz)),
			texelIndex(layout, n, EarthMapping.faceV(layout, face, px, py, pz)));
	}

	private static int texelIndex(EarthLayout layout, int resolution, double coordinate) {
		double h = layout.halfSize();
		int index = (int) Math.floor((coordinate + h) / (2.0 * h) * resolution);
		return Math.clamp(index, 0, resolution - 1);
	}

	// --- Compression ---------------------------------------------------------------------------------------------------

	/** Octets bruts compressés par Deflate (niveau maximal : calcul unique, envoi à chaque connexion). */
	public static byte[] compress(byte[] raw) {
		Deflater deflater = new Deflater(Deflater.BEST_COMPRESSION);
		try {
			deflater.setInput(raw);
			deflater.finish();
			ByteArrayOutputStream out = new ByteArrayOutputStream(Math.max(64, raw.length / 8));
			byte[] buffer = new byte[16 * 1024];
			while (!deflater.finished()) {
				int written = deflater.deflate(buffer);
				out.write(buffer, 0, written);
			}
			return out.toByteArray();
		} finally {
			deflater.end();
		}
	}

	/**
	 * Décompression bornée : rend exactement {@code expected} octets, ou lève {@link IllegalArgumentException} si le flux
	 * est invalide, tronqué, plus court ou plus long que prévu. N'alloue jamais plus de {@code expected} octets de sortie,
	 * quelle que soit l'entrée (bombe de décompression comprise) ; refuse une entrée de plus de {@link #MAX_COMPRESSED}
	 * octets.
	 */
	public static byte[] decompress(byte[] compressed, int expected) {
		if (expected < 0 || expected > RAW_SIZE) {
			throw new IllegalArgumentException("Taille attendue de la carte invalide : " + expected);
		}
		if (compressed.length > MAX_COMPRESSED) {
			throw new IllegalArgumentException("Carte compressée trop grande : " + compressed.length + " octets");
		}
		Inflater inflater = new Inflater();
		try {
			inflater.setInput(compressed);
			byte[] out = new byte[expected];
			int filled = 0;
			while (filled < expected) {
				int read = inflater.inflate(out, filled, expected - filled);
				if (read == 0) {
					// Rien de plus sans nouvelle entrée (fin de flux, flux tronqué, dictionnaire demandé) : carte trop courte.
					throw new IllegalArgumentException("Carte compressée tronquée : " + filled + " octets sur " + expected);
				}
				filled += read;
			}
			// Tout est lu : le flux doit se terminer ici, sans octet de plus.
			byte[] probe = new byte[1];
			if (!inflater.finished() && inflater.inflate(probe) > 0) {
				throw new IllegalArgumentException("Carte compressée plus longue que prévu (" + expected + " octets)");
			}
			if (!inflater.finished()) {
				throw new IllegalArgumentException("Carte compressée sans fin de flux");
			}
			return out;
		} catch (DataFormatException e) {
			throw new IllegalArgumentException("Carte compressée invalide : " + e.getMessage(), e);
		} finally {
			inflater.end();
		}
	}

	/**
	 * Vérifie une carte décodée : palette non vide d'au plus {@link #MAX_PALETTE} couleurs, octets bruts de la bonne taille,
	 * chaque indice dans la palette. Lève {@link IllegalArgumentException} sinon.
	 */
	public static void validate(int[] palette, byte[] raw) {
		if (palette.length == 0 || palette.length > MAX_PALETTE) {
			throw new IllegalArgumentException("Palette de la carte invalide : " + palette.length + " couleurs");
		}
		if (raw.length != RAW_SIZE) {
			throw new IllegalArgumentException("Carte de taille invalide : " + raw.length + " octets au lieu de " + RAW_SIZE);
		}
		for (byte b : raw) {
			if ((b & 0xFF) >= palette.length) {
				throw new IllegalArgumentException("Indice de palette hors bornes : " + (b & 0xFF) + " sur " + palette.length);
			}
		}
	}
}
