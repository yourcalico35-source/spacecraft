# Journal des versions

## SpaceCraft 0.4.0

> **Mise à jour obligatoire des deux côtés.** Le serveur et chaque joueur doivent avoir la 0.4.0, sinon la connexion est refusée. Retirez l'ancien jar `spacecraft-0.3.0.jar` du dossier `mods`.

### Nouveautés

**Dix-huit blocs à leur taille de Space Engineers**
- Vos blocs déjà posés ne changent pas : même taille, même contenu. Vos vieux plans construisent toujours les anciens modèles.
- Les convoyeurs se raccordent aux ports dessinés sur ces blocs, et seulement là. La balise, l'antenne, les panneaux solaires et le train d'atterrissage n'en ont pas.
- **Grand conteneur** (3 × 3 × 3) : 729 emplacements au lieu de 54, dans une fenêtre qui défile à la molette, à la barre ou au clavier. Plus cher et plus lourd.
- **Réservoirs d'oxygène et d'hydrogène** (2 de haut) : contenance doublée, 40 000 et 100 000 L, pour deux fois plus de composants.
- **Panneaux solaires** (4 × 2, sur pieds) : même prix, et autant que les anciens en plein soleil (voir Changements). À moitié à l'ombre, un panneau produit moitié moins. Il se pose face au ciel sur le sol, dos au mur sur un mur.
- **Générateur O2/H2** (2 de haut), **moteur à hydrogène** et **piston** (2 de long) : même prix, et mêmes performances que les anciens. Le piston se raccorde aux convoyeurs par l'arrière.
- **Balise** (2 de haut), **antenne** (6 de haut, 2 de profondeur) et **salle médicale** (2 × 2) : même portée et mêmes services, mais plus chères et plus lourdes.
- **Foreuse** (3 de long), **soudeuse**, **meuleuse** et **lance-missiles** (2 de long) : ils travaillent et tirent comme avant. Les convoyeurs se raccordent au bloc du fond. La foreuse et le lance-missiles coûtent plus cher, et la foreuse pèse 5 t au lieu de 2,5 t.
- **Train d'atterrissage** (3 de long, 2 de haut) : plus cher, et 2 t au lieu de 0,7 t. Il s'accroche toujours à une seule chose à la fois. Entre deux vaisseaux, **P** choisit d'abord le vôtre.
- **Tourelles gatling et lance-missiles** (3 × 3 × 3) : mêmes dégâts, cadence, portée et masse, mais plus chères. Elles se posent au sol, au mur ou au plafond. Leur tête s'abaisse assez pour tirer un monstre arrivé au pied. Un bloc collé devant elles bloque le tir.
- Étanchéité : l'antenne et les tourelles ne ferment une coque que par-dessous. La place devant l'écran de la salle médicale laisse passer l'air.
- Programmes : compter les objets du grand conteneur, ou lire son remplissage, coûte plus d'instructions que pour un petit.

**Écrans pour vos programmes**
- Trois écrans minces (1×1, 2×1 et 3×2) à poser au mur, au sol ou au plafond. Un bloc programmable y affiche du texte et des barres : stock de minerais, charge des batteries… Exemples prêts à copier dans le README.
- Si le programme s'arrête ou plante, sa dernière page reste, grisée, avec un bandeau qui le dit.

**Nouveaux modèles en relief**
- 24 blocs d'une case (conteneur, connecteur, gyroscope, articulations, suspensions, blocs logiques…) et l'assembleur ont un modèle détaillé. Les portes et les tubes sont repeints.
- Les blocs déjà détaillés sont redessinés dans le même style : cockpit, cabine, sièges, commande à distance, caméra, trieur, batteries, raffinerie, réacteurs, kit de survie et propulseurs.
- Vos blocs déjà posés prennent le nouvel aspect. Taille, prix et raccords restent les mêmes.

**Tous les coffres depuis un clic droit**
- **Conteneurs reliés** : clic droit sur un conteneur cargo, et un panneau à gauche montre tous ceux du même réseau, collés, reliés par des tubes, derrière un trieur ou à bord d'un vaisseau amarré. Chaque ligne donne le nom, l'objet le plus présent et le remplissage.
- Un clic sur une ligne ouvre ce conteneur à la place, même loin : plus besoin du menu K. La pile que vous tenez au curseur vous suit de l'un à l'autre.
- En multijoueur, les conteneurs que vous n'avez pas le droit d'ouvrir n'apparaissent pas.

