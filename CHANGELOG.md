# Journal des versions

## SpaceCraft 0.3.0

> **Mise à jour obligatoire des deux côtés.** Le serveur et chaque joueur doivent avoir la 0.3.0, sinon la connexion est refusée. Retirez l'ancien jar `spacecraft-0.2.0.jar` du dossier `mods`.

### Nouveautés

**Commande à distance (nouveau bloc)**
- Un poste sans siège : pilotez votre vaisseau de loin, comme dans Space Engineers. Un vaisseau qui en porte une devient un drone.
- Debout sans viser de bloc, **K** ouvre l'écran « Commandes à distance » : la liste des drones à portée, avec leur distance et leur signal. « Prendre les commandes », ou « Joindre » pour un drone hors de la zone chargée.
- Une antenne active du drone (ou de ce qui lui est amarré) doit vous atteindre : 2 km au plus, sans relais. Seules les antennes de votre équipage vous relient.
- Vous voyez depuis le drone, entendez autour de lui et le pilotez avec vos touches habituelles, sa barre d'outils et ses armes.
- Votre corps reste sur place, immobile et vulnérable. Depuis le drone, en première personne, vous ne le voyez pas.
- **Maj** rend la main. La session finit aussi si vous êtes blessé, si le signal est perdu, si la commande ne marche plus ou si quelqu'un s'assoit aux commandes du drone. Elle finit aussi, comme pour un drone sorti de votre vue, s'il reste plus de 2 s figé hors des chunks que le serveur fait tourner.
- Aucun inventaire à distance : depuis le terminal du drone, ni cargo ni machine ne s'ouvrent.

**Caméra (nouveau bloc)**
- Assis à un poste ou aux commandes d'un drone, **`]`** et **`[`** passent d'une caméra à l'autre (**`$`** et **`^`** sur un clavier AZERTY). **Maj** revient à la vue normale.
- Zoom à la molette, de ×1 à ×20.
- **R** verrouille le vaisseau ou le bloc visé, jusqu'à 2 km. Le verrou dure 60 s, renouvelé à chaque nouveau balayage de la cible.
- La caméra n'est jamais étanche : fixez-la sur la coque, jamais à la place d'un bloc de coque.

**Caméras liées par antenne**
- Onglet « Caméras » de l'écran des commandes à distance : regardez par les caméras de vos autres stations et vaisseaux dont une antenne vous atteint, même debout.
- Une station hors de la zone chargée se « joint » d'un clic, puis ses caméras apparaissent.
- La vue et le verrouillage seulement : ni terminal, ni barre d'outils, ni inventaire de l'autre construction.

**Tenues d'astronaute personnalisables, à la salle médicale**
- La salle médicale soigne et habille : nouveau bouton « Personnaliser la tenue ». Le soin continue pendant que vous choisissez.
- La salle médicale dit maintenant quand elle est à l'arrêt ou endommagée, même si la grille a de l'énergie.
- 14 casques, 12 séries de torses, bras, jambes et bottes, 12 sacs dorsaux et 14 accessoires (4 à la fois). Deux couleurs et 4 finitions par pièce.
- Visière transparente, opaque ou colorée ; elle s'ouvre et se ferme avec votre casque. Nom ou numéro sur le torse et dans le dos.
- Les lumières de la tenue passent à l'orange puis au rouge quand l'oxygène baisse.
- « Mes tenues » garde 12 tenues sur votre ordinateur.
- Seule l'apparence change : votre armure et votre combinaison gardent leurs effets.
- D'après l'addon SpaceCraft Suit de **Maxou**. Si vous l'aviez, retirez son jar : votre tenue et vos tenues gardées sont reprises. Les porte-scaphandres, eux, disparaissent : enfilez avant la tenue exposée que vous voulez garder.

**Formes en vitre blindée**
- Les 12 formes de l'armure (pente, coin, demi-bloc, pentes 2×1…) existent maintenant en vitre, pour des verrières et des fenêtres inclinées.
- Dans la palette de l'outil de construction, cliquez sur la fenêtre blindée : ses formes se déplient dessous. Elles se tournent et se soudent comme celles de l'armure.
- Leurs faces pleines sont étanches, un coin seul ne l'est pas. Le soleil passe au travers pour les panneaux solaires.

