package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers les clients qui suivent un membre d'un groupe à articulations (P9_DESIGN §5.10, §12) : tick serveur et,
 * pour chaque articulation (identifiant d'exécution du {@code ShipClusterPayload}), valeur θ (double : exacte à toute
 * distance) et vitesse θ̇ (float). Envoyé à chaque tick où une articulation bouge, et en battement d'une seconde. Au plus
 * {@value #MAX_ENTRIES} entrées ; valeurs finies (sinon refusé). Environ 12 octets par articulation et par tick.
 */
public record ShipJointValuesPayload(long tick, List<Entry> entries) implements CustomPacketPayload {
	public static final Type<ShipJointValuesPayload> TYPE = new Type<>(SpaceCraft.id("ship_joint_values"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ShipJointValuesPayload> CODEC = CustomPacketPayload.codec(
		ShipJointValuesPayload::write, ShipJointValuesPayload::read);
	public static final int MAX_ENTRIES = 64;

	/** Valeur d'une articulation. */
	public record Entry(int jointId, double value, float rate) {
	}

	public ShipJointValuesPayload {
		entries = List.copyOf(entries.size() > MAX_ENTRIES ? entries.subList(0, MAX_ENTRIES) : entries);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarLong(tick);
		buf.writeVarInt(entries.size());
		for (Entry entry : entries) {
			buf.writeVarInt(entry.jointId());
			buf.writeDouble(entry.value());
			buf.writeFloat(entry.rate());
		}
	}

	private static ShipJointValuesPayload read(RegistryFriendlyByteBuf buf) {
		long tick = buf.readVarLong();
		int count = buf.readVarInt();
		if (count < 0 || count > MAX_ENTRIES) {
			throw new DecoderException("Nombre de valeurs d'articulation invalide : " + count);
		}
		List<Entry> entries = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			int id = buf.readVarInt();
			double value = buf.readDouble();
			float rate = buf.readFloat();
			if (!Double.isFinite(value) || !Float.isFinite(rate)) {
				throw new DecoderException("Valeur d'articulation invalide : " + value + " / " + rate);
			}
			entries.add(new Entry(id, value, rate));
		}
		return new ShipJointValuesPayload(tick, entries);
	}

	@Override
	public Type<ShipJointValuesPayload> type() {
		return TYPE;
	}
}
