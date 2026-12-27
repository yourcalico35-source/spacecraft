package com.spacecraft.ship.joint;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.Endpoint;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.math.ShipTransform;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Articulations d'une construction qui change d'état, posée dans le monde ⇄ vaisseau (P9_DESIGN §5.16). Le joueur voit une seule
 * construction ; pour la physique, chaque tête de piston, de rotor ou de charnière reste un vaisseau à part, dans les deux états.
 * Convertir la construction, c'est donc déplacer les blocs de la grille qui porte la première base ({@code ShipAssembler},
 * {@code ShipDisassembler}) et <em>réécrire</em> les liens de ses têtes, qui citaient cette grille : base du monde
 * ({@link WorldJointLink} et {@link Endpoint.WorldEndpoint}) ⇄ base à bord ({@code DockLink} des deux côtés). Les liens entre deux
 * têtes (chaînes) ne citent que des vaisseaux et ne changent pas.
 *
 * <p>Tout ou rien : {@link #planAssembly} et {@link #planDisassembly} contrôlent toute la construction avant la moindre
 * modification et rendent un refus à afficher ; {@code commit} (assemblage) puis {@code release} et {@code bind} (désassemblage) ne
 * refusent plus rien. Ne sont suivis que les liens {@code JOINT} : un vaisseau amarré par connecteur ou par plaque magnétique n'est
 * pas converti ; amarré à une tête, il le reste.
 */
public final class JointConversion {
	private JointConversion() {
	}

	// --- Racine de la construction ----------------------------------------------------------------------------------

	/**
	 * Grille qui porte la construction articulée d'un vaisseau : un vaisseau ({@code ship} ; lui-même s'il n'est la tête de
	 * personne), une base posée dans le monde ({@code worldBase}), ou un refus (partie pas chargée).
	 */
	public record Root(@Nullable ShipEntity ship, @Nullable BlockPos worldBase, @Nullable Component refusal) {
	}

	/** Racine de la construction de {@code ship} : de tête en base, jusqu'à la grille qui n'est la tête d'aucune base. */
	public static Root rootOf(ServerLevel level, ShipEntity ship) {
		DockingService docking = DockingService.get(level);
		Set<UUID> seen = new HashSet<>();
		ShipEntity current = ship;
		while (seen.add(current.getUUID())) {
			ShipEntity parent = null;
			for (DockLink link : current.dock().links()) {
				if (!isHeadSide(link)) {
					continue;
				}
				switch (link.other()) {
					case Endpoint.WorldEndpoint world -> {
						if (!world.dimension().equals(level.dimension())) {
							continue;
						}
						BlockPos pos = world.pos();
						if (level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) {
							return new Root(null, null, partUnloaded());
						}
						if (level.getBlockEntity(pos) instanceof JointBaseBlockEntity base && cites(base.worldLink(), current, link.selfPos())) {
							return new Root(null, pos, null);
						}
					}
					case Endpoint.ShipEndpoint end -> {
						Partner partner = partner(level, docking, end.ship());
						if (partner.refusal() != null) {
							return new Root(null, null, partner.refusal());
						}
						if (parent == null && partner.ship() != null && reciprocal(current, link, partner.ship())) {
							parent = partner.ship();
						}
					}
				}
			}
			if (parent == null) {
				return new Root(current, null, null);
			}
			current = parent;
		}
		// Boucle de têtes (jamais créée : JointHeads refuse) : le vaisseau visé, comme avant.
		return new Root(ship, null, null);
	}

	/** Refus de poser au sol une partie d'une construction dont la base est déjà dans le monde, en {@code worldBase}. */
	public static Component alreadyStatic(BlockPos worldBase) {
		return Component.translatable("message.spacecraft.joint.convert.already_static", worldBase.toShortString());
	}

	// --- Monde → vaisseau -------------------------------------------------------------------------------------------

	/** Tête liée à une base du monde qui part à bord : son lien vers la base. */
	private record WorldHead(ShipEntity head, DockLink link) {
	}

	/** Articulations des blocs à assembler : {@code refusal} non null si la construction ne peut pas être convertie en entier. */
	public record Assembly(@Nullable Component refusal, List<WorldHead> heads, Totals totals) {
		private static Assembly refused(Component refusal) {
			return new Assembly(refusal, List.of(), Totals.NONE);
		}

		public boolean isEmpty() {
			return heads.isEmpty();
		}

		/** Vaisseaux des têtes reliées directement à la grille convertie (à écrire sur disque avec elle). */
		public List<ShipEntity> ships() {
			return heads.stream().map(WorldHead::head).toList();
		}

		/**
		 * La grille est devenue {@code ship} (coin local en {@code origin}) : chaque tête est liée à sa base à bord, avec la même
		 * géométrie et la même valeur (elle est dans la block entity de la base) ; rien ne bouge. Groupe composé tout de suite :
		 * aucun tick où les deux moitiés tomberaient chacune de leur côté.
		 */
		public void commit(ServerLevel level, ShipEntity ship, BlockPos origin) {
			if (heads.isEmpty()) {
				return;
			}
			LocalMapping toLocal = new LocalMapping(AxisRotation.IDENTITY, BlockPos.ZERO.subtract(origin));
			Endpoint shipEnd = new Endpoint.ShipEndpoint(ship.getUUID());
			for (WorldHead head : heads) {
				DockLink link = head.link().rekeyOther(shipEnd, toLocal);
				head.head().dock().addLink(link);
				ship.dock().addLink(link.reversed(new Endpoint.ShipEndpoint(head.head().getUUID())));
			}
			DockingService.get(level).refreshNow();
			SpaceCraft.LOGGER.debug("Vaisseau {} assemblé : {} articulation(s) gardée(s)", ship.getId(), heads.size());
		}
	}

	/**
	 * Têtes des bases posées en {@code positions} (blocs à assembler). Refus : tête pas chargée ou illisible, ou vaisseau de la
	 * construction que {@code actor} ne peut pas modifier (il emporterait celui d'un autre). Un lien périmé (tête disparue, ou qui ne
	 * cite plus cette base) est ignoré.
	 */
	public static Assembly planAssembly(ServerLevel level, Collection<BlockPos> positions, @Nullable Player actor) {
		DockingService docking = DockingService.get(level);
		List<WorldHead> heads = new ArrayList<>();
		for (BlockPos pos : positions) {
			WorldJointLink worldLink = level.getBlockState(pos).hasBlockEntity() && level.getBlockEntity(pos) instanceof JointBaseBlockEntity base
				? base.worldLink() : null;
			if (worldLink == null) {
				continue;
			}
			Partner partner = partner(level, docking, worldLink.ship());
			if (partner.refusal() != null) {
				return Assembly.refused(partner.refusal());
			}
			DockLink link = partner.ship() == null ? null : partner.ship().dock().linkAt(DockLink.Kind.JOINT, worldLink.head());
			if (link != null && isHeadSide(link) && link.other().equals(new Endpoint.WorldEndpoint(level.dimension(), pos))) {
				heads.add(new WorldHead(partner.ship(), link));
			}
		}
		if (heads.isEmpty()) {
			return new Assembly(null, List.of(), Totals.NONE);
		}
		Parts parts = parts(level, docking, heads.stream().map(WorldHead::head).toList(), null, link -> link.kind() == DockLink.Kind.JOINT);
		Component refusal = parts.refusal() != null ? parts.refusal() : denied(parts.ships(), actor);
		return refusal != null ? Assembly.refused(refusal) : new Assembly(null, List.copyOf(heads), Totals.of(parts.ships()));
	}

	// --- Vaisseau → monde -------------------------------------------------------------------------------------------

	/** Tête de la base à bord en {@code localBase} du vaisseau à désassembler, et son lien réécrit vers la base du monde. */
	private record FreedHead(ShipEntity head, BlockPos localBase, DockLink link) {
	}

	/** Vaisseau d'un bras et sa pose une fois la grille de la base recalée sur les cases du monde. */
	private record Moved(ShipEntity ship, ShipTransform pose) {
	}

	/**
	 * Articulations d'un vaisseau à désassembler : {@code refusal} non null si la construction ne peut pas être convertie en entier
	 * ({@code obstructed} : parce qu'un bras entrerait dans un bloc, à cet emplacement de la grille).
	 */
	public record Disassembly(@Nullable Component refusal, boolean obstructed, List<FreedHead> heads, List<Moved> moved, Totals totals) {
		private static Disassembly refused(Component refusal) {
			return new Disassembly(refusal, false, List.of(), List.of(), Totals.NONE);
		}

		public boolean isEmpty() {
			return heads.isEmpty();
		}

		/** Vaisseaux des bras, tous déplacés avec la grille convertie (à écrire sur disque avec elle). */
		public List<ShipEntity> ships() {
			return moved.stream().map(Moved::ship).toList();
		}

		/**
		 * Cases du monde où tombera le bloc de tête de chaque base posée, bras recalés : elles sont jugées avec les blocs posés par les
		 * mods de protection, comme les cases de tête d'un plan imprimé. Le reste des bras est fait de vaisseaux avant comme après.
		 */
		public List<BlockPos> headCells() {
			List<BlockPos> cells = new ArrayList<>(heads.size());
			for (FreedHead head : heads) {
				for (Moved member : moved) {
					if (member.ship() == head.head()) {
						cells.add(BlockPos.containing(member.pose().toWorld(Vec3.atCenterOf(head.link().selfPos()))));
						break;
					}
				}
			}
			return cells;
		}

		/** {@code player} est à bord d'un bras, debout ou assis : il le suivra, sans changer de place par rapport à la grille. */
		public boolean carries(ServerPlayer player) {
			if (moved.isEmpty()) {
				return false;
			}
			ShipEntity ship = player.getRootVehicle() instanceof ShipEntity seated ? seated : ServerShipAttachments.shipOf(player);
			return ship != null && moved.stream().anyMatch(member -> member.ship() == ship);
		}

		/** Blocs posés, vaisseau pas encore retiré : les têtes citent leur base du monde, le retrait de {@code ship} ne les détache plus. */
		public void release(ShipEntity ship) {
			for (FreedHead head : heads) {
				ship.dock().removeLinks(link -> link.kind() == DockLink.Kind.JOINT && link.selfPos().equals(head.localBase()));
				head.head().dock().addLink(head.link());
			}
		}

		/**
		 * Contenu des block entities relu : chaque base du monde est liée à sa tête, les bras suivent le recalage de la grille
		 * (téléportation : les joueurs debout dessus suivent) et le groupe est composé tout de suite.
		 */
		public void bind(ServerLevel level) {
			if (heads.isEmpty()) {
				return;
			}
			for (FreedHead head : heads) {
				BlockPos pos = head.link().otherPos();
				if (level.getBlockEntity(pos) instanceof JointBaseBlockEntity base && head.link().joint() != null) {
					base.setWorldLink(new WorldJointLink(head.head().getUUID(), head.link().selfPos(), head.link().joint().axis(), head.link().transform()));
				} else {
					SpaceCraft.LOGGER.error("Désassemblage : base d'articulation absente en {}, tête {} détachée", pos.toShortString(), head.head().getId());
				}
			}
			for (Moved member : moved) {
				member.ship().teleportPose(member.pose().position(), member.pose().rotation());
				member.ship().stopMotion();
			}
			DockingService.get(level).refreshNow();
		}
	}

	/**
	 * Têtes des bases à bord de {@code ship}, dont chaque bloc local va en {@code toWorld} dans le monde. Les bras (tout ce qui tient
	 * aux têtes, vaisseaux amarrés dessus compris) suivent la grille d'un seul bloc rigide. Refus : partie pas chargée ou illisible,
	 * vaisseau à déplacer que {@code actor} ne peut pas modifier, bras tenu ailleurs (vaisseau ancré, base ou connecteur du monde,
	 * amarrage à plus lourd que la construction, qui ne doit pas tourner autour d'elle), ou bras qui entrerait dans un bloc
	 * ({@link ArmClearance}).
	 */
	public static Disassembly planDisassembly(ServerLevel level, ShipEntity ship, LocalMapping toWorld, @Nullable Player actor) {
		DockingService docking = DockingService.get(level);
		List<FreedHead> heads = new ArrayList<>();
		for (DockLink link : ship.dock().links()) {
			if (link.kind() != DockLink.Kind.JOINT || link.joint() == null || !link.joint().base()) {
				continue;
			}
			UUID other = link.other().shipOrNull();
			if (other == null) {
				continue;
			}
			Partner partner = partner(level, docking, other);
			if (partner.refusal() != null) {
				return Disassembly.refused(partner.refusal());
			}
			ShipEntity head = partner.ship();
			DockLink headLink = head == null ? null : head.dock().linkAt(DockLink.Kind.JOINT, link.otherPos());
			if (headLink != null && isHeadSide(headLink) && link.isReciprocal(headLink, new Endpoint.ShipEndpoint(ship.getUUID()))) {
				heads.add(new FreedHead(head, link.selfPos(),
					headLink.rekeyOther(new Endpoint.WorldEndpoint(level.dimension(), toWorld.apply(link.selfPos())), toWorld)));
			}
		}
		if (heads.isEmpty()) {
			return new Disassembly(null, false, List.of(), List.of(), Totals.NONE);
		}
		List<ShipEntity> starts = heads.stream().map(FreedHead::head).toList();
		Parts arms = parts(level, docking, starts, ship, link -> true);
		Component refusal = arms.refusal() != null ? arms.refusal() : denied(arms.ships(), actor);
		if (refusal != null) {
			return Disassembly.refused(refusal);
		}
		// Parties de la construction : déjà parcourues avec les bras, donc toutes chargées.
		Totals totals = Totals.of(parts(level, docking, starts, ship, link -> link.kind() == DockLink.Kind.JOINT).ships());
		double docked = Totals.of(arms.ships()).mass() - totals.mass();
		if (arms.fixed() || docked > ship.getMass() + totals.mass()) {
			return Disassembly.refused(Component.translatable("message.spacecraft.joint.convert.arm_fixed"));
		}
		// Recalage de la grille : pose courante → blocs du monde. Les bras gardent exactement leur place par rapport à elle.
		LocalTransform snap = DockLink.continuous(toWorld).compose(JointService.worldOf(ship).inverse());
		Set<ShipEntity> moving = Collections.newSetFromMap(new IdentityHashMap<>());
		moving.addAll(arms.ships());
		moving.add(ship);
		ArmClearance clearance = new ArmClearance(level, moving);
		List<Moved> moved = new ArrayList<>(arms.ships().size());
		for (ShipEntity member : arms.ships()) {
			ShipTransform from = member.getTransform();
			ShipTransform to = new ShipTransform(snap.apply(from.position(), new Vector3d()),
				new Quaterniond(snap.rotation()).mul(from.rotation()).normalize(), from.centerOfMass());
			ArmClearance.Obstacle obstacle = clearance.find(member, to);
			if (obstacle != null) {
				return obstacle.blocking() == null ? Disassembly.refused(partUnloaded())
					: new Disassembly(Component.translatable("message.spacecraft.joint.convert.arm_obstructed", obstacle.blocking().toShortString()),
						true, List.of(), List.of(), Totals.NONE);
			}
			moved.add(new Moved(member, to));
		}
		return new Disassembly(null, false, List.copyOf(heads), List.copyOf(moved), totals);
	}

	// --- Parcours ---------------------------------------------------------------------------------------------------

	/** Autre extrémité d'un lien : vaisseau chargé, ou {@code refusal} (pas chargé, illisible), ou rien (disparu : lien périmé). */
	private record Partner(@Nullable ShipEntity ship, @Nullable Component refusal) {
	}

	private static Partner partner(ServerLevel level, DockingService docking, UUID uuid) {
		if (level.getEntity(uuid) instanceof ShipEntity ship && !ship.isRemoved() && !ship.isStaleCopy()) {
			return ship.isUnreadable() ? new Partner(null, Component.translatable("message.spacecraft.ship.unreadable", ship.getId()))
				: new Partner(ship, null);
		}
		return new Partner(null, docking.mayComeBack(uuid) ? partUnloaded() : null);
	}

	/**
	 * Vaisseaux atteints par des liens.
	 *
	 * @param fixed un lien vers le monde, ou un vaisseau ancré : l'ensemble ne peut pas bouger
	 */
	private record Parts(Collection<ShipEntity> ships, boolean fixed, @Nullable Component refusal) {
	}

	/** Vaisseaux reliés de proche en proche à {@code starts} par les liens {@code follow}, sans passer par {@code excluded}. */
	private static Parts parts(ServerLevel level, DockingService docking, List<ShipEntity> starts, @Nullable ShipEntity excluded,
			Predicate<DockLink> follow) {
		Map<UUID, ShipEntity> found = new LinkedHashMap<>();
		ArrayDeque<ShipEntity> queue = new ArrayDeque<>();
		for (ShipEntity start : starts) {
			if (found.putIfAbsent(start.getUUID(), start) == null) {
				queue.add(start);
			}
		}
		boolean fixed = false;
		while (!queue.isEmpty()) {
			ShipEntity ship = queue.poll();
			fixed |= ship.isAnchored();
			for (DockLink link : ship.dock().links()) {
				if (!follow.test(link)) {
					continue;
				}
				UUID other = link.other().shipOrNull();
				if (other == null) {
					fixed = true;
				} else if (!found.containsKey(other) && (excluded == null || !other.equals(excluded.getUUID()))) {
					Partner partner = partner(level, docking, other);
					if (partner.refusal() != null) {
						return new Parts(found.values(), fixed, partner.refusal());
					}
					if (partner.ship() != null) {
						found.put(other, partner.ship());
						queue.add(partner.ship());
					}
				}
			}
		}
		return new Parts(found.values(), fixed, null);
	}

	/** Refus du premier vaisseau que {@code actor} ne peut pas modifier (null : opérateur par commande, tout est permis). */
	private static @Nullable Component denied(Collection<ShipEntity> ships, @Nullable Player actor) {
		if (actor != null) {
			for (ShipEntity ship : ships) {
				if (!ShipOwnership.mayModify(actor, ship)) {
					return ShipOwnership.deniedMessage(ship);
				}
			}
		}
		return null;
	}

	/** Têtes d'une construction et ce qu'elles portent : nombre de grilles, blocs, masse (kg). */
	public record Totals(int grids, int blocks, double mass) {
		static final Totals NONE = new Totals(0, 0, 0.0);

		static Totals of(Collection<ShipEntity> ships) {
			int blocks = 0;
			double mass = 0.0;
			for (ShipEntity ship : ships) {
				blocks += ship.getStorage().builtCount();
				mass += ship.getMass();
			}
			return new Totals(ships.size(), blocks, mass);
		}
	}

	private static boolean isHeadSide(DockLink link) {
		return link.kind() == DockLink.Kind.JOINT && link.joint() != null && !link.joint().base();
	}

	private static boolean cites(@Nullable WorldJointLink link, ShipEntity head, BlockPos headPos) {
		return link != null && link.ship().equals(head.getUUID()) && link.head().equals(headPos);
	}

	private static boolean reciprocal(ShipEntity ship, DockLink link, ShipEntity partner) {
		DockLink back = partner.dock().linkAt(DockLink.Kind.JOINT, link.otherPos());
		return back != null && link.isReciprocal(back, new Endpoint.ShipEndpoint(ship.getUUID()));
	}

	private static Component partUnloaded() {
		return Component.translatable("message.spacecraft.joint.convert.part_unloaded");
	}
}
