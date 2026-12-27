package com.spacecraft.remote.camera;

import com.spacecraft.content.blockentity.ship.CameraBlockEntity;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionDef;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.ArgType;
import com.spacecraft.logic.BlockActions;
import com.spacecraft.logic.GridOwners;
import com.spacecraft.logic.PropertyDef;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.network.RemoteServerHandlers;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.remote.RemoteMessages;
import java.util.List;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Actions et propriétés de la caméra (REMOTE_CONTROL_DESIGN, lots 6 et 8), plus les communes ({@code onoff}, {@code on}, {@code off}) :
 * <ul>
 *   <li>{@code view} ouvre la vue de cette caméra pour le joueur qui la lance (barre d'outils d'un poste, terminal, panneau de boutons),
 *       comme la demande ENTER du réseau ({@link CameraViews#enter} vérifie tout : poste ou session, construction, état, droits ; même
 *       débit, {@code RateLimits.Channel#CAMERA_VIEW}). Réservée aux joueurs : refusée à un programme, sans effet depuis une minuterie,
 *       un capteur ou un contrôleur ;</li>
 *   <li>{@code scan} (lot 8, nombre de 1 à {@value TargetLock#MAX_DISTANCE} m) : un balayage de la longueur demandée, bornée par la
 *       charge ({@link CameraScan#scan}) ; le résultat se lit dans les propriétés {@code scan_*} ;</li>
 *   <li>{@code lock} (lot 8, même argument) : un balayage, puis, s'il touche un vaisseau ou un bloc, le verrou noté sur la caméra et
 *       copié dans les commandes à distance de sa construction que l'auteur peut commander
 *       ({@link CameraViews#copyToControls(Agent, ServerLevel, CameraBlockEntity, TargetLock)}), comme LOCK.</li>
 * </ul>
 * {@code scan} et {@code lock} passent par les plafonds des balayages (un par caméra et par tick, {@value CameraScan#MAX_PER_TICK} par
 * tick pour le serveur, dont au plus {@value CameraScan#MAX_AUTOMATED_PER_TICK} pour les automatismes et
 * {@value CameraScan#MAX_AUTOMATED_PER_OWNER} par propriétaire d'automatismes : revue du lot 8, I-1) et par la charge : refus du moment
 * ({@link #refuses}, {@code ActionGate}) si la caméra ne marche pas, a déjà balayé ce tick, n'a plus de charge, ou si le plafond (la
 * part de l'auteur) est atteint. Un programme lit le résultat au lancement suivant : ses
 * actions partent à la fin du lancement. Un joueur passe en plus par le débit des verrouillages
 * ({@link RateLimits.Channel#CAMERA_LOCK}, {@value RemoteServerHandlers#CAMERA_LOCK_PER_SECOND} par seconde) et lit les refus et le
 * verrou dans le chat, sans le nom d'un vaisseau d'autrui. Un programme ne voit que les caméras de sa construction (jamais une caméra
 * liée par antenne).
 *
 * <p>Propriétés (lecture sans effet de bord ; positions dans le monde, Y global dans l'espace) : {@code scan_range} (charge
 * disponible, m), {@code scan_hit}, {@code scan_kind} (0 rien, 1 bloc du monde ou d'une base, 2 vaisseau, 3 joueur, 4 créature),
 * {@code scan_distance} (−1 avant le premier balayage), {@code scan_x}, {@code scan_y}, {@code scan_z} (point touché, ou bout du
 * rayon ; aucune valeur avant le premier balayage), {@code scan_vx}, {@code scan_vy}, {@code scan_vz} (m/s), {@code scan_relation}
 * (0 sans propriétaire, 1 son équipage, 2 autre : jamais un nom), {@code scan_tick} (tick du balayage, −1 aucun), {@code locked}
 * (verrou de la caméra qui vaut).
 */
public final class CameraActions {
	public static final String SCAN = "scan";
	public static final String LOCK = "lock";

	private CameraActions() {
	}

	/** Enregistrement ; à appeler une fois à l'initialisation du mod (après les registres et le socle des actions). */
	public static void register() {
		ArgType meters = ArgType.number(1.0, TargetLock.MAX_DISTANCE);
		BlockActions.register(ModBlockEntities.CAMERA, List.of(
			ActionDef.of("view", ArgType.NONE, call -> call.agent() instanceof Agent.PlayerAgent player
				&& call.block() instanceof CameraBlockEntity camera
				// Même débit que la demande ENTER du réseau (revue du lot 6, M-12) : une barre d'outils ne contourne pas la limite.
				&& RateLimits.tryConsume(player.player(), RateLimits.Channel.CAMERA_VIEW, RemoteServerHandlers.CAMERA_VIEW_PER_SECOND)
				&& CameraViews.enter(player.player(), CameraViews.refOf(camera)).act()),
			ActionDef.of(SCAN, meters, call -> call.block() instanceof CameraBlockEntity camera && call.arg() instanceof ActionArg.Num num
				&& scan(camera, num.value(), call.agent()) != null),
			ActionDef.of(LOCK, meters, call -> call.block() instanceof CameraBlockEntity camera && call.arg() instanceof ActionArg.Num num
				&& lock(camera, num.value(), call.agent()) != null)));
		BlockActions.markPlayerOnly(ModBlockEntities.CAMERA, "view");

		PropertyRegistry.register(ModBlockEntities.CAMERA, List.of(
			number("scan_range", CameraBlockEntity::scanCharge),
			bool("scan_hit", camera -> camera.lastScan().hit()),
			number("scan_kind", camera -> camera.lastScan().kind().code()),
			number("scan_distance", camera -> scanned(camera) ? camera.lastScan().distance() : -1.0),
			number("scan_x", camera -> scanned(camera) ? camera.lastScan().point().x : Double.NaN),
			number("scan_y", camera -> scanned(camera) && camera.getLevel() != null
				? RemoteControlBlockEntity.typedY(camera.getLevel(), camera.lastScan().point().y) : Double.NaN),
			number("scan_z", camera -> scanned(camera) ? camera.lastScan().point().z : Double.NaN),
			number("scan_vx", camera -> camera.lastScan().velocity().x),
			number("scan_vy", camera -> camera.lastScan().velocity().y),
			number("scan_vz", camera -> camera.lastScan().velocity().z),
			number("scan_relation", camera -> camera.lastScan().relation()),
			number("scan_tick", camera -> camera.lastScan().tick()),
			bool("locked", CameraActions::lockValid)));
	}

	private static PropertyDef number(String id, ToDoubleFunction<CameraBlockEntity> read) {
		return PropertyDef.number(id, be -> be instanceof CameraBlockEntity camera ? read.applyAsDouble(camera) : Double.NaN);
	}

	private static PropertyDef bool(String id, Predicate<CameraBlockEntity> read) {
		return PropertyDef.bool(id, be -> be instanceof CameraBlockEntity camera && read.test(camera));
	}

	/** La caméra a-t-elle déjà balayé (dernier résultat noté) ? */
	private static boolean scanned(CameraBlockEntity camera) {
		return camera.lastScan().tick() >= 0L;
	}

	/** Verrou de la caméra qui vaut maintenant depuis son œil ({@link TargetLock#check}), sans rien oublier. */
	private static boolean lockValid(CameraBlockEntity camera) {
		TargetLock lock = camera.rawLock();
		Vec3 eye = camera.eyeWorld();
		return lock != null && eye != null && camera.getLevel() instanceof ServerLevel level
			&& lock.check(level, eye, level.getGameTime()) == TargetLock.Status.VALID;
	}

	/**
	 * {@code scan} ou {@code lock} serait-elle refusée maintenant pour l'auteur {@code agent} (null : sans auteur, comme un joueur) :
	 * caméra qui ne marche pas, déjà un balayage ce tick, plus de charge, plafond du serveur atteint (pour un bloc automatique, sa part :
	 * {@link CameraScan#automatedRefused}) ? Les autres actions ne sont jamais refusées ici. Seul effet de bord : un bloc automatique
	 * refusé faute de place commune entre dans le tourniquet des places (revue finale, M-1), pour en avoir une au tick suivant.
	 */
	public static boolean refuses(CameraBlockEntity camera, String actionId, @Nullable Agent agent) {
		if (!SCAN.equals(actionId) && !LOCK.equals(actionId)) {
			return false;
		}
		if (!CameraViews.usable(camera) || !(camera.getLevel() instanceof ServerLevel level)) {
			return true;
		}
		if (camera.lastScanTick() == level.getGameTime() || camera.scanCharge() < 1.0) {
			return true;
		}
		return agent instanceof Agent.BlockAgent block ? CameraScan.automatedRefused(level.getServer(), owner(block))
			: CameraScan.serverSlotsLeft(level.getServer()) <= 0;
	}

	/** Propriétaire pour qui un bloc automatique agit (propriétaire effectif de sa grille), ou null. */
	private static @Nullable UUID owner(Agent.BlockAgent agent) {
		GridContext context = agent.source().gridContext();
		return context == null ? null : GridOwners.ownerOf(context, agent.source());
	}

	/**
	 * Balayage de {@code meters} m au plus pour l'auteur {@code agent} ; null s'il n'a pas eu lieu (refus dit à un joueur dans le chat).
	 * Un joueur passe par le débit des verrouillages et n'est jamais touché par son propre rayon.
	 */
	private static @Nullable ScanResult scan(CameraBlockEntity camera, double meters, Agent agent) {
		Entity scanner = null;
		if (agent instanceof Agent.PlayerAgent player) {
			if (!RateLimits.tryConsume(player.player(), RateLimits.Channel.CAMERA_LOCK, RemoteServerHandlers.CAMERA_LOCK_PER_SECOND)) {
				return null;
			}
			scanner = player.player();
		}
		double length = Math.min(meters, TargetLock.MAX_DISTANCE);
		// Un bloc automatique prend sa part du plafond (revue du lot 8, I-1) ; un joueur, toute place libre.
		CameraScan.Outcome outcome = agent instanceof Agent.BlockAgent block ? CameraScan.scanAutomated(camera, length, owner(block))
			: CameraScan.scan(camera, length, scanner);
		if (!outcome.act() && agent instanceof Agent.PlayerAgent player) {
			CameraScan.Refusal refusal = outcome.refusal() == null ? CameraScan.Refusal.OFF : outcome.refusal();
			RemoteMessages.tell(player.player(), Component.translatable(refusal.messageKey()));
		}
		return outcome.result();
	}

	/**
	 * Verrouillage : balayage de {@code meters} m au plus, puis le vaisseau ou le bloc touché devient le verrou de la caméra, copié dans
	 * les commandes à distance de sa construction que {@code agent} peut commander (mêmes droits que LOCK). Rend le verrou pris, ou null
	 * (refus, rien de verrouillable). Un joueur lit le résultat dans le chat, sans le nom d'un vaisseau d'autrui.
	 */
	private static @Nullable TargetLock lock(CameraBlockEntity camera, double meters, Agent agent) {
		ScanResult result = scan(camera, meters, agent);
		if (result == null || !(camera.getLevel() instanceof ServerLevel level)) {
			return null;
		}
		TargetLock target = CameraScan.seenTarget(level, result, level.getGameTime());
		if (target == null) {
			if (agent instanceof Agent.PlayerAgent player) {
				RemoteMessages.tell(player.player(), CameraViews.nothingToLock(player.player(), level, result));
			}
			return null;
		}
		camera.setLock(target);
		int controls = CameraViews.copyToControls(agent, level, camera, target);
		if (agent instanceof Agent.PlayerAgent player) {
			RemoteMessages.tell(player.player(), CameraViews.lockedMessage(player.player(), level, target, result, controls));
		}
		return target;
	}
}
