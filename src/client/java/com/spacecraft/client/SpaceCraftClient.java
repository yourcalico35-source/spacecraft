package com.spacecraft.client;

import com.spacecraft.client.screen.LargeCargoScreen;
import com.spacecraft.SpaceCraft;
import com.spacecraft.client.camera.CameraHalo;
import com.spacecraft.client.camera.OrbitCamera;
import com.spacecraft.client.camera.OrbitReticleHud;
import com.spacecraft.client.combat.ClientWeapons;
import com.spacecraft.client.construction.ConstructionClient;
import com.spacecraft.client.construction.ConstructionGhostRenderer;
import com.spacecraft.client.construction.ConstructionHud;
import com.spacecraft.client.construction.ConstructionShortcutItemModel;
import com.spacecraft.client.forcefield.ForceFieldClient;
import com.spacecraft.client.gps.ClientGps;
import com.spacecraft.client.gps.ClientPersonalGps;
import com.spacecraft.client.group.ClientGroup;
import com.spacecraft.client.hud.EarthHudElement;
import com.spacecraft.client.hud.GpsHudElement;
import com.spacecraft.client.hud.ModHud;
import com.spacecraft.client.hud.SeatHudElement;
import com.spacecraft.client.hud.ShipHudElement;
import com.spacecraft.client.hud.SuitAlerts;
import com.spacecraft.client.hud.SuitHudElement;
import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.input.PilotInputCollector;
import com.spacecraft.client.input.SuitInputCollector;
import com.spacecraft.client.logic.BlockConfigScreen;
import com.spacecraft.client.logic.ClientBlockScreens;
import com.spacecraft.client.logic.ClientLogic;
import com.spacecraft.client.logic.ClientPrograms;
import com.spacecraft.client.logic.screen.ClientScreens;
import com.spacecraft.client.network.ClientGridInfo;
import com.spacecraft.client.network.ClientLatencySimulator;
import com.spacecraft.client.network.ClientShipNetworking;
import com.spacecraft.client.network.ClientVersionCheck;
import com.spacecraft.client.paint.ClientWorldPaint;
import com.spacecraft.client.paint.PaintGunClient;
import com.spacecraft.client.pressure.ClientRoomDebug;
import com.spacecraft.client.pressure.RoomDebugRenderer;
import com.spacecraft.client.projection.ClientBlueprints;
import com.spacecraft.client.remote.ClientRemoteNetworking;
import com.spacecraft.client.remote.CameraHud;
import com.spacecraft.client.remote.ClientCameraView;
import com.spacecraft.client.remote.RemoteHud;
import com.spacecraft.client.render.GravityFieldOutlineRenderer;
import com.spacecraft.client.render.LevelEntityExtraction;
import com.spacecraft.client.render.armor.ArmorShapeModel;
import com.spacecraft.client.render.armor.ArmorShapeOutlines;
import com.spacecraft.client.render.multicell.MultiCellOutlines;
import com.spacecraft.client.render.connected.ConnectedModel;
import com.spacecraft.client.render.multicell.MultiCellPartModel;
import com.spacecraft.client.render.block.WheelSuspensionRenderer;
import com.spacecraft.client.render.ship.WheelPartRenderer;
import com.spacecraft.client.render.ship.PistonTubeRenderer;
import com.spacecraft.client.render.ship.ShipEntityRenderer;
import com.spacecraft.client.render.ship.ShipMeshBudget;
import com.spacecraft.client.render.ship.ShipMeshExecutor;
import com.spacecraft.client.render.ship.ShipOutlineRenderer;
import com.spacecraft.client.render.ship.ShipPartRenderers;
import com.spacecraft.client.render.ship.ShipRenderStats;
import com.spacecraft.client.render.space.EarthTextures;
import com.spacecraft.client.render.space.GalaxySky;
import com.spacecraft.client.render.space.SpaceSkyRenderer;
import com.spacecraft.client.render.space.SpaceSkyState;
import com.spacecraft.client.screen.BatteryScreen;
import com.spacecraft.client.screen.ConveyorSorterScreen;
import com.spacecraft.client.screen.GasGeneratorScreen;
import com.spacecraft.client.screen.GravityGeneratorScreen;
import com.spacecraft.client.screen.MachineScreen;
import com.spacecraft.client.screen.MedicalRoomScreen;
import com.spacecraft.client.screen.ReactorScreen;
import com.spacecraft.client.screen.TransmitterScreen;
import com.spacecraft.client.shield.ShieldClient;
import com.spacecraft.client.ship.ClientAttachment;
import com.spacecraft.client.ship.ClientDocking;
import com.spacecraft.client.ship.ClientJoints;
import com.spacecraft.client.ship.ClientShipPrediction;
import com.spacecraft.client.ship.ClientWheels;
import com.spacecraft.client.ship.ClientThrust;
import com.spacecraft.client.render.ship.ThrusterEffects;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.ClientShipTopology;
import com.spacecraft.client.ship.EjectedItems;
import com.spacecraft.client.ship.RemoteAttachments;
import com.spacecraft.client.ship.ShipBreakController;
import com.spacecraft.client.sound.JetpackSoundInstance;
import com.spacecraft.client.sound.ShutterSounds;
import com.spacecraft.client.sound.ThrusterSounds;
import com.spacecraft.client.space.ClientEarth;
import com.spacecraft.client.space.ghost.ClientGhosts;
import com.spacecraft.client.suit.ClientMotion;
import com.spacecraft.client.suit.ClientSuit;
import com.spacecraft.client.suit.FreeOrientation;
import com.spacecraft.client.suit.JetpackPose;
import com.spacecraft.client.suit.RemoteBodyOrientations;
import com.spacecraft.client.suit.ZeroGravityDrift;
import com.spacecraft.client.suit.look.ClientSuitLooks;
import com.spacecraft.client.tabs.InventoryTabs;
import com.spacecraft.client.weather.ClientRainShelter;
import com.spacecraft.network.payload.GridInfoPayload;
import com.spacecraft.network.payload.RoomDebugPayload;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.registry.ModMenus;
import com.spacecraft.space.gravity.ArtificialGravityIndex;
import com.spacecraft.space.orbit.OrbitSettings;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.model.loading.v1.UnbakedModelDeserializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.EntityRendererRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.MenuScreens;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderers;
import net.minecraft.client.renderer.entity.NoopRenderer;

