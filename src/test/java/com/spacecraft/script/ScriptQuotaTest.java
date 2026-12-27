package com.spacecraft.script;

import static com.spacecraft.script.Scripts.compile;
import static com.spacecraft.script.Scripts.compileError;
import static com.spacecraft.script.Scripts.run;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Quotas et programmes malveillants (L6.2) : boucle infinie arrêtée au quota d'instructions, actions plafonnées, chaînes
 * et allocations bornées, imbrication refusée à l'analyse, coût d'un programme type.
 */
class ScriptQuotaTest {
	private static void assertQuota(RunResult result, String key) {
		assertTrue(!result.ok(), "devait être arrêté");
		assertEquals(ScriptError.Kind.QUOTA, result.error().kind(), result.error().getMessage());
		assertEquals(key, result.error().key());
		assertTrue(result.actions().isEmpty(), "aucune action après un quota dépassé");
	}

	/** {@code count} et {@code get} coûtent autant qu'avant jusqu'à 54 emplacements, puis une fois de plus par tranche de 54 entamée. */
	@Test
	void largeInventoriesArePaidByTheSlice() {
		for (String[] line : new String[][] {{"count(c, \"minecraft:iron_ingot\")", "30"}, {"get(c, \"fill\")", "20"}}) {
			int cost = Integer.parseInt(line[1]);
			int small = steps(line[0], 27);
			assertEquals(small, steps(line[0], 54), line[0] + " : 54 emplacements");
			assertEquals(small + cost, steps(line[0], 55), line[0] + " : 55 emplacements");
			assertEquals(small + 13 * cost, steps(line[0], 729), line[0] + " : 729 emplacements");
		}
		assertEquals(steps("get(c, \"charge\")", 27), steps("get(c, \"charge\")", 729), "propriété qui ne lit pas l'inventaire");
		// Le surplus compte dans le quota du lancement : une boucle sur un grand conteneur s'arrête plus tôt.
		FakeHost host = new FakeHost();
		host.add(10, "C", "large_cargo_container").slots = 729;
		assertQuota(run("var c = block(\"C\")\nfor i = 1, 30 do echo(count(c, \"dirt\")) end", host), ScriptError.TOO_MANY_STEPS);
	}

	private static int steps(String call, int slots) {
		FakeHost host = new FakeHost();
		host.add(10, "C", "cargo_container").property("fill", 0.5).property("charge", 0.5).slots = slots;
		RunResult result = run("var c = block(\"C\")\nvar n = " + call, host);
		assertTrue(result.ok(), "arrêté : " + result.error());
		return result.steps();
	}

	@Test
	void infiniteLoopStopsAtTheStepQuota() {
		RunResult result = run("while true do end");
		assertQuota(result, ScriptError.TOO_MANY_STEPS);
		assertEquals(ScriptLimits.DEFAULT.stepsPerRun() + 1, result.steps(), "arrêt à la première instruction de trop");
		assertEquals(1, result.error().line());
		assertEquals(List.of("10000"), result.error().args());
		assertQuota(run("for i = 1, 1e12 do end"), ScriptError.TOO_MANY_STEPS);
		assertQuota(run("var x = 0\nwhile x >= 0 do x = x + 1 end"), ScriptError.TOO_MANY_STEPS);
		RunResult partial = run("act(me(), \"on\")\necho(\"avant\")\nwhile true do end");
		assertQuota(partial, ScriptError.TOO_MANY_STEPS);
		assertEquals(List.of("avant"), partial.output(), "la sortie d'avant l'erreur reste visible");
		RunResult small = Interpreter.run(compile("for i = 1, 100 do end"), new FakeHost(), ScriptLimits.DEFAULT.withSteps(50), "", Map.of());
		assertQuota(small, ScriptError.TOO_MANY_STEPS);
	}

	@Test
	void actionsAreCapped() {
		RunResult result = run("for i = 1, 100 do act(me(), \"on\") end");
		assertQuota(result, ScriptError.TOO_MANY_ACTIONS);
		RunResult exact = run("for i = 1, 64 do act(me(), \"on\") end");
		assertTrue(exact.ok());
		assertEquals(64, exact.actions().size());
	}

	@Test
	void hugeStringsAreRefused() {
		RunResult doubling = run("var s = \"x\"\nwhile true do s = s .. s end");
		assertTrue(!doubling.ok());
		assertEquals(ScriptError.STRING_TOO_LONG, doubling.error().key(), "1 Mo jamais atteint : 256 caractères au plus");
		RunResult growing = run("var s = \"\"\nfor i = 1, 1000000 do s = s .. \"x\" end");
		assertEquals(ScriptError.STRING_TOO_LONG, growing.error().key());
		assertTrue(growing.memory() <= ScriptLimits.DEFAULT.memoryPerRun());
		RunResult echoes = run("var s = \"" + "x".repeat(250) + "\"\nwhile true do echo(s, s, s, s, s, s, s, s) end");
		assertQuota(echoes, ScriptError.TOO_MANY_STEPS);
		assertEquals(20, echoes.output().size(), "sortie bornée");
		RunResult splits = run("var s = \"" + ",".repeat(250) + "\"\nvar n = 0\nwhile true do n = n + len(split(s, \",\")) end");
		assertTrue(!splits.ok() && splits.error().kind() == ScriptError.Kind.QUOTA, splits.error().getMessage());
		assertTrue(splits.memory() <= ScriptLimits.DEFAULT.memoryPerRun() + 300);
	}

