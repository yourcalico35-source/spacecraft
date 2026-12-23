package com.spacecraft.logic.terminal;

import com.spacecraft.access.AccessRules;
import com.spacecraft.access.BlockOwner;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.content.blockentity.ship.ThrusterBlockEntity;
import com.spacecraft.gps.GpsNames;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.power.PowerNetwork;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.BlockActions;
import com.spacecraft.logic.CommonFields;
import com.spacecraft.logic.Construct;
import com.spacecraft.logic.ConstructResolver;
import com.spacecraft.logic.EquipService;
import com.spacecraft.logic.LogicSettings;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.logic.StatusDetail;
import com.spacecraft.logic.TargetRights;
import com.spacecraft.network.payload.GridTerminalPayload;
import com.spacecraft.network.payload.TerminalUsagePayload;
import com.spacecraft.ship.ShipEntity;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.UUID;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.MenuProvider;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntityType;
import org.jspecify.annotations.Nullable;

/**
 * Vue de la construction suivie par un menu ouvert (P9_DESIGN §6.8) : toutes les {@value #INTERVAL} ticks, l'instantané
 * courant ({@link #snapshot}) est comparé au dernier envoyé ; seul ce qui a changé part ({@link GridTerminalPayload},
 * différentiel {@link TerminalDiff}), en entier au premier envoi. Une par menu (terminal, écrans des blocs logiques) ; elle
 * garde les emplacements de couleur des grilles ({@link GridSlots}) pour toute la durée du menu. Thread du serveur.
 *
 * <p>Énergie (2026-12-22, terminal de grille seulement) : à la même cadence, après la liste et avec les mêmes membres et les mêmes
 * droits, la consommation réelle des blocs ({@link TerminalUsage}, {@link TerminalUsagePayload}), si elle a changé. Le relevé est
 * demandé aux réseaux un tick avant le passage ({@link UsageReader}). Au passage qui n'a pas pu être précédé d'une demande (ouverture,
 * {@link #refreshSoon}, réseau reconstruit entre-temps), l'énergie part un tick ou deux plus tard, sans refaire la liste.
 */
public final class ConstructView {
	public static final int INTERVAL = 10;
	/**
	 * Reports de l'énergie au plus par passage. Un tick suffit entre deux ticks du joueur ; le second sert à l'ouverture, faite entre
	 * deux ticks du serveur : un vaisseau qui tique après le joueur n'a pas encore résolu son réseau au premier tick du menu.
	 */
	private static final int MAX_REPORTS = 2;
	/**
	 * Valeur principale affichée : première propriété déclarée par le type, dans cet ordre ({@code value} : angle ou extension
	 * d'une articulation, lot 1).
	 */
	static final List<String> MAIN_PROPERTIES = List.of("charge", "fill", "remaining_s", "thrust", "output_mw", "open", "state", "active",
		"value", "working");

	/** Instantané : en-tête et entrées. */
	public record Snapshot(TerminalHeader header, List<TerminalEntry> entries) {
	}

	/**
	 * Énergie reportée au tick suivant, pour la {@code reports}-ième fois : grilles de la liste envoyée (l'énergie parle des mêmes
	 * membres, dans le même ordre) et droits déjà vérifiés pour elle, dont les réponses resservent.
	 */
	private record Deferred(int reports, List<BlockGrid> grids, TargetRights rights) {
		boolean sameMembers(Construct construct) {
			List<Construct.Member> members = construct.members();
			if (members.size() != grids.size()) {
				return false;
			}
			for (int i = 0; i < grids.size(); i++) {
				if (members.get(i).grid() != grids.get(i)) {
					return false;
				}
			}
			return true;
		}
	}

	private final Long2ObjectOpenHashMap<TerminalEntry> sent = new Long2ObjectOpenHashMap<>();
	private final GridSlots slots = new GridSlots();
	private @Nullable TerminalHeader sentHeader;
	private int cooldown;
	/** Tick du serveur du dernier appel de {@link #tick}. */
	private int lastTick = -1;
	/** Entrées envoyées au dernier envoi (mesures, tests). */
	private int lastEntries;
	/** Énergie demandée et envoyée (terminal de grille), ou non (écrans des blocs logiques). */
	private final boolean usage;
	/** Réseaux interrogés pour le prochain passage. */
	private final List<PowerNetwork> asked = new ArrayList<>();
	private @Nullable Deferred deferred;
	private @Nullable TerminalUsage sentUsage;
	private int usageSends;

