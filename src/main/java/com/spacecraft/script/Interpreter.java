package com.spacecraft.script;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.ToDoubleBiFunction;
import java.util.regex.Pattern;

/**
 * Interpréteur d'arbre du langage GS (P9_DESIGN §10.2) : pur et déterministe (mêmes entrées, mêmes sorties ; mathématiques
 * de {@link StrictMath}), sans réflexion ni accès au monde hors de {@link ScriptHost}.
 *
 * <p>Coût : chaque instruction et chaque nœud d'expression évalué coûtent une instruction, chaque tour de boucle une, chaque
 * appel de fonction intégrée son coût ({@link Builtin#cost()} : 5 pour une fonction pure, 10 à 30 pour une question au
 * monde, 20 par action), plus un par élément de liste produit ou parcouru et un par tranche de 32 caractères produits. Au-delà de {@link ScriptLimits#stepsPerRun()} : erreur de quota, le lancement s'arrête. La
 * mémoire allouée (chaînes, listes) est comptée de même ({@link ScriptLimits#memoryPerRun()}), les chaînes bornées à
 * {@link ScriptLimits#maxString()}. La récursion de l'évaluation est bornée par l'analyse (imbrication et hauteur des
 * expressions). Toute exception inattendue devient une erreur {@link ScriptError.Kind#INTERNAL} : rien ne sort du lancement.
 *
 * <p>Actions : {@code act} et {@code gridact} vérifient l'action ({@link ScriptHost#check}) et la mettent de côté (au plus
 * {@link ScriptLimits#actionsPerRun()}) ; l'hôte les exécute en fin de lancement réussi (tout ou rien). Variables
 * persistantes : relues au début, écrites seulement si le lancement réussit.
 *
 * <p>Écrans (SCREENS_DESIGN §1) : {@code write}, {@code bar}, {@code color}, {@code size} et {@code clear} remplissent une page par
 * écran (au plus {@link ScriptLimits#screensPerRun()}), vide au premier appel du lancement sur cet écran ; pages mises de côté
 * comme les actions.
 */
public final class Interpreter implements ScriptHost.Meter {
	private static final int NORMAL = 0;
	private static final int BREAK = 1;
	private static final int CONTINUE = 2;
	private static final int RETURN = 3;
	/** Identifiants d'actions et de propriétés (comme {@code ActionSlot#ID_PATTERN}). */
	private static final Pattern ID = Pattern.compile("[a-z0-9_]{1,32}");
	/** Texte d'un argument d'action (comme {@code ActionArg#MAX_TEXT}). */
	public static final int MAX_ACTION_TEXT = 64;
	private static final Pattern NUMBER = Pattern.compile("[+-]?[0-9]+(\\.[0-9]+)?([eE][+-]?[0-9]+)?");

	private final ScriptHost host;
	private final ScriptLimits limits;
	private final String argument;
	private final ScriptValue[] slots;
	private final Map<String, ScriptValue> persisted = new LinkedHashMap<>();
	private final ArrayDeque<String> output = new ArrayDeque<>();
	private final List<ScriptAction> actions = new ArrayList<>();
	/** Pages en cours, par identifiant d'écran, dans l'ordre du premier appel. */
	private final Map<Long, ScreenPage.Builder> pages = new LinkedHashMap<>();
	/** Actions soumises, acceptées ou non (quota {@link ScriptLimits#actionsPerRun()}). */
	private int submissions;
	private int steps;
	private int memory;
	private int line;
	private int column;

	private Interpreter(CompiledScript script, ScriptHost host, ScriptLimits limits, String argument, Map<String, ScriptValue> previous) {
		this.host = host;
		this.limits = limits;
		this.argument = argument.length() > MAX_ACTION_TEXT ? argument.substring(0, MAX_ACTION_TEXT) : argument;
		this.slots = new ScriptValue[script.slotCount()];
		Arrays.fill(slots, ScriptValue.NIL);
		for (String name : script.persistNames()) {
			ScriptValue value = previous.get(name);
			if (value != null) {
				persisted.put(name, value);
			}
		}
	}

