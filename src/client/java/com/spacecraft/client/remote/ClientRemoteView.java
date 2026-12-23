package com.spacecraft.client.remote;

import com.spacecraft.network.payload.RemoteViewPayload;
import com.spacecraft.remote.RemoteBodyGuard;
import com.spacecraft.remote.RemoteEnd;
import com.mojang.blaze3d.platform.InputConstants;
import com.spacecraft.ship.ShipEntity;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.lwjgl.glfw.GLFW;

/**
 * Vue déportée du joueur local (REMOTE_CONTROL_DESIGN, D6, lot 4 ; complément D13 §5), côté client : la session distante annoncée
 * par le serveur ({@link RemoteViewPayload}) — drone (identifiant d'entité), commande à distance (position locale), portée de
 * l'antenne qui couvre le corps — et la raison de la dernière fin.
 *
 * <p>Deux gardes :
 * <ul>
 *   <li>{@link #isViewing()} : le joueur regarde ailleurs que par son corps (session distante, vue de caméra du lot 6 ; au lot 6B,
 *       aussi une caméra liée).
 *       Corps neutralisé (mouvement, saut, attaque, usage, choix de bloc, lancer, changement de main), main masquée, Maj pour
 *       sortir, HUD de la vue ;</li>
 *   <li>{@link #hasSession()} : le joueur commande un drone à distance. Clavier et souris pilotent le drone ; sa barre d'outils et son
 *       HUD remplacent ceux du poste.</li>
 * </ul>
 * L'entité caméra reste le joueur (D6) : le cadre vient de {@link RemoteFrame}. Le corps ne bouge pas : le serveur refuse ses actions
 * ({@code RemoteBodyGuard}) ; ici, on ne les envoie pas, pour qu'aucun refus ne se voie.
 *
 * <p>Maj (touche vanilla « s'accroupir ») est un front : un appui envoie {@code RELEASE} ; la session ne finit qu'au {@code END} du
 * serveur. À l'envoi de {@code RELEASE} et au {@code END}, la touche est relâchée (bascule comprise) et l'accroupi du corps reste
 * masqué jusqu'à ce qu'elle soit physiquement lâchée ({@link #masksShift}, revue du lot 4, I-1) : sinon le Maj encore tenu, ou
 * basculé, ferait descendre le corps de sa monture au tick suivant (éjecté dans l'espace).
 *
 * <p>Un appui de Maj ne sort que d'un niveau. Vanilla compte un appui à chaque répétition du clavier d'une touche tenue
 * ({@code KeyboardHandler#keyPress}) et ne lit jamais ceux de Maj : ils attendent, sans limite de durée. Donc, tant que le Maj qui a
 * servi n'a pas été vu lâché ({@link #tickShift}, à chaque fin de tick), ses répétitions ne comptent pas (sinon, fermer la caméra
 * d'un drone rendrait aussi la main) ; et au début d'une vue, les appuis d'avant sont oubliés ({@link #forgetShift} : sinon la vue se
 * refermerait à peine ouverte). Thread du client ; état oublié à la connexion, à la déconnexion et au changement de niveau.
 */
public final class ClientRemoteView {
	/** Après un {@code RELEASE} sans réponse, un nouvel appui de Maj peut le renvoyer au bout de ce délai (ms). */
	private static final long RELEASE_RETRY_MILLIS = 1000L;
	/** Délai (ms) dans lequel le début qui suit une fin {@link RemoteEnd#SWITCHED} garde la dernière image du drone précédent. */
	private static final long SWITCH_KEEP_MILLIS = 2000L;

	private static boolean session;
	/** Vue de caméra ouverte ({@link ClientCameraView}, lot 6) : le joueur regarde aussi ailleurs que par son corps. */
	private static boolean cameraView;
	private static int droneId = -1;
	private static BlockPos remotePos = BlockPos.ZERO;
	private static int range;
	/** Distance du corps à l'antenne qui le couvre, mesurée par le serveur (m ; revue du lot 4). */
	private static float distance;
	/** Heure de la dernière fin {@link RemoteEnd#SWITCHED} (ms) : la vue du drone précédent reste jusqu'à l'arrivée du suivant. */
	private static long switchedAt = Long.MIN_VALUE;
	/** Nom du drone tel que la liste l'a montré (HUD tant que le drone n'est pas reçu), ou vide. */
	private static String nameHint = "";
	/** Choix de la liste en attente de la réponse du serveur : drone (identifiant d'entité, −1 : liaison), nom, heure (ms). */
	private record PendingName(int shipId, String name, long at) {
	}