public class SpaceCraftClient implements ClientModInitializer {
	@Override
	public void onInitializeClient() {
		// Formes d'armure (ARMOR_SHAPES_DESIGN, décision 3) : modèle à géométrie calculée, quads vanilla ; contour exact.
		UnbakedModelDeserializer.register(SpaceCraft.id("armor_shape"), new ArmorShapeModel.Deserializer());
		// Cases des blocs à empreinte (levier L2, docs/MULTICELL_L2_DESIGN.md) : type d'état spacecraft:multicell_part, rotations cuites
		// à la demande depuis une géométrie cuite une fois en identité.
		MultiCellPartModel.register();
		// Textures connectées des armures et de la vitre (ARMOR_SHAPES_DESIGN, « Textures connectées ») : type d'état spacecraft:connected.
		ConnectedModel.register();
		// Raccourcis de construction : icône du bloc choisi dans l'interface, outil de construction en main.
		ConstructionShortcutItemModel.register();
		LevelRenderEvents.BEFORE_BLOCK_OUTLINE.register(ArmorShapeOutlines::beforeBlockOutline);
		// Blocs à empreinte (MULTICELL_DESIGN) : contour d'un seul tenant de toutes les cases.
		LevelRenderEvents.BEFORE_BLOCK_OUTLINE.register(MultiCellOutlines::beforeBlockOutline);
		MenuScreens.register(ModMenus.SURVIVAL_KIT, MachineScreen::new);
		MenuScreens.register(ModMenus.REFINERY, MachineScreen::new);
		MenuScreens.register(ModMenus.ASSEMBLER, MachineScreen::new);
		MenuScreens.register(ModMenus.LARGE_CARGO, LargeCargoScreen::new);
		MenuScreens.register(ModMenus.BATTERY, BatteryScreen::new);
		MenuScreens.register(ModMenus.CONVEYOR_SORTER, ConveyorSorterScreen::new);
		MenuScreens.register(ModMenus.OXYGEN_HYDROGEN_GENERATOR, GasGeneratorScreen::new);
		MenuScreens.register(ModMenus.MEDICAL_ROOM, MedicalRoomScreen::new);
		MenuScreens.register(ModMenus.SMALL_REACTOR, ReactorScreen::new);
		MenuScreens.register(ModMenus.LARGE_REACTOR, ReactorScreen::new);
		MenuScreens.register(ModMenus.GRAVITY_GENERATOR, GravityGeneratorScreen::new);
		MenuScreens.register(ModMenus.TRANSMITTER, TransmitterScreen::new);
		// Fonctions avancées (P9, lot S) : écran générique de configuration des blocs et état d'écran reçu du serveur.
		MenuScreens.register(ModMenus.BLOCK_CONFIG, BlockConfigScreen::new);
		ClientBlockScreens.register();
		ClientPlayNetworking.registerGlobalReceiver(GridInfoPayload.TYPE, (payload, context) -> ClientGridInfo.accept(payload));
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> ClientGridInfo.clear());
		// Infobulles des objets d'énergie (charge des batteries, puissance des panneaux).
		ItemTooltips.initialize();