	/**
	 * Exécute le programme une fois, du haut en bas.
	 *
	 * @param argument  argument du lancement ({@code arg()}), coupé à {@value #MAX_ACTION_TEXT} caractères
	 * @param persisted variables persistantes gardées (lues seulement)
	 */
	public static RunResult run(CompiledScript script, ScriptHost host, ScriptLimits limits, String argument, Map<String, ScriptValue> persisted) {
		Interpreter interpreter = new Interpreter(script, host, limits, argument, persisted);
		ScriptError error = null;
		Throwable cause = null;
		List<ScreenWrite> screens = new ArrayList<>();
		try {
			interpreter.execBlock(script.program());
			interpreter.pages.forEach((screen, page) -> screens.add(new ScreenWrite(screen, page.build())));
		} catch (ScriptError e) {
			error = e;
		} catch (StackOverflowError e) {
			error = new ScriptError(ScriptError.Kind.RUNTIME, interpreter.line, interpreter.column, ScriptError.TOO_DEEP, limits.maxDepth());
		} catch (RuntimeException e) {
			error = new ScriptError(ScriptError.Kind.INTERNAL, interpreter.line, interpreter.column, ScriptError.INTERNAL_ERROR,
				e.getClass().getSimpleName());
			cause = e;
		}
		List<String> output = new ArrayList<>(interpreter.output);
		if (error != null) {
			return new RunResult(error, interpreter.steps, interpreter.memory, output, List.of(), List.of(), persisted, cause);
		}
		return new RunResult(null, interpreter.steps, interpreter.memory, output, interpreter.actions, screens, interpreter.persisted, null);
	}

	// --- Compteurs -------------------------------------------------------------------------------------------------

	@Override
	public void charge(int count) {
		if (count <= 0) {
			return;
		}
		steps += count;
		if (steps > limits.stepsPerRun() || steps < 0) {
			throw new ScriptError(ScriptError.Kind.QUOTA, line, column, ScriptError.TOO_MANY_STEPS, limits.stepsPerRun());
		}
	}

	private void alloc(int cells) {
		memory += cells;
		if (memory > limits.memoryPerRun() || memory < 0) {
			throw new ScriptError(ScriptError.Kind.QUOTA, line, column, ScriptError.OUT_OF_MEMORY, limits.memoryPerRun());
		}
	}

	/** Chaîne produite : bornée, comptée (instructions et mémoire). */
	private ScriptValue.Str string(String value, Ast.Expr at) {
		if (value.length() > limits.maxString()) {
			throw error(at, ScriptError.STRING_TOO_LONG, limits.maxString());
		}
		charge(value.length() / 32);
		alloc(1 + value.length() / 8);
		return new ScriptValue.Str(value);
	}

	private ScriptValue.ListValue list(List<? extends ScriptValue> items, @org.jspecify.annotations.Nullable String group) {
		charge(items.size());
		alloc(1 + items.size());
		// Une seule copie : celle, immuable, du constructeur de ListValue (la vue ne fait qu'ajuster le type).
		return new ScriptValue.ListValue(java.util.Collections.unmodifiableList(items), group);
	}

	private static ScriptError error(Ast.Expr at, String key, Object... args) {
		return new ScriptError(ScriptError.Kind.RUNTIME, at.line(), at.column(), key, args);
	}

	// --- Instructions ----------------------------------------------------------------------------------------------

	private int execBlock(Ast.Block block) {
		List<Ast.Stmt> statements = block.statements();
		for (int i = 0, n = statements.size(); i < n; i++) {
			int signal = exec(statements.get(i));
			if (signal != NORMAL) {
				return signal;
			}
		}
		return NORMAL;
	}

