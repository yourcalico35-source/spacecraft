package com.spacecraft.remote.autopilot;

import com.spacecraft.combat.WeaponRules;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.GridOwners;
import com.spacecraft.remote.RemoteSettings;
import com.spacecraft.remote.camera.TargetLock;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.control.ShipControlState;
import com.spacecraft.ship.dock.ShipDockState;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Pilote automatique d'un vaisseau (REMOTE_CONTROL_DESIGN, lot 5), côté serveur. Ses réglages et son état sont dans la commande à
 * distance qui l'engage ({@link RemoteControlBlockEntity#autopilot}, sauvegardés) ; le vaisseau ne garde que la commande engagée
 * ({@link ShipControlState#autopilotPos}, une seule : en engager une autre coupe la première). Chaque tick :
 * <ol>
 *   <li>la commande engagée se signale au vaisseau à son tick de grille (après un chargement), une autre se coupe
 *       ({@link AutopilotStop#REPLACED}) ;</li>
 *   <li>{@link #preTick}, après les entrées du pilote : coupures ({@link #cutReason}), arrivée au point courant (à
 *       {@value AutopilotMath#ARRIVAL_RADIUS} m au plus et sous {@value AutopilotMath#ARRIVAL_SPEED} m/s : point suivant, ou fin du
 *       parcours, amortisseurs allumés), puis but du tick ;</li>
 *   <li>la physique applique le but ({@code AutopilotFlight}, dans la préparation du contrôleur de vol).</li>
 * </ol>
 * Mode cible (lot 7, {@link AutopilotMode#TARGET}) : le but est la cible verrouillée de la commande ({@link #aimAtTarget}), en éperon,
 * sans vol à plat, sans arrivée ; refus et coupures propres dans {@link AutopilotTarget}. En éperon, la poussée insuffisante ne coupe
 * jamais : un drone sans propulseur vers l'avant (ou trop faible pour avancer) reste tourné face à sa cible, sur place ou à la dérive,
 * tant que le verrou vit (60 s sans nouveau balayage), puis se coupe à son expiration (revue du lot 7). Seule l'attaque engage le mode
 * cible ; toute coupure rend le mode de parcours ({@link AutopilotData#routeMode}, revue du lot 7, I-a). L'engagement et ses refus
 * acceptent un auteur qui n'est pas un joueur ({@link #refusal(ShipEntity, RemoteControlBlockEntity, AutopilotData, Agent)}). Thread
 * du serveur.
 */
public final class AutopilotController {
	/** Ticks sans énergie tolérés avant la coupure {@link AutopilotStop#UNPOWERED} (bilan électrique d'un drone qui vient de charger). */
	public static final int UNPOWERED_GRACE_TICKS = 10;

	/** Refus d'un engagement, avec son message ({@link #messageKey}). */
	public enum Refusal {
		NO_SHIP,
		/** Commande à distance désactivée sur le serveur ({@code remote.enabled = 0}). */
		DISABLED,
		NO_WAYPOINTS,
		WRONG_DIMENSION,
		CONTROL_OFF,
		CONTROL_BROKEN,
		UNPOWERED,
		DOCKED,
		TRANSIT,
		CAP,
		/** Mode cible (lot 7) : la commande n'a aucune cible verrouillée. */
		NO_TARGET,
		/** Mode cible : le verrou a expiré. */
		TARGET_EXPIRED,
		/** Mode cible : le vaisseau verrouillé a disparu. */
		TARGET_LOST,
		/** Mode cible : la cible est dans un autre niveau. */
		TARGET_OTHER_LEVEL,
		/** Mode cible : la cible est à plus de 2 km. */
		TARGET_TOO_FAR,
		/** Mode cible : le vaisseau verrouillé est hors des chunks chargés (on ne peut pas le juger). */
		TARGET_PENDING,
		/** Mode cible : grille du même équipage, tir ami désactivé sur le serveur. */
		TARGET_FRIENDLY,
		/** Mode cible : la cible fait partie de la construction du drone. */
		TARGET_SELF,
		/** Mode cible : les armes sont désactivées sur le serveur (audit de la 0.3.0, fiche 80 : l'éperon en est une). */
		WEAPONS_OFF,
		/**
		 * Un autre que l'auteur commande le drone (joueur assis aux commandes ou pilote distant) : seul lui engage (revue finale, IMP-2 :
		 * jugé à l'exécution, plus au moment de {@code act}).
		 */
		COMMANDED;

		/** Message du refus (argument : plafond pour {@link #CAP}). */
		public String messageKey() {
			return "message.spacecraft.autopilot.refused." + name().toLowerCase(Locale.ROOT);
		}
	}

	/** Nanosecondes passées dans le pilote automatique depuis la dernière remise à zéro (mesure des tests, toujours comptée). */
	private static long spentNanos;
	/** Appels de {@link #preTick} avec un pilote automatique engagé depuis la dernière remise à zéro (mesure des tests). */
	private static long ticked;

	private AutopilotController() {
	}

	/**
	 * Pré-tick du vaisseau (après la consommation de l'entrée du pilote) : rien sans pilote automatique engagé ; sinon coupures,
	 * arrivée et but du tick ({@link ShipControlState#setAutopilotGoal}).
	 */
	public static void preTick(ShipEntity ship, long gameTime) {
		ShipControlState control = ship.control();
		BlockPos pos = control.autopilotPos();
		if (pos == null) {
			return;
		}
		long start = System.nanoTime();
		try {
			RemoteControlBlockEntity remote = controlOf(ship, pos);
			if (remote == null || !remote.autopilot().engaged()) {
				// Commande partie (scission, fusion) ou relue coupée : coupure automatique, amortisseurs allumés (revue du lot 5, I-5).
				control.releaseAutopilot();
				control.setDampeners(true);
				return;
			}
			ticked++;
			AutopilotStop stop = cutReason(ship, control, remote, gameTime);
			if (stop != null) {
				remote.stopAutopilot(stop);
				return;
			}
			AutopilotData data = remote.autopilot();
			Vector3d reference = ship.getTransform().localToWorld(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5, new Vector3d());
			if (data.mode() == AutopilotMode.TARGET) {
				aimAtTarget(ship, control, remote, data, reference, gameTime);
				return;
			}
			// Parcours de points : ni éperon ni interception, vol à plat en gravité.
			control.setAutopilotFlight(false, true);
			control.setAutopilotTarget(0.0, 0.0, 0.0);
			Waypoint point = data.current();
			// Mode cible (lot 7) : ni arrivée ni fin de parcours, le but suit la cible (revue du lot 5, M-7).
			if (point != null && data.mode() != AutopilotMode.TARGET && arrived(reference, point, ship)) {
				AutopilotPlan next = data.plan().next();
				if (next == null) {
					remote.stopAutopilot(AutopilotStop.ARRIVED);
					return;
				}
				// Patrouille d'un seul point : le drone y reste, rien ne change (revue du lot 5, M-2 : ni sauvegarde ni écriture par tick).
				if (next.index() != data.index() || next.direction() != data.direction()) {
					remote.advanceAutopilot(next);
					data = remote.autopilot();
					point = data.current();
				}
			}
			if (point == null) {
				remote.stopAutopilot(AutopilotStop.NO_WAYPOINTS);
				return;
			}
			if (!point.dimension().equals(ship.level().dimension())) {
				remote.stopAutopilot(AutopilotStop.WRONG_DIMENSION);
				return;
			}
			control.setAutopilotGoal(point.position().x, point.position().y, point.position().z, reference.x, reference.y, reference.z,
				data.speed(), gameTime);
		} finally {
			spentNanos += System.nanoTime() - start;
		}
	}

	/**
	 * Mode cible (lot 7) : but du tick sur la cible verrouillée de la commande, éperon sans vol à plat. Vaisseau : son centre de masse
	 * (monde) et sa vitesse, le vol vise le point d'interception ; point fixe : ce point. Vaisseau en attente (chunks non chargés) :
	 * sa dernière position connue, immobile. Cible qui ne vaut plus (expirée, disparue, autre niveau, à plus de 2 km) ou interdite
	 * (construction du drone ; même équipage sans tir ami, jugé à chaque nouvelle cible) : coupure annoncée, amortisseurs allumés.
	 */
	private static void aimAtTarget(ShipEntity ship, ShipControlState control, RemoteControlBlockEntity remote, AutopilotData data,
			Vector3d reference, long gameTime) {
		if (!(ship.level() instanceof ServerLevel level)) {
			return;
		}
		TargetLock.Status status = remote.checkTarget(level, gameTime);
		TargetLock lock = remote.rawTargetLock();
		if (status == null || lock == null || !status.kept()) {
			remote.stopAutopilot(AutopilotTarget.stopFor(remote.lastTargetLoss()));
			return;
		}
		double x;
		double y;
		double z;
		double vx = 0.0;
		double vy = 0.0;
		double vz = 0.0;
		ShipEntity target = status.valid() ? lock.resolveShip(level) : null;
		if (status.valid() && !remote.vetted(lock, gameTime)) {
			// Nouvelle cible, ou jugement de plus de TARGET_CHECK_TICKS ticks (revue du lot 7) : cible devenue alliée, tir ami coupé.
			AutopilotStop verdict = AutopilotTarget.vet(level, ship, remote, lock, data.engagedBy().orElse(null));
			if (verdict != null) {
				remote.stopAutopilot(verdict);
				return;
			}
			remote.markVetted(lock, gameTime);
		}
		if (target != null) {
			Vector3dc at = target.getTransform().position();
			Vector3dc velocity = target.getVelocity();
			x = at.x();
			y = at.y();
			z = at.z();
			vx = velocity.x();
			vy = velocity.y();
			vz = velocity.z();
		} else {
			x = lock.point().x;
			y = lock.point().y;
			z = lock.point().z;
		}
		control.setAutopilotGoal(x, y, z, reference.x, reference.y, reference.z, data.speed(), gameTime);
		control.setAutopilotFlight(true, false);
		control.setAutopilotTarget(vx, vy, vz);
	}

	private static boolean arrived(Vector3d reference, Waypoint point, ShipEntity ship) {
		double dx = point.position().x - reference.x;
		double dy = point.position().y - reference.y;
		double dz = point.position().z - reference.z;
		return dx * dx + dy * dy + dz * dz <= AutopilotMath.ARRIVAL_RADIUS * AutopilotMath.ARRIVAL_RADIUS
			&& ship.getVelocity().lengthSquared() <= AutopilotMath.ARRIVAL_SPEED * AutopilotMath.ARRIVAL_SPEED;
	}

	/**
	 * Raison de couper le pilote automatique engagé, ou null : commande à distance désactivée sur le serveur, attaque alors que les armes
	 * viennent d'y être coupées ({@link #weaponsOff}), entrée de mouvement du commandant reçue depuis l'engagement, amortisseurs
	 * basculés, transit orbital (croisière), amarré ({@link #docked}), commande éteinte, endommagée ou ne recevant plus rien depuis
	 * {@value #UNPOWERED_GRACE_TICKS} ticks, poussée insuffisante depuis {@value AutopilotMath#STARVED_TICKS} ticks (jamais en éperon,
	 * lot 7).
	 */
	static @Nullable AutopilotStop cutReason(ShipEntity ship, ShipControlState control, RemoteControlBlockEntity remote, long gameTime) {
		if (!RemoteSettings.enabled()) {
			return AutopilotStop.DISABLED;
		}
		if (remote.attacking() && weaponsOff(ship)) {
			return AutopilotStop.WEAPONS_OFF;
		}
		if (control.freshInputSince(control.autopilotSince(), gameTime)) {
			return AutopilotStop.PILOT_INPUT;
		}
		if (control.dampeners() != control.autopilotDampeners()) {
			return AutopilotStop.DAMPENERS;
		}
		if (control.isCoasting(gameTime)) {
			return AutopilotStop.TRANSIT;
		}
		if (docked(ship)) {
			return AutopilotStop.DOCKED;
		}
		if (!remote.isFunctional()) {
			return AutopilotStop.CONTROL_BROKEN;
		}
		if (!remote.isEnabled()) {
			return AutopilotStop.CONTROL_OFF;
		}
		if (remote.unpoweredTicks(gameTime) > UNPOWERED_GRACE_TICKS) {
			return AutopilotStop.UNPOWERED;
		}
		if (control.autopilotStarvedTicks() >= AutopilotMath.STARVED_TICKS) {
			return AutopilotStop.INSUFFICIENT_THRUST;
		}
		return null;
	}

	/**
	 * Les armes sont-elles coupées pour protéger les autres joueurs ({@link WeaponRules#sparesOthers}, la même règle que les chocs) ?
	 * « Attaquer », qui éperonne, est alors refusé et une attaque en cours s'arrête ; le vol vers des points, le retour et l'arrêt restent
	 * permis. En solo, armes coupées ou non, les chocs font leurs dégâts : « Attaquer » y reste permis.
	 */
	private static boolean weaponsOff(ShipEntity ship) {
		return ship.level() instanceof ServerLevel level && WeaponRules.sparesOthers(level);
	}

	/**
	 * Amarré pour le pilote automatique (revue du lot 5, I-6) : figé (groupe statique, relié à une station ; ou retenu jusqu'à la
	 * reformation de son groupe) ou membre passif d'un groupe dynamique. Il ne s'engage pas, se coupe, ne garde pas ses chunks et ne
	 * reste pas éveillé pour lui. Le membre de commande d'un groupe dynamique ({@code PhysicsMode.FOLLOW} ou repère du groupe) n'est
	 * pas amarré au sens de cette règle (décision de la revue du lot 6, M-8) : ses commandes de vol valent
	 * ({@code ShipDockState#isFlightControlActive}), il vole sous pilote automatique et emporte le groupe.
	 */
	public static boolean docked(ShipEntity ship) {
		return ship.dock().physicsMode(ship) == ShipDockState.PhysicsMode.FROZEN || ship.dock().isPassiveMember(ship);
	}

	/**
	 * Raison de ne pas reprendre le pilote automatique {@code data} de {@code remote} à bord de {@code ship}, quand la commande le
	 * reprend (vaisseau chargé, commande arrivée dans un autre vaisseau ; revue du lot 5, I-3 et I-4), ou null : commande à distance
	 * désactivée sur le serveur, engagé sur un autre vaisseau (données copiées, commande partie avec un morceau ou fusionnée), plus
	 * de point, point dans une autre dimension, attaque armes coupées, transit, amarré, plafond par propriétaire atteint ({@code key} :
	 * clé du plafond, null : sans plafond). Les points hors du niveau ont déjà été retirés par la commande.
	 */
	public static @Nullable AutopilotStop resumeStop(ShipEntity ship, AutopilotData data, @Nullable UUID key) {
		if (!RemoteSettings.enabled()) {
			return AutopilotStop.DISABLED;
		}
		if (data.ship().isEmpty() || !data.ship().get().equals(ship.getUUID())) {
			return AutopilotStop.OTHER_SHIP;
		}
		// Mode cible (lot 7) : pas de point ; la cible est relue par la commande, qui a son verrou.
		if (data.mode() != AutopilotMode.TARGET) {
			Waypoint point = data.current();
			if (point == null) {
				return AutopilotStop.NO_WAYPOINTS;
			}
			if (!point.dimension().equals(ship.level().dimension())) {
				return AutopilotStop.WRONG_DIMENSION;
			}
		} else if (weaponsOff(ship)) {
			return AutopilotStop.WEAPONS_OFF;
		}
		if (ship.control().isCoasting(ship.level().getGameTime())) {
			return AutopilotStop.TRANSIT;
		}
		if (docked(ship)) {
			return AutopilotStop.DOCKED;
		}
		if (key != null && engagedFor(ship.level().getServer(), key, ship) >= RemoteSettings.MAX_AUTOPILOTS_PER_OWNER.get()) {
			return AutopilotStop.CAP;
		}
		return null;
	}

	// --- API stable (mod serveur Hangard) ------------------------------------------------------------

	/**
	 * API stable (Hangard, comme {@code RemoteSessions#isControlled}, hors de {@code com.spacecraft.api} ; signature gardée) : le
	 * vaisseau a-t-il un pilote automatique engagé ? Vrai aussi pour un vaisseau tout juste chargé dont une commande l'est encore dans
	 * ses données, engagée sur ce vaisseau, avant qu'elle l'ait repris ; faux pour des données copiées d'un autre vaisseau (elles ne
	 * repartent pas). Un vaisseau engagé ne doit pas être rangé sans {@link #disengage}. Thread du serveur.
	 */
	public static boolean isEngaged(ShipEntity ship) {
		if (ship.control().autopilotEngaged()) {
			return true;
		}
		ShipBlockEntityHost host = ship.isRemoved() ? null : ship.blockEntityHost();
		if (host == null) {
			return false;
		}
		for (SEBlockEntity blockEntity : host.blockEntities()) {
			if (blockEntity instanceof RemoteControlBlockEntity remote && remote.autopilot().engaged()
					&& remote.autopilot().ship().filter(ship.getUUID()::equals).isPresent()) {
				return true;
			}
		}
		return false;
	}

	/**
	 * API stable (Hangard, signature gardée) : coupe tout pilote automatique du vaisseau ({@link AutopilotStop#EXTERNAL}, annoncé à qui
	 * l'a engagé, amortisseurs allumés), à appeler avant de ranger le vaisseau : relu plus tard, il ne repartirait pas tout seul.
	 * Vrai si un pilote automatique était engagé. Thread du serveur.
	 */
	public static boolean disengage(ShipEntity ship) {
		boolean any = false;
		ShipBlockEntityHost host = ship.isRemoved() ? null : ship.blockEntityHost();
		if (host != null) {
			for (SEBlockEntity blockEntity : List.copyOf(host.blockEntities())) {
				if (blockEntity instanceof RemoteControlBlockEntity remote && remote.autopilot().engaged()) {
					remote.stopAutopilot(AutopilotStop.EXTERNAL);
					any = true;
				}
			}
		}
		if (ship.control().autopilotEngaged()) {
			ship.control().releaseAutopilot();
			ship.control().setDampeners(true);
			any = true;
		}
		return any;
	}

	/** Commande à distance du vaisseau à {@code pos}, ou null. */
	public static @Nullable RemoteControlBlockEntity controlOf(ShipEntity ship, BlockPos pos) {
		ShipBlockEntityHost host = ship.blockEntityHost();
		return host != null && host.get(pos) instanceof RemoteControlBlockEntity remote && !remote.isRemoved() ? remote : null;
	}

	/**
	 * Refus d'engager le pilote automatique de {@code remote}, à bord de {@code ship} (null : grille statique), pour {@code player}
	 * (clé du plafond d'un drone sans propriétaire), ou null : engagement permis.
	 */
	public static @Nullable Refusal refusal(@Nullable ShipEntity ship, RemoteControlBlockEntity remote, AutopilotData data, UUID player) {
		return refusalFor(ship, remote, data, player);
	}

	/**
	 * Comme {@link #refusal(ShipEntity, RemoteControlBlockEntity, AutopilotData, UUID)} pour un auteur quelconque (crochet du lot 8 :
	 * générateur de signaux, bloc automatique) : un joueur, ou un bloc qui agit pour le propriétaire de sa grille ({@link #engager}).
	 */
	public static @Nullable Refusal refusal(@Nullable ShipEntity ship, RemoteControlBlockEntity remote, AutopilotData data, Agent agent) {
		if (RemoteSettings.enabled() && ship != null && commandedByOther(ship, agent)) {
			return Refusal.COMMANDED;
		}
		return refusalFor(ship, remote, data, engager(agent));
	}

	/**
	 * Un autre que {@code agent} commande-t-il {@code ship} (joueur assis aux commandes ou pilote distant) ? Le commandant lui-même peut
	 * engager (barre d'outils de son poste ou de sa session) ; ni un programme, ni une minuterie, ni un autre joueur.
	 */
	public static boolean commandedByOther(ShipEntity ship, Agent agent) {
		return ship.seats().hasCommander() && !(agent instanceof Agent.PlayerAgent player && player.player().getId() == ship.seats().commanderId());
	}

	/** Joueur pour qui {@code agent} engage : le joueur lui-même, ou le propriétaire de la grille du bloc (null : aucun). */
	public static @Nullable UUID engager(Agent agent) {
		return switch (agent) {
			case Agent.PlayerAgent playerAgent -> playerAgent.player().getUUID();
			case Agent.BlockAgent blockAgent -> {
				GridContext context = blockAgent.source().gridContext();
				yield context == null ? null : GridOwners.ownerOf(context, blockAgent.source());
			}
		};
	}

	private static @Nullable Refusal refusalFor(@Nullable ShipEntity ship, RemoteControlBlockEntity remote, AutopilotData data,
			@Nullable UUID player) {
		if (!RemoteSettings.enabled()) {
			return Refusal.DISABLED;
		}
		if (ship == null) {
			return Refusal.NO_SHIP;
		}
		if (data.mode() == AutopilotMode.TARGET) {
			if (weaponsOff(ship)) {
				return Refusal.WEAPONS_OFF;
			}
			Refusal target = targetRefusal(ship, remote, player);
			if (target != null) {
				return target;
			}
		} else {
			Waypoint point = data.current();
			if (point == null) {
				return Refusal.NO_WAYPOINTS;
			}
			if (!point.dimension().equals(ship.level().dimension())) {
				return Refusal.WRONG_DIMENSION;
			}
		}
		if (!remote.isFunctional()) {
			return Refusal.CONTROL_BROKEN;
		}
		if (!remote.isEnabled()) {
			return Refusal.CONTROL_OFF;
		}
		if (!remote.isPowered()) {
			return Refusal.UNPOWERED;
		}
		long gameTime = ship.level().getGameTime();
		if (ship.control().isCoasting(gameTime)) {
			return Refusal.TRANSIT;
		}
		if (docked(ship)) {
			return Refusal.DOCKED;
		}
		UUID key = capKey(ship, player);
		if (engagedFor(ship.level().getServer(), key, ship) >= RemoteSettings.MAX_AUTOPILOTS_PER_OWNER.get()) {
			return Refusal.CAP;
		}
		return null;
	}

	/**
	 * Refus propre au mode cible (lot 7), ou null : aucune cible verrouillée (ou la dernière a expiré, a disparu, est partie dans un
	 * autre niveau ou à plus de 2 km : le refus le dit), vaisseau hors des chunks chargés, cible dans la construction du drone, grille
	 * du même équipage sans tir ami ({@link AutopilotTarget#vet}, pour {@code engager} : joueur, ou propriétaire du bloc qui engage).
	 */
	private static @Nullable Refusal targetRefusal(ShipEntity ship, RemoteControlBlockEntity remote, @Nullable UUID engager) {
		if (!(ship.level() instanceof ServerLevel level)) {
			return Refusal.NO_TARGET;
		}
		TargetLock.Status status = remote.checkTarget(level, level.getGameTime());
		TargetLock lock = remote.rawTargetLock();
		if (status == null || lock == null) {
			return AutopilotTarget.refusalFor(remote.lastTargetLoss());
		}
		Refusal refusal = AutopilotTarget.refusalFor(status);
		if (refusal != null) {
			return refusal;
		}
		// Verdict d'une station gardé pour le tick du serveur (revue finale, IMP-1) : la station n'est pas relue.
		AutopilotStop verdict = AutopilotTarget.vet(level, ship, remote, lock, engager);
		return verdict == null ? null : AutopilotTarget.refusalFor(verdict);
	}

	/**
	 * Clé du plafond pour un engagement par {@code player} (null : aucun joueur) : le propriétaire du vaisseau, sinon le joueur qui
	 * engage ; ni l'un ni l'autre (drone sans propriétaire engagé par un bloc sans propriétaire) : un seau « sans propriétaire » commun
	 * à tout le niveau du drone, sous le même plafond (revue du lot 8).
	 */
	public static UUID capKey(ShipEntity ship, @Nullable UUID player) {
		if (ship.owner() != null) {
			return ship.owner();
		}
		return player != null ? player : unownedKey(ship.level());
	}

	/**
	 * Seau du plafond des drones sans propriétaire du niveau {@code level} : identifiant fixe tiré du nom du niveau (version 3, espace de
	 * noms propre au mod), jamais celui d'un joueur (en ligne : version 4 ; hors ligne : « OfflinePlayer: » + nom).
	 */
	public static UUID unownedKey(Level level) {
		return UUID.nameUUIDFromBytes(("spacecraft:autopilot-unowned:" + level.dimension().identifier()).getBytes(StandardCharsets.UTF_8));
	}

	/** Pilotes automatiques engagés pour la clé {@code key} sur les vaisseaux chargés du serveur, {@code except} non compté. */
	public static int engagedFor(@Nullable MinecraftServer server, UUID key, @Nullable ShipEntity except) {
		if (server == null) {
			return 0;
		}
		int count = 0;
		for (ServerLevel level : server.getAllLevels()) {
			for (ShipEntity ship : ShipManager.get(level).ships()) {
				if (ship != except && !ship.isRemoved() && key.equals(ship.control().autopilotKey())) {
					count++;
				}
			}
		}
		return count;
	}

	/** Message d'un refus d'engagement (argument du plafond pour {@link Refusal#CAP}). */
	public static Component message(Refusal refusal) {
		return refusal == Refusal.CAP ? Component.translatable(refusal.messageKey(), RemoteSettings.MAX_AUTOPILOTS_PER_OWNER.get())
			: Component.translatable(refusal.messageKey());
	}

	// --- Mesures des tests -----------------------------------------------------------------------------

	/** Nanosecondes passées dans le pré-tick du pilote automatique et sa physique depuis {@link #resetCost} (tests). */
	public static long spentNanos() {
		return spentNanos;
	}

	/** Pré-ticks de vaisseaux sous pilote automatique depuis {@link #resetCost} (tests). */
	public static long ticked() {
		return ticked;
	}

	/** Ajoute une durée mesurée hors de ce fichier (vol du pilote automatique, tickets) au compteur des tests. */
	public static void addSpent(long nanos) {
		spentNanos += nanos;
	}

	public static void resetCost() {
		spentNanos = 0L;
		ticked = 0L;
	}
}
