package com.spacecraft.content.block.multicell;

import net.minecraft.core.Direction;

/**
 * Définitions des blocs de plusieurs cases (MULTICELL_DESIGN, décision 7) : une constante par bloc, validée au chargement de la
 * classe (donc à l'enregistrement des blocs).
 */
public final class MultiCellSpecs {
	/**
	 * Assembleur (fiche 01), couché : 2 cases en profondeur, avant = pupitre en z = 0. Case principale (0,0,0) = tête ; quatre
	 * ports d'inventaire : flancs et dessous de la tête, dos de la cellule. Les deux cases laissent passer la lumière : le pupitre
	 * de la tête est tourné (quads non alignés, éclairés par leur propre case) et la cellule de travail est ouverte.
	 */
	public static final MultiCellSpec ASSEMBLER = MultiCellSpec.box(1, 1, 2)
		.upright()
		.main(0, 0, 0)
		.conveyorPort(0, 0, 0, Direction.EAST)
		.conveyorPort(0, 0, 0, Direction.WEST)
		.conveyorPort(0, 0, 0, Direction.DOWN)
		.conveyorPort(0, 0, 1, Direction.SOUTH)
		.lightPassing(0, 0, 0)
		.lightPassing(0, 0, 1)
		.build();

	/**
	 * Kit de survie (REFONTE_BLOCS_PLAN), bloc d'une case en relief : mode dégénéré d'une case (pas de propriété
	 * {@code part}), debout, 24 orientations. Deux ports d'inventaire, comme dans SE : les flancs est et ouest du modèle (D5), aux
	 * moyeux des deux dévidoirs d'axe est-ouest (manchons 6 × 6 dessinés). La case laisse passer la lumière : les dévidoirs sont à
	 * l'air libre entre la colonne et les contreforts, en couronnes de facettes tournées (quads non alignés, éclairés par la case
	 * elle-même, noirs si elle était fermée). Modèle d'application pour les blocs d'une case refaits en relief.
	 */
	public static final MultiCellSpec SURVIVAL_KIT = MultiCellSpec.box(1, 1, 1)
		.upright()
		.conveyorPort(0, 0, 0, Direction.EAST)
		.conveyorPort(0, 0, 0, Direction.WEST)
		.lightPassing(0, 0, 0)
		.build();

	/**
	 * Batterie (fiche 04), bloc d'une case en relief : mode dégénéré d'une case, debout, 24 orientations. Aucun port : une batterie
	 * n'est reliée qu'au réseau électrique, jamais aux convoyeurs (comme dans SE). La case laisse passer la lumière : les cellules et le
	 * compteur sont des faces en retrait, éclairées par la case elle-même, qui sortiraient noires si elle était fermée ; en contrepartie, un mur de batteries atténue la lumière de 1 par bloc.
	 */
	public static final MultiCellSpec BATTERY = MultiCellSpec.box(1, 1, 1)
		.upright()
		.lightPassing(0, 0, 0)
		.build();

	/**
	 * Batterie avancée (fiche 05, REFONTE_BLOCS_PLAN D2) : 2×2×2 cases, debout, 24 orientations, case principale (0,0,0) par défaut.
	 * Aucun port (réseau électrique seul, comme la batterie). Les huit cases laissent passer la lumière (faces en retrait) et sont toutes
	 * visuelles : la charge ({@code BatteryBlock#CHARGE}) y est recopiée, le modèle ne la montre que sur les quatre du bas.
	 */
	public static final MultiCellSpec ADVANCED_BATTERY = MultiCellSpec.box(2, 2, 2)
		.upright()
		.visualCells(
			0, 0, 0, 1, 0, 0, 0, 1, 0, 1, 1, 0,
			0, 0, 1, 1, 0, 1, 0, 1, 1, 1, 1, 1)
		.allLightPassing()
		.build();

