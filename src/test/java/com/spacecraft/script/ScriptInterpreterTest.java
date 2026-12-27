package com.spacecraft.script;

import static com.spacecraft.script.Scripts.output;
import static com.spacecraft.script.Scripts.run;
import static com.spacecraft.script.Scripts.runError;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Sémantique du langage GS (L6.2) : arithmétique et précédences, comparaisons et logique, contrôle (boucles, sauts),
 * variables persistantes, listes et chaînes, lecture des blocs et de la grille, actions mises de côté (tout ou rien),
 * erreurs d'exécution positionnées, déterminisme.
 */
class ScriptInterpreterTest {
	@Test
	void arithmeticAndFormatting() {
		assertEquals("7|9|1 2|2.5|0.3|6", output("echo(1 + 2 * 3)\necho((1 + 2) * 3)\necho(7 % 3, -7 % 3)\necho(10 / 4)\necho(0.1 + 0.2)\necho(-2 * -3)"));
		assertEquals("1e+20 1e-09|0|3.141592654", output("echo(str(1e20), 1e-9)\necho(round(-0.4))\necho(pi())"));
		assertEquals("1e+20", ScriptValue.formatNumber(1.0e20));
		assertEquals("0", ScriptValue.formatNumber(-0.0));
		assertEquals("2.5|3|-3|4|1.23|10|1|3", output("echo(abs(-2.5))\necho(round(2.5))\necho(round(-2.5))\necho(ceil(3.2))\n"
			+ "echo(round(1.2345, 2))\necho(clamp(42, 0, 10))\necho(min(3, 1, 2))\necho(max(1, 3, 2))"));
		assertEquals("2|0|1|8", output("echo(sqrt(4))\necho(sin(0))\necho(cos(0))\necho(pow(2, 3))"));
	}

	@Test
	void comparisonsAndLogic() {
		assertEquals("true true true true false true", output("echo(1 < 2, \"a\" < \"b\", 1 == 1.0, \"x\" != \"y\", nil == false, not 1 == 2)"));
		assertEquals("d false z 0", output("echo(nil or \"d\", false and 1, 0 and \"z\", 0 or 5)"));
		assertEquals("a1truenil", output("echo(\"a\" .. 1 .. true .. nil)"));
		assertEquals("ok", output("var n = 0\nvar t = false and (1 / n > 0)\nif not t then echo(\"ok\") end"), "court-circuit : pas de division");
	}

	@Test
	void controlFlow() {
		String source = """
			var s = ""
			for i = 1, 10 do
			  if i % 2 == 0 then continue end
			  if i > 7 then break end
			  s = s .. i
			end
			echo(s)
			var t = ""
			for k = 10, 1, -3 do t = t .. k .. "," end
			echo(t)
			var n = 0
			for x = 0, 1, 0.25 do n = n + 1 end
			echo(n)
			var w = 0
			while true do
			  w = w + 1
			  if w >= 5 then break end
			end
			echo(w)
			var grade = 15
			if grade >= 16 then echo("A") elif grade >= 12 then echo("B") else echo("C") end
			for f in group("G") do echo(name(f)) end
			return
			echo("jamais")
			""";
		FakeHost host = new FakeHost();
		host.add(10, "Un", "battery").group("G");
		host.add(11, "Deux", "battery").group("G");
		assertEquals("1357|10,7,4,1,|5|5|B|Un|Deux", output(source, host));
	}

	@Test
	void persistentVariables() {
		String source = "persist var compte = 0\npersist var nom = \"x\"\ncompte = compte + 1\necho(compte, nom)";
		FakeHost host = new FakeHost();
		RunResult first = run(source, host, "", Map.of());
		assertEquals(List.of("1 x"), first.output());
		assertEquals(Map.of("compte", new ScriptValue.Num(1.0), "nom", new ScriptValue.Str("x")), first.persisted());
		RunResult second = run(source, host, "", first.persisted());
		assertEquals(List.of("2 x"), second.output(), "valeur reprise, l'initialisation n'est pas refaite");
		RunResult failed = run(source + "\nvar z = 1 / 0", host, "", second.persisted());
		assertFalse(failed.ok());
		assertEquals(second.persisted(), failed.persisted(), "erreur : variables persistantes inchangées");
		RunResult stale = run("persist var autre = 5\necho(autre)", host, "", Map.of("compte", new ScriptValue.Num(9.0)));
		assertEquals(Map.of("autre", new ScriptValue.Num(5.0)), stale.persisted(), "noms disparus oubliés");
		RunResult refs = run("persist var b = me()\necho(name(b))", host, "", Map.of());
		assertEquals(host.self(), refs.persisted().get("b"), "référence de bloc persistante");
		ScriptError list = runError("persist var l = nil\nl = group(\"G\")", host);
		assertEquals(ScriptError.PERSIST_TYPE, list.key());
		assertEquals(2, list.line());
	}

