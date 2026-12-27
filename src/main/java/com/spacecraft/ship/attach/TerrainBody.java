package com.spacecraft.ship.attach;

import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.Direction;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Corps d'un joueur parmi les blocs du monde qui l'entourent (docs/TRAVERSEE_DESIGN.md) : une boîte droite dans un vaisseau, donc penchée
 * dans le monde, contre des boîtes droites dans le monde. Théorème de l'axe séparateur sur les 15 axes : exact quelle que soit
 * l'inclinaison, comme {@link SweptObb}, mais un bloc déjà recoupé n'est pas ignoré : il n'arrête que ce qui y enfonce davantage. Le corps
 * peut en sortir ou le longer, jamais le traverser : sa plus petite sortie ne grandit pas.
 *
 * <p>Pur (aucun {@code Level}) hors de la collecte des blocs, faite une fois à la construction. Le client et le serveur s'en servent avec
 * la même pose, donc pour le même résultat.
 */
public final class TerrainBody {
	/** Jeu (blocs) sous lequel un recouvrement est un contact de surface ({@code 1e-7} de vanilla). */
	static final double SKIN = 1.0E-7;
	/** Composante d'un déplacement unitaire vers un bloc sous laquelle il le longe. */
	private static final double ALONG = 1.0E-9;
	/**
	 * Enfoncement (blocs) au-delà duquel un corps ne peut plus que s'éloigner du milieu du bloc : un peu moins de la demi-largeur d'un
	 * joueur, sous laquelle l'un au moins des blocs d'un mur a sa plus petite sortie hors du mur.
	 */
	private static final double DEEP = 0.25;
	/** Glissements successifs d'un déplacement porté (un par bloc touché). */
	private static final int SLIDES = 4;
	private static final int PUSHES = 8;
	/** Contacts essayés par axe pour une place droite ({@link #uprightPlace}), 0 compris : assez pour des dalles et des escaliers à portée. */
	private static final int CONTACTS = 13;
	/** Part (au carré) de la poussée d'un bloc du monde que le vaisseau laisse passer, sous laquelle le corps est coincé entre les deux. */
	private static final double WEDGED = 0.1;
	private static final Vec3[] UNIT = {new Vec3(1.0, 0.0, 0.0), new Vec3(0.0, 1.0, 0.0), new Vec3(0.0, 0.0, 1.0)};

	/** Blocs du monde : {@code minX, minY, minZ, maxX, maxY, maxZ} de chaque boîte. */
	private final double[] parts;
	private final int count;
	/** Axes du corps dans le monde. */
	private final Vec3[] axes;
	/** Axes séparateurs, unitaires, et rayon du corps (réduit du jeu) sur chacun. */
	private final Vec3[] separating;
	private final double[] reach;
	private final @Nullable ShipTransform pose;
	/** Dernier contact trouvé par {@link #sweep} ou {@link #deepest} : normale unitaire, du bloc vers le corps. */
	private @Nullable Vec3 normal;
	/** Dernier bloc qui a arrêté un pas horizontal ({@link #limit}) : sa normale dans le repère du corps. */
	private @Nullable Vec3 wall;

