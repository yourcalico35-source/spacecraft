package com.spacecraft.ship.attach;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.DoubleFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.CollisionGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.jspecify.annotations.Nullable;

/**
 * Géométrie des coques en mouvement face à un joueur non attaché (audit du 2026-12-05, 1.H2, sixième passage), pure : la même
 * physique côté client (poussée hors d'une coque, {@code ClientAttachment}) et côté serveur (rejeu de cette physique à la pose que
 * voyait le client, {@link HullGuard}).
 * <ul>
 *   <li>{@link #exits} : les six sorties de la boîte locale englobante hors des blocs du vaisseau ({@link ShipTransform#toLocalAabb},
 *       comme la poussée d'avant), la préférée d'abord : la plus courte, ou le haut s'il ne la dépasse pas de plus de
 *       {@link #UP_PREFERENCE} ({@link ShipLocalCollider#minimumTranslation}), puis les autres de la plus courte à la plus longue ;</li>
 *   <li>{@link #exit} : la première de ces sorties dont la translation, balayée, n'entre dans aucun nouveau bloc du monde
 *       ({@link WorldProbe}, septième passage : pas seulement la boîte d'arrivée, sans quoi une sortie de 0,7 bloc passait une vitre
 *       ou une porte, et une de 4 blocs un mur ou un plancher). Identique à la poussée d'avant quand la préférée est libre ; coincé
 *       entre une coque et un mur du monde, le joueur sort par le côté libre au lieu d'être poussé dans le mur (que vanilla
 *       refusait, tick après tick) ; sans côté libre, il reste où il est ;</li>
 *   <li>{@link #replay} : la coque qui avance sur un point du monde entre deux poses, un échantillon par tick entier quand l'écart
 *       dépasse 1,1 tick (huitième passage), le dernier à la pose d'arrivée ; à chacun, sortie libre qui ne traverse pas la coque
 *       ({@link #crossesHull} : écrasé contre le monde ou un vaisseau au repos, le joueur reste). Un saut de pose ne fait pas passer une paroi par
 *       dessus le joueur, et une coque qui avance de plus d'une demi-paroi ne le pousse pas à l'intérieur ;</li>
 *   <li>{@link #reachable} : le pas du joueur, de ce point à la position annoncée, ne fait aucun nouveau contact avec les blocs du
 *       vaisseau ({@link SweptObb}, boîte orientée exacte), en ligne droite ou, pour un pas court, en jambes dans l'ordre des axes
 *       de la physique vanilla ({@code Entity#collide} et la collision M1 : Y, puis X et Z ou Z et X, en axes locaux). Les formes que
 *       la boîte de départ recoupe déjà sont ignorées (règle vanilla) : seul un départ englouti, qu'aucune sortie ne libère, en
 *       profite.</li>
 * </ul>
 */
public final class HullPath {
	/** Recouvrement en deçà duquel deux boîtes se touchent sans se recouper, comme vanilla. */
	private static final double EPSILON = 1.0E-7;
	/** Le haut est préféré s'il ne dépasse pas la sortie la plus courte de plus de cette distance (blocs). */
	public static final double UP_PREFERENCE = 0.1;
	/**
	 * Écart de poses (ticks) au-delà duquel le rejeu échantillonne chaque tick entier (huitième passage : 1,5 avant) : un client honnête
	 * avance sa tête de lecture d'au plus 1 + 0,1 tick par tick ; au-delà, un client qui alternerait ses vues ferait sauter la coque
	 * d'un coup de plus d'un tick (seuils des éléments minces abaissés d'un tiers).
	 */
	public static final double SAMPLE_GAP = 1.1;
	/** Mouvement de la coque (blocs, repère local) en deçà duquel il est inconnu : seules valent les sorties qui s'éloignent de la coque. */
	static final double MOTION_EPSILON = 1.0E-4;
	/**
	 * Mouvement de la coque (blocs, repère local) au-delà duquel un recouvrement qu'il a créé est « arrivé » selon lui (dixième passage,
	 * B-1) : une coque éveillée qui se tasse d'un cent-millième sur le joueur est arrivée, elle ne le laisse pas coincé pour autant.
	 */
	static final double ARRIVAL_EPSILON = 1.0E-9;
	/** Une sortie suit le mouvement de la coque si elle fait avec lui un angle de moins de 60° (cosinus). */
	static final double ALONG_MOTION = 0.5;
	/** Composante d'un pas (blocs) en deçà de laquelle il n'avance pas selon cet axe (bruit de flottants). */
	private static final double STEP_EPSILON = 1.0E-6;
	/** Cosinus en deçà duquel une sortie va à rebours du mouvement de la coque (plus de 101° : elle traverserait une forme neuve). */
	static final double AGAINST_MOTION = -0.2;
	/** Échantillons au plus d'un rejeu (l'écart est déjà borné par le retard de pose toléré). */
	static final int MAX_SAMPLES = 80;
	/** Pas (blocs) jusqu'auquel les jambes sont essayées après la ligne droite. */
	public static final double LEG_LIMIT = CarrySweep.DETOUR_LIMIT;
	/** {@link Direction#values()}, une fois (la méthode copie le tableau à chaque appel). */
	private static final Direction[] DIRECTIONS = Direction.values();

	private HullPath() {
	}

	/** Blocs du monde : une boîte translatée en entre-t-elle dans un nouveau, en chemin ? */
	@FunctionalInterface
	public interface WorldProbe {
		/**
		 * Vrai si la boîte {@code start} translatée de {@code delta} (en ligne droite, tout le chemin, arrivée comprise) recoupe un
		 * bloc du monde que {@code start} ne recoupe pas (contacts de surface exclus).
		 */
		boolean entersNew(AABB start, Vec3 delta);
	}

	/** Monde vide (tests, ou quand seul le vaisseau compte). */
	public static final WorldProbe NO_WORLD = (start, delta) -> false;

