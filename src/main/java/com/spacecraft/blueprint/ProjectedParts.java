package com.spacecraft.blueprint;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.mech.JointBase;
import com.spacecraft.content.block.mech.JointHeadBlock;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.Endpoint;
import com.spacecraft.ship.joint.JointBases;
import com.spacecraft.ship.joint.JointKey;
import com.spacecraft.ship.joint.WorldJointLink;
import com.spacecraft.ship.math.AxisRotation;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Parties mobiles d'une projection (P9_DESIGN §9.12), côté serveur : chacune est projetée dans la grille du vaisseau de sa tête, dès que cette
 * tête tient à la base prévue par le plan. En attendant, elle est « en attente » et compte dans ce qui reste à construire.
 *
 * <p><b>Où est la partie.</b> Le placement part du lien vivant, réciproque des deux côtés, et de sa transformation à zéro ; jamais de
 * l'orientation du bloc de tête, qu'on peut rattacher avec un quart de tour. L'angle ou l'extension est dans la base et non dans le lien : une
 * articulation qui bouge ne change rien ici, l'hologramme suit la pose du vaisseau de la tête.
 *
 * <p><b>Coût.</b> {@link #resolve} passe à chaque tick, avec une recherche par partie ({@link BlueprintSettings#MAX_PARTS} au plus) et sans
 * jamais charger de chunk. Tant que le lien est le même objet (il est remplacé, jamais modifié), la même projection est rendue. Thread du
 * serveur.
 */
final class ProjectedParts {
	/**
	 * Partie placée dans la grille du vaisseau de sa tête.
	 *
	 * @param link lien porté par la tête
	 */
	record Placed(ShipEntity ship, DockLink link, ProjectedPlan projection) {
	}

	private final ProjectedPlan main;
	private final Slot[] slots;

	private ProjectedParts(ProjectedPlan main) {
		this.main = main;
		this.slots = new Slot[main.plan().parts().size()];
		for (int i = 0; i < slots.length; i++) {
			slots[i] = new Slot(i + 1, main.plan().parts().get(i));
		}
	}

	/** Parties du plan que projette {@code main} (sa grille principale), ou null s'il n'en a pas. */
	static @Nullable ProjectedParts of(ProjectedPlan main) {
		return main.plan().parts().isEmpty() ? null : new ProjectedParts(main);
	}

	int count() {
		return slots.length;
	}

	/** Partie {@code index} (1 : la première), ou null si elle attend sa tête. */
	@Nullable Placed placed(int index) {
		return slots[index - 1].placed;
	}

	/** Grille qui porte la base de la partie {@code index} : la principale, ou celle d'une partie ; null : elle attend elle-même sa tête. */
	private @Nullable ProjectedPlan holder(int index) {
		int parent = slots[index - 1].part.parent();
		return parent == 0 ? main : slots[parent - 1].placed == null ? null : slots[parent - 1].placed.projection();
	}

	/** Partie {@code index} au repos dans la grille de sa base, si seule sa tête manque ; sinon null. */
	@Nullable ProjectedPlan headless(int index) {
		Slot slot = slots[index - 1];
		ProjectedPlan holder = slot.placed == null && !slot.headed ? holder(index) : null;
		return holder == null ? null : holder.atRest(index);
	}

	/**
	 * Parties en attente dont la base a pourtant une tête (bit {@code index − 1}) : boucle d'articulations, base d'un autre modèle, tête pas
	 * chargée. Aucune tête n'est à demander, et rien ne naîtra là : les soudeuses n'y vont pas, les clients ne montrent rien.
	 */
	int headed() {
		int headed = 0;
		for (Slot slot : slots) {
			if (slot.placed == null && slot.headed) {
				headed |= 1 << slot.index - 1;
			}
		}
		return headed;
	}

	/**
	 * Cherche les têtes, parents d'abord ; vrai si une partie est apparue, a disparu ou a changé de place, ou si la base d'une partie en attente a
	 * reçu ou perdu une tête.
	 *
	 * @param carrier vaisseau du projecteur (null : monde)
	 */
	boolean resolve(ServerLevel level, @Nullable ShipEntity carrier) {
		boolean changed = false;
		for (Slot slot : slots) {
			Placed before = slot.placed;
			boolean headed = slot.headed;
			slot.headed = false;
			int parent = slot.part.parent();
			Placed holder = parent == 0 ? null : slots[parent - 1].placed;
			slot.placed = parent != 0 && holder == null ? null
				: slot.find(level, holder == null ? carrier : holder.ship(), holder == null ? main : holder.projection());
			if (slot.placed != null && used(slot, carrier)) {
				// Boucle d'articulations : un même vaisseau ne reçoit pas deux grilles du plan.
				slot.placed = null;
			}
			changed |= slot.placed != before || slot.headed != headed;
		}
		return changed;
	}

	private boolean used(Slot slot, @Nullable ShipEntity carrier) {
		ShipEntity ship = slot.placed.ship();
		if (ship == carrier) {
			return true;
		}
		for (int i = 0; i < slot.index - 1; i++) {
			if (slots[i].placed != null && slots[i].placed.ship() == ship) {
				return true;
			}
		}
		return false;
	}

	/** Bilan de toutes les parties, en attente comprises. */
	ProjectionCompare.Report compare() {
		ProjectionCompare.Report total = ProjectionCompare.Report.EMPTY;
		for (Slot slot : slots) {
			total = total.plus(slot.placed == null ? slot.waiting() : ProjectionCompare.compare(slot.placed.projection(),
				GridCells.ship(slot.placed.ship().getStorage()), GridCells.shipRules(GridCells::constructible), null));
		}
		return total;
	}

	/** Coût de {@link #compare}, dans l'unité de {@link ProjectionService#compareCost}. */
	long compareCost() {
		long cost = 0L;
		for (Slot slot : slots) {
			cost += slot.placed == null ? slot.part.grid().blockCount() : ProjectionService.compareCost(slot.placed.projection());
		}
		return cost;
	}

	/** Une partie du plan et la dernière place trouvée. */
	private final class Slot {
		private final int index;
		private final BlueprintPart part;
		/** Résultat du tick : null tant que la partie attend sa tête. */
		private @Nullable Placed placed;
		/** La base prévue porte une tête, que la partie y soit projetée ou non. */
		private boolean headed;
		/** Dernière place trouvée, gardée tant que son lien et la grille qui porte la base ne changent pas. */
		private @Nullable Placed found;
		private @Nullable ProjectedPlan holder;
		private BlockPos baseCell = BlockPos.ZERO;
		/** Dernier état de la base reconnu comme celui du plan. */
		private @Nullable BlockState baseState;
		private ProjectionCompare.@Nullable Report waiting;

		private Slot(int index, BlueprintPart part) {
			this.index = index;
			this.part = part;
		}

		private ProjectionCompare.Report waiting() {
			if (waiting == null) {
				BlueprintTransform rest = rest();
				waiting = ProjectionCompare.waiting(new ProjectedPlan(main.plan(), index, rest, rest), GridCells::constructible, null);
			}
			return waiting;
		}

		private BlueprintTransform rest() {
			return main.plan().atRest(index, main.transform());
		}

		/** Place de la partie, d'après la base que prévoit {@code parent} dans la grille de {@code ship} (null : monde) ; null : pas de tête. */
		private @Nullable Placed find(ServerLevel level, @Nullable ShipEntity ship, ProjectedPlan parent) {
			if (parent != holder) {
				holder = parent;
				baseCell = parent.transform().toGrid(part.base());
				baseState = null;
				found = null;
			}
			UUID headShip;
			BlockPos headCell;
			BlockState real;
			if (ship != null) {
				DockLink link = ship.dock().linkAt(DockLink.Kind.JOINT, baseCell);
				if (link == null || link.joint() == null || !link.joint().base()) {
					return null;
				}
				headShip = link.other().shipOrNull();
				headCell = link.otherPos();
				real = ship.getBlockState(baseCell);
				// Base cassée à ce tick : son lien peut lui survivre un instant.
				headed = real.getBlock() instanceof JointBase;
			} else {
				JointBaseBlockEntity base = JointBases.of(level, new JointKey(null, baseCell));
				WorldJointLink link = base == null ? null : base.worldLink();
				if (link == null) {
					return null;
				}
				headed = true;
				headShip = link.ship();
				headCell = link.head();
				real = base.getBlockState();
			}
			if (headShip == null || !(level.getEntity(headShip) instanceof ShipEntity head) || head.isRemoved() || head.isStaleCopy()
				|| head.isUnreadable()) {
				return null;
			}
			DockLink back = head.dock().linkAt(DockLink.Kind.JOINT, headCell);
			if (back == null || back.joint() == null || back.joint().base() || !back.otherPos().equals(baseCell) || !leadsTo(back.other(), level, ship)) {
				return null;
			}
			if (real != baseState) {
				BlockState planned = parent.project(parent.grid().getBlockState(part.base()));
				if (planned == null || !BlueprintData.matches(planned, real)) {
					return null;
				}
				baseState = real;
			}
			if (found == null || found.link() != back || found.ship() != head) {
				found = place(head, back, real, parent);
			}
			return found;
		}

		private static boolean leadsTo(Endpoint end, ServerLevel level, @Nullable ShipEntity ship) {
			return switch (end) {
				case Endpoint.ShipEndpoint there -> ship != null && there.ship().equals(ship.getUUID());
				case Endpoint.WorldEndpoint there -> ship == null && there.dimension().equals(level.dimension());
			};
		}

		/** Repère de la partie, dont les axes sont au repos ceux de la grille de la base, dans celui du vaisseau de la tête. */
		private @Nullable Placed place(ShipEntity head, DockLink link, BlockState base, ProjectedPlan parent) {
			BlockState headState = head.getBlockState(link.selfPos());
			AxisRotation headToBase = AxisRotation.nearest(link.joint().headToBaseZero(link.transform()).rotation());
			if (!(headState.getBlock() instanceof JointHeadBlock) || headToBase.apply(SEBlock.facing(headState)) != SEBlock.facing(base)) {
				return null;
			}
			BlueprintTransform transform = new BlueprintTransform(link.selfPos(), headToBase.inverse().compose(parent.transform().rotation()), part.head());
			return new Placed(head, link, new ProjectedPlan(main.plan(), index, transform, rest()));
		}
	}
}