	/**
	 * Propulseur atmosphérique (fiche 07, modèle retourné le 2026-11-11), turbosoufflante couchée : 1×1×2, avant (dos rond, sortie
	 * du flux : flamme blanche par son creux) en z = 0, hélice à 8 pales dans la case arrière, contre la coque. Pose {@code FACE_OUT}
	 * (avant vers le joueur) ; case principale = le fond (0, 0, 1), celle de l'hélice : posé sur une coque, la lèvre touche la face
	 * visée et le corps s'étend vers l'extérieur. Aucun port (pas un bloc de convoyeur). Les deux cases laissent passer la lumière :
	 * capot et bride ronds, qui n'atteignent pas les coins des cases ; ventilateur et stator en retrait dans le conduit.
	 */
	public static final MultiCellSpec ATMOSPHERIC_THRUSTER = MultiCellSpec.box(1, 1, 2)
		.faceOut()
		.main(0, 0, 1)
		.lightPassing(0, 0, 0)
		.lightPassing(0, 0, 1)
		.build();

	/**
	 * Grand propulseur atmosphérique (fiche 07b, modèle retourné) : le petit agrandi deux fois, 2 de large × 2 de haut × 4 de long, dos
	 * rond en z = 0 (sortie de la poussée, flamme blanche), hélice dans la tranche arrière, contre la coque. Pose {@code FACE_OUT} ; case
	 * principale (0, 0, 3), au fond et en bas comme celle
	 * des autres propulseurs à empreinte : c'est aussi la case de contact que le solveur pose sur la case visée contre une face (à
	 * égalité de distance au centre, le plus petit indice). Aucun port. Toutes les cases laissent passer la lumière (capot et bride
	 * ronds, ventilateur en retrait dans le conduit), comme celles du petit.
	 */
	public static final MultiCellSpec LARGE_ATMOSPHERIC_THRUSTER = MultiCellSpec.box(2, 2, 4).faceOut().main(0, 0, 3).allLightPassing().build();

	/**
	 * Gros propulseur ionique (fiche 08b, image d'inspiration du joueur) : 3 de large × 2 de haut × 4 de long, grande tuyère ronde
	 * en z = 0. Pose {@code FACE_OUT}, case principale (1, 0, 3), aucun port, toutes les cases laissent passer la lumière.
	 */
	public static final MultiCellSpec LARGE_ION_THRUSTER = MultiCellSpec.box(3, 2, 4).faceOut().main(1, 0, 3).allLightPassing().build();

	/**
	 * Propulseur ionique (fiche 08), couché : 1×1×2, avant (tuyère ronde à grille d'émission, sortie de la poussée) en z = 0, dos au
	 * fond. Pose {@code FACE_OUT} ; case principale = le dos (0, 0, 1). Aucun port (relié au seul réseau électrique). Les deux cases
	 * laissent passer la lumière : nacelle en facettes et tuyère ronde n'atteignent pas les coins des cases, la grille est en retrait
	 * au fond de la tuyère.
	 */
	public static final MultiCellSpec ION_THRUSTER = MultiCellSpec.box(1, 1, 2)
		.faceOut()
		.main(0, 0, 1)
		.lightPassing(0, 0, 0)
		.lightPassing(0, 0, 1)
		.build();

	/**
	 * Trieur de convoyeurs (fiche 10), une case : avant (nord du modèle, port de sortie) et arrière (sud, port d'entrée), seuls ports ;
	 * aucun manchon sur les flancs. Pose {@code FACE_OUT} : l'avant sort de la face cliquée, le dos s'appuie contre le réseau source.
	 * 24 orientations. La case laisse passer la lumière : le caisson n'atteint pas les coins.
	 */
	public static final MultiCellSpec CONVEYOR_SORTER = MultiCellSpec.box(1, 1, 1)
		.faceOut()
		.conveyorPort(0, 0, 0, Direction.NORTH)
		.conveyorPort(0, 0, 0, Direction.SOUTH)
		.lightPassing(0, 0, 0)
		.build();

	/**
	 * Commande à distance (fiche 11, REMOTE_CONTROL_DESIGN), une case : caisson bas à baie avant (écran, voyant) sous une tête radio.
	 * Pose « debout, avant selon le regard », comme le poste de pilotage : le haut et l'avant du bloc seront ceux du pilote
	 * automatique. 24 orientations. Aucun port (réseau électrique seul). La case laisse passer la lumière : la moitié haute est ouverte
	 * et la parabole tournée (quads non alignés). Collision : cube plein (règle du cadre de la fiche) ; posée dans une coque, elle
	 * la ferme.
	 */
	public static final MultiCellSpec REMOTE_CONTROL = MultiCellSpec.box(1, 1, 1)
		.uprightForward()
		.lightPassing(0, 0, 0)
		.build();