	@Test
	void allocationsAreBounded() {
		FakeHost host = new FakeHost();
		for (int i = 0; i < 1500; i++) {
			host.add(100 + i, "", "battery").group("G");
		}
		RunResult lists = Interpreter.run(compile("var l = nil\nwhile true do l = group(\"G\") end"), host,
			ScriptLimits.DEFAULT.withSteps(1_000_000), "", Map.of());
		assertQuota(lists, ScriptError.OUT_OF_MEMORY);
		assertTrue(lists.memory() <= ScriptLimits.DEFAULT.memoryPerRun() + ScriptLimits.DEFAULT.maxList() + 1);
		RunResult one = Interpreter.run(compile("echo(len(group(\"G\")))"), host, ScriptLimits.DEFAULT, "", Map.of());
		assertEquals(List.of("1024"), one.output(), "liste tronquée à 1 024 éléments");
	}

	/**
	 * Revue finale (I1) : une soumission refusée (cible absente) compte dans le quota d'actions comme une action acceptée ;
	 * vérifier une action sur un groupe coûte une instruction par membre visité ; {@code find} coûte selon les longueurs.
	 */
	@Test
	void refusedSubmissionsAndGroupChecksAreCharged() {
		FakeHost host = new FakeHost();
		RunResult refused = Interpreter.run(compile("for i = 1, 100 do act(group(\"vide\"), \"on\") end"), host, ScriptLimits.DEFAULT, "", Map.of());
		assertQuota(refused, ScriptError.TOO_MANY_ACTIONS);
		RunResult exact = Interpreter.run(compile("for i = 1, 64 do act(group(\"vide\"), \"on\") end"), host, ScriptLimits.DEFAULT, "", Map.of());
		assertTrue(exact.ok(), "64 soumissions refusées : permis");
		assertTrue(exact.actions().isEmpty());

		FakeHost big = new FakeHost();
		for (int i = 0; i < 500; i++) {
			big.add(1000 + i, "", "battery").group("G");
		}
		RunResult listed = Interpreter.run(compile("var g = group(\"G\")"), big, ScriptLimits.DEFAULT, "", Map.of());
		// Action qu'aucun membre ne déclare : tous sont visités avant l'erreur.
		RunResult checked = Interpreter.run(compile("var g = group(\"G\")\nact(g, \"explode\")"), big, ScriptLimits.DEFAULT, "", Map.of());
		assertEquals(ScriptError.UNKNOWN_ACTION, checked.error().key());
		assertTrue(checked.steps() - listed.steps() >= 500, "vérification du groupe facturée par membre visité : "
			+ (checked.steps() - listed.steps()));

		String text = "\"" + "a".repeat(255) + "\"";
		RunResult oneFind = run("var t = " + text + "\nvar x = find(t, \"" + "a".repeat(200) + "b\")");
		assertTrue(oneFind.ok() && oneFind.steps() >= 200, "find facturé selon les longueurs : " + oneFind.steps());
	}

	@Test
	void maliciousSourcesFailCleanly() {
		assertEquals(ScriptError.TOO_DEEP, compileError("var x = " + "-(".repeat(3000)).key());
		assertEquals(ScriptError.TOO_DEEP, compileError("while true do ".repeat(500)).key());
		assertEquals(ScriptError.SOURCE_TOO_LONG, compileError("x".repeat(1_000_000)).key());
		assertEquals(ScriptError.UNEXPECTED_CHAR, compileError("echo(\"ok\") 🚀").key());
		assertEquals(ScriptError.Kind.COMPILE, compileError("\"").kind());
		assertEquals(ScriptError.Kind.COMPILE, compileError("echo(" + "1,".repeat(3000) + "1)").kind());
		RunResult nested = run("var a = 0\n" + "if true then ".repeat(30) + "while true do a = a + 1 end" + " end".repeat(30));
		assertQuota(nested, ScriptError.TOO_MANY_STEPS);
	}

	/** Programme type d'environ 2 000 instructions : cible 0,05 ms (marge ×3 assertée), mesure au journal. */
	@Test
	void typicalProgramCost() {
		FakeHost host = new FakeHost();
		for (int i = 0; i < 20; i++) {
			host.add(100 + i, "B" + i, "battery").property("charge", i / 20.0).group("Batteries");
		}
		CompiledScript script = compile("""
			var total = 0
			var low = 0
			for b in group("Batteries") do
			  var c = get(b, "charge")
			  total = total + c
			  if c < 0.3 then low = low + 1 end
			end
			var i = 0
			while i < 100 do
			  i = i + 1
			  total = total + i % 7 * 0.01
			end
			if low > 3 then act(group("Batteries"), "on") end
			echo("moyenne", round(total / 20, 2))
			""");
		RunResult probe = Interpreter.run(script, host, ScriptLimits.DEFAULT, "", Map.of());
		assertTrue(probe.ok(), () -> probe.error().getMessage());
		assertTrue(probe.steps() > 1500 && probe.steps() < 3000, "programme type : " + probe.steps() + " instructions");
		for (int i = 0; i < 3000; i++) {
			Interpreter.run(script, host, ScriptLimits.DEFAULT, "", Map.of());
		}
		long[] times = new long[301];
		for (int i = 0; i < times.length; i++) {
			long start = System.nanoTime();
			Interpreter.run(script, host, ScriptLimits.DEFAULT, "", Map.of());
			times[i] = System.nanoTime() - start;
		}
		Arrays.sort(times);
		double medianMs = times[times.length / 2] / 1.0e6;
		System.out.printf("[ScriptQuotaTest] programme type de %d instructions : %.4f ms (médiane, cible 0,05 ms)%n", probe.steps(), medianMs);
		assertTrue(medianMs <= 0.15, "programme type trop lent : " + medianMs + " ms (cible 0,05 ms, marge ×3)");
	}
}
