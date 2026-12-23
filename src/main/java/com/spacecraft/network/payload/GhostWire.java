package com.spacecraft.network.payload;

import net.minecraft.network.FriendlyByteBuf;

/**
 * Encodages communs des payloads de fantômes (P6c, étape 12) : indice de tranche en varint « zigzag » (un octet de −64 à 63,
 * au lieu de cinq pour un varint négatif).
 */
final class GhostWire {
	private GhostWire() {
	}

	static void writeSlice(FriendlyByteBuf buf, int slice) {
		buf.writeVarInt((slice << 1) ^ (slice >> 31));
	}

	static int readSlice(FriendlyByteBuf buf) {
		int encoded = buf.readVarInt();
		return (encoded >>> 1) ^ -(encoded & 1);
	}
}
