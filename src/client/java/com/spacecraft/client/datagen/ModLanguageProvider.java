package com.spacecraft.client.datagen;

import com.spacecraft.content.block.armor.ArmorMaterial;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.content.item.ConstructionShortcutItem;
import com.spacecraft.core.OreType;
import com.spacecraft.core.definition.BlockSuccessors;
import com.spacecraft.network.VersionCheck;
import com.spacecraft.paint.PaintFinish;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModCreativeTabs;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.registry.ModItems;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import net.fabricmc.fabric.api.datagen.v1.FabricPackOutput;
import net.fabricmc.fabric.api.datagen.v1.provider.FabricLanguageProvider;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;

/**
 * Traductions anglaise et française. Les deux langues sont écrites côte à côte pour ne jamais
 * oublier une entrée dans l'une d'elles ; chaque instance ne garde que la sienne.
 */
public class ModLanguageProvider extends FabricLanguageProvider {
	/** Mode Éjecter d'un connecteur, dit au survol du réglage comme de l'action. */
	private static final String EJECT_TIP_EN = "Throw out destroys the items: nothing can be recovered. What comes out of the port is only an animation.";
	private static final String EJECT_TIP_FR = "Éjecter détruit les ressources : rien n'est récupérable. Ce qui sort du port n'est qu'une animation.";

	public enum Language {
		ENGLISH("en_us"),
		FRENCH("fr_fr");

		private final String code;

		Language(String code) {
			this.code = code;
		}
	}

	private final Language language;

	public ModLanguageProvider(FabricPackOutput output, CompletableFuture<HolderLookup.Provider> registries, Language language) {
		super(output, language.code, registries);
		this.language = language;
	}

	@Override
	public void generateTranslations(HolderLookup.Provider registries, TranslationBuilder builder) {
		builder.add(ModCreativeTabs.MAIN_KEY, "SpaceCraft");

		ore(builder, OreType.NICKEL, "Nickel", "Nickel", "de nickel", "Nickel Ingot", "Lingot de nickel");
		ore(builder, OreType.SILICON, "Silicon", "Silicium", "de silicium", "Silicon Wafer", "Plaquette de silicium");
		ore(builder, OreType.COBALT, "Cobalt", "Cobalt", "de cobalt", "Cobalt Ingot", "Lingot de cobalt");
		ore(builder, OreType.MAGNESIUM, "Magnesium", "Magnésium", "de magnésium", "Magnesium Powder", "Poudre de magnésium");
		ore(builder, OreType.SILVER, "Silver", "Argent", "d'argent", "Silver Ingot", "Lingot d'argent");
		ore(builder, OreType.PLATINUM, "Platinum", "Platine", "de platine", "Platinum Ingot", "Lingot de platine");
		ore(builder, OreType.URANIUM, "Uranium", "Uranium", "d'uranium", "Uranium Ingot", "Lingot d'uranium");
		item(builder, ModItems.REFINED_GRAVEL, "Refined Gravel", "Gravier raffiné");

		item(builder, ModItems.STEEL_PLATE, "Steel Plate", "Plaque d'acier");
		item(builder, ModItems.INTERIOR_PLATE, "Interior Plate", "Plaque intérieure");
		item(builder, ModItems.CONSTRUCTION_COMPONENT, "Construction Component", "Composant de construction");
		item(builder, ModItems.METAL_GRID, "Metal Grid", "Grille métallique");
		item(builder, ModItems.GIRDER, "Girder", "Poutrelle");
		item(builder, ModItems.SMALL_STEEL_TUBE, "Small Steel Tube", "Petit tube d'acier");
		item(builder, ModItems.LARGE_STEEL_TUBE, "Large Steel Tube", "Grand tube d'acier");
		item(builder, ModItems.MOTOR, "Motor", "Moteur");
		item(builder, ModItems.COMPUTER, "Computer", "Ordinateur");
		item(builder, ModItems.DISPLAY, "Display", "Écran");
		item(builder, ModItems.BULLETPROOF_GLASS, "Bulletproof Glass", "Verre pare-balles");
		item(builder, ModItems.POWER_CELL, "Power Cell", "Cellule d'énergie");
		item(builder, ModItems.SOLAR_CELL, "Solar Cell", "Cellule solaire");
		item(builder, ModItems.REACTOR_COMPONENT, "Reactor Component", "Composant de réacteur");
		item(builder, ModItems.THRUSTER_COMPONENT, "Thruster Component", "Composant de propulseur");
		item(builder, ModItems.GRAVITY_COMPONENT, "Gravity Component", "Composant de gravité");
		item(builder, ModItems.MEDICAL_COMPONENT, "Medical Component", "Composant médical");
		item(builder, ModItems.RADIO_COMPONENT, "Radio Component", "Composant radio");
		item(builder, ModItems.DETECTOR_COMPONENT, "Detector Component", "Composant de détecteur");
		item(builder, ModItems.SUPERCONDUCTOR, "Superconductor", "Supraconducteur");

		block(builder, ModBlocks.LIGHT_ARMOR_BLOCK, "Light Armor Block", "Bloc d'armure légère");
		block(builder, ModBlocks.HEAVY_ARMOR_BLOCK, "Heavy Armor Block", "Bloc d'armure lourde");
		block(builder, ModBlocks.LIGHT_ARMOR_SLOPE, "Light Armor Slope (legacy)", "Pente d'armure légère (ancienne)");
		armorShapeNames(builder);
		block(builder, ModBlocks.WINDOW_BLOCK, "Armored Window", "Fenêtre blindée");

		block(builder, ModBlocks.SURVIVAL_KIT, "Survival Kit", "Kit de survie");
		block(builder, ModBlocks.REFINERY, "Refinery", "Raffinerie");
		block(builder, ModBlocks.ASSEMBLER, "Assembler", "Assembleur");
		block(builder, ModBlocks.TEST_FOOTPRINT, "Multi-Cell Test Block", "Bloc de test multi-cases");
		block(builder, ModBlocks.BATTERY, "Battery", "Batterie");
		block(builder, ModBlocks.SOLAR_PANEL, "Solar Panel", "Panneau solaire");
		block(builder, ModBlocks.ADVANCED_BATTERY, "Advanced Battery", "Batterie avancée");
		block(builder, ModBlocks.ADVANCED_SOLAR_PANEL, "Advanced Solar Panel", "Panneau solaire avancé");
		block(builder, ModBlocks.SMALL_CARGO_CONTAINER, "Small Cargo Container", "Petit conteneur cargo");
		block(builder, ModBlocks.LARGE_CARGO_CONTAINER, "Large Cargo Container", "Grand conteneur cargo");
		block(builder, ModBlocks.CONVEYOR_TUBE, "Conveyor Tube", "Tube convoyeur");
		block(builder, ModBlocks.CONVEYOR_JUNCTION, "Conveyor Junction", "Jonction de convoyeurs");
		block(builder, ModBlocks.CONVEYOR_SORTER, "Conveyor Sorter", "Trieur de convoyeurs");
		block(builder, ModBlocks.LANDING_GEAR, "Landing Gear", "Train d'atterrissage");

		item(builder, ModItems.GRID_CONVERTER, "Grid Converter", "Convertisseur de grille");
		builder.add(ModEntities.SHIP, pick("Ship", "Vaisseau"));

		block(builder, ModBlocks.COCKPIT, "Cockpit", "Poste de pilotage");
		block(builder, ModBlocks.PILOT_SEAT, "Pilot Seat", "Siège de pilotage");
		block(builder, ModBlocks.PASSENGER_SEAT, "Passenger Seat", "Siège passager");
		block(builder, ModBlocks.PASSENGER_CABIN, "Passenger Cabin", "Cabine passager");
		block(builder, ModBlocks.REMOTE_CONTROL, "Remote Control", "Commande à distance");
		builder.add(ModEntities.WORLD_SEAT, pick("Seat", "Siège"));
		block(builder, ModBlocks.ATMOSPHERIC_THRUSTER, "Atmospheric Thruster", "Propulseur atmosphérique");
		block(builder, ModBlocks.ION_THRUSTER, "Ion Thruster", "Propulseur ionique");
		block(builder, ModBlocks.LARGE_ATMOSPHERIC_THRUSTER, "Large Atmospheric Thruster", "Grand propulseur atmosphérique");
		block(builder, ModBlocks.LARGE_ION_THRUSTER, "Large Ion Thruster", "Gros propulseur ionique");
		block(builder, ModBlocks.GYROSCOPE, "Gyroscope", "Gyroscope");

		block(builder, ModBlocks.HYDROGEN_THRUSTER, "Hydrogen Thruster", "Propulseur à hydrogène");
		block(builder, ModBlocks.LARGE_HYDROGEN_THRUSTER, "Large Hydrogen Thruster", "Gros propulseur à hydrogène");
		block(builder, ModBlocks.MEDICAL_ROOM, "Medical Room", "Salle médicale");
		block(builder, ModBlocks.OXYGEN_HYDROGEN_GENERATOR, "O2/H2 Generator", "Générateur O2/H2");
		block(builder, ModBlocks.OXYGEN_TANK, "Oxygen Tank", "Réservoir d'oxygène");
		block(builder, ModBlocks.HYDROGEN_TANK, "Hydrogen Tank", "Réservoir d'hydrogène");
		block(builder, ModBlocks.HYDROGEN_ENGINE, "Hydrogen Engine", "Moteur à hydrogène");
		item(builder, ModItems.OXYGEN_BOTTLE, "Oxygen Bottle", "Bouteille d'oxygène");
		item(builder, ModItems.HYDROGEN_BOTTLE, "Hydrogen Bottle", "Bouteille d'hydrogène");
		// Descriptions des blocs de la palette (infobulle de l'outil de construction), dans leur propre classe.
		BlockDescriptionTexts.generate(builder, this::pick);

		interfaceTexts(builder);
		survivalTexts(builder);
		SuitLookTexts.generate(builder, this::pick);
		shipMessages(builder);
		shipMotionMessages(builder);
		pilotTexts(builder);
		spaceTexts(builder);
		constructionTexts(builder);
		paintTexts(builder);
		pressureTexts(builder);
		shieldTexts(builder);
		spaceTwoTexts(builder);
		dockingTexts(builder);
		logicTexts(builder);
		jointTexts(builder);
		wheelTexts(builder);
		shipToolTexts(builder);
		earthTexts(builder);
		ghostTexts(builder);
		socialTexts(builder);
	}

	/** Onglets « GPS » et « Groupe » de l'inventaire (docs/SOCIAL_DESIGN.md) : barre, écrans, groupes, points personnels. */
	private void socialTexts(TranslationBuilder builder) {
		text(builder, "gui.spacecraft.tabs.bar", "Inventory tabs", "Onglets de l'inventaire");
		text(builder, "gui.spacecraft.tabs.bar_narration", "Inventory tabs, %s selected", "Onglets de l'inventaire, %s choisi");
		text(builder, "gui.spacecraft.tabs.inventory", "Inventory", "Inventaire");
		text(builder, "gui.spacecraft.tabs.gps", "GPS", "GPS");
		text(builder, "gui.spacecraft.tabs.group", "Group", "Groupe");
		text(builder, "gui.spacecraft.tabs.with_count", "%s — %s", "%s — %s");
		text(builder, "gui.spacecraft.tabs.group_waiting", "pending invitations: %s", "invitations en attente : %s");
		text(builder, "gui.spacecraft.tabs.gps_waiting", "received points: %s", "points reçus : %s");
		text(builder, "gui.spacecraft.gps_screen.title", "GPS points", "Points GPS");
		text(builder, "gui.spacecraft.group_screen.title", "Group", "Groupe");
		text(builder, "key.spacecraft.gps_screen", "GPS points screen", "Écran des points GPS");
		text(builder, "key.spacecraft.group_screen", "Group screen", "Écran du groupe");
		text(builder, "gui.spacecraft.gps_screen.tab_mine", "My points", "Mes points");
		text(builder, "gui.spacecraft.gps_screen.tab_received", "Received (%s)", "Reçus (%s)");
		text(builder, "gui.spacecraft.gps_screen.share", "Share", "Partager");
		text(builder, "gui.spacecraft.gps_screen.share_title", "Share “%s”", "Partager « %s »");
		text(builder, "gui.spacecraft.gps_screen.share_group", "The whole group (%s)", "Tout le groupe (%s)");
		text(builder, "gui.spacecraft.gps_screen.keep", "Keep", "Garder");
		text(builder, "gui.spacecraft.gps_screen.decline", "Decline", "Refuser");
		text(builder, "gui.spacecraft.gps_screen.received_empty", "No point received", "Aucun point reçu");
		text(builder, "gui.spacecraft.gps_screen.received_from", "From %s", "De %s");
		text(builder, "gui.spacecraft.gps_screen.received_author", "Created by %s", "Créé par %s");
		text(builder, "gui.spacecraft.gps_screen.received_expires", "Expires in %s h", "Expire dans %s h");
		text(builder, "gui.spacecraft.gps_screen.received_distance", "Distance: %s", "Distance : %s");
		message(builder, "gps.shared", "Point “%s” shared with %s player(s).", "Point « %s » partagé avec %s joueur(s).");
		message(builder, "gps.shared_some", "Shared with %s player(s); inbox full: %s.", "Partagé avec %s joueur(s) ; boîte pleine : %s.");
		message(builder, "gps.received", "%s shares the GPS point “%s”.", "%s vous partage le point GPS « %s ».");
		message(builder, "gps.keep_button", "[Keep]", "[Garder]");
		message(builder, "gps.decline_button", "[Decline]", "[Refuser]");
		message(builder, "gps.keep_hover", "Add “%s” to your GPS points", "Ajouter « %s » à vos points GPS");
		message(builder, "gps.decline_hover", "Decline this point", "Refuser ce point");
		message(builder, "gps.kept", "Point “%s” added to your GPS points.", "Point « %s » ajouté à vos points GPS.");
		message(builder, "gps.declined", "Point “%s” declined.", "Point « %s » refusé.");
		message(builder, "gps.pending_header", "GPS points received: %s", "Points GPS reçus : %s");
		message(builder, "gps.refused.no_group", "Join a group to share; otherwise Copy and paste it in the chat.", "Rejoignez un groupe pour partager ; sinon « Copier » puis collez dans le chat.");
		message(builder, "gps.refused.not_member", "That player is not in your group.", "Ce joueur n'est pas dans votre groupe.");
		message(builder, "gps.refused.alone", "Nobody else in your group.", "Personne d'autre dans votre groupe.");
		message(builder, "gps.refused.inbox_full", "Inbox full: %s.", "Boîte pleine : %s.");
		message(builder, "gps.refused.unknown_share", "Unknown or expired shared point.", "Point partagé inconnu ou expiré.");
		text(builder, "gui.spacecraft.gps_screen.filter", "Filter", "Filtrer");
		text(builder, "gui.spacecraft.gps_screen.sort_distance", "Dist.", "Dist.");
		text(builder, "gui.spacecraft.gps_screen.sort_name", "A–Z", "A–Z");
		text(builder, "gui.spacecraft.gps_screen.add_here", "+ Here", "+ Ici");
		text(builder, "gui.spacecraft.gps_screen.add_coords", "+ XYZ", "+ XYZ");
		text(builder, "gui.spacecraft.gps_screen.paste", "Paste", "Coller");
		text(builder, "gui.spacecraft.gps_screen.name", "Name", "Nom");
		text(builder, "gui.spacecraft.gps_screen.name_hint", "Name (Point N if empty)", "Nom (Point N si vide)");
		text(builder, "gui.spacecraft.gps_screen.description", "Description", "Description");
		text(builder, "gui.spacecraft.gps_screen.description_hint", "Optional", "Facultative");
		text(builder, "gui.spacecraft.gps_screen.x", "X", "X");
		text(builder, "gui.spacecraft.gps_screen.x_hint", "X", "X");
		text(builder, "gui.spacecraft.gps_screen.y", "Y", "Y");
		text(builder, "gui.spacecraft.gps_screen.y_hint", "Y", "Y");
		text(builder, "gui.spacecraft.gps_screen.y_global", "Y (global)", "Y (global)");
		text(builder, "gui.spacecraft.gps_screen.z", "Z", "Z");
		text(builder, "gui.spacecraft.gps_screen.z_hint", "Z", "Z");
		text(builder, "gui.spacecraft.gps_screen.hud_shown", "HUD: on", "HUD : oui");
		text(builder, "gui.spacecraft.gps_screen.hud_hidden", "HUD: off", "HUD : non");
		text(builder, "gui.spacecraft.gps_screen.hud_dot_shown", "Shown on the HUD: click to hide", "Affiché au HUD : clic pour le masquer");
		text(builder, "gui.spacecraft.gps_screen.hud_dot_hidden", "Hidden from the HUD: click to show", "Masqué au HUD : clic pour l'afficher");
		text(builder, "gui.spacecraft.gps_screen.count", "%s/%s points", "%s/%s points");
		text(builder, "gui.spacecraft.gps_screen.save", "Save", "Enregistrer");
		text(builder, "gui.spacecraft.gps_screen.delete", "Delete", "Supprimer");
		text(builder, "gui.spacecraft.gps_screen.cancel", "Cancel", "Annuler");
		text(builder, "gui.spacecraft.gps_screen.copy", "Copy", "Copier");
		text(builder, "gui.spacecraft.gps_screen.empty", "No point yet: + Here", "Aucun point : + Ici");
		text(builder, "gui.spacecraft.gps_screen.no_match", "No point matches", "Aucun point trouvé");
		text(builder, "gui.spacecraft.gps_screen.new_point", "New point", "Nouveau point");
		text(builder, "gui.spacecraft.gps_screen.editing", "Name", "Nom");
		text(builder, "gui.spacecraft.gps_screen.pick", "Pick a point", "Choisissez un point");
		text(builder, "gui.spacecraft.gps_screen.dimension", "Dimension: %s", "Dimension : %s");
		text(builder, "gui.spacecraft.gps_screen.dimension.overworld", "Overworld", "Surface");
		text(builder, "gui.spacecraft.gps_screen.dimension.nether", "Nether", "Nether");
		text(builder, "gui.spacecraft.gps_screen.dimension.end", "The End", "End");
		text(builder, "gui.spacecraft.gps_screen.dimension.space", "Space", "Espace");
		text(builder, "gui.spacecraft.gps_screen.paste_none", "No GPS:name:x:y:z: point in the clipboard.", "Aucun point GPS:nom:x:y:z: dans le presse-papiers.");
		text(builder, "gui.spacecraft.gps_screen.invalid_coordinates", "Coordinates must be numbers.", "Les coordonnées doivent être des nombres.");
		text(builder, "gui.spacecraft.gps_screen.copied", "Copied: %s", "Copié : %s");
		message(builder, "gps.created", "Point “%s” created.", "Point « %s » créé.");
		message(builder, "gps.created_many", "%s points created.", "%s points créés.");
		message(builder, "gps.created_some", "%s of %s points created; the others were refused.", "%s points sur %s créés ; les autres sont refusés.");
		message(builder, "gps.saved", "Point “%s” saved.", "Point « %s » enregistré.");
		message(builder, "gps.deleted", "Points deleted: %s.", "Points supprimés : %s.");
		message(builder, "gps.refused.too_fast", "Too many requests; wait a moment.", "Trop de demandes ; patientez un instant.");
		message(builder, "gps.refused.full", "You already have 128 GPS points.", "Vous avez déjà 128 points GPS.");
		message(builder, "gps.refused.no_slice", "No space slice holds that height.", "Aucune tranche de l'espace ne contient cette hauteur.");
		message(builder, "gps.refused.out_of_bounds", "Coordinates out of bounds.", "Coordonnées hors limites.");
		message(builder, "gps.refused.unknown_point", "Unknown GPS point.", "Point GPS inconnu.");
		message(builder, "gps.refused.nothing", "No point to create.", "Aucun point à créer.");
		text(builder, "gui.spacecraft.group_screen.loading", "Loading…", "Chargement…");
		text(builder, "gui.spacecraft.group_screen.none", "You are not in a group: create one or accept an invitation.", "Vous n'êtes dans aucun groupe : créez-en un ou acceptez une invitation.");
		text(builder, "gui.spacecraft.group_screen.name_hint", "Group name (3 to 24)", "Nom du groupe (3 à 24)");
		text(builder, "gui.spacecraft.group_screen.create", "Create", "Créer");
		text(builder, "gui.spacecraft.group_screen.received", "Invitations received (%s)", "Invitations reçues (%s)");
		text(builder, "gui.spacecraft.group_screen.received_row", "“%s” from %s", "« %s » de %s");
		text(builder, "gui.spacecraft.group_screen.hours", "%s h", "%s h");
		text(builder, "gui.spacecraft.group_screen.minutes", "%s min", "%s min");
		text(builder, "gui.spacecraft.group_screen.accept", "Accept", "Accepter");
		text(builder, "gui.spacecraft.group_screen.decline", "Decline", "Refuser");
		text(builder, "gui.spacecraft.group_screen.operator_team", "Team managed by an operator: %s", "Équipe gérée par un opérateur : %s");
		text(builder, "gui.spacecraft.group_screen.read_only", "Read only: an operator manages it.", "Lecture seule : un opérateur la gère.");
		text(builder, "gui.spacecraft.group_screen.count", "%s/%s members", "%s/%s membres");
		text(builder, "gui.spacecraft.group_screen.led_by", "leader: %s", "chef : %s");
		text(builder, "gui.spacecraft.group_screen.members", "Members", "Membres");
		text(builder, "gui.spacecraft.group_screen.you", "(you)", "(vous)");
		text(builder, "gui.spacecraft.group_screen.kick", "Remove", "Exclure");
		text(builder, "gui.spacecraft.group_screen.ban", "Ban", "Bannir");
		text(builder, "gui.spacecraft.group_screen.promote", "Leader", "Chef");
		text(builder, "gui.spacecraft.group_screen.leave", "Leave", "Quitter");
		text(builder, "gui.spacecraft.group_screen.dissolve", "Dissolve", "Dissoudre");
		text(builder, "gui.spacecraft.group_screen.side_invite", "Invite", "Inviter");
		text(builder, "gui.spacecraft.group_screen.side_sent", "Pending", "Attente");
		text(builder, "gui.spacecraft.group_screen.side_banned", "Banned", "Bannis");
		text(builder, "gui.spacecraft.group_screen.invite_hint", "Player name", "Pseudo");
		text(builder, "gui.spacecraft.group_screen.invite", "Invite", "Inviter");
		text(builder, "gui.spacecraft.group_screen.online", "Online players", "Joueurs en ligne");
		text(builder, "gui.spacecraft.group_screen.cancel", "Cancel the invitation", "Annuler l'invitation");
		text(builder, "gui.spacecraft.group_screen.unban", "Lift the ban", "Lever le bannissement");
		text(builder, "gui.spacecraft.group_screen.empty", "(none)", "(aucun)");
		text(builder, "gui.spacecraft.group_screen.confirm_leave_title", "Leave the group?", "Quitter le groupe ?");
		text(builder, "gui.spacecraft.group_screen.confirm_leave", "You will leave “%s”.", "Vous quitterez « %s ».");
		text(builder, "gui.spacecraft.group_screen.confirm_leave_leader", "You will leave “%s”; its oldest member becomes leader.", "Vous quitterez « %s » ; son plus ancien membre deviendra chef.");
		text(builder, "gui.spacecraft.group_screen.confirm_dissolve_title", "Dissolve the group?", "Dissoudre le groupe ?");
		text(builder, "gui.spacecraft.group_screen.confirm_dissolve", "“%s” will be dissolved for all its members.", "« %s » sera dissous pour tous ses membres.");
		message(builder, "group.created", "Group “%s” created.", "Groupe « %s » créé.");
		message(builder, "group.invited_you", "%s invites you to join the group “%s”.", "%s vous invite dans le groupe « %s ».");
		message(builder, "group.accept_button", "[Accept]", "[Accepter]");
		message(builder, "group.decline_button", "[Decline]", "[Refuser]");
		message(builder, "group.accept_hover", "Join the group “%s”", "Rejoindre le groupe « %s »");
		message(builder, "group.decline_hover", "Decline the invitation", "Refuser l'invitation");
		message(builder, "group.invite_sent", "Invitation sent to %s.", "Invitation envoyée à %s.");
		message(builder, "group.invite_cancelled_you", "The invitation from the group “%s” was cancelled.", "L'invitation du groupe « %s » a été annulée.");
		message(builder, "group.invite_cancelled", "Invitation of %s cancelled.", "Invitation de %s annulée.");
		message(builder, "group.joined", "%s joined the group “%s”.", "%s a rejoint le groupe « %s ».");
		message(builder, "group.declined", "%s declined the invitation.", "%s a refusé l'invitation.");
		message(builder, "group.you_declined", "You declined the invitation from the group “%s”.", "Vous avez refusé l'invitation du groupe « %s ».");
		message(builder, "group.left", "%s left the group.", "%s a quitté le groupe.");
		message(builder, "group.you_left", "You left the group “%s”.", "Vous avez quitté le groupe « %s ».");
		message(builder, "group.kicked", "%s was removed from the group.", "%s a été exclu du groupe.");
		message(builder, "group.you_kicked", "You were removed from the group “%s”.", "Vous avez été exclu du groupe « %s ».");
		message(builder, "group.banned", "%s is banned from the group.", "%s est banni du groupe.");
		message(builder, "group.you_banned", "You are banned from the group “%s”.", "Vous êtes banni du groupe « %s ».");
		message(builder, "group.unbanned", "%s is no longer banned.", "%s n'est plus banni.");
		message(builder, "group.leader", "%s now leads the group “%s”.", "%s est maintenant chef du groupe « %s ».");
		message(builder, "group.dissolved", "The group “%s” was dissolved.", "Le groupe « %s » a été dissous.");
		message(builder, "group.pending_header", "Pending group invitations: %s", "Invitations de groupe en attente : %s");
		message(builder, "group.refused.already_in_group", "You are already in a group.", "Vous êtes déjà dans un groupe.");
		message(builder, "group.refused.operator_team", "Your team is managed by an operator.", "Votre équipe est gérée par un opérateur.");
		message(builder, "group.refused.name_invalid", "A group name has 3 to 24 characters.", "Le nom d'un groupe compte de 3 à 24 caractères.");
		message(builder, "group.refused.name_taken", "The name “%s” is already taken.", "Le nom « %s » est déjà pris.");
		message(builder, "group.refused.no_group", "You are not in a group.", "Vous n'êtes dans aucun groupe.");
		message(builder, "group.refused.not_leader", "Only the group leader can do that.", "Seul le chef du groupe peut le faire.");
		message(builder, "group.refused.already_member", "%s is already a member.", "%s est déjà membre.");
		message(builder, "group.refused.target_banned", "%s is banned from the group.", "%s est banni du groupe.");
		message(builder, "group.refused.already_invited", "%s is already invited.", "%s est déjà invité.");
		message(builder, "group.refused.too_many_invites", "Too many pending invitations (limit set by the server).", "Trop d'invitations en attente (limite réglée par le serveur).");
		message(builder, "group.refused.target_inbox_full", "%s already has too many invitations.", "%s a déjà trop d'invitations.");
		message(builder, "group.refused.invite_cooldown", "%s was invited or declined recently; try again in a few minutes.", "%s a été invité ou a refusé récemment ; réessayez dans quelques minutes.");
		message(builder, "group.refused.team_too_large", "That team has %s members, more than the absolute cap of 32 per group.", "Cette équipe compte %s membres, plus que le plafond absolu de 32 par groupe.");
		message(builder, "group.unknown", "Group screen notice.", "Avis de l'écran du groupe.");
		message(builder, "gps.unknown", "GPS screen notice.", "Avis de l'écran GPS.");
		message(builder, "gps.shared_full", "Shared with %s player(s); refused (inbox full): %s.", "Partagé avec %s joueur(s) ; refusé (boîte pleine) : %s.");
		message(builder, "group.refused.no_invite", "No invitation from this group.", "Aucune invitation de ce groupe.");
		message(builder, "group.refused.invite_expired", "The invitation from the group “%s” has expired.", "L'invitation du groupe « %s » a expiré.");
		message(builder, "group.refused.group_full", "The group “%s” is full (limit: factions.max_members).", "Le groupe « %s » est complet (limite : factions.max_members).");
		message(builder, "group.refused.not_member", "That player is not a member of the group.", "Ce joueur n'est pas membre du groupe.");
		message(builder, "group.refused.cannot_target_self", "Not on yourself.", "Pas sur vous-même.");
		message(builder, "group.refused.already_banned", "%s is already banned.", "%s est déjà banni.");
		message(builder, "group.refused.ban_list_full", "The ban list is full (limit set by the server).", "La liste des bannis est pleine (limite réglée par le serveur).");
		message(builder, "group.refused.not_banned", "That player is not banned.", "Ce joueur n'est pas banni.");
		message(builder, "group.refused.unknown_player", "Unknown player: %s.", "Joueur inconnu : %s.");
		message(builder, "group.refused.unknown_group", "Unknown group: %s.", "Groupe inconnu : %s.");
		message(builder, "group.refused.too_fast", "Too many requests; wait a moment.", "Trop de demandes ; patientez un instant.");
		message(builder, "group.refused.already_group", "The team %s is already a group.", "L'équipe %s est déjà un groupe.");
		message(builder, "group.refused.member_in_other_group", "%s is already in another group.", "%s est déjà dans un autre groupe.");
		text(builder, "command.spacecraft.group.none", "No group.", "Aucun groupe.");
		text(builder, "command.spacecraft.group.line", "%s: %s member(s), leader %s, team %s", "%s : %s membre(s), chef %s, équipe %s");
		text(builder, "command.spacecraft.group.info", "Group %s (%s), team %s, leader %s; members: %s; invited: %s; banned: %s", "Groupe %s (%s), équipe %s, chef %s ; membres : %s ; invités : %s ; bannis : %s");
		text(builder, "command.spacecraft.group.adopted", "Team %s converted into the group “%s” (%s member(s)).", "Équipe %s convertie en groupe « %s » (%s membre(s)).");
	}

	/** Espace III (P6c, étape 12) : commande des fantômes de la tranche voisine. */
	private void ghostTexts(TranslationBuilder builder) {
		message(builder, "ghosts.status", "Ghosts: radius %s blocks, %s observer(s), service %s ms per tick (max %s ms)",
			"Fantômes : rayon %s blocs, %s observateur(s), service %s ms par tick (max %s ms)");
		message(builder, "ghosts.observer", "%s: %s ship(s), %s player(s), %s KiB/s (max %s KiB/s)",
			"%s : %s vaisseau(x), %s joueur(s), %s Kio/s (max %s Kio/s)");
		message(builder, "ghosts.radius", "Ghost radius: %s blocks (%s to %s)", "Rayon des fantômes : %s blocs (de %s à %s)");
	}

	/** Espace III (P6c, étapes 7 à 9 et 11) : commandes de la Terre, marqueurs fixes, panneau de navigation, sortie et audit. */
	private void earthTexts(TranslationBuilder builder) {
		message(builder, "earth.info", "Earth: centre (%s, %s, %s), half-size %s, map scale 1:%s, anchor in the Overworld (%s, %s)",
			"Terre : centre (%s, %s, %s), demi-arête %s, carte au 1:%s, ancre dans l'Overworld (%s, %s)");
		message(builder, "earth.map_ready", "Map ready: %s compressed bytes, %s colours, %s", "Carte prête : %s octets compressés, %s couleurs, %s");
		message(builder, "earth.map_cached", "read from the cache", "lue du cache");
		message(builder, "earth.map_computed", "computed in %s ms", "calculée en %s ms");
		message(builder, "earth.map_computing", "Earth map being computed…", "Carte de la Terre en cours de calcul…");
		message(builder, "earth.map_missing", "No Earth map", "Aucune carte de la Terre");
		message(builder, "earth.regenerating", "Earth map being recomputed (anchor %s, %s)", "Carte de la Terre en cours de recalcul (ancre %s, %s)");
		message(builder, "earth.goto", "Above Overworld point (%s, %s): %s face, at %s", "Au-dessus du point (%s, %s) de l'Overworld : face %s, en %s");
		message(builder, "earth.outside_map", "Outside the orbital map: brought back to its edge", "Hors de la carte orbitale : ramené sur son bord");
		text(builder, "earth.spacecraft.face.top", "top", "du dessus");
		text(builder, "earth.spacecraft.face.east", "east", "est");
		text(builder, "earth.spacecraft.face.west", "west", "ouest");
		text(builder, "earth.spacecraft.face.south", "south", "sud");
		text(builder, "earth.spacecraft.face.north", "north", "nord");
		text(builder, "earth.spacecraft.face.bottom", "bottom", "du dessous");
		text(builder, "gps.spacecraft.earth", "Earth", "Terre");
		text(builder, "gps.spacecraft.sun", "Sun", "Soleil");
		text(builder, "hud.spacecraft.space.title", "Navigation", "Navigation");
		text(builder, "hud.spacecraft.space.slice", "Slice %s · global Y %s", "Tranche %s · Y global %s");
		text(builder, "hud.spacecraft.space.earth", "Earth", "Terre");
		text(builder, "hud.spacecraft.space.arrival", "Arrival ≈", "Arrivée ≈");
		text(builder, "hud.spacecraft.space.arrival_value", "X %s, Z %s", "X %s, Z %s");
		// Étape 11 : sortie des entités prises dans la Terre, audit des vaisseaux de toutes les tranches.
		message(builder, "earth.cleared", "You were inside the Earth: moved out through its %s face",
			"Vous étiez dans la Terre : sorti par sa face %s");
		message(builder, "earth.audit.header", "Space audit: %s ships in the slices (%s in the registry), %s inside the Earth or within %s blocks",
			"Audit de l'espace : %s vaisseaux dans les tranches (%s au registre), %s dans la Terre ou à moins de %s blocs");
		message(builder, "earth.audit.layout", "Space layout v%s (migration: %s GPS entries purged); %s docked-group shifts pending",
			"Disposition de l'espace v%s (migration : %s entrées GPS purgées) ; %s décalages de groupe en attente");
		message(builder, "earth.audit.ship", "%s — slice %s, (%s, %s, %s), global Y %s; Earth: %s; start: %s m; %s; %s",
			"%s — tranche %s, (%s, %s, %s), Y global %s ; Terre : %s ; départ : %s m ; %s ; %s");
		message(builder, "earth.audit.speed", "%s m/s (%s m/s toward the Earth)", "%s m/s (%s m/s vers la Terre)");
		message(builder, "earth.audit.speed_unknown", "speed unknown (older registry)", "vitesse inconnue (registre d'avant)");
		message(builder, "earth.audit.inside", "INSIDE THE EARTH", "DANS LA TERRE");
		message(builder, "earth.audit.margin", "%s m (within the margin)", "%s m (dans la marge)");
		message(builder, "earth.audit.distance", "%s m", "%s m");
		message(builder, "earth.audit.loaded", "loaded", "chargé");
		message(builder, "earth.audit.unloaded", "unloaded (registry position)", "déchargé (position du registre)");
		message(builder, "earth.audit.more", "… and %s more (full list in the server log)", "… et %s autres (liste complète dans le journal du serveur)");
		message(builder, "earth.audit.relocations", "Moved out of the Earth: %s recorded (latest):", "Sorties de la Terre notées : %s (les dernières) :");
		message(builder, "earth.audit.relocation", "%s %s: %s face, from (%s) to (%s), tick %s", "%s %s : face %s, de (%s) à (%s), tick %s");
		message(builder, "earth.audit.kind.ship", "Ship", "Vaisseau");
		message(builder, "earth.audit.kind.group", "Ship (with its docked group)", "Vaisseau (avec son groupe amarré)");
		message(builder, "earth.audit.kind.player", "Player", "Joueur");
	}

	/** Outils de vaisseau (P9, lot 3) : blocs, réglage et états de l'écran, actions, propriétés, HUD du pilote. */
	private void shipToolTexts(TranslationBuilder builder) {
		block(builder, ModBlocks.SHIP_DRILL, "Ship Drill", "Foreuse de vaisseau");
		block(builder, ModBlocks.SHIP_WELDER, "Ship Welder", "Soudeuse de vaisseau");
		block(builder, ModBlocks.SHIP_GRINDER, "Ship Grinder", "Meuleuse de vaisseau");
		text(builder, "gui.spacecraft.ship_tool.continuous", "Continuous use", "Marche continue");
		text(builder, "gui.spacecraft.ship_tool.status.off", "Switched off", "À l'arrêt");
		text(builder, "gui.spacecraft.ship_tool.status.idle", "On, not in use", "En marche, inutilisé");
		text(builder, "gui.spacecraft.ship_tool.status.no_power", "In use: no power", "En service : sans énergie");
		text(builder, "gui.spacecraft.ship_tool.status.no_target", "In use: nothing in front", "En service : rien devant");
		text(builder, "gui.spacecraft.ship_tool.status.working", "Working", "Au travail");
		text(builder, "gui.spacecraft.ship_tool.status.cargo_full", "Stopped: cargo full", "Arrêté : cargo plein");
		text(builder, "gui.spacecraft.ship_tool.status.missing", "Missing: %s", "Manque : %s");
		text(builder, "gui.spacecraft.ship_tool.status.no_owner", "Stopped: no owner", "Arrêté : sans propriétaire");
		text(builder, "gui.spacecraft.ship_tool.status.ship_limit", "Owner's ship and base limit reached",
			"Limite de vaisseaux et de bases du propriétaire atteinte");
		text(builder, "action.spacecraft.use_toggle", "Use on/off", "Utilisation marche/arrêt");
		text(builder, "action.spacecraft.use_on", "Start using", "Utiliser");
		text(builder, "action.spacecraft.use_off", "Stop using", "Cesser d'utiliser");
		// property.spacecraft.active (« Actif ») : déclarée avec la logique (lot 2), commune aux capteurs, contrôleurs et outils.
		text(builder, "property.spacecraft.blocked", "Blocked", "Bloqué");
		text(builder, "hud.spacecraft.ship.tools.drill", "Drills", "Foreuses");
		text(builder, "hud.spacecraft.ship.tools.welder", "Welders", "Soudeuses");
		text(builder, "hud.spacecraft.ship.tools.grinder", "Grinders", "Meuleuses");
		text(builder, "hud.spacecraft.ship.tools.active", "active", "actives");
		text(builder, "hud.spacecraft.ship.tools.idle", "idle", "en attente");
		text(builder, "hud.spacecraft.ship.tools.blocked", "blocked", "bloquées");
		text(builder, "hud.spacecraft.ship.cargo", "Cargo", "Cargo");
	}

	/** Interactions entre grilles (P8) : blocs, amarrage (lot B), fusion et scission (textes posés au lot B1 pour le lot C). */
	private void dockingTexts(TranslationBuilder builder) {
		block(builder, ModBlocks.CONNECTOR, "Connector", "Connecteur");
		block(builder, ModBlocks.MERGE_BLOCK, "Merge Block", "Bloc de fusion");
		block(builder, ModBlocks.MAGNETIC_PLATE, "Magnetic Plate", "Plaque magnétique");
		text(builder, "key.spacecraft.ship_lock", "Ship: lock / unlock", "Vaisseau : verrouillage");

		message(builder, "dock.ready", "Connector ready: press %s or use it to lock", "Connecteur prêt : %s ou clic pour verrouiller");
		message(builder, "dock.locked", "Locked", "Verrouillé");
		message(builder, "dock.unlocked", "Unlocked", "Déverrouillé");
		message(builder, "dock.obstructed", "Connector obstructed", "Connecteur obstrué");
		message(builder, "dock.obstructed_at", "Connector obstructed by a block at %s", "Connecteur obstrué par un bloc en %s");
		message(builder, "dock.lock_pending", "Lock pending…", "Verrouillage en attente…");
		message(builder, "dock.lock_cancelled", "Lock cancelled", "Verrouillage annulé");
		message(builder, "dock.not_ready", "No connector in front", "Aucun connecteur en face");
		message(builder, "dock.nothing", "Nothing to lock or unlock", "Rien à verrouiller ni à déverrouiller");
		message(builder, "dock.controlled_by_other", "Control: another ship of the group", "Contrôle : autre vaisseau du groupe");
		message(builder, "dock.denied", "You may not lock or unlock this ship (owner: %s)",
			"Action refusée sur ce vaisseau (propriétaire : %s)");
		message(builder, "dock.broken", "Docking link lost", "Lien d'amarrage perdu");
		message(builder, "dock.command_denied", "No controls: a ship of %s is part of this docked group",
			"Pas de commandes : un vaisseau de %s fait partie du groupe amarré");
		message(builder, "dock.gear_locked", "Landing gear locked", "Train verrouillé");
		message(builder, "dock.gear_unlocked", "Landing gear unlocked", "Train déverrouillé");
		// Remorquage (P8_DESIGN §5.6) : saisie par patin avec P, arrachement par la poussée du vaisseau saisi.
		message(builder, "dock.gear_held", "Landing gear locked by hand: press %s to release it",
			"Train verrouillé à la main : %s pour le libérer");
		message(builder, "dock.grabbed", "Your ship has been grabbed by a ship of %s", "Votre vaisseau a été saisi par un vaisseau de %s");
		message(builder, "dock.grab_docked", "Cannot grab: that ship is anchored, a station, or already docked",
			"Saisie impossible : ce vaisseau est ancré, une station ou déjà amarré");
		message(builder, "dock.grab_protected", "Cannot grab here: protected area", "Saisie impossible ici : zone protégée");
		message(builder, "dock.grab_too_soon", "It just broke free: wait a moment before grabbing it again",
			"Il vient de s'arracher : attendez un peu avant de le saisir à nouveau");
		message(builder, "dock.grab_held", "Grabbed: only the towing ship can release you; push hard to break free",
			"Saisi : seul le remorqueur peut vous libérer ; poussez fort pour vous arracher");
		message(builder, "dock.grab_held_unbreakable", "Grabbed: only the towing ship can release you",
			"Saisi : seul le remorqueur peut vous libérer");
		message(builder, "dock.grab_joint", "Cannot grab: that ship is mounted on a rotor, hinge or piston",
			"Saisie impossible : ce vaisseau est monté sur un rotor, une charnière ou un piston");
		message(builder, "dock.grab_captive", "Cannot grab: your own ship is held by another ship",
			"Saisie impossible : votre vaisseau est lui-même saisi");
		message(builder, "dock.grab_no_dock", "Cannot dock: one of these ships is held by another ship's grab",
			"Amarrage impossible : l'un de ces vaisseaux est saisi par un autre vaisseau");
		message(builder, "dock.grab_occupied", "Cannot grab: a player outside your crew is aboard, and PvP is off",
			"Saisie impossible : un joueur hors de votre équipage est à bord, et le PvP est coupé");
		message(builder, "dock.breakaway_progress", "Breaking free: %s %%", "Arrachement : %s %%");
		message(builder, "dock.breakaway_weak", "Not enough thrust to break free: %s %% of the grip",
			"Poussée insuffisante pour s'arracher : %s %% de la prise");
		message(builder, "dock.grab_straining", "The ship of %s is straining against your grip!",
			"Le vaisseau de %s force sur votre prise !");
		message(builder, "dock.broke_free", "Broken free: the grip gave way", "Arraché : la prise a cédé");

		message(builder, "merge.done", "Ships merged", "Vaisseaux fusionnés");
		message(builder, "merge.refused.overlap", "Merge impossible: blocks overlap", "Fusion impossible : des blocs se chevauchent");
		message(builder, "merge.refused.orientation", "Merge impossible: blocks not aligned", "Fusion impossible : blocs mal alignés");
		message(builder, "merge.refused.too_large", "Merge impossible: the ship would be too large (more than %s blocks)",
			"Fusion impossible : le vaisseau serait trop grand (plus de %s blocs)");
		message(builder, "merge.refused.unrotatable", "Merge impossible: a block cannot be rotated",
			"Fusion impossible : un bloc ne peut pas être tourné");
		message(builder, "merge.refused.denied", "Merge impossible: the two ships do not have the same crew",
			"Fusion impossible : les deux vaisseaux n'ont pas le même équipage");
		message(builder, "merge.refused.unpiloted", "Merge impossible: an owned ship only merges with a public ship piloted by its crew",
			"Fusion impossible : un vaisseau possédé ne fusionne avec un vaisseau public que si son équipage pilote ce dernier");
		message(builder, "merge.refused.obstructed", "Merge impossible: someone aboard would be inside a block",
			"Fusion impossible : quelqu'un à bord se retrouverait dans un bloc");
		message(builder, "merge.refused.docked", "Merge impossible: the ships are docked together",
			"Fusion impossible : les vaisseaux sont amarrés l'un à l'autre");
		message(builder, "split.detached", "Part of the ship broke off (%s blocks)", "Une partie du vaisseau s'est détachée (%s blocs)");

		text(builder, "hud.spacecraft.ship.dock", "Docking", "Amarrage");
		text(builder, "hud.spacecraft.ship.dock.connector_ready", "connector ready", "connecteur prêt");
		text(builder, "hud.spacecraft.ship.dock.connector_locked", "connector locked", "connecteur verrouillé");
		text(builder, "hud.spacecraft.ship.dock.gear_ready", "gear in contact", "train au contact");
		text(builder, "hud.spacecraft.ship.dock.gear_locked", "gear locked", "train verrouillé");
		text(builder, "hud.spacecraft.ship.dock.merge_aligning", "merging…", "fusion…");
		text(builder, "hud.spacecraft.ship.dock.controlled_by_other", "other ship", "autre vaisseau");
	}

	/** Espace II (P6b) : transitions orbitales, réacteurs, gravité artificielle, GPS. */
	private void spaceTwoTexts(TranslationBuilder builder) {
		block(builder, ModBlocks.SMALL_REACTOR, "Small Reactor", "Petit réacteur");
		block(builder, ModBlocks.LARGE_REACTOR, "Large Reactor", "Grand réacteur");
		block(builder, ModBlocks.GRAVITY_GENERATOR, "Gravity Generator", "Générateur de gravité");
		block(builder, ModBlocks.BEACON, "Beacon", "Balise");
		block(builder, ModBlocks.ANTENNA, "Antenna", "Antenne");
		text(builder, "gui.spacecraft.palette.category.utility", "Utility", "Utilitaires");
		text(builder, "key.spacecraft.gps_toggle", "GPS markers", "Marqueurs GPS");

		// Transitions orbitales.
		message(builder, "orbit.arrived_space", "Orbit reached", "Orbite atteinte");
		message(builder, "orbit.arrived_overworld", "Atmospheric re-entry", "Rentrée atmosphérique");
		message(builder, "orbit.cancelled", "Orbital transition cancelled", "Transition orbitale annulée");
		message(builder, "orbit.loading", "Orbital window: loading…", "Fenêtre orbitale : chargement…");
		message(builder, "orbit.obstructed", "Orbital window: obstructed", "Fenêtre orbitale : obstruée");
		message(builder, "orbit.too_large", "Ship too large for the orbital transition", "Vaisseau trop grand pour la transition orbitale");
		message(builder, "orbit.outside_border", "Outside the world border", "Hors des limites du monde");
		message(builder, "orbit.status", "Ship %s: %s, %s, %s m from the threshold, destination %s %s, transit epoch %s",
			"Vaisseau %s : %s, %s, à %s m du seuil, destination %s %s, époque de transit %s");
		message(builder, "orbit.status_none", "Ship %s: no orbital transition from %s", "Vaisseau %s : aucune transition orbitale depuis %s");
		message(builder, "orbit.forced", "Ship %s moved to the other side", "Vaisseau %s passé de l'autre côté");
		message(builder, "orbit.refused", "Transition impossible: %s", "Transition impossible : %s");
		// Terre et tranches (P6c, étapes 5 et 6).
		message(builder, "orbit.arrived_overworld_at", "Atmospheric re-entry: arriving above %s, %s",
			"Rentrée atmosphérique : arrivée au-dessus de %s, %s");
		message(builder, "orbit.arrived_earth", "Orbit reached above the Earth", "Orbite atteinte au-dessus de la Terre");
		message(builder, "orbit.outside_map", "Outside the orbital map", "Hors de la carte orbitale");
		message(builder, "orbit.kind.orbit_down", "re-entry", "rentrée");
		message(builder, "orbit.kind.orbit_up", "ascent to orbit", "montée en orbite");
		message(builder, "orbit.kind.slice_up", "slice above", "tranche au-dessus");
		message(builder, "orbit.kind.slice_down", "slice below", "tranche au-dessous");
		message(builder, "slice.loading", "Slice crossing: loading…", "Changement de tranche : chargement…");
		message(builder, "slice.obstructed", "Slice crossing: obstructed", "Changement de tranche : obstrué");
		message(builder, "slice.too_large", "Ship too large to change slice", "Vaisseau trop grand pour changer de tranche");
		message(builder, "slice.outside_border", "Outside the world border", "Hors des limites du monde");
		text(builder, "hud.spacecraft.ship.orbit", "Orbit", "Orbite");
		// Même ligne pour un passage entre tranches (P6c, octet transitKind) ; mêmes valeurs d'état.
		text(builder, "hud.spacecraft.ship.slice", "Slice", "Tranche");
		text(builder, "hud.spacecraft.ship.orbit.none", "—", "—");
		text(builder, "hud.spacecraft.ship.orbit.approach", "approach", "approche");
		text(builder, "hud.spacecraft.ship.orbit.waiting", "loading…", "chargement…");
		text(builder, "hud.spacecraft.ship.orbit.obstructed", "obstructed", "obstruée");
		text(builder, "hud.spacecraft.ship.orbit.too_large", "too large", "trop grand");
		text(builder, "hud.spacecraft.ship.orbit.outside_border", "outside border", "hors limites");

		// Réacteurs.
		// Statut de l'écran du réacteur : le cœur est allumé pour « prêt » et « en production » (fiche 06).
		text(builder, "gui.spacecraft.reactor.off", "Switched off", "À l'arrêt");
		text(builder, "gui.spacecraft.reactor.out_of_service", "Out of service", "Hors service");
		text(builder, "gui.spacecraft.reactor.no_fuel", "No uranium", "Pas d'uranium");
		text(builder, "gui.spacecraft.reactor.ready", "Ready", "Prêt");
		text(builder, "gui.spacecraft.reactor.producing", "Producing", "En production");
		text(builder, "gui.spacecraft.reactor.output", "Output %s / %s", "Sortie %s / %s");
		text(builder, "gui.spacecraft.reactor.fuel", "Ingot in use: %s", "Lingot entamé : %s");
		text(builder, "gui.spacecraft.reactor.ingots", "Ingots: %s", "Lingots : %s");
		text(builder, "gui.spacecraft.reactor.autonomy", "Autonomy", "Autonomie");
		text(builder, "gui.spacecraft.reactor.turn_on", "Switch on", "Mettre en marche");
		text(builder, "gui.spacecraft.reactor.turn_off", "Switch off", "Arrêter");
		// Explosion des réacteurs (docs/REACTOR_EXPLOSION_DESIGN.md) : avertissement de la meuleuse, une fois par meulage continu.
		message(builder, "reactor.armed_grind", "Reactor running with uranium: it will explode when dismantled. Turn it off first.",
			"Réacteur en marche chargé d'uranium : il explosera au démontage. Arrêtez-le d'abord.");

		// Gravité artificielle. États : 168 px au plus (panneau de 176), vérifié par GravityAboardClientGameTest.
		text(builder, "gui.spacecraft.gravity.status.active", "Field active", "Champ actif");
		text(builder, "gui.spacecraft.gravity.status.off", "Switched off", "À l'arrêt");
		text(builder, "gui.spacecraft.gravity.status.unpowered", "NOT POWERED", "NON ALIMENTÉ");
		text(builder, "gui.spacecraft.gravity.status.attenuated", "Weakened by natural gravity", "Atténué par la gravité naturelle");
		text(builder, "gui.spacecraft.gravity.status.cancelled", "NO EFFECT: natural gravity", "SANS EFFET : gravité naturelle");
		text(builder, "gui.spacecraft.gravity.status.no_effect_outside_ship", "NO EFFECT: not pulling down", "SANS EFFET : pas vers le bas");
		text(builder, "gui.spacecraft.gravity.status.partial_outside_ship", "Only acts downward", "Agit vers le bas seulement");
		text(builder, "gui.spacecraft.gravity.status.partial_attenuated", "Weakened, acts downward", "Atténué, agit vers le bas");
		text(builder, "gui.spacecraft.gravity.status.not_functional", "Not functional", "Non fonctionnel");
		text(builder, "gui.spacecraft.gravity.status.too_many_fields", "INACTIVE: 64 fields on board", "INACTIF : 64 champs à bord");
		text(builder, "gui.spacecraft.gravity.power", "Power when on: %s", "Puissance en marche : %s");
		text(builder, "gui.spacecraft.gravity.size_x", "Width (X)", "Largeur (X)");
		text(builder, "gui.spacecraft.gravity.size_y", "Height (Y)", "Hauteur (Y)");
		text(builder, "gui.spacecraft.gravity.size_z", "Depth (Z)", "Profondeur (Z)");
		text(builder, "gui.spacecraft.gravity.strength", "Strength", "Intensité");
		text(builder, "gui.spacecraft.gravity.tilt_forward", "Back / forward", "Arrière / avant");
		text(builder, "gui.spacecraft.gravity.tilt_side", "Left / right", "Gauche / droite");
		text(builder, "gui.spacecraft.gravity.tilt_steps", "%s° per click, %s° with Shift", "%s° par clic, %s° avec Maj");
		text(builder, "gui.spacecraft.gravity.straighten", "Straighten", "Redresser");
		text(builder, "gui.spacecraft.gravity.pull.none", "No pull: strength at 0", "Ne tire pas : intensité à 0");
		text(builder, "gui.spacecraft.gravity.pull.straight", "Pulls %s", "Tire %s");
		text(builder, "gui.spacecraft.gravity.pull.tilted", "Pulls %s, %s° %s", "Tire %s, %s° %s");
		text(builder, "gui.spacecraft.gravity.pull.tilted_twice", "Pulls %s, %s° %s and %s° %s", "Tire %s, %s° %s et %s° %s");
		text(builder, "gui.spacecraft.gravity.pull.between", "Pulls %s, %s° %s and %s", "Tire %s, %s° %s et %s");
		text(builder, "gui.spacecraft.gravity.pull.to.down", "down", "vers le bas");
		text(builder, "gui.spacecraft.gravity.pull.to.up", "up", "vers le haut");
		text(builder, "gui.spacecraft.gravity.pull.to.forward", "forward", "vers l'avant");
		text(builder, "gui.spacecraft.gravity.pull.to.backward", "backward", "vers l'arrière");
		text(builder, "gui.spacecraft.gravity.pull.to.right", "to the right", "vers la droite");
		text(builder, "gui.spacecraft.gravity.pull.to.left", "to the left", "vers la gauche");
		text(builder, "gui.spacecraft.gravity.pull.to.back_face", "toward the block's back", "vers le dos du bloc");
		text(builder, "gui.spacecraft.gravity.pull.to.front_face", "toward the block's front", "vers la face du bloc");
		// Les mêmes réglages dans l'écran générique et dans l'infobulle de « Coller ».
		text(builder, "gui.spacecraft.gravity.half_x", "Half-width X (m)", "Demi-largeur X (m)");
		text(builder, "gui.spacecraft.gravity.half_y", "Half-height Y (m)", "Demi-hauteur Y (m)");
		text(builder, "gui.spacecraft.gravity.half_z", "Half-depth Z (m)", "Demi-profondeur Z (m)");
		text(builder, "gui.spacecraft.gravity.strength_g", "Strength (g)", "Intensité (g)");
		text(builder, "gui.spacecraft.gravity.tilt_forward_deg", "Tilt forward (°)", "Inclinaison avant (°)");
		text(builder, "gui.spacecraft.gravity.tilt_side_deg", "Tilt right (°)", "Inclinaison à droite (°)");
		text(builder, "gui.spacecraft.gravity.turn_on", "Switch on", "Mettre en marche");
		text(builder, "gui.spacecraft.gravity.turn_off", "Switch off", "Arrêter");

		// GPS.
		text(builder, "gui.spacecraft.transmitter.off", "Switched off", "À l'arrêt");
		text(builder, "gui.spacecraft.transmitter.active", "Broadcasting", "En émission");
		text(builder, "gui.spacecraft.transmitter.unpowered", "NOT POWERED", "NON ALIMENTÉ");
		text(builder, "gui.spacecraft.transmitter.name", "Name", "Nom");
		text(builder, "gui.spacecraft.transmitter.ship_name", "Ship name", "Nom du vaisseau");
		text(builder, "gui.spacecraft.transmitter.range", "Range", "Portée");
		text(builder, "gui.spacecraft.gps.range_m", "Range (m)", "Portée (m)");
		text(builder, "gui.spacecraft.transmitter.power", "Power: %s", "Puissance : %s");
		text(builder, "gui.spacecraft.transmitter.turn_on", "Switch on", "Mettre en marche");
		text(builder, "gui.spacecraft.transmitter.turn_off", "Switch off", "Arrêter");
		text(builder, "gui.spacecraft.transmitter.apply", "Apply", "Appliquer");
		text(builder, "hud.spacecraft.gps.marker", "%s · %s", "%s · %s");
		text(builder, "hud.spacecraft.gps.earth_point", "%s (Earth)", "%s (Terre)");
		text(builder, "gps.spacecraft.default_ship", "Ship %s", "Vaisseau %s");
		text(builder, "gps.spacecraft.default_station", "Station", "Station");
		message(builder, "gps.shown", "GPS markers shown", "Marqueurs GPS affichés");
		message(builder, "gps.hidden", "GPS markers hidden", "Marqueurs GPS masqués");
		message(builder, "gps.entry", "%s (%s) in %s at %s, range %s m, %s", "%s (%s) dans %s en %s, portée %s m, %s");
		message(builder, "gps.active", "active", "actif");
		message(builder, "gps.inactive", "inactive", "inactif");
		message(builder, "gps.total", "%s GPS transmitter(s)", "%s émetteur(s) GPS");
		message(builder, "ship.named", "Ship %s renamed to %s", "Vaisseau %s renommé en %s");
		message(builder, "ship.name_cleared", "Ship %s: name removed", "Vaisseau %s : nom retiré");
	}

	/** Bouclier et champs de force (SHIELD_FIELD_DESIGN) : blocs, écran du générateur, HUD, messages du cadre et réglages. */
	private void shieldTexts(TranslationBuilder builder) {
		block(builder, ModBlocks.SHIELD_GENERATOR, "Shield Generator", "Générateur de bouclier");
		block(builder, ModBlocks.FORCE_FIELD_FRAME, "Force Field Frame", "Cadre de champ de force");
		block(builder, ModBlocks.FORCE_FIELD, "Force Field", "Champ de force");

		text(builder, "gui.spacecraft.shield.status.ground", "Must be placed on a ship", "À poser sur un vaisseau");
		text(builder, "gui.spacecraft.shield.status.other", "This ship already has a shield", "Ce vaisseau a déjà un bouclier");
		text(builder, "gui.spacecraft.shield.status.broken", "Shield broken", "Bouclier rompu");
		text(builder, "gui.spacecraft.shield.status.power", "Not enough power", "Pas assez d'électricité");
		text(builder, "gui.spacecraft.shield.status.up", "Shield ready", "Bouclier prêt");
		text(builder, "gui.spacecraft.shield.status.charging", "First charge", "Première charge");
		text(builder, "gui.spacecraft.shield.status.recharging", "Recharging", "Se recharge");
		text(builder, "gui.spacecraft.shield.off", "Shield off", "Bouclier coupé");
		text(builder, "gui.spacecraft.shield.unbuilt", "Block unfinished or damaged", "Bloc pas fini ou abîmé");
		text(builder, "gui.spacecraft.shield.integrity", "Integrity", "Intégrité");
		text(builder, "gui.spacecraft.shield.points", "Reserve", "Réserve");
		text(builder, "gui.spacecraft.shield.power", "Power use", "Consommation");
		text(builder, "gui.spacecraft.shield.half", "Above this mark, it stops every hit", "Au-dessus de ce repère, il arrête tous les coups");
		text(builder, "gui.spacecraft.shield.blocks", "%s blocks", "%s blocs");
		text(builder, "gui.spacecraft.shield.share", "Damage stopped", "Coups arrêtés");
		text(builder, "gui.spacecraft.shield.full", "Full in %s s", "Plein dans %s s");
		text(builder, "gui.spacecraft.shield.restart", "Back in %s s", "Repart dans %s s");
		text(builder, "gui.spacecraft.shield.switch.on", "On", "Allumé");
		text(builder, "gui.spacecraft.shield.switch.off", "Off", "Éteint");
		text(builder, "gui.spacecraft.shield.hud", "SHIELD", "BOUCLIER");
		text(builder, "gui.spacecraft.shield.hud.off", "Off", "Éteint");
		text(builder, "gui.spacecraft.shield.hud.up", "Ready", "Prêt");
		text(builder, "gui.spacecraft.shield.hud.charging", "Charging", "Se charge");
		text(builder, "gui.spacecraft.shield.hud.broken", "Broken: %s s", "Rompu : %s s");
		text(builder, "gui.spacecraft.shield.hud.power", "Not enough power", "Pas assez d'électricité");

		message(builder, "force_field.on", "Force field on (%s kW)", "Champ de force allumé (%s kW)");
		message(builder, "force_field.off", "Force field off: air can escape", "Champ de force coupé : l'air peut sortir");
		message(builder, "force_field.no_power", "Not enough power: this field needs %s kW", "Pas assez d'électricité : ce champ demande %s kW");
		message(builder, "force_field.open", "Incomplete frame: go all the way around the opening with this block",
			"Cadre incomplet : faites tout le tour du passage avec ce bloc");
		message(builder, "force_field.blocked", "A block is in the way at %s %s %s: only frame blocks may go around the opening",
			"Un bloc gêne en %s %s %s : le tour doit être fait seulement de blocs de cadre");

		text(builder, "config.spacecraft.shield.points", "Shield: reserve of any ship (weapon points)", "Bouclier : réserve de tout vaisseau (points d'arme)");
		text(builder, "config.spacecraft.shield.points_per_block", "Shield: reserve added per block", "Bouclier : réserve ajoutée par bloc");
		text(builder, "config.spacecraft.shield.idle_kw", "Shield: power to keep it up (kW)", "Bouclier : puissance pour le garder levé (kW)");
		text(builder, "config.spacecraft.shield.idle_watts_per_block", "Shield: power added per block to keep it up (W)",
			"Bouclier : puissance ajoutée par bloc pour le garder levé (W)");
		text(builder, "config.spacecraft.shield.charge_kw", "Shield: charging power (kW)", "Bouclier : puissance de charge (kW)");
		text(builder, "config.spacecraft.shield.charge_watts_per_block", "Shield: charging power added per block (W)",
			"Bouclier : puissance de charge ajoutée par bloc (W)");
		text(builder, "config.spacecraft.shield.charge_seconds", "Shield: full charge time (seconds)", "Bouclier : durée d'une charge complète (secondes)");
		text(builder, "config.spacecraft.force_field.watts_per_block", "Force field: power per veil block (W)",
			"Champ de force : puissance par case de voile (W)");
		text(builder, "config.spacecraft.force_field.max_side", "Force field: longest side of an opening (blocks)",
			"Champ de force : plus grand côté d'un passage (blocs)");
		text(builder, "config.spacecraft.force_field.reserve_seconds", "Force field: time it holds without power (seconds)",
			"Champ de force : durée de tenue sans courant (secondes)");
	}

	/** Pressurisation (P7) : blocs, bouche d'aération, porte, HUD, états de pièce et commandes. */
	private void pressureTexts(TranslationBuilder builder) {
		block(builder, ModBlocks.AIR_VENT, "Air Vent", "Bouche d'aération");
		block(builder, ModBlocks.SLIDING_DOOR, "Sliding Door", "Porte coulissante");
		block(builder, ModBlocks.HANGAR_DOOR, "Hangar Door (legacy)", "Porte de hangar (ancienne)");
		block(builder, ModBlocks.HANGAR_SHUTTER, "Hangar Door", "Porte de hangar");
		block(builder, ModBlocks.HANGAR_SHUTTER_CURTAIN, "Hangar Door Curtain", "Rideau de porte de hangar");
		message(builder, "hangar_shutter.blocked", "Hangar door blocked: something is in the way %s block(s) from the housing",
			"Porte de hangar bloquée : quelque chose gêne à %s bloc(s) du caisson");
		message(builder, "hangar_shutter.length_blocked", "Length unchanged: something is in the way %s block(s) from the housing",
			"Longueur inchangée : quelque chose gêne à %s bloc(s) du caisson");
		text(builder, "gui.spacecraft.config.hangar_shutter.length", "Length (blocks)", "Longueur (blocs)");

		message(builder, "vent.info", "Air vent: %s — %s · room %s, %s m³, %s / %s L",
			"Bouche d'aération : %s — %s · pièce %s, %s m³, %s / %s L");
		message(builder, "vent.info_short", "Air vent: %s — %s", "Bouche d'aération : %s — %s");
		message(builder, "vent.mode_set", "Air vent mode: %s", "Mode de la bouche : %s");
		message(builder, "vent.mode.pressurize", "pressurize", "pressurisation");
		message(builder, "vent.mode.depressurize", "depressurize", "dépressurisation");
		message(builder, "vent.status.pressurizing", "pressurizing", "pressurisation en cours");
		message(builder, "vent.status.full", "room full", "pièce pleine");
		message(builder, "vent.status.depressurizing", "depressurizing", "dépressurisation en cours");
		message(builder, "vent.status.empty", "room empty", "pièce vide");
		message(builder, "vent.status.intake", "drawing oxygen from the atmosphere", "aspire l'oxygène de l'atmosphère");
		message(builder, "vent.status.not_airtight", "room not airtight", "pièce non étanche");
		message(builder, "vent.status.too_large", "room too large", "pièce trop grande");
		message(builder, "vent.status.blocked", "outlet blocked", "sortie obstruée");
		message(builder, "vent.status.pending", "computing the room…", "calcul de la pièce…");
		message(builder, "vent.status.no_network", "no oxygen supply connected", "aucune réserve d'oxygène reliée");
		message(builder, "vent.status.no_oxygen", "no oxygen in the tanks", "réservoirs d'oxygène vides");
		message(builder, "vent.status.tanks_full", "oxygen tanks full", "réservoirs d'oxygène pleins");
		message(builder, "vent.status.unpowered", "waiting for power", "en attente d'énergie");
		message(builder, "vent.status.not_functional", "not functional", "non fonctionnelle");
		message(builder, "door.obstructed", "Door obstructed", "Porte obstruée");

		text(builder, "hud.spacecraft.room.pressurized", "Room pressurized %s", "Pièce pressurisée %s");
		text(builder, "hud.spacecraft.room.depressurized", "Room depressurized %s", "Pièce dépressurisée %s");
		text(builder, "hud.spacecraft.room.leaking", "Room not airtight", "Pièce non étanche");
		text(builder, "hud.spacecraft.room.pending", "Room: computing…", "Pièce : calcul…");
		text(builder, "hud.spacecraft.room.ship", "ship", "vaisseau");

		text(builder, "pressure.spacecraft.status.sealed", "airtight", "étanche");
		text(builder, "pressure.spacecraft.status.leaking", "not airtight", "non étanche");
		text(builder, "pressure.spacecraft.status.pending", "pending", "en attente");
		text(builder, "pressure.spacecraft.reason.sky", "open to the sky", "ouverte sur le ciel");
		text(builder, "pressure.spacecraft.reason.void", "open to the void", "ouverte sur le vide");
		text(builder, "pressure.spacecraft.reason.bounds", "open to the outside of the ship", "ouverte sur l'extérieur du vaisseau");
		text(builder, "pressure.spacecraft.reason.too_large", "too large", "trop grande");

		text(builder, "command.spacecraft.pressure.info", "Room #%s (%s): %s, %s m³, %s / %s L (%s), seed %s",
			"Pièce n°%s (%s) : %s, %s m³, %s / %s L (%s), graine %s");
		text(builder, "command.spacecraft.pressure.status_reason", "%s, %s", "%s, %s");
		text(builder, "command.spacecraft.pressure.breach", "Breach: air escapes from %s to %s", "Brèche : l'air sort de %s vers %s");
		text(builder, "command.spacecraft.pressure.breach_open", "No breach: this spot is in the open air",
			"Aucune brèche : cet endroit est à l'air libre");
		text(builder, "command.spacecraft.pressure.breach_too_large", "No breach found: the volume exceeds %s m³",
			"Aucune brèche trouvée : le volume dépasse %s m³");
		text(builder, "pressure.spacecraft.breach", "Breach: %s → %s", "Brèche : %s → %s");
		text(builder, "command.spacecraft.pressure.world", "world", "monde");
		text(builder, "command.spacecraft.pressure.ship", "ship %s", "vaisseau %s");
		text(builder, "command.spacecraft.pressure.none", "No room at %s %s %s (wall, or waiting for a chunk)",
			"Aucune pièce en %s %s %s (paroi, ou chunk en attente)");
		text(builder, "command.spacecraft.pressure.not_sealed", "Room #%s is not airtight: it cannot hold oxygen",
			"La pièce n°%s n'est pas étanche : elle ne garde pas d'oxygène");
		text(builder, "command.spacecraft.pressure.debug_on", "Pressure debug overlay on", "Superposition de pressurisation activée");
		text(builder, "command.spacecraft.pressure.debug_off", "Pressure debug overlay off", "Superposition de pressurisation désactivée");
		text(builder, "command.spacecraft.pressure.recompute", "%s room(s) will be recomputed", "%s pièce(s) seront recalculées");
		text(builder, "command.spacecraft.pressure.stats_rooms", "%s room(s), %s pending deposit(s), %s ship(s) with rooms",
			"%s pièce(s), %s dépôt(s) en attente, %s vaisseau(x) avec des pièces");
		text(builder, "command.spacecraft.pressure.stats_scans", "Scans: %s, probes: %s, cells: %s, total %s ms (last tick %s ms)",
			"Parcours : %s, lectures : %s, cases : %s, total %s ms (dernier tick %s ms)");
		text(builder, "command.spacecraft.pressure.stats_misc", "Deferred: %s, incomplete: %s, oxygen lost: %s L, decompressions: %s",
			"Reportés : %s, incomplets : %s, oxygène perdu : %s L, décompressions : %s");
	}

	/** Peinture (docs/PAINT_DESIGN.md) : pistolet, finitions, écran, messages et commandes. */
	private void paintTexts(TranslationBuilder builder) {
		item(builder, ModItems.PAINT_GUN, "Paint Gun", "Pistolet à peinture");
		text(builder, "item.spacecraft.paint_gun.named", "%s (%s)", "%s (%s)");
		text(builder, "key.spacecraft.paint_settings", "Paint gun settings", "Réglages du pistolet à peinture");
		text(builder, "paint.spacecraft.description", "%s, %s", "%s, %s");
		text(builder, "paint.spacecraft.eraser", "Eraser", "Gomme");
		message(builder, "paint.not_paintable", "Only complete armor and window blocks can be painted",
			"Seuls les blocs d'armure et de vitre terminés se peignent");
		message(builder, "paint.chunk_full", "Too many painted blocks in this chunk", "Trop de blocs peints dans ce chunk");
		message(builder, "paint.picked", "Paint copied: %s", "Peinture copiée : %s");
		for (PaintFinish finish : PaintFinish.values()) {
			String name = switch (finish) {
				case STANDARD -> pick("Standard", "Standard");
				case MATTE -> pick("Matte", "Mat");
				case SATIN -> pick("Satin", "Satiné");
				case GLOSSY -> pick("Glossy", "Brillant");
				case BRUSHED -> pick("Brushed", "Brossé");
				case CHROME -> pick("Chrome", "Chrome");
				case POLISHED -> pick("Polished", "Poli");
				case CARBON -> pick("Carbon", "Carbone");
				case RUBBER -> pick("Rubber", "Caoutchouc");
				case CERAMIC -> pick("Ceramic", "Céramique");
				case ANODIZED -> pick("Anodized", "Anodisé");
				case PEARL -> pick("Pearl", "Nacré");
				case RUST -> pick("Rust", "Rouille");
				case CAMOUFLAGE -> pick("Camouflage", "Camouflage");
				case HAZARD -> pick("Hazard", "Danger");
				case NEON -> pick("Neon", "Néon");
			};
			builder.add("paint.spacecraft.finish." + finish.getSerializedName(), name);
		}
		text(builder, "command.spacecraft.paint.painted", "%s block(s) painted: %s", "%s bloc(s) peint(s) : %s");
		text(builder, "command.spacecraft.paint.cleared", "Paint removed from %s block(s)", "Peinture retirée de %s bloc(s)");
		text(builder, "command.spacecraft.paint.bad_color", "Unknown color: %s (expected RRGGBB, for example D9480F)",
			"Couleur inconnue : %s (RRGGBB attendu, par exemple D9480F)");
		text(builder, "command.spacecraft.paint.bad_finish", "Unknown finish: %s", "Finition inconnue : %s");
		text(builder, "command.spacecraft.paint.too_big", "Area too large: %s blocks at most", "Zone trop grande : %s blocs au plus");
		text(builder, "gui.spacecraft.paint.title", "Paint gun", "Pistolet à peinture");
		text(builder, "gui.spacecraft.paint.field.hex", "HEX", "HEX");
		text(builder, "gui.spacecraft.paint.field.hex.name", "Color code (#RRGGBB)", "Code de la couleur (#RRGGBB)");
		text(builder, "gui.spacecraft.paint.field.red", "R", "R");
		text(builder, "gui.spacecraft.paint.field.red.name", "Red (0 to 255)", "Rouge (0 à 255)");
		text(builder, "gui.spacecraft.paint.field.green", "G", "V");
		text(builder, "gui.spacecraft.paint.field.green.name", "Green (0 to 255)", "Vert (0 à 255)");
		text(builder, "gui.spacecraft.paint.field.blue", "B", "B");
		text(builder, "gui.spacecraft.paint.field.blue.name", "Blue (0 to 255)", "Bleu (0 à 255)");
		text(builder, "gui.spacecraft.paint.field.hue", "H", "T");
		text(builder, "gui.spacecraft.paint.field.hue.name", "Hue (0 to 360)", "Teinte (0 à 360)");
		text(builder, "gui.spacecraft.paint.field.saturation", "S", "S");
		text(builder, "gui.spacecraft.paint.field.saturation.name", "Saturation (0 to 100)", "Saturation (0 à 100)");
		text(builder, "gui.spacecraft.paint.field.value", "V", "L");
		text(builder, "gui.spacecraft.paint.field.value.name", "Brightness (0 to 100)", "Luminosité (0 à 100)");
		text(builder, "gui.spacecraft.paint.square", "Saturation and brightness", "Saturation et luminosité");
		text(builder, "gui.spacecraft.paint.swap", "Swap (X)", "Échanger (X)");
		text(builder, "gui.spacecraft.paint.eraser", "Eraser", "Gomme");
		text(builder, "gui.spacecraft.paint.eraser.tooltip", "Removes paint. Picking a color or a finish turns it off.",
			"Retire la peinture. Choisir une couleur ou une finition la quitte.");
		text(builder, "gui.spacecraft.paint.copy", "Copy", "Copier");
		text(builder, "gui.spacecraft.paint.copy.tooltip", "Copy the color (Ctrl+C)", "Copier la couleur (Ctrl+C)");
		text(builder, "gui.spacecraft.paint.paste", "Paste", "Coller");
		text(builder, "gui.spacecraft.paint.paste.tooltip", "Paste a #RRGGBB color (Ctrl+V)", "Coller une couleur #RRGGBB (Ctrl+V)");
		text(builder, "gui.spacecraft.paint.copied", "Color copied: %s", "Couleur copiée : %s");
		text(builder, "gui.spacecraft.paint.clipboard_invalid", "No color in the clipboard (#RRGGBB expected)",
			"Pas de couleur dans le presse-papiers (#RRGGBB attendu)");
		text(builder, "gui.spacecraft.paint.primary", "Main color: %s", "Couleur principale : %s");
		text(builder, "gui.spacecraft.paint.secondary", "Secondary color: %s", "Couleur secondaire : %s");
		text(builder, "gui.spacecraft.paint.secondary.swap", "Click: swap", "Clic : échanger");
		text(builder, "gui.spacecraft.paint.before", "Before: %s", "Avant : %s");
		text(builder, "gui.spacecraft.paint.before.restore", "Click: restore", "Clic : la reprendre");
		text(builder, "gui.spacecraft.paint.after", "Now: %s", "Maintenant : %s");
		text(builder, "gui.spacecraft.paint.saved", "Saved colors", "Couleurs enregistrées");
		text(builder, "gui.spacecraft.paint.recent", "Recent", "Récentes");
		text(builder, "gui.spacecraft.paint.slot.take", "Click: use this color", "Clic : prendre cette couleur");
		text(builder, "gui.spacecraft.paint.slot.store", "Right-click: save the current color here",
			"Clic droit : enregistrer ici la couleur en cours");
		text(builder, "gui.spacecraft.paint.slot.clear", "Shift + click: empty this slot", "Maj + clic : vider la case");
		text(builder, "gui.spacecraft.paint.slot.fill", "Click: save the current color here", "Clic : enregistrer ici la couleur en cours");
		text(builder, "gui.spacecraft.paint.finish", "Finish", "Finition");
		text(builder, "gui.spacecraft.paint.hint", "Sneak + right-click a block: copy its paint. %s: close.",
			"Accroupi + clic droit sur un bloc : copier sa peinture. %s : fermer.");
	}

	/** Construction façon SE (P4) : outils, paliers, HUD, palette, touches, messages et commandes. */
	private void constructionTexts(TranslationBuilder builder) {
		item(builder, ModItems.WELDER, "Welder", "Soudeuse");
		item(builder, ModItems.GRINDER, "Grinder", "Meuleuse");
		item(builder, ModItems.HAND_DRILL, "Hand Drill", "Foreuse à main");
		item(builder, ModItems.CONSTRUCTION_TOOL, "Construction Tool", "Outil de construction");
		// Raccourcis de construction (barre d'action, palette G) : jamais de vrais objets.
		item(builder, ModItems.CONSTRUCTION_SHORTCUT, "Construction Shortcut", "Raccourci de construction");
		text(builder, ConstructionShortcutItem.NAMED_KEY, "Construction Shortcut: %s", "Raccourci de construction : %s");

		text(builder, "stage.spacecraft.complete", "Complete", "Complet");
		text(builder, "stage.spacecraft.partial", "Under construction", "En construction");
		text(builder, "stage.spacecraft.damaged", "Damaged", "Endommagé");
		text(builder, "stage.spacecraft.frame", "Frame", "Squelette");

		text(builder, "key.spacecraft.construction_palette", "Construction palette", "Palette de construction");
		// Rotation à la Space Engineers (ARMOR_SHAPES_DESIGN) : un quart de tour par touche, axes relatifs à la vue.
		text(builder, "key.spacecraft.rotate_yaw_plus", "Block: turn right", "Bloc : tourner à droite");
		text(builder, "key.spacecraft.rotate_yaw_minus", "Block: turn left", "Bloc : tourner à gauche");
		text(builder, "key.spacecraft.rotate_pitch_plus", "Block: tip up", "Bloc : basculer vers le haut");
		text(builder, "key.spacecraft.rotate_pitch_minus", "Block: tip down", "Bloc : basculer vers le bas");
		text(builder, "key.spacecraft.rotate_roll_plus", "Block: roll left", "Bloc : pencher à gauche");
		text(builder, "key.spacecraft.rotate_roll_minus", "Block: roll right", "Bloc : pencher à droite");
		text(builder, "key.spacecraft.rotate_auto", "Block: auto orientation", "Bloc : orientation auto");
		text(builder, "key.spacecraft.projection_layer_up", "Projection: layer up", "Projection : couche du dessus");
		text(builder, "key.spacecraft.projection_layer_down", "Projection: layer down", "Projection : couche du dessous");
		text(builder, "key.spacecraft.projection_layer_mode", "Projection: layer display", "Projection : affichage par couches");

		text(builder, "hud.spacecraft.construction.integrity", "Integrity %s", "Intégrité %s");
		text(builder, "hud.spacecraft.construction.functional", "functional", "fonctionnel");
		text(builder, "hud.spacecraft.construction.not_functional", "not functional (min %s)", "non fonctionnel (seuil %s)");
		text(builder, "hud.spacecraft.construction.components", "Components", "Composants");
		text(builder, "hud.spacecraft.construction.recoverable", "Recoverable", "Récupérable");
		text(builder, "hud.spacecraft.construction.inventory", "inv. %s", "inv. %s");
		text(builder, "hud.spacecraft.construction.waiting", "reading…", "lecture…");
		text(builder, "hud.spacecraft.construction.no_selection", "No block selected", "Aucun bloc sélectionné");
		text(builder, "hud.spacecraft.construction.facing", "Front: %s", "Face avant : %s");
		text(builder, "hud.spacecraft.construction.facing_roll", "Front: %s, rotation %s", "Face avant : %s, rotation %s");
		text(builder, "hud.spacecraft.construction.cost", "Full cost", "Coût complet");
		text(builder, "hud.spacecraft.construction.ready", "Frame: 1 × %s", "Squelette : 1 × %s");
		text(builder, "hud.spacecraft.construction.hint", "%s: palette", "%s : palette");
		text(builder, "hud.spacecraft.construction.hint.rotation", "%s: auto · %s: palette", "%s : auto · %s : palette");

		text(builder, "gui.spacecraft.palette.title", "Construction palette", "Palette de construction");
		text(builder, "gui.spacecraft.palette.hint", "Click: select · 1–9: shortcut · G or Esc: close",
			"Clic : sélectionner · 1–9 : raccourci · G ou Échap : fermer");
		text(builder, "gui.spacecraft.palette.toolbar", "Toolbar", "Barre d'action");
		text(builder, "gui.spacecraft.palette.toolbar.hint", "Drag here: shortcut · out or right-click: remove",
			"Glisser ici : raccourci · dehors ou clic droit : retirer");
		text(builder, "gui.spacecraft.palette.toolbar.need_tool", "Shortcuts need a construction tool in the inventory",
			"Il faut un outil de construction dans l'inventaire");
		text(builder, "gui.spacecraft.palette.toolbar.shortcut", "Drag: move · out or right-click: remove",
			"Glisser : déplacer · dehors ou clic droit : retirer");
		text(builder, "gui.spacecraft.palette.toolbar.item", "Item: moved to the inventory if a shortcut takes its place",
			"Objet : rangé dans l'inventaire si un raccourci prend sa place");
		text(builder, "gui.spacecraft.palette.hint.shapes", "Rotate: %1$s/%2$s · %3$s/%4$s · %5$s/%6$s · auto: %7$s",
			"Tourner : %1$s/%2$s · %3$s/%4$s · %5$s/%6$s · auto : %7$s");
		text(builder, "gui.spacecraft.palette.shapes", "Click: show or hide the shapes", "Clic : afficher ou masquer les formes");
		text(builder, "gui.spacecraft.palette.variants", "Shapes", "Formes");
		text(builder, "hud.spacecraft.construction.orientation", "Orientation: %s", "Orientation : %s");
		text(builder, "hud.spacecraft.construction.orientation.forced", "forced", "imposée");
		text(builder, "gui.spacecraft.palette.category.armor", "Armor", "Armure");
		text(builder, "gui.spacecraft.palette.category.logistics", "Logistics", "Logistique");
		text(builder, "gui.spacecraft.palette.category.production", "Production", "Production");
		text(builder, "gui.spacecraft.palette.category.energy", "Energy", "Énergie");
		text(builder, "gui.spacecraft.palette.category.life_support", "Life support", "Survie");
		text(builder, "gui.spacecraft.palette.category.ship", "Ship", "Vaisseau");
		text(builder, "gui.spacecraft.palette.mass", "Weight: %s", "Poids : %s");
		text(builder, "gui.spacecraft.palette.output", "Max power output: %s", "Production max : %s");
		text(builder, "gui.spacecraft.palette.discharge", "Max discharge: %s", "Décharge max : %s");
		text(builder, "gui.spacecraft.palette.weld_time", "Weld time: %s s", "Soudure : %s s");
		text(builder, "gui.spacecraft.palette.critical", "Functional from %s", "Fonctionnel à partir de %s");

		message(builder, "construction.missing", "Missing component: %s", "Composant manquant : %s");
		message(builder, "construction.no_component", "A frame needs 1 × %s", "Il faut 1 × %s pour le squelette");
		message(builder, "construction.not_functional", "Not functional (integrity %s, threshold %s)",
			"Non fonctionnel (intégrité %s, seuil %s)");
		message(builder, "construction.inventory_full", "Inventory full: grinding stopped", "Inventaire plein : meulage arrêté");
		message(builder, "tool.no_energy", "Suit out of energy: tool stopped", "Combinaison à court d'énergie : outil arrêté");
		message(builder, "construction.cannot_place", "Cannot place a frame here", "Impossible de poser un squelette ici");
		message(builder, "construction.complete", "%s complete", "%s terminé");
		message(builder, "construction.selected", "Selected: %s (%s)", "Sélection : %s (%s)");
		message(builder, "shortcut.need_tool", "A construction tool in the inventory is needed to create a shortcut",
			"Il faut un outil de construction dans l'inventaire pour créer un raccourci");
		message(builder, "shortcut.inventory_full", "Inventory full: nowhere to put %s", "Inventaire plein : impossible de ranger %s");
		message(builder, "shortcut.too_fast", "Too many shortcut changes: wait a moment", "Trop de changements de raccourcis : patientez un instant");
		message(builder, "construction.facing.auto", "auto", "auto");
		message(builder, "construction.facing.north", "north", "nord");
		message(builder, "construction.facing.east", "east", "est");
		message(builder, "construction.facing.south", "south", "sud");
		message(builder, "construction.facing.west", "west", "ouest");
		message(builder, "construction.facing.up", "up", "haut");
		message(builder, "construction.facing.down", "down", "bas");
		message(builder, "construction.facing.forced", "forced orientation", "orientation imposée");
		message(builder, "construction.rotation.impossible", "%s cannot turn about this axis", "%s ne peut pas tourner autour de cet axe");
		message(builder, "construction.rotation.none", "%s has no orientation to choose", "%s n'a pas d'orientation à choisir");

		text(builder, "command.spacecraft.armor.legacy.report",
			"%s (straight %s, outer corners %s, inner corners %s; waterlogged, water lost: %s; construction entries kept: %s; airtight full faces "
				+ "changed: %s; stepped sides become slanted: check the rooms next to them)",
			"%s (droites %s, angles extérieurs %s, angles intérieurs %s ; immergées, eau perdue : %s ; entrées de construction gardées : %s ; "
				+ "faces étanches pleines changées : %s ; les flancs en marches deviennent inclinés : vérifiez les pièces voisines)");
		text(builder, "command.spacecraft.armor.legacy.count", "Legacy slopes within %s blocks of %s (loaded chunks): %s",
			"Anciennes pentes à moins de %s blocs de %s (chunks chargés) : %s");
		text(builder, "command.spacecraft.armor.legacy.ship_count", "Ship %s: %s", "Vaisseau %s : %s");
		text(builder, "command.spacecraft.armor.legacy.ship_skipped", "Ship %s: unreadable or without grid, skipped",
			"Vaisseau %s : illisible ou sans grille, ignoré");
		text(builder, "command.spacecraft.armor.legacy.confirm", "Irreversible. To convert within %s s: %s",
			"Irréversible. Pour convertir dans les %s s : %s");
		text(builder, "command.spacecraft.armor.legacy.bad_token", "Invalid or expired confirmation (other source, centre, radius or ship): run the count again",
			"Confirmation invalide ou périmée (autre source, centre, rayon ou vaisseau) : relancez le comptage");
		text(builder, "command.spacecraft.armor.legacy.needs_center", "From the console, give the centre: count <radius> <x> <y> <z>",
			"Depuis la console, donnez le centre : count <rayon> <x> <y> <z>");
		text(builder, "command.spacecraft.armor.legacy.converted", "Legacy slopes converted: %s", "Anciennes pentes converties : %s");
		text(builder, "command.spacecraft.armor.legacy.no_ship", "No loaded ship %s in this dimension", "Aucun vaisseau chargé %s dans cette dimension");
		text(builder, "command.spacecraft.construction.none", "No constructible block at %s, %s, %s",
			"Aucun bloc constructible en %s, %s, %s");
		text(builder, "command.spacecraft.construction.removed", "The block is gone", "Le bloc n'existe plus");
		text(builder, "command.spacecraft.construction.info", "%s (%s): %s/%s units, integrity %s/%s (%s, threshold %s), %s",
			"%s (%s) : %s/%s unités, intégrité %s/%s (%s, seuil %s), %s");
		text(builder, "command.spacecraft.construction.functional", "functional", "fonctionnel");
		text(builder, "command.spacecraft.construction.not_functional", "not functional", "non fonctionnel");
	}

	/** États de mouvement des vaisseaux et commandes de garage et d'ancrage. */
	private void shipMotionMessages(TranslationBuilder builder) {
		message(builder, "ship.motion", "Motion: %s, %s contact point(s)", "Mouvement : %s, %s point(s) de contact");
		message(builder, "ship.motion.active", "awake", "éveillé");
		message(builder, "ship.motion.asleep", "asleep", "endormi");
		message(builder, "ship.motion.parked", "parked", "garé");
		message(builder, "ship.motion.anchored", "anchored (station)", "ancré (station)");
		message(builder, "ship.motion.frozen", "frozen (unloaded area ahead)", "gelé (zone non chargée sur sa route)");
		message(builder, "ship.motion.below_world", "stopped below the world", "arrêté sous le monde");
		message(builder, "ship.parked", "Ship %s parked", "Vaisseau %s garé");
		message(builder, "ship.unparked", "Ship %s released", "Vaisseau %s libéré");
		message(builder, "ship.anchored", "Ship %s anchored: it is now a static station", "Vaisseau %s ancré : c'est désormais une station immobile");
		message(builder, "ship.unanchored", "Ship %s is no longer anchored", "Vaisseau %s désancré");
		message(builder, "ship.is_anchored", "Ship %s is anchored: release it first with /spacecraft ship anchor %1$s off",
			"Le vaisseau %s est ancré : libérez-le d'abord avec /spacecraft ship anchor %1$s off");
	}

	/** Touches, HUD et messages du pilotage (P2b). */
	private void pilotTexts(TranslationBuilder builder) {
		text(builder, "key.category.spacecraft.main", "SpaceCraft", "SpaceCraft");
		text(builder, "key.spacecraft.ship_down", "Move down (ship, jetpack)", "Descendre (vaisseau, jetpack)");
		text(builder, "key.spacecraft.roll_left", "Roll left", "Roulis à gauche");
		text(builder, "key.spacecraft.roll_right", "Roll right", "Roulis à droite");
		text(builder, "key.spacecraft.inventory", "Inventory (also rolling)", "Inventaire (même en roulis)");
		text(builder, "key.spacecraft.dampeners", "Inertial dampeners", "Amortisseurs inertiels");
		text(builder, "key.spacecraft.helmet", "Helmet (toggle)", "Casque (bascule)");
		text(builder, "key.spacecraft.jetpack", "Jetpack (toggle)", "Jetpack (bascule)");
		text(builder, "key.spacecraft.hud_toggle", "Hide mod interface", "Masquer l'interface du mod");
		message(builder, "hud.hidden", "Mod interfaces hidden", "Interfaces du mod masquées");
		message(builder, "hud.shown", "Mod interfaces shown", "Interfaces du mod affichées");
		message(builder, "hud.hidden_reminder", "Mod interfaces hidden (%s to show them)", "Interfaces du mod masquées (%s pour les afficher)");

		// Menu Options : bouton (trois points, comme ses voisins vanilla) et page « Options de SpaceCraft ».
		text(builder, "options.spacecraft.button", "SpaceCraft...", "SpaceCraft...");
		text(builder, "options.spacecraft.title", "SpaceCraft Options", "Options de SpaceCraft");
		text(builder, "options.spacecraft.same_as_minecraft", "Same as Minecraft", "Comme Minecraft");
		text(builder, "options.spacecraft.screen_scale", "Mod Screen Scale", "Taille des écrans du mod");
		text(builder, "options.spacecraft.screen_scale.tooltip",
			"Size of the mod's screens: terminal, machines, block settings, this page... A screen too large for the window shrinks until it fits. "
				+ "The GPS and Group tabs keep Minecraft's scale, like the inventory they extend.",
			"Pour le terminal, les machines, les réglages des blocs, cette page... Un écran trop grand pour la fenêtre est réduit "
				+ "jusqu'à y tenir. Les onglets GPS et Groupe gardent la taille de l'inventaire, qu'ils prolongent.");
		text(builder, "options.spacecraft.hud_scale", "Mod HUD Scale", "Taille du HUD du mod");
		text(builder, "options.spacecraft.hud_scale.tooltip",
			"Size of what the mod draws over the game: suit and ship panels, GPS markers, alerts, hints near the crosshair. "
				+ "The station toolbar keeps Minecraft's scale, like the hotbar it replaces.",
			"Taille de ce que le mod dessine par-dessus le jeu : panneaux de la combinaison et du vaisseau, marqueurs GPS, alertes, "
				+ "indications près du réticule. La barre d'outils du poste garde la taille de la barre rapide, qu'elle remplace.");

		text(builder, "hud.spacecraft.ship.title", "SHIP", "VAISSEAU");
		text(builder, "hud.spacecraft.ship.speed", "Speed", "Vitesse");
		text(builder, "hud.spacecraft.ship.altitude", "Altitude", "Altitude");
		text(builder, "hud.spacecraft.ship.dampeners", "Dampeners", "Amortisseurs");
		text(builder, "hud.spacecraft.ship.on", "ON", "ACTIFS");
		text(builder, "hud.spacecraft.ship.off", "OFF", "COUPÉS");
		text(builder, "hud.spacecraft.ship.thrust", "Thrust", "Poussée");
		text(builder, "hud.spacecraft.ship.energy", "Energy", "Énergie");
		text(builder, "hud.spacecraft.ship.power", "Thruster power", "Alim. propulsion");
		text(builder, "hud.spacecraft.ship.mass", "Mass", "Masse");
		text(builder, "hud.spacecraft.ship.gravity", "Gravity", "Gravité");
		text(builder, "hud.spacecraft.ship.hydrogen", "Hydrogen", "Hydrogène");
		text(builder, "hud.spacecraft.ship.status", "Status", "État");
		text(builder, "hud.spacecraft.ship.waiting", "waiting…", "en attente…");
		text(builder, "hud.spacecraft.ship.in_control", "in control", "aux commandes");
		text(builder, "hud.spacecraft.ship.passenger", "passenger", "passager");

		message(builder, "cockpit.occupied", "This cockpit is occupied", "Ce poste de pilotage est occupé");
		message(builder, "pilot_seat.occupied", "This pilot seat is occupied", "Ce siège de pilotage est occupé");
		message(builder, "passenger_seat.occupied", "This passenger seat is occupied", "Ce siège passager est occupé");
		message(builder, "passenger_cabin.occupied", "This passenger cabin is occupied", "Cette cabine passager est occupée");
		message(builder, "seat.no_headroom", "Not enough headroom to sit: clear the block above the seat",
			"Pas la place de s'asseoir : libérez la case au-dessus du siège");
		message(builder, "seat.cannot_sit", "You can't sit down right now", "Impossible de s'asseoir pour l'instant");
		message(builder, "furnace.unreadable", "This furnace's data can't be read: it won't open", "Données de ce four illisibles : il ne s'ouvre pas");
		// Maj sans place de sortie libre (monde, autre vaisseau, poste encastré) : le joueur reste assis (SeatExits).
		message(builder, "seat.no_exit", "No free place to stand up: clear the space around the seat or turn the ship upright",
			"Aucune place libre pour descendre : dégagez les abords du poste ou redressez le vaisseau");
		// Postes réservés à l'équipage (2026-12-05) : occupant qui n'en fait plus partie, levé du poste.
		message(builder, "seat.crew_only", "This seat belongs to %s and their group: you get up",
			"Ce poste appartient à %s et à son groupe : vous vous levez");
		// Même cas sans place à bord pour se lever (la sortie serait dehors) : gardé assis, sans commandes.
		message(builder, "seat.crew_only_stay",
			"This seat belongs to %s and their group: no room to stand up aboard, you stay seated without the controls",
			"Ce poste appartient à %s et à son groupe : pas de place pour vous lever à bord, vous restez assis sans les commandes");
		// Siège de commande d'une grille du monde (non assemblée) : assis, sans pilotage.
		text(builder, "hud.spacecraft.seat.title", "SEAT", "SIÈGE");
		text(builder, "hud.spacecraft.seat.piloting", "Flight", "Pilotage");
		text(builder, "hud.spacecraft.seat.not_a_ship", "grid not assembled", "grille non assemblée");
		text(builder, "hud.spacecraft.seat.passenger", "passenger seat", "siège passager");
		text(builder, "hud.spacecraft.seat.toolbar", "Toolbar", "Barre d'outils");
		text(builder, "hud.spacecraft.seat.terminal", "Terminal", "Terminal");
		text(builder, "hud.spacecraft.seat.stand_up", "Stand up", "Se lever");
	}

	/** Survie spatiale (P5) : combinaison, HUD, alertes, gaz, stations, réapparition, commandes et mort. */
	private void survivalTexts(TranslationBuilder builder) {
		text(builder, "gas.spacecraft.oxygen", "Oxygen", "Oxygène");
		text(builder, "gas.spacecraft.hydrogen", "Hydrogen", "Hydrogène");

		text(builder, "hud.spacecraft.suit.title", "SUIT", "COMBINAISON");
		text(builder, "hud.spacecraft.suit.energy", "Energy", "Énergie");
		text(builder, "hud.spacecraft.suit.oxygen", "O2", "O2");
		text(builder, "hud.spacecraft.suit.hydrogen", "H2", "H2");
		text(builder, "hud.spacecraft.suit.health", "Health", "Santé");
		text(builder, "hud.spacecraft.suit.helmet", "Helmet", "Casque");
		text(builder, "hud.spacecraft.suit.jetpack", "Jetpack", "Jetpack");
		text(builder, "hud.spacecraft.suit.dampeners", "Dampeners", "Amortisseurs");
		text(builder, "hud.spacecraft.suit.environment", "Environment", "Environnement");
		text(builder, "hud.spacecraft.suit.gravity", "Gravity", "Gravité");
		text(builder, "hud.spacecraft.suit.closed", "CLOSED", "FERMÉ");
		text(builder, "hud.spacecraft.suit.open", "OPEN", "OUVERT");
		text(builder, "hud.spacecraft.suit.active", "ON", "ACTIF");
		text(builder, "hud.spacecraft.suit.inactive", "OFF", "INACTIF");
		text(builder, "hud.spacecraft.suit.starved", "NO FUEL", "À SEC");
		text(builder, "hud.spacecraft.suit.on", "ON", "MARCHE");
		text(builder, "hud.spacecraft.suit.off", "OFF", "ARRÊT");
		text(builder, "hud.spacecraft.suit.relative", "RELATIVE", "RELATIFS");
		text(builder, "hud.spacecraft.suit.breathable", "Breathable", "Respirable");
		text(builder, "hud.spacecraft.suit.unbreathable", "Unbreathable", "Irrespirable");
		text(builder, "hud.spacecraft.suit.vacuum", "Vacuum", "Vide");

		text(builder, "hud.spacecraft.alert.asphyxia", "SUFFOCATING", "ASPHYXIE");
		text(builder, "hud.spacecraft.alert.oxygen_critical", "OXYGEN CRITICAL", "OXYGÈNE CRITIQUE");
		text(builder, "hud.spacecraft.alert.unbreathable", "UNBREATHABLE ATMOSPHERE · HELMET (J)", "ATMOSPHÈRE IRRESPIRABLE · CASQUE (J)");
		text(builder, "hud.spacecraft.alert.hydrogen_empty", "HYDROGEN DEPLETED", "HYDROGÈNE ÉPUISÉ");
		text(builder, "hud.spacecraft.alert.energy_critical", "ENERGY CRITICAL", "ÉNERGIE CRITIQUE");
		text(builder, "hud.spacecraft.alert.room_depressurized", "ROOM DEPRESSURIZED", "PIÈCE DÉPRESSURISÉE");
		text(builder, "hud.spacecraft.alert.oxygen_low", "Oxygen low", "Oxygène bas");
		text(builder, "hud.spacecraft.alert.hydrogen_low", "Hydrogen low", "Hydrogène bas");
		text(builder, "hud.spacecraft.alert.energy_low", "Energy low", "Énergie basse");

		text(builder, "tooltip.spacecraft.gas_bottle", "%s / %s L", "%s / %s L");
		message(builder, "gas_tank", "%s: %s", "%s : %s");
		message(builder, "gas_bottle.filled", "%s bottle: %s", "Bouteille (%s) : %s");
		message(builder, "hydrogen_engine.on", "Hydrogen engine ON (output %s, buffer %s)", "Moteur à hydrogène EN MARCHE (sortie %s, tampon %s)");
		message(builder, "hydrogen_engine.off", "Hydrogen engine OFF (buffer %2$s)", "Moteur à hydrogène ARRÊTÉ (tampon %2$s)");
		message(builder, "respawn.linked", "Respawn point set: %s", "Point de réapparition défini : %s");
		message(builder, "respawn.linked_ship", "Respawn point set aboard the ship: %s", "Point de réapparition défini à bord : %s");
		message(builder, "respawn.no_power", "Warning: this station has no power or is out of order. If it still is when you die, the point will be lost.",
			"Attention : cette station est sans énergie ou hors service. Si elle l'est encore à votre mort, le point sera perdu.");
		message(builder, "respawn.no_room", "Clear the space in front of the station first", "Dégagez d'abord l'espace devant la station");
		message(builder, "respawn.unavailable", "This block cannot be a respawn point", "Ce bloc ne peut pas servir de point de réapparition");
		message(builder, "respawn.lost", "Your respawn station is unavailable", "Votre station de réapparition est indisponible");
		// Droit revu à la mort et à la réapparition (audit du 2026-12-05, 2.H2).
		message(builder, "respawn.revoked", "Respawn link broken: you no longer have access to that station",
			"Lien de réapparition rompu : vous n'avez plus accès à cette station");
		// Place autour de la station bloquée à bord (audit du 2026-12-05, 1.H2, cinquième passage) : point d'apparition du monde.
		message(builder, "respawn.blocked", "No free room around your respawn station aboard: you respawn at the world spawn",
			"Aucune place libre autour de votre station de réapparition à bord : vous réapparaissez au point d'apparition du monde");

		text(builder, "gui.spacecraft.generator.status.no_ice", "Waiting for ice", "En attente de glace");
		text(builder, "gui.spacecraft.generator.status.no_power", "Waiting for power", "En attente d'énergie");
		text(builder, "gui.spacecraft.generator.status.working", "Electrolysis in progress", "Électrolyse en cours");
		text(builder, "gui.spacecraft.generator.status.full", "Tanks full", "Réservoirs pleins");
		text(builder, "gui.spacecraft.generator.no_tank", "no tank", "aucun réservoir");
		text(builder, "gui.spacecraft.generator.buffers", "Buffers: O2 %s · H2 %s", "Tampons : O2 %s · H2 %s");
		text(builder, "gui.spacecraft.generator.ice", "Ice reserve: %s", "Réserve de glace : %s");
		text(builder, "gui.spacecraft.generator.bottles", "Bottles", "Bouteilles");
		text(builder, "gui.spacecraft.medical.powered", "Powered", "Alimentée");
		text(builder, "gui.spacecraft.medical.unpowered", "No power", "Pas d'énergie");
		text(builder, "gui.spacecraft.medical.stopped", "Switched off or damaged", "À l'arrêt ou endommagée");
		text(builder, "gui.spacecraft.medical.too_far", "Come closer (3 blocks)", "Approchez-vous (3 blocs)");
		text(builder, "gui.spacecraft.medical.treating", "Treatment in progress", "Soin en cours");
		text(builder, "gui.spacecraft.medical.ready", "Ready", "Prête");
		text(builder, "gui.spacecraft.medical.gas", "%s available: %s", "%s disponible : %s");
		text(builder, "gui.spacecraft.medical.no_room", "Clear the space in front of the station", "Dégagez l'espace devant la station");
		text(builder, "gui.spacecraft.medical.linked", "This is your respawn point", "C'est votre point de réapparition");
		text(builder, "gui.spacecraft.respawn.set", "Set as respawn point", "Définir comme point de réapparition");
		text(builder, "gui.spacecraft.respawn.short", "Respawn", "Réapparition");

		text(builder, "command.spacecraft.gas.fill", "%s: %s tank(s) full within %s blocks (%s added)",
			"%s : %s réservoir(s) plein(s) à %s blocs ou moins (%s ajoutés)");
		text(builder, "command.spacecraft.gas.fill_none", "%s: no finished tank within %s blocks",
			"%s : aucun réservoir terminé à %s blocs ou moins");
		text(builder, "command.spacecraft.gas.none", "No gas tank at %s, %s, %s", "Aucun réservoir de gaz en %s, %s, %s");
		text(builder, "command.spacecraft.gas.set", "Gas at %s, %s, %s set to %s L", "Gaz en %s, %s, %s fixé à %s L");

		text(builder, "death.attack.spacecraft.asphyxiation", "%1$s suffocated", "%1$s a suffoqué");
		text(builder, "death.attack.spacecraft.asphyxiation.player", "%1$s suffocated while fighting %2$s", "%1$s a suffoqué en combattant %2$s");
	}

	/** Dimension espace, son biome, la commande d'accès et le lit. */
	private void spaceTexts(TranslationBuilder builder) {
		text(builder, "dimension.spacecraft.space", "Space", "Espace");
		text(builder, "biome.spacecraft.space", "Asteroid Field", "Champ d'astéroïdes");
		text(builder, "command.spacecraft.space.arrived", "Sent %s player(s) to the %s dimension", "%s joueur(s) envoyé(s) dans la dimension %s");
		text(builder, "command.spacecraft.space.returned", "Sent %s player(s) back to their spawn point",
			"%s joueur(s) renvoyé(s) à leur point de réapparition");
		text(builder, "command.spacecraft.space.unavailable", "The space dimension is not loaded (missing data pack?)",
			"La dimension Espace n'est pas chargée (pack de données manquant ?)");
		text(builder, "command.spacecraft.space.slice.arrived", "Sent %s player(s) to space slice %s (%s)",
			"%s joueur(s) envoyé(s) dans la tranche %s de l'espace (%s)");
		text(builder, "command.spacecraft.space.slice.missing", "Space slice %s does not exist (slices %s to %s)",
			"La tranche %s de l'espace n'existe pas (tranches de %s à %s)");
		message(builder, "space.no_sleep", "You can't sleep in space, but your respawn point is set",
			"Impossible de dormir dans l'espace, mais le point de réapparition est enregistré");
		// Cultures de l'espace (SpaceGrowth, mixin C21c) : poudre d'os refusée hors d'une pièce respirable.
		message(builder, "space.no_air_to_grow", "Not enough air to grow: plants need a pressurized room",
			"Pas assez d'air pour pousser : il faut une pièce pressurisée");
		message(builder, "space.no_growth_underwater", "Plants under water never grow in space, even in a pressurized room",
			"Une plante sous l'eau ne pousse jamais dans l'espace, même dans une pièce pressurisée");
	}

	/** Écrans, messages et commandes. */
	private void interfaceTexts(TranslationBuilder builder) {
		text(builder, "gui.spacecraft.power.idle", "Standby", "En veille");
		text(builder, "gui.spacecraft.power.none", "NO POWER", "PAS D'ÉNERGIE");
		text(builder, "gui.spacecraft.power.supplied", "%s · %s", "%s · %s");
		text(builder, "gui.spacecraft.status.assembling", "Assembling %s", "Assemblage %s");
		text(builder, "gui.spacecraft.status.refining", "Refining %s", "Raffinage %s");
		text(builder, "gui.spacecraft.status.missing", "Missing ingredients", "Ingrédients manquants");
		text(builder, "gui.spacecraft.status.blocked", "Output full", "Sortie pleine");
		text(builder, "gui.spacecraft.status.no_power", "Waiting for power", "En attente d'énergie");
		text(builder, "gui.spacecraft.status.queue_empty", "Queue empty", "File vide");
		text(builder, "gui.spacecraft.status.waiting_ore", "Waiting for ore", "En attente de minerai");
		text(builder, "gui.spacecraft.recipe.hint", "Click: +1 · Shift-click: +10", "Clic : +1 · Maj+clic : +10");
		text(builder, "gui.spacecraft.recipe.time", "%s s per unit", "%s s par unité");
		text(builder, "gui.spacecraft.queue.hint", "Click: −1 · Shift-click: remove", "Clic : −1 · Maj+clic : retirer");

		text(builder, "gui.spacecraft.grid.unknown", "Grid: waiting for data…", "Grille : en attente…");
		text(builder, "gui.spacecraft.grid.short", "Grid %s · %s stored", "Grille %s · stock %s");
		text(builder, "gui.spacecraft.grid.title", "Grid #%s · %s blocks", "Grille n°%s · %s blocs");
		text(builder, "gui.spacecraft.grid.production", "Production: %s / %s", "Production : %s / %s");
		text(builder, "gui.spacecraft.grid.consumption", "Consumption: %s / %s", "Consommation : %s / %s");
		text(builder, "gui.spacecraft.grid.stored", "Stored: %s", "Stock : %s");

		text(builder, "gui.spacecraft.battery.tab.battery", "Battery", "Batterie");
		text(builder, "gui.spacecraft.battery.tab.grid", "Grid", "Grille");
		text(builder, "gui.spacecraft.battery.stored", "Charge: %s", "Charge : %s");
		text(builder, "gui.spacecraft.battery.charging", "Charging: %s", "En charge : %s");
		text(builder, "gui.spacecraft.battery.discharging", "Discharging: %s", "En décharge : %s");
		text(builder, "gui.spacecraft.battery.idle", "Idle", "Au repos");
		text(builder, "gui.spacecraft.battery.limits", "Max in %s · out %s", "Max entrée %s · sortie %s");
		text(builder, "gui.spacecraft.battery.time_full", "Full in %s", "Pleine dans %s");
		text(builder, "gui.spacecraft.battery.time_empty", "Empty in %s", "Vide dans %s");
		text(builder, "gui.spacecraft.duration.hours", "%s h %s min", "%s h %s min");
		text(builder, "gui.spacecraft.duration.minutes", "%s min", "%s min");

		text(builder, "priority.spacecraft.life_support", "Life support", "Survie");
		text(builder, "priority.spacecraft.defense", "Defense", "Défense");
		text(builder, "priority.spacecraft.thrusters", "Thrusters", "Propulsion");
		text(builder, "priority.spacecraft.utility", "Utility", "Utilitaires");
		text(builder, "priority.spacecraft.factory", "Factory", "Usines");
		text(builder, "priority.spacecraft.charging", "Charging", "Recharge");

		text(builder, "message.spacecraft.solar_panel", "Solar panel: %s / %s (%s)", "Panneau solaire : %s / %s (%s)");
		text(builder, "tooltip.spacecraft.battery.charge", "Charge: %s (%s)", "Charge : %s (%s)");
		text(builder, "tooltip.spacecraft.battery.limits", "Max in %s · out %s", "Max entrée %s · sortie %s");
		text(builder, "tooltip.spacecraft.solar_panel.output", "Peak output: %s", "Production crête : %s");

		text(builder, "command.spacecraft.grid.none", "No grid at %s, %s, %s", "Aucune grille en %s, %s, %s");
		// Reprise de propriété par un opérateur (audit du 2026-12-05, 2.B6).
		text(builder, "command.spacecraft.owner.none", "No mod block or container at %s, %s, %s", "Aucun bloc du mod ni conteneur en %s, %s, %s");
		text(builder, "command.spacecraft.owner.set", "%s at %s, %s, %s now belongs to %s", "%s en %s, %s, %s appartient désormais à %s");
		text(builder, "command.spacecraft.owner.transferred", "%s block(s) transferred from %s to %s", "%s bloc(s) transféré(s) de %s à %s");
		text(builder, "command.spacecraft.grid.header", "Grid #%s: %s blocks, %s functional, %s conveyor network(s)",
			"Grille n°%s : %s blocs, %s fonctionnels, %s réseau(x) de convoyeurs");
		text(builder, "command.spacecraft.grid.ship_header", "Ship #%s, grid #%s: %s blocks, %s functional, %s conveyor network(s)",
			"Vaisseau n°%s, grille n°%s : %s blocs, %s fonctionnels, %s réseau(x) de convoyeurs");
		text(builder, "command.spacecraft.grid.production", "Production: %s (available %s)", "Production : %s (disponible %s)");
		text(builder, "command.spacecraft.grid.consumption", "Consumption: %s of %s requested", "Consommation : %s sur %s demandés");
		text(builder, "command.spacecraft.grid.storage", "Storage: %s (%s), batteries %s (%s)", "Stock : %s (%s), batteries %s (%s)");
		text(builder, "command.spacecraft.grid.satisfaction", "Satisfaction: %s", "Satisfaction : %s");
		text(builder, "command.spacecraft.grid.no_demand", "no demand", "aucune demande");
		text(builder, "command.spacecraft.grid.truncated", "Grid truncated at the size limit", "Grille tronquée (taille maximale atteinte)");
	}

	/** Messages de l'assemblage, du désassemblage et des commandes {@code /spacecraft ship}. */
	private void shipMessages(TranslationBuilder builder) {
		message(builder, "ship.assemble.success", "Ship assembled: %s blocks, %s kg", "Vaisseau assemblé : %s blocs, %s kg");
		message(builder, "ship.assemble.success_joints", "Ship assembled: %s blocks, %s kg (joint heads: %s, still attached)",
			"Vaisseau assemblé : %s blocs, %s kg (têtes d'articulation : %s, toujours attachées)");
		message(builder, "ship.assemble.not_member", "This block is not part of a grid", "Ce bloc ne fait pas partie d'une grille");
		message(builder, "ship.assemble.too_large", "Too many connected blocks (more than %s)", "Trop de blocs connectés (plus de %s)");
		// Taille maximale d'un vaisseau (réglage ships.max_blocks) : pose, outil de construction, soudure d'une projection.
		message(builder, "ship.too_large_to_grow", "Ship at its maximum size (%s blocks)", "Vaisseau à sa taille maximale (%s blocs)");
		text(builder, "gui.spacecraft.ship_tool.status.ship_size", "Ship at its maximum size", "Vaisseau à sa taille maximale");
		// Case projetée d'un bras d'articulation, dans un mur ou dans un autre vaisseau (P9_DESIGN §9.12).
		text(builder, "gui.spacecraft.ship_tool.status.obstructed", "No room: move the joint", "Place prise : bougez l'articulation");
		text(builder, "gui.spacecraft.ship_tool.status.head_refused", "Head refused: see the joint's screen", "Tête refusée : voir l'écran de l'articulation");
		message(builder, "blueprint.projection_obstructed", "No room here: this block would enter another block. Move the joint",
			"Place prise : ce bloc entrerait dans un autre. Bougez l'articulation");
		message(builder, "ship.assemble.unsupported", "This block cannot be part of a ship: %s at %s", "Ce bloc ne peut pas faire partie d'un vaisseau : %s en %s");
		message(builder, "ship.assemble.failed", "The ship could not be created: the blocks were put back",
			"Le vaisseau n'a pas pu être créé : les blocs ont été remis en place");
		message(builder, "ship.chunk_inactive", "The area at %s is not active (too far from players)",
			"La zone en %s n'est pas active (trop loin des joueurs)");
		message(builder, "ship.no_permission", "You are not allowed to build here", "Vous n'avez pas le droit de construire ici");
		message(builder, "ship.protected", "Protected area at %s", "Zone protégée en %s");
		message(builder, "ship.unreadable", "Ship %s could not be read when loaded: it is frozen (see the server log)",
			"Le vaisseau %s n'a pas pu être lu au chargement : il est figé (voir le journal du serveur)");
		message(builder, "ship.disassemble.success", "Ship converted back to %s blocks", "Vaisseau reconverti en %s blocs");
		message(builder, "ship.disassemble.success_joints", "Ship converted back to %s blocks (joint heads: %s, still attached)",
			"Vaisseau reconverti en %s blocs (têtes d'articulation : %s, toujours attachées)");
		message(builder, "ship.disassemble.moving", "The ship must be stopped first", "Le vaisseau doit d'abord être à l'arrêt");
		message(builder, "ship.disassemble.cannot_rotate", "%s cannot be placed in this orientation: level the ship first",
			"%s ne peut pas être posé dans cette orientation : redressez d'abord le vaisseau");
		message(builder, "ship.disassemble.obstructed", "Space occupied or outside the world at %s", "Emplacement occupé ou hors du monde en %s");
		message(builder, "ship.disassemble.fluid", "A fluid source is in the way at %s", "Une source de fluide gêne en %s");
		message(builder, "ship.disassemble.entity", "%s is in the way at %s", "%s gêne en %s");
		message(builder, "ship.disassemble.partial",
			"Ship converted back to %s blocks, but the contents of %s block(s) could not be restored (see the server log)",
			"Vaisseau reconverti en %s blocs, mais le contenu de %s bloc(s) n'a pas pu être restauré (voir le journal du serveur)");
		message(builder, "ship.not_found", "No ship found", "Aucun vaisseau trouvé");
		message(builder, "ship.restore_failed", "Your ship could not be found: you stay where you are",
			"Votre vaisseau est introuvable : vous restez où vous êtes");
		message(builder, "ship.restore_unsafe", "Your place aboard is out of reach from the ship: you stay where you are",
			"Votre place à bord est hors d'atteinte depuis le vaisseau : vous restez où vous êtes");
		message(builder, "ship.transit_moved", "Your place aboard was blocked on arrival: you were set down on the ship",
			"Votre place à bord était bloquée à l'arrivée : vous avez été reposé sur le vaisseau");
		message(builder, "ship.velocity", "Ship %s: velocity %s m/s", "Vaisseau %s : vitesse %s m/s");
		message(builder, "ship.spin", "Ship %s: angular velocity %s rad/s", "Vaisseau %s : vitesse angulaire %s rad/s");
		message(builder, "ship.stopped", "Ship %s stopped", "Vaisseau %s arrêté");
		message(builder, "ship.deleted", "Ship %s deleted with its contents", "Vaisseau %s supprimé avec son contenu");
		message(builder, "ship.info",
			"Ship %s: %s blocks, %s kg, position %s, center of mass %s, rotation %s, velocity %s m/s, spin %s rad/s, asleep: %s, size %s",
			"Vaisseau %s : %s blocs, %s kg, position %s, centre de masse %s, rotation %s, vitesse %s m/s, rotation %s rad/s, endormi : %s, taille %s");
		message(builder, "ship.list_entry", "#%s in %s at %s (%s blocks)", "n°%s dans %s en %s (%s blocs)");
		message(builder, "ship.owner", "Owner: %s (ship protection %s)", "Propriétaire : %s (protection des vaisseaux %s)");
		message(builder, "ship.owner.none", "none", "aucun");
		message(builder, "ship.protection.on", "on", "active");
		message(builder, "ship.protection.off", "off", "inactive");
		message(builder, "ship.owned_by", "This ship belongs to %s and their group", "Ce vaisseau appartient à %s et à son groupe");
		// Casser oui, fouiller non (docs/OWNERSHIP.md) : refus d'accès au contenu d'un bien possédé.
		message(builder, "access.owned_by", "This block belongs to %s and their group", "Ce bloc appartient à %s et à son groupe");
		message(builder, "access.container_owned_by", "This container belongs to %s and their group", "Ce conteneur appartient à %s et à son groupe");
		message(builder, "projection.owned_by", "This projection belongs to %s and their group", "Cette projection appartient à %s et à son groupe");
		message(builder, "ship.list_total", "%s loaded ship(s)", "%s vaisseau(x) chargé(s)");
	}

	/** Fonctions avancées (P9, lot S) : écran générique de configuration, actions et propriétés communes. */
	private void logicTexts(TranslationBuilder builder) {
		text(builder, "gui.spacecraft.config.loading", "Loading…", "Chargement…");
		text(builder, "gui.spacecraft.config.status.working", "On", "En marche");
		text(builder, "gui.spacecraft.config.status.off", "Switched off", "À l'arrêt");
		text(builder, "gui.spacecraft.config.status.damaged", "Below critical integrity", "Sous le seuil critique");
		text(builder, "gui.spacecraft.config.owner", "Owner: %s", "Propriétaire : %s");
		text(builder, "gui.spacecraft.config.enabled", "On/off", "Marche/arrêt");
		text(builder, "gui.spacecraft.config.name", "Name", "Nom");
		text(builder, "gui.spacecraft.config.name_hint", "Block name", "Nom du bloc");
		text(builder, "gui.spacecraft.config.apply", "Apply", "Appliquer");
		text(builder, "gui.spacecraft.config.turn_on", "Switch on", "Mettre en marche");
		text(builder, "gui.spacecraft.config.turn_off", "Switch off", "Arrêter");
		text(builder, "gui.spacecraft.config.no_on_off", "No on/off switch", "Pas de marche/arrêt");
		text(builder, "gui.spacecraft.config.open_screen", "Full screen", "Écran complet");
		text(builder, "gui.spacecraft.config.groups", "Groups", "Groupes");
		text(builder, "gui.spacecraft.config.no_groups", "In no group", "Dans aucun groupe");
		text(builder, "gui.spacecraft.config.group_add", "Add to group", "Ajouter au groupe");
		text(builder, "gui.spacecraft.config.group_remove", "Remove from group", "Retirer du groupe");
		text(builder, "gui.spacecraft.config.group_hint", "New group", "Nouveau groupe");
		text(builder, "gui.spacecraft.config.add", "Add", "Ajouter");
		text(builder, "gui.spacecraft.config.suggest", "Existing:", "Existants :");
		text(builder, "gui.spacecraft.config.settings", "Settings", "Réglages");
		// Réglages reportés sur d'autres blocs du même type : boutons, infobulles, puis bandeau du résultat.
		text(builder, "gui.spacecraft.config.copy", "Copy", "Copier");
		text(builder, "gui.spacecraft.config.paste", "Paste", "Coller");
		text(builder, "gui.spacecraft.config.apply_all", "Apply to all", "Appliquer à tous");
		text(builder, "gui.spacecraft.config.copy_tip", "Copies this block's settings. Then open another block of this type and paste.",
			"Copie les réglages de ce bloc. Ouvrez ensuite un autre bloc du même type et collez.");
		text(builder, "gui.spacecraft.config.paste_tip", "Gives this block all the copied settings.", "Donne à ce bloc tous les réglages copiés.");
		text(builder, "gui.spacecraft.config.paste_own", "Including: %s", "Y compris : %s");
		text(builder, "gui.spacecraft.config.apply_all_tip", "Gives the same settings to all blocks of this type on this grid: %s",
			"Donne les mêmes réglages à tous les blocs de ce type sur cette grille : %s");
		text(builder, "gui.spacecraft.config.kept", "Each block keeps its own: %s", "Restent propres à chaque bloc : %s");
		text(builder, "gui.spacecraft.config.copied", "Settings copied", "Réglages copiés");
		text(builder, "gui.spacecraft.config.pasted", "Settings pasted", "Réglages collés");
		text(builder, "gui.spacecraft.config.paste_same", "This block already has these settings", "Ce bloc a déjà ces réglages");
		text(builder, "gui.spacecraft.config.paste_refused", "Some settings could not be pasted", "Des réglages n'ont pas pu être collés");
		text(builder, "gui.spacecraft.config.copy.actions", "Action lists", "Listes d'actions");
		text(builder, "gui.spacecraft.config.copy.source", "Program text", "Texte du programme");
		text(builder, "gui.spacecraft.config.copy.filter", "Item list", "Liste d'objets");
		text(builder, "gui.spacecraft.config.paste_connector", "The Eject mode is not pasted: it destroys items.",
			"Le mode « Éjecter » ne se colle pas : il détruit les ressources.");
		text(builder, "gui.spacecraft.config.paste_connector.done", "Settings pasted", "Réglages collés");
		text(builder, "gui.spacecraft.config.paste_connector.partial", "Eject mode is not pasted: choose it by hand", "« Éjecter » ne se colle pas : choisissez-le à la main");
		text(builder, "gui.spacecraft.config.paste_sorter", "A sorter that was letting nothing through will be switched off.",
			"Un trieur qui ne laissait rien passer sera éteint.");
		text(builder, "gui.spacecraft.config.paste_sorter.done", "Settings pasted", "Réglages collés");
		text(builder, "gui.spacecraft.config.paste_sorter.partial", "Partly pasted", "Collé en partie");
		text(builder, "gui.spacecraft.config.paste_joint", "The joint will be locked, so that it does not move on its own.",
			"L'articulation sera verrouillée, pour ne pas bouger toute seule.");
		text(builder, "gui.spacecraft.config.paste_joint.done", "Settings pasted, joint locked: unlock it to move it",
			"Réglages collés, articulation verrouillée : déverrouillez-la pour qu'elle bouge");
		text(builder, "gui.spacecraft.config.paste_joint.partial", "Partly pasted, joint locked: unlock it to move it",
			"Collé en partie, articulation verrouillée : déverrouillez-la pour qu'elle bouge");
		text(builder, "gui.spacecraft.config.paste_program", "The program will be stopped until you press Run.",
			"Le programme sera arrêté jusqu'à « Exécuter ».");
		text(builder, "gui.spacecraft.config.paste_program.done", "Pasted and stopped: press Run", "Collé et arrêté : cliquez sur « Exécuter »");
		text(builder, "gui.spacecraft.config.paste_program.partial", "Partly pasted and stopped: press Run",
			"Collé en partie et arrêté : cliquez sur « Exécuter »");
		text(builder, "gui.spacecraft.config.paste_timer", "The timer will be stopped until you press Start.",
			"La minuterie sera arrêtée jusqu'à « Démarrer ».");
		text(builder, "gui.spacecraft.config.paste_timer.done", "Settings pasted, timer stopped", "Réglages collés, minuterie arrêtée");
		text(builder, "gui.spacecraft.config.paste_timer.partial", "Partly pasted, timer stopped", "Collé en partie, minuterie arrêtée");
		text(builder, "gui.spacecraft.config.paste_empty", "The copied program is empty: nothing pasted", "Programme copié vide : rien n'est collé");
		text(builder, "gui.spacecraft.config.no_plan", "Load a blueprint first", "Chargez d'abord un plan");
		text(builder, "gui.spacecraft.config.unsaved_program", "Save the program first", "Enregistrez d'abord le programme");
		text(builder, "gui.spacecraft.config.paste_other_type", "The copied settings come from another block type",
			"Les réglages copiés viennent d'un autre type de bloc");
		text(builder, "gui.spacecraft.config.nothing_copied", "No settings copied yet", "Aucun réglage copié");
		text(builder, "gui.spacecraft.config.settings_denied", "You may not change this block", "Vous ne pouvez pas régler ce bloc");
		text(builder, "gui.spacecraft.config.applied_one", "Settings applied to %s block", "Réglages appliqués à %s bloc");
		text(builder, "gui.spacecraft.config.applied_many", "Settings applied to %s blocks", "Réglages appliqués à %s blocs");
		text(builder, "gui.spacecraft.config.applied_none", "No block changed", "Aucun bloc modifié");
		text(builder, "gui.spacecraft.config.already_one", "%s already set", "%s déjà réglé");
		text(builder, "gui.spacecraft.config.already_many", "%s already set", "%s déjà réglés");
		text(builder, "gui.spacecraft.config.denied_one", "%s not yours", "%s sans droit d'accès");
		text(builder, "gui.spacecraft.config.denied_many", "%s not yours", "%s sans droit d'accès");
		text(builder, "gui.spacecraft.config.refused_one", "%s refused", "%s refusé");
		text(builder, "gui.spacecraft.config.refused_many", "%s refused", "%s refusés");
		text(builder, "gui.spacecraft.config.limit", "click again for the rest", "recliquez pour les autres");
		text(builder, "gui.spacecraft.config.bad_number", "Nothing sent: the typed value is not a number", "Rien d'envoyé : la valeur tapée n'est pas un nombre");
		text(builder, "gui.spacecraft.config.too_fast", "Too many clicks: try again in a second", "Trop de clics : réessayez dans une seconde");
		text(builder, "gui.spacecraft.config.apply_none", "No other block of this type on this grid", "Aucun autre bloc de ce type sur cette grille");
		text(builder, "gui.spacecraft.config.no_settings", "No specific settings", "Aucun réglage propre");
		text(builder, "gui.spacecraft.config.yes", "Yes", "Oui");
		text(builder, "gui.spacecraft.config.no", "No", "Non");
		text(builder, "gui.spacecraft.config.battery.mode", "Charge mode", "Mode de charge");
		text(builder, "gui.spacecraft.config.battery.mode.auto", "Auto", "Automatique");
		text(builder, "gui.spacecraft.config.battery.mode.recharge", "Recharge", "Recharge");
		text(builder, "gui.spacecraft.config.battery.mode.discharge", "Discharge", "Décharge");
		text(builder, "gui.spacecraft.config.thruster.power_limit", "Power limit (%)", "Limite de puissance (%)");
		// Connecteur (P8) : verrouillage automatique et transfert Vider/Recevoir (2026-10-14).
		text(builder, "gui.spacecraft.config.connector.auto_lock", "Automatic lock", "Verrouillage automatique");
		text(builder, "gui.spacecraft.config.door.redstone", "Reacts to redstone", "Réagit à la redstone");
		text(builder, "gui.spacecraft.config.sorter.requests", "Assembler requests", "Demandes assembleurs");
		text(builder, "gui.spacecraft.config.sorter.list", "Listed items", "Objets de la liste");
		text(builder, "gui.spacecraft.config.connector.transfer", "Transfer", "Transfert");
		text(builder, "gui.spacecraft.config.connector.transfer.normal", "Normal", "Normal");
		text(builder, "gui.spacecraft.config.connector.transfer.drain", "Drain", "Vider");
		text(builder, "gui.spacecraft.config.connector.transfer.receive", "Receive", "Recevoir");
		text(builder, "gui.spacecraft.config.connector.transfer.eject", "Throw out", "Éjecter");
		text(builder, "gui.spacecraft.config.connector.transfer.eject.note", "Throw out: items are destroyed", "Éjecter détruit les ressources");
		text(builder, "gui.spacecraft.config.connector.transfer.eject.tip", EJECT_TIP_EN, EJECT_TIP_FR);
		text(builder, "gui.spacecraft.connector.status.transferring", "Transfer in progress", "Transfert en cours");
		text(builder, "gui.spacecraft.connector.status.idle", "Linked: nothing to transfer", "Connecté : rien à transférer");
		text(builder, "gui.spacecraft.connector.status.full", "Receiving cargo containers full", "Cargos de réception pleins");
		text(builder, "gui.spacecraft.connector.status.waiting_receive", "Waiting for a connector in Receive mode",
			"En attente d'un connecteur en mode Recevoir");
		text(builder, "gui.spacecraft.connector.status.waiting_drain", "Waiting for a connector in Drain mode",
			"En attente d'un connecteur en mode Vider");
		text(builder, "gui.spacecraft.connector.status.refused", "Refused: other owner", "Refusé : autre propriétaire");
		text(builder, "gui.spacecraft.connector.status.no_cargo", "No cargo container linked", "Aucun cargo relié");
		text(builder, "gui.spacecraft.connector.status.no_partner_cargo", "No cargo container linked to the other connector",
			"Aucun cargo relié au connecteur d'en face");
		text(builder, "gui.spacecraft.connector.status.disabled", "Transfer disabled on this server", "Transfert désactivé sur ce serveur");
		text(builder, "gui.spacecraft.connector.status.ejecting", "Throwing out", "Éjection en cours");
		text(builder, "gui.spacecraft.connector.status.eject_idle", "Nothing to throw out", "Rien à éjecter");
		text(builder, "gui.spacecraft.connector.status.eject_blocked", "Port obstructed", "Port obstrué");
		text(builder, "gui.spacecraft.connector.status.eject_locked", "Locked: throwing out paused", "Verrouillé : éjection suspendue");
		text(builder, "gui.spacecraft.connector.status.eject_docking", "Connector ready in front: throwing out paused",
			"Connecteur prêt en face : éjection suspendue");
		text(builder, "gui.spacecraft.connector.status.eject_off", "Out of service: throws nothing out", "Hors service : n'éjecte rien");
		text(builder, "gui.spacecraft.connector.status.eject_disabled", "Throwing out disabled on this server",
			"Éjection désactivée sur ce serveur");
		text(builder, "gui.spacecraft.connector.status.eject_unloaded", "Part not loaded: throwing out on hold",
			"Partie non chargée : éjection en attente");
		text(builder, "gui.spacecraft.connector.status.eject_storage", "Weld before throwing out: %s", "À souder avant d'éjecter : %s");
		text(builder, "gui.spacecraft.connector.status.eject_arming", "Throwing out in a few seconds", "Éjection dans quelques secondes");
		// Trieur de convoyeurs : écran (liste de fantômes, blanche ou noire) et états, aussi ceux du terminal.
		text(builder, "gui.spacecraft.sorter.allow", "Let through", "Laisser passer");
		text(builder, "gui.spacecraft.sorter.block", "Block", "Bloquer");
		text(builder, "gui.spacecraft.sorter.whitelist", "Whitelist: only these items pass, from back to front. Empty list: nothing passes.",
			"Liste blanche : seuls ces objets passent, de l'arrière vers l'avant. Liste vide : rien ne passe.");
		text(builder, "gui.spacecraft.sorter.blacklist", "Blacklist: everything passes except these items, from back to front. Empty list: everything passes.",
			"Liste noire : tout passe sauf ces objets, de l'arrière vers l'avant. Liste vide : tout passe.");
		text(builder, "gui.spacecraft.sorter.hint", "Click with an item to add it, empty hand to remove", "Cliquer avec un objet pour l'ajouter, main vide pour le retirer");
		text(builder, "gui.spacecraft.sorter.clear", "Clear filter", "Vider le filtre");
		text(builder, "gui.spacecraft.sorter.requests_on", "Assembler requests: allowed", "Demandes assembleurs : oui");
		text(builder, "gui.spacecraft.sorter.requests_off", "Assembler requests: blocked", "Demandes assembleurs : non");
		text(builder, "gui.spacecraft.sorter.requests_hint",
			"Allowed: an assembler that is missing an item this sorter lets through takes it from the sorted containers, in both directions",
			"Oui : un assembleur à qui il manque un objet que ce trieur laisse passer va le prendre dans les conteneurs triés, dans les deux sens");
		text(builder, "gui.spacecraft.sorter.turn_on", "Turn on", "Allumer");
		text(builder, "gui.spacecraft.sorter.turn_off", "Turn off", "Éteindre");
		text(builder, "gui.spacecraft.sorter.status.sorting", "Sorting", "Tri en cours");
		text(builder, "gui.spacecraft.sorter.status.idle", "Nothing to sort", "Rien à trier");
		text(builder, "gui.spacecraft.sorter.status.empty_filter", "Empty filter: nothing passes", "Filtre vide : rien ne passe");
		text(builder, "gui.spacecraft.sorter.status.front_full", "Front side full", "Côté avant plein");
		text(builder, "gui.spacecraft.sorter.status.no_destination", "Nothing at the front can take these items",
			"Aucune destination à l'avant");
		text(builder, "gui.spacecraft.sorter.status.eject_paced", "Paced by the ejecting connector at the front",
			"Débit limité par l'éjection à l'avant");
		text(builder, "gui.spacecraft.sorter.status.no_power", "No power", "Sans énergie");
		text(builder, "gui.spacecraft.sorter.status.unlinked", "Back or front not connected", "Arrière ou avant non relié");
		text(builder, "gui.spacecraft.sorter.status.loop", "Back and front are the same network", "Avant et arrière sur le même réseau");
		text(builder, "gui.spacecraft.sorter.status.off", "Switched off", "Éteint");
		text(builder, "gui.spacecraft.sorter.status.out_of_service", "Out of service", "Hors service");
		message(builder, "config.denied", "You are not allowed to configure this block", "Vous n'avez pas le droit de configurer ce bloc");
		message(builder, "vent.status.off", "switched off", "à l'arrêt");
		text(builder, "action.spacecraft.onoff", "On/off", "Marche/arrêt");
		text(builder, "action.spacecraft.on", "Switch on", "Mettre en marche");
		text(builder, "action.spacecraft.off", "Switch off", "Arrêter");
		text(builder, "action.spacecraft.dampeners_toggle", "Dampeners on/off", "Amortisseurs marche/arrêt");
		text(builder, "action.spacecraft.lock_toggle", "Lock/unlock", "Verrouiller/déverrouiller");
		text(builder, "property.spacecraft.enabled", "On", "En marche");
		text(builder, "property.spacecraft.functional", "Functional", "Fonctionnel");
		text(builder, "property.spacecraft.working", "Working", "En service");
		text(builder, "property.spacecraft.integrity", "Integrity", "Intégrité");
		logic(builder);
		program(builder);
	}

	/** Bloc programmable (P9, lot 6) : bloc, actions, propriétés, éditeur, états, erreurs du langage GS. */
	private void program(TranslationBuilder builder) {
		block(builder, ModBlocks.PROGRAMMABLE_BLOCK, "Programmable Block", "Bloc programmable");
		text(builder, "action.spacecraft.run", "Run (argument)", "Exécuter (argument)");
		text(builder, "action.spacecraft.run_default", "Run", "Exécuter");
		text(builder, "property.spacecraft.error", "In error", "En erreur");
		text(builder, "gui.spacecraft.program.editor", "Program", "Programme");
		text(builder, "gui.spacecraft.program.check", "Check", "Vérifier");
		text(builder, "gui.spacecraft.program.save", "Save", "Enregistrer");
		text(builder, "gui.spacecraft.program.modified", "● modified", "● modifié");
		text(builder, "gui.spacecraft.program.run", "Run", "Exécuter");
		text(builder, "gui.spacecraft.program.stop", "Stop", "Arrêter");
		text(builder, "gui.spacecraft.program.reset", "Reset", "Réinitialiser");
		text(builder, "gui.spacecraft.program.argument", "Argument", "Argument");
		text(builder, "gui.spacecraft.program.frequency", "Runs:", "Lancement :");
		text(builder, "gui.spacecraft.program.frequency.none", "On demand", "À la demande");
		text(builder, "gui.spacecraft.program.frequency.tick_1", "Every tick", "Chaque tick");
		text(builder, "gui.spacecraft.program.frequency.tick_10", "Every 10 ticks", "Toutes les 10 ticks");
		text(builder, "gui.spacecraft.program.frequency.tick_100", "Every 100 ticks", "Toutes les 100 ticks");
		text(builder, "gui.spacecraft.program.status.empty", "No program", "Aucun programme");
		text(builder, "gui.spacecraft.program.status.ready", "Ready", "Prêt");
		text(builder, "gui.spacecraft.program.status.ran", "Ready (has run)", "Prêt (déjà lancé)");
		text(builder, "gui.spacecraft.program.status.compile_error", "Compile error", "Erreur de compilation");
		text(builder, "gui.spacecraft.program.status.error", "Stopped by an error", "Arrêté par une erreur");
		text(builder, "gui.spacecraft.program.status.stopped", "Stopped", "Arrêté");
		text(builder, "gui.spacecraft.program.status.disabled", "Programs disabled on this server", "Programmes désactivés sur ce serveur");
		text(builder, "gui.spacecraft.program.stats", "Steps %s · actions %s · runs %s", "Pas %s · actions %s · lancements %s");
		text(builder, "gui.spacecraft.program.check.ok", "No error: %s statements, %s persistent variables",
			"Aucune erreur : %s instructions, %s variables persistantes");
		text(builder, "gui.spacecraft.program.error.at", "Line %s, col. %s: %s", "Ligne %s, col. %s : %s");
		text(builder, "gui.spacecraft.program.error.line", "Line %s: %s", "Ligne %s : %s");
		text(builder, "gui.spacecraft.program.output.empty", "(no output)", "(aucune sortie)");
		text(builder, "gui.spacecraft.program.side.blocks", "Blocks", "Blocs");
		text(builder, "gui.spacecraft.program.side.variables", "Vars", "Var.");
		text(builder, "gui.spacecraft.program.side.help", "Help", "Aide");
		text(builder, "gui.spacecraft.program.side.groups", "Groups", "Groupes");
		text(builder, "gui.spacecraft.program.side.named", "Named blocks", "Blocs nommés");
		text(builder, "gui.spacecraft.program.side.types", "Types", "Types");
		text(builder, "gui.spacecraft.program.side.empty", "Nothing to show", "Rien à montrer");
		// Erreurs du langage GS (com.spacecraft.script.ScriptError#ALL_KEYS).
		error(builder, "source_too_long", "Program too long (%s characters max)", "Programme trop long (%s caractères au plus)");
		error(builder, "too_many_lines", "Too many lines (%s max)", "Trop de lignes (%s au plus)");
		error(builder, "unexpected_char", "Unexpected character '%s'", "Caractère inattendu « %s »");
		error(builder, "unterminated_string", "Unterminated string", "Chaîne non terminée");
		error(builder, "bad_escape", "Unknown escape %s", "Échappement inconnu %s");
		error(builder, "literal_too_long", "String literal too long (%s characters max)", "Chaîne trop longue (%s caractères au plus)");
		error(builder, "bad_number", "Invalid number '%s'", "Nombre invalide « %s »");
		error(builder, "identifier_too_long", "Name too long (%s characters max)", "Nom trop long (%s caractères au plus)");
		error(builder, "expected", "Expected '%s', found '%s'", "« %s » attendu, trouvé « %s »");
		error(builder, "unexpected_end", "Unexpected end of program: '%s' expected", "Fin du programme inattendue : « %s » attendu");
		error(builder, "unclosed", "'%s' on line %s is never closed by 'end'", "« %s » de la ligne %s jamais fermé par « end »");
		error(builder, "statement_expected", "Statement expected, found '%s'", "Instruction attendue, trouvé « %s »");
		error(builder, "name_expected", "Name expected, found '%s'", "Nom attendu, trouvé « %s »");
		error(builder, "expression_expected", "Expression expected, found '%s'", "Expression attendue, trouvé « %s »");
		error(builder, "too_deep", "Too deeply nested (%s levels max)", "Imbrication trop profonde (%s niveaux au plus)");
		error(builder, "too_complex", "Expression too complex (%s levels max): split it", "Expression trop complexe (%s niveaux au plus) : découpez-la");
		error(builder, "undeclared", "Unknown variable '%s' (declare it with var)", "Variable inconnue « %s » (déclarez-la avec var)");
		error(builder, "already_declared", "'%s' is already declared here", "« %s » est déjà déclarée ici");
		error(builder, "reserved_name", "'%s' is a function name", "« %s » est un nom de fonction");
		error(builder, "unknown_function", "Unknown function '%s'", "Fonction inconnue « %s »");
		error(builder, "arity", "%s takes %s to %s arguments", "%s prend de %s à %s arguments");
		error(builder, "persist_top_level", "persist var only at the top level of the program", "persist var seulement au premier niveau du programme");
		error(builder, "too_many_persist", "Too many persistent variables (%s max)", "Trop de variables persistantes (%s au plus)");
		error(builder, "too_many_variables", "Too many variables (%s max)", "Trop de variables (%s au plus)");
		error(builder, "outside_loop", "'%s' outside a loop", "« %s » hors d'une boucle");
		error(builder, "chained_comparison", "Chained comparison: use 'and'", "Comparaisons enchaînées : utilisez « and »");
		error(builder, "type_mismatch", "Operator %s cannot combine %s and %s", "L'opérateur %s ne combine pas %s et %s");
		error(builder, "bad_argument", "%s: argument %s must be %s, got %s", "%s : l'argument %s doit être %s, reçu %s");
		error(builder, "division_by_zero", "Division by zero", "Division par zéro");
		error(builder, "not_finite", "Number too large", "Nombre trop grand");
		error(builder, "string_too_long", "String too long (%s characters max)", "Chaîne trop longue (%s caractères au plus)");
		error(builder, "bad_step", "A loop step cannot be 0", "Le pas d'une boucle ne peut pas valoir 0");
		error(builder, "not_indexable", "Cannot index a %s", "Impossible d'indexer : %s");
		error(builder, "bad_index", "Invalid index %s (integer expected)", "Index invalide %s (entier attendu)");
		error(builder, "not_iterable", "for … in needs a list, got %s", "for … in demande une liste, reçu %s");
		error(builder, "unknown_action", "Unknown action '%s' for %s", "Action « %s » inconnue pour %s");
		error(builder, "bad_action_arg", "Argument refused by action '%s'", "Argument refusé par l'action « %s »");
		error(builder, "player_only_action", "Action '%s' is reserved for players (terminal, seat toolbar, button panel)",
			"Action « %s » réservée aux joueurs (terminal, barre d'outils, panneau de boutons)");
		error(builder, "persist_type", "Persistent variable %s cannot hold a %s", "La variable persistante %s ne peut pas garder : %s");
		error(builder, "screen_missing", "%s: screen not found (nil). Check the name given to block(\"…\")",
			"%s : écran introuvable (nil). Vérifiez le nom donné à block(\"…\")");
		error(builder, "not_a_screen", "%s is not a screen", "%s n'est pas un écran");
		error(builder, "unknown_color", "Unknown color '%s' (use %s)", "Couleur « %s » inconnue (au choix : %s)");
		error(builder, "too_many_steps", "Too many instructions (%s per run): program stopped",
			"Trop d'instructions (%s par lancement) : programme arrêté");
		error(builder, "too_many_actions", "Too many actions (%s per run)", "Trop d'actions (%s par lancement)");
		error(builder, "too_many_screens", "Too many screens (%s per run)", "Trop d'écrans (%s par lancement)");
		error(builder, "out_of_memory", "Too much memory used (%s cells per run)", "Trop de mémoire utilisée (%s cellules par lancement)");
		error(builder, "internal", "Internal error (%s): reported in the server log", "Erreur interne (%s) : signalée dans le journal du serveur");
	}

	private void error(TranslationBuilder builder, String key, String en, String fr) {
		builder.add(com.spacecraft.script.ScriptError.PREFIX + key, pick(en, fr));
	}

	/** Logique (P9, lot 2) : blocs, actions, propriétés, terminal, éditeur de listes, écrans, barre d'outils, messages. */
	private void logic(TranslationBuilder builder) {
		block(builder, ModBlocks.TIMER_BLOCK, "Timer Block", "Minuterie");
		block(builder, ModBlocks.SENSOR, "Sensor", "Capteur");
		block(builder, ModBlocks.CAMERA, "Camera", "Caméra");
		block(builder, ModBlocks.EVENT_CONTROLLER, "Event Controller", "Contrôleur d'événements");
		block(builder, ModBlocks.BUTTON_PANEL, "Button Panel", "Panneau de boutons");
		block(builder, ModBlocks.INTERIOR_LIGHT, "Interior Light", "Lampe intérieure");
		// Écrans des programmes (SCREENS_DESIGN) : blocs, état au terminal, bandeau dessiné sur la page.
		block(builder, ModBlocks.SCREEN_1X1, "1×1 Screen", "Écran 1×1");
		block(builder, ModBlocks.SCREEN_2X1, "2×1 Screen", "Écran 2×1");
		block(builder, ModBlocks.SCREEN_3X2, "3×2 Screen", "Écran 3×2");
		text(builder, "gui.spacecraft.screen.status.empty", "No page: use write(…) in a programmable block",
			"Aucune page : utilisez write(…) dans un bloc programmable");
		text(builder, "gui.spacecraft.screen.status.page", "Page from: %s", "Page de : %s");
		text(builder, "gui.spacecraft.screen.status.no_power", "No power", "Sans énergie");
		text(builder, "gui.spacecraft.screen.notice.stopped", "Program stopped", "Programme arrêté");
		text(builder, "gui.spacecraft.screen.notice.error", "Program error", "Programme en erreur");
		text(builder, "gui.spacecraft.palette.category.logic", "Logic", "Logique");
		text(builder, "key.spacecraft.terminal", "Grid terminal", "Terminal de grille");

		// Actions (P9_DESIGN §6.1).
		text(builder, "action.spacecraft.open", "Open", "Ouvrir");
		text(builder, "action.spacecraft.close", "Close", "Fermer");
		text(builder, "action.spacecraft.toggle", "Open/close", "Ouvrir/fermer");
		text(builder, "action.spacecraft.redstone_toggle", "Redstone on/off", "Redstone marche/arrêt");
		text(builder, "action.spacecraft.set_length", "Set length", "Régler la longueur");
		text(builder, "action.spacecraft.depressurize_toggle", "Pressurize/depressurize", "Pressuriser/dépressuriser");
		text(builder, "action.spacecraft.lock", "Lock", "Verrouiller");
		text(builder, "action.spacecraft.unlock", "Unlock", "Déverrouiller");
		text(builder, "action.spacecraft.auto_lock_toggle", "Auto-lock on/off", "Verrouillage auto marche/arrêt");
		text(builder, "action.spacecraft.transfer_normal", "Transfer: normal", "Transfert : normal");
		text(builder, "action.spacecraft.transfer_drain", "Transfer: drain", "Transfert : vider");
		text(builder, "action.spacecraft.transfer_receive", "Transfer: receive", "Transfert : recevoir");
		text(builder, "action.spacecraft.transfer_eject", "Transfer: throw out", "Transfert : éjecter");
		text(builder, "action.spacecraft.transfer_eject.tip", EJECT_TIP_EN, EJECT_TIP_FR);
		text(builder, "action.spacecraft.filter_clear", "Clear filter", "Vider le filtre");
		text(builder, "action.spacecraft.filter_add", "Add to filter (item)", "Ajouter au filtre (objet)");
		text(builder, "action.spacecraft.filter_remove", "Remove from filter (item)", "Retirer du filtre (objet)");
		text(builder, "action.spacecraft.requests_on", "Assembler requests: allow", "Demandes assembleurs : oui");
		text(builder, "action.spacecraft.requests_off", "Assembler requests: block", "Demandes assembleurs : non");
		text(builder, "action.spacecraft.requests_toggle", "Assembler requests on/off", "Demandes assembleurs oui/non");
		text(builder, "action.spacecraft.blacklist_on", "Listed items: block", "Objets de la liste : bloquer");
		text(builder, "action.spacecraft.blacklist_off", "Listed items: let through", "Objets de la liste : laisser passer");
		text(builder, "action.spacecraft.blacklist_toggle", "List: block/let through", "Liste : bloquer/laisser passer");
		text(builder, "action.spacecraft.craft", "Craft (item count)", "Fabriquer (objet quantité)");
		text(builder, "action.spacecraft.queue_clear", "Clear production queue", "Vider la file de fabrication");
		text(builder, "action.spacecraft.start", "Start", "Démarrer");
		text(builder, "action.spacecraft.stop", "Stop", "Arrêter");
		text(builder, "action.spacecraft.trigger_now", "Trigger now", "Déclencher maintenant");
		text(builder, "action.spacecraft.equip", "Equip", "Équiper");
		text(builder, "action.spacecraft.thrust_limit_inc", "Increase max thrust", "Augmenter la poussée max");
		text(builder, "action.spacecraft.thrust_limit_dec", "Decrease max thrust", "Diminuer la poussée max");
		text(builder, "action.spacecraft.set_thrust_limit", "Set max thrust (%)", "Régler la poussée max (%)");

		// Propriétés (blocs et grille).
		text(builder, "property.spacecraft.fill", "Fill", "Remplissage");
		text(builder, "property.spacecraft.charge", "Charge", "Charge");
		text(builder, "property.spacecraft.stored_mwh", "Stored energy", "Énergie stockée");
		text(builder, "property.spacecraft.input_mw", "Input", "Entrée");
		text(builder, "property.spacecraft.output_mw", "Output", "Sortie");
		text(builder, "property.spacecraft.litres", "Volume", "Volume");
		text(builder, "property.spacecraft.thrust", "Thrust", "Poussée");
		text(builder, "property.spacecraft.thrust_limit", "Max thrust", "Poussée max");
		text(builder, "property.spacecraft.open", "Open", "Ouverte");
		text(builder, "property.spacecraft.redstone", "Reacts to redstone", "Réagit à la redstone");
		text(builder, "property.spacecraft.closed", "Closed", "Fermée");
		text(builder, "property.spacecraft.length", "Length", "Longueur");
		text(builder, "property.spacecraft.status", "Status", "État");
		text(builder, "property.spacecraft.depressurize", "Depressurizing", "Dépressurisation");
		text(builder, "property.spacecraft.state", "Connector state", "État du connecteur");
		text(builder, "property.spacecraft.auto_lock", "Auto-lock", "Verrouillage auto");
		text(builder, "property.spacecraft.transfer_mode", "Transfer mode", "Mode de transfert");
		text(builder, "property.spacecraft.running", "Running", "En cours");
		text(builder, "property.spacecraft.remaining_s", "Remaining", "Restant");
		text(builder, "property.spacecraft.active", "Active", "Actif");
		text(builder, "property.spacecraft.filter_count", "Filter items", "Objets du filtre");
		text(builder, "property.spacecraft.requests", "Assembler requests", "Demandes des assembleurs");
		text(builder, "property.spacecraft.blacklist", "Blacklist", "Liste noire");
		text(builder, "property.spacecraft.queue", "Left to craft", "Reste à fabriquer");
		text(builder, "property.spacecraft.progress", "Progress", "Avancement");
		text(builder, "property.spacecraft.lit", "Lit", "Allumée");
		text(builder, "property.spacecraft.speed", "Speed", "Vitesse");
		text(builder, "property.spacecraft.mass", "Mass", "Masse");
		text(builder, "property.spacecraft.altitude", "Altitude", "Altitude");
		text(builder, "property.spacecraft.gravity", "Gravity", "Gravité");
		text(builder, "property.spacecraft.dampeners", "Dampeners", "Amortisseurs");
		text(builder, "property.spacecraft.docked", "Docked", "Amarré");
		text(builder, "property.spacecraft.power_satisfaction", "Power supplied", "Énergie fournie");

		// Actions de tri et de fabrication refusées, dites au joueur qui les demande.
		text(builder, "message.spacecraft.item.unknown", "Unknown item: %s", "Objet inconnu : %s");
		text(builder, "message.spacecraft.sorter.filter_full", "The sorter's filter is full", "Le filtre du trieur est plein");
		text(builder, "message.spacecraft.craft.unreadable", "Order not understood: \"%s\" (write: item count, e.g. steel_plate 50)",
			"Commande illisible : « %s » (écrire : objet quantité, ex. steel_plate 50)");
		text(builder, "message.spacecraft.craft.no_recipe", "This machine cannot craft: %s", "Cette machine ne sait pas fabriquer : %s");
		text(builder, "message.spacecraft.craft.queue_full", "Production queue full", "File de fabrication pleine");

		// Éditeur de listes d'actions (§6.7).
		text(builder, "gui.spacecraft.actions.empty", "— empty —", "— vide —");
		text(builder, "gui.spacecraft.actions.filter", "Filter", "Filtrer");
		text(builder, "gui.spacecraft.actions.grid", "Grid", "Grille");
		text(builder, "gui.spacecraft.actions.group", "group", "groupe");
		text(builder, "gui.spacecraft.actions.missing", "? (missing)", "? (introuvable)");
		text(builder, "gui.spacecraft.actions.none", "Nothing to choose", "Rien à choisir");
		text(builder, "gui.spacecraft.actions.back", "Back", "Retour");
		text(builder, "gui.spacecraft.actions.ok", "OK", "OK");
		text(builder, "gui.spacecraft.actions.value", "Value", "Valeur");
		text(builder, "gui.spacecraft.actions.pick_target", "Slot %s: choose the target", "Emplacement %s : choisir la cible");
		text(builder, "gui.spacecraft.actions.pick_target_only", "Choose a target", "Choisir une cible");
		text(builder, "gui.spacecraft.actions.pick_action", "%s: choose the action", "%s : choisir l'action");
		text(builder, "gui.spacecraft.actions.pick_value", "%s: value", "%s : valeur");
		text(builder, "gui.spacecraft.actions.arg.bool", "Yes or no", "Oui ou non");
		text(builder, "gui.spacecraft.actions.arg.number", "Number from %s to %s", "Nombre de %s à %s");
		text(builder, "gui.spacecraft.actions.arg.text", "Text (64 characters at most)", "Texte (64 caractères au plus)");

		// Terminal de grille (§6.8).
		text(builder, "gui.spacecraft.terminal.title", "Grid terminal", "Terminal de grille");
		text(builder, "gui.spacecraft.terminal.tab.blocks", "Blocks", "Blocs");
		text(builder, "gui.spacecraft.terminal.tab.toolbar", "Toolbar", "Barre d'outils");
		text(builder, "gui.spacecraft.terminal.filter", "Filter (name, group)", "Filtrer (nom, groupe)");
		text(builder, "gui.spacecraft.terminal.sort.name", "Name", "Nom");
		text(builder, "gui.spacecraft.terminal.sort.type", "Type", "Type");
		text(builder, "gui.spacecraft.terminal.sort.state", "State", "État");
		text(builder, "gui.spacecraft.terminal.count", "%s blocks · %s grids", "%s blocs · %s grilles");
		text(builder, "gui.spacecraft.terminal.truncated", "(list limited to %s)", "(liste limitée à %s)");
		// Blocs d'autrui dans la construction (audit du 2026-12-05, 2.B6).
		text(builder, "gui.spacecraft.terminal.foreign", "%s foreign block(s)", "%s bloc(s) d'autrui");
		text(builder, "gui.spacecraft.terminal.foreign.header", "Placed by players outside the owner's group (not listed):",
			"Posés par des joueurs hors du groupe du propriétaire (non listés) :");
		text(builder, "gui.spacecraft.terminal.foreign.entry", "%s at %s, %s, %s (%s)", "%s en %s, %s, %s (%s)");
		text(builder, "gui.spacecraft.terminal.foreign.more", "…and %s more", "… et %s autre(s)");
		text(builder, "gui.spacecraft.terminal.foreign.hint", "An operator can transfer them: /spacecraft owner",
			"Un opérateur peut les transférer : /spacecraft owner");
		text(builder, "gui.spacecraft.terminal.empty", "No block", "Aucun bloc");
		text(builder, "gui.spacecraft.terminal.select", "Choose a block in the list", "Choisissez un bloc dans la liste");
		text(builder, "gui.spacecraft.terminal.rename", "Rename", "Renommer");
		text(builder, "gui.spacecraft.terminal.configure", "Configure…", "Configurer…");
		text(builder, "gui.spacecraft.terminal.actions", "Actions", "Actions");
		text(builder, "gui.spacecraft.terminal.no_actions", "No other action", "Aucune autre action");
		text(builder, "gui.spacecraft.terminal.member.unnamed", "Unnamed grid #%s", "Grille sans nom #%s");
		text(builder, "gui.spacecraft.terminal.legend.current", "Grid of this terminal", "Grille de ce terminal");
		text(builder, "gui.spacecraft.terminal.legend.blocks", "%s blocks listed", "%s blocs listés");
		text(builder, "gui.spacecraft.terminal.legend.only", "Click: show only this grid", "Clic : n'afficher que cette grille");
		text(builder, "gui.spacecraft.terminal.legend.all", "Click: show every grid", "Clic : afficher toutes les grilles");
		text(builder, "gui.spacecraft.terminal.legend.more", "Click: next grids", "Clic : grilles suivantes");
		// Sélection multiple et groupes en un clic (2026-12-21).
		text(builder, "gui.spacecraft.terminal.group_hint", "Group name", "Nom du groupe");
		text(builder, "gui.spacecraft.terminal.selection", "%s blocks selected", "%s blocs choisis");
		text(builder, "gui.spacecraft.terminal.selection.hint", "Rename, configure: one block only", "Renommer, régler : un seul bloc");
		text(builder, "gui.spacecraft.terminal.select.ctrl", "Ctrl+click: select several", "Ctrl+clic : en choisir plusieurs");
		text(builder, "gui.spacecraft.terminal.select.shift", "Shift+click: select a range", "Maj+clic : toute une plage");
		text(builder, "gui.spacecraft.terminal.select.group", "Or choose a whole group:", "Ou choisissez un groupe entier :");
		text(builder, "gui.spacecraft.terminal.group.select", "Click: select all its blocks", "Clic : choisir tous ses blocs");
		text(builder, "gui.spacecraft.terminal.group.select.shift", "Shift+click: select all its blocks", "Maj+clic : choisir tous ses blocs");
		text(builder, "gui.spacecraft.terminal.group.add", "Click: add to this group", "Clic : ajouter à ce groupe");
		text(builder, "gui.spacecraft.terminal.group.remove", "Click: remove from this group", "Clic : retirer de ce groupe");
		text(builder, "gui.spacecraft.terminal.group.members", "%s of %s selected blocks are in it", "%s des %s blocs choisis y sont");
		text(builder, "gui.spacecraft.terminal.group.more", "%s more: type in the field to filter", "%s de plus : tapez dans le champ pour filtrer");
		// Marche/arrêt et actions de plusieurs blocs choisis (2026-12-25).
		text(builder, "gui.spacecraft.terminal.selection.all_on", "All on", "Tous allumés");
		text(builder, "gui.spacecraft.terminal.selection.all_off", "All off", "Tous éteints");
		text(builder, "gui.spacecraft.terminal.selection.some_on", "%s of %s on", "%s sur %s allumés");
		text(builder, "gui.spacecraft.terminal.selection.turn_on", "Switch all on", "Tout allumer");
		text(builder, "gui.spacecraft.terminal.selection.turn_off", "Switch all off", "Tout éteindre");
		text(builder, "gui.spacecraft.terminal.actions.common", "Actions, for all", "Actions, pour tous");
		text(builder, "gui.spacecraft.terminal.cut", "List cut short: group incomplete?", "Liste coupée : groupe incomplet ?");
		text(builder, "gui.spacecraft.terminal.cut.list", "The list stops at %s blocks.", "La liste s'arrête à %s blocs.");
		text(builder, "gui.spacecraft.terminal.cut.group", "A group may have others: this panel does not reach them.",
			"Un groupe peut en avoir d'autres : ce panneau ne les commande pas.");
		text(builder, "message.spacecraft.terminal.batch.again", "%s of %s blocks not reached: too many at once. Click again to finish.",
			"Blocs non traités : %s sur %s, trop à la fois. Cliquez encore pour finir.");
		text(builder, "message.spacecraft.terminal.batch.rest", "%s of %s blocks not reached: too many at once. Select the rest separately.",
			"Blocs non traités : %s sur %s, trop à la fois. Choisissez le reste à part.");
		text(builder, "message.spacecraft.terminal.batch.refused", "%s of %s blocks refused the action.", "Blocs qui ont refusé l'action : %s sur %s.");
		// Limite de puissance des propulseurs choisis (2026-12-22).
		text(builder, "gui.spacecraft.terminal.power", "Power", "Puissance");
		text(builder, "gui.spacecraft.terminal.power.set", "Click: set to %s", "Clic : régler à %s");
		// Onglet « Énergie » (2026-12-22) : bilan, consommation par type et par appareil.
		text(builder, "gui.spacecraft.terminal.tab.energy", "Power", "Énergie");
		text(builder, "gui.spacecraft.terminal.energy.production", "Production", "Production");
		text(builder, "gui.spacecraft.terminal.energy.production.tooltip", "Current output / available now (sunlight, fuel)",
			"Production du moment / disponible maintenant (soleil, combustible)");
		text(builder, "gui.spacecraft.terminal.energy.consumption", "Consumption", "Consommation");
		text(builder, "gui.spacecraft.terminal.energy.consumption.tooltip", "Current draw / with everything on at full load",
			"Consommation du moment / tout en marche, à pleine charge");
		text(builder, "gui.spacecraft.terminal.energy.scope.tooltip", "Only blocks you can control are counted",
			"Seuls les blocs que vous pouvez commander sont comptés");
		text(builder, "gui.spacecraft.terminal.energy.partial", "Partial: too many blocks to check", "Compte partiel : trop de blocs à vérifier");
		text(builder, "gui.spacecraft.terminal.energy.battery", "Batteries", "Batteries");
		text(builder, "gui.spacecraft.terminal.energy.battery.charging", "charging %s · %s", "recharge %s · %s");
		text(builder, "gui.spacecraft.terminal.energy.battery.discharging", "discharging %s · %s", "décharge %s · %s");
		text(builder, "gui.spacecraft.terminal.energy.battery.idle", "idle · %s", "au repos · %s");
		text(builder, "gui.spacecraft.terminal.energy.battery.none", "none", "aucune");
		text(builder, "gui.spacecraft.terminal.energy.active", "active: %s", "actifs : %s");
		text(builder, "gui.spacecraft.terminal.energy.suits", "Suit recharge (seats)", "Recharge des combinaisons (postes)");
		text(builder, "gui.spacecraft.terminal.energy.unlisted", "Not listed: %s", "Non listés : %s");
		text(builder, "gui.spacecraft.terminal.energy.empty", "No device uses power", "Aucun appareil ne consomme d'électricité");
		text(builder, "gui.spacecraft.terminal.energy.block.tooltip", "Uses %s, at most %s with its settings", "Consomme %s, au plus %s avec ses réglages");
		text(builder, "gui.spacecraft.terminal.energy.type.open", "Click: show each device", "Clic : montrer chaque appareil");
		text(builder, "gui.spacecraft.terminal.energy.type.close", "Click: hide the devices", "Clic : cacher les appareils");
		text(builder, "gui.spacecraft.terminal.energy.device.tooltip", "Click: open this block", "Clic : ouvrir ce bloc");

		// Barre d'outils des postes (§6.9).
		text(builder, "gui.spacecraft.toolbar.title", "Toolbar %1$s (Ctrl + %1$s, then keys 1 to 9)", "Barre %1$s (Ctrl + %1$s, puis touches 1 à 9)");
		text(builder, "gui.spacecraft.toolbar.equipped", "Equipped: toolbar %s, slot %s", "Équipé : barre %s, emplacement %s");
		text(builder, "gui.spacecraft.toolbar.bar", "Toolbar %s", "Barre %s");
		text(builder, "gui.spacecraft.toolbar.bar.empty", "Toolbar %s · empty", "Barre %s · vide");

		// Écrans des blocs logiques.
		text(builder, "gui.spacecraft.logic.unpowered", "No power", "Pas d'énergie");
		text(builder, "gui.spacecraft.timer.delay", "Delay", "Délai");
		text(builder, "gui.spacecraft.timer.start", "Start", "Démarrer");
		text(builder, "gui.spacecraft.timer.stop", "Stop", "Arrêter");
		text(builder, "gui.spacecraft.timer.trigger", "Trigger now", "Déclencher maintenant");
		text(builder, "gui.spacecraft.timer.running", "Counting down: %s s left", "Décompte : %s s restantes");
		text(builder, "gui.spacecraft.timer.stopped", "Stopped", "À l'arrêt");
		text(builder, "gui.spacecraft.timer.actions", "When the timer fires", "Au déclenchement");
		String[][] extents = {{"Front", "Devant"}, {"Back", "Derrière"}, {"Left", "Gauche"}, {"Right", "Droite"}, {"Up", "Haut"}, {"Down", "Bas"}};
		for (int i = 0; i < extents.length; i++) {
			text(builder, "gui.spacecraft.sensor.extent." + i, extents[i][0], extents[i][1]);
		}
		String[][] filters = {{"Owner/crew", "Équipage"}, {"Other players", "Autres joueurs"}, {"Monsters", "Monstres"}, {"Animals", "Animaux"},
			{"Items", "Objets"}, {"Ships", "Vaisseaux"}, {"Foreign ships only", "Vaisseaux étrangers seuls"}};
		for (int i = 0; i < filters.length; i++) {
			text(builder, "gui.spacecraft.sensor.filter." + i, filters[i][0], filters[i][1]);
		}
		text(builder, "gui.spacecraft.sensor.on_detect", "On detection", "À la détection");
		text(builder, "gui.spacecraft.sensor.on_lost", "When lost", "À la perte");
		text(builder, "gui.spacecraft.sensor.active", "Detecting (%s)", "Détection (%s)");
		text(builder, "gui.spacecraft.sensor.idle", "Nothing detected", "Rien de détecté");
		text(builder, "gui.spacecraft.event.property", "Property", "Propriété");
		text(builder, "gui.spacecraft.event.no_property", "(choose)", "(choisir)");
		text(builder, "gui.spacecraft.event.comparator", "Comparison", "Comparaison");
		text(builder, "gui.spacecraft.event.at_least", "At least", "Au moins");
		text(builder, "gui.spacecraft.event.at_most", "At most", "Au plus");
		text(builder, "gui.spacecraft.event.threshold", "Threshold", "Seuil");
		text(builder, "gui.spacecraft.event.combine", "Combine", "Combiner");
		text(builder, "gui.spacecraft.event.any", "Any target", "Une cible au moins");
		text(builder, "gui.spacecraft.event.all", "All targets", "Toutes les cibles");
		text(builder, "gui.spacecraft.event.targets", "Targets", "Cibles");
		text(builder, "gui.spacecraft.event.target_add", "+ Target", "+ Cible");
		text(builder, "gui.spacecraft.event.target_remove", "Remove target", "Retirer la cible");
		text(builder, "gui.spacecraft.event.reading", "Read: %s (%s values)", "Lu : %s (%s valeurs)");
		text(builder, "gui.spacecraft.event.on_met", "Condition met", "Condition remplie");
		text(builder, "gui.spacecraft.event.on_cleared", "Condition cleared", "Condition levée");
		text(builder, "gui.spacecraft.event.met", "Condition met", "Condition remplie");
		text(builder, "gui.spacecraft.event.cleared", "Condition not met", "Condition non remplie");
		for (int i = 0; i < 4; i++) {
			text(builder, "gui.spacecraft.button.label." + i, "Button " + (i + 1) + " label", "Libellé du bouton " + (i + 1));
			text(builder, "gui.spacecraft.button.list." + i, "Button " + (i + 1), "Bouton " + (i + 1));
		}
		text(builder, "gui.spacecraft.button.label_hint", "Button %s", "Bouton %s");
		text(builder, "gui.spacecraft.button.anyone", "Usable by anyone", "Utilisable par tous");
		text(builder, "gui.spacecraft.button.anyone.on", "Usable by anyone: yes", "Utilisable par tous : oui");
		text(builder, "gui.spacecraft.button.anyone.off", "Usable by anyone: no", "Utilisable par tous : non");
		text(builder, "gui.spacecraft.button.apply_labels", "Apply labels", "Appliquer les libellés");
		text(builder, "gui.spacecraft.button.status.anyone", "Ready, usable by anyone", "Prêt, utilisable par tous");
		text(builder, "gui.spacecraft.button.status.crew", "Ready, crew only", "Prêt, équipage seulement");
		text(builder, "gui.spacecraft.button.editor_title", "Button %s: these actions all run on each press",
			"Bouton %s : ces actions partent toutes à chaque appui");
		text(builder, "hud.spacecraft.button.aim", "Button %s", "Bouton %s");
		text(builder, "hud.spacecraft.button.aim_label", "Button %s · %s", "Bouton %s · %s");

		// Messages.
		message(builder, "logic.unpowered", "No power", "Pas d'énergie");
		message(builder, "button.denied", "You are not allowed to use these buttons", "Vous n'avez pas le droit d'utiliser ces boutons");
		message(builder, "button.pressed", "Button %s: %s action(s)", "Bouton %s : %s action(s)");
		// Un seul message pour tous les échecs d'ouverture (audit de sécurité du 2026-12-05, 1.B2).
		message(builder, "terminal.no_grid", "No grid within reach", "Aucune grille à portée");
		message(builder, "toolbar.missing", "Toolbar: target not found", "Barre d'outils : cible introuvable");
		message(builder, "toolbar.unknown_action", "Toolbar: action not available on this target", "Barre d'outils : action indisponible sur cette cible");
		message(builder, "toolbar.bad_arg", "Toolbar: invalid value", "Barre d'outils : valeur invalide");
		message(builder, "toolbar.throttled", "Toolbar: too many actions this tick", "Barre d'outils : trop d'actions à ce tick");
		message(builder, "toolbar.refused", "Toolbar: action refused", "Barre d'outils : action refusée");

		blueprints(builder);
		weapons(builder);
	}

	/** Armes (P9, lot 4) : blocs, munitions, missile, états, réglages, actions, propriétés, HUD, messages, commandes. */
	private void weapons(TranslationBuilder builder) {
		block(builder, ModBlocks.GATLING_GUN, "Gatling Gun", "Gatling");
		block(builder, ModBlocks.MISSILE_LAUNCHER, "Missile Launcher", "Lance-missiles");
		block(builder, ModBlocks.GATLING_TURRET, "Gatling Turret", "Tourelle gatling");
		block(builder, ModBlocks.TURRET_HEAD_PART, "Turret Head", "Tête de tourelle");
		block(builder, ModBlocks.MISSILE_PART, "Missile Body", "Corps de missile");
		block(builder, ModBlocks.MISSILE_TURRET, "Missile Turret", "Tourelle lance-missiles");
		block(builder, ModBlocks.MISSILE_TURRET_HEAD_PART, "Missile Turret Head", "Tête de tourelle lance-missiles");
		block(builder, ModBlocks.GATLING_TURRET_YAW_PART, "Gatling Turret Yoke", "Fourche de tourelle gatling");
		block(builder, ModBlocks.GATLING_TURRET_PITCH_PART, "Gatling Turret Barrels", "Canons de tourelle gatling");
		block(builder, ModBlocks.MISSILE_TURRET_YAW_PART, "Missile Turret Yoke", "Fourche de tourelle lance-missiles");
		block(builder, ModBlocks.MISSILE_TURRET_PITCH_PART, "Missile Turret Baskets", "Paniers de tourelle lance-missiles");
		item(builder, ModItems.GATLING_AMMO, "Gatling Ammo Box", "Caisse de munitions de gatling");
		item(builder, ModItems.MISSILE, "Missile", "Missile");
		builder.add(ModEntities.MISSILE, pick("Missile", "Missile"));
		text(builder, "gui.spacecraft.palette.category.weapons", "Weapons", "Armes");

		text(builder, "gui.spacecraft.weapon.continuous", "Continuous fire", "Tir continu");
		text(builder, "gui.spacecraft.weapon.status.off", "Switched off", "À l'arrêt");
		text(builder, "gui.spacecraft.weapon.status.ready", "Ready: %s rounds", "Prête : %s coups");
		text(builder, "gui.spacecraft.weapon.status.firing", "Firing: %s rounds", "Tir : %s coups");
		text(builder, "gui.spacecraft.weapon.status.no_ammo", "No ammunition", "Sans munitions");
		text(builder, "gui.spacecraft.weapon.status.disabled", "Weapons disabled on this server", "Armes désactivées sur ce serveur");
		text(builder, "gui.spacecraft.weapon.status.no_power", "No power", "Sans énergie");
		text(builder, "gui.spacecraft.weapon.status.searching", "Searching: no target", "En veille : aucune cible");
		text(builder, "gui.spacecraft.weapon.status.tracking", "Target acquired: %s rounds", "Sur une cible : %s coups");
		text(builder, "gui.spacecraft.weapon.status.blocked", "Line of fire blocked", "Tir masqué");
		text(builder, "gui.spacecraft.turret.range", "Range (m)", "Portée (m)");
		text(builder, "gui.spacecraft.turret.target_mobs", "Target mobs", "Viser les mobs");
		text(builder, "gui.spacecraft.turret.target_players", "Target players", "Viser les joueurs");
		text(builder, "gui.spacecraft.turret.target_ships", "Target ships", "Viser les vaisseaux");

		text(builder, "action.spacecraft.shoot_toggle", "Shoot on/off", "Tir marche/arrêt");
		text(builder, "action.spacecraft.shoot_on", "Shoot", "Tirer");
		text(builder, "action.spacecraft.shoot_off", "Stop shooting", "Cesser le tir");
		text(builder, "action.spacecraft.shoot_once", "Shoot once", "Tirer un coup");
		text(builder, "property.spacecraft.ammo", "Rounds", "Coups");
		text(builder, "property.spacecraft.firing", "Firing", "Tire");
		text(builder, "property.spacecraft.has_target", "Has a target", "A une cible");

		text(builder, "hud.spacecraft.ship.weapons", "Weapons", "Armes");
		text(builder, "hud.spacecraft.ship.weapons.ready", "%s rounds", "%s coups");
		text(builder, "hud.spacecraft.ship.weapons.firing", "firing (%s)", "tir (%s)");
		text(builder, "hud.spacecraft.ship.weapons.no_ammo", "no ammunition", "sans munitions");
		text(builder, "hud.spacecraft.ship.weapons.disabled", "disabled", "désactivées");

		message(builder, "weapons.disabled", "Weapons are disabled on this server", "Armes désactivées sur ce serveur");
		text(builder, "death.attack.spacecraft.bullet", "%1$s was shot", "%1$s a été abattu");
		text(builder, "death.attack.spacecraft.bullet.player", "%1$s was shot by %2$s", "%1$s a été abattu par %2$s");
		text(builder, "death.attack.spacecraft.missile", "%1$s was blown up by a missile", "%1$s a été soufflé par un missile");
		text(builder, "death.attack.spacecraft.missile.player", "%1$s was blown up by a missile from %2$s",
			"%1$s a été soufflé par un missile de %2$s");
		text(builder, "death.attack.spacecraft.ship_crash", "%1$s died in a ship crash", "%1$s est mort dans le crash de son vaisseau");
		text(builder, "gamerule.spacecraft.collision_terrain_damage", "Ship crashes dig craters", "Les crashs de vaisseaux creusent des cratères");
		text(builder, "gamerule.spacecraft.weapon_block_damage", "Weapons damage vanilla blocks", "Les armes abîment les blocs vanilla");
		text(builder, "gamerule.spacecraft.thruster_damage", "Thruster flames deal damage", "Les flammes des propulseurs font des dégâts");
		text(builder, "gamerule.spacecraft.reactor_explosions", "Running reactors explode when destroyed",
			"Les réacteurs en marche explosent quand ils sont détruits");
		text(builder, "gamerule.spacecraft.volatile_terrain_damage", "Reactor and hydrogen tank explosions dig terrain",
			"Les explosions de réacteurs et de réservoirs d'hydrogène creusent le terrain");
		text(builder, "gamerule.spacecraft.claims_protect_terrain", "Claims protect terrain from explosions, flames and craters",
			"Les zones protégées gardent leur terrain des explosions, des flammes et des cratères");
		text(builder, "gamerule.spacecraft.zero_gravity_movement_check", "Check player movement in zero gravity",
			"Contrôler le déplacement des joueurs en apesanteur");
		text(builder, "death.attack.spacecraft.ship_crash.player", "%1$s died in a ship crash caused by %2$s",
			"%1$s est mort dans un crash causé par %2$s");
		text(builder, "death.attack.spacecraft.impact", "%1$s slammed into a wall", "%1$s s'est écrasé contre un mur");
		text(builder, "death.attack.spacecraft.impact.player", "%1$s slammed into a wall while trying to escape %2$s",
			"%1$s s'est écrasé contre un mur en fuyant %2$s");
		text(builder, "death.attack.spacecraft.thruster_flame", "%1$s was scorched by a thruster flame",
			"%1$s a été carbonisé par une flamme de propulseur");
		text(builder, "death.attack.spacecraft.thruster_flame.player", "%1$s was scorched by a thruster flame because of %2$s",
			"%1$s a été carbonisé par une flamme de propulseur à cause de %2$s");
		// Sous-titres des sons des propulseurs (THRUSTER_SOUNDS_DESIGN §4.1) : les variantes étouffées (_vacuum) reprennent la clé de
		// leur version normale (ThrusterSoundIds).
		text(builder, "subtitles.spacecraft.thruster.hydrogen", "Hydrogen thruster roars", "Le propulseur à hydrogène gronde");
		text(builder, "subtitles.spacecraft.thruster.hydrogen.start", "Hydrogen thruster ignites", "Le propulseur à hydrogène s'allume");
		text(builder, "subtitles.spacecraft.thruster.hydrogen.stop", "Hydrogen thruster cuts out", "Le propulseur à hydrogène s'éteint");
		text(builder, "subtitles.spacecraft.thruster.atmospheric", "Atmospheric thruster whines", "Le propulseur atmosphérique vrombit");
		text(builder, "subtitles.spacecraft.thruster.ion", "Ion thruster hums", "Le propulseur ionique bourdonne");
		text(builder, "subtitles.spacecraft.thruster.ion.stop", "Ion thruster powers down", "Le propulseur ionique s'éteint");
		// Sous-titres des sons des blocs, des outils, des armes et des écrans (docs/BLOCK_SOUNDS_DESIGN.md §7), un par événement de SESound.
		text(builder, "subtitles.spacecraft.block.metal.place", "Metal block placed", "Bloc de métal posé");
		text(builder, "subtitles.spacecraft.block.metal.break", "Metal block dismantled", "Bloc de métal démonté");
		text(builder, "subtitles.spacecraft.block.metal.step", "Footsteps on metal", "Pas sur le métal");
		text(builder, "subtitles.spacecraft.block.metal.hit", "Metal struck", "Coup sur le métal");
		text(builder, "subtitles.spacecraft.block.metal.fall", "Fall on metal", "Chute sur le métal");
		text(builder, "subtitles.spacecraft.block.heavy_armor.place", "Heavy armor placed", "Armure lourde posée");
		text(builder, "subtitles.spacecraft.block.heavy_armor.break", "Heavy armor dismantled", "Armure lourde démontée");
		text(builder, "subtitles.spacecraft.block.heavy_armor.step", "Footsteps on heavy armor", "Pas sur l'armure lourde");
		text(builder, "subtitles.spacecraft.block.heavy_armor.hit", "Heavy armor struck", "Coup sur l'armure lourde");
		text(builder, "subtitles.spacecraft.block.heavy_armor.fall", "Fall on heavy armor", "Chute sur l'armure lourde");
		text(builder, "subtitles.spacecraft.block.armored_glass.place", "Armored glass placed", "Vitre blindée posée");
		text(builder, "subtitles.spacecraft.block.armored_glass.break", "Armored glass dismantled", "Vitre blindée démontée");
		text(builder, "subtitles.spacecraft.block.armored_glass.step", "Footsteps on armored glass", "Pas sur une vitre blindée");
		text(builder, "subtitles.spacecraft.block.armored_glass.hit", "Armored glass struck", "Coup sur une vitre blindée");
		text(builder, "subtitles.spacecraft.block.armored_glass.fall", "Fall on armored glass", "Chute sur une vitre blindée");
		text(builder, "subtitles.spacecraft.door.sliding.open", "Sliding door opens", "La porte coulissante s'ouvre");
		text(builder, "subtitles.spacecraft.door.sliding.close", "Sliding door closes", "La porte coulissante se ferme");
		text(builder, "subtitles.spacecraft.door.hangar.open", "Hangar door opens", "La porte de hangar s'ouvre");
		text(builder, "subtitles.spacecraft.door.hangar.close", "Hangar door closes", "La porte de hangar se ferme");
		text(builder, "subtitles.spacecraft.door.shutter.start", "Hangar shutter starts", "Le rideau du hangar démarre");
		text(builder, "subtitles.spacecraft.door.shutter.loop", "Hangar shutter rolls", "Le rideau du hangar défile");
		text(builder, "subtitles.spacecraft.door.shutter.end", "Hangar shutter stops", "Le rideau du hangar bute");
		text(builder, "subtitles.spacecraft.button.accept", "Button responds", "Un bouton répond");
		text(builder, "subtitles.spacecraft.button.deny", "Button refuses", "Un bouton refuse");
		text(builder, "subtitles.spacecraft.air_vent.toggle", "Air vent switches", "La bouche d'aération bascule");
		text(builder, "subtitles.spacecraft.tool.hand_welder", "Welder crackles", "La soudeuse crépite");
		text(builder, "subtitles.spacecraft.tool.ship_welder", "Welder crackles", "La soudeuse crépite");
		text(builder, "subtitles.spacecraft.tool.hand_grinder", "Grinder grinds", "La meuleuse racle");
		text(builder, "subtitles.spacecraft.tool.ship_grinder", "Grinder grinds", "La meuleuse racle");
		text(builder, "subtitles.spacecraft.tool.hand_drill", "Drill bites", "La foreuse mord");
		text(builder, "subtitles.spacecraft.tool.ship_drill", "Drill bites", "La foreuse mord");
		text(builder, "subtitles.spacecraft.tool.weld_complete", "Block fully welded", "Bloc soudé");
		text(builder, "subtitles.spacecraft.tool.paint", "Paint sprayed", "Peinture projetée");
		text(builder, "subtitles.spacecraft.weapon.gatling", "Gatling fires", "La gatling tire");
		text(builder, "subtitles.spacecraft.weapon.gatling_far", "Gatling fires far away", "Une gatling tire au loin");
		text(builder, "subtitles.spacecraft.weapon.missile_launch", "Missile launches", "Un missile part");
		text(builder, "subtitles.spacecraft.weapon.bullet_impact", "Bullet hits", "Une balle frappe");
		text(builder, "subtitles.spacecraft.explosion.blast", "Explosion", "Explosion");
		text(builder, "subtitles.spacecraft.explosion.reactor", "Reactor explodes", "Un réacteur explose");
		text(builder, "subtitles.spacecraft.explosion.reactor_fizzle", "Reactor fizzles out", "Un réacteur s'étouffe");
		text(builder, "subtitles.spacecraft.explosion.collision", "Ship crashes", "Un vaisseau percute un obstacle");
		text(builder, "subtitles.spacecraft.connector.eject", "Connector ejects", "Le connecteur éjecte");
		text(builder, "subtitles.spacecraft.landing_gear.break", "Landing gear tears loose", "Un train d'atterrissage est arraché");
		text(builder, "subtitles.spacecraft.pressure.blowout", "Room decompresses", "Une pièce se vide de son air");
		text(builder, "subtitles.spacecraft.gas_bottle.fill", "Gas bottle filled", "Bouteille de gaz remplie");
		text(builder, "subtitles.spacecraft.gas_bottle.empty", "Gas bottle emptied", "Bouteille de gaz vidée");
		text(builder, "subtitles.spacecraft.shield.raise", "Shield rises", "Un bouclier se lève");
		text(builder, "subtitles.spacecraft.shield.full", "Shield fully charged", "Un bouclier est plein");
		text(builder, "subtitles.spacecraft.shield.hit", "Shield takes a hit", "Un bouclier encaisse");
		text(builder, "subtitles.spacecraft.shield.break", "Shield breaks", "Un bouclier cède");
		text(builder, "subtitles.spacecraft.shield.down", "Shield generator shuts down", "Un générateur de bouclier disjoncte");
		text(builder, "subtitles.spacecraft.shield.hum", "Shield generator hums", "Un générateur de bouclier ronronne");
		text(builder, "subtitles.spacecraft.force_field.on", "Force field turns on", "Un champ de force s'allume");
		text(builder, "subtitles.spacecraft.force_field.off", "Force field turns off", "Un champ de force s'éteint");
		text(builder, "subtitles.spacecraft.force_field.touch", "Force field touched", "Un champ de force est touché");
		text(builder, "subtitles.spacecraft.force_field.pass", "Force field crossed", "Un champ de force est traversé");
		text(builder, "subtitles.spacecraft.force_field.ship", "Ship enters a force field", "Un vaisseau entre dans un champ de force");

		text(builder, "command.spacecraft.weapons.mode", "Weapons: mode %s, %s", "Armes : mode %s, %s");
		text(builder, "command.spacecraft.weapons.active", "active on this server", "actives sur ce serveur");
		text(builder, "command.spacecraft.weapons.inactive", "inactive on this server", "inactives sur ce serveur");
		// Ce que l'interrupteur couvre en plus des armes (WeaponRules#sparesOthers, AutopilotController).
		text(builder, "command.spacecraft.weapons.covers",
			"While they are inactive in multiplayer, crashes, thruster flames and reactor or tank explosions also spare non-allied players, their ships and their bases, and “Attack” is refused",
			"Tant qu'elles sont inactives en multijoueur, les chocs, les flammes et les explosions de réacteurs ou de réservoirs épargnent aussi les joueurs non alliés, leurs vaisseaux et leurs bases, et « Attaquer » est refusé");
		text(builder, "command.spacecraft.weapons.rule", "  %s: %s", "  %s : %s");
		text(builder, "command.spacecraft.weapons.unknown_mode", "Unknown mode « %s » (auto, on, off)", "Mode inconnu « %s » (auto, on, off)");
		text(builder, "command.spacecraft.weapons.unknown_rule", "Unknown rule « %s »", "Règle inconnue « %s »");

		// /spacecraft config : réglages serveur gardés avec le monde.
		text(builder, "command.spacecraft.config.header", "Server settings (name = value; default, range):", "Réglages du serveur (nom = valeur ; défaut, bornes) :");
		text(builder, "command.spacecraft.config.entry", "  %1$s = %2$s (default %3$s, %4$s to %5$s) - %6$s",
			"  %1$s = %2$s (défaut %3$s, %4$s à %5$s) - %6$s");
		text(builder, "command.spacecraft.config.admin_only", "Changing a setting needs administrator permission (level 3)",
			"Changer un réglage demande la permission d'administrateur (niveau 3)");
		text(builder, "command.spacecraft.config.unknown", "Unknown setting « %s »", "Réglage inconnu « %s »");
		text(builder, "command.spacecraft.config.out_of_range", "%1$s is out of range for %2$s (%3$s to %4$s); nothing changed",
			"%1$s est hors bornes pour %2$s (%3$s à %4$s) ; rien n'a changé");
		text(builder, "command.spacecraft.config.changed", "%1$s set to %2$s (was %3$s)", "%1$s réglé à %2$s (était %3$s)");
		text(builder, "command.spacecraft.config.reset_one", "%1$s back to its default, %2$s", "%1$s remis à son défaut, %2$s");
		text(builder, "command.spacecraft.config.reset_all", "All settings back to their defaults", "Tous les réglages remis à leur défaut");
		text(builder, "config.spacecraft.factions.max_members", "Members per group", "Membres par groupe");
		text(builder, "config.spacecraft.factions.max_pending_invites", "Pending invitations per group", "Invitations en attente par groupe");
		text(builder, "config.spacecraft.factions.max_received_invites", "Invitations received per player", "Invitations reçues par joueur");
		text(builder, "config.spacecraft.factions.max_banned", "Banned players per group", "Bannis par groupe");
		text(builder, "config.spacecraft.factions.invite_hours", "Invitation lifetime (hours)", "Durée de vie d'une invitation (heures)");
		text(builder, "config.spacecraft.factions.decline_cooldown_minutes", "Wait after a declined invitation (minutes)",
			"Attente après un refus d'invitation (minutes)");
		text(builder, "config.spacecraft.ships.default_limit", "Ships and bases per player when their rank sets no limit (0: no limit)",
			"Vaisseaux et bases par joueur quand son grade n'en fixe pas (0 : pas de limite)");
		// Tailles des vaisseaux et des plans (ShipSettings.SIZE_SETTINGS, BlueprintSettings.SIZE_SETTINGS).
		text(builder, "config.spacecraft.ships.max_assembly_blocks", "Blocks per assembly at most", "Blocs au plus par assemblage");
		text(builder, "config.spacecraft.ships.max_blocks", "Blocks per ship at most, merges and building included (0: no limit)",
			"Blocs au plus par vaisseau, fusions et constructions (0 : pas de limite)");
		text(builder, "config.spacecraft.blueprints.max_blocks", "Blocks per blueprint at most", "Blocs au plus par plan");
		text(builder, "config.spacecraft.blueprints.max_sections", "16³ sections per blueprint at most", "Sections de 16³ au plus par plan");
		// Blocs vanilla (VanillaBlockSettings) : plafond à bord, réparation dans le monde.
		text(builder, "config.spacecraft.vanilla_blocks.ship_max_points",
			"Weapon points a vanilla block can take on board a ship at most (light armor: 200; lighter blocks take less)",
			"Points d'arme au plus d'un bloc vanilla à bord d'un vaisseau (armure légère : 200 ; moins pour un bloc plus léger)");
		text(builder, "config.spacecraft.vanilla_blocks.world_recovery_seconds",
			"Seconds for a worn vanilla block of the world to fully heal (0: never; blocks on board never heal)",
			"Secondes pour qu'un bloc vanilla usé du monde se répare entièrement (0 : jamais ; à bord, jamais)");
		text(builder, "config.spacecraft.docking.grab_break_force_kn",
			"Grip of each landing gear or magnetic plate on a grabbed ship (kN; 0: unbreakable)",
			"Tenue de chaque train ou plaque magnétique sur un vaisseau saisi (kN ; 0 : incassable)");
		text(builder, "config.spacecraft.connectors.eject_items_per_second",
			"Items per second a connector in Throw out mode destroys (0: Throw out mode disabled)",
			"Objets par seconde qu'un connecteur en mode Éjecter détruit (0 : mode Éjecter désactivé)");
		text(builder, "config.spacecraft.remote.enabled",
			"Remote control of drones allowed (1) or disabled (0) on this server",
			"Commande à distance des drones permise (1) ou désactivée (0) sur ce serveur");
		text(builder, "config.spacecraft.remote.far_view",
			"Remote view up to the antenna range (1), or only within the body's view distance (0, no chunk tracking change)",
			"Vue déportée jusqu'à la portée de l'antenne (1), ou seulement dans la distance de vue du corps (0, suivi des chunks inchangé)");
		text(builder, "config.spacecraft.remote.max_autopilots_per_owner",
			"Autopilots engaged at once per owner (loaded ships; ownerless drone: per player who engages it, or one shared bucket per level when an ownerless block engages it)",
			"Pilotes automatiques engagés à la fois par propriétaire (vaisseaux chargés ; drone sans propriétaire : par joueur qui l'engage, ou un seau commun par niveau quand un bloc sans propriétaire l'engage)");
		text(builder, "config.spacecraft.remote.autopilot_keep_range", "Distance (m) within which a connected crew member keeps the chunks of a drone under autopilot (multiplayer: never an ownerless drone)",
			"Distance (m) à laquelle un joueur de l'équipage connecté garde les chunks d'un drone sous pilote automatique (multijoueur : jamais un drone sans propriétaire)");
		text(builder, "config.spacecraft.cameras.max_scan_range", "Maximum scan charge of a camera (m)",
			"Charge de balayage maximale d'une caméra (m)");
		text(builder, "config.spacecraft.cameras.linked_view_radius",
			"Radius (chunks) loaded without ticking around a camera watched through an antenna link (capped by the view distance); 0 disables linked views",
			"Rayon (chunks) chargé sans simulation autour d'une caméra regardée par liaison d'antenne (borné par la distance de vue) ; 0 coupe les vues liées");
		text(builder, "config.spacecraft.terminal.max_blocks", "Most blocks listed in the K menu (more: heavier for the server while the menu is open)",
			"Nombre maximal de blocs listés dans le menu K (plus haut : plus lourd pour le serveur quand le menu est ouvert)");

		// Commande à distance (REMOTE_CONTROL_DESIGN, lot 2 ; RemoteSessions) : début, refus et fins de session, commandes de test.
		// Argument %s : nom du drone.
		text(builder, "message.spacecraft.remote.started", "Remote control of %s: you have the controls",
			"Commande à distance de %s : vous avez la main");
		text(builder, "message.spacecraft.remote.already_controlling", "You already have the controls of %s",
			"Vous avez déjà les commandes de %s");
		text(builder, "message.spacecraft.remote.refused.disabled", "Remote control is disabled on this server",
			"La commande à distance est désactivée sur ce serveur");
		text(builder, "message.spacecraft.remote.refused.dead", "You cannot take remote control while dead",
			"Impossible de prendre la main à distance en étant mort");
		text(builder, "message.spacecraft.remote.refused.spectator", "Spectators cannot take remote control",
			"Un spectateur ne prend pas la main à distance");
		text(builder, "message.spacecraft.remote.refused.attached",
			"Sit at a control seat, or step off the ship, to take remote control",
			"Asseyez-vous à un poste, ou descendez du vaisseau, pour prendre la main à distance");
		// Refus d'avant les droits (revue du lot 2, I-2) : drone introuvable, sans droit ou sans propriétaire, un seul message, sans nom.
		text(builder, "message.spacecraft.remote.refused.unavailable",
			"No drone you may control here (not loaded, in transit, or not yours to command)",
			"Aucun drone que vous puissiez commander ici (pas chargé, en transit, ou vous n'avez pas le droit de le commander)");
		text(builder, "message.spacecraft.remote.refused.not_a_remote_control", "%s: no working remote control there",
			"%s : pas de commande à distance en état de marche à cet endroit");
		text(builder, "message.spacecraft.remote.refused.control_off", "%s: the remote control is turned off",
			"%s : la commande à distance est éteinte");
		text(builder, "message.spacecraft.remote.refused.control_unpowered", "%s: the remote control has no power",
			"%s : la commande à distance n'est pas alimentée");
		text(builder, "message.spacecraft.remote.refused.out_of_range", "%s: no active antenna of the drone reaches you",
			"%s : aucune antenne active du drone ne vous atteint");
		text(builder, "message.spacecraft.remote.refused.out_of_view", "%s is beyond your view distance (remote view is disabled on this server)",
			"%s est au-delà de votre distance de vue (vue déportée désactivée sur ce serveur)");
		text(builder, "message.spacecraft.remote.refused.aboard", "You are aboard %s: pilot it from your seat",
			"Vous êtes à bord de %s : pilotez-le depuis votre poste");
		text(builder, "message.spacecraft.remote.refused.occupied", "%s: someone is at its controls",
			"%s : quelqu'un est aux commandes");
		text(builder, "message.spacecraft.remote.refused.already_controlled", "%s: another player already controls it remotely",
			"%s : un autre joueur le commande déjà à distance");
		text(builder, "message.spacecraft.remote.end.released", "Remote control of %s: released",
			"Commande à distance de %s : main rendue");
		text(builder, "message.spacecraft.remote.end.body_hurt", "Remote control of %s lost: you are hurt",
			"Commande à distance de %s perdue : vous êtes blessé");
		text(builder, "message.spacecraft.remote.end.death", "Remote control of %s lost: you died",
			"Commande à distance de %s perdue : vous êtes mort");
		text(builder, "message.spacecraft.remote.end.disconnected", "Remote control of %s ended: disconnected",
			"Commande à distance de %s terminée : déconnexion");
		text(builder, "message.spacecraft.remote.end.dimension_changed", "Remote control of %s lost: you changed dimension",
			"Commande à distance de %s perdue : vous avez changé de dimension");
		text(builder, "message.spacecraft.remote.end.signal_lost", "Remote control of %s lost: no antenna signal",
			"Commande à distance de %s perdue : plus de signal d'antenne");
		text(builder, "message.spacecraft.remote.end.control_lost", "Remote control of %s lost: the remote control stopped working",
			"Commande à distance de %s perdue : la commande à distance ne fonctionne plus");
		text(builder, "message.spacecraft.remote.end.drone_lost", "Remote control of %s lost: the drone is gone",
			"Commande à distance de %s perdue : le drone n'est plus là");
		text(builder, "message.spacecraft.remote.end.rights_lost", "Remote control of %s lost: you are no longer allowed to pilot it",
			"Commande à distance de %s perdue : vous n'avez plus le droit de le piloter");
		text(builder, "message.spacecraft.remote.end.spectator", "Remote control of %s ended: spectator mode",
			"Commande à distance de %s terminée : mode spectateur");
		text(builder, "message.spacecraft.remote.end.seated_pilot", "Remote control of %s ended: a pilot sat at its controls",
			"Commande à distance de %s terminée : un pilote s'est assis aux commandes");
		text(builder, "message.spacecraft.remote.end.server_stopping", "Remote control of %s ended: the server is stopping",
			"Commande à distance de %s terminée : arrêt du serveur");
		text(builder, "message.spacecraft.remote.end.disabled", "Remote control of %s ended: disabled on this server",
			"Commande à distance de %s terminée : désactivée sur ce serveur");
		text(builder, "message.spacecraft.remote.end.switched", "Remote control of %s released for another drone",
			"Commande à distance de %s rendue pour un autre drone");
		text(builder, "message.spacecraft.remote.end.attached", "Remote control of %s ended: you are walking aboard a ship",
			"Commande à distance de %s terminée : vous marchez à bord d'un vaisseau");
		text(builder, "message.spacecraft.remote.end.out_of_view", "Remote control of %s ended: the drone left your view distance",
			"Commande à distance de %s terminée : le drone est sorti de votre distance de vue");
		text(builder, "message.spacecraft.remote.end.mount_changed", "Remote control of %s ended: you left your seat or mounted something",
			"Commande à distance de %s terminée : vous avez quitté votre siège, ou vous êtes monté sur quelque chose");
		text(builder, "message.spacecraft.remote.end.body_moved", "Remote control of %s ended: your body was moved",
			"Commande à distance de %s terminée : votre corps a été déplacé");
		// Lot 3 : préparation d'un drone (RemotePreload), avant sa prise en main.
		text(builder, "message.spacecraft.remote.join.linking", "Linking to the drone…", "Liaison avec le drone…");
		text(builder, "message.spacecraft.remote.join.timeout", "Link failed: the drone did not answer in time",
			"Liaison échouée : le drone n'a pas répondu à temps");
		text(builder, "message.spacecraft.remote.join.busy", "A link to a drone is already in progress",
			"Une liaison avec un drone est déjà en cours");
		text(builder, "message.spacecraft.remote.join.wait", "Wait a few seconds before linking to another drone",
			"Attendez quelques secondes avant une nouvelle liaison");
		text(builder, "message.spacecraft.remote.join.choose", "%s has several remote controls: choose one in the list",
			"%s a plusieurs commandes à distance : choisissez-en une dans la liste");
		text(builder, "message.spacecraft.remote.command.no_control", "No remote control of a loaded ship at %s",
			"Aucune commande à distance d'un vaisseau chargé en %s");
		text(builder, "message.spacecraft.remote.command.no_session", "You are not controlling any drone remotely",
			"Vous ne commandez aucun drone à distance");
		// Lot 4 : écran des commandes à distance (K sans bloc visé, ou bouton du terminal) et panneau du drone commandé.
		text(builder, "gui.spacecraft.remote.open", "Remote controls", "Commandes à distance");
		text(builder, "gui.spacecraft.remote.title", "Remote controls", "Commandes à distance");
		text(builder, "gui.spacecraft.remote.tab.drones", "Drones", "Drones");
		// Lot 6B : onglet des caméras (locales et liées par antenne), bouton « Caméras » du terminal.
		text(builder, "gui.spacecraft.remote.tab.cameras", "Cameras", "Caméras");
		text(builder, "gui.spacecraft.remote.open_cameras", "Cameras", "Caméras");
		text(builder, "gui.spacecraft.remote.view", "View", "Regarder");
		text(builder, "gui.spacecraft.remote.station", "Station", "Station");
		text(builder, "gui.spacecraft.remote.state.local", "on board", "à bord");
		text(builder, "gui.spacecraft.remote.status.cameras.searching", "Searching for cameras…", "Recherche des caméras…");
		text(builder, "gui.spacecraft.remote.status.cameras.none",
			"No camera in view: an active antenna of the station or ship must reach you",
			"Aucune caméra à voir : une antenne active de la station ou du vaisseau doit vous atteindre");
		text(builder, "gui.spacecraft.remote.status.cameras.count", "Cameras in view: %s", "Caméras à voir : %s");
		text(builder, "gui.spacecraft.remote.take", "Take the controls", "Prendre les commandes");
		text(builder, "gui.spacecraft.remote.join", "Link", "Joindre");
		text(builder, "gui.spacecraft.remote.release", "Release the drone", "Rendre la main");
		text(builder, "gui.spacecraft.remote.close", "Close", "Fermer");
		text(builder, "gui.spacecraft.remote.state.loaded", "loaded", "chargé");
		text(builder, "gui.spacecraft.remote.state.far", "out of area", "hors zone");
		text(builder, "gui.spacecraft.remote.status.searching", "Searching for drones…", "Recherche des drones…");
		text(builder, "gui.spacecraft.remote.status.none", "No drone in range: an active antenna of the drone must reach you",
			"Aucun drone à portée : une antenne active du drone doit vous atteindre");
		text(builder, "gui.spacecraft.remote.status.count", "Drones in range: %s", "Drones à portée : %s");
		text(builder, "gui.spacecraft.remote.status.linking", "Linking…", "Liaison…");
		text(builder, "gui.spacecraft.remote.status.unavailable", "Remote control is not available on this server",
			"La commande à distance n'est pas disponible sur ce serveur");
		text(builder, "hud.spacecraft.remote.title", "REMOTE: %s", "À DISTANCE : %s");
		text(builder, "hud.spacecraft.remote.link", "Link", "Liaison");
		text(builder, "hud.spacecraft.remote.linking", "Linking…", "Liaison…");
		text(builder, "hud.spacecraft.remote.range", "Range", "Portée");
		text(builder, "hud.spacecraft.remote.distance", "Distance", "Distance");
		text(builder, "hud.spacecraft.remote.signal", "Signal", "Signal");
		text(builder, "hud.spacecraft.remote.release", "Release", "Rendre la main");

		// Caméra (REMOTE_CONTROL_DESIGN, lot 6 ; CameraViews, CameraScan, ClientCameraView, CameraHud, CameraScreen).
		text(builder, "action.spacecraft.view", "Camera view", "Vue de la caméra");
		text(builder, "message.spacecraft.camera.scan.off", "Camera off, damaged or unpowered", "Caméra éteinte, endommagée ou non alimentée");
		text(builder, "message.spacecraft.camera.scan.no_charge", "The camera is not charged yet", "La caméra n'est pas encore chargée");
		text(builder, "message.spacecraft.camera.scan.busy", "Camera busy, try again", "Caméra occupée, réessayez");
		text(builder, "message.spacecraft.camera.view.no_origin",
			"No camera to look through: sit at a control station, take remote control of a drone, or come within range of an antenna",
			"Aucune caméra à voir : asseyez-vous à un poste, prenez la main d'un drone ou approchez-vous d'une antenne");
		text(builder, "message.spacecraft.camera.view.not_found", "Camera not found in this construction",
			"Caméra introuvable dans cette construction");
		text(builder, "message.spacecraft.camera.view.off", "This camera is off, damaged or unpowered",
			"Cette caméra est éteinte, endommagée ou non alimentée");
		text(builder, "message.spacecraft.camera.view.no_rights", "You may not use this camera", "Vous ne pouvez pas utiliser cette caméra");
		text(builder, "message.spacecraft.camera.view.no_camera", "No working camera in this construction",
			"Aucune caméra en service dans cette construction");
		text(builder, "message.spacecraft.camera.view.no_view", "Look through a camera to lock a target",
			"Regardez par une caméra pour verrouiller une cible");
		// Lot 6B : refus d'une vue liée par antenne (CameraLinkRules), station hors zone indisponible.
		text(builder, "message.spacecraft.camera.view.link_disabled", "Linked camera views are disabled on this server",
			"Les vues de caméra liées sont coupées sur ce serveur");
		text(builder, "message.spacecraft.camera.view.ownerless", "This camera has no owner: it cannot be watched from afar",
			"Cette caméra n'a pas de propriétaire : elle ne se regarde pas à distance");
		text(builder, "message.spacecraft.camera.view.no_link", "No active antenna of this camera's construction reaches you",
			"Aucune antenne active de la construction de cette caméra ne vous atteint");
		text(builder, "message.spacecraft.camera.view.out_of_view", "This camera is out of your view distance",
			"Cette caméra est hors de votre distance de vue");
		text(builder, "message.spacecraft.camera.view.switch_wait", "Linking: wait a moment before switching to another construction",
			"Liaison en cours : attendez un instant avant de passer à une autre construction");
		text(builder, "message.spacecraft.camera.join.unavailable", "Station unavailable: antenna off or out of range",
			"Station indisponible : antenne éteinte ou hors de portée");
		text(builder, "message.spacecraft.camera.join.wait", "Camera list just sent: wait a second", "Liste des caméras tout juste envoyée : attendez une seconde");
		text(builder, "message.spacecraft.camera.end.exited", "Camera view closed", "Vue de la caméra fermée");
		text(builder, "message.spacecraft.camera.end.cycled", "Back to normal view", "Retour à la vue normale");
		text(builder, "message.spacecraft.camera.end.camera_lost", "Camera view lost: the camera is gone", "Vue perdue : la caméra n'est plus là");
		text(builder, "message.spacecraft.camera.end.camera_off", "Camera view lost: the camera is off, damaged or unpowered",
			"Vue perdue : la caméra est éteinte, endommagée ou non alimentée");
		text(builder, "message.spacecraft.camera.end.origin_lost", "Camera view closed: you left your station",
			"Vue fermée : vous avez quitté votre poste");
		text(builder, "message.spacecraft.camera.end.rights_lost", "Camera view lost: you may no longer use this camera",
			"Vue perdue : vous ne pouvez plus utiliser cette caméra");
		text(builder, "message.spacecraft.camera.end.disconnected", "Camera view closed", "Vue de la caméra fermée");
		text(builder, "message.spacecraft.camera.end.dimension_changed", "Camera view closed: you changed dimension",
			"Vue fermée : vous avez changé de dimension");
		text(builder, "message.spacecraft.camera.end.death", "Camera view closed: you died", "Vue fermée : vous êtes mort");
		text(builder, "message.spacecraft.camera.end.server_stopping", "Camera view closed: the server is stopping",
			"Vue fermée : le serveur s'arrête");
		text(builder, "message.spacecraft.camera.end.link_lost", "Camera view lost: no antenna links you to it anymore",
			"Vue perdue : plus aucune antenne ne vous relie à la caméra");
		text(builder, "message.spacecraft.camera.end.body_hurt", "Camera view closed: you are hurt", "Vue fermée : vous êtes blessé");
		text(builder, "message.spacecraft.camera.end.linked_disabled", "Camera view closed: linked views were disabled",
			"Vue fermée : les vues liées ont été coupées");
		text(builder, "message.spacecraft.camera.end.out_of_view", "Camera view lost: the camera is out of your view distance",
			"Vue perdue : la caméra est hors de votre distance de vue");
		// Arguments : cible (nom du vaisseau ou « point fixe »), distance (m), commandes à distance qui l'ont reçue ; longueur balayée.
		text(builder, "message.spacecraft.camera.lock.locked", "Target locked: %s at %s m (%s remote controls)",
			"Cible verrouillée : %s à %s m (%s commandes à distance)");
		text(builder, "message.spacecraft.camera.lock.locked_alone", "Target locked: %s at %s m",
			"Cible verrouillée : %s à %s m");
		text(builder, "message.spacecraft.camera.lock.nothing", "Nothing to lock within %s m", "Rien à verrouiller sur %s m");
		// Revue du lot 6 (I-1) : rayon arrêté à une zone non chargée (distance d'arrêt) ; entité vivante touchée (nom, distance).
		text(builder, "message.spacecraft.camera.lock.unloaded", "Nothing to lock: unloaded area at %s m",
			"Rien à verrouiller : zone non chargée à %s m");
		text(builder, "message.spacecraft.camera.lock.unlockable", "%s at %s m cannot be locked", "%s à %s m, non verrouillable");
		text(builder, "message.spacecraft.camera.lock.creature", "A creature", "Une créature");
		// Joueur d'un autre équipage : son nom n'est pas montré, comme celui d'un vaisseau.
		text(builder, "message.spacecraft.camera.lock.player", "A player", "Un joueur");
		text(builder, "message.spacecraft.camera.lock.point", "fixed point", "point fixe");
		// Vaisseau d'un autre équipage : son nom n'est pas montré (décision de la revue du lot 6).
		text(builder, "message.spacecraft.camera.lock.ship", "ship", "vaisseau");
		text(builder, "hud.spacecraft.camera.title", "CAMERA: %s", "CAMÉRA : %s");
		text(builder, "hud.spacecraft.camera.charge", "Charge", "Charge");
		text(builder, "hud.spacecraft.camera.zoom", "Zoom", "Zoom");
		text(builder, "hud.spacecraft.camera.target", "Target", "Cible");
		text(builder, "hud.spacecraft.camera.none", "None", "Aucune");
		text(builder, "hud.spacecraft.camera.point", "Fixed point", "Point fixe");
		text(builder, "hud.spacecraft.camera.ship", "Ship", "Vaisseau");
		text(builder, "hud.spacecraft.camera.switch", "Cameras", "Caméras");
		text(builder, "hud.spacecraft.camera.lock_exit", "Lock · exit", "Verrou · sortie");
		// Lot 6B : liaison d'une vue liée (construction, distance du corps à l'antenne sur sa portée, signal).
		text(builder, "hud.spacecraft.camera.link", "Link", "Liaison");
		text(builder, "hud.spacecraft.camera.linking", "Linking…", "Liaison…");
		text(builder, "hud.spacecraft.camera.signal", "Signal", "Signal");
		text(builder, "gui.spacecraft.camera.charge", "Scan charge: %s / %s", "Charge de balayage : %s / %s");
		text(builder, "gui.spacecraft.camera.scan", "Last scan: %s", "Dernier balayage : %s");
		text(builder, "gui.spacecraft.camera.scan.hit", "%s at %s", "%s à %s");
		text(builder, "gui.spacecraft.camera.scan.unloaded", "stopped at an unloaded area, %s away", "arrêté à une zone non chargée, à %s");
		text(builder, "gui.spacecraft.camera.scan.nothing", "nothing within %s", "rien sur %s");
		text(builder, "gui.spacecraft.camera.scan.age", "%s s ago", "il y a %s s");
		text(builder, "gui.spacecraft.camera.scan.never", "No scan yet", "Aucun balayage encore");
		text(builder, "gui.spacecraft.camera.kind.none", "nothing", "rien");
		text(builder, "gui.spacecraft.camera.kind.block", "block", "bloc");
		text(builder, "gui.spacecraft.camera.kind.ship", "ship", "vaisseau");
		text(builder, "gui.spacecraft.camera.kind.player", "player", "joueur");
		text(builder, "gui.spacecraft.camera.kind.creature", "creature", "créature");
		text(builder, "gui.spacecraft.camera.locked", "Target locked: %s s left", "Cible verrouillée : encore %s s");
		text(builder, "gui.spacecraft.camera.unlocked", "No target locked", "Aucune cible verrouillée");

		// Pilote automatique (REMOTE_CONTROL_DESIGN, lot 5 ; RemoteControlScreen, AutopilotController). Arguments %s : nom du drone,
		// rang du point, nombre de points, distance (m), plafond.
		text(builder, "gui.spacecraft.autopilot.title", "Autopilot",
			"Pilote automatique");
		text(builder, "gui.spacecraft.autopilot.engaged", "Autopilot",
			"Pilote automatique");
		text(builder, "gui.spacecraft.autopilot.engage", "Engage",
			"Engager");
		text(builder, "gui.spacecraft.autopilot.disengage", "Disengage",
			"Couper");
		text(builder, "gui.spacecraft.autopilot.mode", "Mode",
			"Mode");
		text(builder, "gui.spacecraft.autopilot.mode.one_way", "One way",
			"Aller simple");
		text(builder, "gui.spacecraft.autopilot.mode.round_trip", "Round trip",
			"Aller-retour");
		text(builder, "gui.spacecraft.autopilot.mode.patrol", "Patrol",
			"Patrouille");
		text(builder, "gui.spacecraft.autopilot.mode.target", "Target",
			"Cible");
		text(builder, "gui.spacecraft.autopilot.speed", "Max speed",
			"Vitesse max");
		text(builder, "gui.spacecraft.autopilot.speed_value", "%s m/s",
			"%s m/s");
		text(builder, "gui.spacecraft.autopilot.add_typed", "Add coordinates",
			"Ajouter des coordonnées");
		text(builder, "gui.spacecraft.autopilot.add_gps", "Add a GPS point (id)",
			"Ajouter un point GPS (identifiant)");
		text(builder, "gui.spacecraft.autopilot.points", "List operation",
			"Opération sur la liste");
		text(builder, "gui.spacecraft.autopilot.list", "Waypoints %s/%s",
			"Points %s/%s");
		text(builder, "gui.spacecraft.autopilot.no_points", "No waypoint: add a GPS point or coordinates",
			"Aucun point : ajoutez un point GPS ou des coordonnées");
		text(builder, "gui.spacecraft.autopilot.clear", "Clear",
			"Vider");
		text(builder, "gui.spacecraft.autopilot.add", "Add",
			"Ajouter");
		text(builder, "gui.spacecraft.autopilot.gps", "GPS",
			"GPS");
		text(builder, "gui.spacecraft.autopilot.gps_none", "No GPS point here",
			"Aucun point GPS ici");
		text(builder, "gui.spacecraft.autopilot.typed_hint", "x y z, x,y,z or GPS:name:x:y:z:",
			"x y z, x,y,z ou GPS:nom:x:y:z:");
		text(builder, "gui.spacecraft.autopilot.unnamed", "Coordinates",
			"Coordonnées");
		text(builder, "gui.spacecraft.autopilot.not_on_ship", "The autopilot only works on a ship",
			"Réservé aux vaisseaux");
		text(builder, "gui.spacecraft.autopilot.status.engaged", "Engaged: point %s of %s, %s m",
			"Engagé : point %s sur %s, %s m");
		text(builder, "gui.spacecraft.autopilot.status.engaged_back", "Engaged: point %s of %s (return), %s m",
			"Engagé : point %s sur %s (retour), %s m");
		text(builder, "gui.spacecraft.autopilot.status.engaged_far", "Engaged: point %s of %s",
			"Engagé : point %s sur %s");
		text(builder, "gui.spacecraft.autopilot.status.idle", "Disengaged",
			"Coupé");
		text(builder, "gui.spacecraft.autopilot.status.stopped", "Disengaged: %s",
			"Coupé : %s");
		text(builder, "gui.spacecraft.autopilot.stop.arrived", "last waypoint reached",
			"dernier point atteint");
		text(builder, "gui.spacecraft.autopilot.stop.manual", "disengaged by hand",
			"coupé à la main");
		text(builder, "gui.spacecraft.autopilot.stop.pilot_input", "pilot input",
			"entrée du pilote");
		text(builder, "gui.spacecraft.autopilot.stop.dampeners", "dampeners toggled",
			"amortisseurs basculés");
		text(builder, "gui.spacecraft.autopilot.stop.control_off", "remote control off",
			"commande éteinte");
		text(builder, "gui.spacecraft.autopilot.stop.control_broken", "remote control damaged",
			"commande endommagée");
		text(builder, "gui.spacecraft.autopilot.stop.unpowered", "remote control without power",
			"commande sans énergie");
		text(builder, "gui.spacecraft.autopilot.stop.docked", "docked",
			"amarré");
		text(builder, "gui.spacecraft.autopilot.stop.transit", "orbital transit",
			"transit orbital");
		text(builder, "gui.spacecraft.autopilot.stop.replaced", "another remote control engaged",
			"autre commande engagée");
		text(builder, "gui.spacecraft.autopilot.stop.insufficient_thrust", "insufficient thrust",
			"poussée insuffisante");
		text(builder, "gui.spacecraft.autopilot.stop.no_waypoints", "no waypoint",
			"aucun point");
		text(builder, "gui.spacecraft.autopilot.stop.wrong_dimension", "waypoint in another dimension",
			"point dans une autre dimension");
		text(builder, "gui.spacecraft.autopilot.stop.no_ship", "not on a ship",
			"pas à bord d'un vaisseau");
		text(builder, "gui.spacecraft.autopilot.stop.external", "disengaged by the server",
			"coupé par le serveur");
		text(builder, "gui.spacecraft.autopilot.stop.cap", "autopilot limit reached",
			"limite de pilotes automatiques atteinte");
		text(builder, "gui.spacecraft.autopilot.stop.disabled", "remote control disabled on the server",
			"commande à distance désactivée sur le serveur");
		text(builder, "gui.spacecraft.autopilot.stop.other_ship", "engaged on another ship",
			"engagé sur un autre vaisseau");
		text(builder, "message.spacecraft.autopilot.stop.arrived", "Autopilot of %s: last waypoint reached",
			"Pilote automatique de %s : dernier point atteint");
		text(builder, "message.spacecraft.autopilot.stop.manual", "Autopilot of %s disengaged: disengaged by hand",
			"Pilote automatique de %s coupé : coupé à la main");
		text(builder, "message.spacecraft.autopilot.stop.pilot_input", "Autopilot of %s disengaged: pilot input",
			"Pilote automatique de %s coupé : entrée du pilote");
		text(builder, "message.spacecraft.autopilot.stop.dampeners", "Autopilot of %s disengaged: dampeners toggled",
			"Pilote automatique de %s coupé : amortisseurs basculés");
		text(builder, "message.spacecraft.autopilot.stop.control_off", "Autopilot of %s disengaged: remote control off",
			"Pilote automatique de %s coupé : commande éteinte");
		text(builder, "message.spacecraft.autopilot.stop.control_broken", "Autopilot of %s disengaged: remote control damaged",
			"Pilote automatique de %s coupé : commande endommagée");
		text(builder, "message.spacecraft.autopilot.stop.unpowered", "Autopilot of %s disengaged: remote control without power",
			"Pilote automatique de %s coupé : commande sans énergie");
		text(builder, "message.spacecraft.autopilot.stop.docked", "Autopilot of %s disengaged: docked",
			"Pilote automatique de %s coupé : amarré");
		text(builder, "message.spacecraft.autopilot.stop.transit", "Autopilot of %s disengaged: orbital transit",
			"Pilote automatique de %s coupé : transit orbital");
		text(builder, "message.spacecraft.autopilot.stop.replaced", "Autopilot of %s disengaged: another remote control engaged",
			"Pilote automatique de %s coupé : autre commande engagée");
		text(builder, "message.spacecraft.autopilot.stop.insufficient_thrust", "Autopilot of %s disengaged: insufficient thrust",
			"Pilote automatique de %s coupé : poussée insuffisante");
		text(builder, "message.spacecraft.autopilot.stop.no_waypoints", "Autopilot of %s disengaged: no waypoint",
			"Pilote automatique de %s coupé : aucun point");
		text(builder, "message.spacecraft.autopilot.stop.wrong_dimension", "Autopilot of %s disengaged: waypoint in another dimension",
			"Pilote automatique de %s coupé : point dans une autre dimension");
		text(builder, "message.spacecraft.autopilot.stop.no_ship", "Autopilot of %s disengaged: not on a ship",
			"Pilote automatique de %s coupé : pas à bord d'un vaisseau");
		text(builder, "message.spacecraft.autopilot.stop.external", "Autopilot of %s disengaged by the server",
			"Pilote automatique de %s coupé par le serveur");
		text(builder, "message.spacecraft.autopilot.stop.cap", "Autopilot of %s disengaged: autopilot limit reached",
			"Pilote automatique de %s coupé : limite de pilotes automatiques atteinte");
		text(builder, "message.spacecraft.autopilot.stop.disabled", "Autopilot of %s disengaged: remote control disabled on the server",
			"Pilote automatique de %s coupé : commande à distance désactivée sur le serveur");
		text(builder, "message.spacecraft.autopilot.stop.other_ship", "Autopilot of %s disengaged: engaged on another ship",
			"Pilote automatique de %s coupé : engagé sur un autre vaisseau");
		text(builder, "message.spacecraft.autopilot.refused.no_ship", "The autopilot only works on a ship",
			"Le pilote automatique ne marche qu'à bord d'un vaisseau");
		text(builder, "message.spacecraft.autopilot.refused.no_waypoints", "Add a waypoint first",
			"Ajoutez d'abord un point");
		text(builder, "message.spacecraft.autopilot.refused.wrong_dimension", "The current waypoint is in another dimension",
			"Le point courant est dans une autre dimension");
		text(builder, "message.spacecraft.autopilot.refused.control_off", "The remote control is off",
			"La commande à distance est éteinte");
		text(builder, "message.spacecraft.autopilot.refused.control_broken", "The remote control is damaged",
			"La commande à distance est endommagée");
		text(builder, "message.spacecraft.autopilot.refused.unpowered", "The remote control has no power",
			"La commande à distance n'est pas alimentée");
		text(builder, "message.spacecraft.autopilot.refused.docked", "The ship is docked",
			"Le vaisseau est amarré");
		text(builder, "message.spacecraft.autopilot.refused.disabled", "Remote control is disabled on this server",
			"La commande à distance est désactivée sur ce serveur");
		text(builder, "message.spacecraft.autopilot.refused.transit", "The ship is in orbital transit",
			"Le vaisseau est en transit orbital");
		text(builder, "message.spacecraft.autopilot.refused.cap", "Autopilot limit reached: %s engaged at most per owner",
			"Limite de pilotes automatiques atteinte : %s engagés au plus par propriétaire");
		text(builder, "message.spacecraft.autopilot.refused.commanded", "Someone else is commanding this drone: only they can engage",
			"Quelqu'un d'autre commande ce drone : lui seul peut engager");
		text(builder, "message.spacecraft.autopilot.point.unreadable", "Unreadable coordinates",
			"Coordonnées illisibles");
		text(builder, "message.spacecraft.autopilot.point.out_of_level", "This point is outside the drone's level",
			"Ce point est hors du niveau du drone");
		text(builder, "message.spacecraft.autopilot.point.unknown", "GPS point not found",
			"Point GPS introuvable");
		text(builder, "message.spacecraft.autopilot.point.other_dimension", "This GPS point is in another dimension than the drone",
			"Ce point GPS est dans une autre dimension que le drone");
		text(builder, "message.spacecraft.autopilot.point.full", "At most %s waypoints",
			"%s points au plus");
		text(builder, "message.spacecraft.autopilot.point.out_of_bounds", "This GPS point is outside the drone's level",
			"Ce point GPS est hors du niveau du drone");

		// Mode cible du pilote automatique (REMOTE_CONTROL_DESIGN, lot 7) : jamais le nom d'une cible.
		text(builder, "action.spacecraft.attack", "Attack locked target",
			"Attaquer la cible verrouillée");
		text(builder, "gui.spacecraft.autopilot.attack", "Attack",
			"Attaquer");
		text(builder, "gui.spacecraft.autopilot.target", "Target: %s",
			"Cible : %s");
		text(builder, "gui.spacecraft.autopilot.target.none", "No locked target",
			"Aucune cible verrouillée");
		text(builder, "gui.spacecraft.autopilot.target.ship", "Ship",
			"Vaisseau");
		text(builder, "gui.spacecraft.autopilot.target.point", "Fixed point",
			"Point fixe");
		text(builder, "gui.spacecraft.autopilot.target.at", "%s, %s m",
			"%s, %s m");
		text(builder, "gui.spacecraft.autopilot.status.attacking", "Attacking the target",
			"Attaque de la cible");
		text(builder, "gui.spacecraft.autopilot.target.pending", "Target out of the loaded area",
			"Cible hors de la zone chargée");
		text(builder, "gui.spacecraft.autopilot.stop.no_target", "no locked target",
			"aucune cible verrouillée");
		text(builder, "gui.spacecraft.autopilot.stop.target_expired", "target lock expired",
			"verrou de la cible expiré");
		text(builder, "gui.spacecraft.autopilot.stop.target_lost", "target lost",
			"cible disparue");
		text(builder, "gui.spacecraft.autopilot.stop.target_other_level", "target in another level",
			"cible dans un autre niveau");
		text(builder, "gui.spacecraft.autopilot.stop.target_too_far", "target more than 2 km away",
			"cible à plus de 2 km");
		text(builder, "gui.spacecraft.autopilot.stop.target_friendly", "allied target, friendly fire off",
			"cible alliée, tir ami désactivé");
		text(builder, "gui.spacecraft.autopilot.stop.target_self", "target in the drone's own construction",
			"cible dans la construction du drone");
		text(builder, "gui.spacecraft.autopilot.stop.weapons_off", "weapons disabled on this server",
			"armes désactivées sur ce serveur");
		text(builder, "message.spacecraft.autopilot.stop.no_target", "Autopilot of %s disengaged: no locked target",
			"Pilote automatique de %s coupé : aucune cible verrouillée");
		text(builder, "message.spacecraft.autopilot.stop.target_expired", "Autopilot of %s disengaged: target lost (lock expired)",
			"Pilote automatique de %s coupé : cible perdue (verrou expiré)");
		text(builder, "message.spacecraft.autopilot.stop.target_lost", "Autopilot of %s disengaged: target lost (ship gone)",
			"Pilote automatique de %s coupé : cible perdue (vaisseau disparu)");
		text(builder, "message.spacecraft.autopilot.stop.target_other_level", "Autopilot of %s disengaged: target lost (another level)",
			"Pilote automatique de %s coupé : cible perdue (autre niveau)");
		text(builder, "message.spacecraft.autopilot.stop.target_too_far", "Autopilot of %s disengaged: target lost (more than 2 km away)",
			"Pilote automatique de %s coupé : cible perdue (à plus de 2 km)");
		text(builder, "message.spacecraft.autopilot.stop.target_friendly",
			"Autopilot of %s disengaged: the new target belongs to your crew and friendly fire is off on this server",
			"Pilote automatique de %s coupé : la nouvelle cible appartient à votre équipage et le tir ami est désactivé sur ce serveur");
		text(builder, "message.spacecraft.autopilot.stop.target_self", "Autopilot of %s disengaged: the target is part of the drone's construction",
			"Pilote automatique de %s coupé : la cible fait partie de la construction du drone");
		text(builder, "message.spacecraft.autopilot.stop.weapons_off", "Autopilot of %s disengaged: weapons are disabled on this server",
			"Pilote automatique de %s coupé : armes désactivées sur ce serveur");
		text(builder, "message.spacecraft.autopilot.refused.no_target", "No locked target: lock one with a camera first",
			"Aucune cible verrouillée : verrouillez-en d'abord une avec une caméra");
		text(builder, "message.spacecraft.autopilot.refused.target_expired", "The target lock has expired: lock it again with a camera",
			"Le verrou de la cible a expiré : verrouillez-la de nouveau avec une caméra");
		text(builder, "message.spacecraft.autopilot.refused.target_lost", "The locked ship is gone",
			"Le vaisseau verrouillé a disparu");
		text(builder, "message.spacecraft.autopilot.refused.target_other_level", "The locked target is in another level",
			"La cible verrouillée est dans un autre niveau");
		text(builder, "message.spacecraft.autopilot.refused.target_too_far", "The locked target is more than 2 km away",
			"La cible verrouillée est à plus de 2 km");
		text(builder, "message.spacecraft.autopilot.refused.target_pending", "The locked ship is outside the loaded area: lock it again up close",
			"Le vaisseau verrouillé est hors de la zone chargée : verrouillez-le de nouveau de plus près");
		text(builder, "message.spacecraft.autopilot.refused.target_friendly",
			"Attack refused: the target belongs to your crew and friendly fire is off on this server",
			"Attaque refusée : la cible appartient à votre équipage et le tir ami est désactivé sur ce serveur");
		text(builder, "message.spacecraft.autopilot.refused.target_self", "Attack refused: the target is part of the drone's construction",
			"Attaque refusée : la cible fait partie de la construction du drone");
		text(builder, "message.spacecraft.autopilot.refused.weapons_off", "Attack refused: weapons are disabled on this server",
			"Attaque refusée : armes désactivées sur ce serveur");

		// GS de la commande à distance et de la caméra (REMOTE_CONTROL_DESIGN, lot 8) : actions et propriétés, jamais un nom de cible.
		text(builder, "action.spacecraft.autopilot_on", "Autopilot on", "Pilote automatique en marche");
		text(builder, "action.spacecraft.autopilot_off", "Autopilot off", "Pilote automatique arrêté");
		text(builder, "action.spacecraft.autopilot_toggle", "Autopilot on/off", "Pilote automatique marche/arrêt");
		text(builder, "action.spacecraft.mode_one_way", "One way", "Aller simple");
		text(builder, "action.spacecraft.mode_round_trip", "Round trip", "Aller-retour");
		text(builder, "action.spacecraft.mode_patrol", "Patrol", "Patrouille");
		text(builder, "action.spacecraft.speed_limit", "Set speed limit", "Régler la vitesse maximale");
		text(builder, "action.spacecraft.waypoint_add", "Add waypoint", "Ajouter un point");
		text(builder, "action.spacecraft.waypoints_clear", "Clear waypoints", "Vider les points");
		text(builder, "action.spacecraft.goto", "Go to", "Aller à");
		text(builder, "action.spacecraft.target_clear", "Forget target", "Oublier la cible");
		text(builder, "action.spacecraft.take_control", "Take control", "Prendre la main");
		text(builder, "action.spacecraft.scan", "Scan", "Balayer");
		text(builder, "property.spacecraft.autopilot", "Autopilot", "Pilote automatique");
		text(builder, "property.spacecraft.mode", "Mode", "Mode");
		text(builder, "property.spacecraft.speed_limit", "Speed limit", "Vitesse maximale");
		text(builder, "property.spacecraft.waypoints", "Waypoints", "Points");
		text(builder, "property.spacecraft.waypoint", "Current waypoint", "Point courant");
		text(builder, "property.spacecraft.waypoint_distance", "Waypoint distance", "Distance du point");
		text(builder, "property.spacecraft.arrived", "Arrived", "Arrivé");
		text(builder, "property.spacecraft.target_distance", "Target distance", "Distance de la cible");
		text(builder, "property.spacecraft.target_speed", "Target speed", "Vitesse de la cible");
		text(builder, "property.spacecraft.target_x", "Target X", "X de la cible");
		text(builder, "property.spacecraft.target_y", "Target Y", "Y de la cible");
		text(builder, "property.spacecraft.target_z", "Target Z", "Z de la cible");
		text(builder, "property.spacecraft.controlled", "Remotely controlled", "Commandé à distance");
		text(builder, "property.spacecraft.x", "X", "X");
		text(builder, "property.spacecraft.y", "Y", "Y");
		text(builder, "property.spacecraft.z", "Z", "Z");
		text(builder, "property.spacecraft.scan_range", "Scan range", "Portée de balayage");
		text(builder, "property.spacecraft.scan_hit", "Scan hit", "Balayage réussi");
		text(builder, "property.spacecraft.scan_kind", "Scan hit kind", "Genre touché");
		text(builder, "property.spacecraft.scan_distance", "Scan distance", "Distance balayée");
		text(builder, "property.spacecraft.scan_x", "Scan X", "X balayé");
		text(builder, "property.spacecraft.scan_y", "Scan Y", "Y balayé");
		text(builder, "property.spacecraft.scan_z", "Scan Z", "Z balayé");
		text(builder, "property.spacecraft.scan_vx", "Scan speed X", "Vitesse X balayée");
		text(builder, "property.spacecraft.scan_vy", "Scan speed Y", "Vitesse Y balayée");
		text(builder, "property.spacecraft.scan_vz", "Scan speed Z", "Vitesse Z balayée");
		text(builder, "property.spacecraft.scan_relation", "Scan relation", "Relation balayée");
		text(builder, "property.spacecraft.scan_tick", "Scan tick", "Tick du balayage");

		// Limite de vaisseaux et de bases par joueur (ShipLimits ; messages du serveur avec repli français).
		text(builder, "message.spacecraft.ship.limit.reached", "Ship and base limit reached: %s/%s%s",
			"Limite de vaisseaux et de bases atteinte : %s/%s%s");
		text(builder, "message.spacecraft.ship.limit.reached_detach",
			"Ship and base limit reached: %s/%s%s; once detached, the head would be one more ship",
			"Limite de vaisseaux et de bases atteinte : %s/%s%s ; détachée, la tête serait un vaisseau de plus");
		// Désassemblage : total après l'opération, limite, détail du compte actuel, total actuel.
		text(builder, "message.spacecraft.ship.limit.reached_disassemble_base",
			"Ship and base limit exceeded: %1$s/%2$s after disassembly, against %4$s today%3$s; it would become a base",
			"Limite de vaisseaux et de bases dépassée : %1$s/%2$s après le désassemblage, contre %4$s aujourd'hui%3$s ; il deviendrait "
				+ "une base");
		text(builder, "message.spacecraft.ship.limit.reached_base",
			"Ship and base limit reached: %s/%s%s; this block would start a new base (place it against an existing base)",
			"Limite de vaisseaux et de bases atteinte : %s/%s%s ; ce bloc commencerait une nouvelle base (posez-le contre une base "
				+ "existante)");
		text(builder, "message.spacecraft.ship.limit.reached_grow",
			"Ship and base limit reached: %s/%s%s; a single-block grid does not count, but it would with one more block",
			"Limite de vaisseaux et de bases atteinte : %s/%s%s ; une grille d'un seul bloc ne compte pas, avec un bloc de plus elle "
				+ "compterait");
		text(builder, "message.spacecraft.ship.limit.ships_one", "%s ship", "%s vaisseau");
		text(builder, "message.spacecraft.ship.limit.ships_many", "%s ships", "%s vaisseaux");
		text(builder, "message.spacecraft.ship.limit.bases_one", "%s base", "%s base");
		text(builder, "message.spacecraft.ship.limit.bases_many", "%s bases", "%s bases");
		text(builder, "message.spacecraft.ship.limit.detail", " (%s)", " (%s)");
		text(builder, "message.spacecraft.ship.limit.part", "%s: %s", "%s : %s");
		text(builder, "message.spacecraft.ship.limit.in_world", "in the world", "dans le monde");
		text(builder, "message.spacecraft.ship.limit.stored", "stored", "rangés");
		text(builder, "message.spacecraft.ship.limit.status", "%1$s: %2$s/%3$s ships and bases, %5$s limit%4$s",
			"%1$s : %2$s/%3$s vaisseaux et bases, limite du %5$s%4$s");
		text(builder, "message.spacecraft.ship.limit.status_unlimited", "%1$s: %2$s ships and bases, no limit%3$s",
			"%1$s : %2$s vaisseaux et bases, pas de limite%3$s");
		text(builder, "message.spacecraft.ship.limit.status_exempt", "%1$s: %2$s ships and bases, exempt from the limit%3$s",
			"%1$s : %2$s vaisseaux et bases, exempté de la limite%3$s");
		text(builder, "message.spacecraft.ship.limit.source.rank", "rank", "grade");
		text(builder, "message.spacecraft.ship.limit.source.default", "server", "réglage du serveur");
		text(builder, "message.spacecraft.ship.limit.offline_note", "(offline)", "(hors ligne)");
		text(builder, "message.spacecraft.ship.limit.rank_unavailable", "(rank unavailable: server setting used)",
			"(grade illisible : réglage du serveur appliqué)");
		text(builder, "message.spacecraft.ship.limit.bypass_unavailable", "(exemption unavailable: not applied)",
			"(exemption illisible, non appliquée)");
		text(builder, "message.spacecraft.ship.limit.rank_cached", "(rank unavailable: last known limit used)",
			"(grade illisible : dernière limite connue appliquée)");
		text(builder, "message.spacecraft.ship.limit.bypass_cached", "(exemption unavailable: last known one used)",
			"(exemption illisible : dernière connue appliquée)");
		text(builder, "message.spacecraft.ship.limit.list_entry", "- ship %1$s (%2$s %3$s %4$s): %5$s, no. %6$s",
			"- vaisseau %1$s (%2$s %3$s %4$s) : %5$s, n° %6$s");
		text(builder, "message.spacecraft.ship.limit.list_base", "- base %1$s (%2$s %3$s %4$s): %5$s functional blocks, no. %6$s",
			"- base %1$s (%2$s %3$s %4$s) : %5$s blocs fonctionnels, n° %6$s");
		text(builder, "message.spacecraft.ship.limit.forget_base.done",
			"Base no. %1$s forgotten (%2$s, %3$s %4$s %5$s). If it is still loaded, it comes back at once under a new number and the "
				+ "count does not change; if it is unloaded but still there, it comes back the next time its chunks load",
			"Base n° %1$s oubliée (%2$s, %3$s %4$s %5$s). Encore chargée, elle revient aussitôt sous un nouveau numéro et le compte ne "
				+ "change pas ; déchargée mais encore là, elle revient au prochain chargement de ses chunks");
		text(builder, "message.spacecraft.ship.limit.forget_base.unknown", "No base no. %s", "Aucune base n° %s");
		text(builder, "message.spacecraft.ship.limit.list_blocks", "%s blocks", "%s blocs");
		text(builder, "message.spacecraft.ship.limit.list_unloaded", "unloaded", "déchargé");
		text(builder, "message.spacecraft.ship.limit.list_external", "- %s: %s", "- %s : %s");
		text(builder, "message.spacecraft.ship.limit.list_more", "… and %s more", "… et %s autres");
		// Suppression d'une de ses grilles (GridDeletion : /spacecraft ship limit delete).
		text(builder, "message.spacecraft.ship.limit.delete.hover",
			"Click to prepare its deletion (nothing is deleted right away)",
			"Cliquer pour préparer sa suppression (rien n'est supprimé tout de suite)");
		text(builder, "message.spacecraft.ship.limit.delete.title_ship",
			"Delete ship no. %1$s, %2$s (%3$s %4$s %5$s)?",
			"Supprimer le vaisseau n° %1$s, %2$s (%3$s %4$s %5$s) ?");
		text(builder, "message.spacecraft.ship.limit.delete.title_base",
			"Delete base no. %1$s, %2$s (%3$s %4$s %5$s)?",
			"Supprimer la base n° %1$s, %2$s (%3$s %4$s %5$s) ?");
		text(builder, "message.spacecraft.ship.limit.delete.changed",
			"This grid has changed since: nothing was deleted, check again what would go.",
			"Cette grille a changé depuis : rien n'est supprimé, relisez ce qui partirait.");
		text(builder, "message.spacecraft.ship.limit.delete.blocks", "Blocks removed: %s", "Blocs retirés : %s");
		text(builder, "message.spacecraft.ship.limit.delete.heads", " (with %s joint head(s))", " (avec %s tête(s) d'articulation)");
		text(builder, "message.spacecraft.ship.limit.delete.items", "Contents lost: %s items", "Contenu perdu : %s objets");
		text(builder, "message.spacecraft.ship.limit.delete.kept",
			"The Minecraft blocks touching it stay in place",
			"Les blocs de Minecraft qui la touchent restent en place");
		text(builder, "message.spacecraft.ship.limit.delete.warning",
			"It disappears forever, with everything inside: nothing is given back.",
			"Elle disparaît pour toujours, avec tout son contenu : rien n'est rendu.");
		text(builder, "message.spacecraft.ship.limit.delete.button", "[Delete forever]", "[Supprimer définitivement]");
		text(builder, "message.spacecraft.ship.limit.delete.expires", "(within %s seconds)", "(dans les %s secondes)");
		text(builder, "message.spacecraft.ship.limit.delete.confirm_first",
			"Ask for the deletion of this grid first: %s",
			"Demandez d'abord la suppression de cette grille : %s");
		text(builder, "message.spacecraft.ship.limit.delete.searching",
			"Finding and checking the grid… (%s seconds at most)",
			"Recherche et vérification de la grille… (%s secondes au plus)");
		text(builder, "message.spacecraft.ship.limit.delete.removing",
			"Deleting grid no. %1$s (%2$s blocks)…",
			"Suppression de la grille n° %1$s en cours (%2$s blocs)…");
		text(builder, "message.spacecraft.ship.limit.delete.done",
			"Grid no. %1$s deleted. You have %2$s ships and bases left.",
			"Grille n° %1$s supprimée. Il vous reste %2$s vaisseaux et bases.");
		text(builder, "message.spacecraft.ship.limit.delete.unknown",
			"None of your counted grids is no. %s (list: /spacecraft ship limit)",
			"Aucune de vos grilles comptées ne porte le n° %s (liste : /spacecraft ship limit)");
		text(builder, "message.spacecraft.ship.limit.delete.ambiguous",
			"Several of your ships start with %s: use the number shown by /spacecraft ship limit",
			"Plusieurs de vos vaisseaux commencent par %s : reprenez l'identifiant de /spacecraft ship limit");
		text(builder, "message.spacecraft.ship.limit.delete.not_yours",
			"This grid no longer counts for you: nothing was deleted",
			"Cette grille n'est plus dans votre compte : rien n'est supprimé");
		text(builder, "message.spacecraft.ship.limit.delete.not_found",
			"Grid no. %s was not found in the world: nothing was deleted. Tell an administrator if it still counts",
			"La grille n° %s n'a pas été retrouvée dans le monde : rien n'est supprimé. Prévenez un administrateur si elle compte toujours");
		text(builder, "message.spacecraft.ship.limit.delete.too_spread",
			"This base spreads too far to be loaded at once: move closer, then try again",
			"Cette base s'étend trop loin pour être chargée d'un coup : approchez-vous, puis recommencez");
		text(builder, "message.spacecraft.ship.limit.delete.busy",
			"One of your grids is already being searched for or deleted",
			"Une de vos grilles est déjà en cours de recherche ou de suppression");
		text(builder, "message.spacecraft.ship.limit.delete.crowded",
			"The server is already searching for other grids: try again in a few seconds",
			"Le serveur cherche déjà d'autres grilles : réessayez dans quelques secondes");
		text(builder, "message.spacecraft.ship.limit.delete.wait",
			"Wait a few seconds before searching for an unloaded grid again",
			"Attendez quelques secondes avant de chercher de nouveau une grille déchargée");
		text(builder, "message.spacecraft.ship.limit.delete.too_fast",
			"Too many requests at once: try again in a few seconds",
			"Trop de demandes à la fois : réessayez dans quelques secondes");
		text(builder, "message.spacecraft.ship.limit.delete.players_only",
			"Only a player can delete one of their grids",
			"Seul un joueur peut supprimer une de ses grilles");
		text(builder, "message.spacecraft.ship.limit.delete.refused.mode",
			"Your game mode does not let you break blocks: nothing was deleted",
			"Votre mode de jeu ne permet pas de casser des blocs : rien n'est supprimé");
		text(builder, "message.spacecraft.ship.limit.delete.refused.too_big",
			"This base is too large to be deleted at once: split it in two first",
			"Cette base est trop grande pour être supprimée d'un coup : séparez-la d'abord en deux");
		text(builder, "message.spacecraft.ship.limit.delete.refused.unreadable",
			"The contents of this grid cannot be read (missing mod or newer version): nothing was deleted",
			"Le contenu de cette grille est illisible (mod manquant ou version plus récente) : rien n'est supprimé");
		text(builder, "message.spacecraft.ship.limit.delete.refused.transit",
			"This grid has just changed dimension: try again in a few minutes",
			"Cette grille vient de changer de dimension : réessayez dans quelques minutes");
		text(builder, "message.spacecraft.ship.limit.delete.refused.head",
			"A joint head of this grid belongs to %s: detach it first",
			"Une tête d'articulation de cette grille appartient à %s : détachez-la d'abord");
		text(builder, "message.spacecraft.ship.limit.delete.refused.aboard",
			"%s is aboard or right next to this grid: everyone must move away first",
			"%s est à bord ou tout près de cette grille : il faut s'en éloigner d'abord");
		text(builder, "message.spacecraft.ship.limit.delete.refused.someone", "A player", "Un joueur");
		text(builder, "message.spacecraft.ship.limit.delete.refused.blocks",
			"This grid contains a block of %1$s, who is not in your crew: %2$s (%3$s %4$s %5$s)",
			"Cette grille contient un bloc de %1$s, qui n'est pas de votre équipage : %2$s (%3$s %4$s %5$s)");
		text(builder, "message.spacecraft.ship.limit.delete.refused.contents",
			"Nobody knows who owns the contents of this block: %1$s (%2$s %3$s %4$s). Empty it first",
			"On ne sait pas à qui est le contenu de ce bloc : %1$s (%2$s %3$s %4$s). Videz-le d'abord");
		text(builder, "message.spacecraft.ship.limit.delete.refused.protected",
			"A block of this base is in a protected area (%1$s %2$s %3$s): nothing was deleted",
			"Un bloc de cette base est dans une zone protégée (%1$s %2$s %3$s) : rien n'est supprimé");
	}

	/** Projecteur de plans (P9, lot 5) : bloc, objet, écran, HUD, messages, commandes, propriétés. */
	private void blueprints(TranslationBuilder builder) {
		block(builder, ModBlocks.PROJECTOR, "Projector", "Projecteur");
		item(builder, ModItems.BLUEPRINT, "Blueprint", "Plan");
		text(builder, "tooltip.spacecraft.blueprint.blank", "Blank: right-click a ship you may modify to capture it, or /blueprint load <name>",
			"Vierge : clic droit sur un vaisseau que vous pouvez modifier pour le capturer, ou /blueprint load <nom>");
		text(builder, "tooltip.spacecraft.blueprint.blank_remote", "Blank: right-click a ship you may modify to save it on your PC; in the air, "
			+ "choose one of your blueprints", "Vierge : clic droit sur un vaisseau que vous pouvez modifier pour l'enregistrer sur votre PC ; dans le "
			+ "vide, choisissez un de vos plans");
		text(builder, "tooltip.spacecraft.blueprint.written", "« %s » — %s blocks", "« %s » — %s blocs");
		text(builder, "tooltip.spacecraft.blueprint.load", "Right-click a projector to load it", "Clic droit sur un projecteur pour le charger");

		text(builder, "gui.spacecraft.projector.offset_x", "Offset X", "Décalage X");
		text(builder, "gui.spacecraft.projector.offset_y", "Offset Y", "Décalage Y");
		text(builder, "gui.spacecraft.projector.offset_z", "Offset Z", "Décalage Z");
		text(builder, "gui.spacecraft.projector.rotation", "Rotation", "Rotation");
		text(builder, "gui.spacecraft.projector.clear", "Remove blueprint", "Retirer le plan");
		text(builder, "gui.spacecraft.projector.clear_short", "Remove", "Retirer");
		text(builder, "gui.spacecraft.projector.status.no_plan", "No blueprint loaded", "Aucun plan chargé");
		text(builder, "gui.spacecraft.projector.status.no_power", "No power", "Sans énergie");
		text(builder, "gui.spacecraft.projector.status.complete", "Projection complete", "Projection achevée");
		text(builder, "gui.spacecraft.projector.status.remaining", "Projecting: %s left", "Projection : %s restants");
		text(builder, "gui.spacecraft.projector.none", "Right-click this projector with a written blueprint to load a copy of it.",
			"Clic droit sur ce projecteur avec un plan écrit pour en charger une copie.");
		text(builder, "gui.spacecraft.projector.plan", "Blueprint: %s", "Plan : %s");
		text(builder, "gui.spacecraft.projector.author", "by %s · %s", "par %s · %s");
		text(builder, "gui.spacecraft.projector.blocks", "%s blocks", "%s blocs");
		text(builder, "gui.spacecraft.projector.built", "Built: %s / %s", "Construits : %s / %s");
		text(builder, "gui.spacecraft.projector.weld", "To weld: %s", "À souder : %s");
		text(builder, "gui.spacecraft.projector.missing", "To build: %s", "À construire : %s");
		text(builder, "gui.spacecraft.projector.floating", "Awaiting support: %s", "Sans appui : %s");
		text(builder, "gui.spacecraft.projector.conflicts", "Wrong block: %s", "Mauvais bloc : %s");
		text(builder, "gui.spacecraft.projector.extras", "Extra blocks: %s", "Blocs en trop : %s");
		text(builder, "gui.spacecraft.projector.extras_unknown", "Extra blocks: not counted", "Blocs en trop : non comptés");
		text(builder, "gui.spacecraft.projector.indicative", "Vanilla (by hand): %s", "Vanilla (à la main) : %s");
		text(builder, "gui.spacecraft.projector.unknown", "Unloaded cells: %s", "Non chargées : %s");
		text(builder, "gui.spacecraft.projector.waiting_one", "%s part is waiting for its head", "%s partie attend sa tête");
		text(builder, "gui.spacecraft.projector.waiting", "%s parts are waiting for their heads", "%s parties attendent leur tête");
		text(builder, "gui.spacecraft.projector.waiting_tooltip", "What a rotor, hinge or piston carries is shown in grey until its head is there. Weld the "
			+ "base, then the head in front of it, in blue. The head also comes by itself if conveyors bring steel plates to the base.",
			"Ce que porte un rotor, une charnière ou un piston se montre en gris tant que sa tête manque. Soudez la base, puis la tête devant elle, "
			+ "en bleu. La tête vient aussi d'elle-même si des plaques d'acier arrivent à la base par convoyeur.");
		text(builder, "gui.spacecraft.projector.offset", "Offset (Shift: ±5)", "Décalage (Maj : ±5)");
		text(builder, "gui.spacecraft.projector.rotate_x", "Turn X", "Pivoter X");
		text(builder, "gui.spacecraft.projector.rotate_y", "Turn Y", "Pivoter Y");
		text(builder, "gui.spacecraft.projector.rotate_z", "Turn Z", "Pivoter Z");
		text(builder, "gui.spacecraft.projector.reset_rotation", "Reset", "Réinitialiser");
		// Couches de l'hologramme (P9_DESIGN §9.11) ; libellé court : nom des touches et reste tiennent sur la même ligne.
		text(builder, "gui.spacecraft.projector.layers", "Layers (%s / %s)", "Couches (%s / %s)");
		text(builder, "gui.spacecraft.projector.layers_tooltip", "With a hand welder: %s / %s to change layer, %s to change what is shown. "
			+ "Shared with everyone: welders only start the layers shown.", "Soudeuse à main tenue : %s / %s pour changer de couche, %s pour "
			+ "changer l'affichage. Réglage commun à tous : les soudeuses ne commencent que les couches montrées.");
		text(builder, "gui.spacecraft.projector.layers_all", "All", "Tout");
		text(builder, "gui.spacecraft.projector.layers_single", "One layer", "Une couche");
		text(builder, "gui.spacecraft.projector.layers_up_to", "Up to", "Jusqu'à");
		text(builder, "gui.spacecraft.projector.layer_remaining", "left: %s", "reste : %s");
		text(builder, "gui.spacecraft.projector.on", "Projector: on", "Projecteur : marche");
		text(builder, "gui.spacecraft.projector.off", "Projector: off", "Projecteur : arrêt");
		text(builder, "gui.spacecraft.projector.on_short", "Running", "En marche");
		text(builder, "gui.spacecraft.projector.off_short", "Stopped", "À l'arrêt");
		text(builder, "gui.spacecraft.projector.hint", "Welders build the hologram from inventory or cargo",
			"Les soudeuses construisent l'hologramme (inventaire, cargos)");
		text(builder, "gui.spacecraft.projector.library", "Library", "Bibliothèque");
		text(builder, "gui.spacecraft.projector.library_load", "Load", "Charger");
		text(builder, "gui.spacecraft.projector.library_back", "Back", "Retour");

		// Écran « Bibliothèque » des plans du PC (serveur distant, 2026-12-05).
		text(builder, "gui.spacecraft.blueprint_library.title", "Blueprint library", "Bibliothèque des plans");
		text(builder, "gui.spacecraft.blueprint_library.count", "%s blueprint(s)", "%s plan(s)");
		text(builder, "gui.spacecraft.blueprint_library.search", "Search", "Rechercher");
		text(builder, "gui.spacecraft.blueprint_library.send", "Send", "Envoyer");
		text(builder, "gui.spacecraft.blueprint_library.info", "Info", "Infos");
		text(builder, "gui.spacecraft.blueprint_library.delete", "Delete", "Supprimer");
		text(builder, "gui.spacecraft.blueprint_library.folder", "Folder", "Dossier");
		text(builder, "gui.spacecraft.blueprint_library.refresh", "Refresh", "Actualiser");
		text(builder, "gui.spacecraft.blueprint_library.reading", "Reading the folder…", "Lecture du dossier…");
		text(builder, "gui.spacecraft.blueprint_library.no_match", "No blueprint matches", "Aucun plan ne correspond");
		text(builder, "gui.spacecraft.blueprint_library.empty", "No blueprint: capture a ship with a blank blueprint",
			"Aucun plan : capturez un vaisseau avec un plan vierge");
		text(builder, "gui.spacecraft.blueprint_library.sending", "Sending…", "Envoi…");
		text(builder, "gui.spacecraft.blueprint_library.no_blank", "Hold a blank blueprint to write it", "Tenez un plan vierge pour l'écrire");
		text(builder, "gui.spacecraft.blueprint_library.summary", "%s blocks · %s · %s", "%s blocs · %s · %s");
		text(builder, "gui.spacecraft.blueprint_library.delete_title", "Delete this blueprint?", "Supprimer ce plan ?");
		text(builder, "gui.spacecraft.blueprint_library.delete_message", "« %s » (file %s) will be deleted from your PC. This cannot be undone.",
			"« %s » (fichier %s) sera supprimé de votre PC. C'est irréversible.");
		text(builder, "gui.spacecraft.blueprint_library.delete_message_copies", "« %s » (file %s and %s copy file(s) of the same blueprint) will be "
			+ "deleted from your PC. This cannot be undone.", "« %s » (fichier %s et %s copie(s) du même plan) sera supprimé de votre PC. "
			+ "C'est irréversible.");

		text(builder, "hud.spacecraft.projection.title", "Projection « %s »", "Projection « %s »");
		text(builder, "hud.spacecraft.projection.remaining", "Blocks remaining: %s", "Blocs restants : %s");
		text(builder, "hud.spacecraft.projection.complete", "Projection complete", "Projection achevée");
		text(builder, "hud.spacecraft.projection.layer", "Layer %s/%s · left: %s", "Couche %s/%s · reste : %s");
		text(builder, "hud.spacecraft.projection.layers", "Layers 1-%s/%s · left: %s", "Couches 1-%s/%s · reste : %s");
		text(builder, "message.spacecraft.projection.layers_all", "Projection: all layers", "Projection : toutes les couches");
		text(builder, "message.spacecraft.projection.layer_single", "Projection: layer %s of %s only", "Projection : couche %s sur %s seule");
		text(builder, "message.spacecraft.projection.layer_up_to", "Projection: layers 1 to %s of %s", "Projection : couches 1 à %s sur %s");
		text(builder, "message.spacecraft.projection.by_crew", "%s (crew)", "%s (équipe)");
		text(builder, "message.spacecraft.projection.layers_refused", "Projection: the layer was not changed", "Projection : la couche n'a pas été changée");
		text(builder, "hud.spacecraft.projection.detail", "weld %s · build %s · wrong %s", "souder %s · poser %s · erreurs %s");
		text(builder, "hud.spacecraft.projection.target", "Projected: %s", "Projeté : %s");
		text(builder, "hud.spacecraft.projection.first_unit", "Frame: 1 × %s (%s)", "Squelette : 1 × %s (%s)");

		text(builder, "property.spacecraft.remaining", "Blocks remaining", "Blocs restants");
		text(builder, "property.spacecraft.conflicts", "Wrong blocks", "Mauvais blocs");
		text(builder, "property.spacecraft.complete", "Projection complete", "Projection achevée");

		message(builder, "blueprint.captured_file", "Blueprint « %s » saved (%s blocks): %s", "Plan « %s » enregistré (%s blocs) : %s");
		message(builder, "blueprint.saved_to", "Saved in the blueprints folder as %s — see %s", "Enregistré dans le dossier blueprints sous %s — voir %s");
		message(builder, "blueprint.no_ship", "Aim at a ship to capture it", "Visez un vaisseau pour le capturer");
		message(builder, "blueprint.unreadable", "This ship cannot be captured", "Ce vaisseau ne peut pas être capturé");
		message(builder, "blueprint.too_large", "Too large: %s blocks (at most %s)", "Trop grand : %s blocs (au plus %s)");
		message(builder, "blueprint.too_spread", "Too spread out: %s sections of 16³ (at most %s)", "Trop étendu : %s sections de 16³ (au plus %s)");
		message(builder, "blueprint.quota_player", "Blueprint quota reached (%s per player)", "Quota de plans atteint (%s par joueur)");
		message(builder, "blueprint.quota_total", "The server blueprint library is full (%s)", "La bibliothèque de plans du serveur est pleine (%s)");
		message(builder, "blueprint.io_error", "The blueprint could not be saved", "Le plan n'a pas pu être enregistré");
		message(builder, "blueprint.info", "Blueprint « %s »: %s blocks — right-click a projector to load it",
			"Plan « %s » : %s blocs — clic droit sur un projecteur pour le charger");
		message(builder, "blueprint.loaded", "Projector: « %s » loaded (%s blocks)", "Projecteur : « %s » chargé (%s blocs)");
		message(builder, "blueprint.load_too_fast", "Too many blueprints loaded: wait a moment", "Trop de plans chargés : patientez un instant");
		message(builder, "blueprint.not_found", "Blueprint not found in the server library", "Plan introuvable dans la bibliothèque du serveur");
		// Bibliothèque côté client (2026-12-05) : capture envoyée sur le PC, plans envoyés depuis le PC, dépôt du monde.
		message(builder, "blueprint.captured_remote", "Blueprint « %s » captured (%s blocks): sent to your PC", "Plan « %s » capturé (%s blocs) : envoyé sur votre PC");
		message(builder, "blueprint.parts.copied_one", "%s moving part copied", "%s partie mobile copiée");
		message(builder, "blueprint.parts.copied", "%s moving parts copied", "%s parties mobiles copiées");
		message(builder, "blueprint.parts.left", "Moving parts left out, with everything they carry: %s",
			"Parties mobiles laissées de côté, avec tout ce qu'elles portent : %s");
		message(builder, "blueprint.parts.left.foreign", "%s belonging to another player", "%s à un autre joueur");
		message(builder, "blueprint.parts.left.unloaded", "%s outside the loaded area", "%s hors de la zone chargée");
		message(builder, "blueprint.parts.left.unreadable", "%s that cannot be read", "%s sans données lisibles");
		message(builder, "blueprint.parts.left.unturnable", "%s with a block that cannot be turned", "%s avec un bloc qui ne peut pas être tourné");
		message(builder, "blueprint.parts.left.too_many", "%s beyond the limit of %s parts", "%s au-delà de la limite de %s parties");
		message(builder, "blueprint.parts.left.too_large", "%s that would exceed the size of a blueprint (%s blocks, %s sections of 16³)",
			"%s de trop pour la taille d'un plan (%s blocs, %s sections de 16³)");
		message(builder, "blueprint.parts.tilted", "Hinge or piston heads attached askew, straightened in the blueprint: %s",
			"Têtes de charnière ou de piston montées de travers, redressées dans le plan : %s");
		message(builder, "blueprint.parts.overlap", "With every joint at rest (angle zero, piston retracted), parts of this blueprint overlap",
			"Articulations au repos (angle nul, piston rentré), des parties de ce plan se chevauchent");
		message(builder, "blueprint.no_client_mod", "Your game cannot receive blueprints: update SpaceCraft",
			"Votre jeu ne peut pas recevoir de plans : mettez SpaceCraft à jour");
		message(builder, "blueprint.uploaded", "Blueprint « %s » sent to the server (%s blocks)", "Plan « %s » envoyé au serveur (%s blocs)");
		message(builder, "blueprint.upload.repaired", "Part of this blueprint could not be read: unknown blocks were replaced by air, and moving parts "
			+ "may be missing", "Une partie de ce plan n'a pas pu être lue : les blocs inconnus sont remplacés par de l'air, et des parties mobiles "
			+ "peuvent manquer");
		message(builder, "blueprint.upload.purged", "Blueprint « %s » removed from the server (your least recently used; at most %s per player): "
			+ "items carrying it no longer load it, it stays on your PC", "Plan « %s » retiré du serveur (le moins récemment utilisé des vôtres ; "
			+ "au plus %s par joueur) : les objets qui le portent ne le chargent plus, il reste sur votre PC");
		message(builder, "blueprint.upload.purged_idle", "Blueprint « %s » removed from the server (its storage is full, and this blueprint has not "
			+ "been used for %s days): items carrying it no longer load it, it stays on your PC", "Plan « %s » retiré du serveur (son dépôt est "
			+ "plein, et ce plan n'a pas servi depuis %s jours) : les objets qui le portent ne le chargent plus, il reste sur votre PC");
		message(builder, "blueprint.upload.no_blank", "Hold a blank blueprint", "Tenez un plan vierge");
		message(builder, "blueprint.upload.no_projector", "The projector screen is closed", "L'écran du projecteur est fermé");
		message(builder, "blueprint.upload.denied", "You may not configure this projector", "Vous ne pouvez pas régler ce projecteur");
		message(builder, "blueprint.upload.not_functional", "This projector is not finished", "Ce projecteur n'est pas achevé");
		message(builder, "blueprint.upload.rate_limited", "Too many blueprints sent: wait a second", "Trop de plans envoyés : attendez une seconde");
		message(builder, "blueprint.upload.busy", "A blueprint is already being sent", "Un plan est déjà en cours d'envoi");
		message(builder, "blueprint.upload.server_busy", "The server is busy: try again in a moment", "Le serveur est occupé : réessayez dans un instant");
		message(builder, "blueprint.upload.too_big", "Blueprint file too big (at most %s KiB)", "Fichier de plan trop gros (au plus %s Kio)");
		message(builder, "blueprint.upload.too_many_blocks", "Too many blocks (at most %s)", "Trop de blocs (au plus %s)");
		message(builder, "blueprint.upload.too_spread", "Too spread out (at most %s sections of 16³)", "Trop étendu (au plus %s sections de 16³)");
		message(builder, "blueprint.upload.corrupt", "This file is not a readable blueprint", "Ce fichier n'est pas un plan lisible");
		message(builder, "blueprint.upload.unknown_version", "Blueprint from a newer version of SpaceCraft", "Plan d'une version plus récente de SpaceCraft");
		message(builder, "blueprint.upload.bad_geometry", "Impossible blueprint shape (not a captured ship)",
			"Forme de plan impossible (pas un vaisseau capturé)");
		message(builder, "blueprint.upload.world_full", "The server blueprint storage is full (%s blueprints)",
			"Le dépôt de plans du serveur est plein (%s plans)");
		message(builder, "blueprint.upload.io_error", "The server could not store the blueprint", "Le serveur n'a pas pu ranger le plan");
		message(builder, "blueprint.received.saved", "Blueprint « %s » saved on your PC: %s", "Plan « %s » enregistré sur votre PC : %s");
		message(builder, "blueprint.received.already", "Blueprint « %s » is already on your PC: %s", "Le plan « %s » est déjà sur votre PC : %s");
		message(builder, "blueprint.received.open", "[Open folder]", "[Ouvrir le dossier]");
		message(builder, "blueprint.received.too_many", "Blueprint from the server refused: at most %s in a row, then one per second, and %s per "
			+ "connection", "Plan du serveur refusé : au plus %s d'affilée, puis un par seconde, et %s par connexion");
		message(builder, "blueprint.received.folder_full", "Blueprint from the server refused: your blueprints folder exceeds %s MiB",
			"Plan du serveur refusé : votre dossier blueprints dépasse %s Mio");
		message(builder, "blueprint.received.too_many_files", "Blueprint from the server refused: your blueprints folder holds %s blueprints",
			"Plan du serveur refusé : votre dossier blueprints compte %s plans");
		message(builder, "blueprint.received.unreadable", "Blueprint from the server refused: %s", "Plan du serveur refusé : %s");
		message(builder, "blueprint.received.io_error", "The blueprint could not be saved on your PC", "Le plan n'a pas pu être enregistré sur votre PC");
		message(builder, "blueprint.send.no_server_mod", "This server cannot receive blueprints", "Ce serveur ne peut pas recevoir de plans");
		message(builder, "blueprint.send.unreadable", "Blueprint not sent: %s", "Plan non envoyé : %s");
		message(builder, "blueprint.send.repaired", "Your game could not read part of the blueprint sent: unknown blocks were replaced by air, and moving "
			+ "parts may be missing", "Votre jeu n'a pas pu lire une partie du plan envoyé : les blocs inconnus sont remplacés par de l'air, et des "
			+ "parties mobiles peuvent manquer");
		message(builder, "blueprint.not_found_remote", "Blueprint « %s » is no longer on the server: send it again from your PC (blank blueprint, "
			+ "right-click in the air)", "Le plan « %s » n'est plus sur le serveur : renvoyez-le depuis votre PC (plan vierge, clic droit dans le vide)");
		message(builder, "blueprint.protected_creative", "A protected auction house copy cannot be projected in creative mode",
			"Une copie protégée de l'hôtel des ventes ne se projette pas en mode créatif");
		message(builder, "blueprint.projection_creative_denied",
			"Creative mode: you may not build this blueprint (another player's blueprint or a protected auction house copy)",
			"Mode créatif : vous ne pouvez pas bâtir ce plan (plan d'un autre joueur ou copie protégée de l'hôtel des ventes)");

		// Bibliothèque globale des plans (2026-10-29) : /blueprint list|load|info|delete|folder|give.
		text(builder, "command.spacecraft.blueprint.list.header", "%s blueprint(s) — page %s/%s", "%s plan(s) — page %s/%s");
		text(builder, "command.spacecraft.blueprint.list.empty", "No blueprint yet: right-click a ship with a blank blueprint to capture it",
			"Aucun plan : clic droit sur un vaisseau avec un plan vierge pour le capturer");
		text(builder, "command.spacecraft.blueprint.list.empty_remote", "No blueprint for you in the server library: your captures go to your PC "
			+ "(/blueprint list)", "Aucun plan pour vous dans la bibliothèque du serveur : vos captures vont sur votre PC (/blueprint list)");
		text(builder, "command.spacecraft.blueprint.list.line", "%s — %s blocks — %s — %s [%s]", "%s — %s blocs — %s — %s [%s]");
		text(builder, "command.spacecraft.blueprint.list.previous", "[« Previous]", "[« Précédente]");
		text(builder, "command.spacecraft.blueprint.list.next", "[Next »]", "[Suivante »]");
		text(builder, "command.spacecraft.blueprint.list.no_page", "No page %s (%s page(s))", "Pas de page %s (%s page(s))");
		text(builder, "command.spacecraft.blueprint.list.hint", "Click a line to suggest %s (hold a blank blueprint)",
			"Cliquez une ligne pour proposer %s (plan vierge en main)");
		text(builder, "command.spacecraft.blueprint.list.ignored", "%s file(s) of the folder ignored (unreadable or too large): hover for details",
			"%s fichier(s) du dossier ignoré(s) (illisibles ou trop gros) : survolez pour le détail");
		text(builder, "command.spacecraft.blueprint.list.ignored_line", "%s: %s", "%s : %s");
		text(builder, "command.spacecraft.blueprint.list.stale", "The blueprint folder could not be read again: list as last known",
			"Le dossier des plans n'a pas pu être relu : liste telle que connue");
		text(builder, "command.spacecraft.blueprint.author.you", "you", "vous");
		text(builder, "command.spacecraft.blueprint.author.shared", "%s (shared)", "%s (partagé)");
		text(builder, "command.spacecraft.blueprint.author.shared_anonymous", "shared", "partagé");
		text(builder, "command.spacecraft.blueprint.author.unknown", "unknown author", "auteur inconnu");
		text(builder, "command.spacecraft.blueprint.details", "%s\nFile: %s\nBlocks: %s\nAuthor: %s\nCaptured: %s UTC\nIdentifier: %s",
			"%s\nFichier : %s\nBlocs : %s\nAuteur : %s\nCapturé le : %s UTC\nIdentifiant : %s");
		text(builder, "command.spacecraft.blueprint.details_local", "%s\nFile: %s\nBlocks: %s\nAuthor: %s\nCaptured: %s\nIdentifier: %s",
			"%s\nFichier : %s\nBlocs : %s\nAuteur : %s\nCapturé le : %s\nIdentifiant : %s");
		text(builder, "command.spacecraft.blueprint.details.click", "Click: suggest %s", "Clic : proposer %s");
		text(builder, "command.spacecraft.blueprint.suggestion", "« %s », %s blocks", "« %s », %s blocs");
		text(builder, "command.spacecraft.blueprint.not_found", "No blueprint « %s »", "Aucun plan « %s »");
		text(builder, "command.spacecraft.blueprint.ambiguous", "« %s » matches %s blueprints (%s): use the file name or the identifier",
			"« %s » désigne %s plans (%s) : utilisez le nom de fichier ou l'identifiant");
		text(builder, "command.spacecraft.blueprint.player_only", "Only a player can do that", "Seul un joueur peut faire cela");
		text(builder, "command.spacecraft.blueprint.load.no_blank", "Hold a blank blueprint in your main hand", "Tenez un plan vierge en main principale");
		text(builder, "command.spacecraft.blueprint.load.sending", "Sending blueprint « %s »…", "Envoi du plan « %s »…");
		text(builder, "command.spacecraft.blueprint.load.done", "Blueprint « %s » written (%s blocks, file %s)", "Plan « %s » écrit (%s blocs, fichier %s)");
		text(builder, "command.spacecraft.blueprint.load.missing", "The file of blueprint « %s » is gone", "Le fichier du plan « %s » a disparu");
		text(builder, "command.spacecraft.blueprint.load.unreadable", "The file %s cannot be read: %s", "Le fichier %s est illisible : %s");
		text(builder, "command.spacecraft.blueprint.problem.too_big", "file too big", "fichier trop gros");
		text(builder, "command.spacecraft.blueprint.problem.too_many_blocks", "too many blocks", "trop de blocs");
		text(builder, "command.spacecraft.blueprint.problem.too_spread", "too spread out", "trop étendu");
		text(builder, "command.spacecraft.blueprint.problem.corrupt", "corrupted, or not a blueprint", "corrompu, ou pas un plan");
		text(builder, "command.spacecraft.blueprint.problem.duplicate_id", "same identifier as another file", "même identifiant qu'un autre fichier");
		text(builder, "command.spacecraft.blueprint.problem.unsafe_name", "file name refused", "nom de fichier refusé");
		text(builder, "command.spacecraft.blueprint.problem.io", "read error", "erreur de lecture");
		text(builder, "command.spacecraft.blueprint.problem.missing", "file gone", "fichier disparu");
		text(builder, "command.spacecraft.blueprint.problem.not_regular", "link or not a regular file", "lien, ou pas un fichier ordinaire");
		text(builder, "command.spacecraft.blueprint.problem.name_collision", "same name as another file (case or accents aside)",
			"même nom qu'un autre fichier (à la casse ou aux accents près)");
		text(builder, "command.spacecraft.blueprint.problem.unknown_version", "newer blueprint format (update the mod)",
			"format de plan plus récent (mettez le mod à jour)");
		text(builder, "command.spacecraft.blueprint.problem.bad_geometry", "impossible shape (not a captured ship)",
			"forme impossible (pas un vaisseau capturé)");
		text(builder, "command.spacecraft.blueprint.delete.confirm", "Delete blueprint « %s » (file %s)? This cannot be undone. %s",
			"Supprimer le plan « %s » (fichier %s) ? C'est irréversible. %s");
		text(builder, "command.spacecraft.blueprint.delete.confirm_copies", "Delete blueprint « %s » (file %s and %s copy file(s) of the same blueprint)? "
			+ "This cannot be undone. %s", "Supprimer le plan « %s » (fichier %s et %s copie(s) du même plan) ? C'est irréversible. %s");
		text(builder, "command.spacecraft.blueprint.delete.button", "[Confirm deletion]", "[Confirmer la suppression]");
		text(builder, "command.spacecraft.blueprint.delete.button_hover", "Delete the file for good", "Supprimer définitivement le fichier");
		text(builder, "command.spacecraft.blueprint.delete.shared_denied", "Only an operator can delete a shared blueprint",
			"Seul un opérateur peut supprimer un plan partagé");
		text(builder, "command.spacecraft.blueprint.delete.remote_denied", "The server library is read-only for you: only an operator deletes "
			+ "there. Your blueprints are on your PC (/blueprint list)", "La bibliothèque du serveur est en lecture seule pour vous : seul un "
			+ "opérateur y supprime. Vos plans sont sur votre PC (/blueprint list)");
		text(builder, "command.spacecraft.blueprint.delete.failed", "The file %s could not be deleted (see the log)",
			"Le fichier %s n'a pas pu être supprimé (voir le journal)");
		text(builder, "command.spacecraft.blueprint.deleted", "Blueprint « %s » deleted (file %s)", "Plan « %s » supprimé (fichier %s)");
		text(builder, "command.spacecraft.blueprint.given", "Blueprint « %s » given", "Plan « %s » donné");
		text(builder, "command.spacecraft.blueprint.folder.path", "Blueprint folder: %s", "Dossier des plans : %s");
		text(builder, "command.spacecraft.blueprint.folder.copy", "Click to copy", "Cliquer pour copier");
		text(builder, "command.spacecraft.blueprint.folder.open", "[Open]", "[Ouvrir]");
		text(builder, "command.spacecraft.blueprint.folder.open_hover", "Open the folder in the file explorer", "Ouvrir le dossier dans l'explorateur de fichiers");
		text(builder, "command.spacecraft.blueprint.folder.server", "Your blueprints are in the blueprints folder of your game (/blueprint folder); "
			+ "the server keeps its own library, listed by /spacecraft blueprint list", "Vos plans sont dans le dossier blueprints de votre jeu "
			+ "(/blueprint folder) ; le serveur garde sa propre bibliothèque, listée par /spacecraft blueprint list");
		text(builder, "command.spacecraft.blueprint.download.sent", "Blueprint « %s » sent to your PC", "Plan « %s » envoyé sur votre PC");
		// Dépôt des plans reçus des joueurs distants (revue S3) : /spacecraft blueprint uploads list|purge|rescan (opérateurs).
		text(builder, "command.spacecraft.blueprint.uploads.empty", "No blueprint received from players", "Aucun plan reçu des joueurs");
		text(builder, "command.spacecraft.blueprint.uploads.header", "Blueprints received from players: %s (%s KiB), from %s player(s)",
			"Plans reçus des joueurs : %s (%s Kio), de %s joueur(s)");
		text(builder, "command.spacecraft.blueprint.uploads.owner_line", "%s — %s blueprint(s), %s KiB", "%s — %s plan(s), %s Kio");
		text(builder, "command.spacecraft.blueprint.uploads.owner_hover", "Click: list this player's blueprints", "Clic : lister les plans de ce joueur");
		text(builder, "command.spacecraft.blueprint.uploads.player_header", "Blueprints of %s on the server: %s (%s KiB), most recently used first",
			"Plans de %s sur le serveur : %s (%s Kio), du plus récemment utilisé au moins");
		text(builder, "command.spacecraft.blueprint.uploads.line", "%s — %s KiB — used %s UTC — %s", "%s — %s Kio — utilisé le %s UTC — %s");
		text(builder, "command.spacecraft.blueprint.uploads.player_empty", "No blueprint of %s on the server", "Aucun plan de %s sur le serveur");
		text(builder, "command.spacecraft.blueprint.uploads.unknown_player", "Unknown player « %s »: name of a connected player, of a player "
			+ "with blueprints on the server, or UUID", "Joueur « %s » inconnu : nom d'un joueur connecté, d'un joueur qui a des plans sur le "
			+ "serveur, ou UUID");
		text(builder, "command.spacecraft.blueprint.uploads.purge.confirm", "Remove the %s blueprint(s) of %s from the server (%s KiB)? Items "
			+ "carrying them will no longer load them; projectors keep their copy. This cannot be undone. %s", "Retirer du serveur les %s plan(s) "
			+ "de %s (%s Kio) ? Les objets qui les portent ne les chargeront plus ; les projecteurs gardent leur copie. C'est irréversible. %s");
		text(builder, "command.spacecraft.blueprint.uploads.purge.button", "[Confirm removal]", "[Confirmer le retrait]");
		text(builder, "command.spacecraft.blueprint.uploads.purge.button_hover", "Delete the files for good", "Supprimer définitivement les fichiers");
		text(builder, "command.spacecraft.blueprint.uploads.purged", "%s blueprint(s) of %s removed from the server", "%s plan(s) de %s retiré(s) du serveur");
		text(builder, "command.spacecraft.blueprint.uploads.rescanned", "Blueprints received from players read again from disk: %s (%s KiB)",
			"Plans reçus des joueurs relus sur le disque : %s (%s Kio)");
		// Copies protégées des plans mis en vente à l'hôtel des ventes (P9_DESIGN §9.9) : /spacecraft blueprint protected
		// list|prune|rescan (opérateurs).
		text(builder, "command.spacecraft.blueprint.protected.empty", "No protected blueprint copy (blueprints put on sale)",
			"Aucune copie protégée (plans mis en vente)");
		text(builder, "command.spacecraft.blueprint.protected.header", "Protected blueprint copies: %s (%s KiB), from %s creator(s)",
			"Copies protégées des plans : %s (%s Kio), de %s créateur(s)");
		text(builder, "command.spacecraft.blueprint.protected.limits", "Limits: %s copies and %s KiB per creator, %s copies and %s KiB in all",
			"Plafonds : %s copies et %s Kio par créateur, %s copies et %s Kio en tout");
		text(builder, "command.spacecraft.blueprint.protected.full", "Limit reached: new blueprint sales are refused (see protected prune)",
			"Plafond atteint : les nouvelles ventes de plans sont refusées (voir protected prune)");
		text(builder, "command.spacecraft.blueprint.protected.owner_line", "%s — %s copy(ies), %s KiB", "%s — %s copie(s), %s Kio");
		text(builder, "command.spacecraft.blueprint.protected.owner_hover", "Click: list the copies this player created",
			"Clic : lister les copies créées par ce joueur");
		text(builder, "command.spacecraft.blueprint.protected.player_header", "Protected copies created by %s: %s (%s KiB), most recently used first",
			"Copies protégées créées par %s : %s (%s Kio), de la plus récemment utilisée à la moins");
		text(builder, "command.spacecraft.blueprint.protected.line", "%s — %s KiB — used %s UTC — %s", "%s — %s Kio — utilisée le %s UTC — %s");
		text(builder, "command.spacecraft.blueprint.protected.player_empty", "No protected copy created by %s", "Aucune copie protégée créée par %s");
		text(builder, "command.spacecraft.blueprint.protected.unknown_player", "Unknown player « %s »: name of a connected player, of a creator "
			+ "of protected copies, or UUID", "Joueur « %s » inconnu : nom d'un joueur connecté, d'un créateur de copies protégées, ou UUID");
		text(builder, "command.spacecraft.blueprint.protected.prune.none", "No protected copy unused for %s days (pinned copies are kept)",
			"Aucune copie protégée inutilisée depuis %s jours (les copies épinglées sont gardées)");
		text(builder, "command.spacecraft.blueprint.protected.prune.preview", "%s protected copy(ies) unused for %s days and pinned by no mod "
			+ "(%s KiB). Nothing is deleted yet; items carrying them will no longer load them:", "%s copie(s) protégée(s) inutilisée(s) depuis "
			+ "%s jours et épinglée(s) par aucun mod (%s Kio). Rien n'est encore supprimé ; les objets qui les portent ne les chargeront plus :");
		text(builder, "command.spacecraft.blueprint.protected.prune.line", "%s — %s KiB — used %s UTC — by %s — %s",
			"%s — %s Kio — utilisée le %s UTC — de %s — %s");
		text(builder, "command.spacecraft.blueprint.protected.prune.button", "[Confirm deletion]", "[Confirmer la suppression]");
		text(builder, "command.spacecraft.blueprint.protected.prune.button_hover", "Delete these files for good", "Supprimer définitivement ces fichiers");
		text(builder, "command.spacecraft.blueprint.protected.prune.pinned_error", "The pinned list of mod %s cannot be read: nothing was deleted",
			"La liste d'épinglage du mod %s est illisible : rien n'a été supprimé");
		text(builder, "command.spacecraft.blueprint.protected.pruned", "%s protected copy(ies) unused for %s days deleted (%s KiB)",
			"%s copie(s) protégée(s) inutilisée(s) depuis %s jours supprimée(s) (%s Kio)");
		text(builder, "command.spacecraft.blueprint.protected.rescanned", "Protected copies read again from disk: %s (%s KiB)",
			"Copies protégées relues sur le disque : %s (%s Kio)");
		// Aperçu 3D des plans (P9_DESIGN §9.9) : commande d'essai des opérateurs, panneau à droite des écrans de conteneur.
		text(builder, "command.spacecraft.blueprint.preview.no_plan", "Hold a written blueprint in your main hand",
			"Tenez un plan écrit en main principale");
		text(builder, "command.spacecraft.blueprint.preview.title", "Blueprint preview", "Aperçu du plan");
		text(builder, "command.spacecraft.blueprint.preview.result", "Preview: %s", "Aperçu : %s");
		// Impression d'un plan en créatif (P9_DESIGN §9.10) : /spacecraft blueprint print.
		text(builder, "command.spacecraft.blueprint.print.player_only", "Only a player typing the command can print a blueprint",
			"Seul un joueur qui tape la commande peut imprimer un plan");
		text(builder, "command.spacecraft.blueprint.print.creative_only", "Printing a blueprint requires creative mode",
			"Imprimer un plan demande le mode créatif");
		text(builder, "command.spacecraft.blueprint.print.no_plan", "Hold a written blueprint in your main hand, or name a blueprint",
			"Tenez un plan écrit en main principale, ou nommez un plan");
		text(builder, "command.spacecraft.blueprint.print.protected", "A protected auction house copy cannot be printed",
			"Une copie protégée de l'hôtel des ventes ne s'imprime pas");
		text(builder, "command.spacecraft.blueprint.print.unusable",
			"Blueprint too large for the server settings: %s blocks, %s sections (at most %s blocks, %s sections)",
			"Plan trop grand pour les réglages du serveur : %s blocs, %s sections (au plus %s blocs, %s sections)");
		text(builder, "command.spacecraft.blueprint.print.too_large", "Ship too large: %s blocks (ships have at most %s)",
			"Vaisseau trop grand : %s blocs (un vaisseau en a au plus %s)");
		text(builder, "command.spacecraft.blueprint.print.too_spread", "Blueprint too spread out: its box holds %s cells (at most %s)",
			"Plan trop étendu : sa boîte compte %s cases (au plus %s)");
		text(builder, "command.spacecraft.blueprint.print.too_far",
			"Too far: the ship must appear in your dimension, its nearest edge within %s blocks of you and none of it more than %s blocks away",
			"Trop loin : le vaisseau doit apparaître dans votre dimension, son bord le plus proche à %s blocs au plus de vous et aucune de ses "
				+ "parties à plus de %s blocs");
		text(builder, "command.spacecraft.blueprint.print.unrotatable", "%s at %s cannot be printed with this rotation",
			"%s en %s ne s'imprime pas avec cette rotation");
		text(builder, "command.spacecraft.blueprint.print.not_embeddable", "%s at %s cannot be part of a ship",
			"%s en %s ne peut pas faire partie d'un vaisseau");
		text(builder, "command.spacecraft.blueprint.print.broken", "Damaged blueprint: %s at %s is not whole",
			"Plan abîmé : %s en %s n'est pas entier");
		text(builder, "command.spacecraft.blueprint.print.not_connected",
			"Blueprint in several pieces (%s blocks apart from the rest): a printed blueprint must be in one piece",
			"Plan en plusieurs morceaux (%s blocs à l'écart du reste) : un plan imprimé doit être d'un seul tenant");
		text(builder, "command.spacecraft.blueprint.print.outside_world", "The ship would stick out of the world (height or border)",
			"Le vaisseau sortirait du monde (hauteur ou bordure)");
		text(builder, "command.spacecraft.blueprint.print.near_earth", "Too close to the Earth: keep at least %s blocks away",
			"Trop près de la Terre : restez à %s blocs au moins");
		text(builder, "command.spacecraft.blueprint.print.not_loaded", "This place is not loaded yet", "Cet endroit n'est pas encore chargé");
		text(builder, "command.spacecraft.blueprint.print.blocked_ship", "Another ship is in the way", "Un autre vaisseau est sur place");
		text(builder, "command.spacecraft.blueprint.print.occupied", "This place is taken (nothing is ever overwritten)",
			"Place occupée (rien n'est jamais écrasé)");
		text(builder, "command.spacecraft.blueprint.print.self_in_box", "You are in the printing area: step aside or print further away",
			"Vous êtes dans la zone d'impression : écartez-vous ou imprimez plus loin");
		text(builder, "command.spacecraft.blueprint.print.blocked_entity_named", "%s is in the way", "%s est sur place");
		text(builder, "command.spacecraft.blueprint.print.blocked_block", "A block is in the way at %s (nothing is ever overwritten)",
			"Un bloc est sur place en %s (rien n'est jamais écrasé)");
		text(builder, "command.spacecraft.blueprint.print.protected_area", "Protected area at %s", "Zone protégée en %s");
		text(builder, "command.spacecraft.blueprint.print.protected_area_far", "A protected area is in the way", "Une zone protégée gêne");
		text(builder, "command.spacecraft.blueprint.print.cooldown", "Wait %s s before printing again",
			"Attendez %s s avant d'imprimer de nouveau");
		text(builder, "command.spacecraft.blueprint.print.one_per_tick", "One print per tick at most: try again",
			"Une impression par tick au plus : réessayez");
		text(builder, "command.spacecraft.blueprint.print.failed", "The ship could not be created", "Le vaisseau n'a pas pu être créé");
		text(builder, "command.spacecraft.blueprint.print.done", "Blueprint « %s » printed: %s blocks (ship %s)",
			"Plan « %s » imprimé : %s blocs (vaisseau %s)");
		text(builder, "command.spacecraft.blueprint.print.done_part", "Blueprint « %s » printed: %s blocks with one moving part (ship %s)",
			"Plan « %s » imprimé : %s blocs avec une partie mobile (vaisseau %s)");
		text(builder, "command.spacecraft.blueprint.print.done_parts", "Blueprint « %s » printed: %s blocks with %s moving parts (ship %s)",
			"Plan « %s » imprimé : %s blocs avec %s parties mobiles (vaisseau %s)");
		text(builder, "command.spacecraft.blueprint.print.too_large_part", "Moving part too large: %s blocks (at most %s per ship)",
			"Partie mobile trop grande : %s blocs (%s au plus par vaisseau)");
		text(builder, "command.spacecraft.blueprint.print.too_many_joints", "Too many moving parts: %s (a ship has at most %s joints)",
			"Trop de parties mobiles : %s (un vaisseau a au plus %s articulations)");
		text(builder, "command.spacecraft.blueprint.print.too_spread_parts",
			"Blueprint too spread out: its box and those of its moving parts hold %s cells (at most %s)",
			"Plan trop étendu : sa boîte et celles de ses parties mobiles comptent %s cases (au plus %s)");
		text(builder, "command.spacecraft.blueprint.print.not_connected_part",
			"A moving part of the blueprint is in several pieces (%s blocks apart from the rest): it must be in one piece",
			"Une partie mobile du plan est en plusieurs morceaux (%s blocs à l'écart du reste) : elle doit être d'un seul tenant");
		text(builder, "command.spacecraft.blueprint.print.overlapping_parts",
			"Cannot print: with its joints at rest, a moving part of the blueprint goes into another part or into the ship",
			"Impression impossible : articulations au repos, une partie mobile du plan entre dans une autre ou dans le vaisseau");
		text(builder, "command.spacecraft.blueprint.print.part_failed", "A moving part could not be created: nothing was printed",
			"Une partie mobile n'a pas pu être créée : rien n'a été imprimé");
		text(builder, "command.spacecraft.blueprint.print.heads_missing", "%s joint head(s) could not be created (cell taken or joint limit)",
			"%s tête(s) d'articulation non créée(s) (case prise ou limite d'articulations)");
		text(builder, "gui.spacecraft.linked_containers.title", "Linked containers", "Conteneurs reliés");
		text(builder, "gui.spacecraft.linked_containers.slots", "%s of %s slots used", "%s cases occupées sur %s");
		text(builder, "gui.spacecraft.linked_containers.mostly", "Mostly: %s", "Surtout : %s");
		text(builder, "gui.spacecraft.linked_containers.position", "Position: %s, %s, %s", "Position : %s, %s, %s");
		text(builder, "gui.spacecraft.linked_containers.position_aboard", "Position on board: %s, %s, %s", "Position à bord : %s, %s, %s");
		text(builder, "gui.spacecraft.linked_containers.more_one", "and 1 more", "et 1 autre");
		text(builder, "gui.spacecraft.linked_containers.more", "and %s more", "et %s autres");
		text(builder, "message.spacecraft.linked_containers.gone", "This container is no longer linked", "Ce conteneur n'est plus relié");
		text(builder, "gui.spacecraft.blueprint_preview.blocks", "%s blocks", "%s blocs");
		text(builder, "gui.spacecraft.blueprint_preview.dimensions", "%s × %s × %s", "%s × %s × %s");
		text(builder, "gui.spacecraft.blueprint_preview.hint", "Drag: rotate · Wheel: zoom", "Glisser : tourner · Molette : zoom");
		text(builder, "gui.spacecraft.blueprint_preview.hint_short", "Drag · Wheel", "Glisser · Molette");
		text(builder, "gui.spacecraft.blueprint_preview.loading", "Loading…", "Chargement…");
		text(builder, "gui.spacecraft.blueprint_preview.building", "Preparing…", "Préparation…");
		text(builder, "gui.spacecraft.blueprint_preview.not_found", "Blueprint not found on the server", "Plan introuvable sur le serveur");
		text(builder, "gui.spacecraft.blueprint_preview.unusable", "Preview unavailable (blueprint too large)",
			"Aperçu indisponible (plan trop grand)");
		text(builder, "gui.spacecraft.blueprint_preview.busy", "Preview unavailable, try again in a moment",
			"Aperçu indisponible, réessayez dans un instant");
		text(builder, "gui.spacecraft.blueprint_preview.too_detailed", "Too detailed to preview", "Trop détaillé pour l'aperçu");
		// Composition du plan (P9_DESIGN §9.9, composition) : bande des rôles, bouton bascule, grille des blocs.
		text(builder, "gui.spacecraft.blueprint_preview.blocks_one", "1 block", "1 bloc");
		text(builder, "gui.spacecraft.blueprint_preview.moving_parts", "including %s moving parts", "dont %s parties mobiles");
		text(builder, "gui.spacecraft.blueprint_preview.moving_parts_one", "including 1 moving part", "dont 1 partie mobile");
		text(builder, "gui.spacecraft.blueprint_preview.components", "Components to weld it all", "Composants pour tout souder");
		text(builder, "gui.spacecraft.blueprint_preview.component_count", "%s × %s", "%s × %s");
		text(builder, "gui.spacecraft.blueprint_preview.composition", "Composition", "Composition");
		text(builder, "gui.spacecraft.blueprint_preview.composition_hint", "Blocks of the blueprint, by role", "Blocs du plan, par rôle");
		text(builder, "gui.spacecraft.blueprint_preview.view_3d", "3D view", "Vue 3D");
		text(builder, "gui.spacecraft.blueprint_preview.view_3d_hint", "Back to the model", "Revenir à la maquette");
		text(builder, "gui.spacecraft.blueprint_preview.hint_grid", "Wheel: scroll", "Molette : défiler");
		text(builder, "gui.spacecraft.blueprint_preview.role_count", "%s: %s blocks", "%s : %s blocs");
		text(builder, "gui.spacecraft.blueprint_preview.role_count_one", "%s: 1 block", "%s : 1 bloc");
		text(builder, "gui.spacecraft.blueprint_preview.role.weapons", "Weapons", "Armes");
		text(builder, "gui.spacecraft.blueprint_preview.role.propulsion", "Propulsion", "Propulsion");
		text(builder, "gui.spacecraft.blueprint_preview.role.power", "Power", "Énergie");
		text(builder, "gui.spacecraft.blueprint_preview.role.control", "Control", "Pilotage");
		text(builder, "gui.spacecraft.blueprint_preview.role.tools", "Ship tools", "Outils");
		text(builder, "gui.spacecraft.blueprint_preview.role.cargo", "Cargo and conveyors", "Soute et convoyeurs");
		text(builder, "gui.spacecraft.blueprint_preview.role.docking", "Docking", "Arrimage");
		text(builder, "gui.spacecraft.blueprint_preview.role.armor", "Armor", "Blindage");
		text(builder, "gui.spacecraft.blueprint_preview.role.life_support", "Life support", "Survie");
		text(builder, "gui.spacecraft.blueprint_preview.role.mechanical", "Mechanical", "Mécanique");
		text(builder, "gui.spacecraft.blueprint_preview.role.logic", "Logic", "Logique");
		text(builder, "gui.spacecraft.blueprint_preview.role.industry", "Industry", "Industrie");
		text(builder, "gui.spacecraft.blueprint_preview.role.doors", "Doors", "Portes");
		text(builder, "gui.spacecraft.blueprint_preview.role.communication", "Communication", "Communication");
		text(builder, "gui.spacecraft.blueprint_preview.role.other", "Other", "Autres");
		text(builder, "command.spacecraft.blueprint.download.host", "This server already writes in your blueprints folder",
			"Ce serveur écrit déjà dans votre dossier blueprints");
		text(builder, "command.spacecraft.blueprint.folder.opening", "Opening the blueprint folder…", "Ouverture du dossier des plans…");
		text(builder, "command.spacecraft.blueprint.folder.open_denied", "Only the host of a singleplayer world can open the folder",
			"Seul l'hôte d'une partie solo peut ouvrir le dossier");
	}

	/** Sous-grilles mécaniques (P9, lot 1) : blocs, catégorie de palette, écran, messages, actions et propriétés. */
	private void jointTexts(TranslationBuilder builder) {
		block(builder, ModBlocks.ROTOR, "Rotor", "Rotor");
		block(builder, ModBlocks.HINGE, "Hinge", "Charnière");
		block(builder, ModBlocks.PISTON, "Piston", "Piston");
		block(builder, ModBlocks.ROTOR_HEAD, "Rotor Head", "Tête de rotor");
		block(builder, ModBlocks.HINGE_HEAD, "Hinge Head", "Tête de charnière");
		block(builder, ModBlocks.PISTON_HEAD, "Piston Head", "Tête de piston");
		block(builder, ModBlocks.PISTON_TUBE_PART, "Piston Tube", "Tube de piston");
		text(builder, "gui.spacecraft.palette.category.mechanical", "Mechanical", "Mécanique");
		text(builder, "gui.spacecraft.config.page", "Page %s/%s", "Page %s/%s");
		text(builder, "gui.spacecraft.joint.status", "State", "État");
		text(builder, "gui.spacecraft.joint.status.idle", "Idle", "Au repos");
		text(builder, "gui.spacecraft.joint.status.moving", "Moving", "En mouvement");
		text(builder, "gui.spacecraft.joint.status.locked", "Locked", "Verrouillée");
		text(builder, "gui.spacecraft.joint.status.at_limit", "At limit", "En butée");
		text(builder, "gui.spacecraft.joint.status.blocked", "Blocked", "Bloquée");
		text(builder, "gui.spacecraft.joint.status.overloaded", "Overloaded", "Surchargée");
		text(builder, "gui.spacecraft.joint.status.conflict", "Conflict (loop)", "En conflit (boucle)");
		text(builder, "gui.spacecraft.joint.status.unpowered", "No power", "Sans énergie");
		text(builder, "gui.spacecraft.joint.status.off", "Switched off", "À l'arrêt");
		text(builder, "gui.spacecraft.joint.status.not_functional", "Damaged", "Endommagée");
		text(builder, "gui.spacecraft.joint.status.no_head", "No head", "Sans tête");
		text(builder, "gui.spacecraft.joint.status.head_missing", "Head: component missing", "Tête : composant manquant");
		text(builder, "gui.spacecraft.joint.status.head_obstructed", "Head: space taken", "Tête : place occupée");
		text(builder, "gui.spacecraft.joint.status.held", "Held (partner not loaded)", "Retenue (partenaire absent)");
		text(builder, "gui.spacecraft.joint.status.limit", "Head refused: too many joints in the group", "Tête refusée : trop d'articulations dans le groupe");
		text(builder, "gui.spacecraft.joint.status.head_looped", "Head refused: already linked to this construction",
			"Tête refusée : déjà reliée à cette construction");
		text(builder, "gui.spacecraft.joint.status.ship_limit", "Head refused: owner's ship and base limit reached",
			"Tête refusée : limite de vaisseaux et de bases du propriétaire atteinte");
		text(builder, "gui.spacecraft.joint.value", "Angle (°)", "Angle (°)");
		text(builder, "gui.spacecraft.joint.value_piston", "Extension (m)", "Extension (m)");
		text(builder, "gui.spacecraft.joint.mode", "Mode", "Mode");
		text(builder, "gui.spacecraft.joint.mode.velocity", "Velocity", "Vitesse");
		text(builder, "gui.spacecraft.joint.mode.target", "Target", "Cible");
		text(builder, "gui.spacecraft.joint.velocity", "Velocity (rpm)", "Vitesse (tr/min)");
		text(builder, "gui.spacecraft.joint.velocity_piston", "Velocity (m/s)", "Vitesse (m/s)");
		text(builder, "gui.spacecraft.joint.target", "Target (°)", "Cible (°)");
		text(builder, "gui.spacecraft.joint.target_piston", "Target (m)", "Cible (m)");
		text(builder, "gui.spacecraft.joint.lower", "Lower limit (°, ±361 = none)", "Limite basse (°, ±361 = aucune)");
		text(builder, "gui.spacecraft.joint.lower_piston", "Min extension (m)", "Extension min. (m)");
		text(builder, "gui.spacecraft.joint.upper", "Upper limit (°, ±361 = none)", "Limite haute (°, ±361 = aucune)");
		text(builder, "gui.spacecraft.joint.upper_piston", "Max extension (m)", "Extension max. (m)");
		text(builder, "gui.spacecraft.joint.effort", "Torque / force (%)", "Couple / force (%)");
		text(builder, "gui.spacecraft.joint.locked", "Locked", "Verrouillée");
		text(builder, "gui.spacecraft.joint.auto_head", "Automatic head", "Tête automatique");
		text(builder, "gui.spacecraft.joint.attached", "Head attached", "Tête attachée");
		message(builder, "joint.convert.part_unloaded", "Part of this articulated construction is not loaded: move closer, then try again",
			"Une partie de cette construction articulée n'est pas chargée : approchez-vous, puis réessayez");
		message(builder, "joint.convert.already_static", "This part is already held by a joint placed in the world at %s: detach its head to convert it alone",
			"Cette partie tient déjà à une articulation posée dans le monde en %s : détachez sa tête pour la convertir seule");
		message(builder, "joint.convert.arm_fixed", "A joint's arm is held elsewhere (anchor, block of the world or heavier ship): release it first",
			"Le bras d'une articulation est tenu ailleurs (ancre, bloc du monde ou vaisseau plus lourd) : libérez-le d'abord");
		message(builder, "joint.convert.arm_obstructed", "Once aligned with the world's blocks, a joint's arm would be inside another block at %s: move the arm or the ship first",
			"Aligné sur les blocs du monde, le bras d'une articulation entrerait dans un autre bloc en %s : bougez le bras ou le vaisseau d'abord");
		message(builder, "joint.detached", "Head detached", "Tête détachée");
		message(builder, "joint.attached", "Head attached", "Tête attachée");
		message(builder, "joint.head_missing", "Head: %s missing", "Tête : il manque %s");
		message(builder, "joint.head_obstructed", "Head: the space is taken", "Tête : la place est occupée");
		message(builder, "joint.head_base_damaged", "Head: weld its base first", "Tête : soudez d'abord sa base");
		message(builder, "joint.head_foreign", "Head: the one in front belongs to another player, or its base is under tow",
			"Tête : celle qui est en face est à un autre joueur, ou sa base est remorquée");
		message(builder, "joint.head_failed", "Head: it could not be created, try again", "Tête : elle n'a pas pu être créée, réessayez");
		message(builder, "joint.blocked", "Joint blocked", "Articulation bloquée");
		message(builder, "joint.overloaded", "Joint overloaded", "Articulation surchargée");
		message(builder, "joint.conflict", "Joint in conflict (loop)", "Articulation en conflit (boucle)");
		message(builder, "joint.limit", "Too many joints in this group (%s at most)", "Trop d'articulations dans ce groupe (%s au plus)");
		message(builder, "joint.head_looped", "This head is already linked to this construction: release its link first (connector, landing gear, "
			+ "magnetic plate or joint)", "Cette tête est déjà reliée à cette construction : libérez d'abord le lien qui l'y attache (connecteur, "
			+ "train d'atterrissage, plaque magnétique ou articulation)");
		text(builder, "action.spacecraft.reverse", "Reverse", "Inverser");
		text(builder, "action.spacecraft.velocity_inc", "Increase velocity", "Augmenter la vitesse");
		text(builder, "action.spacecraft.velocity_dec", "Decrease velocity", "Diminuer la vitesse");
		text(builder, "action.spacecraft.set_velocity", "Set velocity", "Régler la vitesse");
		text(builder, "action.spacecraft.set_target", "Set target", "Régler la cible");
		text(builder, "action.spacecraft.attach", "Attach head", "Attacher la tête");
		text(builder, "action.spacecraft.detach", "Detach head", "Détacher la tête");
		text(builder, "action.spacecraft.add_head", "Add head", "Ajouter la tête");
		text(builder, "property.spacecraft.value", "Angle (°) or extension (m)", "Angle (°) ou extension (m)");
		text(builder, "property.spacecraft.rate", "Joint speed (rpm or m/s)", "Vitesse articulaire (tr/min ou m/s)");
		text(builder, "property.spacecraft.locked", "Locked", "Verrouillée");
		text(builder, "property.spacecraft.attached", "Attached", "Attachée");
		// property.spacecraft.blocked (« Bloqué ») : déclarée avec les outils de vaisseau (lot 3), commune aux outils et articulations.
	}

	/** Roues (WHEELS_DESIGN, lot R1) : blocs, réglages de l'écran générique, états, actions et propriétés du terminal. */
	private void wheelTexts(TranslationBuilder builder) {
		block(builder, ModBlocks.WHEEL_SUSPENSION_1X1, "Wheel Suspension 1×1", "Suspension à roue 1×1");
		block(builder, ModBlocks.WHEEL_SUSPENSION_2X2, "Wheel Suspension 2×2", "Suspension à roue 2×2");
		block(builder, ModBlocks.WHEEL_SUSPENSION_3X3, "Wheel Suspension 3×3", "Suspension à roue 3×3");
		block(builder, ModBlocks.WHEEL_PART_1X1, "Wheel 1×1", "Roue 1×1");
		block(builder, ModBlocks.WHEEL_PART_2X2, "Wheel 2×2", "Roue 2×2");
		block(builder, ModBlocks.WHEEL_PART_3X3, "Wheel 3×3", "Roue 3×3");
		block(builder, ModBlocks.WHEEL_STRUT_PART, "Wheel Strut", "Jambe de roue");
		block(builder, ModBlocks.WHEEL_ROD_PART, "Wheel Strut Rod", "Tige de jambe de roue");
		text(builder, "gui.spacecraft.wheel.strength", "Spring force (%)", "Force ressort (%)");
		text(builder, "gui.spacecraft.wheel.damping", "Damping (%)", "Amortissement (%)");
		text(builder, "gui.spacecraft.wheel.height", "Ride height (m)", "Hauteur caisse (m)");
		text(builder, "gui.spacecraft.wheel.travel", "Travel (m)", "Course (m)");
		text(builder, "gui.spacecraft.wheel.friction", "Grip (%)", "Adhérence (%)");
		text(builder, "gui.spacecraft.wheel.power", "Power (%)", "Puissance (%)");
		text(builder, "gui.spacecraft.wheel.max_speed", "Max speed (m/s)", "Vitesse max (m/s)");
		text(builder, "gui.spacecraft.wheel.max_steer", "Max steering (°)", "Braquage max (°)");
		text(builder, "gui.spacecraft.wheel.invert_propulsion", "Invert drive", "Inverser propulsion");
		text(builder, "gui.spacecraft.wheel.invert_steering", "Invert steering", "Inverser braquage");
		text(builder, "gui.spacecraft.wheel.propulsion", "Driven", "Propulsion active");
		text(builder, "gui.spacecraft.wheel.steering", "Steered", "Braquage actif");
		text(builder, "gui.spacecraft.wheel.brake", "Permanent brake", "Frein permanent");
		text(builder, "gui.spacecraft.wheel.handbrake", "Handbrake allowed", "Frein à main permis");
		text(builder, "gui.spacecraft.wheel.propulsion_override", "Drive override (%)", "Forçage moteur (%)");
		text(builder, "gui.spacecraft.wheel.steering_override", "Steer override (%)", "Forçage braq. (%)");
		text(builder, "gui.spacecraft.wheel.state", "State", "État");
		text(builder, "gui.spacecraft.wheel.state.grounded", "On the ground", "Au sol");
		text(builder, "gui.spacecraft.wheel.state.airborne", "Airborne", "En l'air");
		text(builder, "gui.spacecraft.wheel.state.obstructed", "Obstructed", "Gênée");
		text(builder, "gui.spacecraft.wheel.state.no_power", "No power", "Sans énergie");
		text(builder, "gui.spacecraft.wheel.state.out_of_service", "Out of service", "Hors service");
		text(builder, "action.spacecraft.brake_toggle", "Permanent brake on/off", "Frein permanent marche/arrêt");
		text(builder, "action.spacecraft.strength_inc", "Increase spring force", "Augmenter la force du ressort");
		text(builder, "action.spacecraft.strength_dec", "Decrease spring force", "Diminuer la force du ressort");
		text(builder, "action.spacecraft.height_inc", "Raise ride height", "Monter la hauteur de caisse");
		text(builder, "action.spacecraft.height_dec", "Lower ride height", "Baisser la hauteur de caisse");
		text(builder, "action.spacecraft.friction_inc", "Increase grip", "Augmenter l'adhérence");
		text(builder, "action.spacecraft.friction_dec", "Decrease grip", "Diminuer l'adhérence");
		text(builder, "action.spacecraft.power_inc", "Increase power", "Augmenter la puissance");
		text(builder, "action.spacecraft.power_dec", "Decrease power", "Diminuer la puissance");
		text(builder, "action.spacecraft.speed_inc", "Raise speed limit", "Augmenter la vitesse max");
		text(builder, "action.spacecraft.speed_dec", "Lower speed limit", "Diminuer la vitesse max");
		text(builder, "action.spacecraft.steer_inc", "Increase max steering", "Augmenter le braquage max");
		text(builder, "action.spacecraft.steer_dec", "Decrease max steering", "Diminuer le braquage max");
		text(builder, "action.spacecraft.propulsion_toggle", "Drive on/off", "Propulsion marche/arrêt");
		text(builder, "action.spacecraft.steering_toggle", "Steering on/off", "Braquage marche/arrêt");
		text(builder, "action.spacecraft.invert_propulsion", "Invert drive", "Inverser la propulsion");
		text(builder, "action.spacecraft.invert_steering", "Invert steering", "Inverser le braquage");
		text(builder, "action.spacecraft.set_propulsion_override", "Set drive override", "Forcer la propulsion");
		text(builder, "action.spacecraft.set_steering_override", "Set steering override", "Forcer le braquage");
		text(builder, "action.spacecraft.set_speed_limit", "Set speed limit", "Régler la vitesse max");
		text(builder, "action.spacecraft.handbrake_toggle", "Handbrake on/off", "Frein à main marche/arrêt");
		text(builder, "property.spacecraft.compression", "Suspension compression", "Compression de la suspension");
		text(builder, "property.spacecraft.grounded", "On the ground", "Au sol");
		text(builder, "property.spacecraft.steer", "Steering angle (°)", "Angle de braquage (°)");
		text(builder, "property.spacecraft.power", "Power draw (kW)", "Puissance absorbée (kW)");
		text(builder, "property.spacecraft.braking", "Braking", "Freinage");
		text(builder, "property.spacecraft.obstructed", "Obstructed", "Gênée");
		// Lot R3 : touche facultative du frein à main, HUD du pilote, aperçu d'encombrement.
		text(builder, "key.spacecraft.handbrake", "Handbrake (vehicle)", "Frein à main (véhicule)");
		text(builder, "hud.spacecraft.ship.handbrake", "Handbrake", "Frein à main");
		text(builder, "hud.spacecraft.ship.handbrake.on", "ON", "SERRÉ");
		text(builder, "hud.spacecraft.ship.handbrake.off", "off", "desserré");
		text(builder, "hud.spacecraft.ship.wheels", "Wheels down", "Roues au sol");
		text(builder, "hud.spacecraft.ship.wheels_out", "Wheels offline", "Roues hors service");
		text(builder, "hud.spacecraft.ship.wheel_power", "Wheel power", "Puiss. roues");
		message(builder, "wheel.handbrake_on", "Handbrake on", "Frein à main serré");
		message(builder, "wheel.handbrake_off", "Handbrake off", "Frein à main desserré");
		// Caméra orbitale à la troisième personne (docs/CAMERA_DESIGN.md).
		text(builder, "key.spacecraft.camera_mode", "Camera: mod / vanilla", "Caméra : mod / vanilla");
		text(builder, "key.spacecraft.camera_orbit", "Camera: orbit (hold)", "Caméra : orbite (tenir)");
		text(builder, "key.spacecraft.camera_next", "Cameras: next", "Caméras : suivante");
		text(builder, "key.spacecraft.camera_prev", "Cameras: previous", "Caméras : précédente");
		text(builder, "key.spacecraft.camera_lock", "Cameras: lock target", "Caméras : verrouiller la cible");
		message(builder, "camera.orbit", "Third-person camera: SpaceCraft (orbit)", "Caméra à la troisième personne : SpaceCraft (orbite)");
		message(builder, "camera.vanilla", "Third-person camera: vanilla", "Caméra à la troisième personne : vanilla");
		// Contrôle de version à la connexion (docs/ARCHITECTURE.md §5) : l'anglais est le texte de repli envoyé par le serveur.
		text(builder, VersionCheck.KEY_INCOMPATIBLE, VersionCheck.EN_INCOMPATIBLE,
			"Version de SpaceCraft incompatible : serveur %s, vous %s. Installez le même jar que le serveur.");
		text(builder, VersionCheck.KEY_REQUIRED, VersionCheck.EN_REQUIRED, "Ce serveur demande SpaceCraft %s. Installez le même jar que le serveur.");
		text(builder, VersionCheck.KEY_TIMEOUT, VersionCheck.EN_TIMEOUT,
			"Pas de réponse au contrôle de version de SpaceCraft (serveur %s). Installez le même jar que le serveur.");
		text(builder, VersionCheck.KEY_BUILD_DIFFERS, VersionCheck.EN_BUILD_DIFFERS,
			"Versions de SpaceCraft différentes mais compatibles : serveur %s, vous %s. "
				+ "Mettez à jour avec le jar du serveur pour éviter les surprises.");
	}

	private void message(TranslationBuilder builder, String key, String en, String fr) {
		builder.add("message.spacecraft." + key, pick(en, fr));
	}

	private void text(TranslationBuilder builder, String key, String en, String fr) {
		builder.add(key, pick(en, fr));
	}

	/**
	 * Minerai, variante deepslate, item brut, bloc de minerai brut, produit raffiné d'un matériau et ses tags {@code c:}
	 * (même formulation que les traductions de Fabric). {@code frOf} porte l'élision (« de nickel », « d'argent »).
	 */
	private void ore(TranslationBuilder builder, OreType ore, String en, String fr, String frOf, String enRefined, String frRefined) {
		block(builder, ModBlocks.ore(ore), en + " Ore", "Minerai " + frOf);
		block(builder, ModBlocks.deepslateOre(ore), "Deepslate " + en + " Ore", "Minerai " + frOf + " des abîmes");
		item(builder, ModItems.raw(ore), "Raw " + en, fr + " brut");
		block(builder, ModBlocks.rawBlock(ore), "Block of Raw " + en, "Bloc " + frOf + " brut");
		item(builder, ModItems.refined(ore), enRefined, frRefined);

		String material = ore.material();
		builder.add("tag.item.c.ores." + material, pick(en + " Ores", "Minerais " + frOf));
		builder.add("tag.item.c.raw_materials." + material, pick("Raw " + en + " Materials", "Matières premières en " + fr.toLowerCase(Locale.ROOT)));
		builder.add("tag.item.c.storage_blocks.raw_" + material, pick("Raw " + en + " Storage Blocks", "Blocs de stockage " + frOf + " brut"));
		if (ore.refinesToIngot()) {
			builder.add("tag.item.c.ingots." + material, pick(enRefined + "s", "Lingots " + frOf));
		}
	}

	private void item(TranslationBuilder builder, Item item, String en, String fr) {
		builder.add(item, pick(en, fr));
	}

	/** Formes d'armure et de vitre (ARMOR_SHAPES_DESIGN) : noms à la Space Engineers, légère, lourde et fenêtre. */
	private void armorShapeNames(TranslationBuilder builder) {
		for (ArmorMaterial material : ArmorMaterial.values()) {
			String en = switch (material) {
				case LIGHT -> "Light Armor";
				case HEAVY -> "Heavy Armor";
				case WINDOW -> "Armored Window";
			};
			String fr = switch (material) {
				case LIGHT -> "d'armure légère";
				case HEAVY -> "d'armure lourde";
				case WINDOW -> "de fenêtre blindée";
			};
			for (ArmorShape shape : ArmorShape.values()) {
				Block block = ModBlocks.armorShape(material, shape);
				switch (shape) {
					case SLOPE_1X1 -> block(builder, block, en + " Slope", "Pente " + fr);
					case CORNER -> block(builder, block, en + " Corner", "Coin " + fr);
					case INV_CORNER -> block(builder, block, en + " Inverted Corner", "Coin inversé " + fr);
					case HALF_BLOCK -> block(builder, block, "Half " + (material == ArmorMaterial.WINDOW ? en : en + " Block"), "Demi-bloc " + fr);
					case SLOPE_2X1_BASE -> block(builder, block, en + " Slope 2x1 Base", "Pente 2×1 " + fr + " (base)");
					case SLOPE_2X1_TIP -> block(builder, block, en + " Slope 2x1 Tip", "Pente 2×1 " + fr + " (pointe)");
					case CORNER_2X1_BASE -> block(builder, block, en + " Corner 2x1 Base", "Coin 2×1 " + fr + " (base)");
					case CORNER_2X1_TIP -> block(builder, block, en + " Corner 2x1 Tip", "Coin 2×1 " + fr + " (pointe)");
					case INV_CORNER_2X1_BASE -> block(builder, block, en + " Inv. Corner 2x1 Base", "Coin inversé 2×1 " + fr + " (base)");
					case INV_CORNER_2X1_TIP -> block(builder, block, en + " Inv. Corner 2x1 Tip", "Coin inversé 2×1 " + fr + " (pointe)");
					case SLOPED_CORNER -> block(builder, block, en + " Sloped Corner", "Coin incliné " + fr);
					case INV_SLOPED_CORNER -> block(builder, block, en + " Inv. Sloped Corner", "Noue " + fr);
				}
			}
		}
	}

	/** Nom d'un bloc ; ancien bloc d'une case qui a un successeur : ce nom va au successeur, le sien dit que c'est l'ancien modèle. */
	private void block(TranslationBuilder builder, Block block, String en, String fr) {
		if (BlockSuccessors.successor(block) == null) {
			builder.add(block, pick(en, fr));
			return;
		}
		String key = BuiltInRegistries.BLOCK.getKey(block).toLanguageKey("block");
		builder.add(key, pick(en, fr));
		builder.add(key + ModBlocks.LEGACY_SUFFIX, pick(en + " (old model)", fr + " (ancien modèle)"));
	}

	private String pick(String en, String fr) {
		return language == Language.FRENCH ? fr : en;
	}
}