	/**
	 * Mémoire de l'écrasement d'une boîte par un vaisseau (neuvième passage, BL-A et I-B), tenue tant que la boîte recoupe ses blocs :
	 * d'où venait la coque quand le recouvrement a commencé. Une coque arrêtée au contact ne dit plus rien par sa géométrie (un pont
	 * qui monte sous les pieds et un plancher descendu par-dessus la tête se ressemblent) : la mémoire le dit, aux échantillons
	 * suivants et à l'arrêt. Même règle chez le client ({@code ClientAttachment}) et chez le serveur ({@link HullGuard}).
	 * <ul>
	 *   <li>{@link #NONE} : la boîte ne recoupait pas le vaisseau ;</li>
	 *   <li>{@link #ARRIVED} : le recouvrement a commencé depuis le contrôle précédent, ses formes ne recoupant pas la boîte d'alors à
	 *       la pose d'alors (dixième passage : boîte exacte, poussée par une autre coque comprise ; un pas accepté dans le jeu compte
	 *       aussi, {@link #stepped}) ; sens {@code (x, y, z)} de la coque par rapport à la boîte (repère local, unitaire) : sorties et
	 *       pas le long de ce sens permis, à rebours refusés, de biais selon la règle statique ;</li>
	 *   <li>{@link #APPEARED} : le vaisseau est apparu sur la boîte (imprimé, restauré, chargé) : aucune sortie, aucun pas au travers
	 *       de ses formes (coincé) ;</li>
	 *   <li>{@link #CHANGED} : toutes les formes recoupées quand le recouvrement a commencé étaient sur des cases levées (ci-dessous) :
	 *       des formes sont apparues sur la boîte sans mouvement d'un vaisseau déjà là, avec preuve (dixième passage : porte ou trappe
	 *       qui se ferme, bloc posé), même sur un vaisseau en mouvement. Provisoire (onzième passage, B-10.1) : une forme d'une autre
	 *       case recoupée ensuite (la coque a bougé) est classée à son tour ({@link HullPath#classify}) ; jamais au travers d'elle sans
	 *       classement ;</li>
	 *   <li>{@link #UNKNOWN} : arrivée inconnue, sans preuve : la boîte recoupait déjà ces formes au contrôle précédent, ou il n'y en a
	 *       pas eu (mémoire perdue : reconnexion, attache ; nouveau venu ; vaisseau immobile sans preuve de changement). Dixième passage,
	 *       B-1 : dans le doute, coincé, comme {@link #APPEARED} ({@link #pinned}) : ni sortie ni pas au travers ; il se libère en
	 *       creusant, en meulant, ou quand le vaisseau s'en va, et suffoque en attendant. La règle vanilla (sans preuve) ou la règle
	 *       statique, qui ne savent pas de quel côté est la cabine, y faisaient entrer un joueur enfoncé dans un plancher posé.</li>
	 * </ul>
	 * Onzième passage, B-10.1 : la preuve ne lève que les formes des cases changées. Les cases recoupées qui ont grandi récemment
	 * ({@link #changes}) quand le recouvrement commence sont levées ({@link #lifts}) : leurs formes suivent la règle vanilla (ni sortie
	 * ni pas retenus), comme une porte qu'on peut toujours ouvrir. Les autres formes recoupées suivent la sorte de la mémoire, classée
	 * sur elles seules : une arrivée observée l'emporte sur la preuve, sinon coincé. Une trappe décorative refermée près d'un plancher
	 * qui se pose ne fait plus passer au travers de la pierre.
	 */
	public static final class Crush {
		private static final long[] NO_CELLS = new long[0];
		public static final byte NONE = 0;
		public static final byte ARRIVED = 1;
		public static final byte APPEARED = 2;
		public static final byte CHANGED = 3;
		public static final byte UNKNOWN = 4;

		byte kind = NONE;
		double x;
		double y;
		double z;
		/** Le vaisseau vient d'apparaître (historique ou entité de moins de {@link AttachSettings#hullAppearTicks} ticks). */
		public boolean appeared;
		/**
		 * Cases du vaisseau dont la forme a grandi récemment (dixième passage, B-1) : un recouvrement qui commence sur l'une d'elles
		 * (au tick {@link #changedSince} ou après) est classé {@link #CHANGED} ; null : aucune preuve. Posées par l'appelant, jamais
		 * copiées d'une mémoire à l'autre.
		 */
		public @Nullable ShapeChanges changes;
		public long changedSince = Long.MAX_VALUE;
		/** Tick de l'appelant, posé avec la preuve ({@link #proof}) ; {@code Long.MIN_VALUE} : inconnu. Jamais copié. */
		long now = Long.MIN_VALUE;
		/**
		 * Tick du dernier classement de cette mémoire ({@link #now} d'alors ; douzième passage, I-11.1), copié avec elle. Une case qui
		 * a grandi à ce tick ou après, recoupée par une mémoire de formes changées, a poussé sur une boîte déjà acceptée (second battant
		 * d'une porte double) : levée à son tour. Une case changée avant n'est pas levée (la boîte y serait entrée d'elle-même).
		 */
		long classified = Long.MIN_VALUE;
		/**
		 * Cases levées (onzième passage, B-10.1 ; {@link BlockPos#asLong}) : recoupées par la boîte et changées récemment (preuve)
		 * quand le recouvrement a commencé. Leurs formes suivent la règle vanilla ; copiées avec la mémoire.
		 */
		private long[] lifted = NO_CELLS;
		private int liftedCount;
		/**
		 * Boîte monde après le contrôle précédent de ce vaisseau (dixième passage ; client, simulations, {@link ShipPusher#exit}) : un
		 * recouvrement qui commence est arrivé si ses formes ne la recoupaient pas à la pose précédente (la coque, ou la boîte poussée
		 * par une autre coque, l'a amené). Null : la boîte de maintenant. Jamais copiée d'une mémoire à l'autre.
		 */
		public @Nullable AABB lastBox;

		public byte kind() {
			return kind;
		}

		public Vec3 arrival() {
			return new Vec3(x, y, z);
		}

		public void reset() {
			kind = NONE;
			liftedCount = 0;
			classified = Long.MIN_VALUE;
		}

		/** La forme de la case {@code cell} ({@link BlockPos#asLong}) est-elle levée (règle vanilla) ? */
		boolean lifts(long cell) {
			for (int i = 0; i < liftedCount; i++) {
				if (lifted[i] == cell) {
					return true;
				}
			}
			return false;
		}

		/** Lève la case {@code pos} (tests ; règle vanilla pour ses formes) ; renvoie cette mémoire. */
		public Crush lift(BlockPos pos) {
			lift(pos.asLong());
			return this;
		}

		private void lift(long cell) {
			if (lifts(cell)) {
				return;
			}
			if (liftedCount == lifted.length) {
				lifted = Arrays.copyOf(lifted, Math.max(4, lifted.length * 2));
			}
			lifted[liftedCount++] = cell;
		}

		/** Cases levées (mesures, tests). */
		public int liftedCount() {
			return liftedCount;
		}

		/**
		 * Preuve des formes changées : cases {@code changes} changées au tick {@code since} ou après ; {@code now}, le tick de
		 * l'appelant (celui d'un classement, {@link #classified}).
		 */
		public void proof(@Nullable ShapeChanges changes, long since, long now) {
			this.changes = changes;
			this.changedSince = since;
			this.now = now;
		}

		/** Coincé (dixième passage, B-1) : apparu sur la boîte, ou d'arrivée inconnue sans preuve : aucune sortie ni aucun pas au travers. */
		public boolean pinned() {
			return kind == APPEARED || kind == UNKNOWN;
		}

		/**
		 * Une forme recoupée d'une case non levée retient-elle toute sortie et tout pas (onzième passage, B-10.1) ? Coincé
		 * ({@link #pinned}), ou formes changées : une telle forme n'était pas recoupée au classement, elle ne l'est qu'après lui (la
		 * coque a bougé) ; jamais au travers d'elle sans classement.
		 */
		boolean holds() {
			return kind == APPEARED || kind == UNKNOWN || kind == CHANGED;
		}

		public void set(Crush other) {
			kind = other.kind;
			x = other.x;
			y = other.y;
			z = other.z;
			appeared = other.appeared;
			classified = other.classified;
			if (lifted.length < other.liftedCount) {
				lifted = Arrays.copyOf(other.lifted, other.liftedCount);
			} else {
				System.arraycopy(other.lifted, 0, lifted, 0, other.liftedCount);
			}
			liftedCount = other.liftedCount;
		}