	/**
	 * @param pose vaisseau dans le repère duquel {@code box} est droite, ou null si elle l'est dans le monde
	 * @param box  boîte du corps, dont seules les dimensions comptent
	 * @param area zone du monde où le corps va se déplacer
	 */
	TerrainBody(CollisionGetter level, @Nullable ShipTransform pose, AABB box, AABB area) {
		this.pose = pose;
		double[] found = new double[48];
		int n = 0;
		for (VoxelShape shape : level.getBlockCollisions(null, area)) {
			List<AABB> boxes = shape.toAabbs();
			for (int i = 0; i < boxes.size(); i++) {
				AABB part = boxes.get(i);
				if (6 * n + 6 > found.length) {
					found = Arrays.copyOf(found, 2 * found.length);
				}
				found[6 * n] = part.minX;
				found[6 * n + 1] = part.minY;
				found[6 * n + 2] = part.minZ;
				found[6 * n + 3] = part.maxX;
				found[6 * n + 4] = part.maxY;
				found[6 * n + 5] = part.maxZ;
				n++;
			}
		}
		this.parts = found;
		this.count = n;
		this.axes = pose == null ? UNIT : new Vec3[] {pose.toWorldDir(UNIT[0]), pose.toWorldDir(UNIT[1]), pose.toWorldDir(UNIT[2])};
		if (n == 0) {
			this.separating = UNIT;
			this.reach = new double[3];
			return;
		}
		Vec3[] kept = new Vec3[15];
		int m = 0;
		for (Vec3 axis : UNIT) {
			kept[m++] = axis;
		}
		if (pose != null) {
			for (Vec3 axis : axes) {
				m = keep(kept, m, axis);
			}
			for (Vec3 a : UNIT) {
				for (Vec3 b : axes) {
					Vec3 cross = a.cross(b);
					double length = cross.length();
					if (length > 1.0E-6) {
						m = keep(kept, m, cross.scale(1.0 / length));
					}
				}
			}
		}
		double hx = box.getXsize() / 2.0 - SKIN;
		double hy = box.getYsize() / 2.0 - SKIN;
		double hz = box.getZsize() / 2.0 - SKIN;
		this.separating = Arrays.copyOf(kept, m);
		this.reach = new double[m];
		for (int i = 0; i < m; i++) {
			Vec3 axis = kept[i];
			reach[i] = Math.abs(axis.dot(axes[0])) * hx + Math.abs(axis.dot(axes[1])) * hy + Math.abs(axis.dot(axes[2])) * hz;
		}
	}

	/** Ajoute un axe séparateur, sauf s'il est déjà là (au signe près) : un vaisseau tourné autour d'un seul axe en répète beaucoup. */
	private static int keep(Vec3[] kept, int count, Vec3 axis) {
		for (int i = 0; i < count; i++) {
			if (Math.abs(kept[i].dot(axis)) > 1.0 - 1.0E-14) {
				return count;
			}
		}
		kept[count] = axis;
		return count + 1;
	}

	/** Aucun bloc du monde dans la zone. */
	boolean isEmpty() {
		return count == 0;
	}

	/** Normale (repère du corps) du dernier bloc qui a arrêté un pas horizontal, ou null. */
	@Nullable Vec3 wall() {
		return wall;
	}

	/** Hauteurs (repère du corps) du sommet des blocs au-dessus de {@code base} : marches que le corps pourrait monter. */
	double[] topsAbove(double base) {
		double[] tops = new double[count];
		for (int i = 0; i < count; i++) {
			AABB part = new AABB(parts[6 * i], parts[6 * i + 1], parts[6 * i + 2], parts[6 * i + 3], parts[6 * i + 4], parts[6 * i + 5]);
			tops[i] = (pose == null ? part : pose.toLocalAabb(part)).maxY - base;
		}
		return tops;
	}

	private Vec3 world(AABB box) {
		return pose == null ? box.getCenter() : pose.toWorld(box.getCenter());
	}

	/** Le corps, en {@code box} (repère de {@link #pose}), recoupe-t-il un bloc du monde (contacts de surface exclus) ? */
	public boolean touches(AABB box) {
		return count > 0 && deepest(world(box)) > 0.0;
	}

	/** Le corps recoupe-t-il en {@code after} un bloc qu'il ne recoupait pas en {@code before} ? */
	boolean touchesNew(AABB before, AABB after) {
		Vec3 from = world(before);
		Vec3 to = world(after);
		for (int i = 0; i < count; i++) {
			if (depth(to, i) > 0.0 && !(depth(from, i) > 0.0)) {
				return true;
			}
		}
		return false;
	}

	/** Part de {@code distance} (signée) que le corps, en {@code box}, parcourt le long de son axe {@code axis} avant un bloc du monde. */
	double limit(AABB box, Direction.Axis axis, double distance) {
		if (count == 0 || distance == 0.0) {
			return distance;
		}
		Vec3 delta = axes[axis.ordinal()].scale(distance);
		double t = sweep(world(box), delta);
		if (t >= 1.0) {
			return distance;
		}
		if (axis != Direction.Axis.Y) {
			wall = pose == null ? normal : pose.toLocalDir(normal);
		}
		double allowed = distance * t;
		return Math.abs(allowed) < 1.0E-9 ? 0.0 : allowed;
	}

