package com.spacecraft.grid.conveyor;

import com.spacecraft.SpaceCraft;
import com.spacecraft.access.AccessRules;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.gas.GasNode;
import com.spacecraft.grid.gas.GasPool;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jspecify.annotations.Nullable;

/**
 * Réseau de convoyeurs d'une grille : ensemble des inventaires reliés par des tubes, des jonctions
 * ou par contact direct. Comme dans Space Engineers, les transferts sont instantanés à l'échelle
 * du réseau (pas d'objets en transit) ; la cadence est fixée par les machines qui l'appellent. Les gaz des nœuds reliés
 * (réservoirs, tampons des générateurs) forment une réserve commune, {@link #gas()} (P5).
 *
 * <p><b>Propriété</b> (docs/OWNERSHIP.md) : une grille du monde peut mêler les blocs de plusieurs joueurs (un tube et un cargo
 * collés contre la base d'un autre). Un échange n'a lieu qu'entre un <em>acteur</em> (le bloc qui tire ou pousse : machine,
 * réacteur, arme, outil de vaisseau) et les inventaires de propriétaires alliés ({@link ExchangeRights}) : même propriétaire,
 * même équipe vanilla, ou inventaire public. Acteur absent (appel interne déjà contrôlé, tests) : aucun filtre. Protection
 * inactive (solo) : aucun filtre.
 *
 * <p><b>Puits</b> ({@link ConveyorSink}, connecteur en mode Éjecter) : dernier recours de {@link #push}, après les deux passes sur
 * les cargos ; jamais une source. <b>Trieur</b> : bloc frontière qui sépare deux réseaux ({@code ConveyorConnectable#isConveyorBoundary})
 * et fait passer lui-même des objets de l'un à l'autre ({@link #moveTo}). Seule une demande explicite le traverse ({@link #request}, file
 * d'un assembleur), si ses réglages le permettent ({@link ConveyorGate}).
 */
public final class ConveyorNetwork {
	private final List<ConveyorEndpoint> endpoints;
	private final List<GasNode> gasNodes;
	private final List<ConveyorSink> sinks;
	private final List<ConveyorGate> gates;
	private final GasPool gas;

	/** Réseaux voisins fouillés au plus par une demande ({@link #request}) : borne le parcours d'une base pleine de trieurs. */
	public static final int MAX_REQUEST_NETWORKS = 64;

	/**
	 * Résultat d'un passage de {@link #moveTo} : objets passés, cause des refus de l'avant ({@link Blockage#NONE} : aucun), et curseur
	 * de reprise du passage suivant.
	 */
	public record MoveResult(int moved, Blockage blockage, int cursor) {
		/** L'avant a-t-il refusé des objets ? */
		public boolean refused() {
			return blockage != Blockage.NONE;
		}
	}

	/** Pourquoi l'avant a refusé des objets pendant un passage de {@link #moveTo}. */
	public enum Blockage {
		/** Aucun refus. */
		NONE,
		/** Des destinations existent, mais pleines (ou puits momentanément indisponible : port obstrué, verrouillé…). */
		FULL,
		/** Aucune destination à l'avant : ni inventaire permis qui accepte ces objets, ni puits en service. */
		NO_DESTINATION,
		/** Puits en service dont la réserve de débit est épuisée pour l'instant : l'avant reprendra seul. */
		PACED
	}

	public ConveyorNetwork(List<ConveyorEndpoint> endpoints) {
		this(endpoints, List.of());
	}

	public ConveyorNetwork(List<ConveyorEndpoint> endpoints, List<? extends GasNode> gasNodes) {
		this(endpoints, gasNodes, List.of());
	}

	public ConveyorNetwork(List<ConveyorEndpoint> endpoints, List<? extends GasNode> gasNodes, List<? extends ConveyorSink> sinks) {
		this(endpoints, gasNodes, sinks, List.of());
	}

	public ConveyorNetwork(List<ConveyorEndpoint> endpoints, List<? extends GasNode> gasNodes, List<? extends ConveyorSink> sinks,
		Collection<? extends ConveyorGate> gates) {
		this.endpoints = List.copyOf(endpoints);
		this.gasNodes = List.copyOf(gasNodes);
		this.sinks = List.copyOf(sinks);
		this.gates = List.copyOf(gates);
		this.gas = gasNodes.isEmpty() ? GasPool.empty() : new GasPool(gasNodes);
	}

