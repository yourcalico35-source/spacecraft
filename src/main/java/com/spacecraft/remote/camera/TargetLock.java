package com.spacecraft.remote.camera;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.ship.ShipEntity;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Cible verrouillée par une caméra (REMOTE_CONTROL_DESIGN, D9, lot 6, étapes 4 et 5) : un vaisseau suivi ({@link Kind#SHIP}, par son
 * UUID) ou un point fixe ({@link Kind#POINT} : bloc du monde ou d'une base), dans une dimension. Copiée dans les commandes à distance
 * de la construction (le mode « cible » du pilote automatique la poursuit au lot 7) et notée sur la caméra.
 *
 * <p>Durée : {@value #DURATION_TICKS} ticks (60 s) depuis le verrouillage, prolongée par chaque balayage qui touche la cible
 * ({@link #refreshed}). Perdue ({@link #check}) quand elle a expiré (ou porte une durée impossible, plus longue que
 * {@value #DURATION_TICKS} ticks : NBT abîmé ou modifié, revue du lot 6, M-10), quand le vaisseau est retiré ou introuvable alors que
 * les entités de sa dernière position sont chargées, ou quand la cible est dans un autre niveau ou à plus de {@value #MAX_DISTANCE} m de
 * celui qui tient le verrou. Vaisseau dont la dernière position n'a pas ses entités chargées : en attente ({@link Status#PENDING},
 * revue du lot 6, M-11), ni valable ni perdu. Pour un vaisseau, {@code point} est sa
 * dernière position connue (centre de ses bornes monde). Pour un point fixe pris par un balayage, {@code block} est le bloc touché
 * (revue du lot 7 : le point est sur une face, partagée par deux blocs ; la grille visée est celle de ce bloc). Immuable ;
 * sauvegardée dans le NBT de son détenteur ({@link #CODEC}).
 */
public record TargetLock(Kind kind, Optional<UUID> ship, Vec3 point, ResourceKey<Level> dimension, long lockedAt, long expiresAt,
		Optional<BlockPos> block) {
	/** Durée d'un verrou sans nouveau balayage qui touche la cible (ticks) : 60 s. */
	public static final long DURATION_TICKS = 60L * 20L;
	/** Distance au-delà de laquelle le verrou est perdu (m). */
	public static final double MAX_DISTANCE = 2000.0;
	/** Écart (m) au point d'un verrou fixe sous lequel un balayage « touche » ce point (et le prolonge). */
	public static final double POINT_TOLERANCE = 2.0;

	public enum Kind implements StringRepresentable {
		SHIP("ship"),
		POINT("point");

		public static final Codec<Kind> CODEC = StringRepresentable.fromEnum(Kind::values);
		private final String name;

		Kind(String name) {
			this.name = name;
		}

		@Override
		public String getSerializedName() {
			return name;
		}
	}

	/** État d'un verrou relu par son détenteur. */
	public enum Status {
		VALID, EXPIRED, LOST, OTHER_LEVEL, TOO_FAR,
		/** Vaisseau hors des chunks chargés (entités de sa dernière position) : gardé, mais pas utilisable pour l'instant. */
		PENDING;

		public boolean valid() {
			return this == VALID;
		}

		/** Le détenteur garde-t-il le verrou (valable ou en attente) ? */
		public boolean kept() {
			return this == VALID || this == PENDING;
		}
	}

	public static final Codec<TargetLock> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		Kind.CODEC.fieldOf("kind").forGetter(TargetLock::kind),
		UUIDUtil.CODEC.optionalFieldOf("ship").forGetter(TargetLock::ship),
		Vec3.CODEC.fieldOf("point").forGetter(TargetLock::point),
		Level.RESOURCE_KEY_CODEC.fieldOf("dimension").forGetter(TargetLock::dimension),
		Codec.LONG.fieldOf("locked_at").forGetter(TargetLock::lockedAt),
		Codec.LONG.fieldOf("expires_at").forGetter(TargetLock::expiresAt),
		BlockPos.CODEC.optionalFieldOf("block").forGetter(TargetLock::block)
	).apply(instance, TargetLock::new));

	public TargetLock {
		// Un verrou de vaisseau sans vaisseau (NBT abîmé) devient un point fixe : rien ne casse au chargement.
		if (kind == Kind.SHIP && ship.isEmpty()) {
			kind = Kind.POINT;
		}
		if (kind == Kind.POINT) {
			ship = Optional.empty();
		} else {
			block = Optional.empty();
		}
	}

	/** Sans bloc touché (vaisseau, point fixe donné par ses coordonnées). */
	public TargetLock(Kind kind, Optional<UUID> ship, Vec3 point, ResourceKey<Level> dimension, long lockedAt, long expiresAt) {
		this(kind, ship, point, dimension, lockedAt, expiresAt, Optional.empty());
	}

	/** Verrou sur le vaisseau {@code ship} (centre de ses bornes en {@code point}), pris au tick {@code gameTime}. */
	public static TargetLock ship(UUID ship, Vec3 point, ResourceKey<Level> dimension, long gameTime) {
		return new TargetLock(Kind.SHIP, Optional.of(ship), point, dimension, gameTime, gameTime + DURATION_TICKS);
	}

	/** Verrou sur le point fixe {@code point} (bloc du monde ou d'une base), pris au tick {@code gameTime}. */
	public static TargetLock point(Vec3 point, ResourceKey<Level> dimension, long gameTime) {
		return point(point, null, dimension, gameTime);
	}

	/** Verrou sur le point fixe {@code point}, sur une face du bloc touché {@code block} (null : inconnu), pris au tick {@code gameTime}. */
	public static TargetLock point(Vec3 point, @Nullable BlockPos block, ResourceKey<Level> dimension, long gameTime) {
		return new TargetLock(Kind.POINT, Optional.empty(), point, dimension, gameTime, gameTime + DURATION_TICKS, Optional.ofNullable(block));
	}

	/**
	 * Prolongé au tick {@code gameTime} par un balayage qui l'a touché ; {@code seen} : position relevée (vaisseau). {@code lockedAt} devient
	 * ce tick (dernière confirmation) : la durée restante ne dépasse jamais {@value #DURATION_TICKS} ticks.
	 */
	public TargetLock refreshed(long gameTime, Vec3 seen) {
		return new TargetLock(kind, ship, kind == Kind.SHIP ? seen : point, dimension, Math.max(lockedAt, gameTime),
			Math.max(expiresAt, gameTime + DURATION_TICKS), block);
	}

	/** Même cible (même vaisseau, ou même point à {@value #POINT_TOLERANCE} m près) ? */
	public boolean sameTarget(TargetLock other) {
		if (kind != other.kind || !dimension.equals(other.dimension)) {
			return false;
		}
		return kind == Kind.SHIP ? ship.equals(other.ship) : point.distanceToSqr(other.point) <= POINT_TOLERANCE * POINT_TOLERANCE;
	}

	/**
	 * Expiré au tick {@code gameTime} : échéance passée, durée impossible ({@code expiresAt − lockedAt} au-delà de
	 * {@value #DURATION_TICKS} ticks : NBT abîmé ou modifié ; revue du lot 6, M-10), ou verrou daté du futur ({@code lockedAt} après
	 * {@code gameTime} : NBT modifié, horloge remise en arrière ; revue du lot 6B, M-d).
	 */
	public boolean expiredAt(long gameTime) {
		return gameTime >= expiresAt || expiresAt - lockedAt > DURATION_TICKS || lockedAt > gameTime;
	}

	/** Ticks restants avant l'expiration (0 : expiré). */
	public long ticksLeft(long gameTime) {
		return Math.max(0L, expiresAt - gameTime);
	}

	/** Vaisseau suivi, chargé dans {@code level} et pas retiré, ou null (point fixe, vaisseau absent ou dans un autre niveau). */
	public @Nullable ShipEntity resolveShip(ServerLevel level) {
		if (kind != Kind.SHIP || !level.dimension().equals(dimension)) {
			return null;
		}
		return level.getEntity(ship.orElseThrow()) instanceof ShipEntity found && !found.isRemoved() ? found : null;
	}

	/** Le vaisseau suivi est-il chargé dans un autre niveau du serveur que {@code level} ? */
	private boolean inOtherLevel(ServerLevel level) {
		UUID id = ship.orElseThrow();
		for (ServerLevel other : level.getServer().getAllLevels()) {
			if (other != level && other.getEntity(id) instanceof ShipEntity found && !found.isRemoved()) {
				return true;
			}
		}
		return false;
	}

	/** Position de la cible : centre des bornes monde du vaisseau suivi s'il est chargé, sinon {@code point}. */
	public Vec3 position(@Nullable ShipEntity resolved) {
		return resolved != null ? resolved.getWorldBounds().getCenter() : point;
	}

	/**
	 * Le verrou vaut-il encore pour un détenteur en {@code holder} du niveau {@code level}, au tick {@code gameTime} ? Pas expiré, même
	 * niveau, vaisseau chargé (non retiré) et cible à {@value #MAX_DISTANCE} m au plus.
	 */
	public Status check(ServerLevel level, Vec3 holder, long gameTime) {
		if (expiredAt(gameTime)) {
			return Status.EXPIRED;
		}
		if (!level.dimension().equals(dimension)) {
			return Status.OTHER_LEVEL;
		}
		Vec3 target = point;
		boolean pending = false;
		if (kind == Kind.SHIP) {
			ShipEntity found = resolveShip(level);
			if (found != null) {
				target = found.getWorldBounds().getCenter();
			} else if (level.areEntitiesLoaded(ChunkPos.pack(BlockPos.containing(point)))) {
				// Parti dans un autre niveau (passage vers l'espace ou retour) : « autre niveau », pas « disparu » (revue du lot 7).
				return inOtherLevel(level) ? Status.OTHER_LEVEL : Status.LOST;
			} else {
				pending = true;
			}
		}
		if (target.distanceToSqr(holder) > MAX_DISTANCE * MAX_DISTANCE) {
			return Status.TOO_FAR;
		}
		return pending ? Status.PENDING : Status.VALID;
	}
}