	/** Vue sans énergie : liste des blocs seulement (écrans des blocs logiques). */
	public ConstructView() {
		this(false);
	}

	/** {@code usage} : avec l'énergie de la construction (terminal de grille). */
	public ConstructView(boolean usage) {
		this.usage = usage;
	}

	/** Le prochain tick enverra ce qui a changé (après une modification). */
	public void refreshSoon() {
		cooldown = 0;
		// La liste doit repartir, même si ce tick n'attendait plus que l'énergie.
		deferred = null;
	}

	/** Dernière énergie envoyée (tests), ou null si rien n'est parti. */
	public @Nullable TerminalUsage lastUsage() {
		return sentUsage;
	}

	/** Envois d'énergie depuis l'ouverture, qu'un client les reçoive ou non (tests). */
	public int usageSends() {
		return usageSends;
	}

	/** Entrées envoyées au dernier envoi (tests). */
	public int lastEntries() {
		return lastEntries;
	}

	/**
	 * Tick du menu : instantané et envoi des changements toutes les {@value #INTERVAL} ticks. Seuls les blocs que le joueur
	 * peut commander sont listés (revue finale, B1). {@code anchor} : bloc d'où le terminal est ouvert (son propriétaire est
	 * celui de la construction pour le signalement des blocs d'autrui, {@link #referenceOwner}), ou null.
	 */
	public void tick(ServerPlayer player, int containerId, GridContext source, @Nullable CockpitBlockEntity seat, @Nullable SEBlockEntity anchor) {
		// Vanilla relance le menu hors du tick du joueur (objet ramassé, commande) : le passage arriverait avant la résolution demandée.
		int tick = player.level().getServer().getTickCount();
		if (tick == lastTick) {
			return;
		}
		lastTick = tick;
		if (--cooldown > 0) {
			if (usage && cooldown == 1) {
				// Un tick avant le passage : chaque réseau est résolu une fois d'ici là.
				UsageReader.request(ConstructResolver.resolve(source), asked);
			}
			return;
		}
		Construct construct = ConstructResolver.resolve(source);
		Deferred late = deferred;
		int reports = late == null ? 0 : late.reports();
		deferred = null;
		TargetRights rights;
		if (late != null && late.sameMembers(construct)) {
			// Liste déjà partie : l'énergie seule, sans décaler la cadence.
			rights = late.rights();
			cooldown = INTERVAL - reports;
		} else {
			rights = new TargetRights(new Agent.PlayerAgent(player), player.level());
			cooldown = INTERVAL;
			sendGrid(player, containerId, snapshot(construct, source, seat, rights, slots, referenceOwner(anchor)));
		}
		if (usage) {
			tickUsage(player, containerId, construct, rights, source.level().getGameTime(), reports);
		}
	}

	/** Envoie ce qui a changé dans la liste et l'en-tête ; rien si rien n'a changé. */
	private void sendGrid(ServerPlayer player, int containerId, Snapshot snapshot) {
		boolean full = sentHeader == null;
		TerminalDiff.Changes changes = TerminalDiff.compute(full ? new Long2ObjectOpenHashMap<>() : sent, snapshot.entries());
		boolean headerChanged = !snapshot.header().equals(sentHeader);
		if (!full && !headerChanged && changes.isEmpty()) {
			return;
		}
		if (full) {
			sent.clear();
		}
		TerminalDiff.apply(sent, changes.upserts(), changes.removed());
		sentHeader = snapshot.header();
		lastEntries = changes.upserts().size();
		if (ServerPlayNetworking.canSend(player, GridTerminalPayload.TYPE)) {
			ServerPlayNetworking.send(player, new GridTerminalPayload(containerId, full, headerChanged || full ? Optional.of(snapshot.header())
				: Optional.empty(), changes.upserts(), changes.removed().toLongArray()));
		}
	}

