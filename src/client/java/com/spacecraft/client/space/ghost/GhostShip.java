package com.spacecraft.client.space.ghost;

import com.spacecraft.client.render.ship.ShipMesh;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.space.ClientSlices;
import com.spacecraft.content.block.ship.ControlSeat;
import com.spacecraft.ship.control.SeatFrame;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Vaisseau fantôme de la tranche voisine, côté client (P6c, étape 12) : blocs (un {@link ShipBlockStorage} hors de tout niveau),
 * maillage ({@link ShipMesh}, maillé sur les fils de maillage existants comme un vaisseau réel) et file de poses interpolée,
 * dans le repère de sa tranche source. Jamais une entité : ni dans {@code ShipManager} ni dans le niveau, donc ni collision
 * (M1), ni visée (M9), ni GPS. Thread client.
 */
final class GhostShip {
	/** Pose d'un vaisseau et ses vitesses (extrapolation bornée). */
	record Pose(ShipTransform pose, Vec3 velocity, Vec3 angularVelocity) {
	}

	static final GhostTimeline.Blend<Pose> BLEND = new GhostTimeline.Blend<>() {
		@Override
		public Pose interpolate(Pose from, Pose to, double t) {
			if (t <= 0.0) {
				return from;
			}
			if (t >= 1.0) {
				return to;
			}
			return new Pose(from.pose().interpolate(to.pose(), t), from.velocity().lerp(to.velocity(), t),
				from.angularVelocity().lerp(to.angularVelocity(), t));
		}

		@Override
		public Pose extrapolate(Pose last, double seconds) {
			Vector3d position = new Vector3d(last.pose().position()).add(last.velocity().x * seconds, last.velocity().y * seconds,
				last.velocity().z * seconds);
			Quaterniond rotation = new Quaterniond(last.pose().rotation());
			ShipPhysics.rotate(rotation, new Vector3d(last.angularVelocity().x, last.angularVelocity().y, last.angularVelocity().z), seconds);
			return new Pose(new ShipTransform(position, rotation, last.pose().centerOfMass()), last.velocity(), last.angularVelocity());
		}
	};

	/** Écart admis entre l'œil d'un joueur assis et celui de son poste (blocs) : les cases d'un même poste sont à un bloc l'une de l'autre. */
	private static final double SEAT_TOLERANCE = 0.5;

	final UUID id;
	final int sourceSlice;
	ShipBlockStorage storage;
	BlockPos seedOrigin;
	/** Hélices fixes, gardées dans le maillage : un fantôme n'a pas de pièce tournante (THRUSTER_EFFECTS_DESIGN §6). */
	ShipMesh mesh = new ShipMesh(true);
	final GhostTimeline<Pose> timeline = new GhostTimeline<>(BLEND, ClientShipState.MAX_EXTRAPOLATION_TICKS);
	/** Lumière monde au centre du vaisseau (repère de l'observateur), échantillonnée à chaque tick. */
	int light = LightCoordsUtil.FULL_BRIGHT;
	/** Dernier tick client où le serveur en a parlé. */
	int lastHeard;
	/** Tick client limite d'attente de la vraie entité (passage), ou −1. */
	int awaitingUntil = -1;
	/** Poses reçues du serveur pour ce fantôme (hors file reprise d'un vaisseau garé ; tests). */
	int posesReceived;
	/**
	 * Fantôme provisoire : vrai vaisseau de la tranche courante retiré pendant son passage, dessiné dans son repère jusqu'au
	 * fantôme du serveur (P6c, étape 14 ; {@code ClientGhosts#park}).
	 */
	boolean provisional;

	GhostShip(UUID id, int sourceSlice, ShipBlockStorage storage, BlockPos seedOrigin) {
		this.id = id;
		this.sourceSlice = sourceSlice;
		this.storage = storage;
		this.seedOrigin = seedOrigin.immutable();
	}

	/**
	 * Décalage vertical du repère source vers celui de la tranche voisine {@code observerSlice} (±{@code PITCH}, boucle
	 * verticale comprise : {@link ClientSlices#offset}) ; 0 dans la même tranche.
	 */
	double offsetTo(int observerSlice) {
		return ClientSlices.offset(sourceSlice, observerSlice, referenceY());
	}

	/**
	 * Y local (repère source) qui situe le fantôme près de l'une des frontières de sa tranche (avec deux tranches, la voisine est
	 * des deux côtés : la frontière proche décide) : pose courante, sinon la plus récente reçue, sinon 0.
	 */
	double referenceY() {
		Pose pose = timeline.ready() ? timeline.current() : timeline.newest();
		return pose == null ? 0.0 : pose.pose().position().y();
	}

	/** Pose de rendu dans le repère de l'observateur. */
	ShipTransform renderPose(float partialTicks, int observerSlice) {
		return shift(timeline.render(partialTicks).pose(), offsetTo(observerSlice));
	}

	ShipTransform previousPose(int observerSlice) {
		return shift(timeline.previous().pose(), offsetTo(observerSlice));
	}

	ShipTransform currentPose(int observerSlice) {
		return shift(timeline.current().pose(), offsetTo(observerSlice));
	}

	static ShipTransform shift(ShipTransform pose, double dy) {
		return dy == 0.0 ? pose : new ShipTransform(new Vector3d(pose.position()).add(0.0, dy, 0.0), pose.rotation(), pose.centerOfMass());
	}

