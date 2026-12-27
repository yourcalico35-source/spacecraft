package com.spacecraft.ship.attach;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.joint.JointSweep;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Déplacement d'un joueur attaché dans le repère du monde (audit du 2026-12-05, 1.H2, troisième et quatrième passages) : chaque
 * placement de fin de tick, revendication et détachement le déplace d'un point du monde à un autre, porté par le vaisseau. Sans
 * contrôle, un vaisseau qui s'arrête contre le mur d'une base (ou passe sous un surplomb) faisait traverser le mur au joueur qu'il
 * porte.
 *
 * <p>Balayage ({@link #firstContact}) : la boîte vanilla du joueur, du placement précédent au nouveau, en ligne droite, contre
 * les blocs du monde (contexte d'entité du joueur, comme vanilla) et les blocs des autres vaisseaux (chacun dans son repère, de
 * sa pose au placement précédent à sa pose courante) ; le vaisseau porteur est exclu. Sémantique de
 * {@code isEntityCollidingWithAnythingNew} ({@link SweptContact} ; {@link SweptObb} dans le repère d'un autre vaisseau, exact
 * quelle que soit sa rotation) : ce que la boîte de départ recoupe déjà ne l'arrête pas. Jeu
 * {@link AttachSettings#contactSlack} : la pose que reçoit le client (rotation en flottants) diffère de quelques millionièmes de
 * bloc de celle du serveur ; un joueur qui s'appuie contre le terrain n'est pas raclé pour autant.
 *
 * <p>Toute la distance est balayée, en tronçons de {@link #SEGMENT} blocs (la boîte balayée d'un tronçon reste petite : le coût
 * suit la longueur), jusqu'au plafond {@link #MAX_SWEEP} ; au-delà, le chemin compte comme bloqué au départ et l'appelant se
 * replie (pose courante, revendication refusée). Seule une téléportation du vaisseau porteur signalée par le serveur
 * ({@link ShipEntity#markTeleported} : sortie de la Terre, {@link ShipEntity#teleportPose}, {@code /tp} d'un opérateur) réduit le
 * jugement à la boîte d'arrivée ; jamais celui d'une restauration ({@link #restorable}). Contre un autre vaisseau qui tourne, sa pose est
 * interpolée par sous-pas d'au plus {@link #MAX_TURN} radian : la boîte balayée dans son repère n'est élargie que de cette
 * rotation, et la corde suit l'arc. Sa pose de départ vient de son historique, remontée avec sa vitesse s'il est trop court
 * (vaisseau scindé ou chargé depuis) : il ne paraît pas immobile.
 *
 * <p>Détours ({@link #clear}) : un chemin court (au plus {@link #DETOUR_LIMIT} blocs) bloqué en ligne droite est encore libre s'il
 * l'est en deux jambes, verticale puis horizontale ou l'inverse : la physique vanilla résout l'axe vertical à part (montée de
 * marche, saut par-dessus un rebord), et la ligne droite couperait le coin d'un bloc que le joueur a contourné.
 *
 * <p>Membres du groupe du vaisseau porteur (têtes de piston, de rotor) : une articulation s'arrête devant un joueur attaché
 * avec une pénétration tolérée ({@link JointSweep#TOLERANCE}) ; le balayage leur laisse {@link #GROUP_SLACK}, sans quoi le
 * joueur serait raclé par la tête qui vient de s'arrêter devant lui.
 *
 * <p>Sortie ({@link #settle}) : un joueur détaché reprend la physique vanilla, qui laisse traverser un bloc que la boîte recoupe
 * déjà (celle des vaisseaux au repos suit la même règle) ; une boîte posée dans ces jeux, contre un bloc du monde ou d'un
 * vaisseau, porteur compris, en est donc d'abord sortie (au plus {@link #SETTLE_LIMIT}).
 *
 * <p>Restauration ({@link #restorable}) : une place à bord rendue par le serveur (reconnexion, transition orbitale) doit être
 * joignable depuis un point sûr du vaisseau.
 *
 * <p>Sortie de poste ({@link #exitPlace}) : une place de sortie doit être libre dans le monde et hors des blocs des autres
 * vaisseaux pour le joueur debout, et joignable depuis le poste ; rien n'est balayé quand rien n'entoure le trajet.
 *
 * <p>Coût : rien si le déplacement est nul (vaisseau immobile) ; sinon, par tronçon, une collecte vanilla des formes de sa boîte
 * balayée, et les vaisseaux dont la boîte englobante (de leur pose de départ à leur pose courante) recoupe le chemin. Les longs balayages (revendication, détachement) sont
 * pris dans un seau par joueur ({@code ServerShipAttachments}) ; {@link #sweptBlocks} les compte.
 */
public final class CarrySweep {
	/** Longueur (blocs) d'un tronçon de balayage. */
	static final double SEGMENT = 4.0;
	/**
	 * Plafond (blocs) d'un balayage : au-delà, sauf téléportation signalée, rien n'est balayé et le chemin est bloqué au départ.
	 * Aucun mouvement honnête n'en approche : 36 ticks de retard au plus, à 5 blocs par tick.
	 */
	public static final double MAX_SWEEP = 256.0;
	/** Rotation (radians) d'un autre vaisseau par sous-pas du balayage dans son repère. */
	static final double MAX_TURN = 0.1;
	/** Sous-pas au plus dans le repère d'un autre vaisseau, sur une jambe. */
	static final int MAX_STEPS = 128;
	/** Chemin (blocs) jusqu'auquel les détours en deux jambes sont essayés après la ligne droite. */
	public static final double DETOUR_LIMIT = 4.0;
	/** Malus (blocs) d'une place qui recoupe la coque du vaisseau quitté ({@link #boxAround}). */
	private static final double HULL_MALUS = 2.0;
	/** Rotation (radians) du vaisseau porteur par sous-pas du balayage du corps d'un joueur porté ({@link #bodyCarried}). */
	private static final double BODY_TURN = 0.0125;
	/** Chunks qu'une restauration à bord peut charger sur le champ ({@link #restorable}). */
	static final int MAX_LOADED_CHUNKS = 16;
	/** Jeu (blocs) contre les membres du groupe du vaisseau porteur : deux fois la pénétration tolérée d'une articulation. */
	static final double GROUP_SLACK = 2.0 * JointSweep.TOLERANCE;
	/** Recouvrement en deçà duquel deux boîtes se touchent sans se recouper, comme chez vanilla ({@code Shapes.collide}). */
	static final double EPSILON = 1.0E-7;
	/** Recouvrement maximal (blocs) dont {@link #settle} sort une boîte ; au-delà (bloc posé sur le joueur), rien, comme vanilla. */
	static final double SETTLE_LIMIT = 2.0 * GROUP_SLACK;

	/**
	 * Retard (ticks) au plus des poses des autres vaisseaux : un chemin qui part d'un {@code poseTick} plus ancien les prend à
	 * {@code maintenant − MAX_SHIP_LAG}, plus près de leur pose courante. Égal au plus grand retard de pose permis à un client
	 * ({@code ServerShipAttachments#maxPoseLag} : 6 + 20 de latence plafonnée + 10 de marge ; contre-revue du cinquième passage,
	 * M4) : les revendications et détachements ne sont jamais tronqués ; seul un placement après une longue pause l'est. Borne la
	 * portée de leur mouvement, donc la zone de la requête dans l'index spatial ({@link ShipManager#collectNear}).
	 */
	public static final int MAX_SHIP_LAG = 36;

	/** Longueur balayée (blocs) depuis le démarrage, tronçons et détours compris (tests de coût, débogage). */
	private static double sweptBlocks;
	/** Autres vaisseaux examinés par la phase large des balayages depuis le démarrage (tests de coût, débogage). */
	private static long examinedShips;

	private CarrySweep() {
	}

	/** Verdict de {@link #restorable}. */
	public enum Restore {
		/** Place joignable depuis le vaisseau : l'attache peut se faire. */
		SAFE,
		/** Hors des limites du vaisseau, sans appui dessous, ou derrière un obstacle : pas d'attache. */
		UNSAFE,
		/** Blocs du monde pas encore chargés autour de la place : attendre. */
		NOT_LOADED
	}

	/** Longueur balayée (blocs) depuis le démarrage du serveur, tronçons et détours compris. */
	public static double sweptBlocks() {
		return sweptBlocks;
	}

	/** Autres vaisseaux examinés par la phase large des balayages depuis le démarrage du serveur. */
	public static long examinedShips() {
		return examinedShips;
	}

	/**
	 * Fraction du déplacement de pieds monde {@code from} → {@code to} où la boîte du joueur fait son premier nouveau contact, dans
	 * {@code [0, 1]}, ou {@link SweptContact#NONE}. {@code fromTick} : tick serveur (fractionnaire) du point {@code from}, pour la
	 * pose des autres vaisseaux à ce moment-là (leur mouvement relatif compte, pas le leur dans le monde).
	 */
	public static double firstContact(ServerPlayer player, @Nullable ShipEntity carrier, Vec3 from, Vec3 to, double fromTick) {
		return firstContact(player, carrier, from, to, fromTick, false);
	}

	/**
	 * Comme {@link #firstContact(ServerPlayer, ShipEntity, Vec3, Vec3, double)} ; {@code teleported} : le porteur a été téléporté par
	 * le serveur ({@link ShipEntity#markTeleported}) depuis le point {@code from} (compteur relevé au placement précédent) : seule la
	 * boîte d'arrivée est jugée.
	 */
	public static double firstContact(ServerPlayer player, @Nullable ShipEntity carrier, Vec3 from, Vec3 to, double fromTick, boolean teleported) {
		return sweep(player.level(), player, carrier, from, to, fromTick, AttachSettings.contactSlack, teleported);
	}

	/**
	 * Chemin libre de {@code from} à {@code to} : en ligne droite ({@link #firstContact}) ou, au plus {@link #DETOUR_LIMIT} blocs (hors
	 * téléportation), en deux jambes, verticale puis horizontale ou l'inverse, les autres vaisseaux au prorata du chemin. Chaque
	 * détour est un chemin continu de la boîte : il ne traverse pas plus une paroi que la ligne droite.
	 */
	public static boolean clear(ServerPlayer player, @Nullable ShipEntity carrier, Vec3 from, Vec3 to, double fromTick) {
		return firstContact(player, carrier, from, to, fromTick) > 1.0 || detour(player, carrier, from, to, fromTick, false);
	}

	/** Détour de {@link #clear} seul, pour un chemin déjà bloqué en ligne droite ; aucun après une téléportation du porteur. */
	public static boolean detour(ServerPlayer player, @Nullable ShipEntity carrier, Vec3 from, Vec3 to, double fromTick, boolean teleported) {
		Vec3 delta = to.subtract(from);
		if (delta.lengthSqr() > DETOUR_LIMIT * DETOUR_LIMIT || teleported) {
			return false;
		}
		Vec3 vertical = new Vec3(0.0, delta.y, 0.0);
		Vec3 horizontal = new Vec3(delta.x, 0.0, delta.z);
		return detourClear(player, carrier, from, vertical, horizontal, fromTick) || detourClear(player, carrier, from, horizontal, vertical, fromTick);
	}

	/** Les deux jambes {@code first} puis {@code second}, non nulles, sont-elles libres ? */
	static boolean detourClear(ServerPlayer player, @Nullable ShipEntity carrier, Vec3 from, Vec3 first, Vec3 second, double fromTick) {
		if (first.lengthSqr() == 0.0 || second.lengthSqr() == 0.0) {
			// Une seule jambe : c'est la ligne droite, déjà bloquée.
			return false;
		}
		double split = first.length() / (first.length() + second.length());
		Path path = new Path(player.level(), player, carrier, from, fromTick, AttachSettings.contactSlack);
		return path.leg(from, first, 0.0, split) > 1.0 && path.leg(from.add(first), second, split, 1.0) > 1.0;
	}

	/**
	 * Pieds monde atteints après un premier nouveau contact à la fraction {@code fraction} ({@link #firstContact}, boîte réduite du
	 * jeu de contact) : au premier contact de la vraie boîte (au recouvrement vanilla {@link #EPSILON} près), s'il vient plus tôt,
	 * moins un millionième de bloc ; ainsi la boîte posée ne recoupe rien de nouveau. Un bloc que la boîte de départ recoupait déjà,
	 * dans le jeu de contact, est laissé à {@link #settle}. {@code to} sans contact.
	 */
	public static Vec3 reached(ServerPlayer player, @Nullable ShipEntity carrier, Vec3 from, Vec3 to, double fromTick, double fraction,
		boolean teleported) {
		if (fraction > 1.0) {
			return to;
		}
		double length = to.distanceTo(from);
		double exact = Math.min(fraction, sweep(player.level(), player, carrier, from, to, fromTick, EPSILON, teleported));
		return from.add(to.subtract(from).scale(Math.max(0.0, exact - 1.0E-6 / length)));
	}

	/** Balayage en ligne droite de la boîte du joueur réduite de {@code shrink}, dans le niveau {@code level} (voir {@link #firstContact}). */
	private static double sweep(Level level, ServerPlayer player, @Nullable ShipEntity carrier, Vec3 from, Vec3 to, double fromTick, double shrink,
		boolean teleported) {
		Vec3 delta = to.subtract(from);
		if (delta.lengthSqr() == 0.0) {
			return SweptContact.NONE;
		}
		Path path = new Path(level, player, carrier, from, fromTick, shrink);
		if (teleported) {
			// Vaisseau téléporté par le serveur : pas de trajet, seule l'arrivée compte ; nouveau contact, on reste au départ.
			return path.touchesNewAt(delta) ? 0.0 : SweptContact.NONE;
		}
		if (delta.lengthSqr() > MAX_SWEEP * MAX_SWEEP) {
			// Au-delà du plafond : rien n'est balayé, le chemin est bloqué dès le départ.
			return 0.0;
		}
		return path.leg(from, delta, 0.0, 1.0);
	}

	/**
	 * Un chemin de la boîte du joueur : boîte de départ du chemin entier (ce qu'elle recoupe est ignoré, sur toutes les jambes et tous
	 * les tronçons), vaisseau porteur exclu, poses des autres vaisseaux de {@code fromTick} (au plus {@link #MAX_SHIP_LAG} ticks plus
	 * tôt) à maintenant.
	 *
	 * <p>Limite connue : entre ces deux poses, un autre vaisseau est supposé aller en ligne droite (poses interpolées, rotation en
	 * sous-pas), pas suivre son historique tick par tick. Un vaisseau qui a viré ou rebondi dans l'intervalle (une seconde au plus) a
	 * pu passer par une zone que ce modèle ne voit pas ; l'écart est borné par sa courbure sur l'intervalle, et l'arrivée est toujours
	 * jugée contre sa pose courante.
	 */
	private static final class Path {
		private final Level level;
		private final ServerPlayer player;
		private final @Nullable ShipEntity carrier;
		private final @Nullable ShipCluster group;
		/** Boîte vanilla au départ du chemin, pleine. */
		private final AABB start;
		/** Tick des poses de départ des autres vaisseaux : {@code fromTick}, au plus {@link #MAX_SHIP_LAG} ticks derrière maintenant. */
		private final double shipTick;
		private final long now;
		private final double shrink;
		/** Candidats de la phase large (réutilisée d'une jambe à l'autre). */
		private final List<ShipEntity> near = new ArrayList<>();

		Path(Level level, ServerPlayer player, @Nullable ShipEntity carrier, Vec3 from, double fromTick, double shrink) {
			this.level = level;
			this.player = player;
			this.carrier = carrier;
			this.group = carrier != null ? carrier.dock().cluster() : null;
			this.start = box(player, from);
			this.now = level.getGameTime();
			this.shipTick = Math.max(fromTick, now - MAX_SHIP_LAG);
			this.shrink = shrink;
		}

		/**
		 * Fraction de la jambe {@code legFrom + s·delta} ({@code s ∈ [0, 1]}) au premier nouveau contact, ou {@link SweptContact#NONE} ;
		 * {@code t0}, {@code t1} : temps de la jambe dans le chemin, pour la pose des autres vaisseaux.
		 */
		double leg(Vec3 legFrom, Vec3 delta, double t0, double t1) {
			double length = delta.length();
			if (length == 0.0) {
				return SweptContact.NONE;
			}
			sweptBlocks += length;
			AABB full = box(player, legFrom);
			AABB ignore = start.deflate(shrink);
			int segments = Math.max(1, (int) Math.ceil(length / SEGMENT));
			Vec3 step = delta.scale(1.0 / segments);
			double first = SweptContact.NONE;
			for (int k = 0; k < segments && first == SweptContact.NONE; k++) {
				AABB segment = full.move(delta.scale((double) k / segments)).deflate(shrink);
				SweptContact contact = new SweptContact(ignore, segment, step);
				for (VoxelShape shape : level.getBlockCollisions(player, segment.expandTowards(step))) {
					contact.accept(shape);
				}
				if (contact.first() <= 1.0) {
					first = (k + contact.first()) / segments;
				}
			}
			for (Mover mover : movers(full.expandTowards(delta))) {
				double own = shipShrink(group, mover.ship(), shrink);
				first = Math.min(first, shipLeg(mover.ship(), mover.before(), full.deflate(own), start.deflate(own), delta, length, t0, t1, first));
			}
			return first;
		}

		/**
		 * Autres vaisseaux dont les blocs ont pu croiser la zone {@code area} depuis {@link #shipTick}, avec leur pose de départ : boîte
		 * englobante courante qui la recoupe, ou, à portée de ce qu'un vaisseau parcourt dans l'intervalle (vitesses maximales), boîte
		 * qui englobe ses poses de départ et courante, élargie de sa rotation. Un vaisseau qui a traversé la zone, ou tourné dedans,
		 * depuis le départ n'est pas oublié.
		 *
		 * <p>Phase large dans l'index spatial ({@link ShipManager#collectNear}, audit 5.H1) : zone élargie de la portée d'un vaisseau
		 * d'au plus {@link ShipManager#LARGE_RADIUS} de rayon, les très grands rendus à part ; au retard maximal et au plafond d'un
		 * balayage, la requête reste dans l'index (25 × 25 colonnes au plus) ; seule une zone non finie revient au parcours de tous les
		 * vaisseaux. Portée d'un vaisseau de rayon {@code r} : {@code linéaire + min(angle, 1)·r}. Un bloc tourne d'au plus
		 * {@code angle·r} ; et à toute pose interpolée de {@link #shipLeg}, il reste à moins de {@code r} du centre de masse, lequel
		 * est à moins de {@code linéaire} de sa position courante, intérieure à la boîte courante. Rien n'est alloué pour un vaisseau
		 * hors de portée.
		 *
		 * <p>Limite connue (M1) : la portée linéaire suppose {@code ShipSettings.maxLinearSpeed} ; un membre entraîné par son groupe
		 * (vaisseau amarré, tête d'articulation) peut aller plus vite et venir de plus loin. Sans effet contre une base au repos (le
		 * monde est balayé à part) : seul un tel membre lancé à travers le chemin du joueur depuis au-delà de la portée est manqué.
		 */
		private List<Mover> movers(AABB area) {
			// Sans allocation quand aucun vaisseau n'est proche (cas courant : placement de fin de tick).
			List<Mover> movers = List.of();
			double seconds = Math.max(0.0, now - shipTick) * ShipPhysics.TICK_SECONDS;
			double linear = seconds * ShipSettings.maxLinearSpeed;
			double turn = Math.min(seconds * ShipSettings.maxAngularSpeed, 1.0);
			double reach = linear + turn * ShipManager.LARGE_RADIUS;
			ShipManager manager = ShipManager.get(level);
			near.clear();
			Iterable<ShipEntity> candidates = manager.collectNear(area.minX - reach, area.minZ - reach, area.maxX + reach, area.maxZ + reach, near)
				? near : manager.ships();
			for (ShipEntity ship : candidates) {
				if (ship == carrier || ship.isRemoved() || ship.isUnreadable()) {
					continue;
				}
				examinedShips++;
				AABB bounds = ship.getWorldBounds();
				if (bounds.intersects(area)) {
					movers = add(movers, new Mover(ship, poseAt(ship, shipTick, now)));
					continue;
				}
				double radius = ship.getBoundingRadius();
				double shipReach = linear + turn * radius;
				if (shipReach == 0.0 || !intersectsInflated(bounds, shipReach, area)) {
					continue;
				}
				AABB local = AttachFrames.localBounds(ship);
				if (local == null) {
					continue;
				}
				ShipTransform before = poseAt(ship, shipTick, now);
				if (before.toWorldAabb(local).minmax(bounds).inflate(radius * angle(before, ship.getTransform())).intersects(area)) {
					movers = add(movers, new Mover(ship, before));
				}
			}
			return movers;
		}

		/** {@code bounds} élargie de {@code reach} recoupe {@code area} (sans allocation). */
		private static boolean intersectsInflated(AABB bounds, double reach, AABB area) {
			return bounds.minX - reach < area.maxX && bounds.maxX + reach > area.minX && bounds.minY - reach < area.maxY
				&& bounds.maxY + reach > area.minY && bounds.minZ - reach < area.maxZ && bounds.maxZ + reach > area.minZ;
		}

		private static List<Mover> add(List<Mover> movers, Mover mover) {
			List<Mover> out = movers.isEmpty() ? new ArrayList<>(2) : movers;
			out.add(mover);
			return out;
		}

		/**
		 * Jambe contre les blocs d'un autre vaisseau, dans son repère, par sous-pas : à chacun, boîte orientée du joueur de la pose
		 * interpolée au début du sous-pas à celle de sa fin ; la boîte balayée prend l'orientation de fin et englobe celle de début
		 * (arrêtée un peu tôt, jamais enfoncée), d'au plus {@link #MAX_TURN} radian de rotation. Les blocs ignorés restent ceux que
		 * recoupe la vraie boîte au départ du chemin. Rien au-delà de la fraction {@code limit} (contact déjà trouvé plus tôt).
		 * {@code before} : pose du vaisseau au départ du chemin ({@link #poseAt}).
		 */
		private double shipLeg(ShipEntity ship, ShipTransform before, AABB box, AABB ignoreBox, Vec3 delta, double length, double t0, double t1,
			double limit) {
			ShipTransform after = ship.getTransform();
			double turn = angle(before.interpolate(after, t0), before.interpolate(after, t1));
			int steps = Math.min(MAX_STEPS, Math.max(1, Math.max((int) Math.ceil(length / SEGMENT), (int) Math.ceil(turn / MAX_TURN))));
			SweptObb.Obb ignore = SweptObb.Obb.of(before, ignoreBox);
			ShipBlockStorage storage = ship.getStorage();
			for (int j = 0; j < steps; j++) {
				double s0 = (double) j / steps;
				double s1 = (double) (j + 1) / steps;
				if (s0 >= limit) {
					break;
				}
				SweptObb.Obb a = SweptObb.Obb.of(before.interpolate(after, t0 + (t1 - t0) * s0), box.move(delta.scale(s0)));
				SweptObb.Obb b = SweptObb.Obb.of(before.interpolate(after, t0 + (t1 - t0) * s1), box.move(delta.scale(s1)));
				SweptObb.Obb moving = a.alignedWith(b);
				Vec3 localDelta = b.center.subtract(a.center);
				SweptObb local = new SweptObb(ignore, moving, localDelta);
				ShipLocalCollider.forEachShape(storage, moving.bounds().expandTowards(localDelta), (pos, state, shape) -> {
					local.accept(shape);
					return true;
				});
				if (local.first() <= 1.0) {
					return (j + local.first()) / steps;
				}
			}
			return SweptContact.NONE;
		}

		/** Boîte d'arrivée qui recoupe un bloc du monde ou d'un autre vaisseau que la boîte de départ ne recoupait pas. */
		boolean touchesNewAt(Vec3 delta) {
			AABB from = start.deflate(shrink);
			AABB end = from.move(delta);
			for (VoxelShape shape : level.getBlockCollisions(player, end)) {
				if (touchesNew(shape, from, end)) {
					return true;
				}
			}
			ShipManager ships = ShipManager.get(level);
			AABB fullEnd = start.move(delta);
			if (ships.anyIntersecting(fullEnd)) {
				for (ShipEntity ship : ships.intersecting(fullEnd)) {
					if (ship != carrier && !ship.isUnreadable()) {
						double own = shipShrink(group, ship, shrink);
						if (shipTouchesNew(ship, start.deflate(own), fullEnd.deflate(own))) {
							return true;
						}
					}
				}
			}
			return false;
		}
	}

	/** Autre vaisseau candidat d'un balayage, avec sa pose au départ du chemin. */
	private record Mover(ShipEntity ship, ShipTransform before) {
	}

	/** Réduction de la boîte contre un autre vaisseau : au moins {@link #GROUP_SLACK} pour un membre du groupe du porteur. */
	private static double shipShrink(@Nullable ShipCluster group, ShipEntity ship, double shrink) {
		return group != null && group.members().contains(ship) ? Math.max(shrink, GROUP_SLACK) : shrink;
	}

	/** Angle (radians) de la rotation qui mène de l'orientation de {@code a} à celle de {@code b}. */
	private static double angle(ShipTransform a, ShipTransform b) {
		double dot = Math.min(1.0, Math.abs(new Quaterniond(a.rotation()).dot(b.rotation())));
		return 2.0 * Math.acos(dot);
	}

	/** Verdict d'une place à bord et point sûr du vaisseau d'où elle est jugée ({@link #judge}, {@link #stationPlace}). */
	public record Judgement(Restore verdict, @Nullable Vec3 safeFeet) {
		static final Judgement UNSAFE = new Judgement(Restore.UNSAFE, null);
		static final Judgement NOT_LOADED = new Judgement(Restore.NOT_LOADED, null);
	}

	/** Verdict seul de {@link #judge}. */
	public static Restore restorable(ServerPlayer player, ShipEntity ship, Vec3 feet, boolean load) {
		return judge(player, ship, feet, load).verdict();
	}

	/**
	 * Restauration à bord (reconnexion, transition orbitale ; audit du 2026-12-05, 1.H2, quatrième et cinquième passages) aux pieds
	 * locaux {@code feet} du vaisseau {@code ship}, à sa pose courante, dans son niveau. Rien de cette place ne vient du joueur au
	 * moment de la restauration, mais le vaisseau a pu bouger depuis (garé contre une base, blocs retirés) : elle doit être
	 * joignable depuis le vaisseau.
	 * <ul>
	 *   <li>boîte locale libre, son emprise horizontale dans les limites des blocs du vaisseau (sans marge) ; au-dessus du pont le
	 *       plus haut (saut, jetpack), c'est la colonne balayée depuis l'appui qui protège ;</li>
	 *   <li>point sûr : la boîte descendue selon l'axe vertical du vaisseau jusqu'au premier de ses blocs, posée dessus (aucun bloc
	 *       dessous : {@link Restore#UNSAFE}) ; elle touche ce bloc, rien du monde ne peut s'intercaler ;</li>
	 *   <li>boîte libre dans le monde (terrain et autres vaisseaux) au point sûr, et chemin du monde balayé de là jusqu'à la
	 *       place.</li>
	 * </ul>
	 * Les blocs du monde doivent être chargés autour du chemin (un chunk absent ne bloque rien) : avec {@code load}, les chunks qui
	 * manquent sont chargés sur le champ (transition orbitale, restauration à distance : le joueur arrive là dans le tick), au plus
	 * {@link #MAX_LOADED_CHUNKS} ; sinon {@link Restore#NOT_LOADED}. Le point sûr est rendu (pieds locaux) dès que sa boîte est libre
	 * dans le monde, même si le chemin jusqu'à la place est bloqué : la transition orbitale y rattache le joueur.
	 */
	public static Judgement judge(ServerPlayer player, ShipEntity ship, Vec3 feet, boolean load) {
		ShipBlockStorage storage = ship.getStorage();
		AABB bounds = AttachFrames.localBounds(ship);
		AABB local = AttachFrames.localBox(player, feet);
		if (bounds == null || !footprintInBounds(local, bounds) || !ShipLocalCollider.isFree(storage, local)) {
			return Judgement.UNSAFE;
		}
		double room = local.minY - bounds.minY;
		if (!(room > 0.0)) {
			return Judgement.UNSAFE;
		}
		double drop = ShipLocalCollider.supportDistance(storage, local.deflate(AttachSettings.contactSlack), room);
		if (drop >= room) {
			return Judgement.UNSAFE;
		}
		// Mesuré depuis la boîte réduite du jeu : la vraie boîte se pose sur le bloc, sans le recouper (attache possible au point sûr).
		Vec3 safe = feet.subtract(0.0, Math.max(0.0, drop - AttachSettings.contactSlack), 0.0);
		Judgement upright = reachable(player, ship, safe, feet, load);
		// Vaisseau penché : la boîte droite dans le monde peut mordre la roche à travers la coque, alors que le corps, droit dans le
		// vaisseau, tient à bord (docs/SUFFOCATION_DESIGN.md) ; il touche le même bloc au point sûr, rien ne peut s'intercaler non plus.
		return upright.verdict() == Restore.UNSAFE && bodyReaches(player, ship, safe, feet) ? new Judgement(Restore.SAFE, safe) : upright;
	}

	/**
	 * Réapparition à une station de soin à bord (audit du 2026-12-05, 1.H2, cinquième passage) : case {@code cell}, voisine par une
	 * face de la station {@code station} (repère local), pieds au milieu de son bas. Boîte libre dans le vaisseau, la station
	 * contre elle (au plus un bloc).
	 * <ul>
	 *   <li>Avec {@code inside} (cases de repli) : emprise horizontale dans les limites des blocs ; point sûr, la boîte glissée vers
	 *       la station jusqu'à la toucher (rien du monde ne peut s'intercaler), libre dans le monde, puis chemin balayé jusqu'à la
	 *       case, comme {@link #judge}.</li>
	 *   <li>Sans (case d'arrivée d'une station sur la coque extérieure, hors de l'emprise) : emprise dans les limites élargies d'un
	 *       bloc ; et le joueur doit pouvoir sortir de la case de la station elle-même (contre-revue, M2) : sa boîte, pieds au bas de
	 *       cette case, libre dans le monde (les blocs du vaisseau n'y comptent pas), puis chemin balayé jusqu'à la case d'arrivée.
	 *       Une station glissée dans une meurtrière d'un mur, sa face au ras de l'intérieur d'une base, ne fait pas entrer dans la
	 *       base : la boîte du joueur ne tient pas dans la meurtrière.</li>
	 * </ul>
	 */
	public static Judgement stationPlace(ServerPlayer player, ShipEntity ship, BlockPos station, BlockPos cell, boolean inside, boolean load) {
		Direction toward = null;
		for (Direction direction : Direction.values()) {
			if (cell.relative(direction).equals(station)) {
				toward = direction;
			}
		}
		if (toward == null) {
			return Judgement.UNSAFE;
		}
		ShipBlockStorage storage = ship.getStorage();
		AABB bounds = AttachFrames.localBounds(ship);
		Vec3 feet = new Vec3(cell.getX() + 0.5, cell.getY(), cell.getZ() + 0.5);
		AABB local = AttachFrames.localBox(player, feet);
		if (bounds == null || !footprintInBounds(local, inside ? bounds : bounds.inflate(1.0, 0.0, 1.0)) || !ShipLocalCollider.isFree(storage, local)) {
			return Judgement.UNSAFE;
		}
		double gap = contactDistance(storage, local.deflate(AttachSettings.contactSlack), toward, 1.0);
		if (gap >= 1.0) {
			return Judgement.UNSAFE;
		}
		if (!inside) {
			return reachable(player, ship, new Vec3(station.getX() + 0.5, station.getY(), station.getZ() + 0.5), feet, load);
		}
		double move = Math.max(0.0, gap - AttachSettings.contactSlack);
		Vec3 safe = feet.add(toward.getStepX() * move, toward.getStepY() * move, toward.getStepZ() * move);
		return reachable(player, ship, safe, feet, load);
	}

	/**
	 * Point de repli d'une transition orbitale dont la place et son point sûr sont refusés (cinquième passage, I2) : sur le premier
	 * bloc du vaisseau sous le haut de ses limites, dans la colonne des pieds {@code feet} ramenée dans son emprise, sinon dans celle
	 * du milieu de ses limites ; libre dans le monde. Pieds locaux, ou null.
	 */
	public static @Nullable Vec3 roofPlace(ServerPlayer player, ShipEntity ship, Vec3 feet, boolean load) {
		AABB bounds = AttachFrames.localBounds(ship);
		if (bounds == null) {
			return null;
		}
		double half = player.getBbWidth() / 2.0;
		double x = Math.clamp(feet.x, bounds.minX + half, Math.max(bounds.minX + half, bounds.maxX - half));
		double z = Math.clamp(feet.z, bounds.minZ + half, Math.max(bounds.minZ + half, bounds.maxZ - half));
		Vec3 clamped = roofAt(player, ship, bounds, x, z, load);
		return clamped != null ? clamped : roofAt(player, ship, bounds, (bounds.minX + bounds.maxX) / 2.0, (bounds.minZ + bounds.maxZ) / 2.0, load);
	}

	private static @Nullable Vec3 roofAt(ServerPlayer player, ShipEntity ship, AABB bounds, double x, double z, boolean load) {
		ShipBlockStorage storage = ship.getStorage();
		Vec3 top = new Vec3(x, bounds.maxY, z);
		double room = bounds.maxY - bounds.minY;
		double drop = ShipLocalCollider.supportDistance(storage, AttachFrames.localBox(player, top).deflate(AttachSettings.contactSlack), room);
		if (drop >= room) {
			return null;
		}
		Vec3 feet = top.subtract(0.0, Math.max(0.0, drop - AttachSettings.contactSlack), 0.0);
		return ShipLocalCollider.isFree(storage, AttachFrames.localBox(player, feet))
			&& reachable(player, ship, feet, feet, load).verdict() == Restore.SAFE ? feet : null;
	}

	/** Emprise horizontale de la boîte locale dans les limites des blocs (au recouvrement vanilla près). */
	private static boolean footprintInBounds(AABB local, AABB bounds) {
		return local.maxX > bounds.minX - EPSILON && local.minX < bounds.maxX + EPSILON && local.maxZ > bounds.minZ - EPSILON
			&& local.minZ < bounds.maxZ + EPSILON;
	}

	/** Espace libre (blocs) de la boîte locale vers {@code direction} jusqu'au premier bloc du vaisseau, plafonné à {@code max}. */
	private static double contactDistance(ShipBlockStorage storage, AABB box, Direction direction, double max) {
		double step = direction.getAxisDirection().getStep() * max;
		Vec3 reach = new Vec3(direction.getStepX() * max, direction.getStepY() * max, direction.getStepZ() * max);
		List<VoxelShape> shapes = ShipLocalCollider.collectShapes(storage, box.expandTowards(reach));
		return shapes.isEmpty() ? max : Math.abs(Shapes.collide(direction.getAxis(), box, shapes, step));
	}

	/**
	 * Place {@code feet} (pieds locaux) joignable depuis le point sûr {@code safe} (pieds locaux, boîte posée contre un bloc du
	 * vaisseau) : blocs du monde chargés autour du chemin, boîte libre dans le monde au point sûr, chemin du monde balayé de là jusqu'à
	 * la place, directement (une téléportation du vaisseau signalée ce tick-ci ne réduit pas ce jugement à l'arrivée).
	 */
	private static Judgement reachable(ServerPlayer player, ShipEntity ship, Vec3 safe, Vec3 feet, boolean load) {
		Level level = ship.level();
		ShipTransform pose = ship.getTransform();
		Vec3 from = AttachFrames.worldPosition(pose, safe, player.getEyeHeight());
		Vec3 to = AttachFrames.worldPosition(pose, feet, player.getEyeHeight());
		// Boîte droite et corps, que l'un ou l'autre avis juge.
		AABB area = box(player, from).minmax(box(player, to)).minmax(pose.toWorldAabb(AttachFrames.localBox(player, safe)
			.minmax(AttachFrames.localBox(player, feet)))).inflate(1.0);
		BlockPos min = BlockPos.containing(area.minX, area.minY, area.minZ);
		BlockPos max = BlockPos.containing(area.maxX, area.maxY, area.maxZ);
		if (!columnsLoaded(level, min, max) && !(load && loadChunks(level, min, max))) {
			return Judgement.NOT_LOADED;
		}
		AABB safeBox = box(player, from).deflate(AttachSettings.contactSlack);
		if (!level.noBlockCollision(player, safeBox) || overlapsOtherShip(level, ship, safeBox)) {
			return Judgement.UNSAFE;
		}
		Vec3 delta = to.subtract(from);
		if (delta.lengthSqr() == 0.0) {
			return new Judgement(Restore.SAFE, safe);
		}
		Path path = new Path(level, player, ship, from, level.getGameTime(), AttachSettings.contactSlack);
		return new Judgement(path.leg(from, delta, 0.0, 1.0) > 1.0 ? Restore.SAFE : Restore.UNSAFE, safe);
	}

	// --- Corps d'un joueur droit dans le vaisseau (docs/SUFFOCATION_DESIGN.md) ----------------------

	/** La boîte droite du joueur aux pieds monde {@code feet} est libre du monde et des vaisseaux autres que {@code except} (jeu de contact exclu). */
	static boolean uprightFree(ServerPlayer player, @Nullable ShipEntity except, Vec3 feet) {
		AABB box = box(player, feet).deflate(AttachSettings.contactSlack);
		return player.level().noBlockCollision(player, box) && !overlapsOtherShip(player.level(), except, box);
	}

	/**
	 * Placement : le corps du joueur, droit dans {@code ship} à sa pose courante, aux pieds locaux {@code feet}, est libre du monde et des
	 * autres vaisseaux. Une revendication, à la pose que voyait le client, est jugée par {@code ServerShipAttachments#clearOfTerrain}.
	 */
	static boolean bodyFree(ServerPlayer player, ShipEntity ship, Vec3 feet) {
		ShipTransform pose = ship.getTransform();
		AABB body = AttachFrames.localBox(player, feet).deflate(AttachSettings.contactSlack);
		return !bodyOverlaps(player, ship.level(), pose, othersAround(ship.level(), ship, pose.toWorldAabb(body)), body);
	}

	/**
	 * Le corps va de {@code start} à {@code feet} (pieds locaux) sans rien recouper du monde ni d'un autre vaisseau, départ compris : un
	 * bloc recoupé au départ serait ignoré sur tout le chemin.
	 */
	static boolean bodyReaches(ServerPlayer player, ShipEntity ship, Vec3 start, Vec3 feet) {
		ShipTransform pose = ship.getTransform();
		AABB from = AttachFrames.localBox(player, start).deflate(AttachSettings.contactSlack);
		Vec3 delta = feet.subtract(start);
		List<ShipEntity> others = othersAround(ship.level(), ship, pose.toWorldAabb(from.minmax(from.move(delta))));
		return !bodyOverlaps(player, ship.level(), pose, others, from) && bodyClear(player, ship, others, from, delta);
	}

	/**
	 * Attache d'un joueur debout à une place libre du monde, aux pieds locaux {@code feet} : son corps, tourné autour de son œil dans le
	 * repère de {@code ship}, y tient et va jusque-là sans rien toucher. Il contient l'œil avant comme après : rien ne les sépare.
	 */
	static boolean bodyBoards(ServerPlayer player, ShipEntity ship, Vec3 feet) {
		return uprightFree(player, ship, player.position())
			&& bodyReaches(player, ship, AttachFrames.feetFromEye(ship.getTransform(), player.getEyePosition(), player.getEyeHeight()), feet);
	}

	/** Place {@code feet} (pieds locaux) joignable par un joueur non attaché : par son corps depuis {@code start}, ou debout depuis sa position. */
	static boolean arrivalClear(ServerPlayer player, ShipEntity ship, Vec3 start, Vec3 feet) {
		return bodyReaches(player, ship, start, feet) || uprightFree(player, ship, player.position())
			&& clear(player, ship, player.position(), AttachFrames.worldPosition(ship.getTransform(), feet, player.getEyeHeight()),
				player.level().getGameTime());
	}

	/**
	 * Second avis sur un joueur porté dont la boîte droite rencontre un bloc : son corps, droit dans le vaisseau ({@code before},
	 * {@code beforeFeet} : pose et pieds locaux au tick {@code beforeTick}), va jusqu'à la pose {@code after}, aux pieds {@code feet}, sans rien
	 * recouper du monde ni d'un autre vaisseau, départ compris. Balayé par sous-pas d'au plus {@link #BODY_TURN} radian, la boîte orientée
	 * de fin englobant celle de début : arrêtée un peu tôt, jamais enfoncée.
	 */
	static boolean bodyCarried(ServerPlayer player, ShipEntity ship, ShipTransform before, Vec3 beforeFeet, long beforeTick, ShipTransform after,
		Vec3 feet) {
		return bodyCarried(player, ship, before, beforeFeet, beforeTick, after, feet, true);
	}

	/** Comme {@link #bodyCarried}, contre les autres vaisseaux seulement : les blocs du monde l'ont déjà retenu ({@link TerrainBody#carry}). */
	static boolean clearOfShips(ServerPlayer player, ShipEntity ship, ShipTransform before, Vec3 beforeFeet, long beforeTick, ShipTransform after,
		Vec3 feet) {
		return bodyCarried(player, ship, before, beforeFeet, beforeTick, after, feet, false);
	}

	private static boolean bodyCarried(ServerPlayer player, ShipEntity ship, ShipTransform before, Vec3 beforeFeet, long beforeTick,
		ShipTransform after, Vec3 feet, boolean terrain) {
		Level level = ship.level();
		AABB from = AttachFrames.localBox(player, beforeFeet).deflate(AttachSettings.contactSlack);
		Vec3 step = feet.subtract(beforeFeet);
		double length = before.toWorld(from.getCenter()).distanceTo(after.toWorld(from.move(step).getCenter()));
		double turn = angle(before, after);
		if (length > MAX_SWEEP || turn > MAX_STEPS * BODY_TURN) {
			return false;
		}
		int steps = Math.max(1, Math.max((int) Math.ceil(length / SEGMENT), (int) Math.ceil(turn / BODY_TURN)));
		long now = level.getGameTime();
		double shipTick = Math.max(beforeTick, now - MAX_SHIP_LAG);
		double reach = Math.max(0.0, now - shipTick) * ShipPhysics.TICK_SECONDS * ShipSettings.maxLinearSpeed;
		AABB area = before.toWorldAabb(from).minmax(after.toWorldAabb(from.move(step))).inflate(1.0);
		List<ShipEntity> others = othersAround(level, ship, area.inflate(reach));
		sweptBlocks += length;
		ShipCluster group = ship.dock().cluster();
		List<ShipTransform> starts = new ArrayList<>(others.size());
		for (ShipEntity other : others) {
			examinedShips++;
			starts.add(poseAt(other, shipTick, now));
		}
		for (int k = 0; k < steps; k++) {
			double s0 = (double) k / steps;
			double s1 = (double) (k + 1) / steps;
			ShipTransform pose0 = before.interpolate(after, s0);
			ShipTransform pose1 = before.interpolate(after, s1);
			AABB body0 = from.move(step.scale(s0));
			AABB body1 = from.move(step.scale(s1));
			SweptObb.Obb a = SweptObb.Obb.ofLocal(pose0, body0, null);
			SweptObb.Obb b = SweptObb.Obb.ofLocal(pose1, body1, null);
			SweptObb.Obb moving = a.alignedWith(b);
			Vec3 delta = b.center.subtract(a.center);
			if (terrain) {
				for (VoxelShape shape : level.getBlockCollisions(player, moving.bounds().expandTowards(delta))) {
					if (moving.overlaps(shape) || sweeps(moving, delta, shape)) {
						return false;
					}
				}
			}
			for (int i = 0; i < others.size(); i++) {
				ShipEntity other = others.get(i);
				ShipTransform frame0 = starts.get(i).interpolate(other.getTransform(), s0);
				ShipTransform frame1 = starts.get(i).interpolate(other.getTransform(), s1);
				double own = shipShrink(group, other, AttachSettings.contactSlack) - AttachSettings.contactSlack;
				SweptObb.Obb end = SweptObb.Obb.ofLocal(pose1, body1.deflate(own), frame1);
				SweptObb.Obb start = SweptObb.Obb.ofLocal(pose0, body0.deflate(own), frame0).alignedWith(end);
				Vec3 relative = end.center.subtract(start.center);
				boolean[] hit = {false};
				ShipLocalCollider.forEachShape(other.getStorage(), start.bounds().expandTowards(relative), (pos, state, shape) -> {
					hit[0] = start.overlaps(shape) || sweeps(start, relative, shape);
					return !hit[0];
				});
				if (hit[0]) {
					return false;
				}
			}
		}
		return true;
	}

	/** La boîte orientée {@code moving} touche {@code shape}, qu'elle ne recoupe pas au départ, en avançant de {@code delta}. */
	private static boolean sweeps(SweptObb.Obb moving, Vec3 delta, VoxelShape shape) {
		if (delta.lengthSqr() == 0.0) {
			return false;
		}
		SweptObb contact = new SweptObb(moving, moving, delta);
		contact.accept(shape);
		return contact.first() <= 1.0;
	}

	/**
	 * Place d'un joueur qui quitte un vaisseau alors que sa boîte droite mord un bloc ({@link ShipAttachment#wedged}) : une boîte de hauteur
	 * {@code height}, libre du monde et des autres vaisseaux, qui contient son œil {@code eye} (point libre : elle est donc du même côté que
	 * lui de toute paroi), la plus proche de la place voulue {@code wanted} ; hors de la coque du porteur {@code ship} de préférence. Pieds
	 * monde, ou null.
	 */
	static @Nullable Vec3 boxAround(ServerPlayer player, @Nullable ShipEntity ship, Vec3 eye, float height, Vec3 wanted) {
		double half = player.getBbWidth() / 2.0 - 0.05;
		double span = height - 0.1;
		// Dans la case de l'œil : une boîte allongée y tient toujours, si elle est vide.
		Vec3 cell = new Vec3(Math.clamp(eye.x, Math.floor(eye.x) + half + 0.05, Math.floor(eye.x) + 0.95 - half),
			Math.max(Math.floor(eye.y), Math.min(eye.y - 0.05, Math.floor(eye.y) + 1.0 - height)),
			Math.clamp(eye.z, Math.floor(eye.z) + half + 0.05, Math.floor(eye.z) + 0.95 - half));
		Vec3 best = null;
		double bestScore = Double.MAX_VALUE;
		for (int n = 0; n <= 99; n++) {
			Vec3 feet = n == 99 ? cell : new Vec3(eye.x + (n % 3 - 1) * half, eye.y - 0.05 - span * (n / 9) / 10.0, eye.z + (n / 3 % 3 - 1) * half);
			double score = feet.distanceTo(wanted);
			if (score >= bestScore) {
				continue;
			}
			AABB box = AttachFrames.box(player.getBbWidth(), height, feet);
			AABB inner = box.deflate(AttachSettings.contactSlack);
			if (!inner.contains(eye) || !player.level().noBlockCollision(player, inner) || overlapsOtherShip(player.level(), ship, inner)) {
				continue;
			}
			if (ship != null && HullPath.overlaps(ship.getStorage(), ship.getTransform(), box, AttachSettings.contactSlack)) {
				score += HULL_MALUS;
			}
			if (score < bestScore) {
				best = feet;
				bestScore = score;
			}
		}
		return best;
	}

	/**
	 * Blocs du monde connus de {@code min} à {@code max} : colonnes de chunks chargées, ou zone entière hors de la hauteur de
	 * construction (aucun bloc : un vaisseau dans une tranche d'espace vole souvent au-delà). Vanilla
	 * ({@code hasChunksAt} en trois dimensions) tient une telle zone pour jamais chargée.
	 */
	static boolean columnsLoaded(Level level, BlockPos min, BlockPos max) {
		return max.getY() < level.getMinY() || min.getY() > level.getMaxY() || level.hasChunksAt(min.getX(), min.getZ(), max.getX(), max.getZ());
	}

	/**
	 * Charge sur le champ les chunks de {@code min} à {@code max} (niveau serveur), s'il y en a au plus {@link #MAX_LOADED_CHUNKS} ;
	 * vrai s'ils sont tous chargés ensuite.
	 */
	private static boolean loadChunks(Level level, BlockPos min, BlockPos max) {
		int minX = SectionPos.blockToSectionCoord(min.getX());
		int minZ = SectionPos.blockToSectionCoord(min.getZ());
		int maxX = SectionPos.blockToSectionCoord(max.getX());
		int maxZ = SectionPos.blockToSectionCoord(max.getZ());
		if (!(level instanceof ServerLevel server) || (long) (maxX - minX + 1) * (maxZ - minZ + 1) > MAX_LOADED_CHUNKS) {
			return false;
		}
		for (int x = minX; x <= maxX; x++) {
			for (int z = minZ; z <= maxZ; z++) {
				server.getChunk(x, z);
			}
		}
		return columnsLoaded(level, min, max);
	}

	/** Verdict de {@link #exitPlace} sur une place de sortie de poste. */
	public enum ExitVerdict {
		/** Libre du monde et des autres vaisseaux, et joignable depuis le poste. */
		FREE,
		/** Un bloc du monde ou d'un autre vaisseau occupe la place. */
		OCCUPIED,
		/** La place est libre, mais un bloc du monde ou un autre vaisseau la sépare du poste. */
		CUT_OFF
	}

	/**
	 * Sortie d'un poste du vaisseau {@code ship} ({@code ShipEntity#findExitLocal}) : la place de pieds locaux {@code feet} est-elle
	 * libre hors de la grille du vaisseau, et joignable depuis le poste, dont {@code seat} est la place debout (pieds locaux, dans
	 * la case du siège) ? La grille du vaisseau est jugée par l'appelant ; ses blocs ne comptent pas ici (la sortie derrière la masse
	 * arrière du poste de pilotage reste permise). {@code adjacent} : la place est voisine du siège (une case au plus sur chaque axe).
	 *
	 * <p>Le corps jugé est celui du joueur attaché : debout ({@link Pose#STANDING}, alors que celui qui tient Maj est accroupi quand
	 * la sortie est calculée) et droit dans le repère du vaisseau, comme ses collisions à bord ({@link ShipWorldShapes}), réduit du jeu
	 * de contact. Vaisseau à plat, c'est sa boîte monde ; retourné ou couché, celle-ci, droite dans le monde sous l'œil, sortirait par
	 * le toit d'une cabine basse et mordrait le sol, ou passerait derrière le mur contre lequel le siège est couché.
	 * <ul>
	 *   <li>Arrivée : le corps ne recoupe ni un bloc du monde ni un bloc d'un autre vaisseau, à leur pose courante. La boîte monde du
	 *       joueur, ancrée à l'œil, doit être libre elle aussi, debout et accroupi : il la reprend s'il se détache, et le contrôle de
	 *       fin de tick le détache dès qu'elle entre dans un bloc (cabine à l'envers, posée sur le sol : il se relève en lâchant Maj,
	 *       ses pieds monde entrent dans le sol, il est détaché dans la coque et écrasé). Vaisseau à plat, c'est le même jugement. Avec
	 *       {@code bodyOnly} (joueur que le serveur ne contrôle pas, {@link ServerShipAttachments#restoreChecked}), le corps suffit,
	 *       mais seulement dans les limites du vaisseau. Sinon {@link ExitVerdict#OCCUPIED}.</li>
	 *   <li>Trajet : sans balayage quand rien n'entoure le trajet, c'est-à-dire aucun bloc du monde dans la boîte monde qui englobe
	 *       la place du poste et l'arrivée, et aucun autre vaisseau lisible dont la boîte englobante la recoupe. C'est le cas
	 *       courant : {@link #sweptBlocks} n'y bouge pas. Sinon le corps est balayé de la place du poste à l'arrivée
	 *       ({@link #bodyClear}) ; un trajet coupé rend {@link ExitVerdict#CUT_OFF}.</li>
	 *   <li>Obstacle que le pilote recoupe déjà : le balayage ignore, sur tout le chemin, ce que le corps recoupe au départ. Quand un
	 *       bloc du monde ou d'un autre vaisseau recoupe la place du poste (plafond bas dans la case de la tête), seule une place
	 *       voisine est donc admise : il peut encore s'en écarter d'un pas, pas ressortir au-delà. Un mur plein ne peut pas traverser
	 *       la case du siège, donc pas se trouver tout entier entre elle et une place voisine libre. La place du poste est prise
	 *       debout dans la case du siège, et non au corps assis, qui descend sous cette case et recouperait le sol ou un pont étranger
	 *       sous un siège sans plancher.</li>
	 * </ul>
	 */
	public static ExitVerdict exitPlace(ServerPlayer player, ShipEntity ship, Vec3 seat, Vec3 feet, boolean adjacent, boolean bodyOnly) {
		Level level = player.level();
		ShipTransform pose = ship.getTransform();
		EntityDimensions standing = player.getDimensions(Pose.STANDING);
		AABB start = AttachFrames.box(standing.width(), standing.height(), seat).deflate(AttachSettings.contactSlack);
		AABB arrival = AttachFrames.box(standing.width(), standing.height(), feet).deflate(AttachSettings.contactSlack);
		AABB area = pose.toWorldAabb(start.minmax(arrival));
		List<ShipEntity> others = othersAround(level, ship, area);
		boolean open = others.isEmpty() && level.noBlockCollision(player, area);
		if (!open && bodyOverlaps(player, ship.level(), pose, others, arrival)) {
			return ExitVerdict.OCCUPIED;
		}
		AABB bounds = AttachFrames.localBounds(ship);
		if (bodyOnly ? bounds == null || !bounds.contains(feet)
			: !worldBoxFree(player, ship, feet, Pose.STANDING) || !worldBoxFree(player, ship, feet, Pose.CROUCHING)) {
			return ExitVerdict.OCCUPIED;
		}
		if (open) {
			return ExitVerdict.FREE;
		}
		if (!adjacent && bodyOverlaps(player, ship.level(), pose, others, start)) {
			// Ce que le corps recoupe au départ serait ignoré jusqu'à l'arrivée.
			return ExitVerdict.CUT_OFF;
		}
		return bodyClear(player, ship, others, start, arrival.getCenter().subtract(start.getCenter())) ? ExitVerdict.FREE : ExitVerdict.CUT_OFF;
	}

	/** La boîte monde (ancrée à l'œil) du joueur attaché aux pieds locaux {@code feet}, en posture {@code posture}, est libre du monde et des autres vaisseaux. */
	private static boolean worldBoxFree(ServerPlayer player, ShipEntity ship, Vec3 feet, Pose posture) {
		EntityDimensions size = player.getDimensions(posture);
		AABB box = AttachFrames.box(size.width(), size.height(), AttachFrames.worldPosition(ship.getTransform(), feet, size.eyeHeight()))
			.deflate(AttachSettings.contactSlack);
		return player.level().noBlockCollision(player, box) && !overlapsOtherShip(player.level(), ship, box);
	}

	/** Vaisseaux lisibles autres que {@code carrier} dont la boîte englobante monde recoupe {@code area}. */
	private static List<ShipEntity> othersAround(Level level, ShipEntity carrier, AABB area) {
		ShipManager ships = ShipManager.get(level);
		if (!ships.anyIntersecting(area)) {
			return List.of();
		}
		List<ShipEntity> others = new ArrayList<>(2);
		for (ShipEntity ship : ships.intersecting(area)) {
			if (ship != carrier && !ship.isUnreadable()) {
				others.add(ship);
			}
		}
		return others;
	}

	/**
	 * Le corps {@code body} (boîte locale d'un vaisseau à la pose {@code pose}) recoupe un bloc de {@code level}, le niveau du vaisseau (le
	 * joueur peut encore être dans un autre), ou d'un des vaisseaux {@code others}.
	 */
	private static boolean bodyOverlaps(ServerPlayer player, Level level, ShipTransform pose, List<ShipEntity> others, AABB body) {
		SweptObb.Obb inWorld = SweptObb.Obb.ofLocal(pose, body, null);
		for (VoxelShape shape : level.getBlockCollisions(player, inWorld.bounds())) {
			if (inWorld.overlaps(shape)) {
				return true;
			}
		}
		for (ShipEntity other : others) {
			SweptObb.Obb obb = SweptObb.Obb.ofLocal(pose, body, other.getTransform());
			boolean[] hit = {false};
			ShipLocalCollider.forEachShape(other.getStorage(), obb.bounds(), (pos, state, shape) -> {
				hit[0] = obb.overlaps(shape);
				return !hit[0];
			});
			if (hit[0]) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Chemin du corps {@code start} (boîte locale de {@code ship}) sur {@code delta} (repère local) sans nouveau contact avec le monde
	 * ni avec les vaisseaux {@code others} : en ligne droite ou, au plus {@link #DETOUR_LIMIT} blocs, en deux jambes, selon la
	 * verticale du vaisseau puis en travers, ou l'inverse (comme {@link #clear}, dans le repère du vaisseau).
	 */
	private static boolean bodyClear(ServerPlayer player, ShipEntity ship, List<ShipEntity> others, AABB start, Vec3 delta) {
		if (bodyLeg(player, ship, others, start, Vec3.ZERO, delta)) {
			return true;
		}
		Vec3 vertical = new Vec3(0.0, delta.y, 0.0);
		Vec3 across = new Vec3(delta.x, 0.0, delta.z);
		if (delta.lengthSqr() > DETOUR_LIMIT * DETOUR_LIMIT || vertical.lengthSqr() == 0.0 || across.lengthSqr() == 0.0) {
			return false;
		}
		return bodyLeg(player, ship, others, start, Vec3.ZERO, vertical) && bodyLeg(player, ship, others, start, vertical, across)
			|| bodyLeg(player, ship, others, start, Vec3.ZERO, across) && bodyLeg(player, ship, others, start, across, vertical);
	}

	/**
	 * Jambe de {@link #bodyClear} : le corps {@code start} décalé de {@code offset} avance de {@code delta} (repère local) sans toucher
	 * une forme que {@code start} ne recoupait pas. Poses courantes : la descente se joue dans le tick. Jeu {@link #GROUP_SLACK} contre
	 * les membres du groupe du vaisseau, comme les autres balayages.
	 */
	private static boolean bodyLeg(ServerPlayer player, ShipEntity ship, List<ShipEntity> others, AABB start, Vec3 offset, Vec3 delta) {
		if (delta.lengthSqr() == 0.0) {
			return true;
		}
		sweptBlocks += delta.length();
		ShipTransform pose = ship.getTransform();
		Vec3 worldDelta = pose.toWorldDir(delta);
		SweptObb.Obb from = SweptObb.Obb.ofLocal(pose, start, null);
		SweptObb.Obb moving = from.moved(pose.toWorldDir(offset));
		SweptObb world = new SweptObb(from, moving, worldDelta);
		for (VoxelShape shape : ship.level().getBlockCollisions(player, moving.bounds().expandTowards(worldDelta))) {
			world.accept(shape);
		}
		if (world.first() <= 1.0) {
			return false;
		}
		ShipCluster group = ship.dock().cluster();
		for (ShipEntity other : others) {
			examinedShips++;
			ShipTransform frame = other.getTransform();
			// La boîte de départ est déjà réduite du jeu de contact : reste celui d'un membre du groupe.
			AABB body = start.deflate(shipShrink(group, other, AttachSettings.contactSlack) - AttachSettings.contactSlack);
			SweptObb.Obb otherFrom = SweptObb.Obb.ofLocal(pose, body, frame);
			SweptObb.Obb otherMoving = otherFrom.moved(frame.toLocalDir(pose.toWorldDir(offset)));
			Vec3 otherDelta = frame.toLocalDir(worldDelta);
			SweptObb contact = new SweptObb(otherFrom, otherMoving, otherDelta);
			ShipLocalCollider.forEachShape(other.getStorage(), otherMoving.bounds().expandTowards(otherDelta), (pos, state, shape) -> {
				contact.accept(shape);
				return true;
			});
			if (contact.first() <= 1.0) {
				return false;
			}
		}
		return true;
	}

	/** La boîte monde recoupe un bloc d'un vaisseau autre que {@code carrier} (contacts de surface exclus). */
	private static boolean overlapsOtherShip(Level level, @Nullable ShipEntity carrier, AABB box) {
		ShipManager ships = ShipManager.get(level);
		if (!ships.anyIntersecting(box)) {
			return false;
		}
		for (ShipEntity ship : ships.intersecting(box)) {
			if (ship != carrier && !ship.isUnreadable()) {
				SweptObb.Obb obb = SweptObb.Obb.of(ship.getTransform(), box);
				boolean[] hit = {false};
				ShipLocalCollider.forEachShape(ship.getStorage(), obb.bounds(), (pos, state, shape) -> {
					hit[0] = obb.overlaps(shape);
					return !hit[0];
				});
				if (hit[0]) {
					return true;
				}
			}
		}
		return false;
	}

	/**
	 * Pieds monde d'un joueur qui reprend la physique vanilla : sortis des blocs du monde, puis de ceux de chaque vaisseau (porteur
	 * compris), que la boîte recoupe de moins de {@link #SETTLE_LIMIT} (vers le côté le plus proche qui n'entre dans aucun autre
	 * bloc) ; inchangés sinon (même instance). Un bloc recoupé plus profondément (posé sur le joueur) reste, comme chez vanilla ;
	 * un recouvrement de moins de {@link #EPSILON} (pieds posés sur un plancher, aux arrondis près) est un simple contact.
	 */
	public static Vec3 settle(ServerPlayer player, Vec3 feet) {
		Vec3 out = feet;
		AABB box = box(player, out);
		AABB inner = box.deflate(EPSILON);
		List<AABB> shallow = new ArrayList<>(2);
		for (VoxelShape shape : player.level().getBlockCollisions(player, inner)) {
			for (AABB part : shape.toAabbs()) {
				if (part.intersects(inner) && depth(box, part) <= SETTLE_LIMIT) {
					shallow.add(part);
				}
			}
		}
		for (Vec3 push : pushes(box, shallow)) {
			if (!newOverlap(player, box, box.move(push))) {
				out = out.add(push);
				break;
			}
		}
		ShipManager ships = ShipManager.get(player.level());
		if (ships.anyIntersecting(box(player, out))) {
			for (ShipEntity ship : ships.intersecting(box(player, out))) {
				if (ship.isUnreadable()) {
					continue;
				}
				box = box(player, out);
				ShipTransform pose = ship.getTransform();
				SweptObb.Obb obb = SweptObb.Obb.of(pose, box.deflate(EPSILON));
				AABB local = pose.toLocalAabb(box);
				List<AABB> parts = new ArrayList<>(2);
				ShipLocalCollider.forEachShape(ship.getStorage(), obb.bounds(), (pos, state, shape) -> {
					for (AABB part : shape.toAabbs()) {
						if (obb.overlaps(part.minX, part.minY, part.minZ, part.maxX, part.maxY, part.maxZ) && depth(local, part) <= SETTLE_LIMIT) {
							parts.add(part);
						}
					}
					return true;
				});
				// Sortie selon un axe du vaisseau : la boîte locale englobante a les projections exactes de la boîte sur ces axes.
				for (Vec3 localPush : pushes(local, parts)) {
					Vec3 worldPush = pose.toWorldDir(localPush);
					if (!newOverlap(player, box, box.move(worldPush))) {
						out = out.add(worldPush);
						break;
					}
				}
			}
		}
		return out;
	}

	private static AABB box(ServerPlayer player, Vec3 feet) {
		return AttachFrames.box(player.getBbWidth(), player.getBbHeight(), feet);
	}

	/**
	 * Sorties selon les axes de {@code box} hors de toutes les boîtes {@code parts} (au plus {@link #SETTLE_LIMIT}, plus le
	 * recouvrement vanilla), de la plus courte à la plus longue ; aucune s'il n'y a rien à sortir.
	 */
	private static List<Vec3> pushes(AABB box, List<AABB> parts) {
		List<Vec3> pushes = new ArrayList<>(parts.isEmpty() ? 0 : 6);
		if (parts.isEmpty()) {
			return pushes;
		}
		for (int axis = 0; axis < 3; axis++) {
			for (int sign = -1; sign <= 1; sign += 2) {
				double push = 0.0;
				for (AABB part : parts) {
					push = Math.max(push, penetration(box, part, axis, sign));
				}
				if (push <= SETTLE_LIMIT) {
					double offset = sign * (push + EPSILON);
					pushes.add(new Vec3(axis == 0 ? offset : 0.0, axis == 1 ? offset : 0.0, axis == 2 ? offset : 0.0));
				}
			}
		}
		pushes.sort((a, b) -> Double.compare(a.lengthSqr(), b.lengthSqr()));
		return pushes;
	}

	/** Vrai si {@code after} recoupe un bloc du monde ou d'un vaisseau que {@code before} ne recoupait pas (au-delà de {@link #EPSILON}). */
	private static boolean newOverlap(ServerPlayer player, AABB beforeBox, AABB afterBox) {
		AABB before = beforeBox.deflate(EPSILON);
		AABB after = afterBox.deflate(EPSILON);
		for (VoxelShape shape : player.level().getBlockCollisions(player, after)) {
			if (touchesNew(shape, before, after)) {
				return true;
			}
		}
		ShipManager ships = ShipManager.get(player.level());
		if (ships.anyIntersecting(after)) {
			for (ShipEntity ship : ships.intersecting(after)) {
				if (!ship.isUnreadable() && shipTouchesNew(ship, before, after)) {
					return true;
				}
			}
		}
		return false;
	}

	/** Une partie de la forme recoupe {@code after} sans que {@code before} en recoupe aucune. */
	private static boolean touchesNew(VoxelShape shape, AABB before, AABB after) {
		boolean[] oldHit = {false};
		boolean[] newHit = {false};
		shape.forAllBoxes((x0, y0, z0, x1, y1, z1) -> {
			oldHit[0] |= before.intersects(x0, y0, z0, x1, y1, z1);
			newHit[0] |= after.intersects(x0, y0, z0, x1, y1, z1);
		});
		return newHit[0] && !oldHit[0];
	}

	/** Comme {@link #touchesNew}, pour les blocs d'un vaisseau (boîtes orientées dans son repère, exactes). */
	private static boolean shipTouchesNew(ShipEntity ship, AABB before, AABB after) {
		ShipTransform pose = ship.getTransform();
		SweptObb.Obb oldBox = SweptObb.Obb.of(pose, before);
		SweptObb.Obb newBox = SweptObb.Obb.of(pose, after);
		boolean[] hit = {false};
		ShipLocalCollider.forEachShape(ship.getStorage(), newBox.bounds(), (pos, state, shape) -> {
			if (newBox.overlaps(shape) && !oldBox.overlaps(shape)) {
				hit[0] = true;
				return false;
			}
			return true;
		});
		return hit[0];
	}

	/** Profondeur de recouvrement : la plus petite sortie, toutes directions confondues. */
	private static double depth(AABB box, AABB part) {
		double depth = Double.MAX_VALUE;
		for (int axis = 0; axis < 3; axis++) {
			depth = Math.min(depth, Math.min(penetration(box, part, axis, 1), penetration(box, part, axis, -1)));
		}
		return depth;
	}

	/** Distance à parcourir selon l'axe ({@code 0, 1, 2} pour x, y, z) dans le sens {@code sign} pour sortir de {@code part}. */
	private static double penetration(AABB box, AABB part, int axis, int sign) {
		double boxMin = axis == 0 ? box.minX : axis == 1 ? box.minY : box.minZ;
		double boxMax = axis == 0 ? box.maxX : axis == 1 ? box.maxY : box.maxZ;
		double partMin = axis == 0 ? part.minX : axis == 1 ? part.minY : part.minZ;
		double partMax = axis == 0 ? part.maxX : axis == 1 ? part.maxY : part.maxZ;
		return Math.max(0.0, sign > 0 ? partMax - boxMin : boxMax - partMin);
	}

	/**
	 * Pose d'un autre vaisseau au tick (fractionnaire) {@code tick} : la courante si c'est ce tick-ci ou s'il a été téléporté depuis
	 * (il est jugé où il est) ; sinon interpolée dans son historique ; si l'historique ne remonte pas jusque-là (vaisseau scindé ou
	 * chargé depuis), sa plus ancienne pose connue remontée avec sa vitesse et sa vitesse angulaire, pas immobile.
	 */
	static ShipTransform poseAt(ShipEntity ship, double tick, long now) {
		if (tick >= now || ship.teleportedSince(tick)) {
			return ship.getTransform();
		}
		ShipPoseHistory history = ship.poseHistory();
		ShipPoseHistory.Entry oldest = history.oldest();
		if (oldest != null && oldest.tick() <= tick) {
			ShipTransform pose = history.at(tick);
			return pose != null ? pose : ship.getTransform();
		}
		if (oldest == null) {
			return extrapolated(ship.getTransform(), ship.getVelocity(), ship.getAngularVelocity(), (tick - now) * ShipPhysics.TICK_SECONDS);
		}
		return extrapolated(oldest.pose(), oldest.velocity(), oldest.angularVelocity(), (tick - oldest.tick()) * ShipPhysics.TICK_SECONDS);
	}

	/** Pose {@code pose} avancée de {@code seconds} (négatif : en arrière) à vitesse et vitesse angulaire (monde) constantes. */
	private static ShipTransform extrapolated(ShipTransform pose, Vector3dc velocity, Vector3dc angularVelocity, double seconds) {
		Vector3d position = new Vector3d(velocity).mul(seconds).add(pose.position());
		Quaterniond rotation = new Quaterniond(pose.rotation());
		double speed = angularVelocity.length();
		if (speed > 0.0) {
			rotation.premul(new Quaterniond().rotationAxis(speed * seconds, angularVelocity.x() / speed, angularVelocity.y() / speed,
				angularVelocity.z() / speed));
		}
		return new ShipTransform(position, rotation, pose.centerOfMass());
	}
}
