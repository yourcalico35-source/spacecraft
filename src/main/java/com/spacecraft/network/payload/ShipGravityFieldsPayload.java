package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.grid.ShipGravityFields;
import com.spacecraft.space.gravity.GravityFieldSpec;
import com.spacecraft.space.gravity.GravityPull;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.util.Mth;

/**
 * Serveur vers les clients qui suivent un vaisseau : champs de gravité artificielle à bord (P6b), envoyés au début du
 * suivi et quand ils changent ; le serveur n'en envoie jamais plus de {@value ShipGravityFields#MAX_FIELDS}
 * ({@code ShipGravityFields#synced}). La direction voyage en entiers (bas et avant du bloc, deux angles en degrés) : le client refait le
 * calcul du serveur, au bit près ({@link GravityPull}). À la lecture, les valeurs sont recalées (demi-côtés 1..32, intensité dans [−1, 1],
 * finie, angles ramenés dans un tour) ; une table plus longue, ou dont le nombre annoncé dépasse ce que le paquet contient, est consommée puis ignorée
 * ({@link #valid()}) : jamais d'exception de décodage, donc jamais de déconnexion.
 */
public record ShipGravityFieldsPayload(int shipId, List<GravityFieldSpec> fields, boolean valid) implements CustomPacketPayload {
	public static final Type<ShipGravityFieldsPayload> TYPE = new Type<>(SpaceCraft.id("ship_gravity_fields"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ShipGravityFieldsPayload> CODEC = CustomPacketPayload.codec(
		ShipGravityFieldsPayload::write, ShipGravityFieldsPayload::read);
	private static final int MAX_HALF = 32;
	/** Taille d'une entrée : position (8), bas et avant du bloc (2), angles (4), demi-côtés (3), intensité (4), état actif (1). */
	private static final int ENTRY_BYTES = 22;

	public ShipGravityFieldsPayload(int shipId, List<GravityFieldSpec> fields) {
		this(shipId, List.copyOf(fields), true);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(shipId);
		buf.writeVarInt(fields.size());
		for (GravityFieldSpec spec : fields) {
			buf.writeLong(spec.center().asLong());
			buf.writeByte(spec.pull().down().get3DDataValue());
			buf.writeByte(spec.pull().forward().get3DDataValue());
			buf.writeShort(spec.pull().forwardTilt());
			buf.writeShort(spec.pull().sideTilt());
			buf.writeByte(spec.hx());
			buf.writeByte(spec.hy());
			buf.writeByte(spec.hz());
			buf.writeFloat(spec.strength());
			buf.writeBoolean(spec.active());
		}
	}

	private static ShipGravityFieldsPayload read(RegistryFriendlyByteBuf buf) {
		int shipId = buf.readVarInt();
		int count = buf.readVarInt();
		if (count < 0 || (long) count * ENTRY_BYTES > buf.readableBytes()) {
			// Nombre incohérent avec le contenu : tout est consommé, la table est ignorée.
			buf.skipBytes(buf.readableBytes());
			return new ShipGravityFieldsPayload(shipId, List.of(), false);
		}
		List<GravityFieldSpec> fields = new ArrayList<>(Math.min(count, ShipGravityFields.MAX_FIELDS));
		for (int i = 0; i < count; i++) {
			BlockPos center = BlockPos.of(buf.readLong());
			Direction down = Direction.from3DDataValue(Mth.clamp(buf.readByte(), 0, 5));
			Direction forward = Direction.from3DDataValue(Mth.clamp(buf.readByte(), 0, 5));
			GravityPull pull = GravityPull.of(down, forward, buf.readShort(), buf.readShort());
			int hx = Mth.clamp(buf.readByte(), 1, MAX_HALF);
			int hy = Mth.clamp(buf.readByte(), 1, MAX_HALF);
			int hz = Mth.clamp(buf.readByte(), 1, MAX_HALF);
			float strength = buf.readFloat();
			boolean active = buf.readBoolean();
			if (!Float.isFinite(strength)) {
				strength = 0.0F;
				active = false;
			}
			if (fields.size() < ShipGravityFields.MAX_FIELDS) {
				fields.add(new GravityFieldSpec(center, pull, hx, hy, hz, Mth.clamp(strength, -1.0F, 1.0F), active));
			}
		}
		return new ShipGravityFieldsPayload(shipId, List.copyOf(fields), count <= ShipGravityFields.MAX_FIELDS);
	}

	@Override
	public Type<ShipGravityFieldsPayload> type() {
		return TYPE;
	}
}