	/**
	 * Énergie du passage : lue et envoyée si elle a changé, ou reportée d'un tick si un réseau n'a pas encore de relevé. Jamais plus de
	 * {@value #MAX_REPORTS} reports de suite : une construction dont les réseaux changent à chaque tick n'attend pas indéfiniment.
	 */
	private void tickUsage(ServerPlayer player, int containerId, Construct construct, TargetRights rights, long now, int reports) {
		// Au passage normal, un réseau resté muet un tick entier ne tire rien ; après un report, son tour n'est peut-être pas encore venu.
		boolean wait = reports < MAX_REPORTS && UsageReader.waiting(construct, reports == 0 ? asked : List.of(), now);
		asked.clear();
		if (wait) {
			UsageReader.request(construct, asked);
			deferred = new Deferred(reports + 1, construct.members().stream().map(Construct.Member::grid).toList(), rights);
			cooldown = 1;
			return;
		}
		TerminalUsage current = UsageReader.read(construct, rights, sent::containsKey, LogicSettings.terminalPowerChecks, now);
		TerminalUsage previous = sentUsage;
		if (current.equals(previous)) {
			return;
		}
		sentUsage = current;
		usageSends++;
		if (ServerPlayNetworking.canSend(player, TerminalUsagePayload.TYPE)) {
			ServerPlayNetworking.send(player, TerminalUsagePayload.changes(containerId, previous, current));
		}
	}

	/** Instantané avec des emplacements de couleur neufs (ordre des membres ; tests), sans signalement des blocs d'autrui. */
	public static Snapshot snapshot(GridContext source, @Nullable CockpitBlockEntity seat, @Nullable TargetRights rights) {
		return snapshot(source, seat, rights, new GridSlots(), null);
	}

	/** Instantané avec les emplacements de couleur {@code slots} (tests), sans signalement des blocs d'autrui. */
	public static Snapshot snapshot(GridContext source, @Nullable CockpitBlockEntity seat, @Nullable TargetRights rights, GridSlots slots) {
		return snapshot(source, seat, rights, slots, null);
	}

	/**
	 * Propriétaire de la construction vu du terminal (audit du 2026-12-05, 2.B6) : celui du bloc d'ancre (à bord : du
	 * vaisseau ; dans le monde : son poseur) ; null pour une ancre publique ou absente — pas de signalement : un terminal ouvert
	 * depuis un bloc public n'a pas de propriétaire auquel comparer les poseurs (ce serait le spectateur, qui verrait signalés
	 * les blocs du vrai propriétaire de la base).
	 */
	public static @Nullable BlockOwner referenceOwner(@Nullable SEBlockEntity anchor) {
		UUID owner = anchor == null ? null : AccessRules.ownerOf(anchor);
		if (owner == null) {
			return null;
		}
		String name = AccessRules.ownerNameOf(anchor);
		return new BlockOwner(owner, name == null ? "" : name);
	}

	/**
	 * Instantané de la construction de {@code source} ; {@code seat} : poste du joueur assis (barre d'outils), ou null ;
	 * {@code rights} : droits du spectateur — seuls les blocs qu'il peut commander sont listés, et seuls leurs groupes nommés
	 * (revue finale, B1) ; null : tous (tests) ; {@code slots} : emplacements de couleur des grilles, suivis d'un instantané
	 * à l'autre (celui du menu) ; {@code reference} : propriétaire de la construction ({@link #referenceOwner}), auquel les
	 * poseurs des blocs du monde sont comparés (blocs d'autrui, {@link TerminalHeader#foreign}) ; null : pas de signalement.
	 */
	public static Snapshot snapshot(GridContext source, @Nullable CockpitBlockEntity seat, @Nullable TargetRights rights, GridSlots slots,
		@Nullable BlockOwner reference) {
		return snapshot(ConstructResolver.resolve(source), source, seat, rights, slots, reference);
	}