**Coques et baies vitrées d'un seul tenant**
- L'armure légère, l'armure lourde et la vitre blindée se raccordent entre blocs du même matériau : une grande surface unie, avec une bordure seulement sur ses bords. Une baie vitrée n'a plus qu'un cadre, tout autour.
- Les pentes et les autres formes se raccordent aussi entre elles et aux cubes voisins. Un pli garde sa bordure.
- Même aspect dans le monde et à bord d'un vaisseau. Un bloc en construction ne se raccorde qu'une fois complet.

**Peinture (nouvel outil)**
- Le pistolet à peinture peint l'armure légère, l'armure lourde et la vitre blindée, cubes et formes, au sol comme à bord. Clic droit pour peindre, accroupi pour copier la peinture d'un bloc.
- **B** ouvre l'écran : n'importe quelle couleur, 16 finitions (chrome, carbone, rouille, néon…), une gomme, et vos couleurs enregistrées.
- Les blocs de même peinture forment une seule surface, comme les coques d'un seul tenant. Une vitre prend la couleur et reste transparente.
- La peinture suit le vaisseau partout : assemblage, désassemblage, scission, fusion, plans, impression et projecteur (l'hologramme, lui, n'est pas coloré).
- À bord, seul l'équipage peut peindre. Peindre use un peu la batterie de la combinaison.
- D'après le mod **SC Painter** de **g0shtj0sh** (licence MIT), merci à son auteur. Vos mondes peints avec ce mod gardent leurs couleurs : faites une copie du monde, puis retirez son jar du dossier `mods` (les deux ensemble ne se lancent pas). Seul le réglage de l'ancien pistolet est perdu.

**Pilote automatique**
- Clic droit sur la commande à distance : jusqu'à 32 points, à taper (`x y z`, `x,y,z` ou `GPS:nom:x:y:z:`) ou pris dans vos points GPS.
- Modes « Aller simple », « Aller-retour » et « Patrouille » ; vitesse max réglable de 1 à 100 m/s.
- Le drone freine à temps, s'arrête à 2 m de chaque point et vole à plat en gravité.
- Il se coupe, et le dit dans le chat, dès que le pilote touche les commandes de déplacement ou que la poussée ne suffit plus.

**Drones-missiles, sans ogive**
- Un drone qui porte au nez un réservoir d'hydrogène rempli (plus de 5 %) ou un réacteur allumé chargé d'uranium devient un missile.
- Verrouillez la cible avec une caméra, puis « Attaquer » : le drone vise le point d'interception et fonce sans freiner.
- Le bloc explosif doit être au nez : caché derrière de l'armure lourde, il n'explose pas.

**GS**
- Les programmes lisent et commandent la commande à distance et la caméra de leur construction : `autopilot`, `has_target`, `target_distance`, `scan_hit`, `scan_distance`… ; `goto`, `waypoint_add`, `attack`, `scan`, `lock`…
- Un programme ne voit jamais une caméra liée ni un autre drone, et ne prend jamais la main : `take_control` et `view` sont réservées aux joueurs.
- `goto` et `waypoint_add` rendent faux pour un point illisible ou hors du niveau du drone. Le reste (drone tenu par un joueur, plafond de pilotes automatiques, énergie, cible, liste pleine) se juge à la fin du lancement : lisez le résultat au lancement suivant. Un même lancement peut donc vider la liste puis ajouter des points, ou changer de cible (`target_clear`, `lock`, `attack`).
- Balayages des automatismes (programmes, minuteries…) plafonnés : au plus 4 par tick sur tout le serveur, 2 par propriétaire. Les autres places restent aux joueurs.

**Siège passager et cabine passager (nouveaux blocs)**
- Deux places pour emmener d'autres joueurs. Le **siège passager** est ouvert : c'est le siège de pilotage, en bleu et sans manches. La **cabine passager** est fermée : c'est la cabine du poste de pilotage, en bleu. Clic droit pour s'asseoir, **Maj** pour descendre.
- Un passager ne prend jamais les commandes, même monté le premier ou si le pilote descend : ni pilotage, ni barre d'outils, ni armes. Il regarde librement autour de lui et voit le tableau de bord du vaisseau.
- Tout joueur peut s'y asseoir, même hors de l'équipage ; un joueur étranger ne voit ni l'énergie, ni les réservoirs, ni les armes du vaisseau.
- Dans la cabine, l'équipage respire l'oxygène du vaisseau et recharge sa combinaison, comme au poste. Le siège ouvert ne le fait pas, comme le siège de pilotage.
- Les deux servent aussi dans une base au sol. Un vaisseau sans poste ni siège de pilotage ni commande à distance ne se pilote pas, même avec des places de passager.