	private int exec(Ast.Stmt statement) {
		line = statement.line();
		column = statement.column();
		charge(1);
		switch (statement) {
			case Ast.VarDecl decl -> slots[decl.slot()] = eval(decl.value());
			case Ast.PersistDecl decl -> {
				ScriptValue stored = persisted.get(decl.name());
				if (stored != null) {
					slots[decl.slot()] = stored;
				} else {
					ScriptValue value = eval(decl.value());
					checkPersistable(decl.name(), value, decl.value());
					slots[decl.slot()] = value;
					persisted.put(decl.name(), value);
				}
			}
			case Ast.Assign assign -> {
				ScriptValue value = eval(assign.value());
				if (assign.persistName() != null) {
					checkPersistable(assign.persistName(), value, assign.value());
					persisted.put(assign.persistName(), value);
				}
				slots[assign.slot()] = value;
			}
			case Ast.CallStmt call -> eval(call.call());
			case Ast.If branch -> {
				for (int i = 0; i < branch.conditions().size(); i++) {
					if (ScriptValue.truthy(eval(branch.conditions().get(i)))) {
						return execBlock(branch.blocks().get(i));
					}
				}
				if (branch.otherwise() != null) {
					return execBlock(branch.otherwise());
				}
			}
			case Ast.While loop -> {
				while (ScriptValue.truthy(eval(loop.condition()))) {
					int signal = execBlock(loop.body());
					if (signal == BREAK) {
						break;
					}
					if (signal == RETURN) {
						return RETURN;
					}
					line = loop.line();
					column = loop.column();
					charge(1);
				}
			}
			case Ast.NumericFor loop -> {
				double from = number(eval(loop.from()), loop.from(), "for");
				double to = number(eval(loop.to()), loop.to(), "for");
				double step = loop.step() == null ? 1.0 : number(eval(loop.step()), loop.step(), "for");
				if (step == 0.0) {
					throw error(loop.step(), ScriptError.BAD_STEP);
				}
				for (double v = from; step > 0.0 ? v <= to : v >= to; v += step) {
					line = loop.line();
					column = loop.column();
					charge(1);
					slots[loop.slot()] = new ScriptValue.Num(v);
					int signal = execBlock(loop.body());
					if (signal == BREAK) {
						break;
					}
					if (signal == RETURN) {
						return RETURN;
					}
				}
			}
			case Ast.EachFor loop -> {
				ScriptValue iterable = eval(loop.iterable());
				if (!(iterable instanceof ScriptValue.ListValue list)) {
					throw error(loop.iterable(), ScriptError.NOT_ITERABLE, iterable.typeName());
				}
				for (ScriptValue item : list.items()) {
					line = loop.line();
					column = loop.column();
					charge(1);
					slots[loop.slot()] = item;
					int signal = execBlock(loop.body());
					if (signal == BREAK) {
						break;
					}
					if (signal == RETURN) {
						return RETURN;
					}
				}
			}
			case Ast.Jump jump -> {
				return switch (jump.kind()) {
					case BREAK -> BREAK;
					case CONTINUE -> CONTINUE;
					case RETURN -> RETURN;
				};
			}
		}
		return NORMAL;
	}

	/** Une variable persistante garde un nombre, un booléen, une chaîne, {@code nil} ou une référence de bloc. */
	private static void checkPersistable(String name, ScriptValue value, Ast.Expr at) {
		if (value instanceof ScriptValue.ListValue) {
			throw error(at, ScriptError.PERSIST_TYPE, name, value.typeName());
		}
	}

	// --- Expressions -----------------------------------------------------------------------------------------------

	private ScriptValue eval(Ast.Expr expr) {
		charge(1);
		return switch (expr) {
			case Ast.Literal literal -> literal.value();
			case Ast.Local local -> slots[local.slot()];
			case Ast.Unary unary -> {
				ScriptValue value = eval(unary.operand());
				if (unary.op() == Ast.UnaryOp.NOT) {
					yield ScriptValue.of(!ScriptValue.truthy(value));
				}
				if (!(value instanceof ScriptValue.Num num)) {
					throw error(unary, ScriptError.TYPE_MISMATCH, "-", value.typeName(), "");
				}
				yield new ScriptValue.Num(-num.value());
			}
			case Ast.Binary binary -> binary(binary);
			case Ast.Logical logical -> {
				ScriptValue left = eval(logical.left());
				if (logical.and()) {
					yield ScriptValue.truthy(left) ? eval(logical.right()) : left;
				}
				yield ScriptValue.truthy(left) ? left : eval(logical.right());
			}
			case Ast.Call call -> call(call);
			case Ast.Index index -> index(index);
		};
	}

