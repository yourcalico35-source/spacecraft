package com.spacecraft.gps;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Entrée du registre GPS : un émetteur (P6B_DESIGN §7.3). Clé : position monde et dimension pour un émetteur du monde ;
 * UUID du vaisseau et position locale à bord ({@link #key()}). Son état (libellé, portée, actif, position monde) est le
 * dernier connu : il survit au déchargement, ce qui permet de retrouver sa base de loin.
 *
 * @param ship     vaisseau porteur, absent pour un émetteur du monde
 * @param pos      position monde (monde) ou locale (à bord) du bloc
 * @param label    nom choisi (émetteur du monde) ou nom du vaisseau (à bord) ; vide : libellé par défaut, traduit par le
 *                 client (« Station », « Vaisseau abcd »)
 * @param position dernière position monde du centre du bloc
 * @param updated  tick de la dernière mise à jour par l'émetteur chargé
 */
public record GpsEntry(Optional<UUID> ship, ResourceKey<Level> dimension, BlockPos pos, TransmitterKind kind, String label, int range,
	boolean active, Vec3 position, long updated) {
	public static final Codec<GpsEntry> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		UUIDUtil.CODEC.optionalFieldOf("ship").forGetter(GpsEntry::ship),
		Level.RESOURCE_KEY_CODEC.fieldOf("dimension").forGetter(GpsEntry::dimension),
		BlockPos.CODEC.fieldOf("pos").forGetter(GpsEntry::pos),
		Codec.STRING.xmap(name -> TransmitterKind.valueOf(name), TransmitterKind::name).fieldOf("kind").forGetter(GpsEntry::kind),
		Codec.STRING.fieldOf("label").forGetter(GpsEntry::label),
		Codec.INT.fieldOf("range").forGetter(GpsEntry::range),
		Codec.BOOL.fieldOf("active").forGetter(GpsEntry::active),
		Vec3.CODEC.fieldOf("position").forGetter(GpsEntry::position),
		Codec.LONG.fieldOf("updated").forGetter(GpsEntry::updated)
	).apply(instance, GpsEntry::new));

	/** Clé d'un émetteur : (vaisseau, position locale) à bord, (dimension, position monde) dans le monde. */
	public record Key(@Nullable UUID ship, @Nullable ResourceKey<Level> dimension, BlockPos pos) {
		public static Key world(ResourceKey<Level> dimension, BlockPos pos) {
			return new Key(null, dimension, pos.immutable());
		}

		public static Key onShip(UUID ship, BlockPos local) {
			return new Key(ship, null, local.immutable());
		}

		/** Identifiant stable sur 64 bits (marqueurs côté client). */
		public long networkId() {
			long hash = pos.asLong() * 0x9E3779B97F4A7C15L;
			if (ship != null) {
				hash ^= ship.getMostSignificantBits() * 31 + ship.getLeastSignificantBits();
			} else if (dimension != null) {
				hash ^= dimension.identifier().hashCode() * 0xC2B2AE3D27D4EB4FL;
			}
			return hash;
		}
	}

	public Key key() {
		return ship.map(uuid -> Key.onShip(uuid, pos)).orElseGet(() -> Key.world(dimension, pos));
	}

	public boolean onShip() {
		return ship.isPresent();
	}

	/** Mêmes champs visibles, à un bloc près pour la position (évite d'écrire le registre pour une dérive minime). */
	public boolean sameAs(GpsEntry other) {
		return kind == other.kind && label.equals(other.label) && range == other.range && active == other.active
			&& dimension == other.dimension && position.distanceToSqr(other.position) <= 1.0;
	}
}
