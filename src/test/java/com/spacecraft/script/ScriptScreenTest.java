package com.spacecraft.script;

import static com.spacecraft.script.Scripts.assertCompileError;
import static com.spacecraft.script.Scripts.output;
import static com.spacecraft.script.Scripts.run;
import static com.spacecraft.script.Scripts.runError;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.script.ScreenPage.Bar;
import com.spacecraft.script.ScreenPage.Color;
import com.spacecraft.script.ScreenPage.Text;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Fonctions d'écran du langage GS (SCREENS_DESIGN §1) : {@code write}, {@code bar}, {@code color}, {@code size}, {@code clear}
 * sur un bloc ou une liste ; une page par écran, repartie de zéro à chaque lancement et rendue seulement s'il réussit ; valeurs
 * de retour, erreurs, quota d'écrans et coûts.
 */
class ScriptScreenTest {
	/** Deux écrans (« E » de 8 rangées, « Grand » de 18), une lampe ; le groupe « Mur » contient les trois. */
	private static FakeHost host() {
		FakeHost host = new FakeHost();
		host.add(10, "Lampe", "interior_light").group("Mur").group("Lampes");
		host.add(11, "E", "screen_1x1").screen(8).group("Mur");
		host.add(12, "Grand", "screen_3x2").screen(18).group("Mur");
		return host;
	}

	private static Text text(String text) {
		return new Text(text, 1, Color.WHITE);
	}

	private static ScreenPage page(ScreenPage.Line... lines) {
		return new ScreenPage(List.of(lines));
	}

	/** Pages d'un lancement réussi. */
	private static List<ScreenWrite> pages(String source, FakeHost host) {
		RunResult result = run(source, host);
		assertTrue(result.ok(), () -> "erreur inattendue : " + result.error().getMessage() + " pour " + source);
		return result.screens();
	}

	@Test
	void linesKeepTheirSizeAndColor() {
		assertEquals(List.of(new ScreenWrite(11, page(
			text("Fer : 12 true nil [E]"),
			new Text("Titre", 2, Color.WHITE),
			new Bar(250, 2, Color.GREEN),
			new Text("fin", 1, Color.GREEN)))), pages("""
			var e = block("E")
			write(e, "Fer :", 12, true, nil, e)
			size(e, 2)
			write(e, "Titre")
			color(e, "green")
			bar(e, 0.25)
			size(e, 1)
			write(e, "fin")
			""", host()));
		assertEquals(List.of(new ScreenWrite(11, page(text("a"), text(""), text("b")))), pages("write(block(\"E\"), \"a\\n\\nb\")", host()), "« \\n »");
		assertEquals(List.of(new ScreenWrite(11, page(text("1 2 3 4 5 6 7 8")))), pages("write(block(\"E\"), 1, 2, 3, 4, 5, 6, 7, 8)", host()));
		assertEquals(List.of(), pages("echo(1)", host()), "aucun appel : aucune page");
	}

	@Test
	void textIsFilteredAndCut() {
		String source = "write(block(\"E\"), \"§c" + "x".repeat(254) + "\")\nwrite(block(\"E\"), sub(\"🚀🚀\", 1, 3))";
		assertEquals(List.of(new ScreenWrite(11, page(text("c" + "x".repeat(62) + "…"), text("🚀")))), pages(source, host()));
	}

	/** Chaque lancement repart d'une page blanche, quelle que soit la première fonction appelée ; {@code clear} aussi. */
	@Test
	void everyRunStartsFromABlankPage() {
		FakeHost host = host();
		String source = "color(block(\"E\"), \"red\")\nsize(block(\"E\"), 2)\nwrite(block(\"E\"), tick())";
		assertEquals(List.of(new ScreenWrite(11, page(new Text("1000", 2, Color.RED)))), pages(source, host));
		host.tick = 1100;
		assertEquals(List.of(new ScreenWrite(11, page(new Text("1100", 2, Color.RED)))), pages(source, host), "rien ne reste d'avant");
		for (String call : List.of("clear(block(\"E\"))", "size(block(\"E\"), 2)", "color(block(\"E\"), \"red\")")) {
			assertEquals(List.of(new ScreenWrite(11, page())), pages(call, host), call);
		}
		assertEquals(List.of(new ScreenWrite(11, page(text("b")))), pages(
			"var e = block(\"E\")\nsize(e, 3)\ncolor(e, \"blue\")\nwrite(e, \"a\")\nclear(e)\nwrite(e, \"b\")", host), "taille et couleur remises");
	}

