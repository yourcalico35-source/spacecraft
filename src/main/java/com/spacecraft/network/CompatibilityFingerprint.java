package com.spacecraft.network;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Empreinte de compatibilité du mod (logique pure, testée en JUnit) : SHA-256 d'un encodage canonique de tout ce qui doit être
 * identique sur le client et le serveur pour qu'ils se comprennent. Les entrées viennent de {@link LocalVersion} :
 * <ol>
 *   <li>{@link VersionCheck#PROTOCOL_VERSION} ;</li>
 *   <li>chaque bloc du mod <b>dans l'ordre d'enregistrement</b> : son id, puis ses propriétés d'état (nom et valeurs) dans
 *       l'ordre qui fixe les identifiants d'états ({@code StateDefinition#getProperties}, {@code Property#getPossibleValues}) ;</li>
 *   <li>pour chaque registre intégré qui en a, les ids triés de ses entrées du mod ;</li>
 *   <li>les types de paquets du mod, triés, avec leur phase et leur sens ({@link PayloadManifest}) ;</li>
 *   <li>les ids triés des attachements synchronisés du mod ({@code ModAttachments#SYNCED} : Fabric les range hors des registres
 *       intégrés).</li>
 * </ol>
 * Chaque chaîne est précédée de sa longueur, chaque liste de son nombre d'éléments : deux contenus différents ne peuvent pas
 * donner le même flux d'octets. Jamais de {@code hashCode()} : l'empreinte doit être la même d'une JVM à l'autre.
 */
public final class CompatibilityFingerprint {
	/** Version de l'encodage ci-dessous (pas du protocole) : à changer si l'encodage lui-même change. */
	private static final String FORMAT = "spacecraft-compat-v1";

	private CompatibilityFingerprint() {
	}

	/** Propriété d'état : nom et noms des valeurs, dans l'ordre de {@code Property#getPossibleValues}. */
	public record StateProperty(String name, List<String> values) {
		public StateProperty {
			values = List.copyOf(values);
		}
	}

	/** Bloc du mod : id et propriétés d'état, dans l'ordre de {@code StateDefinition#getProperties}. */
	public record BlockEntry(String id, List<StateProperty> properties) {
		public BlockEntry {
			properties = List.copyOf(properties);
		}
	}

	/**
	 * Empreinte en hexadécimal minuscule ({@value VersionCheck#FINGERPRINT_LENGTH} caractères). {@code blocks} est pris dans
	 * l'ordre donné (ordre d'enregistrement) ; registres, ids, paquets et attachements sont triés ici, les registres sans entrée
	 * ignorés.
	 */
	public static String compute(int protocolVersion, List<BlockEntry> blocks, Map<String, ? extends Collection<String>> registries,
			Collection<String> payloads, Collection<String> syncedAttachments) {
		Hasher hasher = new Hasher();
		hasher.string(FORMAT);
		hasher.integer(protocolVersion);

		hasher.string("blocks");
		hasher.integer(blocks.size());
		for (BlockEntry block : blocks) {
			hasher.string(block.id());
			hasher.integer(block.properties().size());
			for (StateProperty property : block.properties()) {
				hasher.string(property.name());
				hasher.strings(property.values());
			}
		}

		TreeMap<String, List<String>> sorted = new TreeMap<>();
		registries.forEach((registry, ids) -> {
			if (!ids.isEmpty()) {
				sorted.put(registry, sortedCopy(ids));
			}
		});
		hasher.string("registries");
		hasher.integer(sorted.size());
		sorted.forEach((registry, ids) -> {
			hasher.string(registry);
			hasher.strings(ids);
		});

		hasher.string("payloads");
		hasher.strings(sortedCopy(payloads));

		hasher.string("synced_attachments");
		hasher.strings(sortedCopy(syncedAttachments));
		return hasher.hex();
	}

	private static List<String> sortedCopy(Collection<String> values) {
		List<String> copy = new ArrayList<>(values);
		copy.sort(null);
		return copy;
	}

	/** Flux canonique vers SHA-256 : entiers sur 4 octets, chaînes UTF-8 précédées de leur longueur en octets. */
	private static final class Hasher {
		private final MessageDigest digest;

		Hasher() {
			try {
				digest = MessageDigest.getInstance("SHA-256");
			} catch (NoSuchAlgorithmException e) {
				// SHA-256 fait partie des algorithmes que toute JVM doit fournir.
				throw new IllegalStateException("SHA-256 indisponible", e);
			}
		}

		void integer(int value) {
			digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(value).array());
		}

		void string(String value) {
			byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
			integer(bytes.length);
			digest.update(bytes);
		}

		void strings(List<String> values) {
			integer(values.size());
			values.forEach(this::string);
		}

		String hex() {
			return HexFormat.of().formatHex(digest.digest());
		}
	}
}
