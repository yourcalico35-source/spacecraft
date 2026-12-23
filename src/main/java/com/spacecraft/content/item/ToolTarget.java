package com.spacecraft.content.item;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.phys.Vec3;

/**
 * Bloc visé par un outil de construction tenu en main, tel que l'annonce le client (P4_DESIGN §6.2) : rien, un bloc du
 * monde, ou un bloc de vaisseau (repère local, avec la date de la pose que voyait le client). Le serveur revalide la
 * cible à chaque tick d'action ({@code ToolTargets}).
 */
public sealed interface ToolTarget {
	None NONE = new None();

	StreamCodec<RegistryFriendlyByteBuf, ToolTarget> STREAM_CODEC = StreamCodec.of(ToolTarget::write, ToolTarget::read);

	/** Aucun bloc visé (outil rangé, regard dans le vide). */
	record None() implements ToolTarget {
	}

	/** Bloc du monde : position, face et point d'impact (monde). */
	record World(BlockPos pos, Direction face, Vec3 hit) implements ToolTarget {
	}

	/** Bloc de vaisseau : identifiant, date de pose vue par le client, position, face et point d'impact locaux. */
	record Ship(int shipId, double poseTick, BlockPos local, Direction face, Vec3 localHit) implements ToolTarget {
	}

	private static void write(RegistryFriendlyByteBuf buf, ToolTarget target) {
		switch (target) {
			case None none -> buf.writeByte(0);
			case World world -> {
				buf.writeByte(1);
				buf.writeBlockPos(world.pos());
				buf.writeEnum(world.face());
				writeVec(buf, world.hit());
			}
			case Ship ship -> {
				buf.writeByte(2);
				buf.writeVarInt(ship.shipId());
				buf.writeDouble(ship.poseTick());
				buf.writeBlockPos(ship.local());
				buf.writeEnum(ship.face());
				writeVec(buf, ship.localHit());
			}
		}
	}

	private static ToolTarget read(RegistryFriendlyByteBuf buf) {
		return switch (buf.readByte()) {
			case 1 -> new World(buf.readBlockPos(), buf.readEnum(Direction.class), readVec(buf));
			case 2 -> new Ship(buf.readVarInt(), buf.readDouble(), buf.readBlockPos(), buf.readEnum(Direction.class), readVec(buf));
			default -> NONE;
		};
	}

	/** Point d'impact en double : un flottant perdrait le bloc visé loin de l'origine du monde. */
	private static void writeVec(RegistryFriendlyByteBuf buf, Vec3 vec) {
		buf.writeDouble(vec.x);
		buf.writeDouble(vec.y);
		buf.writeDouble(vec.z);
	}

	private static Vec3 readVec(RegistryFriendlyByteBuf buf) {
		return new Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble());
	}
}