		public void set(byte kind, double x, double y, double z) {
			this.kind = kind;
			this.x = x;
			this.y = y;
			this.z = z;
		}

		/** Mémoire d'une coque arrivée selon {@code motion} (repère local, normalisé ; tests). */
		public static Crush arrived(Vec3 motion) {
			Crush crush = new Crush();
			Vec3 unit = motion.normalize();
			crush.set(ARRIVED, unit.x, unit.y, unit.z);
			return crush;
		}

		/** Mémoire de la sorte {@code kind} sans arrivée ({@link #APPEARED}, {@link #CHANGED} : aucune case levée ; tests). */
		public static Crush of(byte kind) {
			Crush crush = new Crush();
			crush.kind = kind;
			return crush;
		}

		/**
		 * Formes recoupées hors des cases levées, avec le mouvement {@code motion} de la coque (repère local) : {@code arrived}, l'une
		 * d'elles vient de ce mouvement (la coque est passée sur la boîte, {@link #arrivedBy}) : arrivée, qu'il y ait une preuve ou
		 * non (onzième passage, B-10.1 : une arrivée observée l'emporte sur la preuve). Sinon (vaisseau immobile, boîte poussée
		 * contre une coque qui s'éloigne, mémoire perdue) : apparu ou d'arrivée inconnue, coincé. Les cases levées restent levées.
		 */
		void onOverlap(Vec3 motion, boolean arrived) {
			double speed = motion.length();
			if (speed > ARRIVAL_EPSILON && arrived) {
				set(ARRIVED, motion.x / speed, motion.y / speed, motion.z / speed);
			} else {
				kind = appeared ? APPEARED : UNKNOWN;
			}
		}

		/** Sens de {@code push} (repère local) au regard de l'arrivée : 1 le long, −1 à rebours, 0 de biais ou sans arrivée. */
		int side(Vec3 push) {
			double length = push.length();
			if (kind != ARRIVED || length == 0.0) {
				return 0;
			}
			double cos = (x * push.x + y * push.y + z * push.z) / length;
			return cos > ALONG_MOTION ? 1 : cos < AGAINST_MOTION ? -1 : 0;
		}
	}

	/**
	 * Blocs du monde de {@code level}, avec le contexte de collision de {@code entity} (comme vanilla), la règle
	 * {@code isEntityCollidingWithAnythingNew} étendue au chemin : une forme dont une partie recoupe la boîte à un point de la
	 * translation ({@link #sweepHits}, exact pour une boîte qui glisse en ligne droite) et aucune la boîte de départ.
	 */
	public static WorldProbe world(CollisionGetter level, @Nullable Entity entity) {
		return (start, delta) -> {
			AABB old = start.deflate(EPSILON);
			for (VoxelShape shape : level.getBlockCollisions(entity, old.expandTowards(delta))) {
				boolean[] hit = {false, false};
				shape.forAllBoxes((x0, y0, z0, x1, y1, z1) -> {
					hit[0] |= old.intersects(x0, y0, z0, x1, y1, z1);
					hit[1] |= sweepHits(old, delta, x0, y0, z0, x1, y1, z1);
				});
				if (hit[1] && !hit[0]) {
					return true;
				}
			}
			return false;
		};
	}

	/**
	 * La boîte {@code box} translatée de {@code delta} recoupe-t-elle la boîte {@code [x0, x1] × [y0, y1] × [z0, z1]} à un instant
	 * {@code t ∈ [0, 1]} (recouvrement strict, comme {@link AABB#intersects}) ? Intervalles d'entrée et de sortie par axe.
	 */
	static boolean sweepHits(AABB box, Vec3 delta, double x0, double y0, double z0, double x1, double y1, double z1) {
		double[] window = {0.0, 1.0};
		return axis(box.minX, box.maxX, delta.x, x0, x1, window) && axis(box.minY, box.maxY, delta.y, y0, y1, window)
			&& axis(box.minZ, box.maxZ, delta.z, z0, z1, window);
	}

	/** Restreint {@code window} aux instants où l'intervalle {@code [min, max]} décalé de {@code v·t} recoupe {@code [lo, hi]}. */
	private static boolean axis(double min, double max, double v, double lo, double hi, double[] window) {
		if (v == 0.0) {
			return min < hi && max > lo;
		}
		double enter = (lo - max) / v;
		double leave = (hi - min) / v;
		if (enter > leave) {
			double swap = enter;
			enter = leave;
			leave = swap;
		}
		window[0] = Math.max(window[0], enter);
		window[1] = Math.min(window[1], leave);
		return window[0] < window[1];
	}

	/** Sortie hors des blocs d'un vaisseau : poussée locale et la même dans le monde ; {@link #NONE} si la boîte est déjà libre. */
	public record Exit(Vec3 local, Vec3 world) {
		public static final Exit NONE = new Exit(Vec3.ZERO, Vec3.ZERO);

		public boolean isNone() {
			return local.lengthSqr() == 0.0;
		}

		/** Poussée vers le haut seulement (repère local) : la coque soulève le joueur par en dessous. */
		public boolean lifted() {
			return local.y > 0.0 && Math.abs(local.x) + Math.abs(local.z) < 1.0E-9;
		}
	}

	/**
	 * Sorties locales de la boîte monde {@code worldBox} hors des blocs du vaisseau à la pose {@code pose}, d'au plus {@code maxPush}
	 * blocs chacune, la préférée d'abord (voir la classe). Liste vide si aucune ne la libère (englouti) ; à n'appeler que pour une
	 * boîte qui recoupe le vaisseau ({@link #exit} le vérifie).
	 */
	public static List<Vec3> exits(ShipBlockStorage storage, ShipTransform pose, AABB worldBox, double maxPush) {
		double[] distances = ShipLocalCollider.pushDistances(storage, pose.toLocalAabb(worldBox), maxPush);
		Direction[] directions = DIRECTIONS;
		int best = -1;
		for (int i = 0; i < distances.length; i++) {
			if (distances[i] >= 0.0 && (best < 0 || distances[i] < distances[best])) {
				best = i;
			}
		}
		List<Vec3> exits = new ArrayList<>(6);
		if (best < 0) {
			return exits;
		}
		int up = Direction.UP.ordinal();
		int first = distances[up] >= 0.0 && distances[up] <= distances[best] + UP_PREFERENCE ? up : best;
		exits.add(translation(directions[first], distances[first]));
		// Les autres, de la plus courte à la plus longue (à égalité, dans l'ordre des directions, comme minimumTranslation).
		boolean[] taken = new boolean[distances.length];
		taken[first] = true;
		while (true) {
			int next = -1;
			for (int i = 0; i < distances.length; i++) {
				if (!taken[i] && distances[i] >= 0.0 && (next < 0 || distances[i] < distances[next])) {
					next = i;
				}
			}
			if (next < 0) {
				return exits;
			}
			taken[next] = true;
			exits.add(translation(directions[next], distances[next]));
		}
	}