**Limite de vaisseaux : supprimer ses débris**
- `/spacecraft ship limit` donne l'identifiant de chaque vaisseau et de chaque base qui compte pour vous.
- **Nouvelle commande** `/spacecraft ship limit delete <identifiant>` : supprime pour toujours une de vos grilles, même loin de vous. Un clic sur l'identifiant prépare la commande, et il faut confirmer.
- La commande décrit d'abord ce qui sera perdu. Si la grille a grandi entre-temps, elle est décrite de nouveau au lieu d'être supprimée.
- Tout le contenu est perdu, rien n'est rendu. Personne ne doit être à bord, et tous les blocs fonctionnels doivent être à votre équipage.
- Autour d'une base, les blocs de Minecraft (murs, coffres et leur contenu) restent en place.

**Angle de la gravité**
- **Générateur de gravité** : penchez la gravité vers l'avant, l'arrière, la gauche ou la droite, dans son écran. 5° par clic, 15° avec Maj ; à 90° ou 180°, elle change de face sans tourner le bloc.
- Une flèche dans le monde et une phrase dans l'écran disent où ça tire.
- À bord, on tient debout et on marche normalement jusqu'à 45°. Au-delà, on glisse, puis on tombe. Les rovers ressentent une pente.
- Dans une station, seule la part vers le bas agit ; l'écran en donne le pourcentage.
- Vos générateurs déjà posés ne changent pas.

**Six barres d'outils par poste**
- **Ctrl + 1 à 6** change de barre dès que vous êtes aux commandes : poste, siège de pilotage ou drone à distance. Cela fait 54 emplacements au lieu de 9. Votre barre actuelle devient la barre 1.
- Elles se règlent dans le menu K, onglet « Barre d'outils ». Une arme ou un outil équipé reste en main quand vous changez de barre.

**Copier et coller les réglages de tous les blocs**
- « Copier » et « Coller » marchent maintenant aussi pour les rotors, charnières, pistons, minuteries, capteurs, contrôleurs d'événements, panneaux de boutons, blocs programmables, projecteurs, commandes à distance, générateurs de gravité, balises et antennes. Les listes d'actions, le texte d'un programme et la liste d'objets d'un trieur sont copiés aussi.
- Coller ne démarre rien : une articulation est verrouillée, un programme et une minuterie sont arrêtés, jusqu'à ce que vous les relanciez. Un trieur ou un générateur de gravité allumé, ou un pilote automatique engagé, suit tout de suite ses nouveaux réglages ; un trieur qui ne laissait rien passer est éteint. Le mode Éjecter d'un connecteur, qui détruit des objets, ne se colle pas.

**Combinaisons**
- **Pose de vol au jetpack** : avec ou sans tenue, le corps penche dans le sens du mouvement, se couche dans les virages et tend les jambes avant de se poser. Tout le monde vous voit ainsi. En apesanteur, seuls les bras et les jambes bougent. D'après l'addon SpaceCraft Suit de **Maxou**.
- **Casque repliable**, quinzième casque des tenues : il se replie plaque par plaque derrière les oreilles quand vous l'ouvrez. D'après l'addon SpaceCraft Suit de **Maxou**.

**Trieur : liste noire**
- Au-dessus de la liste du trieur, deux boutons : « Laisser passer » (seuls ces objets passent, comme avant) ou « Bloquer » (tout passe, sauf eux). Changer de sens garde vos 18 cases.
- Les demandes des assembleurs suivent la même règle : un objet bloqué ne traverse pas le trieur.
- Vos trieurs déjà posés ne changent pas. Attention : en « Bloquer », une liste vide laisse tout passer.
- Programmes : actions `blacklist_on`, `blacklist_off`, `blacklist_toggle` et propriété `blacklist`.

