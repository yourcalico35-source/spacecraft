package com.spacecraft.logic;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.network.payload.SeatToolbarPayload;
import com.spacecraft.network.payload.ToolbarTriggerPayload;
import com.spacecraft.remote.RemoteSessions;
import com.spacecraft.seat.SeatRights;
import com.spacecraft.seat.SeatSession;
import com.spacecraft.ship.ShipEntity;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import org.jspecify.annotations.Nullable;

/**
 * Barre d'outils des sièges de commande (poste et siège de pilotage, P9_DESIGN §6.9) côté serveur, à bord d'un vaisseau
 * comme sur une grille du monde ({@link SeatSession}) :
 * <ul>
 *   <li>{@link #onTrigger} : touche 1 à 9 d'un joueur assis ({@link ToolbarTriggerPayload}), validée — joueur vivant assis à
 *       ce siège de cette monture, emplacement de 0 à 8, {@link LogicSettings#toolbarPerSecond} par seconde, droit d'occuper le
 *       poste ({@link SeatRights#mayOccupy} : équipage ou opérateur, 2026-12-05) — puis exécutée pour lui
 *       ({@link ActionService#perform} dans la construction du siège, ou bascule de l'équipement pour {@value EquipService#EQUIP}),
 *       avec ses propres droits, comme au terminal ;</li>
 *   <li>diffusion ({@link SeatToolbarPayload}) au joueur assis : à l'assise, à chaque changement de la barre ou de
 *       l'équipement, et chaque seconde si l'affichage a changé (noms, cibles absentes) ; barre vanilla rendue en se levant.</li>
 * </ul>
 * Thread du serveur.
 */
public final class ToolbarService {
	/** Résultat d'un déclenchement (tests, messages). */
	public enum Outcome {
		NOT_SEATED, BAD_SLOT, RATE_LIMITED, NO_COCKPIT, DENIED, EMPTY, PERFORMED
	}

	public record Trigger(Outcome outcome, ActionService.@Nullable Result result) {
		public boolean accepted() {
			return outcome == Outcome.PERFORMED && result != null && result.accepted();
		}
	}

	/** Intervalle de reconstruction de l'affichage (ticks) quand rien n'a changé. */
	private static final int REFRESH_TICKS = 20;

	private static final class Sync {
		int vehicleId;
		BlockPos seat = BlockPos.ZERO;
		@Nullable CockpitBlockEntity cockpit;
		int version;
		@Nullable SeatToolbarPayload sent;
		long built;
	}

	private static final Map<UUID, Sync> SYNC = new HashMap<>();

	private ToolbarService() {
	}