	private static Vec3 translation(Direction direction, double distance) {
		return Vec3.atLowerCornerOf(direction.getUnitVec3i()).scale(distance);
	}

	/**
	 * Sortie de la boîte monde {@code worldBox} hors des blocs du vaisseau à la pose {@code pose} : {@link Exit#NONE} si elle ne les
	 * recoupe pas ; sinon la première de {@link #exits} dont la translation balayée n'entre dans aucun nouveau bloc du monde (ni
	 * vitre, ni porte, ni mur, ni plancher traversé) ; null si aucune ne convient (englouti, ou toutes les sorties dans le monde ou
	 * à travers lui : le joueur reste où il est).
	 */
	public static @Nullable Exit exit(ShipBlockStorage storage, ShipTransform pose, AABB worldBox, double maxPush, WorldProbe world,
		Vec3 motion) {
		return exit(storage, pose, worldBox, maxPush, world, motion, new Crush());
	}

	/**
	 * Comme {@link #exit(ShipBlockStorage, ShipTransform, AABB, double, WorldProbe, Vec3)}, avec la mémoire de l'écrasement
	 * {@code memory} (neuvième passage) : classée si le recouvrement commence ({@link Crush#onOverlap}), jamais effacée ici (l'appelant
	 * l'efface quand la boîte est libre ou sortie).
	 */
	public static @Nullable Exit exit(ShipBlockStorage storage, ShipTransform pose, AABB worldBox, double maxPush, WorldProbe world,
		Vec3 motion, Crush memory) {
		AABB box = pose.toLocalAabb(worldBox);
		if (ShipLocalCollider.isFree(storage, box)) {
			return Exit.NONE;
		}
		classify(storage, box, motion, memory);
		return exitOverlapping(storage, pose, worldBox, box, maxPush, world, motion, memory);
	}

	/**
	 * Comme {@link #exit(ShipBlockStorage, ShipTransform, AABB, double, WorldProbe, Vec3, Crush)}, la coque à la pose {@code before}
	 * au contrôle précédent, la boîte monde alors en {@code beforeBox} (null : la même) : mouvement de la coque au centre de la boîte
	 * ({@link #motion}), et un recouvrement qui commence est arrivé si ses formes ne recoupaient pas la boîte d'alors à la pose d'alors
	 * (dixième passage : exacte en rotation, et la boîte poussée par une autre coque compte ;
	 * {@link #classify(ShipBlockStorage, AABB, AABB, Crush)}). Calculés seulement si la boîte recoupe le vaisseau.
	 */
	public static @Nullable Exit exit(ShipBlockStorage storage, ShipTransform pose, AABB worldBox, double maxPush, WorldProbe world,
		ShipTransform before, @Nullable AABB beforeBox, Crush memory) {
		AABB box = pose.toLocalAabb(worldBox);
		if (ShipLocalCollider.isFree(storage, box)) {
			return Exit.NONE;
		}
		classify(storage, box, before.toLocalAabb(beforeBox != null ? beforeBox : worldBox), memory);
		return exitOverlapping(storage, pose, worldBox, box, maxPush, world, motion(before, pose, worldBox.getCenter()), memory);
	}

	/** Première sortie qui ne traverse pas la coque ni n'entre dans le monde, la boîte locale {@code box} recoupant le vaisseau. */
	private static @Nullable Exit exitOverlapping(ShipBlockStorage storage, ShipTransform pose, AABB worldBox, AABB box, double maxPush,
		WorldProbe world, Vec3 motion, Crush memory) {
		for (Vec3 local : exits(storage, pose, worldBox, maxPush)) {
			if (crossesHull(storage, box, local, motion, memory)) {
				continue;
			}
			Vec3 push = pose.toWorldDir(local);
			if (!world.entersNew(worldBox, push)) {
				return new Exit(local, push);
			}
		}
		return null;
	}

	/** Comme {@link #exit(ShipBlockStorage, ShipTransform, AABB, double, WorldProbe, Vec3)}, mouvement de la coque inconnu. */
	public static @Nullable Exit exit(ShipBlockStorage storage, ShipTransform pose, AABB worldBox, double maxPush, WorldProbe world) {
		return exit(storage, pose, worldBox, maxPush, world, Vec3.ZERO);
	}

	/**
	 * Mouvement de la coque au point monde {@code point} de la pose {@code before} à la pose {@code after}, dans le repère local de
	 * {@code after} : le déplacement de la matière du vaisseau qui était en ce point.
	 */
	public static Vec3 motion(ShipTransform before, ShipTransform after, Vec3 point) {
		return before.toLocal(point).subtract(after.toLocal(point));
	}

	/**
	 * La sortie locale {@code push} (selon un axe) de la boîte locale {@code box} traverse-t-elle la coque (huitième passage, règle
	 * de l'écrasement) ? {@code motion} : mouvement de la coque depuis l'échantillon précédent (repère local, {@link #motion}) ; la
	 * boîte y était en {@code box + motion}. Une forme neuve de cet échantillon (sur le trajet de la boîte d'alors à maintenant, pas
	 * sur la boîte d'alors : la coque vient de passer sur elle) est quittée en suivant le mouvement (à moins de 60° : la boîte repart
	 * par où elle venait) ; à rebours (plus de 101°), la sortie la traverserait. Sinon (recouvrement d'avant, de biais, coque
	 * immobile) : la mémoire de l'écrasement {@code memory} (neuvième passage) : arrivée connue, le long permis, à rebours refusé ;
	 * apparu, refusé ; formes apparues sans mouvement, permis. De biais (ou pour une forme neuve de biais), règle statique : la forme
	 * recoupe déjà la boîte (sinon : nouveau contact), aucune ne dépasse sa face avant (la poussée n'y entre pas plus loin), et au
	 * moins une atteint sa face arrière (la poussée s'éloigne de la coque ; une forme tenue dans la boîte, un plancher à cheval, ne
	 * dit pas de quel côté est l'intérieur). Écrasé contre le monde, le joueur reste sinon dans le vaisseau.
	 */
	static boolean crossesHull(ShipBlockStorage storage, AABB box, Vec3 push, Vec3 motion) {
		Crush memory = new Crush();
		classify(storage, box, motion, memory);
		return crossesHull(storage, box, push, motion, memory);
	}

	/**
	 * Classe le recouvrement de la boîte locale {@code box} qui commence (mémoire {@code NONE} ; sinon rien) : mouvement de la coque
	 * {@code motion}, arrivée ({@link #arrivedBy}) et preuve des formes changées ({@link #changedUnder}) ; {@link Crush#onOverlap}.
	 */
	public static void classify(ShipBlockStorage storage, AABB box, Vec3 motion, Crush memory) {
		classify(storage, box, motion.length() > ARRIVAL_EPSILON ? box.move(motion) : null, memory);
	}