	/**
	 * Caméra (fiche 12, REMOTE_CONTROL_DESIGN), une case : fût et lentille au nord du modèle, platine au dos. Pose {@code FACE_OUT} :
	 * la platine s'appuie contre la face cliquée, la lentille en sort. 24 orientations. Aucun port (réseau électrique seul). La case
	 * laisse passer la lumière (la caméra n'en occupe qu'une partie). Collision réduite à l'enveloppe du modèle (2–14 × 2–14 × 0,5–16) :
	 * seule la platine touche l'enveloppe du cube, au dos.
	 */
	public static final MultiCellSpec CAMERA = MultiCellSpec.box(1, 1, 1)
		.faceOut()
		.collision(2, 2, 0.5, 14, 14, 16)
		.lightPassing(0, 0, 0)
		.build();

	/**
	 * Propulseur à hydrogène (fiche 09), couché : 2 cases en profondeur, avant (cloche, sortie de la poussée) en z = 0, case principale
	 * au fond (0, 0, 1). Pose {@code FACE_OUT}. Cinq ports, tous sur la case du fond : dos et quatre flancs ; jamais par la tuyère ni
	 * par la case de la cloche (la face interne relie les deux cases). Les deux cases laissent passer la lumière : l'intérieur de la
	 * cloche et les pièces en saillie sont des faces en retrait.
	 */
	public static final MultiCellSpec HYDROGEN_THRUSTER = MultiCellSpec.box(1, 1, 2)
		.faceOut()
		.main(0, 0, 1)
		.conveyorPort(0, 0, 1, Direction.SOUTH)
		.conveyorPort(0, 0, 1, Direction.EAST)
		.conveyorPort(0, 0, 1, Direction.WEST)
		.conveyorPort(0, 0, 1, Direction.UP)
		.conveyorPort(0, 0, 1, Direction.DOWN)
		.lightPassing(0, 0, 0)
		.lightPassing(0, 0, 1)
		.build();

	/**
	 * Gros propulseur à hydrogène (fiche 09b, image d'inspiration du joueur) : 4 de large × 3 de haut × 4 de long, cloche en z = 0
	 * (sortie de la poussée). Pose {@code FACE_OUT} ; case principale (1, 0, 3), en bas et au fond (à égalité de distance au centre,
	 * le plus petit indice, comme les autres propulseurs à empreinte). Cinq ports, tous sur la tranche du fond (z = 3), jamais par la
	 * tuyère : dos et dessous de la case principale, flanc est (3, 0, 3), flanc ouest (0, 0, 3), dessus (1, 2, 3) ; les faces
	 * internes relient ces cases à la case principale, qui porte la block entity. Toutes les cases laissent passer la lumière.
	 */
	public static final MultiCellSpec LARGE_HYDROGEN_THRUSTER = MultiCellSpec.box(4, 3, 4)
		.faceOut()
		.main(1, 0, 3)
		.conveyorPort(1, 0, 3, Direction.SOUTH)
		.conveyorPort(3, 0, 3, Direction.EAST)
		.conveyorPort(0, 0, 3, Direction.WEST)
		.conveyorPort(1, 2, 3, Direction.UP)
		.conveyorPort(1, 0, 3, Direction.DOWN)
		.allLightPassing()
		.build();

