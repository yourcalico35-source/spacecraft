package com.spacecraft.ship.dock;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.joint.JointAxis;
import com.spacecraft.ship.joint.JointKey;
import com.spacecraft.ship.joint.JointKinematics;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

/**
 * Articulation d'un groupe (P9_DESIGN §5.4) : arête {@code JOINT} de l'arbre couvrant du groupe (ou lien de la tête-repère
 * avec une base du monde), dont la transformation dépend de la valeur articulaire θ. Créée à la composition du groupe
 * ({@link DockingService}) ; θ et θ̇ sont recopiés de la block entity de la base (source unique, D4) et mis à jour par le
 * service des articulations à chaque pas. Thread du serveur.
 *
 * <p>Sens dans l'arbre : {@link #child()} est le membre du côté opposé au membre-repère (la tête si le repère est du côté
 * de la base, la base sinon) ; c'est la sous-arborescence de l'enfant qui bouge par rapport au repère.
 */
public final class ClusterJoint {
	private static int nextId = 1;

	private final int id = nextId++;
	private final JointKey key;
	private final @Nullable ShipEntity base;
	private final ShipEntity head;
	private final BlockPos headPos;
	private final JointAxis axis;
	private final LocalTransform zero;
	private final @Nullable ShipEntity child;
	private final boolean childIsHead;
	private boolean conflict;
	private double value;
	private double rate;
	/** Dernier tick où la valeur a changé (diffusion aux clients, réveil). */
	private long movedTick = Long.MIN_VALUE;
	/** Dernier tick où la valeur a été diffusée (battement). */
	private long sentTick = Long.MIN_VALUE;

	/**
	 * @param base     vaisseau de la base, ou null pour une base dans le monde
	 * @param axis     géométrie, repère local de la base (monde pour une base du monde)
	 * @param zero     repère local de la tête → repère de la base à θ = 0
	 * @param child    membre enfant de l'arête dans l'arbre (null : articulation du monde portée par la tête-repère)
	 */
	ClusterJoint(JointKey key, @Nullable ShipEntity base, ShipEntity head, BlockPos headPos, JointAxis axis, LocalTransform zero,
			@Nullable ShipEntity child, boolean conflict, double value, double rate) {
		this.key = key;
		this.base = base;
		this.head = head;
		this.headPos = headPos.immutable();
		this.axis = axis;
		this.zero = zero;
		this.child = child;
		this.childIsHead = child == head;
		this.conflict = conflict;
		this.value = value;
		this.rate = rate;
	}

	/** Identifiant d'exécution (payloads clients, journaux). */
	public int id() {
		return id;
	}

	public JointKey key() {
		return key;
	}

	/** Vaisseau de la base, ou null (base dans le monde). */
	public @Nullable ShipEntity base() {
		return base;
	}

	public ShipEntity head() {
		return head;
	}

	public BlockPos basePos() {
		return key.basePos();
	}

	public BlockPos headPos() {
		return headPos;
	}

	public JointAxis axis() {
		return axis;
	}

	/** Repère local de la tête → repère de la base à θ = 0. */
	public LocalTransform zero() {
		return zero;
	}

	/** Membre enfant dans l'arbre du groupe, ou null pour une articulation du monde (la tête est le repère). */
	public @Nullable ShipEntity child() {
		return child;
	}

	public boolean childIsHead() {
		return childIsHead;
	}

	/** Base dans le monde : la tête est le membre-repère d'un groupe statique, posée par l'articulation. */
	public boolean worldBase() {
		return base == null;
	}

	/** En conflit (boucle, ou sous-arborescence mobile reliée au monde ou ancrée) : immobile. */
	public boolean conflict() {
		return conflict;
	}

	void setConflict(boolean conflict) {
		this.conflict = conflict;
	}

	public double value() {
		return value;
	}

	public double rate() {
		return rate;
	}

	/** Nouvelle valeur et vitesse (service des articulations) ; le groupe doit ensuite être recomposé. */
	public void set(double value, double rate, long gameTime) {
		if (value != this.value) {
			movedTick = gameTime;
		}
		this.value = value;
		this.rate = rate;
	}

	public long movedTick() {
		return movedTick;
	}

	public long sentTick() {
		return sentTick;
	}

	public void markSent(long gameTime) {
		sentTick = gameTime;
	}

	/** {@code T(θ)} : repère local de la tête → repère de la base. */
	public LocalTransform headToBase(double theta) {
		return JointKinematics.headToBase(axis, zero, theta);
	}

	/** Arête enfant → parent à la valeur {@code theta}. */
	public LocalTransform childToParent(double theta) {
		LocalTransform headToBase = headToBase(theta);
		return childIsHead ? headToBase : headToBase.inverse();
	}

	@Override
	public String toString() {
		return "articulation #" + id + " " + axis.kind().getSerializedName() + " " + key + (conflict ? " (conflit)" : "");
	}
}
