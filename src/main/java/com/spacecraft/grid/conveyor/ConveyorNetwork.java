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
 * (réservoirs, tampons des générateurs) forment une réserve commune, {@link #gas()} (P5), dont chaque bloc ne voit que ce que ses
 * droits lui ouvrent ({@link #gasFor}).
 *
 * <p><b>Propriété</b> (docs/OWNERSHIP.md) : une grille du monde peut mêler les blocs de plusieurs joueurs (un tube et un cargo
 * collés contre la base d'un autre). Un échange n'a lieu qu'entre un <em>acteur</em> (le bloc qui tire ou pousse : machine,
 * réacteur, arme, outil de vaisseau) et les inventaires de propriétaires alliés ({@link ExchangeRights}) : même propriétaire,
 * même équipe vanilla, ou inventaire public. Acteur absent (appel interne déjà contrôlé, tests) : aucun filtre. Protection
 * inactive (solo) : aucun filtre. Même règle pour les gaz ({@link #gasFor}).
 *
 * <p><b>Puits</b> ({@link ConveyorSink}, connecteur en mode Éjecter) : dernier recours de {@link #push}, après les deux passes sur
 * les cargos ; jamais une source. Il détruit : dans le doute, rien ne lui est donné et les objets attendent. Il ne sert donc que ce qui
 * vient de sa propre construction ({@link #combine}), et rien tant qu'un inventaire permis qui prend des dépôts est hors service
 * ({@link #unavailableStorage}). <b>Trieur</b> : bloc frontière qui sépare deux réseaux ({@code ConveyorConnectable#isConveyorBoundary})
 * et fait passer lui-même des objets de l'un à l'autre ({@link #moveTo}). Seule une demande explicite le traverse ({@link #request}, file
 * d'un assembleur), si ses réglages le permettent ({@link ConveyorGate}).
 */
public final class ConveyorNetwork {
	private final List<ConveyorEndpoint> endpoints;
	private final List<GasNode> gasNodes;
	private final List<ConveyorSink> sinks;
	private final List<ConveyorGate> gates;
	private final GasPool gas;
	/** Réseau combiné dont celui-ci est la vue d'une construction ({@link #combine}), ou lui-même. */
	private final ConveyorNetwork whole;
	/** Inventaires de sa propre construction, ou null : tous (aucun amarrage). */
	private final @Nullable Set<ConveyorEndpoint> home;
	/** Réserve permise à chaque propriétaire d'un bloc demandeur (clé null : bloc public), voir {@link #gasFor}. Thread du serveur. */
	private @Nullable Map<@Nullable UUID, OwnerGas> gasByOwner;

	/** Âge maximal (ticks) des droits d'un propriétaire sur le gaz du réseau ({@link #gasFor}). */
	public static final int GAS_RIGHTS_REFRESH_TICKS = 20;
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
		this.whole = this;
		this.home = null;
	}

	/** Vue de {@code whole} depuis une de ses constructions, qui réunit les réseaux {@code construction}. */
	private ConveyorNetwork(ConveyorNetwork whole, List<ConveyorNetwork> construction) {
		this.endpoints = whole.endpoints;
		this.gasNodes = whole.gasNodes;
		this.gates = whole.gates;
		this.gas = whole.gas;
		this.whole = whole;
		this.sinks = construction.stream().flatMap(network -> network.sinks.stream()).toList();
		this.home = Collections.newSetFromMap(new IdentityHashMap<>());
		construction.forEach(network -> home.addAll(network.endpoints));
	}

	/**
	 * Réseaux combinés de réseaux reliés par des connecteurs verrouillés et des articulations (P8_DESIGN §5.7, {@code ConveyorLinks}), un
	 * par construction, dans l'ordre reçu : extrémités, nœuds de gaz et passages de tous, concaténés, mais les seuls puits de la
	 * construction. Une éjection ne franchit donc pas un amarrage, dans aucun sens : ce qu'une construction pousse n'atteint pas les puits
	 * d'une autre, et {@link #moveTo} ne leur donne rien d'un inventaire d'une autre. Ces vues sont un même réseau ({@link #sameAs}).
	 *
	 * @param constructions réseaux réunis, groupés par construction : reliés entre eux sans passer par un amarrage
	 */
	public static List<ConveyorNetwork> combine(List<List<ConveyorNetwork>> constructions) {
		List<ConveyorEndpoint> endpoints = new ArrayList<>();
		List<GasNode> gasNodes = new ArrayList<>();
		Set<ConveyorGate> gates = new LinkedHashSet<>();
		for (List<ConveyorNetwork> construction : constructions) {
			for (ConveyorNetwork network : construction) {
				endpoints.addAll(network.endpoints);
				gasNodes.addAll(network.gasNodes);
				gates.addAll(network.gates);
			}
		}
		ConveyorNetwork whole = new ConveyorNetwork(endpoints, gasNodes, List.of(), gates);
		return constructions.stream().map(construction -> new ConveyorNetwork(whole, construction)).toList();
	}

	/** Le même réseau, vu de la même construction ou d'une autre qui lui est amarrée ? Seuls les puits changent d'une vue à l'autre. */
	public boolean sameAs(@Nullable ConveyorNetwork other) {
		return other != null && other.whole == whole;
	}

	/** Puits reliés (connecteurs en mode Éjecter) de sa propre construction, dans l'ordre du parcours. */
	public List<ConveyorSink> sinks() {
		return sinks;
	}

	/** Passages vers les réseaux voisins (trieurs qui touchent ce réseau), sans doublon. */
	public List<ConveyorGate> gates() {
		return gates;
	}

	/**
	 * Gaz du réseau entier, sans regarder à qui il est : vue transitoire sur les réservoirs et tampons reliés. La même instance tant que
	 * le réseau n'est pas refait. Tout ce qui prend, dépose ou affiche du gaz passe par {@link #gasFor}, à bord aussi : un vaisseau amarré
	 * partage le réseau de tout ce qui lui est relié, de proche en proche.
	 */
	public GasPool gas() {
		return gas;
	}

	/**
	 * Gaz du réseau que le bloc {@code actor} peut prendre, recevoir et montrer : les réservoirs et tampons publics ou de propriétaires
	 * alliés au sien, comme pour les objets ({@link ExchangeRights}). Protection inactive, ou réseau dont tous les nœuds lui sont permis
	 * (vaisseau, base d'un seul propriétaire ou d'alliés) : {@link #gas()} lui-même.
	 *
	 * <p>Appelé à chaque tick par les machines : la réserve de chaque propriétaire est gardée, et ses droits relus toutes les
	 * {@value #GAS_RIGHTS_REFRESH_TICKS} ticks au plus. Un réseau refait repart de zéro ; une alliance nouée ou rompue sans rien
	 * changer aux blocs (groupe, équipe) se voit donc en une seconde. Tant que les droits ne changent pas, la même instance est rendue.
	 */
	public GasPool gasFor(SEBlockEntity actor) {
		if (gasNodes.isEmpty()) {
			return gas;
		}
		if (actor.getLevel() == null) {
			// Bloc retiré de tout niveau : ses droits ne peuvent pas être jugés, il n'a aucun gaz.
			return GasPool.empty();
		}
		return gasFor(ExchangeRights.of(actor));
	}

	/**
	 * Comme {@link #gasFor(SEBlockEntity)}, pour tout ce qui est au vaisseau de {@code owner} (null : vaisseau public) : ses propulseurs, son
	 * poste de pilotage. Tous reçoivent la même instance pendant un tick : elle peut servir de clé d'identité.
	 */
	public GasPool gasFor(Level level, @Nullable UUID owner, @Nullable String ownerName) {
		return gasNodes.isEmpty() ? gas : gasFor(ExchangeRights.of(level, owner, ownerName));
	}

	private GasPool gasFor(@Nullable ExchangeRights rights) {
		if (rights == null) {
			return gas;
		}
		if (whole != this) {
			// Une seule réserve par propriétaire pour toutes les vues du réseau.
			return whole.gasFor(rights);
		}
		int now = rights.level.getServer().getTickCount();
		if (gasByOwner == null) {
			gasByOwner = new HashMap<>(4);
		}
		OwnerGas known = gasByOwner.get(rights.owner);
		if (known != null && now - known.checkedTick < GAS_RIGHTS_REFRESH_TICKS) {
			return known.pool;
		}
		List<GasNode> allowed = new ArrayList<>(gasNodes.size());
		for (GasNode node : gasNodes) {
			if (rights.allows(node)) {
				allowed.add(node);
			}
		}
		if (known == null || !known.nodes.equals(allowed)) {
			known = new OwnerGas(allowed, allowed.size() == gasNodes.size() ? gas : allowed.isEmpty() ? GasPool.empty() : new GasPool(allowed));
			gasByOwner.put(rights.owner, known);
		}
		known.checkedTick = now;
		return known.pool;
	}

	/** Réserve de gaz permise à un propriétaire : ses nœuds, et le tick du serveur où ses droits ont été relus. */
	private static final class OwnerGas {
		final List<GasNode> nodes;
		final GasPool pool;
		int checkedTick;

		OwnerGas(List<GasNode> nodes, GasPool pool) {
			this.nodes = nodes;
			this.pool = pool;
		}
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
	 * de propriétaires alliés à celui de l'acteur sont des sources (null : aucun filtre). Cible pleine : les inventaires ne sont pas lus.
	 */
	public int pull(Predicate<ItemStack> filter, int max, @Nullable ConveyorEndpoint requester, @Nullable SEBlockEntity actor, Container target,
		int from, int to) {
		if (max <= 0 || !ItemTransfer.hasRoom(target, from, to)) {
			return 0;
		}
		ExchangeRights rights = ExchangeRights.of(actor);
		int moved = 0;
		for (ConveyorEndpoint endpoint : endpoints) {
			if (endpoint == requester || !available(endpoint) || rights != null && !rights.allows(endpoint)) {
				continue;
			}
			Container source = endpoint.conveyorInventory();
			for (int slot = 0; slot < source.getContainerSize() && moved < max; slot++) {
				ItemStack stack = source.getItem(slot);
				// Le filtre d'abord : il écarte presque tout, et le droit de sortie d'une machine relit sa file.
				if (stack.isEmpty() || !filter.test(stack) || !endpoint.canConveyorExtract(slot)) {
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
		seen.add(whole);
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
				if (other == null || !seen.add(other.whole)) {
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
	 * Ce réseau, puis ceux qui lui sont physiquement reliés à travers les passages ({@link ConveyorGate#otherSide} : trieurs, quel que
	 * soit leur filtre), de proche en proche et du plus près au plus loin, chacun une fois : au plus {@value #MAX_REQUEST_NETWORKS}
	 * réseaux voisins, comme {@link #request}. Sans droit vérifié : à l'appelant de filtrer les inventaires.
	 */
	public List<ConveyorNetwork> linkedNetworks() {
		if (gates.isEmpty()) {
			return List.of(this);
		}
		Set<ConveyorNetwork> seen = Collections.newSetFromMap(new IdentityHashMap<>());
		List<ConveyorNetwork> networks = new ArrayList<>();
		seen.add(whole);
		networks.add(this);
		for (int index = 0; index < networks.size(); index++) {
			ConveyorNetwork current = networks.get(index);
			for (ConveyorGate gate : current.gates) {
				ConveyorNetwork other = gate instanceof BlockEntity blockEntity && blockEntity.isRemoved() ? null : gate.otherSide(current);
				if (other == null || !seen.add(other.whole)) {
					continue;
				}
				if (networks.size() > MAX_REQUEST_NETWORKS) {
					return networks;
				}
				networks.add(other);
			}
		}
		return networks;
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
		ItemStack rest = toInventories(stack, source, rights);
		return rest.isEmpty() || !sinksOpen(rights) ? rest : toSinks(rest, source, rights);
	}

	/** Pousse une copie de {@code stack} vers les seuls inventaires permis (piles existantes, puis emplacements vides) ; rend ce qui reste. */
	private ItemStack toInventories(ItemStack stack, @Nullable ConveyorEndpoint source, @Nullable ExchangeRights rights) {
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
		return rest;
	}

	/**
	 * Inventaire permis à {@code actor} qui prend des dépôts ({@link ConveyorEndpoint#takesDeposits}) mais n'est pas disponible maintenant
	 * (abîmé, inachevé, chunk pas chargé, grille à refaire), ou null. Il a peut-être de la place : tant qu'il y en a un, il ne compte pas
	 * comme plein et rien n'est donné aux puits.
	 */
	public @Nullable ConveyorEndpoint unavailableStorage(@Nullable SEBlockEntity actor) {
		return unavailableStorage(ExchangeRights.of(actor));
	}

	private @Nullable ConveyorEndpoint unavailableStorage(@Nullable ExchangeRights rights) {
		for (ConveyorEndpoint endpoint : endpoints) {
			if (!available(endpoint) && endpoint.takesDeposits() && (rights == null || rights.allows(endpoint))) {
				return endpoint;
			}
		}
		return null;
	}

	/** Les puits peuvent-ils être sollicités ? Un parcours des extrémités : à lire une fois par appel, et seulement s'il reste des objets. */
	private boolean sinksOpen(@Nullable ExchangeRights rights) {
		return !sinks.isEmpty() && unavailableStorage(rights) == null;
	}

	/** Place des puits permis à {@code actor} maintenant, toutes sortes confondues (0 : aucun puits, ou aucun ne prend). */
	public int sinkRoom(@Nullable SEBlockEntity actor) {
		if (sinks.isEmpty()) {
			return 0;
		}
		ExchangeRights rights = ExchangeRights.of(actor);
		if (!sinksOpen(rights)) {
			return 0;
		}
		long room = 0;
		for (ConveyorSink sink : sinks) {
			if (available(sink) && (rights == null || rights.allowsSink(sink))) {
				room += Math.max(0, sink.conveyorSinkRoom());
			}
		}
		return (int) Math.min(Integer.MAX_VALUE, room);
	}

	/**
	 * {@link #push} de chaque pile, l'une après l'autre dans l'ordre. Une longue liste (contenu d'un grand conteneur meulé) passe par
	 * {@link PushIndex} : mêmes règles, même résultat, un seul parcours des inventaires.
	 *
	 * @return le reste de chaque pile, dans l'ordre (vide si elle est entrée en entier)
	 */
	public List<ItemStack> pushAll(List<ItemStack> stacks, @Nullable ConveyorEndpoint source, @Nullable SEBlockEntity actor) {
		List<ItemStack> rests = new ArrayList<>(stacks.size());
		if (stacks.size() < PushIndex.MIN_STACKS) {
			for (ItemStack stack : stacks) {
				rests.add(push(stack, source, actor));
			}
			return rests;
		}
		ExchangeRights rights = ExchangeRights.of(actor);
		PushIndex slots = index(stacks, source, rights);
		for (ItemStack stack : stacks) {
			ItemStack rest = stack.copy();
			slots.place(rest);
			rests.add(rest);
		}
		slots.commit();
		if (sinksOpen(rights)) {
			rests.replaceAll(rest -> toSinks(rest, source, rights));
		}
		return rests;
	}

	/** Index des inventaires de destination permis, pour une longue liste de piles. */
	private PushIndex index(List<ItemStack> stacks, @Nullable ConveyorEndpoint source, @Nullable ExchangeRights rights) {
		return new PushIndex(endpoints.stream()
			.filter(endpoint -> endpoint != source && available(endpoint) && (rights == null || rights.allows(endpoint))).distinct().toList(), stacks);
	}

	/**
	 * Les cargos d'abord, l'éjection ensuite : {@code rest} va aux puits, que l'appelant sait ouverts ({@link #sinksOpen}) ; un puits sans
	 * place n'est pas sollicité. Renvoie ce qui reste.
	 */
	private ItemStack toSinks(ItemStack rest, @Nullable ConveyorEndpoint source, @Nullable ExchangeRights rights) {
		for (int index = 0; index < sinks.size() && !rest.isEmpty(); index++) {
			ConveyorSink sink = sinks.get(index);
			if (sink == source || !available(sink) || rights != null && !rights.allowsSink(sink) || sink.conveyorSinkRoom() <= 0) {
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
	 * de la liste sont pris en compte. Une longue liste (contenu d'un grand conteneur) passe par un index ({@link PushIndex}).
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
		boolean sinksOpen = sinksOpen(rights);
		List<ItemStack> rests = new ArrayList<>(stacks.size());
		PushIndex slots = stacks.size() < PushIndex.MIN_STACKS ? null : index(stacks, source, rights);
		for (ItemStack stack : stacks) {
			ItemStack rest = stack.copy();
			if (slots != null) {
				slots.place(rest);
			}
			for (int pass = 0; slots == null && pass < 2 && !rest.isEmpty(); pass++) {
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
			for (int index = 0; sinksOpen && index < sinks.size() && !rest.isEmpty(); index++) {
				ConveyorSink sink = sinks.get(index);
				if (sink == source || !available(sink) || rights != null && !rights.allowsSink(sink)) {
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

	/**
	 * Comme {@link #moveTo(ConveyorNetwork, Predicate, int, int, int, SEBlockEntity, int)}, en partant du premier emplacement, avec toute la
	 * place des puits.
	 */
	public MoveResult moveTo(ConveyorNetwork front, Predicate<ItemStack> filter, int max, int maxRefusals, @Nullable SEBlockEntity actor) {
		return moveTo(front, filter, max, front.sinkRoom(actor), maxRefusals, actor, 0);
	}

	/**
	 * Trieur de convoyeurs : fait passer de ce réseau (l'arrière) vers les inventaires de {@code front} (l'avant) au plus {@code max}
	 * objets acceptés par {@code filter}, et vers ses puits au plus {@code maxEjected} : l'éjection a son propre débit, bien plus rapide
	 * que le tri, et ne prend qu'une sorte dont les inventaires viennent de refuser une partie dans ce passage. Sources : les
	 * inventaires extractibles de ce réseau, disponibles, permis à {@code actor} ({@link ExchangeRights}) et <em>absents de l'avant</em>
	 * (comparés par identité : une vue combinée à travers un connecteur verrouillé peut mettre un cargo des deux côtés ; il n'est alors
	 * jamais une source). Chaque pile est d'abord poussée en copie vers l'avant (inventaires, puis puits, comme {@link #push}), puis on
	 * retire de la source exactement ce que l'avant a pris : ni perte, ni duplication. Une sorte refusée par les inventaires va ensuite
	 * droit aux puits ; refusée aussi par eux, elle n'est plus essayée de tout le passage. Une source d'une autre construction que celle du
	 * trieur (vaisseau amarré, {@link #combine}) ne va qu'aux inventaires, jamais aux puits. Il s'arrête après {@code maxRefusals} refus,
	 * ou {@code max} sortes refusées par les inventaires (chacune coûte leur parcours). Les puits ne sont jamais des sources. Même
	 * réseau des deux côtés : rien.
	 *
	 * <p>Le passage part de l'emplacement {@code cursor} (indice global sur les emplacements des sources, dans l'ordre) et fait le tour
	 * au plus une fois ; le curseur rendu est l'emplacement où il s'est arrêté (budget atteint ou trop de refus), ou le même départ
	 * après un tour complet : des sortes refusées en tête n'affament pas celles qui suivent (comme {@code ConnectorTransfer}). Plafond
	 * d'éjection atteint : l'emplacement qui suit le dernier servi, pour que chacun ait son tour même à bas débit.
	 */
	public MoveResult moveTo(ConveyorNetwork front, Predicate<ItemStack> filter, int max, int maxEjected, int maxRefusals,
		@Nullable SEBlockEntity actor, int cursor) {
		if (sameAs(front) || max <= 0) {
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
		// Sortes refusées par les inventaires de l'avant (pleins), et parmi elles celles que les puits refusent aussi.
		List<ItemStack> full = new ArrayList<>();
		List<ItemStack> refused = new ArrayList<>();
		// Sortes d'une autre construction refusées par les inventaires de l'avant : les puits ne sont pas pour elles.
		List<ItemStack> foreign = new ArrayList<>();
		boolean sinksOpen = front.sinksOpen(rights);
		int stored = 0;
		int ejected = 0;
		// Pas qui suit le dernier emplacement éjecté, une fois le plafond d'éjection atteint.
		int afterCap = -1;
		int step = 0;
		for (; step < total && stored < max && full.size() < max && refused.size() < maxRefusals; step++) {
			ConveyorEndpoint endpoint = sources.get(sourceIndex);
			Container source = endpoint.conveyorInventory();
			ItemStack stack = source.getItem(slot);
			// Le droit de sortie en dernier : une machine relit sa file pour répondre, et une liste noire laisse presque tout passer.
			if (!stack.isEmpty() && filter.test(stack) && !isRefused(refused, stack) && endpoint.canConveyorExtract(slot)) {
				int placed = 0;
				boolean frontFull = isRefused(full, stack);
				if (!frontFull) {
					int wanted = Math.min(stack.getCount(), max - stored);
					placed = wanted - front.toInventories(stack.copyWithCount(wanted), null, rights).getCount();
					stored += placed;
					if (placed < wanted) {
						full.add(stack.copyWithCount(1));
						frontFull = true;
					}
				}
				if (frontFull && home != null && !home.contains(endpoint)) {
					if (!isRefused(foreign, stack)) {
						foreign.add(stack.copyWithCount(1));
					}
				} else if (frontFull) {
					int left = stack.getCount() - placed;
					int wanted = sinksOpen ? Math.min(left, maxEjected - ejected) : 0;
					int destroyed = wanted <= 0 ? 0 : wanted - front.toSinks(stack.copyWithCount(wanted), null, rights).getCount();
					ejected += destroyed;
					placed += destroyed;
					if (destroyed > 0 && ejected >= maxEjected) {
						afterCap = step + 1;
					}
					if (destroyed < left) {
						refused.add(stack.copyWithCount(1));
					}
				}
				if (placed > 0) {
					ItemStack taken = source.removeItem(slot, placed);
					if (taken.getCount() != placed) {
						// Impossible : la source n'est jamais une destination et la pile lue en contenait assez.
						SpaceCraft.LOGGER.error("Trieur : {} objet(s) placé(s) à l'avant mais {} retiré(s) de la source", placed, taken.getCount());
					}
				}
			}
			slot++;
			if (slot >= source.getContainerSize()) {
				slot = 0;
				sourceIndex = (sourceIndex + 1) % sources.size();
			}
		}
		// Plafond d'éjection atteint : reprise après le dernier servi ; arrêt sur le budget ou les refus : ici ; tour complet : même départ.
		int next = afterCap >= 0 ? (start + afterCap) % total : step < total ? (start + step) % total : start;
		Blockage blockage = !refused.isEmpty() ? front.blockage(refused, true, rights)
			: !foreign.isEmpty() ? front.blockage(foreign, false, rights) : Blockage.NONE;
		return new MoveResult(stored + ejected, blockage, next);
	}

	/**
	 * Cause des refus de ce réseau (l'avant d'un trieur) pour les sortes {@code refused} : puits en service à la réserve épuisée
	 * ({@link Blockage#PACED}), sinon destinations pleines ({@link Blockage#FULL}) s'il existe un puits en service ou un inventaire
	 * permis qui accepte l'une de ces sortes dans au moins un emplacement, sinon {@link Blockage#NO_DESTINATION}. {@code toSinks} faux :
	 * sortes que les puits ne prennent pas (autre construction), ils ne comptent pas.
	 */
	private Blockage blockage(List<ItemStack> refused, boolean toSinks, @Nullable ExchangeRights rights) {
		boolean destination = false;
		for (ConveyorSink sink : toSinks ? sinks : List.<ConveyorSink>of()) {
			if (!available(sink) || rights != null && !rights.allowsSink(sink) || !sink.conveyorSinkEnabled()) {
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
			return level == null || !filtered(level) ? null : new ExchangeRights(level, AccessRules.ownerOf(actor), AccessRules.ownerNameOf(actor));
		}

		static @Nullable ExchangeRights of(Level level, @Nullable UUID owner, @Nullable String ownerName) {
			return filtered(level) ? new ExchangeRights(level, owner, ownerName) : null;
		}

		private static boolean filtered(Level level) {
			return !level.isClientSide() && AccessRules.active(level.getServer());
		}

		/**
		 * Droit d'un puits sur les objets de l'acteur : comme {@link #allows}, mais un puits sans propriétaire connu ne détruit pas ce qui
		 * est à quelqu'un.
		 */
		boolean allowsSink(Object sink) {
			return allows(sink) && (owner == null || !(sink instanceof SEBlockEntity blockEntity) || AccessRules.ownerOf(blockEntity) != null);
		}

		/** Droit sur un inventaire du réseau ; un nœud qui n'est pas un bloc du mod est libre. */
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
