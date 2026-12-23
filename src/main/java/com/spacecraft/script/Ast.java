package com.spacecraft.script;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Arbre syntaxique du langage GS, produit par {@link Parser} : les variables y sont déjà résolues en emplacements
 * ({@code slot}) d'un tableau unique par lancement, les fonctions en {@link Builtin}. Immuable, partagé entre les lancements.
 * Chaque nœud porte sa position (ligne, colonne) pour les messages d'erreur ; une expression porte sa hauteur (garde de
 * récursion de l'interpréteur, {@link ScriptLimits#maxExprHeight()}).
 */
public final class Ast {
	private Ast() {
	}

	public enum UnaryOp {
		NEG, NOT
	}

	public enum BinaryOp {
		ADD("+"), SUB("-"), MUL("*"), DIV("/"), MOD("%"), CONCAT(".."), EQ("=="), NE("!="), LT("<"), LE("<="), GT(">"), GE(">=");

		private final String symbol;

		BinaryOp(String symbol) {
			this.symbol = symbol;
		}

		public String symbol() {
			return symbol;
		}
	}

	// --- Expressions -----------------------------------------------------------------------------------------------

	public sealed interface Expr permits Literal, Local, Unary, Binary, Logical, Call, Index {
		int line();

		int column();

		/** Hauteur de l'arbre (1 pour une feuille). */
		int height();
	}

	/** Littéral (nombre, chaîne, booléen, nil). */
	public record Literal(ScriptValue value, int line, int column) implements Expr {
		@Override
		public int height() {
			return 1;
		}
	}

	/** Lecture d'une variable. */
	public record Local(int slot, String name, int line, int column) implements Expr {
		@Override
		public int height() {
			return 1;
		}
	}

	public record Unary(UnaryOp op, Expr operand, int line, int column, int height) implements Expr {
	}

	public record Binary(BinaryOp op, Expr left, Expr right, int line, int column, int height) implements Expr {
	}

	/** {@code and} / {@code or} : court-circuit, renvoient l'opérande qui décide (comme Lua). */
	public record Logical(boolean and, Expr left, Expr right, int line, int column, int height) implements Expr {
	}

	public record Call(Builtin function, List<Expr> args, int line, int column, int height) implements Expr {
		public Call {
			args = List.copyOf(args);
		}
	}

	/** {@code cible[index]} : élément d'une liste ou caractère d'une chaîne (1 pour le premier). */
	public record Index(Expr target, Expr index, int line, int column, int height) implements Expr {
	}

	// --- Instructions ----------------------------------------------------------------------------------------------

	public sealed interface Stmt permits VarDecl, PersistDecl, Assign, CallStmt, If, While, NumericFor, EachFor, Jump {
		int line();

		int column();
	}

	/** {@code var nom = expr}. */
	public record VarDecl(int slot, Expr value, int line, int column) implements Stmt {
	}

	/** {@code persist var nom = expr} : la valeur gardée est reprise si elle existe ; sinon {@code expr}. */
	public record PersistDecl(int slot, String name, Expr value, int line, int column) implements Stmt {
	}

	/** {@code nom = expr} ; {@code persistName} non nul pour une variable persistante. */
	public record Assign(int slot, @Nullable String persistName, Expr value, int line, int column) implements Stmt {
	}

	/** Appel de fonction utilisé comme instruction ({@code echo(x)}, {@code act(b, "on")}). */
	public record CallStmt(Call call, int line, int column) implements Stmt {
	}

	/** {@code if c1 then b1 elif c2 then b2 … else e end} : conditions et blocs dans l'ordre, {@code otherwise} facultatif. */
	public record If(List<Expr> conditions, List<Block> blocks, @Nullable Block otherwise, int line, int column) implements Stmt {
		public If {
			conditions = List.copyOf(conditions);
			blocks = List.copyOf(blocks);
		}
	}

	public record While(Expr condition, Block body, int line, int column) implements Stmt {
	}

	/** {@code for v = début, fin [, pas] do … end} (bornes comprises, évaluées une fois). */
	public record NumericFor(int slot, Expr from, Expr to, @Nullable Expr step, Block body, int line, int column) implements Stmt {
	}

	/** {@code for v in liste do … end}. */
	public record EachFor(int slot, Expr iterable, Block body, int line, int column) implements Stmt {
	}

	public enum JumpKind {
		BREAK, CONTINUE, RETURN
	}

	/** {@code break}, {@code continue}, {@code return}. */
	public record Jump(JumpKind kind, int line, int column) implements Stmt {
	}

	/** Suite d'instructions. */
	public record Block(List<Stmt> statements) {
		public Block {
			statements = List.copyOf(statements);
		}
	}
}