	/** Délai (ms) au-delà duquel un choix de la liste resté sans réponse n'a plus de nom à donner (liaison comprise). */
	private static final long PENDING_NAME_MILLIS = 20_000L;
	private static @Nullable PendingName pendingName;
	private static @Nullable RemoteEnd lastEnd;
	private static long releaseSentAt = Long.MIN_VALUE;
	/**
	 * Maj pas encore vu lâché depuis qu'il a servi (vue fermée, main rendue), depuis la fin d'une vue ou depuis le début d'une vue où
	 * il était tenu : l'accroupi du corps reste masqué ({@link #masksShift}) et ses répétitions ne comptent pas
	 * ({@link #handleKeys}). Tombe à la fin du premier tick où la touche est lâchée ({@link #tickShift}).
	 */
	private static boolean shiftMasked;
	/**
	 * Maj lié par code de balayage (revue du lot 5, reste du lot 4) : son état physique ne se lit pas ; il est tenu pour enfoncé tant
	 * que la touche a été vue enfoncée (appui, répétitions du clavier) il y a moins de ce délai (ms), plus long que le délai de
	 * répétition des claviers (≈ 500 ms).
	 */
	private static final long SCANCODE_HOLD_MILLIS = 1250L;
	/** Dernière fois (ms) que Maj lié par code de balayage a été vu enfoncé, ou relâché par la fin de vue. */
	private static long shiftSeenDownAt = Long.MIN_VALUE;
	/** Débuts et fins reçus, demandes de fin envoyées (tests). */
	public static int starts;
	public static int ends;
	public static int releasesSent;

	private ClientRemoteView() {
	}

	// --- Gardes ------------------------------------------------------------------------------------------------

	/**
	 * Le joueur local regarde-t-il ailleurs que par son corps (session distante, vue de caméra du lot 6 ; caméra liée au lot 6B) ?
	 * Garde bon marché des mixins (deux booléens).
	 */
	public static boolean isViewing() {
		return session || cameraView;
	}

	/** {@link ClientCameraView} : la vue de caméra commence ({@code true}) ou finit. */
	static void setCameraViewing(boolean viewing) {
		cameraView = viewing;
	}

	/**
	 * Point d'où le joueur local regarde (revue du lot 4) : pendant une vue, l'œil de la vue déportée (dernière image calculée),
	 * sinon {@code body}. Pour les relevés qui suivent la vue : HUD de la Terre, projection la plus proche, distance des points GPS
	 * personnels, air des sons de propulseurs. Les effets du corps (cécité, citrouille…) restent les siens.
	 */
	public static Vec3 viewPoint(Vec3 body) {
		if (!isViewing()) {
			return body;
		}
		Vec3 eye = RemoteFrame.lastEye();
		return eye != null ? eye : body;
	}

	/** Images dont la main du corps a été masquée pendant une vue déportée (tests ; revue du lot 4, I-4). */
	public static int handsHidden;

	/** Le joueur local commande-t-il un drone à distance ? */
	public static boolean hasSession() {
		return session;
	}

	/** Identifiant d'entité du drone de la session, ou −1. */
	public static int droneId() {
		return session ? droneId : -1;
	}

	/** Commande à distance de la session (position locale du drone) ; {@link BlockPos#ZERO} hors session. */
	public static BlockPos remotePos() {
		return session ? remotePos : BlockPos.ZERO;
	}

	/** Drone de la session tel que le client le connaît, ou null : hors session, ou pas encore reçu (« Liaison… »). */
	public static @Nullable ShipEntity drone() {
		if (!session) {
			return null;
		}
		Minecraft minecraft = Minecraft.getInstance();
		return minecraft.level != null && minecraft.level.getEntity(droneId) instanceof ShipEntity ship && !ship.isRemoved() ? ship : null;
	}

	/** Le drone de la session n'est pas encore arrivé chez le client (chunks et entités en route) ? */
	public static boolean linking() {
		return session && drone() == null;
	}

