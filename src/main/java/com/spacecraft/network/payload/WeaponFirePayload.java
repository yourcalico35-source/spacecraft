package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers client (P9_DESIGN §8.3, §12) : tirs du tick à moins de {@code WeaponSettings#fireBroadcastRange} blocs du
 * joueur, {@value #MAX_SHOTS} au plus (traceurs, éclairs de bouche, sons). Une bouche sur un vaisseau est donnée dans son repère
 * de grille ({@code shipId} : identifiant d'entité, {@link #WORLD} dans le monde) : le client la place sur la pose de rendu du
 * vaisseau (la sienne, prédite, pour le pilote), le traceur part donc de la bouche dessinée à toute vitesse. Vitesse monde
 * (m/s), héritée de la bouche.
 */
public record WeaponFirePayload(List<Shot> shots) implements CustomPacketPayload {
	public static final int WORLD = -1;
	public static final int MAX_SHOTS = 64;
	/** Sortes de tir ({@link Shot#kind}). */
	public static final byte BULLET = 0;
	public static final byte MISSILE = 1;
	public static final Type<WeaponFirePayload> TYPE = new Type<>(SpaceCraft.id("weapon_fire"));
	public static final StreamCodec<RegistryFriendlyByteBuf, WeaponFirePayload> CODEC = CustomPacketPayload.codec(WeaponFirePayload::write,
		WeaponFirePayload::read);

	/** Un tir : bouche (grille du vaisseau {@code shipId}, ou monde), vitesse monde (m/s), portée (m), sorte. */
	public record Shot(int shipId, double x, double y, double z, float vx, float vy, float vz, float range, byte kind) {
	}

	public WeaponFirePayload {
		shots = List.copyOf(shots.size() > MAX_SHOTS ? shots.subList(0, MAX_SHOTS) : shots);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(shots.size());
		for (Shot shot : shots) {
			buf.writeVarInt(shot.shipId() + 1);
			buf.writeDouble(shot.x());
			buf.writeDouble(shot.y());
			buf.writeDouble(shot.z());
			buf.writeFloat(shot.vx());
			buf.writeFloat(shot.vy());
			buf.writeFloat(shot.vz());
			buf.writeFloat(shot.range());
			buf.writeByte(shot.kind());
		}
	}

	private static WeaponFirePayload read(RegistryFriendlyByteBuf buf) {
		int count = buf.readVarInt();
		if (count < 0 || count > MAX_SHOTS) {
			// Revue finale : un compte hors bornes est refusé (paquet rejeté), jamais lu en partie.
			throw new DecoderException("Nombre de tirs invalide : " + count);
		}
		List<Shot> shots = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			int shipId = buf.readVarInt() - 1;
			double x = buf.readDouble();
			double y = buf.readDouble();
			double z = buf.readDouble();
			float vx = buf.readFloat();
			float vy = buf.readFloat();
			float vz = buf.readFloat();
			float range = buf.readFloat();
			byte kind = buf.readByte();
			if (Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z) && Float.isFinite(vx) && Float.isFinite(vy) && Float.isFinite(vz)
				&& Float.isFinite(range)) {
				shots.add(new Shot(shipId, x, y, z, vx, vy, vz, Math.clamp(range, 0.0F, 2048.0F), kind));
			}
		}
		return new WeaponFirePayload(shots);
	}

	@Override
	public Type<WeaponFirePayload> type() {
		return TYPE;
	}
}
