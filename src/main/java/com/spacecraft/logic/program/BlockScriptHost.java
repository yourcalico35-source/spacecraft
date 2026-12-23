package com.spacecraft.logic.program;

import com.spacecraft.content.blockentity.ConveyorSorterBlockEntity;
import com.spacecraft.content.blockentity.MachineBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionDef;
import com.spacecraft.logic.ActionGate;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.BlockActions;
import com.spacecraft.logic.BlockIndex;
import com.spacecraft.logic.CommonFields;
import com.spacecraft.logic.Construct;
import com.spacecraft.logic.ConstructResolver;
import com.spacecraft.logic.GridActions;
import com.spacecraft.logic.GridProperties;
import com.spacecraft.logic.ItemOrder;
import com.spacecraft.logic.PropertyDef;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.logic.TargetRights;
import com.spacecraft.script.ScriptAction;
import com.spacecraft.script.ScriptHost;
import com.spacecraft.script.ScriptValue;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/**
 * Hôte serveur d'un lancement de programme (P9_DESIGN §10.2) : la construction du bloc programmable
 * ({@link ConstructResolver}, résolue une fois par lancement), lue sans effet de bord ({@link PropertyRegistry},
 * {@link GridProperties}, inventaires) ; les actions ne sont que vérifiées ici (mêmes règles qu'{@code ActionService}),
 * puis exécutées par {@code ActionService} en fin de lancement réussi.
 *
 * <p>Droits (revue finale de P9, B1) : seuls les blocs que le propriétaire du bloc programmable a le droit de commander
 * ({@link TargetRights}) sont visibles — trouvés par nom, type ou groupe, lus, visés par une action ; les autres se comportent
 * comme absents. Une construction (grille statique, grilles amarrées) peut mêler les blocs de plusieurs joueurs.
 *
 * <p>Coûts facturés au compteur d'instructions : une demi-instruction par bloc pour une recherche par nom (une fois par nom
 * et par lancement), une par bloc pour une recherche par type (types en cache), une par membre d'un groupe (liste du groupe
 * gardée pour le lancement, facturée à chaque usage : {@code group} comme la vérification d'une action sur le groupe). Un
 * groupe est facturé pour ce que son parcours visite réellement (audit 6.H1, 2026-12-05 ; relecture), comme l'exécution de
 * l'action : une instruction par membre d'un propriétaire que le programme peut commander, visible ou non (protections à
 * sa position), et une seule pour tous les membres d'un autre propriétaire, sautés d'un coup. Les blocs qu'un autre joueur
 * ajoute au groupe ne coûtent donc rien au programme, et leur nombre ne se lit pas dans son coût (audit 6.B2).
 *
 * <p>Les réponses des protections du monde sont gardées d'un lancement à l'autre dans la mémoire partagée du propriétaire
 * ({@code ClaimsMemo}, audit 6.B1 ; multijoueur). Thread du serveur.
 */
final class BlockScriptHost implements ScriptHost {
	/** Noms et groupes gardés au plus par lancement. */
	private static final int CACHE_MAX = 256;

	private final GridContext context;
	private final SEBlockEntity self;
	private final Construct construct;
	private final @Nullable TargetRights rights;
	/** Recherches par nom déjà faites pendant ce lancement (une seule facturation par nom). */
	private final Map<String, ScriptValue.@Nullable Ref> names = new HashMap<>();
	/** Groupe lu pendant ce lancement : ses membres visibles, et le coût de son parcours (facturé à chaque usage). */
	private record GroupView(List<Construct.Located> visible, int cost) {
	}

	/** Groupes déjà lus pendant ce lancement. */
	private final Map<String, GroupView> groups = new HashMap<>();
	/** Identifiants de types déjà lus pendant ce lancement (bloc, type de block entity). */
	private final Map<Object, String> paths = new java.util.IdentityHashMap<>();

	BlockScriptHost(GridContext context, SEBlockEntity self) {
		this.context = context;
		this.self = self;
		this.construct = ConstructResolver.resolve(context);
		this.rights = context.level() instanceof ServerLevel level ? new TargetRights(new Agent.BlockAgent(self), level) : null;
	}

	/** Grilles de la construction (coût minimal d'un lancement, {@link ProgramScheduler}). */
	int memberCount() {
		return construct.members().size();
	}

