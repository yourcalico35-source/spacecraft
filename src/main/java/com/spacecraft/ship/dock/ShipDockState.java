package com.spacecraft.ship.dock;

import com.mojang.serialization.Codec;
import com.mojang.serialization.Dynamic;
import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.collision.CollisionBody;
import com.spacecraft.ship.physics.world.SimBody;
import com.spacecraft.ship.wheel.WheelService;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.joml.Matrix3d;
import org.jspecify.annotations.Nullable;

/**
 * Amarrage d'un vaisseau (P8_DESIGN §5) : ses liens ({@link DockLink} : connecteurs, trains d'atterrissage, plaques
 * magnétiques) et son appartenance à un groupe rigide ({@link ShipCluster}). Un champ par {@link ShipEntity}, sauvegardé
 * sous la clé NBT {@value #NBT_KEY} ({@code {links: [...]}}) par délégation ({@link #save}, {@link #load}) : un transit
 * orbital recrée le vaisseau depuis ce NBT, les liens voyagent avec lui.
 *
 * <p>Persistance tolérante : une entrée illisible est écartée (journalisée) sans perdre les autres ; un NBT {@code dock}
 * d'un format inconnu (pas de liste {@code links}) est gardé tel quel et réécrit à l'identique.
 *
 * <p>Points d'accroche lus par {@code ShipEntity} et le contrôleur de vol (posés au lot 0, remplis ici) : corps du groupe
 * pour le membre-repère ({@link #physicsBody}), masse et inertie du groupe dans les axes du membre
 * ({@link #physicsMass}, {@link #physicsInertia}), membre de commande seul actif ({@link #isFlightControlActive}), réveil
 * relayé au repère ({@link #onWakeRequested}), tickets d'un groupe ({@link #groupOccupied}), réindexation d'un partenaire
 * ({@link #rekey}, lot C), coque composée d'un groupe garé ({@link #configureCollision}, B5). Le monde physique lit
 * {@link #physicsMode} (membre dérivé ou figé : pas de physique propre, {@code ShipEntity#beginPhysics} renvoie faux).
 */
public final class ShipDockState {
	/** Clé NBT des liens dans la sauvegarde du vaisseau. */
	public static final String NBT_KEY = "dock";
	private static final String LINKS_KEY = "links";

	/** Nature et case d'un lien. */
	private record Place(DockLink.Kind kind, BlockPos pos) {
		static Place of(DockLink link) {
			return new Place(link.kind(), link.selfPos());
		}
	}

	/** Physique d'un vaisseau pour le tick, selon son groupe. */
	public enum PhysicsMode {
		/** Sa propre physique (vaisseau seul), ou celle de son groupe s'il en est le membre-repère. */
		OWN,
		/** Membre d'un groupe dynamique : pose dérivée du corps du groupe, état de mouvement du repère. */
		FOLLOW,
		/** Membre d'un groupe statique ou retenu : ni simulé ni déplacé. */
		FROZEN
	}

	private final List<DockLink> links = new ArrayList<>();
	/**
	 * Premier lien de la liste pour chaque nature et chaque case ({@link #linkAt}), tenu à jour avec elle : cherché pour chaque lien à chaque
	 * tick, un parcours de la liste coûtait le carré de leur nombre (audit de sécurité de la 0.3.0).
	 */
	private final Map<Place, DockLink> byPlace = new HashMap<>();
	/** NBT {@code dock} d'un format inconnu, réécrit tel quel ; null sinon. */
	private @Nullable Tag unknownRaw;
	/** Groupe courant (transitoire, posé par {@link DockingService}) ; null : hors groupe. */
	private @Nullable ShipCluster cluster;
	/** Revenu d'un masquage, en attente de la reformation de son groupe ({@link DockingService}) : figé jusque-là. */
	private boolean rejoinHold;
	/** Incrémenté à chaque changement des liens (caches, tests). */
	private int version;
	/**
	 * Pose imposée hors simulation depuis le dernier post-tick (articulation d'un groupe statique, recalage à la formation,
	 * P9) : le prochain post-tick la diffuse comme une pose qui a bougé.
	 */
	private boolean poseChanged;

	// --- Liens ---------------------------------------------------------------------------------

	/** Vrai si le vaisseau n'a aucun lien. */
	public boolean isEmpty() {
		return links.isEmpty() && unknownRaw == null;
	}

