package com.spacecraft.client.combat;

import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.network.payload.WeaponFirePayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.ship.math.ShipTransform;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import org.jspecify.annotations.Nullable;

/**
 * Traceurs des balles (P9_DESIGN §8.3) : chaque tir reçu ({@code WeaponFirePayload}) devient une traînée lumineuse simulée en
 * ligne droite côté client, à la vitesse monde du tir.
 * <ul>
 *   <li><b>Placement à la première image</b> : la bouche (repère de grille du vaisseau tireur, ou monde) est placée sur la pose de
 *       rendu de cette image, et la date de départ est celle de l'image : le traceur part de la bouche dessinée, à toute vitesse
 *       (prédiction du pilote comprise), et se voit dès sa première image même quand la cible est à quelques mètres.</li>
 *   <li><b>Obstacles</b> : à chaque tick client, le pas suivant est coupé au premier bloc du monde ou de vaisseau (sauf le
 *       vaisseau tireur) ou à la première entité vivante (sauf les passagers du tireur) ; au point d'impact, la traînée reste
 *       {@value #FADE_TICKS} ticks en s'estompant (à 400 m/s, une balle
 *       franchit 10 m en un demi-tick : sans ce reste, l'œil ne verrait pas le tir) ; sinon elle s'éteint à sa portée.</li>
 *   <li><b>Dessin</b> dans {@code COLLECT_SUBMITS} : un quadrilatère face à la caméra par traceur, de {@value #STREAK} m au plus,
 *       rendu « éclair » (additif, sans texture : géométrie ordinaire, compatible Sodium et Iris).</li>
 * </ul>
 * {@value #MAX_TRACERS} traceurs au plus.
 */
public final class TracerRenderer {
	static final double STREAK = 6.0;
	static final int MAX_TRACERS = 512;
	static final double FADE_TICKS = 3.0;
	private static final float HALF_WIDTH = 0.06F;
	private static final int HEAD_COLOR = 0xFFFFF0B0;
	private static final int TAIL_COLOR = 0x20FF7A20;

	/** Un traceur : bouche (grille ou monde), direction et vitesse (m/s), date de départ (ticks client), arrêt et portée (m). */
	static final class Tracer {
		final Vec3 muzzle;
		final int shipId;
		final Vec3 dir;
		final double speed;
		final double range;
		Vec3 origin = Vec3.ZERO;
		double birth = Double.NaN;
		double stop;
		double checked;

		Tracer(WeaponFirePayload.Shot shot) {
			this.muzzle = new Vec3(shot.x(), shot.y(), shot.z());
			this.shipId = shot.shipId();
			Vec3 velocity = new Vec3(shot.vx(), shot.vy(), shot.vz());
			this.speed = velocity.length();
			this.dir = speed > 1.0e-9 ? velocity.scale(1.0 / speed) : new Vec3(0, 0, 1);
			this.range = shot.range();
			this.stop = range;
		}

		boolean placed() {
			return !Double.isNaN(birth);
		}

		/** Placement à la première image : bouche sur la pose de rendu, départ maintenant. Faux si le vaisseau a disparu. */
		boolean place(ClientLevel level, double now, float partialTicks) {
			if (shipId == WeaponFirePayload.WORLD) {
				origin = muzzle;
			} else {
				ShipEntity ship = ShipManager.get(level).byId(shipId);
				if (ship == null) {
					return false;
				}
				origin = (ship.getClientExtension() instanceof ClientShipState client ? client.renderTransform(partialTicks) : ship.getTransform())
					.toWorld(muzzle);
			}
			birth = now;
			return true;
		}

		/** Distance parcourue au temps {@code time} (ticks). */
		double distance(double time) {
			return placed() ? Math.max(0.0, (time - birth) / 20.0 * speed) : 0.0;
		}

		/** Temps (ticks) depuis l'arrivée au point d'arrêt (négatif avant). */
		double sinceStop(double time) {
			return speed > 1.0e-9 ? time - birth - stop / speed * 20.0 : 0.0;
		}

		Vec3 at(double distance) {
			return origin.add(dir.scale(distance));
		}
	}

	private static final List<Tracer> TRACERS = new ArrayList<>();

	/**
	 * Mesure d'une image (tests) : tête dessinée du traceur le plus récent tiré d'un vaisseau, et pose de rendu de ce vaisseau à
	 * la même image.
	 */
	public record FrameSample(Vec3 head, Vec3 velocity, ShipTransform pose, int shipId) {
	}

	private static @Nullable FrameSample lastSample;

