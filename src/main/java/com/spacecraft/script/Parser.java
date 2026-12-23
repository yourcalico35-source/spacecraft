package com.spacecraft.script;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * Analyse syntaxique du langage GS (P9_DESIGN §10.2) : descente récursive pour les instructions, Pratt pour les
 * expressions. Résout en une passe les variables (portée par bloc, déclaration obligatoire avant usage) en emplacements et
 * les fonctions en {@link Builtin} (nombre d'arguments vérifié).
 *
 * <p>Gardes : imbrication des blocs, parenthèses, appels et index bornée par {@link ScriptLimits#maxDepth()} (la seule
 * récursion de l'analyseur) ; les chaînes d'opérateurs (concaténation, {@code not}, moins unaire) sont lues en boucle ; la
 * hauteur de chaque arbre d'expression est bornée par {@link ScriptLimits#maxExprHeight()} (récursion de l'interpréteur).
 * Toute erreur est une {@link ScriptError} de compilation positionnée.
 *
 * <p>Précédences (de la plus faible) : {@code or}, {@code and}, {@code not}, comparaisons (non associatives), {@code ..}
 * (à droite), {@code + -}, {@code * / %}, moins unaire, index {@code []}.
 */
final class Parser {
	private static final int PREC_OR = 1;
	private static final int PREC_AND = 2;
	private static final int PREC_NOT = 3;
	private static final int PREC_COMPARE = 4;
	private static final int PREC_CONCAT = 5;
	private static final int PREC_ADD = 6;
	private static final int PREC_MUL = 7;

	private final List<Token> tokens;
	private final ScriptLimits limits;
	private int pos;
	private int depth;
	private int loops;
	private final List<Map<String, Integer>> scopes = new ArrayList<>();
	private int slots;
	private final List<String> persistNames = new ArrayList<>();
	private final Map<Integer, String> persistSlots = new HashMap<>();
	private int statements;

	private Parser(List<Token> tokens, ScriptLimits limits) {
		this.tokens = tokens;
		this.limits = limits;
	}

	/** Programme compilé à partir des jetons de {@link Lexer}. */
	static CompiledScript parse(List<Token> tokens, ScriptLimits limits) {
		Parser parser = new Parser(tokens, limits);
		parser.scopes.add(new HashMap<>());
		Ast.Block program = parser.block();
		Token end = parser.peek();
		if (end.type() != Token.Type.EOF) {
			throw parser.error(end, ScriptError.STATEMENT_EXPECTED, end.shown());
		}
		return new CompiledScript(program, parser.slots, parser.persistNames, parser.statements);
	}

	// --- Jetons ----------------------------------------------------------------------------------------------------

	private Token peek() {
		return tokens.get(pos);
	}

	private Token peekNext() {
		return tokens.get(Math.min(pos + 1, tokens.size() - 1));
	}

	private Token advance() {
		Token token = tokens.get(pos);
		if (token.type() != Token.Type.EOF) {
			pos++;
		}
		return token;
	}

	private boolean match(Token.Type type) {
		if (peek().type() == type) {
			advance();
			return true;
		}
		return false;
	}

	private ScriptError error(Token at, String key, Object... args) {
		return new ScriptError(ScriptError.Kind.COMPILE, at.line(), at.column(), key, args);
	}

	private Token expect(Token.Type type) {
		Token token = peek();
		if (token.type() == type) {
			return advance();
		}
		if (token.type() == Token.Type.EOF) {
			throw error(token, ScriptError.UNEXPECTED_END, spell(type));
		}
		throw error(token, ScriptError.EXPECTED, spell(type), token.shown());
	}

	private Token expectName() {
		Token token = peek();
		if (token.type() != Token.Type.NAME) {
			throw error(token, ScriptError.NAME_EXPECTED, token.shown());
		}
		return advance();
	}

	/** Ferme un bloc ouvert par {@code open} ({@code if}, {@code while}, {@code for}) par {@code end}. */
	private void expectEnd(Token open) {
		Token token = peek();
		if (token.type() == Token.Type.END) {
			advance();
			return;
		}
		if (token.type() == Token.Type.EOF) {
			throw error(open, ScriptError.UNCLOSED, open.text(), open.line());
		}
		throw error(token, ScriptError.EXPECTED, "end", token.shown());
	}

	private static String spell(Token.Type type) {
		for (Map.Entry<String, Token.Type> entry : Token.KEYWORDS.entrySet()) {
			if (entry.getValue() == type) {
				return entry.getKey();
			}
		}
		return switch (type) {
			case ASSIGN -> "=";
			case LPAREN -> "(";
			case RPAREN -> ")";
			case LBRACKET -> "[";
			case RBRACKET -> "]";
			case COMMA -> ",";
			default -> type.name().toLowerCase(java.util.Locale.ROOT);
		};
	}

	private void enter(Token at) {
		if (++depth > limits.maxDepth()) {
			throw error(at, ScriptError.TOO_DEEP, limits.maxDepth());
		}
	}

	private void leave() {
		depth--;
	}

	// --- Portées ---------------------------------------------------------------------------------------------------

	private void pushScope() {
		scopes.add(new HashMap<>());
	}

	private void popScope() {
		scopes.removeLast();
	}

	private int declare(Token name) {
		String id = name.text();
		if (Builtin.isReserved(id)) {
			throw error(name, ScriptError.RESERVED_NAME, id);
		}
		Map<String, Integer> scope = scopes.getLast();
		if (scope.containsKey(id)) {
			throw error(name, ScriptError.ALREADY_DECLARED, id);
		}
		if (slots >= limits.maxVariables()) {
			throw error(name, ScriptError.TOO_MANY_VARIABLES, limits.maxVariables());
		}
		int slot = slots++;
		scope.put(id, slot);
		return slot;
	}

	private @Nullable Integer resolve(String id) {
		for (int i = scopes.size() - 1; i >= 0; i--) {
			Integer slot = scopes.get(i).get(id);
			if (slot != null) {
				return slot;
			}
		}
		return null;
	}

	// --- Instructions ----------------------------------------------------------------------------------------------

	/** Instructions jusqu'à {@code end}, {@code else}, {@code elif} ou la fin (non consommés). */
	private Ast.Block block() {
		List<Ast.Stmt> list = new ArrayList<>();
		while (true) {
			Token.Type type = peek().type();
			if (type == Token.Type.EOF || type == Token.Type.END || type == Token.Type.ELSE || type == Token.Type.ELIF) {
				return new Ast.Block(list);
			}
			Ast.Stmt statement = statement();
			if (statement != null) {
				list.add(statement);
				statements++;
			}
		}
	}

	/** Bloc dans une nouvelle portée (corps de {@code if}, {@code while}). */
	private Ast.Block nestedBlock(Token open) {
		enter(open);
		pushScope();
		Ast.Block body = block();
		popScope();
		leave();
		return body;
	}

	private Ast.@Nullable Stmt statement() {
		Token t = advance();
		return switch (t.type()) {
			case SEMICOLON -> null;
			case VAR -> {
				Token name = expectName();
				expect(Token.Type.ASSIGN);
				Ast.Expr value = expression();
				yield new Ast.VarDecl(declare(name), value, t.line(), t.column());
			}
			case PERSIST -> {
				expect(Token.Type.VAR);
				Token name = expectName();
				expect(Token.Type.ASSIGN);
				Ast.Expr value = expression();
				if (scopes.size() != 1) {
					throw error(t, ScriptError.PERSIST_TOP_LEVEL);
				}
				if (persistNames.size() >= limits.maxPersist()) {
					throw error(t, ScriptError.TOO_MANY_PERSIST, limits.maxPersist());
				}
				int slot = declare(name);
				persistNames.add(name.text());
				persistSlots.put(slot, name.text());
				yield new Ast.PersistDecl(slot, name.text(), value, t.line(), t.column());
			}
			case IF -> ifStatement(t);
			case WHILE -> {
				Ast.Expr condition = expression();
				expect(Token.Type.DO);
				loops++;
				Ast.Block body = nestedBlock(t);
				loops--;
				expectEnd(t);
				yield new Ast.While(condition, body, t.line(), t.column());
			}
			case FOR -> forStatement(t);
			case BREAK, CONTINUE -> {
				if (loops == 0) {
					throw error(t, ScriptError.OUTSIDE_LOOP, t.text());
				}
				yield new Ast.Jump(t.type() == Token.Type.BREAK ? Ast.JumpKind.BREAK : Ast.JumpKind.CONTINUE, t.line(), t.column());
			}
			case RETURN -> new Ast.Jump(Ast.JumpKind.RETURN, t.line(), t.column());
			case NAME -> {
				if (peek().type() == Token.Type.ASSIGN) {
					advance();
					Ast.Expr value = expression();
					Integer slot = resolve(t.text());
					if (slot == null) {
						throw error(t, ScriptError.UNDECLARED, t.text());
					}
					yield new Ast.Assign(slot, persistSlots.get(slot), value, t.line(), t.column());
				}
				if (peek().type() == Token.Type.LPAREN) {
					yield new Ast.CallStmt(call(t), t.line(), t.column());
				}
				Token next = peek();
				if (next.type() == Token.Type.EOF) {
					throw error(next, ScriptError.UNEXPECTED_END, "=");
				}
				throw error(next, ScriptError.EXPECTED, "=", next.shown());
			}
			case EOF -> throw error(t, ScriptError.UNEXPECTED_END, "end");
			default -> throw error(t, ScriptError.STATEMENT_EXPECTED, t.shown());
		};
	}

	private Ast.Stmt ifStatement(Token t) {
		List<Ast.Expr> conditions = new ArrayList<>();
		List<Ast.Block> blocks = new ArrayList<>();
		conditions.add(expression());
		expect(Token.Type.THEN);
		blocks.add(nestedBlock(t));
		Ast.Block otherwise = null;
		while (true) {
			Token next = peek();
			if (next.type() == Token.Type.ELIF) {
				advance();
				conditions.add(expression());
				expect(Token.Type.THEN);
				blocks.add(nestedBlock(next));
			} else if (next.type() == Token.Type.ELSE) {
				advance();
				otherwise = nestedBlock(next);
				break;
			} else {
				break;
			}
		}
		expectEnd(t);
		return new Ast.If(conditions, blocks, otherwise, t.line(), t.column());
	}

	private Ast.Stmt forStatement(Token t) {
		Token name = expectName();
		if (match(Token.Type.ASSIGN)) {
			Ast.Expr from = expression();
			expect(Token.Type.COMMA);
			Ast.Expr to = expression();
			Ast.Expr step = match(Token.Type.COMMA) ? expression() : null;
			expect(Token.Type.DO);
			enter(t);
			pushScope();
			int slot = declare(name);
			loops++;
			Ast.Block body = block();
			loops--;
			popScope();
			leave();
			expectEnd(t);
			return new Ast.NumericFor(slot, from, to, step, body, t.line(), t.column());
		}
		Token in = peek();
		if (in.type() != Token.Type.IN) {
			if (in.type() == Token.Type.EOF) {
				throw error(in, ScriptError.UNEXPECTED_END, "in");
			}
			throw error(in, ScriptError.EXPECTED, "= / in", in.shown());
		}
		advance();
		Ast.Expr iterable = expression();
		expect(Token.Type.DO);
		enter(t);
		pushScope();
		int slot = declare(name);
		loops++;
		Ast.Block body = block();
		loops--;
		popScope();
		leave();
		expectEnd(t);
		return new Ast.EachFor(slot, iterable, body, t.line(), t.column());
	}

	// --- Expressions -----------------------------------------------------------------------------------------------

	private Ast.Expr expression() {
		return expression(PREC_OR);
	}

	private int checkHeight(int height, Token at) {
		if (height > limits.maxExprHeight()) {
			throw error(at, ScriptError.TOO_COMPLEX, limits.maxExprHeight());
		}
		return height;
	}

	private static int precedence(Token.Type type) {
		return switch (type) {
			case OR -> PREC_OR;
			case AND -> PREC_AND;
			case EQ, NE, LT, LE, GT, GE -> PREC_COMPARE;
			case CONCAT -> PREC_CONCAT;
			case PLUS, MINUS -> PREC_ADD;
			case STAR, SLASH, PERCENT -> PREC_MUL;
			default -> 0;
		};
	}

	private static Ast.BinaryOp binaryOp(Token.Type type) {
		return switch (type) {
			case PLUS -> Ast.BinaryOp.ADD;
			case MINUS -> Ast.BinaryOp.SUB;
			case STAR -> Ast.BinaryOp.MUL;
			case SLASH -> Ast.BinaryOp.DIV;
			case PERCENT -> Ast.BinaryOp.MOD;
			case CONCAT -> Ast.BinaryOp.CONCAT;
			case EQ -> Ast.BinaryOp.EQ;
			case NE -> Ast.BinaryOp.NE;
			case LT -> Ast.BinaryOp.LT;
			case LE -> Ast.BinaryOp.LE;
			case GT -> Ast.BinaryOp.GT;
			case GE -> Ast.BinaryOp.GE;
			default -> throw new IllegalStateException("pas un opérateur binaire : " + type);
		};
	}

	private Ast.Expr expression(int minPrec) {
		Ast.Expr left;
		Token first = peek();
		if (first.type() == Token.Type.NOT && minPrec <= PREC_NOT) {
			// « not » est moins prioritaire que les comparaisons : not a == b vaut not (a == b). Lu en boucle.
			int count = 0;
			while (peek().type() == Token.Type.NOT) {
				advance();
				count++;
			}
			left = expression(PREC_COMPARE);
			for (int i = 0; i < count; i++) {
				left = new Ast.Unary(Ast.UnaryOp.NOT, left, first.line(), first.column(), checkHeight(left.height() + 1, first));
			}
		} else {
			left = unary();
		}
		while (true) {
			Token op = peek();
			int prec = precedence(op.type());
			if (prec == 0 || prec < minPrec) {
				return left;
			}
			advance();
			if (prec == PREC_OR || prec == PREC_AND) {
				Ast.Expr right = expression(prec + 1);
				left = new Ast.Logical(prec == PREC_AND, left, right, op.line(), op.column(),
					checkHeight(Math.max(left.height(), right.height()) + 1, op));
			} else if (prec == PREC_CONCAT) {
				// Associative à droite, lue en boucle (pas de récursion par opérande).
				List<Ast.Expr> operands = new ArrayList<>();
				List<Token> ops = new ArrayList<>();
				operands.add(left);
				ops.add(op);
				operands.add(expression(PREC_CONCAT + 1));
				while (peek().type() == Token.Type.CONCAT) {
					ops.add(advance());
					operands.add(expression(PREC_CONCAT + 1));
				}
				Ast.Expr acc = operands.getLast();
				for (int i = operands.size() - 2; i >= 0; i--) {
					Token at = ops.get(i);
					Ast.Expr operand = operands.get(i);
					acc = new Ast.Binary(Ast.BinaryOp.CONCAT, operand, acc, at.line(), at.column(), checkHeight(Math.max(operand.height(), acc.height()) + 1, at));
				}
				left = acc;
			} else if (prec == PREC_COMPARE) {
				Ast.Expr right = expression(PREC_COMPARE + 1);
				left = new Ast.Binary(binaryOp(op.type()), left, right, op.line(), op.column(),
					checkHeight(Math.max(left.height(), right.height()) + 1, op));
				if (precedence(peek().type()) == PREC_COMPARE) {
					throw error(peek(), ScriptError.CHAINED_COMPARISON);
				}
			} else {
				Ast.Expr right = expression(prec + 1);
				left = new Ast.Binary(binaryOp(op.type()), left, right, op.line(), op.column(),
					checkHeight(Math.max(left.height(), right.height()) + 1, op));
			}
		}
	}

	private Ast.Expr unary() {
		Token first = peek();
		if (first.type() != Token.Type.MINUS) {
			return postfix();
		}
		int count = 0;
		while (peek().type() == Token.Type.MINUS) {
			advance();
			count++;
		}
		Ast.Expr operand = postfix();
		if (operand instanceof Ast.Literal literal && literal.value() instanceof ScriptValue.Num num) {
			// Constante négative repliée à l'analyse.
			return new Ast.Literal(new ScriptValue.Num(count % 2 == 0 ? num.value() : -num.value()), first.line(), first.column());
		}
		for (int i = 0; i < count; i++) {
			operand = new Ast.Unary(Ast.UnaryOp.NEG, operand, first.line(), first.column(), checkHeight(operand.height() + 1, first));
		}
		return operand;
	}

	private Ast.Expr postfix() {
		Ast.Expr expr = primary();
		while (peek().type() == Token.Type.LBRACKET) {
			Token open = advance();
			enter(open);
			Ast.Expr index = expression();
			expect(Token.Type.RBRACKET);
			leave();
			expr = new Ast.Index(expr, index, open.line(), open.column(), checkHeight(Math.max(expr.height(), index.height()) + 1, open));
		}
		return expr;
	}

	private Ast.Expr primary() {
		Token t = advance();
		return switch (t.type()) {
			case NUMBER -> new Ast.Literal(new ScriptValue.Num(t.number()), t.line(), t.column());
			case STRING -> new Ast.Literal(new ScriptValue.Str(t.text()), t.line(), t.column());
			case TRUE -> new Ast.Literal(ScriptValue.TRUE, t.line(), t.column());
			case FALSE -> new Ast.Literal(ScriptValue.FALSE, t.line(), t.column());
			case NIL -> new Ast.Literal(ScriptValue.NIL, t.line(), t.column());
			case NAME -> {
				if (peek().type() == Token.Type.LPAREN) {
					yield call(t);
				}
				Integer slot = resolve(t.text());
				if (slot == null) {
					throw error(t, ScriptError.UNDECLARED, t.text());
				}
				yield new Ast.Local(slot, t.text(), t.line(), t.column());
			}
			case LPAREN -> {
				enter(t);
				Ast.Expr inner = expression();
				expect(Token.Type.RPAREN);
				leave();
				yield inner;
			}
			default -> throw error(t, ScriptError.EXPRESSION_EXPECTED, t.shown());
		};
	}

	private Ast.Call call(Token name) {
		Builtin function = Builtin.byName(name.text());
		if (function == null) {
			throw error(name, ScriptError.UNKNOWN_FUNCTION, name.text());
		}
		Token open = expect(Token.Type.LPAREN);
		enter(open);
		List<Ast.Expr> args = new ArrayList<>();
		int height = 1;
		if (peek().type() != Token.Type.RPAREN) {
			do {
				if (args.size() >= function.maxArgs()) {
					throw error(name, ScriptError.ARITY, function.id(), function.minArgs(), function.maxArgs());
				}
				Ast.Expr arg = expression();
				height = Math.max(height, arg.height() + 1);
				args.add(arg);
			} while (match(Token.Type.COMMA));
		}
		expect(Token.Type.RPAREN);
		leave();
		if (args.size() < function.minArgs()) {
			throw error(name, ScriptError.ARITY, function.id(), function.minArgs(), function.maxArgs());
		}
		return new Ast.Call(function, args, name.line(), name.column(), checkHeight(height, name));
	}
}
