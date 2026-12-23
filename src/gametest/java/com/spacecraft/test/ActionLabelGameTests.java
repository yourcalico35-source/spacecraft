package com.spacecraft.test;

import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.logic.ActionDef;
import com.spacecraft.logic.BlockActions;
import com.spacecraft.logic.EquipService;
import com.spacecraft.logic.GridActions;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.locale.Language;
import net.minecraft.world.level.block.entity.BlockEntityType;

/**
 * Libellés des actions (2026-10-22) : toute action enregistrée — commune ou propre à un type de block entity, de grille, et
 * « équiper » des barres d'outils — a une traduction française et anglaise, sous sa clé de libellé comme sous la clé de repli
 * {@code action.spacecraft.<id>} qu'affichent la barre d'outils et le terminal pour un groupe ou une cible absente. Les actions
 * du mod de test ({@link LogicGameTests#TEST_ACTIONS}) sont traduites par lui, toutes les autres par le mod. Et descriptions des
 * blocs de la palette ({@link #everyPaletteBlockIsDescribed}).
 */
public class ActionLabelGameTests {
	private static final String[] LANGUAGES = {"fr_fr", "en_us"};
	/** Longueur maximale d'une description de la palette (une phrase courte, trois lignes d'infobulle au plus). */
	private static final int MAX_DESCRIPTION = 100;

	/** Traductions d'un espace de noms dans une langue (aucune si le fichier manque). */
	private static Map<String, String> translations(String namespace, String language) {
		Map<String, String> result = new HashMap<>();
		try (InputStream stream = ActionLabelGameTests.class.getResourceAsStream("/assets/" + namespace + "/lang/" + language + ".json")) {
			if (stream != null) {
				Language.loadFromJson(stream, result::put);
			}
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
		return result;
	}

	@GameTest
	public void everyActionIsTranslated(GameTestHelper helper) {
		// Clé de libellé → identifiant de l'action qui l'affiche.
		Map<String, String> keys = new LinkedHashMap<>();
		List<ActionDef> defs = new ArrayList<>(GridActions.all());
		for (BlockEntityType<?> type : BuiltInRegistries.BLOCK_ENTITY_TYPE) {
			defs.addAll(BlockActions.of(type));
		}
		for (ActionDef def : defs) {
			keys.put(def.labelKey(), def.id());
			keys.put("action.spacecraft." + def.id(), def.id());
		}
		keys.put(EquipService.EQUIP_LABEL, EquipService.EQUIP);
		helper.assertTrue(keys.containsKey("action.spacecraft.onoff") && keys.containsKey("action.spacecraft.dampeners_toggle")
			&& keys.containsKey("action.spacecraft.shoot_once"), "actions communes, de grille et propres enregistrées");
		Set<String> missing = new TreeSet<>();
		for (String language : LANGUAGES) {
			Map<String, String> mod = translations("spacecraft", language);
			Map<String, String> test = translations("spacecraft-test", language);
			keys.forEach((key, id) -> {
				String text = (LogicGameTests.TEST_ACTIONS.contains(id) ? test : mod).get(key);
				if (text == null || text.isBlank()) {
					missing.add(language + " " + key);
				}
			});
		}
		helper.assertTrue(missing.isEmpty(), "libellés d'actions sans traduction : " + missing);
		helper.succeed();
	}

	/**
	 * Descriptions de la palette (infobulle de l'outil de construction) : tout bloc de {@link ConstructionDefinitions#declared()},
	 * variantes comprises, a sa phrase en français et en anglais sous {@link ConstructionDefinitions#descriptionKey}, d'au plus
	 * {@value #MAX_DESCRIPTION} caractères, sans « ; » ni « : » (une ligne coupée ne commence jamais par un signe de ponctuation),
	 * et le français n'est pas l'anglais recopié ; aucune clé {@code block.spacecraft.*.desc} sans bloc de la palette (orpheline).
	 * Un bloc ajouté plus tard à la palette sans description fait échouer ce test.
	 */
	@GameTest
	public void everyPaletteBlockIsDescribed(GameTestHelper helper) {
		List<ConstructionDefinitions.Entry> declared = ConstructionDefinitions.declared();
		helper.assertTrue(declared.size() >= 80, "palette chargée : " + declared.size() + " blocs");
		Set<String> expected = new HashSet<>();
		for (ConstructionDefinitions.Entry entry : declared) {
			expected.add(ConstructionDefinitions.descriptionKey(entry.block()));
		}
		Set<String> problems = new TreeSet<>();
		Map<String, Map<String, String>> byLanguage = new HashMap<>();
		for (String language : LANGUAGES) {
			Map<String, String> mod = translations("spacecraft", language);
			byLanguage.put(language, mod);
			for (String key : expected) {
				String text = mod.get(key);
				if (text == null || text.isBlank()) {
					problems.add(language + " manquante " + key);
					continue;
				}
				if (text.length() > MAX_DESCRIPTION) {
					problems.add(language + " trop longue (" + text.length() + " > " + MAX_DESCRIPTION + ") " + key);
				}
				if (text.contains(";") || text.contains(":")) {
					problems.add(language + " ponctuation « ; » ou « : » " + key);
				}
			}
			for (String key : mod.keySet()) {
				if (key.startsWith("block.spacecraft.") && key.endsWith(".desc") && !expected.contains(key)) {
					problems.add(language + " orpheline " + key);
				}
			}
		}
		for (String key : expected) {
			String fr = byLanguage.get("fr_fr").get(key);
			if (fr != null && !fr.isBlank() && fr.equals(byLanguage.get("en_us").get(key))) {
				problems.add("fr_fr identique à en_us " + key);
			}
		}
		helper.assertTrue(problems.isEmpty(), "descriptions de la palette : " + problems);
		helper.succeed();
	}
}
