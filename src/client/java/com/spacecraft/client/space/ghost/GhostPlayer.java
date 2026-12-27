package com.spacecraft.client.space.ghost;

import com.mojang.authlib.GameProfile;
import com.spacecraft.client.space.ClientSlices;
import com.spacecraft.client.suit.FlightMotion;
import com.spacecraft.network.payload.GhostPlayerPayload;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.survival.look.SuitLook;
import com.spacecraft.survival.look.SuitStatus;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;

/**
 * Joueur fantôme de la tranche voisine, côté client (P6c, étape 12) : file de poses interpolée (repère de sa tranche source),
 * équipement, et un {@link RemotePlayer} du niveau courant <b>jamais ajouté au niveau</b> qui ne sert qu'à l'extraction de son
 * état de rendu (peau tirée de la liste des joueurs, commune à toutes les dimensions ; sinon peau par défaut). Il n'est jamais
 * tické : ni collision, ni poussée, ni son. Identifiant d'entité négatif, hors de ceux du serveur. Thread client.
 */
final class GhostPlayer {
	/** Pose d'un joueur fantôme (repère monde de sa tranche source, et repère local du vaisseau porteur s'il y en a un). */
	record Pose(double x, double y, double z, float yaw, float pitch, float bodyYaw, int flags, @Nullable UUID frame, double localX, double localY,
		double localZ, float localYaw, float localPitch, @Nullable Quaternionf body, float headPitch) {
		boolean has(int flag) {
			return (flags & flag) != 0;
		}

		static Pose of(GhostPlayerPayload payload) {
			Quaternionf body = null;
			if (payload.has(GhostPlayerPayload.FREE_ORIENTATION)) {
				body = new Quaternionf(payload.qx(), payload.qy(), payload.qz(), payload.qw());
				float norm = body.lengthSquared();
				body = Float.isFinite(norm) && norm > 0.81F && norm < 1.21F ? body.normalize() : null;
			}
			int flags = payload.flags() & ~(body == null ? GhostPlayerPayload.FREE_ORIENTATION : 0);
			return new Pose(payload.x(), payload.y(), payload.z(), payload.yaw(), Mth.clamp(payload.pitch(), -90.0F, 90.0F), payload.bodyYaw(), flags,
				payload.frameShip(), payload.localX(), payload.localY(), payload.localZ(), payload.localYaw(), Mth.clamp(payload.localPitch(), -90.0F, 90.0F),
				body, Mth.clamp(payload.headPitch(), -90.0F, 90.0F));
		}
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
			float f = (float) t;
			boolean sameFrame = Objects.equals(from.frame(), to.frame());
			double lx = sameFrame ? Mth.lerp(t, from.localX(), to.localX()) : to.localX();
			double ly = sameFrame ? Mth.lerp(t, from.localY(), to.localY()) : to.localY();
			double lz = sameFrame ? Mth.lerp(t, from.localZ(), to.localZ()) : to.localZ();
			float lyaw = sameFrame ? Mth.rotLerp(f, from.localYaw(), to.localYaw()) : to.localYaw();
			float lpitch = sameFrame ? Mth.lerp(f, from.localPitch(), to.localPitch()) : to.localPitch();
			Quaternionf body = from.body() != null && to.body() != null && sameFrame ? new Quaternionf(from.body()).slerp(to.body(), f).normalize()
				: (t < 0.5 ? from.body() : to.body());
			int flags = t < 0.5 ? from.flags() : to.flags();
			if (body == null) {
				flags &= ~GhostPlayerPayload.FREE_ORIENTATION;
			}
			return new Pose(Mth.lerp(t, from.x(), to.x()), Mth.lerp(t, from.y(), to.y()), Mth.lerp(t, from.z(), to.z()), Mth.rotLerp(f, from.yaw(), to.yaw()),
				Mth.lerp(f, from.pitch(), to.pitch()), Mth.rotLerp(f, from.bodyYaw(), to.bodyYaw()), flags, to.frame(), lx, ly, lz, lyaw, lpitch, body,
				Mth.lerp(f, from.headPitch(), to.headPitch()));
		}