**Établi et fours à bord**
- L'établi, le four, le haut fourneau et le fumoir de Minecraft se posent sur un vaisseau, s'y ouvrent d'un clic droit et partent avec lui à l'assemblage.
- Les fours cuisent comme au sol, en vol comme à l'arrêt : mêmes recettes, combustibles, durées et expérience. Ils ne se raccordent ni aux convoyeurs ni à l'électricité.
- En multijoueur, seuls le propriétaire du vaisseau, son équipe et les opérateurs ouvrent ses fours. L'établi est ouvert à tous.
- Un établi ou un four posé contre une base ou un vaisseau à assembler en fait maintenant partie, comme des planches ou un tonneau. Laissez un bloc d'air pour le garder à part.
- Une machine isolée avec un établi ou un four collé contre elle compte donc comme une base dans la limite de vaisseaux et de bases. En multijoueur, le four d'un joueur hors de votre équipe, collé au vaisseau, fait refuser l'assemblage.
- Un vaisseau basculé ne se désassemble pas si l'avant d'un four pointe vers le haut ou le bas : redressez-le d'abord.

**Bouclier et champs de force**, d'après l'addon de **Maxou**
- **Générateur de bouclier** : à poser sur un vaisseau, il encaisse tirs, explosions et chocs à la place de la coque. Plus le vaisseau est grand, plus il a de réserve et plus il consomme. Il couvre aussi ce que portent vos rotors, charnières et pistons, mais pas un vaisseau amarré.
- Au-dessus de la moitié de sa réserve, il arrête tout ; en dessous, de moins en moins. Vidé, il cède et repart 20 secondes plus tard. Sa réserve s'affiche au poste de pilotage.
- **Cadre de champ de force** : faites-en le tour d'un passage, et un voile retient l'air et l'eau. Joueurs, créatures, objets, tirs et vaisseaux passent au travers : ce n'est pas une porte. Un clic l'allume ou le coupe. Sans courant, il tient 3 secondes.
- **Leurs propres sons**, lourds et mats, à la place de ceux de l'addon : le bouclier se lève, encaisse, cède, ronronne ; le voile s'allume, s'éteint et répond à ce qui le traverse. Même en plein combat, ils ne couvrent pas les autres sons.
- Vous aviez l'addon ? Retirez son jar : vos blocs sont convertis au chargement. Faites une copie du monde avant.

**Menu K : commander plusieurs blocs**
- Plusieurs blocs choisis (Maj+clic, Ctrl+clic) : **« Tout allumer »** et **« Tout éteindre »**, avec le nombre de blocs allumés. Pratique pour couper tous ses propulseurs.
- Les actions qu'ils ont en commun sont là aussi : verrouiller des connecteurs, ouvrir des portes… Un clic vaut pour tous.
- **Choisir un groupe entier** : cliquez son nom à l'ouverture du menu, ou Maj+clic sur sa pastille.
- Les noms d'actions s'affichent en entier, et les blocs qui en ont beaucoup, comme les suspensions, les montrent toutes : la molette fait défiler.
- Très grandes constructions : la liste s'arrête à 1 024 blocs, et un administrateur peut maintenant la monter jusqu'à 4 000 : `/spacecraft config terminal.max_blocks 4000`.

**Sons et raffinage**
- **Nouveaux sons** : poser, démonter ou frapper un bloc du mod, ou marcher dessus, sonne maintenant lourd et mat, selon sa matière (les minerais ne changent pas). Portes, boutons, outils, armes, explosions, réacteurs et écrans ont aussi leurs propres sons, à la place de ceux de Minecraft.
- La raffinerie et le kit de survie raffinent les blocs de minerai brut, ceux du mod comme les blocs de fer, d'or et de cuivre bruts de Minecraft. Un bloc donne autant que ses 9 minerais, en 9 fois plus de temps. Les machines en prennent aussi dans les conteneurs reliés par des tubes, comme pour les minerais.

### Changements

