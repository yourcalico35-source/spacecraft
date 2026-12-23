package com.spacecraft.ship.dock;

import com.mojang.datafixers.util.Either;
import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

/**
 * Autre extrémité d'un lien d'amarrage (P8_DESIGN §5.2) : un vaisseau ({@link ShipEndpoint}, par UUID) ou un connecteur
 * du monde ({@link WorldEndpoint}, dimension et position monde). Codec : {@code {ship: UUID}} ou
 * {@code {dimension: …, pos: […]}}.
 */
public sealed interface Endpoint permits Endpoint.ShipEndpoint, Endpoint.WorldEndpoint {
	/*
	 * Codecs des deux formes déclarés ici, avant {@link #CODEC} (P9, lot 1) : l'interface a une méthode par défaut, donc
	 * initialiser d'abord un des records initialise l'interface pendant l'initialisation de ce record ; un {@code CODEC}
	 * qui lirait le champ du record en cours d'initialisation y verrait null (défaut latent révélé par les articulations).
	 */
	Codec<ShipEndpoint> SHIP_CODEC = RecordCodecBuilder.create(instance -> instance.group(
		UUIDUtil.CODEC.fieldOf("ship").forGetter(ShipEndpoint::ship)
	).apply(instance, ShipEndpoint::new));

	Codec<WorldEndpoint> WORLD_CODEC = RecordCodecBuilder.create(instance -> instance.group(
		ResourceKey.codec(Registries.DIMENSION).fieldOf("dimension").forGetter(WorldEndpoint::dimension),
		BlockPos.CODEC.fieldOf("pos").forGetter(WorldEndpoint::pos)
	).apply(instance, WorldEndpoint::new));

	/** Vaisseau, par UUID (identité persistante, la même après un transit orbital). */
	record ShipEndpoint(UUID ship) implements Endpoint {
		public static final Codec<ShipEndpoint> CODEC = SHIP_CODEC;
	}

	/** Connecteur du monde : dimension et position monde du bloc. */
	record WorldEndpoint(ResourceKey<Level> dimension, BlockPos pos) implements Endpoint {
		public static final Codec<WorldEndpoint> CODEC = WORLD_CODEC;

		public WorldEndpoint {
			pos = pos.immutable();
		}
	}

	Codec<Endpoint> CODEC = Codec.either(SHIP_CODEC, WORLD_CODEC).xmap(
		either -> either.map(ship -> (Endpoint) ship, world -> world),
		endpoint -> switch (endpoint) {
			case ShipEndpoint ship -> Either.left(ship);
			case WorldEndpoint world -> Either.right(world);
		});

	/** UUID du vaisseau, ou null pour un connecteur du monde. */
	default @Nullable UUID shipOrNull() {
		return this instanceof ShipEndpoint ship ? ship.ship() : null;
	}
}