	/**
	 * Petit réacteur (fiche 06, REFONTE_BLOCS_PLAN D3) : 2×2×2 cases, debout, 24 orientations, case principale (0,0,0) par défaut.
	 * Deux ports d'inventaire sur deux faces adjacentes du bas, comme dans SE : dos de (0,0,1) et flanc est de (1,0,0) ; jamais par la
	 * façade. Les huit cases laissent passer la lumière et sont toutes visuelles (cœur vu par les quatre faces : {@code active}).
	 */
	public static final MultiCellSpec SMALL_REACTOR = MultiCellSpec.box(2, 2, 2)
		.upright()
		.conveyorPort(0, 0, 1, Direction.SOUTH)
		.conveyorPort(1, 0, 0, Direction.EAST)
		.visualCells(
			0, 0, 0, 1, 0, 0, 0, 1, 0, 1, 1, 0,
			0, 0, 1, 1, 0, 1, 0, 1, 1, 1, 1, 1)
		.allLightPassing()
		.build();

	/**
	 * Grand réacteur (REFONTE_BLOCS_PLAN D4) : 3×3×3 cases, debout, 24 orientations. Case principale (1,0,1), au centre du bas, sur
	 * l'enveloppe et au contact du sol (la case par défaut serait (1,1,1), intérieure). Deux ports d'inventaire sur deux faces
	 * adjacentes du berceau, comme dans SE : dos de (1,0,2) et flanc est de (2,0,1). Toutes les cases laissent passer la lumière ; la
	 * case centrale (1,1,1) est intérieure (modèle vide). Cases visuelles : la ceinture de la couche du milieu (les huit cases de
	 * l'enveloppe en y = 1) ; collision en cubes pleins.
	 */
	public static final MultiCellSpec LARGE_REACTOR = MultiCellSpec.box(3, 3, 3)
		.upright()
		.main(1, 0, 1)
		.conveyorPort(1, 0, 2, Direction.SOUTH)
		.conveyorPort(2, 0, 1, Direction.EAST)
		.visualCells(
			0, 1, 0, 1, 1, 0, 2, 1, 0,
			0, 1, 1, 2, 1, 1,
			0, 1, 2, 1, 1, 2, 2, 1, 2)
		.allLightPassing()
		.build();

	/**
	 * Raffinerie (fiche 02), debout : 2×4×2 cases, avant = bouche de fonte en z = 0. Case principale (0,1,0), la centrale par défaut
	 * (case avant-ouest de la bouche, à mi-hauteur de main). Quatre ports d'inventaire, comme dans SE : bas de la façade (1,0,0),
	 * dos (0,0,1), dessus de la trémie (0,3,1), dessous (1,0,1). Les seize cases laissent passer la lumière : chacune porte des faces
	 * en retrait éclairées par sa propre case, qui sortiraient noires si elle était
	 * fermée ; en contrepartie, un mur de raffineries n'arrête pas la lumière (atténuation 1 par case). Les seize cases sont visuelles :
	 * l'état {@code active} ({@code RefineryBlock#ACTIVE}) est recopié sur toute la tour ; le modèle le montre sur les quatre cases du four
	 * en y = 1, sur les deux du bas de la façade et sur la cheminée (1,3,0), les autres gardent leur gabarit de repos.
	 */
	public static final MultiCellSpec REFINERY = MultiCellSpec.box(2, 4, 2)
		.upright()
		.main(0, 1, 0)
		.conveyorPort(1, 0, 0, Direction.NORTH)
		.conveyorPort(0, 0, 1, Direction.SOUTH)
		.conveyorPort(0, 3, 1, Direction.UP)
		.conveyorPort(1, 0, 1, Direction.DOWN)
		.lightPassing(0, 0, 0).lightPassing(1, 0, 0).lightPassing(0, 0, 1).lightPassing(1, 0, 1)
		.lightPassing(0, 1, 0).lightPassing(1, 1, 0).lightPassing(0, 1, 1).lightPassing(1, 1, 1)
		.lightPassing(0, 2, 0).lightPassing(1, 2, 0).lightPassing(0, 2, 1).lightPassing(1, 2, 1)
		.lightPassing(0, 3, 0).lightPassing(1, 3, 0).lightPassing(0, 3, 1).lightPassing(1, 3, 1)
		.visualCells(
			0, 0, 0, 1, 0, 0, 0, 0, 1, 1, 0, 1,
			0, 1, 0, 1, 1, 0, 0, 1, 1, 1, 1, 1,
			0, 2, 0, 1, 2, 0, 0, 2, 1, 1, 2, 1,
			0, 3, 0, 1, 3, 0, 0, 3, 1, 1, 3, 1)
		.build();

