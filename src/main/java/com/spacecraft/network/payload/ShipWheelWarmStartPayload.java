package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.wheel.WheelSet;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers le seul pilote aux commandes qui numérote ses entrées (WHEELS_DESIGN, lot R3) : démarrage à chaud des roues du corps
 * à la fin du tick serveur {@code tick} ({@link WheelSet#warmStart}, 5 valeurs par roue) et durée du dernier sous-pas, à chaque tick,
 * avec la pose. Le solveur des roues (Gauss-Seidel à 8 itérations) garde la mémoire de son démarrage à chaud : sans lui, le jeu de
 * roues prédit, parti de zéro au premier rebasage, s'écartait du serveur de 1e-4 à 1e-3 bloc et appelait des rebasages en chaîne. Au
 * rebasage sur la pose du même tick, le client le rétablit et rejoue exactement ce que fait le serveur.
 *
 * <p>Fil : {@code varint shipId}, {@code varLong tick}, {@code varint version} (révision des roues), {@code double previousStep},
 * {@code varint n} (au plus {@code 5 × 64}), puis {@code n} floats (doubles en mémoire en solo : rien n'est arrondi). Un paquet hors
 * bornes est ignoré ({@link #valid()} faux).
 */
public record ShipWheelWarmStartPayload(int shipId, long tick, int version, double previousStep, double[] warmStart, boolean valid)
		implements CustomPacketPayload {
	public static final Type<ShipWheelWarmStartPayload> TYPE = new Type<>(SpaceCraft.id("ship_wheel_warm_start"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ShipWheelWarmStartPayload> CODEC = CustomPacketPayload.codec(
		ShipWheelWarmStartPayload::write, ShipWheelWarmStartPayload::read);
	/** Valeurs au plus (5 par roue, 64 roues). */
	public static final int MAX_VALUES = 5 * WheelSet.MAX_WHEELS;

	public ShipWheelWarmStartPayload(int shipId, long tick, int version, double previousStep, double[] warmStart) {
		this(shipId, tick, version, previousStep, warmStart, warmStart.length <= MAX_VALUES && warmStart.length % 5 == 0);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(shipId);
		buf.writeVarLong(tick);
		buf.writeVarInt(version);
		buf.writeDouble(previousStep);
		int n = valid ? warmStart.length : 0;
		buf.writeVarInt(n);
		for (int i = 0; i < n; i++) {
			buf.writeFloat((float) warmStart[i]);
		}
	}

	private static ShipWheelWarmStartPayload read(RegistryFriendlyByteBuf buf) {
		int shipId = buf.readVarInt();
		long tick = buf.readVarLong();
		int version = buf.readVarInt();
		double previousStep = buf.readDouble();
		int n = buf.readVarInt();
		if (n < 0 || n > MAX_VALUES || n % 5 != 0) {
			buf.skipBytes(buf.readableBytes());
			return new ShipWheelWarmStartPayload(shipId, tick, version, previousStep, new double[0], false);
		}
		double[] values = new double[n];
		for (int i = 0; i < n; i++) {
			values[i] = buf.readFloat();
		}
		return new ShipWheelWarmStartPayload(shipId, tick, version, previousStep, values);
	}

	@Override
	public Type<ShipWheelWarmStartPayload> type() {
		return TYPE;
	}
}
