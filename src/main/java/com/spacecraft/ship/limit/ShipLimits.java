package com.spacecraft.ship.limit;

import com.spacecraft.SpaceCraft;
import com.spacecraft.access.FabricPermissions;
import com.spacecraft.content.block.SEEntityBlock;
import com.spacecraft.core.TestHooks;
import com.spacecraft.grid.GridMembership;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.grid.staticgrid.StaticGridBases;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.logic.LogThrottle;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRegistry;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentUtils;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/**
 * Limite de vaisseaux et de bases par joueur selon son grade (2026-12-09) : un joueur ne peut plus créer volontairement un
 * <em>nouveau</em> vaisseau ni une <em>nouvelle</em> base comptés à lui s'il en possède déjà autant que sa limite. La limite
 * plafonne ces créations, pas le nombre total de grilles. Six sont contrôlées : l'assemblage ({@code ShipAssembler} ; assembler
 * sa propre base ne change pas le compte), le détachement volontaire d'une tête d'articulation (écran, action logique), le
 * désassemblage par un joueur ({@code JointHeads} : compte après l'opération), la pose dans le monde d'un bloc fonctionnel qui
 * commencerait une base séparée ({@link #baseRefusal}), celle du deuxième bloc d'une grille d'un seul bloc, et la première tête
 * d'une base d'articulation seule de sa grille. Rien n'est jamais supprimé ni gelé, et rien d'autre n'est refusé : agrandir une
 * base ou en relier deux, scission, base d'articulation cassée, désassemblage par commande d'opérateur, fusion, rangement ou sortie
 * d'un hangar d'un autre mod, transition orbitale, chargement, reconnexion.
 *
 * <p><b>Limite</b> : la méta LuckPerms {@value #META_KEY} du joueur (entier ≥ 0, lue à chaque contrôle : un changement compte tout
 * de suite), sinon le réglage {@link ShipLimitSettings#DEFAULT_LIMIT} ; 0 : pas de limite. Une méta illisible donne le réglage,
 * avec un avertissement limité dans le journal. <b>Exemption</b> : la permission {@value #BYPASS_PERMISSION}, sinon le niveau
 * « maître du jeu » ; jamais un faux joueur.
 *
 * <p><b>Compte</b>, en mémoire et sans lire de fichier, selon la règle « un groupe = une grille » : les vaisseaux du joueur
 * chargés ({@link ShipManager}, toutes les dimensions) et ceux du registre qui ne le sont pas ({@link ShipRegistry}, transit
 * orbital compris), sauf les sous-grilles ({@code ShipDockState#isSubgrid} : têtes d'articulation, comptées avec le vaisseau ou
 * la base du monde qui les porte, quel que soit leur nombre) ; puis ceux que déclarent d'autres mods
 * ({@code ShipLimitApi#setExternalShips} : vaisseaux rangés hors du monde), sans doublon ({@link ShipLimitRules#tally}) ; enfin ses
 * bases, une fois une limite en usage ({@link BaseRegistry} : grilles statiques du monde, des blocs du mod qui se touchent avec au
 * moins un bloc fonctionnel, chacune au joueur qui y a posé le plus de blocs fonctionnels ; l'armure seule ne compte pas).
 *
 * <p><b>Grilles d'un seul bloc</b> (2026-12-23) : ni un vaisseau ni une base d'un seul bloc ({@link SingleBlockGrids}) ne compte, pour
 * que les débris d'un vaisseau ne pénalisent pas son propriétaire. Pour qu'on n'en fasse pas autant de grilles qu'on veut, bloc par
 * bloc, leur donner un deuxième bloc est contrôlé comme une création ({@link Reason#GROW} : {@link #growthRefusal} à bord,
 * {@link #baseRefusal} dans le monde). Commencer une grille reste refusé à la limite.
 *
 * <p>Points de contrôle : {@link #refusal(Player, ServerLevel, BlockPos)} (assemblage, joueur qui agit), {@link #baseRefusal}
 * (pose d'un bloc fonctionnel dans le monde) et {@link #refusalFor} (articulations et
 * désassemblage : propriétaire du futur vaisseau, en ligne ou non), appelés avant tout retrait de bloc ou prélèvement de
 * composant : limite et exemption, puis le compte, seulement si le joueur est limité et non exempté. Hors ligne : les dernières
 * limite et exemption connues ({@link ShipLimitCache}, notées à la connexion et à chaque contrôle en ligne), sinon le réglage du
 * serveur, le temps qu'une demande à LuckPerms ({@link RemoteLimits}) les remplisse. Fil du serveur, sauf {@link #setExternal}.
 */
public final class ShipLimits {
	/** Méta LuckPerms de la limite d'un joueur ({@code /lp group vip meta set spacecraft.max_ships 8}). */
	public static final String META_KEY = "spacecraft.max_ships";
	/** Permission d'exemption ({@code /lp group staff permission set spacecraft.max_ships.bypass true}). */
	public static final String BYPASS_PERMISSION = "spacecraft.max_ships.bypass";