	public boolean hasLinks() {
		return !links.isEmpty();
	}

	/** Liens (vue non modifiable). */
	public List<DockLink> links() {
		return Collections.unmodifiableList(links);
	}

	public int version() {
		return version;
	}

	/**
	 * Sous-grille, au sens de la limite de vaisseaux par joueur ({@code ShipLimits}, règle « un groupe = une grille ») : le vaisseau
	 * est la tête d'une articulation (rotor, charnière, piston), lien {@code JOINT} du côté de la tête, que sa base soit posée sur un
	 * vaisseau ou dans le monde (depuis le 2026-12-23). Chaînes comprises : une tête portée par une base posée sur une autre tête en
	 * est une aussi. Elle fait partie du vaisseau ou de la base qui la porte et ne compte pas ; détachée, elle n'en est plus une.
	 */
	public boolean isSubgrid() {
		return isSubgridWithout(null);
	}

	/** Comme {@link #isSubgrid}, sans compter le lien {@code ignored} (détachement envisagé de ce lien). */
	public boolean isSubgridWithout(@Nullable DockLink ignored) {
		for (DockLink link : links) {
			if (link != ignored && isHeadSide(link)) {
				return true;
			}
		}
		return false;
	}

	private static boolean isHeadSide(DockLink link) {
		return link.kind() == DockLink.Kind.JOINT && link.joint() != null && !link.joint().base();
	}

	/**
	 * Le vaisseau porte-t-il une tête d'articulation (lien {@code JOINT} du côté de la base), sans compter le lien {@code ignored}
	 * (détachement envisagé, ou null) ? Limite de vaisseaux : il compte alors pour elle, même réduit à cette base
	 * ({@code SingleBlockGrids}).
	 */
	public boolean carriesHeadWithout(@Nullable DockLink ignored) {
		for (DockLink link : links) {
			if (link != ignored && link.kind() == DockLink.Kind.JOINT && link.joint() != null && link.joint().base()) {
				return true;
			}
		}
		return false;
	}

	/** Lien porté au bloc local {@code selfPos} de cette nature, ou null. */
	public @Nullable DockLink linkAt(DockLink.Kind kind, BlockPos selfPos) {
		return byPlace.get(new Place(kind, selfPos));
	}

	/** Lien réciproque de {@code link} (porté par le vaisseau {@code self}) parmi ceux de ce vaisseau, ou null. */
	@Nullable DockLink reciprocalOf(DockLink link, Endpoint self) {
		DockLink there = linkAt(link.kind(), link.otherPos());
		if (there == null || link.isReciprocal(there, self)) {
			return there;
		}
		if (byPlace.size() != links.size()) {
			// Sauvegarde qui déclare plusieurs liens pour une même case : le bon peut être derrière le premier.
			for (DockLink candidate : links) {
				if (link.isReciprocal(candidate, self)) {
					return candidate;
				}
			}
		}
		return null;
	}

	/** Refait {@link #byPlace} : le premier lien d'une case l'emporte. */
	private void index() {
		byPlace.clear();
		for (DockLink link : links) {
			byPlace.putIfAbsent(Place.of(link), link);
		}
	}

	/** Ajoute un lien (un lien de même nature au même bloc est remplacé). */
	public void addLink(DockLink link) {
		if (byPlace.put(Place.of(link), link) != null) {
			links.removeIf(existing -> existing.kind() == link.kind() && existing.selfPos().equals(link.selfPos()));
		}
		links.add(link);
		version++;
	}

	/** Retire les liens qui satisfont {@code filter} ; renvoie ceux retirés (lot C : liens d'une pièce qui part). */
	public List<DockLink> removeLinks(Predicate<DockLink> filter) {
		List<DockLink> removed = new ArrayList<>();
		links.removeIf(link -> {
			if (filter.test(link)) {
				removed.add(link);
				return true;
			}
			return false;
		});
		for (DockLink link : removed) {
			byPlace.remove(Place.of(link), link);
		}
		if (byPlace.size() != links.size()) {
			index();
		}
		if (!removed.isEmpty()) {
			version++;
		}
		return removed;
	}