	/** Droits du lancement (null hors serveur) : l'exécution des actions les reprend. */
	@Nullable TargetRights rights() {
		return rights;
	}

	/** Libellé d'un bloc : son nom, sinon son type. */
	static String label(SEBlockEntity blockEntity) {
		String name = blockEntity.customName();
		return name.isEmpty() ? kindOf(blockEntity) : name;
	}

	static String kindOf(SEBlockEntity blockEntity) {
		return BuiltInRegistries.BLOCK.getKey(blockEntity.getBlockState().getBlock()).getPath();
	}

	private static ScriptValue.Ref ref(SEBlockEntity blockEntity) {
		return new ScriptValue.Ref(blockEntity.blockId(), label(blockEntity));
	}

	/** Le propriétaire du programme peut-il voir et commander ce bloc ? */
	private boolean visible(GridContext member, SEBlockEntity blockEntity) {
		return rights == null || rights.allows(member, blockEntity);
	}

	/** Bloc visible de la référence, ou null (retiré, hors construction, ou hors des droits). */
	private @Nullable SEBlockEntity find(ScriptValue.Ref ref) {
		Construct.Located located = construct.find(ref.id());
		return located == null || !visible(located.context(), located.blockEntity()) ? null : located.blockEntity();
	}

	private int blockCount() {
		int count = 0;
		for (Construct.Member member : construct.members()) {
			count += member.grid().blockEntities().size();
		}
		return count;
	}

	/**
	 * Membres visibles du groupe (gardés pour le lancement) ; le coût du parcours facturé à chaque usage (audit 6.H1) : 1, plus
	 * une instruction par membre d'un propriétaire que le programme peut commander (visible ou non), plus une par autre
	 * propriétaire du groupe (ses membres sautés d'un coup, comme à l'exécution).
	 */
	private List<Construct.Located> groupMembers(String raw, Meter meter) {
		String name = CommonFields.sanitizeGroup(raw);
		GroupView view = groups.get(name);
		if (view == null) {
			int cost = 1;
			List<Construct.Located> members = new ArrayList<>();
			for (Construct.Member member : construct.members()) {
				for (BlockIndex.Owned<SEBlockEntity> owned : member.index().groupByOwner(name)) {
					List<SEBlockEntity> blocks = owned.members();
					if (rights != null && !rights.mayOwn(member.context(), owned.owner() instanceof UUID owner ? owner : null, blocks.getFirst())) {
						cost++;
						continue;
					}
					for (SEBlockEntity blockEntity : blocks) {
						if (blockEntity.isRemoved()) {
							continue;
						}
						cost++;
						if (visible(member.context(), blockEntity)) {
							members.add(new Construct.Located(member, blockEntity));
						}
					}
				}
			}
			view = new GroupView(members, cost);
			if (groups.size() < CACHE_MAX) {
				groups.put(name, view);
			}
		}
		meter.charge(view.cost());
		return view.visible();
	}

	@Override
	public ScriptValue.Ref self() {
		return ref(self);
	}

	@Override
	public ScriptValue.@Nullable Ref block(String name, Meter meter) {
		if (names.containsKey(name)) {
			return names.get(name);
		}
		meter.charge(1 + blockCount() / 2);
		SEBlockEntity exact = null;
		SEBlockEntity loose = null;
		String lower = name.toLowerCase(Locale.ROOT);
		for (Construct.Member member : construct.members()) {
			for (SEBlockEntity blockEntity : member.grid().blockEntities()) {
				String custom = blockEntity.customName();
				if (custom.isEmpty() || blockEntity.isRemoved()) {
					continue;
				}
				if (custom.equals(name)) {
					if ((exact == null || blockEntity.blockId() < exact.blockId()) && visible(member.context(), blockEntity)) {
						exact = blockEntity;
					}
				} else if (exact == null && custom.toLowerCase(Locale.ROOT).equals(lower)
					&& (loose == null || blockEntity.blockId() < loose.blockId()) && visible(member.context(), blockEntity)) {
					loose = blockEntity;
				}
			}
		}
		SEBlockEntity found = exact != null ? exact : loose;
		ScriptValue.Ref result = found == null ? null : ref(found);
		if (names.size() < CACHE_MAX) {
			names.put(name, result);
		}
		return result;
	}

