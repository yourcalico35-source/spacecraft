package com.spacecraft.client.datagen;

import com.spacecraft.survival.look.SuitSlot;
import java.util.List;
import java.util.function.BinaryOperator;
import net.fabricmc.fabric.api.datagen.v1.provider.FabricLanguageProvider;

/**
 * Textes de la personnalisation de la tenue à la salle médicale (docs/SUIT_LOOK_DESIGN.md) : écran, rubriques et noms des modèles, dans
 * l'ordre de {@link SuitSlot}. Clés {@code gui.spacecraft.look.*}, anglais puis français.
 */
final class SuitLookTexts {
	private static final String KEY = "gui.spacecraft.look.";
	/** Séries présentes partout, dans l'ordre des modèles de torse, bras, jambe et botte. */
	private static final List<String> SERIES_EN = List.of("Pioneer", "Assault", "Explorer", "Titan", "Voyager", "Lunar", "Engineer", "Sentinel",
		"Cyber", "Colossus", "Nomad", "Specter");
	private static final List<String> SERIES_FR = List.of("Pionnier", "Assaut", "Explorateur", "Titan", "Voyageur", "Lunaire", "Ingénieur",
		"Sentinelle", "Cyber", "Colosse", "Nomade", "Spectre");
	/** Le casque a deux modèles de plus après les quatre premières séries, et un dernier hors série. */
	private static final List<String> HELMETS_EN = List.of("Pioneer", "Assault", "Explorer", "Titan", "Pilot", "Miner", "Voyager", "Lunar",
		"Engineer", "Sentinel", "Cyber", "Colossus", "Nomad", "Specter", "Folding helmet");
	private static final List<String> HELMETS_FR = List.of("Pionnier", "Assaut", "Explorateur", "Titan", "Pilote", "Mineur", "Voyageur", "Lunaire",
		"Ingénieur", "Sentinelle", "Cyber", "Colosse", "Nomade", "Spectre", "Casque repliable");
	private static final List<String> BACKPACKS_EN = List.of("Life support", "Oxygen tanks", "Thruster", "Twin jets", "Voyager pack",
		"Lunar life support", "Engineer pack", "Sentinel jets", "Cyber spine", "Boiler", "Hiking pack", "Cape");
	private static final List<String> BACKPACKS_FR = List.of("Module de survie", "Bouteilles d'oxygène", "Propulseur", "Réacteurs jumeaux",
		"Sac du Voyageur", "Survie lunaire", "Sac d'ingénieur", "Réacteurs Sentinelle", "Colonne Cyber", "Chaudière", "Sac de marche", "Cape");
	private static final List<String> ACCESSORIES_EN = List.of("Antenna", "Chest lamps", "Pouches", "Beacon", "Camera", "Tablet", "Bandolier",
		"Thigh tool", "Twin antennas", "Scarf", "Air hoses", "Thigh pouch", "Patch", "Helmet lamps");
	private static final List<String> ACCESSORIES_FR = List.of("Antenne", "Lampes de poitrine", "Sacoches", "Gyrophare", "Caméra", "Tablette",
		"Bandoulière", "Outil de cuisse", "Double antenne", "Écharpe", "Tuyaux d'air", "Sacoche de cuisse", "Écusson", "Lampes de casque");

	private SuitLookTexts() {
	}

