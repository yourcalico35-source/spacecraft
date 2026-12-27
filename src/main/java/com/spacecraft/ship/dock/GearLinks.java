package com.spacecraft.ship.dock;

import com.spacecraft.content.block.ship.LandingPad;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.collision.BlockBoxes;
import com.spacecraft.ship.collision.HullSamples;
import com.spacecraft.ship.collision.ShipShapes;
import com.spacecraft.ship.math.ShipTransform;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Trains d'atterrissage et plaques magnétiques sur un autre vaisseau (P8_DESIGN §5.6). Après la physique, pour chaque
 * vaisseau balayé qui a des patins (simulé, garé, ou de la construction articulée d'un vaisseau piloté, même endormi : un
 * remorqueur arrêté s'endort sous son pilote, membre ou repère de son groupe, et la touche P doit encore trouver l'épave qu'il
 * touche), les mêmes cinq points sondés que pour le garage ({@code LandingGears}), juste devant
 * chaque patin, sont ramenés dans le repère local des vaisseaux dont l'AABB recoupe la sienne et testés contre leurs
 * blocs. Un train de plusieurs cases est sondé devant chacune de ses cases de patin, mais compte pour un seul patin, désigné par sa
 * case principale : un contact et un compteur par vaisseau touché, un lien au plus. Patin au contact, vitesse relative sous
 * {@link ShipSettings#parkMaxLinearSpeed} et {@link ShipSettings#parkMaxAngularSpeed} pendant {@link ShipSettings#parkTicks} ticks : verrouillage automatique (lien
 * {@code GEAR} avec la transformation relative courante, sans recalage). Déverrouillage d'un verrou automatique : entrée fraîche
 * non nulle d'un pilote du vaisseau qui porte le patin (pas celle du porteur), touche P, patin cassé ou non fonctionnel ; un
 * verrou posé avec P ne saute pas à la commande, seulement à la touche, au patin cassé ou à l'arrachement ({@link GearBreakaway}).
 * Le verrouillage automatique est ensuite suspendu pour cette paire tant qu'un patin la touche encore, et pour un train à cheval sur ce
 * vaisseau et sur un autre : libéré de l'un, il ne saisit pas le second. La suspension tombe quand
 * le vaisseau du train, balayé, ne trouve plus la paire au contact, quand les deux vaisseaux sont hors de portée l'un de l'autre
 * (boîte du vaisseau du train gonflée d'un bloc, même si celui-ci n'est pas balayé : ancré, endormi hors de toute construction
 * pilotée), ou quand l'un des deux n'est plus chargé dans ce niveau (déchargement, changement de dimension,
 * absorption par une fusion). Paire non sondée mais à portée (vaisseau du train non balayé, ou porteur écarté comme membre du
 * même groupe) : suspension gardée. Après un arrachement, la saisie avec P de la paire est en outre refusée pendant un délai
 * ({@link #noteBreakaway}, {@link #regrabBlocked}) entre chaque vaisseau de patin de la prise et chaque vaisseau de la construction
 * tenue (contre-revue) : un autre remorqueur, ou ce remorqueur sur un autre vaisseau, n'attend pas (revue M5). Aucun partage de
 * réseau.
 */
final class GearLinks {
	/** Profondeur et écart des points sondés (mêmes valeurs que {@code LandingGears}). */
	private static final double PROBE_DEPTH = 0.06;
	private static final double PROBE_SPREAD = 0.3;

	/** Patin {@code gearPos} (case principale du train) de {@code gearShip} au contact du bloc {@code touched} de {@code carrier}. */
	record GearContact(ShipEntity gearShip, BlockPos gearPos, ShipEntity carrier, BlockPos touched, boolean slow) {
	}

	private record PairKey(UUID gearShip, BlockPos gearPos, UUID carrier) {
	}

	private record ShipPair(UUID gearShip, UUID carrier) {
	}

	/** Ticks consécutifs de contact lent, par patin et porteur. */
	private final Map<PairKey, Integer> counters = new HashMap<>();
	/**
	 * Paires suspendues (déverrouillage par le pilote ou la touche) jusqu'à ce que le vaisseau du train, balayé, trouve la paire
	 * sans contact, ou que les deux vaisseaux soient hors de portée l'un de l'autre ou plus chargés ({@link #scan}). Clés par
	 * identifiant : une scission ou une fusion qui fait passer le patin sous un autre identifiant ne reprend pas la suspension.
	 */
	private final Set<ShipPair> inhibited = new HashSet<>();
	/** Contacts du dernier passage, par vaisseau à patins (HUD, touche P). */
	private final Map<UUID, List<GearContact>> contacts = new HashMap<>();
	/** Paires arrachées ({@link GearBreakaway}) : saisie avec P refusée jusqu'à ce tick de jeu (exclu). */
	private final Map<ShipPair, Long> regrabAfter = new HashMap<>();

	/** Contacts de patins du vaisseau au dernier passage (prêts si {@code slow}). */
	List<GearContact> contactsOf(ShipEntity ship) {
		return contacts.getOrDefault(ship.getUUID(), List.of());
	}

	/** Un patin du vaisseau touche un autre vaisseau, lentement, sans y être verrouillé : « prêt ». */
	boolean isReady(ShipEntity ship) {
		for (GearContact contact : contactsOf(ship)) {
			if (contact.slow() && ship.dock().linkAt(DockLink.Kind.GEAR, contact.gearPos()) == null) {
				return true;
			}
		}
		return false;
	}

	/** Suspend le verrouillage automatique de cette paire tant qu'un patin la touche. */
	void inhibit(ShipEntity gearShip, ShipEntity carrier) {
		inhibited.add(new ShipPair(gearShip.getUUID(), carrier.getUUID()));
	}

	/** Le vaisseau saisi {@code carrier} s'est arraché des patins de {@code gearShip} : pas de nouvelle saisie avant {@code until}. */
	void noteBreakaway(ShipEntity gearShip, ShipEntity carrier, long until) {
		regrabAfter.put(new ShipPair(gearShip.getUUID(), carrier.getUUID()), until);
	}

	/** Saisie avec P de cette paire refusée au tick {@code now} (arrachement récent) ? */
	boolean regrabBlocked(ShipEntity gearShip, ShipEntity carrier, long now) {
		Long until = regrabAfter.get(new ShipPair(gearShip.getUUID(), carrier.getUUID()));
		return until != null && now < until;
	}

	/**
	 * {@code ship} est-il, pour ce lien de patin, le vaisseau qui porte le patin ? Côté noté au verrouillage ({@link DockLink#side}) ;
	 * lien d'avant le remorquage (côté inconnu) : deviné d'après le bloc, un train ou une plaque. Le côté noté lève l'ambiguïté d'une
	 * plaque posée contre une plaque : le vaisseau saisi ne passe pas pour le côté du patin (« patin cassé » en meulant le sien).
	 */
	static boolean isPadSide(ShipEntity ship, DockLink link) {
		return link.side() == DockLink.GearSide.PAD
			|| link.side() == DockLink.GearSide.UNKNOWN && LandingPad.at(ship.getBlockState(link.selfPos()));
	}

	/**
	 * Lien de patin posé à la main (touche P : {@link DockLink.LockMode#MANUAL} ou {@link DockLink.LockMode#GRAB}) vu du pont
	 * touché : {@code ship} est le vaisseau saisi ou porté. Seul qui peut modifier le vaisseau du patin le libère ; son pilote peut
	 * s'arracher ({@link GearBreakaway}).
	 */
	static boolean isHeldDeck(ShipEntity ship, DockLink link) {
		return link.kind() == DockLink.Kind.GEAR && link.mode().manual() && !isPadSide(ship, link);
	}

	/** Patin fonctionnel au bloc local {@code pos} (P4 : complet ou endommagé sans perte). */
	static boolean isOperationalGear(ShipEntity ship, BlockPos pos) {
		BlockState state = ship.getBlockState(pos);
		return LandingPad.at(state) && BuildStage.isOperational(state);
	}

	/**
	 * Contacts des patins des vaisseaux balayés (simulés, garés, ou de la construction articulée d'un vaisseau piloté, même endormis ;
	 * jamais ancrés) contre les autres vaisseaux, compteurs, verrouillages automatiques ({@code service.lockGear}). Appelé en phase
	 * d'amarrage, après la physique.
	 */
	void scan(ServerLevel level, List<ShipEntity> ships, DockingService service) {
		long now = level.getGameTime();
		regrabAfter.values().removeIf(until -> now >= until);
		// Vaisseau piloté endormi (contre-revue) : sondé avec toute sa construction articulée, qu'il soit le repère de son groupe ou un
		// membre (remorqueur léger qui tient une épave plus lourde, repère du groupe : sans cela, P ne trouve plus rien et lâche
		// l'épave au lieu d'en saisir une seconde). Coût borné par le nombre de pilotes (constructions bornées).
		Set<ShipEntity> piloted = Collections.newSetFromMap(new IdentityHashMap<>());
		for (ShipEntity ship : ships) {
			if (ship.seats().commanderId() != -1 && !ship.wasSimulatedLastTick() && !ship.isParked() && !piloted.contains(ship)) {
				piloted.addAll(GrabScope.joined(ship, service::loadedShip));
			}
		}
		Map<UUID, List<GearContact>> fresh = new HashMap<>();
		Set<PairKey> touching = new HashSet<>();
		Set<ShipPair> touchingPairs = new HashSet<>();
		// Inhibitions : vaisseaux présents, vaisseaux balayés (sans patin compris), et paires écartées sans sonde (même groupe).
		Map<UUID, ShipEntity> present = new HashMap<>();
		Set<UUID> scanned = new HashSet<>();
		Set<ShipPair> excluded = new HashSet<>();
		for (ShipEntity ship : ships) {
			present.put(ship.getUUID(), ship);
			// Construction d'un vaisseau piloté : sondée même endormie (voir plus haut) ; elle l'est réellement, les règles de
			// suspension restent donc justes.
			if (ship.isAnchored() || !ship.wasSimulatedLastTick() && !ship.isParked() && !piloted.contains(ship)) {
				continue;
			}
			scanned.add(ship.getUUID());
			// Coque propre du vaisseau (partie 0) : sans défaire les parties du corps d'un groupe dont il est le repère.
			HullSamples hull = ClusterBody.ownHull(ship);
			if (hull.gearCount() == 0) {
				continue;
			}
			List<ShipEntity> others = new ArrayList<>();
			for (ShipEntity other : ShipManager.get(level).intersecting(ship.getWorldBounds().inflate(1.0))) {
				if (other == ship || other.isRemoved() || other.isStaleCopy()) {
					continue;
				}
				if (sameCluster(ship, other)) {
					excluded.add(new ShipPair(ship.getUUID(), other.getUUID()));
				} else {
					others.add(other);
				}
			}
			if (others.isEmpty()) {
				continue;
			}
			List<GearContact> found = new ArrayList<>();
			// Un contact par train et par vaisseau touché : à cheval sur deux, il se verrouille au premier qui l'accepte.
			Set<PairKey> kept = new HashSet<>();
			for (int gear = 0; gear < hull.gearCount(); gear++) {
				BlockPos padPos = new BlockPos(hull.gearX(gear), hull.gearY(gear), hull.gearZ(gear));
				BlockPos gearPos = MultiCellBlock.mainOf(ship.getBlockState(padPos), padPos);
				if (ship.dock().linkAt(DockLink.Kind.GEAR, gearPos) != null) {
					continue;
				}
				for (ShipEntity other : others) {
					BlockPos touched = probe(ship, padPos, hull.gearFacing(gear), other);
					if (touched != null) {
						// Paire notée pour chaque case : une suspension tient tant qu'une case du train touche encore l'autre vaisseau.
						touchingPairs.add(new ShipPair(ship.getUUID(), other.getUUID()));
						PairKey key = new PairKey(ship.getUUID(), gearPos, other.getUUID());
						if (!kept.add(key)) {
							continue;
						}
						boolean slow = slowRelative(ship, other, gearPos);
						found.add(new GearContact(ship, gearPos, other, touched, slow));
						if (slow) {
							touching.add(key);
						}
					}
				}
			}
			if (!found.isEmpty()) {
				fresh.put(ship.getUUID(), found);
			}
		}
		contacts.clear();
		contacts.putAll(fresh);
		counters.keySet().retainAll(touching);
		// Une inhibition ne tombe que pour une paire vraiment sondée et trouvée sans contact, hors de portée, ou dont un vaisseau
		// n'est plus là. Au tick d'un déverrouillage, les groupes ne sont recomposés qu'après ce balayage : le vaisseau du
		// train, membre non simulé d'un groupe statique ou dynamique, n'est pas balayé, ou, repère, il écarte le porteur comme
		// membre du même groupe ; la paire n'est alors pas sondée, et retirer l'inhibition reverrouillerait le patin
		// {@code parkTicks} plus tard.
		inhibited.removeIf(pair -> {
			if (touchingPairs.contains(pair)) {
				return false;
			}
			ShipEntity gearShip = present.get(pair.gearShip());
			ShipEntity carrier = present.get(pair.carrier());
			if (gearShip == null || carrier == null) {
				return true;
			}
			// Hors de portée (même test que le choix des vaisseaux sondés) : vaut aussi pour un vaisseau du train non balayé.
			if (!gearShip.getWorldBounds().inflate(1.0).intersects(carrier.getWorldBounds())) {
				return true;
			}
			return scanned.contains(pair.gearShip()) && !excluded.contains(pair);
		});
		for (List<GearContact> list : fresh.values()) {
			// Trains dont un contact est suspendu : libres tant qu'il dure, quel que soit l'autre vaisseau touché.
			Set<BlockPos> suspended = new HashSet<>();
			if (!inhibited.isEmpty()) {
				for (GearContact contact : list) {
					if (inhibited.contains(new ShipPair(contact.gearShip().getUUID(), contact.carrier().getUUID()))) {
						suspended.add(contact.gearPos());
					}
				}
			}
			for (GearContact contact : list) {
				if (!contact.slow()) {
					continue;
				}
				PairKey key = new PairKey(contact.gearShip().getUUID(), contact.gearPos(), contact.carrier().getUUID());
				int ticks = counters.merge(key, 1, Integer::sum);
				// Patin déjà lié testé avant les droits (qui parcourent les constructions) : un vaisseau garé ne paie rien.
				if (ticks >= ShipSettings.parkTicks && !suspended.contains(contact.gearPos())
					&& contact.gearShip().dock().linkAt(DockLink.Kind.GEAR, contact.gearPos()) == null
					&& DockPermissions.gearAutoLockAllowed(contact.gearShip(), contact.carrier())) {
					service.lockGear(contact, null, DockLink.LockMode.AUTO);
					counters.remove(key);
				}
			}
		}
	}

	private static boolean sameCluster(ShipEntity a, ShipEntity b) {
		ShipCluster cluster = a.dock().cluster();
		return cluster != null && cluster.contains(b);
	}

	/** Bloc de {@code other} touché par l'un des cinq points sondés devant la case de patin {@code padPos}, ou null. */
	private static @Nullable BlockPos probe(ShipEntity ship, BlockPos padPos, Direction facing, ShipEntity other) {
		ShipTransform pose = ship.getTransform();
		ShipTransform otherPose = other.getTransform();
		ShipShapes shapes = new ShipShapes(other.getStorage());
		int axis = facing.getAxis().ordinal();
		int u = (axis + 1) % 3;
		int v = (axis + 2) % 3;
		double[] center = {
			padPos.getX() + 0.5 + facing.getStepX() * (0.5 + PROBE_DEPTH),
			padPos.getY() + 0.5 + facing.getStepY() * (0.5 + PROBE_DEPTH),
			padPos.getZ() + 0.5 + facing.getStepZ() * (0.5 + PROBE_DEPTH)};
		double[] local = new double[3];
		Vector3d world = new Vector3d();
		Vector3d inOther = new Vector3d();
		for (int probe = 0; probe < 5; probe++) {
			System.arraycopy(center, 0, local, 0, 3);
			if (probe > 0) {
				int tangent = probe <= 2 ? u : v;
				local[tangent] += (probe % 2 == 0 ? 1 : -1) * PROBE_SPREAD;
			}
			pose.localToWorld(local[0], local[1], local[2], world);
			otherPose.worldToLocal(world, inOther);
			int x = Mth.floor(inOther.x);
			int y = Mth.floor(inOther.y);
			int z = Mth.floor(inOther.z);
			BlockBoxes boxes = shapes.boxesAt(x, y, z);
			if (boxes.boxContaining(inOther.x - x, inOther.y - y, inOther.z - z) >= 0) {
				return new BlockPos(x, y, z);
			}
		}
		return null;
	}

	/** Vitesse relative au patin sous les seuils du garage. */
	private static boolean slowRelative(ShipEntity ship, ShipEntity other, BlockPos gearPos) {
		Vector3d point = ship.getTransform().localToWorld(gearPos.getX() + 0.5, gearPos.getY() + 0.5, gearPos.getZ() + 0.5, new Vector3d());
		Vector3d a = new Vector3d(point).sub(ship.getTransform().position());
		a.set(new Vector3d(ship.getAngularVelocity()).cross(a)).add(ship.getVelocity());
		Vector3d b = new Vector3d(point).sub(other.getTransform().position());
		b.set(new Vector3d(other.getAngularVelocity()).cross(b)).add(other.getVelocity());
		double angular = new Vector3d(ship.getAngularVelocity()).sub(other.getAngularVelocity()).length();
		return a.distance(b) <= ShipSettings.parkMaxLinearSpeed && angular <= ShipSettings.parkMaxAngularSpeed;
	}

	/** Oublie tout (déchargement du niveau). */
	void clear() {
		counters.clear();
		inhibited.clear();
		contacts.clear();
		regrabAfter.clear();
	}
}
