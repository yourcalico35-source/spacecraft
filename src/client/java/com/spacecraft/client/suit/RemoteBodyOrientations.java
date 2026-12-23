package com.spacecraft.client.suit;

import com.spacecraft.registry.ModAttachments;
import com.spacecraft.survival.orientation.BodyOrientationState;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;

/**
 * Orientation libre des autres joueurs (P6, point 7), côté client : lue sur l'attachement synchronisé
 * {@link ModAttachments#BODY_ORIENTATION} (posé par le serveur au plus 20 fois par seconde, au-delà d'un degré d'écart),
 * validée (composantes finies, norme plausible, normalisation), puis lissée en fin de tick du niveau :
 * {@code précédente ← courante ; courante ← slerp(courante, cible, 0,5)}, recalée sur la cible sous 0,1°, et calée sans
 * lissage quand le repère change. Le rendu interpole entre la précédente et la courante ({@link #pose}). Une entrée
 * disparaît avec l'attachement (retour au regard vanilla) ; tout est oublié au changement de niveau et à la déconnexion.
 */
public final class RemoteBodyOrientations {
	/** Fraction de l'écart à la cible rattrapée à chaque tick. */
	private static final float SMOOTHING = 0.5F;
	/** Sous cet écart (degrés), l'orientation lissée est recalée sur la cible. */
	private static final double SNAP_DEGREES = 0.1;

	private static final class Entry {
		int frameShipId;
		final Quaternionf previous = new Quaternionf();
		final Quaternionf current = new Quaternionf();
		float previousHeadPitch;
		float currentHeadPitch;
	}

	private static final Int2ObjectMap<Entry> ENTRIES = new Int2ObjectOpenHashMap<>();

	private RemoteBodyOrientations() {
	}

	public static void initialize() {
		ClientTickEvents.END_LEVEL_TICK.register(RemoteBodyOrientations::endLevelTick);
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> ENTRIES.clear());
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(ENTRIES::clear));
	}

	/** Un autre joueur a une orientation libre connue (garde bon marché du rendu). */
	public static boolean has(Entity entity) {
		return !ENTRIES.isEmpty() && ENTRIES.containsKey(entity.getId());
	}

	/** Pose interpolée (repère, corps, tangage de tête) d'un autre joueur, ou null. */
	public static FreeOrientation.@Nullable Pose pose(Entity entity, float partialTicks) {
		Entry entry = ENTRIES.get(entity.getId());
		if (entry == null) {
			return null;
		}
		Quaternionf body = new Quaternionf(entry.previous).slerp(entry.current, Mth.clamp(partialTicks, 0.0F, 1.0F)).normalize();
		return new FreeOrientation.Pose(entry.frameShipId, body, Mth.lerp(partialTicks, entry.previousHeadPitch, entry.currentHeadPitch));
	}

	/** Fin du tick du niveau : cibles relues sur les attachements, lissage, entrées disparues retirées. */
	static void endLevelTick(ClientLevel level) {
		Entity local = Minecraft.getInstance().player;
		Quaterniond scratch = new Quaterniond();
		for (AbstractClientPlayer player : level.players()) {
			if (player == local) {
				continue;
			}
			BodyOrientationState state = player.getAttached(ModAttachments.BODY_ORIENTATION);
			if (state == null) {
				ENTRIES.remove(player.getId());
				continue;
			}
			Quaterniond valid = state.rotation(scratch);
			if (valid == null) {
				// Valeur invalide : la précédente est gardée.
				continue;
			}
			Quaternionf target = new Quaternionf((float) valid.x, (float) valid.y, (float) valid.z, (float) valid.w);
			float targetHead = Mth.clamp(state.headPitch(), -90.0F, 90.0F);
			Entry entry = ENTRIES.get(player.getId());
			if (entry == null || entry.frameShipId != state.frameShipId()) {
				entry = entry == null ? new Entry() : entry;
				entry.frameShipId = state.frameShipId();
				entry.previous.set(target);
				entry.current.set(target);
				entry.previousHeadPitch = targetHead;
				entry.currentHeadPitch = targetHead;
				ENTRIES.put(player.getId(), entry);
				continue;
			}
			entry.previous.set(entry.current);
			entry.previousHeadPitch = entry.currentHeadPitch;
			entry.current.slerp(target, SMOOTHING).normalize();
			entry.currentHeadPitch = Mth.lerp(SMOOTHING, entry.currentHeadPitch, targetHead);
			if (degrees(entry.current, target) < SNAP_DEGREES) {
				entry.current.set(target);
			}
			if (Math.abs(entry.currentHeadPitch - targetHead) < SNAP_DEGREES) {
				entry.currentHeadPitch = targetHead;
			}
		}
		if (!ENTRIES.isEmpty()) {
			ENTRIES.int2ObjectEntrySet().removeIf(entry -> !(level.getEntity(entry.getIntKey()) instanceof AbstractClientPlayer player)
				|| player.isRemoved() || !player.hasAttached(ModAttachments.BODY_ORIENTATION));
		}
	}

	private static double degrees(Quaternionf a, Quaternionf b) {
		double dot = Math.min(1.0, Math.abs((double) a.x * b.x + (double) a.y * b.y + (double) a.z * b.z + (double) a.w * b.w));
		return Math.toDegrees(2.0 * Math.acos(dot));
	}
}