**Blocs de minerai brut**
- Nickel, silicium, cobalt, magnésium, argent, platine et uranium : 9 minerais bruts donnent un bloc à l'établi, et le bloc rend les 9 minerais, comme le bloc de fer brut de Minecraft.
- Un bloc ne se raffine pas : décomposez-le d'abord.

**Tri et fabrication**
- Un assembleur (ou un kit de survie) va chercher ce qui lui manque dans vos conteneurs triés, à travers les trieurs dont la liste contient l'objet. Le trieur ne lui reprend plus ce qui sert à sa file ; la file finie et l'écran fermé, ce qui reste repart dans les tubes et se trie.
- Le bouton « Demandes assembleurs » de l'écran du trieur les laisse passer (par défaut) ou les bloque.
- Bloc programmable : `craft(machine, "steel_plate", 50)` commande une fabrication, `queued(…)` dit ce qui reste à faire, `filtered(…)` lit le filtre d'un trieur. Actions `filter_add`, `filter_remove`, `requests_on`, `requests_off` pour un trieur, `queue_clear` pour une machine. Le guide donne deux programmes prêts à copier : garder un stock, régler un trieur.
- Commander un objet ou changer un filtre marche aussi depuis un bouton, une minuterie ou le terminal de grille (K).

**Réglages serveur**
- La commande à distance, la vue lointaine, le nombre de pilotes automatiques et la portée de balayage des caméras se règlent (voir plus bas).

**Projecteur : couche par couche**
- Pour construire plus facilement, montrez l'hologramme une couche à la fois, ou du bas jusqu'à la couche choisie.
- Soudeuse à main tenue : **Page ↑** et **Page ↓** changent de couche, **Début** passe de « Tout » à « Une couche » puis « Jusqu'à ». Les mêmes réglages sont dans l'écran du projecteur, rangée « Couches ».
- Le panneau « Projection » indique la couche et ce qu'il y reste à construire. La soudeuse à main ne vise que les couches montrées.
- Chaque joueur a son réglage. Les soudeuses de vaisseau n'en tiennent pas compte : elles construisent tout le plan.

### Changements

**Stations loin des joueurs**
- Une station loin de tout joueur (chunks chargés mais non simulés) est figée : elle ne brûle plus de combustible et ses batteries ne bougent plus, comme les blocs vanilla.

**Terminal de grille (K)**
- Sous « Groupes », tous les groupes de la construction s'affichent en pastilles : un clic range le bloc dans le groupe (« + » vert) ou l'en retire (« × » rouge), sans retaper le nom du groupe.
- **Ctrl+clic** choisit plusieurs blocs, **Maj+clic** toute une plage. Un clic sur une pastille range alors tous les blocs choisis dans le groupe, ou les en retire tous.
- Le texte tapé dans le champ de groupe filtre les pastilles ; un nom qui existe déjà à la casse près reprend le groupe existant.
- Renommer, marche/arrêt, « Configurer… » et actions restent réservés à un bloc seul.
- **Puissance des propulseurs** : chaque propulseur se règle de 0 à 100 %, seul ou à plusieurs, avec « − », « + » ou la jauge. À 40 %, il pousse et consomme 40 % ; sa flamme, ses dégâts et son bruit suivent. À 0 %, il est éteint. Aussi dans son écran de configuration, la barre d'outils, les minuteries et les programmes (`set_thrust_limit`, `thrust_limit_inc`, `thrust_limit_dec`, `thrust_limit`).
- **Énergie** : un nouvel onglet montre la production, la consommation et les batteries de toute la construction, puis la consommation de chaque type d'appareil, du plus gourmand au moins gourmand. Cliquez un type pour voir chacun de ses appareils.
- La puissance d'un bloc choisi s'affiche aussi à côté de son état, et la somme quand vous en choisissez plusieurs.

**Taille des interfaces**
- Menu Options, bouton « SpaceCraft... » : choisissez la taille des écrans du mod et celle de son HUD, séparément de la « Taille de l'interface » de Minecraft.
- « Comme Minecraft » au départ : rien ne change tant que vous n'y touchez pas. Les menus et le HUD de Minecraft gardent toujours leur taille, les onglets GPS et Groupe aussi.
- Un écran du mod trop grand pour la fenêtre, comme le terminal en grande taille, est réduit jusqu'à y tenir au lieu de déborder.