	/** Portée (m) de l'antenne du drone qui couvre le corps, 0 si inconnue. */
	public static int range() {
		return session ? range : 0;
	}

	/** Distance (m) du corps à l'antenne du drone qui le couvre, mesurée par le serveur (revue du lot 4), 0 si inconnue. */
	public static float distance() {
		return session ? distance : 0.0F;
	}

	/** Nom du drone vu dans la liste, ou vide. */
	public static String nameHint() {
		return nameHint;
	}

	/** Facteur de zoom de la vue (1 : sans zoom ; vue de caméra : son zoom à la molette, lot 6) : la souris est divisée d'autant. */
	public static float zoom() {
		return ClientCameraView.zoom();
	}

	/** Raison de la dernière fin de session, ou null. */
	public static @Nullable RemoteEnd lastEnd() {
		return lastEnd;
	}

	// --- Réception ---------------------------------------------------------------------------------------------

	/** Paquet de la vue déportée (thread du client). */
	static void accept(RemoteViewPayload payload) {
		switch (payload.kind()) {
			case START -> {
				session = true;
				droneId = payload.shipId();
				// Nom choisi dans la liste, adopté seulement maintenant que le serveur a accepté (revue du lot 4).
				PendingName pending = pendingName;
				pendingName = null;
				nameHint = pending != null && (pending.shipId() < 0 || pending.shipId() == droneId)
					&& System.currentTimeMillis() - pending.at() <= PENDING_NAME_MILLIS ? pending.name() : "";
				remotePos = payload.remotePos();
				range = payload.range();
				distance = payload.distance();
				// Changement de drone (revue du lot 4) : la dernière image du drone précédent reste jusqu'à l'arrivée du nouveau, plutôt
				// que la vue du corps un instant ; une fin plus ancienne, ou d'une autre raison, l'a déjà oubliée.
				boolean switching = lastEnd == RemoteEnd.SWITCHED && System.currentTimeMillis() - switchedAt <= SWITCH_KEEP_MILLIS;
				lastEnd = null;
				releaseSentAt = Long.MIN_VALUE;
				starts++;
				Minecraft minecraft = Minecraft.getInstance();
				// Corps immobile (revue du lot 4, I-6) : ni entités ni fluides ne le poussent ; un élan d'avant la session (glace) est
				// annulé ici comme sur le serveur, qui renvoie aussi la vitesse.
				RemoteBodyGuard.setLocalViewing(true);
				if (minecraft.player != null && minecraft.player.getVehicle() == null) {
					Vec3 motion = minecraft.player.getDeltaMovement();
					minecraft.player.setDeltaMovement(0.0, motion.y, 0.0);
				}
				// Un appui de Maj d'avant la session (ou celui qui a fait lever le joueur) ne la termine pas.
				forgetShift(minecraft.options);
				if (!switching) {
					RemoteFrame.reset();
				}
				if (minecraft.gui.screen() instanceof RemoteControlListScreen) {
					minecraft.gui.setScreen(null);
				} else if (minecraft.gui.screen() instanceof AbstractContainerScreen<?> && minecraft.player != null) {
					// Inventaire ouvert (revue du lot 5, reste du lot 4) : fermé, le serveur n'y applique plus aucun clic.
					minecraft.player.closeContainer();
				}
			}
			case UPDATE -> {
				if (session && payload.shipId() == droneId) {
					range = payload.range();
					distance = payload.distance();
				}
			}
			case END -> {
				if (session) {
					ends++;
				}
				lastEnd = payload.reason();
				boolean viewing = session;
				boolean switched = viewing && payload.reason() == RemoteEnd.SWITCHED;
				switchedAt = switched ? System.currentTimeMillis() : Long.MIN_VALUE;
				clear(switched);
				if (viewing) {
					releaseShift(Minecraft.getInstance().options);
				}
			}
		}
	}

	/**
	 * Nom du drone {@code shipId} (−1 : liaison d'un drone hors zone) choisi dans la liste, à montrer tant qu'il n'est pas reçu ;
	 * adopté au début de session qui suit, seulement si le serveur accepte (revue du lot 4) : un refus ne renomme pas la session en
	 * cours.
	 */
	static void hintName(int shipId, String name) {
		pendingName = new PendingName(shipId, name, System.currentTimeMillis());
	}