	private ScriptValue binary(Ast.Binary binary) {
		ScriptValue a = eval(binary.left());
		ScriptValue b = eval(binary.right());
		Ast.BinaryOp op = binary.op();
		switch (op) {
			case EQ -> {
				return ScriptValue.of(ScriptValue.equal(a, b));
			}
			case NE -> {
				return ScriptValue.of(!ScriptValue.equal(a, b));
			}
			case CONCAT -> {
				String left = ScriptValue.display(a);
				String right = ScriptValue.display(b);
				if (left.length() + right.length() > limits.maxString()) {
					throw error(binary, ScriptError.STRING_TOO_LONG, limits.maxString());
				}
				return string(left + right, binary);
			}
			case LT, LE, GT, GE -> {
				int comparison;
				if (a instanceof ScriptValue.Num x && b instanceof ScriptValue.Num y) {
					comparison = Double.compare(x.value(), y.value());
					if (x.value() == y.value()) {
						comparison = 0;
					}
				} else if (a instanceof ScriptValue.Str x && b instanceof ScriptValue.Str y) {
					comparison = x.value().compareTo(y.value());
				} else {
					throw error(binary, ScriptError.TYPE_MISMATCH, op.symbol(), a.typeName(), b.typeName());
				}
				return ScriptValue.of(switch (op) {
					case LT -> comparison < 0;
					case LE -> comparison <= 0;
					case GT -> comparison > 0;
					default -> comparison >= 0;
				});
			}
			default -> {
				if (!(a instanceof ScriptValue.Num x) || !(b instanceof ScriptValue.Num y)) {
					throw error(binary, ScriptError.TYPE_MISMATCH, op.symbol(), a.typeName(), b.typeName());
				}
				double l = x.value();
				double r = y.value();
				double result = switch (op) {
					case ADD -> l + r;
					case SUB -> l - r;
					case MUL -> l * r;
					case DIV -> {
						if (r == 0.0) {
							throw error(binary, ScriptError.DIVISION_BY_ZERO);
						}
						yield l / r;
					}
					case MOD -> {
						if (r == 0.0) {
							throw error(binary, ScriptError.DIVISION_BY_ZERO);
						}
						yield l - Math.floor(l / r) * r;
					}
					default -> throw new IllegalStateException(op.name());
				};
				return finite(result, binary);
			}
		}
	}

	private static ScriptValue.Num finite(double value, Ast.Expr at) {
		if (!Double.isFinite(value)) {
			throw error(at, ScriptError.NOT_FINITE);
		}
		return new ScriptValue.Num(value == 0.0 ? 0.0 : value);
	}

	private ScriptValue index(Ast.Index index) {
		ScriptValue target = eval(index.target());
		ScriptValue key = eval(index.index());
		if (!(key instanceof ScriptValue.Num num) || num.value() != Math.rint(num.value())) {
			throw error(index, ScriptError.BAD_INDEX, ScriptValue.display(key));
		}
		double i = num.value();
		return switch (target) {
			case ScriptValue.ListValue list -> i >= 1 && i <= list.items().size() ? list.items().get((int) i - 1) : ScriptValue.NIL;
			case ScriptValue.Str str -> i >= 1 && i <= str.value().length() ? string(String.valueOf(str.value().charAt((int) i - 1)), index)
				: ScriptValue.NIL;
			default -> throw error(index, ScriptError.NOT_INDEXABLE, target.typeName());
		};
	}

	// --- Fonctions intégrées ---------------------------------------------------------------------------------------

	private ScriptError badArgument(Ast.Call call, int index, String expected, ScriptValue got) {
		return error(call, ScriptError.BAD_ARGUMENT, call.function().id(), index + 1, expected, got.typeName());
	}

	private double number(ScriptValue value, Ast.Expr at, String function) {
		if (value instanceof ScriptValue.Num num) {
			return num.value();
		}
		throw error(at, ScriptError.BAD_ARGUMENT, function, 1, "number", value.typeName());
	}

	private double num(Ast.Call call, ScriptValue[] args, int index) {
		if (args[index] instanceof ScriptValue.Num num) {
			return num.value();
		}
		throw badArgument(call, index, "number", args[index]);
	}

	private String str(Ast.Call call, ScriptValue[] args, int index) {
		if (args[index] instanceof ScriptValue.Str str) {
			return str.value();
		}
		throw badArgument(call, index, "string", args[index]);
	}

	private ScriptValue.Ref ref(Ast.Call call, ScriptValue[] args, int index) {
		if (args[index] instanceof ScriptValue.Ref ref) {
			return ref;
		}
		throw badArgument(call, index, "block", args[index]);
	}

	private int integer(Ast.Call call, ScriptValue[] args, int index) {
		double value = num(call, args, index);
		if (value != Math.rint(value) || Math.abs(value) > 1.0e9) {
			throw badArgument(call, index, "integer", args[index]);
		}
		return (int) value;
	}

