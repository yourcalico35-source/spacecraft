package com.spacecraft.logic;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.network.payload.ActionListEditPayload;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.jspecify.annotations.Nullable;

/**
 * Édition des listes d'actions (P9_DESIGN §6.7, §12, {@link ActionListEditPayload}). Validation, dans cet ordre : menu de
 * ce numéro ouvert et valide ({@link ActionListMenu}), débit ({@link LogicSettings#configPerSecond} par seconde), droit de
 * configurer le bloc porteur, liste et emplacement existants ; pour un emplacement non vide : cible présente dans la
 * construction du bloc porteur et commandable par le joueur qui édite ({@link TargetRights}, revue finale de P9 : sinon
 * {@link Outcome#DENIED}, la cible restant invisible), action déclarée par la cible ({@code equip} : barre d'outils d'un
 * poste seulement, cible équipable), argument du type et dans les bornes déclarés. Thread du serveur.
 */
public final class ActionListService {
	/** Résultat d'une édition reçue (tests). */
	public enum Outcome {
		NO_MENU, RATE_LIMITED, DENIED, BAD_LIST, MISSING_TARGET, UNKNOWN_ACTION, BAD_ARG, UNCHANGED, CHANGED
	}

	private ActionListService() {
	}

	public static void initialize() {
		ServerPlayNetworking.registerGlobalReceiver(ActionListEditPayload.TYPE, (payload, context) -> onEdit(context.player(), payload));
	}

	/** Édition reçue d'un client (public pour les GameTests, qui simulent le paquet). */
	public static Outcome onEdit(ServerPlayer player, ActionListEditPayload payload) {
		if (!(player.containerMenu instanceof ActionListMenu menu) || menu.actionListContainerId() != payload.containerId() || !menu.stillValid(player)) {
			return Outcome.NO_MENU;
		}
		SEBlockEntity target = menu.actionListTarget();
		GridContext context = target == null ? null : target.gridContext();
		if (!(target instanceof ActionListHolder holder) || context == null || !(context.level() instanceof ServerLevel level)) {
			return Outcome.NO_MENU;
		}
		if (!RateLimits.tryConsume(player, RateLimits.Channel.ACTION_LIST, LogicSettings.configPerSecond)) {
			return Outcome.RATE_LIMITED;
		}
		if (!LogicPermissions.mayConfigure(player, context, target.gridPos())) {
			return Outcome.DENIED;
		}
		if (payload.list() < 0 || payload.list() >= holder.actionListCount() || payload.slot() < 0 || payload.slot() >= ActionList.SIZE) {
			return Outcome.BAD_LIST;
		}
		if (payload.value().isPresent()) {
			Outcome check = validate(ConstructResolver.resolve(context), holder, payload.value().get(), new TargetRights(new Agent.PlayerAgent(player), level));
			if (check != Outcome.CHANGED) {
				menu.actionListsChanged();
				return check;
			}
		}
		ActionList before = holder.actionList(payload.list());
		ActionList after = before.with(payload.slot(), payload.value());
		if (after.equals(before)) {
			return Outcome.UNCHANGED;
		}
		holder.setActionList(payload.list(), after);
		menu.actionListsChanged();
		return Outcome.CHANGED;
	}

	/**
	 * Un emplacement est-il valide pour ce porteur dans cette construction, pour l'auteur des droits {@code rights} ?
	 * {@link Outcome#CHANGED} si oui ; {@link Outcome#DENIED} si la cible (ou tout le groupe) est hors de ses droits.
	 */
	public static Outcome validate(Construct construct, ActionListHolder holder, ActionSlot slot, TargetRights rights) {
		if (slot.actionId().equals(EquipService.EQUIP)) {
			if (!holder.allowsEquip() || !slot.arg().equals(ActionArg.NONE)) {
				return Outcome.UNKNOWN_ACTION;
			}
			if (EquipService.targets(construct, slot.target(), null).isEmpty()) {
				return Outcome.MISSING_TARGET;
			}
			return EquipService.targets(construct, slot.target(), rights).isEmpty() ? Outcome.DENIED : Outcome.CHANGED;
		}
		return switch (slot.target()) {
			case ActionTarget.GridRef grid -> rights.allowsGrid(construct.root().context()) ? check(GridActions.find(slot.actionId()), slot.arg())
				: Outcome.DENIED;
			case ActionTarget.BlockRef block -> {
				Construct.Located located = construct.find(block.blockId());
				if (located == null) {
					yield Outcome.MISSING_TARGET;
				}
				if (!rights.allows(located.context(), located.blockEntity())) {
					yield Outcome.DENIED;
				}
				yield check(BlockActions.find(located.blockEntity().getType(), slot.actionId()), slot.arg());
			}
			case ActionTarget.GroupRef group -> {
				var members = construct.group(group.name());
				if (members.isEmpty()) {
					yield Outcome.MISSING_TARGET;
				}
				Outcome best = Outcome.UNKNOWN_ACTION;
				boolean allowed = false;
				for (Construct.Located located : members) {
					if (!rights.allows(located.context(), located.blockEntity())) {
						continue;
					}
					allowed = true;
					Outcome outcome = check(BlockActions.find(located.blockEntity().getType(), slot.actionId()), slot.arg());
					if (outcome == Outcome.CHANGED) {
						yield Outcome.CHANGED;
					}
					if (outcome == Outcome.BAD_ARG) {
						best = Outcome.BAD_ARG;
					}
				}
				yield allowed ? best : Outcome.DENIED;
			}
		};
	}

	private static Outcome check(@Nullable ActionDef def, ActionArg arg) {
		if (def == null) {
			return Outcome.UNKNOWN_ACTION;
		}
		return def.arg().accepts(arg) ? Outcome.CHANGED : Outcome.BAD_ARG;
	}
}