	@Test
	void listsMixScreensAndOtherBlocks() {
		FakeHost host = host();
		assertEquals(List.of(new ScreenWrite(11, page(text("a"))), new ScreenWrite(12, page(text("a")))), pages("write(group(\"Mur\"), \"a\")", host));
		// Chaque écran garde sa propre taille et sa propre couleur.
		assertEquals(List.of(new ScreenWrite(12, page(new Text("a", 2, Color.WHITE))), new ScreenWrite(11, page(text("a")))),
			pages("size(block(\"Grand\"), 2)\nwrite(blocks(\"screen\"), \"a\")", host));
		assertEquals("true|false", output("echo(write(group(\"Mur\"), \"a\"))\necho(write(group(\"Vide\"), \"a\"))", host));
		assertEquals(ScriptError.NOT_A_SCREEN, runError("write(group(\"Lampes\"), \"a\")", host).key(), "aucun écran dans la liste");
	}

	@Test
	void returnsFalseWhenALineIsLost() {
		FakeHost host = host();
		String nine = "var ok = 0\nfor i = 1, 9 do if write(block(\"E\"), i) then ok = ok + 1 end end\necho(ok)";
		assertEquals("8", output(nine, host), "huit rangées sur un 1×1");
		assertEquals(8, pages(nine, host).getFirst().page().lines().size());
		assertEquals("true true true false false true", output("""
			var e = block("E")
			size(e, 3)
			var a = write(e, 1)
			var b = bar(e, 1)
			var c = size(e, 1) and write(e, 3)
			size(e, 2)
			var d = write(e, 4)
			var f = bar(e, 0)
			size(e, 1)
			echo(a, b, c, d, f, write(e, 5))
			""", host), "3 + 3 + 1 rangées : une de taille 2 ne tient plus, une de taille 1 si");
		// Un écran au moins a tout pris : vrai.
		assertEquals("true", output("echo(write(blocks(\"screen\"), \"1\\n2\\n3\\n4\\n5\\n6\\n7\\n8\\n9\"))", host));
		assertEquals("false", output("echo(write(block(\"E\"), \"1\\n2\\n3\\n4\\n5\\n6\\n7\\n8\\n9\"))", host));
		assertEquals("false", output("echo(write(block(\"Grand\"), \"" + "\\n".repeat(120) + "\"))", host));
		assertEquals(18, pages("write(block(\"Grand\"), \"" + "\\n".repeat(120) + "\")", host).getFirst().page().lines().size());
		// 2 048 octets : huit lignes de 64 caractères de quatre octets.
		String wide = "var ok = 0\nfor i = 1, 18 do if write(block(\"Grand\"), \"" + "🚀".repeat(64) + "\") then ok = ok + 1 end end\necho(ok)";
		assertEquals("8", output(wide, host));
	}

	/** Écran retiré depuis le lancement qui l'a gardé en variable persistante : faux, sans erreur ni page. */
	@Test
	void missingScreenIsNotAnError() {
		FakeHost host = host();
		RunResult gone = run("persist var e = nil\necho(write(e, \"a\"), bar(e, 1), color(e, \"red\"), size(e, 2), clear(e))", host, "",
			Map.of("e", new ScriptValue.Ref(99, "Parti")));
		assertTrue(gone.ok(), () -> gone.error().getMessage());
		assertEquals(List.of("false false false false false"), gone.output());
		assertEquals(List.of(), gone.screens());
	}

	@Test
	void errorsAreExplicit() {
		FakeHost host = host();
		for (String call : List.of("write(e, 1)", "bar(e, 1)", "color(e, \"red\")", "size(e, 2)", "clear(e)")) {
			String function = call.substring(0, call.indexOf('('));
			ScriptError missing = runError("var e = block(\"Absent\")\n" + call, host);
			assertEquals(ScriptError.SCREEN_MISSING, missing.key(), call);
			assertEquals(List.of(function), missing.args());
			assertEquals(ScriptError.Kind.RUNTIME, missing.kind());
			assertEquals(2, missing.line());
			ScriptError lamp = runError("var e = block(\"Lampe\")\n" + call, host);
			assertEquals(ScriptError.NOT_A_SCREEN, lamp.key(), call);
			assertEquals(List.of("Lampe"), lamp.args());
			assertEquals(ScriptError.BAD_ARGUMENT, runError("var e = \"E\"\n" + call, host).key(), call + " sur un texte");
		}
		ScriptError color = runError("color(block(\"E\"), \"rose\")", host);
		assertEquals(ScriptError.UNKNOWN_COLOR, color.key());
		assertEquals(List.of("rose", "white, gray, red, orange, yellow, green, cyan, blue"), color.args());
		for (String size : List.of("0", "4", "-1")) {
			ScriptError bad = runError("size(block(\"E\"), " + size + ")", host);
			assertEquals(ScriptError.BAD_ARGUMENT, bad.key());
			assertEquals(List.of("size", "2", "1..3", "number"), bad.args());
		}
		assertEquals(List.of("size", "2", "integer", "number"), runError("size(block(\"E\"), 1.5)", host).args());
		assertEquals(List.of("bar", "2", "number", "nil"), runError("bar(block(\"E\"), get(block(\"E\"), \"charge\"))", host).args());
		assertEquals(ScriptError.BAD_ARGUMENT, runError("color(block(\"E\"), 3)", host).key());
		assertCompileError("write(me())", ScriptError.ARITY, 1, 1);
		assertCompileError("write(me(), 1, 2, 3, 4, 5, 6, 7, 8, 9)", ScriptError.ARITY, 1, 1);
	}