	/**
	 * Fraction de {@code delta} que le corps, centré en {@code center}, parcourt avant de toucher un bloc ({@code 1} : tout), au contact
	 * exact. {@link #normal} : celle du bloc qui l'arrête, null s'il n'y en a pas.
	 */
	private double sweep(Vec3 center, Vec3 delta) {
		normal = null;
		double length = delta.length();
		if (length < 1.0E-12) {
			return 1.0;
		}
		double best = 1.0;
		for (int i = 0; i < count; i++) {
			double enter = Double.NEGATIVE_INFINITY;
			double exit = Double.POSITIVE_INFINITY;
			double shallowest = Double.POSITIVE_INFINITY;
			Vec3 hit = null;
			Vec3 out = null;
			for (int k = 0; k < separating.length && enter < exit; k++) {
				Vec3 axis = separating[k];
				double p = offset(center, i, axis);
				double r = reach[k] + extent(i, axis);
				double v = axis.dot(delta);
				double depth = r - Math.abs(p);
				if (depth < shallowest) {
					shallowest = depth;
					out = p < 0.0 ? axis.scale(-1.0) : axis;
				}
				if (Math.abs(v) <= ALONG * length) {
					if (depth <= 0.0) {
						exit = Double.NEGATIVE_INFINITY;
					}
					continue;
				}
				double a = (-r - p) / v;
				double b = (r - p) / v;
				double in = Math.min(a, b);
				if (in > enter) {
					enter = in;
					hit = v > 0.0 ? axis.scale(-1.0) : axis;
				}
				exit = Math.min(exit, Math.max(a, b));
			}
			if (!(enter < exit) || !(exit > 0.0)) {
				continue;
			}
			if (shallowest > 0.0) {
				// Déjà recoupé : arrêté seulement s'il s'y enfonce.
				if (out.dot(delta) < -ALONG * length) {
					normal = out;
					return 0.0;
				}
				if (shallowest > DEEP && delta.dot(new Vec3(offset(center, i, UNIT[0]), offset(center, i, UNIT[1]), offset(center, i, UNIT[2]))) < 0.0) {
					// À cheval sur deux blocs, la plus petite sortie de chacun peut être vers l'autre : il ne va pas vers leur milieu.
					normal = delta.scale(-1.0 / length);
					return 0.0;
				}
				continue;
			}
			if (hit == null || enter >= best) {
				continue;
			}
			// Le corps réduit du jeu entrerait en enter : arrêté du jeu avant, là où le vrai corps touche.
			double t = Math.max(0.0, enter - SKIN / Math.abs(hit.dot(delta)));
			if (t < best) {
				best = t;
				normal = hit;
			}
		}
		return best;
	}

	/** Enfoncement du corps centré en {@code center} dans le bloc {@code i} : plus petite sortie, négative ou nulle s'il est dehors. */
	private double depth(Vec3 center, int i) {
		double shallowest = Double.POSITIVE_INFINITY;
		for (int k = 0; k < separating.length && shallowest > 0.0; k++) {
			shallowest = Math.min(shallowest, reach[k] + extent(i, separating[k]) - Math.abs(offset(center, i, separating[k])));
		}
		return shallowest;
	}

	/** Plus grand enfoncement parmi les blocs, 0 si le corps est libre ; {@link #normal} : sa sortie. */
	private double deepest(Vec3 center) {
		normal = null;
		double worst = 0.0;
		for (int i = 0; i < count; i++) {
			double shallowest = Double.POSITIVE_INFINITY;
			Vec3 out = null;
			for (int k = 0; k < separating.length && shallowest > worst; k++) {
				Vec3 axis = separating[k];
				double p = offset(center, i, axis);
				double depth = reach[k] + extent(i, axis) - Math.abs(p);
				if (depth < shallowest) {
					shallowest = depth;
					out = p < 0.0 ? axis.scale(-1.0) : axis;
				}
			}
			if (shallowest > worst) {
				worst = shallowest;
				normal = out;
			}
		}
		return worst;
	}

	private double offset(Vec3 center, int i, Vec3 axis) {
		return axis.x * (center.x - (parts[6 * i] + parts[6 * i + 3]) / 2.0) + axis.y * (center.y - (parts[6 * i + 1] + parts[6 * i + 4]) / 2.0)
			+ axis.z * (center.z - (parts[6 * i + 2] + parts[6 * i + 5]) / 2.0);
	}

