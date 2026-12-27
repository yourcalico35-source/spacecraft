package com.spacecraft.content.menu.linked;

import com.spacecraft.access.AccessRules;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorEndpoint;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.terminal.RemoteAccess;
import com.spacecraft.network.payload.LinkedContainersPayload;
import com.spacecraft.network.payload.OpenLinkedContainerPayload;
import com.spacecraft.remote.RemoteBodyGuard;
import it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundContainerClosePacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/**
 * Conteneurs reliés (2026-12-24) : l'écran d'un conteneur cargo montre à sa gauche ceux du même réseau de convoyeurs (contact, tubes,
 * connecteurs verrouillés, articulations, et trieurs quel que soit leur filtre : {@link ConveyorNetwork#linkedNetworks}), et un clic
 * ouvre un autre d'entre eux à sa place. Côté serveur ; le panneau est dans {@code client/linked}.
 *
 * <ul>
 *   <li><b>Accroche</b> : {@link #opened}, à la création du menu. La session du joueur vit tant que ce menu est le sien.</li>
 *   <li><b>Ancre</b> : le premier conteneur ouvert (à la main ou par le terminal). En passant de l'un à l'autre, elle reste : la liste et
 *       les droits se calculent depuis elle. Si elle n'est plus accessible ou plus reliée, le conteneur ouvert prend sa place s'il est
 *       lui-même à portée ; sinon son écran se ferme.</li>
 *   <li><b>Liste</b> ({@link LinkedContainersPayload}) : envoyée en fin de tick à l'ouverture, puis au plus toutes les
 *       {@value #REFRESH_TICKS} ticks et seulement si elle a changé. Un conteneur que le joueur n'a pas le droit d'ouvrir n'y est pas
 *       ({@link AccessRules#mayAccess}, docs/OWNERSHIP.md). Rien pour un spectateur ni pour le corps d'un pilote distant.</li>
 *   <li><b>Passage</b> ({@link #onOpen}) : la cible est recherchée dans le réseau de l'ancre à cet instant, droits compris. Fermeture sans
 *       paquet : le client remplace l'écran sans repasser par le jeu, la souris ne bouge pas. La pile au curseur suit.</li>
 *   <li><b>Validité à distance</b> ({@link #allows}, lu par {@code SEBlockEntity#stillValid}) : tant que l'ancre est accessible <em>par
 *       elle-même</em> (jamais par un autre accès de cette classe) et que la cible est dans son réseau, revu dès que ce réseau est refait
 *       et toutes les {@value #RECHECK_TICKS} ticks. Un tube cassé ferme l'écran.</li>
 * </ul>
 * Thread du serveur.
 */
public final class LinkedContainers {
	/** Intervalle de recalcul de la liste (ticks). */
	public static final int REFRESH_TICKS = 20;
	/** Intervalle de revérification du lien d'un conteneur ouvert à distance (ticks). */
	public static final int RECHECK_TICKS = 5;
	/** Passages d'un conteneur à l'autre par seconde et par joueur. */
	public static final int SWITCHES_PER_SECOND = 8;

	/** Résultat d'une demande de passage (tests). */
	public enum Outcome {
		/** Pas de menu de conteneur de ce numéro ouvert et valide, joueur mort, spectateur ou pilote distant. */
		NO_MENU,
		RATE_LIMITED,
		/** Cible absente du réseau, interdite ou hors service : même réponse, pour ne rien révéler. */
		MISSING,
		/** Déjà ouvert. */
		UNCHANGED,
		OPENED,
		/** L'ouverture a échoué : écran fermé, pile du curseur rendue. */
		FAILED
	}