	static final String KEY_REACHED = "message.spacecraft.ship.limit.reached";
	static final String KEY_REACHED_DETACH = "message.spacecraft.ship.limit.reached_detach";
	static final String KEY_DETAIL = "message.spacecraft.ship.limit.detail";
	static final String KEY_PART = "message.spacecraft.ship.limit.part";
	static final String KEY_IN_WORLD = "message.spacecraft.ship.limit.in_world";
	static final String KEY_STORED = "message.spacecraft.ship.limit.stored";
	static final String KEY_STATUS = "message.spacecraft.ship.limit.status";
	static final String KEY_STATUS_UNLIMITED = "message.spacecraft.ship.limit.status_unlimited";
	static final String KEY_STATUS_EXEMPT = "message.spacecraft.ship.limit.status_exempt";
	static final String KEY_SOURCE_RANK = "message.spacecraft.ship.limit.source.rank";
	static final String KEY_SOURCE_DEFAULT = "message.spacecraft.ship.limit.source.default";
	static final String KEY_OFFLINE_NOTE = "message.spacecraft.ship.limit.offline_note";
	static final String KEY_RANK_UNAVAILABLE = "message.spacecraft.ship.limit.rank_unavailable";
	static final String KEY_BYPASS_UNAVAILABLE = "message.spacecraft.ship.limit.bypass_unavailable";
	static final String KEY_RANK_CACHED = "message.spacecraft.ship.limit.rank_cached";
	static final String KEY_BYPASS_CACHED = "message.spacecraft.ship.limit.bypass_cached";
	static final String KEY_LIST_ENTRY = "message.spacecraft.ship.limit.list_entry";
	static final String KEY_LIST_BLOCKS = "message.spacecraft.ship.limit.list_blocks";
	static final String KEY_LIST_UNLOADED = "message.spacecraft.ship.limit.list_unloaded";
	static final String KEY_LIST_EXTERNAL = "message.spacecraft.ship.limit.list_external";
	static final String KEY_LIST_MORE = "message.spacecraft.ship.limit.list_more";
	static final String KEY_REACHED_BASE = "message.spacecraft.ship.limit.reached_base";
	static final String KEY_SHIPS_ONE = "message.spacecraft.ship.limit.ships_one";
	static final String KEY_SHIPS_MANY = "message.spacecraft.ship.limit.ships_many";
	static final String KEY_BASES_ONE = "message.spacecraft.ship.limit.bases_one";
	static final String KEY_BASES_MANY = "message.spacecraft.ship.limit.bases_many";
	static final String KEY_LIST_BASE = "message.spacecraft.ship.limit.list_base";
	static final String KEY_REACHED_GROW = "message.spacecraft.ship.limit.reached_grow";
	static final String KEY_REACHED_DISASSEMBLE_BASE = "message.spacecraft.ship.limit.reached_disassemble_base";

	/** Vaisseaux du monde (puis bases) listés au plus par {@code /spacecraft ship limit}, puis « … et N autres ». */
	public static final int MAX_LISTED = 20;
	/** Durée (ticks) d'un refus de base mémorisé : une soudeuse bloquée ne recompte pas à chaque tick. */
	public static final int BASE_REFUSAL_MEMO_TICKS = 20;

	/** Vaisseaux déclarés par d'autres mods, par mod, dans l'ordre de déclaration. Gardé par lui-même ; copié à chaque compte. */
	private static final Map<String, Provider> PROVIDERS = new LinkedHashMap<>();
	/** Erreurs des fournisseurs, une ligne par minute et par mod au plus (fil du serveur). */
	private static final Map<String, LogThrottle> PROVIDER_LOGS = new HashMap<>();
	/** Métas illisibles : une ligne par minute au plus (fil du serveur). */
	private static final LogThrottle META_LOG = new LogThrottle(LogThrottle.MINUTE);
	/**
	 * Refus de base encore valables, par propriétaire ({@link #BASE_REFUSAL_MEMO_TICKS}) ; oubliés dès que son compte baisse (base
	 * retirée ou passée à un autre, vaisseau disparu : {@link #countDropped}). Fil du serveur.
	 */
	private static final Map<UUID, Refused> BASE_REFUSALS = new HashMap<>();
	/** Joueurs prévenus d'un refus de base ce tick ({@link #notifyBaseRefusal}) ; fil du serveur. */
	private static final Set<UUID> NOTIFIED = new HashSet<>();
	private static long notifiedTick = Long.MIN_VALUE;

	private ShipLimits() {
	}

	private record Provider(String modId, Component label, Function<UUID, ? extends Collection<UUID>> ships) {
	}

	private record Refused(long untilTick, Reason reason, int limit, Component message) {
	}

	/** Origine de la limite appliquée. */
	public enum Source {
		/** Méta du grade ({@value #META_KEY}). */
		RANK,
		/** Réglage du serveur ({@link ShipLimitSettings#DEFAULT_LIMIT}). */
		DEFAULT
	}

	/** Limite appliquée (0 : pas de limite) et son origine. */
	public record Limit(int value, Source source) {
		public boolean unlimited() {
			return value <= 0;
		}
	}

	/** Création refusée, pour le message : même compte et même détail, une explication de plus pour les articulations. */
	public enum Reason {
		/** Assemblage d'un vaisseau ({@code ShipAssembler}). */
		ASSEMBLE(KEY_REACHED, "Limite de vaisseaux et de bases atteinte : %s/%s%s"),
		/** Détachement volontaire d'une sous-grille : elle deviendrait un vaisseau compté. */
		DETACH(KEY_REACHED_DETACH, "Limite de vaisseaux et de bases atteinte : %s/%s%s ; détachée, la tête serait un vaisseau de plus"),
		/**
		 * Désassemblage par un joueur dont le compte, après l'opération, dépasserait la limite : ses blocs remis au monde feraient
		 * compter une base de plus (ses têtes d'articulation y restent liées, elles n'ajoutent rien). Message : le total après
		 * l'opération, la limite, le détail du compte actuel, le total actuel.
		 */
		DISASSEMBLE_BASE(KEY_REACHED_DISASSEMBLE_BASE, "Limite de vaisseaux et de bases dépassée : %1$s/%2$s après le désassemblage, contre "
			+ "%4$s aujourd'hui%3$s ; il deviendrait une base", true),
		/** Bloc fonctionnel posé dans le monde qui commencerait une base séparée. */
		BASE(KEY_REACHED_BASE, "Limite de vaisseaux et de bases atteinte : %s/%s%s ; ce bloc commencerait une nouvelle base (posez-le contre "
			+ "une base existante)", false),
		/** Deuxième bloc d'une grille d'un seul bloc, vaisseau ou base : elle ne comptait pas, elle compterait. */
		GROW(KEY_REACHED_GROW, "Limite de vaisseaux et de bases atteinte : %s/%s%s ; une grille d'un seul bloc ne compte pas, avec un bloc de "
			+ "plus elle compterait");

