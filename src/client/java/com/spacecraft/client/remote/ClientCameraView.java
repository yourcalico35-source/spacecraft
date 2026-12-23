package com.spacecraft.client.remote;

import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.ship.ClientSeat;
import com.spacecraft.network.payload.CameraListPayload;
import com.spacecraft.network.payload.CameraViewPayload;
import com.spacecraft.network.payload.CameraViewRequestPayload;
import com.spacecraft.remote.camera.CameraRef;
import com.spacecraft.remote.camera.CameraViewEnd;
import com.spacecraft.ship.ShipEntity;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Vue de caméra du joueur local (REMOTE_CONTROL_DESIGN, D9, lot 6, étape 6), côté client : la caméra annoncée par le serveur
 * ({@link CameraViewPayload} : désignation, vaisseau, nom, charge, cible verrouillée), le zoom et les touches.
 * <ul>
 *   <li>Cadre : {@link RemoteFrame} prend celui de la caméra (pose de rendu de son vaisseau ⊗ orientation d'empreinte du bloc), avant
 *       celui du drone d'une session ; vue toujours à la première personne (le mode d'avant revient à la fin).</li>
 *   <li>Zoom à la molette : {@value #ZOOM_STEPS} crans géométriques de ×1 à ×{@value #MAX_ZOOM} (champ de vision divisé d'autant :
 *       70° → 3,5°), remis à ×1 à chaque nouvelle caméra ; la souris est divisée par le zoom.</li>
 *   <li>Touches ({@link ModKeyMappings}) : {@code ]} caméra suivante, {@code [} précédente (assis à un poste ou en session ; la
 *       première ouvre la vue, après la dernière on revient à la vue normale), {@code R} verrouiller (vue ouverte) ; Maj sort
 *       ({@link ClientRemoteView#handleKeys} ; les appuis de Maj d'avant l'ouverture sont oubliés,
 *       {@link ClientRemoteView#forgetShift}).</li>
 * </ul>
 * Les gardes du corps (lot 4 : entrées neutralisées, main masquée, Maj pour sortir) passent par {@link ClientRemoteView#isViewing},
 * vraie pendant la vue. Lot 6B : vue liée par antenne ({@link #linked} : construction, distance du corps à l'antenne, portée, montrées
 * par {@link CameraHud}) ; liste des caméras visibles ({@link CameraListPayload}) gardée et relayée à l'onglet « Caméras » de
 * {@link RemoteControlListScreen} ; l'écran se ferme quand une vue commence. Thread du client ; état oublié à la connexion, à la
 * déconnexion et au changement de niveau.
 */
public final class ClientCameraView {
	/** Crans de zoom (le premier : ×1). */
	public static final int ZOOM_STEPS = 10;
	/** Zoom du dernier cran. */
	public static final float MAX_ZOOM = 20.0F;

	private static boolean active;
	private static @Nullable CameraRef camera;
	private static int shipId = -1;
	private static String name = "";
	private static int charge;
	private static int max;
	private static int origin;
	private static int viewType;
	private static CameraViewPayload.Link link = CameraViewPayload.Link.NONE;
	private static @Nullable CameraListPayload list;
	private static CameraViewPayload.Target target = CameraViewPayload.Target.EMPTY;
	/** Heure (ms) de réception de la cible : le temps restant est décompté localement entre deux mises à jour. */
	private static long targetAt;
	private static int zoomStep;
	private static @Nullable CameraViewEnd lastEnd;
	/** Mode de vue d'avant la caméra (rendu à la fin), ou null s'il était déjà à la première personne. */
	private static @Nullable CameraType savedCameraType;
	/** Débuts, mises à jour et fins reçus, demandes envoyées (tests). */
	public static int starts;
	public static int updates;
	public static int ends;
	public static int requestsSent;
	public static int listsReceived;

	private ClientCameraView() {
	}

	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(CameraViewPayload.TYPE, (payload, context) -> accept(payload));
		ClientPlayNetworking.registerGlobalReceiver(CameraListPayload.TYPE, (payload, context) -> {
			list = payload;
			listsReceived++;
			if (context.client().gui.screen() instanceof RemoteControlListScreen screen) {
				screen.onCameraList(payload);
			}
		});
		ClientTickEvents.END_CLIENT_TICK.register(ClientCameraView::tick);
		ClientPlayConnectionEvents.JOIN.register((listener, sender, client) -> forget());
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(ClientCameraView::forget));
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> forget());
	}

	// --- Lecture -----------------------------------------------------------------------------------------------

	/** Le joueur local regarde-t-il par une caméra ? */
	public static boolean isActive() {
		return active;
	}

	/** Caméra de la vue, ou null. */
	public static @Nullable CameraRef camera() {
		return active ? camera : null;
	}

	/** Vaisseau de la caméra tel que le client le connaît, ou null (caméra du monde, vaisseau pas encore reçu, hors vue). */
	public static @Nullable ShipEntity ship() {
		if (!active || shipId < 0) {
			return null;
		}
		Minecraft minecraft = Minecraft.getInstance();
		return minecraft.level != null && minecraft.level.getEntity(shipId) instanceof ShipEntity ship && !ship.isRemoved() ? ship : null;
	}

	public static String name() {
		return name;
	}

	/** Charge de balayage (m) et plafond (m), à la dernière mise à jour du serveur. */
	public static int charge() {
		return charge;
	}

	public static int max() {
		return max;
	}

	/** Origine de la vue (octet de {@code CameraViews.Origin} : 0 debout, 1 poste, 2 session distante). */
	public static int origin() {
		return origin;
	}

	/** Vue liée par antenne (lot 6B : genre {@code CameraViews.Type#LINKED}) ? */
	public static boolean linked() {
		return active && viewType == 1;
	}

	/** Liaison de la vue liée ({@link CameraViewPayload.Link#NONE} pour une vue locale ou sans vue). */
	public static CameraViewPayload.Link link() {
		return linked() ? link : CameraViewPayload.Link.NONE;
	}

	/**
	 * La caméra de la vue est-elle connue du client (vaisseau reçu, chunk de la caméra du monde chargé) ? Lot 6B : une vue liée
	 * montre « Liaison… » jusque-là.
	 */
	public static boolean cameraKnown() {
		CameraRef ref = camera;
		if (!active || ref == null) {
			return false;
		}
		if (ref instanceof CameraRef.Ship) {
			return ship() != null;
		}
		ClientLevel level = Minecraft.getInstance().level;
		return level != null && level.isLoaded(ref.pos());
	}

	/** Dernière liste des caméras reçue, ou null. */
	public static @Nullable CameraListPayload list() {
		return list;
	}

	/** Cible verrouillée affichée (genre {@link CameraViewPayload.Target#NONE} : aucune). */
	public static CameraViewPayload.Target target() {
		return active ? target : CameraViewPayload.Target.EMPTY;
	}

	/** Secondes restantes du verrou, décomptées depuis la dernière mise à jour. */
	public static int targetSecondsLeft() {
		if (!target().present()) {
			return 0;
		}
		long elapsedTicks = (System.currentTimeMillis() - targetAt) / 50L;
		return (int) Math.max(0L, (target.ticksLeft() - elapsedTicks) / 20L);
	}

	/** Vaisseau verrouillé tel que le client le connaît (halo), ou null. */
	public static @Nullable ShipEntity targetShip() {
		CameraViewPayload.Target shown = target();
		if (shown.kind() != CameraViewPayload.Target.SHIP || shown.shipId() < 0) {
			return null;
		}
		Minecraft minecraft = Minecraft.getInstance();
		return minecraft.level != null && minecraft.level.getEntity(shown.shipId()) instanceof ShipEntity ship && !ship.isRemoved() ? ship : null;
	}

	/** Position de la cible : centre du vaisseau suivi s'il est connu du client, sinon le point envoyé ; null sans cible. */
	public static @Nullable Vec3 targetPosition() {
		CameraViewPayload.Target shown = target();
		if (!shown.present()) {
			return null;
		}
		ShipEntity ship = targetShip();
		return ship != null ? ship.getBoundingBox().getCenter() : shown.point();
	}

	/** Cran de zoom (0 : ×1). */
	public static int zoomStep() {
		return zoomStep;
	}

	/** Facteur de zoom de la vue : ×1 hors vue, sinon {@value #MAX_ZOOM}^(cran / 9). */
	public static float zoom() {
		return active ? zoomOf(zoomStep) : 1.0F;
	}

	/** Facteur du cran {@code step} : crans géométriques de ×1 à ×{@value #MAX_ZOOM}. */
	public static float zoomOf(int step) {
		int bounded = Math.clamp(step, 0, ZOOM_STEPS - 1);
		return (float) Math.pow(MAX_ZOOM, bounded / (double) (ZOOM_STEPS - 1));
	}

	/** Champ de vision de la vue (degrés) pour le champ vanilla {@code fov} : divisé par le zoom. */
	public static float fov(float fov) {
		return active ? fov / zoom() : fov;
	}

	public static @Nullable CameraViewEnd lastEnd() {
		return lastEnd;
	}

	// --- Réception ---------------------------------------------------------------------------------------------

	static void accept(CameraViewPayload payload) {
		switch (payload.kind()) {
			case START -> {
				boolean sameCamera = active && payload.camera().equals(camera);
				if (!active) {
					// Mode de caméra d'avant la vue, noté à l'ouverture seulement (revue du lot 6, M-1) : F5 pendant la vue ne le change pas.
					CameraType type = Minecraft.getInstance().options.getCameraType();
					savedCameraType = type.isFirstPerson() ? null : type;
					// Appuis de Maj d'avant la vue (descente d'un siège, accroupi, répétitions d'un Maj tenu) : ils ne la referment pas.
					ClientRemoteView.forgetShift(Minecraft.getInstance().options);
				}
				active = true;
				camera = payload.camera();
				read(payload);
				lastEnd = null;
				starts++;
				if (!sameCamera) {
					zoomStep = 0;
					RemoteFrame.reset();
				}
				ClientRemoteView.setCameraViewing(true);
				// Vue ouverte depuis l'onglet « Caméras » : l'écran laisse la place à la vue.
				if (Minecraft.getInstance().gui.screen() instanceof RemoteControlListScreen screen) {
					screen.onClose();
				}
			}
			case UPDATE -> {
				if (active && payload.camera().equals(camera)) {
					read(payload);
					updates++;
				}
			}
			case END -> {
				boolean viewing = active;
				if (viewing) {
					ends++;
				}
				lastEnd = payload.reason();
				clear();
				if (viewing) {
					ClientRemoteView.releaseShift(Minecraft.getInstance().options);
				}
			}
		}
	}

	private static void read(CameraViewPayload payload) {
		shipId = payload.shipId();
		name = payload.name();
		charge = payload.charge();
		max = payload.max();
		origin = payload.origin();
		viewType = payload.viewType();
		link = payload.link();
		target = payload.target();
		targetAt = System.currentTimeMillis();
	}

	private static void clear() {
		boolean was = active;
		active = false;
		camera = null;
		shipId = -1;
		name = "";
		charge = 0;
		max = 0;
		origin = 0;
		viewType = 0;
		link = CameraViewPayload.Link.NONE;
		target = CameraViewPayload.Target.EMPTY;
		zoomStep = 0;
		if (was) {
			RemoteFrame.reset();
			ClientRemoteView.setCameraViewing(false);
		}
		restoreCameraType();
	}

	/** Oubli complet (connexion, déconnexion, changement de niveau). */
	static void forget() {
		clear();
		list = null;
		lastEnd = null;
		savedCameraType = null;
	}

	// --- Tick et touches ---------------------------------------------------------------------------------------

	/** Fin de tick : la vue de caméra reste à la première personne (F5 n'en sort pas ; le mode d'avant revient à la fin). */
	private static void tick(Minecraft minecraft) {
		if (!active) {
			return;
		}
		if (!minecraft.options.getCameraType().isFirstPerson()) {
			minecraft.options.setCameraType(CameraType.FIRST_PERSON);
		}
	}

	private static void restoreCameraType() {
		if (savedCameraType != null) {
			Minecraft.getInstance().options.setCameraType(savedCameraType);
			savedCameraType = null;
		}
	}

	/**
	 * Début de {@code handleKeybinds} (aucun écran ouvert) : {@code ]} et {@code [} assis à un poste, en session ou en vue ;
	 * {@code R} en vue. Hors de ces cas, les touches ne sont pas lues (elles restent à vanilla et aux autres mods).
	 */
	public static void handleKeys(Minecraft minecraft) {
		if (minecraft.player == null || !(active || ClientRemoteView.hasSession() || ClientSeat.isAtControls())) {
			return;
		}
		while (ModKeyMappings.CAMERA_NEXT.consumeClick()) {
			send(CameraViewRequestPayload.of(CameraViewRequestPayload.Op.NEXT));
		}
		while (ModKeyMappings.CAMERA_PREV.consumeClick()) {
			send(CameraViewRequestPayload.of(CameraViewRequestPayload.Op.PREV));
		}
		if (active) {
			while (ModKeyMappings.CAMERA_LOCK.consumeClick()) {
				send(CameraViewRequestPayload.of(CameraViewRequestPayload.Op.LOCK));
			}
		}
	}

	/** Molette pendant la vue : {@code steps} crans de zoom (positif : plus près) ; faux hors vue. */
	public static boolean scroll(int steps) {
		if (!active || steps == 0) {
			return false;
		}
		zoomStep = Math.clamp(zoomStep + Integer.signum(steps), 0, ZOOM_STEPS - 1);
		return true;
	}

	/** Sortie demandée (Maj) : {@code EXIT}. */
	static void exit() {
		if (active) {
			send(CameraViewRequestPayload.of(CameraViewRequestPayload.Op.EXIT));
		}
	}

	/** Ouvre la caméra {@code ref} ({@code ENTER} : liste, tests). */
	public static boolean enter(CameraRef ref) {
		return send(CameraViewRequestPayload.enter(ref));
	}

	/** Demande la liste des caméras visibles ({@code LIST}) ; faux si le serveur ne sait pas la donner. */
	public static boolean requestList() {
		return send(CameraViewRequestPayload.of(CameraViewRequestPayload.Op.LIST));
	}

	/** « Joindre » la station hors zone dont l'antenne est {@code antenna} ({@code JOIN}). */
	public static boolean join(CameraRef antenna) {
		return send(CameraViewRequestPayload.join(antenna));
	}

	/** Envoie une demande de vue ; faux si le serveur ne sait pas la lire. */
	public static boolean send(CameraViewRequestPayload payload) {
		if (!ClientPlayNetworking.canSend(CameraViewRequestPayload.TYPE)) {
			return false;
		}
		ClientPlayNetworking.send(payload);
		requestsSent++;
		return true;
	}
}