	/** Dernière mesure d'image (tests), ou null. */
	public static @Nullable FrameSample lastSample() {
		return lastSample;
	}

	private TracerRenderer() {
	}

	static void add(WeaponFirePayload.Shot shot) {
		if (TRACERS.size() >= MAX_TRACERS) {
			TRACERS.removeFirst();
		}
		TRACERS.add(new Tracer(shot));
	}

	/** Traceurs vivants (tests). */
	public static int count() {
		return TRACERS.size();
	}

	/**
	 * Le plus récent déjà dessiné : origine, direction, (distance parcourue au temps {@code time}, arrêt) (tests), ou null.
	 */
	public static Vec3 @Nullable [] newest(double time) {
		for (int i = TRACERS.size() - 1; i >= 0; i--) {
			Tracer tracer = TRACERS.get(i);
			if (tracer.placed()) {
				return new Vec3[] {tracer.origin, tracer.dir, new Vec3(tracer.distance(time), tracer.stop, 0.0)};
			}
		}
		return null;
	}

	/** Tick client : coupe le pas suivant de chaque traceur au premier obstacle ; retire les traceurs finis ou perdus. */
	static void tick(ClientLevel level) {
		double now = level.getGameTime();
		Iterator<Tracer> iterator = TRACERS.iterator();
		while (iterator.hasNext()) {
			Tracer tracer = iterator.next();
			if (!tracer.placed()) {
				continue;
			}
			if (tracer.sinceStop(now) > FADE_TICKS) {
				iterator.remove();
				continue;
			}
			advance(level, tracer, now);
		}
	}

	/** Coupe la portion du traceur jusqu'à sa position du tick suivant au premier obstacle (portion déjà vue sautée). */
	private static void advance(ClientLevel level, Tracer tracer, double now) {
		double reached = tracer.distance(Math.floor(now) + 1.0);
		if (tracer.checked < tracer.stop && reached > tracer.checked) {
			double to = Math.min(reached, tracer.stop);
			double hit = obstacle(level, tracer, tracer.checked, to);
			if (hit >= 0.0) {
				tracer.stop = hit;
			}
			tracer.checked = to;
		}
	}

	/** Premier obstacle entre deux distances du traceur (distance depuis l'origine), ou −1. */
	private static double obstacle(ClientLevel level, Tracer tracer, double from, double to) {
		Vec3 a = tracer.at(from);
		Vec3 b = tracer.at(to);
		if (a.distanceToSqr(b) < 1.0e-8) {
			return -1.0;
		}
		double best = -1.0;
		BlockHitResult world = level.clip(new ClipContext(a, b, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, CollisionContext.empty()));
		if (world.getType() == HitResult.Type.BLOCK) {
			best = from + world.getLocation().distanceTo(a);
		}
		ShipManager ships = ShipManager.get(level);
		if (ships.size() > 0) {
			for (ShipEntity ship : ships.ships()) {
				if (ship.getId() == tracer.shipId || ship.isRemoved()) {
					continue;
				}
				ShipRaycast.Hit hit = ShipRaycast.clip(ship, a, b);
				if (hit != null && (best < 0.0 || from + hit.distance() < best)) {
					best = from + hit.distance();
				}
			}
		}
		// Entités vivantes (la balle du serveur s'y arrête) : sauf les passagers du vaisseau tireur.
		for (Entity entity : level.getEntities((Entity) null, new AABB(a, b).inflate(0.3),
			candidate -> candidate instanceof LivingEntity living && living.isAlive() && !living.isSpectator())) {
			if (entity.getVehicle() instanceof ShipEntity ship && ship.getId() == tracer.shipId) {
				continue;
			}
			AABB box = entity.getBoundingBox().inflate(0.1);
			Vec3 point = box.contains(a) ? null : box.clip(a, b).orElse(null);
			if (point != null && (best < 0.0 || from + point.distanceTo(a) < best)) {
				best = from + point.distanceTo(a);
			}
		}
		return best;
	}

	static void clear() {
		TRACERS.clear();
	}

