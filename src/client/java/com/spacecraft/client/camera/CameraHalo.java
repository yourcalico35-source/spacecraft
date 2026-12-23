package com.spacecraft.client.camera;

import com.spacecraft.camera.HaloHysteresis;
import com.spacecraft.client.remote.ClientCameraView;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.ship.math.ShipTransform;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import java.util.Collection;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Halo (CAMERA_DESIGN, décision 5, lot 5) : silhouette ambre du joueur local, ou du vaisseau où il est assis, visible à
 * travers le terrain quand la caméra à la troisième personne ne le voit pas. Le rendu est celui du contour lumineux vanilla
 * (post-chaîne {@code entity_outline}, sans test de profondeur) : M16 rend {@code Minecraft#shouldEntityAppearGlowing} vrai
 * pour la cible cachée, K6 en fait l'ambre {@link com.spacecraft.client.hud.HudPalette#AMBER} pendant l'extraction du niveau,
 * et le vaisseau émet sa géométrie de contour ({@code ShipEntityRenderer}). Aucun shader ni état GL propre.
 *
 * <p>Visibilité, à chaque fin de tick client, depuis la position de la caméra de la dernière image :
 * <ul>
 *   <li>une seule cible, celle de la caméra : assis à un poste (pilote ou passager, {@link PilotView#pilotedShip()}) le
 *       vaisseau, sinon le joueur ;</li>
 *   <li>joueur : rayons vers l'œil, le milieu et les pieds + 0,15 (le long du haut du vaisseau porteur s'il marche à bord) ;
 *       vaisseau : vers le centre de ses bornes de blocs puis vers leurs 8 coins ramenés à 80 % vers le centre ;</li>
 *   <li>un rayon est arrêté par le terrain ({@code ClipContext.Block.VISUAL} : verre, herbe et vitres vanilla ne masquent
 *       pas) ou par un bloc occultant d'un autre vaisseau ({@link CameraOccluders} : les vitres ne masquent pas, les cases pleines
 *       d'un bloc à empreinte en relief si) ; le vaisseau
 *       cible ne masque jamais sa propre silhouette. Marchant à bord, le joueur est masqué par la coque : le halo le montre ;</li>
 *   <li>cible cachée si aucun rayon ne passe ; {@link HaloHysteresis} : 2 ticks cachés pour allumer, 4 visibles pour
 *       éteindre.</li>
 * </ul>
 * Seulement avec la caméra orbitale du mod (troisième personne ; réglage {@code camera.mode = vanilla} : rien ne change), caméra
 * sur le joueur local, hors spectateur. Points visés et coques pris dans les poses de la dernière image, d'où vient la position
 * de la caméra : pose de rendu du vaisseau visé ({@link OrbitCamera#targetPose()}), œil de la caméra orbitale, poses précédentes
 * des autres vaisseaux (celle de la dernière image, à moins d'une image près, une fois les poses avancées par le tick). Jamais pour un
 * autre joueur, un fantôme de la tranche voisine ni un autre vaisseau : {@link #isTarget(Entity)} compare l'identité de
 * l'objet au joueur local ou au vaisseau du poste occupé. Interrupteur : {@link #setEnabled(boolean)} (réglage
 * {@code camera.halo}). Thread client.
 */
public final class CameraHalo {
	/** Coins des bornes du vaisseau ramenés vers le centre (un coin exact affleure souvent le sol ou un mur voisin). */
	private static final double CORNER_SCALE = 0.8;
	/** Hauteur visée au-dessus des pieds (les pieds exacts sont au ras du sol). */
	private static final double FEET_OFFSET = 0.15;
	/** Blocs de vaisseau qui masquent ({@link CameraOccluders}) : les vitres laissent voir, les blocs à empreinte pleins masquent. */
	private static final Predicate<BlockState> OCCLUDING = CameraOccluders::occludes;

	private static boolean enabled = true;
	private static boolean anyTarget;
	/** Joueur local quand son halo est allumé, sinon null. */
	private static @Nullable Entity glowingPlayer;
	/** Vaisseau du poste occupé quand son halo est allumé, sinon null. */
	private static @Nullable ShipEntity glowingShip;
	/** Vaisseau verrouillé de la vue de caméra (lot 6), ou null. */
	private static @Nullable ShipEntity lockedShip;
	private static final HaloHysteresis PLAYER = new HaloHysteresis();
	private static final HaloHysteresis SHIP = new HaloHysteresis();
	/** Cible des ticks précédents : vaisseau du poste occupé (null : le joueur), et son niveau. */
	private static @Nullable ShipEntity trackedShip;
	private static @Nullable ClientLevel trackedLevel;
	private static final Vector3d POINT = new Vector3d();

	// Mesures (tests, banc) : ticks évalués, rayons, temps ; contour du vaisseau émis ou coupé.
	private static long evaluatedTicks;
	private static long rays;
	private static long lastNanos;
	private static long maxNanos;
	private static long outlineSubmits;
	private static long outlineQuads;
	private static long outlineEmitNanos;
	private static long outlineOverBudget;
	private static long outlineShaderPack;
	private static boolean recording;
	private static final LongArrayList RECORDED = new LongArrayList();

	/** Compteurs cumulés depuis le lancement : ticks évalués, rayons lancés, temps (ns), contour du vaisseau. */
	public record Stats(long evaluatedTicks, long rays, long lastNanos, long maxNanos, long outlineSubmits, long outlineQuads,
		long outlineEmitNanos, long outlineOverBudget, long outlineShaderPack) {
	}

	private CameraHalo() {
	}

	public static void initialize() {
		ClientTickEvents.END_CLIENT_TICK.register(CameraHalo::tick);
	}

	/** Réglage {@code camera.halo} : faux éteint tout de suite et ne calcule plus rien. */
	public static void setEnabled(boolean value) {
		enabled = value;
		if (!value) {
			lockedShip = null;
			clear();
		}
	}

	public static boolean isEnabled() {
		return enabled;
	}

	/** Garde des mixins M16 et K6 : une cible est allumée (halo de la caméra orbitale, ou vaisseau verrouillé par une caméra). */
	public static boolean anyTarget() {
		return anyTarget || lockedShip != null;
	}

	/**
	 * Vrai pour le joueur local ou le vaisseau de son poste, seulement quand son halo est allumé ; et pour le vaisseau verrouillé de
	 * la vue de caméra (lot 6).
	 */
	public static boolean isTarget(Entity entity) {
		return anyTarget && (entity == glowingPlayer || entity == glowingShip) || entity == lockedShip && lockedShip != null;
	}

	/** Vaisseau verrouillé dont le halo est allumé (vue de caméra), ou null (tests). */
	public static @Nullable ShipEntity lockedShip() {
		return lockedShip;
	}

	public static void tick(Minecraft minecraft) {
		// Vue de caméra (REMOTE_CONTROL_DESIGN, lot 6) : le vaisseau verrouillé est toujours entouré, à travers le terrain, tant qu'il
		// est connu du client ; indépendant de la troisième personne (la vue de caméra est à la première).
		lockedShip = enabled ? ClientCameraView.targetShip() : null;
		LocalPlayer player = minecraft.player;
		ClientLevel level = minecraft.level;
		Camera camera = minecraft.gameRenderer.mainCamera();
		if (!enabled || !OrbitCamera.isActive() || player == null || level == null || !camera.isInitialized() || !camera.isDetached()
			|| minecraft.options.getCameraType().isFirstPerson() || camera.entity() != player || player.isSpectator()) {
			clear();
			return;
		}
		long start = System.nanoTime();
		if (level != trackedLevel) {
			clear();
			trackedLevel = level;
		}
		// Vaisseau du poste, ou drone d'une session distante (lot 4 : la caméra orbite autour de lui).
		ShipEntity ship = PilotView.commandedShip();
		if (ship != null && (ship.isRemoved() || ship.getStorage().bounds() == null)) {
			ship = null;
		}
		if (ship != trackedShip) {
			// Changement de cible (assis, levé, autre poste) : on repart de zéro, éteint.
			PLAYER.reset();
			SHIP.reset();
			trackedShip = ship;
		}
		Ray ray = new Ray(level, player, camera.position(), ShipManager.get(level).ships(), ship);
		if (ship != null) {
			glowingShip = SHIP.update(shipVisible(ray, ship)) ? ship : null;
			glowingPlayer = null;
		} else {
			glowingPlayer = PLAYER.update(playerVisible(ray, player)) ? player : null;
			glowingShip = null;
		}
		anyTarget = glowingPlayer != null || glowingShip != null;
		record(System.nanoTime() - start);
	}

	/**
	 * Œil, milieu, pieds + 0,15 : un rayon libre suffit. Œil de la dernière image (celui d'où part la caméra orbitale), le long du haut
	 * du pont en marchant à bord, du haut du monde sinon.
	 */
	private static boolean playerVisible(Ray ray, LocalPlayer player) {
		Vec3 eyePosition = OrbitCamera.eyePosition();
		double eye = player.getEyeHeight();
		if (eyePosition == null) {
			eyePosition = new Vec3(player.getX(), player.getY() + eye, player.getZ());
		}
		double ux = OrbitCamera.targetUpX();
		double uy = OrbitCamera.targetUpY();
		double uz = OrbitCamera.targetUpZ();
		double mid = eye - player.getBbHeight() * 0.5;
		double feet = eye - FEET_OFFSET;
		return ray.passes(eyePosition)
			|| ray.passes(new Vec3(eyePosition.x - ux * mid, eyePosition.y - uy * mid, eyePosition.z - uz * mid))
			|| ray.passes(new Vec3(eyePosition.x - ux * feet, eyePosition.y - uy * feet, eyePosition.z - uz * feet));
	}

	/** Centre des bornes de blocs, puis leurs 8 coins ramenés à 80 % vers le centre (pose de rendu de la dernière image). */
	private static boolean shipVisible(Ray ray, ShipEntity ship) {
		BoundingBox bounds = ship.getStorage().bounds();
		ShipTransform shown = OrbitCamera.targetShipId() == ship.getId() ? OrbitCamera.targetPose() : null;
		ShipTransform pose = shown != null ? shown : lastFramePose(ship);
		double cx = (bounds.minX() + bounds.maxX() + 1) * 0.5;
		double cy = (bounds.minY() + bounds.maxY() + 1) * 0.5;
		double cz = (bounds.minZ() + bounds.maxZ() + 1) * 0.5;
		double hx = (bounds.maxX() + 1 - bounds.minX()) * 0.5 * CORNER_SCALE;
		double hy = (bounds.maxY() + 1 - bounds.minY()) * 0.5 * CORNER_SCALE;
		double hz = (bounds.maxZ() + 1 - bounds.minZ()) * 0.5 * CORNER_SCALE;
		if (ray.passes(shipPoint(pose, cx, cy, cz))) {
			return true;
		}
		for (int corner = 0; corner < 8; corner++) {
			double x = cx + ((corner & 1) == 0 ? -hx : hx);
			double y = cy + ((corner & 2) == 0 ? -hy : hy);
			double z = cz + ((corner & 4) == 0 ? -hz : hz);
			if (ray.passes(shipPoint(pose, x, y, z))) {
				return true;
			}
		}
		return false;
	}

	private static Vec3 shipPoint(ShipTransform pose, double x, double y, double z) {
		pose.localToWorld(x, y, z, POINT);
		return new Vec3(POINT.x, POINT.y, POINT.z);
	}

	/** Rayons d'un tick : depuis la caméra, contre le terrain et les vaisseaux du niveau, la cible exclue. */
	private record Ray(ClientLevel level, Entity viewer, Vec3 from, Collection<ShipEntity> ships, @Nullable ShipEntity target) {
		/** Le segment caméra → point ne touche ni le terrain (forme visuelle) ni un bloc occultant d'un vaisseau autre que la cible. */
		boolean passes(Vec3 to) {
			rays++;
			for (ShipEntity other : ships) {
				if (other == target || other.isRemoved() || other.getStorage().bounds() == null) {
					continue;
				}
				ShipTransform pose = lastFramePose(other);
				if (ShipRaycast.clipLocal(other.getStorage(), pose.toLocal(from), pose.toLocal(to), OCCLUDING) != null) {
					return false;
				}
			}
			return level.clip(new ClipContext(from, to, ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, viewer)).getType()
				== HitResult.Type.MISS;
		}
	}

	/**
	 * Pose d'un vaisseau à la dernière image : le halo est évalué en fin de tick, après l'avance des poses ; la pose précédente est
	 * alors celle qu'interpolait la dernière image, à moins d'une image près.
	 */
	private static ShipTransform lastFramePose(ShipEntity ship) {
		return ship.getClientExtension() instanceof ClientShipState state ? state.previousTransform() : ship.getTransform();
	}

	/** Tout éteint, cibles oubliées (pas de référence gardée sur un niveau quitté). */
	private static void clear() {
		PLAYER.reset();
		SHIP.reset();
		glowingPlayer = null;
		glowingShip = null;
		trackedShip = null;
		trackedLevel = null;
		anyTarget = false;
	}

	private static void record(long nanos) {
		evaluatedTicks++;
		lastNanos = nanos;
		maxNanos = Math.max(maxNanos, nanos);
		if (recording) {
			RECORDED.add(nanos);
		}
	}

	/** Contour du vaisseau soumis ({@code quads} quads des couches solide et découpée). */
	public static void recordOutline(int quads) {
		outlineSubmits++;
		outlineQuads += quads;
	}

	/** Écriture des sommets du contour (rappel de géométrie, plus tard dans l'image). */
	public static void recordOutlineEmit(long nanos, int quads) {
		outlineEmitNanos += nanos;
	}

	/** Contour du vaisseau non dessiné : au-delà du plafond de quads, ou pack de shaders actif. */
	public static void recordOutlineSkipped(boolean shaderPack) {
		if (shaderPack) {
			outlineShaderPack++;
		} else {
			outlineOverBudget++;
		}
	}

	public static Stats stats() {
		return new Stats(evaluatedTicks, rays, lastNanos, maxNanos, outlineSubmits, outlineQuads, outlineEmitNanos, outlineOverBudget,
			outlineShaderPack);
	}

	/** Commence à garder le temps de chaque tick évalué (efface un enregistrement précédent). */
	public static void startRecording() {
		RECORDED.clear();
		recording = true;
	}

	/** Arrête l'enregistrement : temps (ns) de chaque tick évalué depuis {@link #startRecording()}. */
	public static long[] stopRecording() {
		recording = false;
		return RECORDED.toLongArray();
	}
}