	@Test
	void aFailedRunShowsNothing() {
		RunResult failed = run("write(block(\"E\"), \"a\")\nact(me(), \"on\")\nvar x = 1 / 0", host());
		assertEquals(ScriptError.DIVISION_BY_ZERO, failed.error().key());
		assertEquals(List.of(), failed.screens());
		assertEquals(List.of(), failed.actions());
		RunResult quota = run("write(block(\"E\"), \"a\")\nwhile true do end", host());
		assertEquals(ScriptError.TOO_MANY_STEPS, quota.error().key());
		assertEquals(List.of(), quota.screens());
	}

	@Test
	void thirtyTwoScreensPerRun() {
		FakeHost host = new FakeHost();
		for (int i = 0; i < 32; i++) {
			host.add(100 + i, "", "screen_1x1").screen(8);
		}
		assertEquals(32, pages("write(blocks(\"screen\"), 1)\nwrite(blocks(\"screen\"), 2)", host).size(), "les mêmes écrans ne comptent qu'une fois");
		host.add(200, "De trop", "screen_1x1").screen(8);
		for (String source : List.of("write(blocks(\"screen\"), 1)", "for e in blocks(\"screen\") do clear(e) end")) {
			RunResult result = run(source, host);
			assertEquals(ScriptError.TOO_MANY_SCREENS, result.error().key(), source);
			assertEquals(ScriptError.Kind.QUOTA, result.error().kind());
			assertEquals(List.of("32"), result.error().args());
			assertEquals(List.of(), result.screens(), "33 écrans : aucune page");
		}
	}

	/** Coût d'un appel : 5, plus 5 par bloc visé, plus 1 par 32 caractères ; l'hôte n'est interrogé qu'une fois par écran. */
	@Test
	void costsAreCharged() {
		FakeHost host = host();
		String setup = "var e = block(\"E\")\nvar g = group(\"Mur\")\nvar s = \"" + "x".repeat(64) + "\"\n";
		int base = run(setup, host).steps();
		// Instruction (1), appel (5), deux arguments (2), un bloc visé (5).
		assertEquals(base + 13, run(setup + "write(e, 1)", host).steps());
		assertEquals(base + 13, run(setup + "bar(e, 1)", host).steps());
		assertEquals(base + 13, run(setup + "size(e, 1)", host).steps());
		assertEquals(base + 13, run(setup + "color(e, \"red\")", host).steps());
		assertEquals(base + 12, run(setup + "clear(e)", host).steps());
		assertEquals(base + 13 + 2, run(setup + "write(e, s)", host).steps(), "64 caractères");
		assertEquals(base + 13 + 10, run(setup + "write(g, 1)", host).steps(), "trois blocs, dont une lampe");
		assertTrue(run(setup + "write(e, s)", host).memory() >= run(setup, host).memory() + 9, "texte compté en mémoire");
		RunResult loop = run(setup + "while true do write(e, s) end", host);
		assertEquals(ScriptError.TOO_MANY_STEPS, loop.error().key());
		RunResult memory = Interpreter.run(Scripts.compile(setup + "while true do write(e, s) end"), host, ScriptLimits.DEFAULT.withSteps(1_000_000),
			"", Map.of());
		assertEquals(ScriptError.OUT_OF_MEMORY, memory.error().key());
		host.screenLookups = 0;
		run(setup + "for i = 1, 50 do write(e, i) end", host);
		assertEquals(1, host.screenLookups);
	}
}