	/**
	 * Réseau combiné de réseaux reliés par des connecteurs verrouillés (P8_DESIGN §5.7) : extrémités, nœuds de gaz, puits et
	 * passages concaténés, dans l'ordre des réseaux ({@code ConveyorLinks}).
	 */
	public static ConveyorNetwork combine(List<ConveyorNetwork> networks) {
		List<ConveyorEndpoint> endpoints = new ArrayList<>();
		List<GasNode> gasNodes = new ArrayList<>();
		List<ConveyorSink> sinks = new ArrayList<>();
		Set<ConveyorGate> gates = new LinkedHashSet<>();
		for (ConveyorNetwork network : networks) {
			endpoints.addAll(network.endpoints);
			gasNodes.addAll(network.gasNodes);
			sinks.addAll(network.sinks);
			gates.addAll(network.gates);
		}
		return new ConveyorNetwork(endpoints, gasNodes, sinks, gates);
	}

	/** Puits reliés (connecteurs en mode Éjecter), dans l'ordre du parcours. */
	public List<ConveyorSink> sinks() {
		return sinks;
	}

	/** Passages vers les réseaux voisins (trieurs qui touchent ce réseau), sans doublon. */
	public List<ConveyorGate> gates() {
		return gates;
	}

	/** Gaz du réseau : vue transitoire sur les réservoirs et tampons reliés. */
	public GasPool gas() {
		return gas;
	}

	/** Nœuds de gaz reliés (réservoirs, tampons des générateurs). */
	public List<GasNode> gasNodes() {
		return gasNodes;
	}

	/** Inventaires reliés, dans l'ordre du parcours. */
	public List<ConveyorEndpoint> endpoints() {
		return endpoints;
	}

	/**
	 * Faux pour une block entity retirée ou déchargée : une grille en attente de reconstruction peut
	 * encore la référencer, et y déposer ou y prendre des objets les perdrait ou les dupliquerait. Faux aussi dès que son chunk
	 * n'est plus accessible ({@link SEBlockEntity#isContentSaved}), et sous le seuil critique (P4) : un cargo ou une machine
	 * incomplet reste un nœud du réseau mais n'échange rien.
	 */
	private static boolean available(Object node) {
		return (!(node instanceof BlockEntity blockEntity) || !blockEntity.isRemoved())
			&& (!(node instanceof SEBlockEntity seBlockEntity) || seBlockEntity.isFunctional() && seBlockEntity.isContentSaved());
	}

	/**
	 * Tire jusqu'à {@code max} objets acceptés par {@code filter} depuis les emplacements
	 * extractibles des autres inventaires, directement dans la plage [from, to) de {@code target}.
	 * Seul ce qui a la place d'entrer est retiré : rien ne se perd. Acteur : le demandeur, sinon la cible, si c'est un bloc du
	 * mod ({@link #actorOf}).
	 *
	 * @param requester inventaire demandeur, exclu des sources
	 * @return nombre d'objets déplacés
	 */
	public int pull(Predicate<ItemStack> filter, int max, @Nullable ConveyorEndpoint requester, Container target, int from, int to) {
		return pull(filter, max, requester, actorOf(requester, target), target, from, to);
	}

	/**
	 * Comme {@link #pull(Predicate, int, ConveyorEndpoint, Container, int, int)}, au nom de {@code actor} : seuls les inventaires
	 * de propriétaires alliés à celui de l'acteur sont des sources (null : aucun filtre).
	 */
	public int pull(Predicate<ItemStack> filter, int max, @Nullable ConveyorEndpoint requester, @Nullable SEBlockEntity actor, Container target,
		int from, int to) {
		ExchangeRights rights = ExchangeRights.of(actor);
		int moved = 0;
		for (ConveyorEndpoint endpoint : endpoints) {
			if (endpoint == requester || !available(endpoint) || rights != null && !rights.allows(endpoint)) {
				continue;
			}
			Container source = endpoint.conveyorInventory();
			for (int slot = 0; slot < source.getContainerSize() && moved < max; slot++) {
				ItemStack stack = source.getItem(slot);
				if (stack.isEmpty() || !endpoint.canConveyorExtract(slot) || !filter.test(stack)) {
					continue;
				}
				int count = Math.min(Math.min(stack.getCount(), max - moved), ItemTransfer.spaceFor(target, from, to, stack));
				if (count <= 0) {
					continue;
				}
				ItemStack taken = source.removeItem(slot, count);
				ItemStack rest = ItemTransfer.insert(target, from, to, taken);
				if (!rest.isEmpty()) {
					// Ne devrait pas arriver (place vérifiée) : on rend le reste à sa source.
					restore(source, slot, rest);
				}
				moved += taken.getCount() - rest.getCount();
			}
			if (moved >= max) {
				break;
			}
		}
		return moved;
	}