- **Production d'électricité en baisse**, pour les blocs déjà posés aussi : panneau solaire 20 kW (au lieu de 40), panneau avancé 40 kW (au lieu de 100), moteur à hydrogène 500 kW (au lieu de 1 MW), petit réacteur 1 MW (au lieu de 1,5), grand réacteur 5 MW (au lieu de 12). À pleine puissance, un lingot d'uranium dure 5 minutes dans le petit réacteur et 1 minute dans le grand. Les batteries ne changent pas. Vérifiez vos gros vaisseaux avant de décoller.
- Les blocs en relief laissent passer la lumière : une base fermée par des connecteurs ou des bouches d'aération n'est plus noire à l'intérieur. Son étanchéité ne change pas.
- Le bloc programmable, la minuterie, le contrôleur d'événements, le panneau de boutons et le projecteur se posent debout, face à vous, même quand vous visez le sol ou le plafond. L'outil de construction les tourne toujours dans tous les sens.
- La forme solide des deux sièges et de la caméra suit leur nouveau dessin : on ne bute plus tout à fait aux mêmes endroits.
- Toutes les tourelles, anciennes comprises, visent le haut du corps d'un monstre trop bas pour être visé au milieu. Elles laissent une cible hors d'atteinte dès qu'une autre peut être touchée.
- **Tourelles : bouton « Viser les mobs »**, dans l'écran de chaque tourelle. Sur Non, elle ne tire plus sur les monstres et ne vise que les joueurs ou les vaisseaux que vous avez permis. Vos tourelles déjà posées continuent de viser les monstres tant que vous n'y touchez pas. « Viser les vaisseaux » passe sur la seconde page des réglages.
- Les missiles guidés anticipent la course d'un joueur, au lieu de viser l'endroit où il se trouve.
- **Bloc programmable** : la molette fait défiler le programme, et Maj + molette le décale sur les côtés.
- **Opérateurs** : `/spacecraft gas fill hydrogen 20` remplit tous les réservoirs d'hydrogène à 20 blocs ou moins de vous, au sol et sur les vaisseaux (`oxygen` pour l'oxygène).
- **Espace** : le Soleil est maintenant un cube de lave entouré de flammes. Il éclaire la Terre d'une lumière un peu chaude, plus forte sur les faces tournées vers lui, sans changer les couleurs de la carte ; l'autre côté reste dans la nuit.
- **Plans, rotors, charnières et pistons** : un plan garde maintenant ce que portent les articulations d'un vaisseau, et le projecteur le construit. Le bras se montre d'abord en gris. Soudez la base, puis la tête, en bleu devant elle : l'hologramme du bras passe dessus, la suit quand elle bouge, et se construit avec la soudeuse à main ou les soudeuses de vaisseau. Cela marche aussi pour une articulation posée sur une autre. L'écran du projecteur dit combien de parties attendent leur tête. Recopiez vos anciens plans pour y ajouter les bras. En créatif, `/blueprint print` les pose avec le vaisseau.
- **Aperçu d'un plan** : la maquette montre aussi les bras, et la composition les compte. Passez la souris sur le nombre de blocs pour voir les composants à souder pour tout le plan.
- **Projecteur, couches communes à tous** : quand un joueur change la couche affichée, elle change pour tous ceux qui voient la projection, et pour ceux qui arrivent ensuite. Il faut avoir le droit de construire avec ce projecteur. La couche est gardée dans la sauvegarde, et quand la base devient un vaisseau.
- **Connecteur en mode Éjecter : ce qu'il éjecte est maintenant détruit**, rien n'est récupérable. Le menu K et l'écran de réglage le disent. Quelques objets sortent du port en animation, sans rien laisser au sol : le serveur est allégé, et il n'y a plus de limite de piles devant le port.
- **Éjecter est 20 fois plus rapide** : 1 280 objets par seconde au lieu de 64. Un grand conteneur plein se vide en moins de 40 secondes. Le trieur suit cette vitesse vers un connecteur Éjecter, et garde la sienne vers les conteneurs.
- **Serveurs** : le réglage `connectors.eject_items_per_second` vaut maintenant 1 280 par défaut. Un serveur qui avait 64, l'ancien défaut, passe à 1 280 ; pour garder 64, il faut le régler de nouveau après la mise à jour. Une autre valeur choisie est gardée.
- **Éjecter attend au moindre doute**, et le menu K dit pourquoi : 3 secondes après le choix du mode, tant qu'un cargo relié est abîmé ou inachevé, et tant qu'une partie de la construction n'est pas chargée. Il ne détruit jamais ce que contient ou pousse un vaisseau amarré, ni l'inverse. En multijoueur, un connecteur sans propriétaire n'éjecte plus rien de ce qui est à un joueur.

