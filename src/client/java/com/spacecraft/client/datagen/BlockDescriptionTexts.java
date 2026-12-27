package com.spacecraft.client.datagen;

import com.spacecraft.content.block.armor.ArmorMaterial;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.registry.ModBlocks;
import java.util.List;
import java.util.function.BinaryOperator;
import net.fabricmc.fabric.api.datagen.v1.provider.FabricLanguageProvider;
import net.minecraft.world.level.block.Block;

/**
 * Descriptions des blocs de la palette de l'outil de construction : une phrase sous le nom, dans l'infobulle, qui dit à quoi
 * sert le bloc. Clé {@link ConstructionDefinitions#descriptionKey} ({@code block.spacecraft.<id>.desc}), en anglais et en
 * français, dans l'ordre de la palette. Les douze formes d'un matériau d'armure partagent la phrase de leur famille.
 *
 * <p>Tout bloc de la palette doit en avoir une, d'au plus 100 caractères (trois lignes d'infobulle au plus), différente en français
 * et en anglais, sans « ; » ni « : » (qu'aucune ligne coupée ne commence par un signe de ponctuation) ;
 * {@code ActionLabelGameTests#everyPaletteBlockIsDescribed} échoue sinon (et pour une description sans bloc de la palette). Une clé
 * écrite deux fois (ici et ailleurs) fait échouer la datagen.
 */
final class BlockDescriptionTexts {
	private BlockDescriptionTexts() {
	}

