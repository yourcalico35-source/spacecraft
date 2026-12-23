package com.spacecraft.ship.dock;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity.TransferMode;
import com.spacecraft.content.blockentity.ship.ConnectorBlockEntity.TransferOutcome;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorEndpoint;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.link.GridLinkTable;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.TargetRights;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jspecify.annotations.Nullable;

/**
 * Transfert Vider/Recevoir des connecteurs verrouillés (P8_DESIGN §5.7 bis, 2026-10-14) : un vaisseau rempli se branche sur
 * la base et vide son stockage. Une instance par niveau, portée par {@link DockingService}, appelée à la fin de sa phase
 * ({@link DockingService#tick}) avec la table des paires actives, une fois par tick. Thread du serveur.
 *
 * <p>Pour chaque paire de deux connecteurs (les paires base/tête d'articulation sont ignorées) chargés et fonctionnels, dont
 * l'un est en mode {@link TransferMode#DRAIN} et l'autre en mode {@link TransferMode#RECEIVE} : au plus
 * {@link ShipSettings#connectorTransferPerTick} objets passent des cargos du réseau de convoyeurs <em>propre</em> au côté
 * « vider » vers les cargos du réseau propre au côté « recevoir » ({@link ConveyorNetwork#push} sur ces seuls cargos : jamais de
 * retour vers la source, rien dans les machines). Le drapeau {@code conveyors} de la paire n'est pas consulté ; le gaz n'est pas
 * concerné (déjà partagé par la réserve combinée). Débit nul ou négatif : transfert désactivé.
 *
 * <p><b>Droits.</b> Le verrouillage automatique ne contrôle pas l'équipage (un connecteur du monde ou un vaisseau en
 * verrouillage automatique consent seul) : le transfert n'a donc lieu que si le propriétaire du côté « recevoir » peut commander
 * le connecteur « vider » <em>et</em> celui du côté « vider » peut commander le connecteur « recevoir » ({@link TargetRights}
 * avec l'agent du bloc d'en face : protection, équipage, blocs sans propriétaire en multijoueur, mods de protection). Les
 * cargos sources sont de plus ceux que le propriétaire du côté « vider » peut commander, les cargos de réception ceux que le
 * propriétaire du côté « recevoir » peut commander (une grille du monde peut mêler les blocs de plusieurs joueurs). Refusé :
 * {@link TransferOutcome#REFUSED}. Droits et listes de cargos sont gardés par paire et revérifiés au plus tard tous les
 * {@value #RECHECK_TICKS} ticks, à chaque nouvelle version de la table ou quand un réseau de convoyeurs est reconstruit.
 *
 * <p><b>Ni perte ni duplication.</b> Chaque pile est d'abord poussée (copie), puis on retire de la source exactement ce que la
 * destination a pris ; le reste reste à bord. Rien ne tombe au sol. Un cargo retiré ou sous son seuil critique est écarté au
 * moment de l'usage, même s'il figure encore dans une liste gardée.
 *
 * <p><b>Coût borné.</b> Après un passage où rien n'a bougé (réception pleine, rien à transférer, aucun cargo), la paire attend
 * {@value #RETRY_TICKS} ticks avant de réessayer (l'état affiché est renoté à l'identique pendant l'attente) ; l'attente
 * repart de zéro au changement de mode d'un des deux connecteurs, de partenaire ou de réseau. Une sorte d'objet refusée n'est
 * plus poussée de tout le passage, et le parcours s'arrête après {@value #MAX_REFUSALS} refus ; il reprend au passage suivant
 * à l'emplacement suivant (curseur de la paire), pour que toutes les sortes soient essayées tour à tour.
 */
public final class ConnectorTransfer {
	/** Sortes d'objets refusées par la réception au plus par passage, avant d'arrêter le parcours. */
	static final int MAX_REFUSALS = 16;
	/** Attente (ticks) avant un nouvel essai après un passage où rien n'a bougé. */
	static final int RETRY_TICKS = 20;
	/** Droits et listes de cargos revérifiés au plus tard tous les tant de ticks. */
	static final int RECHECK_TICKS = 20;
	private static final long NEVER = Long.MIN_VALUE;

	/** Paire orientée : connecteur « vider », connecteur « recevoir ». */
	private record PairKey(GridLinkTable.Side drain, GridLinkTable.Side receive) {
	}

