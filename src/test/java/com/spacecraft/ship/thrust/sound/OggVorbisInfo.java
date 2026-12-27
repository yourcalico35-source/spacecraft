package com.spacecraft.ship.thrust.sound;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * En-têtes d'un fichier Ogg Vorbis, lus sans décoder l'audio (tests des sons du mod, THRUSTER_SOUNDS_DESIGN §7.1). Toutes
 * les pages sont parcourues :
 * <ul>
 *   <li>chaque page : motif {@code OggS}, version 0, somme de contrôle (CRC-32 de l'Ogg), un seul flux logique, numéros de page
 *   qui se suivent, début de flux (BOS) sur la première page seulement, drapeau de continuation cohérent avec la page précédente,
 *   fin de flux (EOS) sur la dernière ;</li>
 *   <li>les trois paquets d'en-tête : identification ({@code \x01vorbis}, seul sur la première page, 30 octets), commentaires
 *   ({@code \x03vorbis}) et configuration ({@code \x05vorbis}) ;</li>
 *   <li>du paquet d'identification : version Vorbis 0, nombre de canaux, fréquence d'échantillonnage, tailles de bloc et bit de
 *   trame ;</li>
 *   <li>nombre d'échantillons par canal : position de granule de la dernière page qui en porte une (une page où aucun paquet ne
 *   s'achève porte −1). Elle compte depuis 0 pour un flux qui commence au début de l'audio (hypothèse H6).</li>
 * </ul>
 * Toute non-conformité lève {@link IllegalArgumentException}, avec l'octet de la page en cause.
 */
public record OggVorbisInfo(int channels, long sampleRate, long samples) {
	/** Taille fixe de l'en-tête d'une page, avant la table des segments. */
	private static final int PAGE_HEADER = 27;
	/** Taille du paquet d'identification de Vorbis I. */
	private static final int IDENTIFICATION_SIZE = 30;
	private static final int FLAG_CONTINUED = 0x01;
	private static final int FLAG_BOS = 0x02;
	private static final int FLAG_EOS = 0x04;
	private static final int[] CRC_TABLE = crcTable();

	/** Durée en secondes. */
	public double seconds() {
		return (double) samples / sampleRate;
	}

	public static OggVorbisInfo read(Path file) throws IOException {
		return parse(Files.readAllBytes(file));
	}

	static OggVorbisInfo parse(byte[] data) {
		int offset = 0;
		int pages = 0;
		int serial = 0;
		long granule = -1L;
		boolean ended = false;
		// Le dernier segment de la page précédente vaut 255 : son paquet continue sur la page suivante.
		boolean open = false;
		List<byte[]> headers = new ArrayList<>(3);
		ByteArrayOutputStream packet = new ByteArrayOutputStream();
		while (offset < data.length) {
			String where = "page " + pages + " (octet " + offset + ")";
			require(!ended, where + " : données après la page de fin de flux (EOS)");
			require(data.length - offset >= PAGE_HEADER, where + " : en-tête de page tronqué");
			require(data[offset] == 'O' && data[offset + 1] == 'g' && data[offset + 2] == 'g' && data[offset + 3] == 'S',
				where + " : motif OggS absent (pas un fichier Ogg, ou pages mal enchaînées)");
			require(data[offset + 4] == 0, where + " : version Ogg " + (data[offset + 4] & 0xFF) + " au lieu de 0");
			int flags = data[offset + 5] & 0xFF;
			long pageGranule = int64(data, offset + 6);
			int pageSerial = int32(data, offset + 14);
			int sequence = int32(data, offset + 18);
			int crc = int32(data, offset + 22);
			int segments = data[offset + 26] & 0xFF;
			int headerSize = PAGE_HEADER + segments;
			require(data.length - offset >= headerSize, where + " : table des segments tronquée");
			int bodySize = 0;
			for (int i = 0; i < segments; i++) {
				bodySize += data[offset + PAGE_HEADER + i] & 0xFF;
			}
			require(data.length - offset >= headerSize + bodySize, where + " : page tronquée (" + bodySize + " octets annoncés)");
			int computed = crc(data, offset, headerSize + bodySize);
			require(computed == crc, where + String.format(" : somme de contrôle %08x au lieu de %08x (fichier abîmé)", computed, crc));

			boolean first = pages == 0;
			require(((flags & FLAG_BOS) != 0) == first, where + (first ? " : première page sans drapeau BOS" : " : drapeau BOS hors de la première page"));
			if (first) {
				serial = pageSerial;
			} else {
				require(pageSerial == serial, where + " : plusieurs flux logiques (flux chaînés ou multiplexés)");
			}
			require(sequence == pages, where + " : numéro de page " + Integer.toUnsignedString(sequence) + " au lieu de " + pages);
			require(((flags & FLAG_CONTINUED) != 0) == open,
				where + (open ? " : paquet interrompu sans page de continuation" : " : page de continuation sans paquet interrompu"));

			int body = offset + headerSize;
			for (int i = 0; i < segments; i++) {
				int lacing = data[offset + PAGE_HEADER + i] & 0xFF;
				if (headers.size() < 3) {
					packet.write(data, body, lacing);
				}
				body += lacing;
				// Un segment de moins de 255 octets clôt le paquet.
				open = lacing == 255;
				if (!open && headers.size() < 3) {
					headers.add(packet.toByteArray());
					packet.reset();
				}
			}
			if (first) {
				require(!headers.isEmpty(), where + " : la première page ne clôt aucun paquet");
				byte[] identification = headers.get(0);
				require(!startsWith(identification, "OpusHead"), "flux Ogg Opus : il faut de l'Ogg Vorbis (seul format décodé par le jeu)");
				require(startsWith(identification, "\u0001vorbis"), "le premier paquet n'est pas l'identification Vorbis (\\x01vorbis)");
				require(identification.length == IDENTIFICATION_SIZE,
					"paquet d'identification de " + identification.length + " octets au lieu de " + IDENTIFICATION_SIZE);
				require(segments == 1, "la première page doit porter le seul paquet d'identification (" + segments + " segments)");
			}
			if (pageGranule != -1L) {
				granule = pageGranule;
			}
			ended = (flags & FLAG_EOS) != 0;
			offset += headerSize + bodySize;
			pages++;
		}
		require(pages > 0, "fichier vide");
		require(ended, "dernière page sans drapeau de fin de flux (EOS) : fichier tronqué ?");
		require(!open, "dernier paquet inachevé");
		require(headers.size() == 3, "en-têtes Vorbis incomplets : " + headers.size() + " paquet(s) sur 3");
		require(startsWith(headers.get(1), "\u0003vorbis"), "le deuxième paquet n'est pas l'en-tête de commentaires (\\x03vorbis)");
		require(startsWith(headers.get(2), "\u0005vorbis"), "le troisième paquet n'est pas l'en-tête de configuration (\\x05vorbis)");

		byte[] id = headers.get(0);
		int version = int32(id, 7);
		require(version == 0, "version Vorbis " + Integer.toUnsignedString(version) + " au lieu de 0");
		int channels = id[11] & 0xFF;
		long rate = Integer.toUnsignedLong(int32(id, 12));
		int block0 = id[28] & 0x0F;
		int block1 = (id[28] >> 4) & 0x0F;
		require(channels > 0, "aucun canal");
		require(rate > 0, "fréquence d'échantillonnage nulle");
		require(block0 >= 6 && block1 <= 13 && block0 <= block1, "tailles de bloc 2^" + block0 + " et 2^" + block1 + " hors de [64, 8192]");
		require((id[29] & 0x01) != 0, "bit de trame du paquet d'identification absent");
		require(granule > 0, "aucune position de granule positive : pas d'échantillon audio");
		return new OggVorbisInfo(channels, rate, granule);
	}

	/**
	 * CRC-32 de l'Ogg sur {@code length} octets à partir de {@code from} (une page entière), son champ (octets 22 à 25 de la page)
	 * compté à zéro : polynôme 0x04C11DB7, sans réflexion, valeur initiale 0, sans complément final.
	 */
	static int crc(byte[] data, int from, int length) {
		int crc = 0;
		for (int i = 0; i < length; i++) {
			int b = i >= 22 && i < 26 ? 0 : data[from + i] & 0xFF;
			crc = (crc << 8) ^ CRC_TABLE[((crc >>> 24) ^ b) & 0xFF];
		}
		return crc;
	}

	/** CRC-32 de l'Ogg sur un bloc quelconque (sans champ à ignorer), pour la valeur de contrôle de l'algorithme. */
	static int crcOf(byte[] data) {
		int crc = 0;
		for (byte value : data) {
			crc = (crc << 8) ^ CRC_TABLE[((crc >>> 24) ^ value) & 0xFF];
		}
		return crc;
	}

	private static int[] crcTable() {
		int[] table = new int[256];
		for (int i = 0; i < 256; i++) {
			int r = i << 24;
			for (int bit = 0; bit < 8; bit++) {
				r = (r & 0x80000000) != 0 ? (r << 1) ^ 0x04C11DB7 : r << 1;
			}
			table[i] = r;
		}
		return table;
	}

	private static boolean startsWith(byte[] packet, String prefix) {
		byte[] bytes = prefix.getBytes(StandardCharsets.ISO_8859_1);
		if (packet.length < bytes.length) {
			return false;
		}
		for (int i = 0; i < bytes.length; i++) {
			if (packet[i] != bytes[i]) {
				return false;
			}
		}
		return true;
	}

	/** Entier de 32 bits petit-boutiste. */
	private static int int32(byte[] data, int at) {
		return (data[at] & 0xFF) | (data[at + 1] & 0xFF) << 8 | (data[at + 2] & 0xFF) << 16 | (data[at + 3] & 0xFF) << 24;
	}

	/** Entier de 64 bits petit-boutiste. */
	private static long int64(byte[] data, int at) {
		return Integer.toUnsignedLong(int32(data, at)) | (long) int32(data, at + 4) << 32;
	}

	private static void require(boolean condition, String message) {
		if (!condition) {
			throw new IllegalArgumentException(message);
		}
	}
}