		private final String key;
		private final String fallback;
		/** Le message donne le total après l'opération (désassemblage), sinon le total actuel. */
		private final boolean after;

		Reason(String key, String fallback) {
			this(key, fallback, false);
		}

		Reason(String key, String fallback, boolean after) {
			this.key = key;
			this.fallback = fallback;
			this.after = after;
		}
	}

	/**
	 * Vaisseau compté dans le monde : dimension, position monde de son centre de masse, nombre de blocs ({@code -1} : déchargé, lu
	 * au registre).
	 */
	public record Located(UUID ship, ResourceKey<Level> dimension, Vec3 position, int blocks) {
		public boolean loaded() {
			return blocks >= 0;
		}

		/** Ligne de la liste : « - vaisseau dimension (x y z) : N blocs, n° id » ou « … : déchargé, n° id ». */
		Component line(Object id) {
			Component state = loaded() ? Component.translatableWithFallback(KEY_LIST_BLOCKS, "%s blocs", blocks)
				: Component.translatableWithFallback(KEY_LIST_UNLOADED, "déchargé");
			return Component.translatableWithFallback(KEY_LIST_ENTRY, "- vaisseau %1$s (%2$s %3$s %4$s) : %5$s, n° %6$s",
				dimension.identifier().toString(), Math.round(position.x), Math.round(position.y), Math.round(position.z), state, id);
		}
	}

	/**
	 * Base comptée : identifiant au registre ({@link BaseRegistry}), dimension, ancre (un de ses blocs fonctionnels), blocs
	 * fonctionnels à la dernière observation.
	 */
	public record LocatedBase(long id, ResourceKey<Level> dimension, BlockPos anchor, int functional) {
		/** Ligne de la liste : « - base dimension (x y z) : N blocs fonctionnels, n° id ». */
		Component line(Object id) {
			return Component.translatableWithFallback(KEY_LIST_BASE, "- base %1$s (%2$s %3$s %4$s) : %5$s blocs fonctionnels, n° %6$s",
				dimension.identifier().toString(), anchor.getX(), anchor.getY(), anchor.getZ(), functional, id);
		}
	}

	/**
	 * Compte d'un joueur ({@link ShipLimitRules.Tally}), libellés des fournisseurs externes dans le même ordre, vaisseaux comptés
	 * dans le monde ({@code tally.world()} lignes) et bases comptées ({@code tally.bases()} lignes).
	 */
	public record Count(ShipLimitRules.Tally tally, List<Component> labels, List<Located> ships, List<LocatedBase> bases) {
		public Count {
			labels = List.copyOf(labels);
			ships = List.copyOf(ships);
			bases = List.copyOf(bases);
		}

		public int total() {
			return tally.total();
		}

		/**
		 * Détail du compte, précédé d'une espace : « (dans le monde : 3 vaisseaux, 1 base ; au hangar : 1) », avec les bases s'il y
		 * en a et chaque fournisseur qui compte au moins un vaisseau ; vide s'il n'y a ni base ni fournisseur qui compte.
		 */
		public Component detail() {
			List<Component> groups = new ArrayList<>();
			for (int i = 0; i < tally.external().size(); i++) {
				int count = tally.external().get(i);
				if (count > 0) {
					groups.add(part(labels.get(i), count));
				}
			}
			if (groups.isEmpty() && tally.bases() == 0) {
				return Component.empty();
			}
			List<Component> world = new ArrayList<>(2);
			world.add(tally.world() == 1 ? Component.translatableWithFallback(KEY_SHIPS_ONE, "%s vaisseau", tally.world())
				: Component.translatableWithFallback(KEY_SHIPS_MANY, "%s vaisseaux", tally.world()));
			if (tally.bases() > 0) {
				world.add(tally.bases() == 1 ? Component.translatableWithFallback(KEY_BASES_ONE, "%s base", tally.bases())
					: Component.translatableWithFallback(KEY_BASES_MANY, "%s bases", tally.bases()));
			}
			groups.addFirst(part(Component.translatableWithFallback(KEY_IN_WORLD, "dans le monde"),
				ComponentUtils.formatList(world, Component.literal(", "))));
			return Component.translatableWithFallback(KEY_DETAIL, " (%s)", ComponentUtils.formatList(groups, Component.literal(" ; ")));
		}

		private static Component part(Component label, Object count) {
			return Component.translatableWithFallback(KEY_PART, "%s : %s", label, count);
		}

		/** Identifiant montré de chaque vaisseau compté ({@link GridIds}). */
		public Map<UUID, String> shipIds() {
			return GridIds.ofShips(ships.stream().map(Located::ship).toList(), bases.stream().map(LocatedBase::id).toList());
		}

		/** Identifiants de toutes les grilles comptées dans le monde, vaisseaux puis bases (complétion de la commande de suppression). */
		public List<String> ids() {
			List<String> ids = new ArrayList<>(shipIds().values());
			for (LocatedBase base : bases) {
				ids.add(Long.toString(base.id()));
			}
			return ids;
		}

		/** Grille comptée que désigne {@code text} ({@link GridIds#find}). */
		public GridIds.Match find(String text) {
			return GridIds.find(text, ships.stream().map(Located::ship).toList(), bases.stream().map(LocatedBase::id).toList());
		}

