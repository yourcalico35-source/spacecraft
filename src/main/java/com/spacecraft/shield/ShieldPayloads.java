package com.spacecraft.shield;

import com.spacecraft.SpaceCraft;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** Paquets du bouclier, du serveur vers les joueurs qui suivent le vaisseau du générateur (docs/SHIELD_FIELD_DESIGN.md). */
public final class ShieldPayloads {
	/** Parties articulées couvertes, au plus, en plus du vaisseau du générateur. */
	static final int MAX_PARTS = 64;

	/**
	 * État du générateur {@code pos} du vaisseau {@code ship} (identifiants d'entités). {@code charge} : pour mille ; {@code rate} : ce
	 * qu'elle gagne ou perd, en pour mille par minute ; {@code seconds} : avant de repartir, après une rupture ; {@code parts} : les autres
	 * vaisseaux de la construction articulée, couverts aussi.
	 */
	public record State(int ship, BlockPos pos, int phase, int charge, boolean up, int seconds, int rate, List<Integer> parts)
		implements CustomPacketPayload {
		public static final Type<State> TYPE = new Type<>(SpaceCraft.id("shield_state"));
		public static final StreamCodec<RegistryFriendlyByteBuf, State> CODEC = StreamCodec.composite(
			ByteBufCodecs.VAR_INT, State::ship,
			BlockPos.STREAM_CODEC, State::pos,
			ByteBufCodecs.VAR_INT, State::phase,
			ByteBufCodecs.VAR_INT, State::charge,
			ByteBufCodecs.BOOL, State::up,
			ByteBufCodecs.VAR_INT, State::seconds,
			ByteBufCodecs.VAR_INT, State::rate,
			ByteBufCodecs.VAR_INT.apply(ByteBufCodecs.list(MAX_PARTS)), State::parts,
			State::new);

		@Override
		public Type<State> type() {
			return TYPE;
		}
	}

	/** Coups encaissés. {@code burst} : le bouclier vient de céder. */
	public record Hit(int ship, BlockPos pos, int charge, boolean burst, List<Point> points) implements CustomPacketPayload {
		/** Coup au point ({@code x}, {@code y}, {@code z}) du vaisseau {@code part} ; {@code force} : part de la réserve qu'il a prise. */
		public record Point(int part, float x, float y, float z, float force) {
			/** Place au quart de bloc près, et force, qui ne compte plus au-delà d'un huitième de la réserve. */
			static final StreamCodec<RegistryFriendlyByteBuf, Point> CODEC = StreamCodec.of((buf, point) -> {
				buf.writeVarInt(point.part);
				buf.writeShort(Math.round(point.x * 4));
				buf.writeShort(Math.round(point.y * 4));
				buf.writeShort(Math.round(point.z * 4));
				buf.writeByte(Math.round(Math.min(0.125F, point.force) * 2040));
			}, buf -> new Point(buf.readVarInt(), buf.readShort() / 4F, buf.readShort() / 4F, buf.readShort() / 4F, buf.readUnsignedByte() / 2040F));
		}

		public static final Type<Hit> TYPE = new Type<>(SpaceCraft.id("shield_hit"));
		public static final StreamCodec<RegistryFriendlyByteBuf, Hit> CODEC = StreamCodec.composite(
			ByteBufCodecs.VAR_INT, Hit::ship,
			BlockPos.STREAM_CODEC, Hit::pos,
			ByteBufCodecs.VAR_INT, Hit::charge,
			ByteBufCodecs.BOOL, Hit::burst,
			Point.CODEC.apply(ByteBufCodecs.list(16)), Hit::points,
			Hit::new);

		@Override
		public Type<Hit> type() {
			return TYPE;
		}
	}

	private ShieldPayloads() {
	}
}
