package com.spacecraft.client.ship;

import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ShipAttachment;
import java.lang.ref.WeakReference;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;

/**
 * Vol créatif au bord d'un vaisseau penché (P3_DESIGN §21) : à l'attache et au détachement, l'horizon passe du monde au vaisseau, ou l'inverse,
 * en {@link #TICKS} ticks au lieu d'un coup. Seul le roulis change, autour du regard : la visée est juste à chaque image. En jetpack sans
 * gravité, l'orientation libre garde déjà la vue ({@code FreeOrientation}).
 */
final class HorizonEase {
	private static final double TICKS = 10.0;

	/** Roulis (radians) à rendre, depuis l'instant {@link #since} (ticks du joueur). */
	private static double roll;
	private static double since = Double.NEGATIVE_INFINITY;
	/** À qui : un joueur réapparu, même sans changer de niveau, est un autre, dont les ticks repartent de zéro. */
	private static WeakReference<LocalPlayer> owner = new WeakReference<>(null);

	private HorizonEase() {
	}

	/** Plus rien à rendre : la vue est déjà la bonne (autre joueur, autre niveau, place imposée par le serveur). */
	static void reset() {
		roll = 0.0;
		since = Double.NEGATIVE_INFINITY;
		owner.clear();
	}

	/** Le joueur, au regard du monde inchangé, passe du monde au vaisseau d'orientation {@code rotation} ({@code aboard}), ou l'inverse. */
	static void change(LocalPlayer local, ShipAttachment attachment, Quaterniondc rotation, boolean aboard) {
		Quaterniond world = AttachFrames.cameraRotation(new Quaterniond(), local.getYRot(), local.getXRot(), new Quaterniond());
		Quaterniond ship = AttachFrames.cameraRotation(rotation, attachment.yaw, attachment.pitch, new Quaterniond());
		Quaterniond turn = aboard ? ship.conjugate().mul(world) : world.conjugate().mul(ship);
		double now = local.tickCount;
		roll = Math.IEEEremainder(at(local, now) + 2.0 * Math.atan2(turn.z, turn.w), 2.0 * Math.PI);
		since = now;
		owner = new WeakReference<>(local);
	}

	/** Roulis restant de {@code local} à {@code now} (ses ticks, fraction comprise) : zéro le plus souvent. */
	static double at(LocalPlayer local, double now) {
		double t = (now - since) / TICKS;
		return t >= 1.0 || !owner.refersTo(local) ? 0.0 : roll * (1.0 - Mth.smoothstep(t));
	}
}