	private ScriptValue call(Ast.Call call) {
		charge(call.function().cost() - 1);
		ScriptValue[] args = new ScriptValue[call.args().size()];
		for (int i = 0; i < args.length; i++) {
			args[i] = eval(call.args().get(i));
		}
		line = call.line();
		column = call.column();
		return switch (call.function()) {
			case BLOCK -> {
				ScriptValue.Ref found = host.block(str(call, args, 0), this);
				yield found == null ? ScriptValue.NIL : found;
			}
			case GROUP -> {
				String name = str(call, args, 0);
				yield list(host.group(name, limits.maxList(), this), name);
			}
			case BLOCKS -> list(host.blocks(str(call, args, 0), limits.maxList(), this), null);
			case ME -> host.self();
			case NAME -> string(host.name(ref(call, args, 0)), call);
			case KIND -> string(host.kind(ref(call, args, 0)), call);
			case EXISTS -> ScriptValue.of(host.exists(ref(call, args, 0)));
			case GET -> {
				ScriptValue.Ref ref = ref(call, args, 0);
				String property = str(call, args, 1);
				yield ID.matcher(property).matches() ? host.property(ref, property, this) : ScriptValue.NIL;
			}
			case COUNT -> total(call, args, (ref, item) -> host.count(ref, item, this));
			case QUEUED -> total(call, args, host::queued);
			case FILTERED -> ScriptValue.of(host.filtered(ref(call, args, 0), str(call, args, 1)));
			case CRAFT -> craft(call, args);
			case ACT -> act(call, args);
			case WRITE -> {
				String text = join(args, 1, Integer.MAX_VALUE);
				charge(text.length() / 32);
				alloc(1 + text.length() / 8);
				yield append(call, args, ScreenPage.textLines(text));
			}
			case BAR -> append(call, args, List.of(ScreenPage.Bar.of(num(call, args, 1))));
			case COLOR -> {
				String name = str(call, args, 1);
				ScreenPage.Color color = ScreenPage.Color.byId(name);
				if (color == null) {
					throw error(call, ScriptError.UNKNOWN_COLOR, name, ScreenPage.Color.IDS);
				}
				yield onScreens(call, args, page -> {
					page.color(color);
					return true;
				});
			}
			case SIZE -> {
				int size = integer(call, args, 1);
				if (size < 1 || size > ScreenPage.MAX_SIZE) {
					throw badArgument(call, 1, "1.." + ScreenPage.MAX_SIZE, args[1]);
				}
				yield onScreens(call, args, page -> {
					page.size(size);
					return true;
				});
			}
			case CLEAR -> onScreens(call, args, page -> {
				page.clear();
				return true;
			});
			case GRID -> {
				String property = str(call, args, 0);
				yield ID.matcher(property).matches() ? host.gridProperty(property) : ScriptValue.NIL;
			}
			case GRIDACT -> {
				String action = actionId(call, args, 0);
				ScriptValue arg = actionArg(call, args, 1, action);
				yield ScriptValue.of(submit(call, new ScriptAction(new ScriptAction.Grid(), action, arg), "grid"));
			}
			case ARG -> string(argument, call);
			case TICK -> new ScriptValue.Num(host.tick());
			case ECHO -> {
				String text = join(args, 0, limits.outputLineLength() * 2);
				charge(text.length() / 32);
				for (String part : text.split("\n", -1)) {
					String shown = part.length() > limits.outputLineLength() ? part.substring(0, limits.outputLineLength() - 1) + "…" : part;
					output.addLast(shown);
					if (output.size() > limits.outputLines()) {
						output.removeFirst();
					}
				}
				yield ScriptValue.NIL;
			}
			case ABS -> finite(Math.abs(num(call, args, 0)), call);
			case MIN, MAX -> {
				double best = num(call, args, 0);
				for (int i = 1; i < args.length; i++) {
					double v = num(call, args, i);
					best = call.function() == Builtin.MIN ? Math.min(best, v) : Math.max(best, v);
				}
				yield finite(best, call);
			}
			case FLOOR -> finite(Math.floor(num(call, args, 0)), call);
			case CEIL -> finite(Math.ceil(num(call, args, 0)), call);
			case ROUND -> {
				double value = num(call, args, 0);
				int digits = args.length > 1 ? integer(call, args, 1) : 0;
				if (digits < 0 || digits > 6) {
					throw badArgument(call, 1, "0..6", args[1]);
				}
				double scale = StrictMath.pow(10.0, digits);
				yield finite(Math.signum(value) * Math.floor(Math.abs(value) * scale + 0.5) / scale, call);
			}
			case SQRT -> {
				double value = num(call, args, 0);
				if (value < 0.0) {
					throw badArgument(call, 0, ">= 0", args[0]);
				}
				yield finite(StrictMath.sqrt(value), call);
			}
			case POW -> finite(StrictMath.pow(num(call, args, 0), num(call, args, 1)), call);
			case SIN -> finite(StrictMath.sin(num(call, args, 0)), call);
			case COS -> finite(StrictMath.cos(num(call, args, 0)), call);
			case TAN -> finite(StrictMath.tan(num(call, args, 0)), call);
			case ATAN2 -> finite(StrictMath.atan2(num(call, args, 0), num(call, args, 1)), call);
			case PI -> new ScriptValue.Num(Math.PI);
			case CLAMP -> {
				double value = num(call, args, 0);
				double low = num(call, args, 1);
				double high = num(call, args, 2);
				if (low > high) {
					throw badArgument(call, 1, "<= " + ScriptValue.formatNumber(high), args[1]);
				}
				yield finite(Math.min(high, Math.max(low, value)), call);
			}
			case LEN -> switch (args[0]) {
				case ScriptValue.Str str -> new ScriptValue.Num(str.value().length());
				case ScriptValue.ListValue list -> new ScriptValue.Num(list.items().size());
				default -> throw badArgument(call, 0, "string/list", args[0]);
			};
			case STR -> {
				String text = ScriptValue.display(args[0]);
				yield string(text.length() > limits.maxString() ? text.substring(0, limits.maxString() - 1) + "…" : text, call);
			}
			case NUM -> switch (args[0]) {
				case ScriptValue.Num num -> num;
				case ScriptValue.Bool bool -> new ScriptValue.Num(bool.value() ? 1.0 : 0.0);
				case ScriptValue.Str str -> parseNumber(str.value());
				default -> ScriptValue.NIL;
			};
			case SUB -> {
				String text = str(call, args, 0);
				int length = text.length();
				long from = integer(call, args, 1);
				long to = args.length > 2 ? integer(call, args, 2) : -1;
				if (from < 0) {
					from = length + from + 1;
				}
				if (to < 0) {
					to = length + to + 1;
				}
				from = Math.max(from, 1);
				to = Math.min(to, length);
				yield string(from > to ? "" : text.substring((int) from - 1, (int) to), call);
			}
			case FIND -> {
				String text = str(call, args, 0);
				String needle = str(call, args, 1);
				// Recherche naïve : facturée selon les longueurs (revue finale, I1).
				charge((text.length() + 1) * (needle.length() + 1) / 256);
				int at = text.indexOf(needle);
				yield at < 0 ? ScriptValue.NIL : new ScriptValue.Num(at + 1);
			}
			case SPLIT -> {
				String text = str(call, args, 0);
				String separator = str(call, args, 1);
				if (separator.isEmpty()) {
					throw badArgument(call, 1, "non-empty string", args[1]);
				}
				List<ScriptValue> parts = new ArrayList<>();
				int start = 0;
				while (true) {
					int at = text.indexOf(separator, start);
					String part = at < 0 ? text.substring(start) : text.substring(start, at);
					alloc(1 + part.length() / 8);
					parts.add(new ScriptValue.Str(part));
					if (at < 0 || parts.size() >= limits.maxList()) {
						break;
					}
					start = at + separator.length();
				}
				yield list(parts, null);
			}
			case TYPEOF -> new ScriptValue.Str(args[0].typeName());
		};
	}