	private static final class Session {
		final AbstractContainerMenu menu;
		final CargoContainerBlockEntity opened;
		CargoContainerBlockEntity anchor;
		/** Dernier tick où le lien entre l'ancre et le conteneur ouvert a été vérifié. */
		long linkChecked = Long.MIN_VALUE;
		/** Réseau de l'ancre lors de cette vérification : une grille refaite en donne un autre, et le lien est revu aussitôt. */
		@Nullable ConveyorNetwork checkedNetwork;
		long nextRefresh = Long.MIN_VALUE;
		@Nullable LinkedContainersPayload sent;

		Session(AbstractContainerMenu menu, CargoContainerBlockEntity opened, CargoContainerBlockEntity anchor) {
			this.menu = menu;
			this.opened = opened;
			this.anchor = anchor;
		}
	}

	private record Named(CargoContainerBlockEntity container, String name) {
		static Named of(CargoContainerBlockEntity container) {
			return new Named(container, container.terminalName().getString());
		}
	}

	private static final Comparator<Named> ORDER = Comparator.comparing(Named::name, NaturalOrder.INSTANCE)
		.thenComparing(named -> named.container().gridPos());

	private static final Map<UUID, Session> SESSIONS = new HashMap<>();

	private LinkedContainers() {
	}

	public static void initialize() {
		ServerPlayNetworking.registerGlobalReceiver(OpenLinkedContainerPayload.TYPE, (payload, context) -> onOpen(context.player(), payload));
		ServerTickEvents.END_SERVER_TICK.register(LinkedContainers::tick);
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> SESSIONS.remove(handler.player.getUUID()));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> SESSIONS.clear());
	}

	/** Le menu {@code menu} du conteneur {@code container} vient d'être créé pour ce joueur ; rend {@code menu}. Sans effet côté client. */
	public static <M extends AbstractContainerMenu> M opened(Player player, CargoContainerBlockEntity container, M menu) {
		if (player instanceof ServerPlayer) {
			SESSIONS.put(player.getUUID(), new Session(menu, container, container));
		}
		return menu;
	}

	// --- Accès ------------------------------------------------------------------------------------------------

	/**
	 * Le menu de {@code target}, hors de portée, reste-t-il valide parce que le joueur y est venu depuis un conteneur relié, encore
	 * accessible par lui-même ? L'appelant vérifie les droits sur {@code target}.
	 */
	public static boolean allows(Player player, SEBlockEntity target) {
		if (!(player instanceof ServerPlayer serverPlayer)) {
			return false;
		}
		Session session = SESSIONS.get(serverPlayer.getUUID());
		if (session == null || session.opened != target || session.anchor == target || serverPlayer.containerMenu != session.menu
			|| RemoteBodyGuard.frozen(serverPlayer) || usable(serverPlayer, session.opened) == null || !accessible(serverPlayer, session.anchor)) {
			return false;
		}
		long now = RateLimits.now(serverPlayer);
		ConveyorNetwork network = network(serverPlayer, session.anchor);
		if (network != session.checkedNetwork || session.linkChecked == Long.MIN_VALUE || now - session.linkChecked >= RECHECK_TICKS
			|| now < session.linkChecked) {
			if (!isLinked(network, session.opened)) {
				return false;
			}
			session.linkChecked = now;
			session.checkedNetwork = network;
		}
		return true;
	}

	/** Contexte d'un conteneur en service (présent, fonctionnel, enregistré) dans le niveau du joueur, ou null. */
	private static @Nullable GridContext usable(ServerPlayer player, SEBlockEntity container) {
		if (container.isRemoved() || !container.isFunctional() || !container.isContentSaved()) {
			return null;
		}
		GridContext context = container.gridContext();
		return context == null || context.level() != player.level() || context.ship().filter(ship -> ship.isRemoved()).isPresent() ? null : context;
	}

	/** Le joueur accède-t-il à ce conteneur par lui-même (à portée de main ou par le terminal), droits compris ? */
	private static boolean accessible(ServerPlayer player, SEBlockEntity container) {
		GridContext context = usable(player, container);
		return context != null && (context.canInteract(player, container.gridPos()) || RemoteAccess.allowsOwnMenu(player, container))
			&& AccessRules.mayAccess(player, context, container);
	}

	private static @Nullable ConveyorNetwork network(ServerPlayer player, CargoContainerBlockEntity anchor) {
		GridContext context = usable(player, anchor);
		return context == null ? null : context.grid().conveyorNetwork(anchor.gridPos());
	}

	/** {@code target}, que l'appelant sait en service, est-il relié au réseau {@code network} ? S'arrête dès qu'il est trouvé. */
	private static boolean isLinked(@Nullable ConveyorNetwork network, CargoContainerBlockEntity target) {
		if (network == null) {
			return false;
		}
		// D'abord le réseau même, sans regarder derrière ses trieurs : le cas courant.
		if (network.endpoints().contains(target)) {
			return true;
		}
		for (ConveyorNetwork each : network.linkedNetworks()) {
			if (each != network && each.endpoints().contains(target)) {
				return true;
			}
		}
		return false;
	}

	/** Conteneurs en service reliés à {@code anchor}, lui compris, chacun une fois, sans regard aux droits. */
	private static List<CargoContainerBlockEntity> linked(ServerPlayer player, CargoContainerBlockEntity anchor) {
		ConveyorNetwork network = network(player, anchor);
		if (network == null) {
			return List.of(anchor);
		}
		// Un conteneur peut être dans deux de ces réseaux (vue combinée à travers un connecteur verrouillé).
		Set<CargoContainerBlockEntity> seen = Collections.newSetFromMap(new IdentityHashMap<>());
		List<CargoContainerBlockEntity> containers = new ArrayList<>();
		for (ConveyorNetwork each : network.linkedNetworks()) {
			for (ConveyorEndpoint endpoint : each.endpoints()) {
				if (endpoint instanceof CargoContainerBlockEntity container && usable(player, container) != null && seen.add(container)) {
					containers.add(container);
				}
			}
		}
		return containers;
	}

	/** Ceux de {@link #linked} que le joueur a le droit d'ouvrir. */
	private static List<CargoContainerBlockEntity> visible(ServerPlayer player, CargoContainerBlockEntity anchor) {
		List<CargoContainerBlockEntity> containers = new ArrayList<>();
		for (CargoContainerBlockEntity container : linked(player, anchor)) {
			GridContext context = container.gridContext();
			if (context != null && AccessRules.mayAccess(player, context, container)) {
				containers.add(container);
			}
		}
		return containers;
	}

	/** Ancre de la session, reportée sur le conteneur ouvert si elle ne vaut plus ; null si aucun des deux n'est accessible. */
	private static @Nullable CargoContainerBlockEntity anchor(ServerPlayer player, Session session) {
		if (accessible(player, session.anchor)
			&& (session.anchor == session.opened || usable(player, session.opened) != null && isLinked(network(player, session.anchor), session.opened))) {
			return session.anchor;
		}
		if (session.anchor != session.opened && accessible(player, session.opened)) {
			session.anchor = session.opened;
			return session.anchor;
		}
		return null;
	}

	// --- Liste ------------------------------------------------------------------------------------------------

	private static void tick(MinecraftServer server) {
		if (SESSIONS.isEmpty()) {
			return;
		}
		long now = server.getTickCount();
		SESSIONS.entrySet().removeIf(entry -> {
			ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
			if (player == null || player.containerMenu != entry.getValue().menu) {
				return true;
			}
			refresh(player, entry.getValue(), now);
			return false;
		});
	}

	private static void refresh(ServerPlayer player, Session session, long now) {
		if (now < session.nextRefresh) {
			return;
		}
		session.nextRefresh = now + REFRESH_TICKS;
		LinkedContainersPayload list = describe(player, session);
		if (list.equals(session.sent) || session.sent == null && list.entries().isEmpty()) {
			return;
		}
		session.sent = list;
		if (ServerPlayNetworking.canSend(player, LinkedContainersPayload.TYPE)) {
			ServerPlayNetworking.send(player, list);
		}
	}

	/** Liste du moment ; vide s'il n'y a pas au moins deux conteneurs à montrer. */
	private static LinkedContainersPayload describe(ServerPlayer player, Session session) {
		CargoContainerBlockEntity anchor = player.isSpectator() || RemoteBodyGuard.frozen(player) ? null : anchor(player, session);
		List<CargoContainerBlockEntity> containers = anchor == null ? List.of() : visible(player, anchor);
		if (containers.size() < 2) {
			return new LinkedContainersPayload(session.menu.containerId, 0L, List.of(), 0);
		}
		List<Named> sorted = new ArrayList<>(containers.size());
		for (CargoContainerBlockEntity container : containers) {
			sorted.add(Named.of(container));
		}
		sorted.sort(ORDER);
		// Un identifiant en double (copie de NBT) garde un seul bloc, comme dans le terminal ; le conteneur ouvert figure toujours.
		Long2ObjectLinkedOpenHashMap<CargoContainerBlockEntity> byId = new Long2ObjectLinkedOpenHashMap<>();
		for (Named named : sorted) {
			CargoContainerBlockEntity container = named.container();
			if (container == session.opened) {
				byId.put(container.blockId(), container);
			} else {
				byId.putIfAbsent(container.blockId(), container);
			}
		}
		List<CargoContainerBlockEntity> all = new ArrayList<>(byId.values());
		int listed = Math.min(all.size(), LinkedContainersPayload.MAX_ENTRIES);
		if (all.indexOf(session.opened) >= listed) {
			all.set(listed - 1, session.opened);
		}
		List<LinkedContainersPayload.Entry> entries = new ArrayList<>(listed);
		for (CargoContainerBlockEntity container : all.subList(0, listed)) {
			entries.add(entry(container));
		}
		return new LinkedContainersPayload(session.menu.containerId, session.opened.blockId(), entries, all.size() - listed);
	}

	private static LinkedContainersPayload.Entry entry(CargoContainerBlockEntity container) {
		ContainerSummary summary = container.summary();
		return new LinkedContainersPayload.Entry(container.blockId(), container.customName(), container.getBlockState().getBlock(), summary.main(),
			summary.used(), container.getContainerSize(), container.gridPos(), container.isHosted());
	}

	/** Dernière liste envoyée pour le menu ouvert de ce joueur, ou null (tests : un joueur fictif ne reçoit pas les paquets du mod). */
	public static @Nullable LinkedContainersPayload lastSent(ServerPlayer player) {
		Session session = SESSIONS.get(player.getUUID());
		return session == null || session.menu != player.containerMenu ? null : session.sent;
	}

	/** Recalcule tout de suite la liste du menu ouvert, sans l'envoyer (tests : mesure du coût) ; null sans session. */
	public static @Nullable LinkedContainersPayload describe(ServerPlayer player) {
		Session session = SESSIONS.get(player.getUUID());
		return session == null ? null : describe(player, session);
	}

	/** Le prochain contrôle de {@link #allows} relira le réseau (tests : mesure du coût). */
	public static void forgetLinkCheck(ServerPlayer player) {
		Session session = SESSIONS.get(player.getUUID());
		if (session != null) {
			session.linkChecked = Long.MIN_VALUE;
		}
	}

	/** {@code menu} a-t-il été confié à {@link #opened} pour ce joueur (test : aucun conteneur cargo ne l'oublie) ? */
	public static boolean tracks(Player player, AbstractContainerMenu menu) {
		Session session = SESSIONS.get(player.getUUID());
		return session != null && session.menu == menu;
	}

	// --- Passage d'un conteneur à l'autre -----------------------------------------------------------------------

	/** Demande reçue d'un client (public pour les GameTests, qui simulent le paquet). */
	public static Outcome onOpen(ServerPlayer player, OpenLinkedContainerPayload payload) {
		Session session = SESSIONS.get(player.getUUID());
		if (session == null || player.containerMenu != session.menu || session.menu.containerId != payload.containerId() || !player.isAlive()
			|| player.isSpectator() || RemoteBodyGuard.frozen(player)) {
			return Outcome.NO_MENU;
		}
		// Le débit d'abord : la validité d'un menu à distance peut relire le réseau.
		if (!RateLimits.tryConsume(player, RateLimits.Channel.LINKED_CONTAINER, SWITCHES_PER_SECOND)) {
			return Outcome.RATE_LIMITED;
		}
		if (!session.menu.stillValid(player)) {
			return Outcome.NO_MENU;
		}
		player.resetLastActionTime();
		CargoContainerBlockEntity anchor = anchor(player, session);
		CargoContainerBlockEntity target = anchor == null || payload.blockId() == 0L ? null : find(visible(player, anchor), session, payload.blockId());
		if (target == null) {
			// La liste repart en fin de tick, sans lui : le client prévient le joueur (la barre d'action serait derrière la fenêtre).
			session.nextRefresh = Long.MIN_VALUE;
			return Outcome.MISSING;
		}
		if (target == session.opened) {
			return Outcome.UNCHANGED;
		}
		return open(player, target, anchor) ? Outcome.OPENED : Outcome.FAILED;
	}

	/** Conteneur d'identifiant {@code blockId} ; en double, celui que montre la liste ({@link #describe}). */
	private static @Nullable CargoContainerBlockEntity find(List<CargoContainerBlockEntity> containers, Session session, long blockId) {
		if (session.opened.assignedBlockId() == blockId) {
			return session.opened;
		}
		return containers.stream().filter(container -> container.assignedBlockId() == blockId).map(Named::of).min(ORDER).map(Named::container)
			.orElse(null);
	}

	/**
	 * Remplace le menu ouvert par celui de {@code target}. La pile au curseur est mise de côté avant la fermeture (vanilla la rendrait à
	 * l'inventaire) et passe dans le nouveau menu ; si rien ne s'ouvre, elle retourne à l'inventaire et le client ferme son écran.
	 */
	private static boolean open(ServerPlayer player, CargoContainerBlockEntity target, CargoContainerBlockEntity anchor) {
		AbstractContainerMenu before = player.containerMenu;
		ItemStack carried = before.getCarried();
		before.setCarried(ItemStack.EMPTY);
		// Fermeture côté serveur seulement : closeContainer() enverrait un paquet, et le client recentrerait la souris.
		player.doCloseContainer();
		Handover handover = new Handover(target, carried);
		try {
			player.openMenu(handover);
		} finally {
			if (handover.menu == null || player.containerMenu != handover.menu) {
				player.getInventory().placeItemBackInInventory(carried);
				player.connection.send(new ClientboundContainerClosePacket(before.containerId));
			}
		}
		if (player.containerMenu != handover.menu) {
			return false;
		}
		Session session = new Session(player.containerMenu, target, anchor);
		SESSIONS.put(player.getUUID(), session);
		// Tout de suite, avec le contenu : le panneau ne clignote pas.
		refresh(player, session, RateLimits.now(player));
		return true;
	}

	/** Menu de la cible, ouvert avec la pile qu'avait le joueur au curseur : elle part au client avec le contenu. */
	private static final class Handover implements MenuProvider {
		private final CargoContainerBlockEntity target;
		private final ItemStack carried;
		private @Nullable AbstractContainerMenu menu;

		Handover(CargoContainerBlockEntity target, ItemStack carried) {
			this.target = target;
			this.carried = carried;
		}

		@Override
		public Component getDisplayName() {
			return target.getDisplayName();
		}

		@Override
		public @Nullable AbstractContainerMenu createMenu(int containerId, Inventory inventory, Player player) {
			menu = target.createMenu(containerId, inventory, player);
			if (menu != null) {
				menu.setCarried(carried);
			}
			return menu;
		}
	}
}