	/**
	 * Poste de pilotage (COCKPIT_L_DESIGN §4.2, décision finale du joueur du 2026-11-12) : boîte pleine de 1 de large × 2 de haut × 3
	 * de long, avant au nord (z = 0). Case principale (0,0,1) = le siège ; (0,1,1) = la verrière autour de la tête ; (0,0,0) = le nez,
	 * où vont les jambes, et son pédalier ; (0,1,0) = le pare-brise à 45° au-dessus du nez ; (0,0,2) et (0,1,2) = la masse opaque
	 * arrière, sur toute la hauteur. Pose « debout, avant selon le regard » : le pilote regarde comme le poseur. Deux ports de
	 * convoyeur (décision D2) : sous le siège et au dos de la case arrière du bas. Les six cases laissent passer la lumière :
	 * l'intérieur creux, dont les faces ne sont pas sur les faces des cases, est éclairé par ses propres cases.
	 */
	public static final MultiCellSpec COCKPIT = MultiCellSpec.box(1, 2, 3)
		.uprightForward()
		.main(0, 0, 1)
		.conveyorPort(0, 0, 1, Direction.DOWN)
		.conveyorPort(0, 0, 2, Direction.SOUTH)
		.allLightPassing()
		.build();

	// --- Successeurs des anciens blocs d'une case (BLOCS_GRANDE_TAILLE_DESIGN ; tailles et ports : INSTALLATION_BLOCS_RELIEF) ------------
	// La case principale est la case qui travaille (bouche, face de travail, pied), à la place de l'ancien bloc. Toutes les cases laissent
	// passer la lumière : faces en retrait et pièces inclinées sont éclairées par leur propre case.

	/** Réservoirs d'oxygène et d'hydrogène, debout, 1×2×1 : ports au dos et sous la case du bas, sur le dessus de celle du haut. */
	public static final MultiCellSpec GAS_TANK_1X2X1 = MultiCellSpec.box(1, 2, 1)
		.upright()
		.main(0, 0, 0)
		.conveyorPort(0, 0, 0, Direction.SOUTH)
		.conveyorPort(0, 0, 0, Direction.DOWN)
		.conveyorPort(0, 1, 0, Direction.UP)
		.allLightPassing()
		.build();

	/** Générateur O2/H2, debout, 1×2×1 : ports au dos des deux cases et sous celle du bas. */
	public static final MultiCellSpec OXYGEN_HYDROGEN_GENERATOR_1X2X1 = MultiCellSpec.box(1, 2, 1)
		.upright()
		.main(0, 0, 0)
		.conveyorPort(0, 0, 0, Direction.SOUTH)
		.conveyorPort(0, 0, 0, Direction.DOWN)
		.conveyorPort(0, 1, 0, Direction.SOUTH)
		.allLightPassing()
		.build();

	/** Moteur à hydrogène, 1×1×2 : ports aux flancs et sous la case avant, au dos de la case arrière. */
	public static final MultiCellSpec HYDROGEN_ENGINE_1X1X2 = MultiCellSpec.box(1, 1, 2)
		.upright()
		.main(0, 0, 0)
		.conveyorPort(0, 0, 0, Direction.EAST)
		.conveyorPort(0, 0, 0, Direction.WEST)
		.conveyorPort(0, 0, 0, Direction.DOWN)
		.conveyorPort(0, 0, 1, Direction.SOUTH)
		.allLightPassing()
		.build();

	/**
	 * Panneaux solaires, 4×2×1 : cellules sur la face avant, tournée hors du support. Aucun port. Collision : la dalle, qui couvre toute la
	 * face avant, et ses deux longerons ; le vide derrière elle reste ouvert.
	 */
	public static final MultiCellSpec SOLAR_PANEL_4X2X1 = MultiCellSpec.box(4, 2, 1)
		.faceOut()
		.main(1, 0, 0)
		.collision(
			0, 0, 0, 64, 32, 2.5,
			17, 0, 2.5, 21, 32, 16,
			43, 0, 2.5, 47, 32, 16)
		.allLightPassing()
		.build();

