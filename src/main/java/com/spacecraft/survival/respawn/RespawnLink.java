package com.spacecraft.survival.respawn;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.Level;

/**
 * Lien de réapparition d'un joueur vers une station de soin (salle médicale, kit de survie), attachement persistant
 * copié à la mort (P5_DESIGN §8.3).
 *
 * @param kind       station du monde ou à bord d'un vaisseau
 * @param dimension  dimension de la station (monde) ou du vaisseau au moment du lien
 * @param stationPos position de la station : monde, ou locale au vaisseau
 * @param arrival    case d'arrivée (pieds) dans le même repère : on ne peut pas relire la station d'un vaisseau déchargé
 * @param yaw        lacet (repère de la station) du joueur qui réapparaît : il regarde la station
 * @param ship       vaisseau porteur (UUID), pour un lien {@link Kind#SHIP}
 * @param lastConfig dernière configuration de réapparition vanilla posée par nous : si celle du joueur en diffère (lit,
 *                   ancre, commande), le dernier choix l'emporte et le lien est périmé
 * @param station    identifiant du bloc de la station ({@code SEBlockEntity#blockId}), qui la suit d'une base à un vaisseau et
 *                   retour ({@link StationMoves}) ; 0 : lien d'avant la 0.3.0, complété à la mort suivante
 */
public record RespawnLink(Kind kind, ResourceKey<Level> dimension, BlockPos stationPos, BlockPos arrival, float yaw, Optional<UUID> ship,
	Optional<GlobalPos> lastConfig, long station) {
	public static final Codec<RespawnLink> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		Kind.CODEC.fieldOf("kind").forGetter(RespawnLink::kind),
		Level.RESOURCE_KEY_CODEC.fieldOf("dimension").forGetter(RespawnLink::dimension),
		BlockPos.CODEC.fieldOf("station").forGetter(RespawnLink::stationPos),
		BlockPos.CODEC.fieldOf("arrival").forGetter(RespawnLink::arrival),
		Codec.FLOAT.optionalFieldOf("yaw", 0.0F).forGetter(RespawnLink::yaw),
		UUIDUtil.CODEC.optionalFieldOf("ship").forGetter(RespawnLink::ship),
		GlobalPos.CODEC.optionalFieldOf("last_config").forGetter(RespawnLink::lastConfig),
		Codec.LONG.optionalFieldOf("block_id", 0L).forGetter(RespawnLink::station)
	).apply(instance, RespawnLink::new));

	public RespawnLink withLastConfig(GlobalPos config) {
		return new RespawnLink(kind, dimension, stationPos, arrival, yaw, ship, Optional.of(config), station);
	}

	/** Même station, à la même place de sa grille : dimension, case d'arrivée, lacet et identifiant du moment. */
	RespawnLink refreshed(ResourceKey<Level> dimension, BlockPos arrival, float yaw, long station) {
		return new RespawnLink(kind, dimension, stationPos, arrival, yaw, ship, lastConfig, station);
	}

	/** Même station, passée en {@code place} ({@code dimension} : celle du monde ou du vaisseau). */
	RespawnLink movedTo(StationMoves.Place place, ResourceKey<Level> dimension, BlockPos arrival, float yaw) {
		return new RespawnLink(place.ship().isPresent() ? Kind.SHIP : Kind.WORLD, dimension, place.pos(), arrival, yaw, place.ship(), lastConfig, station);
	}

	public enum Kind implements StringRepresentable {
		WORLD,
		SHIP;

		public static final Codec<Kind> CODEC = StringRepresentable.fromEnum(Kind::values);

		@Override
		public String getSerializedName() {
			return name().toLowerCase(Locale.ROOT);
		}
	}
}