	@Test
	void listsAndStrings() {
		FakeHost host = new FakeHost();
		host.add(10, "A", "battery").group("G");
		host.add(11, "B", "battery").group("G");
		assertEquals("2|[A]|nil|b|bonjour|jour|nj|3|nil|x y z|3|3.5|nil|4|1|0|list|string|block|nil",
			output("""
				var g = group("G")
				echo(len(g))
				echo(g[1])
				echo(g[3])
				echo("abc"[2])
				var s = "bonjour"
				echo(s)
				echo(sub(s, 4))
				echo(sub(s, 3, -4))
				echo(find(s, "n"))
				echo(find(s, "z"))
				var parts = split("x,y,z", ",")
				echo(parts[1], parts[2], parts[3])
				echo(len(parts))
				echo(num(" 3.5 "))
				echo(num("abc"))
				echo(num(4))
				echo(num(true))
				echo(num(false))
				echo(typeof(g))
				echo(typeof(s))
				echo(typeof(g[1]))
				echo(typeof(nil))
				""", host));
		assertEquals(ScriptError.BAD_INDEX, runError("var l = split(\"a\", \",\")\necho(l[1.5])", host).key());
		assertEquals(ScriptError.NOT_INDEXABLE, runError("var n = 3\necho(n[1])", host).key());
		assertEquals(ScriptError.NOT_ITERABLE, runError("for x in 3 do end", host).key());
	}

	@Test
	void blocksPropertiesAndGrid() {
		FakeHost host = new FakeHost();
		host.add(10, "Cargo", "large_cargo_container").property("fill", 0.97).item("minecraft:iron_ingot", 120);
		host.add(11, "Capteur", "sensor").flag("active", true);
		host.add(12, "", "ion_thruster");
		host.add(13, "", "atmospheric_thruster");
		host.grid.put("speed", new ScriptValue.Num(12.5));
		host.grid.put("dampeners", ScriptValue.TRUE);
		assertEquals("0.97|true|120|nil|nil|12.5 true nil|[Cargo]|[Cargo]|large_cargo_container|Cargo|true|2|Programme",
			output("""
				var c = block("Cargo")
				echo(get(c, "fill"))
				echo(get(block("capteur"), "active"))
				echo(count(c, "minecraft:iron_ingot"))
				echo(block("Inconnu"))
				echo(get(c, "rien"))
				echo(grid("speed"), grid("dampeners"), grid("altitudes"))
				echo(c)
				echo(block("CARGO"))
				echo(kind(c))
				echo(name(c))
				echo(exists(c))
				echo(len(blocks("thruster")))
				echo(name(me()))
				""", host));
		ScriptError nilBlock = runError("var c = block(\"Absent\")\necho(get(c, \"fill\"))", host);
		assertEquals(ScriptError.BAD_ARGUMENT, nilBlock.key());
		assertEquals(List.of("get", "1", "block", "nil"), nilBlock.args());
		assertEquals(2, nilBlock.line());
	}

	/** {@code craft}, {@code queued}, {@code filtered} : partage entre machines, refus, quantités nulles, arguments. */
	@Test
	void craftQueuedAndFiltered() {
		FakeHost host = new FakeHost();
		host.add(10, "A", "assembler").action("craft", "text").queue.put("motor", 3);
		FakeHost.Block second = host.add(11, "B", "assembler").action("craft", "text");
		second.queue.put("motor", 4);
		FakeHost.Block third = host.add(12, "C", "assembler").action("craft", "text");
		host.add(20, "Tri", "conveyor_sorter").filter.add("motor");
		assertEquals("3|7|0|true|false", output("""
			echo(queued(block("A"), "motor"))
			echo(queued(blocks("assembler"), "motor"))
			echo(queued(blocks("assembler"), "girder"))
			echo(filtered(block("Tri"), "motor"))
			echo(filtered(block("Tri"), "girder"))
			""", host));
		RunResult one = run("echo(craft(block(\"A\"), \"motor\", 5))", host);
		assertEquals(List.of("true"), one.output());
		assertEquals(List.of(new ScriptAction(new ScriptAction.Block(10, "A"), "craft", new ScriptValue.Str("motor 5"))), one.actions());
		assertEquals(List.of("motor 4", "motor 3", "motor 3"), orders("craft(blocks(\"assembler\"), \"motor\", 10)", host), "partagée");
		assertEquals(List.of("motor 1", "motor 1"), orders("craft(blocks(\"assembler\"), \"motor\", 2)", host), "moins d'objets que de machines");
		second.refuse("craft", true);
		assertEquals(List.of("motor 4", "motor 6"), orders("craft(blocks(\"assembler\"), \"motor\", 10)", host), "la part refusée passe à la suivante");
		third.refuse("craft", true);
		assertEquals(List.of("motor 4", "motor 6"), orders("craft(blocks(\"assembler\"), \"motor\", 10)", host), "les dernières refusent : la première prend le reste");
		third.refuse("craft", false);
		assertEquals("false|false|false", output("""
			echo(craft(block("A"), "motor", 0))
			echo(craft(blocks("assembler"), "motor", -5))
			echo(craft(blocks("welder"), "motor", 5))
			""", host));
		assertEquals("false", output("echo(craft(block(\"B\"), \"motor\", 1))", host), "machine qui refuse");
		assertEquals(ScriptError.UNKNOWN_ACTION, runError("craft(block(\"Tri\"), \"motor\", 1)", host).key());
		assertEquals(ScriptError.BAD_ARGUMENT, runError("craft(nil, \"motor\", 1)", host).key());
		assertEquals(ScriptError.BAD_ARGUMENT, runError("queued(3, \"motor\")", host).key());
		assertEquals(ScriptError.BAD_ACTION_ARG, runError("craft(block(\"A\"), \"" + "x".repeat(70) + "\", 1)", host).key());
	}