	/** Grand conteneur, 3×3×3 : un port au centre de chaque face, sauf l'avant. */
	public static final MultiCellSpec LARGE_CARGO_CONTAINER_3X3X3 = MultiCellSpec.box(3, 3, 3)
		.upright()
		.main(1, 0, 1)
		.conveyorPort(2, 1, 1, Direction.EAST)
		.conveyorPort(0, 1, 1, Direction.WEST)
		.conveyorPort(1, 1, 2, Direction.SOUTH)
		.conveyorPort(1, 2, 1, Direction.UP)
		.conveyorPort(1, 0, 1, Direction.DOWN)
		.allLightPassing()
		.build();

	/**
	 * Salle médicale, 2×1×2 : ports au dos des deux cases arrière. Trois cases pleines ; la quatrième, à l'avant droit, est la place du
	 * soigné : ouverte, avec son plancher et son dossier.
	 */
	public static final MultiCellSpec MEDICAL_ROOM_2X1X2 = MultiCellSpec.box(2, 1, 2)
		.upright()
		.main(0, 0, 0)
		.conveyorPort(0, 0, 1, Direction.SOUTH)
		.conveyorPort(1, 0, 1, Direction.SOUTH)
		.collision(
			0, 0, 0, 16, 16, 32,
			16, 0, 16, 32, 16, 32,
			16, 0, 0, 32, 1.75, 16,
			16, 1.75, 6, 19, 16, 15.5)
		.allLightPassing()
		.build();

	/** Balise, 1×2×1, sans port. */
	public static final MultiCellSpec BEACON_1X2X1 = MultiCellSpec.box(1, 2, 1).upright().main(0, 0, 0).allLightPassing().build();

	/** Antenne, 1×6×2, sans port. Collision : coffre du pied, mât, plateau et flèche ; on passe autour du mât. */
	public static final MultiCellSpec ANTENNA_1X6X2 = MultiCellSpec.box(1, 6, 2)
		.upright()
		.main(0, 0, 0)
		.collision(
			0, 0, 0, 16, 13.5, 32,
			3, 13.5, 11, 13, 77, 21,
			0.5, 32, 2, 15.5, 48, 11,
			6.5, 77, 14.5, 9.5, 96, 17.5)
		.allLightPassing()
		.build();

	/** Foreuse de vaisseau, 1×1×3 : tête à l'avant, ports sur la case du fond. */
	public static final MultiCellSpec SHIP_DRILL_1X1X3 = rearPorts(MultiCellSpec.box(1, 1, 3), 2);

	/** Soudeuse de vaisseau, 1×1×2 : tête à l'avant, ports sur la case du fond. */
	public static final MultiCellSpec SHIP_WELDER_1X1X2 = rearPorts(MultiCellSpec.box(1, 1, 2), 1);

	/** Meuleuse de vaisseau, 1×1×2 : disque à l'avant, ports sur la case du fond. */
	public static final MultiCellSpec SHIP_GRINDER_1X1X2 = rearPorts(MultiCellSpec.box(1, 1, 2), 1);

	/** Lance-missiles, 1×1×2 : bouche à l'avant, ports sur la case du fond. */
	public static final MultiCellSpec MISSILE_LAUNCHER_1X1X2 = rearPorts(MultiCellSpec.box(1, 1, 2), 1);

	/**
	 * Tourelles gatling et lance-missiles, 3×3×3, bas du modèle contre la face cliquée : ports au bas du socle, dessous, flancs et dos.
	 * Collision : dalle, couronnes et quatre contreforts du socle, puis une boîte centrale pour la tête, qui encaisse les coups. Un tir part
	 * du bord de l'empreinte, ou au ras de cette boîte vers une cible collée à la tourelle ({@code TurretGeometry}) : il ne la touche jamais.
	 */
	public static final MultiCellSpec TURRET_3X3X3 = MultiCellSpec.box(3, 3, 3)
		.mountOut()
		.main(1, 0, 1)
		.collision(
			0, 0, 0, 48, 2.6, 48,
			8, 2.6, 8, 40, 7, 40,
			12, 7, 12, 36, 11, 36,
			17, 2.6, 1, 31, 12.4, 47,
			1, 2.6, 17, 47, 12.4, 31,
			10, 12.4, 10, 38, 44, 38)
		.conveyorPort(1, 0, 1, Direction.DOWN)
		.conveyorPort(2, 0, 1, Direction.EAST)
		.conveyorPort(0, 0, 1, Direction.WEST)
		.conveyorPort(1, 0, 2, Direction.SOUTH)
		.allLightPassing()
		.build();

