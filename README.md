# SpaceCraft

Mod Fabric pour **Minecraft 26.2** qui reprend les mécaniques de *Space Engineers* : industrie (raffinage, assemblage de composants), énergie sans câbles, logistique par convoyeurs, **vaisseaux pilotables sur 6 axes**, **survie spatiale** (combinaison, oxygène et hydrogène, jetpack, apesanteur, salle médicale, pièces pressurisées et portes étanches) et **l'espace** au-dessus de la planète (on y monte en vaisseau, réacteurs à uranium, gravité artificielle, balises GPS). Un vaisseau est un vrai corps rigide : il a une masse, il subit la gravité, il entre en collision avec le terrain et il se pose sur ses trains d'atterrissage.

- Identifiant du mod : `spacecraft`. Version : `0.4.0`.
- Numérotation : une mise à jour par semaine. Chaque mise à jour qui ajoute du contenu augmente le chiffre du milieu (`0.4.0`, puis `0.5.0`). Un build qui ne corrige que des bugs de la mise à jour en cours augmente le dernier chiffre (`0.4.1`). La version est réglée par `version` dans `gradle.properties`.
- Les assets sont originaux, sauf ceux de la peinture, des tenues, du bouclier et du champ de force (voir ci-dessous). Les textures sont générées par `tools/gen_textures.py` et les sons (propulseurs, blocs, portes, outils, armes, explosions, bouclier, champ de force, écrans) sont synthétisés par `tools/thruster_sounds.py`, `tools/block_sounds*.py` et `tools/shield_sounds.py`. Restent ceux de Minecraft pour les minerais, la combinaison et quelques avis (`docs/BLOCK_SOUNDS_DESIGN.md`, §7.4). Aucun asset ni texte de Space Engineers n'est repris.
- **Peinture** : d'après le mod [SC Painter](https://github.com/g0shtj0sh/spacecraft-addon) de **g0shtj0sh**, sous licence MIT. Les textures des finitions et l'icône du pistolet viennent de ce mod ; le texte de sa licence est dans `LICENSE_SC_PAINTER`, livré dans le jar.
- Ce mod n'est ni affilié à Keen Software House ni approuvé par ce studio. *Space Engineers* est une marque de Keen Software House.
- **Tenues** : d'après l'addon [SpaceCraft Suit](https://github.com/g0shtj0sh/spacecraft-addon/tree/main/communaute/spacecraft-suit) de **Maxou**, sous licence MIT. Leurs modèles, leur rendu, leur écran et l'animation de vol au jetpack viennent de cet addon ; le texte de sa licence est dans `LICENSE_SPACECRAFT_SUIT`, livré dans le jar.
- **Bouclier et champs de force** : d'après l'addon « Bouclier et champ de force » de **Maxou**, sous licence MIT. Les modèles, les textures, le rendu et l'écran viennent de cet addon ; le texte de sa licence est dans `LICENSE_SHIELDFIELD`, livré dans le jar.
- Licence : tous droits réservés (`fabric.mod.json`), sauf les éléments repris de SC Painter, de SpaceCraft Suit et de « Bouclier et champ de force », qui restent sous licence MIT.

[![Les blocs de SpaceCraft 0.4.0](docs/blocs_preview.jpg)](docs/blocs_preview.jpg)

*Les blocs de la 0.4.0 : cliquez sur l'image pour l'agrandir. En bas à gauche de chaque fiche, le même bloc en 0.3.0, s'il existait déjà et a changé.*

---

## Sommaire

1. [Installation](#installation)
2. [Premiers pas en survie](#premiers-pas-en-survie)
3. [Construction façon Space Engineers](#construction-façon-space-engineers)
4. [Énergie](#énergie)
5. [Construire et piloter un vaisseau](#construire-et-piloter-un-vaisseau)
6. [Commande à distance et caméra](#commande-à-distance-et-caméra)
7. [Multijoueur : casser oui, fouiller non](#multijoueur--casser-oui-fouiller-non)
8. [Groupes et points GPS personnels](#groupes-et-points-gps-personnels)
9. [Survie spatiale](#survie-spatiale)
10. [L'espace](#lespace)
11. [Pressurisation](#pressurisation)
12. [Commandes](#commandes)
13. [État d'avancement et limites connues](#état-davancement)
14. [Pour les développeurs](#pour-les-développeurs)

---

## Installation

| Élément | Version |
|---|---|
| Minecraft | 26.2 |
| Fabric Loader | 0.19.5 ou plus récent (0.20.1 pour le développement) |
| Fabric API | 0.161.0+26.2 (version utilisée pour le développement) |
| Java | 25 ou plus récent (exigé par Minecraft 26.2) |

1. Installez Fabric Loader pour Minecraft 26.2.
2. Copiez `fabric-api-0.161.0+26.2.jar` et `spacecraft-0.4.0.jar` dans le dossier `mods` de l'instance.
3. En multijoueur, installez le mod **sur le serveur et sur chaque client** : il ajoute des blocs, des objets et une entité.

**Copie automatique.** La tâche Gradle `deployToInstance` copie le jar dans le dossier `mods` indiqué par `instance_mods_dir` dans `gradle.properties` (à régler sur votre instance de jeu).

**Compatibilité**

| Mod | État |
|---|---|
| Sodium | Testé par les tests client automatiques (`-PwithCompatMods=sodium,iris`). Le mod adapte un de ses mixins de rendu quand Sodium est présent. |
| Iris | Testé dans les mêmes conditions que Sodium. |
| Distant Horizons | Présent dans l'instance, mais pas testé automatiquement (il bloque le harnais des tests client). Dans l'espace, une base de LOD par tranche visitée ; les LOD lointains peuvent passer devant la Terre. |

---

## Premiers pas en survie

La progression suit celle de Space Engineers. On extrait du minerai, on le **raffine** en lingots, on **assemble** les lingots en composants, puis on fabrique les blocs à l'établi avec ces composants. Les minerais du mod ne passent pas au fourneau. Le fer et l'or vanilla gardent leurs recettes de fourneau, et les machines du mod peuvent aussi les raffiner.

### 1. Trouver les minerais

Le fer et l'or sont ceux de vanilla. Les sept minerais du mod apparaissent dans tous les biomes de l'Overworld, en version pierre et en version « des abîmes » (deepslate), et dans les gisements des astéroïdes. Chaque bloc donne un minerai brut, que Fortune multiplie comme pour le fer. Avec Toucher de soie, on récupère le bloc de minerai, qui se raffine lui aussi.

| Minerai | Rareté | Génération | Altitude | Pioche | Produit raffiné |
|---|---|---|---|---|---|
| Nickel, silicium | courant | 12 filons par chunk, taille 9 | y −32 à 72, surtout vers y 20 | pierre | Lingot de nickel, Plaquette de silicium |
| Cobalt, magnésium, argent | moyen | 6 filons par chunk, taille 8 | y −64 à 32, surtout vers y −16 | fer | Lingot de cobalt, Poudre de magnésium, Lingot d'argent |
| Platine, uranium | rare | 3 ou 4 filons par chunk (3,67 en moyenne), taille 5 ; la moitié des blocs exposés à l'air sont retirés | y −64 à 0, surtout vers y −32 | fer | Lingot de platine, Lingot d'uranium |

**Blocs de minerai brut.** Pour gagner de la place, 9 minerais bruts d'une même sorte donnent un bloc à l'établi, et le bloc rend les 9 minerais, comme le bloc de fer brut de Minecraft. Il se mine à la pioche de son minerai (pierre ou fer, voir le tableau), sans expérience. Il se raffine aussi tel quel, comme les blocs de fer, d'or et de cuivre bruts de Minecraft (voir [Raffinerie](#4-raffinerie)).

**Expérience.** Comme le charbon ou le diamant, les minerais du mod donnent de l'expérience quand on les mine, d'autant plus qu'ils sont rares dans les astéroïdes (la version des abîmes donne autant que la version pierre) :

| Minerai | Part des gisements d'astéroïdes | Expérience par bloc | Comme |
|---|---|---|---|
| Nickel, silicium | ≈ 18 % chacun | 0 à 2 | le charbon |
| Cobalt, magnésium | ≈ 9,5 % chacun | 1 à 3 | — |
| Argent | ≈ 7,6 % | 2 à 5 | le lapis-lazuli |
| Platine, uranium | ≈ 4,5 % chacun | 3 à 7 | le diamant |

Le fer (≈ 21 %) et l'or (≈ 6,5 %) restent ceux de vanilla : pas d'expérience au minage, elle vient au fourneau. Comme pour les minerais vanilla : rien avec Toucher de soie, rien en créatif, rien si la règle `doTileDrops` est fausse. Selon l'outil :
- **pioche** : orbes au bloc cassé, exactement comme vanilla ;
- **foreuse à main** : orbes au bloc foré ; le bloc étant toujours à portée de main, elles rejoignent le foreur (aussi en apesanteur) et réparent ce qui a Raccommodage ;
- **foreuse de vaisseau** : l'expérience va directement au **pilote assis aux commandes** du vaisseau de la foreuse (Raccommodage d'abord, comme des orbes ramassées), sans orbe laissée derrière le vaisseau ; sans pilote (foreuse au sol, marche continue sans personne au poste), elle part en orbes regroupées devant la foreuse, une fois par seconde au plus et à l'arrêt ;
- **explosions et armes** : pas d'expérience pour les balles, les missiles, les explosions des crashs et les cratères. Une explosion vanilla dont un joueur est la source (TNT qu'il a allumée) en donne, comme pour les minerais vanilla.

Le bon minerai à chercher dépend de ce que vous voulez fabriquer :

| Ressource | Ce qu'elle permet de fabriquer |
|---|---|
| Fer seul (avec de la redstone, du verre et du cuivre vanilla) | Le kit de survie, le panneau solaire et la batterie. |
| Fer, nickel, silicium | La raffinerie, l'assembleur, les conteneurs, les convoyeurs, le convertisseur de grille, le poste de pilotage et le train d'atterrissage ; à l'assembleur, les cellules d'énergie et les cellules solaires de la batterie et du panneau solaire avancés. |
| Cobalt | La grille métallique, donc l'armure lourde et le propulseur atmosphérique. |
| Or | Le supraconducteur, donc le gyroscope. |
| Platine (avec cobalt et or) | Le composant de propulseur, donc le propulseur ionique. |
| Magnésium | Les munitions : caisses de munitions de gatling et missiles (P9). |
| Uranium | Les réacteurs (P6b). |

### 2. Kit de survie

Le kit de survie est la première machine. Il se fabrique avec des objets vanilla et regroupe deux fonctions :

- il raffine lentement : vitesse ×0,25 et rendement 70 % (10 minerais donnent 7 lingots ; les fractions s'accumulent d'un minerai à l'autre) ;
- il assemble les composants « de base » à vitesse ×0,5 (voir la colonne « Kit » du tableau d'assemblage).

Il consomme 50 kW pendant qu'il travaille, avec la priorité « Survie ». Sans énergie, il s'arrête : il lui faut des panneaux solaires qui le touchent, et une batterie pour la nuit (8 panneaux et 1 batterie le font tourner jour et nuit, voir [Énergie](#énergie)).

Son interface comporte un emplacement de minerai, 6 emplacements de lingots et 3 sorties de composants. Les lingots raffinés servent directement à l'assemblage. Dans la liste des recettes, un **clic** ajoute 1 composant à la file d'attente et **Maj + clic** en ajoute 10. Dans la file, un **clic** retire 1 composant et **Maj + clic** retire l'entrée entière.

### 3. Recettes d'établi

Lecture des grilles : les lignes sont séparées par `/` et `·` désigne une case vide. Depuis la construction façon SE, **les blocs ne se fabriquent plus à l'établi** : ils se construisent sur place (voir [Construction](#construction-façon-space-engineers)). Seuls restent à l'établi les trois blocs de démarrage, en objets vanilla, les blocs de minerai brut (simple stockage) et le convertisseur de grille. Les outils de construction sortent de l'assembleur ou du kit de survie (voir [Assembleur](#5-assembleur)).

| Résultat | Grille | Ingrédients |
|---|---|---|
| Kit de survie | `IFI / RCR / III` | I lingot de fer, F fourneau, R poudre de redstone, C établi |
| Panneau solaire | `GGG / IDI / III` | G verre, D capteur de lumière du jour, I lingot de fer |
| Batterie | `IRI / CRC / IRI` | I lingot de fer, R poudre de redstone, C lingot de cuivre |
| Convertisseur de grille | `·D· / CTC / ·P·` | D écran, C composant de construction, T ordinateur, P plaque d'acier |
| Bloc de minerai brut (nickel, silicium, cobalt, magnésium, argent, platine, uranium) | `MMM / MMM / MMM` | M minerai brut |
| 9 minerais bruts | sans forme | 1 bloc de minerai brut |

La liste de construction des trois blocs de démarrage est exactement leur recette : un bloc fabriqué, posé puis meulé rend ses ingrédients. Les objets de bloc déjà possédés (mondes d'avant la construction, créatif) se posent toujours complets.

### 4. Raffinerie

La raffinerie raffine à vitesse ×1 avec un rendement de 100 %. Elle consomme 120 kW (priorité « Usines ») et dispose d'un emplacement de minerai et de 4 sorties. Au kit de survie, les durées sont multipliées par 4 et le rendement passe à 70 %.

| Entrée (brut, minerai ou minerai des abîmes) | Produit | Durée en raffinerie |
|---|---|---|
| Nickel / silicium | Lingot de nickel / Plaquette de silicium | 2 s |
| Cobalt / magnésium / argent | Lingot de cobalt / Poudre de magnésium / Lingot d'argent | 2,5 s |
| Platine / uranium | Lingot de platine / Lingot d'uranium | 3 s |
| Fer brut, minerai de fer | Lingot de fer | 2 s |
| Or brut, minerai d'or | Lingot d'or | 2,5 s |
| Cuivre brut, minerai de cuivre | Lingot de cuivre | 2 s |
| Roche (`stone`, `cobblestone`, `deepslate`, `cobbled_deepslate`) | Gravier raffiné, 1 pour 2 blocs | 1 s |

Un **bloc de minerai brut** (ceux du mod, et les blocs de fer, d'or et de cuivre bruts) donne le produit de ses 9 minerais, en 9 fois plus de temps : 18 s pour un bloc de fer brut, 27 s pour un bloc d'uranium brut. Le débit est le même qu'avec des minerais séparés, mais une pile en contient 9 fois plus.

### 5. Assembleur

L'assembleur produit les 20 composants à vitesse ×1. Il consomme 80 kW (priorité « Usines ») et dispose de 9 entrées et 3 sorties. Le kit de survie ne fabrique que les composants marqués « oui » dans la colonne « Kit », et il met deux fois plus de temps.

| Composant | Ingrédients (lingots) | Durée | Kit | Sert aujourd'hui à |
|---|---|---|---|---|
| Plaque d'acier | 3 fer | 2 s | oui | presque tous les blocs, convertisseur de grille |
| Plaque intérieure | 1 fer | 1 s | oui | conteneurs, convoyeurs, poste de pilotage, siège et cabine passager |
| Composant de construction | 2 fer | 1,5 s | oui | conteneurs, convertisseur de grille, propulseur ionique, train d'atterrissage |
| Grille métallique | 2 fer, 1 nickel, 1 cobalt | 3 s | oui | armure lourde, propulseur atmosphérique |
| Poutrelle | 2 fer | 1,5 s | oui | fenêtre blindée, panneau solaire avancé |
| Petit tube d'acier | 1 fer | 1 s | oui | convoyeurs |
| Grand tube d'acier | 3 fer | 2 s | oui | raffinerie, propulseur atmosphérique, gyroscope, train |
| Moteur | 2 fer, 1 nickel | 3 s | oui | machines, convoyeurs, propulseur atmosphérique, gyroscope, train |
| Ordinateur | 1 fer, 1 silicium | 2 s | oui | raffinerie, assembleur, convertisseur de grille, blocs avancés, poste de pilotage, gyroscope |
| Écran | 1 fer, 1 silicium | 2 s | oui | assembleur, convertisseur de grille, poste de pilotage, cabine passager |
| Verre pare-balles | 3 silicium | 3 s | oui | fenêtre blindée, poste de pilotage, cabine passager |
| Composant de propulseur | 3 fer, 1 cobalt, 1 or, 1 platine | 5 s | non | propulseur ionique |
| Supraconducteur | 2 fer, 1 or | 4 s | non | gyroscope |
| Cellule d'énergie | 2 fer, 1 nickel, 1 silicium | 3 s | non | batterie avancée |
| Cellule solaire | 1 nickel, 2 silicium | 3 s | non | panneau solaire avancé |
| Composant de réacteur | 3 fer, 2 gravier raffiné, 1 argent | 5 s | non | (phases futures) |
| Composant de gravité | 1 argent, 2 or, 2 cobalt, 2 fer | 6 s | non | (phases futures) |
| Composant médical | 2 fer, 1 nickel, 1 argent | 5 s | non | (phases futures) |
| Composant radio | 1 fer, 1 silicium | 3 s | non | (phases futures) |
| Composant de détecteur | 1 fer, 1 nickel | 3 s | non | capteur, tourelle gatling |
| Caisse de munitions de gatling | 4 fer, 1 nickel, 2 poudre de magnésium | 3 s | non | gatling, tourelle gatling (100 coups) |
| Missile | 6 fer, 2 nickel, 1 silicium, 4 poudre de magnésium, 1 platine | 6 s | non | lance-missiles, tourelle lance-missiles |
| Outil de construction | 2 fer, 1 silicium | 2 s | oui | poser des squelettes |
| Soudeuse | 5 fer, 1 nickel, 1 gravier raffiné | 3 s | oui | monter et réparer les blocs |
| Meuleuse | 3 fer, 1 nickel, 2 gravier raffiné, 1 silicium | 3 s | oui | démonter les blocs |
| Foreuse à main | 6 fer, 2 nickel, 2 gravier raffiné, 1 silicium | 4 s | oui | creuser le terrain |

Dans ce tableau, « silicium » désigne la plaquette de silicium. Les composants servent maintenant surtout à la soudure des blocs (listes plus bas).

### 6. Conteneurs et convoyeurs

| Bloc | Rôle |
|---|---|
| Petit conteneur cargo | 27 emplacements (3 rangées) |
| Grand conteneur cargo | 3 × 3 × 3 blocs, 729 emplacements ; la fenêtre en montre 54 et défile (molette, barre, flèches, Page ↑ et Page ↓) |
| Tube convoyeur | se raccorde sur ses 6 faces ; un bras est dessiné vers chaque face reliée |
| Jonction de convoyeurs | bloc plein raccordé sur ses 6 faces |
| Trieur de convoyeurs | fait passer de l'arrière vers l'avant les seuls objets de sa liste, ou tous sauf eux, et coupe le réseau en deux |

Les tubes, les jonctions, les conteneurs et les machines se relient **par simple contact**, sur toutes leurs faces, sauf la face avant des blocs orientés qui n'y servent pas (bouche d'une arme, port d'un connecteur, tuyère d'un propulseur à hydrogène, face de travail d'un outil de vaisseau, sortie d'une bouche d'aération, monture d'une tourelle, liaison d'une articulation). Les blocs de plusieurs cases ne se relient, eux, que par les ports dessinés sur leur modèle (voir [Les blocs de plusieurs cases](#les-blocs-de-plusieurs-cases)). Tous forment alors un réseau de convoyeurs, et les transferts y sont instantanés, comme dans Space Engineers. Un tube montre un bras vers une face exactement quand le réseau y passe : un tube en squelette, qui ne relie encore rien, n'en a aucun, et ses bras apparaissent quand il est soudé à 100 %. Toutes les 0,5 s, chaque machine échange avec le réseau :

- les raffineries et le kit de survie tirent du minerai depuis les conteneurs (une fois par seconde seulement tant qu'ils n'ont rien à raffiner) ;
- l'assembleur tire les lingots dont la tête de sa file d'attente a besoin, garde ce qui servira à la suite de la file et renvoie le reste ; file finie et écran fermé, tout ce qui n'a pas servi repart vers les conteneurs ;
- les machines poussent leurs sorties vers les conteneurs. Seuls les conteneurs cargo acceptent les dépôts du réseau, avec un recours quand ils sont pleins : un connecteur en mode Éjecter détruit le trop-plein (voir [Amarrer : le connecteur](#amarrer--le-connecteur-p8)).

**Voir tous ses conteneurs d'un coup.** Clic droit sur un conteneur cargo : à gauche de son écran, le panneau « Conteneurs reliés » montre tous ceux du même réseau, qu'ils se touchent, soient joints par des tubes, se trouvent de l'autre côté d'un trieur (quel que soit son filtre) ou à bord d'un vaisseau verrouillé à un connecteur. Une ligne donne l'objet le plus abondant, le nom et le remplissage (vert, orange à partir des trois quarts des cases, rouge quand elles sont toutes prises) ; l'infobulle ajoute les cases occupées et la position.

- **Un clic sur une ligne ouvre ce conteneur à la place**, même hors de portée de main : on y prend et on y dépose normalement. La pile tenue au curseur suit : prenez dans l'un, cliquez sur l'autre, déposez.
- La **molette** ou la barre fait défiler une longue liste. Elle montre 128 conteneurs au plus ; une dernière ligne compte les autres. Les noms donnés dans le terminal (**K**) servent à s'y retrouver : la liste est triée par nom, « Cargo 2 » avant « Cargo 10 ».
- L'écran d'un conteneur éloigné reste ouvert tant que vous restez près du premier que vous avez ouvert et que le réseau les relie : un tube cassé entre les deux le ferme.
- Un conteneur que vous n'avez pas le droit d'ouvrir n'est pas dans la liste. Un conteneur seul n'a pas de panneau. Sur un écran très étroit, le panneau se réduit aux icônes.

On obtient donc une chaîne automatique : minerai déposé dans un conteneur, puis raffinerie, puis conteneur, puis assembleur, puis conteneur. Les entonnoirs fonctionnent aussi : ils remplissent les entrées des machines et vident leurs sorties. En multijoueur, une machine n'échange qu'avec les conteneurs de son propriétaire et de son équipe (voir [Multijoueur](#multijoueur--casser-oui-fouiller-non)).

**Le trieur de convoyeurs.** C'est un bloc de 1 × 1 × 1 avec deux ports, l'arrière et l'avant (le côté vers lequel il regarde à la pose). Clic droit pour ouvrir son écran, puis on règle ses 18 cases. Chaque case est un **fantôme** : on clique dessus avec un objet en main et elle en garde une copie, sans rien prendre. Un clic avec la main vide ou avec Maj vide la case, et Maj-clic sur un objet de l'inventaire l'ajoute à la première case libre. Le bouton « Vider le filtre » efface tout.

- **Laisser passer ou bloquer.** Deux boutons au-dessus de la liste en choisissent le sens. « Laisser passer » (liste blanche, réglage de départ) : seuls les objets de la liste passent ; liste vide, rien ne passe. « Bloquer » (liste noire, cadre rouge) : tout passe, sauf les objets de la liste ; liste vide, tout passe. Changer de sens garde les 18 cases. Devant un connecteur en mode Éjecter, réglez d'abord la liste, puis « Bloquer » : une liste noire vide détruit tout le cargo, sans récupération.
- **Sens unique.** Le trieur tire lui-même, sur le réseau de l'arrière, les objets qu'il laisse passer : dans les conteneurs, dans les sorties des machines (raffineries, assembleur, kit de survie), et dans les entrées d'un assembleur pour ce qui ne sert plus à sa file. Il les pousse vers les conteneurs du réseau de l'avant, puis, s'ils sont pleins, vers un connecteur en mode Éjecter de ce réseau. Il ne pousse rien dans l'autre sens. Le débit vers les conteneurs est de 32 objets toutes les 0,5 s, soit 64 par seconde. Vers un connecteur Éjecter, seul le débit d'éjection compte : 1 280 par seconde par défaut. Une sorte que l'avant refuse ne bloque pas les suivantes : chaque passage reprend là où le précédent s'est arrêté, ou juste après le dernier emplacement servi quand le débit d'éjection est atteint.
- **Frontière.** Le trieur coupe le réseau en deux. Les objets qu'il ne laisse pas passer, les gaz (oxygène, hydrogène) et le tirage des machines ne traversent pas : une raffinerie posée devant le trieur ne voit pas les conteneurs de derrière. Seule exception : les demandes des assembleurs (ci-dessous). L'énergie, elle, passe, car elle circule par grille et non par les convoyeurs. Les tubes collés aux deux ports y dessinent un bras, ceux collés aux flancs n'en dessinent pas.
- **Demandes des assembleurs.** Vous pouvez trier toute votre base et continuer à fabriquer. Quand un assembleur (ou un kit de survie) manque d'un ingrédient sur son propre réseau, il va le chercher dans les conteneurs triés, à travers les trieurs qui laissent passer cet objet (dans leur liste blanche, ou hors de leur liste noire) : dans les deux sens, et à travers plusieurs trieurs à la suite. Il ne prend que ce que sa file demande, et le trieur ne lui reprend rien de ce qui sert à la file, sauf quand il ne reste plus de place pour l'élément en cours. Une fois la file vide et l'écran fermé, ce qui reste repart dans les tubes et le trieur le range, même sans conteneur du côté de l'assembleur. Une demande fouille 64 réseaux au plus, du plus proche au plus lointain ; si l'objet n'est nulle part, l'assembleur redemande toutes les 2 secondes. Le bouton « Demandes assembleurs : oui » de l'écran du trieur (ou son écran de réglages, ou les actions `requests_on` et `requests_off`) les bloque ; un trieur à l'arrêt, sans énergie ou d'une autre équipe n'en laisse passer aucune.
- **Énergie.** Il consomme 2 kW quand il est en marche, sauf avec une liste blanche vide. Sans énergie, à l'arrêt ou avec une liste blanche vide, rien ne passe.
- **Pertes.** Il n'en a aucune, sauf ce qui part par un connecteur Éjecter à l'avant : c'est détruit. Si l'avant est plein, ou si son connecteur Éjecter attend, les objets restent à l'arrière (état « Côté avant plein »). Si rien à l'avant ne peut les recevoir (ni conteneur de l'équipe qui les accepte, ni connecteur Éjecter), l'état est « Aucune destination à l'avant ». Si l'avant n'a plus qu'un connecteur Éjecter dont le débit est épuisé, ou réglé sur ce mode depuis moins de 3 s, le trieur attend son tour sans alerte (« Débit limité par l'éjection à l'avant »). Si un tube relie aussi l'arrière à l'avant, les deux côtés ne forment qu'un réseau : le trieur ne fait rien et le signale (« Avant et arrière sur le même réseau »).
- **Réglage.** Seul l'équipage règle le filtre : le propriétaire et son équipe, comme pour le réglage des blocs (voir [Multijoueur](#multijoueur--casser-oui-fouiller-non)). La liste et son sens sont gardés à la sauvegarde, à l'assemblage, au désassemblage, à la scission et à la fusion. Les cases fantômes ne contiennent jamais d'objet : un entonnoir, le meulage ou la casse du bloc n'en rendent aucun.

---

## Construction façon Space Engineers

Les blocs du mod ne se fabriquent plus : ils se **construisent sur place**, comme dans Space Engineers, dans le monde comme à bord d'un vaisseau en vol.

### Les quatre outils

| Outil | Usage |
|---|---|
| **Outil de construction** | Clic droit : pose le **squelette** du bloc sélectionné. Il ne coûte que la **première unité** de sa liste (souvent une plaque d'acier). Un aperçu fantôme montre où et comment il sera posé : bleu s'il est posable, rouge sinon. |
| **Soudeuse** | Maintenir le clic droit sur un bloc : elle prend les composants dans l'inventaire, dans l'ordre de la liste, et monte l'intégrité jusqu'à 100 %. Elle répare aussi les blocs endommagés. |
| **Meuleuse** | Maintenir le clic droit : démonte le bloc deux fois plus vite et rend **exactement** les composants démontés, entiers. Un conteneur meulé vide d'abord son contenu dans l'inventaire. Inventaire plein : le meulage s'arrête, rien n'est perdu. |
| **Foreuse à main** | Maintenir le clic droit sur le terrain : creuse une sphère d'environ 2,6 blocs de diamètre (pierre : 8 blocs par seconde). Un bloc plus dur prend plus longtemps : l'obsidienne, environ 4 secondes. Le butin va dans l'inventaire (minerai brut, pierre taillée, glace entière) ; les minerais lâchent leurs orbes d'expérience, qui rejoignent le foreur (voir [Trouver les minerais](#1-trouver-les-minerais)). Elle fore **tout**, avec le butin d'une pioche en diamant : tous les minerais, vanilla (redstone éteinte ou allumée, quartz et or du Nether, débris antiques compris) et du mod, la pierre, la terre, le sable, le gravier, l'obsidienne, le bois, la laine, le verre, les blocs de construction isolés, les conteneurs… Elle épargne la bedrock et les autres blocs incassables (barrière, cadre de l'End, ardoise renforcée…), les fluides, et les blocs de vaisseau et de station : blocs du mod, et blocs de construction vanilla (briques, béton, escaliers, dalles, verre…) reliés à une station. Le contenu d'un coffre, d'un four ou d'un tonneau foré va dans l'inventaire avec lui (au sol si l'inventaire est plein, ou si le conteneur est à un autre joueur sur un serveur protégé) ; une boîte de Shulker garde son contenu (celle d'un autre joueur, sur un serveur protégé, tombe au sol, pleine). Une porte ou un lit est foré une seule fois, en entier. Elle ne fore pas à travers un bloc qu'elle épargne : derrière une armure ou de la bedrock, rien ne part. Le clic droit sur un minerai lance toujours le forage (le minerai de redstone ne s'allume plus à la place) ; sur un bloc qui répond au clic (coffre, four, porte, bouton, enclume, meule, tailleur de pierre…), il garde son usage habituel (accroupi, on les fore). Comme une pioche, elle fissure le bloc qu'elle attaque, et chaque bloc foré se brise en éclats avec son bruit de casse ; les joueurs proches le voient aussi, avec les éclats de forage. |

Les outils ne ralentissent pas : on peut marcher et sprinter en soudant. Soudeuse, meuleuse et foreuse puisent dans la **batterie de la combinaison** tant qu'elles travaillent (une charge : 15 minutes de soudure ou de meulage, 10 minutes de forage) ; à court d'énergie, l'outil s'arrête. La foreuse ne creuse que ce qui est à portée de main et en vue (pas à travers un mur). En créatif, la pose donne un bloc complet, et soudure et meulage sont rapides, sans rien consommer ni rendre.

**Choisir le bloc** (outil de construction en main) :
- **G** ouvre la palette, classée par catégorie (armure, logistique, production, énergie, survie, utilitaires, vaisseau, logique, mécanique). L'infobulle donne, sous le nom du bloc, une phrase qui dit à quoi il sert, puis son poids, la puissance maximale qu'il fournit (panneaux, réacteurs, moteur à hydrogène, batteries), le temps de soudure, le seuil de fonctionnement et la liste des composants.
- **Formes** : l'armure légère, l'armure lourde et la fenêtre blindée existent chacune en 12 formes (pente, coin, coin inversé, demi-bloc, pente et coins 2×1, coin incliné, noue). Dans la palette, un clic sur le cube déplie ses formes dessous.
- **Surfaces d'un seul tenant** : l'armure légère, l'armure lourde et la fenêtre blindée se raccordent entre blocs du même matériau, cubes et formes compris ; la bordure ne se dessine que sur les bords de la surface. Un bloc encore en construction ne se raccorde pas. Un pack de ressources qui redessine ces blocs doit fournir les 47 tuiles de `textures/block/connected`, sinon le bloc posé garde l'aspect du mod.
- **Accroupi + clic** sur un bloc construit : pipette, le bloc visé devient la sélection.
- **Tourner le bloc** avant de le poser : six touches, un quart de tour par appui, par rapport à votre vue. **Suppr** et **Page ↓** le tournent à gauche et à droite, **Début** et **Fin** le basculent vers le haut et vers le bas, **Inser** et **Page ↑** le penchent à gauche et à droite. **Retour arrière** revient à l'orientation automatique.
- Chaque outil garde sa sélection : plusieurs outils de construction dans la barre rapide font office de favoris.

### Peindre les blocs

Le **pistolet à peinture** se fabrique à l'assembleur. Il peint l'armure légère, l'armure lourde et la vitre blindée, cubes et formes, au sol comme à bord d'un vaisseau, même en vol.

| Geste | Effet |
|---|---|
| **Clic droit** (tenu si l'on veut) | Peint le bloc visé avec la couleur et la finition choisies. |
| **Accroupi + clic droit** | Pipette : copie la peinture du bloc visé. Un bloc sans peinture donne la gomme. |
| **B** (pistolet en main) | Ouvre l'écran : couleur (carré, HEX, RVB, TSL), finition, gomme, couleurs enregistrées et récentes. **X** échange les deux couleurs. |

- **16 finitions** : standard, mat, satiné, brillant, brossé, chrome, poli, carbone, caoutchouc, céramique, anodisé, nacré, rouille, camouflage, bandes de danger et néon. Une vitre ne prend que la couleur, pour rester transparente.
- **Raccords** : les blocs de même peinture forment une seule surface. Sous une même finition (hors standard), l'armure légère et l'armure lourde se raccordent aussi.
- **Coût** : un peu d'énergie de la combinaison (3 000 blocs par charge), rien en créatif.
- **La peinture reste** à l'assemblage et au désassemblage, quand un vaisseau se scinde ou fusionne, dans un plan, son impression et sa projection une fois soudée. Un bloc cassé ou remplacé la perd ; un bloc endommagé puis réparé la garde. Le projecteur ne repeint jamais un bloc déjà construit.
- **Droits** : à bord, il faut pouvoir modifier le vaisseau ; au sol, pouvoir y construire. La pipette marche partout.
- **Opérateurs** : `/spacecraft paint area <de> <à> <RRVVBB> [finition]`, `/spacecraft paint ship <vaisseau> <RRVVBB> [finition]`, ou `clear` à la place de la couleur pour effacer.
- **Mondes peints avec SC Painter** : retirez son jar (les deux mods ne se lancent pas ensemble). Couleurs, finitions et vitres sont converties au chargement ; seul le réglage de l'ancien pistolet est perdu. Faites une copie du monde avant.
- **Limites** : un pack de ressources qui remplace le modèle d'une armure y cache la peinture ; l'hologramme du projecteur n'est pas teinté.

### Paliers, intégrité et fonctionnement

Un bloc passe par quatre paliers visibles : **squelette** (treillis, sous un tiers de l'intégrité), **en construction** (panneaux manquants), **complet**, **endommagé** (bosses et brûlures). Chaque composant monté apporte de l'intégrité (plaque d'acier 100, composant de construction 30, moteur 40, ordinateur 1…).

Un bloc ne **fonctionne** qu'au-delà de son **seuil critique**. Sous ce seuil, une machine ne travaille pas et ne consomme rien, une batterie ne charge ni ne décharge, un panneau ne produit rien, un propulseur ne pousse pas (ni ne brûle d'hydrogène), un conteneur ou un réservoir n'échange rien avec les convoyeurs, une salle médicale ne soigne pas, et son menu ne s'ouvre pas. Les blocs sans logique propre (armures, convoyeurs, train d'atterrissage, poste de pilotage) fonctionnent une fois complets : un tube en squelette coupe le réseau de convoyeurs, un poste incomplet refuse le pilote. Un bloc simplement **endommagé** (aucun composant perdu) continue de fonctionner.

Le HUD de construction, à droite du réticule, affiche avec la soudeuse ou la meuleuse le bloc visé, sa barre d'intégrité avec le repère du seuil, et ses composants (`monté/total`, nombre en inventaire ; la prochaine unité est surlignée, ce qui manque est en rouge). Avec l'outil de construction, il affiche la sélection, l'orientation et le coût complet.

### Casse, chocs et explosions

- **Incassables à la main en survie** : seule la meuleuse démonte les blocs du mod. Le créatif casse comme d'habitude.
- **Aucun bloc complet n'est jamais lâché** : pas de table de butin, donc ni explosion, ni piston, ni autre mod ne transforme un squelette en bloc complet.
- **Chocs de vaisseau** (dégâts de collision, `docs/COLLISION_DAMAGE.md`) : au-delà de 5 m/s, l'énergie du choc (≈ ½·m·v²) abîme les blocs touchés, et ce qu'un bloc détruit n'a pas absorbé traverse la coque vers l'arrière en s'élargissant en cône et en s'atténuant, jusqu'à épuisement : l'armure lourde arrête bien mieux un choc que l'armure légère. Un bloc de station heurté prend sa part ; le terrain et les blocs vanilla du monde ne s'abîment pas. Les blocs vanilla **embarqués** s'usent et cèdent comme une armure un peu plus légère (180 points au plus, à 5 kJ le point, soit 0,9 MJ ; moins pour un bloc plus léger) : leur contenu (coffre, tonneau…) est toujours lâché, leur butin à 30 % ; bedrock et barrière transmettent le choc sans s'abîmer. Les composants au-dessus de la nouvelle intégrité sont détruits ; à 0, le bloc est détruit et ne laisse qu'environ 30 % de ses composants. Ordres de grandeur pour un vaisseau en armure légère qui frappe à plat :

  | Vitesse | Petit vaisseau (27 blocs) | Grand vaisseau (288 blocs) |
  |---|---|---|
  | ≤ 5 m/s | rien (atterrissage normal) | rien |
  | 10–20 m/s | éraflures sur la face de contact | face de contact très abîmée |
  | 40 m/s | face de contact détruite, la suivante abîmée | deux couches détruites |
  | 70 m/s | les deux tiers détruits | la moitié détruite |
  | 100 m/s (vitesse maximale, atteinte en tombant depuis l'espace) | pulvérisé | 70 % détruits |

  Un choc violent fait une explosion (particules et son, sans dégât au terrain). Un **réservoir d'hydrogène** (rempli à plus de 5 %) ou un **lance-missiles chargé** (ou une tourelle lance-missiles chargée) détruit par un choc explose pour de bon : il abîme les blocs autour (comme une TNT pour un réservoir plein) et blesse les créatures proches, sans toucher au terrain ; son contenu part dans l'explosion. Au plus 16 explosions par choc.
- **Cratères** : un crash creuse le terrain, comme une explosion de TNT à l'endroit du choc et de même force que lui (petit vaisseau à 100 m/s : une TNT ; grand vaisseau de 288 blocs : une explosion de puissance 10, un cratère de 8 blocs de rayon dans la terre ; à 20 m/s presque rien). Les dégâts du vaisseau n'en dépendent pas. La pierre résiste bien (une entaille), la bedrock n'est pas touchée ; l'obsidienne, l'obsidienne pleureuse et le coffre de l'Ender ont, partout dans le jeu (TNT, creepers, Wither, crashs), la résistance aux explosions de la pierre de l'End (9 au lieu de 1 200 et 600) ; au fond de l'eau, rien ; les blocs du mod (stations) ne sont pas creusés ; personne n'est blessé ni repoussé par le cratère. Les objets tombent comme pour une TNT (règle `tnt_explosion_drop_decay`), regroupés en au plus 64 piles. Les zones protégées sont respectées (pilote, sinon propriétaire) ; sur un serveur, un vaisseau sans propriétaire ni pilote ne creuse rien. Règle de jeu : `/gamerule spacecraft:collision_terrain_damage false` pour désactiver les cratères. Partout : Overworld, Nether, End, astéroïdes.
- **Ce qui ne s'abîme pas** : un vaisseau posé, ou qui pousse de tous ses propulseurs contre le sol, un mur ou une épave ; un vaisseau qui apparaît imbriqué dans quelque chose (chargement, passage d'une dimension à l'autre) et s'en dégage.
- **Éperonnage** : éperonner abîme les deux vaisseaux, mais le vaisseau éperonné suit les règles des armes : un vaisseau allié (même joueur, même équipe) n'est pas abîmé quand le tir ami est coupé (actif par défaut), un vaisseau protégé d'un autre joueur l'est (la propriété ne protège pas contre la destruction), ses occupants ne sont blessés que si le PvP est permis (l'éperonneur est alors l'attaquant), et sur un serveur un vaisseau sans propriétaire ni pilote n'abîme rien chez les autres (ni vaisseau, ni station). Sur un serveur où les armes sont coupées (le défaut), l'éperonneur n'abîme ni ne blesse un joueur non allié, son vaisseau ou sa base : chacun n'y perd que ce que fait sa propre vitesse (voir [Armes](#armes-p9)). L'éperonneur subit toujours sa propre part.
- **Occupants d'un vaisseau qui s'écrase** (passagers assis, joueurs debout à bord, créatures embarquées) : blessés selon la décélération, comme une chute (l'armure ne protège pas, les enchantements de protection oui ; rien pour les joueurs si la règle `fall_damage` est désactivée) ; indemnes jusqu'à environ 12 m/s, quelques cœurs à 18–20 m/s, mortel vers 32 m/s, un crash à 100 m/s tue. Une station ancrée accostée doucement, une rotation régulière ou une articulation qui démarre ne blessent personne.
- **Explosions** : une TNT ou un creeper retire des points d'intégrité aux blocs du mod, dans le monde comme à bord d'un vaisseau (une TNT : 500 points au centre, plus rien à 6 blocs) ; un bloc détruit ne laisse qu'environ 30 % de ses composants (son contenu est répandu, comme en vanilla). Un vaisseau protégé est abîmé comme un autre ; seules les zones protégées (point d'apparition, mods de protection) sont épargnées.

### Listes de construction

Dans l'ordre de montage ; « * » marque le groupe dont la dernière unité est le seuil critique (sinon, c'est la dernière unité du bloc). Temps : soudure complète à la soudeuse.

| Bloc | Composants | Seuil | Temps |
|---|---|---|---|
| Armure légère | plaque d'acier ×2 | 100 % | 2 s |
| Pente d'armure légère | plaque d'acier ×1 | 100 % | 1,5 s |
| Armure lourde | plaque d'acier ×4, grille métallique ×2, plaque d'acier ×2 | 100 % | 6 s |
| Fenêtre blindée | poutrelle ×1, verre pare-balles ×2 | 100 % | 3 s |
| Cadre de champ de force | plaque d'acier, composant de construction, petit tube, supraconducteur, ordinateur*, plaque d'acier | 67 % | 6 s |
| Forme en vitre (pente, coin, demi-bloc…) | poutrelle ×1, verre pare-balles ×1 (×2 pour les trois plus grandes : coin inversé, base de pente 2×1, base de coin inversé 2×1) | 100 % | 1,5 à 3 s |
| Tube convoyeur | plaque intérieure, composant de construction, petit tube | 100 % | 1,5 s |
| Jonction de convoyeurs | plaque intérieure ×2, composant de construction ×2, petit tube ×2, moteur | 100 % | 3 s |
| Trieur de convoyeurs | plaque intérieure ×3, composant de construction ×3, petit tube ×3, moteur, ordinateur ×2*, plaque intérieure | 94 % | 4 s |
| Petit conteneur cargo | plaque intérieure ×3, composant de construction ×3, petit tube, ordinateur*, plaque intérieure | 91 % | 4 s |
| Grand conteneur cargo | plaque intérieure ×30, composant de construction ×8, grille ×4, petit tube ×5, moteur ×2, ordinateur ×2*, plaque intérieure ×6 | 91 % | 24 s |
| Kit de survie | fer ×3, établi, fourneau*, redstone ×2, fer ×2 | 68 % | 5 s |
| Raffinerie | plaque d'acier ×3, composant de construction ×2, grand tube ×2, moteur ×2, grille, ordinateur*, plaque d'acier | 86 % | 15 s |
| Assembleur | plaque d'acier ×3, composant de construction ×2, moteur ×2, grille, écran, ordinateur*, plaque d'acier | 83 % | 12 s |
| Panneau solaire | fer ×3, verre ×3, capteur de lumière du jour*, fer ×2 | 73 % | 4 s |
| Batterie | fer ×2, cuivre ×2, redstone ×3*, fer ×2 | 68 % | 6 s |
| Panneau solaire avancé | poutrelle ×2, composant de construction ×2, ordinateur, cellule solaire ×4*, plaque d'acier | 53 % | 6 s |
| Batterie avancée | plaque d'acier ×3, composant de construction ×2, ordinateur, cellule d'énergie ×3*, plaque d'acier | 84 % | 8 s |
| Poste de pilotage | plaque d'acier, plaque intérieure, composant de construction, écran ×2, ordinateur, verre pare-balles ×3, plaque d'acier | 100 % | 8 s |
| Siège passager | plaque intérieure ×2, composant de construction ×2, plaque d'acier | 100 % | 4 s |
| Cabine passager | plaque d'acier, plaque intérieure ×2, composant de construction, écran, verre pare-balles ×3, plaque d'acier | 100 % | 7 s |
| Train d'atterrissage | plaque d'acier ×8, composant de construction ×2, grand tube, moteur, plaque d'acier ×4 | 100 % | 12 s |
| Propulseur atmosphérique | plaque d'acier ×3, composant de construction ×2, grand tube ×2, grille, moteur ×3*, plaque d'acier | 86 % | 10 s |
| Propulseur ionique | plaque d'acier ×3, composant de construction ×2, grand tube, composant de propulseur ×4*, plaque d'acier | 88 % | 12 s |
| Gyroscope | plaque d'acier ×3, composant de construction ×2, grille, grand tube, moteur ×2, supraconducteur ×2, ordinateur*, plaque d'acier | 87 % | 10 s |
| Salle médicale | plaque intérieure ×18, composant de construction ×7, grille ×5, petit tube ×2, écran, ordinateur, composant médical ×2*, plaque intérieure ×2 | 96 % | 20 s |
| Générateur O2/H2 | plaque d'acier ×3, composant de construction, grand tube, moteur ×2, ordinateur*, plaque d'acier | 82 % | 10 s |
| Réservoir d'oxygène | plaque d'acier ×6, grand tube ×4, petit tube ×4, ordinateur ×2*, plaque d'acier ×2 | 82 % | 16 s |
| Réservoir d'hydrogène | plaque d'acier ×6, grand tube ×8, ordinateur ×2*, plaque d'acier ×2 | 84 % | 20 s |
| Moteur à hydrogène | plaque d'acier ×3, grand tube, moteur ×2, cellule d'énergie, ordinateur*, plaque d'acier | 83 % | 10 s |
| Propulseur à hydrogène | plaque d'acier ×3, composant de construction, grille, grand tube ×3*, plaque d'acier | 84 % | 10 s |
| Bouche d'aération | plaque d'acier ×3, composant de construction ×4, moteur ×2, ordinateur ×2*, plaque d'acier | 83 % | 6 s |
| Porte coulissante | plaque intérieure ×4, composant de construction ×4, petit tube, moteur, ordinateur*, plaque d'acier ×2 | 54 % | 4 s |
| Petit réacteur | plaque d'acier ×3, composant de construction ×2, grand tube ×2, grille, ordinateur, composant de réacteur ×4*, plaque d'acier ×2 | 77 % | 15 s |
| Grand réacteur | plaque d'acier ×6, composant de construction ×4, grand tube ×4, grille ×4, moteur ×2, ordinateur ×2, supraconducteur ×2, composant de réacteur ×12*, plaque d'acier ×4 | 81 % | 30 s |
| Générateur de bouclier | plaque d'acier ×8, composant de construction ×10, moteur ×4, cellule d'énergie ×12, supraconducteur ×16, composant de propulseur ×4, ordinateur ×8, composant de gravité ×8*, verre pare-balles ×4, plaque d'acier ×4 | 93 % | 30 s |
| Générateur de gravité | plaque d'acier ×3, composant de construction ×3, grand tube, moteur ×2, ordinateur, composant de gravité ×2*, plaque d'acier | 95 % | 15 s |
| Antenne | plaque d'acier ×5, grand tube ×3, petit tube ×5, composant de construction ×3, ordinateur, composant radio ×4*, plaque d'acier ×2 | 83 % | 15 s |
| Balise | plaque d'acier ×5, composant de construction ×3, grand tube ×2, ordinateur, composant radio ×3*, plaque d'acier ×2 | 80 % | 10 s |

### Les blocs de plusieurs cases

Dix-huit blocs ont leur taille de Space Engineers. Ils se posent d'un coup, se soudent et se meulent comme un seul bloc, et s'ouvrent depuis n'importe laquelle de leurs cases.

| Bloc | Taille (largeur × hauteur × longueur) | Par rapport à l'ancien modèle d'une case | Convoyeurs |
|---|---|---|---|
| Grand conteneur cargo | 3 × 3 × 3 | 729 emplacements au lieu de 54, plus cher, plus lourd | au centre de chaque face, sauf l'avant |
| Réservoirs d'oxygène et d'hydrogène | 1 × 2 × 1 | contenance, prix et masse doublés | au dos en bas, dessus et dessous |
| Générateur O2/H2 | 1 × 2 × 1 | rien ne change | au dos et dessous |
| Moteur à hydrogène | 1 × 1 × 2 | rien ne change | flancs et dessous à l'avant, dos à l'arrière |
| Panneaux solaires, simple et avancé | 4 × 2, sur pieds | même production au total ; à l'ombre, elle suit la part du panneau qui voit le soleil | aucun |
| Salle médicale | 2 × 1 × 2 | plus chère, 3 t | au dos |
| Balise | 1 × 2 × 1 | même portée, plus chère, 1,6 t | aucun |
| Antenne | 1 × 6 × 2 | même portée, plus chère, 3 t | aucun |
| Foreuse de vaisseau | 1 × 1 × 3 | même travail devant la tête, plus chère, 5 t | bloc du fond |
| Soudeuse et meuleuse de vaisseau | 1 × 1 × 2 | rien ne change | bloc du fond |
| Lance-missiles | 1 × 1 × 2 | mêmes tirs, plus cher | bloc du fond |
| Train d'atterrissage | 1 × 2 × 3 | un seul verrou par train, plus cher, 2 t | aucun |
| Piston | 1 × 1 × 2 | mêmes vitesse, force et course | à l'arrière |
| Tourelles gatling et lance-missiles | 3 × 3 × 3 | mêmes tirs, tête qui s'abaisse plus, plus chères | en bas du socle |

**Vos anciens blocs restent.** Ceux que vous avez posés avant gardent leur taille, leur contenu et leurs réglages ; leur nom porte « (ancien modèle) ». On ne les construit plus que par un plan qui en contient.

**Étanchéité.** L'antenne et les tourelles ne ferment une coque que par-dessous. La place devant l'écran de la salle médicale laisse passer l'air.

---

## Énergie

### La grille, sans câbles

Une **grille** est un ensemble de blocs membres qui **se touchent par une face**. Ces blocs portent le tag `spacecraft:grid_member` :

- tous les blocs du mod ;
- de nombreux blocs vanilla de construction : verre et vitres (y compris teintés), blocs de fer et de cuivre, cuivre taillé et ses dalles et escaliers, grille en cuivre, barreaux, chaîne et trappe en fer, briques, briques de pierre, pierre lisse, ardoise des abîmes polie, briques et carreaux d'ardoise des abîmes, quartz, planches, **toutes les dalles et tous les escaliers**, laine, tapis, trappes, béton, terre cuite émaillée, lanternes, lanterne aquatique, lampe à redstone, ampoule en cuivre, tonneau, établi, four, haut fourneau et fumoir.

Le terrain naturel (terre, pierre, minerais) n'en fait jamais partie, pas plus que les coffres, les portes ou les lits.

Chaque grille a un seul réseau électrique. Tout producteur, consommateur ou batterie de la grille y participe, même s'il est relié par un mur d'armure ou par un plancher. À chaque tick :

1. l'énergie vient d'abord du **solaire**, puis des sources **à carburant** (réacteurs, moteurs à hydrogène), puis des **batteries** ;
2. les consommateurs sont servis par **priorité** : Survie, Défense, Propulsion, Utilitaires, Usines, Recharge. Si l'énergie manque, une classe n'est servie qu'une fois les précédentes entièrement servies, et la classe où l'énergie manque est rationnée de façon proportionnelle. Une machine rationnée ralentit, une machine sans énergie s'arrête ;
3. le **surplus** de production (solaire, puis carburant) recharge les batteries.

Classes utilisées : Survie (kit de survie, salle médicale, bouches d'aération), Propulsion (propulseurs et gyroscopes), Utilitaires (générateur O2/H2, générateur de gravité, balises et antennes) et Usines (raffinerie et assembleur).

### Production et consommation

| Bloc | Valeur | Remarques |
|---|---|---|
| Panneau solaire | 20 kW au maximum | 4 × 2 blocs. Seule sa face vitrée compte, case par case : à moitié à l'ombre, il produit moitié moins. Sa production dépend de la hauteur du soleil (maximale à midi, nulle la nuit) et de l'exposition au ciel (pleine sous un ciel dégagé, même derrière du verre ; réduite à l'ombre). La pluie la réduit de 50 % et l'orage de 75 %, sauf dans les biomes sans précipitations. Dans l'espace, le soleil est fixe : voir [Solaire dans l'espace](#solaire-dans-lespace). **Dans le Nether, et dans toute dimension sans ciel d'un autre mod, il ne produit rien.** Sur un vaisseau, sa propre coque lui fait de l'ombre. Un clic droit affiche la production actuelle. |
| Panneau solaire avancé | 40 kW au maximum | Mêmes règles que le panneau de base, deux fois plus de puissance. |
| Batterie | 40 kWh ; 500 kW en entrée et 1 MW en sortie | Elle est vide à la pose. Sa charge est sauvegardée, et **conservée quand on casse le bloc** : l'objet récupéré la porte (affichée dans son infobulle) et la rend quand on le repose. Sa face avant affiche une jauge de 3 cellules. |
| Batterie avancée | 960 kWh ; 8 MW en entrée et 16 MW en sortie | Comme la batterie de base. |
| Kit de survie | 50 kW | priorité Survie |
| Raffinerie | 120 kW | priorité Usines |
| Assembleur | 80 kW | priorité Usines |
| Propulseur atmosphérique | 280 kW à plein régime | priorité Propulsion, consommation proportionnelle à la poussée |
| Propulseur ionique | 450 kW à plein régime | priorité Propulsion |
| Gyroscope | 20 kW à pleine sollicitation | priorité Propulsion |
| Moteur à hydrogène | 500 kW | Source à carburant : brûle 10 L d'hydrogène par tick à pleine puissance. |
| Petit réacteur | 1 MW | Source à carburant : brûle ses lingots d'uranium (83 kWh chacun) en proportion de la puissance tirée, soit un lingot toutes les 5 minutes à pleine puissance. |
| Grand réacteur | 5 MW | Comme le petit, 5 fois plus puissant : un lingot par minute à pleine puissance. |
| Générateur de gravité | 2 kW + selon le champ (19 kW par défaut, 252 kW au maximum) | priorité Utilitaires |
| Balise / antenne | 1 à 20 kW / 2 à 13,6 kW selon la portée | priorité Utilitaires |
| Générateur de bouclier | 20 kW + 0,4 kW par bloc une fois plein ; 300 kW + 1 kW par bloc en charge | voir [Bouclier](#bouclier) |
| Champ de force | 1 kW par case de voile | voir [Champ de force](#champ-de-force) |

Les machines ne consomment que pendant qu'elles travaillent. Les infobulles des batteries et des panneaux affichent leur charge, leurs puissances ou leur production maximale.

### Ordres de grandeur

Les kWh sont comptés en temps réel (20 ticks = 1 s). Une journée Minecraft dure 20 minutes, dont environ 11 minutes de soleil ; sur la journée entière, un panneau produit en moyenne 38 % de sa puissance maximale, soit 2,5 kWh par jour pour un panneau de base. Comme dans Space Engineers, le solaire est lent et suffit à une base modeste, tandis que les vaisseaux vivent sur leurs batteries, qui délivrent beaucoup de puissance mais se vident en quelques minutes. Par temps clair :

| Installation | Ce qu'il faut |
|---|---|
| Kit de survie en continu, jour et nuit | 8 panneaux et 1 batterie (dès la première nuit si vous l'installez le matin ; 7 suffisent les jours suivants). Avec 6 panneaux, ou sans batterie, il s'arrête la nuit. |
| Raffinerie et assembleur en continu | 27 panneaux et 1 batterie, ou 14 panneaux avancés et 1 batterie. |
| Recharger une batterie vide | 16 panneaux la remplissent en une journée, avant le coucher du soleil. |
| Petit vaisseau (≈ 100 blocs, 60 t), propulseurs atmosphériques commandés à 30–40 % en moyenne | 4 propulseurs et 1 batterie : 5 à 7 minutes de vol. 6 propulseurs et 2 batteries : 7 à 9 minutes. En vol stationnaire seul, une batterie tient 13 minutes. |
| Base industrielle (kit, 2 raffineries, 2 assembleurs, générateur O2/H2, salle médicale, générateur de gravité ≈ 640 kW) | 1 petit réacteur ; un lingot d'uranium dure un peu moins de 8 minutes réelles. |
| Vaisseau de 250 t en vol stationnaire (0,75 MW) | 1 petit réacteur ; un peu moins de 7 minutes par lingot. À plein régime (1,14 MW), ajoutez une batterie. |
| Plus gros vaisseau (4 096 blocs ≈ 3,4 kt) en vol stationnaire au sol (≈ 10 MW) | 3 grands réacteurs ; un lingot toutes les 30 secondes en tout (presque rien dans l'espace hors accélération). |
| Kit de survie dans l'espace | 4 panneaux posés à plat, sans batterie (pas de nuit). |

Le détail des calculs se trouve dans `docs/ARCHITECTURE.md`, §7. Sous la pluie, la production est divisée par deux : prévoyez des panneaux ou des batteries en plus.

### Consulter une grille

- **`/spacecraft grid info`** (ouverte à tous) affiche le bilan de la grille du bloc visé, dans le monde ou sur un vaisseau ; sinon celle du bloc sous vos pieds ; sinon celle du vaisseau qui vous porte (assis à un poste, debout à bord, ou sur un bloc de vaisseau). Le bilan donne le numéro et la taille de la grille (et le numéro du vaisseau), le nombre de blocs fonctionnels et de réseaux de convoyeurs, la production (et la production disponible), la consommation (et la demande), le stock des batteries et leur flux de charge ou de décharge, la satisfaction de chaque priorité. Avec une position (`/spacecraft grid info <x> <y> <z>`), la commande est réservée aux opérateurs ; elle lit la grille du monde à cette position, sinon celle du vaisseau dont un bloc l'occupe.
- L'**interface de la batterie** a deux onglets. « Batterie » affiche la charge, le flux, le temps avant d'être pleine ou vide, et les limites. « Grille » affiche la production, la consommation et le stock de la grille. Cet onglet fonctionne aussi à bord d'un vaisseau.

Une grille de plus de 32 768 blocs est tronquée, et la commande le signale.

---

## Construire et piloter un vaisseau

Un vaisseau est une structure de blocs du monde **convertie en entité**. Elle se déplace en bloc, garde le contenu de ses blocs, et les blocs du mod continuent d'y fonctionner : énergie, machines et conteneurs.

### Ce qui fait partie d'un vaisseau

L'assemblage part du bloc visé et embarque **tous les blocs de grille reliés par une face** (le même tag `spacecraft:grid_member` que pour l'énergie), dans la limite de **4 096 blocs** (réglages du serveur `ships.max_assembly_blocks` et `ships.max_blocks`, voir [Réglages du serveur](#réglages-du-serveur-spacecraft-config)).

- **Les autres blocs restent dans le monde** : coffres, portes, lits, panneaux, terre, pierre, etc. Pour stocker des objets à bord, utilisez des conteneurs cargo (ou des tonneaux, dont le contenu est conservé mais qu'on ne peut pas ouvrir à bord).
- **Établi, four, haut fourneau et fumoir de Minecraft** : ils partent avec le vaisseau, et se posent aussi directement à bord, tournés vers vous. Clic droit pour les ouvrir, en vol comme à l'arrêt.
  - Les fours cuisent comme au sol : mêmes recettes, combustibles, durées et expérience. La cuisson continue quand le vaisseau vole ou reste garé, tant que sa zone est chargée. Ils ne se raccordent ni aux convoyeurs, ni à l'électricité, ni aux entonnoirs.
  - En multijoueur, seuls le propriétaire du vaisseau, son équipe et les opérateurs ouvrent ses fours, comme ses cargos. L'établi est ouvert à tous.
  - Au désassemblage, un four redevient un four ordinaire, avec son contenu et sa cuisson en cours. S'il touche encore la structure quand vous la réassemblez, il repart avec elle, toujours plein ; un four posé contre votre base en fait partie, comme des planches ou un tonneau.
  - Une machine isolée avec un four ou un établi collé contre elle fait deux blocs : elle compte alors comme une base dans la [limite de vaisseaux et de bases](#administrateurs--limite-de-vaisseaux-par-joueur), comme avec une planche.
- **Séparez le vaisseau de votre base et du sol construit** par au moins un bloc qui n'est pas membre de grille (air, terre, pierre). Un plancher en planches ou en demi-dalles, ou une plateforme en briques de pierre, qui touche le vaisseau serait embarqué avec lui, de même que toute la base si elle est reliée.
- Le contenu des blocs voyage avec le vaisseau et revient au désassemblage : inventaires, charge des batteries, files d'attente.
- Un bloc immergé est embarqué sans son eau, qui reste sur place.
- L'assemblage est refusé si :
  - la structure dépasse 4 096 blocs (ou ce que règle le serveur) ;
  - une partie de la zone n'est pas active (chunk trop loin des joueurs) ;
  - un bloc du lot est indéplaçable (incassable, ou porteur du tag `c:relocation_not_supported`) ;
  - le joueur n'a pas le droit de construire à cet endroit (mode aventure, protection du spawn) ;
  - en multijoueur, un bloc à contenu collé à la structure (four, tonneau, cargo) appartient à un joueur hors de votre équipe.

### Les blocs de vaisseau

| Bloc | Rôle | Masse |
|---|---|---|
| Poste de pilotage | Siège du pilote. Sans poste, le vaisseau n'a ni commandes ni amortisseurs. | 1,2 t |
| Siège passager | Siège ouvert d'une case, en cuir bleu, qui transporte un joueur. Il ne pilote jamais. Tous les joueurs peuvent s'y asseoir. | 300 kg |
| Cabine passager | Le même usage dans une cabine fermée, celle du poste, à bande bleue. À bord d'un vaisseau, elle donne à l'équipage l'oxygène et recharge sa combinaison. | 1 t |
| Commande à distance | Poste sans siège : on pilote le vaisseau de loin, à portée d'une de ses antennes, et elle porte son pilote automatique (voir [Commande à distance et caméra](#commande-à-distance-et-caméra)). | 0,14 t |
| Propulseur atmosphérique | Poussée de 920 kN × densité de l'air. | 2 t |
| Propulseur ionique | Poussée de 600 kN × (1 − 0,7 × densité de l'air). | 1,5 t |
| Gyroscope | Couple de 0,75 MN·m par gyroscope. Il fait tourner le vaisseau et freine sa rotation. | 1,5 t |
| Train d'atterrissage | Ses trois patins garent le vaisseau quand l'un d'eux touche le sol, ou le verrouillent sur le pont d'un autre vaisseau. | 2 t |
| Plaque magnétique | Patin plat : même rôle que le train. | 0,5 t |
| Connecteur | Verrouille deux vaisseaux, ou un vaisseau et une station, et partage leurs réseaux (énergie, convoyeurs, gaz). | 1,5 t |
| Bloc de fusion | Fusion définitive de deux vaisseaux : deux blocs de fusion face à face, alignés et immobiles l'un par rapport à l'autre pendant 0,5 s, réunissent les deux vaisseaux en un seul (P8). | 1,2 t |
| Batterie | Réserve d'énergie du vaisseau. | 1 t |
| Foreuse de vaisseau | Creuse un tunnel de 3 × 3 blocs devant elle, en vol comme à l'arrêt ; le butin va dans les cargos par les convoyeurs (P9). 150 kW en service. | 5 t |
| Soudeuse de vaisseau | Construit et répare les blocs devant elle avec les composants des cargos (P9). 100 kW en service. | 1,5 t |
| Meuleuse de vaisseau | Démonte les blocs d'autres grilles devant elle et range leurs composants dans les cargos (P9). 100 kW en service. | 1,5 t |
| Générateur de bouclier | Encaisse tirs, explosions et chocs à la place de la coque (voir [Bouclier](#bouclier)). | 4 t |
| Rotor, charnière, piston | Articulations (P9) : elles portent une tête, sur laquelle on construit une sous-grille qui tourne ou coulisse. | 1,8 t, 1,5 t, 2 t (tête 0,6 t) |

Les autres masses sont les suivantes : armure légère 0,5 t, armure lourde 3,3 t, fenêtre blindée 0,4 t, tube convoyeur 0,2 t, jonction 0,45 t, trieur 0,8 t, ancienne pente d'armure légère (en escalier) 0,3 t. Une forme (pente, coin…) pèse une part de son cube, environ la moitié pour une pente (0,21 t en vitre). Les autres blocs du mod sans masse propre (batterie, panneaux solaires, conteneurs, kit de survie) pèsent 1 t par case. L'infobulle de la palette (**G**) donne le poids de chaque bloc.

Un bloc vanilla pèse selon son matériau et son volume. Pour un bloc plein : laine 100 kg, verre 300 kg, bois 500 kg, pierre, briques et béton 2 t, métal 4 t, autres matériaux 1 t. Une dalle pèse la moitié, un escalier les trois quarts, un tapis 1/16 (6 kg), une vitre moins d'un huitième ; aucun bloc ne pèse moins de 5 kg. Le contenu des inventaires ne pèse rien.

À titre de repère, un propulseur atmosphérique soulève environ 94 t au niveau de la mer (920 kN ÷ 9,81 m/s²). Un propulseur ionique n'y fournit que 180 kN, soit environ 18 t.

### Exemple de premier vaisseau

Cette configuration reprend celle du test d'intégration `pilotTakesOffHoversAndLandsOnLandingGear`, qui décolle, tient en vol stationnaire et se repose :

1. Construisez un plateau de 3 × 3 blocs d'armure légère avec 3 blocs d'air dessous, pour pouvoir vous tenir debout sous lui. Appuyez-le au besoin sur un pilier de terre provisoire, puis retirez ce pilier : la terre n'est pas membre de grille.
2. Sous le plateau, posez un train d'atterrissage à chaque coin en visant la face inférieure du plateau : le patin regarde alors le sol.
3. Placez-vous sous un bord du plateau et posez un propulseur atmosphérique sous le bloc central en **regardant nettement vers le haut**. Sa tuyère pointe alors vers le bas. C'est la direction du regard, et non la face visée, qui oriente le bloc.
4. Sur le plateau, posez au centre le poste de pilotage, tourné vers l'avant voulu, avec une batterie d'un côté et un gyroscope de l'autre.
5. Fournissez de l'énergie de l'une de ces façons :
   - ajoutez un panneau solaire sur le plateau : le solaire fonctionne à bord, alimente les propulseurs de jour et recharge la batterie ;
   - ou posez contre le vaisseau des panneaux solaires, laissez la batterie se charger, puis retirez ces panneaux (à la meuleuse) avant d'assembler.
6. Assemblez avec le convertisseur de grille. Le vaisseau descend jusqu'à ce que ses patins touchent le sol, ou tient en vol stationnaire s'il a de l'énergie (amortisseurs actifs par défaut).

Ce vaisseau pèse environ 13 t, ou 14 t avec un panneau solaire. Avec un seul propulseur, tourné vers le bas, il ne peut que monter, tenir en l'air et tourner. Pour avancer, reculer, aller sur les côtés ou freiner, il faut des propulseurs dans chacune de ces directions.

### Assembler : le convertisseur de grille

Le **convertisseur de grille** (`spacecraft:grid_converter`) est l'outil d'assemblage. Il se fabrique à l'établi avec un écran, un ordinateur, deux composants de construction et une plaque d'acier (voir [Recettes d'établi](#3-recettes-détabli)), tous assemblés par le kit de survie.

- **Clic droit sur n'importe quel bloc de la structure** pour l'assembler. Le message « Vaisseau assemblé : N blocs, M kg » confirme l'opération. Sinon, un message indique la cause du refus.
- L'objet a un temps de recharge de 1 s après chaque tentative.
- Les opérateurs peuvent aussi utiliser `/spacecraft ship assemble <x> <y> <z>`. Cette commande ne vérifie pas les droits de construction.

Un vaisseau qui n'est pas soutenu tombe. Un vaisseau posé sur le terrain y repose.

**Propriétaire.** Le joueur qui assemble un vaisseau en devient le propriétaire. En multijoueur (serveur dédié, ou partie ouverte au réseau local), seuls lui, ses coéquipiers (équipe vanilla, `/team`) et les opérateurs peuvent poser et souder des blocs à bord, régler les blocs, ouvrir les cargos et les écrans, ouvrir le terminal ou désassembler ; tout le monde peut monter à bord, s'asseoir à un siège passager, et **casser** ou meuler les blocs (voir [Multijoueur : casser oui, fouiller non](#multijoueur--casser-oui-fouiller-non)). En solo, rien n'est restreint. Renommer le vaisseau (`/spacecraft ship name`) est réservé à l'équipage et aux opérateurs. Les mods de protection de zones (claims) s'appliquent aussi aux blocs d'un vaisseau, à l'endroit où il se trouve. Un vaisseau assemblé par commande n'a pas de propriétaire.

### Piloter

- **Monter à bord** : faites un clic droit sur le poste de pilotage du vaisseau assemblé. Sur un poste qui n'est pas encore sur un vaisseau, un message rappelle d'assembler d'abord. Un poste n'accueille qu'un seul joueur. Le premier joueur assis prend les commandes, et les autres postes servent de sièges passagers (le HUD affiche « passager »).
- **Emmener des passagers** : posez des **sièges passagers** (ouverts) ou des **cabines passager** (fermées). Clic droit pour s'asseoir, Maj pour descendre. Un passager ne prend jamais les commandes, même s'il est monté le premier ou si le pilote descend. Il voit le tableau de bord du vaisseau et regarde librement autour de lui, mais n'a ni barre d'outils ni armes. Tout joueur peut s'y asseoir, même hors de votre équipage ; seul l'équipage voit l'énergie, les réservoirs et les armes du vaisseau. La cabine donne en plus l'oxygène du vaisseau à l'équipage et recharge sa combinaison, comme le poste ; le siège ouvert ne le fait pas. Un vaisseau qui n'a que des places de passager ne se pilote pas. Les deux servent aussi dans une base posée au sol.
- **Repère de pilotage** : il suit le poste de pilotage. Le poste regarde dans la direction horizontale où vous regardiez en le posant, et « avant » est la direction de sa verrière.
- **Souris** : pendant le pilotage, elle ne tourne plus la tête. Elle commande le tangage et le lacet, à une vitesse proportionnelle à son mouvement, comme dans Space Engineers. La rotation commandée atteint au plus 1 rad/s (environ 57°/s) par axe. La caméra suit le roulis du vaisseau.
- **Descendre** : appuyez sur Maj (s'accroupir, comme pour descendre d'une monture). Vous êtes placé debout à bord, devant le poste, sinon sur un côté, derrière, ou sur le toit du vaisseau, en vol comme à l'arrêt. Un pilote qui se déconnecte est descendu de son siège.
- **Réponse immédiate, même en multijoueur** (P8) : votre client calcule lui-même le vol du vaisseau que vous pilotez, avec les mêmes règles que le serveur, et corrige en douceur s'il s'en écarte. Le vaisseau répond donc dès l'appui d'une touche au lieu d'attendre l'aller-retour vers le serveur ; les autres joueurs le voient voler normalement. Cette prédiction est suspendue, avec une transition douce, quand le vaisseau est amarré (connecteur, train ou plaque sur un autre vaisseau), au contact d'un autre vaisseau, garé, ou quand la connexion prend trop de retard ; elle reprend d'elle-même ensuite (par exemple quelques ticks après un déverrouillage). Un vaisseau qui perd ou gagne des blocs en vol (scission, fusion, construction) ne saute pas.

#### Touches

Toutes les touches se reconfigurent dans Options > Commandes > Touches, catégorie « SpaceCraft » (descendre, roulis, amortisseurs, casque, jetpack, inventaire, interfaces du mod) ; les déplacements reprennent les touches vanilla. Minecraft définit les touches par leur position sur un clavier QWERTY : sur un clavier AZERTY, la même touche physique porte une autre lettre.

| Action | Touche par défaut (QWERTY) | Clavier AZERTY |
|---|---|---|
| Avancer / reculer | W / S (Avancer / Reculer de Minecraft) | Z / S |
| Translation gauche / droite | A / D (Aller à gauche / Aller à droite de Minecraft) | Q / D |
| Monter | Espace (Sauter) | Espace |
| Descendre (vaisseau et jetpack) | C | C |
| Roulis à gauche / à droite : au poste, et en jetpack en apesanteur ([orientation libre](#orientation-libre-en-apesanteur)) | Q / E | A / E |
| Tangage et lacet | Souris | Souris |
| Amortisseurs inertiels (bascule) : ceux du vaisseau au poste, sinon ceux de la combinaison | Z | W |
| Casque (bascule) | J | J |
| Jetpack (bascule) | X | X |
| Marqueurs GPS (afficher ou masquer) | N | N |
| Interfaces du mod (masquer ou afficher tout le HUD du mod, voir [HUD](#hud)) | F7 | F7 |
| Terminal de grille (P9) : bloc visé, vaisseau du poste ou drone commandé à distance ; sans bloc visé, écran des [commandes à distance](#commande-à-distance-et-caméra) | K | K |
| Barre d'outils du poste (P9), assis ou aux commandes d'un drone, si l'une des six barres est réglée | 1 à 9 | & é " ' ( - è _ ç |
| Changer de [barre d'outils](#la-barre-doutils-du-poste-touches-1-à-9-p9), assis ou aux commandes d'un drone (sur Mac, Cmd marche aussi) | Ctrl + 1 à 6 | Ctrl + & é " ' ( - |
| Caméras : suivante / précédente (assis, aux commandes d'un drone, ou dans une vue de caméra) | ] / [ | $ / ^ |
| Caméras : verrouiller la cible (dans une vue de caméra) | R | R |
| Zoom d'une vue de caméra | Molette | Molette |
| Inventaire (ouvre et ferme ; utile quand E sert au roulis) | I | I |
| Outil de construction tenu : tourner le bloc à gauche / à droite | Suppr / Page ↓ | Suppr / Page ↓ |
| Outil de construction tenu : basculer le bloc vers le haut / vers le bas | Début / Fin | Début / Fin |
| Outil de construction tenu : pencher le bloc à gauche / à droite | Inser / Page ↑ | Inser / Page ↑ |
| Outil de construction tenu : orientation automatique | Retour arrière | Retour arrière |
| Projection, soudeuse à main tenue : couche du dessus / du dessous ([couche par couche](#plans-et-projecteur-p9)) | Page ↑ / Page ↓ | Page ↑ / Page ↓ |
| Projection, soudeuse à main tenue : tout, une couche, jusqu'à une couche | Début | Début |
| Écran des points GPS / Écran du groupe (onglets de l'inventaire) | non assignées | non assignées |
| Quitter le poste ; rendre la main d'un drone ; fermer une vue de caméra | Maj gauche (S'accroupir) | Maj gauche |

Pendant le pilotage, et en vol libre en jetpack en apesanteur, les touches de roulis ne jettent pas l'objet en main et n'ouvrent pas l'inventaire, même si elles partagent leur touche avec ces commandes vanilla (c'est le cas par défaut) : ouvrez l'inventaire par **I**, qui marche partout (aussi au poste de pilotage) et ferme aussi les écrans d'inventaire et de conteneur, sauf si l'écran s'en sert (saisie de texte, recherche du livre de recettes). Ailleurs, A et E (Q et E en QWERTY) gardent leur sens vanilla : jeter, inventaire. X et C ne sont prises par Minecraft qu'en créatif, avec un chiffre (charger et sauvegarder une barre d'outils).

#### HUD

**Masquer les interfaces du mod : F7.** Un appui masque tout ce que le mod dessine par-dessus le jeu : panneaux de la combinaison et du vaisseau, panneau de navigation de l'espace, marqueurs GPS (balises, points personnels, Terre et Soleil), alertes de la combinaison, indications près du réticule (construction, projection, panneau de boutons) et barre d'outils du poste, remplacée alors par la barre vanilla (les chiffres 1 à 9 déclenchent toujours les emplacements du poste, et Ctrl + 1 à 6 montre deux secondes le numéro de la barre choisie). Un second appui les rend. Un message au-dessus de la barre confirme (« Interfaces du mod masquées / affichées »). Le HUD de Minecraft, les écrans (inventaire, terminal…) et ce qui est dessiné dans le monde (aperçu de l'outil de construction, hologrammes des projecteurs) ne changent pas ; F1 masque toujours tout, comme dans Minecraft. Les alertes de la combinaison disparaissent aussi (c'est votre choix), mais le **bip des alertes critiques** (asphyxie, oxygène critique, air irrespirable casque ouvert, hydrogène épuisé jetpack allumé, énergie critique) continue : écoutez-le. Le choix est gardé d'une partie à l'autre et après un redémarrage du jeu (fichier `config/spacecraft-client.properties`, clé `hudHidden`) ; tant qu'elles sont masquées, un rappel « Interfaces du mod masquées (F7 pour les afficher) » s'affiche en arrivant dans une partie. La touche marche à pied, en jetpack et au poste de pilotage, mais pas dans un écran ni pendant la saisie d'un texte (sur certains portables, il faut Fn + F7). Elle est indépendante de N : des marqueurs GPS masqués par N le restent quand les interfaces reviennent.

**Changer la taille des interfaces du mod : menu Options, bouton « SpaceCraft... ».** Deux réglages, indépendants de la « Taille de l'interface » de Minecraft (Options, puis « Graphismes... ») :

- **Taille des écrans du mod** : terminal, machines, réglages des blocs, commandes à distance… Les onglets GPS et Groupe gardent la taille de l'inventaire qu'ils prolongent ;
- **Taille du HUD du mod** : panneaux de la combinaison et du vaisseau, marqueurs GPS, alertes, indications près du réticule. La barre d'outils du poste garde la taille de la barre rapide.

Au départ, les deux sont sur « Comme Minecraft » : rien ne change. Chaque clic passe à la taille suivante, jusqu'à la plus grande que votre fenêtre permet, et le résultat se voit tout de suite. Les menus et le HUD de Minecraft ne changent jamais de taille. Un écran du mod trop grand pour la fenêtre, comme le terminal, est réduit jusqu'à y tenir. Le choix est propre à votre jeu (rien à régler sur le serveur) et il est gardé d'une partie à l'autre.

Le HUD du vaisseau s'affiche en haut à gauche de l'écran tant que vous êtes assis à un poste, sous le panneau de la combinaison (réduit, au poste, à l'énergie, à l'O2, à l'H2 et au casque). Il contient les lignes suivantes :

- **Vitesse** (m/s) et **Altitude** (Y) ;
- **Amortisseurs** (ACTIFS ou COUPÉS) ;
- **Poussée** (sollicitation du groupe de propulseurs le plus chargé, avec une jauge ; 100 % veut dire que ce groupe donne tout ce que sa limite de puissance permet) ;
- **Énergie** (stock et capacité des batteries) ;
- **Alim. propulsion** (part de la demande de propulsion réellement servie) ;
- **Hydrogène** (remplissage des réservoirs d'H2 du vaisseau, s'il en a) ;
- **Masse** (t) et **Gravité** locale (g) ;
- **Orbite** (Terre, montée depuis l'Overworld) ou **Tranche** (frontière de tranche), près d'un passage seulement : « approche », « chargement… », « obstruée », « trop grand », « hors limites » (voir [L'espace](#lespace)) ;
- **État** (« aux commandes » ou « passager »).

### Propulseurs : l'orientation compte

- La **face avant d'un propulseur est sa tuyère**. La poussée en sort et **le vaisseau est poussé dans le sens opposé**.
- Comme pour tous les blocs orientables du mod, **la tuyère est tournée vers vous au moment de la pose**. Pour un propulseur de sustentation, posez-le sous la coque en regardant vers le haut. Pour avancer, posez-le à l'arrière, tuyère vers l'arrière.
- Les propulseurs sont regroupés selon les 6 directions du vaisseau, et leur poussée s'applique au **centre de masse**. Leur position ne crée donc aucune rotation : seuls les gyroscopes font tourner le vaisseau. Ce qui se trouve devant la tuyère n'a pas d'influence.
- La poussée est multipliée par l'énergie disponible. Une batterie (1 MW en sortie) alimente trois propulseurs atmosphériques à plein régime (840 kW), ou deux propulseurs ioniques (900 kW) ; une batterie avancée (16 MW) délivre seize fois plus. Au-delà, la propulsion est rationnée, ce qu'indique la ligne « Alim. propulsion » sous 100 %. Une batterie de 40 kWh se vide en 2 min 24 s à 1 MW : pour voler longtemps, embarquez plusieurs batteries.
- **Limite de puissance** : chaque propulseur se règle de 0 à 100 % (100 % à la pose), depuis le [terminal de grille](#le-terminal-de-grille-touche-k-p9) ou son écran de configuration. À 40 %, il pousse au plus à 40 % de sa poussée et consomme 40 % de son électricité ou de son hydrogène ; sa flamme, ses dégâts, son hélice et son bruit suivent. À 0 %, il est éteint. Les autres propulseurs de la même direction gardent toute leur poussée.

### Gyroscopes

Le gyroscope n'est pas orientable : il agit sur les trois axes, et les couples de plusieurs gyroscopes s'additionnent. Sans commande de rotation, les gyroscopes **freinent la rotation** jusqu'à l'arrêt. **Sans gyroscope, le vaisseau ne peut ni tourner ni arrêter une rotation.** La vitesse de rotation est plafonnée à π rad/s.

### Amortisseurs inertiels

Les amortisseurs sont **actifs par défaut** et se basculent avec Z (W en AZERTY).

- **Actifs** : sur chaque axe sans commande, les propulseurs annulent rapidement la vitesse (constante de temps de 0,3 s) et compensent la gravité. Le vaisseau s'arrête de lui-même et tient en **vol stationnaire**. Pour cela, il faut des propulseurs dans le sens du freinage : un vaisseau qui n'a que des propulseurs de sustentation ne freine pas à l'horizontale.
- **Coupés** : le vaisseau conserve sa vitesse et tombe sous l'effet de la gravité.
- Appuyer sur « Descendre » sans propulseur tourné vers le bas relâche l'axe vertical : le vaisseau descend alors sous l'effet de la gravité.
- Les amortisseurs ne dépendent pas de la présence du pilote. Si vous quittez le poste en vol avec les amortisseurs actifs, le vaisseau continue de tenir sa position tant qu'il a de l'énergie.

Vitesse linéaire maximale : 100 m/s.

### Gravité et atmosphère

La gravité et la densité de l'air dépendent de la dimension et de l'altitude. Dans l'Overworld, la gravité vaut 9,81 m/s² jusqu'à y 320, puis décroît jusqu'à 0 à y 1 200. La densité de l'air vaut 1 jusqu'à y 200, puis décroît jusqu'à 0 à y 1 000.

| Lieu | Gravité | Densité de l'air | Atmosphérique | Ionique |
|---|---|---|---|---|
| Overworld, y ≤ 200 | 9,81 m/s² | 1 | 100 % (920 kN) | 30 % (180 kN) |
| Overworld, y = 320 | 9,81 m/s² | 0,85 | 85 % | 40,5 % |
| Overworld, y = 600 | 6,7 m/s² | 0,5 | 50 % | 65 % |
| Overworld, y = 1 000 | 2,2 m/s² | 0 | 0 % | 100 % (600 kN) |
| Overworld, y ≥ 1 200 | 0 | 0 | 0 % | 100 % |
| Nether | 9,81 m/s² | 1 | 100 % | 30 % |
| End | 9,81 m/s² | 0,3 | 30 % | 79 % |

Les propulseurs atmosphériques servent donc près du sol et les propulseurs ioniques en altitude ; les propulseurs à hydrogène poussent partout à 100 %. Les joueurs, les créatures et les objets suivent le même profil de gravité (voir [Gravité des entités](#gravité-des-entités)). Au-delà de y = 1 200, on passe dans l'espace (voir [L'espace](#lespace)). Les vaisseaux ne franchissent pas les portails. Pour voler dans le Nether, assemblez le vaisseau sur place.

### Se poser : le train d'atterrissage

- Les **trois patins sont à l'avant** du train d'atterrissage. Ils regardent à l'opposé de la face contre laquelle on pose le bloc : posé sous une coque, il regarde le sol. Un seul patin au contact suffit.
- Quand un patin touche le terrain, les amortisseurs cessent de compenser la gravité et le vaisseau s'appuie sur son train. Si le vaisseau reste ensuite presque immobile pendant 0,25 s (moins de 0,1 m/s et de 0,05 rad/s), il se **gare** : sa position est figée et il n'est plus simulé.
- Pour décoller, donnez n'importe quelle commande de vol, par exemple Espace. Un pilote assis qui ne touche à rien ne libère pas le vaisseau.
- Sans train d'atterrissage, un vaisseau se pose quand même sur sa coque et s'immobilise grâce aux collisions avec le terrain.
- **Sur un autre vaisseau** (P8) : un train ou une plaque magnétique dont le patin touche le pont d'un autre vaisseau, presque immobile par rapport à lui pendant 0,25 s, se **verrouille** : le petit vaisseau est emporté par le grand. Son pilote le libère en donnant une commande (ou avec P) ; une commande du pilote du porteur ne le libère pas. Libéré, le train ne se reverrouille pas tant que son patin touche encore ce vaisseau (HUD « train au contact » ; P le verrouille de nouveau) : il faut quitter le contact, puis revenir (ou que l'un des deux vaisseaux s'éloigne). En multijoueur, protection active, le verrouillage automatique ne se fait qu'entre vaisseaux du même équipage.
- **Verrou posé avec P** : un train ou une plaque verrouillé à la main (touche P) ne saute pas à la commande, seulement au prochain P (ou si le patin est cassé ou meulé). On peut donc voler en emportant ce qu'on tient : c'est le remorquage (voir ci-dessous). Dans une station, où la commande ne fait rien, le HUD rappelle « P pour le libérer ».

### Remorquer : saisir un vaisseau (P8)

- **Saisir** : posez une plaque magnétique ou un train d'atterrissage de votre vaisseau contre un autre vaisseau, presque immobile, et appuyez sur **P** (vous, aux commandes : une minuterie, un bouton ou un programme ne saisit jamais, il ne verrouille que ce qu'il pouvait déjà verrouiller). Si ce vaisseau est à un autre équipage, il est **saisi** : votre vaisseau l'emporte, avec les têtes de ses rotors, charnières et pistons, et vous gardez les commandes du groupe, même s'il appartient à un joueur qui n'est pas de votre groupe. Ses occupants, et ceux de ses têtes, lisent « Votre vaisseau a été saisi par un vaisseau de … ». Le vaisseau saisi garde son propriétaire, compte toujours dans sa limite de vaisseaux et ne partage rien (énergie, convoyeurs, gaz) : ses cargos restent protégés.
- **Conditions** : il faut pouvoir modifier son propre vaisseau, qui ne doit pas être lui-même saisi (pas de contre-saisie : « votre vaisseau est lui-même saisi ») ; la règle de jeu `spacecraft:break_others_property` doit permettre de casser les biens d'autrui, pour le vaisseau visé comme pour chacune de ses têtes (sinon « Vous ne pouvez pas verrouiller… ») ; le vaisseau visé ne doit être ni la tête d'un rotor, d'une charnière ou d'un piston, d'un autre vaisseau ou posé dans le monde (son parent viendrait avec : « monté sur un rotor, une charnière ou un piston » ; saisissez plutôt le parent), ni ancré, ni une station, ni déjà amarré (connecteur, train, ou patin d'un autre remorqueur : seules ses articulations sont tolérées) ; sans PvP (règle de jeu `pvp` fausse, ou dégâts aux joueurs coupés), aucun joueur hors de votre équipage ne doit être à bord, assis ou debout dessus (« un joueur hors de votre équipage est à bord ») : une épave vide se saisit toujours, et si un tel joueur monte à bord après la saisie, la prise est relâchée aussitôt (« Arraché » aux deux équipages, sans délai pour la reprendre une fois qu'il est parti) ; et les protections du monde doivent vous laisser l'emporter d'où il est : pas en mode aventure, ni dans la protection du point d'apparition, ni dans une zone qu'un mod de protection (claims) vous interdit d'utiliser ou de casser, au bloc touché, au centre du vaisseau et de chacune de ses têtes, et sur chaque colonne de chunk qu'ils survolent (à la hauteur de leur centre ; à 16 blocs près, une colonne voisine d'un vaisseau tourné en biais peut être vérifiée aussi). Ces protections ne sont vérifiées qu'au moment de saisir.
- **Libérer** : seul qui peut modifier le remorqueur libère la prise, avec P. Le pilote du vaisseau saisi, ou d'une de ses têtes, reste privé de commandes (ni poussée, ni arme), même si le remorqueur est posé sur sa station ; sa touche P lui répond « seul le remorqueur peut vous libérer », et l'action « Verrouiller/déverrouiller » d'un automate du vaisseau saisi ne libère rien non plus.
- **S'arracher** : le pilote du vaisseau saisi peut forcer la prise en poussant ses propulseurs. Chaque patin tient **3 000 kN** par défaut (réglage `docking.grab_break_force_kn`, 0 : incassable), et tous les patins posés sur le vaisseau saisi ou ses têtes, ceux de la coque du remorqueur comme ceux des têtes de ses rotors, charnières et pistons, tiennent ensemble (leurs tenues s'additionnent) et cèdent ensemble : détacher puis rattacher une tête du remorqueur ne remet pas l'arrachement à zéro ; il faut par exemple, pour une seule plaque, 4 propulseurs atmosphériques au sol (920 kN chacun), 3 à hydrogène, 6 ioniques dans l'espace (600 kN chacun) ou un seul grand propulseur. Seule compte la poussée qui l'éloigne du remorqueur ou qui glisse le long du patin ; pousser contre le remorqueur ne compte pas, ni le poids ni les accélérations du remorqueur (on remorque à 20 m/s sans rien lâcher). Au-delà de la tenue pendant 1 s d'affilée, la prise cède : étincelles, bruit de chaîne qui casse, « Arraché » aux deux équipages. Pendant la lutte, le pilote saisi lit l'avancement (ou « poussée insuffisante : x % de la prise ») et l'équipage du remorqueur est alerté. Aucun patin du remorqueur, de sa coque ou de ses têtes (même ceux qui ne tenaient pas), ne peut ressaisir ce vaisseau ni ses têtes pendant 5 s (un autre remorqueur peut le saisir aussitôt). Sans pilote, ou sans propulseur fonctionnel, rien ne cède ; avec une tenue réglée à 0, rien ne cède jamais et le pilote saisi ne lit ni « poussez fort » ni pourcentage. Le pilote assis sur une tête du vaisseau saisi peut s'arracher lui aussi : chaque pilote saisi pousse avec les propulseurs de son propre vaisseau, et leurs poussées s'additionnent. Écarts à Space Engineers : pendant la lutte, les propulseurs ne consomment rien et ne crachent pas de flammes, et ceux d'un vaisseau de la construction saisie sans pilote ne comptent pas.
- **Ce qui libère aussi** : désassembler le vaisseau saisi à l'arrêt, ou fusionner avec un autre vaisseau le vaisseau saisi ou l'une de ses têtes (qu'il absorbe l'autre ou soit absorbé), même si le vaisseau saisi est public ; côté remorqueur, un remorqueur absorbé par un autre vaisseau (rentré et fusionné dans son vaisseau-mère, par exemple) lâche aussi sa prise ; un remorqueur qui absorbe un vaisseau la garde. Meuler son propre bloc touché ne libère rien. Tant qu'il est saisi, le vaisseau ne s'amarre à rien hors de sa construction, même à un vaisseau de son équipage : ni tout seul en route (verrouillage automatique de ses connecteurs et de ses trains coupé), ni à la main par connecteur ou par patin, que ce soit avec P, d'un clic ou par un automate (« l'un de ces vaisseaux est saisi par un autre vaisseau ») ; et ses rotors, charnières et pistons sans tête ne rattachent aucune tête libre.
- Le HUD peut afficher « train au contact » contre un vaisseau qu'on ne peut pas saisir : P libère alors ce qui est verrouillé, ou annonce le refus. Votre propre vaisseau, une station publique ou un vaisseau public se verrouillent à la main avec P, comme avant, sans ces conditions.
- **Administrateurs** : la saisie permet d'emporter un vaisseau garé, comme le meulage permet de le démonter ; elle est encadrée par la même règle de jeu, les claims (utilisation et casse), la protection du point d'apparition et le mode aventure. Sur un serveur sans PvP (règle de jeu `pvp` fausse, ou règle des armes `damage_players` coupée : `/spacecraft weapons rule damage_players false`), un vaisseau occupé par un joueur d'un autre équipage ne se saisit pas, et une prise est relâchée dès qu'un tel joueur monte à bord : personne n'est emporté contre son gré là où on ne peut pas se battre ; avec le PvP, il se saisit, et l'équipage saisi peut s'arracher. Avec un remorqueur public, le pilote saisi peut piloter le groupe et libérer la prise : c'est la règle du vaisseau public. Sur un serveur où les armes sont coupées, un vaisseau saisi puis lâché en vol répond ensuite de ses chocs avec son remorqueur, comme après un éperonnage : le lancer contre une base, ou contre un mur, vaut un choc du remorqueur. Armes actives, il s'écrase à son propre compte.

### Amarrer : le connecteur (P8)

- Le **port est la face avant** du connecteur ; ses autres faces se relient aux convoyeurs. Deux connecteurs de grilles différentes, ports face à face (moins de 0,5 bloc entre les centres, 15° près) et presque immobiles l'un par rapport à l'autre, passent à **prêt** : voyant ambre, ligne « Amarrage : connecteur prêt » du HUD. Jamais deux connecteurs de la même construction articulée : grilles reliées de proche en proche par un rotor, une charnière ou un piston, le monde compris quand la base est posée dans le monde. Un connecteur posé sur la tête d'un piston ne passe donc pas à prêt face au vaisseau qui porte le piston ; face à un autre vaisseau, même amarré au vôtre par connecteur, il le peut. Le monde compte comme une seule construction : deux têtes d'articulations posées dans le monde, même de deux stations voisines, n'ont pas de connecteurs prêts entre elles.
- **Verrouiller** : touche **P** au poste de pilotage (elle ne fait rien d'autre pendant le pilotage, même si les interactions sociales vanilla utilisent aussi P), ou clic droit sur le connecteur. La touche P et la ligne « Amarrage » du HUD valent pour toute la **construction articulée** du vaisseau piloté : ses connecteurs et trains, et ceux des têtes de ses rotors, charnières et pistons, de proche en proche (pas ceux d'un vaisseau simplement amarré au vôtre, ni ceux des autres têtes posées dans le monde). Le vaisseau le plus léger est recalé (ports exactement face à face, alignés au quart de tour près), puis les deux vaisseaux forment un **groupe rigide** : ils volent comme un seul vaisseau, avec la masse et l'inertie des deux. Une station du monde n'est jamais déplacée ; un vaisseau verrouillé à une station (ou à un vaisseau ancré) est figé. Plusieurs paires prêtes dans la construction (par exemple le connecteur de la coque et celui d'une tête de piston, sur la même station) : un seul appui les verrouille toutes. La première recale le vaisseau ; une paire dont un groupe a déjà été verrouillé dans le même appui ne recale plus ce groupe (l'autre côté, s'il est libre, est recalé ; sinon elle se verrouille telle quelle), et une paire que ce recalage a sortie des seuils (0,5 bloc, 15°) n'est pas verrouillée : un nouvel appui la prend si elle redevient prête. Deux connecteurs de vaisseaux déjà réunis dans un même groupe (amarrés par ailleurs) se verrouillent tels quels, sans recalage. S'il y a quelque chose de prêt, le HUD affiche « prêt » plutôt que « verrouillé » : c'est ce que P fera. Dans la barre d'outils du poste, pilote aux commandes, l'action « Verrouiller/déverrouiller » (`lock_toggle`) fait comme P, sur toute la construction. Celle d'un bouton, d'une minuterie, d'un programme ou de la barre d'un siège qui ne pilote pas ne vaut que pour la grille de son bloc, pas pour les têtes de ses articulations : un automatisme vise le connecteur d'une tête par ses propres actions (« Verrouiller », « Déverrouiller »).
- Clic droit **accroupi** : écran de réglage du connecteur (voir « Régler un bloc » plus bas) : **verrouillage automatique** et **mode de transfert**.
- Verrouillés, les vaisseaux **partagent** leur énergie (une batterie de l'un alimente les machines de l'autre), leurs convoyeurs (une raffinerie tire le minerai des conteneurs de l'autre) et leurs gaz (une bouche d'aération puise l'oxygène des réservoirs de l'autre). Le verrouillage par un train ne partage rien.
- **Commandes** : un seul vaisseau du groupe commande, celui dont le pilote a donné une commande en dernier ; ses propulseurs et gyroscopes poussent tout le groupe, ceux des autres vaisseaux restent au repos (écart à SE). Le HUD d'un pilote qui ne commande pas affiche « autre vaisseau ».
- **Déverrouiller** : P (tout ce que le vaisseau et sa construction articulée ont de verrouillé ; les articulations elles-mêmes restent), clic droit sur le connecteur, ou connecteur meulé sous son seuil critique. Chaque vaisseau repart avec la vitesse de son point. Depuis le poste d'une station, P libère donc aussi les vaisseaux amarrés aux têtes de ses rotors, charnières et pistons, comme ceux amarrés à sa coque.
- **Véhicule à roues** : tant que la touche « Frein à main (véhicule) » n'est pas assignée, P sert aux deux. S'il y a quelque chose à verrouiller ou à déverrouiller (connecteur, train, plaque magnétique, têtes d'articulation comprises), P le fait et **laisse le frein à main desserré** : on attelle une remorque avec P et on roule, on quitte un quai avec P et on roule. Sinon, P serre ou desserre le frein à main. Pour serrer le frein à main à portée d'un connecteur prêt ou verrouillé, assignez cette touche, ou mettez l'action « Frein à main marche/arrêt » dans la barre d'outils.
- **Véhicule qui ne roule plus** : lisez le HUD du poste. « Frein à main : SERRÉ » en rouge : P. « Roues hors service » en rouge : des chocs ont abîmé ces roues (ressoudez-les ; un choc de plus de 5 m/s contre une marche ou un mur suffit à les entamer) ou elles sont arrêtées ; deux roues perdues du même côté immobilisent un véhicule à quatre roues. « Roues au sol : 0 / 4 » : le châssis repose sur quelque chose. Les roues ne portent que sur les blocs du monde, pas encore sur un autre vaisseau (pont, rampe, plateforme convertie en vaisseau).
- Les liens sont sauvegardés avec les vaisseaux et rétablis au chargement ; un groupe passe en orbite (et en revient) d'un seul bloc.
- Protection des vaisseaux active : il faut avoir le droit de modifier les deux vaisseaux pour verrouiller (sauf la saisie d'un vaisseau par un train ou une plaque, voir [Remorquer](#remorquer--saisir-un-vaisseau-p8)) ; on peut toujours libérer le sien, sauf un vaisseau saisi : seul le remorqueur le libère. La touche P vérifie ces droits paire par paire, têtes comprises : une tête d'un autre joueur, ou un vaisseau d'un autre joueur en face d'une de vos têtes, n'est pas verrouillé par votre touche ; une tête et son partenaire tous deux à un autre joueur ne sont pas libérés depuis votre poste.
- **Vider et recevoir** (réglage « Transfert » de l'écran, clic accroupi) : un connecteur en mode **Vider** verrouillé à un connecteur en mode **Recevoir** envoie le contenu des **conteneurs cargo** de sa grille dans les conteneurs cargo de la grille d'en face, 64 objets par tick (1 280 par seconde). Seuls les cargos sont vidés et remplis (ni les machines, ni le réacteur, ni le kit de survie), et rien ne repart dans l'autre sens. Quand les cargos de réception sont pleins, le reste attend à bord (rien ne tombe au sol) et repart dès qu'il y a de la place (nouvel essai chaque seconde). Il n'y a **aucun filtre** : tout ce que contiennent les cargos du côté Vider part. En mode **Normal** (par défaut), le connecteur ne fait que partager les réseaux ; deux connecteurs en Vider, ou un Vider contre un Normal, ne transfèrent rien. Le gaz n'est pas concerné (il est déjà partagé).
- **Partage entre joueurs** : en multijoueur, deux connecteurs verrouillés ne partagent objets et gaz que si les deux grilles sont au même joueur ou à la même équipe (`/team`) ; un inconnu peut s'amarrer à votre station, rien ne passe (l'énergie, si).
- **Droits** : le transfert ne prend rien à une grille dont le connecteur n'est pas en mode Vider et ne remplit pas une grille dont le connecteur n'est pas en mode Recevoir. En multijoueur (protection des vaisseaux active), il faut en plus que le propriétaire de chaque côté ait le droit de commander le connecteur d'en face (même joueur ou même équipe `/team` ; un vaisseau ou un connecteur sans propriétaire n'a aucun droit sur ceux d'un joueur) : un inconnu qui verrouille son connecteur Recevoir contre votre vaisseau garé en Vider (le verrouillage automatique ne vérifie pas l'équipage) ne reçoit rien, et l'écran affiche « Refusé : autre propriétaire ». De même, seuls les cargos que chaque propriétaire peut commander sont vidés ou remplis (une base du monde peut toucher les blocs d'un voisin). Le réglage du mode suit les règles de l'écran de réglage : à bord, l'équipage du vaisseau ; dans le monde, les mods de protection (claims), pas le joueur qui a posé le connecteur. Le mode est sauvegardé avec le bloc.
- L'écran de réglage et le terminal (K) donnent l'état du transfert : « Transfert en cours », « Connecté : rien à transférer », et en rouge « Cargos de réception pleins » (plus rien n'est passé depuis 2 s), « Aucun cargo relié » (à ce connecteur, ou « … au connecteur d'en face »), « Refusé : autre propriétaire », « Transfert désactivé sur ce serveur », ou « En attente d'un connecteur en mode Recevoir » (« … en mode Vider » pour un connecteur qui reçoit) quand rien n'est verrouillé en face ou que le connecteur d'en face n'est pas dans le bon mode.
- **Exemple : un vaisseau minier qui se vide à la base.** Réglez une fois pour toutes le connecteur du vaisseau sur **Vider** et celui de la base (relié par des convoyeurs aux cargos de la base) sur **Recevoir**. À chaque retour, posez le vaisseau port contre port et verrouillez (P, ou verrouillage automatique) : le minerai de ses cargos part dans ceux de la base pendant que vous descendez ; déverrouillez et repartez à vide. Pour charger un vaisseau depuis la base (composants, munitions), inversez les rôles : base en Vider, vaisseau en Recevoir — mais sans filtre, une base en Vider envoie **tout** son stock relié à ce connecteur, jusqu'à remplir le vaisseau. Évitez deux paires en sens opposés entre les deux mêmes réseaux (un connecteur Vider et un connecteur Recevoir de chaque côté) : les objets feraient l'aller-retour sans fin.
- **Éjecter** (même réglage « Transfert ») : le connecteur devient le **dernier recours** de son réseau de convoyeurs. Il ne tire jamais rien lui-même. Quand sa construction pousse quelque chose dans ce réseau et que les cargos sont pleins, il **détruit** le trop-plein : **rien n'est récupérable**. Les cargos passent toujours d'abord, et rien n'est éjecté tant qu'un cargo du réseau auquel vous avez droit a de la place, même s'il est abîmé ou pas chargé. Le menu K et l'écran de réglage le rappellent en toutes lettres, et le survol du réglage le dit avant même de le choisir.
  - Ce qui peut être éjecté : tout ce que sa construction (sa grille et ses pièces articulées par piston, rotor ou charnière) pousse dans le réseau. Ce sont les sorties des machines, les entrées que l'assembleur rend, le butin des foreuses, les composants et contenus récupérés par les meuleuses (démontage compris), le remboursement d'une tête d'articulation et ce qu'un trieur pousse vers son avant. En multijoueur, seulement par un connecteur du même propriétaire ou de son équipe : la foreuse d'un autre joueur n'éjecte rien par votre connecteur, elle attend. Un connecteur sans propriétaire n'éjecte rien de ce qui est à un joueur.
  - **Un vaisseau amarré garde ses affaires.** Les cargos restent partagés, mais le connecteur Éjecter d'une station ne détruit jamais ce qu'un vaisseau amarré contient ou pousse, même par un trieur, et celui du vaisseau ne touche pas à la station.
  - Il éjecte 1 280 objets par seconde (une pile de 64 par tick), quel que soit ce qui traîne devant le port. Un grand conteneur plein (729 piles) se vide en moins de 40 s par un trieur et un connecteur Éjecter ; deux connecteurs au bout du même réseau vont deux fois plus vite. Le serveur règle ce débit (`connectors.eject_items_per_second`, voir [Réglages du serveur](#réglages-du-serveur-spacecraft-config)) ; à 0, le mode Éjecter est désactivé.
  - **Ce qu'on voit n'est qu'une image** : quelques objets, avec leur vrai modèle, sortent du port, tournent, puis rétrécissent et disparaissent en une à deux secondes. Ils tombent près d'une planète et dérivent dans l'espace, avec la vitesse du vaisseau. Il n'y a rien à ramasser, et le serveur ne crée aucun objet au sol : cela l'allège. Leur nombre est borné et suit l'option « Particules » de Minecraft (moins en « Réduites », aucun en « Minimales »).
  - Il s'arrête, sans rien perdre (le reste attend à bord), dans ces cas :
    - **Port obstrué** : un bloc devant le port, du vaisseau comme du monde, la coque d'un autre vaisseau au point de sortie, ou un point de sortie dans un chunk non chargé.
    - **Connecteur verrouillé ou prêt face à un autre connecteur** : l'éjection est suspendue. Verrouillé, il ne vide ni ne reçoit rien. Pensez-y si le verrouillage automatique est actif.
    - **Hors service** (endommagé), ou **mode Éjecter désactivé** sur le serveur.
    - **Cargo ou réacteur relié abîmé ou inachevé** : il a peut-être de la place. L'état nomme le bloc à souder.
    - **Construction pas entièrement chargée** : un bout de la base, une pièce articulée ou un vaisseau amarré est trop loin. Un cargo peut s'y trouver.
    - **Mode choisi depuis moins de 3 secondes**, ou connecteur tout juste chargé : passer de « Recevoir » à « Normal » en traversant « Éjecter » ne détruit donc rien.
  - États : « Éjection en cours », « Rien à éjecter », « Éjection dans quelques secondes », et en rouge « Port obstrué », « Verrouillé : éjection suspendue », « Connecteur prêt en face : éjection suspendue », « Hors service : n'éjecte rien », « Éjection désactivée sur ce serveur », « À souder avant d'éjecter : (bloc) », « Partie non chargée : éjection en attente ».
  - **Exemple : un vaisseau minier qui se débarrasse de la pierre.** Foreuse, cargo, puis un trieur réglé sur la pierre taillée (voir [Conteneurs et convoyeurs](#6-conteneurs-et-convoyeurs)), puis un connecteur Éjecter. La foreuse remplit le cargo, le trieur en sort la pierre taillée et la pousse au connecteur, qui la détruit : les minerais restent dans le cargo. Pour jeter tout sauf quelques objets, réglez le trieur sur « Bloquer » et mettez dans sa liste ce que vous gardez. Sans trieur, un connecteur Éjecter relié directement aux cargos détruit tout le trop-plein, minerais et composants d'un bloc meulé compris.
  - **Exemple : vider un coffre.** Posez un trieur avec l'arrière contre le conteneur et un connecteur Éjecter contre son avant. Alimentez le trieur (une batterie contre lui suffit) : sans énergie, il ne trie pas. Puis mettez dans le filtre du trieur ce qui doit disparaître. Le reste ne bouge pas.
- Logique et programmes : actions « Transfert : normal », « Transfert : vider », « Transfert : recevoir », « Transfert : éjecter » (`transfer_normal`, `transfer_drain`, `transfer_receive`, `transfer_eject`) et propriété `transfer_mode` (0 normal, 1 vider, 2 recevoir, 3 éjecter). Exemple : « Transfert : vider » et « Transfert : recevoir » dans la barre d'outils du poste de pilotage, pour choisir à chaque escale.

### Objets et créatures à bord (P8)

- Un **objet posé** sur le pont d'un vaisseau (lâché, éjecté d'un bloc, tombé dessus) et une **créature terrestre** debout dessus (vache, mouton, villageois, zombie, porte-armure…) **suivent le vaisseau** : accélérations, rotations, vol à l'envers en apesanteur. Ils gardent leur place exacte à bord, à travers une sauvegarde, une reconnexion et un passage en orbite.
- Ils tombent, sautent et reculent sous les coups dans le repère du vaisseau, comme un joueur debout à bord. Un objet lâché par un joueur sur un vaisseau rapide reste à ses pieds.
- **Au bord** : une entité qui quitte le vaisseau (chute par-dessus bord, téléportation, vaisseau désassemblé) repart avec la vitesse qu'avait ce point du vaisseau.
- Ne sont **pas** embarqués : créatures volantes ou aquatiques (oiseaux, fantômes, ghasts, poissons…), boss (dragon, wither) et shulkers (tag d'entités `spacecraft:not_carriable`, modifiable par un pack de données), montures portant quelqu'un, orbes d'expérience. Au-delà de **64 objets et 16 créatures** par vaisseau, les suivants sont seulement poussés.
- **Limites** : à bord, une créature ne se déplace pas vers un but (elle se tient, regarde, s'écarte si on la pousse) ; les araignées n'escaladent pas les parois d'un vaisseau.

### Projectiles vanilla et vaisseaux

- Les **coques arrêtent les projectiles** : une flèche, un trident, une boule de neige, une potion, une boule de feu ou une fusée
  s'arrête sur le premier bloc de vaisseau qu'elle rencontre, même si le vaisseau file ou tourne. Un joueur à l'abri dans une
  cabine fermée n'est plus touché à travers la coque.
- Les **flèches et tridents se plantent** dans le bloc touché et suivent le vaisseau (translation, rotation, vaisseau coupé en
  deux, sauvegarde). On les ramasse comme dans le monde ; un trident à Loyauté revient. Si le bloc disparaît, la flèche tombe.
  Les flèches **n'abîment pas** les blocs des vaisseaux.
- Les **boules de feu de ghast** et les crânes de wither explosent sur la coque et l'abîment comme de la TNT (rien si la règle
  `mob_griefing` est fausse). La boule de feu de blaze n'allume pas de feu sur un vaisseau. La charge de vent éclate sans rien
  abîmer. Le souffle d'une fusée de feu d'artifice épargne l'équipage derrière la coque. Une potion jetée éclabousse depuis son
  point d'impact, même contre un vaisseau qui fonce sur elle.
- **Perle de l'Ender** : elle s'arrête sur la face touchée et vous arrivez devant cette face (sur un pont, vous y restez debout,
  à bord). Jamais dans un bloc, jamais à l'intérieur d'un vaisseau fermé où vous n'étiez pas. L'arrivée doit être reliée à
  l'extérieur de tous les vaisseaux par un couloir droit où un joueur tient, sans bloc de vaisseau ni du monde sur le chemin. Une
  cabine dont la seule porte donne sur la coque d'une station ou sur un mur de terre compte donc comme fermée. Dans un vaisseau
  dont vous êtes l'équipage (vous pouvez le piloter et ouvrir ses portes), l'arrivée peut aussi être reliée à votre place au
  moment du lancer, si la perle a moins de 5 secondes ; sur le vaisseau d'un autre, même debout sur son pont, votre perle est
  jugée comme lancée du dehors. Ni des barreaux, ni une porte entrouverte, ni une écoutille fermée par un piston ne laissent
  passer. Quand beaucoup de perles arrivent ensemble, certaines arrivent un instant plus tard. Sans place pour vous, la perle est perdue sans téléportation. Une soute ouverte seulement en
  biais, ou une sortie qui débouche sous terre, peut être refusée (règle prudente).
- **Tirer depuis un vaisseau** : la flèche ou l'objet lancé part avec la vitesse du vaisseau, debout sur le pont comme assis au
  poste. Il ne heurte pas le siège où vous êtes assis en sortant ; debout, un bloc posé devant vos yeux l'arrête. Entre membres d'un même équipage, les dégâts d'une flèche sont ceux d'un
  vaisseau à l'arrêt. Un vaisseau garde au plus 256 flèches plantées : au-delà, la plus ancienne tombe.
- **Limites** : le bouchon de la canne à pêche s'arrête sur la coque sans la suivre ; le fruit de chorus et les endermen peuvent
  encore téléporter dans un vaisseau ; les blocs vanilla posés sur un vaisseau (cible, cloche, TNT) ne réagissent pas aux
  projectiles ; la lance touche encore à travers une coque. Détails : `docs/PROJECTILES_DESIGN.md`.

### Pluie et neige

Un vaisseau abrite de la pluie et de la neige comme un toit du monde, à l'arrêt comme en vol, droit ou incliné :

- **dans la cabine** : pas de pluie qui tombe ni d'éclaboussures. On entend la pluie sur le toit, étouffée, comme sous un toit du monde ;
- **sous la coque** : on n'est pas mouillé, le feu ne s'éteint pas, le trident Impulsion ne part pas et un enderman n'est pas blessé. Pas d'éclaboussures au sol sous un vaisseau en vol stationnaire ;
- **le monde sous un vaisseau** : ni neige, ni glace, ni chaudron qui se remplit ; la neige qui tombe sous la coque ne réveille plus un vaisseau garé ;
- comptent comme un toit les blocs qui bloquent le passage (armure, fenêtres, machines…) et les fluides, comme pour la carte des hauteurs de Minecraft. Une torche ou une fleur n'abrite pas.

Limites (voir aussi [Limites connues](#limites-connues)) : la pluie ne fait pas d'éclaboussures sur les coques ; sous un toit mince ou incliné, la pluie peut s'arrêter jusqu'à un bloc au-dessus du toit ; un chaudron posé sur un vaisseau ne se remplit jamais ; la foudre ne frappe jamais un vaisseau ; un vaisseau au-dessus de la hauteur de construction n'abrite pas ; avec un pack de shaders (Iris), les surfaces de la cabine peuvent paraître mouillées. La neige qui tombe juste au bord d'un vaisseau garé (à un bloc de sa boîte, ou dans le creux d'un vaisseau en L ou tourné) peut encore le réveiller. Au bord exact d'un toit : une créature portée par un vaisseau en vol peut rester mouillée ou sèche un tick de trop, et le trident Impulsion peut partir sur votre écran puis être refusé par le serveur, ou l'inverse. Sous le bord d'un auvent, la pluie dessinée peut s'arrêter ou déborder d'un demi-bloc (effet visuel seul). Réglage de diagnostic : `-Dspacecraft.shipWeather=false` rétablit le comportement de Minecraft.

### Couper un vaisseau en deux, fusionner deux vaisseaux (P8)

- **Scission** : quand un bloc retiré (meulé, cassé, détruit par un choc, foré) coupe un vaisseau en plusieurs morceaux, chaque morceau devient un vaisseau à part. Le plus grand garde l'identité du vaisseau ; chaque morceau part avec la vitesse qu'avait son centre (un vaisseau qui tourne se disperse comme on s'y attend) et emporte tout ce qu'il porte : machines et inventaires, blocs en construction ou endommagés, oxygène de ses pièces, pilote assis à son poste (commandes reprises), joueurs debout dessus, objets et créatures posés sur son pont, balises GPS, stations de réapparition (les joueurs liés réapparaissent sur le morceau), liens d'amarrage (un connecteur verrouillé reste verrouillé à son partenaire). Rien n'est perdu ni dupliqué ; un menu ouvert sur une machine du morceau se ferme.
- Un morceau sans aucune forme de collision (torche, levier, fleur) ne devient pas un vaisseau : il tombe en objets.
- **Fusion** : deux blocs de fusion de vaisseaux différents, faces avant l'une contre l'autre (moins de 0,35 bloc entre leurs centres, orientations à 5° près d'un quart de tour), presque immobiles l'un par rapport à l'autre : la face s'allume et le HUD affiche « Amarrage : fusion… ». Au bout de 0,5 s, les deux vaisseaux n'en font plus qu'un : le plus grand (ou celui qui est ancré) absorbe l'autre, recalé au quart de tour près, avec ses blocs, ses contenus, ses occupants (pilote rassis, joueurs debout gardés à leur place), ses objets posés, ses balises, ses stations de réapparition, ses liens d'amarrage et l'oxygène de ses pièces. Le vaisseau fusionné garde la quantité de mouvement des deux.
- La fusion est refusée, avec un message aux occupants, si des blocs se chevaucheraient, si un bloc ne peut pas être tourné (fusion basculée d'un vaisseau qui porte un escalier, ou un four dont l'avant pointerait vers le haut ou le bas, par exemple), au-delà de 16 384 blocs (réglage `ships.max_blocks` ; 0 : pas de limite), si quelqu'un à bord se retrouverait dans un bloc, si les vaisseaux sont amarrés l'un à l'autre, ou, protection active, s'ils n'ont pas le même équipage.
- **À l'écran**, ni la scission ni la fusion ne clignotent : un morceau détaché part exactement d'où il était, avec le mouvement qu'il avait (même vu depuis le poste d'un vaisseau piloté qui se coupe en vol : il rejoint alors en une seconde au plus sa vraie position) ; un vaisseau absorbé reste affiché le temps que le survivant ait redessiné ses blocs.

### Régler un bloc : nom, marche/arrêt, groupes (P9)

- **Clic droit accroupi, main vide**, sur un bloc fonctionnel (dans le monde ou à bord) : l'écran de configuration s'ouvre. Un clic simple sur un bloc qui n'a pas d'écran propre (propulseur, gyroscope, bloc de fusion) l'ouvre aussi. La bouche d'aération garde son clic accroupi (mode) ; celui du connecteur ouvre cet écran.
- On y donne un **nom** au bloc (32 caractères, Entrée ou « Appliquer »), on le **met en marche ou l'arrête**, et on le range dans des **groupes** (8 au plus ; « × » retire, les groupes déjà utilisés sur la grille et les grilles amarrées par connecteur sont proposés). Les réglages propres au bloc suivent : pour une batterie, le **mode de charge** (automatique, recharge seule, décharge seule) ; pour un connecteur, le **verrouillage automatique** et le **mode de transfert** (normal, vider, recevoir).
- **Appliquer à tous** : réglez un bloc une fois, puis cliquez « Appliquer à tous » en bas de l'écran. Tous les blocs **du même type** de la **même grille** prennent ses réglages, et un message dit combien ont changé. Survolez le bouton pour voir ce qui est reporté. Le nom, les groupes et la marche/arrêt ne changent jamais, et un vaisseau amarré n'est pas touché. Ce qui dépend de la place du bloc n'est pas reporté non plus : le rôle d'une roue, la longueur d'une porte de hangar, le mode de transfert d'un connecteur. Un clic modifie 1 024 blocs au plus ; recliquez pour la suite.
- **Copier, Coller** : « Copier » retient les réglages du bloc, « Coller » les pose sur un autre bloc du même type, même sur une autre base ou un autre vaisseau. Les deux boutons sont dans l'écran du bloc. Survolez « Coller » pour voir ce qui sera repris. Votre copie est gardée jusqu'à votre déconnexion.
- **Coller ne démarre rien.** Un rotor, une charnière ou un piston est **verrouillé** par le collage : déverrouillez-le quand la voie est libre. Un programme est **arrêté** jusqu'à « Exécuter », une minuterie jusqu'à « Démarrer », même si elle était en marche. Un capteur ne joue pas ses actions. Un trieur dont la liste vide ne laissait rien passer est **éteint** : rallumez-le quand tout est prêt. Le mode Éjecter d'un connecteur ne se colle pas, puisqu'il détruit des objets : choisissez-le à la main.
- **Un bloc déjà en marche suit tout de suite ses nouveaux réglages** : un trieur allumé trie selon la liste collée, un générateur de gravité allumé change son champ, un pilote automatique engagé prend la vitesse et le mode collés. Arrêtez le bloc avant de coller si vous voulez vérifier d'abord.
- **Listes d'actions** (minuterie, capteur, contrôleur, boutons) : elles sont copiées avec le bloc. Sur une autre base ou un autre vaisseau, les actions sur un **groupe** marchent si un groupe du même nom y existe ; une action sur un bloc précis s'affiche comme une cible disparue. Les actions que vous n'avez pas le droit de choisir ne sont pas collées, et un message le dit.
- **Où** : « Copier » et « Coller » existent pour tous les blocs qui ont des réglages : roues, tourelles, batteries, propulseurs, portes, connecteurs, trieurs (avec leur liste d'objets et son sens, laisser passer ou bloquer), rotors, charnières, pistons, minuteries, capteurs, contrôleurs d'événements, panneaux de boutons, blocs programmables, projecteurs (place du plan, pas le plan), commandes à distance (mode et vitesse, pas les points), générateurs de gravité (champ, intensité et inclinaison), balises et antennes (portée, pas le nom). « Appliquer à tous » n'existe que pour les roues, tourelles, batteries, propulseurs, portes, connecteurs et trieurs (demandes des assembleurs seulement), par **clic droit accroupi**. En multijoueur, seuls changent les blocs que vous avez le droit de régler.
- **Exemple, un véhicule à roues** : réglez la suspension d'une roue (force, amortissement, course, hauteur, adhérence, puissance, vitesse et braquage max), puis « Appliquer à tous ». Le rôle de chaque roue reste le sien : motrice ou non, directrice ou non, sens inversés, freins et forçages. Pour recopier aussi ce rôle, par exemple de la roue avant gauche à la roue avant droite, prenez « Copier » puis « Coller ». Les roues 1x1, 2x2 et 3x3 sont trois types différents.
- **À l'arrêt**, un bloc ne travaille plus et ne demande plus d'énergie : propulseur sans poussée, gyroscope inerte, machine qui ne raffine plus, batterie qui ne charge ni ne décharge, porte qui ne bouge plus, bouche d'aération arrêtée, réacteur sans production. Le cargo et le connecteur n'ont pas de marche/arrêt.
- Nom, groupes et état sont sauvegardés avec le bloc et le suivent partout : assemblage, désassemblage, scission, fusion, transit orbital. Chaque bloc fonctionnel a un identifiant stable (affiché en bas de l'écran) : les minuteries, capteurs, boutons et barres d'outils le retrouvent après une scission, une fusion ou un transit.
- Protection des vaisseaux active : seuls l'équipage et les opérateurs règlent les blocs d'un vaisseau ; dans le monde, seuls le joueur qui a posé le bloc, son équipe et les opérateurs (et les mods de protection sont consultés).

### Automatiser : minuteries, capteurs, contrôleurs, boutons (P9)

Les blocs logiques (catégorie « Logique » de la palette) agissent sur les blocs de leur **construction** : leur grille, plus les grilles amarrées par un connecteur verrouillé ou reliées par une articulation (rotor, charnière, piston : la sous-grille portée par la tête). Ils consomment un peu d'énergie et ne fonctionnent qu'alimentés. Un **clic droit** ouvre leur écran ; **accroupi**, l'écran générique (nom, marche/arrêt, groupes).

**Droits.** Un bloc logique agit au nom de son propriétaire (le propriétaire du vaisseau, ou le joueur qui l'a posé dans le monde), et seulement sur les blocs que ce propriétaire a le droit de commander. En multijoueur (protection des vaisseaux active), un bloc posé par un joueur qui n'est pas de votre équipe n'est ni commandé, ni lu, ni proposé comme cible, même s'il touche votre base (une grille du monde réunit tous les blocs qui se touchent) ou s'il est sur un vaisseau amarré au vôtre ; les mods de protection (claims) sont consultés à la position de chaque bloc visé. Un bloc sans propriétaire (posé par commande) n'agit pas sur les blocs d'un joueur. Entre coéquipiers (`/team`), rien ne change.

- Chaque écran a une ou plusieurs **listes de 9 actions**. Cliquez une ligne, choisissez la **cible** (un bloc, un groupe entre crochets, ou la grille : amortisseurs, verrouillage), puis l'**action** proposée par cette cible (marche/arrêt, ouvrir une porte, verrouiller un connecteur, démarrer une minuterie…). « × » vide la ligne. Une cible disparue s'affiche en rouge et l'action ne fait rien.
- **Minuterie** : délai de 1 s à 1 h, au tick près ; « Démarrer », « Arrêter », « Déclencher maintenant ». Mettre « Démarrer » sur la minuterie elle-même dans sa liste en fait une boucle (une fois par délai). Une minuterie ne se relance pas tant qu'elle tourne.
- **Capteur** : une boîte devant lui (étendues réglables dans les six directions, 32 blocs au plus) et des filtres (vous et votre équipage, autres joueurs, monstres, animaux, objets, vaisseaux). Une liste part quand quelque chose entre, l'autre quand plus rien n'est détecté. Exemple : capteur devant un sas, « Ouvrir » la porte à la détection et « Fermer » à la perte.
- **Contrôleur d'événements** : surveille une propriété (charge d'une batterie, remplissage d'un cargo, porte ouverte…) sur 8 cibles au plus, la compare à un seuil (≥ ou ≤) pour « une cible au moins » ou « toutes », et lance une liste quand la condition se remplit, une autre quand elle se lève. Exemple : charge ≤ 20 % sur la batterie → « Mettre en marche » le réacteur ; condition levée → « Arrêter ».
- **Panneau de boutons** : quatre boutons sur la face avant (1 et 2 en haut, 3 et 4 en bas, tels qu'ils sont dessinés, quelle que soit l'orientation du panneau : mur, sol, plafond, vaisseau penché). En visant un bouton, « Bouton 2 » s'affiche sous le réticule, suivi de son libellé s'il en a un. Un clic droit ne lance que la liste du bouton visé : ce bouton s'enfonce et s'allume seul un instant, avec un clic. Un clic sur le bord du panneau, sur la croix entre les boutons ou sur une autre face ne lance rien. Chaque bouton a sa propre liste de 9 actions, qui partent **toutes ensemble** à chaque appui : les 9 lignes ne sont pas 9 boutons. Pour deux commandes séparées (ouvrir, fermer), prenez deux boutons (onglets « Bouton 1 » à « Bouton 4 » de l'écran). Accroupi : libellés, listes et « utilisable par tous » (sinon, seuls ceux qui peuvent régler le panneau appuient). Un visiteur qui appuie sur un panneau « utilisable par tous » déclenche sa liste avec les droits du propriétaire du panneau, jamais plus : rien sur les blocs d'un tiers.
- **Lampe intérieure** : éclaire (lumière 15, aussi à bord des vaisseaux) quand elle est en marche et alimentée ; une cible simple pour essayer la logique.
- **Écrans** (1×1, 2×1 et 3×2) : des panneaux minces qui affichent le texte et les barres d'un bloc programmable. Voir « Afficher sur un écran », plus bas.
- Les actions qui relancent de la logique (démarrer une minuterie, déclencher maintenant) partent au tick suivant ; une même cible ne part qu'une fois par tick, 128 actions de ce genre au plus en attente par construction, et 256 actions au plus par construction et par tick : une boucle ne peut pas bloquer le serveur. Une action demandée par un joueur qui se déconnecte avant le tick suivant n'a pas lieu.

### Le terminal de grille (touche K, P9)

- **Debout**, visez un bloc d'une grille (monde ou vaisseau) et appuyez sur **K** ; **assis** à un poste, K ouvre le terminal du vaisseau ; **aux commandes d'un drone** (à distance), celui du drone. Debout **sans viser de bloc**, K ouvre l'écran des [commandes à distance](#commande-à-distance-et-caméra) (onglets « Drones » et « Caméras ») ; le terminal y mène aussi par ses boutons « Commandes à distance » et « Caméras ».
- **À distance, aucun inventaire** : depuis le terminal d'un drone, « Configurer… » n'ouvre que l'écran de réglage d'un bloc, jamais un cargo ni une machine.
- La liste montre les blocs fonctionnels de la construction que vous avez le droit de commander (voir « Droits » plus haut : ni les blocs ni les groupes d'un autre joueur), avec un voyant (vert : en service, ambre : en marche sans travailler, gris : arrêté, rouge : endommagé, ou outil de vaisseau empêché) et une valeur utile (charge, remplissage, décompte…). Filtrez par nom ou par groupe, triez par nom, type ou état.
- **Grilles reliées, en couleur** : quand d'autres grilles sont reliées à celle du terminal (vaisseau amarré par connecteur, tête d'articulation…), le nom de chaque bloc prend la couleur de sa grille : **blanc** pour la grille d'où vous ouvrez le terminal (celle du bloc visé, ou le vaisseau de votre poste), puis **orange, bleu, vert, violet, jaune, cyan, rose** dans l'ordre où les autres grilles apparaissent (au-delà, d'autres teintes, toujours les mêmes). Ces couleurs ne se confondent pas avec celles des voyants. Une grille garde sa couleur tant que l'écran est ouvert, même si son vaisseau se détache puis revient ; un nouveau venu prend la couleur suivante. Ouvert depuis votre vaisseau amarré à la base, c'est le vaisseau qui est blanc et la base qui prend une couleur.
- Sous la liste, la **légende** donne le nom de chaque grille dans sa couleur (nom du vaisseau, sinon « Grille sans nom #a1b2 » : les grilles du monde n'ont pas de nom) ; survolez-la pour le nombre de blocs listés. **Cliquez une grille de la légende** pour ne lister qu'elle, recliquez pour tout revoir. Au-delà de deux lignes, une pastille « +N » montre les grilles suivantes. Une grille reliée qui appartient à un autre joueur n'a aucune ligne, ni de place dans la légende (elle compte seulement dans le nombre de grilles en haut à droite).
- Le bloc choisi montre son état sous son nom : « En marche », « À l'arrêt », « Sous le seuil critique », et pour les outils de vaisseau l'état précis (« Au travail », « En service : rien devant », « Arrêté : cargo plein », « Manque : Plaque d'acier »…) ; pour un connecteur en mode Vider ou Recevoir, l'état du transfert.
- Cliquez un bloc pour le **renommer**, le **ranger dans des groupes** (ou l'en retirer), le **mettre en marche ou l'arrêter**, lancer ses actions, ou **« Configurer… »** : son écran s'ouvre même s'il est à l'autre bout du vaisseau.
- **Groupes en un clic** : sous « Groupes », tous les groupes de la construction s'affichent en pastilles, par ordre alphabétique. Cadre ambre et « × » rouge : le bloc y est, un clic l'en retire. Cadre gris et « + » vert : il n'y est pas, un clic l'y ajoute, sans rien taper. Pour un nouveau groupe, tapez son nom dans le champ à côté de « Groupes », puis « Ajouter » ou Entrée ; un nom qui existe déjà à la casse près reprend le groupe existant (« foreuses » range le bloc dans « Foreuses »). Le texte tapé filtre aussi les pastilles ; quand tout ne tient pas, un repère « +N » dit combien sont cachées.
- **Choisir un groupe entier** : à l'ouverture du terminal, cliquez son nom à droite (le filtre de la liste trie aussi ces groupes). Si un bloc est déjà choisi, **Maj+clic** sur la pastille du groupe : tous ses blocs sont choisis à la place.
- **Plusieurs blocs à la fois** : **Ctrl+clic** ajoute une ligne à la sélection ou l'en retire (Cmd+clic sur macOS) ; **Maj+clic** prend toute la plage depuis le dernier bloc choisi par un clic simple ou un Ctrl+clic, et Ctrl+Maj l'ajoute à la sélection. Le panneau affiche alors « N blocs choisis », leurs commandes communes et les groupes : « × » quand tous les blocs y sont (un clic les en retire tous), cadre et « + » ambre quand certains y sont, « + » vert quand aucun n'y est (un clic les y ajoute tous). Renommer et « Configurer… » demandent un bloc seul. La sélection suit la liste affichée : un bloc que le filtre cache, ou qui disparaît, en sort.
- **Tout allumer, tout éteindre** : avec plusieurs blocs choisis, le panneau dit combien sont allumés (« 3 sur 8 allumés ») et deux boutons les allument ou les éteignent tous. Le voyant est rouge si l'un des blocs allumés ne fonctionne pas. Les blocs sans marche/arrêt (cargo, connecteur) sont ignorés. Exemple, tous vos propulseurs : cliquez leur groupe, puis « Tout éteindre ».
- **Actions pour tous** : les actions que tous les blocs choisis ont en commun sont proposées aussi, comme verrouiller des connecteurs ou ouvrir des portes ; un clic vaut pour tous. S'il y en a trop pour le panneau (suspensions), la molette fait défiler la liste. Au plus 256 blocs par clic : au-delà, un message dit combien de blocs restent ; recliquez pour finir d'allumer ou d'éteindre, choisissez le reste à part pour une autre action. Sur une très grande construction, la liste s'arrête à 1 024 blocs : le panneau prévient qu'un groupe peut en avoir d'autres. Un administrateur peut monter cette limite jusqu'à 4 000 (`/spacecraft config terminal.max_blocks 4000`).
- **Puissance des propulseurs** : choisissez un propulseur, ou plusieurs (une sélection qui ne contient que des propulseurs). « − » et « + » changent la limite de 10 %, un clic sur la jauge la règle directement (de 5 en 5). Si leurs limites diffèrent, le terminal montre l'intervalle (« 40–100 % ») : « − » et « + » décalent chacun, la jauge leur donne à tous la même valeur. Pour retrouver vos propulseurs d'un coup, rangez-les dans un groupe et choisissez-le en entier.
- **Énergie** : l'onglet **« Énergie »** montre ce que consomme toute la construction, grilles reliées comprises.
  - En haut, le bilan : **production** du moment et disponible (soleil, combustible), **consommation** du moment et maximum (tout en marche, à pleine charge), **batteries** (recharge ou décharge, et remplissage).
  - Dessous, une ligne par **type d'appareil**, du plus gourmand au moins gourmand : « Propulseur ionique ×8 », combien consomment en ce moment (« actifs »), leur part de la consommation, leur puissance du moment et leur maximum. **Cliquez un type** pour voir chacun de ses appareils, puis un appareil pour l'ouvrir dans l'onglet « Blocs ». Sous la souris, les lignes gardent leur place ; l'ordre se refait quand elle quitte la liste.
  - Dans l'onglet « Blocs », la puissance du bloc choisi est à droite de son état (« 450 kW / 450 kW ») ; avec plusieurs blocs choisis, c'est leur somme.
  - Les valeurs sont celles du réseau électrique, relevées deux fois par seconde : un bloc éteint, ou trop abîmé pour fonctionner, affiche 0 kW ; un bloc rationné, ce qu'il reçoit vraiment. Le maximum suit les réglages : un propulseur limité à 40 % compte pour 40 %. Un bloc qui ne consomme jamais d'électricité (cargo, propulseur à hydrogène) n'y figure pas.
  - Seuls les blocs que vous pouvez commander sont comptés, dans les lignes comme dans les totaux. Si des blocs d'un autre joueur tirent sur le même réseau, production et consommation ne s'équilibrent donc pas : l'écart, que l'écran ne chiffre pas, est ce qu'ils consomment ensemble.
  - Un clic sur une grille de la légende n'affiche que son bilan et ses appareils.
- Un bloc tient dans 8 groupes au plus : au-delà, l'ajout est refusé sans message (avec plusieurs blocs choisis, la pastille reste ambre : certains y sont, pas tous). Le terminal montre 32 groupes par construction : un 33e existe, mais n'a pas de pastille.
- Il faut avoir le droit de régler les blocs (protection des vaisseaux, mods de protection) ; sur un bloc d'un autre joueur, le terminal ne s'ouvre pas ; un bloc d'une grille amarrée, ou d'une base voisine collée à la vôtre, qui appartient à quelqu'un d'autre ne se règle pas. Un écran ouvert par « Configurer… » se ferme si le bloc quitte la construction ou si vous perdez ce droit (vérifié deux fois par seconde).

### La barre d'outils du poste (touches 1 à 9, P9)

- Ouvrez le terminal **assis** (K) et prenez l'onglet **« Barre d'outils »** : 9 emplacements, réglés comme les listes des blocs logiques. Chaque poste a **six barres**, sauvegardées avec le vaisseau ; les petits onglets 1 à 6 choisissent celle que vous réglez (un trait sous le numéro : barre déjà réglée).
- **Changer de barre : Ctrl + 1 à 6**, dès que vous êtes aux commandes. Le numéro s'affiche à gauche de la barre (« 2/6 ») avec six repères, clairs pour les barres réglées. Une barre vide montre neuf cases vides. Chaque joueur commence sur la barre 1 en s'asseyant, et garde ensuite la barre qu'il a choisie, même si le vaisseau change de dimension, se coupe en deux ou fusionne avec un autre. La barre d'un poste d'avant la 0.4.0 est sa barre 1.
- Si vous avez donné une touche Ctrl à une commande de vol ou à « S'accroupir », elle garde ce rôle : changez de barre avec l'autre Ctrl.
- La **commande à distance** a les siennes, comme un poste, réglées par le terminal ouvert aux commandes du drone : à distance, la barre et la gâchette sont celles de sa commande (un drone armé tire comme un vaisseau piloté). Ses actions propres (pilote automatique, « Attaquer la cible verrouillée », « Prendre la main »…) et celles de la caméra (« Vue de la caméra », « Balayer », « Verrouiller ») sont décrites dans [Commande à distance et caméra](#commande-à-distance-et-caméra).
- Assis à un poste dont l'une des six barres est réglée, la barre choisie remplace la barre vanilla au bas de l'écran (icône du bloc visé, code court de l'action, pastille verte si la cible est en marche, voile rouge si elle a disparu). Les touches **1 à 9** la déclenchent, sans changer l'emplacement vanilla ni, en créatif, sauvegarder une barre ; F3 + chiffre reste au débogage. Le nom complet de l'action s'affiche un instant au-dessus de la barre.
- Les emplacements « amortisseurs » et « verrouiller » de la grille réagissent aussi vite que les touches Z et P.
- **Équiper** (outils de vaisseau et armes) : un emplacement « Équiper » visant une foreuse, une soudeuse, une meuleuse ou un groupe (par exemple « Foreuses ») les prend en main (cadre ambre) ; le clic gauche tenu devient alors la gâchette — les outils équipés travaillent tant qu'il est tenu — et ne casse plus de bloc. Réappuyer sur le chiffre range l'équipement. Il reste en main quand vous changez de barre : son nom, au-dessus de la barre, dit alors sur laquelle il se trouve.

### Programmer : le bloc programmable (P9)

Le **bloc programmable** (catégorie « Logique » de la palette) exécute un petit programme écrit dans le langage du mod, **GS** : il lit l'état des blocs de sa construction (charge des batteries, remplissage des cargos, capteurs, portes, vitesse du vaisseau…) et agit sur eux comme une minuterie ou un bouton, mais avec des conditions, des boucles et des calculs. Il consomme 0,5 kW et ne tourne qu'en marche et alimenté ; son écran s'allume quand son programme est prêt.

**Écrire un programme.**
- **Clic droit** sur le bloc : l'éditeur s'ouvre (il faut avoir le droit de régler le bloc). Numéros de ligne, couleurs et indentation automatique aident à écrire ; **les erreurs s'affichent pendant la frappe**, en rouge dans le panneau du bas, la ligne fautive surlignée (un clic sur le message y mène). « Vérifier » confirme qu'il n'y en a aucune. La **molette** fait défiler le programme, **Maj + molette** le décale sur les côtés.
- **Enregistrer** (ou **Ctrl + S**) envoie le programme au bloc, qui le vérifie à son tour. Un programme qui contient une erreur est gardé, mais ne s'exécute pas.
- Le panneau de droite liste les **groupes**, les **blocs nommés** et les **types** de blocs de la construction : un clic insère `group("…")`, `block("…")` ou `blocks("…")` à l'emplacement du curseur. Onglet **Var.** : les variables persistantes et leur valeur ; onglet **Aide** : toutes les fonctions.
- Pour viser un bloc par son nom, nommez-le (écran de configuration, clic accroupi, ou terminal K).

**Le lancer.**
- **Exécuter** dans l'éditeur, avec un **argument** facultatif (lu par `arg()`).
- Les actions **« Exécuter (argument) »** et **« Exécuter »** d'un bouton, d'une minuterie, d'un capteur, d'un contrôleur d'événements, de la barre d'outils du poste, du terminal (K), ou d'un autre programme.
- **Lancement** automatique : à la demande, chaque tick, toutes les 10 ticks ou toutes les 100 ticks.

Chaque lancement exécute tout le programme, de haut en bas, en une fraction de tick. **Arrêter** suspend tout lancement jusqu'au prochain « Exécuter » ; **Réinitialiser** efface l'erreur, les variables persistantes et la sortie. La ligne d'état indique les instructions et actions du dernier lancement.

**Le langage en bref.**

```
# Un commentaire va jusqu'au bout de la ligne
var x = 10                  # variable : à déclarer avec var avant de s'en servir
persist var tours = 0       # gardée d'un lancement à l'autre, et à la sauvegarde
x = x + 1
if x > 5 then
  echo("grand")
elif x == 5 then
  echo("égal")
else
  echo("petit")
end
while x > 0 do x = x - 1 end
for i = 1, 10 do echo(i) end                      # bornes comprises ; for i = 10, 1, -1 descend
for b in group("Batteries") do echo(name(b)) end  # parcours d'une liste
```

- Opérateurs : `+ - * / %`, `..` (met bout à bout du texte et des nombres), `== != < <= > >=`, `and or not`, `liste[1]` (le premier élément). `nil` et `false` sont faux, tout le reste est vrai. `break`, `continue`, `return` (fin du programme).
- Trouver des blocs : `block("Nom")` (un bloc par son nom, ou `nil`), `group("Nom")` (une liste), `blocks("battery")` (tous les blocs d'un type : `battery`, `thruster`, `cargo_container`, `ship_drill`, `ship_tool` (les trois outils), `rotor`, `joint_base` (rotors, charnières et pistons), `projector`, `interior_light`, `screen` (les trois écrans), `conveyor_sorter`…), `me()` (le bloc programmable lui-même), `name(b)`, `kind(b)`, `exists(b)`.
- Lire : `get(bloc, "charge")` — les propriétés du contrôleur d'événements : `charge`, `fill`, `active`, `open`, `thrust`, `running`, `enabled`, `working`, `integrity`… ; rotors, charnières et pistons : `value` (angle en degrés, ou extension en blocs pour un piston ; rotor sans limite : angle dans un tour, de −180° à 180°), `rate` (tr/min, ou m/s), `locked`, `attached`, `blocked` ; foreuses, soudeuses et meuleuses : `active` (en service), `blocked` (en service mais empêchée : cargo plein, composant manquant, sans énergie, sans propriétaire, limite de vaisseaux et de bases du propriétaire, vaisseau à sa taille maximale), `status` (0 arrêtée, 1 en attente, 2 sans énergie, 3 rien devant, 4 au travail, 5 cargo plein, 6 composant manquant, 7 sans propriétaire, 8 limite de vaisseaux et de bases du propriétaire atteinte, 9 vaisseau à sa taille maximale, 10 place prise sur un bras d'articulation projeté, 11 tête d'articulation refusée par sa base) ; projecteur : `remaining` (blocs restants), `conflicts` (mauvais blocs), `complete` (projection achevée ; bilan refait chaque seconde) ; gatlings et lance-missiles : `ammo` (coups chargés dans l'arme, sans les cargos), `firing` (tire), `status` (0 à l'arrêt, 1 prête, 2 tir, 3 sans munitions, 4 désactivées sur ce serveur) ; tourelles : `ammo`, `has_target`, `status` (mêmes rangs, plus 5 sans énergie, 6 en veille, 7 sur une cible, 8 tir masqué) ; `count(cargo, "minecraft:iron_ingot")` (objets dans un inventaire ou dans tous ceux d'une liste) ; `queued(assembleur, "steel_plate")` (exemplaires encore à fabriquer dans la file, ou dans celles d'une liste) ; `filtered(trieur, "iron_ingot")` (l'objet est-il dans la liste du trieur, blanche ou noire ?) ; `grid("speed")` — et `mass`, `altitude`, `gravity`, `dampeners`, `docked`, `power_satisfaction`, `stored_mwh`.
- Lire aussi (même `get` ; une propriété que le bloc n'a pas rend `nil`) : tout bloc du mod, `enabled`, `functional`, `working`, `integrity` (0 à 1) ; batteries, `charge` (0 à 1), `stored_mwh`, `input_mw` (puissance reçue), `output_mw` (puissance fournie) ; réacteurs, `output_mw` et `fill` ; cargos et machines, `fill` ; réservoirs d'oxygène et d'hydrogène, `fill` (0 à 1) et `litres` ; propulseurs, `thrust` (0 à 1, poussée donnée) et `thrust_limit` (0 à 1, limite de puissance réglée) ; portes coulissantes, `open` et `redstone` (réglage « Réagit à la redstone ») ; portes de hangar, `open`, `closed` (toute la porte est fermée, rideaux déroulés), `length` (longueur du rideau, en blocs) et `redstone` ; bouches d'aération, `depressurize` (réglée pour vider la pièce) et `status` (0 pressurisation en cours, 1 pièce pleine, 2 dépressurisation en cours, 3 pièce vide, 4 aspire l'oxygène de l'atmosphère, 5 pièce non étanche, 6 pièce trop grande, 7 sortie obstruée, 8 calcul de la pièce, 9 aucune réserve d'oxygène reliée, 10 réservoirs d'oxygène vides, 11 réservoirs d'oxygène pleins, 12 en attente d'énergie, 13 non fonctionnelle, 14 à l'arrêt) ; connecteurs, `state` (0 libre, 1 prêt, 2 verrouillé), `auto_lock` et `transfer_mode` (0 normal, 1 vider, 2 recevoir, 3 éjecter) ; trieurs de convoyeurs, `active` (des objets sont passés dans la dernière seconde), `filter_count` (nombre de cases remplies du filtre), `requests` (les demandes des assembleurs passent), `blacklist` (les objets de la liste sont bloqués, et non les seuls à passer) et `status` (0 hors service, 1 à l'arrêt, 2 liste blanche vide, 3 sans énergie, 4 non relié, 5 avant et arrière sur le même réseau, 6 aucune destination à l'avant, 7 avant plein, 8 débit limité par l'éjection, 9 tri en cours, 10 rien à trier) ; assembleurs et kits de survie, `queue` (exemplaires encore à fabriquer, tous objets) ; assembleurs, kits de survie et raffineries, `progress` (0 à 1) et `status` (0 rien à faire ou à l'arrêt, 1 au travail, 2 sortie pleine, 3 ingrédients manquants, 4 sans énergie) ; minuteries, `running`, `remaining_s` (secondes restantes) et `error` (sa liste a échoué : arrêtée jusqu'à ce qu'un joueur la relance ; ni un programme ni une autre minuterie ne la relancent) ; blocs programmables, `running` (prêt à se lancer) et `error` (arrêté sur une erreur) ; capteurs et contrôleurs d'événements, `active` ; lampes intérieures, `lit` (allumée) ; suspensions à roue, `speed` (m/s), `compression`, `grounded`, `steer` (degrés), `power` (kW), `braking`, `obstructed` ; commandes à distance, `autopilot` (pilote automatique engagé), `mode` (0 aller simple, 1 aller-retour, 2 patrouille, 3 cible), `speed_limit` (m/s), `waypoints` (nombre de points), `waypoint` (point courant : 1 pour le premier, 0 sans point), `waypoint_distance` (m, −1 sans point), `arrived` (parcours fini), `has_target` (cible verrouillée valable), `target_distance`, `target_speed`, `target_x`, `target_y`, `target_z`, `controlled` (un joueur tient le drone à distance depuis elle), `x`, `y`, `z` (position de la commande) ; caméras, `scan_range` (portée de balayage disponible, m), `scan_hit`, `scan_kind` (0 rien, 1 bloc, 2 vaisseau, 3 joueur, 4 créature), `scan_distance` (−1 avant le premier balayage), `scan_x`, `scan_y`, `scan_z` (point touché, ou bout du rayon), `scan_vx`, `scan_vy`, `scan_vz` (vitesse de ce qui est touché, m/s), `scan_relation` (0 sans propriétaire, 1 votre équipage, 2 autre : jamais un nom), `scan_tick` (tick du balayage, −1 aucun), `locked` (verrou de la caméra valable). Positions dans le monde ; dans l'espace, Y global, comme on tape un point.
- Agir : `act(bloc, "on")` — toutes les actions des listes : `on`, `off`, `onoff`, `open`, `close`, `start`, `use_on`, `use_off`, `lock`, `run`… ; articulations, dans les mêmes unités que leurs propriétés : `act(rotor, "set_target", 90)` (degrés, ou blocs pour un piston), `set_velocity` (tr/min, ou m/s), `reverse`, `lock_toggle`, `attach`, `detach` ; armes : `shoot_once` (un coup), `shoot_on`, `shoot_off`, `shoot_toggle` (tir continu) — sur un serveur où les armes sont désactivées, `act` rend faux et rien ne tire (cesser le tir reste permis) ; `act(group("Portes"), "open")` agit sur tout le groupe en une fois ; `act(bloc, "run", "texte")` lance un autre programme avec un argument ; `craft(machine, "steel_plate", 50)` commande 50 plaques à un assembleur ou à un kit de survie (à une liste de machines : la quantité est partagée entre elles ; faux si aucune ne sait les fabriquer ou si la quantité n'est pas positive ; une file tient 8 lignes de 999, ce qui n'y entre pas est abandonné, donc relisez `queued` au lancement suivant), et `act(machine, "queue_clear")` vide la file ; `act(trieur, "filter_add", "iron_ingot")` et `filter_remove` ajoutent ou retirent un objet du filtre d'un trieur de convoyeurs, `filter_clear` le vide, `blacklist_on` bloque les objets de sa liste, `blacklist_off` ne laisse passer qu'eux, `requests_on` et `requests_off` laissent passer ou bloquent les demandes des assembleurs ; `act(connecteur, "transfer_eject")` met un connecteur en mode Éjecter ; propulseurs : `act(p, "set_thrust_limit", 40)` (limite de puissance en %, de 0 à 100, alors que la propriété `thrust_limit` va de 0 à 1 : pour recopier celle d'un autre, `act(p, "set_thrust_limit", get(q, "thrust_limit") * 100)`), `thrust_limit_inc`, `thrust_limit_dec` (de 10 en 10) ; `gridact("dampeners_toggle")` (et `lock_toggle`, comme la touche P mais pour la seule grille du programme : pas les connecteurs des têtes de ses articulations, qu'on vise par `act(connecteur, "lock")` ; et `handbrake_toggle`, qui serre ou desserre le frein à main des roues du vaisseau, sans effet sur une base). Commandes à distance : `autopilot_on`, `autopilot_off`, `autopilot_toggle`, `mode_one_way`, `mode_round_trip`, `mode_patrol`, `act(rc, "speed_limit", 20)` (1 à 100 m/s), `act(rc, "waypoint_add", "x y z")` (aussi « x,y,z » et « GPS:nom:x:y:z: » ; Y global dans l'espace ; `act` rend faux tout de suite pour un point illisible ou hors du niveau du drone ; une liste qui a déjà 32 points ne se juge qu'à la fin du lancement : le point de trop n'est pas ajouté), `waypoints_clear`, `act(rc, "goto", "x y z")` (ce seul point, en aller simple, pilote engagé ; faux, sans rien changer, pour un point illisible ou hors du niveau), `attack` (fonce sur la cible verrouillée ; sans effet si le drone attaque déjà), `target_clear`. `act` ne rend faux tout de suite que pour ce qu'un lancement ne peut pas changer : un point illisible ou hors du niveau, et les actions qui engagent (`autopilot_on`, `autopilot_toggle` qui engagerait, `goto`, `attack`) quand la commande à distance est désactivée sur le serveur. Le reste se juge à la fin du lancement, dans l'ordre des actions : rien n'est engagé quand un autre joueur tient le drone, au plafond de pilotes automatiques du propriétaire, sans énergie ; pour `attack`, sans cible valable ou sur une grille de votre équipage quand le tir ami est coupé. Un lancement peut donc vider la liste puis ajouter des points et engager, ou changer de cible d'un coup (`target_clear`, `lock`, `attack`) ; le résultat se lit au lancement suivant (`autopilot`, `mode`, `waypoints`). Caméras : `act(cam, "scan", 2000)` (un balayage d'au plus 2 000 m, borné par la charge de la caméra), `act(cam, "lock", 2000)` (balayage, puis verrouille le vaisseau ou le bloc vu et le copie dans les commandes à distance de la construction) ; refusés sans charge, si la caméra a déjà balayé ce tick, ou quand le serveur est occupé : les automatismes (programmes, minuteries…) se partagent au plus 4 balayages par tick sur tout le serveur, 2 au plus par propriétaire, les 4 autres places étant gardées aux joueurs ; un propriétaire refusé faute de place a une place gardée au tick suivant. Ce plafond n'est connu qu'au moment de `act` : au-delà (un troisième balayage du même propriétaire dans un lancement), `act` rend vrai, puis le balayage est refusé à la fin du lancement, sans effet. Une caméra qu'un programme fait balayer à chaque tick n'a plus de balayage libre ce tick : un joueur qui verrouille par cette même caméra est refusé (« caméra occupée »), pas par une autre. Les actions partent à la fin du lancement : le résultat d'un balayage se lit au lancement suivant. Un programme ne voit que sa construction : ni une caméra liée par antenne, ni un autre drone. Ne se lancent pas d'un programme : `add_head` (poser une tête sur une articulation), réservée aux joueurs car la tête est payée par leur inventaire (terminal, barre d'outils d'un poste, panneau de boutons) — un programme qui l'appelle s'arrête sur « Action « add_head » réservée aux joueurs » ; `take_control` (prendre la main d'un drone) et `view` (regarder par une caméra), réservées aux joueurs de la même façon : un programme ne prend jamais un drone et n'ouvre jamais de vue ; « Équiper » n'existe que dans la barre d'outils d'un poste (`act(b, "equip")` : « Action inconnue »).
- Écrire sur un écran : `write`, `bar`, `color`, `size`, `clear` (voir « Afficher sur un écran », après les exemples).
- Divers : `arg()` (l'argument du lancement), `tick()` (temps de jeu), `echo(...)` (sortie : les 20 dernières lignes s'affichent dans l'éditeur) ; calcul : `abs min max floor ceil round sqrt pow sin cos tan atan2 pi clamp` ; texte : `len str num sub find split typeof`.

**Exemples** (ils sont vérifiés tels quels par les tests du mod).

Démarrer les réacteurs (groupe « Réacteurs ») quand les batteries sont basses, les arrêter quand elles sont pleines — à lancer toutes les 100 ticks :

```
# Démarre les réacteurs quand les batteries sont basses
var total = 0
var n = 0
for b in blocks("battery") do
  total = total + get(b, "charge")
  n = n + 1
end
if n == 0 then
  echo("Aucune batterie")
  return
end
var moyenne = total / n
if moyenne < 0.25 then
  act(group("Réacteurs"), "on")
elif moyenne > 0.9 then
  act(group("Réacteurs"), "off")
end
echo("Charge moyenne :", round(moyenne * 100), "%")
```

Un sas : un panneau de boutons dont le bouton 1 lance le programme avec l'argument `ouvrir` et le bouton 2 avec `fermer` (action « Exécuter (argument) ») :

```
# Bouton 1 : run "ouvrir" ; bouton 2 : run "fermer"
if arg() == "ouvrir" then
  act(group("Sas"), "open")
elif arg() == "fermer" then
  act(group("Sas"), "close")
else
  echo("Argument attendu : ouvrir ou fermer")
end
```

Un vaisseau minier : les foreuses (groupe « Foreuses ») s'arrêtent quand le cargo nommé « Cargo » est presque plein et repartent quand on l'a vidé :

```
# Arrête les foreuses quand le cargo est presque plein
var cargo = block("Cargo")
if cargo == nil then
  echo("Aucun bloc nommé Cargo")
  return
end
var plein = get(cargo, "fill")
if plein > 0.9 then
  act(group("Foreuses"), "use_off")
else
  act(group("Foreuses"), "use_on")
end
echo("Cargo :", round(plein * 100), "%")
echo("Fer :", count(cargo, "minecraft:iron_ingot"))
```

Orienter un rotor nommé « Tourelle » vers l'angle donné en argument, en degrés : par exemple trois boutons d'un panneau, « Exécuter (argument) » avec `0`, `90` et `-90`. Le rotor tourne à mi-vitesse (s'il n'a pas de vitesse réglée) et s'arrête exactement sur l'angle ; relancé, le programme dit s'il y est. L'angle lu est celui d'avant le lancement : une action ne prend effet qu'à la fin. Un rotor sans limite peut avoir fait des tours : son angle se lit dans un tour (de −180° à 180°) et il rejoint la cible par le chemin le plus court ; l'écart est donc ramené dans un tour avant d'être comparé (`270` et `-90` désignent la même position).

```
# Oriente le rotor « Tourelle » vers l'angle donné en argument (degrés)
var rotor = block("Tourelle")
if rotor == nil then
  echo("Aucun bloc nommé Tourelle")
  return
end
var cible = num(arg())
if cible == nil then
  echo("Argument attendu : un angle en degrés")
  return
end
cible = clamp(cible, -360, 360)
var angle = get(rotor, "value")
var ecart = (angle - cible + 180) % 360 - 180
if abs(ecart) < 0.5 then
  echo("Atteint : " .. round(angle) .. "°")
else
  act(rotor, "set_target", cible)
  echo("Rotor à " .. round(angle) .. "°, vers " .. cible .. "°")
end
```

Couper les soudeuses (groupe « Soudeuses ») quand la projection du projecteur nommé « Projecteur » est achevée, et compter celles qui sont bloquées (cargo vide : composant manquant) — à lancer toutes les 100 ticks :

```
# Coupe les soudeuses quand la projection est achevée
var p = block("Projecteur")
if p == nil then
  echo("Aucun bloc nommé Projecteur")
  return
end
if get(p, "complete") then
  act(group("Soudeuses"), "use_off")
  echo("Projection achevée")
  return
end
act(group("Soudeuses"), "use_on")
var bloquees = 0
for s in group("Soudeuses") do
  if get(s, "blocked") then bloquees = bloquees + 1 end
end
echo("Blocs restants :", get(p, "remaining"), "; mauvais blocs :", get(p, "conflicts"), "; soudeuses bloquées :", bloquees)
```

Une salve : chaque arme du groupe « Canons » tire un coup, par exemple depuis un bouton du poste. Le programme compte d'abord les coups chargés ; si le serveur a désactivé les armes, `act` rend faux et rien ne part :

```
# Salve : un coup par arme du groupe « Canons »
var canons = group("Canons")
var coups = 0
for c in canons do
  coups = coups + (get(c, "ammo") or 0)
end
if len(canons) == 0 then
  echo("Aucune arme dans le groupe Canons")
elif coups == 0 then
  echo("Plus de munitions")
elif act(canons, "shoot_once") then
  echo("Feu ! " .. coups .. " coups chargés")
else
  echo("Armes désactivées sur ce serveur")
end
```

Garder un stock : l'assembleur fabrique ce qui manque pour avoir toujours 200 plaques d'acier, en comptant celles qui sont déjà commandées — à lancer toutes les 100 ticks. Les lingots peuvent être rangés derrière des trieurs :

```
# Garde 200 plaques d'acier en stock
var objet = "steel_plate"
var voulu = 200
var machines = blocks("assembler")
var stock = count(blocks("cargo_container"), objet) + count(machines, objet)
var manque = voulu - stock - queued(machines, objet)
if craft(machines, objet, manque) then
  echo("Commandé :", manque)
else
  echo("En stock :", stock, "; en cours :", queued(machines, objet))
end
```

Régler un trieur d'un coup, plutôt que case par case :

```
# Règle le trieur nommé « Tri lingots »
var trieur = block("Tri lingots")
if trieur == nil then
  echo("Aucun bloc nommé Tri lingots")
  return
end
act(trieur, "filter_clear")
act(trieur, "blacklist_off")
for objet in split("iron_ingot gold_ingot nickel_ingot cobalt_ingot", " ") do
  act(trieur, "filter_add", objet)
end
act(trieur, "requests_on")
echo("Trieur réglé")
```

Compter ses lancements (variable persistante) :

```
# Fréquence « toutes les 100 ticks » : compte ses tours
persist var tours = 0
tours = tours + 1
echo("Tour", tours, "au tick", tick())
```

**Afficher sur un écran.** Un programme écrit du texte et des barres sur les écrans de sa construction : `block("Nom")` pour un seul, `group("Nom")` pour ceux d'un groupe, `blocks("screen")` pour tous.

- **Trois écrans** dans la catégorie « Logique » de la palette : **1×1**, **2×1** et **3×2** (largeur × hauteur). Ce sont des panneaux minces qui se plaquent contre la face visée : au mur, au sol ou au plafond, et debout si on les tourne. Ils consomment 0,1, 0,2 et 0,6 kW. Sans courant ou à l'arrêt, la dalle s'éteint et la page est gardée.
- Le texte se lit de face, jusqu'à 32 blocs. Trop large, une ligne est coupée et finit par « … ». Devant un mur de grands écrans pleins, seuls les plus proches montrent leur texte (8 000 caractères à la fois). Clic droit à main vide : nom, groupes, marche/arrêt, et ce que montre l'écran.
- **Quand le programme s'arrête, plante ou est détruit**, la dernière page reste, grisée, avec le bandeau « Programme arrêté » ou « Programme en erreur ». Il disparaît dès que le programme est de nouveau prêt. « Réinitialiser », dans l'éditeur, vide aussi les écrans que ce programme a écrits.
- Plusieurs programmes sur un même écran : la dernière page écrite remplace l'autre en entier. Un programme n'écrit que sur les écrans qu'il a le droit de commander.
- `write(ecran, "Fer :", 12)` ajoute une ligne : 1 à 8 valeurs, séparées par une espace (`\n` dans un texte passe à la ligne suivante). `bar(ecran, 0.5)` ajoute une barre, de 0 (vide) à 1 (pleine), comme les propriétés `charge` et `fill`.
- `size(ecran, 2)` règle la taille des lignes suivantes (1, 2 ou 3), `color(ecran, "green")` leur couleur : `white` (au départ), `gray`, `red`, `orange`, `yellow`, `green`, `cyan` ou `blue`. `clear(ecran)` vide la page et remet la taille 1 et le blanc.
- **Chaque lancement repart d'une page blanche** : le programme écrit toute la page à chaque fois. Elle part à la fin du lancement, comme les actions ; après une erreur, rien n'est écrit.
- Un écran 1×1 ou 2×1 a 8 lignes, un 3×2 en a 18 ; une ligne de taille 2 en prend 2, une de taille 3 en prend 3. Une ligne qui ne tient plus est perdue, et `write` rend faux.

Le stock de minerais bruts, sur tous les écrans — à lancer toutes les 100 ticks :

```
# Stock de minerais sur tous les écrans
var ecran = blocks("screen")
var coffres = blocks("cargo_container")
size(ecran, 2)
write(ecran, "Minerais")
size(ecran, 1)
write(ecran, "Fer :", count(coffres, "raw_iron"))
write(ecran, "Cuivre :", count(coffres, "raw_copper"))
write(ecran, "Or :", count(coffres, "raw_gold"))
write(ecran, "Nickel :", count(coffres, "raw_nickel"))
write(ecran, "Cobalt :", count(coffres, "raw_cobalt"))
write(ecran, "Silicium :", count(coffres, "raw_silicon"))
```

La charge des batteries, en rouge sous 25 %, sur l'écran nommé « Énergie » — à lancer toutes les 100 ticks :

```
# Charge des batteries sur l'écran « Énergie »
var ecran = block("Énergie")
if ecran == nil then
  echo("Aucun bloc nommé Énergie")
  return
end
var total = 0
var n = 0
for b in blocks("battery") do
  total = total + get(b, "charge")
  n = n + 1
end
write(ecran, "Batteries :", n)
if n > 0 then
  var charge = total / n
  if charge < 0.25 then
    color(ecran, "red")
  else
    color(ecran, "green")
  end
  bar(ecran, charge)
  write(ecran, round(charge * 100), "%")
end
```

Limites : 32 écrans par lancement, 64 caractères par ligne (une ligne plus longue finit par « … ») et 2 048 octets de texte par page. Chacune de ces fonctions coûte 5 instructions, plus 5 par bloc visé et 1 par tranche de 32 caractères. Dans une liste, les blocs qui ne sont pas des écrans sont ignorés ; un nom introuvable (`nil`) ou un bloc qui n'est pas un écran arrête le programme avec un message. L'exemple des minerais compte six objets dans chaque conteneur : avec 10 000 instructions, il va jusqu'à 53 conteneurs sur une petite base, 48 si elle a 500 autres blocs du mod. Au-delà, il s'arrête sur « Trop d'instructions » : comptez moins de minerais, ou partagez-les entre deux programmes et deux écrans.

**Limites et erreurs.** Pour que le serveur reste fluide, chaque lancement a droit à **10 000 instructions** (une boucle sans fin s'arrête net ; lire une propriété en coûte 20, `count` et `queued` 5 plus 30 par bloc compté ; pour le grand conteneur de 729 emplacements, `count` et la lecture de `fill` se paient par tranche de 54 emplacements, donc 14 fois ; `act`, `gridact` et `craft` 5 plus 20 par action), **64 actions** (visez des groupes), des textes de 256 caractères et des listes de 1 024 éléments ; le serveur exécute au plus 100 000 instructions par tick pour tous les programmes réunis, les autres attendent le tick suivant. Une erreur (« Trop d'instructions », « Variable inconnue », « Division par zéro », « Action inconnue »…) arrête le programme et s'affiche avec sa ligne ; **rien n'est fait** : les actions d'un lancement ne partent qu'à la fin, s'il s'est terminé sans erreur. Corrigez puis enregistrez, ou réinitialisez. Un programme agit au nom du propriétaire du vaisseau (ou du joueur qui a posé le bloc), seulement sur sa construction, et ne voit que les blocs que ce propriétaire a le droit de commander : un bloc d'un autre joueur (grille amarrée, base voisine collée à la vôtre) lui est invisible — `block` et `blocks` ne le trouvent pas, `group` l'omet, `get` rend `nil`, `count` 0, `act` faux. Une action refusée (cible absente) compte quand même dans les 64 actions, et vérifier une action sur un groupe coûte une instruction par bloc du groupe. Le serveur sert les programmes des joueurs à tour de rôle (chacun sa part des 100 000 instructions du tick, 512 blocs en attente au plus par joueur) et compte au moins 50 instructions par lancement, même pour un programme vide. Les lancements en attente survivent à une scission, une fusion ou un rechargement du monde. Un serveur peut désactiver les programmes (`ProgramSettings.mode`).

### Miner, souder et meuler au vaisseau (P9)

Trois blocs de vaisseau (catégorie « vaisseau » de la palette) travaillent dans une **sphère de 1,5 bloc de rayon juste devant leur face avant** : deux couches de 5 blocs en croix à l'arrêt, davantage pendant qu'on avance. Posés, ils regardent à l'opposé de la face cliquée : on les pose sur l'avant de la coque, tête vers l'extérieur. Les convoyeurs se raccordent au **bloc du fond**, sur toutes ses faces libres : reliez-le à des **conteneurs cargo** (par contact ou par tubes) et à une **batterie** sur la même grille. Ils marchent aussi posés dans le monde, sur une station.

- **Les mettre en service** : clic droit à main vide sur l'outil, puis **Marche continue** dans l'écran de configuration (ou les actions « Utilisation marche/arrêt », « Utiliser », « Cesser d'utiliser » d'une minuterie, d'un contrôleur d'événements, d'un bouton ou de la barre d'outils du poste). Ou, assis au poste, **à la main** : rangez les outils dans un groupe (terminal, K), mettez « Équiper » sur ce groupe dans la barre d'outils, appuyez sur son chiffre, puis tenez le clic gauche : ils travaillent tant qu'il est tenu. L'écran de l'outil et le terminal affichent l'état : au travail, rien devant, sans énergie, **cargo plein**, **manque : plaque d'acier**… Assis au poste, le HUD du pilote ajoute « Foreuses : actives » (ou en attente, bloquées) et le remplissage des cargos.
- **Foreuse** : mine tout ce que mine la foreuse à main, avec la même règle et le même butin : la pierre, la terre, les minerais (redstone et débris antiques compris), la glace (rendue entière, pour le générateur O2/H2), l'obsidienne (en un temps qui suit sa dureté), les blocs de construction isolés, les conteneurs… ; jamais la bedrock ni les autres blocs incassables, les fluides, ni un bloc de vaisseau ou de station. Elle fore une **zone carrée de 3 × 3 blocs** sur 2 de profondeur devant sa tête, orientée comme elle (vaisseau incliné ou tourné compris) : en avançant, elle creuse un **tunnel de 3 × 3**, coins compris. Environ 16 blocs de pierre par seconde, tranche par tranche depuis la tête, le centre de chaque tranche en dernier : poussée contre la roche (vaisseau qui pousse, piston), elle n'avance qu'une fois la tranche entière dégagée, et le tunnel reste carré. Seule, elle avance ainsi d'environ 1,8 bloc par seconde dans la pierre (moins dans les minerais, plus durs). Plusieurs foreuses : espacées de 3 blocs, leurs tunnels se jouxtent sans se recouvrir ; plus serrées, elles se partagent la roche commune sans gaspiller de travail (chaque bloc n'est foré et compté qu'une fois). Le butin doit **entrer en entier** dans les cargos, contenu d'un conteneur compris (le coffre et tout ce qu'il contient, ou rien) : sinon le bloc reste en place, avec son contenu, et la foreuse attend qu'on fasse de la place (elle réessaie deux fois par seconde). Le contenu d'un conteneur qui appartient à un joueur ni propriétaire de la foreuse ni de son équipe tombe au sol, comme à la pioche (le conteneur, lui, va au cargo) ; une boîte de Shulker garde son contenu (celle d'un tel joueur tombe au sol, pleine) ; une porte ou un lit est foré une seule fois. Rien d'autre n'est lâché au sol (exceptions : [Limites connues](#limites-connues)). Elle ne fore pas derrière un bloc qu'elle épargne : une armure devant elle protège ce qui est derrière. L'expérience des minerais va au pilote assis aux commandes ; sans pilote, en orbes regroupées devant la foreuse (une fois par seconde au plus). En vol, elle ouvre le passage avant que le vaisseau n'arrive : un vaisseau étroit (une rangée de blocs derrière la foreuse) traverse un astéroïde à 1,5 m/s sans ralentir ni s'abîmer ; plus vite que son rythme, il bute sur la roche (sans dégât sous 5 m/s) et avance ensuite au rythme du forage s'il pousse. Elle ne touche jamais un bloc de vaisseau ni de station (blocs du mod, et blocs de construction vanilla reliés à une station). Au plus 8 blocs par tick et par foreuse, même dans des blocs sans dureté (plantes en pot, slime). Le bloc attaqué se fissure comme sous une pioche (cargo plein : il reste fissuré, prêt à partir) et chaque bloc foré se brise en éclats avec son bruit de casse. Une foreuse qui abat plusieurs blocs tendres par tick (terre, neige) ne fait entendre qu'une casse par tick, les autres blocs n'ont que leurs éclats : une flotte de foreuses ne sature ni le son ni les particules.
- **Soudeuse** : soude jusqu'à 4 blocs à la fois, 1,5 fois plus vite que la soudeuse à main : squelettes, blocs partiels, blocs endommagés, sur son propre vaisseau (réparation), sur la station ou sur un autre vaisseau. Les composants sont tirés des cargos de sa grille, un par un.
- **Meuleuse** : démonte jusqu'à 4 blocs à la fois, 3 fois plus vite que la soudure de référence, mais **seulement ceux d'autres grilles** (le monde ou un autre vaisseau), jamais ceux de son vaisseau ni des vaisseaux amarrés par connecteur. Composants démontés et contenu des conteneurs vont aux cargos ; cargos pleins, elle s'arrête (un conteneur dont le contenu n'aurait pas de place n'est pas retiré).
- **Se débarrasser de la pierre, garder les minerais** : posez un trieur de convoyeurs contre le cargo de la foreuse (arrière contre le cargo), puis un connecteur en mode **Éjecter** contre son avant, port dégagé vers l'extérieur. Mettez dans le filtre du trieur la **pierre taillée**, car c'est ce que donne la pierre forée, et aussi, au besoin, la terre, le gravier, la roche profonde taillée… La foreuse remplit le cargo, le trieur en retire la pierre taillée et le connecteur la détruit : les minerais restent au cargo. La foreuse pousse directement dans les cargos ; le trieur doit donc tirer d'un cargo, du côté de son arrière (voir [Conteneurs et convoyeurs](#6-conteneurs-et-convoyeurs) et [Amarrer : le connecteur](#amarrer--le-connecteur-p8)).
- **Protections** : un outil agit au nom du propriétaire du vaisseau (ou du joueur qui l'a posé dans le monde) ; les mods de protection (claims) et la protection du point d'apparition sont consultés comme pour lui, et revus au moins une fois par seconde tant qu'il travaille. Protection des vaisseaux active, la soudeuse ne touche qu'aux vaisseaux de son équipage ; la meuleuse démonte aussi ceux des autres, mais le contenu d'un conteneur d'un autre joueur tombe au sol au lieu d'entrer dans vos cargos. En multijoueur, un outil **sans propriétaire** (vaisseau assemblé par commande) ne travaille pas hors de sa grille : foreuse et meuleuse s'arrêtent, la soudeuse ne répare que son propre vaisseau (état « Arrêté : sans propriétaire »).

### Plans et projecteur (P9)

Un **plan** garde la forme d'un vaisseau (ses blocs et leur orientation, sans contenu ni réglages) ; un **projecteur** en montre
l'hologramme, que les soudeuses construisent.

- **Fabriquer un plan vierge** : à l'établi, 3 papiers et 1 ordinateur (sans forme). Renommez-le à l'enclume pour nommer le plan.
- **Capturer un vaisseau** : plan vierge en main, clic droit en visant un bloc de la coque (pas un bloc qui a son propre clic, comme
  un poste ou un projecteur). Il faut pouvoir modifier ce vaisseau (protection des vaisseaux active : son équipage) ; 4 096 blocs au
  plus, répartis sur 256 sections de 16 × 16 × 16 au plus (un vaisseau très étiré est refusé ; réglages du serveur
  `blueprints.max_blocks` et `blueprints.max_sections`), 32 plans par joueur. Le plan est enregistré **sur le serveur** et l'objet, devenu brillant, n'en porte que la référence : on
  peut le copier, le donner, le perdre, le plan reste dans la bibliothèque (`/spacecraft blueprint list`).
- **Rotors, charnières et pistons** : le plan garde aussi ce qu'ils portent, 32 parties mobiles au plus, comptées dans les blocs et les
  sections. Elles sont enregistrées au repos (rotor à 0°, charnière à plat, piston rentré). Le chat dit combien sont copiées et ce qui est
  laissé de côté : bras d'un autre joueur, hors de la zone chargée, plan trop gros… Un vaisseau amarré n'est jamais copié. Viser un bras ne
  copie que lui et ce qu'il porte. Le projecteur construit ces parties, et l'impression en créatif les pose (voir plus bas).
- **Projeter** : posez un **projecteur** (catégorie « utilitaires » de la palette ; 10 kW) sur une grille alimentée, puis clic droit
  dessus avec le plan écrit : il en garde une copie (même si le plan est supprimé ensuite). Clic droit à main vide : son écran
  (décalage par axe, ±5 avec Maj ; quarts de tour autour de X, Y, Z ; marche/arrêt ; « Retirer le plan ») et le bilan : construits,
  à souder, à construire, sans appui, mauvais blocs, blocs en trop, blocs vanilla. L'hologramme apparaît à moins de 64 blocs.
- **Alignement** : si le plan contient un projecteur, ce projecteur du plan se pose sur le vrai, dans la même orientation. Capturez
  donc un vaisseau qui porte un projecteur, chargez le plan dans **ce même** projecteur : l'hologramme coïncide avec le vaisseau et
  montre exactement ce qui lui manque (réparation), même en vol. Sans projecteur au plan, l'hologramme est posé au-dessus du
  projecteur ; réglez le décalage.
- **Couleurs** : bleu, à construire (une case voisine est occupée) ; bleu pâle, en attente d'appui (elle viendra avec ses voisines :
  pas de squelette flottant) ; gris, bloc vanilla (à poser à la main) ; **rouge**, un autre bloc (ou le même mal orienté) occupe la
  case ; arêtes **orange**, bloc en trop dans la zone du plan. Les blocs déjà construits disparaissent de l'hologramme.
- **Construire à la soudeuse à main** : visez une case bleue (contour blanc, panneau « Projection » à droite du réticule : bloc prévu,
  première unité, blocs restants) et tenez le clic droit : le squelette est posé avec la première unité de votre inventaire (en
  créatif, le bloc complet), puis soudé comme d'habitude.
- **Construire ce que porte une articulation** : tant que sa **tête** manque, ce que porte un rotor, une charnière ou un piston se montre
  en gris, à sa place au repos, et ne se vise pas. Soudez la base : la case de la tête devient bleue, et se demande avec l'une ou l'autre
  soudeuse pour une plaque d'acier. Une tête détachée restée en face est rattachée, sans rien prendre. La tête vient aussi d'elle-même si
  des plaques d'acier arrivent à la base par convoyeur, ou par le bouton « Ajouter la tête » de ses réglages. Dès qu'elle est là,
  l'hologramme passe dessus et la suit quand elle bouge. Il se construit comme le reste, avec les deux soudeuses, et ainsi de suite pour
  une articulation posée sur une autre. En attendant, l'écran du projecteur et le panneau « Projection » disent « 2 parties attendent
  leur tête », et leurs blocs comptent dans ce qui reste. Si un bloc du bras entrait dans un mur, dans un autre
  vaisseau ou dans sa propre base, la soudeuse refuse (« Place prise ») et ne prend rien : bougez l'articulation. Ces blocs vont dans le
  vaisseau de la tête : il faut avoir le droit de le modifier.
- **Couche par couche** : pour suivre le plan étage par étage, soudeuse à main tenue, **Page ↑** et **Page ↓** montrent la couche du
  dessus ou du dessous, **Début** passe de tout l'hologramme à une seule couche, puis à toutes les couches jusqu'à elle. Mêmes
  réglages dans l'écran du projecteur, rangée « Couches » (±5 avec Maj). La couche 1 est la plus basse ; à bord, les couches suivent
  les ponts du vaisseau. Le panneau « Projection » donne la couche et ce qu'il y reste à construire. Un bloc à plusieurs cases est
  montré en entier avec sa case la plus basse. Un bras compte dans les couches comme s'il était au repos : le faire tourner n'y change
  rien. Une couche masquée ne se vise pas : la soudeuse à main ne construit que ce que vous voyez. Les **soudeuses de vaisseau** aussi ne construisent que les couches montrées : remettez « Tout » pour qu'elles fassent le reste.
  Un bloc déjà commencé se soude et se répare toujours, même dans une couche masquée.
  Le réglage est celui du projecteur, **commun à tous** : quand un équipier change de couche, elle change pour tout le monde, y compris
  pour ceux qui arrivent ensuite. Peut la changer qui peut construire avec ce projecteur : son propriétaire, son équipe ou son groupe.
  Il est sauvegardé, et gardé quand la base devient un vaisseau, quand le vaisseau se casse en deux ou change de dimension. Un autre
  plan, le plan retiré, ou un vaisseau posé (ou fusionné) couché sur le côté ou à l'envers, le remet à « Tout ».
- **Construire à la soudeuse de vaisseau** : ses squelettes et soudures viennent des cargos. Sa sphère de travail est petite :
  alignez plusieurs soudeuses en « mur » face à la projection, ou faites passer la projection devant elles. Les protections sont
  celles de ses soudures (claims, vaisseaux d'autrui).
- **Taille des vaisseaux** : sur un vaisseau à sa taille maximale (16 384 blocs par défaut, réglage `ships.max_blocks`), les poses
  sont refusées : objet de bloc, outil de construction, soudeuse à main ou de vaisseau sur une projection (« Vaisseau à sa taille
  maximale », rien n'est consommé ; un bloc à plusieurs cases compte toutes ses cases ; une soudeuse de vaisseau continue de souder
  les squelettes à sa portée). Souder un squelette déjà posé, meuler, casser et scinder restent permis. Seule exception : les
  rideaux des volets de hangar, jusqu'à 12 cases par volet, se déploient à la fermeture même au-delà de la limite ; une fusion peut
  donc être acceptée volets ouverts et refusée volets fermés. La limite vaut pour chaque vaisseau à part : une sous-grille (tête
  de rotor, de charnière ou de piston) ou un vaisseau amarré a sa propre taille.
- **Logique** : propriétés « blocs restants », « mauvais blocs » et « projection achevée » pour un contrôleur d'événements ou un
  programme (par exemple couper les soudeuses quand c'est fini : voir les exemples du bloc programmable).
- **Imprimer un plan (créatif)** : `/spacecraft blueprint print` fait apparaître d'un coup le vaisseau du plan écrit tenu en main
  principale, devant vous (deux cases libres entre vos pieds et le vaisseau, centré, bas du vaisseau à la hauteur de vos pieds).
  `print hand <position> [<rotation>]` le pose sur une case d'appui (couche du bas juste au-dessus, centrée) ; `print <plan> …`
  prend un plan de la bibliothèque du serveur, désigné comme pour `load`. Rotation : `none`, `clockwise_90`, `180`,
  `counterclockwise_90`. Le vaisseau imprimé est **complet** (tous les blocs soudés, intégrité pleine), **vide** (cargos, batteries,
  réservoirs et réacteurs vides), **à vous**, nommé comme le plan. Ce que portent les rotors, charnières et pistons est imprimé aussi,
  au repos (angle nul, piston rentré) et relié à sa base ; le chat dit combien de parties. Le tout compte pour **un seul** vaisseau dans
  votre limite. Une base que le plan laisse sans rien reçoit une tête nue. Rien n'est pris dans l'inventaire.
  - Il faut être **en mode créatif**, opérateur ou non ; survie, aventure et spectateur sont refusés, même pour un opérateur. Seul
    un joueur qui tape la commande imprime : ni console, ni bloc de commande, ni **aucune fonction** (pas même `/function` lancé
    par vous, ni une récompense de progrès) ; avec `/execute as`, c'est le joueur qui l'a tapé qui imprime (son mode, sa main, sa
    limite ; il est le propriétaire). Vos droits sont les vôtres : une source élevée ne donne ni les plans des autres ni
    l'exemption du délai.
  - Plans permis : les vôtres et les plans partagés ; un opérateur, tous. Le plan d'un autre joueur répond « Aucun plan », comme
    s'il n'existait pas ; une copie protégée de l'hôtel des ventes ne s'imprime jamais, même pour un opérateur. Le **projecteur**
    suit la même règle pour un joueur en créatif (ni le plan d'un autre, sauf opérateur, ni une copie protégée), au chargement et
    à chaque case soudée : un plan chargé en survie ne se soude pas gratuitement en créatif (« vous ne pouvez pas bâtir ce
    plan ») ; rien ne change en survie (l'acheteur d'une copie protégée la projette et la soude comme avant).
  - **Près de vous** (sauf opérateur) : le vaisseau apparaît dans votre dimension, le bord le plus proche de sa boîte à 32 blocs
    au plus de vous et aucune de ses parties à plus de 160 blocs ; il peut être aussi grand que les réglages le permettent. Le
    plan doit être **d'un seul tenant** (chaque partie mobile aussi) et tenir dans une boîte de 64 × 64 × 64 cases ; avec des parties
    mobiles, c'est la somme de leurs boîtes qui compte. Il est refusé si deux de ses parties se chevauchent au repos.
  - **Rien n'est jamais écrasé** : toute la boîte du vaisseau et celle de chaque partie mobile, creux compris, et la case de chaque
    tête nue doivent être libres (aucun bloc solide, aucun autre vaisseau, aucune créature, joueur, objet au sol ou véhicule) ; si vous êtes
    vous-même dans la zone, le message le dit ; sinon « place occupée », sans détail (un opérateur apprend ce qui gêne : vaisseau, entité nommée, position
    du bloc). La position d'une zone protégée n'est donnée qu'à 64 blocs au plus de vous, sinon « une zone protégée gêne ».
    Refusé aussi : hors de la hauteur ou de la bordure du monde, chunk non chargé, zone protégée
    (point d'apparition, mods de protection : jugée comme une vraie pose, casse et clic droit avec un bloc en main), à moins de
    32 blocs de la Terre dans l'espace.
  - Votre limite de vaisseaux s'applique (le créatif n'en est pas exempté), ainsi que `ships.max_blocks` et `blueprints.max_blocks`
    / `blueprints.max_sections`. **Délais** (pas pour un opérateur) : une seconde après chaque essai dont le plan est trouvé, même
    refusé, cinq après une impression réussie ; une impression par tick au plus, même pour un opérateur. Dans l'espace, les
    positions sont en Y local, comme toutes les commandes. Chaque impression est écrite au journal du serveur, ainsi que les refus
    d'accès et les essais d'une fonction (refusés en silence).

### Rotors, charnières et pistons (P9)

- **Poser une base** (onglet « mécanique » de la palette) dans le monde ou à bord : sa face avant est la face cliquée. Une fois soudée jusqu'au fonctionnement (et en marche), elle fait apparaître sa **tête** devant elle si la case est libre, payée par une plaque d'acier prise sur le réseau de convoyeurs de la base (en créatif, la tête est complète et gratuite). On soude la tête, puis on construit dessus : tout ce qui touche la tête forme une **sous-grille**, un vaisseau à part, emporté par l'articulation.
- **Rotor** : rotation libre autour de l'axe de la face avant, 30 tr/min au plus. **Charnière** : rotation de −90° à +90° autour d'un axe transverse. **Piston** : coulisse de 0 à 10 blocs, 5 m/s au plus ; le tube se dessine entre la base et la tête.
- **Réglages** (clic droit accroupi, main vide, écran paginé `<` `>`) : vitesse, ou cible à atteindre, limites basse et haute, effort (en % du couple ou de la force maximale), verrou, tête automatique. La ligne d'état dit ce que fait l'articulation (au repos, en mouvement, en butée, bloquée, surchargée…), en rouge quand elle est empêchée.
- **Automatiser** : minuteries, contrôleurs d'événements, boutons, barre d'outils d'un poste, terminal (K) et bloc programmable (exemple « Tourelle » plus haut) proposent les actions marche/arrêt, « Inverser », « Verrouiller », « Augmenter / Diminuer la vitesse », « Régler la vitesse » (tr/min ou m/s), « Régler la cible » (degrés ou blocs), « Attacher / Détacher la tête ». Un contrôleur d'événements lit l'angle en degrés (ou l'extension en mètres), la vitesse, « verrouillée », « attachée », « bloquée » : par exemple, arrêter un rotor à 90°. Le terminal liste les blocs de la base et de toute la sous-grille (la tête et ce qui est construit dessus font partie de la même construction), avec l'angle de chaque articulation.
- **Ressources** : rotors, charnières et pistons font passer l'énergie, les objets et les gaz entre la base et la tête (objets et gaz : base fonctionnelle et tête soudée, comme un tube de convoyeur). Un cargo, un réservoir ou une machine de la sous-grille est dans le même réseau de convoyeurs que ceux de la base : reliez la base à vos cargos par des convoyeurs (sur une face autre que l'avant) et la tête à ce qui est construit dessus.
- **Foreuse sur un bras** : une foreuse de vaisseau posée sur une tête de piston ou de rotor creuse devant elle ; l'articulation, arrêtée par la roche, avance à mesure que la foreuse la dégage, une tranche de 3 × 3 entière à la fois (le tunnel reste carré). Le butin passe par l'articulation jusqu'aux cargos reliés à la base (ou à ceux de la sous-grille).
- **Plans** : le plan du vaisseau de la base garde aussi les têtes et ce qu'elles portent. Construite par les soudeuses, la base refait sa tête elle-même ; l'hologramme de ce que la tête porte apparaît alors dessus et se construit (voir [Plans et projecteur](#plans-et-projecteur-p9)). Une soudeuse qui vise la case bleue de la tête la demande à la base, puis la finit.
- 32 articulations au plus par groupe (réglage serveur) : au-delà, la tête est refusée (« Tête refusée : trop d'articulations dans le groupe »).
- L'articulation **s'arrête** devant un obstacle (terrain, autre vaisseau, joueur debout sur une autre partie) : elle ne pousse rien. Trop chargée, elle refuse de lever, mais tient toujours en place. Verrouillée, sans énergie ou à l'arrêt, elle est rigide.
- **Plug rétractable** : un connecteur posé sur la tête d'un piston s'amarre à celui d'une base au sol ou d'une station ancrée. Sortez le piston jusqu'à ce que les ports se touchent : un vaisseau libre recule un peu pendant la sortie, il faut donc sortir le piston un peu plus que l'écart. Le HUD du poste affiche « connecteur prêt » : verrouillez avec la touche P du poste (elle vaut aussi pour les connecteurs des têtes ; l'action de grille « Verrouiller/déverrouiller » d'un bouton ou d'un programme, non : visez alors le connecteur de la tête), par un clic droit sur le connecteur de la tête, ou par son verrouillage automatique. La tête reste alors fixée à la base et le piston reste commandable : le rentrer tire le vaisseau jusqu'à la base. P déverrouille ensuite la tête avec le reste du vaisseau, s'il n'y a plus rien de prêt (sinon P verrouille d'abord ce qui l'est). Ne posez pas le vaisseau sur ses trains pendant la manœuvre : au sol, le sol arrête le piston (« Bloquée ») ; sur une station, des trains verrouillés ferment une boucle et le piston ne bouge plus (« En conflit (boucle) »). P libère alors tout, trains et tête, et les trains, toujours posés, ne se reverrouillent pas. Un piston posé dans le monde dont la tête est verrouillée sur une station ancrée tient la tête entre deux points fixes : il ne bouge pas (« En conflit (boucle) »).
- Sur un vaisseau en vol, une sous-grille qui tourne fait **tourner la coque en sens inverse**, comme dans Space Engineers (moment cinétique conservé). Un joueur debout sur une tête qui tourne reste à sa place.
- L'énergie traverse l'articulation (la tête est alimentée par la base), ainsi que les objets et les gaz une fois la tête soudée. Meuler la base libère la tête ; une tête libre bien alignée devant une base se **rattache** (action `attach`, ou automatiquement) ; celle d'une charnière se rattache aussi pliée, et garde son angle. Pour qu'une tête détachée reste libre, coupez d'abord la tête automatique de sa base. Une tête déjà reliée à la construction de la base reste libre, et aucune autre n'apparaît à sa place (« Tête refusée : déjà reliée à cette construction ») : reliée au vaisseau de la base par un connecteur, un train d'atterrissage, une plaque magnétique ou une autre articulation, directement ou par un vaisseau tiers amarré au vôtre, ou bien fixée au monde ou à une station ancrée alors que la base l'est aussi (posée dans le monde, ou sur un vaisseau amarré au monde ou ancré). Libérez d'abord ce lien. Tout survit à une sauvegarde, à une scission et à un passage en orbite.

### Armes (P9)

Quatre blocs de la catégorie « Armes » de la palette : la **gatling**, le **lance-missiles**, la **tourelle gatling** et la
**tourelle lance-missiles**. Ils se posent comme les outils de vaisseau : sur l'avant de la coque, bouche vers l'extérieur (les
tourelles, socle contre un sol, un mur ou un plafond). Reliez-les aux **conteneurs cargo** de la grille, d'où viennent les
munitions : la gatling par toutes ses faces sauf la bouche, le lance-missiles par le bloc du fond, les tourelles par le bas du socle.

- **Sur un serveur, les armes sont coupées par défaut.** Elles tirent en solo, mais pas sur un serveur dédié ni dans une partie
  ouverte au réseau local : l'arme affiche « Armes désactivées sur ce serveur » et ne consomme rien. Un administrateur les active
  par `/spacecraft weapons mode on` (`off` : coupées partout ; `auto` : le défaut). Le réglage est gardé avec le monde ;
  `/spacecraft weapons` affiche l'état et les règles ci-dessous, `/spacecraft weapons reset` revient aux défauts.
- **Armes coupées, les autres joueurs et leurs biens sont épargnés** (multijoueur) : les chocs, l'éperonnage, les flammes des propulseurs et les
  explosions de réacteurs, de réservoirs ou de lance-missiles n'abîment plus le vaisseau ni la base d'un joueur qui n'est pas un
  allié (même groupe ou équipe) du responsable, et « Attaquer » du pilote automatique est refusé (une attaque en cours s'arrête).
  Ils ne blessent ni ne repoussent plus ce joueur non plus, à pied comme à bord, même si le PvP est permis. Le responsable et son
  équipage restent blessés par leurs propres accidents, et chacun, coque comprise, par sa propre vitesse : foncer dans le vaisseau
  garé d'un autre fait aussi mal qu'un mur, et un vaisseau à peine poussé qui s'écrase ensuite s'écrase à son compte. Lancé par une
  poussée, même sans choc, il est traité comme éperonné ; un joueur à pied projeté par une coque est épargné aussi par le mur où elle
  l'envoie. Le vaisseau du responsable encaisse le choc comme d'habitude ; ses biens, ceux de ses alliés, les épaves sans
  propriétaire et le terrain s'abîment comme avant, et un opérateur n'est pas limité. Dans une base, un bloc fonctionnel est à son poseur ; l'armure est épargnée dès qu'un joueur à épargner a posé un bloc fonctionnel de la
  construction, **même face au propriétaire de la base** : si un joueur hors de votre équipe a posé une batterie chez vous, votre
  vaisseau n'abîme plus votre propre armure en la heurtant (la meuleuse marche toujours). Des blocs d'armure seuls, sans aucun bloc
  fonctionnel, ne sont à personne et ne sont pas épargnés. Les wagonnets, les bateaux et les cadres, qui n'ont pas de propriétaire,
  restent destructibles (les protections de zone les gardent). Un vaisseau éperonné est épargné par ce qu'il heurte ensuite, à
  sa propre vitesse près, pendant **5 secondes s'il est piloté**, **10 secondes s'il vole sur sa lancée**, pas plus ; ensuite, il
  s'abîme de nouveau, explosions de ses propres réservoirs comprises. Un vaisseau remorqué épargné passe son choc à celui
  qui le remorque ; saisi par un autre équipage puis lâché en vol, il est traité comme s'il venait d'être éperonné par son remorqueur.
- **Armes coupées, l'écrasement sous une coque épargne aussi les autres joueurs** (multijoueur) : coincé sous le vaisseau d'un joueur qui n'est
  pas votre allié (même groupe ou équipe), à pied ou en selle, vous ne perdez pas de vie ; au bout de trois secondes, le serveur vous
  pose à côté, de votre côté du vaisseau, s'il y a une place libre. Votre propre vaisseau, celui d'un allié ou une épave sans
  propriétaire vous étouffent comme en solo. Pour des vaisseaux amarrés ou reliés entre eux, c'est celui qui conduit l'ensemble qui
  compte, pas le propriétaire de chaque morceau.
- **Règles** (`/spacecraft weapons rule <règle> true|false`, administrateurs) :

  | Règle | Défaut | Effet |
  |---|---|---|
  | `damage_ships` | vrai | Les armes abîment les blocs de vaisseau et de station. |
  | `damage_players` | vrai | Elles blessent les joueurs, si la règle de jeu `pvp` le permet aussi. |
  | `friendly_fire` | vrai | Elles touchent aussi l'équipage du tireur (lui-même, son équipe) et ses vaisseaux. |
  | `damage_terrain` | faux | Le souffle d'un missile casse en plus le terrain comme une TNT (les missiles abîment déjà les blocs vanilla selon leur dureté, voir « Ce qui est touché »). |
  | `turrets_target_players` | faux | Les tourelles peuvent viser les joueurs (hors équipage). |
  | `turrets_target_ships` | faux | Les tourelles peuvent viser les vaisseaux. |
  | `damage_passive_entities` | faux | En multijoueur, les armes blessent aussi les animaux, villageois et porte-armures (en solo, toujours). Les mods de protection sont consultés à la position de la créature. |

  Règle de jeu vanilla : `/gamerule spacecraft:weapon_block_damage false` empêche les armes d'abîmer les blocs vanilla (terrain,
  constructions, blocs vanilla à bord des vaisseaux) ; les blocs du mod restent soumis à `damage_ships`. Elle ne couvre pas les
  chocs : un vaisseau qui s'écrase use ses blocs vanilla embarqués quelle que soit la règle.

- **Munitions** (assembleur, hors kit de survie) : **caisse de munitions de gatling** (100 coups ; 4 fer, 1 nickel, 2 poudre de
  magnésium, 3 s) et **missile** (6 fer, 2 nickel, 1 silicium, 4 poudre de magnésium, 1 platine, 6 s). Une arme garde deux objets
  d'avance, tirés des cargos toutes les demi-secondes ; on ne la charge pas à la main. Démontée, elle rend ses objets entiers (la
  caisse entamée est perdue).
- **Gatling** : 10 coups par seconde, balles à 400 m/s, portée 400 m, légère dispersion. Une balle retire 30 points d'intégrité
  (une armure légère cède au 7e coup, en 0,6 s ; une armure lourde en 2,1 s) et 2 cœurs à une créature. Contre les blocs vanilla :
  verre 0,1 s, terre 0,2 s, pierre 0,8 s, planches et pierre taillée 1,1 s, coffre 1,4 s, ardoise des abîmes 1,6 s, bloc de fer
  2,8 s ; l'obsidienne, l'obsidienne pleureuse et le coffre de l'Ender cèdent comme la pierre de l'End (1,6 s). **À bord d'un
  vaisseau**, un bloc vanilla ne protège jamais mieux que l'armure du mod : il encaisse au plus 180 points (réglage
  `vanilla_blocks.ship_max_points`), moins s'il est plus léger qu'une armure légère (laine : 36). Planche, pierre ou bloc de fer
  embarqués cèdent ainsi à la 6e balle (0,5 s), juste avant l'armure légère. La tourelle tire les mêmes balles.
- **Lance-missiles** : un missile par seconde, lancé à 50 m/s plus la vitesse du vaisseau, qui accélère jusqu'à 200 m/s, portée
  800 m. Explosion de 4 blocs de rayon : 500 points au centre, moins en s'éloignant, et 10 cœurs au centre. Le bloc touché reçoit
  ≈ 400 points : terre, pierre et planches cèdent au premier missile, l'ardoise des abîmes au deuxième, l'obsidienne au neuvième ;
  la terre cède jusqu'à 3 blocs du centre, la pierre jusqu'à 2. À bord, tout bloc vanilla touché cède au premier missile (180 points
  au plus).
- **Tirer depuis le poste** : rangez les armes dans un groupe (terminal, K), mettez « Équiper » sur ce groupe dans la barre
  d'outils du poste, appuyez sur son chiffre, puis **tenez le clic gauche**. Les armes fixes tirent droit devant elles : orientez le
  vaisseau. Le HUD du pilote ajoute la ligne « Armes » (coups disponibles, tir, sans munitions, désactivées). Le tir ne fait pas
  reculer le vaisseau.
- **Autres façons de tirer** : « Tir continu » dans l'écran de l'arme (clic droit à main vide), ou les actions « Tirer »,
  « Cesser le tir », « Tir marche/arrêt » et « Tirer un coup » d'une minuterie, d'un capteur, d'un contrôleur d'événements, d'un
  bouton ou de la barre d'outils. Propriétés pour la logique : coups, tire, a une cible, état. Un **programme** lit les mêmes
  propriétés et lance les mêmes actions (exemple « Salve » plus haut). Si le serveur a désactivé les armes, ces actions sont
  refusées sans rien changer (cesser le tir reste permis) et l'arme affiche « Armes désactivées sur ce serveur » même au repos.
- **Sur une articulation** : une arme posée sur la tête d'un rotor ou d'une charnière tourne avec elle et tire dans la direction
  où la tête l'oriente : des gatlings sur un rotor orienté par un programme (exemple « Tourelle » plus haut) font une tourelle
  maison.
- **Plans** : les armes sont des blocs constructibles comme les autres ; un plan les garde (orientation comprise, sans munitions)
  et les soudeuses les reconstruisent depuis la projection.
- **Tourelle gatling** : alimentée (2 kW) et chargée en munitions de gatling, elle vise seule les **monstres** à portée (sauf les endermen, qui esquivent tout projectile), anticipe
  leur mouvement et compense celui de son vaisseau en vol. Elle ne tire jamais à travers une coque, la sienne comprise : placez-la
  à découvert ; un bloc collé devant elle bloque le tir. Joueurs (jamais son équipage) et vaisseaux
  seulement si la règle du serveur **et** la case de la tourelle (« Viser les joueurs », « Viser les vaisseaux ») le permettent.
  Animaux, villageois et porte-armures sont ignorés.
  - **Laisser les mobs** : dans l'écran de la tourelle (clic droit à main vide, ou depuis le menu K), mettez « **Viser les mobs** » sur
    Non. Elle lâche aussitôt le monstre qu'elle suivait et garde ses munitions pour les joueurs et les vaisseaux, si vous les avez
    permis. Un missile déjà parti finit sa course, et une balle perdue peut encore toucher un monstre. Actif par défaut ; vos tourelles
    déjà posées ne changent pas. « Appliquer à tous » le donne à toutes les tourelles du même type de la grille. « Viser les vaisseaux »
    est sur la seconde page des réglages (« > »).
  - **Vers le bas** : elle fait 3 × 3 × 3 blocs et son canon s'abaisse de 43°, celui de la tourelle lance-missiles de 58° (10° pour
    les anciens modèles d'une case). Un monstre arrivé au pied est tiré, même petit. Trop bas pour être visé au milieu, il est visé au
    haut du corps ; hors d'atteinte, il ne retient pas la tourelle si une autre cible peut être touchée.
  - **Portée** : 96 m par défaut, réglable de **16 à 1 000 m** dans son écran (clic droit à main vide) : boutons − et + par 10 m
    (Maj : 100 m), ou tapez la valeur dans la case (au mètre près) puis Entrée. C'est aussi la distance que parcourent ses
    balles : une tourelle réglée à 300 m ne touche rien au-delà de 300 m. Une tourelle posée avant ce réglage garde sa portée.
  - **Précision à longue distance** : les balles mettent 2,5 s à franchir 1 000 m (400 m/s). La tourelle vise exactement le
    point où sera une cible qui garde son cap, mais la dispersion de la gatling (cône de 0,6°) ouvre un disque de 2,6 m de rayon
    à 250 m et de 10,5 m à 1 000 m : un monstre à 1 000 m ne prend qu'une balle sur 200 environ (une sur deux à 100 m, une sur
    douze à 250 m) et un monstre qui change de direction pendant le vol n'est presque jamais touché ; un vaisseau, plus gros et
    qui vole droit, reste une bonne cible (un vaisseau de 10 m de côté à 1 000 m prend environ une balle sur trois).
  - **Limite** : la tourelle ne voit que ce que le serveur a chargé. Une cible au-delà de la distance de vue du serveur autour
    des joueurs (10 chunks, 160 m, sur un serveur par défaut ; votre distance d'affichage en solo) est introuvable, et une cible
    dont la ligne de tir traverse une zone non chargée est considérée masquée. La tourelle elle-même ne fonctionne que près d'un
    joueur (distance de simulation) ou d'un vaisseau en vol. Les traceurs ne sont envoyés qu'aux joueurs à moins de 128 m de la
    tourelle.
- **Tourelle lance-missiles** : même socle et mêmes réglages que la tourelle gatling, mais une tête en caisson à **six tubes**
  qui lance les **missiles** du lance-missiles (un par seconde, mêmes dégâts), tirés des cargos reliés. Alimentée (5 kW), elle
  vise seule les monstres (sauf les endermen, ou aucun si « Viser les mobs » est sur Non), et joueurs ou vaisseaux selon les mêmes cases et règles du serveur ; jamais son équipage ni les
  vaisseaux de son équipe, jamais à travers une coque (la sienne comprise). Construction : 6 plaques d'acier, 4 composants de
  construction, 2 grilles métalliques, 2 grands tubes, 4 moteurs, 2 ordinateurs (1 062 points, fonctionnelle à 862), 3 t.
  - **Portée** : 800 m par défaut, réglable de **16 à 2 000 m** dans son écran (case de saisie, ou − et + par 10 m, Maj : 100 m).
    Ses missiles s'éteignent sans exploser au bout de la portée réglée (10 s de vol à 2 000 m).
  - **Visée et guidage** : la tourelle vise le point où sera la cible en tenant compte de l'accélération du missile (50 m/s plus
    la vitesse de son vaisseau, puis jusqu'à 200 m/s), et chaque missile reste **verrouillé** sur sa cible : il corrige sa course
    de 6° par seconde au plus vers ce point. Mesuré : 6 missiles sur 6 au but contre un vaisseau de 3 m à 500, 1 000 et 2 000 m,
    immobile ou montant à 10 m/s ; sans guidage, la seule dispersion (0,2°) n'en laisserait passer qu'un sur cinq à 1 000 m et un
    sur quinze à 2 000 m. Un vaisseau qui manœuvre fort (≈ 8 m/s² soutenus) peut encore esquiver de loin ; un missile qui dépasse
    sa cible, ou dont la cible disparaît, file tout droit jusqu'au bout de sa portée.
  - **Salve dosée** : contre une créature, pas plus de missiles en vol qu'il n'en faut pour la tuer (un seul contre un zombie,
    au lieu de dix avant que le premier n'arrive à 2 000 m) ; contre un vaisseau, elle tire à pleine cadence.
  - **Chargée, elle explose** si elle est détruite, comme le lance-missiles (ses missiles partent dans l'explosion).
  - **Limite** : comme la tourelle gatling, elle ne voit que les chunks chargés ; ses missiles volent dans tout ce qui est chargé
    (même hors de la distance de simulation) et disparaissent sans exploser au bord d'une zone non chargée. À 2 000 m, tout le
    trajet doit donc être chargé (grande distance d'affichage, chunks forcés, ou vaisseaux en vol qui tiennent les leurs).
- **Ce qui est touché** : tous les blocs, dans le monde comme à bord des vaisseaux.
  - **Blocs du mod** (armures, fenêtres, convoyeurs, réacteurs, batteries, propulseurs, postes, cargos…) : les balles et les
    missiles retirent leur intégrité comme un choc (paliers abîmés ; à 0, le bloc est détruit et ne laisse qu'environ 30 % de ses
    composants, plus le contenu d'un cargo ; un vaisseau coupé en deux se scinde). Un réservoir d'hydrogène plein ou un
    lance-missiles (ou une tourelle lance-missiles) chargé qui cède **explose** (comme dans un crash) et son contenu part avec lui.
  - **Blocs vanilla** (et blocs simples d'autres mods) : ils encaissent un nombre de points tiré de leur dureté (le temps qu'il
    faut pour les casser à la main ; à bord, 180 au plus) : les dégâts s'accumulent et des **fissures** apparaissent (aussi sur les
    blocs vanilla d'un vaisseau). L'usure est gardée : **à bord, elle ne se répare jamais** (elle suit le vaisseau à la sauvegarde,
    à la scission, à la fusion, d'une dimension à l'autre et au désassemblage) ; **dans le monde**, le bloc se répare lentement,
    entièrement en une heure de jeu après 3 s sans coup (réglage `vanilla_blocks.world_recovery_seconds`), et l'usure est gardée
    avec le chunk. Pour réparer un bloc usé, on le remplace : un autre bloc, posé ou poussé par un piston, repart neuf (une porte
    ouverte ou fermée garde son usure). Épuisé, il se casse comme miné à la main sans outil : il lâche son butin (pierre → pierre
    taillée, verre → rien) et le contenu d'un coffre ou d'un tonneau, mais jamais d'expérience (minerais). Bedrock, barrière,
    portails et cadre de l'End, blocs de commande, ardoise renforcée et fluides sont intouchables. Un joueur qui arrive près d'un
    vaisseau voit ses fissures, les 256 plus marquées, reçues en quelques ticks ; elles ne se dessinent qu'à moins de 48 blocs. Dans
    le monde, le client efface une fissure au bout de 20 s, et elle revient au coup suivant.
  - Une arme ne touche jamais sa propre construction (son vaisseau et ce qui y est amarré, ou sa propre grille au sol), ni, sans tir
    ami, son équipage et les vaisseaux de son équipe. Le vaisseau d'un autre joueur est abîmé même protégé (la propriété protège
    le contenu, pas la coque). Les blocs posés au sol relèvent des seules protections du monde : un joueur
    peut abîmer sa propre base s'il tire dessus. Les mods de protection (claims), le mode aventure et la protection du point
    d'apparition sont consultés au nom du pilote (sinon du propriétaire du vaisseau ou du joueur qui a posé l'arme). En
    multijoueur, une arme sans propriétaire (vaisseau assemblé par commande) ni pilote n'abîme rien. Une créature abattue par une
    tourelle ou une arme sans pilote ne donne ni l'expérience ni le butin réservés aux mises à mort par un joueur.
- **Traceurs** : chaque balle est un trait lumineux, coupé au premier obstacle ; impacts en étincelles, missiles avec leur traînée.
- **Drones-missiles** : le mod n'a pas d'ogive. Un drone qui s'écrase en portant au nez un réservoir d'hydrogène plein ou un
  réacteur allumé chargé d'uranium sert de missile, guidé par une caméra (voir
  [Drones-missiles](#drones-missiles-sans-ogive)).

### Bouclier

Un **générateur de bouclier** posé sur un vaisseau encaisse les coups à la place de la coque. Il se pose coupé : clic droit pour ouvrir son
écran et l'allumer. Il lui faut 60 secondes pour se charger.

- **Réserve** : 4 000 points d'arme, plus 10 par bloc du vaisseau. Il consomme 300 kW + 1 kW par bloc pendant la charge, puis 20 kW + 0,4 kW par bloc.
- **Ce qu'il arrête** : les tirs, les flammes des propulseurs d'un autre vaisseau, les explosions et les chocs subis par la coque. Au-dessus de la
  moitié de sa réserve, il arrête tout ; en dessous, de moins en moins.
- **Vidé, il cède** et ne repart que 20 secondes plus tard. Chaque coup retarde aussi la charge de 4 secondes.
- **Ce qu'il n'arrête pas** : les joueurs et les créatures, qui passent au travers, les outils (meuleuse, foreuse), et l'explosion d'un bloc du
  vaisseau lui-même. L'équipage n'est pas protégé, seule la coque l'est. Les autres vaisseaux passent aussi : seul le choc est amorti.
- **Un seul par vaisseau** : un deuxième générateur attend son tour. Il couvre aussi ce que portent vos rotors, charnières et pistons ; un vaisseau
  amarré garde le sien. Sur une base au sol, il ne fait rien.
- **Au poste** : sa réserve s'affiche avec les jauges du vaisseau. Sa coque ne se voit que quand on la touche, avec des fissures quand elle faiblit.

### Désassembler

Le désassemblage reconvertit le vaisseau en blocs du monde, à sa position actuelle :

- son orientation est ramenée à la plus proche des 24 orientations alignées sur les axes ;
- le contenu des blocs est restauré ;
- les blocs posés appartiennent au propriétaire du vaisseau (à défaut, au joueur qui désassemble) : ses minuteries, outils et armes
  continuent d'agir en son nom ;
- l'opération est atomique : soit elle réussit entièrement, soit rien n'est modifié.

Pour désassembler : clic droit **accroupi** avec le convertisseur de grille, en visant un bloc du vaisseau à portée. Un opérateur peut aussi utiliser `/spacecraft ship disassemble nearest`.

Le désassemblage est refusé dans les cas suivants :

| Cas | Message affiché |
|---|---|
| Le vaisseau bouge encore (plus de 0,5 m/s ou de 0,05 rad/s) | « Le vaisseau doit d'abord être à l'arrêt » |
| Un bloc ne peut pas être posé dans l'orientation obtenue : vaisseau basculé qui porte un escalier, ou un four dont l'avant pointerait vers le haut ou le bas | « … redressez d'abord le vaisseau » |
| Un emplacement est occupé par un bloc non remplaçable ou par un bloc à contenu | « Emplacement occupé ou hors du monde » |
| Un emplacement est hors des limites du monde (au-dessus de la hauteur maximale de construction, par exemple) ou hors de la bordure | « Emplacement occupé ou hors du monde » |
| Une source de fluide gêne | « Une source de fluide gêne » |
| Une créature ou un joueur se trouverait dans un bloc posé | « … gêne en … » |
| Une partie de la zone n'est pas active, ou le joueur n'a pas le droit d'y construire | message correspondant |

### États d'un vaisseau

`/spacecraft ship info` affiche l'état du vaisseau :

| État | Signification |
|---|---|
| éveillé | Le vaisseau est simulé. |
| endormi | Le vaisseau est au repos et n'est plus calculé. Une force, un changement de ses blocs ou du terrain qui le touche le réveille. |
| garé | Un patin touche le sol, ou le vaisseau a été garé par commande. Sa position est figée. |
| ancré (station) | Le vaisseau a une masse infinie et n'est jamais simulé (`/spacecraft ship anchor`). |
| gelé | Un chunk sur sa route n'est pas chargé. Il attend, en conservant sa vitesse. |

Tant qu'il bouge ou qu'il est piloté, un vaisseau garde chargés les chunks autour de lui (rayon de 2 chunks). Il est invulnérable : les explosions et `/kill` sont sans effet sur lui. Seule la commande `/spacecraft ship delete` le supprime.

---

## Commande à distance et caméra

Comme dans Space Engineers, deux blocs servent à piloter un vaisseau sans y être assis et à voir loin : la **commande à distance**
et la **caméra**. Un vaisseau qui porte une commande à distance est un **drone**. Avec une caméra, il devient aussi un missile.

### Les deux blocs

| Bloc | Rôle | Énergie | Masse | Composants |
|---|---|---|---|---|
| Commande à distance | Poste sans siège : on pilote son vaisseau de loin. Même barre d'outils que le poste de pilotage. Clic droit : l'écran du pilote automatique. | 2 kW | 140 kg | plaque intérieure ×3, composant de construction ×3, moteur, ordinateur ×5, plaque intérieure |
| Caméra | Montre la vue devant sa lentille, balaie au loin et verrouille des cibles pour les drones. Clic droit : sa charge de balayage et son dernier balayage. | 0,5 kW | 70 kg | plaque d'acier, verre pare-balles, ordinateur ×2, plaque d'acier |

- Les deux ne marchent qu'avec toutes leurs pièces soudées, en marche et alimentées. Accroupi, le clic droit ouvre l'écran générique
  (nom, groupes, marche/arrêt).
- **Commande à distance** : posez-la comme le poste de pilotage, l'avant dans la direction de votre regard. Son avant et son haut
  sont ceux du drone quand vous le pilotez à distance et quand le pilote automatique vole.
- **Caméra** : elle se fixe contre la face cliquée, la lentille vers l'extérieur. **Elle n'est jamais étanche** : elle ne remplit
  pas son cube. Fixez-la **sur** la coque, contre un bloc d'armure, jamais **à la place** d'un bloc de coque : une pièce fermée
  par une caméra fuit.

### Prendre les commandes d'un drone

1. Debout, **sans viser de bloc**, appuyez sur **K** : l'écran « Commandes à distance » s'ouvre sur l'onglet « Drones ». Assis à un
   poste, K ouvre le terminal du vaisseau : son bouton « Commandes à distance » mène au même écran.
2. La liste montre les drones à votre portée, du plus proche au plus loin : nom du drone (et de sa commande), distance, portée de
   l'antenne qui vous relie, barre de signal et état (« chargé », ou « hors zone » pour un drone dont la zone n'est pas chargée).
3. **« Prendre les commandes »** pour un drone chargé ; **« Joindre »** pour un drone hors zone : le serveur le charge
   (« Liaison… »), puis vous donne la main. S'il a plusieurs commandes à distance, choisissez-en une dans la liste qui revient.
4. Le chat confirme : « Commande à distance de X : vous avez la main ».

Votre corps doit être **debout hors d'un vaisseau** ou **assis à un poste** (d'une station ou d'un autre vaisseau). En marchant à
bord d'un vaisseau, c'est refusé ; assis à bord du drone lui-même aussi (pilotez-le depuis votre poste). Personne ne doit être
assis aux commandes du drone, ni le commander déjà à distance.

**Portée d'antenne.** Une **antenne active** (en marche, alimentée, entièrement soudée) **de la construction du drone** doit vous
atteindre : la distance de **votre corps** à cette antenne ne dépasse pas sa portée, réglée dans son écran (**2 km au plus**).

- Vous n'avez pas besoin d'antenne. La mesure part toujours de votre corps, jamais du drone.
- **Pas de relais** : l'antenne de votre vaisseau, d'une autre station ou d'un autre drone ne compte pas. Seule compte une antenne
  du drone, ou d'une construction qui lui est amarrée (un drone posé sur une station est relié par l'antenne de la station). Un
  drone qui vole doit donc porter sa propre antenne.
- **Seules les antennes de votre équipage relient** : l'antenne d'un autre joueur amarré à votre station n'est pas un relais. Un
  opérateur passe par n'importe quelle antenne de la construction.

**Droits.** En multijoueur, seuls l'équipage du propriétaire du drone (son groupe ou son équipe) et les opérateurs le prennent en
main. Un drone sans propriétaire (assemblé par commande) ne se commande pas à distance. Un drone que vous n'avez pas le droit de
commander n'apparaît pas dans la liste, pas même son nom. En solo, rien n'est restreint.

**Pendant la session :**

- Vous voyez depuis la commande à distance, jusqu'à la portée de l'antenne, et vous pilotez avec les touches habituelles :
  déplacements, roulis, souris, amortisseurs (Z), verrouillage (P), frein à main, barres d'outils du drone (1 à 9, Ctrl + 1 à 6) et gâchette. F5
  tourne autour du drone. Vous entendez les sons autour du drone.
- Un panneau en haut de l'écran donne « À DISTANCE : nom du drone », le signal, la portée et la distance de l'antenne ; le HUD du
  vaisseau est celui du drone.
- **K** ouvre le terminal du drone, sans aucun inventaire : ni cargo ni machine ne s'ouvrent à distance.
- **Votre corps reste sur place**, chargé et vulnérable. Il ne bouge plus, ne frappe, ne casse, n'utilise et ne lâche rien, et
  personne ne peut le pousser. **Depuis le drone, en première personne, vous ne le voyez pas** même s'il est dans le champ ; en
  F5, et pour les autres joueurs, il est bien là.

**Fin de la session.** **Maj** rend la main (ou le bouton « Rendre la main » de l'écran) ; assis, ce Maj ne vous fait pas
descendre de votre siège. La session finit aussi, avec un message dans le chat, si :

- votre corps est blessé ou tué, vous vous déconnectez, vous changez de dimension ou passez en spectateur ;
- plus aucune antenne ne vous relie (signal perdu) ;
- la commande à distance ne marche plus (cassée, éteinte, sans énergie) ou le drone disparaît ;
- le drone sort de votre distance de vue (réglage `remote.far_view` à 0), ou reste plus de 2 secondes figé hors des chunks que le
  serveur fait tourner (même message : sorti de votre distance de vue) ;
- vous perdez le droit de piloter le drone ;
- quelqu'un s'assoit aux commandes du drone ;
- votre corps est déplacé (de plus d'un bloc), quitte son siège, monte sur quelque chose ou se retrouve à marcher à bord d'un
  vaisseau ;
- vous prenez la main d'un autre drone ;
- la commande à distance est désactivée sur le serveur, ou le serveur s'arrête.

### Pilote automatique

Le clic droit sur la commande à distance ouvre l'écran « Pilote automatique » (réservé à qui peut régler le bloc).

- **Points** : 32 au plus. « Ajouter des coordonnées » accepte `x y z`, `x,y,z` ou un point au format de Space Engineers
  `GPS:nom:x:y:z:` (celui des [points GPS personnels](#points-gps-personnels)) ; le champ « GPS » ajoute un de vos points
  personnels de la même dimension. Les flèches ↑ ↓ déplacent un point, × le retire, « Vider » efface la liste.
- Un point doit être dans la dimension du drone, à |x| et |z| ≤ 30 000 000, à 8 blocs au moins du fond et du plafond du monde
  (dans l'Overworld, sous l'altitude d'orbite). Dans l'espace, tapez le **Y global**, comme pour les points GPS : un point d'une
  autre tranche est refusé.
- **Modes** : « Aller simple » (jusqu'au dernier point, puis arrêt), « Aller-retour » (retour au premier point par le même
  chemin, puis arrêt), « Patrouille » (boucle sans fin).
- **Vitesse max** : de 1 m/s à la vitesse maximale des vaisseaux (100 m/s) ; 20 m/s par défaut.
- **« Engager »** lance le vol, **« Couper »** l'arrête. Le drone accélère, freine à temps et s'arrête à 2 m du point (sous
  0,5 m/s) avant de passer au suivant ; au bout du parcours, ses amortisseurs s'allument. En gravité, il vole à plat : le haut de
  sa commande vers le ciel, l'avant vers le point. Dans l'espace, il tourne son avant vers le point.
- Il se coupe, et le dit dans le chat à qui l'a engagé, si : le pilote du drone touche une commande de déplacement ou bascule les
  amortisseurs ; la commande est éteinte, abîmée ou sans énergie ; le drone est amarré à une station, ou entraîné par un autre
  vaisseau du groupe amarré qui le pilote ; il passe en orbite ; une autre commande du drone est engagée ; la poussée ne suffit pas
  pendant une seconde (pas assez vers le haut contre son poids, ou aucun propulseur pour freiner vers le point : un drone qui ne
  pourrait pas s'arrêter ne part pas).
- Un drone sous pilote automatique garde sa zone chargée tant qu'un joueur de son équipage est connecté dans la même dimension, à
  2 km au plus (réglable). Sinon il se décharge comme un vaisseau inoccupé, et repart quand on revient.
- Le pilote automatique marche aussi sans session : depuis la barre d'outils d'un poste, une minuterie, un bouton ou un programme
  (actions « Pilote automatique en marche / arrêté / marche-arrêt », modes, « Régler la vitesse maximale », « Ajouter un
  point », « Vider les points », « Aller à »). Un serveur limite le nombre de pilotes automatiques engagés à la fois par
  propriétaire (8 par défaut).

### Caméras : voir, zoomer, verrouiller

- **Regarder** : assis à un poste ou aux commandes d'un drone, **`]`** ouvre la première caméra de la construction, puis passe à la
  suivante ; **`[`** à la précédente (sur un clavier AZERTY : **`$`** et **`^`**). Après la dernière, on revient à la vue normale ;
  **Maj** ferme aussi la vue. L'action « Vue de la caméra » d'une barre d'outils fait de même.
- **Zoom** à la molette, de ×1 à ×20 en 10 crans ; chaque caméra repart à ×1. La vue est toujours à la première personne. Assis
  aux commandes, vous pilotez toujours, la souris ralentie par le zoom.
- Le panneau « CAMÉRA : nom » donne la charge de balayage, la cible verrouillée et le zoom.
- **Charge de balayage** : comme dans Space Engineers, une caméra en marche et alimentée accumule de la portée, 2 000 m par
  seconde, jusqu'à 2 000 m (réglable). Chaque balayage dépense la longueur balayée.
- **Verrouiller (R)**, dans une vue de caméra : un balayage droit devant, sur toute la charge et 2 km au plus. Le vaisseau ou le
  bloc touché est verrouillé (« Cible verrouillée : vaisseau à 850 m ») ; une créature ou un joueur ne se verrouille pas, un
  joueur hors de votre équipage n'est pas nommé, et la caméra ne voit pas un joueur invisible hors de son équipage. Le
  verrou est copié dans les commandes à distance que vous pouvez commander : celles de la construction de la caméra et celles
  d'où vous regardez (poste ou drone), 64 au plus, les plus proches d'abord.
- Un verrou dure **60 s** ; chaque balayage qui retouche la cible le renouvelle. Il est perdu si la cible passe à plus de 2 km,
  change de dimension ou disparaît.

### Caméras liées par antenne

Vous pouvez aussi regarder par les caméras de **vos autres stations et vaisseaux**, sans y être assis, même debout.

- Onglet **« Caméras »** de l'écran des commandes à distance (K sans bloc visé, ou bouton « Caméras » du terminal) : d'abord les
  caméras de votre construction (poste ou drone), puis celles des autres constructions dont une antenne vous atteint, de la plus
  proche à la plus lointaine (64 caméras et 16 constructions au plus). **« Regarder »** ouvre la vue ; `]` et `[` parcourent
  ensuite cette liste.
- Même règle que pour les drones : une antenne active de la construction de la caméra doit atteindre votre corps, sans relais,
  et seules les antennes de votre équipage relient. Une caméra sans propriétaire ne se regarde pas à distance en multijoueur.
- **Station hors zone** : une seule ligne, désignée par son antenne. **« Joindre »** la charge, puis ses caméras apparaissent (pour
  une grande station, seulement celles des chunks chargés autour de l'antenne). Un vaisseau hors zone n'est pas listé.
- La vue et le verrouillage seulement : ni terminal, ni barre d'outils, ni inventaire de l'autre construction. Votre corps reste
  immobile ; assis aux commandes, votre vaisseau n'est plus piloté pendant la vue (amortisseurs tenus).
- Passer d'une construction à une autre demande une seconde d'attente.
- Autour de la caméra, la zone est chargée **sans être simulée** : créatures et machines y restent immobiles (une caméra ne sert pas
  de ferme à distance). **Stations figées** : une station dont aucun chunk n'est simulé ne brûle plus de combustible et ses
  batteries ne se vident ni ne se chargent, comme les blocs vanilla ; son antenne et ses caméras gardent leur dernier état. Dans un
  monde sauvé avec la 0.2.0, ce dernier état n'existe pas encore : celui d'une station figée est inconnu tant qu'elle n'a pas été
  jointe ni simulée de nouveau (son antenne ne relie pas) ; la jointure le résout une fois, puis il est gardé comme les autres.
- La vue finit si plus aucune antenne ne vous relie, si la caméra est cassée, éteinte ou sans énergie, si vous perdez vos droits,
  si votre corps est blessé ou si la session de drone d'où vous regardiez finit.

### Drones-missiles (sans ogive)

Le mod **n'a pas d'ogive**. Un missile est un drone qui s'écrase en portant un bloc qui explose quand un choc le détruit :

- un **réservoir d'hydrogène** rempli à plus de 5 % (plein, il explose comme une TNT) ;
- un **réacteur allumé et chargé d'uranium** (règle de jeu `spacecraft:reactor_explosions`, vraie par défaut).

**Mettez-le au nez**, là où le drone touche en premier. Mesuré : lancé à 100 m/s contre un vaisseau ou un mur d'armure lourde, le
réservoir du nez explose au point d'impact. **Un réservoir caché derrière de l'armure lourde n'explose pas** : l'armure encaisse
le choc et le volatil est gâché. À 10 m/s, le réservoir du nez tient : il faut de la vitesse.

**Guider le missile :**

1. Regardez par une caméra (celle du drone, de votre poste ou d'une station liée) et visez la cible.
2. **R** : la cible est verrouillée et copiée dans la commande à distance du drone.
3. **« Attaquer »** (bouton de l'écran du pilote automatique, actif seulement avec une cible valable, ou action « Attaquer la
   cible verrouillée » d'une barre d'outils, d'un bouton ou d'un programme).

Le drone passe en mode **« Cible »** : il vise le point où il croisera la cible (il tient compte de la vitesse d'un vaisseau),
ne freine jamais et fonce jusqu'au choc, à sa vitesse max. On peut aussi le piloter soi-même jusqu'à la cible.

- **Refus** : aucune cible ou verrou expiré, vaisseau disparu, cible dans une autre dimension, à plus de 2 km ou hors de la zone
  chargée (« verrouillez-le de nouveau de plus près »), cible qui fait partie de la construction du drone, ou grille de votre
  équipage quand le tir ami est coupé (`friendly_fire`). L'attaque est aussi refusée quand les armes sont désactivées sur le serveur
  (`/spacecraft weapons mode` ; le défaut en multijoueur) ; le vol vers des points, le retour et l'arrêt restent permis. La cible est
  rejugée chaque seconde pendant l'attaque. En solo, armes coupées ou non, « Attaquer » reste permis, comme les dégâts des chocs.
- **Fin de l'attaque** : quand la cible ne vaut plus (perdue, verrou expiré faute de nouveau balayage, à plus de 2 km, devenue
  alliée avec le tir ami coupé), l'attaque s'arrête, la raison est dite dans le chat et les amortisseurs se rallument ; « Couper »
  ou « Oublier la cible » l'arrêtent aussi. Le drone retrouve son mode de parcours : « Engager » reprend les points là où ils en
  étaient.

### Programmes

Un [bloc programmable](#programmer--le-bloc-programmable-p9) lit et commande la commande à distance et la caméra de **sa
construction** : propriétés `autopilot`, `has_target`, `scan_hit`…, actions `goto`, `attack`, `scan`, `lock`… (liste complète
dans la section du bloc programmable). Il ne voit jamais une caméra liée par antenne ni un autre drone, et ne prend jamais la main :
`take_control` et `view` sont réservées aux joueurs.

---

## Multijoueur : casser oui, fouiller non

En multijoueur (serveur dédié ou partie ouverte au réseau local ; réglage de la protection des vaisseaux), comme dans Space
Engineers :

- **Casser : tout le monde.** Tout joueur peut casser et abîmer les blocs des autres, vaisseaux (même protégés) et stations, blocs
  du mod et blocs vanilla : à la main, à la meuleuse, aux armes, en éperonnant, à la TNT. Seules les protections du monde
  comptent : zone du point d'apparition, bordure, mode aventure, mods de protection (claims), règles de jeu. Les armes, les
  éperonnages et les explosions des blocs volatils épargnent un vaisseau allié (même joueur, même groupe ou équipe) quand le tir ami est coupé (`/spacecraft weapons rule friendly_fire false`) ; il est actif par défaut.
  **Serveur coopératif** : `/gamerule spacecraft:break_others_property false` réserve de nouveau la casse d'un vaisseau à son
  équipage et aux opérateurs (main, meuleuses, armes, éperonnage, explosions) ; les stations se protègent par un mod de
  protection. Sans cette règle, tant que les armes sont coupées sur le serveur (le défaut), les chocs, les flammes et les explosions
  épargnent déjà les joueurs non alliés, leurs vaisseaux et leurs bases (voir [Armes](#armes-p9)).
- **S'asseoir demande de voir le siège** : un siège, un poste ou une cabine derrière un mur, une vitre ou un vaisseau ne se prend pas de
  l'extérieur, à bord d'un vaisseau comme dans une station ; par une porte ouverte, si.
- **Déplacement en apesanteur contrôlé par le serveur** : un gain de vitesse que rien n'explique (ni jetpack, ni poussée, ni contact) est
  refusé et le joueur garde sa vitesse d'avant. Avec un mod qui déplace le joueur sans passer par le serveur (un grappin par exemple),
  coupez ce contrôle : `/gamerule spacecraft:zero_gravity_movement_check false` (actif par défaut, gardé avec le monde ; les contrôles
  de Minecraft ne changent pas).
- **Fouiller : le propriétaire, son groupe (ou son équipe), les opérateurs.** Le propriétaire d'un bloc est celui du vaisseau à bord, sinon le
  joueur qui l'a posé. Les autres ne peuvent ni ouvrir ni lire : cargos, machines, réacteurs, réservoirs (bouteilles comprises),
  salle médicale, écrans de réglage, terminal de grille (touche K), portes coulissantes, moteurs à hydrogène, bouches
  d'aération, panneaux solaires, et les conteneurs vanilla posés par un joueur (coffres, tonneaux, boîtes de shulker, fours,
  alambics, entonnoirs, distributeurs, droppers, pupitres, bibliothèques sculptées…). Un message le dit : « Ce conteneur
  appartient à X et à son groupe ». Un coffre posé contre celui d'un autre joueur reste simple (pas de double coffre entre
  équipes). Assis au poste d'un autre, on ne respire pas son oxygène, on ne recharge pas sa combinaison et le HUD ne montre ni
  ses réservoirs ni ses munitions. Le coffre de l'Ender reste personnel.
- **À distance : l'équipage seulement.** Prendre la main d'un drone et regarder par une caméra liée par antenne sont réservés à
  l'équipage du propriétaire et aux opérateurs ; un drone ou une caméra sans propriétaire ne se commande pas à distance. Rien
  d'une construction d'autrui n'est listé, pas même son nom (sauf à un opérateur), et l'antenne d'un autre joueur ne vous relie
  jamais. Un opérateur, lui, est relié par n'importe quelle antenne et voit les caméras et les drones de tout le monde. Aucun
  inventaire ne s'ouvre à distance (voir [Commande à distance et caméra](#commande-à-distance-et-caméra)).
- **Le seul moyen de connaître le contenu d'un conteneur qui n'est pas le vôtre est de le détruire** : son contenu tombe au sol
  (à la main, à la meuleuse — qui ne l'avale pas —, aux armes, par un crash ou une explosion).
- **Pas de contournement** : un entonnoir ou un wagonnet-entonnoir d'un autre joueur placé sous votre coffre n'aspire rien ; vos
  machines et convoyeurs n'échangent qu'avec les conteneurs de votre équipe, même si quelqu'un colle ses tubes à votre base ; un
  connecteur verrouillé avec un vaisseau d'une autre équipe ne fait passer ni objets ni gaz ; un trieur de convoyeurs ne prend et
  ne remplit que les conteneurs de son équipe, et seul son équipage règle son filtre (clic, terminal, boutons de l'écran,
  action `filter_clear` d'un bloc d'un autre joueur : tout est refusé) ; assembler la station de quelqu'un
  d'autre en vaisseau est refusé ; les golems de cuivre ne touchent pas aux conteneurs possédés.
- **Publics** : les conteneurs générés (donjons, villages), ceux posés avant cette règle et les vaisseaux assemblés par commande
  n'ont pas de propriétaire : tout le monde peut les ouvrir. Un entonnoir posé avant cette règle est public lui aussi : il n'aspire
  plus rien d'un coffre possédé, reposez-le.
- **Groupe** : l'onglet « Groupe » de l'inventaire crée un groupe et invite ses amis, sans être opérateur (voir
  [Groupes](#groupes-et-points-gps-personnels)) ; entre membres, rien n'est restreint. Les équipes vanilla des opérateurs
  (`/team add <équipe>` puis `/team join <équipe> <joueur>`) restent des alliances.
- En solo, rien ne change. Limites connues (comparateur, distributeurs activés par la redstone d'un autre, gaz d'un réservoir
  collé à une station, wagonnets à coffre, tuyaux d'autres mods) : `docs/OWNERSHIP.md`.

## Groupes et points GPS personnels

L'inventaire (touche E ou I) a trois onglets au-dessus de son panneau : **Inventaire**, **GPS** et **Groupe** (en créatif,
au-dessus des onglets créatifs). Une pastille rouge compte les invitations reçues (Groupe) et les points GPS reçus (GPS). Les
écrans GPS et Groupe ne mettent pas le jeu en pause ; Échap, E ou I les ferment (sauf pendant la saisie d'un texte). Deux
raccourcis facultatifs les ouvrent directement : « Écran des points GPS » et « Écran du groupe », **non assignés** par défaut
(Options > Commandes > Touches > SpaceCraft). Passer de l'inventaire à un autre onglet range la grille d'artisanat 2 × 2
et l'objet tenu dans l'inventaire, comme en le fermant. Les écrans GPS et Groupe ont l'aspect du terminal de grille (touche K) :
panneau acier, titres et onglets ambre, listes sombres ; l'avis de la dernière action s'affiche en bas, en vert (fait) ou en
rouge (refusé). Un texte trop long pour sa place (nom de point, de groupe) s'affiche en entier dans une infobulle.

### Groupes

Un groupe rend ses membres **alliés pour tout le mod** : conteneurs, terminal, vaisseaux, convoyeurs, connecteurs, armes et
tir ami (voir [Multijoueur](#multijoueur--casser-oui-fouiller-non)). Aucune permission d'opérateur n'est nécessaire.

- **Créer** : onglet Groupe, nom de 3 à 24 caractères, « Créer » (un groupe par joueur ; une création toutes les 30 s).
- **Inviter** (chef seulement) : un pseudo saisi, ou un joueur en ligne choisi dans la liste. L'invité reçoit un message
  cliquable « **[Accepter] [Refuser]** » et une pastille sur l'onglet ; hors ligne, il est prévenu à sa connexion. Une invitation
  expire au bout de **72 heures** ; un refus empêche de réinviter le même joueur pendant 10 minutes. Au plus 16 invitations en
  attente par groupe, 8 reçues par joueur, **5 membres** par défaut (réglable jusqu'à 32, voir [Réglages du serveur](#réglages-du-serveur-spacecraft-config)). Baisser une limite n'exclut personne : un groupe déjà plus grand garde tous ses membres, mais ne recrute plus avant d'être repassé sous la limite.
- **Gérer** (chef seulement) : exclure, **bannir** (un banni ne peut plus être invité ; 64 au plus), lever un bannissement,
  nommer un autre chef, annuler une invitation.
- **Quitter** : chacun ; si le chef part, le membre le plus ancien devient chef ; le dernier qui part dissout le groupe.
  **Dissoudre** (chef, avec confirmation).
- **Effet immédiat** : un exclu perd l'accès dès le tick suivant (un écran de cargo ouvert se ferme).
- **Tir ami** : les membres ne se blessent pas (armes du mod, coups et flèches vanilla) tant que la règle d'armes
  `friendly_fire` est fausse. **Elle est vraie par défaut** : les armes et les missiles du tireur touchent alors aussi lui-même et son
  équipage, les flammes de propulseurs brûlent l'équipage et les vaisseaux alliés amarrés, un éperonnage abîme aussi un vaisseau
  allié, et un réservoir qui explose abîme les vaisseaux alliés (le réacteur le faisait déjà). Les tourelles ne visent jamais leur
  équipage : le tir ami ne règle que les dégâts. Pour retrouver l'ancien comportement : `/spacecraft weapons rule friendly_fire false`
  (les équipes de groupes suivent la règle).
- **Équipes d'opérateur** : une équipe `/team` existante reste une alliance ; ses membres ne peuvent ni créer ni rejoindre un
  groupe (l'onglet la montre en lecture seule) ; un opérateur la convertit par `/spacecraft group adopt <équipe> <chef>`.
  `/team` fait foi : un joueur retiré de l'équipe d'un groupe par un opérateur en sort en 5 s au plus ; un pseudo ajouté y entre
  en 5 s au plus s'il désigne un joueur connecté ou déjà venu sur le serveur (pseudo exact, casse comprise ; un groupe
  au plafond absolu de 32 membres le refuse et le pseudo est retiré de l'équipe ; la limite réglée `factions.max_members` ne vaut que pour
  les invitations des joueurs, et l'adoption d'une équipe d'opérateur n'est bornée que par ce plafond). Dissoudre un groupe converti rend l'équipe à l'opérateur.
- Un changement de pseudo ne casse pas l'alliance : les groupes retiennent les joueurs par leur UUID. Si un autre joueur prend
  l'ancien pseudo d'un membre, il n'hérite de rien : l'entrée est retirée de l'équipe à sa connexion, et le membre la retrouve
  sous son nouveau pseudo à la sienne.
- En solo, les groupes existent mais ne changent rien (la protection est inactive).

### Réglages du serveur (`/spacecraft config`)

Réglages gardés avec le monde (`data/spacecraft/server_config.dat`), appliqués tout de suite et remis aux défauts pour un autre
monde. `/spacecraft config` (opérateurs) les liste avec valeur, défaut et bornes ; `/spacecraft config <réglage>` en montre un ;
`/spacecraft config <réglage> <valeur>` et `/spacecraft config reset [<réglage>]` (administrateurs) les changent. Une valeur hors
bornes ou un réglage inconnu est refusé sans rien changer. Un opérateur de niveau 2 qui tente un changement reçoit un refus de
permission. Famille « factions » (groupes) :

| Réglage | Défaut | Bornes |
|---|---|---|
| `factions.max_members` | 5 | 1 à 32 |
| `factions.max_pending_invites` | 16 | 1 à 16 |
| `factions.max_received_invites` | 8 | 1 à 8 |
| `factions.max_banned` | 64 | 0 à 64 |
| `factions.invite_hours` | 72 | 1 à 720 |
| `factions.decline_cooldown_minutes` | 10 | 0 à 1440 |

Baisser `factions.invite_hours` ne raccourcit pas les invitations déjà envoyées (leur échéance est fixée à l'envoi). Un réglage
inconnu du fichier (écrit par une autre version du mod) est ignoré à la lecture, avec un avertissement dans le journal, et oublié à la
prochaine écriture du fichier.

Famille « vaisseaux » :

| Réglage | Défaut | Bornes |
|---|---|---|
| `ships.default_limit` | 0 (pas de limite) | 0 à 1000 |
| `ships.max_assembly_blocks` | 4096 | 1 à 32768 |
| `ships.max_blocks` | 16384 | 0 (pas de limite) à 1000000 |

`ships.default_limit` est le nombre de vaisseaux et de bases d'un joueur dont le grade ne fixe pas de limite (voir
[Limite de vaisseaux par joueur](#administrateurs--limite-de-vaisseaux-par-joueur)). `ships.max_assembly_blocks` borne un
assemblage (et `ships.max_blocks` aussi, s'il est plus petit) ; `ships.max_blocks` borne la taille d'un vaisseau, fusions et
constructions à bord comprises (pose d'un bloc, outil de construction, soudure d'une projection ; les rideaux des volets de hangar
la dépassent, de 12 cases au plus par volet). Elle vaut pour chaque entité : sous-grilles (têtes de rotors, de charnières et de
pistons) et vaisseaux amarrés comptent chacun à part.

Famille « plans » :

| Réglage | Défaut | Bornes |
|---|---|---|
| `blueprints.max_blocks` | 4096 | 1 à 16384 |
| `blueprints.max_sections` | 256 | 1 à 1024 |

Ils bornent la capture d'un vaisseau, l'enregistrement d'un plan, l'envoi d'un plan depuis le PC d'un joueur (refusé avec la borne
du serveur ; la copie du PC reste), le chargement dans un projecteur, l'aperçu et l'hôtel des ventes. Les bornes hautes sont une
enveloppe fixe : un fichier, un paquet ou un client ne lit jamais plus, quel que soit le réglage (le client ne connaît pas le
réglage du serveur).

Famille « amarrage » :

| Réglage | Défaut | Bornes |
|---|---|---|
| `docking.grab_break_force_kn` | 3000 | 0 (incassable) à 1000000 |
| `connectors.eject_items_per_second` | 1280 | 0 (mode Éjecter désactivé) à 12800 |

Tenue, en kN, de chaque train ou plaque magnétique sur un vaisseau saisi (voir
[Remorquer](#remorquer--saisir-un-vaisseau-p8)) : le pilote du vaisseau saisi s'arrache quand la poussée de ses propulseurs la
dépasse pendant 1 s. Elle s'additionne patin par patin ; 0 rend la prise incassable.

Débit d'un connecteur en mode Éjecter (voir [Amarrer : le connecteur](#amarrer--le-connecteur-p8)), en objets détruits par
seconde, avec une réserve d'une demi-seconde. Le défaut était de 64 en 0.3.0 : un serveur qui n'avait pas touché à ce réglage prend
le nouveau, une autre valeur choisie est gardée. À 0, le mode Éjecter est désactivé : les connecteurs dans ce mode n'éjectent plus rien et le
signalent (« Éjection désactivée sur ce serveur »), le trop-plein attend à bord.

Baisser un réglage de taille ne supprime rien : un vaisseau plus grand reste entier (on peut le souder, le meuler, le casser, il se
scinde normalement, mais il ne grandit plus) ; un plan plus grand reste rangé et un projecteur qui le projette déjà continue, mais
il ne peut plus être chargé, envoyé ni vendu ; relevé, il redevient utilisable sans relecture. À 0 (`ships.max_blocks`), rien ne
limite la taille d'un vaisseau : le coût du serveur (collisions, réseau, sauvegarde) suit alors sa taille, et au-delà de 256 Mio le
contenu d'un vaisseau n'est plus envoyé aux joueurs (il reste invisible, c'est écrit une fois dans le journal). Un vaisseau compact
d'un million de blocs en fait quelques Mio, mais un vaisseau épars d'un seul tenant (quelques blocs dans chaque section de 16 × 16 ×
16 qu'il traverse) atteint cette borne vers 600 000 blocs. Un assemblage au plafond de 32 768 blocs dure au moins 0,1 à 0,3 s sur
le fil du serveur (mesuré sur un cube plein d'armure légère ; plus avec des machines et des inventaires).

Famille « blocs vanilla » :

| Réglage | Défaut | Bornes |
|---|---|---|
| `vanilla_blocks.ship_max_points` | 180 | 1 à 10000 |
| `vanilla_blocks.world_recovery_seconds` | 3600 | 0 (jamais) à 604800 |

`vanilla_blocks.ship_max_points` plafonne les points d'arme d'un bloc vanilla embarqué ; un bloc plus léger qu'une armure légère
(500 kg) en reçoit d'autant moins. À 180, il reste sous l'armure légère (200) : une coque en blocs vanilla ne protège jamais mieux
que l'armure du mod. Le même plafond règle sa résistance aux chocs (5 kJ le point). Le changer vaut tout de suite, pour les blocs
déjà usés aussi (leur usure est une fraction de leur résistance). `vanilla_blocks.world_recovery_seconds` est la durée de
réparation complète d'un bloc vanilla usé du monde, en temps de jeu (elle n'avance pas serveur éteint) ; la changer vaut aussi
pour les usures déjà présentes. À bord, l'usure ne se répare jamais. Au plus 512 blocs usés sont gardés par chunk (les moins usés
partent d'abord).

**Le solo change aussi** : ces règles valent en solo comme sur un serveur. À bord, un bloc vanilla cède plus vite aux armes
qu'avant (6 balles pour une planche au lieu de 12), son usure ne se répare plus, et un vaisseau en blocs vanilla qui s'écrase
s'abîme désormais ; dans le monde, un bloc vanilla abîmé met une heure à se réparer au lieu de 2 s.

Famille « commande à distance » (voir [Commande à distance et caméra](#commande-à-distance-et-caméra)) :

| Réglage | Défaut | Bornes |
|---|---|---|
| `remote.enabled` | 1 | 0 à 1 |
| `remote.far_view` | 1 | 0 à 1 |
| `remote.max_autopilots_per_owner` | 8 | 0 à 256 |
| `remote.autopilot_keep_range` | 2000 | 0 à 30000000 |

`remote.enabled` à 0 refuse toute prise en main d'un drone et met fin aux sessions en cours au tick suivant. `remote.far_view`
à 1 donne la vue déportée jusqu'à la portée de l'antenne ; à 0, le suivi des chunks reste au corps : la prise en main est
refusée au-delà de la distance de vue du joueur, une session finit quand le drone en sort, et une caméra liée ne se voit que dans
cette distance. Le changer ferme ou rouvre la vue déportée des sessions en cours au tick suivant. `remote.max_autopilots_per_owner` compte les pilotes
automatiques engagés à la fois par propriétaire, sur les vaisseaux chargés (drone sans propriétaire : par joueur, ou propriétaire du
bloc, qui l'engage ; engagé par un bloc sans propriétaire, un seau commun à tout le niveau du drone, sous le même plafond) ; à
0, aucun ne s'engage. `remote.autopilot_keep_range` est la distance, en mètres, à laquelle un joueur de l'équipage connecté, dans
la même dimension, garde chargée la zone d'un drone sous pilote automatique ; en multijoueur, un drone sans propriétaire ne la
garde jamais.

Famille « caméras » :

| Réglage | Défaut | Bornes |
|---|---|---|
| `cameras.max_scan_range` | 2000 | 0 à 10000 |
| `cameras.linked_view_radius` | 4 | 0 à 32 |

`cameras.max_scan_range` plafonne la charge de balayage d'une caméra, en mètres (elle monte de 2 000 m par seconde) ; abaissé, il
borne aussitôt la charge ; 0 interdit tout balayage et tout verrouillage. Un balayage ne dépasse jamais 2 km : au-dessus de
2000, la charge sert de réserve pour plusieurs balayages d'affilée. `cameras.linked_view_radius` est le rayon, en chunks, chargé
sans simulation autour d'une caméra liée par antenne, borné par la distance de vue du serveur ; 0 coupe les vues liées (les vues
ouvertes finissent au contrôle suivant).

Famille « bouclier » (voir [Bouclier](#bouclier)) :

| Réglage | Défaut | Bornes |
|---|---|---|
| `shield.points` | 4000 | 1 à 10000000 |
| `shield.points_per_block` | 10 | 0 à 100000 |
| `shield.idle_kw` | 20 | 0 à 1000000 |
| `shield.idle_watts_per_block` | 400 | 0 à 1000000 |
| `shield.charge_kw` | 300 | 0 à 1000000 |
| `shield.charge_watts_per_block` | 1000 | 0 à 1000000 |
| `shield.charge_seconds` | 60 | 1 à 3600 |

Famille « champ de force » (voir [Champ de force](#champ-de-force)) :

| Réglage | Défaut | Bornes |
|---|---|---|
| `force_field.watts_per_block` | 1000 | 0 à 1000000 |
| `force_field.max_side` | 48 | 1 à 64 |
| `force_field.reserve_seconds` | 3 | 0 à 60 |

Famille « terminal » :

| Réglage | Défaut | Bornes |
|---|---|---|
| `terminal.max_blocks` | 1024 | 1 à 4000 |

C'est le nombre de blocs listés dans le menu K, et proposés comme cibles dans les écrans des blocs logiques. Au-delà, l'écran affiche
« liste limitée à N ». La liste est refaite deux fois par seconde pour chaque menu ouvert : plus la limite est haute, plus elle coûte au
serveur, pour les seules constructions qui ont autant de blocs. Un terminal déjà ouvert suit le changement.

### Points GPS personnels

Comme dans Space Engineers, chacun pose ses propres points GPS, sans balise ni antenne. Ils ne sont visibles que de vous.

- **+ Ici** : un point à votre position. **+ XYZ** : un point aux coordonnées saisies (Y global dans l'espace, voir ci-dessous).
  **Coller** : un ou plusieurs points copiés au format de Space Engineers, `GPS:Base:100:64:-20:` ou avec couleur
  `GPS:Base:100:64:-20:#FF75C9F1:` (16 au plus par collage).
- **Modifier** : nom, description, coordonnées, couleur (palette de 16), affichage au HUD ; **Supprimer** ; **Copier** met le
  point dans le presse-papiers au même format, couleur comprise (pour le donner par le chat à un joueur hors de votre groupe).
- **HUD** : chaque point affiché apparaît comme une **pastille ronde** dans sa couleur, avec son nom et sa distance
  (« Base · 850 m ») — les balises restent des losanges ; la touche **N** masque tout. Seuls les 32 points les plus proches
  sont affichés ; dans la liste, la pastille d'un point est pleine s'il est affiché, creuse s'il est masqué, et un clic dessus
  le masque ou l'affiche (une infobulle le rappelle).
- **Vus de l'espace** : un point posé sur Terre (dans l'Overworld, y compris un point gardé d'un partage) apparaît **sur la
  Terre**, depuis toutes les tranches, à l'endroit exact où l'on arrive en redescendant : « Base (Terre) · 12.4 km ». Sa
  pastille est **grisée** quand il est de l'autre côté de la Terre, collée au bord de l'écran hors champ, masquée par **N** et
  **F7** ; caché, sa pastille et son libellé sont aussi à demi transparents (un point gris se distingue ainsi d'un point
  visible). Il compte parmi les 32 points les plus proches, à sa distance réelle. Quand deux libellés se recouvriraient (un point
  à l'aplomb du centre de la Terre et le marqueur « Terre », par exemple), le plus lointain descend d'une ligne (ou s'éloigne du
  bord de l'écran) ; sa pastille ne bouge pas. Pour arriver dessus, entrez dans la Terre avec vos pieds (ou le centre de masse
  du vaisseau) à l'aplomb de la pastille : un bloc d'écart sur le dessus ou une face latérale fait 8 blocs dans l'Overworld,
  16 sous la Terre loin de sa croix centrale ; près d'une arête, c'est la face par laquelle on entre qui décide. **Sous la
  Terre, près de la croix centrale** qui sépare les quatre coins de la carte, un bloc d'écart peut vous faire arriver dans un
  autre coin, ~16 km plus loin (le coin opposé au centre même de la croix) : deux points très éloignés peuvent y avoir des
  pastilles voisines. Avant de descendre, vérifiez « Arrivée ≈ » dans le panneau **Navigation**, qui donne l'arrivée exacte.
  Ni un point à plus de ~24,5 km du point d'apparition (hors de la carte orbitale), ni un point du Nether ou de l'End
  n'apparaît ; les balises et antennes au sol ne se voient pas depuis l'espace.
- **Espace** : les coordonnées sont celles du **Y global** (y local + 4 064 × n dans la tranche n) ; un point est rangé dans la
  tranche qui possède sa hauteur, et il se voit d'une tranche voisine, à travers la frontière ou par la boucle verticale. Une
  hauteur sans tranche est refusée.
- **Partager** (membres d'un groupe) : à tout le groupe ou à un membre précis. Le destinataire reçoit un message cliquable
  « **[Garder] [Refuser]** », une pastille sur l'onglet GPS et un sous-onglet « Reçus » ; garder ajoute une copie à ses points
  (l'auteur d'origine est conservé). Un partage expire au bout de 7 jours ; au plus 10 envois par minute, 32 points en attente.
  Hors de votre groupe, rien ne passe par le réseau : « Copier », puis collez le texte dans le chat.
- Limites : **128 points** par joueur ; noms de 32 caractères, descriptions de 128. Aucune commande, même d'opérateur, ne liste
  les points personnels.

Conception, choix et tests : `docs/SOCIAL_DESIGN.md`.

## Survie spatiale

### La combinaison

Chaque joueur porte une combinaison : une batterie (énergie), une réserve d'**oxygène** de 100 L (10 minutes de respiration) et une réserve d'**hydrogène** de 100 L pour le jetpack. Elle se sauvegarde avec le joueur. **On réapparaît avec une combinaison pleine.**

Le panneau **COMBINAISON**, en haut à gauche, affiche :

- l'énergie, l'O2 et l'H2 (jauges) et la santé ;
- le casque (FERMÉ ou OUVERT) ;
- le jetpack (ACTIF, INACTIF ou À SEC), avec la poussée du moment ;
- les amortisseurs (MARCHE, ARRÊT, ou RELATIFS quand ils suivent un vaisseau) ;
- l'environnement (Respirable, Irrespirable ou Vide), puis, dans une pièce, son état (« Pièce pressurisée 87 % », voir [Pressurisation](#pressurisation)) ;
- la gravité ressentie (g), champ des générateurs compris, à bord d'un vaisseau aussi.

Une jauge passe au rouge sous 10 % et clignote entre 10 et 25 %. Une alerte s'affiche sous le réticule, la plus grave d'abord : asphyxie, oxygène critique, atmosphère irrespirable (casque ouvert), hydrogène épuisé, énergie critique, pièce dépressurisée (dans un air irrespirable), puis jauges basses. Les alertes critiques bipent toutes les 2 secondes.

### Respirer

- **Air respirable** : Overworld jusqu'à y = 600, Nether, End (pour le combat du dragon ; réglable) et dimensions des autres mods. **Irrespirable** : au-dessus de y = 600 et espace.
- **Casque (J).** Il se ferme seul quand vous entrez dans un air irrespirable. Casque fermé, vous respirez la réserve de la combinaison, même dans un air respirable. Si l'oxygène s'épuise dans un air respirable, le casque s'ouvre seul.
- **Asphyxie.** Dans un air irrespirable, casque ouvert ou casque fermé sans oxygène : 2 PV par seconde, mort en 10 secondes environ. L'armure ne protège pas.
- **Sous l'eau**, casque fermé avec de l'oxygène, vous ne vous noyez pas.
- **Au poste de pilotage ou dans une cabine passager**, relié par les convoyeurs aux réservoirs d'oxygène du vaisseau, vous respirez l'oxygène du vaisseau, si vous êtes de son équipage.
- **Dans une pièce pressurisée** (étanche, 50 % d'O2 ou plus), l'air se respire casque ouvert, même dans l'espace : vous respirez l'oxygène de la pièce (une pièce de 75 m³ fait respirer un joueur une douzaine d'heures). Si la pièce fuit ou passe sous 50 %, le casque se ferme seul et la combinaison prend le relais.
- En créatif et en spectateur, rien n'est consommé et rien ne blesse.

### Le jetpack

- **X** l'allume ou l'éteint. Au sol, vous marchez normalement. Dès que vous êtes en l'air (saut, chute, vide), le jetpack vous porte. En apesanteur, il est votre seul moyen de vous déplacer : éteint ou à sec, vous dérivez (voir [Gravité des entités](#gravité-des-entités)). **En apesanteur** (espace, orbite, vaisseau sans gravité), jetpack allumé, il vous porte même au contact d'une surface : on ne marche plus, on s'y pousse (et la poussée est facturée comme en vol).
- **6 axes** : avancer, reculer, gauche et droite (touches de déplacement), monter (Espace), descendre (C). Les axes suivent votre regard horizontal ; en apesanteur, ils suivent tout votre corps (voir ci-dessous).
- **Amortisseurs (Z hors d'un poste).** Sans touche enfoncée, ils arrêtent le mouvement et compensent la gravité : vol stationnaire. Coupés, vous gardez votre vitesse.
- **Performances** : 1,5 fois la gravité normale par axe (48 m/s²), 20 m/s au plus par la poussée (un élan plus grand est conservé).
- **Consommation** : 0,04 L d'hydrogène par tick et par axe à pleine poussée. Un vol stationnaire en 1 g dure environ 3 minutes sur un plein d'hydrogène et 15 minutes sur une charge d'énergie. Le serveur facture toujours le maintien contre la gravité quand vous êtes en l'air, d'après sa propre vérification de ce qui vous porte.
- **À bord d'un vaisseau**, vous volez dans son repère : on peut voler dans un hangar en mouvement, les amortisseurs vous immobilisent par rapport au vaisseau. Vous vous y attachez en entrant dans ses limites (sans contact, à moins de 10 m/s de vitesse relative) et vous vous en détachez en sortant. Devant la porte ouverte d'un vaisseau penché, votre corps s'aligne sur lui dès que vous poussez vers elle, en jetpack comme en vol créatif : visez le milieu de la porte, comme pour un vaisseau droit.
- **Amortisseurs relatifs.** En quittant en jetpack un vaisseau qui bouge, vos amortisseurs suivent ce vaisseau (affichage RELATIFS). Ils redeviennent absolus si vous basculez les amortisseurs ou le jetpack, si vous touchez le sol, si vous vous attachez ailleurs ou si le vaisseau s'éloigne à plus de 128 blocs.
- **Chocs** : en jetpack, ou en dérivant en apesanteur, heurter un bloc, le sol ou la coque d'un vaisseau blesse selon votre vitesse par rapport à ce que vous touchez (pour une coque qui bouge, la vitesse relative), comme dans Space Engineers, mais en plus doux : indemne jusqu'à 12 m/s ; 15 m/s, un demi-cœur ; 20 m/s (pleine vitesse du jetpack, par exemple **C enfoncée jusqu'au sol**), un cœur et demi ; 25 m/s, 2 cœurs et demi ; 30 m/s, 4 cœurs ; 35 m/s, presque 6 cœurs ; 40 m/s, presque 8 cœurs ; mortel à 45 m/s. Au-delà de 20 m/s, l'élan vient d'ailleurs : chute amortisseurs coupés en gravité (on tombe sans freiner), vaisseau quitté en marche, recul d'une explosion, ou, en apesanteur amortisseurs coupés, des poussées sur plusieurs axes tour à tour (le plafond de 20 m/s vaut par direction de poussée : jusqu'à 35 m/s sur trois axes). Seule compte la vitesse vers la surface : frôler un mur ne blesse pas. Le slime annule le choc d'un atterrissage, le foin et le miel le réduisent à 20 %, un lit de moitié. C'est une chute : l'armure ne protège pas, la chute amortie et la protection oui, et rien ne blesse si la règle `fall_damage` est désactivée, ni en créatif ou en spectateur. **Jetpack éteint en gravité, vous êtes un joueur Minecraft ordinaire** : coupé (ou à sec) en l'air, c'est la chute vanilla, comptée depuis l'endroit de la coupure (ou depuis le sommet si vous montiez encore), et une descente rapide compte comme la hauteur qui donne cette vitesse (couper le jetpack juste avant le sol n'efface pas la vitesse) ; les autres dégâts (coups, flèches, feu) arrivent comme d'habitude. Les téléportations, les changements de tranche ou de dimension, la réapparition, l'attache et le détachement d'un vaisseau, la descente d'un siège et le souffle d'une décompression ne blessent pas. Calcul fait par le serveur, d'après les positions qu'il accepte.
- **Touché en vol**, vous ne tombez pas : comme dans Space Engineers, un coup (créature, flèche, explosion, feu, asphyxie, choc, `/damage`) vous pousse seulement, le jetpack reste allumé et les amortisseurs vous arrêtent (un coup de zombie vous déplace d'un peu plus d'un demi-bloc, sans perte d'altitude). Amortisseurs coupés en apesanteur, le recul s'ajoute à votre vitesse et vous dérivez ; en dérive sans jetpack, de même. Jetpack éteint en gravité (ou coupé en vol : vous tombez), le recul est celui de Minecraft.
- Jetpack et élytres sont exclusifs.
- **À court d'hydrogène ou d'énergie**, le jetpack est « À SEC » et vous tombez.
- Le jetpack est accepté par l'anticheat vanilla sur serveur dédié.

#### Orientation libre en apesanteur

En apesanteur (gravité ressentie sous 5 % de la normale : espace, orbite de l'Overworld, vaisseau sans gravité), jetpack allumé et hors d'un poste de pilotage, vous vous orientez librement dans les trois axes, comme dans Space Engineers :
- **Roulis** : A / E en AZERTY (Q / E en QWERTY) vous font tourner autour de votre regard, à 90°/s (tête en bas en 2 s). Ces touches ne jettent plus l'objet en main et n'ouvrent plus l'inventaire : utilisez **I** pour l'inventaire.
- **Souris** : lacet et tangage dans le repère de votre corps, sans butée : vous pouvez passer la tête en bas en regardant vers le bas.
- **Jetpack** : avancer, reculer, les côtés, Espace et C poussent selon les axes de votre corps (tête en bas, Espace vous pousse vers le bas du monde).
- **Caméra et modèle** : la caméra suit le roulis ; votre modèle (troisième personne) et celui des autres joueurs sont inclinés, tournés autour des yeux. La visée et les interactions restent justes tête en bas ; le HUD et les marqueurs GPS suivent.
- **À bord d'un vaisseau**, l'orientation est prise dans le repère du vaisseau : elle tourne avec lui.
- **Dès qu'il y a de la gravité** (planète, champ d'un générateur, gravité de bord), ou si le jetpack s'éteint ou tombe à sec, vous vous redressez en une demi-seconde environ vers le haut du monde (ou du vaisseau), et A / E reprennent leur sens vanilla. Mort, assis à un poste ou en spectateur : retour immédiat.
- Le roulis n'est pas sauvegardé : à la reconnexion, vous repartez du regard enregistré, à l'endroit.

### Gravité des entités

Les joueurs, les créatures, les objets et les projectiles suivent le même profil de gravité que les vaisseaux. Dans l'Overworld, elle est pleine jusqu'à y = 320 et nulle à y = 1 200. Dans l'espace (`spacecraft:space`), c'est l'**apesanteur** : les objets lâchés flottent et aucune chute ne blesse (mais un choc à grande vitesse, si : voir les [chocs](#le-jetpack)). Dans les autres dimensions, y compris celles des autres mods, la gravité vanilla est intacte. Le sable et le gravier gardent leur chute. Un [générateur de gravité](#gravité-artificielle) rend une gravité artificielle dans son champ.

**Sans jetpack en apesanteur, vous dérivez**, comme dans Space Engineers : les touches de déplacement, le saut et le sprint n'ont plus d'effet, et votre vitesse se conserve (pas de frottement dans le vide) jusqu'à ce qu'un bloc vous arrête : au-delà de 12 m/s, ce choc blesse, comme en jetpack (voir le [jetpack](#le-jetpack)). Immobile, vous le restez. Gardez le jetpack chargé (hydrogène et énergie) : à sec loin de toute surface, vous ne pourrez plus vous rapprocher de rien (il reste à attendre l'aide d'un autre joueur ou d'un vaisseau, ou la mort par manque d'oxygène et la réapparition). À bord d'un vaisseau sans gravité, c'est pareil dans le repère du vaisseau ; dans un champ de gravité (planète, générateur), vous marchez normalement.

### Gaz

**Réservoirs.**
- Réservoir d'oxygène : 40 000 L (400 pleins de combinaison). Réservoir d'hydrogène : 100 000 L. Les anciens réservoirs d'une case en contiennent la moitié.
- Clic droit : contenu du réservoir.
- Les réservoirs reliés par un même réseau de convoyeurs (tubes, jonctions, contact direct) forment une **réserve commune**, dans le monde comme à bord.
- Un réservoir cassé perd son contenu.

**Générateur O2/H2.**
- Il électrolyse la glace : glace = 1 unité, glace compactée = 9, glace bleue = 81. Une unité donne 100 L d'oxygène et 200 L d'hydrogène.
- À pleine puissance (120 kW, celle d'une raffinerie), il traite une unité par seconde.
- La glace se met dans son emplacement, par un entonnoir, ou se tire des conteneurs cargo du réseau.
- Il remplit les réservoirs reliés. Ses tampons internes (200 L d'O2, 400 L d'H2) servent quand il n'y a pas de réservoir. Si un seul des deux gaz a encore de la place, l'autre est évacué. Tout plein : il s'arrête.

**Bouteilles** (100 L, à l'assembleur).
- Le générateur O2/H2 a six cases à bouteilles, oxygène ou hydrogène : posez-les (Maj + clic marche aussi), chacune se remplit en une seconde depuis le réseau, même sans électricité. Le générateur doit être allumé.
- Un clic droit sur un réservoir, un générateur ou une salle médicale avec une bouteille en main la remplit aussi, d'un coup.
- Un clic droit dans le vide vide la bouteille dans la combinaison.
- Sous 25 %, la combinaison puise d'elle-même dans les bouteilles de l'inventaire.

**Propulseur à hydrogène.**
- 1,1 MN, soit 1,2 fois un propulseur atmosphérique, dans l'air comme dans le vide.
- Pas d'électricité : il brûle 10 L d'hydrogène par tick à plein régime, en proportion de la commande.
- Il se relie aux réservoirs du vaisseau par toutes ses faces sauf la tuyère. Sans hydrogène, ou relié à rien, il ne pousse pas.

**Moteur à hydrogène.**
- Jusqu'à 500 kW, source à carburant (sollicitée après le solaire). Il brûle 10 L d'hydrogène par tick à pleine puissance, en proportion.
- Clic droit : marche ou arrêt.
- Un générateur O2/H2 à pleine puissance (120 kW) l'alimente : il reste environ 380 kW, et la glace devient le combustible.

### Stations de soin et réapparition

| Station | Soin | Recharge | Gaz | Puissance |
|---|---|---|---|---|
| Salle médicale (et [tenue](#personnaliser-sa-tenue)) | 1 PV/s | +10 % d'énergie par seconde | 2 L/tick depuis le réseau | 50 kW |
| Kit de survie (en plus de ses machines) | 0,5 PV/s | +5 %/s | 1 L/tick, ou électrolyse d'une glace de votre inventaire par seconde si le réseau n'a pas de gaz | 25 kW |
| Poste de pilotage, cabine passager (équipage seulement) | non | +5 %/s | 1 L/tick depuis les réservoirs du vaisseau, et oxygène à respirer | 10 kW par joueur |

- Le soin dure tant que le menu de la station est ouvert, à 3 blocs au plus (sinon « Approchez-vous »). Sans énergie, rien.
- **Point de réapparition.** Utilisez le bouton « Définir comme point de réapparition » de la salle médicale, ou « Réapparition » du kit. Vous réapparaissez devant la face avant de la station : il faut deux blocs libres.
- **À bord d'un vaisseau**, vous réapparaissez attaché au vaisseau, où qu'il soit. S'il est déchargé, vous réapparaissez à sa dernière position connue et restez figé le temps qu'il se charge (20 secondes au plus).
- Le point suit la station quand la base devient un vaisseau, ou quand le vaisseau est reposé.
- Un lit ou une ancre utilisés ensuite reprennent la main. Une station cassée ou sans énergie fait perdre le point de réapparition (un message le signale).

### Personnaliser sa tenue

La salle médicale sert aussi à s'habiller : son bouton **« Personnaliser la tenue »** ouvre l'écran des tenues, et le soin continue pendant ce temps. **Échap** revient à la salle.

- **Pièces** : casque (15 modèles), torse, bras, jambes et bottes (12 séries, chaque côté à part si l'on veut), sac dorsal (12) et jusqu'à **4 accessoires** parmi 14.
- **Couleurs** : une couleur de base et une de détail par pièce, 4 finitions (mat, métal, usé, camo), et « Peindre tout pareil ».
- **Visière** transparente, opaque ou colorée ; **nom ou numéro** de 10 caractères sur le torse et dans le dos ; **lumières**, qui passent à l'orange puis au rouge quand l'oxygène baisse.
- **Mes tenues** : 12 emplacements gardés sur votre ordinateur. **Ctrl+Z** annule la dernière retouche.
- Cliquez sur une partie du corps dans l'aperçu pour aller à sa rubrique ; glissez pour tourner le personnage.
- Le **casque repliable** n'a pas de visière : il se replie plaque par plaque derrière les oreilles. Ses yeux prennent la couleur de la visière, ou restent rouges si elle est transparente.
- En jeu, la visière s'ouvre et se ferme avec votre casque. Les autres joueurs vous voient ainsi, jetpack et cabine compris.
- **En vol au jetpack**, avec ou sans tenue, le corps penche dans le sens du mouvement, se couche dans les virages et tend les jambes pour se poser. En apesanteur, seuls les bras et les jambes bougent. Votre vitesse et vos commandes ne changent pas.
- La tenue ne change que l'apparence : armure et combinaison gardent leurs effets. « Visible : non » rend votre apparence normale, armure comprise.
- La station doit être en marche et alimentée, et vous à 3 blocs au plus : on ne se change pas par le terminal à distance.
- **Vous aviez l'addon SpaceCraft Suit ?** Retirez son jar (les deux ne se lancent pas ensemble). Votre tenue est reprise à votre arrivée et vos tenues gardées aussi. Les porte-scaphandres posés disparaissent : enfilez avant la tenue exposée que vous voulez garder.

### Fabrication

Les six blocs de survie (salle médicale, générateur O2/H2, réservoirs, moteur et propulseur à hydrogène) se **construisent**
à l'outil de construction et à la soudeuse, comme les autres blocs du mod (catégorie « survie » de la palette, sauf le moteur
en « énergie » et le propulseur en « vaisseau ») : voir [Listes de construction](#listes-de-construction). Sous leur seuil
critique, ils ne font rien (pas de soin, de production, de stockage partagé ni de poussée). Les bouteilles, elles, se
fabriquent :

| Objet | Fabrication |
|---|---|
| Bouteille d'oxygène | Assembleur : 3 lingots de fer, nickel, silicium (3 s) |
| Bouteille d'hydrogène | Assembleur : 3 lingots de fer, nickel, cobalt (3 s) |

---

## L'espace

L'espace est au-dessus de la planète : un vide noir traversé par **la Voie lactée** (voir [Le ciel : la Voie lactée](#le-ciel--la-voie-lactée)), fait de **15 tranches empilées** (voir [Tranches de l'espace](#tranches-de-lespace)), sans fond ni plafond (la pile se referme sur elle-même), avec **la Terre** (un cube de 2 km dont la surface est la carte de votre Overworld), **le Soleil**, des **groupes d'astéroïdes** (roche avec gisements, glace) répartis au hasard à toutes les hauteurs (astéroïdes seuls, petits amas, champs, parfois un géant), l'apesanteur et un air irrespirable. Un astéroïde de départ, garni de minerais, se trouve en (0, 1 100, 0) dans la tranche 0 (`spacecraft:space`), à la verticale du point (0, 0) ; `/spacecraft space` y mène.

**Distance de vue : 16 chunks au plus dans l'espace.** Une tranche a 3 968 blocs de haut, soit 248 sections par chunk (24 dans l'Overworld) : au-delà de 16 chunks de vue, la mémoire et les images par seconde du client en souffrent. Avec Distant Horizons, limitez aussi sa génération distante dans les dimensions de l'espace.

### Monter en orbite et redescendre

- **Monter** : dans l'Overworld, un vaisseau dont le centre de masse dépasse **y = 1 200** passe dans l'espace (tranche 0), **au-dessus du point de la Terre qui correspond à sa position**. La surface de la Terre (un cube de 2 km) est une carte de l'Overworld au 1:8 centrée sur le point d'apparition : le dessus couvre ±8 km, les faces latérales la couronne suivante, le dessous les coins. Le vaisseau arrive à 48 blocs de la face (plus le dépassement du seuil, 64 au plus), comptés depuis sa coque, et s'en éloigne. Par une face latérale, il est tourné de 90° avec sa vitesse : son « haut » pointe vers l'extérieur de la face. Le pilote, les passagers assis et les joueurs debout à bord passent avec lui, sans quitter leur place ; le vaisseau ne clignote pas.
- **Hors de la carte** (à plus de ~24,5 km du point d'apparition) : arrivée au-dessus du bord de la carte, message « Hors de la carte orbitale ».
- **Redescendre** : la seule entrée vers l'Overworld est la **Terre**. Un vaisseau dont la coque dépasse une face de 2 blocs réapparaît dans l'Overworld au point correspondant (« Rentrée atmosphérique : arrivée au-dessus de X, Z »), à y = 1 168 moins sa profondeur d'entrée (24 au plus), tourné pour que la direction de la face devienne la descente (même vitesse). Le point d'entrée est noté au premier contact : si la destination n'est pas prête, il ne bouge plus pendant l'attente. Descendre dans l'espace loin de la Terre ne mène plus à l'Overworld. Attention : sans propulseurs ni carburant, la chute depuis cette altitude est mortelle, la gravité revenant en descendant.
- **Seul** : un joueur au jetpack ou en vol créatif suit les mêmes règles (même contact de 2 blocs ; vitesse et regard tournés).
- Pas d'aller-retour involontaire : une rentrée arrive 32 blocs au moins sous le seuil de montée, une montée à 48 blocs au moins de la Terre ; et 2 secondes au moins entre deux passages.
- **Arrivée occupée** (construction, autre vaisseau, créature) : le vaisseau est décalé de quelques blocs, d'abord vers l'intérieur (vers le bas dans l'Overworld, en s'éloignant de la face dans l'espace), puis sur le côté.
- **Attente** : la destination est chargée à l'approche (3 s à la vitesse d'approche). Si elle n'est pas prête, le vaisseau continue son vol (à travers la Terre, qui n'arrête rien) et passe dès qu'elle l'est. La ligne **Orbite** du HUD et un message disent pourquoi on attend : « chargement… », « obstruée », « vaisseau trop grand » (plus de ~240 blocs d'envergure) ou « hors des limites du monde ».
- Les objets et créatures posés sur le pont passent avec le vaisseau (et avec tout son groupe amarré), à la même place à bord.

### La Terre

- Un **cube de 2 km** flotte dans l'espace, centré en (−2 048, −512, −2 048) : c'est la Terre. On la voit de partout, de loin comme de près, avec son **halo bleuté** d'atmosphère et une couche de nuages.
- **Sa surface est une carte de votre Overworld**, au 1:8, calculée d'après les vrais biomes du monde (océans, plages, forêts, déserts, neiges, badlands, jungles…) : le dessus montre le carré de 16 km centré sur le point d'apparition, les quatre faces les 16 km suivants au nord, au sud, à l'est et à l'ouest, le dessous les quatre coins (au 1:16). La carte est calculée **une seule fois**, au premier lancement du monde (environ une seconde, en arrière-plan, sans charger aucun chunk), puis gardée avec le monde. Elle suit le point d'apparition **du premier lancement** ; `/spacecraft earth regenerate recenter` la recentre sur le point d'apparition actuel.
- Elle est **éclairée par le Soleil** : le dessus et la face est, tournés vers lui, sont nettement plus clairs, d'une lumière un peu chaude, plus forte de son côté, sans changer les couleurs de la carte ; les faces nord et sud passent du jour au crépuscule ; la face ouest et le dessous restent dans la nuit. De tout près, la lumière redevient neutre.
- Avant que la carte n'arrive du serveur, la Terre montre des continents génériques.
- **Ce qui est derrière elle est caché, au pixel près** (astéroïdes, constructions, vaisseaux et leurs fantômes, joueurs, créatures, particules) ; ce qui est devant passe devant. Un vaisseau à cheval sur une arête est coupé net par l'arête. Les LOD lointains de Distant Horizons, eux, peuvent encore passer devant la Terre ; avec un pack de shaders Iris, ce masquage n'est pas vérifié.
- **Entrer dans la Terre est le seul moyen de rejoindre l'Overworld** : on arrive au-dessus du point qu'elle montre (le panneau Navigation l'annonce), la vitesse convertie (entrer par une face latérale, c'est descendre). En montant depuis l'Overworld (y ≥ 1 200), on arrive juste au-dessus du point correspondant de la Terre, en s'en éloignant.
- **Elle fait de l'ombre** : un panneau solaire derrière la Terre par rapport au Soleil ne produit rien, dans toutes les tranches (voir [Solaire dans l'espace](#solaire-dans-lespace)).
- **Rien ne reste coincé dedans** : un vaisseau qui se charge dans la Terre ou à moins de 32 blocs de sa surface (vaisseau d'un monde d'avant la Terre, par exemple) en est sorti par la face la plus proche avant de bouger, avec tout son groupe amarré ; un joueur qui se connecte dedans aussi. `/spacecraft earth audit` liste les vaisseaux de toutes les tranches et ceux qui ont été sortis.

### Le Soleil

Un **cube de lave** en gros pixels, aux arêtes incandescentes, entouré d'une couronne de flammes, à 50° au-dessus de l'horizon est. C'est la direction exacte qu'utilisent les panneaux solaires. Le disque du soleil vanilla et la lune ne sont plus dessinés dans l'espace.

### Le ciel : la Voie lactée

- **Une Voie lactée traverse le ciel en diagonale** (plan galactique incliné de 60°) : cœur crème et orangé à l'ouest-nord-ouest, 35° au-dessus de l'horizon ; de là, la bande monte vers le nord puis redescend à l'est, en passant à 25° du Soleil. Longues bandes de poussière sombres et effilochées, nuages d'étoiles granuleux, franges de nébuleuses bleues, violettes et roses, quelques nébuleuses isolées et deux galaxies lointaines discrètes ; hors de la bande, un fond presque noir.
- **11 000 étoiles** de tailles et de couleurs variées (bleu-blanc, blanc, jaune, orangé) : beaucoup de faibles, une cinquantaine de très brillantes (avec un léger halo), les faibles serrées dans la bande. Elles remplacent les étoiles vanilla dans l'espace.
- Le ciel est **fixe** (comme le Soleil) et **le même depuis toutes les tranches** et pour tous les joueurs. La Terre, le Soleil, les astéroïdes et les vaisseaux passent devant.
- Tout est **calculé par le jeu** (aucune image fournie) au premier passage dans l'espace, en arrière-plan : quelques secondes (≈ 3 s sur 6 cœurs) pendant lesquelles on voit d'abord les étoiles seules. Ensuite il ne coûte presque rien à l'affichage (un seul dessin, moins de 0,01 ms par image). Mémoire graphique : ≈ 33 Mo, rendus en quittant le monde.
- Une fois calculée, elle est **gardée sur le disque**, dans le dossier `spacecraft-cache` de votre jeu (environ 10 Mo par palette essayée). Quand vous rouvrez un monde ou relancez le jeu, elle est relue en moins d'une demi-seconde au lieu d'être recalculée. Chaque mise à jour du mod la fait recalculer une fois. Vous pouvez effacer ce dossier sans rien perdre. Pour ne rien garder, ajoutez aux arguments Java de l'instance `-Dspacecraft.galaxyCache=false`.
- **Trois palettes** : `classique` (par défaut : cœur crème et orangé, franges bleues), `nebuleuse` (dominante violette et bleue), `braise` (rouges, magentas et orangés). Pour en essayer une autre sans recompiler, ajoutez aux arguments Java de l'instance `-Dspacecraft.galaxyPalette=nebuleuse` (ou `braise`). Aperçus : `gradlew test` les écrit dans `build/sky_previews/` (panoramiques et vues du cœur).
- Avec un pack de shaders Iris ou Distant Horizons, ce ciel n'a pas été vérifié (sans pack, Sodium et Iris donnent le même rendu que vanilla).

### Se repérer : marqueurs et panneau de navigation

- Dans l'espace, deux **marqueurs fixes** s'ajoutent aux marqueurs GPS : **« Terre · 3.24 km »** (distance jusqu'à sa surface) et **« Soleil »**. Comme les autres, ils sont collés au bord de l'écran quand l'astre est hors champ, et la touche **N** les masque.
- Vos **points GPS personnels posés sur Terre** se voient aussi sur la Terre, « Base (Terre) · 12.4 km », là où l'on arrive en redescendant (voir « Points GPS personnels », puce « Vus de l'espace »).
- En bas à droite, le panneau **Navigation** donne la **tranche** et le **Y global** (« Tranche 0 · Y global 1 100 ») : le Y de F3 est celui de la tranche, pas l'altitude réelle. À moins de 5 km de la Terre, il donne aussi sa distance et le point d'arrivée dans l'Overworld si l'on y entrait maintenant (« Arrivée ≈ X 1 230, Z -5 680 »).
- Il n'y a pas de repère d'astéroïde : il faut les chercher à vue ou les marquer d'une balise.

### Tranches de l'espace

- L'espace est fait de **15 tranches empilées** (`spacecraft:space`, `space_up1` à `space_up7`, `space_down1` à `space_down7`), au pas de 4 064 blocs : environ ±30 km de haut. Le **Y global** vaut y local + 4 064 × n (n : numéro de la tranche) ; la Terre est dans la tranche 0.
- **Passage automatique** : au-dessus de y = 2 048 ou au-dessous de −2 048, un vaisseau (avec son équipage, son groupe amarré, ses objets et créatures à bord) ou un joueur au jetpack passe dans la tranche voisine, au même x et z et au même Y global (arrivée à ∓2 016 ; sauf par la boucle, voir plus bas), vitesse et orientation conservées ; l'orientation libre du jetpack (roulis compris) aussi. La tranche voisine est chargée à l'approche (3 s à la vitesse verticale) : en solo, l'écran de chargement ne dure que 2 images et le vaisseau réapparaît en 60 à 75 ms environ.
- Il faut repartir de 32 blocs en sens inverse (et attendre 2 secondes) pour repasser : pas d'aller-retour involontaire. Un vaisseau trop grand est refusé (« Vaisseau trop grand pour changer de tranche ») et continue dans sa tranche.
- **Boucle verticale** : la pile se referme sur elle-même. En montant au-dessus de la tranche +7, on arrive en bas de la −7 ; en descendant sous la −7, on arrive en haut de la +7. C'est un passage comme les autres (mêmes x et z, arrivée à ∓2 016, vitesse, orientation, équipage et groupe amarré conservés), mais le **Y global saute** de 60 960 (15 × 4 064) : la Terre, qui était loin sous vous en +7, est maintenant loin au-dessus en −7. Les fantômes, le GPS (chemin le plus court) et le panneau de navigation suivent la boucle. Il n'y a plus de vide sans fin au-delà des tranches extrêmes pour les vaisseaux et les joueurs qui volent ; les spectateurs et les passagers d'un véhicule vanilla (bateau, wagonnet…) ne changent pas de tranche et dérivent toujours dans la leur.
- Un vaisseau ou un joueur resté loin dans l'ancien vide (monde joué avant la boucle) revient dans la pile d'un seul saut, vers la tranche qui possède son point (au plus deux passages), au lieu de traverser les tranches une à une.
- **Pas de fond** : sous les blocs d'une tranche, on ne meurt pas, un objet lâché n'est pas retiré et un vaisseau continue sur sa lancée (il n'est plus figé) jusqu'au passage ; descendre loin de la Terre ne mène plus à l'Overworld. Seuls les vaisseaux et les joueurs changent de tranche : un objet ou une créature qui dérive au-delà d'un seuil reste dans sa tranche.
- Chaque tranche a ses propres blocs (y local de −1 984 à 1 983) : les 96 blocs autour de chaque frontière n'en ont jamais, on ne voit donc pas les blocs de la tranche voisine (seulement ses vaisseaux et ses joueurs, en fantômes).
- Opérateurs : `/spacecraft space slice <n> [joueurs]` vous place aux mêmes coordonnées dans la tranche n.

### Astéroïdes

- **Répartis au hasard, en groupes, avec la même densité partout** (depuis le 15/10/2026), à toutes les hauteurs et dans toutes les tranches : en moyenne un groupe à 1 km de son voisin (la moitié des voisins entre 0,7 et 1,3 km). La densité varie un peu, lentement (de ×0,5 à ×1,6 sur une dizaine de kilomètres), sans vide de plusieurs kilomètres : en volant tout droit sur 8 km avec 32 chunks de vue, on voit passer 6 groupes en moyenne, au moins 2 dans 95 % des cas.
- Un groupe, c'est :
  - un **astéroïde seul** (un groupe sur trois), une fois sur deux entouré de 1 à 3 petits débris ;
  - un **petit amas** de 2 à 5 astéroïdes, 3 ou 4 le plus souvent, à 40-300 blocs les uns des autres (près d'un groupe sur deux) ;
  - un **champ** de 6 à 12 astéroïdes, dont un ou deux moyens, sur environ 400 blocs (un groupe sur sept) ;
  - un **géant** de 100 à 150 blocs de rayon, souvent avec quelques satellites (un groupe sur vingt).
- Surtout des petits et des moyens (rayon de 3 à 70 blocs ; 9 sur 10 sous 40), parfois allongés, avec des cratères. Le premier astéroïde d'un groupe est rocheux et riche en gisements (fer, silicium, nickel, cobalt, argent, magnésium, or, platine, uranium), sauf un astéroïde seul de glace ; les autres sont de toutes les familles, glace comprise.
- **En arrivant de l'Overworld au-dessus de la Terre**, il y a en général un groupe à moins de 1,5 km (à 1,1 km en médiane), comme partout ailleurs. Avec la distance de vue vanilla (32 chunks : ≈ 500 blocs à l'horizontale, mais toute la hauteur), on n'en voit un dès l'arrivée que parfois (une arrivée sur six environ, selon le monde) ; Distant Horizons montre les groupes à 1-2 km.
- Aucun astéroïde à moins de 256 blocs de la surface de la Terre (entrées, arrivées et silhouette dégagées), de 512 blocs de l'astéroïde de départ ni de 304 blocs d'une frontière de tranche ; l'astéroïde de départ et son compagnon (tranche 0) sont toujours là.
- L'écran F3 donne la cellule, la tranche, le Y global, la densité locale et le groupe le plus proche à moins de 3 km (type, centre, nombre d'astéroïdes, distance).
- **Mondes existants** : la nouvelle répartition ne prolonge pas l'ancienne. Les chunks déjà générés gardent leurs blocs (anciens amas compris) ; les nouveaux astéroïdes n'apparaissent que dans les chunks pas encore générés, et un astéroïde qui chevauche la limite d'une zone déjà générée y est tranché à plat (un morceau coupé net au bord de la zone ancienne). Les LOD de Distant Horizons déjà calculées montrent l'ancien champ : pour les recalculer, purger les données DH des 15 dimensions de l'espace. Pour tout régénérer : procédure de réinitialisation de `docs/P6C_DESIGN.md`.

### Voir la tranche voisine (fantômes)

L'espace est fait de **tranches empilées** (dimensions de 4 064 blocs de haut, la tranche 0 au milieu, frontières à y ±2 032) : un vaisseau ou un joueur qui dépasse y ±2 048 passe dans la tranche voisine, à la même altitude réelle (par la boucle, du haut de la +7 au bas de la −7 et inversement : depuis le bas de la −7, on voit les vaisseaux du haut de la +7). Pour qu'on ne le perde pas de vue de l'autre côté :

- Quand vous êtes à moins de **256 blocs d'une frontière** de tranche, les **vaisseaux et les joueurs de l'autre côté**, eux aussi à moins de 256 blocs de cette frontière, s'affichent comme des **fantômes** : à leur vraie place (même x et z, même altitude réelle), avec leurs blocs, leur peau, leur armure, l'objet en main, leur posture et leur orientation au jetpack. Si vous poursuivez un vaisseau qui passe la frontière avant vous, vous continuez de le voir.
- Un fantôme est **une image seulement** : on ne peut ni le heurter, ni le viser, ni tirer dessus, ni interagir avec lui ; il n'apparaît pas au GPS.
- Au passage de la frontière, le fantôme devient le vrai vaisseau (ou le vrai joueur) **sans saut ni clignotement**, que ce soit lui ou vous qui passiez.
- On n'en voit **pas plus qu'en entrant dans la tranche voisine** : même portée qu'en vanilla (distance de vue, 16 chunks pour un vaisseau), joueurs spectateurs ou invisibles jamais montrés, 16 vaisseaux et 16 joueurs au plus, les plus proches d'abord. Un vaisseau dont le contenu dépasse 128 Kio (de l'ordre de 5 000 à 10 000 blocs) n'est pas montré en fantôme.
- Les blocs du monde (astéroïdes, constructions) de l'autre tranche ne sont pas montrés : il n'y en a jamais près d'une frontière.
- Opérateurs : `/spacecraft ghosts` (rayon, fantômes et débit de chaque joueur, coût), `/spacecraft ghosts radius <128 à 512>` (rayon ; aussi `-Dspacecraft.ghostRadius=<n>` au lancement du serveur).
- Débit : quelques Ko/s par joueur en temps normal (poses), au plus 256 Kio sur une seconde quand beaucoup de vaisseaux apparaissent d'un coup (leurs blocs arrivent alors un peu plus tard).

### Solaire dans l'espace

Pas de nuit, pas de météo : un panneau **posé à plat reçoit 76,6 %** de sa puissance (15,3 kW pour un panneau de base, deux fois sa moyenne dans l'Overworld), **100 % tourné vers le soleil**. Un astéroïde (jusqu'à 256 blocs), une construction ou un autre vaisseau entre le panneau et le soleil lui fait de l'ombre. **La Terre aussi, à n'importe quelle distance et depuis toutes les tranches** : le Soleil étant haut à l'est, son ombre tombe vers l'ouest et vers le bas, jusque dans les tranches inférieures (un panneau de la tranche −7 peut être dans l'ombre de la Terre, à plus de 20 km). Sur un vaisseau, sa propre coque aussi, dans toutes les dimensions. Quatre panneaux à plat suffisent à un kit de survie, sans batterie. Le calcul se refait toutes les 10 s pour une base de l'espace, toutes les secondes sur un vaisseau qui bouge.

### Réacteurs

- **Petit réacteur** (1 MW, 3 emplacements) et **grand réacteur** (5 MW, 9 emplacements) : ils brûlent des **lingots d'uranium** (83 kWh chacun) en proportion de la puissance que la grille leur tire, soit un lingot toutes les 5 minutes pour le petit et un par minute pour le grand à pleine puissance ; le surplus recharge les batteries. Sans uranium, ils ne produisent rien.
- L'uranium se dépose à la main, par entonnoir, arrive tout seul d'une raffinerie reliée, ou est **tiré des conteneurs par les convoyeurs**. Le réseau ne reprend rien à un réacteur.
- Son écran affiche la sortie, le lingot entamé, le nombre de lingots, l'autonomie au débit actuel, et un bouton marche/arrêt. Le cœur de la face avant s'allume quand il produit.
- Cassé, il répand ses lingots ; le lingot entamé est perdu. Il fonctionne aussi à bord d'un vaisseau.

### Gravité artificielle

- Le **générateur de gravité** crée un champ en forme de boîte centrée sur lui : 21 × 11 × 21 blocs à 1 g par défaut, jusqu'à 65 × 65 × 65, réglable dans son écran (dimensions, intensité, marche). **Sa face avant regarde vers le haut du champ**. Il se pose toujours face vers le haut, donc il tire vers le bas, où que vous regardiez ; pour l'orienter autrement, tournez-le avec l'outil de construction (attention, l'outil garde l'orientation que vous avez imposée au bloc précédent).
- **Angle de la gravité** : dans l'écran, deux réglages penchent l'attraction, vers l'avant ou l'arrière et vers la gauche ou la droite. 5° par clic, 15° avec **Maj**, « Redresser » pour revenir à 0°. À 90° ou 180°, elle change de face sans tourner le bloc. Pour un bloc posé au sol, l'avant est la direction où vous regardiez en le posant ; pour un bloc tourné contre un mur ou un plafond, fiez-vous à la flèche.
  - Une flèche montre où ça tire, et l'écran le dit en mots : « Tire vers le bas, 30° vers l'avant ». Seule la direction change, pas la boîte du champ ni la consommation.
  - Dans le champ d'un vaisseau, on tient debout et on marche normalement jusqu'à 45° entre la gravité et le pont. Au-delà, on glisse, puis on tombe, dans le sens de la flèche. Les objets et les créatures aussi. Un véhicule à roues ressent une pente.
  - Jetpack éteint, tomber de côté ou vers le plafond de son vaisseau ne blesse pas.
- Il ne fonctionne que **pleinement alimenté** (19 kW par défaut). La gravité naturelle l'atténue : il n'a plus d'effet à partir de 0,5 g, donc pas au sol de l'Overworld (l'écran affiche « SANS EFFET : gravité naturelle ») ; c'est un équipement de l'espace.
- **Dans le monde** (station posée sur un astéroïde), seule sa composante vers le bas compte : couché, il n'a pas d'effet ; penché de 30°, il garde 87 % de sa force, droit vers le bas ; retourné, il réduit la gravité sans jamais l'inverser (l'écran prévient dans tous les cas, et donne la part qui agit vraiment, atténuation comprise). Joueurs, créatures et objets dans le champ marchent, sautent et tombent normalement.
- **Sur un vaisseau**, il attire tout ce qui se trouve dans son champ, comme dans Space Engineers : joueurs, créatures, objets, projectiles, qu'ils soient à bord, sur une tête de rotor, sur un vaisseau amarré ou voisin, dans une station ou en train de flotter. On tombe vers le bas du générateur, même si le vaisseau est penché, sur le flanc ou retourné ; l'image se redresse en arrivant sur le pont. Intensité de −1 à 1 g.
- **On ne marche que sur le pont d'un vaisseau ou sur un sol du monde.** Plaqué contre une paroi, on y reste sans pouvoir marcher ni sauter : allumez le jetpack. Les bateaux, les wagonnets et les montures ne sentent que la part verticale du champ d'un vaisseau ; le sable et le gravier ne changent pas.
- **Plusieurs champs** s'additionnent, 1 g au plus en tout : un vaisseau à générateur garé dans une station à générateur ne double pas la gravité.
- Les dimensions et l'angle du champ tournent avec le vaisseau quand il est désassemblé ou fusionné. Un plan ne les garde pas : réglez-les après la construction.
- **Il attire aussi les véhicules à roues** : dans une station de l'espace, un rover tient au sol, roule et freine comme sur Terre. Il suffit d'une roue ; les rotors, pistons et charnières du véhicule suivent. Un vaisseau **sans roue** n'est pas attiré ; si un rover y est amarré, il ne subit que le poids du rover.
  - Un véhicule n'est pas attiré par son propre générateur, ni par celui d'un vaisseau auquel il est amarré.
  - Garé au frein à main, il reste en place même si le générateur s'arrête. Sans frein à main, il se met à flotter.
  - Sur le pont d'un vaisseau, il tient en place sans pousser le vaisseau, mais il ne roule pas : les roues ne portent que sur les blocs du monde.
- La boîte du champ est dessinée tant que son écran est ouvert, ou quand on le vise avec l'outil de construction.

### Eau et lave

- Dans l'espace, **l'eau et la lave sont figées** : une source posée ne coule pas, un écoulement reste tel quel, rien ne
  s'assèche et aucune source ne se crée. Hors de l'espace, rien ne change.
- Les **seaux** posent et reprennent les sources comme d'habitude ; un bloc gorgé d'eau (dalle, escalier) ne fuit pas.
- **Pas de mélange** : la lave posée contre l'eau ne donne ni obsidienne ni pierre.
- Un écoulement figé se retire en posant un bloc à sa place, ou avec une **éponge**.
- La glace qui fond près d'une lampe devient une source immobile.
- La lave **n'allume pas de feu** autour d'elle.
- Le goutte-à-goutte des stalactites est conservé : une stalactite sous une source remplit toujours un chaudron.

### GPS : balises et antennes

Pour vos propres repères, sans balise ni antenne, voir les [points GPS personnels](#points-gps-personnels).

- Une **balise** (portée jusqu'à 2 km, 500 m par défaut) ou une **antenne** (jusqu'à 2 km aussi, 2 km par défaut), alimentée et en marche, apparaît dans le **HUD** de tous les joueurs à portée dans la même dimension : un losange, son nom et sa distance (« Base Alpha · 850 m »). Hors de l'écran ou dans votre dos, le marqueur est collé au bord. La touche **N** masque ou affiche les marqueurs.
- Son écran (clic droit) règle le **nom** (32 caractères, « Appliquer » ou Entrée), la **portée** (pas de 50 m, ×10 avec Maj) et la marche. Consommation : 1 à 20 kW (balise), 2 à 13,6 kW (antenne), selon la portée. Portée bridée à **2 km** pour les deux.
- **Un seul nom** : celui de l'écran est le nom du bloc, le même que dans le terminal (K) et l'écran générique (clic accroupi) ; renommé de l'un, il change partout, point GPS compris (en une seconde au plus). À bord d'un vaisseau, une **antenne** diffuse le **nom du vaisseau** (son champ « Nom du vaisseau » le renomme), une **balise** son propre nom (à défaut celui du vaisseau).
- **À bord d'un vaisseau**, le nom saisi dans l'écran d'une **antenne** est celui **du vaisseau** (aussi par `/spacecraft ship name`) ; sans nom, « Vaisseau » et quatre caractères de son identifiant. Le marqueur suit le vaisseau, y compris d'une dimension à l'autre. Les émetteurs du vaisseau sur lequel vous êtes ne s'affichent pas.
- Le registre est sauvegardé : une balise **déchargée** reste visible à sa dernière position, ce qui permet de retrouver sa base de loin. Une balise cassée disparaît.
- Une **antenne** relie aussi : elle permet de piloter un drone de sa construction et de regarder par ses caméras, tant que vous êtes à sa portée (voir [Commande à distance et caméra](#commande-à-distance-et-caméra)). Une balise ne relie rien.

---

## Pressurisation

Une **pièce** est un volume d'air entièrement fermé. Elle se remplit d'oxygène par une bouche d'aération et le perd dès qu'une
brèche s'ouvre. Cela fonctionne dans le monde (base au sol, station dans l'espace) comme à bord d'un vaisseau, même en vol :
les pièces d'un vaisseau sont dans son repère et ne dépendent pas de sa position.

### Ce qui ferme une pièce

L'étanchéité se décide **face par face**, case par case :

- un bloc plein (armure, machine, pierre, verre…) ferme ses six faces ;
- un bloc à forme ferme ses faces pleines : une dalle basse ferme le dessous, une porte vanilla fermée ferme la face contre
  laquelle elle est plaquée, une pente (en armure ou en vitre) son dos et sa base. Un coin n'a aucune face pleine : seul, il ne
  ferme rien ;
- **deux blocs à forme qui se touchent ferment ensemble quand leurs parties pleines couvrent toute la face** : demi-bloc bas
  contre demi-bloc haut, flanc d'une pente contre celui de la pente inverse, armure contre vitre, ou contre une dalle ou un
  escalier de Minecraft. S'il reste un trou entre eux, même d'un quart de face, l'air passe ;
- le piège classique : sous un plafond en demi-blocs, une bande de demi-blocs **debout** en haut d'un mur est ouverte sur le
  dessus, et la fente ne se voit pas de l'intérieur. Posez un bloc par-dessus ;
- **un bloc en construction (squelette ou partiel) est un trou** ; un bloc endommagé mais complet reste étanche ;
- les vitres sont étanches (tag `spacecraft:airtight`) ; feuilles, tapis, échelles et échafaudages ne le sont pas
  (`spacecraft:not_airtight`) ; l'eau et la lave comptent comme des parois. Ces tags se changent par datapack ;
- une pièce de plus de 4 096 m³ est « trop grande » (grotte, Nether) : elle se comporte comme une pièce qui fuit.

### Bouche d'aération

La face avant (la grille) est la sortie d'air ; les cinq autres faces se raccordent aux convoyeurs. Clic droit : état de la
bouche et de la pièce (« pièce 87 %, 75 m³, 6 525 / 7 500 L ») ; **accroupi + clic** : bascule entre pressuriser et
dépressuriser. Elle pompe 20 L par tick (25 kW pendant le pompage) ; en dépressurisation, l'O2 retourne aux réservoirs, et à
l'air libre dans une atmosphère respirable, elle aspire l'oxygène de l'air. Une case de pièce contient 100 L d'O2.

La bouche puise l'oxygène du réseau de convoyeurs relié à ses faces d'accès : réservoirs d'oxygène et tampons des
générateurs O2/H2 (voir [Gaz](#gaz)), dans le monde comme à bord. Une chaîne complète : glace → générateur → réservoir →
bouche → pièce. Sans réservoir relié, elle affiche « aucune réserve d'oxygène reliée ». Pour tester, les opérateurs
remplissent une pièce par commande (`/spacecraft room fill <pourcent>`).

### Porte coulissante

Une porte coulissante fait **2 blocs de haut** et 1 de large : elle se pose en une fois, comme une porte de Minecraft, et il
faut les deux cases libres. Une porte d'un bloc posée avec une ancienne version le reste. Des portes voisines de même
orientation s'ouvrent ensemble. Un clic (même objet en main) ouvre ou ferme tout le groupe en un peu moins d'une
demi-seconde. Fermée, elle est étanche ; elle ne se referme pas sur un joueur (elle se rouvre, « Porte obstruée »). Sous son
seuil de fonctionnement, elle refuse le clic ; tant qu'elle n'est pas complète, elle n'est pas étanche. Dans ses réglages
(clic droit accroupi, main vide), « Réagit à la redstone » (désactivé par défaut) lui fait suivre un signal de redstone, dans
le monde seulement : tout le groupe s'ouvre sous tension et se referme sans.

### Porte de hangar

Le bloc posé est un **caisson** (un cube plein, le linteau) qui, en se fermant, déroule un **rideau** étanche sur une longueur
réglable, de 1 à 12 blocs (4 par défaut), et le rentre en s'ouvrant : une porte de 4 blocs ferme une ouverture de 4 blocs et
occupe 5 cases avec son caisson. Il se pose ouvert, rideau rentré, sans rien toucher dans sa course, et dans n'importe quel sens :
le rideau sort vers le bas sous un plafond, vers le haut sur un sol, à l'horizontale contre un mur, panneau face au joueur
(l'outil de construction peut aussi imposer l'orientation). Des caissons voisins de même orientation, côte à côte, forment une
porte large : un clic sur l'un d'eux ou sur le rideau les ferme ou les ouvre ensemble, à raison d'un bloc toutes les 0,4 seconde.
Une fermeture est refusée tant qu'un bloc est dans la course (« Porte de hangar bloquée », avec la distance au caisson) ; elle se
rouvre sur un joueur ou un vaisseau engagé dans l'ouverture. Fermée, elle est étanche (si elle est complète). Ses réglages (clic
droit accroupi, main vide) donnent la longueur, pour toute la porte, et « Réagit à la redstone » (désactivé par défaut, dans le
monde seulement : signal lu sur le caisson, ouverte sous tension, fermée sans). Elle se construit à l'outil de construction
(catégorie armure), en une seule liste, celle du caisson : souder ou meuler le rideau revient à souder ou meuler le caisson. Elle
se pilote comme la porte coulissante par la logique (minuterie, capteur, bouton, barre d'un poste, terminal, programme : actions
`open`, `close`, `toggle`, `redstone_toggle`, `set_length` (longueur du rideau, de 1 à 12 blocs, pour toute la porte), propriétés
`open`, `closed` (toute la porte fermée), `length`, `redstone`). Les anciennes portes de hangar en grille de blocs des mondes
existants fonctionnent toujours, mais ne se posent plus.

### Champ de force

Des **cadres de champ de force** posés tout autour d'un passage plat y tendent un **voile** qui retient l'air et l'eau. Il peut faire jusqu'à
48 blocs de côté, debout ou couché, dans le monde comme à bord. L'intérieur doit être vide et le tour fait seulement de cadres ; les coins sont
facultatifs.

- **Il laisse passer** les joueurs, les créatures, les objets, les tirs et les vaisseaux, amis ou ennemis. **Ce n'est pas une porte** : pour
  empêcher d'entrer, posez une porte derrière.
- **Un clic** sur un cadre allume ou coupe tout le tour. Un bouton, une minuterie, un capteur ou un programme peuvent le faire aussi.
- **Énergie** : 1 kW par case. Sans courant, il tient encore 3 secondes, puis il tombe et la pièce se vide.
- La pièce derrière lui suit les règles habituelles : au-delà de 4 096 m³, elle est trop grande pour garder son air.
- Le voile n'est pas un bloc à construire : il ne coûte rien, ne pèse rien et ne compte pas dans la taille du vaisseau.

### Brèche et souffle

Une brèche (bloc retiré, meulé ou détruit, porte ouverte sur l'extérieur, bloc qui redevient un squelette) vide la pièce en au
plus cinq ticks. Si elle contenait au moins 200 L, l'air s'échappe en **souffle** pendant 0,6 seconde : les objets, les créatures
et les joueurs de la pièce sont poussés vers la brèche, en suivant le chemin de l'air (autour d'un coin, à travers une porte),
d'autant plus fort que la pièce était pleine, et jamais au-delà d'un bloc par tick ; des nuages jaillissent de la brèche. À bord,
le souffle pousse les joueurs dans le repère du vaisseau : par un trou assez grand, il peut vous jeter dehors. Un trou trop petit
pour un joueur (barreaux) le plaque contre la paroi.

### Assembler, scinder, fusionner

Une pièce entièrement fermée par les blocs que l'on assemble en vaisseau garde son oxygène à bord, et le rend au monde au
désassemblage. Une pièce dont une paroi reste dans le monde (sol de pierre, par exemple) perd son air à l'assemblage. Quand un
vaisseau est coupé en deux, l'oxygène d'une pièce suit le morceau qui porte la plupart de ses parois ; à la fusion, il passe au
vaisseau qui reste.

**Limite.** Une pièce ne mélange jamais le monde et un vaisseau, ni deux vaisseaux amarrés : un vaisseau garé dans un hangar
pressurisé n'en fait pas partie (à bord d'un vaisseau ouvert, on respire l'air du hangar), et un sas entre deux grilles amarrées
n'est pas étanche ; fermez les portes de chaque côté. L'oxygène, lui, passe par les convoyeurs d'un groupe amarré.

### Cultures

Dans l'espace, une plante ne pousse que dans une **pièce pressurisée** : étanche et remplie à **50 % ou plus**, le même seuil
que pour respirer casque ouvert.

- Il faut aussi des **lampes** (pierre lumineuse, lanterne marine…) : l'espace n'a pas de lumière du ciel.
- Hors d'une pièce, ou dans une pièce qui fuit, sous 50 %, en cours de calcul ou jamais remplie, rien ne pousse : cultures,
  tiges de melon et de citrouille, pousses d'arbre, canne à sucre, cactus, bambou, baies, cacao, verrues du Nether, lianes,
  fleurs de chorus, champignons… La **poudre d'os** y est refusée et **n'est pas consommée** ; le joueur voit « Pas assez
  d'air pour pousser : il faut une pièce pressurisée » (son bras fait quand même le geste). Un distributeur échoue sans rien
  consommer.
- Hors d'une pièce, la poudre d'os est refusée sur **tout ce qu'elle ferait pousser** : herbe, mousse, nylium, terre
  racinée, grandes fleurs et pétales compris. Pour un bloc plein (herbe, mousse, terre racinée, fleur de chorus), l'air de la
  case du dessus ou de celle du dessous suffit.
- Une plante **sous l'eau ne pousse jamais dans l'espace, même dans une pièce** pressurisée (algues, herbes et coraux sous
  l'eau, propagule noyée) : l'eau compte comme une paroi, elle n'est dans aucune pièce. La poudre d'os y est refusée avec un
  message à part : « Une plante sous l'eau ne pousse jamais dans l'espace, même dans une pièce pressurisée ».
- Une plante **ne meurt pas** quand la pièce se dépressurise : elle garde son stade et la croissance reprend avec l'air.
- L'herbe et le mycélium qui se propagent d'eux-mêmes, les feuilles qui dépérissent, le cuivre qui s'oxyde, la glace qui
  fond ne sont pas concernés.
- **À bord d'un vaisseau**, les plantes ne poussent pas, même dans une pièce pressurisée (prévu plus tard).
- Pour essayer, un opérateur remplit la pièce par commande : `/spacecraft room fill 100`.

### Ce que l'on voit

- Dans le panneau COMBINAISON, sous « Environnement », une ligne indique la pièce où l'on respire : « Pièce pressurisée
  87 % », « Pièce dépressurisée 12 % », « Pièce non étanche ». L'air d'une pièce étanche à 50 % ou plus se respire casque
  ouvert (voir [Respirer](#respirer)) ; dans un air irrespirable, une pièce qui fuit ou sous 50 % déclenche l'alerte
  « PIÈCE DÉPRESSURISÉE » et le casque se ferme seul.
- Pour les opérateurs, `/spacecraft pressure debug on` colore les pièces proches (du rouge au cyan selon l'O2, rouge si elle
  fuit) et affiche « #12 · 87% · 75 m³ » au-dessus de chacune. La brèche a un cube orange et sa position,
  « Brèche : 12 65 -30 → 12 66 -30 » (de la case de la pièce vers celle du dehors), visibles à travers les murs. Une pièce trop
  grande n'a pas de brèche.

---

## Commandes

Toutes les commandes commencent par `/spacecraft`. Le niveau « opérateur » correspond au niveau de permission 2.

`<cible>` vaut `nearest` (le vaisseau le plus proche dans la dimension courante) ou le numéro d'entité du vaisseau, affiché par `list` et `info`. Ce numéro change d'une session à l'autre. Pour les commandes marquées « cible facultative », l'absence de cible équivaut à `nearest`.

| Commande | Effet | Permission |
|---|---|---|
| `grid info` | Bilan de la grille visée (monde ou vaisseau), sinon sous les pieds, sinon du vaisseau qui vous porte. | tous |
| `grid info <x> <y> <z>` | Bilan de la grille à cette position, qui doit être chargée (grille du monde, sinon vaisseau dont un bloc occupe la position). | opérateur |
| `ship assemble <x> <y> <z>` | Assemble la structure qui contient ce bloc, sans vérifier les droits de construction. | opérateur |
| `ship disassemble [<cible>]` | Reconvertit le vaisseau en blocs. Cible facultative. | opérateur |
| `ship info [<cible>]` | Blocs, masse, position, centre de masse, rotation, vitesses, taille, état de mouvement et nombre de contacts, propriétaire. Cible facultative. | opérateur |
| `ship list` | Liste les vaisseaux chargés de toutes les dimensions. | opérateur |
| `ship stop [<cible>]` | Annule les vitesses linéaire et angulaire. Cible facultative. | opérateur |
| `ship delete [<cible>]` | **Supprime le vaisseau et tout son contenu**, sans retour possible. Cible facultative. | opérateur |
| `ship park <cible> on\|off` | Gare le vaisseau (position figée) ou le libère. | opérateur |
| `ship anchor <cible> on\|off` | Fait du vaisseau une station immobile (masse infinie), ou le libère. | opérateur |
| `ship velocity <cible> <x> <y> <z>` | Impose une vitesse en m/s, sur les axes du monde (débogage). | opérateur |
| `ship spin <cible> <x> <y> <z>` | Impose une vitesse angulaire en rad/s, sur les axes du monde (débogage). | opérateur |
| `construction info <x> <y> <z>` | Palier, unités montées, intégrité, seuil et fonctionnement du bloc (monde, ou bloc de vaisseau à cette position). | opérateur |
| `construction weld\|grind\|damage <x> <y> <z> <points>` | Soude, meule ou endommage le bloc de tant de points ; souder et meuler par commande ne consomme ni ne rend rien. | opérateur |
| `construction set <x> <y> <z> <unités> <intégrité>` | Impose l'état de construction (borné à la liste du bloc). | opérateur |
| `pressure info [<x> <y> <z>]` | Pièce à cette position (bloc de vaisseau compris), calculée tout de suite si besoin ; sans position, celle où vous respirez : statut, volume, litres, pourcentage, graine. Si elle fuit : la position de la brèche et le bloc qui s'y trouve, ou « aucune brèche » si le volume est trop grand. | opérateur |
| `pressure set <pourcent> [<x> <y> <z>]` | Fixe l'O2 d'une pièce étanche (aussi `room fill <pourcent> [<x> <y> <z>]`). | opérateur |
| `pressure debug on\|off` | Superposition de débogage des pièces proches, avec la brèche et sa position à travers les murs. | opérateur |
| `pressure recompute` | Refait toutes les pièces du niveau et des vaisseaux chargés. | opérateur |
| `pressure stats` | Pièces, dépôts en attente, parcours, lectures, temps, O2 perdu. | opérateur |
| `suit [<joueurs>] info` | État exact de la combinaison (jauges, casque, jetpack, amortisseurs). | opérateur |
| `suit [<joueurs>] fill` / `empty` | Remplit ou vide la combinaison. | opérateur |
| `suit [<joueurs>] set energy\|oxygen\|hydrogen <valeur>` | Fixe une jauge (énergie de 0 à 1, gaz en litres). | opérateur |
| `suit [<joueurs>] toggle helmet\|jetpack\|dampeners` | Bascule le casque, le jetpack ou les amortisseurs. | opérateur |
| `gas fill oxygen\|hydrogen [<rayon>]` | Remplit les réservoirs de ce gaz autour de vous, au sol et sur les vaisseaux (16 blocs par défaut, 128 au plus). Un réservoir à l'arrêt est rempli aussi, un réservoir en construction non. | opérateur |
| `gas set <x> <y> <z> <litres>` | Fixe le contenu d'un réservoir (ou des tampons d'un générateur), dans le monde ou à bord. | opérateur |
| `space [<joueurs>]` / `space return [<joueurs>]` | Téléporte sur l'astéroïde de départ (tranche 0), ou ramène au point de réapparition de l'Overworld. | opérateur |
| `space slice <n> [<joueurs>]` | Place aux mêmes coordonnées locales dans la tranche n (−7 à 7). | opérateur |
| `orbit status [<numéro>]` | État de passage d'un vaisseau (le plus proche par défaut) : passage concerné (rentrée, montée, tranche au-dessus ou au-dessous), distance au seuil ou à la Terre, destination, époque de transit. | opérateur |
| `orbit go [<numéro>]` | Fait passer le vaisseau tout de suite (mêmes contrôles qu'en vol : taille, bordure, place libre) : de l'Overworld, montée ; de la tranche 0, entrée dans la Terre au point de la face la plus proche ; d'une autre tranche, tranche voisine du côté de son y. | opérateur |
| `gps list` | Liste les émetteurs du registre GPS (nom, type, dimension, position, portée, actif). Les points GPS personnels n'y figurent jamais. | opérateur |
| `group accept <groupe>` / `group decline <groupe>` | Accepte ou refuse une invitation (liens cliquables des messages ; identifiant du groupe). | tous |
| `gps accept <partage>` / `gps decline <partage>` | Garde ou refuse un point GPS reçu (liens cliquables). | tous |
| `group list` / `group info <groupe>` | Groupes (nom, membres, chef, équipe) ; détail d'un groupe (nom entre guillemets s'il a des espaces, ou identifiant). | opérateur |
| `group dissolve <groupe>` / `group leader <groupe> <joueur>` | Dissout un groupe ; nomme son chef. | opérateur |
| `group adopt <équipe> <chef>` | Convertit une équipe `/team` en groupe (elle garde ses options). | opérateur |
| `earth info` | Disposition de la Terre (centre, demi-arête, échelle, ancre de la carte dans l'Overworld) et état de sa carte (taille, couleurs, calculée ou lue du cache). | opérateur |
| `earth regenerate [recenter]` | Recalcule la carte de la Terre sans le cache (après un changement de datapack de biomes, par exemple) ; `recenter` la recentre d'abord sur le point d'apparition actuel. | opérateur |
| `earth goto <x> <z>` | Vous place dans l'espace, à 48 blocs au-dessus du point de la Terre qui montre ce point de l'Overworld, le regard vers la surface. | opérateur |
| `earth audit` | Vaisseaux de toutes les tranches, chargés ou non (tranche, position, Y global, distance à la Terre et au départ), ceux qui sont dans la Terre ou à moins de 32 blocs en tête ; version de la disposition de l'espace et dernières sorties de la Terre. La liste complète va au journal du serveur. | opérateur |
| `ghosts` | Fantômes de la tranche voisine : rayon, coût du service, et pour chaque joueur ses fantômes et son débit. | opérateur |
| `ghosts radius <128 à 512>` | Rayon des fantômes autour des frontières (256 par défaut ; aussi `-Dspacecraft.ghostRadius=<n>` au lancement). | opérateur |
| `blueprint list` | Liste vos plans (identifiant court, nom, blocs, auteur, date) ; un opérateur voit tous les plans. | tous |
| `blueprint info <id>` / `blueprint delete <id>` | Détail ou suppression d'un plan (identifiant court ; vos plans, ou tous pour un opérateur). Les projecteurs gardent leur copie. | tous |
| `blueprint give <id>` | Donne un objet de plan écrit qui désigne ce plan. | opérateur |
| `blueprint protected list [<joueur>]` | Copies protégées des plans vendus à l'hôtel des ventes : nombre, octets, plafonds, créateurs (ou celles d'un joueur). | opérateur |
| `blueprint protected prune <jours> [confirm]` | Copies protégées inutilisées depuis au moins `jours` (30 au minimum) et citées par aucune annonce : liste seule, puis suppression avec `confirm`. | opérateur |
| `blueprint protected rescan` | Relit sur le disque l'index des copies protégées. | opérateur |
| `blueprint preview` | Aperçu 3D du plan écrit tenu en main, dans un coffre d'essai (comme à l'hôtel des ventes). L'objet tenu ne change pas. | opérateur |
| `blueprint print [hand \| <plan>] [<position>] [<rotation>]` | Fait apparaître d'un coup le vaisseau du plan tenu en main (ou d'un plan de la bibliothèque) : complet, vide, à vous, avec ce que portent ses rotors, charnières et pistons. Devant vous, ou posé sur la case d'appui `<position>` ; refusé si la place n'est pas entièrement libre. Voir [Plans et projecteur](#plans-et-projecteur-p9). | joueur en mode créatif (opérateur ou non) ; ni console, ni bloc de commande, ni fonction |
| `ship name [<nom>]` | Renomme le vaisseau qui vous porte ou que vous visez (sans nom : nom retiré). | équipage du vaisseau, opérateur |
| `ship limit [<joueur>]` | Vos vaisseaux et bases comptés, votre limite et la liste des vaisseaux et des bases comptés (voir [Limite de vaisseaux par joueur](#administrateurs--limite-de-vaisseaux-par-joueur)), avec l'identifiant de chacun ; avec `<joueur>`, ceux d'un autre joueur, même hors ligne. | tous ; opérateur avec `<joueur>` |
| `ship limit delete <id> [confirm]` | Supprime pour toujours un de vos vaisseaux ou une de vos bases comptés, par exemple un débris qui vous bloque à votre limite. La grille part avec tout son contenu et ses têtes de rotor, de charnière et de piston : rien n'est rendu. D'une base, seuls partent les blocs du mod. La première commande décrit ce qui sera perdu ; `confirm`, dans les 60 secondes, supprime (voir [Limite de vaisseaux par joueur](#administrateurs--limite-de-vaisseaux-par-joueur)). | tous |
| `ship limit forget_base <id>` | Oublie une base fantôme du compte (son bloc a disparu dans un chunk qui ne se charge plus, ou sa dimension n'existe plus). Une base encore chargée revient aussitôt sous un nouveau numéro, et le compte ne change pas ; déchargée mais encore là, elle revient au prochain chargement de ses chunks. | administrateur (niveau 3) |
| `remote take <x> <y> <z>` | Prend la main du vaisseau dont la commande à distance occupe cette case du monde, aux mêmes conditions que l'écran des commandes à distance (antenne, droits, énergie…) ; un refus s'affiche dans le chat. | opérateur |
| `remote release` | Rend la main du drone commandé à distance. | opérateur |
| `weapons` | Mode des armes (`auto`, `on`, `off`), actives ou non sur ce serveur, règles. | opérateur |
| `weapons mode auto\|on\|off` | Active ou coupe les armes (`auto` : en solo seulement) ; coupées en multijoueur, les chocs, les flammes et les explosions épargnent aussi les joueurs non alliés et leurs biens, et « Attaquer » est refusé ; gardé avec le monde. | administrateur (niveau 3) |
| `weapons rule <règle> true\|false` / `weapons reset` | Change une règle des armes (voir [Armes](#armes-p9)), ou revient aux défauts. | administrateur (niveau 3) |

Les commandes `park`, `velocity` et `spin` sont refusées sur une station ancrée. Libérez-la d'abord avec `anchor <cible> off`.

### Administrateurs : mods de protection et faux joueurs

Les blocs automatiques (minuteries, capteurs, contrôleurs, programmes, outils et armes de vaisseau) agissent au nom d'un
**faux joueur** Fabric (`FakePlayer`) qui porte l'UUID du propriétaire de la grille et se nomme `[Grille <nom du vaisseau>]` :
votre mod de protection (claims) le traite comme ce joueur, et un outil ne fait que ce que son propriétaire pourrait faire.

- **N'autorisez pas les faux joueurs en bloc** dans votre mod de protection (option « allow fake players », liste blanche de
  l'UUID par défaut de Fabric `41C82C87-7AfB-4024-BA57-13D2C99CAE77`, etc.) : n'importe quel joueur pourrait alors creuser, meuler
  ou tirer dans les zones protégées des autres avec un outil de vaisseau. Laissez le mod juger chaque faux joueur comme son
  propriétaire.
- En multijoueur, un bloc **sans propriétaire** (vaisseau assemblé par commande, bloc posé par commande ou par une structure) ne
  travaille pas hors de sa grille et ne commande aucun bloc d'un joueur ; assemblez les vaisseaux en jeu, ou donnez-leur un
  propriétaire (le désassemblage transmet celui du vaisseau aux blocs posés).
- Avec la protection des vaisseaux active (réglage `ShipSettings.shipProtection`, actif par défaut en multijoueur), la logique et
  les programmes d'un joueur ne voient ni ne commandent les blocs d'un autre joueur, même collés à sa base ou amarrés à son vaisseau,
  et personne n'ouvre le contenu d'un autre (voir [Multijoueur](#multijoueur--casser-oui-fouiller-non)) ; casser reste permis à tous.
  Pour un serveur sans destruction entre joueurs : `/gamerule spacecraft:break_others_property false` (vaisseaux) et un mod de
  protection de zones (stations) ; la règle d'armes `respect_ship_protection` n'existe plus.

### Administrateurs : limite de vaisseaux par joueur

Un joueur qui possède déjà autant de vaisseaux et de bases que sa limite ne peut plus en **créer** un nouveau : « Limite de
vaisseaux et de bases atteinte : 5/5 (dans le monde : 3 vaisseaux, 1 base ; Hangard : 1) ». Le refus a lieu avant tout
parcours, tout retrait de bloc et tout prélèvement de composant. Par défaut, il n'y a aucune limite, et rien ne change. La
limite plafonne les **créations** (assemblage, détachement d'une tête, désassemblage, nouvelle base, voir plus bas), pas le nombre total de grilles qu'un joueur peut avoir. Une grille d'un seul bloc ne compte pas. Les vaisseaux et
les bases partagent la même limite : la méta, le réglage et la permission ci-dessous gardent leur nom (`max_ships`) et
couvrent les deux.

- **Limite d'un grade** : la méta LuckPerms `spacecraft.max_ships` (entier ≥ 0 ; 0 = pas de limite), lue à chaque
  contrôle, donc prise en compte tout de suite, sans redémarrage :

      /lp group vip meta set spacecraft.max_ships 8
      /lp group default meta set spacecraft.max_ships 3

  Un joueur de plusieurs grades reçoit la valeur que LuckPerms choisit (poids des groupes, ou `meta-value-selection`). Une
  valeur illisible (`abc`, `-1`, `8.5`) est ignorée, avec un avertissement dans le journal (une fois par minute au plus).
- **Limite par défaut** (sans méta, ou sans LuckPerms) : le réglage `/spacecraft config ships.default_limit <n>` (0 = pas de
  limite, la valeur de départ).
- **Exemptés** : les joueurs qui ont la permission `spacecraft.max_ships.bypass`, et les opérateurs (niveau 2) tant que
  LuckPerms ne leur refuse pas cette permission (`... permission set spacecraft.max_ships.bypass false`) ; sans LuckPerms, les
  opérateurs.

      /lp group staff permission set spacecraft.max_ships.bypass true

- **Piège de `highest-number`** : si vous réglez LuckPerms pour garder la plus grande valeur de cette méta
  (`meta-value-selection` à `highest-number`), 0 perd contre toute limite positive héritée d'un autre grade. Pour un grade
  sans limite, donnez plutôt la permission `spacecraft.max_ships.bypass`.
- **Faux joueurs d'autres mods** (déployeurs, automates) : jamais exemptés, ils ont la limite de l'UUID qu'ils portent. Beaucoup
  de mods utilisent un UUID fixe pour tous leurs faux joueurs (celui de Fabric par défaut, par exemple) : avec
  `ships.default_limit` au-dessus de 0, ils sont alors plafonnés **ensemble**, tous joueurs confondus.
- **Un groupe = une grille.** Ce qui compte : les vaisseaux dont le joueur est propriétaire, chargés ou non, dans toutes
  les dimensions (en transit orbital compris), plus ceux qu'un mod serveur déclare rangés hors du monde (Hangard,
  [API](#api-pour-mods-serveur--vaisseaux-rangés-hors-du-monde)), un même vaisseau n'étant compté qu'une fois. Les têtes
  de rotor, de charnière et de piston, avec tout ce qu'elles portent, font partie du vaisseau **ou de la base au sol** où
  elles sont montées, et ne s'ajoutent pas au compte : une base au sol avec dix portes compte pour un, une tête montée sur
  une autre tête aussi. Une tête ne compte à part qu'une fois détachée. Ne comptent pas non plus : les stations et les
  vaisseaux sans propriétaire (assemblés par `/spacecraft ship assemble`). Un vaisseau noté par une version précédente du
  mod n'a pas de propriétaire au registre : il compte dès son prochain chargement (le démarrage d'un serveur dédié en
  donne le nombre dans le journal).
- **Une grille d'un seul bloc ne compte pas**, vaisseau ou base : les petits débris d'un vaisseau ne pénalisent pas son
  propriétaire. Un bloc de plusieurs cases (réacteur, propulseur, porte) est un seul bloc ; une armure posée contre une
  batterie en fait deux, de même une planche, un four ou un établi. À la limite, donner un **deuxième bloc** à une telle grille est refusé (« … ; une grille d'un seul
  bloc ne compte pas, avec un bloc de plus elle compterait »), sinon on construirait autant de vaisseaux qu'on veut, bloc
  par bloc. Commencer une grille (bloc fonctionnel isolé, assemblage) reste refusé à la limite. Un rotor, une charnière ou un
  piston seul, à bord ou au sol, compte pour un dès qu'il porte une tête, avec tout ce qui est construit dessus ; à la
  limite, sa première tête est donc refusée. Les débris déchargés notés par une version précédente du mod comptent
  jusqu'à leur prochain chargement.
- **Refusés à la limite** : l'assemblage au convertisseur de grille (sauf celui de sa propre base, voir plus bas) ; la
  première tête d'un rotor, d'une charnière ou d'un piston seul de sa grille (à l'écran comme automatiquement : rien n'est
  prélevé, il reste sans tête, affiche « Tête refusée : limite de vaisseaux et de bases du propriétaire atteinte » et
  réessaie) ; le détachement volontaire d'une tête (écran, action logique `detach`), à bord comme au sol, qui ferait
  d'elle un vaisseau de plus (sauf une tête nue, d'un seul bloc) ; le désassemblage au convertisseur de grille si le
  compte d'un propriétaire, **après** l'opération, dépasserait sa limite (voir plus bas) ; la pose d'un bloc fonctionnel
  qui commencerait une nouvelle base (voir plus bas) ; celle du deuxième bloc d'une grille d'un seul bloc.
- **Propriétaire hors ligne** (tête automatique, action d'une minuterie, détachement ou désassemblage par un allié) : ses
  dernières limite et exemption connues s'appliquent. Le mod les note à chaque connexion et à chaque contrôle fait pendant
  qu'il est en ligne, et les garde avec le monde. Pour un joueur jamais vu depuis l'installation de cette version, le mod
  demande son grade à LuckPerms en arrière-plan ; d'ici la réponse, le réglage `ships.default_limit` s'applique, sans
  exemption (la base d'articulation réessaie toutes les 5 secondes). Un grade changé pendant qu'il est hors ligne compte à sa
  prochaine connexion, ou tout de suite après un `/spacecraft ship limit <joueur>`, qui relit son grade.
- **Jamais refusés** : une scission (les morceaux restent au joueur et comptent, ceux d'une base aussi), agrandir une base
  ou en relier deux (le compte baisse), une tête de plus sur une base ou un vaisseau de plus d'un bloc, une base
  d'articulation cassée, meulée ou détruite (la tête libérée compte, comme un morceau de scission), une fusion et le
  rattachement d'une tête (le compte baisse), le rangement ou la sortie d'un hangar, une transition orbitale, un
  chargement, une reconnexion, le désassemblage par commande d'opérateur (`/spacecraft ship disassemble`). Un joueur
  au-dessus de sa limite (grade perdu, limite baissée) ne perd rien : rien n'est supprimé ni gelé, seule une nouvelle
  création est refusée jusqu'à ce qu'il repasse sous sa limite.
- **Contournements acceptés** : la limite ne plafonne que les créations ; deux façons de dépasser sa limite restent
  possibles, et c'est voulu. **La scission volontaire** : meuler le bloc qui relie deux moitiés d'un vaisseau en fait deux
  vaisseaux (une scission n'est jamais bloquée, même voulue). **La base cassée** : rattacher un vaisseau à un rotor, une
  charnière ou un piston, assembler, puis casser ce bloc (il en coûte ce bloc). Dans les deux cas, le joueur se retrouve
  au-dessus de sa limite et ne peut plus rien créer tant qu'il n'y repasse pas dessous.
- **Où en est un joueur** : `/spacecraft ship limit` (le vôtre) et `/spacecraft ship limit <joueur>` (opérateurs, même
  hors ligne) : « Alex : 4/8 vaisseaux et bases, limite du grade (dans le monde : 2 vaisseaux, 1 base ; Hangard : 1) »,
  puis la liste des vaisseaux comptés (dimension, position arrondie, nombre de blocs, ou « déchargé » ; 20 au plus, puis
  « … et N autres »), celle des bases (dimension, position d'un de leurs blocs fonctionnels, nombre de blocs
  fonctionnels ; 20 au plus) et une ligne par mod qui en range. Chaque ligne finit par l'identifiant de la grille : le
  numéro d'une base, ou les 8 premiers caractères de l'UUID d'un vaisseau (plus, si deux des vôtres commencent pareil).
  Dans votre propre liste, cliquer dessus prépare la commande de suppression. Hors ligne, la méta et l'exemption sont
  demandées à LuckPerms sans bloquer le serveur, puis notées comme ses dernières valeurs connues ; sans réponse en 5
  secondes, les dernières valeurs connues s'appliquent (sinon le réglage du serveur, sans exemption), et la réponse le
  signale.
- **Débris qui comptent** : les morceaux d'une scission de plus d'un bloc comptent pour le propriétaire du vaisseau,
  même quand c'est un adversaire qui les a arrachés (armes, explosion, éperonnage) ; un joueur peut ainsi se retrouver à
  sa limite sans l'avoir voulu. Recours : retrouver le débris dans la liste de `/spacecraft ship limit`, puis le
  supprimer (point suivant), le meuler ou le désassembler ; pour un administrateur, relever la méta du joueur ou lui
  donner l'exemption. Il n'y a volontairement pas de commande pour oublier un vaisseau sans le retirer du monde (la
  garde contre la duplication en dépend). De même pour une base : un adversaire qui coupe la liaison entre deux parties
  de la base d'une victime (armure meulée, explosion) en fait deux bases, soit + 1 pour elle. Elle ne perd rien, et
  refaire le lien n'est jamais refusé (le compte redescend).
- **Supprimer une de ses grilles** : `/spacecraft ship limit delete <id>`, ouvert à tous, pour une grille de son propre compte
  seulement. La commande décrit la grille (dimension, position, blocs retirés, têtes d'articulation, objets perdus) ;
  `… delete <id> confirm`, ou un clic sur le bouton, la supprime dans les 60 secondes. **C'est définitif** : ni blocs, ni
  contenu, ni composants rendus. Une grosse base disparaît en quelques ticks (512 blocs par tick au plus pour tout le
  serveur).
  - **Ce qui part** : le vaisseau entier, ou les blocs du mod de la base, avec les constructions portées par ses rotors, ses
    charnières et ses pistons. Un vaisseau seulement amarré (connecteur, train d'atterrissage, aimant) reste.
  - **Ce qui reste d'une base** : les blocs de Minecraft et des autres mods qui la touchent (murs, coffres et leur contenu).
    Sans bloc fonctionnel du mod, ils ne comptent plus dans la limite.
  - **Elle a changé depuis** : si la grille a plus de blocs, de têtes ou d'objets que ce qui a été décrit (un débris relié à
    une base, par exemple), rien n'est supprimé ; elle est décrite de nouveau, avec un nouveau bouton. Arrêtez d'abord une
    base dont les machines ou les foreuses remplissent les conteneurs.
  - **Refusé** si un joueur est à bord, aux commandes même à distance, ou tout près d'une base (vous compris) ; si un bloc
    fonctionnel ou un conteneur a été posé par un joueur hors de votre équipage ; si un conteneur sans poseur connu n'est pas
    vide (videz-le d'abord ; à bord de votre propre vaisseau, son contenu est à vous) ; si une tête d'articulation est à
    quelqu'un d'autre ; si un mod de protection interdit de casser un seul des blocs à retirer d'une base ; si la grille est
    illisible ou vient de changer de dimension. Un vaisseau posé dans la zone protégée d'un autre joueur reste à vous : vous
    pouvez l'effacer.
  - **Grille déchargée** : ses chunks sont chargés avant de la décrire, et de nouveau à la confirmation, 10 secondes au plus.
    Le serveur cherche deux grilles à la fois au plus : au-delà, réessayez dans quelques secondes. Introuvable, elle n'est
    pas oubliée : prévenez un administrateur.
  - Un point de réapparition ou une position GPS de la grille disparaissent avec elle. Chaque suppression est écrite dans le
    journal du serveur (joueur, grille, position, blocs, objets).

#### Les bases comptent aussi

- **Une base** est un groupe de blocs du mod posés dans le monde qui se touchent, avec au moins un bloc fonctionnel
  (batterie, cargo, réacteur, machine…) et plus d'un bloc en tout ; l'armure seule ne compte pas. Elle compte pour **un
  seul** joueur : celui qui y a posé le plus de blocs fonctionnels (à égalité, elle reste à celui qui l'avait). Aider un ami
  à construire ne lui prend donc rien tant qu'on n'y pose pas plus de blocs fonctionnels que lui. Une base dont aucun bloc
  n'a de poseur (blocs posés par commande, par un distributeur ou par le faux joueur d'un autre mod) ne compte pour
  personne. Ce que portent ses rotors, ses charnières et ses pistons compte avec elle.
- **Nouvelle base refusée à la limite** : poser un bloc fonctionnel qui commencerait une base **séparée** (à l'objet de bloc,
  à l'outil de construction, à la soudeuse sur une projection, par une soudeuse de vaisseau au nom de son propriétaire) est
  refusé avant que rien ne soit prélevé : « … ; ce bloc commencerait une nouvelle base (posez-le contre une base
  existante) ». La soudeuse de vaisseau affiche alors « Limite de vaisseaux et de bases du propriétaire atteinte ».
  **Toujours permis** : agrandir une base, y compris par un bloc posé au bout d'une rangée d'armure ou d'un tube qui part
  d'elle, relier deux bases (le compte baisse), et l'armure seule.
- **Conséquence de jeu** : à sa limite, on ne peut plus commencer au sol un nouveau vaisseau, ni souder dans le monde une
  projection séparée, dès son premier bloc fonctionnel. Construisez contre une base existante, ou assemblez votre base : une
  base qui devient un vaisseau ne change pas le compte (permis même à la limite).
- **Désassemblage, compte après l'opération** : − 1 pour le vaisseau désassemblé s'il comptait, + 1 si ses blocs remis au
  monde forment une nouvelle base (ils reviennent au propriétaire du vaisseau, sinon au joueur qui désassemble, jamais au faux
  joueur d'un autre mod : ses blocs restent publics). Un vaisseau redevient donc une base du même propriétaire même à la
  limite, avec tous ses rotors, pistons et charnières : leurs têtes restent attachées et ne comptent pas. Refusé si le compte
  dépasse la limite (vaisseau public désassemblé par un joueur à sa limite, par exemple) : « Limite de vaisseaux et de bases
  dépassée : 3/2 après le désassemblage, contre 2 aujourd'hui (…) ; il deviendrait une base ». Le désassemblage par commande
  d'opérateur n'est jamais refusé.
- **Suivi** : le mod ne tient le compte des bases qu'à partir du moment où une limite est en usage (réglage au-dessus de 0,
  ou un joueur dont le grade fixe une limite) ; avant, rien n'est calculé ni écrit : avec les réglages par défaut, ni
  `ship_bases` ni `ship_limits` n'apparaissent dans le dossier `data` du monde. Une fois démarré, le suivi continue (fichier
  `ship_bases`) ; les bases construites avant comptent à mesure que leurs chunks se chargent. Le fichier `ship_limits` (dernières
  limite et exemption connues, pour les contrôles hors ligne) ne garde que les joueurs dont le grade fixe une méta ou qui sont
  exemptés.
- **Bases fantômes** : une base dont le bloc a disparu pendant que son chunk n'était pas chargé reste comptée jusqu'au
  prochain chargement de ce chunk. Si ce chunk ne se charge plus, un administrateur l'oublie avec
  `/spacecraft ship limit forget_base <id>` (identifiant donné par `/spacecraft ship limit <joueur>`). Une
  base oubliée par erreur n'est pas perdue : encore chargée, elle revient aussitôt sous un nouveau numéro, et le compte ne
  change pas ; déchargée, elle revient au prochain chargement de ses chunks.
- **Dimension absente au démarrage** : le mod ne retire rien de lui-même. Les bases notées dans une dimension absente (mod
  retiré, ou monde qu'un autre mod ne crée qu'en cours de partie, comme Fantasy ou les mods multimondes) restent comptées et
  gardent leur numéro ; le journal donne leur nombre et leur dimension, avec la consigne `/spacecraft ship limit forget_base
  <id>` pour les oublier.
- **Approximations**, corrigées dès que la base est vue entière : une base plus grande que la zone chargée, découverte par
  deux bouts sans lien visible, peut compter deux fois ; deux bases voisines à moitié chargées peuvent n'en faire qu'une le
  temps du chargement ; une base détruite pendant qu'un des chunks qu'elle couvre n'était pas chargé reste comptée jusqu'à ce
  qu'il le soit (la liste donne sa position) ; après un assemblage ou une destruction, le compte peut retarder d'une
  demi-seconde (un peu plus sur un serveur chargé).
- **Contournements acceptés**, comme pour les vaisseaux : scinder volontairement une base (armure tirée depuis la base, blocs
  fonctionnels au bout, puis l'armure meulée) ; faire poser des blocs publics par les faux joueurs d'autres mods. Agrandir la
  base d'un autre peut la faire passer à soi par la majorité, même au-dessus de sa limite (jamais refusé).

---

## État d'avancement

La feuille de route complète se trouve dans `docs/ARCHITECTURE.md`, §10.

| Phase | Contenu | État |
|---|---|---|
| P0 | Fondations : projet Fabric 26.1.2, datagen, tests JUnit, GameTests serveur et client | fait ; reste : `/spacecraft version` |
| P1 | Socle industriel : minerais, composants, armures, grilles statiques, énergie, convoyeurs, kit de survie, raffinerie, assembleur | fait ; reste : essai réel à deux clients sur serveur dédié |
| P2 | Vaisseaux I : assemblage et désassemblage, rendu, physique 6 axes, collisions avec le terrain, train d'atterrissage, stations ancrées, pilotage, HUD, machines à bord | fait ; reste : terrain insensible aux chocs, vaisseau inoccupé figé loin des joueurs |
| P3 | Vaisseaux II, la vie à bord : marcher et sauter dans un vaisseau en mouvement, poser et casser des blocs à bord, menus en vol, sortie de poste debout, sièges passagers | fait (`docs/P3_DESIGN.md` §17 ; scission avec ré-attache des joueurs faite en P8) ; reste : essai sous latence réelle à deux clients, cape et fondu de caméra |
| P4 | Construction façon Space Engineers : squelettes, outil de construction, soudeuse, meuleuse, foreuse à main, dégâts de choc, blocs incassables à la main | fait (`docs/P4_DESIGN.md` §18) ; reste : campagne multijoueur, conflit de la touche G avec 26.1 |
| P5 | Survie spatiale : combinaison O2/H2, respiration et asphyxie, jetpack 6 axes (monde et à bord), apesanteur, générateur O2/H2, réservoirs, bouteilles, propulseur et moteur à hydrogène, salle médicale, réapparition (monde et vaisseau, même déchargé) | fait (`docs/P5_DESIGN.md` §17) ; reste : horizon artificiel, effet visuel du jetpack des autres joueurs, lampe de casque |
| P6 | Espace : dimension spatiale, astéroïdes (P6a) ; transitions orbitales, solaire spatial, réacteurs à uranium, gravité artificielle, balises et antennes GPS, roulis libre en zéro G (P6b) ; la Terre (carte de l'Overworld, seule entrée, montée au point correspondant), le Soleil, 15 tranches empilées et leurs passages, fermées en boucle verticale, fantômes de la tranche voisine, groupes d'astéroïdes répartis au hasard (P6c ; répartition v2 du 15/10/2026), Voie lactée procédurale (15/10/2026) | fait (`docs/P6B_DESIGN.md` §17 et §18, `docs/P6C_DESIGN.md`, bilan final) ; réinitialisation de l'espace du monde du joueur faite le 15/10/2026 ; reste : essai à la main avec Distant Horizons et un pack de shaders (relais d'antennes et terminal à distance écartés le 14/10/2026 ; commande à distance et caméras liées ajoutées pour la 0.3.0, toujours sans relais) |
| P7 | Pressurisation : pièces étanches, bouches d'aération, portes coulissantes et de hangar, souffle des brèches | fait (`docs/P7_DESIGN.md` §21 et §22 : pièces, persistance, bouche sur les réservoirs, respiration casque ouvert, souffle, porte de hangar, O2 qui suit l'assemblage, la scission et la fusion) ; reste : pièces mixtes monde/vaisseau (limite), voyants de la bouche, campagne à deux clients |
| P8 | Interactions entre grilles : connecteurs, collisions entre vaisseaux, entités à bord, scission et fusion, prédiction, rendu asynchrone | fait (`docs/P8_DESIGN.md`, bilans §3.5 à §9.7 et §20) ; reste : passage à pied entre membres amarrés (B9), campagne à deux clients réels, instance réelle avec Distant Horizons |
| P9 | Fonctions avancées : rotors, charnières et pistons, logique et terminal, outils de vaisseau, armes, projecteur de plans, bloc programmable | fait (`docs/P9_DESIGN.md`, bilans §4.8 à §10.5) ; reste : tests en serveur dédié et campagne PvP à deux clients, limites par lot |
| P10 | Petites grilles (`ShipEntity` à l'échelle 0,5) | reporté (évaluation : `docs/P9_DESIGN.md` §11) |
| Social | Onglets « GPS » et « Groupe » de l'inventaire : groupes de joueurs sans opérateur (alliance de tout le mod), points GPS personnels (HUD, format de Space Engineers, partage au groupe) | fait (`docs/SOCIAL_DESIGN.md`) ; reste : essai réel à deux clients, Xaero (absent de l'instance) |
| 0.3.0 | Tenues, peinture, formes en vitre, coques d'un seul tenant, siège et cabine passager, tri et fabrication, projecteur par couches ; commande à distance et caméra : prise en main d'un drone par antenne, vue déportée, pilote automatique, caméras (vue, zoom, balayage, verrouillage), caméras liées par antenne, drones-missiles sans ogive, programmes | fait, tests automatiques (`docs/REMOTE_CONTROL_DESIGN.md`) ; reste : essai en jeu, et sur serveur dédié avec deux clients |
| 0.4.0 | Blocs en relief : modèles détaillés pour les blocs du mod, dix-huit blocs à leur taille de Space Engineers (anciens modèles gardés), grand conteneur de 729 emplacements, tourelles de 3 × 3 × 3 ; écrans pour programmes, bouclier et champs de force, angle de la gravité, six barres d'outils par poste, réglages copiés d'un bloc à l'autre, menu K à plusieurs blocs, établi et fours à bord, sons du mod | fait, tests automatiques (`docs/REFONTE_BLOCS_PLAN.md`) ; reste : essai en jeu par des joueurs |

Les documents de conception cités ici et dans le code (`docs/ARCHITECTURE.md`, `docs/P9_DESIGN.md`…) ne sont pas publiés.
Ce qui reste, en quatre points principaux : vitesses, altitudes et puissances fixées dans le code, conflit de la touche G (palette de construction et « actions
rapides » de 26.1), aucune campagne réelle sur serveur dédié avec deux clients sous latence, instance réelle avec Distant
Horizons et un pack de shaders jamais vérifiée.

### Ce qui fonctionne aujourd'hui

Ces fonctions sont couvertes par des tests automatiques (JUnit et GameTests) :

- L'industrie : raffinerie et assembleur alimentés par des conteneurs via les convoyeurs, arrêt sans énergie, priorités et rationnement, charge solaire des batteries, persistance des inventaires, des charges et des files d'attente, batterie qui garde sa charge quand on la casse.
- L'équilibrage de l'énergie : les quatre cibles du tableau [Ordres de grandeur](#ordres-de-grandeur) sont recalculées à chaque build sur des journées complètes (`EnergyBalanceTest`).
- Les grilles statiques : fusion et scission quand on pose ou casse un bloc, et blocs de grille immobiles face aux pistons.
- L'assemblage et le désassemblage sans perte ni duplication, sauvegarde et rechargement compris.
- Le vol 6 axes avec amortisseurs et gyroscopes, le vol stationnaire, le décollage et l'atterrissage sur train.
- Les collisions avec le terrain : arrêt contre un mur, pose au sol.
- Le fonctionnement à bord : une raffinerie alimentée par batterie, un panneau solaire qui recharge une batterie.
- La vie à bord (P3) : marcher, sauter et s'accroupir dans un vaisseau qui vole à 50 m/s en tournant à 0,5 rad/s sans traverser le pont ni trembler, élan conservé en sautant hors d'un vaisseau en mouvement, casse et pose de blocs à bord, portes et trappes vanilla, menus des machines en vol, sortie de poste debout, reconnexion à bord, joueur distant vu de façon stable (joueur simulé), en solo et sur serveur dédié sans expulsion.
- La survie : respiration et asphyxie, recycleur sous l'eau, jetpack (vol stationnaire, plafond de vitesse, apesanteur, vol dans un hangar de vaisseau en mouvement, sortie avec amortisseurs relatifs, serveur dédié sans expulsion ; dégâts en vol stationnaire dans l'Overworld et en apesanteur — coup de zombie, flèche, `/damage`, explosion, asphyxie, choc, feu, mur percuté à 30 m/s — sans perte d'altitude, jetpack allumé et recul freiné, dérive en apesanteur avec le recul ajouté, en solo et sur serveur dédié), gaz par les convoyeurs (générateur, réservoirs, bouteilles, propulseur et moteur à hydrogène), stations de soin et réapparition dans le monde, à bord et sur un vaisseau déchargé.
- La pressurisation : pièces étanches et brèches (monde et vaisseau), blocs en construction non étanches, vitres et tapis selon leurs tags, fusion et scission par une porte sans perte d'O2, O2 sauvegardé avec les chunks et avec les vaisseaux (monde rouvert, chunks déchargés puis rechargés : valeurs exactes), porte coulissante (groupe, 9 ticks, obstruction, à bord), bouche d'aération sur de vrais réservoirs d'oxygène (durées, conservation, énergie, admission atmosphérique), chaîne générateur O2/H2 → réservoir → bouche → pièce où l'on respire casque ouvert dans un air irrespirable, brèche qui vide la pièce et referme le casque ; souffle qui pousse objets et joueurs vers la brèche (monde et à bord, borné, sans expulsion sur serveur dédié) ; porte de hangar de 4 × 3 étanche, franchie à pied et par un petit vaisseau, qui ne se referme pas sur lui ; pièce assemblée en vaisseau puis désassemblée sans perte d'O2 ni souffle.
- L'espace : transition d'un vaisseau piloté de l'Overworld à l'espace et retour par la Terre (montée au-dessus du point correspondant, rentrée par une face, rotation du repère), avec son pilote et un second joueur debout à bord, vitesse conservée, maillage réutilisé (solo et serveur dédié sans expulsion), joueur seul en vol créatif, reconnexion à bord d'un vaisseau passé dans l'autre dimension, garde anti-duplication ; passages entre tranches (vaisseau piloté et équipage, groupe amarré, jetpack en orientation libre, Y global continu, pause de 2 images d'écran de chargement) et par la boucle verticale (de −7 à +7 et inversement, HUD, GPS) ; fantômes de la tranche voisine (vaisseaux, joueurs inclinés et équipés, aucune image sans le vaisseau quand lui ou l'observateur passe, par de vrais passages, y compris par la boucle) ; vide sans fond (spectateur et objet sous les blocs de la tranche −7, puis passage par la boucle en survie) ; carte des biomes, Terre et Soleil dans le ciel depuis toutes les tranches (aussi avec Sodium et Iris), vaisseau caché par la Terre ; solaire spatial (ombres, ombre de la Terre), réacteurs, gravité artificielle (monde et à bord), registre et HUD GPS (entre tranches).
- L'eau, la lave et les cultures de l'espace : sources et écoulements figés, ni mélange ni feu de lave, seaux conservés, glace qui fond en source immobile ; plantes qui ne poussent, d'elles-mêmes ou par la poudre d'os (joueur, distributeur), que dans une pièce pressurisée à 50 % ou plus, et qui gardent leur stade quand la pièce fuit ou n'est plus chargée ; tout reste vanilla dans l'Overworld.
- La scission et la fusion de vaisseaux (P8) : un vaisseau coupé en deux devient deux vaisseaux (masses, vitesses et quantité de mouvement conservées, contenus, construction, oxygène, pilote, joueurs debout, objets posés, balises, liens de réapparition et d'amarrage), un morceau sans collision tombe en objets ; deux blocs de fusion alignés réunissent deux vaisseaux sans perte (objets et créatures de l'absorbé compris), refus motivés ; sauvegarde et rechargement, garde anti-duplication ; à l'écran, aucune image sans le morceau ni sans l'absorbé, aucun saut du morceau.
- L'amarrage (P8) : connecteurs prêts puis verrouillés par P (jamais prêts dans une même construction articulée : tête de piston, de rotor ou de charnière face à son vaisseau, tête d'un piston du monde face au monde), groupe qui vole d'un bloc (rigide aussi à l'image), réseaux partagés, trains et plaques sur un autre vaisseau (pas de reverrouillage après P tant qu'ils touchent ; verrou posé avec P qui tient en vol), remorquage (saisie du vaisseau d'un autre équipage à 20 m/s en virage, refus motivés (tête d'articulation, contre-saisie, y compris contre un tiers, automate, étranger à bord sans PvP, assis ou debout, épave déjà saisie), sauvegarde, arrachement au-delà de la tenue réglée, remorqueur tourné à deux patins, patins de la coque et d'une tête de rotor additionnés, pilote assis sur une tête, groupe statique, prise relâchée par un étranger monté à bord sans PvP, tête libre jamais rattachée au vaisseau saisi, fusion du vaisseau saisi ou d'une de ses têtes, connecteur automatique coupé, amarrage à la main refusé par connecteur et par patin, remorqueur endormi qui saisit une seconde épave), touche P et HUD sur toute la construction articulée (plug rétractable au sol et sur une station, plusieurs paires en un appui, droits des propriétaires, `lock_toggle` limité à sa grille), transit orbital d'un groupe avec ses objets et créatures, en solo et sur serveur dédié.
- Le trieur de convoyeurs et le connecteur Éjecter : seuls les objets de la liste passent (ou, en liste noire, tous sauf eux), de l'arrière vers l'avant, 32 par cycle au plus vers les conteneurs, sans énergie ni à l'arrêt rien ne passe ; ni gaz ni tirage d'une machine à travers le trieur, sauf les demandes de la file d'un assembleur (dans les deux sens, à travers plusieurs trieurs, à bord d'un vaisseau ; bloquées par le réglage, l'arrêt, le manque d'énergie, un objet hors du filtre ou un bloc d'un autre joueur) ; entrées gardées jusqu'à la fin de la file, puis retriées ; rien ne repart écran ouvert ; l'énergie passe ; avant plein, aucune destination à l'avant, débit de l'éjecteur épuisé et boucle sans perte ; sortes refusées qui n'affament pas les suivantes ; filtre gardé à la sauvegarde, à l'assemblage et au désassemblage ; cases fantômes qui ne créent ni ne consomment rien (tous les clics de l'écran, paquets d'indice invalide ou périmés, entonnoirs, meulage) ; filtre réservé à l'équipage, zone protégée comprise ; droits d'échange sous protection active (cargo d'un autre joueur derrière ou devant, connecteur Éjecter d'un autre joueur au bout du réseau d'une foreuse) ; objets éjectés détruits sans aucune entité au sol ni dans l'espace, annonce bornée aux seuls joueurs proches, cargos remplis d'abord, débit réglable (0 : désactivé), grand conteneur de 729 piles vidé en moins de 40 s, coût d'un passage, port obstrué (bloc, coque d'un autre vaisseau, chunk non chargé), connecteur verrouillé ou prêt en face, hors service, sans rien perdre ; de bout en bout, un vaisseau minier qui fore un mur de pierre et de fer, détruit la pierre taillée et garde le fer brut.
- Les objets et créatures à bord (P8) : ils suivent le vaisseau en translation, rotation et accélération, à travers une sauvegarde et un passage en orbite, plafonds respectés.
- La pluie et la neige sous les vaisseaux : cabine en vol stationnaire et posée, vol à 20 m/s en tournant, incliné de 30° ; joueur et enderman au sec, feu non éteint, trident Impulsion refusé sous la coque ; ni neige, ni glace, ni chaudron rempli dessous, vaisseau garé pas réveillé par la neige sous sa coque ; rien dans l'espace ; des vaisseaux géants éloignés ne coûtent rien. Côté client, pas de pluie dessinée sous un toit (contre une référence exacte, aussi en vol et incliné), son étouffé dans la cabine, pas d'éclaboussures sous la coque ; mêmes résultats avec Sodium et Iris ; coûts bornés.
- La prédiction du vaisseau piloté (P8) : réponse au tick qui suit l'appui sous 200 ms de latence simulée dans chaque sens (contre 12 ticks sans), aucune correction en vol régulier, atterrissage et scission en vol sans saut visible, coupée amarrée puis reprise au déverrouillage, en solo et sur serveur dédié.
- La logique (P9) : minuterie au tick près et en boucle, capteur qui ouvre et referme une porte au passage d'un joueur (même sur un vaisseau tourné), contrôleur qui démarre un réacteur sur batterie faible, boutons visés là où le modèle les dessine (six orientations, vaisseau penché, vrais clics droits avec capture, aussi avec Sodium et Iris : seule la liste du bouton visé part, rien hors des boutons), terminal (liste exacte de 300 blocs en 0,3 ms, renommage et groupes qui survivent à l'assemblage et au rechargement ; énergie par type et par appareil : sommes exactes, bloc éteint à 0, grille amarrée comptée, rien des blocs d'autrui), barre du poste en vol (propulseurs, amortisseurs, verrouillage d'un connecteur), droits entre grilles amarrées.
- Les outils de vaisseau (P9) : un vaisseau étroit lancé à 1,5 m/s traverse un astéroïde en le forant (butin entier au cargo, ni choc ni objet au sol) ; tunnel de 3 × 3 exact, coins compris, d'un vaisseau droit et d'un vaisseau tourné d'un quart de tour, tunnel sans trou d'un vaisseau en lacet de 45° et d'un vaisseau incliné de 45°, foreuses côte à côte qui ne forent et ne comptent chaque bloc qu'une fois, foreuse sur piston qui creuse un tunnel carré ; capture du tunnel carré dans un astéroïde (aussi avec Sodium et Iris) ; cargo plein ou composant manquant sans perte, meuleuse sans duplication qui ne touche jamais son vaisseau, soudeuse qui répare et construit, protections ; foreuses équipées depuis la barre du poste, qui forent au clic gauche tenu sans casser le bloc visé et s'arrêtent au relâchement ; animation de minage des foreuses (à main et de vaisseau) vue par un autre joueur : fissure qui suit le bloc entamé et s'efface à sa casse ou à l'arrêt, casse vanilla, bornes par tick dans la neige, coût de 4 foreuses regardées ; captures des fissures, aussi avec Sodium et Iris.
- Les foreuses et les blocs du terrain : chaque minerai vanilla (variantes ardoise des abîmes, redstone éteinte et allumée, quartz et or du Nether, débris antiques), chaque minerai du mod, 29 blocs courants (pierre, terre, sable, gravier, netherrack, pierre de l'End, glaces…) et 13 blocs construits ou du décor (obsidiennes, briques, fer, bûche, laine, foin, bibliothèque, verre, feuilles, toile, melon, coffre) forés par la foreuse à main, au vrai clic droit, et par la foreuse de vaisseau, avec le butin d'un outil en diamant et l'expérience des minerais ; bedrock, barrière, cadre de l'End, ardoise renforcée, bloc de commande et armure épargnés ; balayage du registre : seuls les blocs incassables, les fluides et les blocs de grille sont épargnés ; clic droit à la foreuse sur les 1 178 blocs forables : il lance le forage sur chacun des 33 minerais, seuls des blocs fonctionnels (conteneurs, portes, boutons, enclumes, pots de fleurs…) gardent leur usage ; obsidienne forée selon sa dureté, coffres vidés dans l'inventaire ou au cargo (contenu au sol pour un coffre d'autrui, rien de partiel quand le cargo est plein), boîte de Shulker qui garde son contenu, portes et lits forés une fois, recensement sans duplication de coffres, double coffre, boîte et pupitre ; ni à travers un bloc épargné ni dans une station, zones protégées, 8 blocs au plus par tick, coût de 4 foreuses dans des blocs construits ; au client, le clic droit tenu sur un mur de redstone le fore.
- L'expérience des minerais : paliers de rareté à la pioche sur les 14 blocs (16 casses chacun), rien avec Toucher de soie ni en créatif ; orbes de la foreuse à main ramassées par le foreur ; expérience de la foreuse de vaisseau remise au pilote assis (rien pour un pilote en créatif), orbes regroupées sans pilote, une seule fois pour un bloc retenu par un cargo plein ; ni balles, ni missiles, ni cratère, ni explosion sans joueur ne donnent d'expérience ; Raccommodage servi d'abord ; 4 foreuses dans l'uranium en 0,1 ms par tick (médiane), moins d'orbes que de blocs minés.
- Les armes (P9) : inactives par défaut sur un serveur dédié et activées par commande ; gatling équipée depuis la barre du poste qui tire en vol avec les munitions du cargo (au coup près, sans duplication, sans recul) ; balles qui touchent un vaisseau à 100 m/s ou en rotation, abîment les blocs jusqu'à la scission ; règle PvP, tir ami, zones et vaisseaux protégés ; missile qui abîme un autre vaisseau, même en mouvement ; tourelles qui abattent un monstre en mouvement depuis un vaisseau en vol, sans tirer à travers leur coque ni sur l'équipage ; TNT et creepers qui abîment les blocs du mod ; traceurs alignés sur les canons à 50 m/s (mêmes captures avec Sodium et Iris) ; 500 balles en 0,3 ms par tick ; gatling sur une tête de rotor qui tire dans l'axe de la tête ; salve lancée par un programme, actions de tir refusées sans effet (programme compris) quand le serveur coupe les armes ; armes gardées par les plans et posables par une soudeuse depuis la projection. Dégâts des armes sur tous les blocs : temps de destruction mesurés à la gatling sur seize blocs (terre 0,2 s … obsidienne 1,6 s comme la pierre de l'End, réacteur 2,9 s), blocs fonctionnels posés par le tireur abîmés, fissures et réparation sans tir, butin et contenu des coffres (monde et bord), bedrock et fluides intouchables, zones protégées, mode aventure et règle de jeu respectés, réservoir plein et lance-missiles chargé qui explosent, rafale de 25 balles par tick contre du terrain en 0,4 ms par tick (médiane) ; capture des fissures sur la pierre d'un mur et d'un vaisseau. Tourelle à 1 000 m : portée bornée de 16 à 1 000 m (96 par défaut, anciennes sauvegardes relues), réglée au clavier dans son écran ; balles d'une tourelle réglée à 300 m qui touchent un monstre à 250 m et ne dépassent jamais 300 m ; ghast à 900 m filant en travers, visé au point d'interception exact et touché ; recherche de cible à 1 000 m dans un monde peuplé (≈ 300 entités, 6 vaisseaux) en 0,1 à 0,2 ms au pire, 20 tourelles en 0,02 à 0,14 ms par tick. Tourelle lance-missiles : contenu, portée bornée de 16 à 2 000 m (800 par défaut) et réglée au clavier, monstre abattu avec les missiles d'un cargo (salve dosée, munitions comptées), vaisseau étranger touché mais jamais un allié ni l'équipage, pas de tir sans munitions, énergie ou ligne de vue ni à travers sa coque, monstre à 305 m ignoré par une tourelle réglée à 300 m, missile orphelin éteint à 300 m, missile qui traverse des chunks chargés non simulés puis disparaît au bord des chunks chargés sans en charger, 6 missiles sur 6 au but à 500, 1 000 et 2 000 m (vaisseau fixe ou en mouvement), explosion de la tourelle chargée détruite, recherche à 2 000 m en 0,2 ms au pire et 20 tourelles en 0,05 à 0,18 ms par tick, 100 missiles guidés en vol en 0,13 à 0,17 ms par tick ; captures de la tourelle au repos, au tir et à bord d'un vaisseau (tête orientée sur la cible côté client, aussi avec Sodium et Iris).
- Le projecteur de plans (P9) : capture d'un vaisseau à l'objet (droits, quotas, taille), fichier de bibliothèque écrit atomiquement et relu, copie gardée par le projecteur ; hologramme aligné dans le monde et sur un vaisseau en vol (mêmes captures avec Sodium et Iris), un vaisseau qui projette son propre plan se répare avec sa soudeuse et ses cargos ; soudeuse à main qui pose puis soude les squelettes projetés depuis l'inventaire ; douze soudeuses qui construisent une projection de 50 blocs avec exactement 100 plaques ; mauvais blocs et blocs en trop signalés ; hologramme de 4 096 blocs maillé en 19 ms.
- Les articulations (P9) : tête payée sans duplication, rotor à la vitesse demandée au sol et en vol, contre-rotation de la coque (moment cinétique conservé), limites, piston, verrou, arrêt sans énergie, arrêt devant un mur, le terrain, un autre vaisseau ou un joueur, calage sous charge, joueur debout sur une tête qui tourne, scission de la tête, sauvegarde, transit orbital ; pilotées par une minuterie, un contrôleur d'événements (angle en degrés), un bouton, la barre d'un poste et le terminal ; foreuse sur une tête de piston qui avance à mesure que la roche est dégagée ; plan d'un vaisseau à articulation ; vaisseau basculé portant des blocs logiques qui se désassemble ; limite d'articulations par groupe ; tête libre déjà reliée à la construction de la base (connecteur verrouillé sur le vaisseau de la base, sur un vaisseau amarré à lui, ou deux côtés fixés au monde ou à une station ancrée) jamais rattachée, aucune autre créée, rattachée une fois déverrouillée ; à l'écran, base et tête jointives à toute fraction d'image (aussi avec Sodium et Iris).
- Le bloc programmable (P9) : programme qui lit une batterie et allume des propulseurs, réagit à un capteur, se lance par minuterie, bouton ou argument, garde ses variables à travers une sauvegarde, une scission et une fusion ; boucle sans fin arrêtée au quota sans aucun effet ; 50 programmes lourds étalés sur 5 ticks dans le budget du serveur ; 10 000 programmes aléatoires sans plantage ; éditeur (saisie, erreur en direct, sortie) ; rotor orienté à l'angle demandé en degrés, aussi après plusieurs tours, soudeuses coupées quand la projection est achevée.
- Les écrans des programmes : les trois tailles posées sur les six faces, soudées, meulées, assemblées et désassemblées couchées ; exemples du README avec de vrais conteneurs ; dernière page gardée et bandeau (erreur, arrêt, coupure, destruction), aucun faux bandeau après un assemblage, une scission ou un rechargement ; page absente des plans et des copies créatives ; écran d'un autre joueur intouchable ; paquets hors bornes refusés ; rien n'est envoyé pour un écran inchangé ni à un joueur éloigné ; même image dans le monde et à bord.
- La revue de sécurité de P9 : un joueur qui colle ses blocs contre la base d'un autre (ou s'amarre à son vaisseau) ne commande, ne lit et ne liste aucun de ses blocs (minuterie, terminal, programme, édition des listes) ; bouton « utilisable par tous » aux droits de son propriétaire ; base d'articulation qui ne capture pas la tête du vaisseau d'un autre ; files des programmes par joueur ; quota de la file différée ; blocs désassemblés au propriétaire du vaisseau ; outils et armes sans propriétaire inertes en multijoueur ; animaux et villageois épargnés par défaut ; plans bornés et partagés en mémoire ; écran ouvert à distance revérifié.
- Casser oui, fouiller non (multijoueur) : un joueur non allié casse à la main, meule et abîme aux armes ou à la TNT le vaisseau protégé et la station d'un autre, mais n'ouvre ni ses cargos, ni ses écrans, ni son terminal, ni ses coffres, tonneaux, fours et boîtes de shulker vanilla (refus affiché, aucun menu reçu, couvercle fermé, vérifié côté client sur un vrai serveur dédié) ; coéquipier et opérateur les ouvrent ; conteneur généré public ; double coffre à la règle la plus stricte ; contenu au sol quand on détruit, jamais avalé par la meuleuse ; entonnoirs, wagonnets-entonnoirs, convoyeurs et connecteurs qui n'échangent qu'entre alliés ; zones protégées et mode aventure respectés.
- Les chocs du personnage : jetpack lancé contre un mur à 5, 15, 25, 35 et 50 m/s (rien, 0,9, 5,1, 11,5 points, mort), piqué et descente du jetpack (2,7 points à 20 m/s), jetpack coupé en l'air (chute vanilla exacte à 5,5, 10,5 et 20,5 blocs, depuis le sommet en montée, élan compté en descente, coups reçus aussitôt), dérive contre une coque immobile et contre une coque qui s'éloigne (vitesse relative), et les faux positifs (atterrissage doux, décollage, frôlement, marche, téléportations, passage de tranche, changement de dimension, réapparition, siège, attache et détachement, vaisseau qui accélère avec le joueur à bord, poussée par un vaisseau lent, décompression), en solo et sur serveur dédié.
- Les dégâts de collision : un petit et un grand vaisseau lâchés à 5, 10, 20, 40, 70 et 100 m/s (rien, éraflures, pénétration, épave ; petit vaisseau pulvérisé à 100 m/s), surplus qui traverse la coque puis s'arrête, nez en armure lourde qui protège, éperonnage qui abîme les deux vaisseaux, occupant assis indemne, blessé ou tué selon la vitesse, réservoir d'hydrogène plein ou lance-missiles chargé qui explose (vide : non), vaisseau posé jamais abîmé, coût d'un crash borné et réparti sur plusieurs ticks.
- La construction : squelette posé pour une unité, soudure jusqu'au fonctionnement puis 100 %, meulage qui rend exactement les composants (bilan d'inventaire nul), composants manquants, inventaire plein, blocs incassables à la main, explosions et chocs sans duplication, assemblage et désassemblage de vaisseaux à blocs incomplets sans perte, construction et soudure à bord d'un vaisseau en vol, persistance après rechargement.
- La commande à distance et la caméra (0.3.0) : prise en main par antenne et chaque refus dans l'ordre (droits d'abord, sans rien dire d'un drone d'autrui), fins de session, corps immobile et intouchable, vue déportée qui suit le drone (chunks, entités, sons) ; pilote automatique qui atteint ses points à moins de 2 m, coupures et plafond par propriétaire ; interception d'une cible qui file à 20 m/s ; chaîne complète caméra, verrou, attaque, contre un vaisseau et contre une station, réservoir du nez qui explose au point d'impact ; caméras liées par antenne (liste, « Joindre », droits, pas de relais) ; station figée hors simulation ; programmes (balayage lu au lancement suivant, verrou puis attaque jusqu'au choc, construction seule).

### Limites connues

Points importants pour un joueur dans la version actuelle :

- **Multijoueur et compatibilité non éprouvés en conditions réelles.** Aucune partie à deux vrais clients sur un serveur dédié avec de la latence n'a été jouée : les tests vérifient un client réel (et des joueurs simulés) sur un vrai serveur dédié, sans expulsion. Distant Horizons et les packs de shaders Iris n'ont pas été essayés dans une vraie instance (Sodium et Iris sans pack le sont, par les tests).
- **Vie à bord.** Pas de forces fictives : une forte accélération ou un choc ne projette pas les joueurs debout. À bord, l'établi, le four, le haut fourneau et le fumoir fonctionnent, portes, trappes et portillons s'actionnent ; les autres blocs vanilla qui ont un inventaire ou un écran (tonneau…) sont inertes (leur contenu est gardé et rendu à la casse) ; les plantes n'y poussent pas (prévu plus tard). Pour passer à pied d'un vaisseau à un autre vaisseau amarré, il faut sauter.
- **Touche G.** La palette de l'outil de construction partage la touche G avec les « actions rapides » de Minecraft (depuis 26.1) : réassignez l'une des deux.
- **Dégâts de collision.** Les chocs abîment les blocs du mod (vaisseau et station heurtée), usent et cassent les blocs vanilla embarqués (sauf les blocs immunisés, bedrock ou barrière, qui transmettent le choc sans s'abîmer ; une porte ou un lit embarqué ne casse qu'à moitié, et une TNT écrasée n'explose pas) et creusent le terrain (cratère, sauf règle de jeu désactivée) ; le vaisseau s'écrase sur place, il ne laboure pas le terrain ; un choc ne se propage pas dans une station ni d'un vaisseau amarré à l'autre. Un réservoir d'hydrogène ou un lance-missiles détruit par une TNT n'explose pas encore (seulement par un choc ou une arme).
- **Collisions entre vaisseaux** (P8) : les vaisseaux se heurtent, s'abîment des deux côtés et se posent les uns sur les autres (un groupe amarré par les coques de tous ses membres) ; mais une forme plus fine qu'un demi-bloc peut passer entre deux points de la coque de l'autre, et une pile de plus de huit vaisseaux se stabilise lentement.
- **Scission et fusion** (P8) : un lien d'amarrage dont le partenaire n'est pas chargé au moment de la scission est rompu à son retour ; un objet posé sur un vaisseau mais dont le chunk était déchargé pendant la scission ne suit pas le morceau. Un arrêt brutal du serveur pendant une sauvegarde, juste après une scission, peut dupliquer le morceau (même risque que les portails vanilla).
- **Articulations** (P9) : articulations infiniment rigides, sans rupture ; un piston ou un bras appuyé ne pousse pas le vaisseau, il s'arrête ; le tube du piston n'a pas de collision ; pour passer à pied de la base à la tête, il faut sauter ; une articulation qui ferme une boucle reste immobile (conflit). Le rattachement d'une tête libre n'en ferme jamais : il est refusé si la tête est déjà reliée à la construction de sa base. Une boucle peut encore se former après coup : connecteur de la tête verrouillé sur un vaisseau lui-même amarré au vaisseau de la base, ou fusion de deux vaisseaux qui portent chacun un bout d'articulation.
- **Pluie et neige** sous les vaisseaux : pas d'éclaboussures sur les coques ; sous un toit mince ou incliné, la pluie s'arrête jusqu'à un bloc au-dessus du toit ; un chaudron posé sur un vaisseau ne se remplit jamais et la foudre ne frappe jamais un vaisseau ; « voir le ciel » (`canSeeSky`, utilisé par exemple par les capteurs de lumière de Minecraft) ignore les vaisseaux ; un vaisseau au-dessus de la hauteur de construction n'abrite pas ; avec un pack de shaders (Iris), les surfaces de la cabine peuvent paraître mouillées ; la neige au bord d'un vaisseau garé (à un bloc de sa boîte) peut encore le réveiller ; au bord exact d'un toit, une créature portée par un vaisseau en vol peut rester mouillée ou sèche un tick de trop, et le trident Impulsion peut être annoncé par le client puis refusé par le serveur, ou l'inverse ; sous le bord d'un auvent, la pluie dessinée peut s'arrêter ou déborder d'un demi-bloc (visuel seul) ; un vaisseau qui grandit au-delà de sa taille passée refait sa carte de pluie (moins d'une milliseconde pour 5 000 blocs), et cette carte occupe au plus 8 Mio par axe.
- **Masses simplifiées.** Les blocs vanilla pèsent selon leur matériau et leur forme, mais le contenu des inventaires ne pèse rien.
- **Batteries meulées.** Une batterie démontée rend ses composants, pas sa charge (comme dans Space Engineers).
- **Mondes existants.** Les batteries chargées avec l'ancien équilibrage (1 MWh) sont ramenées à la nouvelle capacité au chargement.
- **Réglages fixés dans le code.** Les vitesses, les altitudes, les puissances et les masses ne se changent ni en jeu ni par un fichier (`ShipSettings`, `BlockDefinitions`). Les autres réglages se changent en jeu et se gardent avec le monde : les règles des armes avec `/spacecraft weapons` ; la taille des vaisseaux et des plans, la limite par joueur, les groupes, l'amarrage, les blocs vanilla, la commande à distance et les caméras avec [`/spacecraft config`](#réglages-du-serveur-spacecraft-config).
- **Programmes** (P9) : pas de fonctions écrites par le joueur ni de listes modifiables ; une action ne prend effet qu'à la fin du lancement (une propriété relue juste après ne la voit pas encore) ; 64 actions par lancement ; la sortie n'est pas traduite.
- **Armes.** Les munitions n'arrivent que par les convoyeurs ; une tourelle ne voit que les chunks chargés par le serveur (160 m autour d'un joueur sur un serveur par défaut), même réglée à 1 000 m (gatling) ou 2 000 m (lance-missiles), et un missile disparaît au bord des chunks chargés ; la tête d'une ancienne tourelle d'une case occupe la case au-dessus de sa monture sans y avoir de collision ; un traceur peut s'arrêter à l'écran sur un membre d'équipage que la balle traverse en réalité ; non testées sur un vrai serveur dédié avec plusieurs joueurs.
- **Espace.** Balise et antenne ne font que signaler leur grille au GPS (portée 2 km au plus) ; l'antenne diffuse le nom du vaisseau qui la porte, et relie la commande à distance et les caméras de sa construction. Pas de relais d'antennes ni d'inventaire à distance, choix voulu. Une balise ne reçoit pas : on voit toutes les balises actives dont on est à portée. Les blocs (astéroïdes, constructions) de la tranche voisine ne sont jamais visibles à travers une frontière, ni ses objets et créatures ; pas de collision ni de tir à travers une frontière. Le joueur qui change de tranche voit 2 images d'écran de chargement. Les LOD de Distant Horizons ne sont pas masqués par la Terre ; la Voie lactée n'est pas vérifiée avec Distant Horizons ni avec un pack de shaders. Au-delà de 16 chunks de vue, l'espace coûte cher au client (voir [L'espace](#lespace)).
- **Survie.** Pas de lampe de casque ni d'horizon artificiel. Le jetpack des autres joueurs n'a pas d'effet visuel.
- **Chocs du personnage.** Seuls les blocs et les coques de vaisseaux comptent (pas les bateaux, shulkers ou créatures) ; le même message de mort (« s'est écrasé contre un mur ») vaut pour le sol et les coques ; un vaisseau qui s'arrête net sans heurter quoi que ce soit ne projette pas les joueurs à bord (pas de forces fictives). Sur un serveur, le serveur rejoue aussi les coques en mouvement autour d'un joueur qui n'est pas à bord (à pied, en jetpack, en planeur) : un client modifié ne les traverse plus, et une coque qui passe sur un joueur immobile le pousse, jamais à travers un bloc du monde (vitre, porte fermée, mur), ni à travers la coque elle-même, même arrêtée, ni dans un autre vaisseau : il sort par un autre côté, ou reste. **Écrasé** (un vaisseau se pose sur vous, sur un sol plat comme dans un creux, apparaît sur vous — plan imprimé, vaisseau restauré —, ou vous plaque contre un mur, le terrain ou un autre vaisseau, sans aucune sortie) : vous restez à votre place, jamais dans le vaisseau, et vous suffoquez comme dans un mur (un demi-cœur par demi-seconde, message de mort de vanilla) jusqu'à vous dégager : creusez sous vos pieds et descendez, meulez le bloc qui vous écrase, ou attendez que le vaisseau reparte ; si la coque laisse au moins 0,6 bloc sous elle, vous passez accroupi ou allongé, comme sous un plafond, et ne suffoquez plus (vous n'entrez pas pour autant dans la coque, et restez baissé tant qu'elle vous couvre, même si elle repart) ; impossible de monter à travers la coque, ni de vous attacher au vaisseau au travers. Dans le doute (le serveur n'a pas vu l'écrasement commencer : vous vous connectez sous un vaisseau posé), vous êtes coincé de même ; il retient 5 minutes, d'une connexion à l'autre, de quel côté le vaisseau est arrivé. Dans un bateau, un wagonnet ou à cheval, votre monture reste coincée sous le vaisseau, ne saute pas au travers, et vous suffoquez de même ; vous n'en descendez jamais dans une coque ni au travers d'une porte ou d'une trappe (vous restez à sa place) ; sous une coque basse, vous en descendez accroupi, ou allongé, comme sous un plafond, et vous le restez tant que la coque vous couvre. Assis sur un siège posé dans le monde, vous n'êtes pas écrasé tant que vous y restez ; à la descente, vous restez à sa place, coincé si une coque l'occupe. Une porte ou une trappe du vaisseau qui se ferme sur vous dans l'embrasure vous laisse sortir d'elle, comme dans vanilla, vaisseau arrêté ou en mouvement ; seules les cases du vaisseau dont la forme vient de grandir suivent cette règle (en pratique les portes, trappes et portillons, ainsi que les blocs d'autres mods qui changent d'état sans vérifier que la place est libre), chacune à son tour (une porte double refermée en deux clics vous laisse sortir aussi) : le reste de la coque qui vous recouvre garde la règle de l'écrasement (une trappe refermée ne libère pas un joueur coincé sous un plancher). Rien en créatif ni en spectateur ; en solo aussi. Les créatures ne sont pas concernées. Un joueur que le serveur ne peut plus suivre près d'un vaisseau (plus de 3 s sans nouvelles pendant une correction, vaisseau très rapide arrêté net) est sorti de l'emprise de ce vaisseau, une fois, plutôt que d'y rester. Un élément mince lancé assez vite peut encore passer à travers un joueur, pour tous les clients : vitre ou barreaux au-delà d'environ 14 m/s, porte au-delà de 15 m/s, paroi d'un bloc au-delà de 30 m/s (vitesse du point de la coque).
- **Orientation libre** (roulis en apesanteur) : la boîte de collision du joueur ne tourne pas (tête en bas, vos jambes traversent visuellement un plafond bas ; pas de passage « couché » dans un conduit d'un bloc) ; quand le regard passe par la verticale, le lacet vu par Minecraft saute de 180° (sans effet dans le mod ; un autre mod qui le lit peut s'en étonner) ; pendant la demi-seconde où le corps se remet droit (entrée en apesanteur, redressement), la souris agit comme d'habitude et le tangage est borné à ±89° de l'horizontale (le regard reste à au moins 1° de la verticale) ; en apesanteur jetpack allumé, on ne marche plus sur une surface ; le roulis est perdu à la reconnexion. Les blocs orientables se posent selon le regard comme d'habitude.
- **Foreuses.** Les blocs qui tiennent à un bloc foré hors de la zone (torche, rail, tapis, canne à sucre…) tombent au sol, comme à la pioche ; le contenu d'un conteneur d'autrui aussi ; l'expérience des recettes d'un four foré reste en orbes au bloc. Une foreuse posée dans le monde ne fore pas les blocs de construction vanilla collés à sa propre station. Un bloc relié à une station reste forable le temps que la station le compte : un tick en général, au moins une demi-seconde quand il relie deux parties d'une station (fusion), touche une partie pas encore comptée ou s'étend dans un chunk qui vient de se charger ; une station de plus de 32 768 blocs laisse ses débords forables. Sur un vaisseau tourné de biais (par exemple à 45°), un bloc épargné ne protège pas toujours ce qui est derrière lui : seuls les blocs de la zone de forage font écran, et le chemin de la tête vers un bloc en diagonale peut passer à côté. Un conteneur d'un autre mod est foré comme à la pioche : ce qu'il lâche en disparaissant tombe au sol, puis son objet va aux cargos (ou à l'inventaire). Les foreuses ne forent pas les blocs d'un chunk dont un voisin n'est pas chargé (bord de la zone chargée du monde, au-delà de ce qu'un vaisseau garde chargé autour de lui) : elles attendent, pour ne pas charger le chunk voisin ; seule une longue chaîne de redstone ou de rails reliée au bloc foré pourrait encore en charger un, comme en vanilla.
- **Trieur et connecteur Éjecter.** Le trieur ne prend que dans des inventaires où l'on peut puiser : conteneurs, sorties des machines (raffineries, assembleur, kit de survie), et entrées d'un assembleur qui ne servent plus à sa file. La poussée d'une foreuse, d'une machine ou d'un autre trieur ne le traverse pas directement : il faut un cargo ou une machine du côté de son arrière, et deux trieurs collés l'un à l'autre ne se relient pas. Pas de filtre par étiquette. Sans trieur, un connecteur Éjecter relié directement aux cargos détruit tout le trop-plein, minerais et composants récupérés à la meuleuse compris. Les objets montrés à la sortie du port sont une image : ils traversent les vaisseaux, et un objet teint, enchanté ou décoré y prend son aspect ordinaire.
- **Commande à distance et caméra.** Depuis le drone, en première personne, on ne voit pas son propre corps. La caméra n'est jamais étanche. Pas de relais d'antennes ni d'inventaire à distance. Une grande station jointe ne montre que les caméras des chunks chargés autour de son antenne, et un vaisseau hors zone n'a aucune caméra listée. L'état d'une antenne déchargée est le dernier connu : « Joindre » peut échouer sur une antenne éteinte depuis. Loin de tout joueur de son équipage (2 km par défaut), un drone sous pilote automatique se décharge et attend. Une station dont aucun chunk n'est simulé est figée.
- **Pressurisation.** Pas de pièce mêlant le monde et un vaisseau, ni de sas étanche entre deux grilles amarrées (voir [Assembler, scinder, fusionner](#assembler-scinder-fusionner)). Les bouches n'ont pas de voyant d'état, et la redstone ne commande les portes que dans le monde, une fois leur réglage « Réagit à la redstone » activé : à bord d'un vaisseau, utilisez la logique du mod. Dans l'espace, les abeilles font encore avancer une culture hors d'une pièce (comme les accélérateurs des mods qui la font pousser directement), et les plantes des mods qui n'héritent d'aucune plante vanilla poussent encore (voir [Cultures](#cultures)). Hors d'une pièce, un bloc d'un autre mod qui accepte la poudre d'os sans être une plante (machine, cristal) ne reçoit plus de tic aléatoire et refuse la poudre d'os.

---

## Venir de l'addon « Bouclier et champ de force »

Retirez son jar : les deux mods ne se lancent pas ensemble. Les générateurs, les cadres et les voiles de vos mondes sont convertis au
chargement. Les réglages de son fichier de configuration ne sont pas repris : refaites-les avec `/spacecraft config`. Faites une copie du monde
avant.

## Pour les développeurs

### Prérequis

- **JDK** : Minecraft 26.2 exige Java 25 ou plus. Le code est compilé en `--release 25`. Indiquez ce JDK à Gradle par `JAVA_HOME`.
- Le projet utilise Gradle 9.7.1 (wrapper fourni) et Fabric Loom 1.18.3 (plugin `net.fabricmc.fabric-loom`). Le jeu n'étant pas obfusqué, il n'y a pas de mappings.
- **Python 3.12 et Pillow** pour régénérer les textures.

### Tâches courantes

Sous PowerShell, lancez `.\gradlew <tâche>` ; sous bash, `./gradlew <tâche>`.

| Commande | Effet |
|---|---|
| `gradlew build` | Compile et assemble `build/libs/spacecraft-0.4.0.jar`. Lance aussi `check`, c'est-à-dire les tests JUnit et les GameTests serveur (`runGameTest` et `runGameTestLimitDefaults` sont rattachés à `check`). |
| `gradlew test` | Tests JUnit seuls : physique, énergie, collisions, orientations, stockage. |
| `gradlew runDatagen` | Régénère `src/main/generated` : modèles, langues fr et en, recettes, tags, loot et génération du monde. Ces JSON ne se modifient pas à la main. Les traductions, par exemple, se modifient dans `ModLanguageProvider`. |
| `gradlew runClient` | Client de développement, dans le dossier `run/`. |
| `gradlew runGameTest` | GameTests serveur (source set `src/gametest`, mod de test `spacecraft-test`). |
| `gradlew runGameTestLimitDefaults` | Lot à part, sur un monde neuf : avec les réglages par défaut, la limite de vaisseaux n'écrit aucun fichier et ne fait aucun contrôle (`LimitDefaultsGameTests`). |
| `gradlew runClientGameTest` | Tests client avec captures d'écran. |
| `gradlew runClientGameTest -PwithCompatMods=sodium,iris` | Mêmes tests client avec Sodium et Iris, pris dans le dossier `mods` de l'instance. Sans liste (`-PwithCompatMods`), Distant Horizons est ajouté aussi. |
| `gradlew deployToInstance` | Construit le jar et le copie dans `instance_mods_dir` (`gradle.properties`). |
| `python tools/gen_textures.py` | Régénère les textures 16 × 16 (`src/main/resources/assets/spacecraft/textures/`) et la planche `docs/textures_preview.png`. La génération est déterministe et fonctionne depuis n'importe quel dossier. |

### API pour mods serveur : plans à l'hôtel des ventes

`com.spacecraft.api.BlueprintMarketApi` (`VERSION = 1`) est une API serveur **stable** pour un mod serveur seul, comme un
hôtel des ventes. Compilez-la en `compileOnly` contre le jar de SpaceCraft. Conception et bilan : `docs/P9_DESIGN.md` §9.9.

```java
public static int version();                                              // 1
public static Optional<PlanRef> plan(@Nullable ItemStack stack);          // objet de plan écrit ? (identifiant, nom, blocs)
public static Check check(MinecraftServer server, @Nullable ItemStack stack);         // OK, NOT_A_BLUEPRINT, NOT_FOUND, UNUSABLE
public static boolean isProtected(MinecraftServer server, @Nullable ItemStack stack);
public static Protection protect(MinecraftServer server, @Nullable ItemStack stack, UUID creator);   // Done(copie) ou Refused(raison)
public static void setPinnedSource(String modId, @Nullable Supplier<? extends Collection<UUID>> pinned);
public static Preview showPreview(ServerPlayer player, int slot);         // SHOWN, NOT_A_BLUEPRINT, NO_MENU, NO_CHANNEL, RATE_LIMITED
public static void hidePreview(ServerPlayer player);
```

- **Copie protégée** (`protect`) : à la mise en vente, l'objet reçu n'est pas modifié. La méthode rend une copie de l'objet
  qui vise une copie du plan propre au serveur. Cette copie survit à la purge des envois du vendeur et à son départ. Protéger
  deux fois la même source rend la même copie (`created = false`), même si la source a disparu depuis. Seule la commande
  `blueprint protected prune` supprime des copies, en épargnant celles que citent les listes données à `setPinnedSource`
  (annonces en cours) ; un fichier de copie abîmé est mis de côté (`.rejected-<date>`), jamais supprimé.
- **Aperçu 3D** (`showPreview`) : montre au joueur, dans un panneau à droite de la fenêtre du conteneur ouvert, la maquette du
  plan posé dans la case `slot` de ce conteneur. Le client doit avoir SpaceCraft (sinon `NO_CHANNEL`, et rien n'est envoyé).
  Débit : 4 demandes par seconde et par joueur, et un seau d'octets par joueur (2 Mio, regagnés à 32 Kio par tick) : chaque
  appel renvoie le plan entier ; au-delà, le panneau garde la maquette d'un plan déjà reçu, sinon il affiche « réessayez dans
  un instant ». L'aperçu reste tant que ce conteneur est ouvert, même si l'écran est recréé avec le même numéro (pages) ;
  `hidePreview` le retire.
  Sous la maquette, une bande résume la composition du vaisseau par rôle (armes, propulsion, énergie…, nombre de blocs, un
  bloc de plusieurs cases compté une fois) ; le bouton à droite de l'en-tête remplace la maquette par la grille des blocs du
  plan (molette pour défiler). Côté client seul : rien à faire côté serveur. Ce que portent rotors, charnières et pistons est dans
  la maquette, au repos (« dont 2 parties mobiles »), et dans la composition. La souris sur le nombre de blocs de l'en-tête donne les
  composants à souder pour tout le plan ; sur un bloc de la grille, les siens.
- Fil du serveur exigé, sauf pour `version`, `plan` et `setPinnedSource`. Aucune exception pour un objet inattendu : la réponse
  est un statut.

### API pour mods serveur : vaisseaux rangés hors du monde

`com.spacecraft.api.ShipLimitApi` (`VERSION = 1`) est une API serveur **stable** : un mod qui range des vaisseaux hors du monde
(un hangar comme Hangard) les fait compter dans la
[limite de vaisseaux par joueur](#administrateurs--limite-de-vaisseaux-par-joueur). Compilez-la en `compileOnly` contre le jar
de SpaceCraft.

```java
public static int version();                                              // 1
public static void setExternalShips(String modId, @Nullable Component label,
        @Nullable Function<UUID, ? extends Collection<UUID>> ships);      // null : fournisseur retiré
// constantes : META_KEY ("spacecraft.max_ships"), BYPASS_PERMISSION ("spacecraft.max_ships.bypass"),
// DEFAULT_LIMIT_SETTING ("ships.default_limit")
```

- `ships` rend, pour l'UUID d'un joueur, les UUID des vaisseaux rangés qui sont à lui. Il est appelé sur le fil du serveur, à
  chaque création contrôlée pour un joueur limité et à chaque `/spacecraft ship limit` : il doit répondre vite, de mémoire. Une
  exception ou `null` comptent pour 0 (avertissement limité dans le journal), sans jamais refuser une création à cause du
  fournisseur.
- La déduplication ne se fait que contre ce qui est déjà compté pour **ce même joueur** : un UUID qui est aussi l'un de ses
  vaisseaux comptés dans le monde (pendant un rangement ou une sortie), ou qu'un autre fournisseur a déjà cité pour lui, ne
  compte qu'une fois.
- `label` nomme le fournisseur dans les messages (« Hangard : 1 ») ; `null` : « rangés ». Un nouvel appel avec le même `modId`
  remplace le précédent. `setExternalShips` peut être appelé depuis n'importe quel fil, par exemple au démarrage du serveur.

### API pour mods serveur : drones commandés et pilote automatique

Trois méthodes statiques **stables** (signatures gardées), hors de `com.spacecraft.api`, pour un mod qui range des vaisseaux hors
du monde (comme Hangard). Compilez-les en `compileOnly` contre le jar de SpaceCraft. Fil du serveur.

```java
// com.spacecraft.remote.RemoteSessions
public static boolean isControlled(ShipEntity ship);   // un joueur le commande à distance en ce moment
// com.spacecraft.remote.autopilot.AutopilotController
public static boolean isEngaged(ShipEntity ship);      // pilote automatique engagé (aussi : tout juste chargé, à reprendre)
public static boolean disengage(ShipEntity ship);      // coupe le pilote automatique ; vrai s'il était engagé
```

- Ne rangez pas un drone pour lequel `isControlled` est vrai : le ranger mettrait fin à la session du joueur.
- Avant de ranger un vaisseau dont le pilote automatique est engagé, appelez `disengage` : rangé puis ressorti, il ne repartirait
  pas tout seul. La coupure est annoncée dans le chat à qui l'avait engagé (« coupé par le serveur ») et les amortisseurs du
  vaisseau s'allument.

### Organisation

| Chemin | Contenu |
|---|---|
| `src/main/java` | Code commun : registres, grilles, énergie, convoyeurs, machines, vaisseaux (stockage, physique, collisions, pilotage), réseau, commandes. |
| `src/client/java` | Code client : rendu des vaisseaux, HUD, touches, écrans, mixins client. Contient aussi le datagen. |
| `src/main/resources` | `fabric.mod.json`, mixins communs, textures, modèles écrits à la main. Les mixins client sont déclarés dans `src/client/resources`. |
| `src/main/generated` | Sorties du datagen. |
| `src/test/java` | Tests JUnit. |
| `src/gametest/java` | GameTests serveur et client. |
| `docs/CONTENT.md` | Identifiants canoniques des blocs, objets et textures. C'est la source de vérité pour tout nouvel identifiant. |
| `docs/blocs_preview.jpg` | Les blocs de la 0.4.0, une fiche par bloc (image du haut de cette page). |
| `docs/textures_preview.png` | Planche de contrôle des textures 16 × 16 de `tools/gen_textures.py`. |
| `docs/screenshots/` | Captures des tests client, ignorées par git. |