	/** Instantané d'une construction déjà résolue depuis {@code source} (l'énergie du terminal parle des mêmes membres). */
	private static Snapshot snapshot(Construct construct, GridContext source, @Nullable CockpitBlockEntity seat, @Nullable TargetRights rights,
		GridSlots slots, @Nullable BlockOwner reference) {
		Level level = source.level();
		MinecraftServer server = level.getServer();
		// Protection inactive (solo) : personne n'est étranger, rien n'est compté.
		Map<UUID, Boolean> allied = reference != null && AccessRules.active(server) ? new HashMap<>() : null;
		List<TerminalHeader.Foreign> foreignBlocks = new ArrayList<>();
		int foreign = 0;
		List<GridSlots.Grid> grids = new ArrayList<>(construct.members().size());
		for (Construct.Member member : construct.members()) {
			grids.add(gridOf(member));
		}
		List<GridSlots.Slot> assigned = slots.assign(grids);
		List<String> members = new ArrayList<>();
		List<Integer> memberSlots = new ArrayList<>();
		List<SEBlockEntity> visible = new ArrayList<>();
		IntArrayList memberOf = new IntArrayList();
		Set<String> seenGroups = new LinkedHashSet<>();
		int max = Math.max(1, LogicSettings.terminalMaxEntries);
		boolean truncated = false;
		for (int m = 0; m < construct.members().size(); m++) {
			Construct.Member member = construct.members().get(m);
			members.add(memberLabel(member.context(), assigned.get(m).tag()));
			memberSlots.add(assigned.get(m).index());
			boolean world = !member.context().isShip();
			for (SEBlockEntity blockEntity : member.grid().blockEntities()) {
				if (allied != null && world && !blockEntity.isRemoved() && foreignTo(level, reference, blockEntity, allied)) {
					// Bloc d'autrui (2.B6) : compté, les premiers détaillés ; il n'est pas listé (droits du spectateur).
					if (foreignBlocks.size() < TerminalHeader.MAX_FOREIGN) {
						BlockOwner placer = new BlockOwner(blockEntity.placer(), blockEntity.placerName() == null ? "" : blockEntity.placerName());
						foreignBlocks.add(new TerminalHeader.Foreign(blockEntity.getBlockState().getBlock(), blockEntity.getBlockPos(),
							AccessRules.ownerLabel(server, placer).getString()));
					}
					foreign++;
				}
				if (blockEntity.isRemoved()) {
					continue;
				}
				// Troncature avant les droits : au-delà de la liste pleine, plus aucune vérification par bloc. Le drapeau dit « liste
				// limitée à N » (d'autres blocs existent, que le spectateur ait ou non le droit de les voir), pas « il reste N blocs ».
				if (visible.size() >= max) {
					truncated = true;
					if (allied == null) {
						break;
					}
					continue; // blocs d'autrui comptés jusqu'au bout
				}
				if (rights != null && !rights.allows(member.context(), blockEntity)) {
					continue;
				}
				visible.add(blockEntity);
				memberOf.add(m);
				if (seenGroups.size() < TerminalHeader.MAX_GROUPS) {
					for (String group : blockEntity.groups()) {
						if (seenGroups.size() < TerminalHeader.MAX_GROUPS) {
							seenGroups.add(group);
						}
					}
				}
			}
		}
		List<String> groups = List.copyOf(seenGroups);
		Map<String, Integer> groupIndex = new HashMap<>();
		for (int i = 0; i < groups.size(); i++) {
			groupIndex.put(groups.get(i), i);
		}
		List<TerminalEntry> entries = new ArrayList<>(visible.size());
		Map<BlockEntityType<?>, TypeInfo> types = new IdentityHashMap<>();
		for (int i = 0; i < visible.size(); i++) {
			SEBlockEntity blockEntity = visible.get(i);
			entries.add(entry(blockEntity, memberOf.getInt(i), groupIndex, types.computeIfAbsent(blockEntity.getType(), TypeInfo::of)));
		}
		Optional<ActionList> toolbar = seat == null ? Optional.empty() : Optional.of(seat.toolbar());
		int equipped = seat == null ? -1 : seat.seatControl().equipped();
		return new Snapshot(new TerminalHeader(members, memberSlots, groups, truncated, toolbar, equipped, foreign, foreignBlocks), entries);
	}

	/** Bloc du monde posé par un joueur qui n'est pas allié de {@code reference} (décision gardée par poseur pour l'instantané). */
	private static boolean foreignTo(Level level, BlockOwner reference, SEBlockEntity blockEntity, Map<UUID, Boolean> allied) {
		UUID placer = blockEntity.isHosted() ? null : blockEntity.placer();
		if (placer == null) {
			return false;
		}
		return !allied.computeIfAbsent(placer, id -> AccessRules.ownersAllied(level, reference.id(), reference.knownName(), id,
			blockEntity.placerName()));
	}

	/** Ce qui ne dépend que du type : actions déclarées, propriété principale. */
	private record TypeInfo(boolean hasActions, String mainProperty) {
		static TypeInfo of(BlockEntityType<?> type) {
			String main = "";
			for (String id : MAIN_PROPERTIES) {
				if (PropertyRegistry.find(type, id) != null) {
					main = id;
					break;
				}
			}
			return new TypeInfo(!BlockActions.of(type).isEmpty(), main);
		}
	}