	public static void initialize() {
		ServerPlayNetworking.registerGlobalReceiver(ToolbarTriggerPayload.TYPE, (payload, context) -> onTrigger(context.player(), payload));
		ServerTickEvents.END_SERVER_TICK.register(ToolbarService::syncAll);
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> SYNC.remove(handler.player.getUUID()));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> SYNC.clear());
	}

	/** Déclenchement reçu d'un client (public pour les GameTests, qui simulent le paquet). */
	public static Trigger onTrigger(ServerPlayer player, ToolbarTriggerPayload payload) {
		// Monture, ou drone commandé à distance (REMOTE_CONTROL_DESIGN, lot 2 : la barre est celle de sa commande à distance).
		Entity vehicle = SeatSession.commandedVehicle(player);
		if (!player.isAlive() || vehicle == null || vehicle.isRemoved() || vehicle.getId() != payload.vehicleId()
			|| !SeatSession.isSeatedAt(player, payload.seat())) {
			return new Trigger(Outcome.NOT_SEATED, null);
		}
		if (payload.slot() < 0 || payload.slot() >= ActionList.SIZE) {
			return new Trigger(Outcome.BAD_SLOT, null);
		}
		if (!RateLimits.tryConsume(player, RateLimits.Channel.TOOLBAR, LogicSettings.toolbarPerSecond)) {
			return new Trigger(Outcome.RATE_LIMITED, null);
		}
		SeatSession session = SeatSession.of(player);
		if (session == null) {
			return new Trigger(Outcome.NO_COCKPIT, null);
		}
		// Postes réservés à l'équipage (2026-12-05) : un occupant qui vient de perdre ce droit (levé au tick suivant) n'agit plus.
		if (!SeatRights.checkOccupy(player, session.context(), session.seat())) {
			return new Trigger(Outcome.DENIED, null);
		}
		CockpitBlockEntity cockpit = session.cockpit();
		GridContext context = session.context();
		ActionSlot slot = cockpit.toolbar().get(payload.slot()).orElse(null);
		if (slot == null) {
			return new Trigger(Outcome.EMPTY, null);
		}
		Agent agent = agentFor(player, session);
		ActionService.Result result;
		long told = ActionService.refusalsTold;
		try {
			result = slot.actionId().equals(EquipService.EQUIP)
				? EquipService.toggle(context, cockpit, payload.slot(), slot, new TargetRights(agent, player.level()))
				: ActionService.perform(context, agent, slot);
		} catch (RuntimeException e) {
			// Audit 6.B5 : journalisée, sans déconnecter le joueur.
			ActionService.failure(player.level(), "barre d'outils, emplacement " + (payload.slot() + 1), e);
			result = ActionService.Result.REFUSED;
		}
		// Un refus déjà dit précisément par la cible (point tapé illisible, revue finale, M-4) n'a pas d'avertissement générique.
		if (!result.accepted() && ActionService.refusalsTold == told) {
			player.sendOverlayMessage(Component.translatable("message.spacecraft.toolbar." + result.name().toLowerCase(Locale.ROOT)));
		}
		return new Trigger(Outcome.PERFORMED, result);
	}

	/**
	 * Auteur des actions de la barre (et de la gâchette). À bord : le joueur, de l'équipage ou opérateur ({@link SeatRights}) ; à
	 * défaut, avec les droits du propriétaire du poste, jamais plus (revue finale, B1 : rien sur le bien d'un tiers, même amarré ;
	 * filet seulement, un occupant hors de l'équipage étant refusé en amont depuis le 2026-12-05). Sur une grille du monde (poste
	 * public ou de son équipe) : les seuls droits du joueur, comme au terminal (rien sur la base d'autrui).
	 */
	public static Agent agentFor(ServerPlayer player, SeatSession session) {
		return session.onShip() ? LogicPermissions.agentFor(player, session.context(), session.cockpit()) : new Agent.PlayerAgent(player);
	}

	// --- Diffusion au joueur assis -------------------------------------------------------------------------

	private static void syncAll(MinecraftServer server) {
		long tick = server.getTickCount();
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			sync(player, tick);
		}
	}

	/** Envoie la barre du siège au joueur si elle a changé (ou la retire s'il ne l'est plus). */
	static void sync(ServerPlayer player, long tick) {
		Sync sync = SYNC.get(player.getUUID());
		SeatSession session = player.getVehicle() == null && !RemoteSessions.hasSession(player) ? null : SeatSession.of(player);
		if (session == null) {
			if (sync != null) {
				SYNC.remove(player.getUUID());
				send(player, SeatToolbarPayload.CLEAR);
			}
			return;
		}
		CockpitBlockEntity cockpit = session.cockpit();
		int vehicleId = session.vehicle().getId();
		BlockPos seat = session.seat();
		boolean changed = sync == null || sync.vehicleId != vehicleId || !sync.seat.equals(seat) || sync.cockpit != cockpit
			|| sync.version != cockpit.version();
		if (!changed && tick - sync.built < REFRESH_TICKS && tick >= sync.built) {
			return;
		}
		if (sync == null) {
			sync = new Sync();
			SYNC.put(player.getUUID(), sync);
		}
		SeatToolbarPayload payload = payloadFor(player, session);
		if (changed || !payload.equals(sync.sent)) {
			send(player, payload);
		}
		sync.vehicleId = vehicleId;
		sync.seat = seat;
		sync.cockpit = cockpit;
		sync.version = cockpit.version();
		sync.sent = payload;
		sync.built = tick;
	}

	private static void send(ServerPlayer player, SeatToolbarPayload payload) {
		if (ServerPlayNetworking.canSend(player, SeatToolbarPayload.TYPE)) {
			ServerPlayNetworking.send(player, payload);
		}
	}

	/** Contenu affiché de la barre du poste d'un vaisseau (tests). */
	public static SeatToolbarPayload payload(ShipEntity ship, CockpitBlockEntity cockpit) {
		return payload(ship.getId(), ship.gridContext(), cockpit, null);
	}

	/**
	 * Contenu affiché de la barre du siège occupé par {@code player}. Sur une grille du monde, comme au terminal (revue finale,
	 * B1) : une cible que le joueur ne peut pas commander s'affiche absente et sans nom (rien de la base d'autrui ne fuit par la
	 * barre d'un siège posé chez lui) ; à bord, la barre du poste montre tout (équipage, droits du propriétaire du poste).
	 */
	public static SeatToolbarPayload payloadFor(ServerPlayer player, SeatSession session) {
		TargetRights rights = session.onShip() ? null : new TargetRights(new Agent.PlayerAgent(player), player.level());
		return payload(session.vehicle().getId(), session.context(), session.cockpit(), rights);
	}

	/**
	 * Contenu affiché de la barre du siège {@code cockpit} de la grille {@code context}, monté par {@code vehicleId} ;
	 * {@code rights} : droits du spectateur (les cibles qu'il ne peut pas commander s'affichent absentes, sans nom), null : tout.
	 */
	public static SeatToolbarPayload payload(int vehicleId, @Nullable GridContext context, CockpitBlockEntity cockpit, @Nullable TargetRights rights) {
		Construct construct = context == null ? null : ConstructResolver.resolve(context);
		Item seatIcon = cockpit.getBlockState().getBlock().asItem();
		List<SeatToolbarPayload.Slot> slots = new ArrayList<>(ActionList.SIZE);
		for (int i = 0; i < ActionList.SIZE; i++) {
			slots.add(describe(construct, cockpit.toolbar().get(i), seatIcon, rights));
		}
		return new SeatToolbarPayload(vehicleId, cockpit.gridPos(), slots, cockpit.seatControl().equipped());
	}

	private static SeatToolbarPayload.Slot describe(@Nullable Construct construct, Optional<ActionSlot> optional, Item seatIcon,
		@Nullable TargetRights rights) {
		if (optional.isEmpty()) {
			return SeatToolbarPayload.Slot.EMPTY;
		}
		ActionSlot slot = optional.get();
		String fallback = "action.spacecraft." + slot.actionId();
		if (construct == null) {
			return new SeatToolbarPayload.Slot(optional, Items.BARRIER, fallback, "", SeatToolbarPayload.MISSING);
		}
		if (slot.actionId().equals(EquipService.EQUIP)) {
			List<SEBlockEntity> targets = EquipService.targets(construct, slot.target(), rights);
			Item icon = targets.isEmpty() ? Items.BARRIER : targets.getFirst().getBlockState().getBlock().asItem();
			return new SeatToolbarPayload.Slot(optional, icon, EquipService.EQUIP_LABEL, targetName(slot.target(), targets),
				SeatToolbarPayload.EQUIP | (targets.isEmpty() ? SeatToolbarPayload.MISSING : 0));
		}
		return switch (slot.target()) {
			case ActionTarget.GridRef grid -> {
				ActionDef def = GridActions.find(slot.actionId());
				yield new SeatToolbarPayload.Slot(optional, seatIcon, def == null ? fallback : def.labelKey(), "",
					def == null ? SeatToolbarPayload.MISSING : 0);
			}
			case ActionTarget.BlockRef block -> {
				Construct.Located located = construct.find(block.blockId());
				if (located == null || rights != null && !rights.allows(located.context(), located.blockEntity())) {
					yield new SeatToolbarPayload.Slot(optional, Items.BARRIER, fallback, "", SeatToolbarPayload.MISSING);
				}
				SEBlockEntity target = located.blockEntity();
				ActionDef def = BlockActions.find(target.getType(), slot.actionId());
				yield new SeatToolbarPayload.Slot(optional, target.getBlockState().getBlock().asItem(), def == null ? fallback : def.labelKey(),
					target.customName(), (def == null ? SeatToolbarPayload.MISSING : 0) | (target.isEnabled() ? SeatToolbarPayload.ON : 0));
			}
			case ActionTarget.GroupRef group -> {
				List<Construct.Located> members = construct.group(group.name());
				if (rights != null) {
					members = members.stream().filter(located -> rights.allows(located.context(), located.blockEntity())).toList();
					if (members.isEmpty()) {
						yield new SeatToolbarPayload.Slot(optional, Items.BARRIER, fallback, "", SeatToolbarPayload.MISSING);
					}
				}
				ActionDef def = null;
				boolean anyOn = false;
				for (Construct.Located located : members) {
					ActionDef found = BlockActions.find(located.blockEntity().getType(), slot.actionId());
					if (found != null) {
						def = def == null ? found : def;
						anyOn |= located.blockEntity().isEnabled();
					}
				}
				Item icon = members.isEmpty() ? Items.BARRIER : members.getFirst().blockEntity().getBlockState().getBlock().asItem();
				yield new SeatToolbarPayload.Slot(optional, icon, def == null ? fallback : def.labelKey(), "*" + group.name(),
					(def == null ? SeatToolbarPayload.MISSING : 0) | (anyOn ? SeatToolbarPayload.ON : 0));
			}
		};
	}

	private static String targetName(ActionTarget target, List<SEBlockEntity> targets) {
		if (target instanceof ActionTarget.GroupRef group) {
			// Groupe sans membre visible (aucun, ou aucun que le spectateur peut commander) : nom tu, comme au terminal.
			return targets.isEmpty() ? "" : "*" + group.name();
		}
		return targets.isEmpty() ? "" : targets.getFirst().customName();
	}
}