	/**
	 * Comme {@link #classify(ShipBlockStorage, AABB, Vec3, Crush)}, la boîte locale au contrôle précédent {@code previous} connue
	 * (dixième passage ; null : inconnue, aucune arrivée) : le sens de l'arrivée est celui de la coque par rapport à la boîte, du
	 * centre de la boîte d'alors à celui de maintenant (la boîte était en {@code previous}).
	 * <p>
	 * Onzième passage, B-10.1 : au début du recouvrement, les cases recoupées qui ont grandi récemment (preuve de la mémoire,
	 * {@link Crush#changes}) sont levées ; la sorte est classée sur les autres formes recoupées seules ({@link Crush#onOverlap} :
	 * arrivée observée, sinon coincé), ou formes changées si toutes sont levées. Une mémoire de formes changées est classée de même dès
	 * qu'une forme d'une case non levée est recoupée. Rien de recoupé au-delà d'{@link #EPSILON} : aucune mémoire.
	 * <p>
	 * Douzième passage, I-11.1 : une mémoire de formes changées lève d'abord les cases recoupées qui ont grandi depuis son dernier
	 * classement ({@link Crush#classified}, fenêtre de preuve comprise) : un second battant refermé après le premier ne coince plus
	 * le joueur. Une case changée avant ce classement n'est pas levée.
	 */
	public static void classify(ShipBlockStorage storage, AABB box, @Nullable AABB previous, Crush memory) {
		if (memory.kind != Crush.NONE && memory.kind != Crush.CHANGED) {
			return;
		}
		AABB start = box.deflate(EPSILON);
		// Sans mémoire : les cases changées de la fenêtre de preuve ; formes changées : celles qui ont grandi depuis le dernier
		// classement (I-11.1 : elles ont poussé sur une boîte déjà acceptée).
		liftChanged(storage, start, memory, memory.kind == Crush.NONE ? memory.changedSince : Math.max(memory.changedSince, memory.classified));
		memory.classified = memory.now;
		AABB before = previous != null ? previous.deflate(EPSILON) : null;
		// [0] une forme d'une case non levée est recoupée, [1] l'une d'elles ne recoupait pas la boîte d'alors (arrivée).
		boolean[] found = {false, false};
		ShipLocalCollider.forEachParts(storage, start, (pos, state, parts, count) -> {
			if (memory.lifts(pos.asLong())) {
				return true;
			}
			for (int i = 0; i < 6 * count; i += 6) {
				if (ShipLocalCollider.intersects(parts, i, start)) {
					found[0] = true;
					if (before != null && !ShipLocalCollider.intersects(parts, i, before)) {
						found[1] = true;
						return false;
					}
				}
			}
			return true;
		});
		if (!found[0]) {
			// Hors des cases levées, rien n'est recoupé au-delà d'EPSILON (contact à fleur) : formes changées s'il y a des cases
			// levées, sinon aucune mémoire (une boîte à fleur d'un plancher n'est pas coincée).
			if (memory.liftedCount > 0) {
				memory.kind = Crush.CHANGED;
			}
			return;
		}
		Vec3 motion = previous != null ? previous.getCenter().subtract(box.getCenter()) : Vec3.ZERO;
		memory.onOverlap(motion, found[1]);
	}

	/**
	 * Lève les cases que la boîte locale {@code start} recoupe et dont la forme a grandi au tick {@code since} ou après (preuve de
	 * {@code memory}) ; B-10.1. Rien de plus récent que {@code since} : rien à lire (douzième passage, M-11.4).
	 */
	private static void liftChanged(ShipBlockStorage storage, AABB start, Crush memory, long since) {
		ShapeChanges changes = memory.changes;
		if (changes == null || changes.latestTick() < since) {
			return;
		}
		ShipLocalCollider.forEachParts(storage, start, (pos, state, parts, count) -> {
			if (changes.changedSince(pos.getX(), pos.getY(), pos.getZ(), since)) {
				for (int i = 0; i < 6 * count; i += 6) {
					if (ShipLocalCollider.intersects(parts, i, start)) {
						memory.lift(pos.asLong());
						break;
					}
				}
			}
			return true;
		});
	}

	/**
	 * Contact pris par un pas accepté (dixième passage, B-1) : la boîte locale {@code box}, atteinte par le pas local {@code step}, qui
	 * recoupe le vaisseau (dans le jeu {@link AttachSettings#contactSlack} : vue du client en retard, pose estimée) est classée comme
	 * une coque arrivée à rebours du pas (la boîte vient de {@code box − step}) : elle en ressort par où elle est entrée, jamais au
	 * travers. Rien si la mémoire est déjà classée (hors formes changées, que {@link #classify} classe sur une case non levée) ou la
	 * boîte libre.
	 */
	public static void stepped(ShipBlockStorage storage, AABB box, Vec3 step, Crush memory) {
		if (memory.kind != Crush.NONE && memory.kind != Crush.CHANGED || ShipLocalCollider.isFree(storage, box)) {
			return;
		}
		classify(storage, box, step.reverse(), memory);
	}

	/**
	 * Le recouvrement de la boîte locale {@code box} vient-il du mouvement {@code motion} de la coque (neuvième passage, I-C) : une
	 * forme qu'elle recoupe ne recoupait pas la boîte d'alors ({@code box + motion}, la coque vient de passer sur elle) ? Faux pour
	 * une coque qui s'éloigne d'un joueur qu'une autre a poussé contre elle, ne fût-ce que d'un millionième : la suivre lui ferait
	 * traverser la coque.
	 */
	static boolean arrivedBy(ShipBlockStorage storage, AABB box, Vec3 motion) {
		return motion.length() > ARRIVAL_EPSILON && arrivedBy(storage, box, box.move(motion));
	}

	/**
	 * Une forme que la boîte locale {@code box} recoupe ne recoupait-elle pas la boîte locale du contrôle précédent {@code before}
	 * (null : inconnue, faux) ? Dixième passage : la boîte d'alors à la pose d'alors, exacte en rotation (une boîte translatée ne l'est
	 * pas : la boîte locale d'une boîte monde tournée change de taille). Libre alors, le recouvrement est arrivé depuis.
	 */
	static boolean arrivedBy(ShipBlockStorage storage, AABB box, @Nullable AABB before) {
		if (before == null) {
			return false;
		}
		AABB start = box.deflate(EPSILON);
		AABB previous = before.deflate(EPSILON);
		boolean[] arrived = {false};
		ShipLocalCollider.forEachParts(storage, start, (pos, state, parts, count) -> {
			for (int i = 0; i < 6 * count; i += 6) {
				if (ShipLocalCollider.intersects(parts, i, start) && !ShipLocalCollider.intersects(parts, i, previous)) {
					arrived[0] = true;
					return false;
				}
			}
			return true;
		});
		return arrived[0];
	}