	private static List<String> orders(String source, FakeHost host) {
		return run(source, host).actions().stream().map(action -> ((ScriptValue.Str) action.arg()).value()).toList();
	}

	/** Un programme d'avant ces fonctions, qui a donné leur nom à une variable, se compile toujours. */
	@Test
	void newFunctionNamesStayUsableAsVariables() {
		assertEquals("7 8 9", output("var craft = 7\nvar queued = 8\npersist var filtered = 9\necho(craft, queued, filtered)"));
		assertEquals("2|0", output("var queued = 2\necho(queued)\necho(queued(me(), \"motor\"))"));
		assertEquals("3 red 0.5 x true", output("persist var size = 2\nvar color = \"red\"\nvar bar = 0.5\nvar write = \"x\"\nvar clear = true\n"
			+ "size = size + 1\nif clear then echo(size, color, bar, write, clear) end"));
		assertEquals("1|2|3", output("for size = 1, 3 do echo(size) end"), "variable de boucle");
	}

	@Test
	void actionsAreBufferedAllOrNothing() {
		FakeHost host = new FakeHost();
		host.add(10, "Porte", "sliding_door").action("open", "none").group("Portes");
		host.add(11, "Prog2", "programmable_block").action("run", "text");
		RunResult ok = run("""
			echo(act(block("Porte"), "open"))
			echo(act(block("Prog2"), "run", "go"))
			echo(act(group("Portes"), "off"))
			echo(act(group("Vide"), "off"))
			echo(gridact("dampeners_toggle"))
			""", host);
		assertTrue(ok.ok());
		assertEquals(List.of("true", "true", "true", "false", "true"), ok.output());
		assertEquals(4, ok.actions().size());
		assertEquals(new ScriptAction(new ScriptAction.Block(10, "Porte"), "open", ScriptValue.NIL), ok.actions().get(0));
		assertEquals(new ScriptAction(new ScriptAction.Block(11, "Prog2"), "run", new ScriptValue.Str("go")), ok.actions().get(1));
		assertEquals(new ScriptAction(new ScriptAction.Group("Portes"), "off", ScriptValue.NIL), ok.actions().get(2), "un seul appel pour le groupe");
		assertEquals(new ScriptAction(new ScriptAction.Grid(), "dampeners_toggle", ScriptValue.NIL), ok.actions().get(3));
		host.blocks.remove(10L);
		RunResult missing = run("var p = me()\necho(act(group(\"Portes\"), \"open\"))", host);
		assertEquals(List.of("false"), missing.output(), "groupe vide : faux");
		RunResult failed = run("act(me(), \"on\")\nvar x = 1 / 0", host);
		assertFalse(failed.ok());
		assertTrue(failed.actions().isEmpty(), "erreur : aucune action exécutée");
		ScriptError unknown = runError("echo(1)\nact(me(), \"explode\")", host);
		assertEquals(ScriptError.UNKNOWN_ACTION, unknown.key());
		assertEquals(List.of("explode", "Programme"), unknown.args());
		assertEquals(2, unknown.line());
		assertEquals(ScriptError.BAD_ACTION_ARG, runError("act(me(), \"on\", 3)", host).key());
		assertEquals(ScriptError.UNKNOWN_ACTION, runError("act(me(), \"Bad Id\")", host).key());
		assertEquals(ScriptError.BAD_ACTION_ARG, runError("act(block(\"Prog2\"), \"run\", \"" + "x".repeat(65) + "\")", host).key());
		assertEquals(ScriptError.BAD_ARGUMENT, runError("act(3, \"on\")", host).key());
	}