	/** Train d'atterrissage, 1×3×2 : trois cases de patin à l'avant, case principale au centre du patin. Aucun port. */
	public static final MultiCellSpec LANDING_GEAR_1X3X2 = MultiCellSpec.box(1, 3, 2).faceOut().main(0, 1, 0).allLightPassing().build();

	/** Piston, 1×1×2 : la tige sort de la case avant, port au dos de la case arrière. */
	public static final MultiCellSpec PISTON_1X1X2 = MultiCellSpec.box(1, 1, 2)
		.faceOut()
		.main(0, 0, 0)
		.conveyorPort(0, 0, 1, Direction.SOUTH)
		.allLightPassing()
		.build();

	/** Écrans des programmes (SCREENS_DESIGN §3), largeur × hauteur vues de face. */
	public static final MultiCellSpec SCREEN_1X1 = screen(MultiCellSpec.box(1, 1, 1).visualCells(0, 0, 0).main(0, 0, 0), 1, 1);
	public static final MultiCellSpec SCREEN_2X1 = screen(MultiCellSpec.box(2, 1, 1).visualCells(0, 0, 0, 1, 0, 0).main(0, 0, 0), 2, 1);
	public static final MultiCellSpec SCREEN_3X2 = screen(MultiCellSpec.box(3, 2, 1)
		.visualCells(0, 0, 0, 1, 0, 0, 2, 0, 0, 0, 1, 0, 1, 1, 0, 2, 1, 0)
		.main(1, 0, 0), 3, 2);

	/** Écran : panneau de 4 px dont le dos s'appuie contre la face visée. Aucun port ; la dalle s'allume sur toutes les cases. */
	private static MultiCellSpec screen(MultiCellSpec.Builder builder, int wide, int high) {
		return builder.faceOut().collision(0, 0, 12, 16 * wide, 16 * high, 16).allLightPassing().build();
	}

	/** Bloc long d'une case de section, avant (case principale) hors du support : cinq ports sur la case du fond {@code z}. */
	private static MultiCellSpec rearPorts(MultiCellSpec.Builder builder, int z) {
		return builder.faceOut()
			.main(0, 0, 0)
			.conveyorPort(0, 0, z, Direction.SOUTH)
			.conveyorPort(0, 0, z, Direction.EAST)
			.conveyorPort(0, 0, z, Direction.WEST)
			.conveyorPort(0, 0, z, Direction.UP)
			.conveyorPort(0, 0, z, Direction.DOWN)
			.allLightPassing()
			.build();
	}

	/**
	 * Bloc de test {@code spacecraft:test_footprint} (étape 5), 2×3×4 asymétrique : case principale (0,1,1), pose debout, trois ports
	 * ((0,0,0) nord, (1,2,3) dessus, (0,1,3) sud), case (1,2,3) en demi-dalle basse (collision réduite), une case qui laisse passer
	 * la lumière ((1,0,0)), les autres fermées.
	 */
	public static final MultiCellSpec TEST_FOOTPRINT = MultiCellSpec.box(2, 3, 4)
		.upright()
		.main(0, 1, 1)
		.conveyorPort(0, 0, 0, Direction.NORTH)
		.conveyorPort(1, 2, 3, Direction.UP)
		.conveyorPort(0, 1, 3, Direction.SOUTH)
		.collision(
			0, 0, 0, 32, 32, 64,
			0, 32, 0, 16, 48, 64,
			16, 32, 0, 32, 48, 48,
			16, 32, 48, 32, 40, 64)
		.lightPassing(1, 0, 0)
		.build();

	private MultiCellSpecs() {
	}
}
