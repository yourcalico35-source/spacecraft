package com.spacecraft.ship.attach;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.math.ShipTransform;
import java.util.List;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Collisions des entités <em>non attachées</em> avec les blocs des vaisseaux (mixin M1, au retour de
 * {@code Entity#collide}) : le déplacement déjà résolu contre le monde est rogné contre chaque vaisseau proche, dans son
 * repère local, avec une boîte locale conservatrice ({@link ShipTransform#toLocalAabb} : exacte pour un vaisseau à plat
 * et tourné d'un quart de tour, plus large sinon — transitoire, les joueurs s'attachent).
 *
 * <p>Un appui par le dessus est signalé ({@link AttachmentHooks#contactListener}) : le joueur local s'attache alors au
 * vaisseau (côté client) ; côté serveur, l'écouteur des entités embarquées (P8, lot D) le reçoit.
 * Côté serveur, le rejeu anticheat vanilla d'un joueur ne collisionne qu'avec les vaisseaux au repos : le serveur voit un vaisseau
 * en mouvement en avance sur le client. Les coques en mouvement sont jugées à part, à la pose que voyait le client
 * ({@link HullGuard}, mixin C3i : rejeu de cette physique, poussée comprise, audit du 2026-12-05, 1.H2, sixième passage).
 */
public final class ShipEntityCollisions {
	/** Inclinaison maximale (cosinus, ~10°) d'un vaisseau sur lequel on monte une marche depuis le monde. */
	private static final double STEP_MAX_TILT_COS = Math.cos(Math.toRadians(10.0));

	/** Allers-retours entre les coques et le monde d'un déplacement dévié ({@link #keepOutOfWorld}). */
	private static final int MAX_DEFLECTIONS = 4;

	private ShipEntityCollisions() {
	}

	/** Déplacement {@code resolved} (déjà résolu contre le monde) rogné contre les vaisseaux. Appelé par M1. */
	public static Vec3 collide(Entity entity, Vec3 resolved) {
		AABB box = entity.getBoundingBox();
		return keepOutOfWorld(resolved, move -> collideWithShips(entity, box, move), move -> collideWithWorld(entity, box, move));
	}

	private static Vec3 collideWithShips(Entity entity, AABB box, Vec3 resolved) {
		ShipManager ships = ShipManager.get(entity.level());
		AABB swept = box.expandTowards(resolved).inflate(1.0E-7);
		if (!ships.anyIntersecting(swept)) {
			return resolved;
		}
		boolean serverPlayer = entity instanceof ServerPlayer;
		Vec3 movement = resolved;
		for (ShipEntity ship : ships.intersecting(swept)) {
			if (ship.isUnreadable() || serverPlayer && !isAtRest(ship)) {
				continue;
			}
			movement = collideWithShip(entity, ship, ship.getTransform(), box, movement);
		}
		return movement;
	}

	/**
	 * Comme {@link #collide(Entity, Vec3)}, pour la boîte {@code box} (celle de l'entité ailleurs que sur le serveur, client simulé),
	 * chaque vaisseau à la pose {@code poses.apply(ship)} (null : ignoré) : la physique d'un client à la pose qu'il voyait (client
	 * honnête simulé des GameTests). {@code includeMoving} : vaisseaux en mouvement compris ; sinon seuls ceux au repos. Phase large
	 * sur la boîte des blocs à cette pose ; parcourt tous les vaisseaux du niveau.
	 */
	public static Vec3 collide(Entity entity, AABB box, Vec3 resolved, Function<ShipEntity, @Nullable ShipTransform> poses, boolean includeMoving) {
		return keepOutOfWorld(resolved, move -> collideWithShips(entity, box, move, poses, includeMoving), move -> collideWithWorld(entity, box, move));
	}

	/**
	 * Déplacement rogné par les coques ({@code ships}) ; dévié par l'une d'elles, il est encore jugé contre les blocs du monde
	 * ({@code world}, docs/TRAVERSEE_DESIGN.md) : résolu contre le monde avant la coque, il en ressort tourné le long d'une coque penchée,
	 * vers un mur que rien n'avait vérifié. Monde et coques à tour de rôle, jusqu'à ce que l'un laisse passer ce que l'autre a permis.
	 *
	 * <p>À tour de rôle seulement, une entité au sol contre une coque en surplomb n'y arriverait pas : la coque la rabat vers le sol, qui la
	 * renvoie vers la coque, un peu moins à chaque fois. Chaque tour va donc droit au point qui touche les deux ({@link #edge}). Sans accord
	 * au bout de {@link #MAX_DEFLECTIONS} tours (coincée de tous côtés), l'entité reste sur place.
	 */
	static Vec3 keepOutOfWorld(Vec3 resolved, UnaryOperator<Vec3> ships, UnaryOperator<Vec3> world) {
		Vec3 allowed = resolved;
		for (int i = 0; i < MAX_DEFLECTIONS; i++) {
			Vec3 movement = ships.apply(allowed);
			if (movement.equals(allowed)) {
				return movement;
			}
			Vec3 byHull = movement.subtract(allowed);
			allowed = world.apply(movement);
			if (allowed.equals(movement)) {
				return movement;
			}
			Vec3 edge = edge(movement, allowed, byHull, allowed.subtract(movement));
			if (edge != null && edge.lengthSqr() <= resolved.lengthSqr()) {
				allowed = world.apply(edge);
			}
		}
		return Vec3.ZERO;
	}

	/**
	 * Dévié de {@code byHull} par une coque, puis de {@code byWorld} par un bloc du monde jusqu'en {@code inWorld} : le point le plus proche
	 * qui touche les deux faces à la fois ({@code onHull} est sur celle de la coque). Null si elles sont parallèles.
	 */
	private static @Nullable Vec3 edge(Vec3 onHull, Vec3 inWorld, Vec3 byHull, Vec3 byWorld) {
		Vec3 hull = byHull.normalize();
		Vec3 world = byWorld.normalize();
		double facing = hull.dot(world);
		double open = 1.0 - facing * facing;
		if (open < 1.0E-6) {
			return null;
		}
		// Le long de la face du monde, jusqu'à celle de la coque.
		return inWorld.add(hull.subtract(world.scale(facing)).scale(onHull.subtract(inWorld).dot(hull) / open));
	}

	private static Vec3 collideWithWorld(Entity entity, AABB box, Vec3 movement) {
		return Entity.collideBoundingBox(entity, movement, box, entity.level(), List.of());
	}

	private static Vec3 collideWithShips(Entity entity, AABB box, Vec3 resolved, Function<ShipEntity, @Nullable ShipTransform> poses,
		boolean includeMoving) {
		ShipManager ships = ShipManager.get(entity.level());
		AABB swept = box.expandTowards(resolved).inflate(1.0E-7);
		Vec3 movement = resolved;
		for (ShipEntity ship : List.copyOf(ships.ships())) {
			if (ship.isRemoved() || ship.isUnreadable() || !includeMoving && !isAtRest(ship)) {
				continue;
			}
			ShipTransform pose = poses.apply(ship);
			AABB local = AttachFrames.localBounds(ship);
			if (pose == null || local == null || !pose.toWorldAabb(local).intersects(swept)) {
				continue;
			}
			movement = collideWithShip(entity, ship, pose, box, movement);
		}
		return movement;
	}

	/** Vaisseau immobile : endormi, garé ou ancré (sa pose ne change pas d'un tick à l'autre). */
	public static boolean isAtRest(ShipEntity ship) {
		return ship.isAsleep() || ship.isParked() || ship.isAnchored();
	}

	/**
	 * Les blocs d'un vaisseau gênent-ils le joueur non attaché {@code player} dans une pose de taille {@code size}, à ses pieds
	 * (onzième passage, M-10.3 ; mixin C2b) ? Comme vanilla sous un plafond du monde : accroupi sous une coque basse, il ne se relève
	 * pas dans elle (descendu d'une monture accroupi, il le reste). Boîte orientée exacte, réduite du jeu
	 * ({@link AttachSettings#contactSlack} : un recouvrement laissé sous le jeu par une poussée ne fige pas la pose). Tous les
	 * vaisseaux dont la boîte du monde recoupe la sienne (comme l'écrasement), au repos comme en mouvement, des deux côtés
	 * (douzième passage, M-11.1 : refuser une pose plus haute ne fait jamais entrer dans une coque) : le client à la pose qu'il
	 * voit ; le serveur à la pose courante et, en mouvement, à celle où l'écrasement le juge ({@link HullGuard#blocksPose}). Avant, le serveur ne comptait que les vaisseaux au repos : relevé sous
	 * une coque basse en mouvement (Maj relâchée, coque qui part, descente de monture), il y était écrasé. Côté serveur, depuis le
	 * treizième passage (M-12.1), aussi les vaisseaux en mouvement dont la boîte courante a quitté la sienne mais que son client voit
	 * encore sur lui ({@link HullGuard#shipsAround}, la phase large de l'écrasement).
	 *
	 * <p>Debout, il flotte (vol, apesanteur) et n'est pas coincé : jamais, une coque qui le touche le pousse. Baissé devant la porte d'un
	 * vaisseau penché qui avance à peine, il ne se relevait plus et n'y entrait pas (P3_DESIGN §21).
	 */
	public static boolean poseBlocked(Player player, float width, float height) {
		return hullsBlock(player, width, height) && !(player.getPose() == Pose.STANDING && floats(player));
	}

	private static boolean hullsBlock(Player player, float width, float height) {
		AABB box = AttachFrames.box(width, height, player.position()).deflate(AttachSettings.contactSlack);
		ShipManager ships = ShipManager.get(player.level());
		if (ships.size() == 0) {
			return false;
		}
		if (player instanceof ServerPlayer server) {
			// Serveur (M-12.1, treizième passage) : la phase large de l'écrasement, coques en mouvement que le client voit encore sur
			// lui comprises ; mémoïsée pour le tick (la pose est essayée à chaque tick, plusieurs tailles).
			List<ShipEntity> around = HullGuard.shipsAround(server, box);
			for (int i = 0; i < around.size(); i++) {
				if (HullGuard.blocksPose(server, around.get(i), box)) {
					return true;
				}
			}
			return false;
		}
		if (!ships.anyIntersecting(box)) {
			return false;
		}
		for (ShipEntity ship : ships.intersecting(box)) {
			if (!ship.isUnreadable() && HullPath.overlaps(ship.getStorage(), ship.getTransform(), box, 0.0)) {
				return true;
			}
		}
		return false;
	}

	private static boolean floats(Player player) {
		if (player instanceof ServerPlayer server) {
			return HullGuard.floats(server);
		}
		Predicate<Player> client = AttachmentHooks.clientFloats;
		return client != null && client.test(player);
	}

	private static Vec3 collideWithShip(Entity entity, ShipEntity ship, ShipTransform pose, AABB box, Vec3 movement) {
		AABB localBox = pose.toLocalAabb(box);
		Vec3 localMove = pose.toLocalDir(movement);
		// Marche montée depuis le monde : joueur, vaisseau presque à plat, et place libre dans le monde à l'arrivée.
		boolean flat = pose.toWorldDir(new Vec3(0.0, 1.0, 0.0)).y >= STEP_MAX_TILT_COS;
		float step = entity instanceof Player && flat ? entity.maxUpStep() : 0.0F;
		ShipLocalCollider.Result result = ShipLocalCollider.collide(ship.getStorage(), localBox, localMove, step, entity.onGround());
		Vec3 world = pose.toWorldDir(result.movement());
		if (step > 0.0F && result.movement().y > Math.max(localMove.y, 0.0) + 1.0E-7
			&& !entity.level().noCollision(entity, box.move(world))) {
			// La marche mènerait dans un bloc du monde : sans montée.
			result = ShipLocalCollider.collide(ship.getStorage(), localBox, localMove, 0.0F, entity.onGround());
			world = pose.toWorldDir(result.movement());
		}
		if (result.y() && localMove.y < 0.0) {
			AttachmentHooks.ContactListener listener = AttachmentHooks.contactListener(entity);
			if (listener != null) {
				listener.onShipContact(entity, ship);
			}
		}
		return inWorld(pose, movement, localMove, result.movement());
	}

	/** Déplacement monde d'un pas voulu {@code movement} ({@code localMove} dans le repère du vaisseau), rogné par lui en {@code allowed}. */
	static Vec3 inWorld(ShipTransform pose, Vec3 movement, Vec3 localMove, Vec3 allowed) {
		if (allowed.equals(localMove)) {
			// Aucune collision : on rend le déplacement d'origine tel quel (pas d'arrondi des rotations).
			return movement;
		}
		Vec3 world = pose.toWorldDir(allowed);
		// Les composantes non rognées gardent leur valeur exacte : vanilla compare au bit près (collision verticale).
		return new Vec3(snap(world.x, movement.x), snap(world.y, movement.y), snap(world.z, movement.z));
	}

	private static double snap(double value, double original) {
		return Math.abs(value - original) < 1.0E-9 ? original : value;
	}
}
