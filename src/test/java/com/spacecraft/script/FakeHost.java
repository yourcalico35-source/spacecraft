package com.spacecraft.script;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Faux hôte des tests du langage : blocs nommés avec un type, des propriétés, un inventaire et des actions déclarées
 * (argument : {@code none}, {@code text}, {@code number}, {@code bool}) ; groupes ; écrans ; propriétés de grille ; temps de jeu.
 */
final class FakeHost implements ScriptHost {
	static final class Block {
		final long id;
		final String name;
		final String kind;
		final Map<String, ScriptValue> properties = new HashMap<>();
		final Map<String, Integer> items = new HashMap<>();
		/** Emplacements de l'inventaire. */
		int slots = 27;
		/** Exemplaires à fabriquer par objet ({@code queued}). */
		final Map<String, Integer> queue = new HashMap<>();
		/** Objets du filtre ({@code filtered}). */
		final Set<String> filter = new java.util.HashSet<>();
		final Map<String, String> actions = new HashMap<>();
		/** Actions déclarées mais refusées en ce moment (règle du serveur : armes désactivées). */
		final Set<String> refused = new java.util.HashSet<>();
		/** Actions déclarées mais réservées aux joueurs ({@code add_head}) : erreur pour un programme. */
		final Set<String> playerOnly = new java.util.HashSet<>();
		final Set<String> groups = new java.util.HashSet<>();
		/** Rangées de l'écran (0 : pas un écran). */
		int rows;

		Block(long id, String name, String kind) {
			this.id = id;
			this.name = name;
			this.kind = kind;
			actions.put("on", "none");
			actions.put("off", "none");
			actions.put("onoff", "none");
		}

		Block property(String id, double value) {
			properties.put(id, new ScriptValue.Num(value));
			return this;
		}

		Block flag(String id, boolean value) {
			properties.put(id, ScriptValue.of(value));
			return this;
		}

		Block item(String id, int count) {
			items.put(id, count);
			return this;
		}

		Block action(String id, String arg) {
			actions.put(id, arg);
			return this;
		}

		Block group(String name) {
			groups.add(name);
			return this;
		}

		/** Fait de ce bloc un écran de {@code rows} rangées, trouvé par {@code blocks("screen")}. */
		Block screen(int rows) {
			this.rows = rows;
			return this;
		}

		/** Refuse (ou accepte de nouveau) une action déclarée, comme une arme quand les armes sont désactivées. */
		Block refuse(String id, boolean refuse) {
			if (refuse) {
				refused.add(id);
			} else {
				refused.remove(id);
			}
			return this;
		}

		/** Réserve une action déclarée aux joueurs, comme {@code add_head} des articulations. */
		Block playerOnly(String id) {
			playerOnly.add(id);
			return this;
		}

		Check check(String action, ScriptValue arg) {
			if (actions.containsKey(action) && playerOnly.contains(action)) {
				return Check.PLAYER_ONLY;
			}
			Check check = FakeHost.check(actions.get(action), arg);
			return check == Check.OK && refused.contains(action) ? Check.REFUSED : check;
		}

		ScriptValue.Ref ref() {
			return new ScriptValue.Ref(id, name.isEmpty() ? kind : name);
		}
	}

	final Map<Long, Block> blocks = new LinkedHashMap<>();
	final Map<String, ScriptValue> grid = new HashMap<>();
	final Map<String, String> gridActions = new HashMap<>(Map.of("dampeners_toggle", "none", "lock_toggle", "none"));
	final List<ScriptAction> checked = new ArrayList<>();
	long tick = 1000;
	long selfId = 1;
	int nameLookups;
	int screenLookups;

	FakeHost() {
		add(new Block(1, "Programme", "programmable_block"));
	}

	Block add(Block block) {
		blocks.put(block.id, block);
		return block;
	}

	Block add(long id, String name, String kind) {
		return add(new Block(id, name, kind));
	}

	@Override
	public ScriptValue.Ref self() {
		return blocks.get(selfId).ref();
	}

	@Override
	public ScriptValue.@Nullable Ref block(String name, Meter meter) {
		nameLookups++;
		meter.charge(1);
		Block best = null;
		for (Block block : blocks.values()) {
			if (block.name.equals(name) && (best == null || block.id < best.id)) {
				best = block;
			}
		}
		if (best == null) {
			for (Block block : blocks.values()) {
				if (block.name.toLowerCase(Locale.ROOT).equals(name.toLowerCase(Locale.ROOT)) && (best == null || block.id < best.id)) {
					best = block;
				}
			}
		}
		return best == null ? null : best.ref();
	}