	/** État transitoire d'une paire « vider » → « recevoir » (oublié dès qu'elle n'est plus active ou plus dans ces modes). */
	private static final class PairState {
		final ConnectorBlockEntity drain;
		final ConnectorBlockEntity receive;
		final int drainModeVersion;
		final int receiveModeVersion;
		long seen;
		int tableVersion;
		long checkedTick = NEVER;
		boolean allowed;
		@Nullable ConveyorNetwork sourceNetwork;
		@Nullable ConveyorNetwork targetNetwork;
		List<CargoContainerBlockEntity> sources = List.of();
		List<CargoContainerBlockEntity> targets = List.of();
		long retryAt = NEVER;
		TransferOutcome drainOutcome = TransferOutcome.IDLE;
		TransferOutcome receiveOutcome = TransferOutcome.IDLE;
		int cursor;

		PairState(ConnectorBlockEntity drain, ConnectorBlockEntity receive) {
			this.drain = drain;
			this.receive = receive;
			this.drainModeVersion = drain.transferModeVersion();
			this.receiveModeVersion = receive.transferModeVersion();
		}

		boolean matches(ConnectorBlockEntity drain, ConnectorBlockEntity receive) {
			return this.drain == drain && this.receive == receive && drainModeVersion == drain.transferModeVersion()
				&& receiveModeVersion == receive.transferModeVersion();
		}
	}

	private final Map<PairKey, PairState> states = new HashMap<>();

	ConnectorTransfer() {
	}

	/** Passage du tick sur toutes les paires actives de la table du niveau (null : aucune paire). */
	void tick(ServerLevel level, @Nullable GridLinkTable table) {
		if (table == null || table.isEmpty() || ShipSettings.connectorTransferPerTick <= 0) {
			// Rien de verrouillé, ou transfert désactivé (la ligne d'état le dit, ConnectorBlockEntity#statusDetail).
			states.clear();
			return;
		}
		long now = level.getGameTime();
		for (GridLinkTable.Pair pair : table.pairs()) {
			ConnectorBlockEntity a = connectorAt(level, pair.a());
			ConnectorBlockEntity b = connectorAt(level, pair.b());
			if (a == null || b == null) {
				// Articulation, ou connecteur indisponible ce tick (la validation des liens s'en chargera).
				continue;
			}
			TransferMode modeA = a.transferMode();
			TransferMode modeB = b.transferMode();
			if (modeA == TransferMode.DRAIN && modeB == TransferMode.RECEIVE) {
				step(level, table, pair.a(), a, pair.b(), b, now);
			} else if (modeB == TransferMode.DRAIN && modeA == TransferMode.RECEIVE) {
				step(level, table, pair.b(), b, pair.a(), a, now);
			} else {
				if (modeA != TransferMode.NORMAL) {
					a.noteTransfer(TransferOutcome.WAITING, now);
				}
				if (modeB != TransferMode.NORMAL) {
					b.noteTransfer(TransferOutcome.WAITING, now);
				}
			}
		}
		if (!states.isEmpty()) {
			states.values().removeIf(state -> state.seen != now);
		}
	}

	/** Block entity de connecteur d'un côté de paire, chargée, non retirée et fonctionnelle ; sinon null. */
	private static @Nullable ConnectorBlockEntity connectorAt(ServerLevel level, GridLinkTable.Side side) {
		BlockEntity blockEntity;
		if (side.ship() != null) {
			ShipBlockEntityHost host = side.ship().isRemoved() ? null : side.ship().blockEntityHost();
			blockEntity = host == null ? null : host.get(side.pos());
		} else {
			blockEntity = level.isLoaded(side.pos()) ? level.getBlockEntity(side.pos()) : null;
		}
		return blockEntity instanceof ConnectorBlockEntity connector && !connector.isRemoved() && connector.isFunctional() ? connector : null;
	}