	static void collect(LevelRenderContext context) {
		Minecraft minecraft = Minecraft.getInstance();
		ClientLevel level = minecraft.level;
		if (level == null || TRACERS.isEmpty()) {
			return;
		}
		Vec3 camera = context.levelState().cameraRenderState.pos;
		float partialTicks = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(true);
		double now = level.getGameTime() + partialTicks;
		List<float[]> quads = new ArrayList<>();
		Iterator<Tracer> iterator = TRACERS.iterator();
		Tracer newestShip = null;
		while (iterator.hasNext()) {
			Tracer tracer = iterator.next();
			if (!tracer.placed()) {
				if (!tracer.place(level, now, partialTicks)) {
					iterator.remove();
					continue;
				}
				// Premier pas coupé tout de suite : le trait ne dépasse jamais l'obstacle, même avant le tick suivant.
				advance(level, tracer, now);
			}
			if (tracer.shipId != WeaponFirePayload.WORLD) {
				newestShip = tracer;
			}
			double travelled = tracer.distance(now);
			double fade = 1.0;
			double head;
			double tail;
			if (travelled < tracer.stop) {
				// En vol : au moins un trait court dès la première image.
				head = Math.min(Math.max(travelled, 1.0), tracer.stop);
				tail = Math.max(0.0, travelled - STREAK);
			} else {
				// Arrivé à l'obstacle (ou à sa portée) : la traînée reste devant lui et s'estompe.
				fade = 1.0 - tracer.sinceStop(now) / FADE_TICKS;
				head = tracer.stop;
				tail = Math.max(0.0, tracer.stop - STREAK);
			}
			if (fade <= 0.0 || head - tail < 0.05) {
				continue;
			}
			Vec3 h = tracer.at(head).subtract(camera);
			Vec3 t = tracer.at(tail).subtract(camera);
			Vec3 mid = h.add(t).scale(0.5);
			// Côté du quadrilatère : perpendiculaire au traceur et à la visée ; ordre des sommets tel que la face regarde la
			// caméra (le rendu « éclair » élimine les faces arrière).
			Vec3 side = mid.cross(tracer.dir);
			if (side.lengthSqr() < 1.0e-10) {
				continue;
			}
			// Un peu plus large au loin : reste visible à 100 m.
			double width = HALF_WIDTH * Math.max(1.0, mid.length() / 24.0);
			side = side.normalize().scale(width);
			quads.add(new float[] {
				(float) (t.x - side.x), (float) (t.y - side.y), (float) (t.z - side.z),
				(float) (t.x + side.x), (float) (t.y + side.y), (float) (t.z + side.z),
				(float) (h.x + side.x), (float) (h.y + side.y), (float) (h.z + side.z),
				(float) (h.x - side.x), (float) (h.y - side.y), (float) (h.z - side.z),
				Float.intBitsToFloat(scaleAlpha(TAIL_COLOR, fade)), Float.intBitsToFloat(scaleAlpha(HEAD_COLOR, fade))});
		}
		if (newestShip != null && ShipManager.get(level).byId(newestShip.shipId) instanceof ShipEntity ship
			&& ship.getClientExtension() instanceof ClientShipState client) {
			lastSample = new FrameSample(newestShip.at(Math.min(newestShip.distance(now), newestShip.stop)), newestShip.dir.scale(newestShip.speed),
				client.renderTransform(partialTicks), newestShip.shipId);
		}
		if (quads.isEmpty()) {
			lastQuads = 0;
			return;
		}
		List<float[]> frame = List.copyOf(quads);
		context.submitNodeCollector().submitCustomGeometry(context.poseStack(), RenderTypes.lightning(), (pose, buffer) -> {
			for (float[] q : frame) {
				int tailColor = Float.floatToRawIntBits(q[12]);
				int headColor = Float.floatToRawIntBits(q[13]);
				buffer.addVertex(pose, q[0], q[1], q[2]).setColor(tailColor);
				buffer.addVertex(pose, q[3], q[4], q[5]).setColor(tailColor);
				buffer.addVertex(pose, q[6], q[7], q[8]).setColor(headColor);
				buffer.addVertex(pose, q[9], q[10], q[11]).setColor(headColor);
			}
		});
		lastQuads = frame.size();
	}

	/** Quadrilatères émis à la dernière image (tests). */
	private static int lastQuads;

	public static int lastQuads() {
		return lastQuads;
	}

	private static int scaleAlpha(int argb, double factor) {
		int alpha = (int) Math.round(((argb >>> 24) & 0xFF) * Math.clamp(factor, 0.0, 1.0));
		return (alpha << 24) | (argb & 0xFFFFFF);
	}

	/** Utilitaire des tests : distance d'un point à la droite {@code origin + s·dir}. */
	public static double distanceToLine(Vec3 point, Vec3 origin, Vec3 dir) {
		Vec3 d = point.subtract(origin);
		return d.subtract(dir.scale(d.dot(dir))).length();
	}
}
