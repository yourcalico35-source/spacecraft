package com.spacecraft.client.camera;

import com.spacecraft.camera.CriticalSpring;
import com.spacecraft.camera.FollowSpring3;
import com.spacecraft.camera.OrbitLimits;
import com.spacecraft.camera.OrbitMath;
import com.spacecraft.camera.RotationSpring;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.ship.math.ShipTransform;
import java.util.Arrays;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Quaternionf;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Caméra orbitale à la troisième personne ({@code CAMERA_DESIGN.md}) : à la place du recul vanilla (F5), orbite autour du
 * joueur à pied, ou autour du vaisseau quand il est assis à un poste, à une distance adaptée à sa taille ; vue de face par le
 * second appui de F5. Mise à jour à chaque image par le mixin de caméra (M5c, juste après l'écriture de {@code detached} dans
 * {@code Camera#alignWithEntity}) : cible ({@link OrbitTargets}) → décalages d'orbite ψ, θ et vue de face lissés → distance
 * voulue → orientation visée (horizon de niveau au volant en gravité) → ressort de rotation → suiveur du pivot → collisions
 * ({@link CameraCollision}) → position. Les ressorts sont exacts (indépendants du taux d'images) ; leur durée est celle du jeu
 * (ticks + fraction de l'image), la même horloge que l'interpolation des poses qu'ils suivent.
 *
 * <p>Inactive (vanilla inchangé) : réglage {@code camera.mode = vanilla}, première personne, caméra sur une autre entité,
 * spectateur, mode panoramique. Accesseurs statiques sans allocation pour le reste du mod (réticule, écoute, GPS, halo).
 * Thread de rendu (client).
 */
public final class OrbitCamera {
	// --- Paramètres (décision 2) ---------------------------------------------------------------------
	private static final double FOOT_PIVOT_OMEGA = 10.0;
	private static final double FOOT_PIVOT_LAMBDA = 8.0;
	private static final double FOOT_ROTATION_OMEGA = 40.0;
	private static final double VEHICLE_PIVOT_OMEGA = 8.0;
	private static final double VEHICLE_PIVOT_LAMBDA = 20.0;
	private static final double VEHICLE_ROTATION_OMEGA = 12.0;
	private static final double ORBIT_OMEGA = 18.0;
	private static final double DISTANCE_OMEGA = 12.0;
	/** Œil et pivot plus éloignés que 2·rayon + ceci (blocs) ne sont pas liés (vue déportée qui s'installe). */
	private static final double ANCHOR_REACH = 32.0;
	/** Retrait du départ du recul (blocs) en dessous duquel il est nul. */
	private static final double ANCHOR_EPSILON = 1.0e-3;
	/** À l'entrée en troisième personne, le recul part de cette fraction de la distance voulue. */
	private static final double ENTRY_DISTANCE = 0.35;
	/** Écart du pivot (blocs) au-delà duquel il est recalé : à pied, et au volant au moins (sinon 2·d). */
	private static final double FOOT_RESET = 24.0;
	private static final double VEHICLE_RESET = 64.0;
	/** Échelle de la souris (comme {@code Entity#turn}) : degrés par unité de déplacement. */
	public static final double MOUSE_SCALE = 0.15;
	/** Borne de θ (degrés). */
	public static final double THETA_LIMIT = 80.0;
	/** θ par défaut au volant (degrés, vers le bas : on voit le vaisseau d'un peu au-dessus). */
	public static final double VEHICLE_THETA = 12.0;
	private static final double TICK_SECONDS = 0.05;
	/** Composante verticale de la gauche de la caméra au-delà de laquelle elle a du roulis (≈ sin 0,6°). */
	private static final float ROLL_EPSILON = 0.01F;
	/** Images rigides demandées par {@link #settle()}. */
	private static final int SETTLE_FRAMES = 3;

	// --- État -------------------------------------------------------------------------------------------
	private static boolean active;
	/** Activité continue depuis l'entrée (faux : la prochaine image est une entrée). */
	private static boolean engaged;
	private static double lastClock = Double.NaN;
	/** L'horloge de la dernière image était celle du niveau (vue déportée), pas celle du joueur. */
	private static boolean lastLevelClock;
	private static OrbitTargets.@Nullable Category category;
	private static final OrbitTargets.Target target = new OrbitTargets.Target();
	/** Décalages d'orbite voulus (session) : à pied et au volant. */
	private static double footPsi;
	private static double footTheta;
	private static double vehiclePsi;
	private static double vehicleTheta = VEHICLE_THETA;
	private static final CriticalSpring psi = new CriticalSpring();
	private static final CriticalSpring theta = new CriticalSpring();
	private static final CriticalSpring mirror = new CriticalSpring();
	private static final CriticalSpring distance = new CriticalSpring();
	/** Retrait du départ du recul, du pivot vers l'œil (blocs) : 0 tant que le pivot est relié à l'œil ou à l'air libre. */
	private static final CriticalSpring anchorGap = new CriticalSpring();
	/** Au volant, le terrain a ramené la caméra sous d_min : elle en revient en glissant, sans plancher, jusqu'à d_min. */
	private static boolean confined;
	/** Vaisseau visé à l'image précédente (−1 : aucun). */
	private static int targetShip = -1;
	private static final RotationSpring rotation = new RotationSpring();
	private static final FollowSpring3 pivot = new FollowSpring3();
	private static final OrbitMath.VehicleOrbit vehicleOrbit = new OrbitMath.VehicleOrbit();
	private static final Quaterniond goal = new Quaterniond();
	private static boolean pivotResetPending;
	private static int settleFrames;

	// --- Sorties de l'image -------------------------------------------------------------------------------
	private static final Quaternionf outRotation = new Quaternionf();
	private static float outYaw;
	private static float outPitch;
	private static double cameraX;
	private static double cameraY;
	private static double cameraZ;
	private static double wantedDistance;
	private static double appliedDistance;
	private static double forwardX;
	private static double forwardY;
	private static double forwardZ;
	private static @Nullable Vec3 eye;
	/** Pose de rendu du vaisseau visé (au poste) et haut du repère de la cible, de la dernière image (halo). */
	private static @Nullable ShipTransform targetPose;
	private static double targetUpX;
	private static double targetUpY = 1.0;
	private static double targetUpZ;
	/** Regard du personnage (avant de la première personne : regard vanilla, axe du siège, regard du passager, orientation libre). */
	private static double aimX;
	private static double aimY;
	private static double aimZ = 1.0;

	// --- Mesures ------------------------------------------------------------------------------------------
	private static final int STAT_FRAMES = 256;
	private static final long[] durations = new long[STAT_FRAMES];
	private static int statCount;
	private static int statIndex;
	private static long statMax;
	private static boolean probeAllocations;
	private static long allocatedBytes;
	private static long probedFrames;
	/** Sonde d'allocations (tests), obtenue à la demande : null sur une JVM sans l'extension {@code com.sun.management}. */
	private static com.sun.management.@Nullable ThreadMXBean threads;
	/** Images écrites par la caméra orbitale (tests). */
	public static int framesWritten;
	/** Trajectoire enregistrée (tests) : par image, horloge du jeu (ticks), caméra, pivot voulu, pivot lissé, au volant (1) ou non. */
	public static final int TRACK_STRIDE = 11;
	private static double @Nullable [] track;
	private static int trackLength;

	private OrbitCamera() {
	}

	/** Réglages, touche de bascule, remises à zéro (changement de niveau, connexion). */
	public static void initialize() {
		CameraSettings.initialize();
		ClientTickEvents.END_CLIENT_TICK.register(OrbitCamera::tick);
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> {
			pivotResetPending = true;
			CameraCollision.reset();
		});
		ClientPlayConnectionEvents.JOIN.register((listener, sender, client) -> reset());
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(OrbitCamera::reset));
	}

	/**
	 * Fin de tick client : touche d'orbite relâchée quand la fenêtre perd le focus (Alt+Tab : la fenêtre ne reçoit pas le
	 * relâchement, et le jeu n'est pas mis en pause si {@code pauseOnLostFocus} est coupé), bascule caméra du mod / vanilla.
	 */
	private static void tick(Minecraft minecraft) {
		DrawnTerrain.refresh();
		if (!minecraft.isWindowActive() && ModKeyMappings.CAMERA_ORBIT.isDown()) {
			ModKeyMappings.CAMERA_ORBIT.setDown(false);
		}
		while (ModKeyMappings.CAMERA_MODE.consumeClick()) {
			CameraSettings.Mode next = CameraSettings.mode() == CameraSettings.Mode.ORBIT ? CameraSettings.Mode.VANILLA
				: CameraSettings.Mode.ORBIT;
			CameraSettings.setMode(next);
			if (minecraft.player != null) {
				minecraft.player.sendOverlayMessage(Component.translatable(next == CameraSettings.Mode.ORBIT ? "message.spacecraft.camera.orbit"
					: "message.spacecraft.camera.vanilla"));
			}
		}
	}

	/** Oubli complet (connexion, déconnexion) : la prochaine image active est une entrée. */
	public static void reset() {
		active = false;
		engaged = false;
		category = null;
		lastClock = Double.NaN;
		pivotResetPending = false;
		eye = null;
		targetPose = null;
		CameraCollision.reset();
	}

	// --- Mise à jour par image (mixin M5c) -------------------------------------------------------------

	/** Première personne (garde de M5c) : la caméra orbitale est inactive ; la prochaine activation est une entrée. */
	public static void deactivate() {
		active = false;
		engaged = false;
	}

	/**
	 * Une image : vrai si la caméra orbitale a calculé l'orientation et la position, que le mixin écrit ensuite
	 * ({@link #cameraYaw()}, {@link #cameraPitch()}, {@link #cameraRotation}, {@link #cameraPosition()}) avant d'annuler la
	 * suite vanilla ; faux : vanilla continue (recul, vue miroir). {@code eyePosition} et {@code firstPerson} : position et
	 * orientation de la première personne à ce point ; {@code cameraYaw}/{@code cameraPitch} : angles vanilla de la caméra.
	 */
	public static boolean update(Camera camera, @Nullable Entity entity, @Nullable Level level, Vec3 eyePosition, Quaternionf firstPerson,
		float cameraYaw, float cameraPitch, float partialTicks) {
		Minecraft minecraft = Minecraft.getInstance();
		if (!wantsControl(minecraft, camera, entity, level)) {
			deactivate();
			return false;
		}
		long start = System.nanoTime();
		long allocatedBefore = probeAllocations && threads != null ? threads.getCurrentThreadAllocatedBytes() : 0L;
		LocalPlayer player = (LocalPlayer) entity;
		// Vue déportée (REMOTE_CONTROL_DESIGN, lot 4) : le corps, dans un chunk que le client a oublié, ne tique plus (tickCount figé) ;
		// l'horloge est alors celle du niveau. Changement d'horloge : la prochaine image ne compte aucun temps écoulé.
		boolean levelClock = ClientRemoteView.isViewing();
		double clock = (levelClock ? level.getGameTime() : player.tickCount) + (double) partialTicks;
		if (levelClock != lastLevelClock) {
			lastLevelClock = levelClock;
			lastClock = Double.NaN;
		}
		boolean entering = !engaged;
		boolean switched = entering;
		double dt = entering || Double.isNaN(lastClock) ? 0.0 : Math.clamp((clock - lastClock) * TICK_SECONDS, 0.0, CriticalSpring.MAX_DT);
		lastClock = clock;
		engaged = true;
		eye = eyePosition;
		float ax = firstPerson.x;
		float ay = firstPerson.y;
		float az = firstPerson.z;
		float aw = firstPerson.w;
		aimX = -2.0 * (ax * az + aw * ay);
		aimY = -2.0 * (ay * az - aw * ax);
		aimZ = -(1.0 - 2.0 * (ax * ax + ay * ay));

		OrbitTargets.resolve(player, level, partialTicks, eyePosition, firstPerson, cameraYaw, cameraPitch, target);
		targetPose = target.pose;
		if (target.kind == OrbitTargets.Kind.DECK) {
			// Repère du pont : pose ⊗ rotY(π) ; son haut est celui du vaisseau.
			org.joml.Quaterniond f = target.frame;
			targetUpX = 2.0 * (f.x * f.y - f.w * f.z);
			targetUpY = 1.0 - 2.0 * (f.x * f.x + f.z * f.z);
			targetUpZ = 2.0 * (f.y * f.z + f.w * f.x);
		} else {
			targetUpX = 0.0;
			targetUpY = 1.0;
			targetUpZ = 0.0;
		}
		if (category != target.category()) {
			// Changement de catégorie : les ressorts gardent leur état et prennent les paramètres et cibles de la nouvelle ; le ψ de la
			// nouvelle est pris à son équivalent le plus proche (à 360° près) du ψ courant : glissement par le court chemin.
			category = target.category();
			switched = true;
			vehicleOrbit.reset();
			if (engaged && !entering) {
				if (category == OrbitTargets.Category.VEHICLE) {
					vehiclePsi = nearestEquivalent(vehiclePsi, psi.value());
				} else {
					footPsi = nearestEquivalent(footPsi, psi.value());
				}
			}
		}
		if (target.shipId != targetShip) {
			targetShip = target.shipId;
			switched = true;
		}
		boolean vehicle = category == OrbitTargets.Category.VEHICLE;
		double smoothing = settleFrames > 0 ? 0.0 : CameraSettings.smoothing();
		wantedDistance = vehicle ? OrbitLimits.vehicleDistance(target.radius, CameraSettings.vehicleZoom())
			: OrbitLimits.footDistance(CameraSettings.footDistance(), target.vanillaDistance, target.scale);
		double psiGoal = vehicle ? vehiclePsi : footPsi;
		double thetaGoal = vehicle ? vehicleTheta : footTheta;
		double mirrorGoal = minecraft.options.getCameraType().isMirrored() ? 1.0 : 0.0;

		// Au volant, la caméra ne descend jamais sous d_min (hors de la sphère englobante du vaisseau) : ni à l'entrée, ni en
		// s'asseyant déjà à la troisième personne (le ressort garderait sa valeur à pied, dans la cabine).
		double vehicleMin = vehicle ? OrbitLimits.vehicleMin(target.radius) : 0.0;
		if (entering) {
			CameraCollision.reset();
			psi.reset(psiGoal);
			theta.reset(thetaGoal);
			mirror.reset(mirrorGoal);
			distance.reset(Math.max(ENTRY_DISTANCE * wantedDistance, vehicleMin));
			anchorGap.reset(0.0);
		}
		double orbitOmega = CriticalSpring.omega(ORBIT_OMEGA, smoothing);
		psi.step(psiGoal, orbitOmega, dt);
		// ψ n'a de sens qu'à 360° près : après plusieurs tours, ressort et objectif sont recalés ensemble d'un multiple de 360°
		// (aucun effet à l'écran, valeurs bornées).
		if (Math.abs(psi.value()) > 1080.0) {
			double turns = 360.0 * Math.rint(psi.value() / 360.0);
			psi.set(psi.value() - turns, psi.velocity());
			if (vehicle) {
				vehiclePsi -= turns;
			} else {
				footPsi -= turns;
			}
		}
		theta.step(thetaGoal, orbitOmega, dt);
		mirror.step(mirrorGoal, orbitOmega, dt);

		if (vehicle) {
			vehicleOrbit.compose(target.frame, target.yaw, target.pitch, psi.value(), theta.value(), mirror.value(), target.gravity, goal);
		} else {
			OrbitMath.orbit(target.frame, target.yaw, target.pitch, psi.value(), theta.value(), mirror.value(), OrbitMath.MAX_PITCH, goal);
		}
		double rotationOmega = CriticalSpring.omega(vehicle ? VEHICLE_ROTATION_OMEGA : FOOT_ROTATION_OMEGA, smoothing);
		Quaterniondc q = entering ? resetRotation(goal) : rotation.step(goal, rotationOmega, dt);

		if (entering || !pivot.initialized()) {
			pivot.reset(target.x, target.y, target.z);
		} else if (pivotResetPending) {
			pivot.snap(target.x, target.y, target.z);
		}
		pivotResetPending = false;
		double resetDistance = vehicle ? Math.max(VEHICLE_RESET, 2.0 * wantedDistance) : FOOT_RESET;
		Vector3dc p = pivot.step(target.x, target.y, target.z, CriticalSpring.omega(vehicle ? VEHICLE_PIVOT_OMEGA : FOOT_PIVOT_OMEGA, smoothing),
			vehicle ? VEHICLE_PIVOT_LAMBDA : FOOT_PIVOT_LAMBDA, dt, resetDistance);
		CameraCollision.begin(level, target, eyePosition, partialTicks);
		double anchorReach = 2.0 * target.radius + ANCHOR_REACH;
		if (CameraCollision.adrift(level, eyePosition, p.x(), p.y(), p.z(), anchorReach)) {
			pivot.snap(target.x, target.y, target.z);
		}

		// Avant de la caméra (−Z tourné), puis collisions et position.
		double qx = q.x();
		double qy = q.y();
		double qz = q.z();
		double qw = q.w();
		forwardX = -2.0 * (qx * qz + qw * qy);
		forwardY = -2.0 * (qy * qz - qw * qx);
		forwardZ = -(1.0 - 2.0 * (qx * qx + qy * qy));
		// Départ du recul : le pivot, ou le dernier point libre entre l'œil et lui s'il est dans la roche ou coupé de l'œil par elle.
		// Ramené tout de suite, rendu en glissant.
		double startX = p.x();
		double startY = p.y();
		double startZ = p.z();
		double gap = CameraCollision.anchorGap(level, eyePosition, startX, startY, startZ, anchorReach);
		anchorGap.step(gap, CriticalSpring.omega(DISTANCE_OMEGA, smoothing), dt);
		if (anchorGap.value() < gap) {
			anchorGap.set(gap, 0.0);
		} else if (gap == 0.0 && anchorGap.value() < ANCHOR_EPSILON) {
			anchorGap.reset(0.0);
		}
		if (anchorGap.value() > 0.0) {
			double toEye = Math.sqrt(p.distanceSquared(eyePosition.x, eyePosition.y, eyePosition.z));
			double part = toEye < 1.0e-6 ? 0.0 : Math.min(1.0, anchorGap.value() / toEye);
			startX += (eyePosition.x - startX) * part;
			startY += (eyePosition.y - startY) * part;
			startZ += (eyePosition.z - startZ) * part;
		}
		// Collisions jugées au point voulu ; le ressort vise la distance permise (voulue, bord de la zone dessinée ou recul vanilla),
		// s'en rapproche tout de suite si un obstacle la raccourcit (un zoom avant et le bord de la zone dessinée glissent, sauf si du
		// terrain passe entre les deux), saute la plage obstruée (jamais dans la roche ni dans une cavité qu'elle cache), et ne descend
		// pas sous d_min au volant (sauf si le terrain l'impose ; elle en revient alors en glissant).
		CameraCollision.evaluate(level, startX, startY, startZ, forwardX, forwardY, forwardZ, wantedDistance, distance.value());
		double allowed = CameraCollision.allowed(wantedDistance);
		double before = distance.value();
		distance.step(allowed, CriticalSpring.omega(DISTANCE_OMEGA, smoothing), dt);
		if (distance.value() > allowed
			&& !CameraCollision.beyondClear(level, startX, startY, startZ, forwardX, forwardY, forwardZ, distance.value())) {
			distance.limit(allowed);
		}
		// Plancher compté depuis le centre visé : pendant le glissement du pivot (on vient de s'asseoir), la caméra reste hors de la
		// sphère englobante du vaisseau. Pas de plancher tant qu'elle revient d'un rapprochement imposé par le terrain : elle y était déjà.
		double floor = vehicle ? vehicleMin + length(startX - target.x, startY - target.y, startZ - target.z) : 0.0;
		if (switched || !confined) {
			double least = Math.min(floor, allowed);
			if (distance.value() < least) {
				distance.set(least, Math.max(0.0, distance.velocity()));
			}
		}
		confined = allowed < floor || confined && !switched && distance.value() < floor;
		double skipped = CameraCollision.skipObstructed(distance.value(), before);
		if (skipped != distance.value()) {
			distance.set(skipped, distance.velocity());
		}
		appliedDistance = CameraCollision.clear(level, startX, startY, startZ, forwardX, forwardY, forwardZ, distance.value());
		cameraX = startX - forwardX * appliedDistance;
		cameraY = startY - forwardY * appliedDistance;
		cameraZ = startZ - forwardZ * appliedDistance;
		outRotation.set((float) qx, (float) qy, (float) qz, (float) qw);
		outYaw = (float) OrbitMath.unwrap(cameraYaw, OrbitMath.yawOf(forwardX, forwardZ));
		outPitch = (float) OrbitMath.pitchOf(forwardX, forwardY, forwardZ);
		if (settleFrames > 0) {
			settleFrames--;
		}
		active = true;
		framesWritten++;
		if (track != null && trackLength + TRACK_STRIDE <= track.length) {
			double[] t = track;
			int i = trackLength;
			t[i] = clock;
			t[i + 1] = cameraX;
			t[i + 2] = cameraY;
			t[i + 3] = cameraZ;
			t[i + 4] = target.x;
			t[i + 5] = target.y;
			t[i + 6] = target.z;
			t[i + 7] = p.x();
			t[i + 8] = p.y();
			t[i + 9] = p.z();
			t[i + 10] = vehicle ? 1.0 : 0.0;
			trackLength += TRACK_STRIDE;
		}
		record(System.nanoTime() - start, probeAllocations && threads != null ? threads.getCurrentThreadAllocatedBytes() - allocatedBefore : 0L);
		return true;
	}

	private static double length(double dx, double dy, double dz) {
		return Math.sqrt(dx * dx + dy * dy + dz * dz);
	}

	private static Quaterniondc resetRotation(Quaterniondc goal) {
		rotation.reset(goal);
		return rotation.rotation();
	}

	/**
	 * La caméra orbitale prend la main : réglage {@code orbit}, troisième personne, caméra sur le joueur local (pas une autre
	 * entité : transit orbital, spectateur d'une entité), pas spectateur, pas de capture panoramique, niveau présent.
	 */
	private static boolean wantsControl(Minecraft minecraft, Camera camera, @Nullable Entity entity, @Nullable Level level) {
		return CameraSettings.mode() == CameraSettings.Mode.ORBIT && level != null && entity != null && entity == minecraft.player
			&& !minecraft.player.isSpectator() && !camera.isPanoramicMode() && !minecraft.options.getCameraType().isFirstPerson();
	}

	// --- Entrées Alt (mixins M6, M6b, M10) ----------------------------------------------------------------

	/** Touche d'orbite tenue, hors écran, fenêtre active, caméra orbitale active. Garde bon marché des mixins d'entrée. */
	public static boolean orbitHeld() {
		if (!active || !ModKeyMappings.CAMERA_ORBIT.isDown()) {
			return false;
		}
		Minecraft minecraft = Minecraft.getInstance();
		return minecraft.gui.screen() == null && minecraft.isWindowActive();
	}

	/**
	 * Souris (M6, arguments de {@code LocalPlayer#turn}, déjà mis à l'échelle et inversés selon les options) : orbite tenue, elle
	 * tourne la caméra (ψ, θ de la catégorie courante, θ borné à ±{@value #THETA_LIMIT}°) et rien d'autre ; faux sinon.
	 */
	public static boolean consumeMouse(double xo, double yo) {
		if (!orbitHeld()) {
			return false;
		}
		if (category == OrbitTargets.Category.VEHICLE) {
			vehiclePsi += xo * MOUSE_SCALE;
			vehicleTheta = Math.clamp(vehicleTheta + yo * MOUSE_SCALE, -THETA_LIMIT, THETA_LIMIT);
		} else {
			footPsi += xo * MOUSE_SCALE;
			footTheta = Math.clamp(footTheta + yo * MOUSE_SCALE, -THETA_LIMIT, THETA_LIMIT);
		}
		return true;
	}

	/**
	 * Molette (M6b, crans entiers de {@code ScrollWheelHandler}, positifs vers l'avant) : orbite tenue, zoom ×1,15^(−crans) borné
	 * aux limites de la catégorie, mémorisé (écriture différée) ; ni barre, ni vitesse de vol. Faux sinon.
	 */
	public static boolean consumeScroll(int notches) {
		if (!orbitHeld()) {
			return false;
		}
		if (notches != 0) {
			if (category == OrbitTargets.Category.VEHICLE) {
				CameraSettings.setVehicleZoom(OrbitLimits.zoomVehicle(CameraSettings.vehicleZoom(), notches, target.radius));
			} else {
				CameraSettings.setFootDistance(OrbitLimits.zoomFoot(CameraSettings.footDistance(), notches));
			}
		}
		return true;
	}

	/**
	 * Recentrage (orbite + clic molette, M10) : ψ, θ aux défauts de la catégorie courante ; zoom inchangé. ψ revient au multiple de
	 * 360° le plus proche de sa valeur courante : par le court chemin, sans rejouer les tours faits avec la souris.
	 */
	public static void recenter() {
		double centred = nearestEquivalent(0.0, psi.value());
		if (category == OrbitTargets.Category.VEHICLE) {
			vehiclePsi = centred;
			vehicleTheta = VEHICLE_THETA;
		} else {
			footPsi = centred;
			footTheta = 0.0;
		}
	}

	/** Angle équivalent à {@code angle} (à 360° près) le plus proche de {@code reference}. */
	static double nearestEquivalent(double angle, double reference) {
		return reference + OrbitMath.wrapDegrees(angle - reference);
	}

	// --- Sorties pour le mixin -------------------------------------------------------------------------

	public static float cameraYaw() {
		return outYaw;
	}

	public static float cameraPitch() {
		return outPitch;
	}

	/** Orientation de la caméra de l'image, copiée dans {@code dest}. */
	public static Quaternionf cameraRotation(Quaternionf dest) {
		return dest.set(outRotation);
	}

	/** Position de la caméra de l'image (une allocation : le {@code Vec3} que garde {@code Camera#setPosition}). */
	public static Vec3 cameraPosition() {
		return new Vec3(cameraX, cameraY, cameraZ);
	}

	// --- Accesseurs (réticule, écoute, GPS, halo), sans allocation -----------------------------------

	/** La dernière image a été écrite par la caméra orbitale (troisième personne du mod en cours). */
	public static boolean isActive() {
		return active;
	}

	/**
	 * La caméra orbitale de la dernière image a-t-elle du roulis (gauche de la caméra hors de l'horizontale de plus de ≈ 0,6°) ?
	 * Garde du recalcul du frustum (M5b) : à pied dans le monde, la caméra n'a pas de roulis et vanilla suffit.
	 */
	public static boolean hasRoll() {
		if (!active) {
			return false;
		}
		Quaternionf q = outRotation;
		return Math.abs(2.0F * (q.x * q.y + q.w * q.z)) > ROLL_EPSILON;
	}

	/** Cible véhicule (assis à un poste) de la dernière image. */
	public static boolean isVehicle() {
		return active && category == OrbitTargets.Category.VEHICLE;
	}

	/** Vaisseau visé (assis à un poste), ou −1. */
	public static int targetShipId() {
		return active ? target.shipId : -1;
	}

	/** Pivot lissé de la dernière image (monde). */
	public static double pivotX() {
		return pivot.position().x();
	}

	public static double pivotY() {
		return pivot.position().y();
	}

	public static double pivotZ() {
		return pivot.position().z();
	}

	/** Position de la caméra de la dernière image (monde). */
	public static double cameraX() {
		return cameraX;
	}

	public static double cameraY() {
		return cameraY;
	}

	public static double cameraZ() {
		return cameraZ;
	}

	/** Avant de la caméra de la dernière image (unitaire). */
	public static double forwardX() {
		return forwardX;
	}

	public static double forwardY() {
		return forwardY;
	}

	public static double forwardZ() {
		return forwardZ;
	}

	/**
	 * Œil du personnage de la dernière image (première personne : œil vanilla, du siège ou du pont), ou null si la caméra
	 * orbitale est inactive : visée et distances partent de lui, pas de la caméra.
	 */
	public static @Nullable Vec3 eyePosition() {
		return active ? eye : null;
	}

	/**
	 * Regard du personnage de la dernière image (unitaire) : avant de la première personne, celui de la visée (vanilla, axe du
	 * siège du pilote, regard du passager, orientation libre), indépendant de la caméra orbitale.
	 */
	public static double aimX() {
		return aimX;
	}

	public static double aimY() {
		return aimY;
	}

	public static double aimZ() {
		return aimZ;
	}

	/** L'auditeur des sons est-il placé au pivot (M17) ? Caméra orbitale active et réglage {@code camera.listenerAtTarget}. */
	public static boolean listensAtTarget() {
		return active && CameraSettings.listenerAtTarget();
	}

	/** Position d'écoute (M17) : pivot lissé de la dernière image (une allocation, comme le {@code Vec3} de vanilla qu'il remplace). */
	public static Vec3 listenerPosition() {
		Vector3dc p = pivot.position();
		return new Vec3(p.x(), p.y(), p.z());
	}

	/** Distance voulue (zoom compris) et distance appliquée (après ressort et collisions) de la dernière image. */
	public static double wantedDistance() {
		return wantedDistance;
	}

	public static double appliedDistance() {
		return appliedDistance;
	}

	/** Décalages d'orbite lissés de la dernière image (degrés). */
	public static double psi() {
		return psi.value();
	}

	public static double theta() {
		return theta.value();
	}

	/** Décalages d'orbite voulus de la catégorie courante (degrés). */
	public static double psiGoal() {
		return category == OrbitTargets.Category.VEHICLE ? vehiclePsi : footPsi;
	}

	public static double thetaGoal() {
		return category == OrbitTargets.Category.VEHICLE ? vehicleTheta : footTheta;
	}

	/** Pivot voulu (non lissé) de la dernière image (tests : écart du suiveur). */
	public static double targetX() {
		return target.x;
	}

	public static double targetY() {
		return target.y;
	}

	public static double targetZ() {
		return target.z;
	}

	/** Le segment pivot → point voulu de la dernière image était-il obstrué ? (tests) */
	public static boolean obstructed() {
		return CameraCollision.obstructed();
	}

	/** Le point voulu de la dernière image était-il accepté (segment libre, ou point libre à l'air libre) ? (tests) */
	public static boolean wantedAccepted() {
		return CameraCollision.accepted();
	}

	/** Pose de rendu du vaisseau visé de la dernière image (au poste), ou null : celle d'où vient la caméra (halo). */
	public static @Nullable ShipTransform targetPose() {
		return active && category == OrbitTargets.Category.VEHICLE ? targetPose : null;
	}

	/** Haut du repère de la cible de la dernière image : celui du pont en marchant à bord, sinon le haut du monde (halo). */
	public static double targetUpX() {
		return targetUpX;
	}

	public static double targetUpY() {
		return targetUpY;
	}

	public static double targetUpZ() {
		return targetUpZ;
	}

	/** Rayon du vaisseau visé (blocs), 0 à pied. */
	public static double targetRadius() {
		return target.radius;
	}

	// --- Tests et mesures ----------------------------------------------------------------------------------

	/** Les prochaines images sont rigides : ressorts sur leurs cibles (assertions des tests après une image). */
	public static void settle() {
		settleFrames = SETTLE_FRAMES;
	}

	/** Remet les décalages d'orbite aux défauts des deux catégories (tests). */
	public static void resetOffsets() {
		footPsi = 0.0;
		footTheta = 0.0;
		vehiclePsi = 0.0;
		vehicleTheta = VEHICLE_THETA;
	}

	/**
	 * Enregistre la trajectoire des {@code frames} prochaines images (tests ; 0 : arrêt) : horloge du jeu (ticks + fraction),
	 * caméra, pivot voulu, pivot lissé et catégorie (1 : au volant), {@value #TRACK_STRIDE} nombres par image. Les tests la
	 * rééchantillonnent à des instants réguliers du jeu : l'instant de la dernière image avant un tick varie d'un tick à l'autre.
	 */
	public static void recordTrack(int frames) {
		track = frames > 0 ? new double[frames * TRACK_STRIDE] : null;
		trackLength = 0;
	}

	/** Copie de la trajectoire enregistrée ({@link #recordTrack}). */
	public static double[] recordedTrack() {
		return track == null ? new double[0] : Arrays.copyOf(track, trackLength);
	}

	/** Mesure des allocations du thread de rendu dans la mise à jour (tests) ; remet les mesures à zéro. */
	public static void probeAllocations(boolean enabled) {
		if (enabled && threads == null
			&& java.lang.management.ManagementFactory.getThreadMXBean() instanceof com.sun.management.ThreadMXBean bean) {
			threads = bean;
		}
		probeAllocations = enabled && threads != null;
		resetStats();
	}

	public static void resetStats() {
		statCount = 0;
		statIndex = 0;
		statMax = 0L;
		allocatedBytes = 0L;
		probedFrames = 0L;
	}

	/** Durées de la mise à jour sur les dernières images (au plus 256) et allocations mesurées. */
	public record Stats(int frames, long p50Nanos, long maxNanos, double allocatedBytesPerFrame) {
	}

	public static Stats stats() {
		int n = Math.min(statCount, STAT_FRAMES);
		long[] sorted = Arrays.copyOf(durations, n);
		Arrays.sort(sorted);
		long p50 = n == 0 ? 0L : sorted[n / 2];
		return new Stats(n, p50, statMax, probedFrames == 0 ? 0.0 : (double) allocatedBytes / probedFrames);
	}

	private static void record(long nanos, long bytes) {
		durations[statIndex] = nanos;
		statIndex = (statIndex + 1) % STAT_FRAMES;
		statCount++;
		statMax = Math.max(statMax, nanos);
		if (probeAllocations) {
			allocatedBytes += bytes;
			probedFrames++;
		}
	}
}
