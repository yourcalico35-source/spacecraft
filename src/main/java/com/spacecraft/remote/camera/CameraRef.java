package com.spacecraft.remote.camera;

import io.netty.handler.codec.DecoderException;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * Désignation d'une caméra (REMOTE_CONTROL_DESIGN, lot 6 ; complément D13 §2) dans les paquets de vue : une caméra du monde (grille
 * statique, station) par sa dimension et sa position monde ({@link World}), ou une caméra de vaisseau par l'UUID du vaisseau et sa
 * position locale ({@link Ship}). Un {@code GridKey} ne convient pas : sa clé du monde est l'ancre de la grille, pas la caméra.
 *
 * <p>Réseau : un octet de genre ({@code 0} monde, {@code 1} vaisseau), puis la dimension ou l'UUID, puis la position. Rien n'est cru :
 * le serveur relit le bloc et ses droits.
 */
public sealed interface CameraRef {
	/** Position de la caméra dans sa grille (monde, ou locale au vaisseau). */
	BlockPos pos();

	/** Caméra d'une grille du monde : dimension et position monde. */
	record World(ResourceKey<Level> dimension, BlockPos pos) implements CameraRef {
		public World {
			pos = pos.immutable();
		}
	}

	/** Caméra d'un vaisseau : UUID du vaisseau et position locale. */
	record Ship(UUID ship, BlockPos pos) implements CameraRef {
		public Ship {
			pos = pos.immutable();
		}
	}

	byte WORLD = 0;
	byte SHIP = 1;

	static void write(FriendlyByteBuf buf, CameraRef ref) {
		switch (ref) {
			case World world -> {
				buf.writeByte(WORLD);
				buf.writeResourceKey(world.dimension());
			}
			case Ship ship -> {
				buf.writeByte(SHIP);
				buf.writeUUID(ship.ship());
			}
		}
		buf.writeBlockPos(ref.pos());
	}

	static CameraRef read(FriendlyByteBuf buf) {
		int kind = buf.readUnsignedByte();
		return switch (kind) {
			case WORLD -> {
				ResourceKey<Level> dimension = buf.readResourceKey(Registries.DIMENSION);
				yield new World(dimension, buf.readBlockPos());
			}
			case SHIP -> {
				UUID ship = buf.readUUID();
				yield new Ship(ship, buf.readBlockPos());
			}
			default -> throw new DecoderException("Genre de caméra inconnu : " + kind);
		};
	}
}