	/**
	 * Poste de commande dont l'œil est à {@code eye} (repère local), à une demi-case près, ou null. Le serveur n'envoie que la place du
	 * joueur assis, pas son poste ; les blocs sont déjà ici. L'œil d'un poste est à une case au plus de sa case principale.
	 */
	@Nullable BlockPos seatAt(Vector3dc eye) {
		int x = Mth.floor(eye.x());
		int y = Mth.floor(eye.y());
		int z = Mth.floor(eye.z());
		BlockPos found = null;
		double nearest = SEAT_TOLERANCE * SEAT_TOLERANCE;
		Vector3d seatEye = new Vector3d();
		for (BlockPos pos : BlockPos.betweenClosed(x - 1, y - 1, z - 1, x + 1, y + 1, z + 1)) {
			BlockState state = storage.getBlockState(pos);
			if (ControlSeat.of(state) != null) {
				double distance = SeatFrame.eyeLocal(pos, state, seatEye).distanceSquared(eye);
				if (distance < nearest) {
					nearest = distance;
					found = pos.immutable();
				}
			}
		}
		return found;
	}

	/** Contenu complet remplacé : les sections inchangées gardent leur géométrie ({@link ShipMesh#adopt}). */
	void replaceContents(ShipBlockStorage replacement, BlockPos origin) {
		ShipMesh next = new ShipMesh(true);
		if (origin.equals(seedOrigin)) {
			next.adopt(mesh, storage, replacement);
		} else {
			next.markAllDirty(replacement);
		}
		mesh = next;
		storage = replacement;
		seedOrigin = origin.immutable();
	}

	/** Blocs et peintures modifiés (positions locales empaquetées). */
	void applyBlockChanges(long[] positions, BlockState[] states, int[] paints) {
		for (int i = 0; i < positions.length; i++) {
			int x = BlockPos.getX(positions[i]);
			int y = BlockPos.getY(positions[i]);
			int z = BlockPos.getZ(positions[i]);
			storage.setBlockState(x, y, z, states[i]);
			storage.setPaint(x, y, z, paints[i]);
			mesh.markBlockDirty(x, y, z);
		}
	}

	/** Lumière monde au centre des blocs, à la pose courante, dans le niveau de l'observateur (hors hauteur : celle du vide). */
	void sampleLight(ClientLevel level, int observerSlice) {
		BoundingBox bounds = storage.bounds();
		if (bounds == null || !timeline.ready()) {
			return;
		}
		Vector3d center = currentPose(observerSlice).localToWorld((bounds.minX() + bounds.maxX() + 1) * 0.5, (bounds.minY() + bounds.maxY() + 1) * 0.5,
			(bounds.minZ() + bounds.maxZ() + 1) * 0.5, new Vector3d());
		BlockPos pos = BlockPos.containing(center.x, center.y, center.z);
		light = LightCoordsUtil.pack(level.getBrightness(LightLayer.BLOCK, pos), level.getBrightness(LightLayer.SKY, pos));
	}

	/** File de poses pour la vraie entité, convertie dans le repère de la tranche {@code targetSlice}. */
	ClientShipState.Timeline toClientTimeline(int targetSlice) {
		List<ClientShipState.TimelineSnapshot> snapshots = new ArrayList<>();
		for (GhostTimeline.Sample<Pose> sample : timeline.samples()) {
			snapshots.add(new ClientShipState.TimelineSnapshot(sample.tick(), sample.value().pose(), sample.value().velocity(),
				sample.value().angularVelocity()));
		}
		return new ClientShipState.Timeline(List.copyOf(snapshots), timeline.playbackTick(), timeline.clockError(), timeline.previous().pose(),
			timeline.current().pose()).shifted(offsetTo(targetSlice));
	}

	/**
	 * Reprend la file de poses d'un autre fantôme du même vaisseau (provisoire, autre tranche source) telle qu'elle est lue
	 * maintenant, convertie de son repère dans celui-ci : la lecture continue sans revenir en arrière.
	 */
	void continueTimeline(GhostShip previous) {
		double dy = ClientSlices.offset(previous.sourceSlice, sourceSlice, previous.referenceY());
		timeline.copyFrom(previous.timeline, pose -> new Pose(shift(pose.pose(), dy), pose.velocity(), pose.angularVelocity()));
	}

	/** Reprend la file de poses d'un vaisseau réel qui vient de disparaître (déjà convertie dans le repère source). */
	void restoreTimeline(ClientShipState.Timeline restored) {
		if (restored.snapshots().isEmpty()) {
			return;
		}
		List<GhostTimeline.Sample<Pose>> samples = new ArrayList<>();
		for (ClientShipState.TimelineSnapshot snapshot : restored.snapshots()) {
			samples.add(new GhostTimeline.Sample<>(snapshot.tick(), new Pose(snapshot.pose(), snapshot.velocity(), snapshot.angularVelocity())));
		}
		ClientShipState.TimelineSnapshot newest = restored.snapshots().getLast();
		timeline.restore(samples, restored.playbackTick(), restored.clockError(),
			new Pose(restored.previous(), newest.velocity(), newest.angularVelocity()),
			new Pose(restored.current(), newest.velocity(), newest.angularVelocity()));
	}
}