	@Override
	public List<ScriptValue.Ref> group(String name, int limit, Meter meter) {
		List<Construct.Located> members = groupMembers(name, meter);
		List<SEBlockEntity> blocks = new ArrayList<>(members.size());
		for (Construct.Located located : members) {
			blocks.add(located.blockEntity());
		}
		return sortedRefs(blocks, limit);
	}

	private static List<ScriptValue.Ref> sortedRefs(List<SEBlockEntity> blocks, int limit) {
		blocks.sort(Comparator.comparingLong(SEBlockEntity::blockId));
		List<ScriptValue.Ref> refs = new ArrayList<>(Math.min(limit, blocks.size()));
		for (SEBlockEntity blockEntity : blocks) {
			if (refs.size() >= limit) {
				break;
			}
			refs.add(ref(blockEntity));
		}
		return refs;
	}

	@Override
	public List<ScriptValue.Ref> blocks(String type, int limit, Meter meter) {
		meter.charge(1 + blockCount());
		String wanted = type.toLowerCase(Locale.ROOT);
		int colon = wanted.indexOf(':');
		if (colon >= 0) {
			wanted = wanted.substring(colon + 1);
		}
		List<SEBlockEntity> matches = new ArrayList<>();
		for (Construct.Member member : construct.members()) {
			for (SEBlockEntity blockEntity : member.grid().blockEntities()) {
				if (blockEntity.isRemoved()) {
					continue;
				}
				String kind = paths.computeIfAbsent(blockEntity.getBlockState().getBlock(), block -> kindOf(blockEntity));
				String typePath = paths.computeIfAbsent(blockEntity.getType(), entityType -> {
					Identifier typeId = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(blockEntity.getType());
					return typeId == null ? "" : typeId.getPath();
				});
				if ((kind.equals(wanted) || typePath.equals(wanted)) && visible(member.context(), blockEntity)) {
					matches.add(blockEntity);
				}
			}
		}
		return sortedRefs(matches, limit);
	}

	@Override
	public boolean exists(ScriptValue.Ref ref) {
		return find(ref) != null;
	}

	@Override
	public String name(ScriptValue.Ref ref) {
		SEBlockEntity blockEntity = find(ref);
		return blockEntity == null ? "" : blockEntity.customName();
	}

	@Override
	public String kind(ScriptValue.Ref ref) {
		SEBlockEntity blockEntity = find(ref);
		return blockEntity == null ? "" : kindOf(blockEntity);
	}

	@Override
	public ScriptValue property(ScriptValue.Ref ref, String property) {
		SEBlockEntity blockEntity = find(ref);
		if (blockEntity == null) {
			return ScriptValue.NIL;
		}
		PropertyDef def = PropertyRegistry.find(blockEntity.getType(), property);
		if (def == null) {
			return ScriptValue.NIL;
		}
		double value = def.read().applyAsDouble(blockEntity);
		if (!Double.isFinite(value)) {
			return ScriptValue.NIL;
		}
		return def.kind() == PropertyDef.Kind.BOOL ? ScriptValue.of(value != 0.0) : new ScriptValue.Num(value);
	}

	@Override
	public ScriptValue gridProperty(String property) {
		GridProperties.Def def = GridProperties.find(property);
		if (def == null) {
			return ScriptValue.NIL;
		}
		double value = def.read().applyAsDouble(context);
		if (!Double.isFinite(value)) {
			return ScriptValue.NIL;
		}
		return def.kind() == PropertyDef.Kind.BOOL ? ScriptValue.of(value != 0.0) : new ScriptValue.Num(value);
	}

	@Override
	public double count(ScriptValue.Ref ref, String item) {
		if (!(find(ref) instanceof Container container)) {
			return 0.0;
		}
		String wanted = item.toLowerCase(Locale.ROOT);
		boolean full = wanted.indexOf(':') >= 0;
		double total = 0.0;
		for (int slot = 0; slot < container.getContainerSize(); slot++) {
			ItemStack stack = container.getItem(slot);
			if (stack.isEmpty()) {
				continue;
			}
			Identifier id = BuiltInRegistries.ITEM.getKey(stack.getItem());
			if (full ? id.toString().equals(wanted) : id.getPath().equals(wanted)) {
				total += stack.getCount();
			}
		}
		return total;
	}