	private double extent(int i, Vec3 axis) {
		return (Math.abs(axis.x) * (parts[6 * i + 3] - parts[6 * i]) + Math.abs(axis.y) * (parts[6 * i + 4] - parts[6 * i + 1])
			+ Math.abs(axis.z) * (parts[6 * i + 5] - parts[6 * i + 2])) / 2.0;
	}

	/** Centre libre le plus proche, par sorties successives du bloc le plus enfoncé, à {@code max} blocs au plus ; null à défaut. */
	private @Nullable Vec3 pushOut(Vec3 center, double max) {
		Vec3 at = center;
		for (int i = 0; i < PUSHES; i++) {
			double depth = deepest(at);
			if (depth <= 0.0) {
				return at;
			}
			at = at.add(normal.scale(depth + SKIN));
			if (at.distanceToSqr(center) > max * max) {
				return null;
			}
		}
		return deepest(at) <= 0.0 ? at : null;
	}

	/** Centre atteint depuis {@code center} (libre) sur {@code delta}, en glissant le long des blocs touchés. */
	private Vec3 slide(Vec3 center, Vec3 delta) {
		Vec3 at = center;
		Vec3 rest = delta;
		Vec3 previous = null;
		for (int i = 0; i < SLIDES; i++) {
			double t = sweep(at, rest);
			at = at.add(rest.scale(t));
			Vec3 wall = normal;
			if (wall == null) {
				return at;
			}
			rest = rest.scale(1.0 - t);
			rest = rest.subtract(wall.scale(rest.dot(wall)));
			if (previous != null && rest.dot(previous) < 0.0) {
				// Coincé entre deux blocs : le long de leur arête seulement.
				Vec3 edge = previous.cross(wall);
				rest = edge.lengthSqr() < 1.0E-12 ? Vec3.ZERO : edge.scale(rest.dot(edge) / edge.lengthSqr());
			}
			previous = wall;
		}
		return at;
	}

	/**
	 * Le vaisseau passe de la pose {@code from} à la pose {@code to} et porte le corps {@code box} (repère local, libre avant). S'il
	 * l'amène contre un bloc du monde, ce bloc le retient : déplacement local à lui ajouter pour qu'il reste dehors, {@link Vec3#ZERO} si
	 * rien ne le gêne, null si aucune place ne convient (coincé entre le vaisseau et la roche).
	 *
	 * <p>Le corps prend d'abord sa nouvelle orientation, sorti des blocs qu'elle recoupe ; il est ensuite balayé dans le monde jusqu'à sa
	 * nouvelle place, en glissant le long des blocs. Le déplacement local obtenu est balayé contre les blocs du vaisseau, et glisse le long
	 * d'eux s'ils le gênent ({@link #squeeze}).
	 */
	public static @Nullable Vec3 carry(CollisionGetter level, ShipBlockStorage storage, ShipTransform from, ShipTransform to, AABB box) {
		if (from == to || from.position().equals(to.position()) && from.rotation().equals(to.rotation())
			&& from.centerOfMass().equals(to.centerOfMass())) {
			return Vec3.ZERO;
		}
		return carry(level, storage, from, box, to, box);
	}

	/** Comme {@link #carry(CollisionGetter, ShipBlockStorage, ShipTransform, ShipTransform, AABB)}, le corps parti de {@code before} à bord. */
	static @Nullable Vec3 carry(CollisionGetter level, ShipBlockStorage storage, ShipTransform from, AABB before, ShipTransform to, AABB box) {
		if (tooFar(from, before, to, box)) {
			// Vaisseau téléporté : pas un trajet.
			return Vec3.ZERO;
		}
		Vec3 start = from.toWorld(before.getCenter());
		Vec3 end = to.toWorld(box.getCenter());
		AABB area = from.toWorldAabb(before).minmax(to.toWorldAabb(box)).inflate(AttachSettings.terrainPush);
		TerrainBody body = new TerrainBody(level, to, box, area);
		if (body.isEmpty()) {
			return Vec3.ZERO;
		}
		Vec3 turned = body.pushOut(start, AttachSettings.terrainPush);
		if (turned == null) {
			return null;
		}
		Vec3 kept = body.slide(turned, end.subtract(turned));
		if (kept.distanceToSqr(end) < SKIN * SKIN) {
			return Vec3.ZERO;
		}
		AABB reached = to.toWorldAabb(box).move(kept.subtract(end));
		if (!area.minmax(reached).equals(area)) {
			// Glissé hors de la zone où les blocs sont connus.
			return null;
		}
		Vec3 local = to.toLocalDir(kept.subtract(end));
		Vec3 moved = ShipLocalCollider.collide(storage, box, local, 0.0F, false).movement();
		return moved.equals(local) ? moved : body.squeeze(storage, box, moved, kept, area);
	}

