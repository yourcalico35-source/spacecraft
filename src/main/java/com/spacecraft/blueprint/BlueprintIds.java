package com.spacecraft.blueprint;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.UUID;

/**
 * Identifiants dérivés des plans : plans reçus d'un client (bibliothèque côté client, 2026-12-05) et copies protégées de
 * l'hôtel des ventes (P9_DESIGN §9.9). Pur, testé en JUnit.
 *
 * <p>Le serveur ignore l'identifiant écrit dans un plan envoyé par un client : il le calcule à partir de l'envoyeur et des
 * octets reçus ({@link #uploadId}). Le même fichier envoyé deux fois par le même joueur donne le même plan ; deux joueurs, deux
 * plans ; et un plan forgé ne peut ni se faire passer pour un autre auprès de {@link SharedPlans} ni remplacer un plan déjà connu
 * des clients ({@code ProjectionSync}). Les identifiants dérivés sont des UUID de version 8 : jamais confondus avec les UUID
 * aléatoires (version 4) des captures.
 *
 * <p>Une copie protégée ({@link #protectedId}) dérive du seul identifiant de sa source, dans un autre domaine : protéger deux
 * fois la même source donne la même copie, et la copie ne peut jamais valoir un identifiant d'envoi. Elle a aussi la forme v8 :
 * {@link #isUploadId} répond vrai pour elle, sans conséquence (seuls les GameTests s'en servent).
 */
public final class BlueprintIds {
	/** Préfixe du condensat : sépare ces identifiants de tout autre usage de SHA-256 sur les mêmes octets. */
	private static final byte[] DOMAIN = "spacecraft:upload".getBytes(StandardCharsets.UTF_8);
	/** Domaine des copies protégées. */
	private static final byte[] PROTECTED_DOMAIN = "spacecraft:protected".getBytes(StandardCharsets.UTF_8);
	/** Version des identifiants dérivés (RFC 9562 : version 8, « personnalisée »). */
	public static final int UPLOAD_VERSION = 8;

	private BlueprintIds() {
	}

	/** {@code UUIDv8(SHA-256("spacecraft:upload" ‖ uploader ‖ bytes))}, variante RFC 4122. */
	public static UUID uploadId(UUID uploader, byte[] bytes) {
		MessageDigest digest = sha256();
		digest.update(DOMAIN);
		digest.update(longBytes(uploader.getMostSignificantBits()));
		digest.update(longBytes(uploader.getLeastSignificantBits()));
		digest.update(bytes);
		return derived(digest.digest());
	}

	/**
	 * Copie protégée du plan {@code source} : {@code UUIDv8(SHA-256("spacecraft:protected" ‖ source.msb ‖ source.lsb))}, variante
	 * RFC 4122. Déterministe : la même source donne toujours la même copie.
	 */
	public static UUID protectedId(UUID source) {
		MessageDigest digest = sha256();
		digest.update(PROTECTED_DOMAIN);
		digest.update(longBytes(source.getMostSignificantBits()));
		digest.update(longBytes(source.getLeastSignificantBits()));
		return derived(digest.digest());
	}

	private static MessageDigest sha256() {
		try {
			return MessageDigest.getInstance("SHA-256");
		} catch (NoSuchAlgorithmException e) {
			// SHA-256 est exigé de toute JVM (java.security.MessageDigest).
			throw new IllegalStateException("SHA-256 indisponible", e);
		}
	}

	/** UUID de version 8 et de variante RFC 4122 tiré des 16 premiers octets du condensat. */
	private static UUID derived(byte[] hash) {
		long most = readLong(hash, 0);
		long least = readLong(hash, 8);
		most = (most & ~0xF000L) | ((long) UPLOAD_VERSION << 12);
		least = (least & 0x3FFF_FFFF_FFFF_FFFFL) | 0x8000_0000_0000_0000L;
		return new UUID(most, least);
	}

	/** Vrai si l'identifiant a la forme d'un identifiant dérivé ({@link #uploadId}, et aussi {@link #protectedId}). */
	public static boolean isUploadId(UUID id) {
		return id.version() == UPLOAD_VERSION && id.variant() == 2;
	}

	private static byte[] longBytes(long value) {
		byte[] out = new byte[8];
		for (int i = 7; i >= 0; i--) {
			out[i] = (byte) value;
			value >>>= 8;
		}
		return out;
	}

	private static long readLong(byte[] bytes, int offset) {
		long value = 0L;
		for (int i = 0; i < 8; i++) {
			value = (value << 8) | (bytes[offset + i] & 0xFFL);
		}
		return value;
	}
}
