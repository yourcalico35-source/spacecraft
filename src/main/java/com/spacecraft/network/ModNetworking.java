package com.spacecraft.network;

import com.spacecraft.network.payload.ActionListEditPayload;
import com.spacecraft.network.payload.BlockConfigPayload;
import com.spacecraft.network.payload.BlockScreenStatePayload;
import com.spacecraft.network.payload.BlockSettingsPayload;
import com.spacecraft.network.payload.BlockSettingsResultPayload;
import com.spacecraft.network.payload.BlueprintContentsPayload;
import com.spacecraft.network.payload.BlueprintFolderPayload;
import com.spacecraft.network.payload.BlueprintOpenLibraryPayload;
import com.spacecraft.network.payload.BlueprintPreviewHidePayload;
import com.spacecraft.network.payload.BlueprintPreviewShowPayload;
import com.spacecraft.network.payload.BlueprintSavePayload;
import com.spacecraft.network.payload.BlueprintUploadPayload;
import com.spacecraft.network.payload.BodyOrientationPayload;
import com.spacecraft.network.payload.ButtonLabelsPayload;
import com.spacecraft.network.payload.CameraListPayload;
import com.spacecraft.network.payload.CameraViewPayload;
import com.spacecraft.network.payload.CameraViewRequestPayload;
import com.spacecraft.network.payload.ConnectorEjectPayload;
import com.spacecraft.network.payload.ConstructionInfoPayload;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.network.payload.ConstructionShortcutPayload;
import com.spacecraft.network.payload.EarthLayoutPayload;
import com.spacecraft.network.payload.EarthMapPayload;
import com.spacecraft.network.payload.EntityShipAttachPayload;
import com.spacecraft.network.payload.GhostPlayerLookPayload;
import com.spacecraft.network.payload.GhostPlayerPayload;
import com.spacecraft.network.payload.GhostRemovePayload;
import com.spacecraft.network.payload.GhostShipContentsPayload;
import com.spacecraft.network.payload.GhostShipDeltaPayload;
import com.spacecraft.network.payload.GhostShipPosePayload;
import com.spacecraft.network.payload.GpsMarkersPayload;
import com.spacecraft.network.payload.GpsPointCreatePayload;
import com.spacecraft.network.payload.GpsPointDeletePayload;
import com.spacecraft.network.payload.GpsPointUpdatePayload;
import com.spacecraft.network.payload.GpsShareAnswerPayload;
import com.spacecraft.network.payload.GpsShareSendPayload;
import com.spacecraft.network.payload.GridInfoPayload;
import com.spacecraft.network.payload.GridTerminalPayload;
import com.spacecraft.network.payload.GroupActionPayload;
import com.spacecraft.network.payload.GroupStatePayload;
import com.spacecraft.network.payload.LinkedContainersPayload;
import com.spacecraft.network.payload.OpenLinkedContainerPayload;
import com.spacecraft.network.payload.PaintGunSelectPayload;
import com.spacecraft.network.payload.PersonalGpsStatePayload;
import com.spacecraft.network.payload.PilotInputPayload;
import com.spacecraft.network.payload.PilotStatusPayload;
import com.spacecraft.network.payload.ProgramSourcePayload;
import com.spacecraft.network.payload.ProjectionLayersAnswerPayload;
import com.spacecraft.network.payload.ProjectionLayersRequestPayload;
import com.spacecraft.network.payload.ProjectionPayload;
import com.spacecraft.network.payload.RemoteListPayload;
import com.spacecraft.network.payload.RemoteRequestPayload;
import com.spacecraft.network.payload.RemoteViewPayload;
import com.spacecraft.network.payload.RoomDebugPayload;
import com.spacecraft.network.payload.ScreenPagesPayload;
import com.spacecraft.network.payload.SeatFirePayload;
import com.spacecraft.network.payload.SeatToolbarPayload;
import com.spacecraft.network.payload.SetSuitLookPayload;
import com.spacecraft.network.payload.ShipAttachStatePayload;
import com.spacecraft.network.payload.ShipBlockDeltaPayload;
import com.spacecraft.network.payload.ShipBreakProgressPayload;
import com.spacecraft.network.payload.ShipClusterPayload;
import com.spacecraft.network.payload.ShipContentsPayload;
import com.spacecraft.network.payload.ShipFlightModelPayload;
import com.spacecraft.network.payload.ShipGravityFieldsPayload;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.network.payload.ShipJointValuesPayload;
import com.spacecraft.network.payload.ShipLocalMovePayload;
import com.spacecraft.network.payload.ShipMergePayload;
import com.spacecraft.network.payload.ShipPosePayload;
import com.spacecraft.network.payload.ShipSeatsPayload;
import com.spacecraft.network.payload.ShipSplitPayload;
import com.spacecraft.network.payload.ShipThrusterMutesPayload;
import com.spacecraft.network.payload.ShipViewPayload;
import com.spacecraft.network.payload.ShipWheelWarmStartPayload;
import com.spacecraft.network.payload.ShipWheelsPayload;
import com.spacecraft.network.payload.ShutterMovePayload;
import com.spacecraft.network.payload.SocialNoticePayload;
import com.spacecraft.network.payload.SuitControlPayload;
import com.spacecraft.network.payload.SuitLookRefusedPayload;
import com.spacecraft.network.payload.TerminalActionPayload;
import com.spacecraft.network.payload.TerminalEditPayload;
import com.spacecraft.network.payload.TerminalGroupsPayload;
import com.spacecraft.network.payload.TerminalOpenPayload;
import com.spacecraft.network.payload.TerminalPowerPayload;
import com.spacecraft.network.payload.TerminalUsagePayload;
import com.spacecraft.network.payload.ToolTargetPayload;
import com.spacecraft.network.payload.ToolbarTriggerPayload;
import com.spacecraft.network.payload.TransmitterConfigPayload;
import com.spacecraft.network.payload.TurretStatePayload;
import com.spacecraft.network.payload.VersionCheckPayload;
import com.spacecraft.network.payload.WeaponFirePayload;
import com.spacecraft.network.payload.WorldPaintDeltaPayload;
import com.spacecraft.shield.ShieldPayloads;
import com.spacecraft.ship.attach.ServerShipAttachments;