### Corrections

- **Caméra F5 d'un grand vaisseau** : elle ne traverse plus la roche et s'arrête devant. Elle reste aussi du côté du joueur quand le centre du vaisseau est dans la roche, et devant le mur dans le Nether. En altitude et dans l'espace, le recul ne change pas ; près du sol, un grand vaisseau peut avoir un recul plus court, surtout avec une faible distance d'affichage.
- **Suffocation dans son vaisseau** : revenir à bord par `/home`, se reconnecter, réapparaître ou être détaché dans un vaisseau qui a un peu bougé, tourné ou penché ne fait plus suffoquer. Le serveur vous remet à la place libre la plus proche, à bord de votre vaisseau ou d'un vaisseau de votre équipage, ou dehors pour celui d'un inconnu ; dans l'espace ou sans air, il vous renvoie plutôt d'où vous veniez, si l'endroit est sûr. Déjà coincé sous votre vaisseau, un `/home` à bord vous en sort. En solo, une téléportation dans un vaisseau penché ne fait plus tomber à travers son plancher, et une téléportation au moment où vous montez à bord n'est plus annulée. Un vaisseau qui se pose sur vous vous écrase toujours, sauf armes coupées (voir Multijoueur). Le journal du serveur écrit maintenant une ligne à chaque mort par étouffement, avec sa cause.
- **On ne passe plus à travers les blocs près d'un vaisseau** : à côté ou à bord d'un vaisseau penché, qui bouge ou qui tourne, le sol et les parois vous arrêtent toujours. Debout sur le sol près d'un grand vaisseau, votre vue reste droite. Quand votre vaisseau vous amène contre la roche, même penché, elle vous retient à bord et vous reculez sur le pont ; sans place entre les deux, il vous écrase toujours.
- **Portes d'un vaisseau penché** : dans l'espace, en jetpack ou en vol créatif, on entre et on sort par une porte, une trappe ou un trou quelle que soit l'inclinaison du vaisseau. Avant, on restait bloqué devant la porte ouverte, ou on suffoquait en sortant. En vol créatif, la vue pivote en douceur quand vous montez à bord d'un vaisseau penché, et frôler sa coque ne coupe plus le vol.
- **Échelles et rampes** : descendre une échelle à bord d'un vaisseau ne blesse plus. On monte à pied sur un vaisseau penché par son bord bas, en multijoueur aussi, sans perdre de vie.
- Un vaisseau qui passe de la Terre à l'espace, ou d'une tranche de l'espace à l'autre, n'arrive plus à l'intérieur d'un autre vaisseau dont la zone n'avait pas fini de se charger : il attend quelques instants, puis se place à côté.
- **Étanchéité** : deux demi-faces d'armure ou de vitre qui se complètent ferment enfin la pièce, comme les dalles de Minecraft. Un rebord en demi-blocs contre la tranche d'un plafond en demi-blocs, ou deux pentes tête-bêche, ne fuient plus. Rien à refaire : une pièce déjà étanche le reste, avec son oxygène.
- **Trouver une fuite** : `/spacecraft pressure debug on` montre la brèche à travers les murs, avec sa position, et `/spacecraft pressure info` donne le bloc par où l'air sort.
- **Batterie avancée** : son écran montre enfin ses vraies puissances, 16 MW en sortie et 8 MW en charge. Il s'arrêtait à 3,28 MW, alors que la batterie fournissait bien 16 MW.
- **Menu K** : fermer un écran au moment même où un bloc s'ouvre depuis la liste ne laisse plus un écran bloqué.
- **Charnières** : une tête de charnière détachée se rattache à sa base, comme celle d'un rotor ou d'un piston. Pliée, elle garde son angle, et une nouvelle tête tourne du même côté que l'ancienne, même si une conversion en blocs ou une fusion a tourné la charnière. Pour détacher une tête sans que la base la reprenne, coupez d'abord sa tête automatique.
- **Rotors, charnières et pistons** : si la tête ne peut pas être ajoutée parce que celle qui est en face est à un autre joueur, le message le dit, au lieu de « la place est occupée ». La raison d'un refus ne reste plus affichée pour toujours sur l'écran de la base.
- **Projecteur** : la soudeuse à main et les soudeuses de vaisseau ne commencent plus de blocs dans une couche masquée. Remettez « Tout » pour qu'elles fassent le reste. Un bloc déjà commencé se termine et se répare partout.
- **Aperçu d'un plan** : cliquer entre la fenêtre et l'aperçu, ou y relâcher le bouton, ne jette plus la pile tenue au curseur.