	/** Une paire « vider » → « recevoir » : droits, attente, puis objets déplacés ; résultat noté des deux côtés. */
	private void step(ServerLevel level, GridLinkTable table, GridLinkTable.Side drainSide, ConnectorBlockEntity drain,
			GridLinkTable.Side receiveSide, ConnectorBlockEntity receive, long now) {
		PairKey key = new PairKey(drainSide, receiveSide);
		PairState state = states.get(key);
		if (state == null || !state.matches(drain, receive)) {
			state = new PairState(drain, receive);
			states.put(key, state);
		}
		state.seen = now;
		BlockGrid sourceGrid = table.gridOf(drainSide);
		BlockGrid targetGrid = table.gridOf(receiveSide);
		if (sourceGrid == null || targetGrid == null) {
			// Grille en cours de reconstruction ou vaisseau retiré : rien ce tick (l'état affiché vieillit en « en attente »).
			return;
		}
		ConveyorNetwork sourceNetwork = sourceGrid.ownConveyorNetwork(drainSide.pos());
		ConveyorNetwork targetNetwork = targetGrid.ownConveyorNetwork(receiveSide.pos());
		if (state.checkedTick == NEVER || now - state.checkedTick >= RECHECK_TICKS || state.tableVersion != table.version()
			|| state.sourceNetwork != sourceNetwork || state.targetNetwork != targetNetwork) {
			if (!recheck(level, state, sourceNetwork, targetNetwork, table.version(), now)) {
				return;
			}
		}
		if (!state.allowed) {
			note(state, TransferOutcome.REFUSED, TransferOutcome.REFUSED, now);
			return;
		}
		if (state.retryAt != NEVER && now < state.retryAt) {
			// Attente après un passage sans objet : même état affiché, aucun parcours.
			note(state, state.drainOutcome, state.receiveOutcome, now);
			return;
		}
		List<CargoContainerBlockEntity> sources = available(state.sources);
		List<CargoContainerBlockEntity> targets = available(state.targets);
		TransferOutcome drainOutcome;
		TransferOutcome receiveOutcome;
		if (sources.isEmpty()) {
			drainOutcome = TransferOutcome.NO_CARGO;
			receiveOutcome = targets.isEmpty() ? TransferOutcome.NO_CARGO : TransferOutcome.NO_PARTNER_CARGO;
		} else if (targets.isEmpty()) {
			drainOutcome = TransferOutcome.NO_PARTNER_CARGO;
			receiveOutcome = TransferOutcome.NO_CARGO;
		} else {
			drainOutcome = move(state, sources, targets, ShipSettings.connectorTransferPerTick);
			receiveOutcome = drainOutcome;
		}
		state.retryAt = drainOutcome == TransferOutcome.MOVED ? NEVER : now + RETRY_TICKS;
		note(state, drainOutcome, receiveOutcome, now);
	}

	private static void note(PairState state, TransferOutcome drainOutcome, TransferOutcome receiveOutcome, long now) {
		state.drainOutcome = drainOutcome;
		state.receiveOutcome = receiveOutcome;
		state.drain.noteTransfer(drainOutcome, now);
		state.receive.noteTransfer(receiveOutcome, now);
	}

	/**
	 * Droits croisés des deux connecteurs et listes de cargos permis de chaque côté ; faux (rien de noté) si un connecteur n'a
	 * pas encore de grille. Un changement de réseau relance aussitôt un essai.
	 */
	private static boolean recheck(ServerLevel level, PairState state, @Nullable ConveyorNetwork sourceNetwork,
			@Nullable ConveyorNetwork targetNetwork, int tableVersion, long now) {
		GridContext drainContext = state.drain.gridContext();
		GridContext receiveContext = state.receive.gridContext();
		if (drainContext == null || receiveContext == null) {
			return false;
		}
		TargetRights drainRights = new TargetRights(new Agent.BlockAgent(state.drain), level);
		TargetRights receiveRights = new TargetRights(new Agent.BlockAgent(state.receive), level);
		state.allowed = receiveRights.allows(drainContext, state.drain) && drainRights.allows(receiveContext, state.receive);
		if (state.allowed) {
			state.sources = cargos(sourceNetwork, drainRights, Set.of());
			Set<CargoContainerBlockEntity> sourceSet = Collections.newSetFromMap(new IdentityHashMap<>());
			sourceSet.addAll(state.sources);
			// Même réseau des deux côtés (ne devrait pas arriver : deux grilles distinctes) : un cargo n'est jamais sa propre destination.
			state.targets = targetNetwork == sourceNetwork ? List.of() : cargos(targetNetwork, receiveRights, sourceSet);
		} else {
			state.sources = List.of();
			state.targets = List.of();
		}
		if (state.sourceNetwork != sourceNetwork || state.targetNetwork != targetNetwork) {
			state.retryAt = NEVER;
		}
		state.sourceNetwork = sourceNetwork;
		state.targetNetwork = targetNetwork;
		state.tableVersion = tableVersion;
		state.checkedTick = now;
		return true;
	}

