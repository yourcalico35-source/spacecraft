package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers client (P9_DESIGN §8.5, §12) : orientation des têtes de tourelle (lacet et tangage dans le repère de la monture,
 * radians), toutes les 2 ticks en mouvement et une fois par seconde au repos ; tourelles d'un vaisseau aux joueurs qui le
 * suivent, du monde aux joueurs à moins de {@code WeaponSettings#turretBroadcastRange} blocs. Clé : vaisseau
 * ({@code shipId}, {@link #WORLD} dans le monde) et position de grille du socle.
 */
public record TurretStatePayload(List<Entry> entries) implements CustomPacketPayload {
	public static final int WORLD = -1;
	public static final int MAX_ENTRIES = 256;
	/** Drapeau : la tourelle tire. */
	public static final byte FIRING = 1;
	public static final Type<TurretStatePayload> TYPE = new Type<>(SpaceCraft.id("turret_state"));
	public static final StreamCodec<RegistryFriendlyByteBuf, TurretStatePayload> CODEC = CustomPacketPayload.codec(TurretStatePayload::write,
		TurretStatePayload::read);

	public record Entry(int shipId, BlockPos pos, float yaw, float pitch, byte flags) {
		public boolean firing() {
			return (flags & FIRING) != 0;
		}
	}

	public TurretStatePayload {
		entries = List.copyOf(entries.size() > MAX_ENTRIES ? entries.subList(0, MAX_ENTRIES) : entries);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(entries.size());
		for (Entry entry : entries) {
			buf.writeVarInt(entry.shipId() + 1);
			buf.writeBlockPos(entry.pos());
			buf.writeFloat(entry.yaw());
			buf.writeFloat(entry.pitch());
			buf.writeByte(entry.flags());
		}
	}

	private static TurretStatePayload read(RegistryFriendlyByteBuf buf) {
		int count = buf.readVarInt();
		if (count < 0 || count > MAX_ENTRIES) {
			// Revue finale : un compte hors bornes est refusé (paquet rejeté), jamais lu en partie.
			throw new DecoderException("Nombre de tourelles invalide : " + count);
		}
		List<Entry> entries = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			int shipId = buf.readVarInt() - 1;
			BlockPos pos = buf.readBlockPos();
			float yaw = buf.readFloat();
			float pitch = buf.readFloat();
			byte flags = buf.readByte();
			if (Float.isFinite(yaw) && Float.isFinite(pitch)) {
				entries.add(new Entry(shipId, pos, yaw, pitch, flags));
			}
		}
		return new TurretStatePayload(entries);
	}

	@Override
	public Type<TurretStatePayload> type() {
		return TYPE;
	}
}
