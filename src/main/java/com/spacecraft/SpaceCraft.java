package com.spacecraft;

import com.spacecraft.access.AccessRules;
import com.spacecraft.access.ContainerOwnership;
import com.spacecraft.blueprint.BlueprintBootstrap;
import com.spacecraft.combat.WeaponService;
import com.spacecraft.command.ConfigCommands;
import com.spacecraft.command.ConstructionCommands;
import com.spacecraft.command.EarthCommands;
import com.spacecraft.command.GhostCommands;
import com.spacecraft.command.GroupCommands;
import com.spacecraft.command.OwnerCommands;
import com.spacecraft.command.OrbitCommands;
import com.spacecraft.command.PaintCommands;
import com.spacecraft.command.PressureCommands;
import com.spacecraft.command.RemoteCommands;
import com.spacecraft.command.ShipCommands;
import com.spacecraft.command.ShipLimitCommands;
import com.spacecraft.command.SpaceCommands;
import com.spacecraft.command.SpaceCraftCommands;
import com.spacecraft.command.SurvivalCommands;
import com.spacecraft.config.ServerConfigData;
import com.spacecraft.content.VanillaBlastResistance;
import com.spacecraft.content.block.ReliefLight;
import com.spacecraft.content.item.HandDrill;
import com.spacecraft.content.menu.CarriedStacks;
import com.spacecraft.content.menu.linked.LinkedContainers;
import com.spacecraft.gps.GpsService;
import com.spacecraft.gps.personal.GpsShares;
import com.spacecraft.gps.personal.PersonalGpsService;
import com.spacecraft.group.GroupService;
import com.spacecraft.grid.construction.GridDamage;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.program.ProgramService;
import com.spacecraft.logic.LogicBootstrap;
import com.spacecraft.network.LocalVersion;
import com.spacecraft.network.ModNetworking;
import com.spacecraft.paint.LegacyPainter;
import com.spacecraft.paint.WorldPaintStore;
import com.spacecraft.pressure.PressureService;
import com.spacecraft.projectile.ProjectileServices;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModCreativeTabs;
import com.spacecraft.registry.ModDataComponents;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.registry.ModItems;
import com.spacecraft.registry.ModMenus;
import com.spacecraft.registry.ModParticles;
import com.spacecraft.registry.ModRecipes;
import com.spacecraft.registry.ModSounds;
import com.spacecraft.registry.ModWorldgen;
import com.spacecraft.remote.AntennaLink;
import com.spacecraft.remote.RemotePreload;
import com.spacecraft.remote.RemoteSessions;
import com.spacecraft.remote.RemoteView;
import com.spacecraft.remote.autopilot.AutopilotActions;
import com.spacecraft.remote.autopilot.AutopilotTarget;
import com.spacecraft.remote.camera.CameraActions;
import com.spacecraft.remote.camera.CameraDirectory;
import com.spacecraft.remote.camera.CameraScan;
import com.spacecraft.remote.camera.CameraViewTicket;
import com.spacecraft.remote.camera.CameraViews;
import com.spacecraft.seat.WorldSeatEntity;
import com.spacecraft.shield.LegacyShieldAddon;
import com.spacecraft.shield.ShieldSound;
import com.spacecraft.ship.Occupancy;
import com.spacecraft.ship.ShipChunkTicket;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.ShipSaves;
import com.spacecraft.ship.assembly.MergeService;
import com.spacecraft.ship.assembly.ShipSplitter;
import com.spacecraft.ship.collision.ContactSolver;
import com.spacecraft.ship.collision.ShipImpactListener;
import com.spacecraft.ship.control.ShipController;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.joint.JointActions;
import com.spacecraft.ship.limit.GridDeletion;
import com.spacecraft.ship.limit.ShipLimits;
import com.spacecraft.ship.wheel.WheelActions;
import com.spacecraft.ship.wheel.WheelService;
import com.spacecraft.ship.joint.JointService;
import com.spacecraft.ship.physics.GravityForce;
import com.spacecraft.ship.physics.ShipForces;
import com.spacecraft.ship.physics.world.ShipPhysicsWorld;
import com.spacecraft.space.SpaceDimensions;
import com.spacecraft.space.VoidDrift;
import com.spacecraft.space.earth.EarthClearance;
import com.spacecraft.space.earth.EarthMapService;
import com.spacecraft.space.earth.SpaceLayoutData;
import com.spacecraft.space.gravity.ArtificialGravityIndex;
import com.spacecraft.space.orbit.OrbitTransitions;
import com.spacecraft.space.slice.ghost.SliceGhostService;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitTicker;
import com.spacecraft.survival.drift.DriftGuard;
import com.spacecraft.survival.impact.PlayerImpacts;
import com.spacecraft.survival.look.SuitLookService;
import com.spacecraft.survival.orientation.ServerBodyOrientation;
import com.spacecraft.survival.respawn.RespawnService;
import com.spacecraft.tools.ShipTools;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLevelEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class SpaceCraft implements ModInitializer {
	public static final String MOD_ID = "spacecraft";
	public static final Logger LOGGER = LoggerFactory.getLogger(MOD_ID);

	public static Identifier id(String path) {
		return Identifier.fromNamespaceAndPath(MOD_ID, path);
	}

	@Override
	public void onInitialize() {
		// Ordre : composants de données, blocs (et leurs BlockItem), items, block entities, menus et entités qui les
		// référencent, recettes, onglet créatif, génération du monde et dimension espace, puis réseau, grilles, vaisseaux
		// et commandes.
		ModDataComponents.initialize();
		ModBlocks.initialize();
		// Formes d'armure : géométries orientées, voxels, profils et échantillons précalculés une fois (temps journalisé).
		com.spacecraft.content.block.armor.ArmorShapeBlock.warmUp();
		// Obsidienne, obsidienne pleureuse et coffre de l'Ender : résistance aux explosions de la pierre de l'End.
		VanillaBlastResistance.initialize();
		ModItems.initialize();
		ModBlockEntities.initialize();
		ModMenus.initialize();
		ModEntities.initialize();
		// Étincelles et braises des propulseurs (effets de poussée, émises côté client).
		ModParticles.initialize();
		// Sons des propulseurs (THRUSTER_SOUNDS_DESIGN §4.1) : registre synchronisé, joués côté client seulement.
		ModSounds.initialize();
		ModAttachments.initialize();
		ModRecipes.initialize();
		ModCreativeTabs.initialize();
		ModWorldgen.initialize();
		SpaceDimensions.initialize();
		ModNetworking.initialize();
		// Blocs en relief posés quand ils étaient des cubes pleins : lumière de leur case refaite au chargement du chunk.
		ReliefLight.initialize();
		StaticGridManager.init();
		// Pressurisation (P7) : après les grilles statiques, pour que les pièces soient refaites avant le tick des bouches.
		PressureService.init();
		registerShipIndex();
		// Sources de forces des vaisseaux (gravité, puis commandes de vol : propulseurs, amortisseurs, gyroscopes),
		// collisions avec le monde (résolues après l'intégration des vitesses) et tickets de chunks des vaisseaux.
		ShipForces.register(new GravityForce());
		ShipForces.register(new ShipController());
		// Roues (WHEELS_DESIGN, lot R2) : après le contrôleur de vol (commandes du tick, énergie, bornes d'accélération).
		ShipForces.register(new WheelService());
		ShipForces.setContactSolver(new ContactSolver());
		ShipImpactListener.register(ContactSolver::logImpacts);
		// Monde physique (P8) : physique des vaisseaux en fin de tick du niveau, avant la phase par défaut (dégâts, joueurs
		// attachés, combinaisons) ; phases de topologie (scission, fusion, amarrage) après elle.
		ShipPhysicsWorld.initialize();
		// Amarrage (P8, lot B) : connecteurs, patins sur un autre vaisseau, groupes rigides, réseaux partagés (phase d'amarrage).
		DockingService.initialize();
		// Scission et fusion (P8, lot C) : retraits de blocs notés, puis phase de topologie (scissions, fusions).
		ShipSplitter.initialize();
		MergeService.initialize();
		// Construction (P4) : dégâts des chocs de vaisseau, appliqués en fin de tick du niveau.
		GridDamage.register();
		ShipChunkTicket.initialize();
		// Garde de persistance (audit du 2026-12-05, lot F) : chunks où les vaisseaux sont sur disque, écritures immédiates.
		ShipSaves.initialize();
		// Transitions orbitales (P6b) : préchargement, file des passages en fin de tick serveur, joueurs seuls.
		OrbitTransitions.initialize();
		// GPS (P6b) : diffusion des marqueurs, réglages des émetteurs, purge du registre ; index de gravité artificielle.
		GpsService.initialize();
		// Points GPS personnels (docs/SOCIAL_DESIGN.md §3) : création, modification, suppression, instantané au propriétaire.
		PersonalGpsService.initialize();
		GpsShares.initialize();
		// Terre (P6c, étape 7) : ancre, carte des biomes (cache, calcul en arrière-plan) et envoi aux joueurs.
		EarthMapService.initialize();
		// Migration de la disposition de l'espace (P6c, étape 11 : purge GPS unique) ; sortie des entités prises dans la Terre.
		SpaceLayoutData.initialize();
		EarthClearance.initialize();
		// Vide des tranches (revue de P6c) : projectiles en vol libre en apesanteur, entités hors des bornes, retirés.
		VoidDrift.initialize();
		// Fantômes de la tranche voisine (P6c, étape 12) : fin de tick serveur, après les transitions (phase par défaut).
		SliceGhostService.initialize();
		ServerLevelEvents.UNLOAD.register((server, level) -> ArtificialGravityIndex.forget(level));
		// Survie spatiale (P5) : combinaison (réception des commandes, événements), puis son tick de fin de niveau.
		SuitService.initialize();
		SuitTicker.initialize();
		// Tenue (SUIT_LOOK_DESIGN) : changements demandés à une salle médicale, état visible des joueurs, reprise des tenues de l'addon.
		SuitLookService.initialize();
		// Chocs du personnage (COLLISION_DAMAGE.md §8) : après la combinaison (état du jetpack du tick).
		PlayerImpacts.initialize();
		// Élan en apesanteur (P5_DESIGN §15, R2) : oubli au départ et à l'arrêt ; ses contrôles viennent des mixins C3 et C32.
		DriftGuard.initialize();
		// Orientation libre en jetpack (P6, point 7) : réception, validation et diffusion, en fin de tick après la combinaison.
		ServerBodyOrientation.initialize();
		RespawnService.initialize();
		// Pile au curseur d'un joueur qui meurt : elle tombe avec le reste.
		CarriedStacks.initialize();
		// Conteneurs cargo du même réseau, montrés et ouverts depuis l'écran de l'un d'eux.
		LinkedContainers.initialize();
		// Fonctions avancées (P9, lot S) : actions et propriétés des blocs, file différée, configuration générique, constructions.
		LogicBootstrap.initialize();
		// Outils de vaisseau (P9, lot 3) : actions et propriétés de la foreuse, de la soudeuse et de la meuleuse.
		ShipTools.initialize();
		// Projecteur de plans (P9, lot 5) : bibliothèque, projections actives, synchronisation, propriétés, commandes.
		BlueprintBootstrap.initialize();
		// Sous-grilles mécaniques (P9, lot 1) : pas des articulations avant la physique, actions et propriétés des bases.
		JointService.initialize();
		JointActions.register();
		// Roues (WHEELS_DESIGN, lot R1) : actions et propriétés des suspensions, action de grille du frein à main.
		WheelActions.register();
		// Caméra (REMOTE_CONTROL_DESIGN, lot 6) : action « view » (vue de la caméra, joueurs seulement).
		CameraActions.register();
		// Commande à distance (REMOTE_CONTROL_DESIGN, lot 7) : action « attack » (mode cible du pilote automatique).
		AutopilotActions.register();
		// Mode cible (revue finale, IMP-1) : poseurs des stations et verdicts du tick oubliés à l'arrêt du serveur.
		AutopilotTarget.register();
		// Bloc programmable (P9, lot 6) : actions run, ordonnanceur des programmes, enregistrement des sources.
		ProgramService.initialize();
		// Réglages serveur gardés avec le monde (/spacecraft config) : relus avant les armes et les groupes qui les utilisent.
		ServerConfigData.initialize();
		ConfigCommands.initialize();
		// Limite de vaisseaux par joueur (méta LuckPerms, réglage ships.default_limit) : journal du démarrage, /spacecraft ship limit.
		ShipLimits.initialize();
		// Suppression, par un joueur, d'une grille de son compte : recherche des grilles déchargées, retrait étalé des bases.
		GridDeletion.initialize();
		ShipLimitCommands.initialize();
		// Peinture des blocs du monde (docs/PAINT_DESIGN.md) : changements diffusés en fin de tick.
		WorldPaintStore.initialize();
		LegacyPainter.initialize();
		// Bouclier et champ de force (docs/SHIELD_FIELD_DESIGN.md) : blocs des mondes faits avec l'ancien addon.
		LegacyShieldAddon.initialize();
		ShieldSound.initialize();
		PaintCommands.initialize();
		// Armes (P9, lot 4) : armes armées et projectiles en fin de tick du niveau, actions et propriétés, règles serveur.
		WeaponService.initialize();
		// Projectiles vanilla contre les coques (docs/PROJECTILES_DESIGN.md) : flèches plantées, arrivées des perles, élan hérité.
		ProjectileServices.initialize();
		// Casser oui, fouiller non (docs/OWNERSHIP.md) : un conteneur vanilla possédé ne s'ouvre qu'à son propriétaire et ses alliés.
		AccessRules.initialize();
		UseBlockCallback.EVENT.register(ContainerOwnership::onUseBlock);
		// Foreuse à main (client et serveur) : le clic droit sur un minerai lance le forage au lieu d'utiliser le bloc (minerai de
		// redstone), après les écouteurs de la phase par défaut (mods de protection).
		UseBlockCallback.EVENT.addPhaseOrdering(Event.DEFAULT_PHASE, HandDrill.USE_PHASE);
		UseBlockCallback.EVENT.register(HandDrill.USE_PHASE, HandDrill::onUseBlock);
		// Groupes de joueurs (docs/SOCIAL_DESIGN.md) : registre reflété en équipes vanilla, actions de l'écran, réconciliation.
		GroupService.initialize();
		GroupCommands.initialize();
		SpaceCraftCommands.initialize();
		OwnerCommands.initialize();
		ConstructionCommands.initialize();
		// Formes d'armure, lot 2 : conversion facultative des anciennes pentes (opérateurs).
		com.spacecraft.command.ArmorCommands.initialize();
		PressureCommands.initialize();
		// Commande à distance (REMOTE_CONTROL_DESIGN, lot 2) : liaison par antenne, sessions distantes, commandes de test.
		AntennaLink.initialize();
		RemoteSessions.initialize();
		RemoteView.initialize();
		// Lot 6 : vues de caméra (après les sessions : une vue ouverte depuis une session est contrôlée après elle au tick).
		CameraViews.initialize();
		CameraScan.initialize();
		CameraDirectory.initialize();
		CameraViewTicket.initialize();
		RemotePreload.initialize();
		RemoteCommands.initialize();
		CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) -> ShipCommands.register(dispatcher));
		CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) -> SpaceCommands.register(dispatcher));
		CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) -> OrbitCommands.register(dispatcher));
		CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) -> EarthCommands.register(dispatcher));
		CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) -> GhostCommands.register(dispatcher));
		CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) -> SurvivalCommands.register(dispatcher));
		// Contrôle de version : empreinte de compatibilité calculée une fois tout enregistré (blocs, registres, paquets), avant
		// toute connexion, et journalisée avec l'identité du build.
		LocalVersion.initialize();
		LOGGER.info("SpaceCraft initialise");
	}

	/**
	 * Une copie plus récente vient d'arriver : une copie d'époque inférieure du même vaisseau chargée dans un autre niveau
	 * est périmée (marquée, désindexée, retirée en fin de tick). Vrai si une copie a été remplacée.
	 */
	private static boolean discardOlderCopies(ShipEntity ship, ServerLevel level) {
		boolean replaced = false;
		for (ServerLevel other : level.getServer().getAllLevels()) {
			if (other != level && other.getEntity(ship.getUUID()) instanceof ShipEntity copy && copy != ship && !copy.isRemoved()
				&& copy.transitEpoch() < ship.transitEpoch()) {
				SpaceCraft.LOGGER.warn("Vaisseau {} : copie périmée (époque {}) encore chargée en {}, retirée au profit de celle de {} (époque {})",
					ship.getUUID(), copy.transitEpoch(), other.dimension().identifier(), level.dimension().identifier(), ship.transitEpoch());
				copy.markStaleCopy();
				ShipManager.onShipUnloaded(copy);
				OrbitTransitions.discardLater(copy);
				replaced = true;
			}
		}
		return replaced;
	}

	/** Index des vaisseaux chargés par niveau (requêtes spatiales sans passer par les sections d'entités). */
	private static void registerShipIndex() {
		ServerEntityEvents.ENTITY_LOAD.register((entity, level) -> {
			if (entity instanceof ShipEntity ship) {
				// Garde anti-duplication (P6b, époque de transit) : une copie périmée n'est pas indexée (ni collisions, ni
				// interactions, ni attache) et sera retirée en fin de tick, hors de ce rappel de chargement.
				if (!ShipRegistry.get(level.getServer()).acceptLoaded(ship)) {
					ShipRegistry registry = ShipRegistry.get(level.getServer());
					if (registry.absorbedEpoch(ship.getUUID()).isPresent()) {
						// Garde anti-duplication d'une fusion (P8, lot C) : copie d'avant son absorption par un autre vaisseau.
						SpaceCraft.LOGGER.warn("Vaisseau {} chargé en {} ({}) : copie d'avant sa fusion dans un autre vaisseau (époque {}), retirée",
							ship.getUUID(), ship.blockPosition().toShortString(), level.dimension().identifier(), ship.transitEpoch());
					} else {
						SpaceCraft.LOGGER.warn("Vaisseau {} chargé en {} ({}) : copie périmée (époque {} < {}), retirée", ship.getUUID(),
							ship.blockPosition().toShortString(), level.dimension().identifier(), ship.transitEpoch(), registry.transitEpoch(ship.getUUID()));
					}
					ship.markStaleCopy();
					OrbitTransitions.discardLater(ship);
					return;
				}
				// Copie plus ancienne retirée dans un autre niveau, ou dans celui-ci à son arrivée (M14, ShipRegistry#supersedeOlderCopy).
				boolean replaced = discardOlderCopies(ship, level) | ship.takeSupersededOlderCopy();
				ShipManager.onShipLoaded(ship);
				// Relu d'une sauvegarde : il est sur disque dans ce chunk (garde de persistance, lot F).
				ShipSaves.onLoaded(ship, replaced);
			} else if (entity instanceof ServerPlayer) {
				// Joueur qui arrive dans ce niveau : vaisseaux à joueur attaché à relever (AttachedShips, audit 5.H1).
				Occupancy.changed();
			}
		});
		ServerEntityEvents.ENTITY_UNLOAD.register((entity, level) -> {
			if (entity instanceof ShipEntity ship) {
				ShipManager.onShipUnloaded(ship);
			} else if (entity instanceof ServerPlayer) {
				// Joueur qui quitte ce niveau : vaisseaux à joueur attaché à relever (AttachedShips, audit 5.H1).
				Occupancy.changed();
			}
		});
		ServerLevelEvents.UNLOAD.register((server, level) -> ShipManager.forget(level));
		// Un pilote qui quitte la partie descend de son siège avant d'être sauvegardé : il réapparaîtra à la position
		// de sortie, et non dans le poste d'un vaisseau qui a pu bouger (ShipEntity#hasExactlyOnePlayerPassenger), ni sur la
		// monture d'un siège du monde (jamais sauvegardée).
		ServerPlayerEvents.LEAVE.register(player -> {
			if (player.getVehicle() instanceof ShipEntity || player.getVehicle() instanceof WorldSeatEntity) {
				player.stopRiding();
			}
		});
	}
}
