package com.spacecraft.client.ship;

import com.spacecraft.network.payload.EntityShipAttachPayload;
import com.spacecraft.projectile.StuckOrientation;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.math.ShipTransform;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.ArrayDeque;
import java.util.Iterator;
import java.util.UUID;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Joueurs distants et entités embarquées (P8 : objets, créatures) attachés à un vaisseau (client) : leur état local, daté
 * par le tick serveur ({@link EntityShipAttachPayload}), est mis en tampon puis lu à la tête de lecture de la pose du vaisseau
 * ({@link ClientShipState#playbackTick()}) en fin de tick de niveau. Ils sont placés avec la pose courante du vaisseau
 * vue par ce client : ils restent immobiles sur le pont même s'il tourne, quel que soit le retard réseau. Leurs
 * positions vanilla sont ignorées tant que le vaisseau est présent (mixin K3a) ; sans lui (suivi plus lointain que le
 * vaisseau), on retombe sur le placement vanilla.
 *
 * <p>Flèches et tridents plantés (drapeau {@link EntityShipAttachPayload#STUCK}, docs/PROJECTILES_DESIGN.md) : point local et
 * direction locale au sens des flèches ({@link StuckOrientation}), tournée par la pose courante.
 */
public final class RemoteAttachments {
	private static final int MAX_SAMPLES = 64;

	private record Sample(long tick, Vec3 feet, float yaw, float pitch, float headYaw, int flags) {
	}

	private static final class Buffer {
		int shipId = -1;
		final ArrayDeque<Sample> samples = new ArrayDeque<>();
	}

	private static final Int2ObjectMap<Buffer> BUFFERS = new Int2ObjectOpenHashMap<>();

	private RemoteAttachments() {
	}

	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(EntityShipAttachPayload.TYPE, (payload, context) -> accept(context.client(), payload));
		ClientTickEvents.END_LEVEL_TICK.register(RemoteAttachments::endLevelTick);
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> BUFFERS.clear());
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(BUFFERS::clear));
	}

	static void accept(Minecraft minecraft, EntityShipAttachPayload payload) {
		ClientLevel level = minecraft.level;
		Entity entity = level == null ? null : level.getEntity(payload.entityId());
		if (entity == null || entity == minecraft.player) {
			return;
		}
		if (payload.isDetached()) {
			BUFFERS.remove(payload.entityId());
			if (ShipAttachable.isAttached(entity)) {
				ShipAttachable.set(entity, null);
				// Raccord en douceur vers la dernière position vanilla reçue (la base du codec reste à jour).
				entity.moveOrInterpolateTo(entity.getPositionCodec().getBase(), entity.getYRot(), entity.getXRot());
			}
			return;
		}
		Buffer buffer = BUFFERS.computeIfAbsent(payload.entityId(), id -> new Buffer());
		if (buffer.shipId != payload.shipId()) {
			buffer.samples.clear();
			buffer.shipId = payload.shipId();
		}
		Sample sample = new Sample(payload.tick(), payload.feet(), payload.yaw(), payload.pitch(), payload.headYaw(), payload.flags());
		Sample last = buffer.samples.peekLast();
		if (last != null && sample.tick <= last.tick) {
			// Hors d'ordre (rare) : on repart de celui-ci.
			buffer.samples.removeIf(existing -> existing.tick >= sample.tick);
		}
		buffer.samples.addLast(sample);
		while (buffer.samples.size() > MAX_SAMPLES) {
			buffer.samples.removeFirst();
		}
		ShipAttachment attachment = ShipAttachable.of(entity);
		if (attachment == null || attachment.shipId != payload.shipId()) {
			ShipEntity ship = ShipManager.get(level).byId(payload.shipId());
			attachment = new ShipAttachment(payload.shipId(), ship != null ? ship.getUUID() : new UUID(0L, 0L), payload.feet(), payload.yaw(),
				payload.pitch());
			ShipAttachable.set(entity, attachment);
			if (entity.getInterpolation() != null) {
				entity.getInterpolation().cancel();
			}
		}
	}

	/** Fin du tick de niveau : chaque joueur distant attaché est placé à la tête de lecture de son vaisseau. */
	static void endLevelTick(ClientLevel level) {
		if (BUFFERS.isEmpty()) {
			return;
		}
		Iterator<Int2ObjectMap.Entry<Buffer>> iterator = BUFFERS.int2ObjectEntrySet().iterator();
		while (iterator.hasNext()) {
			Int2ObjectMap.Entry<Buffer> entry = iterator.next();
			Entity entity = level.getEntity(entry.getIntKey());
			if (entity == null || entity.isRemoved()) {
				iterator.remove();
				continue;
			}
			ShipAttachment attachment = ShipAttachable.of(entity);
			ShipEntity ship = attachment == null ? null : ShipManager.get(level).byId(attachment.shipId);
			if (ship == null || !(ship.getClientExtension() instanceof ClientShipState state) || Double.isNaN(state.playbackTick())) {
				continue;
			}
			Sample sample = sample(entry.getValue(), state.playbackTick());
			if (sample == null) {
				continue;
			}
			attachment.prevFeet = attachment.curFeet;
			attachment.feet = sample.feet;
			attachment.curFeet = sample.feet;
			attachment.yaw = sample.yaw;
			attachment.pitch = sample.pitch;
			attachment.onGround = (sample.flags & EntityShipAttachPayload.ON_GROUND) != 0;
			boolean stuck = (sample.flags & EntityShipAttachPayload.STUCK) != 0;
			if (!stuck) {
				AttachedAvatarAnimator.tick(attachment, sample.headYaw, sample.pitch);
			}
			place(entity, attachment, state.currentTransform(), stuck);
		}
	}

	/**
	 * Position monde (ancrage à l'œil d'un être vivant, aux pieds d'un objet : {@link AttachFrames#anchorHeight}) et regard
	 * monde dérivés de l'état local et de la pose courante. Une entité non joueur (embarquée, P8) n'accumule pas de vitesse :
	 * son déplacement vanilla est annulé (C1d), sa vitesse est remise à zéro (un objet client ne tombe plus).
	 */
	private static void place(Entity entity, ShipAttachment attachment, ShipTransform pose, boolean stuck) {
		double anchorHeight = AttachFrames.anchorHeight(entity);
		Vec3 anchor = AttachFrames.eyeWorld(pose, attachment.feet, anchorHeight);
		entity.setPos(anchor.x, anchor.y - anchorHeight, anchor.z);
		if (!(entity instanceof Player)) {
			entity.setDeltaMovement(Vec3.ZERO);
		}
		if (stuck) {
			// Flèche plantée : direction locale (sens des flèches) tournée par la pose, angles de flèche monde.
			Vec3 direction = pose.toWorldDir(StuckOrientation.direction(attachment.yaw, attachment.pitch));
			entity.setYRot(AttachFrames.continuousYaw(entity.getYRot(), StuckOrientation.yaw(direction)));
			entity.setXRot(StuckOrientation.pitch(direction));
			return;
		}
		Vec3 view = AttachFrames.worldView(pose.rotation(), attachment.headYaw, attachment.pitch);
		float yaw = AttachFrames.continuousYaw(entity.getYRot(), AttachFrames.yawOf(view));
		entity.setYRot(yaw);
		entity.setXRot(AttachFrames.pitchOf(view));
		entity.setYHeadRot(yaw);
		entity.setOnGround(attachment.onGround);
	}

	/** État au tick (fractionnaire) demandé : interpolation entre deux échantillons, bornée aux extrémités. */
	private static @Nullable Sample sample(Buffer buffer, double tick) {
		Sample before = null;
		for (Sample sample : buffer.samples) {
			if (sample.tick <= tick) {
				before = sample;
			} else {
				if (before == null) {
					return sample;
				}
				double t = (tick - before.tick) / (double) (sample.tick - before.tick);
				return new Sample((long) tick, before.feet.lerp(sample.feet, t), Mth.rotLerp((float) t, before.yaw, sample.yaw),
					Mth.lerp((float) t, before.pitch, sample.pitch), Mth.rotLerp((float) t, before.headYaw, sample.headYaw), before.flags);
			}
		}
		// Au-delà du dernier échantillon : l'état n'a pas changé depuis (diffusion sur changement seulement).
		if (before != null) {
			while (buffer.samples.size() > 2 && buffer.samples.peekFirst() != before && buffer.samples.peekFirst().tick < before.tick) {
				buffer.samples.removeFirst();
			}
		}
		return before;
	}
}