		/**
		 * Liste de {@code /spacecraft ship limit}, pour retrouver ce qui compte (débris d'une scission compris) : une ligne par
		 * vaisseau du monde (par dimension, puis position), {@value ShipLimits#MAX_LISTED} au plus puis « … et N autres », de même
		 * une ligne par base, chacune avec son identifiant, puis une ligne par fournisseur externe qui compte au moins un vaisseau.
		 * {@code own} : le joueur regarde ses propres grilles, chaque identifiant se clique et prépare sa suppression.
		 */
		public List<Component> listing(boolean own) {
			Map<UUID, String> shipIds = shipIds();
			List<Located> sorted = new ArrayList<>(ships);
			sorted.sort(Comparator.comparing((Located located) -> located.dimension().identifier().toString())
				.thenComparingDouble(located -> located.position().x).thenComparingDouble(located -> located.position().z));
			List<Component> lines = new ArrayList<>();
			for (int i = 0; i < Math.min(MAX_LISTED, sorted.size()); i++) {
				String id = shipIds.get(sorted.get(i).ship());
				lines.add(sorted.get(i).line(own ? GridDeletion.link(id) : id));
			}
			if (sorted.size() > MAX_LISTED) {
				lines.add(Component.translatableWithFallback(KEY_LIST_MORE, "… et %s autres", sorted.size() - MAX_LISTED));
			}
			List<LocatedBase> sortedBases = new ArrayList<>(bases);
			sortedBases.sort(Comparator.comparing((LocatedBase base) -> base.dimension().identifier().toString())
				.thenComparingInt(base -> base.anchor().getX()).thenComparingInt(base -> base.anchor().getZ()));
			for (int i = 0; i < Math.min(MAX_LISTED, sortedBases.size()); i++) {
				LocatedBase base = sortedBases.get(i);
				lines.add(base.line(own ? GridDeletion.link(Long.toString(base.id())) : base.id()));
			}
			if (sortedBases.size() > MAX_LISTED) {
				lines.add(Component.translatableWithFallback(KEY_LIST_MORE, "… et %s autres", sortedBases.size() - MAX_LISTED));
			}
			for (int i = 0; i < tally.external().size(); i++) {
				int count = tally.external().get(i);
				if (count > 0) {
					lines.add(Component.translatableWithFallback(KEY_LIST_EXTERNAL, "- %s : %s", labels.get(i), count));
				}
			}
			return lines;
		}
	}

	/**
	 * État d'un joueur pour {@code /spacecraft ship limit} : compte, limite, exemption ; {@code notes}, ajoutées à la ligne d'état
	 * (hors ligne, grade ou exemption illisibles à distance et ce qui s'applique à la place).
	 */
	public record Status(Component name, Count count, Limit limit, boolean exempt, List<Component> notes) {
		public Status {
			notes = List.copyOf(notes);
		}

		/** Comme {@link #message(boolean)}, sans lien de suppression (joueur regardé par un opérateur). */
		public Component message() {
			return message(false);
		}

		/**
		 * Ligne d'état et ses notes, puis la liste des vaisseaux et des bases comptés ({@link Count#listing}), une ligne chacun ;
		 * {@code own} : le joueur regarde ses propres grilles, leurs identifiants se cliquent.
		 */
		public Component message(boolean own) {
			MutableComponent line;
			if (exempt) {
				line = Component.translatableWithFallback(KEY_STATUS_EXEMPT, "%1$s : %2$s vaisseaux et bases, exempté de la limite%3$s", name,
					count.total(), count.detail());
			} else if (limit.unlimited()) {
				line = Component.translatableWithFallback(KEY_STATUS_UNLIMITED, "%1$s : %2$s vaisseaux et bases, pas de limite%3$s", name,
					count.total(), count.detail());
			} else {
				Component source = limit.source() == Source.RANK
					? Component.translatableWithFallback(KEY_SOURCE_RANK, "grade")
					: Component.translatableWithFallback(KEY_SOURCE_DEFAULT, "réglage du serveur");
				line = Component.translatableWithFallback(KEY_STATUS, "%1$s : %2$s/%3$s vaisseaux et bases, limite du %5$s%4$s", name, count.total(),
					limit.value(), count.detail(), source);
			}
			for (Component note : notes) {
				line.append(" ").append(note);
			}
			for (Component entry : count.listing(own)) {
				line.append("\n").append(entry);
			}
			return line;
		}
	}