**Réglages des blocs**
- « Appliquer à tous » : réglez une roue une fois, un clic donne ses réglages à toutes les roues de la même taille de la grille. Un message dit combien ont changé.
- Le rôle de chaque roue reste le sien : motrice, directrice, sens inversés, freins et forçages. Le nom, les groupes et la marche/arrêt ne bougent pas, les vaisseaux amarrés non plus.
- « Copier » puis « Coller » recopient tous les réglages d'une roue sur une autre, rôle compris, même d'un véhicule à l'autre.
- Marche aussi pour les tourelles, batteries, propulseurs, portes coulissantes, portes de hangar, connecteurs et trieurs (leur réglage « Demandes assembleurs », pas leur liste). La longueur d'une porte de hangar et le mode de transfert d'un connecteur passent seulement par « Coller ».

**Palette de construction (G)**
- L'infobulle d'un bloc donne son poids, et la puissance maximale de ceux qui fournissent de l'électricité : panneaux, réacteurs, moteur à hydrogène, batteries.

**Générateur O2/H2**
- Six cases à bouteilles dans son écran : posez-y vos bouteilles d'oxygène ou d'hydrogène, elles se remplissent toutes seules, en une seconde. Le clic droit avec une bouteille en main marche toujours.

**Convoyeurs**
- Bien plus légers : un tube pèse 200 kg et une jonction 450 kg, au lieu d'une tonne chacun. Les vaisseaux déjà construits s'allègent d'eux-mêmes.
- Ils cassent aussi plus facilement dans un choc : à une tonne, un tube encaissait mieux que l'armure lourde, à solidité égale.

**Limite de vaisseaux et de bases** (serveurs qui en fixent une)
- Une grille d'un seul bloc ne compte plus : les petits débris d'un vaisseau ne pénalisent plus son propriétaire. À la limite, lui ajouter un deuxième bloc est refusé.
- Une base au sol et tout ce que portent ses rotors, pistons et charnières comptent pour un, quel que soit leur nombre, comme sur un vaisseau. Assembler la base en vaisseau, ou reposer le vaisseau, ne change rien au compte, même à la limite. Un rotor seul compte dès qu'il porte une tête. Une tête compte à part une fois détachée : à la limite, la détacher est refusé.

**Tourelles gatling et lance-missiles**
- Elles ne visent plus les endermen, qui se téléportent à chaque tir et vidaient les munitions pour rien.

**Panneaux solaires**
- Ils ne produisent plus rien dans le Nether, posés ou à bord d'un vaisseau. Même chose dans les dimensions sans ciel d'autres mods.

