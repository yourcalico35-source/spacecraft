package com.spacecraft.remote.autopilot;

import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionCall;
import com.spacecraft.logic.ActionDef;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.ArgType;
import com.spacecraft.logic.BlockActions;
import com.spacecraft.logic.PropertyDef;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.network.RemoteServerHandlers;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.remote.RemoteMessages;
import com.spacecraft.remote.RemotePreload;
import com.spacecraft.remote.RemoteRules;
import com.spacecraft.remote.RemoteSessions;
import com.spacecraft.remote.RemoteSettings;
import com.spacecraft.remote.camera.TargetLock;
import com.spacecraft.ship.ShipEntity;
import java.util.List;
import java.util.function.BiPredicate;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Actions et propriétés de la commande à distance (REMOTE_CONTROL_DESIGN, lots 7 et 8), pour la barre d'outils d'un poste ou d'une
 * session, le terminal, les automatismes (minuterie, capteur, panneau de boutons, contrôleur d'événements) et le GS. L'auteur peut être
 * un joueur (refus annoncés dans le chat) ou un bloc automatique qui agit pour le propriétaire de sa grille (refus tus, l'action rend
 * faux). Plus les communes ({@code onoff}, {@code on}, {@code off}).
 *
 * <p>Actions : {@code autopilot_on}, {@code autopilot_off}, {@code autopilot_toggle} ; {@code mode_one_way}, {@code mode_round_trip},
 * {@code mode_patrol} ; {@code speed_limit} (1 à 100 m/s, borné à la vitesse maximale du serveur) ; {@code waypoint_add} (texte :
 * « x y z », « x,y,z » ou « GPS:nom:x:y:z: », Y global dans l'espace), {@code waypoints_clear} ; {@code goto} (texte : la liste devient
 * ce seul point, aller simple, pilote engagé) ; {@code attack} (mode cible sur la cible verrouillée) ; {@code target_clear} ;
 * {@code take_control}, réservée aux joueurs (un programme ne prend jamais la main d'un drone).
 *
 * <p>Refus du moment ({@link #refuses}, {@link #refusesPoint}, {@code ActionGate}), revue finale, IMP-2 : il ne juge rien que le
 * lancement lui-même puisse changer (les actions partent dans l'ordre à la fin du lancement). Seuls sont refusés tout de suite un point
 * tapé illisible ou hors du niveau du drone ({@code waypoint_add}, {@code goto}) et, règle du serveur comme pour les armes, les actions
 * qui engagent quand la commande à distance est désactivée sur le serveur. Tout le reste se juge à l'exécution
 * ({@link AutopilotController#refusal}) : un autre que l'auteur commande le drone (joueur assis aux commandes ou pilote distant ; le
 * commandant lui-même peut engager, par la barre d'outils de sa session), plafond de pilotes automatiques, énergie, cible
 * ({@code attack} : aucune cible valable, construction du drone, grille du même équipage sans tir ami, {@link AutopilotTarget#vet}),
 * liste pleine ({@code waypoint_add} : un point de trop n'est pas ajouté), drone qui attaque déjà ({@code attack} sans effet). Un
 * programme peut donc vider la liste puis ajouter des points, ou oublier la cible, verrouiller une autre et attaquer, dans un même
 * lancement.
 *
 * <p>Propriétés : lecture sans effet de bord (aucun verrou oublié, {@link RemoteControlBlockEntity#peekTarget}) ; positions dans le
 * monde, Y global dans l'espace (comme on tape un point) ; jamais le nom d'une cible.
 */
public final class AutopilotActions {
	/** Actions qui engagent le pilote automatique (refus du moment, {@link #refuses}). */
	public static final String AUTOPILOT_ON = "autopilot_on";
	public static final String AUTOPILOT_TOGGLE = "autopilot_toggle";
	public static final String GOTO = "goto";
	public static final String ATTACK = "attack";
	/** Ajout d'un point tapé (refus du moment sur son point, {@link #refusesPoint}). */
	public static final String WAYPOINT_ADD = "waypoint_add";
	/** Prise en main, réservée aux joueurs. */
	public static final String TAKE_CONTROL = "take_control";

	private AutopilotActions() {
	}

	/** Enregistrement ; à appeler une fois à l'initialisation du mod (après les registres et le socle des actions). */
	public static void register() {
		BlockActions.register(ModBlockEntities.REMOTE_CONTROL, List.of(
			action(AUTOPILOT_ON, ArgType.NONE, (remote, call) -> remote.autopilotOn(call.agent())),
			action("autopilot_off", ArgType.NONE, (remote, call) -> remote.autopilotOff()),
			action(AUTOPILOT_TOGGLE, ArgType.NONE, (remote, call) -> remote.autopilot().engaged() ? remote.autopilotOff()
				: remote.autopilotOn(call.agent())),
			action("mode_one_way", ArgType.NONE, (remote, call) -> remote.selectMode(AutopilotMode.ONE_WAY)),
			action("mode_round_trip", ArgType.NONE, (remote, call) -> remote.selectMode(AutopilotMode.ROUND_TRIP)),
			action("mode_patrol", ArgType.NONE, (remote, call) -> remote.selectMode(AutopilotMode.PATROL)),
			action("speed_limit", ArgType.number(AutopilotData.MIN_SPEED, 100.0),
				(remote, call) -> call.arg() instanceof ActionArg.Num num && remote.setSpeedLimit(num.value())),
			action(WAYPOINT_ADD, ArgType.TEXT,
				(remote, call) -> call.arg() instanceof ActionArg.Text text && remote.addWaypoint(call.agent(), text.value())),
			action("waypoints_clear", ArgType.NONE, (remote, call) -> remote.clearWaypoints()),
			action(GOTO, ArgType.TEXT, (remote, call) -> call.arg() instanceof ActionArg.Text text && remote.goTo(call.agent(), text.value())),
			action(ATTACK, ArgType.NONE, (remote, call) -> remote.attack(call.agent())),
			action("target_clear", ArgType.NONE, (remote, call) -> remote.clearTarget()),
			action(TAKE_CONTROL, ArgType.NONE, (remote, call) -> call.agent() instanceof Agent.PlayerAgent player
				&& takeControl(player, remote))));
		BlockActions.markPlayerOnly(ModBlockEntities.REMOTE_CONTROL, TAKE_CONTROL);

		PropertyRegistry.register(ModBlockEntities.REMOTE_CONTROL, List.of(
			bool("autopilot", remote -> remote.autopilot().engaged()),
			number("mode", remote -> remote.autopilot().mode().ordinal()),
			number("speed_limit", remote -> remote.autopilot().speed()),
			number("waypoints", remote -> remote.autopilot().points().size()),
			number("waypoint", remote -> remote.autopilot().points().isEmpty() ? 0 : remote.autopilot().index() + 1),
			number("waypoint_distance", RemoteControlBlockEntity::waypointDistance),
			bool("arrived", remote -> !remote.autopilot().engaged()
				&& remote.autopilot().stop().map(stop -> stop == AutopilotStop.ARRIVED).orElse(false)),
			bool("has_target", remote -> remote.peekTarget() == TargetLock.Status.VALID),
			number("target_distance", remote -> {
				Vec3 target = targetPosition(remote);
				Vec3 center = remote.worldCenter();
				return target == null || center == null ? -1.0 : target.distanceTo(center);
			}),
			number("target_speed", remote -> {
				ShipEntity ship = targetShip(remote);
				return ship == null ? 0.0 : ship.getVelocity().length();
			}),
			number("target_x", remote -> {
				Vec3 target = targetPosition(remote);
				return target == null ? Double.NaN : target.x;
			}),
			number("target_y", remote -> {
				Vec3 target = targetPosition(remote);
				return target == null || remote.getLevel() == null ? Double.NaN : RemoteControlBlockEntity.typedY(remote.getLevel(), target.y);
			}),
			number("target_z", remote -> {
				Vec3 target = targetPosition(remote);
				return target == null ? Double.NaN : target.z;
			}),
			bool("controlled", RemoteControlBlockEntity::controlled),
			number("x", remote -> {
				Vec3 center = remote.worldCenter();
				return center == null ? Double.NaN : center.x;
			}),
			number("y", remote -> {
				Vec3 center = remote.worldCenter();
				return center == null || remote.getLevel() == null ? Double.NaN : RemoteControlBlockEntity.typedY(remote.getLevel(), center.y);
			}),
			number("z", remote -> {
				Vec3 center = remote.worldCenter();
				return center == null ? Double.NaN : center.z;
			})));
	}

	private static ActionDef action(String id, ArgType arg, BiPredicate<RemoteControlBlockEntity, ActionCall> exec) {
		return ActionDef.of(id, arg, call -> call.block() instanceof RemoteControlBlockEntity remote && exec.test(remote, call));
	}

	private static PropertyDef number(String id, ToDoubleFunction<RemoteControlBlockEntity> read) {
		return PropertyDef.number(id, be -> be instanceof RemoteControlBlockEntity remote ? read.applyAsDouble(remote) : Double.NaN);
	}

	private static PropertyDef bool(String id, Predicate<RemoteControlBlockEntity> read) {
		return PropertyDef.bool(id, be -> be instanceof RemoteControlBlockEntity remote && read.test(remote));
	}

	/** Position de la cible verrouillée qui vaut (centre du vaisseau suivi, ou point fixe), ou null. Sans effet de bord. */
	private static @Nullable Vec3 targetPosition(RemoteControlBlockEntity remote) {
		TargetLock lock = remote.rawTargetLock();
		if (lock == null || remote.peekTarget() != TargetLock.Status.VALID || !(remote.getLevel() instanceof ServerLevel level)) {
			return null;
		}
		return lock.position(lock.resolveShip(level));
	}

	/** Vaisseau suivi par la cible verrouillée qui vaut, ou null (point fixe, aucune). Sans effet de bord. */
	private static @Nullable ShipEntity targetShip(RemoteControlBlockEntity remote) {
		TargetLock lock = remote.rawTargetLock();
		if (lock == null || remote.peekTarget() != TargetLock.Status.VALID || !(remote.getLevel() instanceof ServerLevel level)) {
			return null;
		}
		return lock.resolveShip(level);
	}

	/**
	 * L'action {@code actionId} serait-elle refusée maintenant pour l'auteur {@code agent} (null : automatisme sans auteur connu) ? Les
	 * actions qui engagent le pilote automatique, et seulement quand la commande à distance est désactivée sur le serveur (revue finale,
	 * IMP-2 : rien de ce qu'un lancement peut changer). Sans effet de bord, fil du serveur.
	 */
	public static boolean refuses(RemoteControlBlockEntity remote, String actionId, @Nullable Agent agent) {
		boolean engaging = ATTACK.equals(actionId) || AUTOPILOT_ON.equals(actionId) || GOTO.equals(actionId)
			|| AUTOPILOT_TOGGLE.equals(actionId) && !remote.autopilot().engaged();
		return engaging && !RemoteSettings.enabled();
	}

	/**
	 * {@code waypoint_add} ou {@code goto} serait-elle sans effet à cause de son point tapé {@code arg} (revue du lot 8, I-4) : point
	 * illisible ou hors du niveau de la commande ({@link RemoteControlBlockEntity#typedWaypoint} : format, bornes en y, tranche de
	 * l'espace) ? Rien qui dépende de l'état (revue finale, IMP-2) : une liste pleine se juge à l'exécution. Sans effet de bord.
	 */
	public static boolean refusesPoint(RemoteControlBlockEntity remote, String actionId, ActionArg arg) {
		return pointRefusal(remote, actionId, arg) != null;
	}

	/**
	 * Message du refus de {@link #refusesPoint} (revue finale, M-4 : « point illisible » ou « hors du niveau », dit au joueur auteur),
	 * ou null si le point est accepté ou si l'action n'en tape pas.
	 */
	public static @Nullable Component pointRefusal(RemoteControlBlockEntity remote, String actionId, ActionArg arg) {
		if (!WAYPOINT_ADD.equals(actionId) && !GOTO.equals(actionId)) {
			return null;
		}
		if (!(arg instanceof ActionArg.Text text)) {
			return Component.translatable(RemoteControlBlockEntity.POINT_UNREADABLE);
		}
		if (remote.getLevel() == null) {
			return Component.translatable(RemoteControlBlockEntity.POINT_OUT_OF_LEVEL);
		}
		return RemoteControlBlockEntity.typedWaypoint(remote.getLevel(), text.value()) == null
			? RemoteControlBlockEntity.pointRefusal(text.value()) : null;
	}

	/**
	 * Prise en main du drone de {@code remote} par le joueur, comme la demande TAKE du réseau : même débit
	 * ({@link RateLimits.Channel#REMOTE_REQUEST}), drone mis en route s'il n'est pas simulé ({@link RemotePreload#warmUp}), toutes les
	 * règles de {@link RemoteSessions#take} (droits, portée, état). Refus annoncés dans le chat.
	 */
	private static boolean takeControl(Agent.PlayerAgent agent, RemoteControlBlockEntity remote) {
		if (!RateLimits.tryConsume(agent.player(), RateLimits.Channel.REMOTE_REQUEST, RemoteServerHandlers.TAKE_PER_SECOND)) {
			return false;
		}
		ShipEntity ship = remote.ship();
		if (ship == null || ship.isRemoved()) {
			// Même refus générique qu'un drone d'autrui (revue du lot 2, I-2).
			RemoteMessages.tell(agent.player(), RemoteRules.Refusal.DRONE_UNAVAILABLE.message(Component.empty()));
			return false;
		}
		if (!RemotePreload.simulated(ship)) {
			return RemotePreload.warmUp(agent.player(), ship, remote.gridPos()) != RemotePreload.Outcome.REFUSED;
		}
		return RemoteSessions.take(agent.player(), ship, remote.gridPos()).accepted();
	}
}