	/** De la pose {@code from} à la pose {@code to}, le corps {@code box} va-t-il trop loin pour y être porté ? */
	public static boolean tooFar(ShipTransform from, ShipTransform to, AABB box) {
		return tooFar(from, box, to, box);
	}

	static boolean tooFar(ShipTransform from, AABB before, ShipTransform to, AABB box) {
		return from.toWorld(before.getCenter()).distanceToSqr(to.toWorld(box.getCenter())) > AttachSettings.terrainCarryLimit * AttachSettings.terrainCarryLimit;
	}

	/**
	 * Le vaisseau gêne le recul du corps (pont qui monte derrière lui, cloison) : arrivé en {@code box} + {@code moved}, encore dans un bloc
	 * du monde, il en sort le long du vaisseau. Déplacement local total, ou null s'il est coincé entre les deux, ou si un bloc du monde sépare
	 * sa place de {@code kept}, atteinte depuis la précédente.
	 */
	private @Nullable Vec3 squeeze(ShipBlockStorage storage, AABB box, Vec3 moved, Vec3 kept, AABB area) {
		for (int i = 0; i < PUSHES; i++) {
			AABB at = box.move(moved);
			Vec3 center = world(at);
			double depth = deepest(center);
			if (depth <= 0.0) {
				boolean known = area.minmax(pose.toWorldAabb(at)).equals(area);
				return known && sweep(kept, center.subtract(kept)) >= 1.0 ? moved : null;
			}
			Vec3 out = pose.toLocalDir(normal);
			ShipLocalCollider.Result blocked = ShipLocalCollider.collide(storage, at, out.scale(depth), 0.0F, false);
			out = new Vec3(blocked.x() ? 0.0 : out.x, blocked.y() ? 0.0 : out.y, blocked.z() ? 0.0 : out.z);
			double open = out.lengthSqr();
			if (open < WEDGED) {
				return null;
			}
			moved = moved.add(ShipLocalCollider.collide(storage, at, out.scale((depth + SKIN) / open), 0.0F, false).movement());
		}
		return null;
	}

	/**
	 * Pieds monde d'un joueur debout dans le monde, au plus près de {@code feet}, libre des blocs du monde et de ceux du vaisseau quitté
	 * ({@code storage} à la pose {@code pose}, null s'il n'existe plus) au critère de l'écrasement ({@link HullGuard} : boîte locale
	 * englobante). Sa boîte touche encore {@code body}, son corps à bord : libres tous les deux, aucune paroi ne les sépare. Null s'il n'y
	 * en a pas à {@link AttachSettings#uprightPush} blocs, si {@code body} est déjà dans un bloc du monde (la place la plus proche peut
	 * alors être de l'autre côté), ou si la recherche dépasse {@link AttachSettings#uprightTests} (décor très découpé).
	 *
	 * <p>La place la plus proche a chaque coordonnée inchangée, ou au contact d'un bloc du monde : ces combinaisons sont essayées, seulement
	 * quand {@code feet} n'est pas libre. De chacune, si le vaisseau y gêne encore, le joueur s'en écarte en ligne droite ({@link Hull}).
	 */
	public static @Nullable Vec3 uprightPlace(CollisionGetter level, @Nullable ShipBlockStorage storage, float width, float height, Vec3 feet,
		ShipTransform pose, AABB body) {
		AABB box = AttachFrames.box(width, height, feet);
		TerrainBody upright = new TerrainBody(level, null, box, box.inflate(AttachSettings.uprightPush));
		boolean free = upright.isFree(box);
		if (free && (storage == null || ShipLocalCollider.isFree(storage, pose.toLocalAabb(box)))) {
			return feet;
		}
		if (!isFree(level, pose, body)) {
			return null;
		}
		double[] xs = free ? new double[1] : upright.contacts(0, box.minX, box.maxX);
		double[] ys = free ? new double[1] : upright.contacts(1, box.minY, box.maxY);
		double[] zs = free ? new double[1] : upright.contacts(2, box.minZ, box.maxZ);
		Hull hull = storage == null ? null : new Hull(storage, pose, box);
		SweptObb.Obb aboard = SweptObb.Obb.ofLocal(pose, body, null);
		Vec3 best = null;
		double bestDistance = AttachSettings.uprightPush * AttachSettings.uprightPush;
		int tests = AttachSettings.uprightTests;
		for (double x : xs) {
			for (double y : ys) {
				for (double z : zs) {
					Vec3 move = new Vec3(x, y, z);
					if (move.lengthSqr() >= bestDistance) {
						// Du plus proche au plus loin sur chaque axe.
						break;
					}
					tests -= upright.count;
					if (tests < 0) {
						return best == null ? null : feet.add(best);
					}
					if (!upright.isFree(box.move(move))) {
						continue;
					}
					if (hull != null) {
						tests -= hull.cost();
						move = hull.clear(upright, aboard, box, move, bestDistance);
					} else if (!reaches(aboard, box.move(move))) {
						move = null;
					}
					if (move != null) {
						best = move;
						bestDistance = move.lengthSqr();
					}
				}
			}
		}
		return best == null ? null : feet.add(best);
	}

