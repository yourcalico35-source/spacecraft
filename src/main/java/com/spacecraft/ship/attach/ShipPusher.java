package com.spacecraft.ship.attach;

import com.spacecraft.projectile.ShipProjectiles;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.math.ShipTransform;
import java.util.List;
import java.util.function.Function;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Poussée des entités non attachées par un vaisseau qui bouge : vecteur de translation minimal dans le repère local
 * ({@link ShipLocalCollider#minimumTranslation}, le haut préféré), appliqué dans le monde, et vitesse portée au moins à
 * celle du point du vaisseau selon la direction de poussée (l'entité suit la coque sans être accélérée à chaque tick).
 *
 * <p>Serveur : toutes les entités sauf joueurs, vaisseaux, passagers, entités attachées, {@code noPhysics} et projectiles que la
 * passerelle a balayés à ce tick ou au précédent (leur lancer de rayon voit les coques, {@link ShipProjectiles#sweptInFlight} :
 * poussés avant que leur point n'atteigne la coque, ils ne la toucheraient jamais ; ceux d'autres mods restent poussés) ; une
 * monture qui porte
 * un joueur sort par la règle de l'écrasement (neuvième passage, I-D : {@link #exit}, mémoire chez son cavalier), sinon elle reste et
 * son cavalier suffoque ({@link HullGuard#crushTick}). Client :
 * le joueur local non attaché (sa position est faite par le client), par la sortie libre dans le monde ({@link #exit}), que le
 * serveur rejoue à la pose qu'il voyait ({@link HullGuard}).
 */
public final class ShipPusher {
	/** Poussée maximale par tick (blocs) : au-delà, l'entité est laissée telle quelle (prise dans la masse). */
	public static final double MAX_PUSH = 2.0;

	private ShipPusher() {
	}

	/** Serveur, après le mouvement d'un vaisseau : pousse les entités qu'il chevauche. */
	public static void pushEntities(ShipEntity ship) {
		AABB area = ship.getWorldBounds().inflate(0.5);
		List<Entity> entities = ship.level().getEntities(ship, area, entity -> !(entity instanceof ShipEntity) && !(entity instanceof Player)
			&& !entity.noPhysics && !entity.isPassenger() && !entity.isSpectator() && !ShipAttachable.isAttached(entity)
			&& !ShipProjectiles.sweptInFlight(entity));
		for (Entity entity : entities) {
			if (entity.hasPassenger(passenger -> passenger instanceof Player)) {
				pushMount(ship, entity);
			} else if (push(ship, entity) != null && entity instanceof LivingEntity) {
				entity.hurtMarked = true;
			}
		}
	}

	/**
	 * Monture d'un joueur (neuvième passage, I-D) : sortie selon le mouvement du vaisseau depuis le tick précédent, sans traverser la
	 * coque ({@link HullPath#crossesHull}), mémoire de l'écrasement gardée chez le premier cavalier joueur ; sans sortie, elle reste.
	 */
	private static void pushMount(ShipEntity ship, Entity mount) {
		ServerPlayer player = null;
		for (Entity passenger : mount.getPassengers()) {
			if (passenger instanceof ServerPlayer rider) {
				player = rider;
				break;
			}
		}
		if (player == null) {
			return;
		}
		ShipTransform pose = ship.getTransform();
		ShipTransform previous = CarrySweep.poseAt(ship, ship.level().getGameTime() - 1.0, ship.level().getGameTime());
		HullPath.Crush memory = HullGuard.mountCrush(player, ship);
		HullPath.Exit exit = exit(mount, ship, pose, previous, ShipEntity::getTransform, memory);
		HullGuard.rememberMountCrush(player, ship, memory);
		if (exit != null) {
			apply(mount, ship, pose, exit);
			mount.hurtMarked = true;
		}
	}

	/**
	 * Sort l'entité des blocs du vaisseau s'ils la chevauchent. Renvoie la poussée locale appliquée (null si rien n'a
	 * été fait).
	 */
	public static @Nullable Vec3 push(ShipEntity ship, Entity entity) {
		Vec3 local = translation(ship, entity);
		if (local == null) {
			return null;
		}
		ShipTransform pose = ship.getTransform();
		carry(entity, ship, pose, pose.toWorldDir(local));
		return local;
	}

	/** Poussée locale qui sortirait l'entité des blocs du vaisseau, ou null s'il n'y a rien à faire (ou trop à faire). */
	public static @Nullable Vec3 translation(ShipEntity ship, Entity entity) {
		return translation(ship, ship.getTransform(), entity.getBoundingBox());
	}

	/**
	 * Comme {@link #translation(ShipEntity, Entity)}, pour la boîte monde {@code box} et le vaisseau à la pose {@code pose} (celle que
	 * voyait un client).
	 */
	public static @Nullable Vec3 translation(ShipEntity ship, ShipTransform pose, AABB box) {
		Vec3 local = ShipLocalCollider.minimumTranslation(ship.getStorage(), pose.toLocalAabb(box), MAX_PUSH);
		return local == null || local.lengthSqr() == 0.0 ? null : local;
	}

	/**
	 * Sortie de l'entité hors des blocs du vaisseau à la pose {@code pose}, libre dans le monde et hors des autres vaisseaux (à la pose
	 * {@code poseOf}, {@link HullPath#obstacles}, contexte de collision de l'entité), sans traverser la coque selon son mouvement depuis
	 * la pose {@code previous} et la mémoire de l'écrasement {@code memory} ({@link HullPath#crossesHull}, huitième et neuvième
	 * passages : écrasé, le joueur reste) : la même que {@link #translation} quand celle-ci est libre. Null s'il n'y a rien à faire, ou
	 * aucune sortie valide en {@link #MAX_PUSH} blocs. La mémoire est effacée quand la boîte est libre ou sortie, gardée (classée)
	 * quand elle reste. Physique du joueur local non attaché, d'une monture de joueur, et leur rejeu par le serveur ({@link HullGuard}).
	 */
	public static HullPath.@Nullable Exit exit(Entity entity, ShipEntity ship, ShipTransform pose, ShipTransform previous,
		Function<ShipEntity, @Nullable ShipTransform> poseOf, HullPath.Crush memory) {
		return exit(entity, entity.getBoundingBox(), ship, pose, previous, poseOf, memory);
	}

	/** Comme {@link #exit(Entity, ShipEntity, ShipTransform, ShipTransform, Function, HullPath.Crush)}, pour la boîte monde {@code box}. */
	public static HullPath.@Nullable Exit exit(Entity entity, AABB box, ShipEntity ship, ShipTransform pose, ShipTransform previous,
		Function<ShipEntity, @Nullable ShipTransform> poseOf, HullPath.Crush memory) {
		// Arrivée jugée depuis la boîte du contrôle précédent à la pose précédente (dixième passage) : la coque, ou une autre qui a poussé
		// la boîte, a amené le recouvrement ; inconnue, la boîte de maintenant.
		HullPath.Exit exit = HullPath.exit(ship.getStorage(), pose, box, MAX_PUSH, HullPath.obstacles(entity.level(), entity, ship, poseOf),
			previous, memory.lastBox, memory);
		if (exit != null) {
			memory.reset();
		}
		memory.lastBox = exit != null && !exit.isNone() ? box.move(exit.world()) : box;
		return exit == null || exit.isNone() ? null : exit;
	}

	/** Applique la sortie {@code exit} (vaisseau à la pose {@code pose}) : position, et vitesse portée comme {@link #push}. */
	public static void apply(Entity entity, ShipEntity ship, ShipTransform pose, HullPath.Exit exit) {
		carry(entity, ship, pose, exit.world());
	}

	/** Déplace l'entité de {@code world} et porte sa vitesse au moins à celle du point du vaisseau selon cette direction. */
	private static void carry(Entity entity, ShipEntity ship, ShipTransform pose, Vec3 world) {
		entity.setPos(entity.getX() + world.x, entity.getY() + world.y, entity.getZ() + world.z);
		Vec3 normal = world.normalize();
		Vec3 pointVelocity = AttachFrames.pointVelocityPerTick(ship, pose, entity.position());
		double missing = pointVelocity.dot(normal) - entity.getDeltaMovement().dot(normal);
		if (missing > 0.0) {
			entity.setDeltaMovement(entity.getDeltaMovement().add(normal.scale(missing)));
		}
	}
}