/**
 * Enregistrement des payloads (commun) et du suivi des vaisseaux. Les récepteurs client sont dans le source set client.
 * <p>Tout payload s'enregistre par {@link PayloadManifest} (jamais {@code PayloadTypeRegistry} directement) : ses types entrent
 * dans l'empreinte de compatibilité du contrôle de version. Format d'un paquet changé sans changer son id : augmenter
 * {@link VersionCheck#PROTOCOL_VERSION}.
 */
public final class ModNetworking {
	private ModNetworking() {
	}

	public static void initialize() {
		// Contrôle de version (phase de configuration, dans les deux sens) : empreinte de compatibilité et build (ServerVersionCheck).
		PayloadManifest.CLIENTBOUND_CONFIGURATION.register(VersionCheckPayload.TYPE, VersionCheckPayload.CODEC);
		PayloadManifest.SERVERBOUND_CONFIGURATION.register(VersionCheckPayload.TYPE, VersionCheckPayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(GridInfoPayload.TYPE, GridInfoPayload.STREAM_CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.registerLarge(ShipContentsPayload.TYPE, ShipContentsPayload.CODEC, ShipContentsPayload.MAX_SIZE);
		PayloadManifest.CLIENTBOUND_PLAY.register(ShipBlockDeltaPayload.TYPE, ShipBlockDeltaPayload.CODEC);
		// Peinture des blocs du monde (docs/PAINT_DESIGN.md) : changements d'un tick, par chunk.
		PayloadManifest.CLIENTBOUND_PLAY.register(WorldPaintDeltaPayload.TYPE, WorldPaintDeltaPayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(ShipPosePayload.TYPE, ShipPosePayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(ShipSeatsPayload.TYPE, ShipSeatsPayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(PilotStatusPayload.TYPE, PilotStatusPayload.CODEC);
		PayloadManifest.SERVERBOUND_PLAY.register(PilotInputPayload.TYPE, PilotInputPayload.CODEC);
		PayloadManifest.SERVERBOUND_PLAY.register(ShipInteractPayload.TYPE, ShipInteractPayload.CODEC);
		// Vie à bord (P3) : position locale des joueurs attachés, décisions du serveur, état vu par les autres joueurs.
		PayloadManifest.SERVERBOUND_PLAY.register(ShipLocalMovePayload.TYPE, ShipLocalMovePayload.CODEC);
		// Joueur non attaché : pose vue des vaisseaux proches, rejouée par le serveur face aux coques en mouvement (1.H2, sixième passage).
		PayloadManifest.SERVERBOUND_PLAY.register(ShipViewPayload.TYPE, ShipViewPayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(ShipAttachStatePayload.TYPE, ShipAttachStatePayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(EntityShipAttachPayload.TYPE, EntityShipAttachPayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(ShipBreakProgressPayload.TYPE, ShipBreakProgressPayload.CODEC);
		// Construction (P4) : cible des outils, détail du bloc visé, sélection de l'outil de construction.
		PayloadManifest.SERVERBOUND_PLAY.register(ToolTargetPayload.TYPE, ToolTargetPayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(ConstructionInfoPayload.TYPE, ConstructionInfoPayload.CODEC);
		PayloadManifest.SERVERBOUND_PLAY.register(ConstructionSelectPayload.TYPE, ConstructionSelectPayload.CODEC);
		// Réglage du pistolet à peinture tenu (écran de la touche B), validé par le serveur.
		PayloadManifest.SERVERBOUND_PLAY.register(PaintGunSelectPayload.TYPE, PaintGunSelectPayload.CODEC);
		// Raccourcis de construction de la barre d'action (palette G) : création, déplacement, suppression, validés par le serveur.
		PayloadManifest.SERVERBOUND_PLAY.register(ConstructionShortcutPayload.TYPE, ConstructionShortcutPayload.CODEC);
		// Pressurisation (P7) : superposition de débogage des pièces, aux opérateurs abonnés (16 pièces × 4 096 cases au plus).
		PayloadManifest.CLIENTBOUND_PLAY.registerLarge(RoomDebugPayload.TYPE, RoomDebugPayload.CODEC, 1 << 20);
		// Survie (P5) : bascules de la combinaison et poussée du jetpack ; l'état revient par l'attachement synchronisé.
		PayloadManifest.SERVERBOUND_PLAY.register(SuitControlPayload.TYPE, SuitControlPayload.CODEC);
		// Tenue (SUIT_LOOK_DESIGN) : changement demandé à une salle médicale, et refus ; la tenue revient par l'attachement synchronisé.
		PayloadManifest.SERVERBOUND_PLAY.register(SetSuitLookPayload.TYPE, SetSuitLookPayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(SuitLookRefusedPayload.TYPE, SuitLookRefusedPayload.CODEC);
		// Orientation libre en jetpack (P6, point 7) : orientation du corps, rediffusée aux autres par un attachement synchronisé.
		PayloadManifest.SERVERBOUND_PLAY.register(BodyOrientationPayload.TYPE, BodyOrientationPayload.CODEC);
		// Espace II (P6b) : champs de gravité à bord, marqueurs GPS, réglages des émetteurs.
		PayloadManifest.CLIENTBOUND_PLAY.register(ShipGravityFieldsPayload.TYPE, ShipGravityFieldsPayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(GpsMarkersPayload.TYPE, GpsMarkersPayload.CODEC);
		PayloadManifest.SERVERBOUND_PLAY.register(TransmitterConfigPayload.TYPE, TransmitterConfigPayload.CODEC);
		// Interactions entre grilles (P8, lot B) : composition des groupes amarrés (poses dérivées du repère côté client).
		PayloadManifest.CLIENTBOUND_PLAY.register(ShipClusterPayload.TYPE, ShipClusterPayload.CODEC);
		// Scission et fusion (P8, lot C) : indices de maillage pour la continuité visuelle (morceau, absorbé).
		PayloadManifest.CLIENTBOUND_PLAY.register(ShipSplitPayload.TYPE, ShipSplitPayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(ShipMergePayload.TYPE, ShipMergePayload.CODEC);
		// Prédiction du vaisseau piloté (P8, lot E) : modèle de vol, au seul pilote aux commandes.
		PayloadManifest.CLIENTBOUND_PLAY.register(ShipFlightModelPayload.TYPE, ShipFlightModelPayload.CODEC);
		// Roues des vaisseaux (WHEELS_DESIGN, lot R3) : rendu et jeu de roues prédit du pilote.
		PayloadManifest.CLIENTBOUND_PLAY.register(ShipWheelsPayload.TYPE, ShipWheelsPayload.CODEC);
		// Démarrage à chaud des roues du vaisseau piloté, à chaque tick, au seul pilote qui numérote ses entrées (rebasage exact).
		PayloadManifest.CLIENTBOUND_PLAY.register(ShipWheelWarmStartPayload.TYPE, ShipWheelWarmStartPayload.CODEC);
		// Effets de poussée (THRUSTER_EFFECTS_DESIGN §3.2) : propulseurs muets et bridés d'un vaisseau, aux joueurs qui le suivent.
		PayloadManifest.CLIENTBOUND_PLAY.register(ShipThrusterMutesPayload.TYPE, ShipThrusterMutesPayload.CODEC);
		// Fonctions avancées (P9, lot S) : configuration générique des blocs (réglage validé côté serveur, état de l'écran).
		PayloadManifest.SERVERBOUND_PLAY.register(BlockConfigPayload.TYPE, BlockConfigPayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(BlockScreenStatePayload.TYPE, BlockScreenStatePayload.CODEC);
		// Report des réglages d'un bloc (2026-12-22) : copier, coller, appliquer à tous ; résultat au seul demandeur.
		PayloadManifest.SERVERBOUND_PLAY.register(BlockSettingsPayload.TYPE, BlockSettingsPayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(BlockSettingsResultPayload.TYPE, BlockSettingsResultPayload.CODEC);
		// Logique (P9, lot 2) : terminal de grille, éditeur de listes d'actions, barre d'outils des postes.
		PayloadManifest.SERVERBOUND_PLAY.register(TerminalOpenPayload.TYPE, TerminalOpenPayload.CODEC);
		PayloadManifest.SERVERBOUND_PLAY.register(TerminalEditPayload.TYPE, TerminalEditPayload.CODEC);
		PayloadManifest.SERVERBOUND_PLAY.register(TerminalGroupsPayload.TYPE, TerminalGroupsPayload.CODEC);
		PayloadManifest.SERVERBOUND_PLAY.register(TerminalPowerPayload.TYPE, TerminalPowerPayload.CODEC);
		PayloadManifest.SERVERBOUND_PLAY.register(TerminalActionPayload.TYPE, TerminalActionPayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.registerLarge(GridTerminalPayload.TYPE, GridTerminalPayload.CODEC, GridTerminalPayload.MAX_SIZE);
		PayloadManifest.CLIENTBOUND_PLAY.registerLarge(TerminalUsagePayload.TYPE, TerminalUsagePayload.CODEC, TerminalUsagePayload.MAX_SIZE);
		PayloadManifest.SERVERBOUND_PLAY.register(ActionListEditPayload.TYPE, ActionListEditPayload.CODEC);
		PayloadManifest.SERVERBOUND_PLAY.register(ToolbarTriggerPayload.TYPE, ToolbarTriggerPayload.CODEC);
		// Gâchette d'un siège de la grille du monde (sans entrée de pilote).
		PayloadManifest.SERVERBOUND_PLAY.register(SeatFirePayload.TYPE, SeatFirePayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(SeatToolbarPayload.TYPE, SeatToolbarPayload.CODEC);
		// Panneau de boutons : libellés du panneau visé (demande du client, réponse du serveur).
		PayloadManifest.SERVERBOUND_PLAY.register(ButtonLabelsPayload.TYPE, ButtonLabelsPayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(ButtonLabelsPayload.TYPE, ButtonLabelsPayload.CODEC);
		// Projecteur de plans (P9, lot 5) : projections proches, contenu des plans (une fois par joueur et par plan).
		PayloadManifest.CLIENTBOUND_PLAY.register(ProjectionPayload.TYPE, ProjectionPayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.registerLarge(BlueprintContentsPayload.TYPE, BlueprintContentsPayload.CODEC,
			BlueprintContentsPayload.MAX_SIZE);
		// Couches montrées d'une projection (P9_DESIGN §9.11) : demande d'un joueur, réponse ; le réglage revient dans ProjectionPayload.
		PayloadManifest.SERVERBOUND_PLAY.register(ProjectionLayersRequestPayload.TYPE, ProjectionLayersRequestPayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(ProjectionLayersAnswerPayload.TYPE, ProjectionLayersAnswerPayload.CODEC);
		// Bibliothèque globale des plans (2026-10-29) : ouvrir le dossier des plans (hôte d'une partie solo seulement).
		PayloadManifest.CLIENTBOUND_PLAY.register(BlueprintFolderPayload.TYPE, BlueprintFolderPayload.CODEC);
		// Bibliothèque côté client (2026-12-05) : plan à enregistrer sur le PC (capture, download), plan envoyé depuis le PC (objet
		// vierge ou projecteur), ouverture de l'écran « Bibliothèque ». Les deux transferts sont de grands paquets (256 Kio au plus).
		PayloadManifest.CLIENTBOUND_PLAY.registerLarge(BlueprintSavePayload.TYPE, BlueprintSavePayload.CODEC, BlueprintSavePayload.MAX_SIZE);
		PayloadManifest.SERVERBOUND_PLAY.registerLarge(BlueprintUploadPayload.TYPE, BlueprintUploadPayload.CODEC, BlueprintUploadPayload.MAX_SIZE);
		PayloadManifest.CLIENTBOUND_PLAY.register(BlueprintOpenLibraryPayload.TYPE, BlueprintOpenLibraryPayload.CODEC);
		// Plans à l'hôtel des ventes (P9_DESIGN §9.9) : aperçu 3D du plan d'une case du conteneur ouvert, et son retrait. Serveur vers
		// client seulement : le client ne demande rien.
		PayloadManifest.CLIENTBOUND_PLAY.registerLarge(BlueprintPreviewShowPayload.TYPE, BlueprintPreviewShowPayload.CODEC,
			BlueprintPreviewShowPayload.MAX_SIZE);
		PayloadManifest.CLIENTBOUND_PLAY.register(BlueprintPreviewHidePayload.TYPE, BlueprintPreviewHidePayload.CODEC);
		// Sous-grilles mécaniques (P9, lot 1) : valeurs des articulations (la structure part dans ShipClusterPayload v2).
		PayloadManifest.CLIENTBOUND_PLAY.register(ShipJointValuesPayload.TYPE, ShipJointValuesPayload.CODEC);
		// Bloc programmable (P9, lot 6) : source enregistrée par l'éditeur, et renvoyée à l'éditeur ouvert.
		PayloadManifest.SERVERBOUND_PLAY.register(ProgramSourcePayload.TYPE, ProgramSourcePayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(ProgramSourcePayload.TYPE, ProgramSourcePayload.CODEC);
		// Écrans (SCREENS_DESIGN) : pages des écrans proches, du serveur au client seulement ; un client n'écrit jamais sur un écran.
		PayloadManifest.CLIENTBOUND_PLAY.register(ScreenPagesPayload.TYPE, ScreenPagesPayload.CODEC);
		// Armes (P9, lot 4) : tirs du tick (traceurs), orientation des têtes de tourelle.
		PayloadManifest.CLIENTBOUND_PLAY.register(WeaponFirePayload.TYPE, WeaponFirePayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(TurretStatePayload.TYPE, TurretStatePayload.CODEC);
		// Porte à caisson : départ d'une course, dont le client enchaîne les sons (docs/BLOCK_SOUNDS_DESIGN.md §7).
		PayloadManifest.CLIENTBOUND_PLAY.register(ShutterMovePayload.TYPE, ShutterMovePayload.CODEC);
		// Bouclier (docs/SHIELD_FIELD_DESIGN.md) : charge et phase, puis coups encaissés, aux joueurs qui suivent le vaisseau.
		PayloadManifest.CLIENTBOUND_PLAY.register(ShieldPayloads.State.TYPE, ShieldPayloads.State.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(ShieldPayloads.Hit.TYPE, ShieldPayloads.Hit.CODEC);
		// Connecteur en mode Éjecter : quelques objets à montrer à la sortie du port (P8_DESIGN §5.7 bis).
		PayloadManifest.CLIENTBOUND_PLAY.register(ConnectorEjectPayload.TYPE, ConnectorEjectPayload.CODEC);
		// Terre (P6c, étape 7) : disposition (ancre comprise) et carte des biomes compressée (2 Mio au plus).
		PayloadManifest.CLIENTBOUND_PLAY.register(EarthLayoutPayload.TYPE, EarthLayoutPayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.registerLarge(EarthMapPayload.TYPE, EarthMapPayload.CODEC, EarthMapPayload.MAX_SIZE);
		// Fantômes de la tranche voisine (P6c, étape 12) : indexés par UUID (un fantôme n'est pas une entité du client).
		PayloadManifest.CLIENTBOUND_PLAY.registerLarge(GhostShipContentsPayload.TYPE, GhostShipContentsPayload.CODEC,
			GhostShipContentsPayload.MAX_SIZE);
		PayloadManifest.CLIENTBOUND_PLAY.register(GhostShipDeltaPayload.TYPE, GhostShipDeltaPayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(GhostShipPosePayload.TYPE, GhostShipPosePayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(GhostPlayerPayload.TYPE, GhostPlayerPayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(GhostRemovePayload.TYPE, GhostRemovePayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(GhostPlayerLookPayload.TYPE, GhostPlayerLookPayload.CODEC);
		// Groupes de joueurs (docs/SOCIAL_DESIGN.md §4) : actions de l'écran « Groupe », état renvoyé au joueur.
		PayloadManifest.SERVERBOUND_PLAY.register(GroupActionPayload.TYPE, GroupActionPayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(GroupStatePayload.TYPE, GroupStatePayload.CODEC);
		// Avis des onglets Groupe et GPS (petit paquet : un refus n'entraîne jamais d'instantané complet).
		PayloadManifest.CLIENTBOUND_PLAY.register(SocialNoticePayload.TYPE, SocialNoticePayload.CODEC);
		// Points GPS personnels (docs/SOCIAL_DESIGN.md §4) : création, modification, suppression ; instantané au seul propriétaire.
		PayloadManifest.SERVERBOUND_PLAY.register(GpsPointCreatePayload.TYPE, GpsPointCreatePayload.CODEC);
		PayloadManifest.SERVERBOUND_PLAY.register(GpsPointUpdatePayload.TYPE, GpsPointUpdatePayload.CODEC);
		PayloadManifest.SERVERBOUND_PLAY.register(GpsPointDeletePayload.TYPE, GpsPointDeletePayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(PersonalGpsStatePayload.TYPE, PersonalGpsStatePayload.CODEC);
		PayloadManifest.SERVERBOUND_PLAY.register(GpsShareSendPayload.TYPE, GpsShareSendPayload.CODEC);
		PayloadManifest.SERVERBOUND_PLAY.register(GpsShareAnswerPayload.TYPE, GpsShareAnswerPayload.CODEC);
		// Commande à distance (REMOTE_CONTROL_DESIGN, lot 2) : prise en main ou fin demandée ; début et fin de la session au client.
		PayloadManifest.SERVERBOUND_PLAY.register(RemoteRequestPayload.TYPE, RemoteRequestPayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(RemoteViewPayload.TYPE, RemoteViewPayload.CODEC);
		// Lot 3 : liste des drones joignables (réponse à la demande LIST).
		PayloadManifest.CLIENTBOUND_PLAY.register(RemoteListPayload.TYPE, RemoteListPayload.CODEC);
		// Lot 6 : vues de caméra (ouverture, parcours, sortie, verrouillage) ; début, état et fin de la vue au client.
		PayloadManifest.SERVERBOUND_PLAY.register(CameraViewRequestPayload.TYPE, CameraViewRequestPayload.CODEC);
		PayloadManifest.CLIENTBOUND_PLAY.register(CameraViewPayload.TYPE, CameraViewPayload.CODEC);
		// Lot 6B : liste des caméras visibles, locales et liées par antenne (réponse à LIST, et à JOIN d'une station hors zone).
		PayloadManifest.CLIENTBOUND_PLAY.register(CameraListPayload.TYPE, CameraListPayload.CODEC);
		// Conteneurs reliés (2026-12-24) : liste du réseau du conteneur ouvert, et passage à un autre conteneur de cette liste.
		PayloadManifest.CLIENTBOUND_PLAY.register(LinkedContainersPayload.TYPE, LinkedContainersPayload.CODEC);
		PayloadManifest.SERVERBOUND_PLAY.register(OpenLinkedContainerPayload.TYPE, OpenLinkedContainerPayload.CODEC);
		ServerVersionCheck.register();
		ShipServerHandlers.register();
		RemoteServerHandlers.register();
		ConstructionServerHandlers.register();
		ServerShipAttachments.register();
		// Début du suivi d'un vaisseau : contenu complet (encodage partagé par version, envois limités par couple joueur-vaisseau :
		// audit de sécurité du 2026-12-05, 5.C1), puis pose, postes et autres états de suivi.
		ShipContentsSync.initialize();
	}
}