	private static TerminalEntry entry(SEBlockEntity blockEntity, int member, Map<String, Integer> groupIndex, TypeInfo type) {
		int mask = 0;
		for (String group : blockEntity.groups()) {
			Integer index = groupIndex.get(group);
			if (index != null) {
				mask |= 1 << index;
			}
		}
		int flags = 0;
		if (blockEntity.isEnabled()) {
			flags |= TerminalEntry.ENABLED;
		}
		if (blockEntity.isFunctional()) {
			flags |= TerminalEntry.FUNCTIONAL;
		}
		if (blockEntity.isWorking()) {
			flags |= TerminalEntry.WORKING;
		}
		if (blockEntity instanceof MenuProvider) {
			flags |= TerminalEntry.HAS_SCREEN;
		}
		if (type.hasActions()) {
			flags |= TerminalEntry.HAS_ACTIONS;
		}
		if (blockEntity.hasOnOff()) {
			flags |= TerminalEntry.ON_OFF;
		}
		if (EquipService.isEquippable(blockEntity)) {
			flags |= TerminalEntry.EQUIPPABLE;
		}
		float value = Float.NaN;
		if (!type.mainProperty().isEmpty()) {
			OptionalDouble read = PropertyRegistry.read(blockEntity, type.mainProperty());
			value = read.isPresent() ? (float) read.getAsDouble() : Float.NaN;
		}
		StatusDetail.Status status = blockEntity instanceof StatusDetail detailed ? detailed.statusDetail() : StatusDetail.Status.NONE;
		byte powerLimit = blockEntity instanceof ThrusterBlockEntity thruster ? (byte) thruster.powerLimitPct() : TerminalEntry.NO_POWER_LIMIT;
		return new TerminalEntry(blockEntity.blockId(), member, blockEntity.gridPos(), blockEntity.getBlockState().getBlock(),
			blockEntity.getType(), blockEntity.customName(), mask, flags, type.mainProperty(), value, status, powerLimit);
	}

	/**
	 * Identité d'un membre pour ses emplacements de couleur : un vaisseau par son UUID ; une grille du monde par ses premiers
	 * blocs (témoins), l'appartenance d'un bloc par l'index de la grille, son identifiant court par le plus petit identifiant
	 * de ses blocs (calculé seulement à la première vue).
	 */
	static GridSlots.Grid gridOf(Construct.Member member) {
		if (member.context().ship().orElse(null) instanceof ShipEntity ship) {
			return GridSlots.Grid.ship(ship.getUUID());
		}
		long[] witnesses = new long[GridSlots.WITNESSES];
		int count = 0;
		for (SEBlockEntity blockEntity : member.grid().blockEntities()) {
			if (count >= witnesses.length) {
				break;
			}
			long id = blockEntity.isRemoved() ? 0L : blockEntity.blockId();
			if (id != 0L) {
				witnesses[count++] = id;
			}
		}
		return GridSlots.Grid.world(Arrays.copyOf(witnesses, count), id -> member.index().get(id) != null, () -> {
			long smallest = 0L;
			for (SEBlockEntity blockEntity : member.grid().blockEntities()) {
				long id = blockEntity.blockId();
				if (id != 0L && (smallest == 0L || Long.compareUnsigned(id, smallest) < 0)) {
					smallest = id;
				}
			}
			return smallest;
		});
	}

	/**
	 * Libellé d'un membre : {@code S:<nom>} pour un vaisseau nommé (nom filtré et coupé à {@link CommonFields#NAME_MAX}
	 * points de code : un nom posé par commande ne doit pas dépasser la borne du paquet), {@code S#<4 premiers caractères de
	 * l'UUID>} pour un vaisseau sans nom, {@code W#<4 chiffres hexadécimaux de tag>} pour une grille du monde (sans nom ;
	 * {@code tag} : identifiant court de {@link GridSlots}). Le client traduit (« Grille sans nom #… »).
	 */
	static String memberLabel(GridContext context, long tag) {
		if (context.ship().orElse(null) instanceof ShipEntity ship) {
			Component name = ship.getCustomName();
			return name != null ? "S:" + GpsNames.sanitize(name.getString(), CommonFields.NAME_MAX - 2)
				: "S#" + ship.getUUID().toString().substring(0, 4);
		}
		return "W#" + shortId(tag);
	}

	/** Identifiant court d'une grille du monde : 16 bits de poids fort de {@code tag}, en hexadécimal. */
	static String shortId(long tag) {
		return String.format(Locale.ROOT, "%04x", (tag >>> 48) & 0xFFFFL);
	}
}