	/**
	 * Demande d'un objet aux réseaux voisins, à travers les passages ({@link ConveyorGate} : trieurs) qui laissent passer {@code item},
	 * de proche en proche et du plus près au plus loin, dans un sens comme dans l'autre : jusqu'à {@code max} objets acceptés par
	 * {@code filter}, mis directement dans la plage [from, to) de {@code target}, comme {@link #pull}. Ce réseau-ci n'est pas sollicité
	 * (à faire avant, par {@code pull}). Un passage dont le propriétaire n'est pas allié à celui de {@code requester} reste fermé, et les
	 * inventaires suivent les droits d'échange du demandeur. Au plus {@value #MAX_REQUEST_NETWORKS} réseaux fouillés ; un passage qui
	 * n'accepte pas l'objet ne compte pas.
	 *
	 * @param item objet demandé : c'est lui que les filtres jugent ; {@code filter} précise l'ingrédient (composants)
	 * @return nombre d'objets déplacés
	 */
	public int request(Item item, Predicate<ItemStack> filter, int max, ConveyorEndpoint requester, Container target, int from, int to) {
		if (gates.isEmpty() || max <= 0) {
			return 0;
		}
		SEBlockEntity actor = actorOf(requester, target);
		ExchangeRights rights = ExchangeRights.of(actor);
		Predicate<ItemStack> wanted = stack -> stack.is(item) && filter.test(stack);
		Set<ConveyorNetwork> seen = Collections.newSetFromMap(new IdentityHashMap<>());
		ArrayDeque<ConveyorNetwork> queue = new ArrayDeque<>();
		seen.add(this);
		queue.add(this);
		int moved = 0;
		int searched = 0;
		while (!queue.isEmpty()) {
			ConveyorNetwork current = queue.poll();
			for (ConveyorGate gate : current.gates) {
				if (!available(gate) || rights != null && !rights.allows(gate)) {
					continue;
				}
				ConveyorNetwork other = gate.across(current, item);
				if (other == null || !seen.add(other)) {
					continue;
				}
				if (++searched > MAX_REQUEST_NETWORKS) {
					return moved;
				}
				moved += other.pull(wanted, max - moved, requester, actor, target, from, to);
				if (moved >= max) {
					return moved;
				}
				queue.add(other);
			}
		}
		return moved;
	}

	/**
	 * Pousse un objet vers les emplacements qui acceptent les dépôts du réseau (cargos), en
	 * complétant d'abord les piles existantes, puis, en dernier recours, vers les puits ({@link ConveyorSink} : connecteur en mode
	 * Éjecter). Ne modifie pas {@code stack}. Acteur : la source, si c'est un bloc du mod.
	 *
	 * @param source inventaire d'origine, exclu des destinations
	 * @return ce qui n'a trouvé aucune place
	 */
	public ItemStack push(ItemStack stack, @Nullable ConveyorEndpoint source) {
		return push(stack, source, source instanceof SEBlockEntity blockEntity ? blockEntity : null);
	}

	/**
	 * Comme {@link #push(ItemStack, ConveyorEndpoint)}, au nom de {@code actor} : seuls les inventaires de propriétaires alliés à
	 * celui de l'acteur reçoivent (null : aucun filtre).
	 */
	public ItemStack push(ItemStack stack, @Nullable ConveyorEndpoint source, @Nullable SEBlockEntity actor) {
		ExchangeRights rights = ExchangeRights.of(actor);
		ItemStack rest = stack.copy();
		for (int pass = 0; pass < 2 && !rest.isEmpty(); pass++) {
			boolean mergeOnly = pass == 0;
			for (ConveyorEndpoint endpoint : endpoints) {
				if (endpoint == source || rest.isEmpty() || !available(endpoint) || rights != null && !rights.allows(endpoint)) {
					continue;
				}
				Container container = endpoint.conveyorInventory();
				for (int slot = 0; slot < container.getContainerSize() && !rest.isEmpty(); slot++) {
					ItemStack current = container.getItem(slot);
					boolean candidate = mergeOnly ? !current.isEmpty() && ItemStack.isSameItemSameComponents(current, rest) : current.isEmpty();
					if (candidate && endpoint.canConveyorInsert(slot, rest)) {
						rest = ItemTransfer.insert(container, slot, slot + 1, rest);
					}
				}
			}
		}
		// Les cargos d'abord, l'éjection ensuite ; un puits sans place n'est pas sollicité.
		for (int index = 0; index < sinks.size() && !rest.isEmpty(); index++) {
			ConveyorSink sink = sinks.get(index);
			if (sink == source || !available(sink) || rights != null && !rights.allows(sink) || sink.conveyorSinkRoom() <= 0) {
				continue;
			}
			rest = sink.acceptFromConveyor(rest);
		}
		return rest;
	}