	/**
	 * Un vaisseau lié a changé d'identité ({@code from} → {@code to}) et ses positions locales passent par {@code mapping}
	 * (identité pour une scission). Les liens de ce vaisseau qui le citent sont réécrits ; renvoie leur nombre.
	 */
	public int rekey(UUID from, UUID to, LocalMapping mapping) {
		return rekey(from, to, mapping, link -> true);
	}

	/**
	 * Comme {@link #rekey(UUID, UUID, LocalMapping)}, pour les seuls liens qui satisfont {@code filter} (lot C : une scission
	 * ne déplace que les liens dont le bloc de l'autre extrémité, {@code otherPos}, est dans la partie détachée).
	 */
	public int rekey(UUID from, UUID to, LocalMapping mapping, Predicate<DockLink> filter) {
		int count = 0;
		Endpoint target = new Endpoint.ShipEndpoint(to);
		for (int i = 0; i < links.size(); i++) {
			DockLink link = links.get(i);
			if (from.equals(link.other().shipOrNull()) && filter.test(link)) {
				links.set(i, link.rekeyOther(target, mapping));
				count++;
			}
		}
		if (count > 0) {
			index();
			version++;
		}
		return count;
	}

	// --- Groupe --------------------------------------------------------------------------------

	/** Groupe courant, ou null. */
	public @Nullable ShipCluster cluster() {
		return cluster;
	}

	void setCluster(@Nullable ShipCluster cluster) {
		this.cluster = cluster;
	}

	/** Membre d'un groupe (plusieurs vaisseaux, ou relié à un connecteur du monde). */
	public boolean isDocked() {
		return cluster != null;
	}

	/** Membre-repère de son groupe, ou lui-même hors groupe. */
	public ShipEntity frame(ShipEntity ship) {
		return cluster != null ? cluster.frame() : ship;
	}

	/** Physique de ce vaisseau pour le tick (monde physique, lot B). */
	public PhysicsMode physicsMode(ShipEntity ship) {
		if (cluster == null || !cluster.contains(ship)) {
			return rejoinHold ? PhysicsMode.FROZEN : PhysicsMode.OWN;
		}
		return cluster.modeOf(ship);
	}

	/** Gel d'un vaisseau revenu d'un masquage, hors groupe, jusqu'à la reformation de son groupe (posé par l'amarrage). */
	public void setRejoinHold(boolean hold) {
		rejoinHold = hold;
	}

	/** Corps simulé à la place du corps propre (membre-repère d'un groupe dynamique) ; null : corps propre. */
	public @Nullable SimBody physicsBody(ShipEntity ship) {
		return cluster != null && cluster.isDynamic() && cluster.frame() == ship ? cluster.newBody() : null;
	}

	/**
	 * Prépare l'état de collision du vaisseau pour une lecture hors simulation (contact des patins ou des roues d'un vaisseau
	 * garé) : coques et roues de tous les membres pour le repère d'un groupe dynamique (B5, {@link ClusterBody#configureCollision}),
	 * sa seule coque et ses roues sinon.
	 */
	public void configureCollision(ShipEntity ship, CollisionBody collision) {
		if (cluster != null && cluster.isDynamic() && cluster.frame() == ship) {
			ClusterBody.configureCollision(cluster, collision);
		} else {
			// Partie 0 = ce vaisseau (propriétaire compris) : un vaisseau relu a un état de collision neuf, sans propriétaire, et
			// WheelService.configure ne prend que les roues des parties qui en ont un (sinon aucun jeu de roues, contact « libre »
			// au lieu d'« inconnu », et un véhicule garé au frein à main se dégarerait au chargement).
			collision.bindShip(ship, ship.getStorage());
			WheelService.configure(ship, collision);
		}
	}

	private boolean inDynamicGroup(ShipEntity ship) {
		return cluster != null && cluster.isDynamic() && cluster.contains(ship);
	}

	/** Masse vue par le contrôleur de vol : celle du groupe dynamique, sinon la sienne. */
	public double physicsMass(ShipEntity ship) {
		return inDynamicGroup(ship) ? cluster.totalMass() : ship.getMass();
	}

