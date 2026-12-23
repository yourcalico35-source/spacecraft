package com.spacecraft.client.ship;

import com.spacecraft.network.payload.ShipClusterPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.joint.JointAxis;
import com.spacecraft.ship.joint.JointKind;
import com.spacecraft.ship.joint.JointKinematics;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.ShipPhysics;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import java.util.function.IntToDoubleFunction;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Groupes amarrés côté client (P8_DESIGN §5.10 ; articulations P9_DESIGN §5.10) : pour chaque membre, son repère, sa
 * transformation {@code T_i} reçue du serveur ({@link ShipClusterPayload}), son parent et l'arête qui l'y relie. Source de
 * pose {@link ClientShipState.OverrideSource#CLUSTER} : la pose d'un membre est celle de son repère composée avec
 * {@code T_i} (tick précédent, tick courant et rendu à toute fraction d'image) ; les membres sont avancés après les autres
 * vaisseaux. Repli sur les instantanés du membre si son repère n'est pas suivi par ce client.
 *
 * <p>Articulations (P9) : un membre dont le chemin vers le repère passe par une articulation recompose {@code T_i} le long
 * de l'arbre avec la valeur θ échantillonnée ({@link ClientJoints}) au tick de lecture du repère, interpolée à la fraction
 * d'image : la face de la tête reste exactement sur celle de la base. Une tête-repère dont la base est dans le monde est
 * posée par son articulation ({@code J(θ) ∘ Z}, coordonnées monde). Thread du client.
 */
public final class ClientDocking implements ClientShipState.PoseOverride {
	private static final ClientDocking INSTANCE = new ClientDocking();

	/** Articulation d'une arête (ou d'une tête-repère d'une base du monde). */
	public record JointDef(int id, JointAxis axis, LocalTransform zero, boolean childIsHead) {
		/** Arête enfant → parent à la valeur {@code value}. */
		LocalTransform childToParent(double value) {
			LocalTransform headToBase = JointKinematics.headToBase(axis, zero, value);
			return childIsHead ? headToBase : headToBase.inverse();
		}
	}

	/** Repère, transformation à l'envoi, parent et arête d'un membre. */
	private record Link(int frameId, Quaterniondc rotation, Vector3dc translation, int parentId, LocalTransform edge, @Nullable JointDef joint) {
	}

	/** Têtes-pistons (rendu du tube) : articulation et repère du groupe (horloge). */
	public record PistonHead(JointDef joint, int frameId) {
	}

	/** Horloge d'un repère : ticks de lecture du tick client précédent et courant. */
	private static final class Clock {
		double previous = Double.NaN;
		double current = Double.NaN;
	}

	private static final Int2ObjectMap<Link> MEMBERS = new Int2ObjectOpenHashMap<>();
	/** Tête-repère d'une base du monde : son articulation. */
	private static final Int2ObjectMap<JointDef> FRAME_JOINTS = new Int2ObjectOpenHashMap<>();
	private static final Int2ObjectMap<PistonHead> PISTON_HEADS = new Int2ObjectOpenHashMap<>();
	private static final Int2ObjectMap<Clock> CLOCKS = new Int2ObjectOpenHashMap<>();

	private ClientDocking() {
	}

	/** Réception des groupes, source de pose, nettoyage ; à appeler une fois à l'initialisation du client. */
	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(ShipClusterPayload.TYPE, (payload, context) -> accept(payload));
		ClientShipState.setPoseOverride(ClientShipState.OverrideSource.CLUSTER, INSTANCE);
		ClientPlayConnectionEvents.JOIN.register((listener, sender, client) -> clear());
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(ClientDocking::clear));
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> clear());
	}

	private static void clear() {
		MEMBERS.clear();
		FRAME_JOINTS.clear();
		PISTON_HEADS.clear();
		CLOCKS.clear();
	}

	/** Composition d'un groupe : remplace les membres de ce repère (liste vide : groupe dissous). */
	public static void accept(ShipClusterPayload payload) {
		int frameId = payload.frameId();
		MEMBERS.values().removeIf(link -> link.frameId() == frameId);
		MEMBERS.remove(frameId);
		FRAME_JOINTS.remove(frameId);
		PISTON_HEADS.values().removeIf(head -> head.frameId() == frameId);
		if (payload.frameJoint() != null) {
			JointDef joint = jointDef(payload.frameJoint(), payload.tick());
			FRAME_JOINTS.put(frameId, joint);
			if (joint.axis().kind() == JointKind.PISTON) {
				PISTON_HEADS.put(frameId, new PistonHead(joint, frameId));
			}
		}
		for (ShipClusterPayload.Member member : payload.members()) {
			if (member.shipId() == frameId) {
				continue;
			}
			JointDef joint = member.joint() == null ? null : jointDef(member.joint(), payload.tick());
			int parent = member.parentId() < 0 ? frameId : member.parentId();
			MEMBERS.put(member.shipId(), new Link(frameId, new Quaterniond(member.rotation()), new Vector3d(member.translation()), parent,
				new LocalTransform(member.edgeRotation(), member.edgeTranslation()), joint));
			if (joint != null && joint.axis().kind() == JointKind.PISTON) {
				// La tête est l'enfant de l'arête, ou son parent si la base est du côté opposé au repère.
				PISTON_HEADS.put(joint.childIsHead() ? member.shipId() : parent, new PistonHead(joint, frameId));
			}
		}
		if (payload.members().isEmpty() && payload.frameJoint() == null) {
			CLOCKS.remove(frameId);
		}
	}

	private static JointDef jointDef(ShipClusterPayload.Joint joint, long tick) {
		ClientJoints.seed(joint.id(), tick, joint.value(), joint.rate());
		return new JointDef(joint.id(), new JointAxis(joint.kind(), joint.origin(), joint.axis()),
			new LocalTransform(joint.zeroRotation(), joint.zeroTranslation()), joint.childIsHead());
	}

	/** Repère du membre, ou -1 hors groupe (tests). */
	public static int frameOf(int shipId) {
		Link link = MEMBERS.get(shipId);
		return link == null ? -1 : link.frameId();
	}

	/** Tête-piston (tube à dessiner), ou null. */
	public static @Nullable PistonHead pistonHead(int shipId) {
		return PISTON_HEADS.get(shipId);
	}

	// --- Source de pose -----------------------------------------------------------------------------------------

	@Override
	public ClientShipState.@Nullable OverridePose advance(ShipEntity ship, ClientShipState state) {
		Link link = MEMBERS.get(ship.getId());
		if (link == null) {
			JointDef frameJoint = FRAME_JOINTS.get(ship.getId());
			return frameJoint == null ? null : advanceWorldJoint(ship, state, frameJoint);
		}
		ShipEntity frameShip = frameShip(link.frameId());
		ClientShipState frame = frameShip == null ? null : frameState(frameShip);
		if (frame == null) {
			return null;
		}
		Clock clock = clock(link.frameId(), frame);
		Vector3dc center = ship.getCenterOfMass();
		LocalTransform previousT = transformOf(ship.getId(), jointId -> ClientJoints.valueAt(jointId, clock.previous, 0.0));
		LocalTransform currentT = transformOf(ship.getId(), jointId -> ClientJoints.valueAt(jointId, clock.current, 0.0));
		if (previousT == null || currentT == null) {
			return null;
		}
		ShipTransform previous = derive(frame.previousTransform(), previousT, center);
		ShipTransform current = derive(frame.currentTransform(), currentT, center);
		Vector3d omega = new Vector3d(frameShip.getAngularVelocity());
		Vector3d velocity;
		if (hasJoint(ship.getId())) {
			velocity = new Vector3d(current.position()).sub(previous.position()).div(ShipPhysics.TICK_SECONDS);
			omega.add(jointSpin(ship.getId(), frame.currentTransform(), clock.current));
		} else {
			Vector3d lever = new Vector3d(current.position()).sub(frame.currentTransform().position());
			velocity = new Vector3d(omega).cross(lever).add(frameShip.getVelocity());
		}
		return new ClientShipState.OverridePose(previous, current, velocity, omega);
	}

	/** Tête-repère d'une base du monde : posée par son articulation aux ticks de lecture de ses propres poses. */
	private static ClientShipState.@Nullable OverridePose advanceWorldJoint(ShipEntity ship, ClientShipState state, JointDef joint) {
		if (Double.isNaN(state.playbackTick())) {
			return null;
		}
		Clock clock = clock(ship.getId(), state);
		Vector3dc center = ship.getCenterOfMass();
		double previousValue = ClientJoints.valueAt(joint.id(), clock.previous, 0.0);
		double currentValue = ClientJoints.valueAt(joint.id(), clock.current, 0.0);
		ShipTransform previous = worldJointPose(joint, previousValue, center);
		ShipTransform current = worldJointPose(joint, currentValue, center);
		double rate = ClientJoints.rateAt(joint.id(), clock.current);
		Vector3d omega = joint.axis().kind().rotates() ? new Vector3d(joint.axis().axis()).mul(rate) : new Vector3d();
		Vector3d velocity = joint.axis().kind().rotates()
			? new Vector3d(omega).cross(new Vector3d(current.position()).sub(joint.axis().origin()))
			: new Vector3d(joint.axis().axis()).mul(rate);
		return new ClientShipState.OverridePose(previous, current, velocity, omega);
	}

	@Override
	public boolean advancesAfterOthers(ShipEntity ship) {
		return MEMBERS.containsKey(ship.getId());
	}

	/** Pose de rendu du membre : pose de rendu du repère composée avec {@code T_i} (groupe rigide à toute fraction d'image). */
	@Override
	public @Nullable ShipTransform render(ShipEntity ship, ClientShipState state, float partialTick) {
		Link link = MEMBERS.get(ship.getId());
		if (link == null) {
			JointDef frameJoint = FRAME_JOINTS.get(ship.getId());
			Clock clock = frameJoint == null ? null : CLOCKS.get(ship.getId());
			if (clock == null || Double.isNaN(clock.current)) {
				return null;
			}
			double value = ClientJoints.valueAt(frameJoint.id(), lerp(clock, partialTick), 0.0);
			return worldJointPose(frameJoint, value, state.currentTransform().centerOfMass());
		}
		ShipEntity frameShip = frameShip(link.frameId());
		ClientShipState frame = frameShip == null ? null : frameState(frameShip);
		if (frame == null) {
			return null;
		}
		Clock clock = CLOCKS.get(link.frameId());
		double tick = clock == null ? Double.NaN : lerp(clock, partialTick);
		LocalTransform transform = transformOf(ship.getId(), jointId -> ClientJoints.valueAt(jointId, tick, 0.0));
		return transform == null ? null : derive(frame.renderTransform(partialTick), transform, state.currentTransform().centerOfMass());
	}

	/** Valeur de rendu d'une articulation d'un groupe (fraction d'image), pour le tube d'un piston. */
	public static double renderValue(PistonHead head, float partialTick) {
		Clock clock = CLOCKS.get(head.frameId());
		double tick = clock == null ? Double.NaN : lerp(clock, partialTick);
		return ClientJoints.valueAt(head.joint().id(), tick, 0.0);
	}

	private static double lerp(Clock clock, float partialTick) {
		if (Double.isNaN(clock.previous)) {
			return clock.current;
		}
		return clock.previous + (clock.current - clock.previous) * partialTick;
	}

	/** Horloge du repère, avancée quand sa tête de lecture a changé depuis le dernier appel (une fois par tick client). */
	private static Clock clock(int frameId, ClientShipState frame) {
		Clock clock = CLOCKS.computeIfAbsent(frameId, id -> new Clock());
		double playback = frame.playbackTick();
		if (playback != clock.current) {
			clock.previous = Double.isNaN(clock.current) ? playback : clock.current;
			clock.current = playback;
		}
		return clock;
	}

	/**
	 * {@code T_i} du membre : celle de l'envoi si son chemin vers le repère n'a que des arêtes rigides (exactement le
	 * comportement P8), sinon recomposée le long de l'arbre avec les valeurs {@code values}. Null si le chemin est rompu.
	 */
	private static @Nullable LocalTransform transformOf(int shipId, IntToDoubleFunction values) {
		Link link = MEMBERS.get(shipId);
		if (link == null) {
			return null;
		}
		if (!hasJoint(shipId)) {
			return new LocalTransform(link.rotation(), link.translation());
		}
		IntList path = new IntArrayList();
		int cursor = shipId;
		for (int depth = 0; depth <= ShipClusterPayload.MAX_MEMBERS + 1; depth++) {
			if (cursor == link.frameId()) {
				LocalTransform transform = LocalTransform.IDENTITY;
				for (int i = path.size() - 1; i >= 0; i--) {
					Link step = MEMBERS.get(path.getInt(i));
					LocalTransform edge = step.joint() == null ? step.edge() : step.joint().childToParent(values.applyAsDouble(step.joint().id()));
					transform = transform.compose(edge);
				}
				return transform;
			}
			Link step = MEMBERS.get(cursor);
			if (step == null) {
				return null;
			}
			path.add(cursor);
			cursor = step.parentId();
		}
		return null;
	}

	/** Une articulation est sur le chemin du membre vers son repère. */
	private static boolean hasJoint(int shipId) {
		int cursor = shipId;
		for (int depth = 0; depth <= ShipClusterPayload.MAX_MEMBERS + 1; depth++) {
			Link step = MEMBERS.get(cursor);
			if (step == null) {
				return false;
			}
			if (step.joint() != null) {
				return true;
			}
			if (step.parentId() == step.frameId()) {
				return false;
			}
			cursor = step.parentId();
		}
		return false;
	}

	/** Vitesse angulaire articulaire cumulée du membre par rapport à son repère (monde, approximation : axes au tick courant). */
	private static Vector3d jointSpin(int shipId, ShipTransform framePose, double tick) {
		Vector3d spin = new Vector3d();
		int cursor = shipId;
		for (int depth = 0; depth <= ShipClusterPayload.MAX_MEMBERS + 1; depth++) {
			Link step = MEMBERS.get(cursor);
			if (step == null) {
				break;
			}
			JointDef joint = step.joint();
			if (joint != null && joint.axis().kind().rotates()) {
				double rate = ClientJoints.rateAt(joint.id(), tick) * (joint.childIsHead() ? 1.0 : -1.0);
				spin.fma(rate, framePose.localDirToWorld(new Vector3d(joint.axis().axis()), new Vector3d()));
			}
			if (step.parentId() == step.frameId()) {
				break;
			}
			cursor = step.parentId();
		}
		return spin;
	}

	/** Pose du membre : {@code monde(p) = pose_repère(T_i(p))}, centre de masse du membre conservé. */
	private static ShipTransform derive(ShipTransform frame, LocalTransform transform, Vector3dc memberCenter) {
		Vector3d inFrame = transform.apply(memberCenter, new Vector3d());
		Vector3d position = frame.localToWorld(inFrame, new Vector3d());
		Quaterniond rotation = new Quaterniond(frame.rotation()).mul(transform.rotation());
		return new ShipTransform(position, rotation, memberCenter);
	}

	/** Pose d'une tête-repère d'une base du monde : {@code J(θ) ∘ Z} (repère local → monde). */
	private static ShipTransform worldJointPose(JointDef joint, double value, Vector3dc center) {
		LocalTransform world = JointKinematics.headToBase(joint.axis(), joint.zero(), value);
		return new ShipTransform(world.apply(center, new Vector3d()), new Quaterniond(world.rotation()), new Vector3d(center));
	}

	private static @Nullable ShipEntity frameShip(int frameId) {
		var level = Minecraft.getInstance().level;
		return level != null && level.getEntity(frameId) instanceof ShipEntity frame && !frame.isRemoved() ? frame : null;
	}

	private static @Nullable ClientShipState frameState(ShipEntity frame) {
		return frame.getClientExtension() instanceof ClientShipState state ? state : null;
	}
}