	/** Valeurs à partir de {@code from}, séparées par une espace ; les suivantes sont laissées au-delà de {@code max} caractères. */
	private static String join(ScriptValue[] args, int from, int max) {
		StringBuilder text = new StringBuilder();
		for (int i = from; i < args.length && text.length() <= max; i++) {
			if (i > from) {
				text.append(' ');
			}
			text.append(ScriptValue.display(args[i]));
		}
		return text.toString();
	}

	private static ScriptValue parseNumber(String raw) {
		String text = raw.trim();
		if (text.isEmpty() || text.length() > 64 || !NUMBER.matcher(text).matches()) {
			return ScriptValue.NIL;
		}
		double value = Double.parseDouble(text);
		return Double.isFinite(value) ? new ScriptValue.Num(value == 0.0 ? 0.0 : value) : ScriptValue.NIL;
	}

	private String actionId(Ast.Call call, ScriptValue[] args, int index) {
		String action = str(call, args, index);
		if (!ID.matcher(action).matches()) {
			throw error(call, ScriptError.UNKNOWN_ACTION, action, "?");
		}
		return action;
	}

	/** Argument d'action : absent ({@code nil}), booléen, nombre ou chaîne de {@value #MAX_ACTION_TEXT} caractères au plus. */
	private ScriptValue actionArg(Ast.Call call, ScriptValue[] args, int index, String action) {
		if (index >= args.length) {
			return ScriptValue.NIL;
		}
		ScriptValue arg = args[index];
		return switch (arg) {
			case ScriptValue.Nil nil -> arg;
			case ScriptValue.Bool bool -> arg;
			case ScriptValue.Num num -> arg;
			case ScriptValue.Str str -> {
				if (str.value().codePointCount(0, str.value().length()) > MAX_ACTION_TEXT) {
					throw error(call, ScriptError.BAD_ACTION_ARG, action);
				}
				yield arg;
			}
			default -> throw badArgument(call, index, "nil/boolean/number/string", arg);
		};
	}

