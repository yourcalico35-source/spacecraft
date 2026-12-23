package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.gps.GpsNames;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers un joueur : avis de sa dernière action dans l'onglet « Groupe » ou « GPS » (docs/SOCIAL_DESIGN.md §4), montré
 * en bas de l'écran (la barre d'action, aussi envoyée, est masquée par l'écran ouvert). Petit paquet : un refus n'entraîne
 * jamais l'envoi d'un instantané complet (revue de sécurité : amplification). Clé à préfixe vérifié selon l'onglet
 * ({@code message.spacecraft.group.} ou {@code message.spacecraft.gps.}), au plus {@value #MAX_ARGS} arguments de
 * {@value #MAX_ARG} caractères ; écriture coupée à ces bornes, lecture bornée.
 */
public record SocialNoticePayload(Channel channel, String key, List<String> args, boolean refusal) implements CustomPacketPayload {
	public static final Type<SocialNoticePayload> TYPE = new Type<>(SpaceCraft.id("social_notice"));
	public static final StreamCodec<RegistryFriendlyByteBuf, SocialNoticePayload> CODEC = CustomPacketPayload.codec(
		SocialNoticePayload::write, SocialNoticePayload::read);
	public static final int MAX_KEY = 96;
	public static final int MAX_ARGS = 2;
	public static final int MAX_ARG = 64;

	/** Onglet visé, et préfixe obligatoire de sa clé. */
	public enum Channel {
		GROUP("message.spacecraft.group."),
		GPS("message.spacecraft.gps.");

		private static final Channel[] VALUES = values();
		private final String prefix;

		Channel(String prefix) {
			this.prefix = prefix;
		}

		public String prefix() {
			return prefix;
		}
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeByte(channel.ordinal());
		buf.writeUtf(PayloadText.clip(key, MAX_KEY), MAX_KEY);
		List<String> shown = args.size() <= MAX_ARGS ? args : args.subList(0, MAX_ARGS);
		buf.writeVarInt(shown.size());
		for (String arg : shown) {
			buf.writeUtf(PayloadText.clip(arg, MAX_ARG), MAX_ARG);
		}
		buf.writeBoolean(refusal);
	}

	private static SocialNoticePayload read(RegistryFriendlyByteBuf buf) {
		int ordinal = buf.readUnsignedByte();
		if (ordinal >= Channel.VALUES.length) {
			throw new DecoderException("Onglet d'avis inconnu : " + ordinal);
		}
		Channel channel = Channel.VALUES[ordinal];
		String key = buf.readUtf(MAX_KEY);
		int count = buf.readVarInt();
		if (count < 0 || count > MAX_ARGS) {
			throw new DecoderException("Nombre d'arguments d'avis invalide : " + count);
		}
		List<String> args = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			args.add(GpsNames.sanitize(buf.readUtf(MAX_ARG), MAX_ARG));
		}
		boolean refusal = buf.readBoolean();
		if (!key.startsWith(channel.prefix())) {
			// Clé étrangère à l'onglet : avis neutre (jamais une clé arbitraire du jeu affichée).
			key = channel.prefix() + "unknown";
			args = List.of();
		}
		return new SocialNoticePayload(channel, key, List.copyOf(args), refusal);
	}

	@Override
	public Type<SocialNoticePayload> type() {
		return TYPE;
	}
}
