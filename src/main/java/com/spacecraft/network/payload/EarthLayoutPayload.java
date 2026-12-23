package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.space.earth.EarthLayout;
import io.netty.handler.codec.DecoderException;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers client (P6C_DESIGN §G) : disposition de la Terre (centre, demi-arête, échelle de la carte, ancre dans
 * l'Overworld), envoyée à la connexion et à chaque changement d'ancre ({@code /spacecraft earth regenerate recenter}). Sert
 * au rendu du ciel (imposteur) et au HUD (distance, point d'arrivée). Une disposition non finie ou dégénérée est refusée
 * au décodage.
 */
public record EarthLayoutPayload(EarthLayout layout) implements CustomPacketPayload {
	public static final Type<EarthLayoutPayload> TYPE = new Type<>(SpaceCraft.id("earth_layout"));
	public static final StreamCodec<RegistryFriendlyByteBuf, EarthLayoutPayload> CODEC = CustomPacketPayload.codec(
		EarthLayoutPayload::write, EarthLayoutPayload::read);

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeDouble(layout.centerX());
		buf.writeDouble(layout.centerY());
		buf.writeDouble(layout.centerZ());
		buf.writeDouble(layout.halfSize());
		buf.writeDouble(layout.scale());
		buf.writeDouble(layout.anchorX());
		buf.writeDouble(layout.anchorZ());
	}

	private static EarthLayoutPayload read(RegistryFriendlyByteBuf buf) {
		double cx = buf.readDouble();
		double cy = buf.readDouble();
		double cz = buf.readDouble();
		double h = buf.readDouble();
		double k = buf.readDouble();
		double ax = buf.readDouble();
		double az = buf.readDouble();
		try {
			return new EarthLayoutPayload(new EarthLayout(cx, cy, cz, h, k, ax, az));
		} catch (IllegalArgumentException e) {
			throw new DecoderException("Disposition de la Terre invalide : " + e.getMessage(), e);
		}
	}

	@Override
	public Type<EarthLayoutPayload> type() {
		return TYPE;
	}
}