	/** Le corps {@code body}, droit dans le vaisseau à la pose {@code pose}, ne recoupe aucun bloc du monde (jeu de contact exclu). */
	public static boolean isFree(CollisionGetter level, ShipTransform pose, AABB body) {
		AABB inner = body.deflate(AttachSettings.contactSlack);
		return !new TerrainBody(level, pose, inner, pose.toWorldAabb(inner)).touches(inner);
	}

	/**
	 * Le corps {@code body}, droit dans le vaisseau à la pose {@code pose}, sorti des blocs du monde qu'il recoupe : boîte locale, ou null. Elle
	 * touche encore {@code upright}, boîte droite du joueur dans le monde, libre : libres toutes les deux, aucune paroi ne les sépare.
	 */
	static @Nullable AABB beside(CollisionGetter level, ShipTransform pose, AABB body, AABB upright) {
		Vec3 center = pose.toWorld(body.getCenter());
		Vec3 out = new TerrainBody(level, pose, body, pose.toWorldAabb(body).inflate(AttachSettings.terrainPush)).pushOut(center, AttachSettings.terrainPush);
		AABB moved = out == null ? null : body.move(pose.toLocalDir(out.subtract(center)));
		return moved != null && reaches(SweptObb.Obb.ofLocal(pose, moved, null), upright) ? moved : null;
	}

	private static boolean reaches(SweptObb.Obb aboard, AABB at) {
		return aboard.overlaps(at.minX, at.minY, at.minZ, at.maxX, at.maxY, at.maxZ);
	}

	/** Déplacements selon l'axe du monde {@code axis} qui mettent l'intervalle {@code [min, max]} au contact d'un bloc, et 0 : les plus courts. */
	private double[] contacts(int axis, double min, double max) {
		double[] nearest = new double[CONTACTS];
		int n = 1;
		for (int i = 0; i < 2 * count; i++) {
			double offset = i < count ? parts[6 * i + 3 + axis] - min : parts[6 * (i - count) + axis] - max;
			double size = Math.abs(offset);
			if (size > AttachSettings.uprightPush || n == CONTACTS && size >= Math.abs(nearest[n - 1])) {
				continue;
			}
			int at = n;
			while (at > 0 && Math.abs(nearest[at - 1]) > size) {
				at--;
			}
			boolean known = false;
			for (int j = at - 1; j >= 0 && Math.abs(nearest[j]) == size && !known; j--) {
				known = nearest[j] == offset;
			}
			if (!known) {
				n = Math.min(n + 1, CONTACTS);
				System.arraycopy(nearest, at, nearest, at + 1, n - at - 1);
				nearest[at] = offset;
			}
		}
		return Arrays.copyOf(nearest, n);
	}

	/** La boîte {@code box}, droite dans le monde, ne recoupe-t-elle aucun bloc (contacts de surface exclus) ? Comme {@link #touches}, sans axes. */
	private boolean isFree(AABB box) {
		return !overlaps(parts, count, box.deflate(SKIN));
	}

