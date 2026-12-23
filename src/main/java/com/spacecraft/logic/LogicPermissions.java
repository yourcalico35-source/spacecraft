package com.spacecraft.logic;

import com.spacecraft.access.AccessRules;
import com.spacecraft.access.BlockOwner;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.interact.ShipProtection;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Droits sur les blocs fonctionnels (P9_DESIGN §4.5) :
 * <ul>
 *   <li>{@link #mayConfigure} (renommer, grouper, marche/arrêt, réglages, écrans, terminal) : à bord, le droit de modifier le
 *       vaisseau ({@code ShipOwnership#mayModify} : équipage ou opérateur quand la protection est active) ; dans le monde,
 *       l'accès au bloc ({@link AccessRules#mayAccess} : poseur, son équipe ou un opérateur quand la protection est active,
 *       docs/OWNERSHIP.md), {@code level.mayInteract} (protection du point d'apparition) et l'accord des mods de protection
 *       ({@code UseBlockCallback} à la position du bloc) ;</li>
 *   <li>{@link #mayUse} (bouton, barre d'outils) : « utilisable par tous » ou {@link #mayConfigure} ;</li>
 *   <li>{@link #mayCommand} (revue finale, B1) : droit d'un auteur — joueur ou bloc automatique — sur une <em>cible</em> de
 *       la construction (actions, lectures du programme et du terminal) : protections à la position du bloc et règle de
 *       propriété ({@link TargetRights}).</li>
 * </ul>
 * Thread du serveur.
 */
public final class LogicPermissions {
	private LogicPermissions() {
	}

	public static boolean mayConfigure(ServerPlayer player, GridContext context, BlockPos gridPos) {
		if (context.ship().orElse(null) instanceof ShipEntity ship) {
			return ShipOwnership.mayModify(player, ship);
		}
		return AccessRules.mayAccess(player, context, context.getBlockEntity(gridPos)) && context.level().mayInteract(player, gridPos)
			&& ShipProtection.allowUseAt(player, context.level(), InteractionHand.MAIN_HAND,
				new BlockHitResult(Vec3.atCenterOf(gridPos), Direction.UP, gridPos, false));
	}

	public static boolean mayUse(ServerPlayer player, GridContext context, BlockPos gridPos, boolean anyone) {
		return anyone || mayConfigure(player, context, gridPos);
	}

	/**
	 * L'auteur {@code agent} peut-il commander (ou lire) le bloc {@code target} de la grille {@code context} ? Revue finale de
	 * P9 (B1) : protections à la position du bloc et règle de propriété ({@link TargetRights}), à chaque exécution.
	 */
	public static boolean mayCommand(Agent agent, ServerLevel level, GridContext context, SEBlockEntity target) {
		return new TargetRights(agent, level).allows(context, target);
	}

	/**
	 * Auteur des actions d'un panneau que d'autres que son équipage peuvent utiliser (bouton « utilisable par tous » ; barre
	 * d'outils d'un poste, en filet seulement : le poste est réservé à l'équipage depuis le 2026-12-05) : le joueur s'il a lui-même
	 * le droit de commander ce panneau ({@link #mayCommand}), sinon le panneau ({@link Agent.BlockAgent} : droits de son
	 * propriétaire, jamais plus).
	 */
	public static Agent agentFor(ServerPlayer player, GridContext context, SEBlockEntity panel) {
		Agent own = new Agent.PlayerAgent(player);
		return context.level() instanceof ServerLevel level && mayCommand(own, level, context, panel) ? own : new Agent.BlockAgent(panel);
	}

	/** {@link #mayConfigure}, avec le refus annoncé dans la barre d'action. */
	public static boolean checkConfigure(ServerPlayer player, GridContext context, BlockPos gridPos) {
		if (mayConfigure(player, context, gridPos)) {
			return true;
		}
		Component message;
		if (context.ship().orElse(null) instanceof ShipEntity ship) {
			message = ShipOwnership.deniedMessage(ship);
		} else {
			BlockEntity blockEntity = context.getBlockEntity(gridPos);
			BlockOwner owner = AccessRules.ownerOf(context, blockEntity);
			message = AccessRules.mayAccess(player, owner) ? Component.translatable("message.spacecraft.config.denied")
				: AccessRules.deniedMessage(player.level().getServer(), owner, blockEntity instanceof Container);
		}
		player.sendOverlayMessage(message);
		return false;
	}
}