		@Override
		public Pose extrapolate(Pose last, double seconds) {
			return last;
		}
	};

	/**
	 * Ce que porte un joueur fantôme : équipement et tenue. Le serveur ne les envoie qu'au changement ; {@link ClientGhosts} les garde donc
	 * jusqu'au vrai retrait du fantôme, plus longtemps que le fantôme lui-même. Effacé par un silence du serveur
	 * ({@link GhostSettings#CLIENT_TIMEOUT_TICKS}) puis recréé par la pose suivante, il retrouve ici ce qu'il portait.
	 */
	static final class Worn {
		private final ItemStack[] equipment = new ItemStack[GhostPlayerPayload.SLOTS.size()];
		/** Null : le joueur ne porte pas de tenue. */
		private @Nullable SuitLook look;
		private byte suitStatus = SuitStatus.CALM;

		Worn() {
			Arrays.fill(equipment, ItemStack.EMPTY);
		}

		void equip(List<ItemStack> stacks) {
			for (int i = 0; i < equipment.length && i < stacks.size(); i++) {
				equipment[i] = stacks.get(i);
			}
		}

		/** Une tenue retirée ne se voit pas : elle compte comme absente (un joueur sans tenue qui vole au jetpack en envoie une, avec son état). */
		void dress(SuitLook suitLook, byte status) {
			look = suitLook.enabled() ? suitLook : null;
			suitStatus = status;
		}
	}

	final UUID id;
	final int sourceSlice;
	final Worn worn;
	/** Pose de vol de la dernière image dessinée, ou null (tests). */
	FlightMotion.@Nullable Pose flight;
	private final GameProfile profile;
	private final int entityId;
	final GhostTimeline<Pose> timeline = new GhostTimeline<>(BLEND, 0);
	/** Équipement et tenue changés depuis qu'ils ont été posés sur l'entité de rendu. */
	private boolean wornDirty = true;
	private @Nullable RemotePlayer entity;
	int lastHeard;
	int awaitingUntil = -1;

	GhostPlayer(UUID id, int sourceSlice, String name, int entityId, Worn worn) {
		this.id = id;
		this.sourceSlice = sourceSlice;
		this.worn = worn;
		this.profile = new GameProfile(id, name);
		this.entityId = entityId;
	}

	/**
	 * Décalage vertical du repère source vers celui de la tranche voisine {@code observerSlice} (±{@code PITCH}, boucle
	 * verticale comprise : {@link ClientSlices#offset}, d'après la pose courante) ; 0 dans la même tranche.
	 */
	double offsetTo(int observerSlice) {
		Pose pose = timeline.ready() ? timeline.current() : timeline.newest();
		return ClientSlices.offset(sourceSlice, observerSlice, pose == null ? 0.0 : pose.y());
	}

	/** Ce qu'il porte ({@link Worn}) vient de changer. */
	void wornChanged() {
		wornDirty = true;
	}

	/** Tenue posée sur l'entité de rendu, donc dessinée (tests). */
	@Nullable SuitLook shownLook() {
		return entity == null ? null : entity.getAttached(ModAttachments.SUIT_LOOK);
	}

	/** Équipement posé sur l'entité de rendu, dans l'ordre de {@link GhostPlayerPayload#SLOTS} (tests). */
	List<ItemStack> shownEquipment() {
		return entity == null ? List.of() : GhostPlayerPayload.SLOTS.stream().map(entity::getItemBySlot).toList();
	}

	/** Entité de rendu du niveau courant (recréée au changement de niveau), équipement et tenue à jour. */
	RemotePlayer entity(ClientLevel level) {
		if (entity == null || entity.level() != level) {
			entity = new RemotePlayer(level, profile);
			entity.setId(entityId);
			wornDirty = true;
		}
		if (wornDirty) {
			for (int i = 0; i < worn.equipment.length; i++) {
				entity.setItemSlot(GhostPlayerPayload.SLOTS.get(i), worn.equipment[i]);
			}
			entity.setAttached(ModAttachments.SUIT_LOOK, worn.look);
			entity.setAttached(ModAttachments.SUIT_STATUS, worn.look == null ? null : worn.suitStatus);
			wornDirty = false;
		}
		return entity;
	}

	/** Entité de rendu existante (peut appartenir à un ancien niveau), ou null. */
	@Nullable RemotePlayer existingEntity() {
		return entity;
	}

	/**
	 * Poses précédente et courante posées sur l'entité, dans le repère de l'observateur : le rendu vanilla interpole ensuite
	 * position, corps, tête et tangage selon la fraction d'image.
	 */
	void applyTo(RemotePlayer target, int observerSlice) {
		double dy = offsetTo(observerSlice);
		Pose previous = timeline.previous();
		Pose current = timeline.current();
		target.xo = target.xOld = previous.x();
		target.yo = target.yOld = previous.y() + dy;
		target.zo = target.zOld = previous.z();
		target.setPos(current.x(), current.y() + dy, current.z());
		target.yRotO = previous.yaw();
		target.setYRot(current.yaw());
		target.xRotO = previous.pitch();
		target.setXRot(current.pitch());
		target.yBodyRotO = previous.bodyYaw();
		target.yBodyRot = current.bodyYaw();
		target.yHeadRotO = previous.yaw();
		target.yHeadRot = current.yaw();
	}

	/** Déplacement du dernier tick, dans le repère où le modèle est dessiné : celui du vaisseau porteur, sinon le monde. */
	Vec3 moved(boolean aboard) {
		Pose previous = timeline.previous();
		Pose current = timeline.current();
		if (!aboard) {
			return new Vec3(current.x() - previous.x(), current.y() - previous.y(), current.z() - previous.z());
		}
		return Objects.equals(previous.frame(), current.frame())
			? new Vec3(current.localX() - previous.localX(), current.localY() - previous.localY(), current.localZ() - previous.localZ()) : Vec3.ZERO;
	}

	/** Le serveur le dit en vol au jetpack ({@code SuitStatus}). */
	boolean flying() {
		return SuitStatus.flying(worn.suitStatus);
	}

	/** Tick client : âge du modèle et animation des jambes d'après le déplacement (local s'il est porté par un vaisseau). */
	void tickAnimation() {
		if (entity == null || !timeline.ready()) {
			return;
		}
		entity.tickCount++;
		Pose previous = timeline.previous();
		Pose current = timeline.current();
		if (current.has(GhostPlayerPayload.SEATED)) {
			entity.walkAnimation.stop();
			return;
		}
		boolean local = current.has(GhostPlayerPayload.FRAMED) && Objects.equals(previous.frame(), current.frame());
		double dx = local ? current.localX() - previous.localX() : current.x() - previous.x();
		double dz = local ? current.localZ() - previous.localZ() : current.z() - previous.z();
		float distance = (float) Math.sqrt(dx * dx + dz * dz);
		entity.walkAnimation.update(Math.min(distance * 4.0F, 1.0F), 0.4F, 1.0F);
	}
}