	@Override
	public List<ScriptValue.Ref> group(String name, int limit, Meter meter) {
		List<ScriptValue.Ref> result = new ArrayList<>();
		blocks.values().stream().filter(block -> block.groups.contains(name)).sorted((a, b) -> Long.compare(a.id, b.id)).limit(limit)
			.forEach(block -> result.add(block.ref()));
		return result;
	}

	@Override
	public List<ScriptValue.Ref> blocks(String type, int limit, Meter meter) {
		// Comme l'hôte du serveur : une instruction par bloc parcouru.
		meter.charge(1 + blocks.size());
		List<ScriptValue.Ref> result = new ArrayList<>();
		blocks.values().stream().filter(block -> block.kind.equals(type) || block.kind.endsWith("_" + type)
			|| type.equals("screen") && block.rows > 0).limit(limit)
			.forEach(block -> result.add(block.ref()));
		return result;
	}

	@Override
	public boolean exists(ScriptValue.Ref ref) {
		return blocks.containsKey(ref.id());
	}

	@Override
	public String name(ScriptValue.Ref ref) {
		Block block = blocks.get(ref.id());
		return block == null ? "" : block.name;
	}

	@Override
	public String kind(ScriptValue.Ref ref) {
		Block block = blocks.get(ref.id());
		return block == null ? "" : block.kind;
	}

	@Override
	public ScriptValue property(ScriptValue.Ref ref, String property, Meter meter) {
		Block block = blocks.get(ref.id());
		if (block == null) {
			return ScriptValue.NIL;
		}
		meter.charge(Builtin.extraSlotCost(Builtin.PROPERTY_COST, property.equals("fill") ? block.slots : 0));
		return block.properties.getOrDefault(property, ScriptValue.NIL);
	}

	@Override
	public ScriptValue gridProperty(String property) {
		return grid.getOrDefault(property, ScriptValue.NIL);
	}

	@Override
	public double count(ScriptValue.Ref ref, String item, Meter meter) {
		Block block = blocks.get(ref.id());
		meter.charge(Builtin.extraSlotCost(Builtin.COUNT_COST, block == null ? 0 : block.slots));
		return block == null ? 0 : block.items.getOrDefault(item, 0);
	}

	@Override
	public double queued(ScriptValue.Ref ref, String item) {
		Block block = blocks.get(ref.id());
		return block == null ? 0 : block.queue.getOrDefault(item, 0);
	}

	@Override
	public boolean filtered(ScriptValue.Ref ref, String item) {
		Block block = blocks.get(ref.id());
		return block != null && block.filter.contains(item);
	}

	@Override
	public int screenRows(ScriptValue.Ref ref) {
		screenLookups++;
		Block block = blocks.get(ref.id());
		return block == null ? -1 : block.rows;
	}

	@Override
	public Check check(ScriptAction action, Meter meter) {
		checked.add(action);
		return switch (action.target()) {
			case ScriptAction.Block target -> {
				Block block = blocks.get(target.id());
				yield block == null ? Check.MISSING : block.check(action.action(), action.arg());
			}
			case ScriptAction.Group group -> {
				// Comme l'hôte du serveur : un membre qui accepte suffit ; sinon un refus du moment l'emporte sur une erreur
				// d'argument, elle-même sur une action réservée aux joueurs, elle-même sur une action inconnue (membres d'un autre
				// type ignorés). Une instruction par membre.
				Check best = Check.MISSING;
				for (Block block : blocks.values()) {
					if (block.groups.contains(group.name())) {
						meter.charge(1);
						Check check = block.check(action.action(), action.arg());
						if (check == Check.OK) {
							yield Check.OK;
						}
						if (check == Check.REFUSED || check == Check.BAD_ARG && best != Check.REFUSED || best == Check.MISSING
							|| check == Check.PLAYER_ONLY && best == Check.UNKNOWN_ACTION) {
							best = check;
						}
					}
				}
				yield best;
			}
			case ScriptAction.Grid grid -> check(gridActions.get(action.action()), action.arg());
		};
	}

	private static Check check(@Nullable String argKind, ScriptValue arg) {
		if (argKind == null) {
			return Check.UNKNOWN_ACTION;
		}
		boolean ok = switch (argKind) {
			case "none" -> arg instanceof ScriptValue.Nil;
			case "text" -> arg instanceof ScriptValue.Str;
			case "number" -> arg instanceof ScriptValue.Num;
			case "bool" -> arg instanceof ScriptValue.Bool;
			default -> false;
		};
		return ok ? Check.OK : Check.BAD_ARG;
	}

	@Override
	public long tick() {
		return tick;
	}
}