	/** Refus du serveur ({@code message.spacecraft.remote.refused.*}, échec de liaison) : le nom en attente est oublié. */
	static void dropPendingName() {
		pendingName = null;
	}

	/** Oubli de la session (fin) ; {@link #forget} oublie aussi le masque de Maj. */
	static void clear() {
		clear(false);
	}

	/** Oubli de la session ; {@code keepFrame} : dernière image de la vue gardée (changement de drone, revue du lot 4). */
	private static void clear(boolean keepFrame) {
		session = false;
		droneId = -1;
		remotePos = BlockPos.ZERO;
		range = 0;
		distance = 0.0F;
		nameHint = "";
		releaseSentAt = Long.MIN_VALUE;
		RemoteBodyGuard.setLocalViewing(false);
		if (!keepFrame) {
			RemoteFrame.reset();
		}
	}

	/** Oubli complet (connexion, déconnexion, changement de niveau). */
	static void forget() {
		clear();
		shiftMasked = false;
		shiftSeenDownAt = Long.MIN_VALUE;
		switchedAt = Long.MIN_VALUE;
		pendingName = null;
	}

	// --- Touches -----------------------------------------------------------------------------------------------

	/**
	 * Début de {@code handleKeybinds} (mixin M10, aucun écran ouvert), pendant une vue : Maj (« s'accroupir ») est un front qui ferme
	 * la vue de caméra ({@code EXIT}, retour au poste ou au drone : lot 6), sinon rend la main ({@code RELEASE}). Le corps ne
	 * s'accroupit pas (entrée neutralisée) et ne descend pas de sa monture. Les répétitions du clavier d'un Maj qui a déjà servi ne
	 * sont pas de nouveaux appuis, y compris celle qui attend encore au tick où il est lâché (le masque ne tombe qu'en fin de tick) :
	 * il faut le lâcher, puis appuyer de nouveau, pour sortir d'un niveau de plus. Touche liée par code de balayage : son état ne se
	 * lit pas, la garde ne s'applique pas (un appui rapproché serait refusé sans fin).
	 */
	public static void handleKeys(Options options) {
		if (!isViewing()) {
			return;
		}
		boolean served = shiftMasked && KeyMappingHelper.getBoundKeyOf(options.keyShift).getType() != InputConstants.Type.SCANCODE;
		boolean pressed = false;
		while (options.keyShift.consumeClick()) {
			pressed = true;
		}
		if (pressed && !served) {
			if (cameraView) {
				ClientCameraView.exit();
			} else {
				release();
			}
			// Le corps ne doit pas lire ce Maj (ni ses répétitions) quand le END arrivera : touche relâchée, accroupi masqué.
			releaseShift(options);
		}
	}

	/**
	 * Relâche Maj (revue du lot 4, I-1) : clics en attente vidés, touche lâchée ; en mode « basculer », {@code setDown(false)} n'y
	 * fait rien et un appui inverse l'état : la bascule tenue est donc remise à zéro par un appui. Si la touche est encore tenue,
	 * l'accroupi du corps est ensuite masqué ({@link #masksShift}) jusqu'à son relâchement physique (les répétitions du clavier la
	 * reposeraient). Déjà lâchée (vue fermée par le serveur ou par « ] ») : rien à masquer, l'appui suivant compte.
	 */
	static void releaseShift(Options options) {
		KeyMapping shift = options.keyShift;
		drainShift(options);
		if (options.toggleCrouch().get()) {
			if (shift.isDown()) {
				shift.setDown(true);
			}
		} else {
			shift.setDown(false);
		}
		shiftSeenDownAt = System.currentTimeMillis();
		shiftMasked = physicallyDown(Minecraft.getInstance(), shift);
	}

	/**
	 * Début d'une vue (session, caméra) : les appuis de Maj d'avant sont oubliés. Vanilla ne lit que l'état de cette touche, jamais
	 * ses appuis : celui qui a fait descendre d'un siège, un accroupi, les répétitions d'un Maj tenu attendraient ici et fermeraient
	 * la vue à peine ouverte. Maj tenu à cet instant doit être lâché avant de servir (ses répétitions ne comptent pas non plus), sauf
	 * touche liée par code de balayage ({@link #handleKeys}).
	 */
	static void forgetShift(Options options) {
		drainShift(options);
		shiftMasked = physicallyDown(Minecraft.getInstance(), options.keyShift);
	}