	/**
	 * Simulation de {@link #push} (P9, lot 3 : « réseau d'abord » de la foreuse de vaisseau, place d'une meuleuse) : ce que
	 * chaque pile laisserait si on les poussait l'une après l'autre, dans l'ordre, sans rien modifier. Même parcours et mêmes
	 * règles que {@code push} (piles existantes puis emplacements vides, {@code canConveyorInsert}, {@code canPlaceItem},
	 * limites de pile, puis place des puits) ; les emplacements déjà remplis et la place des puits déjà prise par une pile précédente
	 * de la liste sont pris en compte.
	 *
	 * @return une copie du reste de chaque pile, dans l'ordre (vide si elle entre en entier)
	 */
	public List<ItemStack> simulatePush(List<ItemStack> stacks, @Nullable ConveyorEndpoint source) {
		return simulatePush(stacks, source, source instanceof SEBlockEntity blockEntity ? blockEntity : null);
	}

	/** Comme {@link #simulatePush(List, ConveyorEndpoint)}, au nom de {@code actor} (mêmes destinations que {@link #push}). */
	public List<ItemStack> simulatePush(List<ItemStack> stacks, @Nullable ConveyorEndpoint source, @Nullable SEBlockEntity actor) {
		ExchangeRights rights = ExchangeRights.of(actor);
		// Emplacements touchés par la simulation : (indice d'extrémité << 32 | emplacement) → contenu simulé.
		Long2ObjectOpenHashMap<ItemStack> overlay = new Long2ObjectOpenHashMap<>();
		// Place des puits déjà prise par la simulation (par indice de puits).
		int[] sinkTaken = new int[sinks.size()];
		List<ItemStack> rests = new ArrayList<>(stacks.size());
		for (ItemStack stack : stacks) {
			ItemStack rest = stack.copy();
			for (int pass = 0; pass < 2 && !rest.isEmpty(); pass++) {
				boolean mergeOnly = pass == 0;
				for (int index = 0; index < endpoints.size() && !rest.isEmpty(); index++) {
					ConveyorEndpoint endpoint = endpoints.get(index);
					if (endpoint == source || !available(endpoint) || rights != null && !rights.allows(endpoint)) {
						continue;
					}
					Container container = endpoint.conveyorInventory();
					for (int slot = 0; slot < container.getContainerSize() && !rest.isEmpty(); slot++) {
						long key = ((long) index << 32) | (slot & 0xFFFFFFFFL);
						ItemStack current = overlay.containsKey(key) ? overlay.get(key) : container.getItem(slot);
						boolean candidate = mergeOnly ? !current.isEmpty() && ItemStack.isSameItemSameComponents(current, rest) : current.isEmpty();
						if (!candidate || !endpoint.canConveyorInsert(slot, rest)) {
							continue;
						}
						int limit = container.getMaxStackSize(rest);
						if (current.isEmpty()) {
							if (!container.canPlaceItem(slot, rest)) {
								continue;
							}
							int moved = Math.min(rest.getCount(), limit);
							overlay.put(key, rest.copyWithCount(moved));
							rest.shrink(moved);
						} else {
							int moved = Math.min(rest.getCount(), Math.min(limit, current.getMaxStackSize()) - current.getCount());
							if (moved > 0) {
								overlay.put(key, current.copyWithCount(current.getCount() + moved));
								rest.shrink(moved);
							}
						}
					}
				}
			}
			for (int index = 0; index < sinks.size() && !rest.isEmpty(); index++) {
				ConveyorSink sink = sinks.get(index);
				if (sink == source || !available(sink) || rights != null && !rights.allows(sink)) {
					continue;
				}
				int moved = Math.min(rest.getCount(), Math.max(0, sink.conveyorSinkRoom() - sinkTaken[index]));
				if (moved > 0) {
					sinkTaken[index] += moved;
					rest.shrink(moved);
				}
			}
			rests.add(rest);
		}
		return rests;
	}

