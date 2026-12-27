package com.spacecraft.test.client;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.CRC32C;

/**
 * Relevé de ce que la Voie lactée envoie au GPU ({@code GalaxyUploadMixin}, thread de rendu) : une ligne par envoi, avec sa place, sa
 * taille et la somme de ses octets. Deux relevés égaux = même texture et mêmes sommets, à l'octet près.
 */
public final class GalaxyUploads {
	private static boolean recording;
	private static final List<String> UPLOADS = new ArrayList<>();

	private GalaxyUploads() {
	}

	/** Oublie le relevé précédent et commence le suivant. */
	static void record() {
		recording = true;
		UPLOADS.clear();
	}

	/** Le relevé, dans l'ordre des envois ; le relevé s'arrête. */
	static List<String> stop() {
		recording = false;
		return List.copyOf(UPLOADS);
	}

	public static void add(String place, ByteBuffer bytes) {
		if (recording) {
			CRC32C sum = new CRC32C();
			int length = bytes.remaining();
			sum.update(bytes.duplicate());
			UPLOADS.add(place + " : " + length + " octets, somme " + Long.toHexString(sum.getValue()));
		}
	}
}
