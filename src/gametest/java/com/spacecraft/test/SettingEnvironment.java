package com.spacecraft.test;

import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.spacecraft.SpaceCraft;
import com.spacecraft.access.AccessRules;
import com.spacecraft.blueprint.BlueprintSettings;
import com.spacecraft.combat.BlastJobs;
import com.spacecraft.combat.TerrainClaims;
import com.spacecraft.combat.ThrusterDamageSettings;
import com.spacecraft.combat.ThrusterFlames;
import com.spacecraft.combat.VanillaBlockDamage;
import com.spacecraft.combat.WeaponSettings;
import com.spacecraft.config.IntSetting;
import com.spacecraft.core.TestHooks;
import com.spacecraft.grid.construction.CollisionCraters;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.LogicSettings;
import com.spacecraft.logic.program.ProgramSettings;
import com.spacecraft.network.ShipContentsSync;
import com.spacecraft.pressure.PressureSettings;
import com.spacecraft.remote.RemoteSettings;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.dock.DockSettings;
import java.util.List;
import java.util.Map;
import net.minecraft.gametest.framework.TestEnvironmentDefinition;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Environnements de GameTest P6b qui changent un réglage global pour un lot isolé ({@code spacecraft-test:setting}) :
 * <ul>
 *   <li>{@code natural_gravity_off} : facteur de gravité naturelle nul partout (comme dans l'espace), pour voir la gravité
 *       artificielle seule ;</li>
 *   <li>{@code station_gravity} : le même, pour les entités et pour les vaisseaux : la gravité d'une station dans l'espace ;</li>
 *   <li>{@code solar_forced} : soleil imposé à (0,6 ; 0,8 ; 0) (53° au-dessus de l'horizon est) et gravité des vaisseaux
 *       coupée (ils restent où on les pose) ;</li>
 *   <li>{@code solar_below_horizon} : soleil imposé à (0,96 ; −0,28 ; 0), 16° sous l'horizon est (règle d'horizon des
 *       panneaux), et gravité des vaisseaux coupée ;</li>
 *   <li>{@code solar_below_horizon_space} : le même soleil, rasant pour que le rayon d'un panneau du Nether posé à y = 230 passe
 *       au-dessus du plafond de bedrock, avec les tranches et la Terre de test d'{@code earth_shadow} : le Nether, qui joue une
 *       tranche de l'espace, voit le soleil ;</li>
 *   <li>{@code orbit_nether} : transferts directs vers le Nether (le serveur de test n'a pas l'espace) ; le Nether joue
 *       l'Overworld d'arrivée d'une rentrée, mais sans tranche 0 il n'y a aucune transition automatique ; gravité des
 *       vaisseaux coupée ;</li>
 *   <li>{@code earth_transit} (P6c, étape 5) : l'End joue la tranche 0 (seule tranche), la Terre de test
 *       ({@code EarthTransitGameTests#TEST_EARTH}, h = 16) y est loin de l'île centrale, le Nether joue l'Overworld d'arrivée
 *       des rentrées ; chunks de l'End autour de la Terre forcés pendant le lot ; gravité des vaisseaux coupée ;</li>
 *   <li>{@code ship_protection} : protection des vaisseaux par leur propriétaire active, explicitement ({@code ON}) : le mode
 *       automatique l'active déjà, le serveur de GameTest se déclarant dédié (mixin Fabric {@code GameTestServerMixin}), mais
 *       le lot ne dépend pas de ce détail ; gravité des vaisseaux coupée ;</li>
 *   <li>{@code ownership_coop} (2026-10-22, docs/OWNERSHIP.md) : protection active comme {@code ship_protection}, règle de jeu
 *       {@code spacecraft:break_others_property} fausse (serveur coopératif, rendue au démontage) ; gravité des vaisseaux coupée ;</li>
 *   <li>{@code grab_breakaway}, {@code grab_breakaway_still}, {@code grab_breakaway_shear}, {@code grab_breakaway_joint},
 *       {@code grab_breakaway_static}, {@code grab_breakaway_tow}, {@code grab_breakaway_toggle}, {@code grab_breakaway_head},
 *       {@code grab_breakaway_sized}
 *       (remorquage, 2026-12-16) : protection active, gravité des vaisseaux coupée ; force de rupture des saisies
 *       ({@code docking.grab_break_force_kn}) changée en cours de test, un lot par test, remise au démontage ;</li>
 *   <li>{@code grab_pvp_off} (remorquage) : protection active, règle de jeu {@code pvp} fausse (rendue au démontage), gravité
 *       des vaisseaux coupée ;</li>
 *   <li>{@code ship_protection_off} (postes réservés à l'équipage, 2026-12-05) : protection des vaisseaux coupée ({@code OFF},
 *       comme en solo), gravité des vaisseaux coupée ; lot seul, pour que la protection ne tombe jamais pendant un test d'un autre
 *       lot ;</li>
 *   <li>{@code tick_freeze} (P8) : gravité des vaisseaux coupée ; lot seul parce que le test gèle le serveur
 *       ({@code /tick freeze}), ce qui arrêterait les autres tests ;</li>
 *   <li>{@code ship_perf} (P8) : aucun réglage changé ; lot seul pour des mesures de coût sans les autres tests ;</li>
 *   <li>{@code carried_perf} (P8, lot D) : gravité des vaisseaux coupée ; lot seul pour mesurer le coût des entités
 *       embarquées ;</li>
 *   <li>{@code load_bench} (audit de sécurité du 2026-12-05, lot D) : gravité des vaisseaux coupée ; lot seul pour les mesures
 *       ponctuelles de charge serveur ({@code LoadBenchGameTests}) et les tests de coût du lot ;</li>
 *   <li>{@code merge_load} (audit de sécurité de la 0.3.0) : gravité des vaisseaux coupée ; lot seul pour le coût de la détection des
 *       blocs de fusion ({@code MergeLoadGameTests}), mesuré sur tout le niveau ;</li>
 *   <li>{@code connector_load} (audit de sécurité de la 0.3.0) : gravité des vaisseaux coupée ; lot seul pour le coût de la phase
 *       d'amarrage avec beaucoup de connecteurs ({@code ConnectorLoadGameTests}), mesuré sur tout le niveau ;</li>
 *   <li>{@code auto_lock_load} (audit de sécurité de la 0.3.0) : gravité des vaisseaux coupée ; lot seul pour le coût du verrouillage
 *       automatique de nombreuses paires obstruées ({@code AutoLockLoadGameTests}), mesuré sur tout le niveau, et pour les tests qui
 *       enchaînent eux-mêmes des phases d'amarrage ({@code LockRequestGameTests}, {@code DockOverlapGameTests}) ;</li>
 *   <li>{@code load_audit}, {@code load_split}, {@code load_weapons} (lot D, {@code LoadAuditGameTests}) : gravité des vaisseaux
 *       coupée ; serveur multijoueur (celui des GameTests est dédié) ; lots seuls pour les plafonds par niveau et par tick (morceaux
 *       de scission, part des armes par propriétaire) ; {@code load_grids} : de plus, budget de reconstruction des grilles statiques
 *       réduit à {@link #GRID_BUDGET} cases par tick (rendu au démontage) ; {@code load_audit_solo} : comme {@code load_grids}, mais
 *       le serveur de test est traité en partie solo ({@link TestHooks#setSimulatedSingleplayer}) : aucun de ces plafonds ;
 *       {@code load_split_pair} : gravité coupée, lot seul pour deux scissions plafonnées en même temps ; {@code load_sync} : gravité
 *       coupée, seau des renvois de contenu des vaisseaux réduit à {@link #SYNC_BYTES} octet (regagné à raison de
 *       {@link #SYNC_REFILL} octets par tick : un renvoi à la fois ; rendu au démontage) ; {@code load_split_retry} : gravité coupée,
 *       lot à part pour le morceau reporté par la garde, la fusion qui attend une file et la file reprise sur son seul stockage
 *       (compteurs et budget de scission du niveau) ; {@code load_split_guard} : gravité coupée, lot seul pour un peigne dont toutes
 *       les dents sont reportées par la garde (compteurs de scission du niveau, rien d'autre ne coupe) ;</li>
 *   <li>{@code programs_off} (P9, lot 6) : programmes désactivés ({@code ProgramSettings.mode = OFF}) ;</li>
 *   <li>{@code program_budget} (P9, lot 6) : aucun réglage changé ; lot seul pour le budget global des programmes (aucun
 *       autre programme dans la file) ; de même {@code program_fairness} (revue finale : files par propriétaire) ;</li>
 *   <li>{@code logic_flood}, {@code logic_queue}, {@code logic_barrier}, {@code logic_visits} (audit de sécurité du 2026-12-05,
 *       lot E) : aucun réglage changé ; lots seuls : mesure du coût des actions de groupe sans les autres tests, file différée
 *       du niveau propre au test (quotas, report), ordonnanceur des programmes appelé de force, 9 216 lampes ;
 *       {@code logic_carry} : file différée réduite ({@link #CARRY_QUEUE} places dont {@link #CARRY_RESERVED} réservées,
 *       {@link #CARRY_PER_CONSTRUCT} par construction et propriétaire, {@link #CARRY_WORK} unités de travail par tick ; rendue
 *       au démontage) : un attaquant fait reporter la file sur plusieurs ticks ; {@code logic_starve} (contre-revue) : budget
 *       de travail de la file de {@link #STARVE_WORK} unités par tick et {@link #STARVE_VISITS} visites par construction et
 *       par tick (rendus au démontage) : quatre boutons appuyés à chaque tick ne prennent pas le tour des autres ;
 *       {@code logic_solo} : le serveur de test est traité en partie solo par la logique
 *       ({@link TestHooks#setSimulatedSingleplayer}, retiré au démontage) ;</li>
 *   <li>{@code weapons} (P9, lot 4) : armes actives ({@code WeaponSettings.mode = ON} : le serveur de GameTest de Fabric est un
 *       serveur dédié, où le mode automatique les désactive), gravité des vaisseaux coupée ; lot seul pour que les tirs et les
 *       tourelles d'un test ne visent ni ne touchent jamais ceux d'un autre lot (de même pour {@code weapons_perf},
 *       {@code weapons_pvp_off} et {@code weapons_explosions}) ;</li>
 *   <li>{@code weapons_perf} (P9, lot 4) : gravité coupée ; lot seul pour mesurer le coût des projectiles et des tourelles ;</li>
 *   <li>{@code weapons_range}, {@code weapons_range_perf} (tourelle à 1 000 m, 2026-10-22) : armes actives ({@code ON}), gravité
 *       coupée ; lots seuls : une tourelle réglée à 1 000 m verrait les monstres de tous les tests du lot (tirs à longue distance,
 *       puis mesure du coût de la recherche dans un monde peuplé, chacun loin des structures, chunks forcés par le test) ;</li>
 *   <li>{@code weapons_missile}, {@code weapons_missile_range}, {@code weapons_missile_perf} (tourelle lance-missiles, 2026-10-22),
 *       {@code weapons_invisible} (joueur invisible, 2026-12-23) :
 *       armes actives ({@code ON}), gravité coupée ; lots seuls : tirs et explosions des missiles près des structures, puis tirs à
 *       500, 1 000 et 2 000 m et mesure du coût d'une recherche à 2 000 m, loin des structures, chunks forcés par le test (une
 *       tourelle réglée à 2 000 m verrait les cibles de tous les tests du lot) ;</li>
 *   <li>{@code weapons_dedicated} (P9, lot 4) : mode automatique ; le serveur de test est traité comme un serveur dédié par la
 *       règle des armes même s'il ne l'était pas (lanceur intégré) ; gravité coupée ;</li>
 *   <li>{@code weapons_pvp_off} (P9, lot 4) : règle de jeu {@code pvp} fausse ; gravité coupée ;</li>
 *   <li>{@code weapons_explosions} (P9, lot 4) : gravité coupée ; lot seul pour que les explosions vanilla d'un test
 *       n'atteignent pas les structures voisines ;</li>
 *   <li>{@code weapons_off} (P9, fusion des lots 4 et 6) : armes désactivées ({@code WeaponSettings.mode = OFF}), gravité
 *       coupée ; lot seul, pour que le mode ne change jamais pendant un test d'un autre lot ;</li>
 *   <li>{@code unarmed} et {@code unarmed_solo} (audit de sécurité de la 0.3.0, fiche 53) : armes {@code OFF} comme sur un serveur aux
 *       armes coupées, tir ami au réglage livré, flammes et explosions des blocs volatils actives, gravité coupée ; le second est
 *       traité en partie solo ; {@code unarmed_gravity} : comme le premier, gravité active ; {@code armed} : comme le premier, armes
 *       actives ;</li>
 *   <li>{@code blowout_off} (P7, étape 9) : souffle des décompressions coupé ({@code PressureSettings.blowoutEnabled = false}) ;</li>
 *   <li>{@code remote} (commande à distance, lot 2) : gravité des vaisseaux coupée, protection automatique (active : serveur
 *       dédié) ;</li>
 *   <li>{@code remote_off} (commande à distance, lot 2) : réglage {@code remote.enabled} à 0 (rendu au démontage), gravité coupée ;
 *       lot seul, pour que le réglage ne change jamais pendant un test d'un autre lot ;</li>
 *   <li>{@code remote_perf} (commande à distance, lot 2) : budget des sessions ; gravité coupée, lot seul (mesure) ;</li>
 *   <li>{@code remote_churn} (revue du lot 2, M-3) : liste des antennes d'un drone en chantier ; gravité coupée, lot seul (mesure) ;</li>
 *   <li>{@code remote_view} (commande à distance, lot 3) : vue déportée ; gravité coupée, distance de vue du serveur à
 *       {@link #REMOTE_VIEW_DISTANCE} (rendue au démontage) ;</li>
 *   <li>{@code remote_view_perf} (lot 3) : coût d'une réévaluation des entités ; comme {@code remote_view}, lot seul (mesure) ;</li>
 *   <li>{@code remote_view_flight} (revue du lot 3, I-C) : passes de réévaluation d'un vol ; comme {@code remote_view}, lot seul (la
 *       mesure du coût exige qu'aucune vue ne soit ouverte ailleurs pendant son relevé sans vue) ;</li>
 *   <li>{@code remote_preload} (lot 3) : préparation d'un drone hors zone ; comme {@code remote_view}, protection des vaisseaux
 *       coupée ({@code OFF} : un émetteur sans vaisseau connu reste joignable), vaisseau inoccupé qui rend ses chunks après
 *       {@link #REMOTE_UNOCCUPIED_TICKS} ticks (rendu au démontage) ; lot seul (drone réellement déchargé) ;</li>
 *   <li>{@code remote_far_view_off} (lot 3) : repli {@code remote.far_view = 0} (rendu au démontage) ; comme {@code remote_view},
 *       lot seul ;</li>
 *   <li>{@code remote_unsimulated} (revue du build de la 0.3.0) : drone commandé qui quitte la zone simulée ; comme
 *       {@code remote_view}, lot seul (le test règle {@code remote.far_view} lui-même, rendu au démontage) ;</li>
 *   <li>{@code autopilot} (commande à distance, lot 5) : pilote automatique dans l'espace ; gravité des vaisseaux coupée ;</li>
 *   <li>{@code autopilot_gravity} (lot 5) : pilote automatique en gravité (vol à plat) ; gravité des vaisseaux active ;</li>
 *   <li>{@code camera} (lot 6) : caméras (balayage, verrouillage, vues) ; gravité des vaisseaux coupée ;</li>
 *   <li>{@code camera_cap} (lot 6) : plafond des balayages par tick du serveur ; gravité coupée, lot seul (aucun autre balayage) ;</li>
 *   <li>{@code attack_gs_perf} (revue du lot 8, I-2 ; revue finale, IMP-1) : coût de 64 {@code attack} par lancement contre une
 *       grosse station, d'une commande, puis de 64 commandes (actions séparées, puis action de groupe) ; tir ami coupé, gravité
 *       coupée, lot seul (mesure du programmateur) ;</li>
 *   <li>{@code camera_slots}, {@code camera_slots_gs} (revue du lot 8, I-1) : places du plafond partagées entre joueurs et automatismes,
 *       par actions directes puis par des programmes ; comme {@code camera_cap}, chacun un lot seul ;</li>
 *   <li>{@code camera_perf} (lot 6) : coût d'un balayage de 2 km ; End en tranche 0 (le rayon traverse le vide), gravité coupée, lot
 *       seul (mesure) ; {@code camera_perf_overworld}, même réglage, pour le balayage dans l'overworld ;</li>
 *   <li>{@code camera_link} (lot 6B) : caméras liées par antenne ; gravité coupée, distance de vue du serveur à
 *       {@link #REMOTE_VIEW_DISTANCE} (rendue au démontage), protection active (serveur de test dédié) ;</li>
 *   <li>{@code camera_link_preload} (lot 6B) : station réellement déchargée puis jointe ; comme {@code camera_link}, lot seul ;</li>
 *   <li>{@code camera_link_frozen} (lot 6B) : chunk regardé chargé sans simulation ; comme {@code camera_link}, lot seul (la zone
 *       lointaine tenue par un test voisin ferait tiquer ses blocs) ;</li>
 *   <li>{@code camera_link_perf} (lot 6B) : coûts de la liste des caméras et des vues liées ; comme {@code camera_link}, un lot par
 *       banc ({@code _list}, {@code _enter}, {@code _docked}, {@code _relay} : même réglage), aucun ne tourne pendant la mesure d'un
 *       autre ;</li>
 *   <li>{@code camera_link_reactor} (revue du lot 6B, BL-1) : station à réacteur jointe puis déchargée ; comme {@code camera_link},
 *       lot seul ;</li>
 *   <li>{@code camera_link_frozen_grid} (revue du lot 6B, BL-1) : station chargée sans simulation, figée ; comme {@code camera_link},
 *       lot seul ;</li>
 *   <li>{@code camera_link_power_reload} (revue du lot 8) : station figée déchargée puis rejointe, avec et sans {@code last_powered} ;
 *       comme {@code camera_link}, lot seul (même voie lointaine que {@code camera_link_reactor}, dans un autre lot) ;</li>
 *   <li>{@code camera_link_settings} (revue du lot 6B, tests manquants) : réglages {@code cameras.linked_view_radius} et
 *       {@code remote.far_view} changés pendant une vue liée ; comme {@code camera_link}, lot seul, les deux réglages rendus au
 *       démontage ;</li>
 *   <li>{@code autopilot_tickets} (lot 5) : chunks d'un drone sous pilote automatique ; gravité coupée, vaisseau inoccupé qui rend
 *       ses chunks après {@link #REMOTE_UNOCCUPIED_TICKS} ticks (rendu au démontage) ;</li>
 *   <li>{@code autopilot_cap} (lot 5) : plafond {@code remote.max_autopilots_per_owner} à {@link #AUTOPILOT_CAP} (rendu au
 *       démontage), gravité coupée ; lot seul, pour que le plafond ne change jamais pendant un test d'un autre lot ;</li>
 *   <li>{@code autopilot_perf} (lot 5) : coût du pilote automatique ; gravité coupée, plafond par propriétaire à
 *       {@link #AUTOPILOT_PERF_CAP} (rendu au démontage) ; lot seul (mesure) ;</li>
 *   <li>{@code autopilot_target} (lot 7) : mode cible du pilote automatique et chaîne du missile ; règles des volatils vraies
 *       (rendues à faux au démontage, comme après tout lot), tir ami coupé (rendu au démontage), gravité coupée ;</li>
 *   <li>{@code autopilot_target_perf} (lot 7) : coût du mode cible ; comme {@code autopilot_perf}, lot seul (mesure) ;</li>
 *   <li>{@code remote_script} (lot 8) : GS de la commande à distance et de la caméra ; tir ami coupé (cibles alliées refusées, rendu
 *       au démontage), gravité coupée ;</li>
 *   <li>{@code camera_gs_perf} (lot 8) : coût des balayages et verrouillages lancés en GS ; comme {@code camera_perf}, lot seul (la part
 *       des automatismes, {@value com.spacecraft.remote.camera.CameraScan#MAX_AUTOMATED_PER_TICK} balayages, prise à chaque tick
 *       mesuré) ; garde-fou temps réel des programmes coupé ({@link ProgramSettings#tickMillisBudget}, rendu au démontage) : une pause
 *       de la JVM pendant le programmateur reporterait des programmes au tick suivant ;</li>
 *   <li>{@code space_slices} (P6c, étape 2) : correspondance de tranches de test, End = tranche 0 et Nether = tranche 1 (le
 *       serveur de test n'a pas l'espace) ; gravité des vaisseaux coupée ;</li>
 *   <li>{@code earth_shadow} (P6c, étape 10) : soleil imposé comme {@code solar_forced}, End = tranche 0 (hôte de la Terre) et
 *       Nether = tranche −1, Terre de test {@code SolarSpaceGameTests#SHADOW_EARTH} (h = 16, dans le vide de l'End) ; gravité
 *       des vaisseaux coupée ;</li>
 *   <li>{@code earth_clearance} (P6c, étape 11) : End = tranche 0 et Nether = tranche 1, Terre de test
 *       {@code EarthClearanceGameTests#TEST_EARTH} (h = 16, dans le vide de l'End, chunks autour forcés et générés pendant le
 *       lot), rentrées vers le Nether (jamais vers l'overworld des structures de test) ; gravité des vaisseaux coupée ;</li>
 *   <li>{@code space_ghosts} (P6c, étape 12) : mêmes tranches, et les joueurs fictifs servis comme observateurs des fantômes de
 *       la tranche voisine ({@link TestHooks#setGhostAllObservers}) ; distance de vue du serveur réglée à
 *       {@value #GHOST_VIEW_DISTANCE} chunks (le serveur de GameTest n'en règle pas : portée de suivi bornée à 2 chunks) et
 *       rendue au démontage ; gravité des vaisseaux coupée. Lot seul : ses observateurs ne voient que ses vaisseaux et ses
 *       joueurs.</li>
 *   <li>{@code crash_damage} (dégâts de collision v2) : gravité des vaisseaux coupée ; lot seul : les objets récupérés des
 *       épaves s'embarquent sur elles puis en tombent, ce qui fausserait les compteurs globaux de débarquements que lisent
 *       d'autres lots ({@code CarriedEntities.detaches}) ;</li>
 *   <li>{@code crash_blasts} (dégâts de collision v2) : gravité des vaisseaux coupée ; lot seul pour que les explosions des
 *       blocs volatils n'atteignent pas les autres tests ;</li>
 *   <li>{@code crash_rules} (dégâts de collision v2, éperonnage) : protection des vaisseaux par leur propriétaire active
 *       ({@code ON}), gravité coupée ;</li>
 *   <li>{@code crash_pvp_off} (dégâts de collision v2, éperonnage) : règle de jeu {@code pvp} fausse, gravité coupée ;</li>
 *   <li>{@code crash_chain} (dégâts de collision v2) : gravité coupée ; lot seul (compteur global des explosions de blocs
 *       volatils) ;</li>
 *   <li>{@code crater_measure}, {@code crater_crash} (cratères des crashs) : gravité coupée ; chacun seul dans son lot, ses
 *       arènes dépassant la zone de test ; {@code crater_off} : de même, règle de jeu
 *       {@code spacecraft:collision_terrain_damage} fausse (rendue au démontage) ; {@code crater_rest} : gravité active, lot
 *       seul ; {@code crater_claims} (D1, audit du 2026-12-05) : gravité coupée, lot seul ; le test met la règle
 *       {@code spacecraft:claims_protect_terrain} à vrai en cours de route (rendue à faux au démontage) ;</li>
 *   <li>{@code crash_budget} (dégâts de collision v2) : gravité coupée et budget de propagation des chocs réduit à
 *       {@value #CRASH_BUDGET} blocs par tick ({@code ConstructionSettings.impactBlocksPerTick}, rendu au démontage) : un crash
 *       se propage sur plusieurs ticks.</li>
 *   <li>{@code impact}, {@code impact_zero_g}, {@code impact_no_fall} (chocs du personnage) : gravité des vaisseaux coupée ;
 *       le second annule aussi la gravité naturelle (dérive en apesanteur), le troisième met la règle {@code fall_damage} à
 *       faux (rendue au démontage) ; {@code impact_pvp_off} (audit 4.H4, 2026-12-05) : comme {@code impact_zero_g}, règle
 *       {@code pvp} fausse (rendue au démontage) ; armes actives dans ces lots, sauf {@code impact_unarmed} : comme
 *       {@code impact_zero_g}, armes coupées. Lots seuls : leurs joueurs fictifs volent à grande vitesse.</li>
 *   <li>{@code hull_guard_unchecked} (coques en mouvement, 1.H2, sixième passage) : gravité des vaisseaux coupée, règle
 *       {@code player_movement_check} fausse (rendue au démontage) : le garde des coques ne contrôle personne ;
 *       {@code hull_guard_perf} : gravité des vaisseaux coupée, lot seul pour mesurer le coût du garde.</li>
 *   <li>{@code crush_unarmed}, {@code crush_armed}, {@code crush_solo} (écrasement sous une coque, docs/SUFFOCATION_DESIGN.md) : gravité des
 *       vaisseaux coupée ; armes {@code OFF}, {@code ON}, puis {@code OFF} en partie solo simulée ;</li>
 *   <li>{@code projectiles} (projectiles vanilla contre les coques, docs/PROJECTILES_DESIGN.md) : gravité des vaisseaux coupée ; lot
 *       seul : flèches, perles et boules de feu tirées sur des vaisseaux qui filent ou tournent n'atteignent pas les autres tests ;
 *       {@code projectiles_perf} : de même, lot seul pour mesurer le coût des projectiles ; {@code projectiles_no_ships} : de même,
 *       lot seul sans vaisseau (compteurs du niveau lus par le test), vaisseaux laissés par les lots précédents retirés à la mise en
 *       place ({@link #discardLeftoverShips}) ; {@code projectiles_pearl_perf} : de même, lot seul pour
 *       mesurer le coût des arrivées des perles (compteur global lu par le test) ; {@code projectiles_pearl_cells} et
 *       {@code projectiles_pearl_burst} : de même, lots seuls pour les cases d'une arrivée et le coût d'un tick d'arrivées en
 *       rafale (même compteur) ; {@code projectiles_no_griefing} : gravité coupée, règle
 *       {@code mob_griefing} fausse (rendue au démontage).</li>
 *   <li>{@code weapon_blocks}, {@code weapon_blocks_perf}, {@code weapon_blocks_blasts} (dégâts des armes sur tous les blocs) :
 *       armes actives ({@code ON}), gravité des vaisseaux coupée ; lots seuls (tirs, mesures de coût, explosions des blocs
 *       volatils) ; {@code weapon_blocks_off} : de même, règle de jeu {@code spacecraft:weapon_block_damage} fausse (rendue au
 *       démontage) ; {@code weapon_blocks_terrain} (audit 4.B10, 2026-12-05) : de même, réglage des armes {@code damage_terrain} vrai
 *       (rendu au démontage, {@code WeaponSettings.apply(DEFAULTS)}) ; {@code weapon_blocks_queue} (revue du chantier vanilla-armor,
 *       M2) : comme {@code weapon_blocks}, lot seul pour un test qui sature le budget de destructions du niveau (les autres tests
 *       comptent les ticks avant la casse).</li>
 *   <li>{@code wheels} (roues, WHEELS_DESIGN lot R2) : aucun réglage changé, gravité active ; lot seul : chaque test roule sur sa
 *       propre piste, loin des structures, chunks forcés par le test.</li>
 *   <li>{@code joint_fast_flight} (vol rapide d'un groupe articulé au front de chargement, {@link JointGameTests}) : gravité des
 *       vaisseaux coupée ; lot seul : le test exige que le vaisseau rattrape le chargement des chunks devant lui (au moins un tick
 *       gelé). Dans un lot de 50 tests, les ticks sont plus lents et les chunks des tests voisins déjà chargés : la génération
 *       suivait parfois le vaisseau jusqu'au bout (suites complètes du 2026-12-16 : aucun tick gelé sur une passe, un seul sur deux
 *       autres).</li>
 *   <li>{@code docking_links} (vie d'un lien d'amarrage, {@link DockingGameTests}) : gravité des vaisseaux coupée ; lot seul : le test
 *       exige qu'aucun groupe du niveau ne soit recomposé pendant dix ticks, ce que l'amarrage d'un test voisin provoquerait.</li>
 *   <li>{@code drill_effects} (animation de minage, {@link DrillEffectsGameTests}) : aucun réglage changé, gravité active ; lot
 *       seul : les tests comptent les événements de casse et les gerbes reçus par un témoin, que les plafonds par niveau et par tick
 *       ({@code DrillEffects#levelBreakEventsPerTick}, {@code levelBurstsPerTick}) partagent entre toutes les foreuses ; dans le lot
 *       par défaut, les foreuses des autres tests (ShipToolGameTests…) les épuisaient avant les leurs (suite complète du
 *       2026-12-16).</li>
 *   <li>{@code blueprint_quota} (bibliothèque globale des plans) : gravité des vaisseaux coupée ; lot seul : les tests abaissent les
 *       quotas de plans ({@code BlueprintSettings.perPlayer}, {@code total} ; plans reçus des clients : {@code uploadsPerPlayer},
 *       {@code uploadsPerWorld}, {@code uploadIdleDays}), qui refuseraient les plans des autres tests ; quotas rendus au démontage.</li>
 *   <li>{@code thruster_vacuum} (effets de poussée) : atmosphère de l'overworld supprimée (densité nulle à toute altitude, comme dans
 *       l'espace : propulseurs atmosphériques sans effet, ioniques à plein régime), gravité des vaisseaux coupée ; profil rendu au
 *       démontage. Lot seul : les autres tests verraient le vide.</li>
 *   <li>{@code thruster_damage}, {@code thruster_damage_perf}, {@code thruster_damage_blasts} (dégâts des flammes de propulseur,
 *       THRUSTER_DAMAGE_DESIGN §8.2 ; {@code _blasts} : explosion d'un réservoir, loin de tout autre test) : règle de jeu
 *       {@code spacecraft:thruster_damage} vraie (le harnais, {@link SpaceCraftTestMod}, la met à faux au démarrage), gravité des
 *       vaisseaux coupée ; {@code thruster_damage_vacuum} : de même, atmosphère supprimée comme {@code thruster_vacuum} (profil rendu
 *       au démontage) ; {@code thruster_damage_pvp_off} : de même, règle {@code pvp} fausse (rendue au démontage) ;
 *       {@code thruster_damage_passive} : de même, entités passives exposées aux armes et aux flammes
 *       ({@code WeaponSettings#damagePassiveEntities}, rendu au démontage : le serveur de test se déclare dédié) ;
 *       {@code thruster_damage_claims} (D1, audit du 2026-12-05) : comme {@code thruster_damage_passive}, règle
 *       {@code spacecraft:claims_protect_terrain} vraie (rendue à faux au démontage) ;
 *       {@code thruster_damage_off} : règle de jeu laissée fausse, gravité coupée ; {@code thruster_damage_budget} : de même que
 *       {@code thruster_damage}, budget de lectures de case abaissé à {@value #THRUSTER_BUDGET} par tick
 *       ({@code ThrusterDamageSettings#maxCellVisitsPerTick}, rendu au démontage) ; {@code thruster_damage_breaks} : de même, plafond
 *       de destructions de grille abaissé à {@value #THRUSTER_BREAKS} par tick ({@code maxGridBreaksPerTick}, rendu au démontage) ;
 *       {@code thruster_damage_perf_ion} : banc des gros ioniques, atmosphère supprimée comme {@code thruster_vacuum} ;
 *       {@code thruster_damage_harness} : règle vraie, gravité laissée, coups des flammes journalisés
 *       ({@link TestHooks#setRecordFlameHits}, retiré au démontage, et classés au tick même par {@link FlameHitWitness} : tests de
 *       vol et d'atterrissage existants rejoués règle vraie),
 *       {@code thruster_damage_harness_zero_g} : de même, gravité des vaisseaux coupée. Tous rendent la règle à faux au
 *       démontage. Lots seuls : leurs flammes n'atteignent jamais un autre lot.</li>
 *   <li>{@code reactor_blasts}, {@code reactor_blasts_perf}, {@code reactor_blasts_perf_chain}, {@code reactor_blasts_perf_ship}
 *       (explosions des réacteurs, docs/REACTOR_EXPLOSION_DESIGN.md ; un lot par test de coût, pour que leurs mesures ne se mêlent
 *       pas) : règles de jeu {@code spacecraft:reactor_explosions} et {@code spacecraft:volatile_terrain_damage} vraies (le harnais,
 *       {@link SpaceCraftTestMod}, les met à faux au démarrage), et {@code spacecraft:thruster_damage} pour le premier seulement ; {@code reactor_blasts_off} :
 *       explosions des réacteurs fausse, terrain vrai ; {@code reactor_terrain_off} : explosions des réacteurs vraies, terrain faux ;
 *       {@code reactor_terrain_claims} (D1, audit du 2026-12-05) : les deux règles vraies, et {@code spacecraft:claims_protect_terrain}
 *       (rendue à faux au démontage) ; {@code reactor_blasts_pvp_off} (audit 4.C1) : les deux règles vraies, règle {@code pvp} fausse
 *       (rendue au démontage) ; {@code reactor_blasts_no_ships} (audit 4.B7) : les deux règles vraies, réglage des armes
 *       {@code damage_ships} faux (rendu au démontage, {@code WeaponSettings.apply(DEFAULTS)}) ;
 *       {@code reactor_blasts_coop} : comme {@code ownership_coop} (protection active, {@code spacecraft:break_others_property} fausse),
 *       les deux règles vraies ; {@code reactor_blasts_cap} : les deux règles vraies, plafond de réacteurs par chaîne abaissé à
 *       {@link #REACTOR_CAP} ; {@code reactor_blasts_slow} : les deux règles vraies, tranches à {@link #SLOW_BLAST_WORK} unités par tick
 *       (une cible de grille), gel des scissions de {@link #SLOW_SPLIT_HOLD} ticks et garde d'arriéré {@link #SLOW_BACKLOG_FACTOR} ; {@code reactor_terrain_items} : les deux règles
 *       vraies, au plus {@link #TERRAIN_ITEMS} entités d'objets de terrain par explosion et {@code block_explosion_drop_decay} fausse
 *       (réglages rendus au démontage) ; {@code reactor_blasts_drones} (drones-missiles, {@link DroneMissileGameTests}) : les deux règles
 *       vraies, comme les lots de coût. Gravité des vaisseaux coupée ; tout est rendu au démontage (les deux règles et celle des flammes
 *       à faux, {@code break_others_property} et {@code block_explosion_drop_decay} à vrai). Lots seuls : leurs explosions (rayon
 *       jusqu'à 16) et leurs arènes dépassent la zone de test.</li>
 *   <li>{@code save_hold_flight}, {@code save_hold_split}, {@code save_hold_assembly}, {@code save_hold_misc} (garde de persistance
 *       des vaisseaux, audit de sécurité du 2026-12-05, lot F, {@link PersistenceGameTests}) : gravité des vaisseaux coupée ; un lot
 *       pour chaque test qui déclenche une vraie sauvegarde (elle rend toutes les retenues de la garde), les autres ensemble dans
 *       {@code save_hold_misc} ; {@code save_hold_remote} ({@link DuplicationGameTests}), de même, pour celui qui sauvegarde tout
 *       l'End.</li>
 *   <li>{@code weather_cost} (pluie et neige sous les vaisseaux, mesure de coût de {@link ShipWeatherGameTests}) : avec la pluie
 *       (définition {@code all_of} du fichier {@code weather_cost.json}) ; gravité des vaisseaux coupée ; lot seul, vaisseaux laissés
 *       par les lots précédents retirés à la mise en place ({@link #discardLeftoverShips}) : les requêtes « loin de tout vaisseau »
 *       le restent, et aucun chunk de test voisin ne se génère pendant la mesure.</li>
 * </ul>
 * Les crochets de test du code de jeu passent par {@link TestHooks}, qui refuse d'être posé hors de cet environnement.
 */
public record SettingEnvironment(String setting) implements TestEnvironmentDefinition<Boolean> {
	public static final MapCodec<SettingEnvironment> CODEC = Codec.STRING.fieldOf("setting").xmap(SettingEnvironment::new, SettingEnvironment::setting);
	public static final Vec3 FORCED_SUN = new Vec3(0.6, 0.8, 0.0);
	/** Soleil du lot {@code solar_below_horizon} : unitaire (triangle 7-24-25), sous l'horizon est. */
	public static final Vec3 BELOW_HORIZON_SUN = new Vec3(0.96, -0.28, 0.0);
	/** Distance de vue du serveur pendant le lot {@code space_ghosts} (chunks). */
	public static final int GHOST_VIEW_DISTANCE = 8;
	/** Distance de vue du serveur avant le lot {@code space_ghosts} ou {@code remote_view*}, rendue au démontage (un seul lot à la fois). */
	private static int savedViewDistance;
	/** Distance de vue du serveur des lots de la vue déportée (lot 3 de la commande à distance) : celle d'un serveur courant. */
	public static final int REMOTE_VIEW_DISTANCE = 8;
	/** Ticks d'inactivité après lesquels un vaisseau inoccupé rend ses chunks, lot {@code remote_preload}. */
	public static final int REMOTE_UNOCCUPIED_TICKS = 20;
	/** Lot {@code autopilot_cap} : pilotes automatiques engagés au plus par propriétaire. */
	public static final int AUTOPILOT_CAP = 1;
	/** Lot {@code autopilot_perf} : plafond par propriétaire levé pour les 50 drones d'un même joueur. */
	public static final int AUTOPILOT_PERF_CAP = 64;
	/** Réglage {@code ShipSettings.unoccupiedTicketTicks} avant le lot {@code remote_preload}, rendu au démontage. */
	private static int savedUnoccupiedTicks = -1;
	/** Budget de propagation des chocs du lot {@code crash_budget} (blocs par tick). */
	public static final int CRASH_BUDGET = 24;
	/** Budget de propagation avant le lot {@code crash_budget}, rendu au démontage. */
	private static int savedCrashBudget = -1;
	/** Quotas de plans avant le lot {@code blueprint_quota}, rendus au démontage. */
	private static int savedBlueprintPerPlayer = -1;
	private static int savedBlueprintTotal = -1;
	private static int savedUploadsPerPlayer = -1;
	private static int savedUploadsPerWorld = -1;
	private static int savedUploadIdleDays = -1;
	/** Profil d'atmosphère avant le lot {@code thruster_vacuum}, rendu au démontage. */
	private static double savedAtmosphereFull = Double.NaN;
	private static double savedAtmosphereZero = Double.NaN;
	/** Règle des armes sur les entités passives avant le lot {@code thruster_damage_passive}, rendue au démontage. */
	private static boolean savedDamagePassiveEntities;
	/** Budget de lectures de case des flammes du lot {@code thruster_damage_budget} : seule la première évaluation du tick passe. */
	public static final int THRUSTER_BUDGET = 1;
	/** Plafond de destructions de grille des flammes du lot {@code thruster_damage_breaks}. */
	public static final int THRUSTER_BREAKS = 1;
	/** Budget et plafond des flammes avant les lots {@code thruster_damage_budget} et {@code _breaks}, rendus au démontage. */
	private static int savedThrusterBudget = -1;
	private static int savedThrusterBreaks = -1;
	/** Plafond de réacteurs par chaîne du lot {@code reactor_blasts_cap}. */
	public static final int REACTOR_CAP = 2;
	/** Plafond de réacteurs par chaîne avant le lot {@code reactor_blasts_cap}, rendu au démontage. */
	private static int savedReactorCap = -1;
	/** Travail des tranches d'explosion par tick du lot {@code reactor_blasts_slow} : une cible de grille par tick. */
	public static final int SLOW_BLAST_WORK = 2;
	/** Gel des scissions du lot {@code reactor_blasts_slow} (ticks). */
	public static final int SLOW_SPLIT_HOLD = 3;
	/**
	 * Garde d'arriéré du lot {@code reactor_blasts_slow} : assez large pour qu'une seconde détonation parte pendant les tranches lentes
	 * d'une première (tâches successives sur un même vaisseau).
	 */
	public static final int SLOW_BACKLOG_FACTOR = 1000;
	/** Travail des tranches, gel des scissions et garde d'arriéré avant le lot {@code reactor_blasts_slow}, rendus au démontage. */
	private static int savedBlastWork = -1;
	private static int savedSplitHold = -1;
	private static int savedBacklogFactor = -1;
	/** Plafond d'entités d'objets de terrain par explosion du lot {@code reactor_terrain_items}. */
	public static final int TERRAIN_ITEMS = 2;
	/** Plafond d'objets de terrain avant le lot {@code reactor_terrain_items}, rendu au démontage. */
	private static int savedTerrainItems = -1;
	/** File différée du lot {@code logic_carry} : places, part réservée, quota par construction et propriétaire, travail par tick. */
	public static final int CARRY_QUEUE = 64;
	public static final int CARRY_RESERVED = 8;
	public static final int CARRY_PER_CONSTRUCT = 16;
	public static final int CARRY_WORK = 4;
	/** Réglages de la file différée avant le lot {@code logic_carry}, rendus au démontage (null : rien à rendre). */
	private static int @Nullable [] savedCarry;
	/** Lot {@code logic_starve} : travail de la file par tick et visites par construction et par tick. */
	public static final int STARVE_WORK = 250;
	public static final int STARVE_VISITS = 128;
	/** Réglages avant le lot {@code logic_starve}, rendus au démontage (null : rien à rendre). */
	private static int @Nullable [] savedStarve;
	/** Garde-fou temps réel des programmes avant le lot {@code camera_gs_perf}, rendu au démontage (NaN : rien à rendre). */
	private static double savedProgramMillis = Double.NaN;
	/** Lots {@code load_grids} et {@code load_audit_solo} : cases des grilles statiques refaites au plus par tick (multijoueur). */
	public static final long GRID_BUDGET = 5L;
	/** Budget avant ces lots, rendu au démontage (négatif : rien à rendre). */
	private static long savedGridBudget = -1L;
	/** Lot {@code load_sync} : capacité du seau des renvois de contenu d'un joueur, octets regagnés par tick. */
	public static final long SYNC_BYTES = 1L;
	public static final long SYNC_REFILL = 256L;
	/** Seau avant ce lot (capacité, recharge), rendu au démontage (null : rien à rendre). */
	private static long @Nullable [] savedSyncBytes;

	/** Le beau temps imposé n'efface pas la pluie d'un coup (0,01 par tick) : les nuages qui restent d'un autre lot sont retirés. */
	private static void clearSky(ServerLevel level) {
		level.setRainLevel(0.0F);
		level.setThunderLevel(0.0F);
	}

	@Override
	public Boolean setup(ServerLevel level) {
		boolean gravity = ShipSettings.gravityEnabled;
		// Lots où des tests vérifient « allié épargné » : tir ami coupé (vrai par défaut), comme avant ; rendu au démontage.
		if (setting.startsWith("ship_protection") || setting.startsWith("ownership_coop") || setting.startsWith("weapon")
			|| setting.startsWith("thruster_damage") || setting.startsWith("reactor_blasts")) {
			WeaponSettings.friendlyFire = false;
		}
		// Lots de chocs, de flammes, d'explosions et d'attaque entre joueurs non alliés : armes actives. Le serveur de GameTest est dédié :
		// en mode automatique elles y sont coupées, et les biens d'autrui épargnés (audit de sécurité de la 0.3.0, fiche 53). Un serveur
		// aux armes coupées : lots « unarmed ». Lot « ship_protection » : ses tests d'armes et d'alliance ({@code WeaponGameTests},
		// {@code GroupGameTests}) passaient ou non selon l'ordre des tests du lot tant que l'un d'eux les activait pour tous.
		if (setting.startsWith("crash_") || setting.startsWith("crater_") || setting.startsWith("thruster_damage") || setting.startsWith("reactor_")
			|| setting.startsWith("autopilot") || setting.startsWith("impact") || setting.equals("remote_script") || setting.equals("attack_gs_perf")
			|| setting.equals("ship_protection")) {
			WeaponSettings.mode = WeaponSettings.Mode.ON;
		}
		switch (setting) {
			case "natural_gravity_off" -> TestHooks.setNaturalGravity(0.0);
			case "station_gravity" -> {
				TestHooks.setNaturalGravity(0.0);
				TestHooks.setShipNaturalGravity(0.0);
			}
			case "solar_forced" -> {
				clearSky(level);
				TestHooks.setSunDirection(FORCED_SUN);
				ShipSettings.gravityEnabled = false;
			}
			case "solar_below_horizon" -> {
				clearSky(level);
				TestHooks.setSunDirection(BELOW_HORIZON_SUN);
				ShipSettings.gravityEnabled = false;
			}
			case "solar_below_horizon_space" -> {
				TestHooks.setSunDirection(BELOW_HORIZON_SUN);
				TestHooks.setSliceLevels(Map.of(Level.END, 0, Level.NETHER, -1));
				TestHooks.setEarthLayout(SolarSpaceGameTests.SHADOW_EARTH);
				ShipSettings.gravityEnabled = false;
			}
			case "orbit_nether" -> {
				TestHooks.setOrbitDestination(Level.NETHER);
				ShipSettings.gravityEnabled = false;
			}
			case "ship_protection" -> {
				ShipSettings.shipProtection = ShipSettings.Protection.ON;
				ShipSettings.gravityEnabled = false;
			}
			case "ship_protection_off" -> {
				ShipSettings.shipProtection = ShipSettings.Protection.OFF;
				ShipSettings.gravityEnabled = false;
			}
			case "ownership_coop" -> {
				ShipSettings.shipProtection = ShipSettings.Protection.ON;
				level.getGameRules().set(AccessRules.BREAK_OTHERS_PROPERTY, false, level.getServer());
				ShipSettings.gravityEnabled = false;
			}
			// Remorquage (GrabTowGameTests, GrabTowRulesGameTests, GrabTowHoldGameTests) : la force de rupture des saisies y est changée en cours de test,
			// un lot par test (deux tests du même lot jouent en même temps et liraient le réglage de l'autre) ; remise au démontage.
			case "grab_breakaway", "grab_breakaway_still", "grab_breakaway_shear", "grab_breakaway_joint", "grab_breakaway_static",
				"grab_breakaway_tow", "grab_breakaway_toggle", "grab_breakaway_head", "grab_breakaway_sized" -> {
				ShipSettings.shipProtection = ShipSettings.Protection.ON;
				ShipSettings.gravityEnabled = false;
			}
			// Remorquage : saisie d'un vaisseau occupé par un étranger sans PvP (règle de jeu pvp rendue au démontage, « _pvp_off »).
			case "grab_pvp_off" -> {
				ShipSettings.shipProtection = ShipSettings.Protection.ON;
				level.getGameRules().set(GameRules.PVP, false, level.getServer());
				ShipSettings.gravityEnabled = false;
			}
			case "tick_freeze", "joint_fast_flight", "docking_links" -> ShipSettings.gravityEnabled = false;
			case "save_hold_flight", "save_hold_split", "save_hold_assembly", "save_hold_misc", "save_hold_remote" -> ShipSettings.gravityEnabled = false;
			case "ship_perf" -> {
			}
			case "carried_perf", "load_bench", "load_audit", "load_split", "load_split_pair", "load_split_retry", "load_split_guard",
				"load_weapons", "hull_guard_perf", "projectiles", "projectiles_perf", "projectiles_pearl_perf", "projectiles_pearl_cells",
				"projectiles_pearl_burst", "merge_load", "connector_load", "auto_lock_load" ->
				ShipSettings.gravityEnabled = false;
			case "projectiles_no_ships", "weather_cost" -> {
				discardLeftoverShips(level);
				ShipSettings.gravityEnabled = false;
			}
			case "load_sync" -> {
				savedSyncBytes = new long[] {ShipContentsSync.byteCapacity, ShipContentsSync.byteRefillPerTick};
				ShipContentsSync.byteCapacity = SYNC_BYTES;
				ShipContentsSync.byteRefillPerTick = SYNC_REFILL;
				ShipSettings.gravityEnabled = false;
			}
			case "load_grids", "load_audit_solo" -> {
				savedGridBudget = StaticGridManager.rebuildCellsPerTick;
				StaticGridManager.rebuildCellsPerTick = GRID_BUDGET;
				if (setting.equals("load_audit_solo")) {
					TestHooks.setSimulatedSingleplayer(true);
				}
				ShipSettings.gravityEnabled = false;
			}
			case "programs_off" -> ProgramSettings.mode = ProgramSettings.Mode.OFF;
			case "program_budget", "program_fairness", "logic_flood", "logic_queue", "logic_barrier", "logic_visits" -> {
			}
			case "logic_carry" -> {
				savedCarry = new int[] {LogicSettings.deferredQueueMax, LogicSettings.deferredReservedForPlayers, LogicSettings.deferredPerConstruct,
					LogicSettings.deferredWorkPerTick};
				LogicSettings.deferredQueueMax = CARRY_QUEUE;
				LogicSettings.deferredReservedForPlayers = CARRY_RESERVED;
				LogicSettings.deferredPerConstruct = CARRY_PER_CONSTRUCT;
				LogicSettings.deferredWorkPerTick = CARRY_WORK;
			}
			case "logic_starve" -> {
				savedStarve = new int[] {LogicSettings.deferredWorkPerTick, LogicSettings.visitsPerConstructPerTick};
				LogicSettings.deferredWorkPerTick = STARVE_WORK;
				LogicSettings.visitsPerConstructPerTick = STARVE_VISITS;
			}
			case "logic_solo" -> TestHooks.setSimulatedSingleplayer(true);
			case "weapons", "weapons_perf", "weapons_explosions", "weapon_blocks", "weapon_blocks_perf", "weapon_blocks_blasts", "weapon_blocks_queue", "weapons_range",
				"weapons_range_perf", "weapons_missile", "weapons_missile_range", "weapons_missile_perf", "weapons_invisible", "shield_perf", "shield_sounds",
				"force_field_starved" -> {
				// Le serveur de GameTest de Fabric est un serveur dédié : en mode automatique, les armes y seraient inactives.
				WeaponSettings.mode = WeaponSettings.Mode.ON;
				ShipSettings.gravityEnabled = false;
			}
			case "weapon_blocks_terrain" -> {
				WeaponSettings.mode = WeaponSettings.Mode.ON;
				WeaponSettings.damageTerrain = true;
				ShipSettings.gravityEnabled = false;
			}
			case "weapons_dedicated" -> {
				TestHooks.setSimulatedDedicatedServer(true);
				ShipSettings.gravityEnabled = false;
			}
			case "weapons_pvp_off" -> {
				level.getGameRules().set(GameRules.PVP, false, level.getServer());
				WeaponSettings.mode = WeaponSettings.Mode.ON;
				ShipSettings.gravityEnabled = false;
			}
			case "projectiles_no_griefing" -> {
				level.getGameRules().set(GameRules.MOB_GRIEFING, false, level.getServer());
				ShipSettings.gravityEnabled = false;
			}
			case "weapons_off" -> {
				WeaponSettings.mode = WeaponSettings.Mode.OFF;
				ShipSettings.gravityEnabled = false;
			}
			case "unarmed", "unarmed_solo", "unarmed_gravity", "armed" -> {
				WeaponSettings.mode = setting.equals("armed") ? WeaponSettings.Mode.ON : WeaponSettings.Mode.OFF;
				TestHooks.setSimulatedSingleplayer(setting.equals("unarmed_solo"));
				volatileRules(level, true, true);
				level.getGameRules().set(ThrusterFlames.RULE, true, level.getServer());
				ShipSettings.gravityEnabled = setting.equals("unarmed_gravity");
			}
			case "weapon_blocks_off" -> {
				level.getGameRules().set(VanillaBlockDamage.RULE, false, level.getServer());
				WeaponSettings.mode = WeaponSettings.Mode.ON;
				ShipSettings.gravityEnabled = false;
			}
			case "blowout_off" -> PressureSettings.blowoutEnabled = false;
			case "remote", "remote_perf", "remote_churn" -> ShipSettings.gravityEnabled = false;
			case "remote_view", "remote_view_perf", "remote_view_flight", "remote_preload", "remote_far_view_off", "remote_unsimulated" -> {
				ShipSettings.gravityEnabled = false;
				// Le serveur de GameTest ne règle pas de distance de vue : celle d'un serveur courant.
				savedViewDistance = level.getServer().getPlayerList().getViewDistance();
				level.getServer().getPlayerList().setViewDistance(REMOTE_VIEW_DISTANCE);
				if (setting.equals("remote_preload")) {
					ShipSettings.shipProtection = ShipSettings.Protection.OFF;
					savedUnoccupiedTicks = ShipSettings.unoccupiedTicketTicks;
					ShipSettings.unoccupiedTicketTicks = REMOTE_UNOCCUPIED_TICKS;
				}
				if (setting.equals("remote_far_view_off")) {
					RemoteSettings.FAR_VIEW.set(0);
				}
			}
			case "remote_off" -> {
				RemoteSettings.ENABLED.set(0);
				ShipSettings.gravityEnabled = false;
			}
			case "autopilot" -> ShipSettings.gravityEnabled = false;
			case "camera", "camera_cap", "camera_slots", "camera_slots_gs" -> ShipSettings.gravityEnabled = false;
			case "camera_link", "camera_link_preload", "camera_link_frozen", "camera_link_perf", "camera_link_reactor", "camera_link_frozen_grid",
				"camera_link_settings", "camera_link_power_reload" -> {
				ShipSettings.gravityEnabled = false;
				// Distance de vue d'un serveur courant, comme la vue déportée : stations lointaines réellement hors de la vue du corps.
				savedViewDistance = level.getServer().getPlayerList().getViewDistance();
				level.getServer().getPlayerList().setViewDistance(REMOTE_VIEW_DISTANCE);
			}
			case "camera_perf" -> {
				TestHooks.setSliceLevels(Map.of(Level.END, 0));
				ShipSettings.gravityEnabled = false;
			}
			case "camera_gs_perf" -> {
				TestHooks.setSliceLevels(Map.of(Level.END, 0));
				ShipSettings.gravityEnabled = false;
				savedProgramMillis = ProgramSettings.tickMillisBudget;
				ProgramSettings.tickMillisBudget = 0.0;
			}
			case "attack_gs_perf" -> {
				// Revue du lot 8, I-2 : « attack » répétée contre une station d'un autre joueur, qu'on lit (tir ami coupé) ; gravité coupée.
				WeaponSettings.friendlyFire = false;
				ShipSettings.gravityEnabled = false;
			}
			case "remote_script" -> {
				// GS (lot 8) : tir ami coupé (attaque d'une cible alliée refusée), gravité coupée.
				WeaponSettings.friendlyFire = false;
				ShipSettings.gravityEnabled = false;
			}
			case "autopilot_gravity" -> ShipSettings.gravityEnabled = true;
			case "autopilot_tickets" -> {
				ShipSettings.gravityEnabled = false;
				savedUnoccupiedTicks = ShipSettings.unoccupiedTicketTicks;
				ShipSettings.unoccupiedTicketTicks = REMOTE_UNOCCUPIED_TICKS;
			}
			case "autopilot_cap" -> {
				ShipSettings.gravityEnabled = false;
				RemoteSettings.MAX_AUTOPILOTS_PER_OWNER.set(AUTOPILOT_CAP);
			}
			case "autopilot_perf", "autopilot_target_perf" -> {
				ShipSettings.gravityEnabled = false;
				RemoteSettings.MAX_AUTOPILOTS_PER_OWNER.set(AUTOPILOT_PERF_CAP);
			}
			case "autopilot_target", "autopilot_target_unarmed" -> {
				// Mode cible (lot 7) : volatils qui explosent au choc, tir ami coupé (cibles alliées refusées), gravité coupée.
				volatileRules(level, true, true);
				WeaponSettings.friendlyFire = false;
				ShipSettings.gravityEnabled = false;
			}
			case "space_slices" -> {
				TestHooks.setSliceLevels(Map.of(Level.END, 0, Level.NETHER, 1));
				ShipSettings.gravityEnabled = false;
			}
			case "earth_transit" -> {
				TestHooks.setSliceLevels(Map.of(Level.END, 0));
				TestHooks.setOrbitDestination(Level.NETHER);
				TestHooks.setEarthLayout(EarthTransitGameTests.TEST_EARTH);
				ShipSettings.gravityEnabled = false;
				EarthTransitGameTests.forceEarthChunks(level.getServer(), true);
			}
			case "earth_shadow" -> {
				TestHooks.setSunDirection(FORCED_SUN);
				TestHooks.setSliceLevels(Map.of(Level.END, 0, Level.NETHER, -1));
				TestHooks.setEarthLayout(SolarSpaceGameTests.SHADOW_EARTH);
				ShipSettings.gravityEnabled = false;
			}
			case "earth_clearance" -> {
				TestHooks.setSliceLevels(Map.of(Level.END, 0, Level.NETHER, 1));
				TestHooks.setOrbitDestination(Level.NETHER);
				TestHooks.setEarthLayout(EarthClearanceGameTests.TEST_EARTH);
				ShipSettings.gravityEnabled = false;
				EarthClearanceGameTests.forceEarthChunks(level.getServer(), true);
			}
			case "space_ghosts" -> {
				TestHooks.setSliceLevels(Map.of(Level.END, 0, Level.NETHER, 1));
				TestHooks.setGhostAllObservers(true);
				// Les passages y sont simulés par teleport (parfois au-delà d'un seuil) : pas de vrais passages qui les doubleraient.
				TestHooks.setSliceTransitsSuspended(true);
				ShipSettings.gravityEnabled = false;
				// Le serveur de GameTest ne règle pas de distance de vue (0, bornée à 2 chunks par ChunkMap) : 8, comme un serveur.
				savedViewDistance = level.getServer().getPlayerList().getViewDistance();
				level.getServer().getPlayerList().setViewDistance(GHOST_VIEW_DISTANCE);
			}
			case "crash_damage", "crash_blasts", "crash_chain", "crater_measure", "crater_crash", "crater_claims" -> ShipSettings.gravityEnabled = false;
			case "crater_off" -> {
				level.getGameRules().set(CollisionCraters.TERRAIN_DAMAGE, false, level.getServer());
				ShipSettings.gravityEnabled = false;
			}
			case "crater_rest" -> {
			}
			case "wheels", "drill_effects" -> {
			}
			case "blueprint_quota" -> {
				savedBlueprintPerPlayer = BlueprintSettings.perPlayer;
				savedBlueprintTotal = BlueprintSettings.total;
				savedUploadsPerPlayer = BlueprintSettings.uploadsPerPlayer;
				savedUploadsPerWorld = BlueprintSettings.uploadsPerWorld;
				savedUploadIdleDays = BlueprintSettings.uploadIdleDays;
				ShipSettings.gravityEnabled = false;
			}
			// Tailles réglables (ShipSizeGameTests) : les tests du lot les gardent changées plusieurs ticks ; remises au démontage. La
			// soudeuse de vaisseau à la taille maximale a son lot : ships.max_blocks y reste à la taille de son vaisseau.
			case "ship_sizes", "ship_size_welder" -> ShipSettings.gravityEnabled = false;
			case "impact" -> ShipSettings.gravityEnabled = false;
			case "thruster_vacuum" -> {
				savedAtmosphereFull = ShipSettings.atmosphereFullUntilY;
				savedAtmosphereZero = ShipSettings.atmosphereZeroY;
				ShipSettings.atmosphereFullUntilY = -1.0e7;
				ShipSettings.atmosphereZeroY = -1.0e7 + 1.0;
				ShipSettings.gravityEnabled = false;
			}
			case "impact_zero_g", "impact_unarmed" -> {
				if (setting.equals("impact_unarmed")) {
					WeaponSettings.mode = WeaponSettings.Mode.OFF;
				}
				TestHooks.setNaturalGravity(0.0);
				ShipSettings.gravityEnabled = false;
			}
			case "impact_pvp_off" -> {
				level.getGameRules().set(GameRules.PVP, false, level.getServer());
				TestHooks.setNaturalGravity(0.0);
				ShipSettings.gravityEnabled = false;
			}
			case "impact_no_fall" -> {
				level.getGameRules().set(GameRules.FALL_DAMAGE, false, level.getServer());
				ShipSettings.gravityEnabled = false;
			}
			case "crush_unarmed", "crush_armed", "crush_solo" -> {
				WeaponSettings.mode = setting.equals("crush_armed") ? WeaponSettings.Mode.ON : WeaponSettings.Mode.OFF;
				TestHooks.setSimulatedSingleplayer(setting.equals("crush_solo"));
				ShipSettings.gravityEnabled = false;
			}
			case "hull_guard_unchecked" -> {
				level.getGameRules().set(GameRules.PLAYER_MOVEMENT_CHECK, false, level.getServer());
				ShipSettings.gravityEnabled = false;
			}
			case "crash_rules" -> {
				ShipSettings.shipProtection = ShipSettings.Protection.ON;
				ShipSettings.gravityEnabled = false;
			}
			case "crash_pvp_off" -> {
				level.getGameRules().set(GameRules.PVP, false, level.getServer());
				ShipSettings.gravityEnabled = false;
			}
			case "crash_budget" -> {
				savedCrashBudget = ConstructionSettings.impactBlocksPerTick;
				ConstructionSettings.impactBlocksPerTick = CRASH_BUDGET;
				ShipSettings.gravityEnabled = false;
			}
			case "thruster_damage", "thruster_damage_perf", "thruster_damage_blasts" -> {
				level.getGameRules().set(ThrusterFlames.RULE, true, level.getServer());
				ShipSettings.gravityEnabled = false;
			}
			case "thruster_damage_harness" -> {
				ThrusterFlames.drainHits();
				FlameHitWitness.reset();
				TestHooks.setRecordFlameHits(true);
				level.getGameRules().set(ThrusterFlames.RULE, true, level.getServer());
			}
			case "thruster_damage_harness_zero_g" -> {
				ThrusterFlames.drainHits();
				FlameHitWitness.reset();
				TestHooks.setRecordFlameHits(true);
				level.getGameRules().set(ThrusterFlames.RULE, true, level.getServer());
				ShipSettings.gravityEnabled = false;
			}
			case "thruster_damage_budget" -> {
				savedThrusterBudget = ThrusterDamageSettings.maxCellVisitsPerTick;
				ThrusterDamageSettings.maxCellVisitsPerTick = THRUSTER_BUDGET;
				level.getGameRules().set(ThrusterFlames.RULE, true, level.getServer());
				ShipSettings.gravityEnabled = false;
			}
			case "thruster_damage_breaks" -> {
				savedThrusterBreaks = ThrusterDamageSettings.maxGridBreaksPerTick;
				ThrusterDamageSettings.maxGridBreaksPerTick = THRUSTER_BREAKS;
				level.getGameRules().set(ThrusterFlames.RULE, true, level.getServer());
				ShipSettings.gravityEnabled = false;
			}
			case "thruster_damage_vacuum", "thruster_damage_perf_ion" -> {
				savedAtmosphereFull = ShipSettings.atmosphereFullUntilY;
				savedAtmosphereZero = ShipSettings.atmosphereZeroY;
				ShipSettings.atmosphereFullUntilY = -1.0e7;
				ShipSettings.atmosphereZeroY = -1.0e7 + 1.0;
				level.getGameRules().set(ThrusterFlames.RULE, true, level.getServer());
				ShipSettings.gravityEnabled = false;
			}
			case "thruster_damage_pvp_off" -> {
				level.getGameRules().set(GameRules.PVP, false, level.getServer());
				level.getGameRules().set(ThrusterFlames.RULE, true, level.getServer());
				ShipSettings.gravityEnabled = false;
			}
			case "thruster_damage_off" -> {
				level.getGameRules().set(ThrusterFlames.RULE, false, level.getServer());
				ShipSettings.gravityEnabled = false;
			}
			case "thruster_damage_passive", "thruster_damage_claims" -> {
				savedDamagePassiveEntities = WeaponSettings.damagePassiveEntities;
				WeaponSettings.damagePassiveEntities = true;
				level.getGameRules().set(ThrusterFlames.RULE, true, level.getServer());
				level.getGameRules().set(TerrainClaims.RULE, setting.equals("thruster_damage_claims"), level.getServer());
				ShipSettings.gravityEnabled = false;
			}
			case "reactor_blasts" -> {
				volatileRules(level, true, true);
				level.getGameRules().set(ThrusterFlames.RULE, true, level.getServer());
				ShipSettings.gravityEnabled = false;
			}
			case "reactor_blasts_perf", "reactor_blasts_perf_chain", "reactor_blasts_perf_ship", "reactor_blasts_drones" -> {
				volatileRules(level, true, true);
				ShipSettings.gravityEnabled = false;
			}
			case "reactor_blasts_off" -> {
				volatileRules(level, false, true);
				ShipSettings.gravityEnabled = false;
			}
			case "reactor_terrain_off" -> {
				volatileRules(level, true, false);
				ShipSettings.gravityEnabled = false;
			}
			case "reactor_blasts_no_ships" -> {
				WeaponSettings.damageShips = false;
				volatileRules(level, true, true);
				ShipSettings.gravityEnabled = false;
			}
			case "reactor_blasts_pvp_off" -> {
				level.getGameRules().set(GameRules.PVP, false, level.getServer());
				volatileRules(level, true, true);
				ShipSettings.gravityEnabled = false;
			}
			case "reactor_terrain_claims" -> {
				volatileRules(level, true, true);
				level.getGameRules().set(TerrainClaims.RULE, true, level.getServer());
				ShipSettings.gravityEnabled = false;
			}
			case "reactor_blasts_coop" -> {
				ShipSettings.shipProtection = ShipSettings.Protection.ON;
				level.getGameRules().set(AccessRules.BREAK_OTHERS_PROPERTY, false, level.getServer());
				volatileRules(level, true, true);
				ShipSettings.gravityEnabled = false;
			}
			case "reactor_blasts_cap" -> {
				savedReactorCap = ConstructionSettings.maxReactorBlastsPerChain;
				ConstructionSettings.maxReactorBlastsPerChain = REACTOR_CAP;
				volatileRules(level, true, true);
				ShipSettings.gravityEnabled = false;
			}
			case "reactor_blasts_slow" -> {
				savedBlastWork = ConstructionSettings.blastWorkPerTick;
				savedSplitHold = ConstructionSettings.maxSplitHoldTicks;
				savedBacklogFactor = ConstructionSettings.blastBacklogFactor;
				ConstructionSettings.blastWorkPerTick = SLOW_BLAST_WORK;
				ConstructionSettings.maxSplitHoldTicks = SLOW_SPLIT_HOLD;
				ConstructionSettings.blastBacklogFactor = SLOW_BACKLOG_FACTOR;
				volatileRules(level, true, true);
				ShipSettings.gravityEnabled = false;
			}
			case "reactor_terrain_items" -> {
				savedTerrainItems = ConstructionSettings.blastTerrainMaxItems;
				ConstructionSettings.blastTerrainMaxItems = TERRAIN_ITEMS;
				level.getGameRules().set(GameRules.BLOCK_EXPLOSION_DROP_DECAY, false, level.getServer());
				volatileRules(level, true, true);
				ShipSettings.gravityEnabled = false;
			}
			default -> throw new IllegalArgumentException("réglage de test inconnu : " + setting);
		}
		return gravity;
	}

	/**
	 * Retire les vaisseaux encore chargés dans le niveau au début d'un lot qui n'en tolère aucun ({@code projectiles_no_ships} : la
	 * passerelle des projectiles n'y prend son chemin rapide que si le niveau n'a aucun vaisseau). La grille des tests n'est jamais
	 * vidée entre deux lots, et des vaisseaux survivent à leur test dans des chunks restés chargés : têtes refaites par une base
	 * d'articulation du monde, vaisseaux figés sous le monde, vaisseaux sortis de leur zone. Les lots passent l'un après l'autre :
	 * aucun test d'un autre lot ne tourne pendant celui-ci.
	 */
	private static void discardLeftoverShips(ServerLevel level) {
		List<ShipEntity> leftovers = List.copyOf(ShipManager.get(level).ships());
		if (leftovers.isEmpty()) {
			return;
		}
		StringBuilder where = new StringBuilder();
		for (ShipEntity ship : leftovers) {
			where.append(where.isEmpty() ? "" : ", ").append(ship.getId()).append(" en ").append(ship.blockPosition().toShortString());
			ship.discard();
		}
		SpaceCraft.LOGGER.info("[Environnement] {} vaisseau(x) laissé(s) par les lots précédents retiré(s) : {}", leftovers.size(), where);
	}

	@Override
	public void teardown(ServerLevel level, Boolean gravity) {
		if (setting.equals("tick_freeze")) {
			// Un test interrompu ne doit pas laisser le serveur gelé.
			level.getServer().tickRateManager().setFrozen(false);
		}
		if (setting.equals("earth_transit")) {
			EarthTransitGameTests.forceEarthChunks(level.getServer(), false);
		}
		if (setting.equals("earth_clearance")) {
			EarthClearanceGameTests.forceEarthChunks(level.getServer(), false);
		}
		// Valeur du harnais (SpaceCraftTestMod), rendue après chaque lot : les autres ne brûlent rien. Rendue seulement après certains lots,
		// elle restait vraie après « armed », jusqu'au lot par défaut quand il suivait de près (ordre des lots tiré au hasard).
		level.getGameRules().set(ThrusterFlames.RULE, false, level.getServer());
		if (setting.equals("thruster_damage_passive") || setting.equals("thruster_damage_claims")) {
			WeaponSettings.damagePassiveEntities = savedDamagePassiveEntities;
		}
		if (setting.endsWith("_claims")) {
			// D1 : valeur par défaut, les protections ne gardent pas le terrain.
			level.getGameRules().set(TerrainClaims.RULE, false, level.getServer());
		}
		if (setting.startsWith("thruster_damage_harness")) {
			// Journal des coups et classement du témoin vidés ; le crochet est retiré avec les autres (TestHooks.reset).
			ThrusterFlames.drainHits();
			FlameHitWitness.reset();
		}
		if (setting.equals("thruster_damage_budget") && savedThrusterBudget > 0) {
			ThrusterDamageSettings.maxCellVisitsPerTick = savedThrusterBudget;
			savedThrusterBudget = -1;
		}
		if (setting.equals("thruster_damage_breaks") && savedThrusterBreaks > 0) {
			ThrusterDamageSettings.maxGridBreaksPerTick = savedThrusterBreaks;
			savedThrusterBreaks = -1;
		}
		if (setting.endsWith("_pvp_off")) {
			level.getGameRules().set(GameRules.PVP, true, level.getServer());
		}
		if (setting.equals("space_ghosts") || setting.startsWith("remote_view") || setting.equals("remote_preload")
			|| setting.equals("remote_far_view_off") || setting.equals("remote_unsimulated") || setting.startsWith("camera_link")) {
			level.getServer().getPlayerList().setViewDistance(savedViewDistance);
		}
		if ((setting.equals("remote_preload") || setting.equals("autopilot_tickets")) && savedUnoccupiedTicks >= 0) {
			ShipSettings.unoccupiedTicketTicks = savedUnoccupiedTicks;
			savedUnoccupiedTicks = -1;
		}
		if (setting.equals("remote_far_view_off") || setting.equals("remote_unsimulated") || setting.equals("camera_link_settings")) {
			RemoteSettings.FAR_VIEW.reset();
		}
		if (setting.equals("camera_link_settings")) {
			com.spacecraft.remote.camera.CameraSettings.LINKED_VIEW_RADIUS.reset();
		}
		if (setting.equals("crater_off")) {
			level.getGameRules().set(CollisionCraters.TERRAIN_DAMAGE, true, level.getServer());
		}
		if (setting.equals("weapon_blocks_off")) {
			level.getGameRules().set(VanillaBlockDamage.RULE, true, level.getServer());
		}
		if (setting.equals("ownership_coop")) {
			level.getGameRules().set(AccessRules.BREAK_OTHERS_PROPERTY, true, level.getServer());
		}
		if (setting.equals("reactor_blasts_cap") && savedReactorCap > 0) {
			ConstructionSettings.maxReactorBlastsPerChain = savedReactorCap;
			savedReactorCap = -1;
		}
		if (setting.equals("reactor_blasts_slow") && savedBlastWork > 0) {
			ConstructionSettings.blastWorkPerTick = savedBlastWork;
			ConstructionSettings.maxSplitHoldTicks = savedSplitHold;
			ConstructionSettings.blastBacklogFactor = savedBacklogFactor;
			savedBlastWork = -1;
			savedSplitHold = -1;
			savedBacklogFactor = -1;
		}
		if (setting.equals("reactor_terrain_items")) {
			if (savedTerrainItems >= 0) {
				ConstructionSettings.blastTerrainMaxItems = savedTerrainItems;
				savedTerrainItems = -1;
			}
			level.getGameRules().set(GameRules.BLOCK_EXPLOSION_DROP_DECAY, true, level.getServer());
		}
		// Valeurs du harnais (SpaceCraftTestMod) rendues après chaque lot : les autres n'ont ni explosion de réacteur ni terrain creusé.
		// Revue du build de la 0.3.0 : autopilot_target les active aussi ; rendues seulement après les lots reactor_*, elles restaient
		// vraies pour les lots suivants (un réacteur chargé meulé y explosait : uranium perdu, ReactorGameTests et SmallReactorGameTests).
		volatileRules(level, false, false);
		if (setting.startsWith("reactor_")) {
			// Casse de la propriété d'autrui : valeur du harnais.
			level.getGameRules().set(AccessRules.BREAK_OTHERS_PROPERTY, true, level.getServer());
		}
		if (setting.equals("impact_no_fall")) {
			level.getGameRules().set(GameRules.FALL_DAMAGE, true, level.getServer());
		}
		if (setting.equals("projectiles_no_griefing")) {
			level.getGameRules().set(GameRules.MOB_GRIEFING, true, level.getServer());
		}
		if (setting.equals("hull_guard_unchecked")) {
			level.getGameRules().set(GameRules.PLAYER_MOVEMENT_CHECK, true, level.getServer());
		}
		if (setting.equals("blueprint_quota") && savedBlueprintPerPlayer > 0) {
			BlueprintSettings.perPlayer = savedBlueprintPerPlayer;
			BlueprintSettings.total = savedBlueprintTotal;
			BlueprintSettings.uploadsPerPlayer = savedUploadsPerPlayer;
			BlueprintSettings.uploadsPerWorld = savedUploadsPerWorld;
			BlueprintSettings.uploadIdleDays = savedUploadIdleDays;
			savedBlueprintPerPlayer = -1;
		}
		if (setting.equals("ship_sizes") || setting.equals("ship_size_welder")) {
			ShipSettings.SIZE_SETTINGS.forEach(IntSetting::reset);
			BlueprintSettings.SIZE_SETTINGS.forEach(IntSetting::reset);
		}
		if (setting.startsWith("grab_breakaway")) {
			DockSettings.ALL.forEach(IntSetting::reset);
		}
		if ((setting.equals("thruster_vacuum") || setting.equals("thruster_damage_vacuum") || setting.equals("thruster_damage_perf_ion"))
			&& !Double.isNaN(savedAtmosphereFull)) {
			ShipSettings.atmosphereFullUntilY = savedAtmosphereFull;
			ShipSettings.atmosphereZeroY = savedAtmosphereZero;
			savedAtmosphereFull = Double.NaN;
		}
		if (setting.equals("logic_carry") && savedCarry != null) {
			LogicSettings.deferredQueueMax = savedCarry[0];
			LogicSettings.deferredReservedForPlayers = savedCarry[1];
			LogicSettings.deferredPerConstruct = savedCarry[2];
			LogicSettings.deferredWorkPerTick = savedCarry[3];
			savedCarry = null;
		}
		if (setting.equals("logic_starve") && savedStarve != null) {
			LogicSettings.deferredWorkPerTick = savedStarve[0];
			LogicSettings.visitsPerConstructPerTick = savedStarve[1];
			savedStarve = null;
		}
		if ((setting.equals("load_grids") || setting.equals("load_audit_solo")) && savedGridBudget >= 0L) {
			StaticGridManager.rebuildCellsPerTick = savedGridBudget;
			savedGridBudget = -1L;
		}
		if (setting.equals("load_sync") && savedSyncBytes != null) {
			ShipContentsSync.byteCapacity = savedSyncBytes[0];
			ShipContentsSync.byteRefillPerTick = savedSyncBytes[1];
			savedSyncBytes = null;
		}
		if (setting.equals("camera_gs_perf") && !Double.isNaN(savedProgramMillis)) {
			ProgramSettings.tickMillisBudget = savedProgramMillis;
			savedProgramMillis = Double.NaN;
		}
		if (setting.equals("crash_budget") && savedCrashBudget > 0) {
			ConstructionSettings.impactBlocksPerTick = savedCrashBudget;
			savedCrashBudget = -1;
		}
		if (setting.equals("remote_off")) {
			RemoteSettings.ENABLED.reset();
		}
		if (setting.equals("autopilot_cap") || setting.equals("autopilot_perf") || setting.equals("autopilot_target_perf")) {
			RemoteSettings.MAX_AUTOPILOTS_PER_OWNER.reset();
		}
		WeaponSettings.apply(WeaponSettings.Rules.DEFAULTS);
		TestHooks.reset();
		ProgramSettings.mode = ProgramSettings.Mode.ON;
		PressureSettings.blowoutEnabled = true;
		ShipSettings.shipProtection = ShipSettings.Protection.AUTO;
		ShipSettings.gravityEnabled = gravity;
	}

	/** Règles de jeu des blocs volatils : explosions des réacteurs ({@code reactors}) et terrain creusé ({@code terrain}). */
	private static void volatileRules(ServerLevel level, boolean reactors, boolean terrain) {
		level.getGameRules().set(BlastJobs.REACTOR_EXPLOSIONS, reactors, level.getServer());
		level.getGameRules().set(BlastJobs.VOLATILE_TERRAIN_DAMAGE, terrain, level.getServer());
	}

	@Override
	public MapCodec<SettingEnvironment> codec() {
		return CODEC;
	}
}