	/** Comme {@link #moveTo(ConveyorNetwork, Predicate, int, int, SEBlockEntity, int)}, en partant du premier emplacement. */
	public MoveResult moveTo(ConveyorNetwork front, Predicate<ItemStack> filter, int max, int maxRefusals, @Nullable SEBlockEntity actor) {
		return moveTo(front, filter, max, maxRefusals, actor, 0);
	}

	/**
	 * Trieur de convoyeurs : fait passer de ce réseau (l'arrière) vers {@code front} (l'avant) au plus {@code max} objets acceptés par
	 * {@code filter}. Sources : les inventaires extractibles de ce réseau, disponibles, permis à {@code actor} ({@link ExchangeRights})
	 * et <em>absents de l'avant</em> (comparés par identité : une vue combinée à travers un connecteur verrouillé peut mettre un cargo
	 * des deux côtés ; il n'est alors jamais une source). Chaque pile est d'abord poussée en copie vers l'avant ({@link #push} : cargos,
	 * puis puits), puis on retire de la source exactement ce que l'avant a pris : ni perte, ni duplication. Une sorte refusée par
	 * l'avant n'est plus essayée de tout le passage, et le passage s'arrête après {@code maxRefusals} refus. Les puits ne sont jamais
	 * des sources. Même réseau des deux côtés : rien.
	 *
	 * <p>Le passage part de l'emplacement {@code cursor} (indice global sur les emplacements des sources, dans l'ordre) et fait le tour
	 * au plus une fois ; le curseur rendu est l'emplacement où il s'est arrêté (budget atteint ou trop de refus), ou le même départ
	 * après un tour complet : des sortes refusées en tête n'affament pas celles qui suivent (comme {@code ConnectorTransfer}).
	 */
	public MoveResult moveTo(ConveyorNetwork front, Predicate<ItemStack> filter, int max, int maxRefusals, @Nullable SEBlockEntity actor,
		int cursor) {
		if (front == this || max <= 0) {
			return new MoveResult(0, Blockage.NONE, cursor);
		}
		Set<ConveyorEndpoint> frontEndpoints = Collections.newSetFromMap(new IdentityHashMap<>());
		frontEndpoints.addAll(front.endpoints);
		ExchangeRights rights = ExchangeRights.of(actor);
		List<ConveyorEndpoint> sources = new ArrayList<>();
		int total = 0;
		for (ConveyorEndpoint endpoint : endpoints) {
			if (frontEndpoints.contains(endpoint) || !available(endpoint) || rights != null && !rights.allows(endpoint)) {
				continue;
			}
			int size = endpoint.conveyorInventory().getContainerSize();
			if (size > 0) {
				sources.add(endpoint);
				total += size;
			}
		}
		if (total == 0) {
			return new MoveResult(0, Blockage.NONE, 0);
		}
		int start = Math.floorMod(cursor, total);
		int sourceIndex = 0;
		int slot = start;
		while (slot >= sources.get(sourceIndex).conveyorInventory().getContainerSize()) {
			slot -= sources.get(sourceIndex).conveyorInventory().getContainerSize();
			sourceIndex++;
		}
		List<ItemStack> refused = new ArrayList<>();
		int moved = 0;
		int step = 0;
		for (; step < total && moved < max && refused.size() < maxRefusals; step++) {
			ConveyorEndpoint endpoint = sources.get(sourceIndex);
			Container source = endpoint.conveyorInventory();
			ItemStack stack = source.getItem(slot);
			if (!stack.isEmpty() && endpoint.canConveyorExtract(slot) && filter.test(stack) && !isRefused(refused, stack)) {
				int wanted = Math.min(stack.getCount(), max - moved);
				ItemStack rest = front.push(stack.copyWithCount(wanted), null, actor);
				int placed = wanted - rest.getCount();
				if (placed > 0) {
					ItemStack taken = source.removeItem(slot, placed);
					if (taken.getCount() != placed) {
						// Impossible : la source n'est jamais une destination et la pile lue en contenait assez.
						SpaceCraft.LOGGER.error("Trieur : {} objet(s) placé(s) à l'avant mais {} retiré(s) de la source", placed, taken.getCount());
					}
					moved += placed;
				}
				if (!rest.isEmpty()) {
					refused.add(rest.copyWithCount(1));
				}
			}
			slot++;
			if (slot >= source.getContainerSize()) {
				slot = 0;
				sourceIndex = (sourceIndex + 1) % sources.size();
			}
		}
		// Arrêt sur le budget ou les refus : reprise ici au passage suivant ; tour complet : même départ.
		int next = step < total ? (start + step) % total : start;
		return new MoveResult(moved, refused.isEmpty() ? Blockage.NONE : front.blockage(refused, rights), next);
	}