	/** Écrit tous les textes ; {@code pick(en, fr)} garde la langue du fournisseur. */
	static void generate(FabricLanguageProvider.TranslationBuilder builder, BinaryOperator<String> pick) {
		Writer out = (key, en, fr) -> builder.add(KEY + key, pick.apply(en, fr));
		out.text("title", "Suit look", "Tenue");
		out.text("customize", "Customize your suit", "Personnaliser la tenue");
		out.text("back", "Back", "Retour");
		out.text("back.tip", "Back to the medical room (Esc)", "Revient à la salle médicale (Échap)");
		out.text("refused", "The station refused this change", "La station a refusé ce changement");
		out.text("none", "None", "Aucun");
		out.text("different", "Mixed", "Différents");
		out.text("enabled", "Shown: yes", "Visible : oui");
		out.text("disabled", "Shown: no", "Visible : non");
		out.text("enabled.tip", "Shows or hides the suit on your character. Your armor always keeps its effects.",
			"Montre ou cache la tenue sur votre personnage. Votre armure garde toujours ses effets.");
		out.text("undo", "Undo", "Annuler");
		out.text("undo.tip", "Goes back one step (Ctrl+Z)", "Revient à l'étape d'avant (Ctrl+Z)");
		out.text("preview.visor", "Visor open", "Visière ouverte");
		out.text("preview.visor.tip", "Only in this preview. In game the visor follows your helmet.",
			"Seulement dans cet aperçu. En jeu, la visière suit votre casque.");
		out.text("page.models", "Models", "Modèles");
		out.text("page.colors", "Colors", "Couleurs");
		out.text("color.main", "Base", "Base");
		out.text("color.detail", "Details", "Détails");
		out.text("color.palette", "Palette", "Palette");
		out.text("color.everywhere", "Paint everything like this", "Peindre tout pareil");
		out.text("color.everywhere.tip", "Puts these two colors and this finish on every piece",
			"Met ces deux couleurs et cette finition sur toutes les pièces");
		out.text("color.hex", "Color code", "Code de la couleur");
		out.text("color.hex.tip", "Color code, to copy or paste", "Code de la couleur, à copier ou à coller");
		out.text("finish.matte", "Matte", "Mat");
		out.text("finish.metal", "Metal", "Métal");
		out.text("finish.worn", "Worn", "Usé");
		out.text("finish.camo", "Camo", "Camo");
		out.text("side.left", "Left", "Gauche");
		out.text("side.both", "Both", "Les deux");
		out.text("side.right", "Right", "Droite");
		out.text("section.helmet", "Helmet", "Casque");
		out.text("section.visor", "Visor", "Visière");
		out.text("section.torso", "Torso", "Torse");
		out.text("section.arms", "Arms", "Bras");
		out.text("section.legs", "Legs", "Jambes");
		out.text("section.boots", "Boots", "Bottes");
		out.text("section.back", "Back", "Dos");
		out.text("section.accessories", "Accessories", "Accessoires");
		out.text("section.marking", "Name, number", "Nom, numéro");
		out.text("section.lights", "Lights", "Lumières");
		out.text("section.outfits", "My outfits", "Mes tenues");
		out.text("accessories.worn", "%s of %s", "%s sur %s");
		out.text("visor.clear", "Clear", "Transparente");
		out.text("visor.opaque", "Opaque", "Opaque");
		out.text("visor.tinted", "Tinted", "Colorée");
		out.text("visor.opacity", "Opacity: %s%%", "Opacité : %s %%");
		out.text("marking.text", "Name or number", "Nom ou numéro");
		out.text("marking.hint", "Name or number…", "Nom ou numéro…");
		out.text("marking.chest", "On the chest", "Sur le torse");
		out.text("marking.back", "On the back", "Dans le dos");
		out.text("lights.help", "They turn orange, then red, as oxygen runs low.",
			"Elles passent à l'orange, puis au rouge, quand l'oxygène baisse.");
		out.text("outfit.empty", "Keep my outfit here", "Garder ma tenue ici");
		out.text("outfit.name", "Outfit %s", "Tenue %s");
		out.text("outfit.rename", "Outfit name", "Nom de la tenue");
		out.text("outfit.replace", "Replace", "Remplacer");
		out.text("outfit.replace.tip", "Puts your current outfit in place of this one", "Met votre tenue actuelle à la place de celle-ci");
		out.text("outfit.delete", "Delete", "Supprimer");
		out.text("outfit.delete.sure", "Sure?", "Sûr ?");
		out.text("outfit.help", "Click + to keep your outfit, then its picture to wear it again.",
			"Cliquez sur + pour garder votre tenue, puis sur son image pour la remettre.");
		models(out, SuitSlot.HELMET, "helmet", HELMETS_EN, HELMETS_FR);
		models(out, SuitSlot.TORSO, "torso", SERIES_EN, SERIES_FR);
		models(out, SuitSlot.RIGHT_ARM, "arm", SERIES_EN, SERIES_FR);
		models(out, SuitSlot.RIGHT_LEG, "leg", SERIES_EN, SERIES_FR);
		models(out, SuitSlot.RIGHT_BOOT, "boot", SERIES_EN, SERIES_FR);
		models(out, SuitSlot.BACKPACK, "backpack", BACKPACKS_EN, BACKPACKS_FR);
		models(out, SuitSlot.ACCESSORY, "accessory", ACCESSORIES_EN, ACCESSORIES_FR);
		builder.add("subtitles.spacecraft.suit.visor_open", pick.apply("Visor opens", "Une visière s'ouvre"));
		builder.add("subtitles.spacecraft.suit.visor_close", pick.apply("Visor closes", "Une visière se ferme"));
		builder.add("subtitles.spacecraft.suit.helmet_fold", pick.apply("Helmet folds away", "Un casque se replie"));
		builder.add("subtitles.spacecraft.suit.helmet_unfold", pick.apply("Helmet unfolds", "Un casque se forme"));
	}

	/** Un nom par modèle ; un modèle ajouté sans nom, ou l'inverse, fait échouer la datagen. */
	private static void models(Writer out, SuitSlot slot, String family, List<String> en, List<String> fr) {
		if (en.size() != slot.models() || fr.size() != slot.models()) {
			throw new IllegalStateException("Noms des modèles de " + slot + " : " + en.size() + " en anglais, " + fr.size() + " en français, pour "
				+ slot.models() + " modèles");
		}
		for (int i = 0; i < en.size(); i++) {
			out.text("model." + family + "." + i, en.get(i), fr.get(i));
		}
	}

	private interface Writer {
		void text(String key, String en, String fr);
	}
}
