package com.spacecraft.remote;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.ship.RemoteControlBlock;
import com.spacecraft.content.blockentity.ship.RemoteControlBlockEntity;
import com.spacecraft.logic.EquipService;
import com.spacecraft.mixin.ServerGamePacketListenerImplAccessor;
import com.spacecraft.network.payload.RemoteViewPayload;
import com.spacecraft.remote.camera.CameraViews;
import com.spacecraft.seat.SeatSession;
import com.spacecraft.seat.WorldSeatEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.interact.ShipBreakTracker;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Sessions distantes (REMOTE_CONTROL_DESIGN, D1 à D4, lot 2) : un joueur prend la main d'un drone depuis l'une de ses commandes à
 * distance, sans y monter. Le corps reste où il est, chargé, simulé et vulnérable ; le drone est commandé comme depuis un poste
 * (entrée de pilotage, amortisseurs, verrouillage, frein à main, barre d'outils et gâchette).
 *
 * <ul>
 *   <li><b>Prise en main</b> ({@link #take}) : conditions de {@link RemoteRules#refuseStart}, dans l'ordre, chacune avec son
 *       message. Effets : pilote distant noté au drone ({@code ShipSeats#setRemote}), entrée remise à zéro (celle du vaisseau dont le
 *       corps tient les commandes aussi), état « en l'air » de l'anticheat vanilla oublié pour un corps au sol ou assis, écran
 *       ouvert par le corps fermé, vue déportée ouverte sur le drone ({@link RemoteView}, lot 3) et tickets du drone posés tout de
 *       suite (zone chargée à la distance de vue du joueur), {@link RemoteViewPayload} {@code START} au client qui sait le lire,
 *       message. Aucun témoin dans l'état de bloc : « commandée » se lit ici ({@link #isControlled}). Le terminal du drone n'ouvre
 *       aucun inventaire ({@link SeatSession#remote}, revue du lot 2, B-1).</li>
 *   <li><b>Fins</b> : demande du joueur ({@link #release}) ; corps blessé ou mort, déconnexion, changement de dimension
 *       (événements de Fabric, et relevé au tick) ; corps descendu de sa monture ({@link #onDismount}, appelé par le vaisseau ou
 *       le siège du monde quitté) ; spectateur, monture quittée ou prise, corps attaché à une coque (Q4 : debout à bord), drone
 *       retiré ou parti, drone sorti de la vue du corps (repli {@code remote.far_view = 0}), commande cassée, éteinte ou sans énergie
 *       au dernier bilan, drone plus tiqué depuis {@value RemoteRules#UNSIMULATED_TICKS} ticks (énergie inconnue : fin « hors de
 *       vue », jamais « commande perdue » ; revue du build de la 0.3.0), réglage {@code remote.enabled} coupé (relevé à chaque
 *       tick) ; droits et portée d'antenne au contrôle toutes les {@value RemoteRules#CHECK_INTERVAL_TICKS} ticks (droits relus
 *       aussi au pré-tick du drone par {@code SeatRights}) ; pilote
 *       assis qui prend les commandes et commande cassée ({@link #endShip}, appelé par le drone, sûr pendant un changement de
 *       bloc) ; drone retiré ({@link #onShipRemoved}) ; arrêt du serveur. Effets : pilote distant oublié, entrée à zéro, gâchettes
 *       relâchées, vue déportée fermée (suivi des chunks et des entités rendu au corps, sauf pour un joueur parti), client
 *       resynchronisé à la position de son corps, {@link RemoteViewPayload} {@code END} et message. Toutes les fins passent par
 *       la même fermeture.</li>
 * </ul>
 *
 * <p>Un drone hors zone, ou chargé mais hors des chunks simulés (ses blocs ne savent alors ni leur énergie ni leurs antennes), est
 * d'abord chargé et mis en route par {@link RemotePreload} (lot 3), qui appelle ensuite {@link #take} sur l'état réel.
 *
 * <p>Le corps reste où il est : ses actions (frapper, casser, utiliser) sont refusées côté serveur pendant la session
 * ({@link RemoteBodyGuard}, revue du lot 2, I-1).
 *
 * <p>Coût : aucun sans session (une table vide, {@link #noSessionTicks}) ; avec des sessions, quelques lectures par session et par
 * tick (distance de vue du corps comprise, repli seulement), et un contrôle de portée et de droits toutes les
 * {@value RemoteRules#CHECK_INTERVAL_TICKS} ticks ({@link #lastCost}).
 *
 * <p>{@link #isControlled} est une API stable (le mod serveur Hangard s'en sert pour ne pas ranger un drone commandé). Thread du
 * serveur.
 */
public final class RemoteSessions {
	/**
	 * Session vivante : son relevé, le joueur, l'instance du drone commandée et la monture du corps à la prise en main (null : à
	 * pied), qu'il garde jusqu'à la fin (revue du lot 2, I-1).
	 */
	private static final class Live {
		final RemoteSession session;
		final ServerPlayer player;
		final ShipEntity ship;
		final @Nullable Entity mount;
		/**
		 * Entité dont le déplacement horizontal met fin à la session (revue du lot 4, I-6) : le corps à pied, ou sa monture si ce n'est
		 * pas un poste du mod (bateau, wagonnet, cheval) ; null pour un corps assis à un poste du mod (siège d'un vaisseau qui vole,
		 * siège du monde), qui suit son poste.
		 */
		final @Nullable Entity tracked;
		/** Position horizontale de {@link #tracked} à la prise en main (revue du lot 3, M-f). */
		final double startX;
		final double startZ;
		/** Ticks d'affilée où {@link #tracked} est à plus de {@value RemoteRules#BODY_DRIFT} bloc de sa position de départ. */
		int driftTicks;
		/** Ticks d'affilée sans bilan électrique de la commande : drone que vanilla ne tique plus ({@link RemoteRules#unsimulatedTicks}). */
		int unsimulatedTicks;
		/** Portée de l'antenne qui couvre le corps, dernière envoyée au client (m, barre de signal du HUD, lot 4). */
		int range;
		/** Distance du corps à cette antenne, dernière envoyée au client (m, revue du lot 4). */
		double distance;

		Live(RemoteSession session, ServerPlayer player, ShipEntity ship, @Nullable Entity mount, AntennaLink.@Nullable Coverage coverage) {
			this.session = session;
			this.player = player;
			this.ship = ship;
			this.mount = mount;
			this.tracked = mount == null ? player : modSeat(mount) ? null : mount;
			this.startX = tracked == null ? 0.0 : tracked.getX();
			this.startZ = tracked == null ? 0.0 : tracked.getZ();
			this.range = coverage == null ? 0 : coverage.range();
			this.distance = coverage == null ? 0.0 : coverage.distance();
		}

		/**
		 * Déplacement net soutenu de l'entité suivie ({@link RemoteRules#drifted}) : plus d'un bloc à l'horizontale pendant au moins
		 * {@value RemoteRules#BODY_DRIFT_TICKS} ticks d'affilée. Relevé une fois par tick.
		 */
		boolean drifted() {
			if (tracked == null) {
				return false;
			}
			driftTicks = RemoteRules.driftTicks(driftTicks, RemoteRules.bodyMoved(startX, startZ, tracked.getX(), tracked.getZ()));
			return RemoteRules.drifted(driftTicks);
		}
	}

	/** Poste du mod (siège d'un vaisseau : le vaisseau lui-même ; siège du monde) : le corps y suit son poste, sans règle de dérive. */
	static boolean modSeat(Entity mount) {
		return mount instanceof ShipEntity || mount instanceof WorldSeatEntity;
	}

	/** Coût du dernier tick avec des sessions : tick serveur, durée, sessions vues (tests de budget). */
	public record Cost(long tick, long nanos, int sessions) {
	}

	/** Résultat d'une demande de prise en main : refus (null si acceptée). */
	public record Outcome(RemoteRules.@Nullable Refusal refusal) {
		public boolean accepted() {
			return refusal == null;
		}
	}

	private static final Map<UUID, Live> SESSIONS = new LinkedHashMap<>();
	private static Cost lastCost = new Cost(-1L, 0L, 0);
	/** Ticks serveur passés sans session : la sortie rapide (tests). */
	private static long noSessionTicks;

	private RemoteSessions() {
	}

	public static void initialize() {
		ServerTickEvents.END_SERVER_TICK.register(RemoteSessions::tick);
		RemoteBodyGuard.register();
		// Corps blessé (pas tué : la mort a son propre événement). Un coup paré au bouclier ne blesse pas.
		ServerLivingEntityEvents.AFTER_DAMAGE.register((entity, source, baseDamage, damageTaken, blocked) -> {
			if (!SESSIONS.isEmpty() && entity instanceof ServerPlayer player && damageTaken > 0.0F) {
				end(player, player.isDeadOrDying() ? RemoteEnd.DEATH : RemoteEnd.BODY_HURT);
			}
		});
		ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
			if (!SESSIONS.isEmpty() && entity instanceof ServerPlayer player) {
				end(player, RemoteEnd.DEATH);
			}
		});
		// Départ du joueur : à la déconnexion, et à tout retrait de la liste des joueurs (Fabric : PlayerList#remove).
		ServerPlayerEvents.LEAVE.register(player -> end(player, RemoteEnd.DISCONNECTED));
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> end(handler.player, RemoteEnd.DISCONNECTED));
		ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, origin, destination) -> end(player,
			RemoteEnd.DIMENSION_CHANGED));
		ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
			for (Live live : List.copyOf(SESSIONS.values())) {
				end(live, RemoteEnd.SERVER_STOPPING);
			}
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			SESSIONS.clear();
			lastCost = new Cost(-1L, 0L, 0);
		});
	}

	// --- Requêtes ----------------------------------------------------------------------------------------------

	/**
	 * API stable (Hangard) : le vaisseau est-il commandé à distance en ce moment ? Un drone commandé ne doit pas être rangé ;
	 * le ranger mettrait aussi fin à la session ({@code ShipManager#onShipUnloaded}).
	 */
	public static boolean isControlled(ShipEntity ship) {
		return !SESSIONS.isEmpty() && ship.seats().remoteId() != -1;
	}

	/** Y a-t-il au moins une session sur le serveur (garde des chemins chauds) ? */
	public static boolean isActive() {
		return !SESSIONS.isEmpty();
	}

	/** Nombre de sessions en cours. */
	public static int count() {
		return SESSIONS.size();
	}

	/** Session du joueur, ou null. */
	public static @Nullable RemoteSession sessionOf(ServerPlayer player) {
		if (SESSIONS.isEmpty()) {
			return null;
		}
		Live live = SESSIONS.get(player.getUUID());
		return live == null ? null : live.session;
	}

	/** Le joueur a-t-il une session ? */
	public static boolean hasSession(ServerPlayer player) {
		return !SESSIONS.isEmpty() && SESSIONS.containsKey(player.getUUID());
	}

	/** Drone commandé à distance par le joueur, ou null. */
	public static @Nullable ShipEntity droneOf(ServerPlayer player) {
		if (SESSIONS.isEmpty()) {
			return null;
		}
		Live live = SESSIONS.get(player.getUUID());
		return live == null || live.ship.isRemoved() ? null : live.ship;
	}

	/** Le joueur commande-t-il ce drone à distance (cette instance, et le drone le tient pour son pilote distant) ? */
	public static boolean isPilotOf(ServerPlayer player, ShipEntity ship) {
		if (SESSIONS.isEmpty()) {
			return false;
		}
		Live live = SESSIONS.get(player.getUUID());
		return live != null && live.ship == ship && !ship.isRemoved() && ship.seats().remoteId() == player.getId();
	}

	/**
	 * Poste commandé à distance par le joueur ({@link SeatSession} de la commande à distance du drone), ou null : la barre d'outils,
	 * la gâchette et le terminal du joueur sont ceux du drone pendant la session, même si son corps est assis ailleurs.
	 */
	public static @Nullable SeatSession seatSession(ServerPlayer player) {
		if (SESSIONS.isEmpty()) {
			return null;
		}
		Live live = SESSIONS.get(player.getUUID());
		if (live == null || live.ship.isRemoved()) {
			return null;
		}
		ShipBlockEntityHost host = live.ship.blockEntityHost();
		if (host == null || !(host.get(live.session.remotePos()) instanceof RemoteControlBlockEntity control)) {
			return null;
		}
		return new SeatSession(live.ship, live.session.remotePos(), host.context(), control, true);
	}

	/** Coût du dernier tick avec des sessions (tests de budget). */
	public static Cost lastCost() {
		return lastCost;
	}

	/** Ticks serveur passés par la sortie rapide, sans session (tests). */
	public static long noSessionTicks() {
		return noSessionTicks;
	}

	// --- Prise en main -----------------------------------------------------------------------------------------

	/**
	 * Le joueur demande la main du drone {@code ship} depuis sa commande à distance {@code pos} (position locale). Refus annoncé
	 * dans le chat (la même commande, déjà en main, aussi) ; début et fin dans le chat. Un joueur déjà en session sur une autre commande la quitte ({@link RemoteEnd#SWITCHED}) seulement si
	 * la nouvelle prise en main est permise ; la même commande ne change rien.
	 */
	public static Outcome take(ServerPlayer player, ShipEntity ship, BlockPos pos) {
		Live current = SESSIONS.get(player.getUUID());
		if (current != null && current.ship == ship && current.session.remotePos().equals(pos) && !ship.isRemoved()) {
			// Réponse à la liste, qui attendait (revue du lot 4) : rien ne change, les commandes sont déjà en main.
			RemoteMessages.tell(player, Component.translatable("message.spacecraft.remote.already_controlling", ship.getName()));
			return new Outcome(null);
		}
		RemoteRules.Refusal refusal = RemoteRules.refuseStart(startFacts(player, ship, pos));
		if (refusal != null) {
			// Le drone n'est nommé qu'une fois les droits établis (revue du lot 2, I-2).
			RemoteMessages.tell(player, refusal.message(ship.getName()));
			return new Outcome(refusal);
		}
		if (current != null) {
			end(current, RemoteEnd.SWITCHED);
		}
		start(player, ship, pos.immutable());
		return new Outcome(null);
	}

	/** Le joueur rend la main ; faux s'il n'avait pas de session. */
	public static boolean release(ServerPlayer player) {
		return end(player, RemoteEnd.RELEASED);
	}

	/** Faits d'une demande de prise en main (lus ici, jugés par {@link RemoteRules}). */
	static RemoteRules.StartFacts startFacts(ServerPlayer player, ShipEntity ship, BlockPos pos) {
		MinecraftServer server = player.level().getServer();
		ShipBlockEntityHost host = ship.isRemoved() || ship.isUnreadable() ? null : ship.blockEntityHost();
		boolean available = host != null && ship.level() == player.level() && !ship.isStaleCopy()
			&& !ShipRegistry.get(server).isTransitPending(ship.getUUID());
		BlockState state = available ? ship.getBlockState(pos) : null;
		RemoteControlBlockEntity control = state != null && RemoteControlBlock.isOperational(state)
			&& host.get(pos) instanceof RemoteControlBlockEntity found ? found : null;
		boolean on = control != null && control.isEnabled();
		boolean powered = on && control.isPowered();
		boolean mayPilot = ShipOwnership.mayPilot(player, ship);
		// La portée n'est mesurée que pour une commande en état de marche, d'un drone que le joueur a le droit de commander
		// (parcours des grilles de la construction).
		// Seules les antennes de l'équipage relient (revue du lot 7, I-f) : un tiers amarré n'est pas un relais.
		boolean inRange = powered && mayPilot && AntennaLink.coverage(host.context(), player.position(), player) != null;
		boolean viewReachable = viewReachable(player, ship, pos);
		int remote = ship.seats().remoteId();
		return new RemoteRules.StartFacts(RemoteSettings.enabled(), player.isAlive(), player.isSpectator(),
			ServerShipAttachments.shipOf(player) != null, available, control != null, on, powered, inRange, viewReachable, mayPilot,
			ShipOwnership.protectionActive(server), ship.owner() != null, player.getVehicle() == ship || player.getRootVehicle() == ship,
			ship.seats().controllerId() != -1, remote != -1 && remote != player.getId());
	}

	/**
	 * Le joueur peut-il voir le drone : vue déportée permise ({@code remote.far_view}), ou commande {@code pos} du drone dans la
	 * distance de vue de son corps (repli) ?
	 */
	static boolean viewReachable(ServerPlayer player, ShipEntity ship, BlockPos pos) {
		return RemoteSettings.farView() || ship.isRemoved()
			|| RemoteView.withinBodyView(player, ship.getTransform().toWorld(Vec3.atCenterOf(pos)));
	}

	private static void start(ServerPlayer player, ShipEntity ship, BlockPos pos) {
		long gameTime = ship.level().getGameTime();
		RemoteSession session = new RemoteSession(player.getUUID(), player.getId(), ship.getUUID(), ship.getId(), ship.level().dimension(), pos,
			gameTime);
		ShipBlockEntityHost host = ship.blockEntityHost();
		AntennaLink.Coverage coverage = host == null ? null : AntennaLink.coverage(host.context(), player.position(), player);
		Live live = new Live(session, player, ship, player.getVehicle(), coverage);
		SESSIONS.put(player.getUUID(), live);
		// Corps à pied lancé (glace, chute en biais, élan d'un saut) : sa vitesse horizontale est annulée, ici et chez le client (revue
		// du lot 4, I-6), pour qu'un élan d'avant la session ne l'emporte pas.
		if (player.getVehicle() == null) {
			Vec3 motion = player.getDeltaMovement();
			if (motion.x != 0.0 || motion.z != 0.0) {
				player.setDeltaMovement(0.0, motion.y, 0.0);
				if (player.connection != null) {
					player.connection.send(new ClientboundSetEntityMotionPacket(player));
				}
			}
		}
		ship.seats().setRemote(player.getId(), pos);
		// Entrée remise à zéro : ni l'entrée d'un ancien pilote ni sa file ne s'appliquent au nouveau.
		ship.control().setInput(PilotInput.ZERO, gameTime);
		// Réveillé comme à l'assise d'un pilote ; occupé dès son prochain pré-tick (chunks gardés, même endormi).
		ship.wakeUp();
		// Vue déportée (lot 3) : suivi des chunks et des entités du joueur recentré sur le drone ; puis tickets du drone posés tout de
		// suite, zone chargée à la distance de vue du joueur (un drone tout juste chargé par RemotePreload ne tique pas encore).
		if (RemoteSettings.farView()) {
			RemoteView.open(player, new ViewAnchor.Drone(ship, pos));
		}
		ship.refreshChunkTicket();
		// Vaisseau du siège du corps (assis aux commandes d'un autre vaisseau, revue du lot 2, M-2) : son entrée, gâchette comprise,
		// ne survit pas à la prise en main (sinon 0,5 s de poussée et de tir) ; l'entrée du joueur va désormais au drone.
		if (player.getVehicle() instanceof ShipEntity seatShip && seatShip != ship && seatShip.seats().controllerId() == player.getId()) {
			seatShip.control().setInput(PilotInput.ZERO, seatShip.level().getGameTime());
			EquipService.release(seatShip);
		}
		// Anticheat de vol vanilla : l'état « en l'air » du dernier paquet de position ne vaut plus pendant la session. Seulement pour
		// un corps au sol ou assis (revue du lot 2, M-1) : en l'air, une boucle prise en main, main rendue éviterait l'éjection.
		if (player.connection != null && (player.onGround() || player.isPassenger())) {
			((ServerGamePacketListenerImplAccessor) player.connection).spacecraft$setClientFloating(false);
			player.connection.resetFlyingTicks();
		}
		// Corps immobile (revue du lot 2, I-1) : objet en cours d'usage lâché, casse d'un bloc de vaisseau abandonnée.
		if (player.isUsingItem()) {
			player.stopUsingItem();
		}
		ShipBreakTracker.abort(player);
		// Écran ouvert par le corps (coffre, machine…) fermé : pas d'inventaire pendant la session (revue du lot 2, B-1) ; l'objet
		// porté rendu à l'inventaire (revue du lot 5 : aucun clic n'est plus appliqué en session, il resterait porté). Inventaire trop
		// plein pour lui (revue du lot 6, M-16) : il reste porté, jamais jeté au sol (la fermeture vanilla le lâcherait).
		ItemStack carried = player.containerMenu.getCarried();
		if (!carried.isEmpty()) {
			player.containerMenu.setCarried(ItemStack.EMPTY);
		}
		if (player.containerMenu != player.inventoryMenu) {
			player.closeContainer();
		}
		if (!carried.isEmpty()) {
			if (fits(player.getInventory(), carried)) {
				player.getInventory().placeItemBackInInventory(carried);
			} else {
				player.inventoryMenu.setCarried(carried);
			}
			player.inventoryMenu.broadcastChanges();
		}
		send(player, RemoteViewPayload.start(ship.getId(), pos, live.range, (float) live.distance));
		// Dans le chat (revue du lot 4 ; revue du lot 6, B-1 : tous les messages du chantier) : la barre d'action couvrirait le panneau.
		RemoteMessages.tell(player, Component.translatable("message.spacecraft.remote.started", ship.getName()));
		SpaceCraft.LOGGER.debug("Commande à distance : {} prend la main du vaisseau {} ({}) depuis {}", player.getScoreboardName(), ship.getId(),
			ship.getUUID(), pos.toShortString());
	}

	/**
	 * L'inventaire peut-il recevoir toute la pile {@code stack} (cases de la même sorte non pleines, main secondaire comprise, et cases
	 * vides), comme {@code Inventory#placeItemBackInInventory} la rangerait, sans rien lâcher ?
	 */
	static boolean fits(Inventory inventory, ItemStack stack) {
		int room = 0;
		int max = stack.getMaxStackSize();
		List<ItemStack> slots = inventory.getNonEquipmentItems();
		ItemStack offhand = inventory.getItem(Inventory.SLOT_OFFHAND);
		for (int i = 0; i <= slots.size(); i++) {
			ItemStack slot = i < slots.size() ? slots.get(i) : offhand;
			if (slot.isEmpty()) {
				room += i < slots.size() ? max : 0;
			} else if (stack.isStackable() && ItemStack.isSameItemSameComponents(slot, stack)) {
				room += Math.max(0, max - slot.getCount());
			}
			if (room >= stack.getCount()) {
				return true;
			}
		}
		return false;
	}

	// --- Fins --------------------------------------------------------------------------------------------------

	/** Met fin à la session du joueur, s'il en a une ; vrai si elle a pris fin. */
	public static boolean end(ServerPlayer player, RemoteEnd reason) {
		if (SESSIONS.isEmpty()) {
			return false;
		}
		Live live = SESSIONS.get(player.getUUID());
		if (live == null) {
			return false;
		}
		end(live, reason);
		return true;
	}

	/**
	 * Le drone met fin à la session qu'il porte (commande à distance retirée ou hors service : {@link RemoteEnd#CONTROL_LOST} ; pilote
	 * assis aux commandes : {@link RemoteEnd#SEATED_PILOT}) ; sans effet sans session sur lui. Sûr pendant un changement de bloc du
	 * drone : aucun bloc n'est écrit.
	 */
	public static void endShip(ShipEntity ship, RemoteEnd reason) {
		if (SESSIONS.isEmpty() || ship.seats().remoteId() == -1) {
			return;
		}
		Live live = liveOn(ship);
		if (live != null) {
			end(live, reason);
		} else {
			// Pilote distant sans session (ne devrait pas arriver) : le drone l'oublie.
			ship.seats().clearRemote();
		}
	}

	/**
	 * Pré-tick du drone ({@code SeatRights#dismountStrangers}), avant toute commande : son pilote distant a-t-il encore le droit de
	 * le piloter ({@link ShipOwnership#mayPilot}, et pas de drone sans propriétaire quand la protection est active : Q3) ? Sinon sa
	 * session finit ({@link RemoteEnd#RIGHTS_LOST}).
	 */
	public static void endIfRightsLost(ShipEntity ship) {
		int remote = ship.seats().remoteId();
		MinecraftServer server = ship.level().getServer();
		if (SESSIONS.isEmpty() || remote == -1 || server == null || !(ship.level().getEntity(remote) instanceof ServerPlayer player)) {
			return;
		}
		if (!rightsHeld(player, ship, server) && isPilotOf(player, ship)) {
			end(player, RemoteEnd.RIGHTS_LOST);
		}
	}

	/** Droit de piloter le drone à distance : {@link ShipOwnership#mayPilot}, et un propriétaire si la protection est active (Q3). */
	private static boolean rightsHeld(ServerPlayer player, ShipEntity ship, MinecraftServer server) {
		return ShipOwnership.mayPilot(player, ship) && (ship.owner() != null || !ShipOwnership.protectionActive(server));
	}

	/**
	 * Le corps {@code passenger} descend de sa monture (vaisseau ou siège du monde, {@code removePassenger} côté serveur) : sa
	 * session prend fin aussitôt ({@link RemoteEnd#MOUNT_CHANGED}, revue du lot 2, I-1). Une autre monture quittée est relevée au
	 * tick. Sans effet sans session.
	 */
	public static void onDismount(Entity passenger) {
		if (!SESSIONS.isEmpty() && passenger instanceof ServerPlayer player) {
			end(player, RemoteEnd.MOUNT_CHANGED);
		}
	}

	/** Drone retiré (détruit, déchargé, rangé, désassemblé, scindé ou fusionné, transit) : sa session prend fin. */
	public static void onShipRemoved(ShipEntity ship) {
		if (SESSIONS.isEmpty()) {
			return;
		}
		Live live = liveOn(ship);
		if (live != null) {
			end(live, RemoteEnd.DRONE_LOST);
		}
	}

	private static @Nullable Live liveOn(ShipEntity ship) {
		for (Live live : SESSIONS.values()) {
			if (live.ship == ship) {
				return live;
			}
		}
		return null;
	}

	private static void end(Live live, RemoteEnd reason) {
		if (SESSIONS.get(live.session.player()) != live) {
			return;
		}
		SESSIONS.remove(live.session.player());
		ShipEntity ship = live.ship;
		ServerPlayer player = live.player;
		BlockPos pos = live.session.remotePos();
		if (ship.seats().remoteId() == player.getId()) {
			ship.seats().clearRemote();
			// Ni l'entrée en vigueur, ni la file, ni la gâchette du pilote distant ne survivent à la session.
			ship.control().setInput(PilotInput.ZERO, ship.level().getGameTime());
		}
		EquipService.release(ship);
		boolean online = reason != RemoteEnd.DISCONNECTED && reason != RemoteEnd.SERVER_STOPPING && !player.hasDisconnected()
			&& player.connection != null;
		// Changement de drone (revue du lot 3, I-A) : la vue reste ouverte, la prise en main qui suit remplace son ancre sans repasser
		// par le corps (sinon tous les chunks oubliés puis renvoyés, et la monture du corps retirée au client).
		boolean switching = reason == RemoteEnd.SWITCHED && online && RemoteView.anchorOf(player, ViewAnchor.Kind.DRONE) != null
			&& RemoteSettings.farView();
		// Vue de caméra ouverte depuis la session (lot 6) : elle finit avec elle, avant l'ancre du drone.
		CameraViews.onRemoteSessionEnded(player, online);
		// Vue déportée fermée à chaque autre fin : suivi des chunks et des entités rendu au corps (un joueur parti n'a plus de suivi).
		if (!switching) {
			RemoteView.close(player, ViewAnchor.Kind.DRONE, online);
		}
		if (online) {
			if (!switching && player.isAlive() && player.getVehicle() == null && ServerShipAttachments.shipOf(player) == null
				&& reason != RemoteEnd.MOUNT_CHANGED && player.level() instanceof ServerLevel) {
				// Client resynchronisé à la position et au regard de son corps sur le serveur (fin d'une vue déportée). Pas pour un
				// corps assis ou attaché à un vaisseau : sa position suit déjà sa monture ou sa coque (repère local) ; ni pour un corps
				// qui descend de sa monture : la descente le place.
				player.connection.teleport(player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot());
			}
			send(player, RemoteViewPayload.end(ship.getId(), pos, reason));
			// Dans le chat, comme le début (revue du lot 4).
			RemoteMessages.tell(player, Component.translatable(reason.messageKey(), ship.getName()));
		}
		SpaceCraft.LOGGER.debug("Commande à distance : fin de la session de {} sur le vaisseau {} ({})", player.getScoreboardName(), ship.getId(),
			reason);
	}

	// --- Tick --------------------------------------------------------------------------------------------------

	private static void tick(MinecraftServer server) {
		if (SESSIONS.isEmpty()) {
			noSessionTicks++;
			// Listes d'antennes des refus ou des sessions finies : rien à retenir (revue du lot 2, M-4) ; sauf pendant une vue liée (lot
			// 6B), qui relit la liaison de sa caméra toutes les 10 ticks.
			if (!CameraViews.hasLinkedViews()) {
				AntennaLink.clearIfAny();
			}
			return;
		}
		long started = System.nanoTime();
		int sessions = SESSIONS.size();
		List<Live> ended = null;
		List<RemoteEnd> reasons = null;
		for (Live live : SESSIONS.values()) {
			RemoteEnd reason = check(server, live);
			if (reason != null) {
				if (ended == null) {
					ended = new ArrayList<>();
					reasons = new ArrayList<>();
				}
				ended.add(live);
				reasons.add(reason);
			}
		}
		if (ended != null) {
			for (int i = 0; i < ended.size(); i++) {
				end(ended.get(i), reasons.get(i));
			}
		}
		lastCost = new Cost(server.getTickCount(), System.nanoTime() - started, sessions);
	}

	/** Fin décidée pour cette session à ce tick, ou null : relevé de chaque tick, puis contrôle périodique. */
	private static @Nullable RemoteEnd check(MinecraftServer server, Live live) {
		ServerPlayer player = live.player;
		ShipEntity ship = live.ship;
		BlockPos pos = live.session.remotePos();
		boolean droneValid = !ship.isRemoved() && ship.seats().remoteId() == player.getId() && pos.equals(ship.seats().remotePos());
		boolean controlOn = false;
		boolean powerKnown = true;
		boolean controlPowered = false;
		ShipBlockEntityHost host = droneValid ? ship.blockEntityHost() : null;
		if (host != null && RemoteControlBlock.isOperational(ship.getBlockState(pos))
			&& host.get(pos) instanceof RemoteControlBlockEntity control) {
			controlOn = control.isWorking();
			// Bilan de ce tick ou du précédent ; sinon le drone n'est plus tiqué (chunk pas encore simulé) : énergie inconnue, pas perdue
			// (revue du build de la 0.3.0).
			powerKnown = control.powerResolved();
			controlPowered = control.isPowered();
		}
		live.unsimulatedTicks = RemoteRules.unsimulatedTicks(live.unsimulatedTicks, powerKnown);
		// Vue du corps relue à chaque tick (repli remote.far_view = 0 : une lecture de réglage sinon), avant la commande : un drone sorti
		// de la vue entre deux contrôles ne finit plus sur une énergie qui n'est plus résolue hors de la zone simulée.
		boolean viewReachable = !droneValid || viewReachable(player, ship, pos);
		RemoteEnd end = RemoteRules.endOnTick(new RemoteRules.TickFacts(RemoteSettings.enabled(),
			server.getPlayerList().getPlayer(live.session.player()) == player && !player.hasDisconnected(), player.isAlive(), player.isSpectator(),
			player.level() == ship.level(), player.getVehicle() == live.mount, ServerShipAttachments.shipOf(player) != null, droneValid,
			viewReachable, controlOn, live.unsimulatedTicks, controlPowered, live.drifted()));
		if (end != null) {
			return end;
		}
		syncView(live);
		if (!RemoteRules.checkDue(live.session.age(ship.level().getGameTime()))) {
			return null;
		}
		// Antenne qui couvre le corps (null : aucune) ; une portée changée, ou une distance qui a bougé d'au moins
		// RemoteViewPayload.DISTANCE_STEP m, part au client (distance et barre de signal du HUD, mesure du serveur : lot 4 et sa revue).
		AntennaLink.Coverage coverage = AntennaLink.coverage(host.context(), player.position(), player);
		RemoteEnd ended = RemoteRules.endOnCheck(new RemoteRules.CheckFacts(coverage != null, ShipOwnership.mayPilot(player, ship),
			ShipOwnership.protectionActive(server), ship.owner() != null));
		if (ended == null && coverage != null && (coverage.range() != live.range
			|| Math.abs(coverage.distance() - live.distance) >= RemoteViewPayload.DISTANCE_STEP)) {
			live.range = coverage.range();
			live.distance = coverage.distance();
			send(player, RemoteViewPayload.update(ship.getId(), pos, live.range, (float) live.distance));
		}
		return ended;
	}

	/**
	 * Vue déportée de la session accordée au réglage {@code remote.far_view} (changé en cours de session) : ouverte s'il est permis
	 * et qu'elle ne l'est pas, fermée (suivi rendu au corps) sinon.
	 */
	private static void syncView(Live live) {
		boolean far = RemoteSettings.farView();
		boolean open = RemoteView.anchorOf(live.player, ViewAnchor.Kind.DRONE) instanceof ViewAnchor.Drone drone && drone.ship() == live.ship;
		if (far && !open) {
			RemoteView.open(live.player, new ViewAnchor.Drone(live.ship, live.session.remotePos()));
		} else if (!far && open) {
			RemoteView.close(live.player, ViewAnchor.Kind.DRONE, true);
		}
	}

	private static void send(ServerPlayer player, RemoteViewPayload payload) {
		if (ServerPlayNetworking.canSend(player, RemoteViewPayload.TYPE)) {
			ServerPlayNetworking.send(player, payload);
		}
	}
}