### Corrections
- Les outils tenus en main étaient à l'envers : la soudeuse, la meuleuse et la foreuse pointent maintenant devant vous, et l'outil de construction et le convertisseur de grille vous montrent leur écran.
- Convertir une construction avec des pistons, des rotors ou des charnières décrochait leurs têtes, dans les deux sens. Toute la construction change maintenant d'état d'un coup : chaque tête reste attachée, à la même place, avec le même angle, la même extension et les mêmes réglages, même en chaîne ou en mouvement.
- Le convertisseur marche depuis n'importe quelle partie : viser une tête convertit la construction entière, au lieu de coller la tête seule dans le monde. Si une partie ne peut pas suivre (pas chargée, à quelqu'un d'autre, ancrée ou reliée ailleurs, bras qui entrerait dans un bloc), rien n'est converti et un message dit pourquoi. Un vaisseau amarré par connecteur n'est pas converti. Si un bras devait finir dans le sol, la construction est posée une case plus haut.
- Un assembleur relié à un trieur se faisait reprendre ses ingrédients avant d'avoir fini de fabriquer.
- L'eau et la lave qui coulent détruisaient les tubes de convoyeur, la petite pointe de coin 2×1 en armure et les anciennes portes de hangar ouvertes, sans rien rendre. Elles s'arrêtent maintenant contre ces blocs.
- Panneau de construction (soudeuse, meuleuse, outil de construction) : les noms longs des blocs et des composants ne sont plus coupés. Le panneau s'élargit, et le nom passe sur deux lignes s'il manque de place.
- Une station dont la batterie se vidait, ou qui tournait sur réacteur ou sur moteur à hydrogène, empêchait son chunk de se décharger.
- Deux postes de pilotage dans un vaisseau : quand un second joueur s'asseyait, le premier perdait les commandes et se retrouvait hors de son siège. Le premier assis garde maintenant les commandes, les autres restent assis et regardent librement ; s'il se lève, le suivant prend les commandes.
- En descendant d'un siège ou d'un cockpit, on pouvait se retrouver dans les blocs d'un autre vaisseau ou d'un mur collé au sien, coincé et étouffé. La sortie cherche maintenant une place vraiment libre ; s'il n'y en a aucune, vous restez assis (« Aucune place libre pour descendre ») au lieu de finir dans un bloc. Vaut aussi pour un poste encastré dans une construction pas encore assemblée.
- Après un choc, un vaisseau coincé dans le terrain, une galerie ou entre deux vaisseaux pouvait partir à une vitesse impossible et disparaître. Sa vitesse reste maintenant sous la limite, et un vaisseau sauvegardé à une vitesse folle est arrêté au chargement.
- Roues : au bord d'un bloc, une roue s'enfonçait dedans, surtout en 1x1. Elle reste maintenant posée dessus, dans les trois tailles, et la hauteur réglée de la suspension se voit : le pneu n'apparaît plus dans le sol.
- Roues : un mur touché par une roue, de côté ou de face, pouvait soulever le véhicule, voire le retourner. Il repousse maintenant la roue ; une marche basse se franchit toujours.
- À bord d'un vaisseau, un clic droit à main vide sur un propulseur, un gyroscope ou un bloc de fusion n'ouvrait pas sa configuration, alors qu'il l'ouvre sur une base. Il l'ouvre maintenant partout.
- Plusieurs duplications d'objets corrigées.
- Une pile tenue à la souris disparaissait si vous mouriez avec un conteneur du mod ouvert : elle tombe maintenant avec le reste. Inventaire plein, elle restait dans l'ancienne dimension quand votre vaisseau en changeait : elle vous suit.
- Dans de rares cas, un vaisseau pouvait changer de dimension sans son pilote quand la zone d'arrivée n'était pas prête : le passage attend maintenant qu'elle le soit.
- Une salle médicale ou un kit de survie posé sur une tête de piston, de rotor ou de charnière, avec la batterie sur la base (ou l'inverse), passait pour sans énergie : votre point de réapparition était effacé à la mort, et la salle médicale affichait « Pas d'énergie ». L'énergie qui passe par une articulation ou un connecteur verrouillé compte maintenant ; une batterie arrêtée ou en recharge seule ne compte plus.
- Mort loin de votre base : si une partie de la construction n'est pas encore chargée, votre point de réapparition n'est plus effacé. De même pour une base alimentée par des panneaux solaires seuls, tant qu'il fait jour.
- Assembler une base en vaisseau, ou reposer un vaisseau, faisait perdre le point de réapparition pris à sa salle médicale ou à son kit de survie. Il suit maintenant la station dans les deux sens, même si vous étiez déconnecté à ce moment-là. Pour un point pris avant la 0.3.0, reprenez-le une fois à la station.
- Sur un serveur, si votre vaisseau n'était pas chargé à votre mort, vous attendiez au point d'apparition du monde sans protection. Vous y êtes maintenant protégé jusqu'à votre première action.
- Réapparition à bord d'un vaisseau qui n'était pas chargé : il pouvait se décharger juste après votre arrivée et vous laisser tomber. Il reste chargé le temps que vous soyez installé.
- Prendre un point de réapparition à une station sans énergie affiche un avertissement : sans énergie à votre mort, le point est perdu.
- Un bloc posé devant la station après coup vous renvoyait au point d'apparition du monde. Vous réapparaissez au-dessus d'elle si la place est libre.
- Véhicules à roues : P verrouillait un connecteur et serrait le frein à main du même coup. Un véhicule qui attelait une remorque ou quittait un quai pouvait rester bloqué, sans qu'aucun appui n'en sorte. P laisse maintenant le frein desserré quand il verrouille ou déverrouille quelque chose ; sinon, il bascule le frein comme avant.
- Véhicules à roues : le HUD compte en rouge les « Roues hors service », abîmées par des chocs ou arrêtées. Avant, une roue abîmée disparaissait du total, et le HUD semblait normal alors que le véhicule ne pouvait plus avancer.
- Générateur de gravité : posé en regardant devant soi, il se couchait et n'attirait plus vers le sol. Il se pose maintenant face vers le haut (**un générateur déjà posé couché doit être démonté puis reposé**). **Sur un vaisseau, le champ agit maintenant sur tout ce qu'il contient, comme dans Space Engineers** : tête de rotor, vaisseau amarré, station, joueur ou objet qui flotte, que le vaisseau soit à plat, penché ou retourné. Sur un serveur, entrer dans un champ après une longue dérive n'expulse plus du jeu. La gravité ne monte plus à 2 g dans une station qui a aussi son générateur, le champ tourne avec le vaisseau désassemblé ou fusionné, la combinaison affiche la gravité ressentie à bord, et l'écran du générateur dit quand il est sans effet.
- Générateur de gravité : **il attire maintenant les véhicules à roues**. Dans une station de l'espace, un rover flottait ; il tient au sol et roule comme sur Terre. Un vaisseau sans roue n'est toujours pas attiré. Attention : un vaisseau volant qui porte des roues est attiré aussi quand il entre dans le champ d'une station ou d'un autre vaisseau.
- Sécurité : un plan de vaisseau trafiqué, envoyé par un joueur ou glissé dans le dossier `blueprints`, pouvait remplir la mémoire et bloquer le jeu ou le serveur. Il est maintenant refusé aussitôt. Vos plans normaux ne changent pas.
- Projecteur : quand un vaisseau tourné était désassemblé ou fusionné, la projection pouvait se retrouver à côté de la construction, surtout avec un décalage ou une rotation réglés. Elle reste maintenant en place (**un projecteur déjà déréglé ainsi doit être réglé à nouveau**).

### Pour les administrateurs de serveur
Nouveaux réglages, dans `/spacecraft config` :

| Réglage | Défaut | Rôle |
|---|---|---|
| `remote.enabled` | 1 | Commande à distance permise (1) ou désactivée (0) |
| `remote.far_view` | 1 | Vue jusqu'à la portée de l'antenne (1), ou seulement dans la distance de vue du joueur (0) |
| `remote.max_autopilots_per_owner` | 8 | Pilotes automatiques engagés à la fois par propriétaire (0 à 256) |
| `remote.autopilot_keep_range` | 2000 | Distance (m) à laquelle un joueur de l'équipage garde chargé un drone sous pilote automatique |
| `cameras.max_scan_range` | 2000 | Plafond de la charge de balayage d'une caméra, en m (0 interdit balayage et verrouillage) |
| `cameras.linked_view_radius` | 4 | Rayon (chunks) chargé autour d'une caméra liée (0 coupe les vues liées) |

Commandes d'opérateur : `/spacecraft remote take <x> <y> <z>`, `/spacecraft remote release`, `/spacecraft paint area <de> <à> <RRVVBB> [finition]` et `/spacecraft paint ship <vaisseau> <RRVVBB> [finition]` (`clear` à la place de la couleur efface la peinture).

Un opérateur est relié par n'importe quelle antenne et voit les caméras et les drones de tout le monde.

Pour les mods serveur (comme Hangard) : `RemoteSessions.isControlled`, `AutopilotController.isEngaged` et `AutopilotController.disengage` (voir le README).

## SpaceCraft 0.2.0

> **Mise à jour obligatoire des deux côtés.** Le serveur et chaque joueur doivent avoir la 0.2.0, sinon la connexion est refusée. Retirez l'ancien jar `spacecraft-0.1.0.jar` du dossier `mods`.

### Nouveautés

**Trieur de convoyeurs (nouveau bloc)**
- Posé entre deux réseaux de convoyeurs, il fait passer de l'arrière vers l'avant les objets de son filtre, et seulement eux.
- Filtre de 18 cases en liste blanche : cliquez avec un objet en main pour l'ajouter, sans le consommer.
- Il pousse les objets lui-même et consomme de l'énergie.
- Son écran a un bouton marche/arrêt et un bouton pour vider le filtre.
- Programmable en GS : `active`, `filter_count`, `filter_clear`.

**Connecteur : mode « Éjecter »**
- Quand les conteneurs cargo sont pleins, le réseau envoie le surplus au connecteur, qui le jette devant son port. Il ne prend jamais rien dans vos cargos.
- Exemple : foreuse, puis trieur réglé sur la pierre, puis connecteur en mode Éjecter. La pierre part, les minerais restent dans les cargos.
- 24 objets au sol au plus par connecteur ; les objets éjectés disparaissent au bout d'une minute.
- L'éjection s'arrête quand le connecteur est verrouillé ou face à un autre connecteur. Elle ne vise jamais l'intérieur d'une coque.
- Programmable en GS : `transfer_eject`.

**Remorquage par plaque magnétique**
- Aux commandes, la touche de verrouillage (**P**) fait saisir aux plaques magnétiques et aux trains d'atterrissage un vaisseau au contact lent. Cela vaut aussi pour le vaisseau d'un autre équipage : vous pouvez ramener une épave vaincue.
- Le vaisseau saisi peut s'arracher si ses propulseurs poussent plus fort que la tenue des patins (3 000 kN par patin). Les armes de son pilote restent coupées pendant la saisie.
- Sans PvP, un joueur d'un autre équipage à bord empêche la saisie. Les zones protégées sont respectées.

**Les foreuses minent tout**
- Les foreuses de vaisseau et la foreuse à main cassent tout ce qu'une pioche peut casser : blocs vanilla, blocs d'autres mods, conteneurs, etc.
- Restent intacts : la bedrock, les blocs incassables, les blocs vanilla qui font partie d'une station, et ce qui se trouve derrière un bloc impossible à forer.
- Le contenu d'un conteneur d'un joueur non allié tombe au sol. Les zones protégées sont respectées.

**Points GPS de la Terre visibles depuis l'espace**
- Vos points GPS de l'Overworld, personnels et partagés par votre groupe, s'affichent sur la Terre vue de l'espace, avec la distance réelle.

**Commande `/spacecraft blueprint print` (créatif)**
- En mode créatif, elle fait apparaître d'un coup, près de vous, le vaisseau assemblé d'un de vos plans.
- Les plans des autres joueurs et les copies protégées de l'HDV sont refusés.

**Descriptions dans la palette de construction**
- Sous le nom de chaque bloc, une phrase explique à quoi il sert.

### Changements

**Blocs vanilla sur les vaisseaux**
- Ils sont désormais moins résistants que l'armure légère.
- Ils ne se réparent plus tout seuls : leur usure reste et suit le vaisseau.
- Ils sont fragiles aux chocs : un bloc détruit ne rend que 30 % de son butin, mais le contenu des conteneurs est rendu en entier.
- Dans le monde, un bloc vanilla abîmé met maintenant une heure à se réparer.

**Projectiles**
- Les flèches, tridents, boules de neige, œufs, potions, boules de feu, feux d'artifice, charges de vent et perles de l'Ender heurtent les vaisseaux au lieu de les traverser.
- Les flèches se plantent dans la coque et suivent le vaisseau, sans abîmer les blocs.
- Un projectile tiré depuis un vaisseau en mouvement hérite de sa vitesse.
- Perle de l'Ender : impossible d'entrer ainsi dans un vaisseau fermé. Seul l'équipage peut arriver dans une pièce fermée de son propre vaisseau.

**Météo**
- Il ne pleut et ne neige plus sous le toit d'un vaisseau, et le bruit de la pluie y est étouffé.
- Ce qui est à l'abri n'est plus mouillé, éteint ni foudroyé.

### Corrections
- **Faille corrigée (survie)** : en descendant d'un siège ou d'un cockpit pendant le vol, on pouvait traverser les blocs du vaisseau.
- GS : un programme qui appelle `add_head` reçoit maintenant une erreur claire, au lieu d'une action acceptée sans effet.

### Pour les administrateurs de serveur
Nouveaux réglages, dans `/spacecraft config` :

| Réglage | Défaut | Rôle |
|---|---|---|
| `vanilla_blocks.ship_max_points` | 180 | Résistance maximale d'un bloc vanilla sur un vaisseau |
| `vanilla_blocks.world_recovery_seconds` | 3600 | Temps de réparation d'un bloc vanilla abîmé dans le monde (0 à 604 800 s) |
| `docking.grab_break_force_kn` | 3000 | Tenue d'un patin pendant le remorquage, en kN |
| `connectors.eject_items_per_second` | 64 | Débit du mode Éjecter (0 désactive le mode) |