	/** Somme, sur un bloc ou une liste de blocs, d'une quantité d'objets lue par l'hôte. */
	private ScriptValue total(Ast.Call call, ScriptValue[] args, ToDoubleBiFunction<ScriptValue.Ref, String> amount) {
		String item = str(call, args, 1);
		double total = 0.0;
		for (ScriptValue.Ref ref : refs(call, args)) {
			charge(Builtin.COUNT_COST);
			total += amount.applyAsDouble(ref, item);
		}
		return finite(total, call);
	}

	/** Blocs du premier argument : un bloc, ou tous ceux d'une liste. */
	private List<ScriptValue.Ref> refs(Ast.Call call, ScriptValue[] args) {
		if (!(args[0] instanceof ScriptValue.ListValue list)) {
			return List.of(ref(call, args, 0));
		}
		List<ScriptValue.Ref> refs = new ArrayList<>(list.items().size());
		for (ScriptValue element : list.items()) {
			if (!(element instanceof ScriptValue.Ref ref)) {
				throw badArgument(call, 0, "block", element);
			}
			refs.add(ref);
		}
		return refs;
	}

	/**
	 * {@code craft(bloc ou liste, objet, quantité)} : action {@code craft} (« objet quantité ») sur chaque machine. La quantité est
	 * partagée entre les machines de la liste ; la part d'une machine qui refuse (recette inconnue) passe aux suivantes, ou à la première
	 * qui a accepté. Vrai si une commande au moins est acceptée ; faux, sans rien demander, pour une quantité nulle ou négative.
	 */
	private ScriptValue craft(Ast.Call call, ScriptValue[] args) {
		String item = str(call, args, 1);
		int left = integer(call, args, 2);
		List<ScriptValue.Ref> machines = refs(call, args);
		charge(machines.size());
		ScriptValue.Ref first = null;
		for (int i = 0; i < machines.size() && left > 0; i++) {
			int share = Math.ceilDiv(left, machines.size() - i);
			if (order(call, machines.get(i), item, share)) {
				first = first == null ? machines.get(i) : first;
				left -= share;
			}
		}
		if (first != null && left > 0) {
			order(call, first, item, left);
		}
		return ScriptValue.of(first != null);
	}

	private boolean order(Ast.Call call, ScriptValue.Ref machine, String item, int count) {
		String text = item + " " + count;
		if (text.codePointCount(0, text.length()) > MAX_ACTION_TEXT) {
			throw error(call, ScriptError.BAD_ACTION_ARG, "craft");
		}
		return submit(call, new ScriptAction(new ScriptAction.Block(machine.id(), machine.label()), "craft", new ScriptValue.Str(text)), machine.label());
	}

