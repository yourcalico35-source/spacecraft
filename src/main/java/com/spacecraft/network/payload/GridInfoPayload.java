package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.PowerReport;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers client : bilan électrique de la grille du bloc dont le menu est ouvert. Envoyé
 * périodiquement tant que le menu reste ouvert (onglet « Grille », jauges d'énergie des machines).
 */
public record GridInfoPayload(int containerId, long gridId, int gridSize, PowerReport report) implements CustomPacketPayload {
	public static final Type<GridInfoPayload> TYPE = new Type<>(SpaceCraft.id("grid_info"));
	public static final StreamCodec<RegistryFriendlyByteBuf, GridInfoPayload> STREAM_CODEC = StreamCodec.of(GridInfoPayload::write, GridInfoPayload::read);

	@Override
	public Type<GridInfoPayload> type() {
		return TYPE;
	}

	private static void write(RegistryFriendlyByteBuf buffer, GridInfoPayload payload) {
		buffer.writeVarInt(payload.containerId);
		buffer.writeVarLong(payload.gridId);
		buffer.writeVarInt(payload.gridSize);
		PowerReport report = payload.report;
		buffer.writeDouble(report.renewableAvailable());
		buffer.writeDouble(report.fuelAvailable());
		buffer.writeDouble(report.batteryOutputAvailable());
		buffer.writeDouble(report.renewableUsed());
		buffer.writeDouble(report.fuelUsed());
		buffer.writeDouble(report.batteryDischarge());
		buffer.writeDouble(report.batteryCharge());
		buffer.writeDouble(report.storedMWh());
		buffer.writeDouble(report.capacityMWh());
		for (PowerPriority priority : PowerPriority.values()) {
			buffer.writeDouble(report.demand(priority));
			buffer.writeDouble(report.satisfaction(priority));
		}
		buffer.writeVarInt(report.producers());
		buffer.writeVarInt(report.consumers());
		buffer.writeVarInt(report.storages());
	}

	private static GridInfoPayload read(RegistryFriendlyByteBuf buffer) {
		int containerId = buffer.readVarInt();
		long gridId = buffer.readVarLong();
		int gridSize = buffer.readVarInt();
		double renewableAvailable = buffer.readDouble();
		double fuelAvailable = buffer.readDouble();
		double batteryOutputAvailable = buffer.readDouble();
		double renewableUsed = buffer.readDouble();
		double fuelUsed = buffer.readDouble();
		double batteryDischarge = buffer.readDouble();
		double batteryCharge = buffer.readDouble();
		double stored = buffer.readDouble();
		double capacity = buffer.readDouble();
		double[] demand = new double[PowerPriority.count()];
		double[] satisfaction = new double[PowerPriority.count()];
		for (int i = 0; i < PowerPriority.count(); i++) {
			demand[i] = buffer.readDouble();
			satisfaction[i] = buffer.readDouble();
		}
		PowerReport report = new PowerReport(renewableAvailable, fuelAvailable, batteryOutputAvailable, renewableUsed, fuelUsed,
			batteryDischarge, batteryCharge, stored, capacity, demand, satisfaction, buffer.readVarInt(), buffer.readVarInt(), buffer.readVarInt());
		return new GridInfoPayload(containerId, gridId, gridSize, report);
	}
}