	/**
	 * Cause des refus de ce réseau (l'avant d'un trieur) pour les sortes {@code refused} : puits en service à la réserve épuisée
	 * ({@link Blockage#PACED}), sinon destinations pleines ({@link Blockage#FULL}) s'il existe un puits en service ou un inventaire
	 * permis qui accepte l'une de ces sortes dans au moins un emplacement, sinon {@link Blockage#NO_DESTINATION}.
	 */
	private Blockage blockage(List<ItemStack> refused, @Nullable ExchangeRights rights) {
		boolean destination = false;
		for (ConveyorSink sink : sinks) {
			if (!available(sink) || rights != null && !rights.allows(sink) || !sink.conveyorSinkEnabled()) {
				continue;
			}
			if (sink.conveyorSinkThrottled()) {
				return Blockage.PACED;
			}
			destination = true;
		}
		if (destination) {
			return Blockage.FULL;
		}
		for (ConveyorEndpoint endpoint : endpoints) {
			if (!available(endpoint) || rights != null && !rights.allows(endpoint)) {
				continue;
			}
			Container container = endpoint.conveyorInventory();
			for (int slot = 0; slot < container.getContainerSize(); slot++) {
				for (ItemStack kind : refused) {
					if (endpoint.canConveyorInsert(slot, kind) && container.canPlaceItem(slot, kind)) {
						return Blockage.FULL;
					}
				}
			}
		}
		return Blockage.NO_DESTINATION;
	}

	private static boolean isRefused(List<ItemStack> refused, ItemStack stack) {
		for (ItemStack candidate : refused) {
			if (ItemStack.isSameItemSameComponents(candidate, stack)) {
				return true;
			}
		}
		return false;
	}

	/** Acteur d'un tirage : le demandeur s'il est un bloc du mod, sinon la cible qui reçoit (arme, tampon d'un outil). */
	private static @Nullable SEBlockEntity actorOf(@Nullable ConveyorEndpoint requester, Container target) {
		if (requester instanceof SEBlockEntity blockEntity) {
			return blockEntity;
		}
		return target instanceof SEBlockEntity blockEntity ? blockEntity : null;
	}

	/**
	 * Droit d'échange d'un acteur avec les inventaires du réseau, pour un appel : inventaire public, même propriétaire ou même
	 * équipe vanilla ({@link AccessRules#ownersAllied}) ; un acteur sans propriétaire n'échange qu'avec les inventaires publics.
	 * Réponses gardées par propriétaire le temps de l'appel. Null : aucun filtre (pas d'acteur, ou protection inactive).
	 */
	static final class ExchangeRights {
		private final Level level;
		private final @Nullable UUID owner;
		private final @Nullable String ownerName;
		private @Nullable Map<UUID, Boolean> others;

		private ExchangeRights(Level level, @Nullable UUID owner, @Nullable String ownerName) {
			this.level = level;
			this.owner = owner;
			this.ownerName = ownerName;
		}

		static @Nullable ExchangeRights of(@Nullable SEBlockEntity actor) {
			Level level = actor == null ? null : actor.getLevel();
			if (level == null || level.isClientSide() || !AccessRules.active(level.getServer())) {
				return null;
			}
			return new ExchangeRights(level, AccessRules.ownerOf(actor), AccessRules.ownerNameOf(actor));
		}

		/** Droit sur un inventaire ou un puits du réseau ; un nœud qui n'est pas un bloc du mod est libre. */
		boolean allows(Object node) {
			if (!(node instanceof SEBlockEntity blockEntity)) {
				return true;
			}
			UUID other = AccessRules.ownerOf(blockEntity);
			if (other == null || other.equals(owner)) {
				return true;
			}
			if (owner == null) {
				return false;
			}
			if (others == null) {
				others = new HashMap<>(4);
			}
			Boolean known = others.get(other);
			if (known == null) {
				known = AccessRules.ownersAllied(level, owner, ownerName, other, AccessRules.ownerNameOf(blockEntity));
				others.put(other, known);
			}
			return known;
		}
	}

	private static void restore(Container source, int slot, ItemStack rest) {
		ItemStack current = source.getItem(slot);
		if (current.isEmpty()) {
			source.setItem(slot, rest);
		} else {
			current.grow(rest.getCount());
			source.setChanged();
		}
	}
}
