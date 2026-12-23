package com.spacecraft.client.ship;

import com.spacecraft.client.particle.ThrusterSparkParticle;
import com.spacecraft.content.block.ship.ThrusterAnchors;
import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.registry.ModParticles;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.thrust.PlumeGeometry;
import com.spacecraft.ship.thrust.PlumeStyle;
import com.spacecraft.ship.thrust.ThrusterIndex;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.Particle;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.server.level.ParticleStatus;
import net.minecraft.util.RandomSource;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Étincelles des propulseurs ioniques et braises des propulseurs à hydrogène (THRUSTER_EFFECTS_DESIGN §4.3), émises une fois par tick
 * client après l'avance de {@link ClientThrust}, à la sortie de chaque bouche qui pousse : complément des panaches, pas leur corps. Rien
 * pour la flamme blanche de l'atmosphérique ({@link #particle}).
 *
 * <ul>
 *   <li>Point de départ : la bouche à la pose du tick précédent (celle d'où part l'interpolation de l'image), sur 60 % de son rayon,
 *       un peu devant le fond : la première image montre l'étincelle à la bouche, même à 100 m/s ;</li>
 *   <li>vitesse : celle du point de la coque entre les deux poses ({@code v + ω×r}, exacte pour le rendu interpolé) plus
 *       {@code A·u}, {@code u} de 8 à 15 m/s dans un cône de 8° ;</li>
 *   <li>débit : {@code 0,6·I·(r / 5 px)} par tick et par bouche, ×0,4 avec l'option Particules réduite, rien en minimale ; aucune
 *       au-delà de {@value #MAX_DISTANCE} blocs de la caméra ;</li>
 *   <li>plafond de {@value #MAX_PER_TICK} par tick pour tout le client, réparti sur toutes les bouches de tous les vaisseaux : les
 *       demandes du tick sont relevées vaisseau par vaisseau, puis, au-delà du plafond, réduites dans la même proportion (les plus
 *       proches d'abord pour le reste d'un arrondi) : aucun vaisseau ne prend tout le budget parce qu'il est avancé le premier.</li>
 * </ul>
 */
public final class ThrusterSparks implements ClientThrust.TickListener {
	public static final int MAX_PER_TICK = 96;
	public static final double MAX_DISTANCE = 48.0;
	private static final double CONE = Math.tan(Math.toRadians(8.0));
	private static final RandomSource RANDOM = RandomSource.create();
	private static final ThrusterSparks INSTANCE = new ThrusterSparks();

	/** Bouche qui demande des étincelles ce tick : point de départ, axes monde, vitesse de la coque, débit voulu, distance. */
	private record Request(SimpleParticleType type, PlumeStyle style, Vec3 start, Vec3 axis, Vec3 up, Vec3 side, Vec3 hull, double radius,
			double rate, double distance) {
	}

	private final List<Request> requests = new ArrayList<>();
	private static int lastTickSpawned;
	private static int lastTickRequested;
	private static long totalSpawned;

	private ThrusterSparks() {
	}

	/** Branché sur {@link ClientThrust#setListener}. */
	public static void initialize() {
		ClientThrust.setListener(INSTANCE);
	}

	/** Facteur de l'option Particules : toutes 1, réduites 0,4, minimales 0. */
	static double optionFactor(ParticleStatus status) {
		return switch (status) {
			case ALL -> 1.0;
			case DECREASED -> 0.4;
			case MINIMAL -> 0.0;
		};
	}

	/** Relève les bouches du vaisseau qui demandent des étincelles (rien n'est émis avant la fin du tick). */
	@Override
	public void ship(ClientThrust.TickedShip ticked) {
		Minecraft minecraft = Minecraft.getInstance();
		double factor = optionFactor(minecraft.options.particles().get());
		if (factor <= 0.0) {
			return;
		}
		Vec3 camera = minecraft.gameRenderer.mainCamera().position();
		ShipTransform previous = ticked.state().previousTransform();
		ShipTransform current = ticked.state().currentTransform();
		ClientThrust.Ship thrust = ticked.thrust();
		for (ThrusterIndex.Entry entry : thrust.index.entries()) {
			SimpleParticleType type = particle(entry.type());
			PlumeStyle style = PlumeStyle.of(entry.type());
			if (type == null || style == null) {
				continue;
			}
			double intensity = thrust.currentIntensity(entry);
			if (intensity < PlumeGeometry.MIN_INTENSITY) {
				continue;
			}
			for (ThrusterAnchors.Mouth mouth : entry.anchors().mouths()) {
				Vec3 local = new Vec3(mouth.x(), mouth.y(), mouth.z());
				Vec3 now = current.toWorld(local);
				double distance = now.distanceTo(camera);
				if (distance > MAX_DISTANCE) {
					continue;
				}
				double rate = 0.6 * intensity * (mouth.radius() * 16.0 / 5.0) * factor;
				Vec3 before = previous.toWorld(local);
				Vec3 axis = previous.toWorldDir(step(mouth.axis()));
				Vec3 up = previous.toWorldDir(step(mouth.up()));
				// Vitesse du point de la coque sur le tick (blocs par tick) : exactement le mouvement que l'image interpole.
				requests.add(new Request(type, style, before, axis, up, axis.cross(up), now.subtract(before), mouth.radius(), rate, distance));
			}
		}
	}

	/** Fin du tick : demandes réduites au plafond dans la même proportion, puis émission des plus proches aux plus lointaines. */
	@Override
	public void end() {
		double total = 0.0;
		for (Request request : requests) {
			total += request.rate();
		}
		lastTickRequested = (int) Math.round(total);
		double scale = total > MAX_PER_TICK ? MAX_PER_TICK / total : 1.0;
		requests.sort(Comparator.comparingDouble(Request::distance));
		int spawned = 0;
		Minecraft minecraft = Minecraft.getInstance();
		for (Request request : requests) {
			double rate = request.rate() * scale;
			int count = (int) rate;
			if (RANDOM.nextDouble() < rate - count) {
				count++;
			}
			for (int k = 0; k < count && spawned < MAX_PER_TICK; k++) {
				spawn(minecraft, request);
				spawned++;
			}
		}
		requests.clear();
		lastTickSpawned = spawned;
		totalSpawned += spawned;
	}

	private static void spawn(Minecraft minecraft, Request request) {
		double angle = RANDOM.nextDouble() * Math.PI * 2.0;
		double spread = request.radius() * 0.6 * Math.sqrt(RANDOM.nextDouble());
		Vec3 start = request.start().add(request.axis().scale(PlumeGeometry.MOUTH_OFFSET + 0.03)).add(request.up().scale(Math.cos(angle) * spread))
			.add(request.side().scale(Math.sin(angle) * spread));
		double coneAngle = RANDOM.nextDouble() * Math.PI * 2.0;
		double cone = CONE * Math.sqrt(RANDOM.nextDouble());
		Vec3 direction = request.axis().add(request.up().scale(Math.cos(coneAngle) * cone)).add(request.side().scale(Math.sin(coneAngle) * cone))
			.normalize();
		double speed = (8.0 + 7.0 * RANDOM.nextDouble()) / 20.0;
		Vec3 velocity = request.hull().add(direction.scale(speed));
		Particle particle = minecraft.particleEngine.createParticle(request.type(), start.x, start.y, start.z, velocity.x, velocity.y, velocity.z);
		if (particle instanceof ThrusterSparkParticle spark) {
			spark.tint(RANDOM.nextBoolean() ? request.style().sparkA() : request.style().sparkB());
		}
	}

	/**
	 * Particule de la famille : étincelle ionique, braise d'hydrogène ; aucune pour l'atmosphérique (THRUSTER_DAMAGE_DESIGN D18 : air
	 * chaud, pas de combustion), dont la flamme blanche est tout l'effet.
	 */
	static @Nullable SimpleParticleType particle(ThrusterType type) {
		return switch (type) {
			case ION -> ModParticles.ION_SPARK;
			case HYDROGEN -> ModParticles.HYDROGEN_EMBER;
			case ATMOSPHERIC -> null;
		};
	}

	private static Vec3 step(Direction direction) {
		return new Vec3(direction.getStepX(), direction.getStepY(), direction.getStepZ());
	}

	/** Étincelles émises au dernier tick (tests). */
	public static int lastTickSpawned() {
		return lastTickSpawned;
	}

	/** Étincelles demandées au dernier tick, avant le plafond (tests). */
	public static int lastTickRequested() {
		return lastTickRequested;
	}

	/** Étincelles émises depuis le lancement (tests). */
	public static long totalSpawned() {
		return totalSpawned;
	}
}