	static boolean crossesHull(ShipBlockStorage storage, AABB box, Vec3 push, Vec3 motion, Crush memory) {
		double length = push.length();
		if (length == 0.0) {
			return false;
		}
		double speed = motion.length();
		boolean moving = speed > MOTION_EPSILON;
		double cos = moving ? motion.dot(push) / (speed * length) : 0.0;
		int axis = push.x != 0.0 ? 0 : push.y != 0.0 ? 1 : 2;
		boolean positive = (axis == 0 ? push.x : axis == 1 ? push.y : push.z) > 0.0;
		AABB start = box.deflate(EPSILON);
		AABB swept = start.expandTowards(push);
		AABB previous = moving ? start.move(motion) : null;
		AABB path = moving ? start.expandTowards(motion) : null;
		int side = memory.side(push);
		// [0] traverse, [1] formes jugées par la règle statique, [2] l'une d'elles dépasse la face arrière.
		boolean[] state = {false, false, false};
		ShipLocalCollider.forEachParts(storage, swept, (pos, blockState, parts, count) -> {
			boolean lifted = memory.lifts(pos.asLong());
			for (int i = 0; i < 6 * count; i += 6) {
				if (!ShipLocalCollider.intersects(parts, i, swept)) {
					continue;
				}
				if (previous != null && !ShipLocalCollider.intersects(parts, i, previous) && ShipLocalCollider.intersects(parts, i, path)) {
					if (cos > ALONG_MOTION) {
						continue;
					}
					if (cos < AGAINST_MOTION) {
						state[0] = true;
						return false;
					}
				} else if (ShipLocalCollider.intersects(parts, i, start)) {
					// Recouvrement d'avant ou coque arrêtée : une case levée suit la règle vanilla (onzième passage, B-10.1) ; les autres,
					// la mémoire (neuvième passage) ; dans le doute, coincé (dixième).
					if (lifted) {
						continue;
					}
					if (memory.holds() || side < 0) {
						state[0] = true;
						return false;
					}
					if (side > 0) {
						continue;
					}
				}
				if (!ShipLocalCollider.intersects(parts, i, start) || beyond(parts, i, box, axis, positive)) {
					state[0] = true;
					return false;
				}
				state[1] = true;
				state[2] |= reaches(parts, i, box, axis, !positive);
			}
			return true;
		});
		return state[0] || state[1] && !state[2];
	}

	/**
	 * La partie {@code parts[i .. i + 5]} d'une forme ({@link ShipLocalCollider.PartsVisitor}) atteint-elle, selon l'axe {@code axis}, la
	 * face {@code positive} (max) ou négative (min) de {@code box} ?
	 */
	private static boolean reaches(double[] parts, int i, AABB box, int axis, boolean positive) {
		return positive ? parts[i + 3 + axis] >= (axis == 0 ? box.maxX : axis == 1 ? box.maxY : box.maxZ) - EPSILON
			: parts[i + axis] <= (axis == 0 ? box.minX : axis == 1 ? box.minY : box.minZ) + EPSILON;
	}

	/**
	 * La partie {@code parts[i .. i + 5]} d'une forme dépasse-t-elle, selon l'axe {@code axis}, la face {@code positive} (max) ou négative
	 * (min) de {@code box} ?
	 */
	private static boolean beyond(double[] parts, int i, AABB box, int axis, boolean positive) {
		return positive ? parts[i + 3 + axis] > (axis == 0 ? box.maxX : axis == 1 ? box.maxY : box.maxZ) + EPSILON
			: parts[i + axis] < (axis == 0 ? box.minX : axis == 1 ? box.minY : box.minZ) - EPSILON;
	}

	/**
	 * Obstacles d'une sortie : les blocs du monde ({@link #world}) et ceux des autres vaisseaux à leur pose courante, hors
	 * {@code exclude} : écrasé contre un autre vaisseau, même règle que contre le monde.
	 */
	public static WorldProbe obstacles(Level level, @Nullable Entity entity, @Nullable ShipEntity exclude) {
		return obstacles(level, entity, exclude, ShipEntity::getTransform);
	}

	/**
	 * Comme {@link #obstacles(Level, Entity, ShipEntity)}, chaque autre vaisseau à la pose {@code poseOf} (neuvième passage, I-C : celle
	 * que voit le client ; null : ignoré). Client : sa pose courante, en mouvement ou non ; serveur ({@link HullGuard}) : un candidat du
	 * jugement à sa pose d'arrivée, un vaisseau dont la pose n'a pas changé sur la fenêtre du client à sa pose courante.
	 */
	public static WorldProbe obstacles(Level level, @Nullable Entity entity, @Nullable ShipEntity exclude,
		Function<ShipEntity, @Nullable ShipTransform> poseOf) {
		return obstacles(level, entity, exclude, poseOf, null);
	}

	/**
	 * Comme {@link #obstacles(Level, Entity, ShipEntity, Function)} ; les vaisseaux {@code moving} (candidats d'un jugement du serveur,
	 * vaisseaux d'un client simulé) sont examinés à leur boîte à la pose {@code poseOf}, pas à leur boîte courante : à la pose que voit
	 * le client, un vaisseau en mouvement n'est pas où il est maintenant (neuvième passage, I-C).
	 */
	public static WorldProbe obstacles(Level level, @Nullable Entity entity, @Nullable ShipEntity exclude,
		Function<ShipEntity, @Nullable ShipTransform> poseOf, @Nullable List<ShipEntity> moving) {
		WorldProbe world = world(level, entity);
		ShipManager ships = ShipManager.get(level);
		return (start, delta) -> {
			if (world.entersNew(start, delta)) {
				return true;
			}
			AABB swept = start.expandTowards(delta);
			if (moving != null) {
				for (int i = 0; i < moving.size(); i++) {
					ShipEntity other = moving.get(i);
					if (other == exclude || other.isRemoved() || other.isUnreadable()) {
						continue;
					}
					ShipTransform pose = poseOf.apply(other);
					BoundingBox bounds = other.getStorage().bounds();
					if (pose != null && bounds != null && pose.toWorldAabb(bounds.minX(), bounds.minY(), bounds.minZ(), bounds.maxX() + 1,
						bounds.maxY() + 1, bounds.maxZ() + 1).intersects(swept) && entersShip(other.getStorage(), pose, start, delta)) {
						return true;
					}
				}
			}
			if (ships.size() < 2 || !ships.anyIntersecting(swept)) {
				return false;
			}
			for (ShipEntity other : ships.intersecting(swept)) {
				if (other == exclude || other.isRemoved() || other.isUnreadable() || moving != null && moving.contains(other)) {
					continue;
				}
				ShipTransform pose = poseOf.apply(other);
				if (pose != null && entersShip(other.getStorage(), pose, start, delta)) {
					return true;
				}
			}
			return false;
		};
	}

	/**
	 * La boîte monde {@code start} translatée de {@code delta} entre-t-elle dans un bloc de cet autre vaisseau à la pose {@code pose} ?
	 * Neuvième passage (I-C) : boîte réduite du jeu ({@link AttachSettings#contactSlack}) : un bloc qu'elle frôle (posée contre lui
	 * par une poussée) n'est pas « déjà recoupé » ; et un bloc qu'elle recoupe déjà (coincée entre deux coques qui avancent ensemble)
	 * arrête toute sortie qui ne l'en sort pas : la poussée d'une coque ne l'enfonce jamais dans l'autre (règle de l'écrasement, pas
	 * celle de vanilla, qui ignore ce que la boîte recoupe déjà).
	 */
	static boolean entersShip(ShipBlockStorage storage, ShipTransform pose, AABB start, Vec3 delta) {
		AABB box = start.deflate(AttachSettings.contactSlack);
		SweptObb.Obb obb = SweptObb.Obb.of(pose, box);
		if (firstContact(storage, obb, obb, pose.toLocalDir(delta)) <= 1.0) {
			return true;
		}
		SweptObb.Obb end = SweptObb.Obb.of(pose, box.move(delta));
		boolean[] inside = {false};
		ShipLocalCollider.forEachParts(storage, obb.bounds(), (pos, state, parts, count) -> {
			inside[0] = obb.overlaps(parts, count) && end.overlaps(parts, count);
			return !inside[0];
		});
		return inside[0];
	}