	/**
	 * Inertie vue par le contrôleur de vol, autour du centre de masse, axes de ce vaisseau : celle du groupe ramenée dans
	 * ses axes ({@code R_kᵀ I R_k}), sinon la sienne.
	 */
	public Matrix3d physicsInertia(ShipEntity ship, Matrix3d dest) {
		if (!inDynamicGroup(ship)) {
			return ship.getInertia(dest);
		}
		Matrix3d inertia = cluster.composite().inertia();
		Matrix3d rotation = cluster.transformOf(ship).rotationMatrix(new Matrix3d());
		return dest.set(rotation).transpose().mul(inertia).mul(rotation);
	}

	/**
	 * Commandes de vol actives pour ce vaisseau, si sa règle propre ({@code ownRule} : un poste et pas de croisière) les
	 * autorise : dans un groupe dynamique, seul le membre de commande (D4).
	 */
	public boolean isFlightControlActive(ShipEntity ship, boolean ownRule) {
		return ownRule && (!inDynamicGroup(ship) || cluster.controlMember() == ship);
	}

	/**
	 * Membre passif d'un groupe dynamique : il en fait partie sans en être le membre de commande (ses commandes de vol ne valent pas ;
	 * le pilote automatique s'y coupe, REMOTE_CONTROL_DESIGN lot 5).
	 */
	public boolean isPassiveMember(ShipEntity ship) {
		return inDynamicGroup(ship) && cluster.controlMember() != ship;
	}

	/** Un réveil du vaisseau a été demandé : un membre d'un groupe dynamique le relaie au membre-repère. */
	public void onWakeRequested(ShipEntity ship) {
		if (inDynamicGroup(ship) && cluster.frame() != ship && !cluster.frame().isRemoved()) {
			cluster.frame().wakeUp();
		}
	}

	/** La pose a été imposée hors simulation (articulation, P9) : le prochain post-tick la traite comme une pose qui a bougé. */
	public void markPoseChanged() {
		poseChanged = true;
	}

	/** Lit et efface la marque {@link #markPoseChanged} (monde physique, au post-tick). */
	public boolean consumePoseChanged() {
		boolean changed = poseChanged;
		poseChanged = false;
		return changed;
	}

	/** Un autre membre du groupe est occupé (tickets de chunks, P8_DESIGN §5.9). */
	public boolean groupOccupied(ShipEntity ship) {
		return cluster != null && cluster.anyOccupied(ship);
	}

	// --- Persistance ---------------------------------------------------------------------------

	/** Relit la clé {@value #NBT_KEY} (absente : aucun lien). Le groupe sera recomposé en phase d'amarrage. */
	public void load(ValueInput input) {
		links.clear();
		byPlace.clear();
		unknownRaw = null;
		cluster = null;
		version++;
		Tag raw = input.read(NBT_KEY, Codec.PASSTHROUGH).map(dynamic -> dynamic.convert(NbtOps.INSTANCE).getValue()).orElse(null);
		if (raw == null) {
			return;
		}
		if (!(raw instanceof CompoundTag compound) || !(compound.get(LINKS_KEY) instanceof ListTag list)) {
			SpaceCraft.LOGGER.warn("Liens d'amarrage d'un format inconnu ({}) : gardés tels quels", raw);
			unknownRaw = raw.copy();
			return;
		}
		for (Tag entry : list) {
			DockLink.CODEC.parse(NbtOps.INSTANCE, entry).resultOrPartial(error ->
				SpaceCraft.LOGGER.warn("Lien d'amarrage illisible écarté ({}) : {}", error, entry)).ifPresent(links::add);
		}
		index();
	}

	/** Écrit la clé {@value #NBT_KEY} s'il y a des liens (ou un NBT inconnu gardé tel quel). */
	public void save(ValueOutput output) {
		if (unknownRaw != null && links.isEmpty()) {
			output.store(NBT_KEY, Codec.PASSTHROUGH, new Dynamic<>(NbtOps.INSTANCE, unknownRaw));
			return;
		}
		if (links.isEmpty()) {
			return;
		}
		ListTag list = new ListTag();
		for (DockLink link : links) {
			DockLink.CODEC.encodeStart(NbtOps.INSTANCE, link).resultOrPartial(error ->
				SpaceCraft.LOGGER.error("Lien d'amarrage non sauvegardé ({}) : {}", error, link)).ifPresent(list::add);
		}
		CompoundTag compound = new CompoundTag();
		compound.put(LINKS_KEY, list);
		output.store(NBT_KEY, Codec.PASSTHROUGH, new Dynamic<>(NbtOps.INSTANCE, compound));
	}
}
