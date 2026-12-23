package com.spacecraft.network;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Types de paquets du mod, notés à l'enregistrement avec leur phase et leur sens : ils entrent dans l'empreinte de compatibilité
 * ({@link LocalVersion}). Fabric ne permet pas de lister les types d'un {@link PayloadTypeRegistry} (pas d'accès public) :
 * <b>tout enregistrement de payload du mod passe donc par un {@link Channel} d'ici</b>, jamais par {@code PayloadTypeRegistry}
 * directement (vérifié par {@code VersionCheckGameTests#payloadManifestMatchesFabric}).
 *
 * <p>Entrée : {@code phase/sens id}, suivie de {@code /large} pour un paquet découpé par Fabric ({@code registerLarge}) ; par
 * exemple {@code play/clientbound/large spacecraft:ship_contents}.
 */
public final class PayloadManifest {
	public static final Channel<RegistryFriendlyByteBuf> CLIENTBOUND_PLAY = new Channel<>(PayloadTypeRegistry.clientboundPlay(), "play/clientbound");
	public static final Channel<RegistryFriendlyByteBuf> SERVERBOUND_PLAY = new Channel<>(PayloadTypeRegistry.serverboundPlay(), "play/serverbound");
	public static final Channel<FriendlyByteBuf> CLIENTBOUND_CONFIGURATION = new Channel<>(PayloadTypeRegistry.clientboundConfiguration(),
		"configuration/clientbound");
	public static final Channel<FriendlyByteBuf> SERVERBOUND_CONFIGURATION = new Channel<>(PayloadTypeRegistry.serverboundConfiguration(),
		"configuration/serverbound");

	private static final Set<String> ENTRIES = ConcurrentHashMap.newKeySet();

	private PayloadManifest() {
	}

	/** Entrées notées, triées. */
	public static List<String> entries() {
		List<String> entries = new ArrayList<>(ENTRIES);
		entries.sort(null);
		return entries;
	}

	/** Un registre de payloads de Fabric (phase et sens) qui note chaque type enregistré. */
	public static final class Channel<B extends FriendlyByteBuf> {
		private final PayloadTypeRegistry<B> registry;
		private final String label;

		private Channel(PayloadTypeRegistry<B> registry, String label) {
			this.registry = registry;
			this.label = label;
		}

		public <T extends CustomPacketPayload> void register(CustomPacketPayload.Type<T> type, StreamCodec<? super B, T> codec) {
			registry.register(type, codec);
			ENTRIES.add(label + " " + type.id());
		}

		public <T extends CustomPacketPayload> void registerLarge(CustomPacketPayload.Type<T> type, StreamCodec<? super B, T> codec, int maxPacketSize) {
			registry.registerLarge(type, codec, maxPacketSize);
			ENTRIES.add(label + "/large " + type.id());
		}

		/** Phase et sens, tels qu'écrits dans les entrées ({@code play/clientbound}). */
		public String label() {
			return label;
		}
	}
}