	/**
	 * Résultat d'un rejeu : pieds monde atteints, poussées appliquées, dernier échantillon sans sortie (englouti), sortie appliquée au
	 * dernier échantillon (null s'il n'a rien poussé) et pieds avant elle.
	 */
	public record Replay(Vec3 feet, int pushes, boolean engulfed, @Nullable Exit last, Vec3 beforeLast) {
	}

	/**
	 * Rejeu des poussées d'une coque sur un joueur immobile aux pieds monde {@code feet} (boîte {@code width × height}), des poses
	 * {@code fromTick} (exclue : déjà jugée) à {@code toTick} (comprise), en avant comme en arrière ({@link #samples}) : à chaque
	 * échantillon, sortie libre dans le monde ({@link #exit}, au plus {@code maxPush}) ; un échantillon sans sortie laisse le joueur.
	 */
	public static Replay replay(ShipBlockStorage storage, DoubleFunction<ShipTransform> poses, double fromTick, double toTick, Vec3 feet,
		float width, float height, double maxPush, WorldProbe world) {
		double[] ticks = samples(fromTick, toTick);
		ShipTransform[] path = new ShipTransform[ticks.length + 1];
		path[0] = poses.apply(fromTick);
		for (int i = 0; i < ticks.length; i++) {
			path[i + 1] = poses.apply(ticks[i]);
		}
		return replay(storage, path, path.length, feet, width, height, maxPush, world);
	}

	/**
	 * Rejeu le long des poses {@code path[1..count)} (huitième passage), depuis {@code path[0]} (déjà jugée, exclue) : à chaque
	 * échantillon, sortie libre ({@link #exit}) selon le mouvement de la coque depuis l'échantillon précédent, au point du joueur ;
	 * sans sortie valide, le joueur reste (écrasé ou englouti).
	 */
	public static Replay replay(ShipBlockStorage storage, ShipTransform[] path, int count, Vec3 feet, float width, float height, double maxPush,
		WorldProbe world) {
		return replay(storage, path, count, feet, width, height, maxPush, world, new Crush());
	}

	/**
	 * Comme {@link #replay(ShipBlockStorage, ShipTransform[], int, Vec3, float, float, double, WorldProbe)}, avec la mémoire de
	 * l'écrasement {@code memory} (neuvième passage), tenue d'échantillon en échantillon : effacée quand la boîte ne recoupe pas le
	 * vaisseau, classée quand le recouvrement commence ; à la fin, celle de la boîte atteinte (l'appelant la garde s'il retient la
	 * position). Un recouvrement déjà là au départ sans mémoire est apparu ou d'arrivée inconnue ({@link Crush#onStart}).
	 */
	public static Replay replay(ShipBlockStorage storage, ShipTransform[] path, int count, Vec3 feet, float width, float height, double maxPush,
		WorldProbe world, Crush memory) {
		return replay(storage, path, count, feet, width, height, maxPush, world, memory, null);
	}

	/**
	 * Comme {@link #replay(ShipBlockStorage, ShipTransform[], int, Vec3, float, float, double, WorldProbe, Crush)} ; un recouvrement
	 * déjà là au départ sans mémoire est arrivé si la coque l'a amené depuis la pose {@code previousPose} (un tick avant le départ,
	 * la boîte immobile : dixième passage, B-1, comme le client pour un vaisseau qu'il touche à peine ; null : inconnue).
	 */
	public static Replay replay(ShipBlockStorage storage, ShipTransform[] path, int count, Vec3 feet, float width, float height, double maxPush,
		WorldProbe world, Crush memory, @Nullable Supplier<ShipTransform> previousPose) {
		Vec3 at = feet;
		Vec3 before = feet;
		Exit last = null;
		int pushes = 0;
		boolean engulfed = false;
		AABB startWorld = AttachFrames.box(width, height, at);
		AABB startBox = path[0].toLocalAabb(startWorld);
		boolean overlapping = !ShipLocalCollider.isFree(storage, startBox);
		if (overlapping && (memory.kind == Crush.NONE || memory.kind == Crush.CHANGED)) {
			// Sans mémoire : formes changées sur les cases levées, sinon apparu ou d'arrivée inconnue (coincé), sauf arrivée depuis la pose
			// d'un tick avant (B-1, B-10.1).
			classify(storage, startBox, previousPose != null ? previousPose.get().toLocalAabb(startWorld) : null, memory);
		}
		for (int i = 1; i < count; i++) {
			if (!overlapping) {
				memory.reset();
			}
			AABB box = AttachFrames.box(width, height, at);
			// Boîte immobile depuis l'échantillon précédent (sortie comprise) : sa boîte locale d'alors, exacte (dixième passage).
			Exit exit = exit(storage, path[i], box, maxPush, world, path[i - 1], null, memory);
			engulfed = exit == null;
			overlapping = engulfed;
			before = at;
			last = null;
			if (exit != null && !exit.isNone()) {
				at = at.add(exit.world());
				last = exit;
				pushes++;
			}
		}
		if (!overlapping) {
			memory.reset();
		}
		return new Replay(at, pushes, engulfed, last, before);
	}

	/** Comme {@link #replay(ShipBlockStorage, DoubleFunction, double, double, Vec3, double, double, double, WorldProbe)}, poussée de 2 blocs au plus. */
	public static Replay replay(ShipBlockStorage storage, DoubleFunction<ShipTransform> poses, double fromTick, double toTick, Vec3 feet,
		float width, float height, WorldProbe world) {
		return replay(storage, poses, fromTick, toTick, feet, width, height, ShipPusher.MAX_PUSH, world);
	}

	/**
	 * Ticks des échantillons d'un rejeu de {@code fromTick} à {@code toTick} : {@code toTick} seul si l'écart ne dépasse pas
	 * {@link #SAMPLE_GAP} ; sinon chaque tick entier strictement entre les deux, dans l'ordre du trajet, puis {@code toTick}
	 * ({@link #MAX_SAMPLES} au plus : les derniers). Un écart non fini n'en donne qu'un, à l'arrivée.
	 */
	public static double[] samples(double fromTick, double toTick) {
		double gap = toTick - fromTick;
		if (!(Math.abs(gap) > SAMPLE_GAP + 1.0E-6) || !Double.isFinite(gap)) {
			return new double[] {toTick};
		}
		int direction = gap > 0.0 ? 1 : -1;
		long first = direction > 0 ? (long) Math.floor(fromTick) + 1 : (long) Math.ceil(fromTick) - 1;
		// Entiers strictement entre les deux ticks, à partir de first dans le sens du trajet.
		long count = Math.max(0L, direction > 0 ? (long) Math.ceil(toTick) - first : first - (long) Math.floor(toTick));
		int kept = (int) Math.min(count, MAX_SAMPLES - 1);
		double[] ticks = new double[kept + 1];
		long start = first + direction * (count - kept);
		for (int i = 0; i < kept; i++) {
			ticks[i] = start + (long) direction * i;
		}
		ticks[kept] = toTick;
		return ticks;
	}

