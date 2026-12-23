package com.spacecraft.script;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Le guide du joueur (README, section du bloc programmable) : chacun de ses blocs de code compile et s'exécute sans erreur
 * interne contre un faux hôte ; les exemples branchés sur les autres lots (rotor vers un angle, soudeuses et projection, salve
 * des armes) rendent les actions et la sortie attendues. Les exemples complets sont aussi joués en jeu par
 * {@code ProgramGameTests#readmeExamplesWork}, {@code #programOrientsRotor}, {@code #programWatchesProjectorAndWelders},
 * {@code WeaponGameTests#programFiresSalvo} et {@code #weaponActionsRefusedWhenDisabled}.
 */
class ScriptReadmeTest {
	private static Path projectRoot() {
		Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath();
		while (dir != null && !Files.exists(dir.resolve("settings.gradle"))) {
			dir = dir.getParent();
		}
		if (dir == null) {
			throw new IllegalStateException("racine du projet introuvable");
		}
		return dir;
	}

	/** Blocs de code de la section du guide, dans l'ordre. */
	private static List<String> guideBlocks() throws IOException {
		// Fins de ligne normalisées : la copie de travail peut être en CRLF (Windows).
		String readme = Files.readString(projectRoot().resolve("README.md"), StandardCharsets.UTF_8).replace("\r\n", "\n");
		int start = readme.indexOf("### Programmer : le bloc programmable");
		assertTrue(start >= 0, "section du guide introuvable");
		int end = readme.indexOf("\n### ", start + 10);
		String section = readme.substring(start, end < 0 ? readme.length() : end);
		List<String> blocks = new ArrayList<>();
		int at = 0;
		while (true) {
			int open = section.indexOf("```\n", at);
			if (open < 0) {
				break;
			}
			int close = section.indexOf("\n```", open + 4);
			blocks.add(section.substring(open + 4, close));
			at = close + 4;
		}
		return blocks;
	}

	/** Bloc de code du guide dont la première ligne commence par {@code firstLine}. */
	private static CompiledScript guideExample(String firstLine) throws IOException {
		for (String block : guideBlocks()) {
			if (block.startsWith(firstLine)) {
				return ScriptCompiler.compile(block, ScriptLimits.DEFAULT);
			}
		}
		throw new AssertionError("exemple du guide introuvable : " + firstLine);
	}

	private static RunResult run(CompiledScript script, FakeHost host, String argument) {
		RunResult result = Interpreter.run(script, host, ScriptLimits.DEFAULT, argument, Map.of());
		assertTrue(result.ok(), "erreur : " + result.error());
		return result;
	}

	@Test
	void guideCodeBlocksCompile() throws IOException {
		List<String> blocks = guideBlocks();
		assertTrue(blocks.size() >= 7, "blocs de code du guide : " + blocks.size());
		FakeHost host = new FakeHost();
		host.add(10, "Cargo", "small_cargo_container").property("fill", 0.5).group("Batteries");
		for (String block : blocks) {
			CompiledScript script;
			try {
				script = ScriptCompiler.compile(block, ScriptLimits.DEFAULT);
			} catch (ScriptError e) {
				fail("le guide contient un programme invalide (" + e.getMessage() + ") :\n" + block);
				return;
			}
			RunResult result = Interpreter.run(script, host, ScriptLimits.DEFAULT, "ouvrir", Map.of());
			assertTrue(result.error() == null || result.error().kind() != ScriptError.Kind.INTERNAL, "erreur interne :\n" + block);
		}
	}

	/**
	 * « Rotor vers un angle » (branchement avec le lot 1) : la propriété {@code value} et l'action {@code set_target} sont en
	 * degrés ; cible bornée à ±360° (limite d'un rotor) ; atteinte à moins d'un demi-degré : aucune action ; argument qui n'est
	 * pas un nombre : message, aucune action.
	 */
	@Test
	void rotorExampleTargetsAngleInDegrees() throws IOException {
		CompiledScript script = guideExample("# Oriente le rotor");
		FakeHost host = new FakeHost();
		FakeHost.Block rotor = host.add(20, "Tourelle", "rotor").property("value", 10.0).action("set_target", "number");
		ScriptAction.Block target = new ScriptAction.Block(20, "Tourelle");

		RunResult moving = run(script, host, "45");
		assertEquals(List.of(new ScriptAction(target, "set_target", new ScriptValue.Num(45.0))), moving.actions());
		assertEquals(List.of("Rotor à 10°, vers 45°"), moving.output());

		RunResult clamped = run(script, host, "720");
		assertEquals(List.of(new ScriptAction(target, "set_target", new ScriptValue.Num(360.0))), clamped.actions());

		rotor.property("value", 44.7);
		RunResult reached = run(script, host, "45");
		assertEquals(List.of(), reached.actions());
		assertEquals(List.of("Atteint : 45°"), reached.output());

		RunResult notNumber = run(script, host, "droite");
		assertEquals(List.of(), notNumber.actions());
		assertEquals(List.of("Argument attendu : un angle en degrés"), notNumber.output());
	}

	/**
	 * « Soudeuses et projection » (branchement avec les lots 3 et 5) : propriétés {@code complete}, {@code remaining},
	 * {@code conflicts} du projecteur et {@code blocked} des soudeuses ; projection achevée : {@code use_off} sur le groupe.
	 */
	@Test
	void projectorExampleStopsWeldersWhenComplete() throws IOException {
		CompiledScript script = guideExample("# Coupe les soudeuses");
		FakeHost host = new FakeHost();
		FakeHost.Block projector = host.add(30, "Projecteur", "projector").property("remaining", 12.0).property("conflicts", 1.0)
			.flag("complete", false);
		host.add(31, "", "ship_welder").flag("active", true).flag("blocked", true).group("Soudeuses")
			.action("use_on", "none").action("use_off", "none");
		host.add(32, "", "ship_welder").flag("active", true).flag("blocked", false).group("Soudeuses")
			.action("use_on", "none").action("use_off", "none");
		ScriptAction.Group welders = new ScriptAction.Group("Soudeuses");

		RunResult working = run(script, host, "");
		assertEquals(List.of(new ScriptAction(welders, "use_on", ScriptValue.NIL)), working.actions());
		assertEquals(List.of("Blocs restants : 12 ; mauvais blocs : 1 ; soudeuses bloquées : 1"), working.output());

		projector.property("remaining", 0.0).property("conflicts", 0.0).flag("complete", true);
		RunResult done = run(script, host, "");
		assertEquals(List.of(new ScriptAction(welders, "use_off", ScriptValue.NIL)), done.actions());
		assertEquals(List.of("Projection achevée"), done.output());
	}

	/**
	 * « Garder un stock » : ce qui manque, commandes en cours déduites, est partagé entre les assembleurs ; stock atteint : aucune
	 * commande. « Régler un trieur » : filtre vidé puis rempli, dans l'ordre.
	 */
	@Test
	void stockAndSorterExamples() throws IOException {
		CompiledScript script = guideExample("# Garde 200 plaques");
		FakeHost host = new FakeHost();
		FakeHost.Block cargo = host.add(40, "", "cargo_container").item("steel_plate", 150);
		FakeHost.Block first = host.add(41, "A", "assembler").item("steel_plate", 4).action("craft", "text");
		host.add(42, "B", "assembler").action("craft", "text");
		first.queue.put("steel_plate", 5);
		RunResult order = run(script, host, "");
		assertEquals(List.of("Commandé : 41"), order.output());
		assertEquals(List.of(
			new ScriptAction(new ScriptAction.Block(41, "A"), "craft", new ScriptValue.Str("steel_plate 21")),
			new ScriptAction(new ScriptAction.Block(42, "B"), "craft", new ScriptValue.Str("steel_plate 20"))), order.actions());
		cargo.item("steel_plate", 250);
		RunResult enough = run(script, host, "");
		assertEquals(List.of(), enough.actions());
		assertEquals(List.of("En stock : 254 ; en cours : 5"), enough.output());

		host.add(50, "Tri lingots", "conveyor_sorter").action("filter_clear", "none").action("filter_add", "text").action("requests_on", "none");
		RunResult sorted = run(guideExample("# Règle le trieur"), host, "");
		assertEquals(List.of("filter_clear", "filter_add", "filter_add", "filter_add", "filter_add", "requests_on"),
			sorted.actions().stream().map(ScriptAction::action).toList());
		assertEquals(new ScriptValue.Str("iron_ingot"), sorted.actions().get(1).arg());
	}

	/**
	 * « Salve » (branchement avec le lot 4) : coups chargés lus par {@code ammo} (un bloc sans cette propriété compte 0), un seul
	 * {@code shoot_once} pour le groupe ; armes désactivées sur le serveur : {@code act} rend faux, aucune action, message ; plus
	 * de munitions : aucune action.
	 */
	@Test
	void weaponsExampleFiresOrReportsDisabled() throws IOException {
		CompiledScript script = guideExample("# Salve");
		FakeHost host = new FakeHost();
		FakeHost.Block first = host.add(40, "", "gatling_gun").property("ammo", 150.0).group("Canons")
			.action("shoot_once", "none").action("shoot_on", "none").action("shoot_off", "none");
		FakeHost.Block second = host.add(41, "", "gatling_gun").property("ammo", 50.0).group("Canons")
			.action("shoot_once", "none").action("shoot_on", "none").action("shoot_off", "none");
		host.add(42, "Lampe", "interior_light").group("Canons");
		ScriptAction.Group canons = new ScriptAction.Group("Canons");

		RunResult fired = run(script, host, "");
		assertEquals(List.of(new ScriptAction(canons, "shoot_once", ScriptValue.NIL)), fired.actions());
		assertEquals(List.of("Feu ! 200 coups chargés"), fired.output());

		first.refuse("shoot_once", true);
		second.refuse("shoot_once", true);
		RunResult disabled = run(script, host, "");
		assertEquals(List.of(), disabled.actions());
		assertEquals(List.of("Armes désactivées sur ce serveur"), disabled.output());

		first.refuse("shoot_once", false).property("ammo", 0.0);
		second.refuse("shoot_once", false).property("ammo", 0.0);
		RunResult empty = run(script, host, "");
		assertEquals(List.of(), empty.actions());
		assertEquals(List.of("Plus de munitions"), empty.output());

		RunResult none = run(script, new FakeHost(), "");
		assertEquals(List.of("Aucune arme dans le groupe Canons"), none.output());
	}
}
