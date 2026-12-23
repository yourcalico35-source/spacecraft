package com.spacecraft.logic;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/**
 * Bloc qui précise son état de travail au-delà de « en marche » (P9 : outils de vaisseau du lot 3 — au travail, rien devant,
 * cargo plein, « Manque : … »). Lu par l'écran générique ({@code BlockConfigService#STATUS}) et par le terminal de grille
 * ({@code TerminalEntry#status}). Thread du serveur.
 */
public interface StatusDetail {
	/** État du moment ; {@link Status#NONE} : rien à préciser. */
	Status statusDetail();

	/**
	 * État détaillé : clé de traduction ({@code key}, vide : aucun), argument facultatif (clé de traduction, ex. objet
	 * manquant ; vide : aucun) et alerte ({@code bad} : utilisé mais empêché, affiché en rouge).
	 */
	record Status(String key, String argument, boolean bad) {
		public static final Status NONE = new Status("", "", false);
		/** Longueur maximale d'une clé transmise. */
		public static final int MAX_KEY = 256;

		public static final StreamCodec<ByteBuf, Status> STREAM_CODEC = StreamCodec.composite(
			ByteBufCodecs.stringUtf8(MAX_KEY), Status::key,
			ByteBufCodecs.stringUtf8(MAX_KEY), Status::argument,
			ByteBufCodecs.BOOL, Status::bad,
			Status::new);

		public Status {
			key = clip(key);
			argument = clip(argument);
		}

		public boolean isEmpty() {
			return key.isEmpty();
		}

		private static String clip(String value) {
			return value.length() > MAX_KEY ? value.substring(0, MAX_KEY) : value;
		}
	}
}