	/**
	 * Le pas de la boîte monde {@code start} de {@code worldDelta} ne fait aucun nouveau contact avec les blocs du vaisseau à la pose
	 * {@code pose} (boîte réduite du jeu {@code slack}, orientée exacte) : en ligne droite, ou, pour un pas d'au plus
	 * {@link #LEG_LIMIT} blocs, en jambes Y, X, Z ou Y, Z, X dans les axes du vaisseau. Les formes que la boîte de départ recoupe
	 * déjà sont ignorées sur tout le chemin.
	 */
	public static boolean reachable(ShipBlockStorage storage, ShipTransform pose, AABB start, Vec3 worldDelta, double slack) {
		return reachable(storage, pose, start, worldDelta, slack, null);
	}

	/**
	 * Comme {@link #reachable(ShipBlockStorage, ShipTransform, AABB, Vec3, double)}, les formes que la boîte recoupe jugées selon la
	 * mémoire de l'écrasement {@code memory} (neuvième passage ; null : règle statique) : arrivée connue, un pas le long permis (vers le
	 * bas dans un trou creusé sous un plancher arrêté entre les pieds et la tête), à rebours refusé, de biais règle statique ; apparu,
	 * aucun pas au travers ; formes apparues sans mouvement, règle vanilla.
	 */
	public static boolean reachable(ShipBlockStorage storage, ShipTransform pose, AABB start, Vec3 worldDelta, double slack, @Nullable Crush memory) {
		Vec3 local = pose.toLocalDir(worldDelta);
		if (local.lengthSqr() == 0.0) {
			return true;
		}
		SweptObb.Obb box = SweptObb.Obb.of(pose, start.deflate(slack));
		if (entersOverlapped(storage, box, local, memory)) {
			return false;
		}
		if (firstContact(storage, box, box, local) > 1.0) {
			return true;
		}
		if (local.lengthSqr() > LEG_LIMIT * LEG_LIMIT) {
			return false;
		}
		Vec3 y = new Vec3(0.0, local.y, 0.0);
		Vec3 x = new Vec3(local.x, 0.0, 0.0);
		Vec3 z = new Vec3(0.0, 0.0, local.z);
		return legsClear(storage, box, y, x, z) || legsClear(storage, box, y, z, x);
	}

	private static boolean legsClear(ShipBlockStorage storage, SweptObb.Obb start, Vec3... legs) {
		SweptObb.Obb box = start;
		for (Vec3 leg : legs) {
			if (leg.lengthSqr() == 0.0) {
				continue;
			}
			if (firstContact(storage, start, box, leg) <= 1.0) {
				return false;
			}
			box = box.moved(leg);
		}
		return true;
	}

	/**
	 * Écrasé (huitième passage) : le pas {@code delta} (local) de la boîte {@code box}, qui recoupe déjà des formes du vaisseau, en
	 * traverse-t-il une ? Pour chaque forme recoupée et chaque axe où le pas avance, la forme doit atteindre la face arrière de la boîte
	 * et ne pas dépasser sa face avant : le joueur coincé sort dans toute direction qui s'en éloigne (vers le bas dans un trou qu'il a creusé, par
	 * exemple), jamais plus avant dans la coque, ni au travers d'une forme qu'il chevauche (un plancher entre sa tête et ses pieds : de
	 * quel côté est l'intérieur ?). Sans forme recoupée, rien (règle vanilla : seuls les nouveaux contacts comptent).
	 */
	private static boolean entersOverlapped(ShipBlockStorage storage, SweptObb.Obb box, Vec3 delta, @Nullable Crush memory) {
		int side = memory != null ? memory.side(delta) : 0;
		if (side > 0) {
			return false;
		}
		// Apparu ou arrivée inconnue (dixième passage : dans le doute, coincé), formes changées sur une case non levée, ou à rebours de
		// l'arrivée : toute forme recoupée d'une case non levée retient le pas ; une case levée suit la règle vanilla (onzième passage,
		// B-10.1 : la preuve ne lève que les formes des cases changées).
		boolean blocked = memory != null && (memory.holds() || side < 0);
		double[] move = {delta.x, delta.y, delta.z};
		double[] center = {box.center.x, box.center.y, box.center.z};
		double[] extent = new double[3];
		for (int k = 0; k < 3; k++) {
			for (int i = 0; i < box.axes.length; i++) {
				Vec3 a = box.axes[i];
				extent[k] += Math.abs(k == 0 ? a.x : k == 1 ? a.y : a.z) * box.half[i];
			}
		}
		boolean[] inward = {false};
		ShipLocalCollider.forEachParts(storage, box.bounds(), (pos, state, parts, count) -> {
			if (memory != null && memory.lifts(pos.asLong())) {
				return true;
			}
			for (int i = 0; i < 6 * count; i += 6) {
				if (!box.overlaps(parts[i], parts[i + 1], parts[i + 2], parts[i + 3], parts[i + 4], parts[i + 5])) {
					continue;
				}
				if (blocked) {
					inward[0] = true;
					return false;
				}
				// Partie : bas en parts[i + k], haut en parts[i + 3 + k].
				for (int k = 0; k < 3; k++) {
					double lo = parts[i + k];
					double hi = parts[i + 3 + k];
					double max = center[k] + extent[k];
					double min = center[k] - extent[k];
					if (move[k] > STEP_EPSILON && (hi > max + EPSILON || lo > min + EPSILON)
						|| move[k] < -STEP_EPSILON && (lo < min - EPSILON || hi < max - EPSILON)) {
						inward[0] = true;
						return false;
					}
				}
			}
			return true;
		});
		return inward[0];
	}

	/** Premier nouveau contact (fraction) de {@code moving} déplacée de {@code delta}, les formes que {@code ignore} recoupe exclues. */
	private static double firstContact(ShipBlockStorage storage, SweptObb.Obb ignore, SweptObb.Obb moving, Vec3 delta) {
		SweptObb contact = new SweptObb(ignore, moving, delta);
		ShipLocalCollider.forEachParts(storage, moving.bounds().expandTowards(delta), (pos, state, parts, count) -> {
			contact.accept(parts, count);
			return true;
		});
		return contact.first();
	}

	/** La boîte monde {@code box}, réduite du jeu {@code slack}, recoupe un bloc du vaisseau à la pose {@code pose} (boîte orientée exacte). */
	public static boolean overlaps(ShipBlockStorage storage, ShipTransform pose, AABB box, double slack) {
		SweptObb.Obb obb = SweptObb.Obb.of(pose, box.deflate(slack));
		boolean[] hit = {false};
		ShipLocalCollider.forEachParts(storage, obb.bounds(), (pos, state, parts, count) -> {
			hit[0] = obb.overlaps(parts, count);
			return !hit[0];
		});
		return hit[0];
	}
}