	/** Ajoute ces lignes à chaque écran visé ; vrai si un écran au moins les a toutes prises. */
	private ScriptValue append(Ast.Call call, ScriptValue[] args, List<ScreenPage.Line> lines) {
		return onScreens(call, args, page -> {
			alloc(lines.size());
			for (ScreenPage.Line line : lines) {
				if (!page.add(line)) {
					return false;
				}
			}
			return true;
		});
	}

	/**
	 * Applique {@code change} à la page de chaque écran du premier argument (un bloc ou une liste) ; vrai s'il a réussi sur un écran au
	 * moins. Dans une liste, les blocs qui ne sont pas des écrans sont ignorés, sauf si aucun n'en est un ; un écran absent ou une
	 * liste vide rend faux, sans erreur. L'hôte n'est interrogé qu'une fois par écran et par lancement.
	 */
	private ScriptValue onScreens(Ast.Call call, ScriptValue[] args, Predicate<ScreenPage.Builder> change) {
		if (args[0] instanceof ScriptValue.Nil) {
			throw error(call, ScriptError.SCREEN_MISSING, call.function().id());
		}
		List<ScriptValue.Ref> targets = refs(call, args);
		boolean onlyOthers = !targets.isEmpty();
		boolean done = false;
		for (ScriptValue.Ref target : targets) {
			charge(Builtin.SCREEN_COST);
			ScreenPage.Builder page = pages.get(target.id());
			if (page == null) {
				int rows = host.screenRows(target);
				onlyOthers &= rows == 0;
				if (rows <= 0) {
					continue;
				}
				if (pages.size() >= limits.screensPerRun()) {
					throw new ScriptError(ScriptError.Kind.QUOTA, call.line(), call.column(), ScriptError.TOO_MANY_SCREENS, limits.screensPerRun());
				}
				alloc(1);
				page = new ScreenPage.Builder(rows);
				pages.put(target.id(), page);
			}
			onlyOthers = false;
			done |= change.test(page);
		}
		if (onlyOthers) {
			throw error(call, ScriptError.NOT_A_SCREEN, targets.getFirst().label());
		}
		return ScriptValue.of(done);
	}

	private ScriptValue act(Ast.Call call, ScriptValue[] args) {
		String action = actionId(call, args, 1);
		ScriptValue arg = actionArg(call, args, 2, action);
		boolean any = false;
		switch (args[0]) {
			case ScriptValue.Ref ref -> any = submit(call, new ScriptAction(new ScriptAction.Block(ref.id(), ref.label()), action, arg), ref.label());
			case ScriptValue.ListValue list when list.group() != null ->
				any = submit(call, new ScriptAction(new ScriptAction.Group(list.group()), action, arg), list.group());
			case ScriptValue.ListValue list -> {
				for (ScriptValue element : list.items()) {
					charge(1);
					if (!(element instanceof ScriptValue.Ref ref)) {
						throw badArgument(call, 0, "block", element);
					}
					any |= submit(call, new ScriptAction(new ScriptAction.Block(ref.id(), ref.label()), action, arg), ref.label());
				}
			}
			default -> throw badArgument(call, 0, "block/list", args[0]);
		}
		return ScriptValue.of(any);
	}

	/**
	 * Vérifie et met de côté une action ; vrai si elle est acceptée. Toute soumission compte dans le quota d'actions, même
	 * refusée (cible absente, refus du moment) : une boucle de soumissions refusées ne coûte pas moins qu'une boucle
	 * d'actions (revue finale, I1).
	 */
	private boolean submit(Ast.Call call, ScriptAction action, String label) {
		charge(Builtin.ACTION_COST);
		if (submissions >= limits.actionsPerRun()) {
			throw new ScriptError(ScriptError.Kind.QUOTA, call.line(), call.column(), ScriptError.TOO_MANY_ACTIONS, limits.actionsPerRun());
		}
		submissions++;
		return switch (host.check(action, this)) {
			case OK -> {
				actions.add(action);
				yield true;
			}
			case MISSING, REFUSED -> false;
			case UNKNOWN_ACTION -> throw error(call, ScriptError.UNKNOWN_ACTION, action.action(), label);
			case BAD_ARG -> throw error(call, ScriptError.BAD_ACTION_ARG, action.action());
			case PLAYER_ONLY -> throw error(call, ScriptError.PLAYER_ONLY_ACTION, action.action());
		};
	}
}