	/**
	 * Journal du démarrage (serveur dédié) : vaisseaux du registre dont le propriétaire n'est pas encore noté, bases suivies.
	 * Connexion : limite et exemption du joueur notées ({@link ShipLimitCache}). Arrêt : demandes à LuckPerms en cours et refus de
	 * base mémorisés oubliés.
	 */
	public static void initialize() {
		ServerLifecycleEvents.SERVER_STARTED.register(ShipLimits::reportAbsentDimensions);
		ServerLifecycleEvents.SERVER_STARTED.register(ShipLimits::reportUnknownOwners);
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> remember(handler.player));
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			RemoteLimits.forget(null);
			BASE_REFUSALS.clear();
			NOTIFIED.clear();
			notifiedTick = Long.MIN_VALUE;
		});
	}

	/**
	 * Démarrage : les bases notées dans une dimension absente sont signalées dans le journal, jamais retirées (revue 3, n1). Un mod
	 * retiré ne la rechargera plus, mais un mod qui crée ses mondes après le démarrage (Fantasy, multimondes) la rechargera, et
	 * ses bases y gardent leur identifiant. Un administrateur oublie les premières avec {@code forget_base}.
	 */
	private static void reportAbsentDimensions(MinecraftServer server) {
		BaseRegistry registry = BaseRegistry.get(server);
		if (!registry.active()) {
			return;
		}
		Set<ResourceKey<Level>> dimensions = new HashSet<>();
		for (ServerLevel level : server.getAllLevels()) {
			dimensions.add(level.dimension());
		}
		registry.countOutside(dimensions).forEach((dimension, count) -> SpaceCraft.LOGGER.warn("Limite de vaisseaux : {} base(s) "
			+ "notée(s) dans la dimension {}, absente au démarrage (mod retiré, ou monde créé plus tard) : toujours comptée(s) ; "
			+ "/spacecraft ship limit forget_base <id> pour les oublier (identifiants : /spacecraft ship limit <joueur>)", count,
			dimension.identifier()));
	}

	private static void reportUnknownOwners(MinecraftServer server) {
		if (!server.isDedicatedServer()) {
			return;
		}
		long unknown = ShipRegistry.get(server).entries().values().stream().filter(entry -> !entry.ownerKnown()).count();
		if (unknown > 0) {
			SpaceCraft.LOGGER.info("Limite de vaisseaux : {} vaisseau(x) du registre sans propriétaire noté (registre d'avant la limite), "
				+ "comptés dès leur prochain chargement", unknown);
		}
		if (StaticGridBases.ensureActive(server)) {
			SpaceCraft.LOGGER.info("Limite de vaisseaux : les bases comptent aussi (groupes de blocs du mod posés dans le monde, avec au moins "
				+ "un bloc fonctionnel) ; {} notée(s), une base encore jamais vue compte dès que ses chunks se chargent",
				BaseRegistry.get(server).size());
		}
	}

	// --- Fournisseurs externes (ShipLimitApi) ---------------------------------------------------------------------

	/**
	 * Déclare (ou remplace) les vaisseaux que le mod {@code modId} garde hors du monde, par propriétaire ; {@code ships == null} retire
	 * la déclaration ; {@code label == null} : « rangés ». N'importe quel fil.
	 */
	public static void setExternal(String modId, @Nullable Component label, @Nullable Function<UUID, ? extends Collection<UUID>> ships) {
		synchronized (PROVIDERS) {
			if (ships == null) {
				PROVIDERS.remove(modId);
			} else {
				Component shown = label != null ? label : Component.translatableWithFallback(KEY_STORED, "rangés");
				PROVIDERS.put(modId, new Provider(modId, shown, ships));
			}
		}
	}

	private static List<Provider> providers() {
		synchronized (PROVIDERS) {
			return List.copyOf(PROVIDERS.values());
		}
	}

	// --- Compte ---------------------------------------------------------------------------------------------------

	/**
	 * Vaisseaux de {@code owner} dans le monde : chargés (copies valides, toutes les dimensions), puis ceux du registre qui ne sont
	 * pas chargés ; ni les sous-grilles ni les vaisseaux d'un seul bloc ne comptent. Fil du serveur.
	 */
	public static Set<UUID> ownedInWorld(MinecraftServer server, UUID owner) {
		Set<UUID> owned = new LinkedHashSet<>();
		for (Located located : locatedInWorld(server, owner)) {
			owned.add(located.ship());
		}
		return owned;
	}

	/** Comme {@link #ownedInWorld}, avec la dimension, la position et les blocs de chacun (pour la liste de la commande). */
	public static List<Located> locatedInWorld(MinecraftServer server, UUID owner) {
		Set<UUID> loaded = new HashSet<>();
		Map<UUID, Located> owned = new LinkedHashMap<>();
		for (ServerLevel level : server.getAllLevels()) {
			for (ShipEntity ship : ShipManager.get(level).ships()) {
				if (ship.isRemoved() || ship.isStaleCopy()) {
					continue;
				}
				loaded.add(ship.getUUID());
				if (owner.equals(ship.owner()) && !ship.dock().isSubgrid() && !SingleBlockGrids.isSingle(ship)) {
					Vector3dc position = ship.getTransform().position();
					owned.putIfAbsent(ship.getUUID(), new Located(ship.getUUID(), level.dimension(), new Vec3(position.x(), position.y(), position.z()),
						ship.getStorage().builtCount()));
				}
			}
		}
		for (Map.Entry<UUID, ShipRegistry.Entry> known : ShipRegistry.get(server).entries().entrySet()) {
			ShipRegistry.Entry entry = known.getValue();
			if (!loaded.contains(known.getKey()) && !entry.subgrid() && !entry.single() && entry.owner().filter(owner::equals).isPresent()) {
				owned.putIfAbsent(known.getKey(), new Located(known.getKey(), entry.dimension(), entry.position(), -1));
			}
		}
		return new ArrayList<>(owned.values());
	}

	/**
	 * Compte complet de {@code owner} : vaisseaux du monde, chaque fournisseur externe (une erreur compte pour 0), puis ses bases
	 * de plus d'un bloc si une limite est en usage (registre mis à jour d'abord : passage des grilles statiques, sans effet si
	 * rien n'a changé). Une base que son propriétaire est en train de supprimer ({@link BaseRemoval}) ne compte déjà plus, ni les
	 * morceaux qu'il en reste. Fil du serveur.
	 */
	public static Count count(MinecraftServer server, UUID owner) {
		List<Located> located = locatedInWorld(server, owner);
		Set<UUID> world = new HashSet<>();
		for (Located ship : located) {
			world.add(ship.ship());
		}
		List<Provider> providers = providers();
		List<Collection<UUID>> external = new ArrayList<>(providers.size());
		List<Component> labels = new ArrayList<>(providers.size());
		for (Provider provider : providers) {
			external.add(external(server, provider, owner));
			labels.add(provider.label());
		}
		List<LocatedBase> bases = new ArrayList<>();
		if (StaticGridBases.ensureActive(server)) {
			StaticGridBases.refresh(server);
			for (BaseRegistry.Base base : BaseRegistry.get(server).ownedBy(owner)) {
				if (!base.single() && !BaseRemoval.covers(base.dimension(), base.anchor())) {
					bases.add(new LocatedBase(base.id(), base.dimension(), base.anchor(), base.functional()));
				}
			}
		}
		return new Count(ShipLimitRules.tally(world, bases.size(), external), labels, located, bases);
	}

	/** Vaisseaux de {@code owner} déclarés par un fournisseur, copiés ; vide s'il lève ou rend {@code null} (journal limité). */
	private static Collection<UUID> external(MinecraftServer server, Provider provider, UUID owner) {
		try {
			Collection<UUID> ids = provider.ships().apply(owner);
			return ids == null ? List.of() : new ArrayList<>(ids);
		} catch (RuntimeException | LinkageError e) {
			LogThrottle throttle = PROVIDER_LOGS.computeIfAbsent(provider.modId(), id -> new LogThrottle(LogThrottle.MINUTE));
			if (throttle.shouldLog(server.getTickCount())) {
				SpaceCraft.LOGGER.warn("Limite de vaisseaux : les vaisseaux déclarés par {} sont illisibles ({}), comptés pour 0 "
					+ "(+{} erreur(s) tue(s) depuis la ligne précédente)", provider.modId(), e.toString(), throttle.takeSuppressed(), e);
			}
			return List.of();
		}
	}

	// --- Limite et exemption --------------------------------------------------------------------------------------

	/** Limite du joueur connecté : méta du grade (couture de test d'abord), sinon le réglage du serveur. Fil du serveur. */
	public static Limit limitOf(ServerPlayer player) {
		String raw = TestHooks.shipLimitMeta(player.getUUID());
		if (raw == null) {
			raw = FabricPermissions.option(player, META_KEY).orElse(null);
		}
		return resolve(player.level().getServer(), raw, player.getScoreboardName());
	}

	/** Limite d'après une méta lue ({@code null} : absente) ; illisible : le réglage, avec un avertissement limité. */
	static Limit resolve(MinecraftServer server, @Nullable String raw, String who) {
		if (raw != null) {
			OptionalInt parsed = ShipLimitRules.parseLimit(raw);
			if (parsed.isPresent()) {
				return new Limit(parsed.getAsInt(), Source.RANK);
			}
			if (META_LOG.shouldLog(server.getTickCount())) {
				SpaceCraft.LOGGER.warn("Limite de vaisseaux : méta {} illisible pour {} (« {} », entier positif ou nul attendu) : réglage {} "
					+ "appliqué (+{} semblable(s) tu(s) depuis la ligne précédente)", META_KEY, who, raw, ShipLimitSettings.DEFAULT_LIMIT_NAME,
					META_LOG.takeSuppressed());
			}
		}
		return defaultLimit();
	}

	/** Réglage du serveur {@link ShipLimitSettings#DEFAULT_LIMIT} (0 : pas de limite). */
	public static Limit defaultLimit() {
		return new Limit(ShipLimitSettings.DEFAULT_LIMIT.get(), Source.DEFAULT);
	}

	/**
	 * Exempté de la limite : permission {@value #BYPASS_PERMISSION} (LuckPerms), sinon opérateur ; couture de test. Jamais un faux
	 * joueur (automate d'un autre mod, agent d'une grille : il porterait les droits d'un opérateur).
	 */
	public static boolean exempt(ServerPlayer player) {
		return !(player instanceof FakePlayer)
			&& (TestHooks.shipLimitBypass(player.getUUID()) || FabricPermissions.checkOrGamemaster(player, BYPASS_PERMISSION));
	}

	/**
	 * Refus d'un nouvel assemblage par {@code actor} depuis {@code start}, ou {@code null} s'il est permis : pas un joueur du
	 * serveur, pas de limite, exempté, moins de vaisseaux et de bases que sa limite, ou assemblage de sa propre base (une base
	 * devient un vaisseau : compte inchangé, permis même au-dessus de la limite ; sauf une base d'un seul bloc sans tête
	 * d'articulation, qui ne compte pas). Le message dit où il en est (« Limite de vaisseaux et de bases
	 * atteinte : 5/5 (dans le monde : 3 vaisseaux, 1 base ; au hangar : 1) »). Fil du serveur ; ne modifie que les valeurs
	 * connues du joueur ({@link ShipLimitCache}).
	 */
	public static @Nullable Component refusal(Player actor, ServerLevel level, BlockPos start) {
		if (!(actor instanceof ServerPlayer player)) {
			return null;
		}
		Limit limit = limitOf(player);
		boolean exempt = exempt(player);
		remember(player, limit, exempt);
		if (limit.unlimited() || exempt) {
			return null;
		}
		BaseRegistry.Base base = StaticGridBases.baseAt(level, start);
		if (base != null && !base.single() && base.owner().filter(player.getUUID()::equals).isPresent()) {
			return null;
		}
		return reached(level.getServer(), player.getUUID(), limit, Reason.ASSEMBLE);
	}

	/**
	 * Refus de la pose dans le monde d'un bloc ({@code state} en {@code pos}) par {@code placer}, ou {@code null} : refusé
	 * seulement si son propriétaire est limité, non exempté, à sa limite, et que le bloc, à coup sûr, commencerait une nouvelle
	 * base séparée (bloc fonctionnel ; {@link StaticGridManager#wouldStartNewGrid}) ou ferait compter une de ses bases d'un seul
	 * bloc ({@link StaticGridBases#growsSingleBase}) ; agrandir une base qui compte, y compris à travers l'armure, ou en relier
	 * une ne l'est jamais. Sans poseur, faux joueur d'un autre mod ou bloc qui n'est d'aucune grille : jamais. Du moins cher au
	 * plus cher : sans limite en usage, quelques lectures et aucun parcours. Un refus est mémorisé {@value
	 * #BASE_REFUSAL_MEMO_TICKS} ticks par propriétaire. À appeler avant tout prélèvement. Fil du serveur.
	 */
	public static @Nullable Component baseRefusal(ServerLevel level, BlockPos pos, BlockState state, @Nullable Player placer) {
		// Bloc de plusieurs cases posé par une case secondaire : jugé en entier, depuis sa case principale.
		MultiCellBlock.Cell main = MultiCellBlock.main(pos, state);
		if (main != null) {
			pos = main.pos();
			state = main.state();
		}
		boolean functional = SEEntityBlock.isFunctional(state);
		if (placer == null || !functional && !GridMembership.isMember(state) || !GridAgent.mayOwnPlaced(placer)) {
			return null;
		}
		MinecraftServer server = level.getServer();
		UUID owner = placer.getUUID();
		Limit limit = placementLimit(server, owner);
		if (limit == null) {
			return null;
		}
		Reason reason;
		if (functional && StaticGridManager.get(level).wouldStartNewGrid(pos, state)) {
			reason = Reason.BASE;
		} else if (StaticGridBases.growsSingleBase(level, pos, state, owner)) {
			reason = Reason.GROW;
		} else {
			return null;
		}
		return memoized(server, owner, limit, reason);
	}

	/**
	 * Refus d'un bloc de plus à {@code ship} (pose à bord, tête d'articulation sur sa base), ou {@code null} : refusé seulement si ce
	 * vaisseau n'a qu'un bloc et ne porte rien ({@link SingleBlockGrids#isSingle(ShipEntity)}), donc ne compte pas encore, et que son
	 * propriétaire est à sa limite, quel que soit le poseur. Jamais pour une sous-grille (son groupe compte déjà) ni un vaisseau sans
	 * propriétaire. Un refus est mémorisé comme ceux de {@link #baseRefusal} (soudeuse qui réessaie à chaque tick). À appeler avant
	 * tout prélèvement. Fil du serveur.
	 */
	public static @Nullable Component growthRefusal(ShipEntity ship) {
		UUID owner = ship.owner();
		if (owner == null || ship.dock().isSubgrid() || !(ship.level() instanceof ServerLevel level) || !SingleBlockGrids.isSingle(ship)) {
			return null;
		}
		MinecraftServer server = level.getServer();
		Limit limit = placementLimit(server, owner);
		return limit == null ? null : memoized(server, owner, limit, Reason.GROW);
	}

	/**
	 * Refus d'une tête d'articulation donnée à la base posée en {@code pos} dans le monde, ou {@code null} : comme
	 * {@link #growthRefusal(ShipEntity)}, seulement si cette base d'articulation est toute sa grille ({@link BaseRegistry.Base#single}),
	 * qui ne compte pas encore. Base pas encore suivie ou sans propriétaire : jamais. Fil du serveur.
	 */
	public static @Nullable Component growthRefusal(ServerLevel level, BlockPos pos) {
		BaseRegistry.Base base = StaticGridBases.baseAt(level, pos);
		UUID owner = base == null || !base.single() ? null : base.owner().orElse(null);
		if (owner == null) {
			return null;
		}
		MinecraftServer server = level.getServer();
		Limit limit = placementLimit(server, owner);
		return limit == null ? null : memoized(server, owner, limit, Reason.GROW);
	}

	/**
	 * Limite à contrôler à une pose ({@link #enforcedLimit}), ou {@code null}. Sans limite en usage : une lecture, rien n'est noté, et
	 * aucune demande à LuckPerms pour un propriétaire hors ligne (soudeuse).
	 */
	private static @Nullable Limit placementLimit(MinecraftServer server, UUID owner) {
		ServerPlayer online = server.getPlayerList().getPlayer(owner);
		if (online != null) {
			Limit limit = limitOf(online);
			if (limit.unlimited() && limit.source() == Source.DEFAULT) {
				return null;
			}
		} else if (!limitsInUse(server)) {
			return null;
		}
		return enforcedLimit(server, owner);
	}

	/** Refus d'un vaisseau ou d'une base de plus, gardé {@value #BASE_REFUSAL_MEMO_TICKS} ticks tant que la limite ne change pas. */
	private static @Nullable Component memoized(MinecraftServer server, UUID owner, Limit limit, Reason reason) {
		long now = server.getTickCount();
		Refused memo = BASE_REFUSALS.get(owner);
		if (memo != null && now < memo.untilTick() && memo.reason() == reason && memo.limit() == limit.value()) {
			return memo.message();
		}
		Component refusal = reached(server, owner, limit, reason);
		if (refusal != null) {
			BASE_REFUSALS.put(owner, new Refused(now + BASE_REFUSAL_MEMO_TICKS, reason, limit.value(), refusal));
		} else {
			BASE_REFUSALS.remove(owner);
		}
		return refusal;
	}

	/** Une limite est-elle en usage (réglage au-dessus de 0, ou un joueur noté avec une méta au-dessus de 0) ? Rien n'est créé. */
	private static boolean limitsInUse(MinecraftServer server) {
		ShipLimitCache cache = ShipLimitCache.existing(server);
		return ShipLimitRules.limitsInUse(ShipLimitSettings.DEFAULT_LIMIT.get(), cache == null ? 0 : cache.rankLimited());
	}

	/** Note la limite et l'exemption d'un joueur connecté (jamais d'un faux joueur), pour les contrôles faits en son absence. */
	private static void remember(ServerPlayer player) {
		if (!(player instanceof FakePlayer)) {
			remember(player, limitOf(player), exempt(player));
		}
	}

	private static void remember(ServerPlayer player, Limit limit, boolean exempt) {
		if (!(player instanceof FakePlayer)) {
			ShipLimitCache.get(player.level().getServer()).remember(player.getUUID(), ShipLimitCache.Known.of(limit, exempt));
		}
	}

	/** Oublie la limite connue d'un joueur, sa demande à LuckPerms en cours et son refus de base mémorisé (tests). */
	public static void forget(MinecraftServer server, UUID player) {
		ShipLimitCache.get(server).forget(player);
		RemoteLimits.forget(player);
		BASE_REFUSALS.remove(player);
	}

	/**
	 * Refus d'un nouveau vaisseau compté pour {@code owner}, créé sans qu'il agisse forcément lui-même (détachement
	 * d'une sous-grille, désassemblage, par un allié à l'écran ou par un automate), ou {@code null} s'il est permis.
	 * Propriétaire connecté : la règle de l'assemblage (méta, exemption). Hors ligne : ses dernières limite et exemption connues
	 * ({@link ShipLimitCache}) ; jamais vues, une demande à LuckPerms part en fond ({@link RemoteLimits#request}) et le réglage
	 * {@code ships.default_limit} s'applique sans exemption tant qu'elle n'a pas répondu. Sans propriétaire : jamais compté, jamais
	 * refusé. Fil du serveur ; ne modifie que les valeurs connues.
	 */
	public static @Nullable Component refusalFor(MinecraftServer server, @Nullable UUID owner, Reason reason) {
		if (owner == null) {
			return null;
		}
		Limit limit = enforcedLimit(server, owner);
		return limit == null ? null : reached(server, owner, limit, reason);
	}

	/**
	 * Limite qui s'applique à {@code owner}, ou {@code null} s'il n'en a pas ou en est exempté. Connecté : sa méta et son exemption
	 * (notées). Hors ligne : ses dernières connues ({@link ShipLimitCache}) ; jamais vues, une demande à LuckPerms part en fond et
	 * le réglage du serveur s'applique sans exemption tant qu'elle n'a pas répondu.
	 */
	private static @Nullable Limit enforcedLimit(MinecraftServer server, UUID owner) {
		ServerPlayer online = server.getPlayerList().getPlayer(owner);
		if (online != null) {
			Limit limit = limitOf(online);
			boolean exempt = exempt(online);
			remember(online, limit, exempt);
			return limit.unlimited() || exempt ? null : limit;
		}
		ShipLimitCache cache = ShipLimitCache.get(server);
		ShipLimitCache.Known known = cache.known(owner);
		if (known == null) {
			// Réponse déjà prête (sans LuckPerms) : notée avant le retour.
			RemoteLimits.request(server, owner);
			known = cache.known(owner);
		}
		Limit limit = known != null ? known.limit() : defaultLimit();
		return limit.unlimited() || known != null && known.exempt() ? null : limit;
	}

	/**
	 * Refus si un vaisseau ou une base de plus porterait le compte de {@code owner} au-delà de {@code limit} (limitée, exemption
	 * déjà vue), sinon {@code null}.
	 */
	private static @Nullable Component reached(MinecraftServer server, UUID owner, Limit limit, Reason reason) {
		Count count = count(server, owner);
		if (!ShipLimitRules.refuses(limit.value(), false, count.total())) {
			return null;
		}
		if (reason.after) {
			return Component.translatableWithFallback(reason.key, reason.fallback, count.total() + 1, limit.value(), count.detail(),
				count.total());
		}
		return Component.translatableWithFallback(reason.key, reason.fallback, count.total(), limit.value(), count.detail());
	}

	// --- Refus de base : mémo et message -------------------------------------------------------------------------

	/**
	 * Le compte de {@code owner} a baissé (base retirée du registre ou passée à un autre propriétaire, vaisseau disparu) : son
	 * refus de base mémorisé est oublié, la pose suivante recompte. Fil du serveur.
	 */
	public static void countDropped(@Nullable UUID owner) {
		if (owner != null) {
			BASE_REFUSALS.remove(owner);
		}
	}

	/**
	 * Prévient le joueur d'un refus de base à la pose d'un objet de bloc (message au-dessus de la barre, inventaire renvoyé pour
	 * que l'objet reste dans sa main) : une fois par tick au plus, même si un autre mod essaie la pose plusieurs fois.
	 */
	public static void notifyBaseRefusal(ServerPlayer player, Component refusal) {
		long tick = player.level().getServer().getTickCount();
		if (tick != notifiedTick) {
			notifiedTick = tick;
			NOTIFIED.clear();
		}
		if (NOTIFIED.add(player.getUUID())) {
			player.sendOverlayMessage(refusal);
			player.containerMenu.sendAllDataToRemote();
		}
	}

	// --- Bases fantômes -------------------------------------------------------------------------------------------

	/**
	 * Oublie la base {@code id} du registre ({@code /spacecraft ship limit forget_base}), ou rend {@code null} si elle n'y est pas.
	 * Ses grilles chargées sont revues au prochain passage : une base encore réelle est retrouvée tout de suite, sinon au prochain
	 * chargement de ses chunks, sous un nouvel identifiant. Fil du serveur.
	 */
	public static BaseRegistry.@Nullable Base forgetBase(MinecraftServer server, long id) {
		BaseRegistry.Base removed = BaseRegistry.get(server).remove(id);
		if (removed != null) {
			StaticGridBases.forgotten(server, removed.dimension(), id);
		}
		return removed;
	}

	// --- État (commande) --------------------------------------------------------------------------------------

	/** État d'un joueur connecté (limite et exemption notées). Fil du serveur. */
	public static Status status(ServerPlayer player) {
		Limit limit = limitOf(player);
		boolean exempt = exempt(player);
		remember(player, limit, exempt);
		return new Status(player.getName(), count(player.level().getServer(), player.getUUID()), limit, exempt, List.of());
	}

	/**
	 * État d'un joueur hors ligne d'après la réponse de LuckPerms ({@link RemoteLimits#lookup}, déjà notée si elle est complète).
	 * Méta illisible : la dernière limite connue, sinon le réglage du serveur ; exemption illisible : la dernière connue, sinon
	 * aucune ; chaque fois signalé. Fil du serveur.
	 */
	public static Status offlineStatus(MinecraftServer server, UUID player, String name, RemoteLimits.Answer answer) {
		ShipLimitCache.Known known = ShipLimitCache.get(server).known(player);
		List<Component> notes = new ArrayList<>();
		notes.add(Component.translatableWithFallback(KEY_OFFLINE_NOTE, "(hors ligne)"));
		Limit limit;
		if (!answer.rankUnavailable()) {
			limit = resolve(server, answer.raw(), name);
		} else if (known != null) {
			limit = known.limit();
			notes.add(Component.translatableWithFallback(KEY_RANK_CACHED, "(grade illisible : dernière limite connue appliquée)"));
		} else {
			limit = defaultLimit();
			notes.add(Component.translatableWithFallback(KEY_RANK_UNAVAILABLE, "(grade illisible : réglage du serveur appliqué)"));
		}
		boolean exempt;
		if (!answer.bypassUnavailable()) {
			exempt = answer.exempt();
		} else if (known != null) {
			exempt = known.exempt();
			notes.add(Component.translatableWithFallback(KEY_BYPASS_CACHED, "(exemption illisible : dernière connue appliquée)"));
		} else {
			exempt = false;
			notes.add(Component.translatableWithFallback(KEY_BYPASS_UNAVAILABLE, "(exemption illisible, non appliquée)"));
		}
		return new Status(Component.literal(name), count(server, player), limit, exempt, notes);
	}
}