	private static boolean overlaps(double[] parts, int count, AABB box) {
		for (int i = 0; i < 6 * count; i += 6) {
			if (ShipLocalCollider.intersects(parts, i, box)) {
				return true;
			}
		}
		return false;
	}

	/** Blocs du vaisseau quitté autour d'un joueur debout dans le monde, et les directions où il peut s'en écarter. */
	private static final class Hull {
		private final ShipTransform pose;
		private double[] parts = new double[48];
		private int count;
		/** Directions du monde : les faces du vaisseau, les mêmes à l'horizontale (posé au sol, il y reste), et la verticale. */
		private final List<Vec3> ways = new ArrayList<>(14);

		Hull(ShipBlockStorage storage, ShipTransform pose, AABB box) {
			this.pose = pose;
			ShipLocalCollider.forEachParts(storage, pose.toLocalAabb(box.inflate(AttachSettings.uprightPush)), (pos, state, found, n) -> {
				if (6 * (count + n) > parts.length) {
					parts = Arrays.copyOf(parts, Math.max(2 * parts.length, 6 * (count + n)));
				}
				System.arraycopy(found, 0, parts, 6 * count, 6 * n);
				count += n;
				return true;
			});
			for (Vec3 axis : UNIT) {
				Vec3 way = pose.toWorldDir(axis);
				Vec3 level = new Vec3(way.x, 0.0, way.z);
				for (double side = -1.0; side < 2.0; side += 2.0) {
					ways.add(way.scale(side));
					if (level.lengthSqr() > 1.0E-6) {
						ways.add(level.normalize().scale(side));
					}
				}
			}
			ways.add(UNIT[1]);
			ways.add(UNIT[1].scale(-1.0));
		}

		/** Coût d'un appel à {@link #clear}, en boîtes comparées. */
		int cost() {
			return count * ways.size();
		}

		/**
		 * Déplacement total, {@code move} compris, qui écarte la boîte {@code box} du vaisseau sans la mettre dans un bloc du monde ni la
		 * séparer de {@code aboard} : {@code move} s'il suffit, sinon le plus court, de moins de {@code max} (au carré). Null à défaut.
		 */
		@Nullable Vec3 clear(TerrainBody world, SweptObb.Obb aboard, AABB box, Vec3 move, double max) {
			AABB local = pose.toLocalAabb(box.move(move));
			if (!overlaps(parts, count, local.deflate(SKIN))) {
				return reaches(aboard, box.move(move)) ? move : null;
			}
			Vec3 best = null;
			for (Vec3 way : ways) {
				double distance = leave(local, pose.toLocalDir(way));
				Vec3 total = distance < 0.0 ? null : move.add(way.scale(distance));
				if (total != null && total.lengthSqr() < max && world.isFree(box.move(total)) && reaches(aboard, box.move(total))) {
					best = total;
					max = total.lengthSqr();
				}
			}
			return best;
		}

		/** Distance au bout de laquelle la boîte locale {@code box} ne recoupe plus le vaisseau dans la direction {@code way}, ou -1. */
		private double leave(AABB box, Vec3 way) {
			double distance = 0.0;
			for (int pass = 0; pass < PUSHES; pass++) {
				double start = distance;
				for (int i = 0; i < 6 * count; i += 6) {
					AABB at = box.move(way.scale(distance)).deflate(SKIN);
					if (ShipLocalCollider.intersects(parts, i, at)) {
						double out = Math.min(Math.min(leave(way.x, parts[i] - at.maxX, parts[i + 3] - at.minX),
							leave(way.y, parts[i + 1] - at.maxY, parts[i + 4] - at.minY)), leave(way.z, parts[i + 2] - at.maxZ, parts[i + 5] - at.minZ));
						distance += out + 10.0 * SKIN;
						if (distance > AttachSettings.uprightPush) {
							return -1.0;
						}
					}
				}
				if (distance == start) {
					return distance;
				}
			}
			return -1.0;
		}

		private static double leave(double way, double before, double after) {
			return way > 1.0E-9 ? after / way : way < -1.0E-9 ? before / way : Double.POSITIVE_INFINITY;
		}
	}
}