	/** Écrit toutes les descriptions ; {@code pick(en, fr)} garde la langue du fournisseur. */
	static void generate(FabricLanguageProvider.TranslationBuilder builder, BinaryOperator<String> pick) {
		// Armure.
		desc(builder, pick, ModBlocks.LIGHT_ARMOR_BLOCK, "Light, cheap hull block that seals rooms.",
			"Bloc de coque léger et bon marché, qui ferme les pièces.");
		desc(builder, pick, ModBlocks.HEAVY_ARMOR_BLOCK, "Heavy, very tough hull block that shrugs off crashes and gunfire.",
			"Bloc de coque lourd et très résistant, qui encaisse chocs et tirs.");
		for (ArmorShape shape : ArmorShape.values()) {
			desc(builder, pick, ModBlocks.armorShape(ArmorMaterial.LIGHT, shape), "Light armor shape, to give the hull its profile.",
				"Forme d'armure légère, pour profiler la coque.");
		}
		for (ArmorShape shape : ArmorShape.values()) {
			desc(builder, pick, ModBlocks.armorShape(ArmorMaterial.HEAVY, shape), "Heavy armor shape, to profile a tough hull.",
				"Forme d'armure lourde, pour profiler une coque résistante.");
		}
		desc(builder, pick, ModBlocks.WINDOW_BLOCK, "Armored, airtight glass to see through the hull.",
			"Vitre blindée et étanche, pour voir à travers la coque.");
		for (ArmorShape shape : ArmorShape.values()) {
			desc(builder, pick, ModBlocks.armorShape(ArmorMaterial.WINDOW, shape), "Armored glass shape, to build a canopy or a slanted window.",
				"Forme en vitre blindée, pour une verrière ou une fenêtre inclinée.");
		}
		desc(builder, pick, ModBlocks.SLIDING_DOOR, "Airtight sliding door that opens together with its neighbors, to close an airlock.",
			"Porte étanche qui coulisse avec les portes voisines, pour fermer un sas.");
		desc(builder, pick, ModBlocks.HANGAR_SHUTTER, "Housing that rolls out an airtight curtain to close a ship bay.",
			"Caisson qui déroule un rideau étanche pour fermer un passage de vaisseau.");
		desc(builder, pick, ModBlocks.FORCE_FIELD_FRAME, "Placed all around an opening, it holds the air in and lets players and ships through.",
			"Posé tout autour d'un passage, il retient l'air et laisse passer joueurs et vaisseaux.");
		desc(builder, pick, ModBlocks.SHIELD_GENERATOR, "Shields the ship from shots, blasts and crashes. A bigger ship needs more power.",
			"Protège le vaisseau des tirs, explosions et chocs. Plus il est grand, plus il consomme.");

		// Logistique.
		desc(builder, pick, ModBlocks.CONVEYOR_TUBE, "Links machines and containers so items and gas can flow.",
			"Relie machines et conteneurs pour faire circuler objets et gaz.");
		desc(builder, pick, ModBlocks.CONVEYOR_JUNCTION, "Solid conveyor block, connected on every face.",
			"Bloc plein de convoyeur, raccordé sur toutes ses faces.");
		desc(builder, pick, ModBlocks.CONVEYOR_SORTER, "Lets through or blocks the items on its list, and splits the conveyor network in two.",
			"Laisse passer ou bloque les objets de sa liste, et coupe le réseau de convoyeurs en deux.");
		desc(builder, pick, ModBlocks.SMALL_CARGO_CONTAINER, "Stores items and makes them available to conveyors.",
			"Stocke des objets et les met à disposition des convoyeurs.");
		desc(builder, pick, ModBlocks.LARGE_CARGO_CONTAINER, "Large item storage, linked to conveyors.",
			"Grand stockage d'objets, relié aux convoyeurs.");

		// Production.
		desc(builder, pick, ModBlocks.SURVIVAL_KIT, "First machine. Slowly refines and assembles, heals, and can be your respawn point.",
			"Première machine, qui raffine et assemble lentement, soigne et sert de point de réapparition.");
		desc(builder, pick, ModBlocks.REFINERY, "Turns ore into ingots, faster and without loss.",
			"Transforme le minerai en lingots, plus vite et sans perte.");
		desc(builder, pick, ModBlocks.ASSEMBLER, "Makes components and tools from ingots.",
			"Fabrique les composants et les outils à partir des lingots.");

		// Énergie.
		desc(builder, pick, ModBlocks.SOLAR_PANEL, "Makes electricity from sunlight, no fuel needed.",
			"Produit de l'électricité au soleil, sans carburant.");
		desc(builder, pick, ModBlocks.BATTERY, "Stores electricity and gives it back when production falls short.",
			"Stocke l'électricité et la rend quand la production manque.");
		desc(builder, pick, ModBlocks.ADVANCED_SOLAR_PANEL, "Stronger solar panel built with solar cells.",
			"Panneau solaire plus puissant, à cellules solaires.");
		desc(builder, pick, ModBlocks.ADVANCED_BATTERY, "Higher-capacity battery for ships and bases.",
			"Batterie de plus grande capacité, pour vaisseaux et bases.");
		desc(builder, pick, ModBlocks.HYDROGEN_ENGINE, "Burns hydrogen to make electricity.",
			"Brûle de l'hydrogène pour produire de l'électricité.");
		desc(builder, pick, ModBlocks.SMALL_REACTOR, "Makes lots of electricity by burning uranium.",
			"Produit beaucoup d'électricité en brûlant de l'uranium.");
		desc(builder, pick, ModBlocks.LARGE_REACTOR, "Much more powerful reactor that burns uranium.",
			"Réacteur bien plus puissant, qui brûle de l'uranium.");

		// Vaisseau.
		desc(builder, pick, ModBlocks.COCKPIT,
			"Enclosed seat to fly the ship. Recharges your suit and supplies oxygen from tanks on board.",
			"Poste fermé pour piloter, qui recharge la combinaison et donne l'oxygène des réservoirs à bord.");
		desc(builder, pick, ModBlocks.PILOT_SEAT, "Open seat to fly the ship, to build your own cabin around.",
			"Siège ouvert pour piloter, à placer dans votre propre cabine.");
		desc(builder, pick, ModBlocks.PASSENGER_SEAT, "Open seat to carry a passenger. It never controls the ship.",
			"Siège ouvert pour transporter un passager. Il ne pilote jamais le vaisseau.");
		desc(builder, pick, ModBlocks.PASSENGER_CABIN,
			"Cabin for a passenger, who never flies. On board, gives the crew oxygen and suit recharge.",
			"Cabine pour un passager, qui ne pilote pas. À bord, donne à l'équipage oxygène et recharge.");
		desc(builder, pick, ModBlocks.REMOTE_CONTROL, "Lets you fly the ship from afar, within range of one of its antennas.",
			"Permet de piloter le vaisseau à distance, à portée d'une de ses antennes.");
		desc(builder, pick, ModBlocks.LANDING_GEAR, "Pad that parks the ship on the ground or locks it to another ship.",
			"Patin qui gare le vaisseau au sol ou l'accroche à un autre vaisseau.");
		desc(builder, pick, ModBlocks.ATMOSPHERIC_THRUSTER, "Pushes the ship through air, but does nothing in vacuum.",
			"Pousse le vaisseau dans l'air, mais rien dans le vide.");
		desc(builder, pick, ModBlocks.LARGE_ATMOSPHERIC_THRUSTER, "Large atmospheric thruster, much stronger, useless in vacuum.",
			"Grand propulseur atmosphérique, bien plus puissant, inutile dans le vide.");
		desc(builder, pick, ModBlocks.LARGE_ION_THRUSTER, "Large ion thruster, much stronger, best in vacuum.",
			"Grand propulseur ionique, bien plus puissant, surtout efficace dans le vide.");
		desc(builder, pick, ModBlocks.ION_THRUSTER, "Thrusts best in vacuum, weaker in air.",
			"Pousse surtout dans le vide, plus faiblement dans l'air.");
		desc(builder, pick, ModBlocks.GYROSCOPE, "Turns the ship and damps its rotation.",
			"Fait tourner le vaisseau et freine ses rotations.");
		desc(builder, pick, ModBlocks.HYDROGEN_THRUSTER, "Strong thrust in air and vacuum, burning hydrogen.",
			"Pousse fort dans l'air comme dans le vide, en brûlant de l'hydrogène.");
		desc(builder, pick, ModBlocks.LARGE_HYDROGEN_THRUSTER, "Large hydrogen thruster, very strong and thirsty for fuel.",
			"Grand propulseur à hydrogène, très puissant et gourmand en carburant.");
		desc(builder, pick, ModBlocks.CONNECTOR, "Docks the ship to another ship or a base, sharing power, items and gas.",
			"Amarre le vaisseau à un autre ou à une base et partage énergie, objets et gaz.");
		desc(builder, pick, ModBlocks.MERGE_BLOCK, "Permanently merges two ships into one, face to face.",
			"Fusionne définitivement deux vaisseaux en un seul, face à face.");
		desc(builder, pick, ModBlocks.MAGNETIC_PLATE, "Flat pad that parks or locks the ship, like the landing gear.",
			"Patin plat qui gare ou accroche le vaisseau, comme le train d'atterrissage.");
		desc(builder, pick, ModBlocks.SHIP_DRILL, "Digs the terrain in front of it and sends the loot to cargo containers.",
			"Creuse le terrain devant elle et envoie le butin aux cargos.");
		desc(builder, pick, ModBlocks.SHIP_WELDER, "Builds and repairs blocks in front of it using components from cargo.",
			"Construit et répare les blocs devant elle avec les composants des cargos.");
		desc(builder, pick, ModBlocks.SHIP_GRINDER, "Takes apart blocks of other grids and stores their components in cargo.",
			"Démonte les blocs d'autres grilles et range leurs composants dans les cargos.");

		// Survie.
		desc(builder, pick, ModBlocks.AIR_VENT, "Fills a sealed room with oxygen, or empties it.",
			"Remplit d'oxygène une pièce fermée, ou la vide.");
		desc(builder, pick, ModBlocks.MEDICAL_ROOM, "Heals, recharges your suit and serves as a respawn point.",
			"Soigne, recharge la combinaison et sert de point de réapparition.");
		desc(builder, pick, ModBlocks.OXYGEN_HYDROGEN_GENERATOR, "Extracts oxygen and hydrogen from ice.",
			"Tire de l'oxygène et de l'hydrogène de la glace.");
		desc(builder, pick, ModBlocks.OXYGEN_TANK, "Stores oxygen for breathing and filling rooms.",
			"Stocke l'oxygène pour respirer et remplir les pièces.");
		desc(builder, pick, ModBlocks.HYDROGEN_TANK, "Stores hydrogen for thrusters and the hydrogen engine.",
			"Stocke l'hydrogène des propulseurs et du moteur à hydrogène.");

		// Utilitaires.
		desc(builder, pick, ModBlocks.GRAVITY_GENERATOR, "Creates artificial gravity around it, with no effect under Earth's gravity.",
			"Crée une gravité artificielle autour de lui, sans effet sous la gravité terrestre.");
		desc(builder, pick, ModBlocks.ANTENNA, "Shows its grid on the HUD of players in range, with its name.",
			"Signale sa grille dans le HUD des joueurs à portée, avec son nom.");
		desc(builder, pick, ModBlocks.BEACON, "Shows its position on the HUD of players in range.",
			"Signale sa position dans le HUD des joueurs à portée.");
		desc(builder, pick, ModBlocks.INTERIOR_LIGHT, "Lights up rooms and ships when powered.",
			"Éclaire les pièces et les vaisseaux quand elle est alimentée.");
		desc(builder, pick, ModBlocks.PROJECTOR, "Projects a blueprint hologram for you to weld into place.",
			"Affiche l'hologramme d'un plan, à construire à la soudeuse.");

		// Logique.
		desc(builder, pick, ModBlocks.TIMER_BLOCK, "Runs a list of actions after a delay, once or in a loop.",
			"Lance une liste d'actions après un délai, une fois ou en boucle.");
		desc(builder, pick, ModBlocks.SENSOR,
			"Detects players, creatures, items or ships in an adjustable zone around it and triggers actions.",
			"Détecte joueurs, créatures, objets ou vaisseaux dans une zone réglable autour de lui et agit.");
		desc(builder, pick, ModBlocks.CAMERA, "Shows the view in front of it, scans far ahead and locks targets for drones.",
			"Montre la vue devant elle, balaie au loin et verrouille des cibles pour les drones.");
		desc(builder, pick, ModBlocks.EVENT_CONTROLLER, "Watches a value, such as a charge, and acts when it crosses a threshold.",
			"Surveille une valeur, comme une charge, et agit quand elle passe un seuil.");
		desc(builder, pick, ModBlocks.BUTTON_PANEL, "Buttons to press, each running its own list of actions.",
			"Boutons à presser, chacun avec sa propre liste d'actions.");
		desc(builder, pick, ModBlocks.PROGRAMMABLE_BLOCK, "Runs a GS program that reads blocks and acts on them.",
			"Exécute un programme en langage GS qui lit les blocs et agit sur eux.");
		for (Block screen : List.of(ModBlocks.SCREEN_1X1, ModBlocks.SCREEN_2X1, ModBlocks.SCREEN_3X2)) {
			desc(builder, pick, screen, "Shows the text and bars that a programmable block writes on it.",
				"Affiche le texte et les barres qu'un bloc programmable y écrit.");
		}

		// Mécanique.
		desc(builder, pick, ModBlocks.ROTOR, "Spins a head on which you build a moving part.",
			"Fait tourner une tête sur laquelle on construit une partie mobile.");
		desc(builder, pick, ModBlocks.HINGE, "Swings a head within a limited angle.",
			"Fait pivoter une tête dans un angle limité.");
		desc(builder, pick, ModBlocks.PISTON, "Slides a head to push or pull a moving part.",
			"Fait coulisser une tête pour pousser ou tirer une partie mobile.");
		desc(builder, pick, ModBlocks.WHEEL_SUSPENSION_1X1, "Small powered, suspended wheel for light vehicles.",
			"Petite roue motorisée et suspendue, pour véhicules légers.");
		desc(builder, pick, ModBlocks.WHEEL_SUSPENSION_2X2, "Medium powered, suspended wheel.",
			"Roue motorisée et suspendue de taille moyenne.");
		desc(builder, pick, ModBlocks.WHEEL_SUSPENSION_3X3, "Large powered, suspended wheel for heavy vehicles.",
			"Grande roue motorisée et suspendue, pour véhicules lourds.");

		// Armes.
		desc(builder, pick, ModBlocks.GATLING_GUN, "Fixed machine gun that fires straight ahead, fed from cargo.",
			"Mitrailleuse fixe qui tire droit devant, avec les munitions des cargos.");
		desc(builder, pick, ModBlocks.MISSILE_LAUNCHER, "Fires explosive missiles straight ahead, fed from cargo.",
			"Tire des missiles explosifs droit devant, depuis les cargos.");
		desc(builder, pick, ModBlocks.GATLING_TURRET, "Turret that aims at and shoots monsters in range on its own.",
			"Tourelle qui vise et abat seule les monstres à portée.");
		desc(builder, pick, ModBlocks.MISSILE_TURRET, "Turret that fires guided missiles at its targets on its own.",
			"Tourelle qui lance seule des missiles guidés sur ses cibles.");
	}

	private static void desc(FabricLanguageProvider.TranslationBuilder builder, BinaryOperator<String> pick, Block block, String en,
		String fr) {
		builder.add(ConstructionDefinitions.descriptionKey(block), pick.apply(en, fr));
	}
}
