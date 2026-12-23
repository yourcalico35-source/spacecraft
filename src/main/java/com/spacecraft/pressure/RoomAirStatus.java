package com.spacecraft.pressure;

import io.netty.buffer.ByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/**
 * État de pièce d'un joueur pour son HUD (P7_DESIGN §11.1) : valeur de l'attachement de joueur {@code spacecraft:room_air},
 * synchronisé à lui seul et non persistant. Fabric ne le rediffuse que s'il change.
 *
 * @param kind    {@link RoomAir.Kind#ordinal()}
 * @param percent niveau d'O2 en pourcents (0–100)
 * @param flags   {@link #SHIP}, {@link #BREATHABLE}
 */
public record RoomAirStatus(byte kind, byte percent, byte flags) {
	/** La pièce est à bord d'un vaisseau. */
	public static final int SHIP = 1;
	/** L'environnement (l'atmosphère hors pièce) est respirable. */
	public static final int BREATHABLE = 2;

	public static final RoomAirStatus NONE = new RoomAirStatus((byte) 0, (byte) 0, (byte) 0);

	public static final StreamCodec<ByteBuf, RoomAirStatus> STREAM_CODEC = StreamCodec.composite(
		ByteBufCodecs.BYTE, RoomAirStatus::kind,
		ByteBufCodecs.BYTE, RoomAirStatus::percent,
		ByteBufCodecs.BYTE, RoomAirStatus::flags,
		RoomAirStatus::new);

	public static RoomAirStatus of(RoomAir air, boolean environmentBreathable) {
		int percent = Math.clamp(Math.round(air.level() * 100.0F), 0, 100);
		int flags = (air.ship() ? SHIP : 0) | (environmentBreathable ? BREATHABLE : 0);
		return new RoomAirStatus((byte) air.kind().ordinal(), (byte) percent, (byte) flags);
	}

	public RoomAir.Kind airKind() {
		return RoomAir.Kind.byOrdinal(kind);
	}

	public boolean has(int flag) {
		return (flags & flag) != 0;
	}
}