	/** Cargos d'un réseau (non retirés, avec des emplacements) que l'auteur {@code rights} peut commander, hors {@code excluded}. */
	private static List<CargoContainerBlockEntity> cargos(@Nullable ConveyorNetwork network, TargetRights rights,
			Set<CargoContainerBlockEntity> excluded) {
		if (network == null) {
			return List.of();
		}
		List<CargoContainerBlockEntity> cargos = new ArrayList<>();
		for (ConveyorEndpoint endpoint : network.endpoints()) {
			if (!(endpoint instanceof CargoContainerBlockEntity cargo) || cargo.isRemoved() || excluded.contains(cargo)
				|| cargo.conveyorInventory().getContainerSize() <= 0) {
				continue;
			}
			GridContext context = cargo.gridContext();
			if (context != null && rights.allows(context, cargo)) {
				cargos.add(cargo);
			}
		}
		return cargos;
	}

	/** Cargos disponibles au moment de l'usage : non retirés, fonctionnels (P4), dans un chunk accessible ({@code isContentSaved}). */
	private static List<CargoContainerBlockEntity> available(List<CargoContainerBlockEntity> cargos) {
		List<CargoContainerBlockEntity> available = new ArrayList<>(cargos.size());
		for (CargoContainerBlockEntity cargo : cargos) {
			if (!cargo.isRemoved() && cargo.isFunctional() && cargo.isContentSaved()) {
				available.add(cargo);
			}
		}
		return available;
	}

	/**
	 * Déplace au plus {@code budget} objets des emplacements extractibles de {@code sources} vers {@code targets}, en partant du
	 * curseur de la paire et en faisant le tour de tous les emplacements au plus une fois ; le curseur est remis là où le
	 * parcours s'est arrêté (budget atteint ou trop de refus).
	 */
	private static TransferOutcome move(PairState state, List<CargoContainerBlockEntity> sources, List<CargoContainerBlockEntity> targets,
			int budget) {
		int total = 0;
		for (CargoContainerBlockEntity cargo : sources) {
			total += cargo.conveyorInventory().getContainerSize();
		}
		if (total == 0) {
			return TransferOutcome.IDLE;
		}
		int start = Math.floorMod(state.cursor, total);
		// Position de départ : (cargo, emplacement) de l'indice global « start ».
		int cargoIndex = 0;
		int slot = start;
		while (slot >= sources.get(cargoIndex).conveyorInventory().getContainerSize()) {
			slot -= sources.get(cargoIndex).conveyorInventory().getContainerSize();
			cargoIndex++;
		}
		ConveyorNetwork receiving = new ConveyorNetwork(List.<ConveyorEndpoint>copyOf(targets));
		List<ItemStack> refused = new ArrayList<>();
		int moved = 0;
		boolean pending = false;
		int step = 0;
		for (; step < total && moved < budget && refused.size() < MAX_REFUSALS; step++) {
			CargoContainerBlockEntity cargo = sources.get(cargoIndex);
			Container inventory = cargo.conveyorInventory();
			ItemStack stack = inventory.getItem(slot);
			if (!stack.isEmpty() && cargo.canConveyorExtract(slot)) {
				pending = true;
				if (!isRefused(refused, stack)) {
					int wanted = Math.min(stack.getCount(), budget - moved);
					// Pousse une copie ; ne retire de la source que ce que la réception a effectivement pris.
					ItemStack rest = receiving.push(stack.copyWithCount(wanted), null);
					int placed = wanted - rest.getCount();
					if (placed > 0) {
						ItemStack taken = inventory.removeItem(slot, placed);
						if (taken.getCount() != placed) {
							// Impossible : la source n'est jamais une destination et la pile lue en contenait assez.
							SpaceCraft.LOGGER.error("Transfert de connecteur : {} objet(s) placé(s) mais {} retiré(s) du cargo en {}", placed,
								taken.getCount(), cargo.gridPos().toShortString());
						}
						moved += placed;
					}
					if (!rest.isEmpty()) {
						refused.add(rest.copyWithCount(1));
					}
				}
			}
			slot++;
			if (slot >= inventory.getContainerSize()) {
				slot = 0;
				cargoIndex = (cargoIndex + 1) % sources.size();
			}
		}
		// Arrêt sur le budget ou les refus : reprise ici au passage suivant ; tour complet : même départ.
		state.cursor = step < total ? (start + step) % total : start;
		if (moved > 0) {
			return TransferOutcome.MOVED;
		}
		return pending ? TransferOutcome.FULL : TransferOutcome.IDLE;
	}

	private static boolean isRefused(List<ItemStack> refused, ItemStack stack) {
		for (ItemStack candidate : refused) {
			if (ItemStack.isSameItemSameComponents(candidate, stack)) {
				return true;
			}
		}
		return false;
	}
}