**Multijoueur**
- Quand les armes sont coupées, les chocs, les flammes et les explosions épargnent les joueurs non alliés, leurs vaisseaux et leurs bases. « Attaquer » du pilote automatique est alors refusé.
- **Armes coupées en multijoueur, l'écrasement sous une coque épargne aussi les autres joueurs** : coincé sous le vaisseau d'un joueur qui n'est pas votre allié, vous ne perdez plus de vie, et au bout de trois secondes le serveur vous pose à côté, s'il y a une place libre de votre côté. Votre propre vaisseau, celui d'un allié, une épave sans propriétaire, le solo et les serveurs aux armes actives ne changent pas.
- L'hydrogène et l'oxygène d'une base ou d'un vaisseau ne servent plus qu'à leur propriétaire et à ses alliés, vaisseaux amarrés compris. Pour partager, soyez dans la même équipe ; un vaisseau sans propriétaire a besoin de ses propres réservoirs.
- Il faut voir un siège pour s'y asseoir, à bord comme dans une station.
- Les caméras ne nomment plus un joueur hors de votre équipage et ne voient plus un joueur invisible hors équipage.
- Désassembler un vaisseau respecte les zones protégées par les mods de protection.
- Les vaisseaux, missiles et sièges ne peuvent plus être créés par un objet ou un bloc du jeu de base.
- Le serveur contrôle le déplacement en apesanteur ; règle `spacecraft:zero_gravity_movement_check` pour le couper.

**Plans**
- L'auteur d'un plan envoyé est toujours le joueur qui l'envoie.
- Dépôt de plans plein : les plans inutilisés depuis 60 jours laissent leur place. Le message dit maintenant pourquoi un de vos plans a été retiré du serveur ; renvoyez-le depuis votre PC si besoin.

**Amarrage et fusion**
- Un vaisseau ne peut plus s'amarrer si l'un de ses blocs doit entrer dans un autre, bords en pente compris. Une échelle, un échafaudage, une trappe ou deux couches de neige bloquent aussi : retirez-les, l'amarrage est accepté aussitôt. Le message donne la position du bloc gênant. Les vaisseaux déjà amarrés le restent.
- Un verrouillage long à vérifier peut prendre quelques instants (« Verrouillage en attente… ») ; appuyez de nouveau pour l'annuler.
- Après une fusion refusée, deux vaisseaux attendent une seconde avant de réessayer par un autre bloc.

### Performances

- Serveurs plus fluides quand des vaisseaux volent près du sol, se posent ou s'échouent, surtout les grands. Leur comportement ne change pas.
- Serveur plus léger quand beaucoup de vaisseaux sont amarrés, ou quand beaucoup de raffineries et de kits de survie attendent du minerai sur un même réseau de convoyeurs. Seule différence en jeu : une raffinerie ou un kit de survie qui n'a rien à raffiner met jusqu'à une seconde, au lieu d'une demi-seconde, pour prendre le minerai qui arrive.
- Serveurs plus fluides quand des vaisseaux portent beaucoup de connecteurs ou de blocs de fusion.
- Vol dans l'espace plus fluide : l'image ne saccade plus tous les 16 blocs parcourus.
- Dans l'espace, la Voie lactée s'affiche presque tout de suite quand vous rouvrez un monde ou relancez le jeu. Elle est calculée la première fois, puis une fois après chaque mise à jour du mod, et gardée dans le dossier `spacecraft-cache` de votre jeu (environ 10 Mo, que vous pouvez effacer sans rien perdre).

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