	/**
	 * L'accroupi du corps est-il masqué ({@code KeyboardInputMixin}) ? Pendant une vue, toujours (voir {@link #isViewing}) ; après,
	 * tant que Maj, relâché par la fin de vue, n'a pas été vu lâché ({@link #tickShift}).
	 */
	public static boolean masksShift() {
		return shiftMasked;
	}

	/**
	 * Fin de chaque tick client (vue ou non, écran ouvert ou non, corps simulé ou non) : le masque de Maj tombe au premier tick où la
	 * touche est physiquement lâchée (liée par code de balayage : {@value #SCANCODE_HOLD_MILLIS} ms après le dernier appui ou la
	 * dernière répétition vus). En fin de tick, parce que ce tick a déjà lu la touche : les répétitions qui attendaient au moment du
	 * relâchement ne sont pas comptées ({@link #handleKeys}) et l'entrée du corps reste masquée. Tant que le masque tient, ces
	 * répétitions sont aussi vidées ici : sous un écran, {@link #handleKeys} ne passe pas, et la dernière attendrait la fermeture
	 * de l'écran pour compter (pas pour une touche liée par code de balayage, dont la garde ne s'applique pas).
	 *
	 * <p>Mode « basculer » : chaque répétition du clavier inverse l'état de la touche ({@code ToggleKeyMapping#setDown}) ; un Maj tenu
	 * peut donc la laisser enfoncée, et le corps assis descendrait de son siège. Quand le masque tombe, elle est remise à zéro. Sous
	 * un écran, le masque ne tombe pas : vanilla lève la bascule à l'ouverture et la repose à la fermeture
	 * ({@code KeyMapping#restoreToggleStatesOnScreenClosed}) ; elle est remise à zéro au tick qui suit.
	 */
	static void tickShift(Minecraft minecraft) {
		if (!shiftMasked) {
			return;
		}
		Options options = minecraft.options;
		KeyMapping shift = options.keyShift;
		if (KeyMappingHelper.getBoundKeyOf(shift).getType() != InputConstants.Type.SCANCODE) {
			drainShift(options);
		}
		if (physicallyDown(minecraft, shift)) {
			return;
		}
		if (options.toggleCrouch().get()) {
			if (minecraft.gui.screen() != null) {
				return;
			}
			if (shift.isDown()) {
				shift.setDown(true);
			}
		}
		shiftMasked = false;
	}

	/**
	 * Maj physiquement enfoncé (clavier ou souris) ; lié par code de balayage, que GLFW ne sait pas interroger : vu enfoncé (appui ou
	 * répétition, qui le reposent) il y a moins de {@value #SCANCODE_HOLD_MILLIS} ms.
	 */
	private static boolean physicallyDown(Minecraft minecraft, KeyMapping mapping) {
		InputConstants.Key key = KeyMappingHelper.getBoundKeyOf(mapping);
		return switch (key.getType()) {
			case KEYSYM -> key.getValue() != InputConstants.UNKNOWN.getValue() && InputConstants.isKeyDown(minecraft.getWindow(), key.getValue());
			case MOUSE -> GLFW.glfwGetMouseButton(minecraft.getWindow().handle(), key.getValue()) == GLFW.GLFW_PRESS;
			case SCANCODE -> {
				long now = System.currentTimeMillis();
				if (mapping.isDown()) {
					shiftSeenDownAt = now;
				}
				yield shiftSeenDownAt != Long.MIN_VALUE && now - shiftSeenDownAt < SCANCODE_HOLD_MILLIS;
			}
		};
	}

	/** Rend la main (paquet {@code RELEASE}), au plus une fois par seconde tant que le serveur n'a pas répondu. */
	public static void release() {
		long now = System.currentTimeMillis();
		if (!session || releaseSentAt != Long.MIN_VALUE && now - releaseSentAt < RELEASE_RETRY_MILLIS) {
			return;
		}
		if (ClientRemoteNetworking.release()) {
			releaseSentAt = now;
			releasesSent++;
		}
	}

	private static void drainShift(Options options) {
		while (options.keyShift.consumeClick()) {
			// Appui d'avant la vue, ou déjà servi.
		}
	}
}