		EntityRendererRegistry.register(ModEntities.SHIP, ShipEntityRenderer::new);
		// Budget de maillage des vaisseaux : rendu complet pour l'image suivante une fois tous les états extraits.
		LevelRenderEvents.END_EXTRACTION.register(context -> ShipMeshBudget.startFrame());
		// Mesures du rendu des vaisseaux (banc F0) : image close après les rappels de géométrie.
		LevelRenderEvents.END_MAIN.register(context -> ShipRenderStats.endFrame());
		// Fils du maillage asynchrone des vaisseaux (P8 lot F1) arrêtés avec le client.
		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> ShipMeshExecutor.shutdown());
		ClientShipNetworking.initialize();
		// Peinture des blocs du monde (docs/PAINT_DESIGN.md), lue par les fils de maillage.
		ClientWorldPaint.initialize();
		PaintGunClient.initialize();
		// Contrôle de version : réponse à l'annonce du serveur en phase de configuration (le serveur décide).
		ClientVersionCheck.initialize();
		// Début du tick du niveau : simulateur de latence des tests, puis entrée du pilote collectée, envoyée et notée pour la
		// prédiction (P8, lot E), avant l'avance des poses : le vaisseau prédit répond à l'entrée dans le tick où elle est lue.
		ClientTickEvents.START_LEVEL_TICK.register(level -> {
			ClientLatencySimulator.tick();
			PilotInputCollector.tick(Minecraft.getInstance());
		});
		// Poses des vaisseaux avancées avant toute entité du tick (ordre déterministe pour la vie à bord), puis, dans le même écouteur,
		// les effets de poussée (THRUSTER_EFFECTS_DESIGN §3.4) : ils lisent les poses et la prédiction de ce tick, quel que soit
		// l'ordre d'inscription des autres écouteurs (la flamme du pilote s'allume au tick de son entrée). Enfin les sons des propulseurs
		// (THRUSTER_SOUNDS_DESIGN §2.2) : ils lisent les canaux de ce tick, et le moteur son, qui tourne plus loin dans Minecraft#tick,
		// les reçoit sans tick de latence.
		ClientTickEvents.START_LEVEL_TICK.register(level -> {
			ClientShipState.advanceAll(level);
			ClientThrust.tick(level);
			ThrusterSounds.tick(level);
		});
		// Vie à bord : attache, mouvement local et décisions du serveur.
		ClientAttachment.initialize();
		RemoteAttachments.initialize();
		// Un seul chemin de mouvement pour le joueur local : vie à bord, puis jetpack dans le monde, puis dérive en apesanteur
		// sans jetpack, puis vanilla (P5).
		ClientMotion.install();
		ZeroGravityDrift.initialize();
		// Interaction à bord : casse progressive, contour du bloc visé et fissures.
		ShipBreakController.initialize();
		LevelRenderEvents.COLLECT_SUBMITS.register(ShipOutlineRenderer::collect);

		// Pilotage : touches (commandes envoyées au début de chaque tick du niveau, voir plus haut), HUD du pilote. Tous les
		// éléments de HUD du mod passent par ModHud.gated : la touche F7 les masque (choix mémorisé entre les parties).
		ModKeyMappings.initialize();
		ModHud.initialize();
		// Échelle des écrans et du HUD du mod (menu Options, bouton « SpaceCraft… ») : choix relus ; appliqués par M23 et ModHud.gated.
		ModUiScale.reload();
		// Caméra orbitale à la troisième personne (docs/CAMERA_DESIGN.md) : réglages, touches, remises à zéro ; mise à jour par
		// image dans le mixin de caméra (M5c) ; réticule projeté là où porte la visée (vanilla n'en dessine pas à la troisième
		// personne), après le réticule vanilla.
		OrbitCamera.initialize();
		HudElementRegistry.attachElementAfter(VanillaHudElements.CROSSHAIR, SpaceCraft.id("orbit_reticle"), ModHud.gated(new OrbitReticleHud()));
		HudElementRegistry.addLast(SpaceCraft.id("ship_pilot"), ModHud.gated(new ShipHudElement()));
		// Siège de commande d'une grille du monde : assis sans pilotage (monture invisible, aucun rendu).
		HudElementRegistry.addLast(SpaceCraft.id("world_seat"), ModHud.gated(new SeatHudElement()));
		EntityRendererRegistry.register(ModEntities.WORLD_SEAT, NoopRenderer::new);

		// Construction (P4) : cible des outils et touches, HUD à droite du réticule, aperçu fantôme de l'outil de construction.
		ConstructionClient.initialize();
		HudElementRegistry.attachElementAfter(VanillaHudElements.CROSSHAIR, SpaceCraft.id("construction"), ModHud.gated(new ConstructionHud()));
		LevelRenderEvents.COLLECT_SUBMITS.register(ConstructionGhostRenderer::collect);

		// Pressurisation (P7) : superposition de débogage des pièces (opérateurs abonnés). La ligne « pièce pressurisée x % » est
		// dans le HUD de combinaison (SuitHudElement), sous « Environnement ».
		ClientPlayNetworking.registerGlobalReceiver(RoomDebugPayload.TYPE, (payload, context) -> ClientRoomDebug.accept(payload));
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> ClientRoomDebug.clear());
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> ClientRoomDebug.clear());
		LevelRenderEvents.COLLECT_SUBMITS.register(RoomDebugRenderer::collect);
		LevelRenderEvents.BEFORE_GIZMOS.register(RoomDebugRenderer::labels);

		// Survie (P5) : combinaison (prédiction, touches J/X/Z, poussée envoyée en fin de tick), HUD, alertes et son du jetpack.
		ClientSuit.initialize();
		ClientTickEvents.START_CLIENT_TICK.register(SuitInputCollector::startTick);
		ClientTickEvents.END_CLIENT_TICK.register(SuitInputCollector::tick);
		// Tenue (SUIT_LOOK_DESIGN) : couche du modèle du joueur, retouche en cours, sons de visière ; après la combinaison, dont elle lit l'état.
		ClientSuitLooks.initialize();
		// Orientation libre en jetpack (P6, point 7) : mode et envoi en fin de tick, après les bascules de la combinaison ;
		// orientation des autres joueurs lissée en fin de tick du niveau.
		FreeOrientation.initialize();
		ClientTickEvents.END_CLIENT_TICK.register(FreeOrientation::tick);
		RemoteBodyOrientations.initialize();
		// Pose de vol au jetpack, avec ou sans tenue (SUIT_LOOK_DESIGN §5) : oubli des joueurs partis.
		JetpackPose.initialize();
		// Données de rendu du monde (vaisseau porteur, orientation libre) réservées à l'extraction du niveau (pas la poupée
		// de l'inventaire) ; la touche I ferme aussi les écrans de conteneur.
		LevelEntityExtraction.initialize();
		ModKeyMappings.registerScreenKeys();
		// Onglets de l'inventaire (docs/SOCIAL_DESIGN.md) : barre « Inventaire | GPS | Groupe », écrans, raccourcis facultatifs.
		InventoryTabs.initialize();
		// Plans à l'hôtel des ventes (P9_DESIGN §9.9) : aperçu 3D d'un plan dans un panneau à droite des écrans de conteneur.
		com.spacecraft.client.preview.BlueprintPreviewClient.initialize();
		// Conteneurs cargo du même réseau, dans un panneau à gauche de l'écran de l'un d'eux.
		com.spacecraft.client.linked.LinkedContainersClient.initialize();
		net.fabricmc.fabric.api.client.rendering.v1.PictureInPictureRendererRegistry.register(
			context -> new com.spacecraft.client.preview.BlueprintPreviewPipRenderer());
		ClientGroup.initialize();
		ClientPersonalGps.initialize();
		InventoryTabs.setBadges(tab -> switch (tab) {
			case GROUP -> ClientGroup.badge();
			case GPS -> ClientPersonalGps.badge();
			case INVENTORY -> 0;
		});
		ClientTickEvents.END_CLIENT_TICK.register(SuitAlerts::tick);
		ClientTickEvents.END_CLIENT_TICK.register(JetpackSoundInstance::tick);
		HudElementRegistry.addLast(SpaceCraft.id("suit"), ModHud.gated(new SuitHudElement()));
		HudElementRegistry.addLast(SpaceCraft.id("suit_alerts"), ModHud.gated(new SuitAlerts()));

		// Espace II (P6b) : marqueurs GPS (sous le réticule), aperçu du champ des générateurs de gravité.
		ClientGps.initialize();
		HudElementRegistry.attachElementBefore(VanillaHudElements.CROSSHAIR, SpaceCraft.id("gps"), ModHud.gated(new GpsHudElement()));
		LevelRenderEvents.COLLECT_SUBMITS.register(GravityFieldOutlineRenderer::collect);
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> ArtificialGravityIndex.retain(level));

		// Interactions entre grilles (P8, lot B) : groupes amarrés (pose des membres dérivée de leur repère).
		ClientDocking.initialize();
		// Scission et fusion (P8, lot C) : indices de continuité visuelle (point d'accroche C8, lot G).
		ClientShipTopology.initialize();
		// Prédiction du vaisseau piloté (P8, lot E) : modèle de vol reçu, source de pose « prédiction ».
		ClientShipPrediction.initialize();
		// Roues des vaisseaux (WHEELS_DESIGN, lot R3) : roues reçues, état visuel avancé après les poses (rendu par WheelPartRenderer).
		ClientWheels.initialize();
		// Effets de poussée (THRUSTER_EFFECTS_DESIGN) : poussée des poses et propulseurs muets, lissage après les poses.
		ClientThrust.initialize();
		// Sons des propulseurs (THRUSTER_SOUNDS_DESIGN) : nettoyage aux connexions et changements de niveau ; tick après ClientThrust.
		ThrusterSounds.initialize();
		// Porte de hangar à caisson : départ, course et arrivée enchaînés d'après l'annonce du serveur.
		ShutterSounds.initialize();
		// Connecteur en mode Éjecter : quelques objets sortent du port, chez le client seulement.
		EjectedItems.initialize();
		// Panaches (ionique, hydrogène), hélices tournantes (atmosphérique), masque de profondeur rendu après la passe translucide.
		ThrusterEffects.initialize();
		// Logique (P9, lot 2) : écrans des blocs logiques, terminal de grille (K), barre d'outils des postes (HUD, chiffres).
		ClientLogic.initialize();
		// Projecteur de plans (P9, lot 5) : écran, projections reçues, hologrammes, visée des cases projetées, HUD, infobulle.
		ClientBlueprints.initialize();
		// Sous-grilles mécaniques (P9, lot 1) : valeurs des articulations (composées par ClientDocking), tube des pistons.
		ClientJoints.initialize();
		ShipPartRenderers.register(new PistonTubeRenderer());
		// Roues (WHEELS_DESIGN, lot R1) : jambe et roue d'une suspension posée dans le monde (la roue d'un vaisseau : lot R3).
		BlockEntityRenderers.register(ModBlockEntities.WHEEL_SUSPENSION, context -> new WheelSuspensionRenderer());
		// Roues des vaisseaux (lot R3) : jambe et roue de chaque suspension à bord, compression, braquage et roulement de ClientWheels.
		ShipPartRenderers.register(new WheelPartRenderer());
		// Bloc programmable (P9, lot 6) : éditeur de programme, source reçue du serveur.
		ClientPrograms.initialize();
		// Écrans des programmes (SCREENS_DESIGN) : pages reçues, texte dessiné dans le monde et à bord.
		ClientScreens.initialize();
		// Armes (P9, lot 4) : traceurs, têtes de tourelle (monde et à bord), missiles.
		ClientWeapons.initialize();
		// Bouclier et champs de force (SHIELD_FIELD_DESIGN) : coque et cœur des générateurs, voiles et passages.
		ShieldClient.initialize();
		ForceFieldClient.initialize();
		// Pluie et neige sous les vaisseaux (M19, M20) : listes oubliées à la déconnexion et au changement de niveau.
		ClientRainShelter.initialize();
		// Espace III (P6c, étapes 7 à 9) : Terre reçue du serveur (disposition, carte), ciel de l'espace (Soleil et Terre : relevé
		// en fin d'extraction, dessin par le mixin M13c ou, en repli, au début de la passe principale), panneau de navigation.
		ClientEarth.initialize();
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(() -> {
			EarthTextures.release();
			GalaxySky.release();
		}));
		// Voie lactée (2026-10-15) : texture et tampons libérés hors de tout monde (la tâche postée à la déconnexion peut être jetée
		// par Minecraft#disconnect, qui vide la file des tâches) et à l'arrêt du client.
		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			if (client.level == null) {
				GalaxySky.release();
			} else if (client.player != null && client.player.getY() > OrbitSettings.toSpaceY() - EarthTextures.SUN_LEAD) {
				// Soleil dessiné d'avance (fil de fond) pendant la montée ; à une arrivée soudaine, le ciel de l'espace le demande lui-même.
				EarthTextures.prepareSun();
			}
		});
		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> GalaxySky.release());
		// Pipelines du ciel de l'espace précompilés avec ceux de vanilla, au chargement des ressources (qui suit cette initialisation).
		SpaceSkyRenderer.registerPipelines();
		LevelRenderEvents.END_EXTRACTION.register(SpaceSkyState::extract);
		LevelRenderEvents.START_MAIN.register(context -> SpaceSkyRenderer.renderAtStartOfMainPass());
		HudElementRegistry.addLast(SpaceCraft.id("space_navigation"), ModHud.gated(new EarthHudElement()));
		// Espace III (P6c, étape 12) : fantômes de la tranche voisine (réception, files de poses après celles des vaisseaux, relais
		// au passage, dessin en fin d'extraction et dans COLLECT_SUBMITS). Les joueurs fantômes sont extraits hors de la fenêtre
		// d'extraction du niveau (LevelEntityExtraction, inscrite plus haut) : GhostPlayerRenderer la ferme lui-même, l'ordre de
		// ces deux inscriptions sur END_EXTRACTION n'est donc pas une condition.
		ClientGhosts.initialize();
		// Caméra (CAMERA_DESIGN, lot 5) : halo de la cible cachée à la troisième personne (visibilité à chaque fin de tick ; rendu
		// par le contour vanilla : M16, K6 et la géométrie de contour du vaisseau).
		CameraHalo.initialize();
		// Commande à distance (REMOTE_CONTROL_DESIGN, lot 4) : vue déportée et liste des drones reçues du serveur, panneau du drone
		// commandé (nom, distance sur portée, signal) en haut au centre.
		ClientRemoteNetworking.initialize();
		HudElementRegistry.addLast(SpaceCraft.id("remote_control"), ModHud.gated(new RemoteHud()));
		// Caméra (REMOTE_CONTROL_DESIGN, lot 6) : vue de caméra reçue du serveur (cadre, zoom, touches), et sa superposition (réticule,
		// panneau en haut à droite).
		ClientCameraView.initialize();
		HudElementRegistry.addLast(SpaceCraft.id("camera_view"), ModHud.gated(new CameraHud()));
	}
}