	/**
	 * Action réservée aux joueurs ({@code add_head}, la tête est payée par leur inventaire) : erreur positionnée, sur un bloc
	 * comme sur un groupe, et rien n'est mis de côté ; un membre du groupe qui accepte l'action suffit.
	 */
	@Test
	void playerOnlyActionIsAnError() {
		FakeHost host = new FakeHost();
		host.add(new FakeHost.Block(20, "Rotor", "joint_base").action("add_head", "none").playerOnly("add_head").group("Rotors"));
		ScriptError single = runError("echo(1)\nact(block(\"Rotor\"), \"add_head\")", host);
		assertEquals(ScriptError.PLAYER_ONLY_ACTION, single.key());
		assertEquals(List.of("add_head"), single.args());
		assertEquals(2, single.line());
		assertEquals(ScriptError.Kind.RUNTIME, single.kind());
		ScriptError group = runError("act(group(\"Rotors\"), \"add_head\")", host);
		assertEquals(ScriptError.PLAYER_ONLY_ACTION, group.key());
		assertEquals(1, group.line());
		RunResult failed = run("act(block(\"Rotor\"), \"on\")\nact(block(\"Rotor\"), \"add_head\")", host);
		assertFalse(failed.ok());
		assertTrue(failed.actions().isEmpty(), "erreur : aucune action exécutée");
		// Un membre d'un autre type, qui n'a pas l'action : la réservation l'emporte sur l'action inconnue.
		host.add(new FakeHost.Block(21, "Batterie", "battery").group("Rotors"));
		assertEquals(ScriptError.PLAYER_ONLY_ACTION, runError("act(group(\"Rotors\"), \"add_head\")", host).key());
		// Un membre qui accepte l'action suffit.
		host.add(new FakeHost.Block(22, "Autre", "joint_base").action("add_head", "none").group("Rotors"));
		RunResult accepted = run("echo(act(group(\"Rotors\"), \"add_head\"))", host);
		assertTrue(accepted.ok(), () -> "erreur inattendue : " + accepted.error());
		assertEquals(List.of("true"), accepted.output());
		assertEquals(1, accepted.actions().size());
	}

	@Test
	void runtimeErrorsArePositioned() {
		FakeHost host = new FakeHost();
		ScriptError mismatch = runError("var a = 1\nvar b = \"x\"\nvar c = a + b", host);
		assertEquals(ScriptError.TYPE_MISMATCH, mismatch.key());
		assertEquals(3, mismatch.line());
		assertEquals(11, mismatch.column());
		assertEquals(List.of("+", "number", "string"), mismatch.args());
		assertEquals(ScriptError.DIVISION_BY_ZERO, runError("var z = 0\necho(5 % z)", host).key());
		assertEquals(ScriptError.BAD_ARGUMENT, runError("echo(sqrt(\"x\"))", host).key());
		assertEquals(ScriptError.BAD_ARGUMENT, runError("echo(sqrt(-1))", host).key());
		assertEquals(ScriptError.NOT_FINITE, runError("echo(1e308 * 10)", host).key());
		assertEquals(ScriptError.BAD_STEP, runError("for i = 1, 2, 0 do end", host).key());
		assertEquals(ScriptError.TYPE_MISMATCH, runError("if \"a\" < 1 then end", host).key());
		assertEquals(ScriptError.TYPE_MISMATCH, runError("var s = -\"a\"", host).key());
		assertEquals(ScriptError.Kind.RUNTIME, runError("echo(1 / 0)", host).kind());
	}

	@Test
	void echoKeepsTheLastLinesAndArgument() {
		RunResult result = run("for i = 1, 30 do echo(i) end\necho(\"a\\nb\")\necho(arg())", new FakeHost(), "ouvrir", Map.of());
		assertEquals(20, result.output().size());
		assertEquals("ouvrir", result.output().getLast());
		assertEquals("b", result.output().get(18));
		assertEquals("a", result.output().get(17));
		RunResult longLine = run("echo(\"" + "x".repeat(200) + "\", \"" + "y".repeat(200) + "\")");
		assertEquals(256, longLine.output().getFirst().length(), "ligne coupée");
	}

	@Test
	void runsAreDeterministic() {
		FakeHost host = new FakeHost();
		host.add(10, "A", "battery").property("charge", 0.42).group("G");
		String source = "var t = 0\nfor i = 1, 50 do t = t + sin(i) * get(block(\"A\"), \"charge\") end\necho(t, tick())\nact(group(\"G\"), \"on\")";
		RunResult a = run(source, host);
		RunResult b = run(source, host);
		assertEquals(a.output(), b.output());
		assertEquals(a.steps(), b.steps());
		assertEquals(a.actions(), b.actions());
	}
}