	@Override
	public double queued(ScriptValue.Ref ref, String item) {
		Item wanted = ItemOrder.item(item);
		return wanted != null && find(ref) instanceof MachineBlockEntity machine ? machine.queued(wanted) : 0.0;
	}

	@Override
	public boolean filtered(ScriptValue.Ref ref, String item) {
		Item wanted = ItemOrder.item(item);
		return wanted != null && find(ref) instanceof ConveyorSorterBlockEntity sorter && sorter.filter().contains(wanted);
	}

	/** Argument d'action du langage vers celui du socle (null : type impossible). */
	static @Nullable ActionArg toArg(ScriptValue value) {
		return switch (value) {
			case ScriptValue.Nil nil -> ActionArg.NONE;
			case ScriptValue.Bool bool -> new ActionArg.Bool(bool.value());
			case ScriptValue.Num num -> new ActionArg.Num(num.value());
			case ScriptValue.Str str -> new ActionArg.Text(str.value());
			default -> null;
		};
	}

	/** Cible du socle d'une action du langage. */
	static ActionTarget toTarget(ScriptAction.Target target) {
		return switch (target) {
			case ScriptAction.Block block -> new ActionTarget.BlockRef(block.id());
			case ScriptAction.Group group -> new ActionTarget.GroupRef(group.name());
			case ScriptAction.Grid grid -> ActionTarget.GridRef.INSTANCE;
		};
	}

	@Override
	public Check check(ScriptAction action, Meter meter) {
		ActionArg arg = toArg(action.arg());
		if (arg == null) {
			return Check.BAD_ARG;
		}
		return switch (action.target()) {
			case ScriptAction.Grid grid -> rights != null && !rights.allowsGrid(construct.root().context()) ? Check.REFUSED
				: check(GridActions.find(action.action()), arg);
			case ScriptAction.Block block -> {
				Construct.Located located = construct.find(block.id());
				yield located == null || !visible(located.context(), located.blockEntity()) ? Check.MISSING
					: check(located.blockEntity(), action.action(), arg, agent());
			}
			case ScriptAction.Group group -> {
				List<Construct.Located> members = groupMembers(group.name(), meter);
				if (members.isEmpty()) {
					yield Check.MISSING;
				}
				// Un membre qui accepte suffit ; sinon un refus du moment (règle du serveur) l'emporte sur une erreur d'argument,
				// elle-même sur une action réservée aux joueurs, elle-même sur une action inconnue.
				Check best = Check.UNKNOWN_ACTION;
				for (Construct.Located located : members) {
					Check check = check(located.blockEntity(), action.action(), arg, agent());
					if (check == Check.OK) {
						yield Check.OK;
					}
					if (check == Check.REFUSED || check == Check.BAD_ARG && best != Check.REFUSED
						|| check == Check.PLAYER_ONLY && best == Check.UNKNOWN_ACTION) {
						best = check;
					}
				}
				yield best;
			}
		};
	}

	/** Auteur des actions du lancement : le programme, qui agit pour le propriétaire de sa grille. */
	private Agent agent() {
		return rights != null ? rights.agent() : new Agent.BlockAgent(self);
	}

	/**
	 * Action d'un bloc : déclarée, permise à un programme ({@link BlockActions#isPlayerOnly}), argument du bon type, puis non
	 * refusée en ce moment par le bloc pour l'auteur {@code agent} ({@link ActionGate}).
	 */
	private static Check check(SEBlockEntity target, String actionId, ActionArg arg, Agent agent) {
		ActionDef def = BlockActions.find(target.getType(), actionId);
		if (def != null && BlockActions.isPlayerOnly(target.getType(), actionId)) {
			return Check.PLAYER_ONLY;
		}
		Check check = check(def, arg);
		return check == Check.OK && target instanceof ActionGate gate && gate.refuses(actionId, agent, arg) ? Check.REFUSED : check;
	}

	private static Check check(@Nullable ActionDef def, ActionArg arg) {
		if (def == null) {
			return Check.UNKNOWN_ACTION;
		}
		return def.arg().accepts(arg) ? Check.OK : Check.BAD_ARG;
	}

	@Override
	public long tick() {
		return context.level().getGameTime();
	}
}
