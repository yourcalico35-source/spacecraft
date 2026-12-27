# Contenu — identifiants canoniques (modid `spacecraft`)

Source de vérité partagée entre le code (registres), les assets (modèles, textures, langues)
et le générateur de textures. Toute modification d'un identifiant se fait ICI d'abord.

Conventions de texture : `assets/spacecraft/textures/block/<nom>.png` et `textures/item/<nom>.png`, 16x16.
Blocs refaits en relief : 32x32 par rôle (`<bloc>_<rôle>`), sections « Blocs d'une case en relief » et « Blocs à empreinte ».
Autres blocs orientables (propriété `facing`, 6 directions) : textures `<nom>_front`, `<nom>_side`, `<nom>_top`
(+ `<nom>_back` si indiqué). Blocs simples : `<nom>.png` (toutes faces).

Face et roulis (2026-12-04, FACING_ROLL_DESIGN) : les 34 blocs à `facing` seul portent aussi `roll` (0 à 3, quarts de tour autour
de la face ; 0 par défaut = rendu d'avant, valeur des états sauvegardés sans elle) : 24 orientations. Partout ci-dessous, le
`facing` de ces blocs s'accompagne de `roll` : conteneurs, `air_vent`, `oxygen_hydrogen_generator`, réservoirs, `hydrogen_engine`,
`gravity_generator`, `beacon`, `antenna`, blocs logiques (minuterie, capteur, contrôleur, bloc programmable, panneau de boutons,
projecteur), `landing_gear`, `magnetic_plate`, `connector`, `merge_block`, articulations et leurs têtes, outils de vaisseau, armes,
tourelles, `medical_room`. Sans roulis : `pilot_seat`, `sliding_door`, `hangar_door`. NBT du capteur : clé `frame` (repère des
étendues, voir FACING_ROLL_DESIGN, migration). Plans : clé `version` (2 ; absente sur un plan d'avant le roulis, tourné comme avant).
Tourelle posée au sol ou au plafond : canon au repos dans le sens du regard.

## Minerais (P1) — blocs
Le fer et l'or utilisent les minerais/lingots vanilla (`minecraft:iron_ingot`, `minecraft:gold_ingot`).

| id bloc | variante deepslate | item brut | produit raffiné (item) |
|---|---|---|---|
| `nickel_ore` | `deepslate_nickel_ore` | `raw_nickel` | `nickel_ingot` |
| `silicon_ore` | `deepslate_silicon_ore` | `raw_silicon` | `silicon_wafer` |
| `cobalt_ore` | `deepslate_cobalt_ore` | `raw_cobalt` | `cobalt_ingot` |
| `magnesium_ore` | `deepslate_magnesium_ore` | `raw_magnesium` | `magnesium_powder` |
| `silver_ore` | `deepslate_silver_ore` | `raw_silver` | `silver_ingot` |
| `platinum_ore` | `deepslate_platinum_ore` | `raw_platinum` | `platinum_ingot` |
| `uranium_ore` | `deepslate_uranium_ore` | `raw_uranium` | `uranium_ingot` |

### Blocs de minerai brut (2026-12-22)
`raw_nickel_block`, `raw_silicon_block`, `raw_cobalt_block`, `raw_magnesium_block`, `raw_silver_block`, `raw_platinum_block`,
`raw_uranium_block` (`OreType#rawBlockId`, `ModBlocks#rawBlock`) : stockage de 9 minerais bruts, sur le modèle de
`minecraft:raw_iron_block`.
- Blocs simples (`Block`), dureté 5, résistance 6, son de pierre, outil exigé ; pioche du minerai (pierre : nickel, silicium ; fer :
  les autres) ; se rendent eux-mêmes, sans expérience. Masse à bord : 2 t, celle du bloc de fer brut (`BlockMass`).
- Établi : 9 `raw_<métal>` → 1 bloc (`spacecraft:raw_<métal>_block`), 1 bloc → 9 (`spacecraft:raw_<métal>`).
- Raffinage (2026-12-24) : le produit de 9 minerais bruts en 9 fois plus de temps (`refining/raw_<métal>_block`), de même pour les blocs de
  fer, d'or et de cuivre bruts de Minecraft. Même débit que des minerais séparés : ni gain ni perte à empaqueter.
- Tags `c:storage_blocks` et `c:storage_blocks/raw_<métal>` (blocs et objets). Ni `c:ores`, ni génération, ni gisement d'astéroïde.
- Ni membres de grille, ni posables à bord, comme les blocs bruts de vanilla ; pas constructibles (hors palette, sans palier).
- Texture `raw_<métal>_block` : `tools/gen_textures.py`, `raw_block`, couleurs de l'objet `raw_<métal>` (`METALS`).

Autres produits de raffinage : `refined_gravel` (depuis pierre/cobblestone/deepslate).
Fréquence : nickel, silicium = courants ; cobalt, argent, magnésium = moyens ; platine, uranium = rares et profonds
(y −64 à 0, 3 ou 4 filons par chunk).

### Expérience à la casse (2026-10-28)
Blocs de minerai = `DropExperienceBlock` vanilla, expérience `UniformInt` dans [min ; max] (`OreType#minExperience`,
`#maxExperience`), identique pour la variante deepslate ; tables de butin inchangées (`createOreDrop`). Paliers selon la part
du minerai dans les gisements des astéroïdes rocheux (familles pondérées, glace exclue ; calcul et contrôle : `OreExperienceTest`) :

| minerai (blocs) | part des gisements d'astéroïdes | expérience | équivalent vanilla |
|---|---|---|---|
| nickel, silicium | 18,7 %, 18,1 % | 0 à 2 | charbon |
| magnésium, cobalt | 9,6 %, 9,5 % | 1 à 3 | — |
| argent | 7,6 % | 2 à 5 | lapis-lazuli, quartz |
| platine, uranium | 4,5 %, 4,4 % | 3 à 7 | diamant, émeraude |
| fer, or (vanilla, inchangés) | 21,0 %, 6,5 % | 0 | — (expérience au fourneau) |

Règles (celles des minerais vanilla) : rien avec Toucher de soie (effet `minecraft:block_experience` = 0), rien en créatif
(`preventsBlockDrops`), rien si `doTileDrops` est faux, rien pour une explosion sans joueur source. Par mode d'extraction :
pioche → orbes au bloc (vanilla) ; foreuse à main → orbes au bloc foré (`HandDrill`, `spawnAfterBreak(…, !preventsBlockDrops)`) ;
foreuse de vaisseau → expérience retenue (`BlockExperience#capture`, mixin C14) puis remise au pilote aux commandes
(`BlockExperience#give`, Raccommodage d'abord) ou, sans pilote, en orbes regroupées à la tête
(`ShipToolSettings.drillExperienceInterval` = 20 ticks entre deux lâchers, un dernier à l'arrêt) ; balles et missiles
(`VanillaBlockDamage`) → jetée (`BlockExperience#withoutExperience`) ; cratères et explosions de crash → aucune (pas de joueur
source).

## Composants (P1) — items
`steel_plate`, `interior_plate`, `construction_component`, `metal_grid`, `girder`,
`small_steel_tube`, `large_steel_tube`, `motor`, `computer`, `display`, `bulletproof_glass`,
`power_cell`, `solar_cell`, `reactor_component`, `thruster_component`, `gravity_component`,
`medical_component`, `radio_component`, `detector_component`, `superconductor`.

## Blocs de construction (P1)
- `light_armor_block` — simple (texture `light_armor_block`)
- `heavy_armor_block` — simple (texture `heavy_armor_block`)
- `light_armor_slope` — **ancienne** pente (texture `light_armor_block`), escalier vanilla de P1, conservée telle quelle pour
  les mondes existants (même id, mêmes propriétés) ; « Pente d'armure légère (ancienne) », hors onglet créatif et hors palette,
  toujours soudable, meulable, copiable à la pipette et projetable. Remplacée par `light_armor_slope_1x1` (formes d'armure
  ci-dessous).
- `window_block` — verre blindé translucide (texture `window_block`) ; ses 12 formes : « Formes en vitre » ci-dessous

## Formes d'armure (ARMOR_SHAPES_DESIGN) — blocs
Ids `light_` / `heavy_` + colonne « id » ci-dessous, p. ex. `light_armor_slope_1x1`, `heavy_armor_corner` (classe `ArmorShapeBlock`, propriétés `orientation` (24 valeurs
`<image du nord>_<image du haut>`, `north_up` = identité) et `build_stage`). Géométrie, masquage, collision et coque :
`content/block/armor/shape`. Textures : celles du cube du matériau (`light_armor_block`, `heavy_armor_block` et leurs
`_partial`/`_damaged`, `construction_frame` pour le squelette), aucune texture nouvelle. Modèles : gabarits écrits à la main
`models/block/template_armor_<forme>.json` (`"fabric:type": "spacecraft:armor_shape"`), enfants générés par palier.

Lot 1 (part = plaques de SE / 25 ; masse = 500 kg × part (légère) ou 3 300 kg × part (lourde), arrondie à 10 kg ;
composants : légère `steel_plate × max(1, round(2·part))`, lourde `steel_plate a, metal_grid g, steel_plate b` avec
a = max(1, round(4·part)), g = max(1, round(2·part)), b = round(2·part) (groupe omis s'il vaut 0) ; temps = temps du cube
(2 s / 6 s) × max(0,5 ; part), arrondi à 0,5 s) :

| id (`light_`/`heavy_` + …) | Nom FR / EN | Faces pleines (étanches) | Part | Masse L / H (kg) | Composants L / H | Intégrité L / H | Temps L / H |
|---|---|---|---|---|---|---|---|
| `armor_slope_1x1` | Pente / Slope | bas, nord | 0,52 | 260 / 1 720 | plaque ×1 / plaque 2, grille 1, plaque 1 | 100 / 330 | 1 / 3 s |
| `armor_corner` | Coin / Corner | aucune | 0,16 | 80 / 530 | plaque ×1 / plaque 1, grille 1 | 100 / 130 | 1 / 3 s |
| `armor_inv_corner` | Coin inversé / Inverted Corner | bas, sud, est | 0,84 | 420 / 2 770 | plaque ×2 / plaque 3, grille 2, plaque 2 | 200 / 560 | 1,5 / 5 s |
| `armor_half_block` | Demi-bloc / Half Block | bas | 0,50 | 250 / 1 650 | plaque ×1 / plaque 2, grille 1, plaque 1 | 100 / 330 | 1 / 3 s |
| `armor_slope_2x1_base` | Pente 2×1, base / Slope 2x1 Base | bas, nord | 0,76 | 380 / 2 510 | plaque ×2 / plaque 3, grille 2, plaque 2 | 200 / 560 | 1,5 / 4,5 s |
| `armor_slope_2x1_tip` | Pente 2×1, pointe / Slope 2x1 Tip | bas | 0,28 | 140 / 920 | plaque ×1 / plaque 1, grille 1, plaque 1 | 100 / 230 | 1 / 3 s |

Lot 2 (part = volume de la forme ; mêmes formules) :

| id (`light_`/`heavy_` + …) | Nom FR / EN | Faces pleines (étanches) | Part | Masse L / H (kg) | Composants L / H | Intégrité L / H | Temps L / H |
|---|---|---|---|---|---|---|---|
| `armor_corner_2x1_base` | Coin 2×1 (base) / Corner 2x1 Base | aucune | 7/24 | 150 / 960 | plaque ×1 / plaque 1, grille 1, plaque 1 | 100 / 230 | 1 / 3 s |
| `armor_corner_2x1_tip` | Coin 2×1 (pointe) / Corner 2x1 Tip | aucune | 1/24 | 20 / 140 | plaque ×1 / plaque 1, grille 1 | 100 / 130 | 1 / 3 s |
| `armor_inv_corner_2x1_base` | Coin inversé 2×1 (base) / Inv. Corner 2x1 Base | bas, nord, est | 23/24 | 480 / 3 160 | plaque ×2 / plaque 4, grille 2, plaque 2 | 200 / 660 | 2 / 6 s |
| `armor_inv_corner_2x1_tip` | Coin inversé 2×1 (pointe) / Inv. Corner 2x1 Tip | bas, est | 17/24 | 350 / 2 340 | plaque ×1 / plaque 3, grille 1, plaque 1 | 100 / 430 | 1,5 / 4,5 s |
| `armor_sloped_corner` | Coin incliné / Sloped Corner | bas | 1/3 | 170 / 1 100 | plaque ×1 / plaque 1, grille 1, plaque 1 | 100 / 230 | 1 / 3 s |
| `armor_inv_sloped_corner` | Noue / Inv. Sloped Corner | bas, ouest, nord | 2/3 | 330 / 2 200 | plaque ×1 / plaque 3, grille 1, plaque 1 | 100 / 430 | 1,5 / 4 s |

Noms complets : « Pente d'armure légère », « Coin d'armure lourde »… / « Light Armor Slope », « Heavy Armor Corner »…
Conversion facultative des anciennes pentes (opérateurs, irréversible, jamais sans l'accord du joueur et une sauvegarde) :
`/spacecraft armor legacy count [rayon] [centre]` (comptage, chunks chargés, et vaisseaux chargés avec leur UUID), `/spacecraft armor legacy
convert <rayon> [centre]` (bilan seul), `… convert <rayon> [centre] confirm <jeton>`, `/spacecraft armor legacy ship <uuid> [confirm
<jeton>]` (jeton donné par le bilan, valable 60 s, même source, centre et rayon ; centre obligatoire depuis la console) : escalier droit → `light_armor_slope_1x1`, angle extérieur →
`light_armor_sloped_corner`, angle intérieur → `light_armor_inv_sloped_corner` (une plaque des trois côtés : palier et entrée de
construction gardés ; orientation de la forme qui épouse le mieux l'escalier). Traductions `command.spacecraft.armor.legacy.*`.
Palette : groupes de variantes (les formes se déplient sous leur cube). Tags : pioche ; outil de pierre (légère) ou de fer
(lourde) ; `spacecraft:grid_member`.

### Formes en vitre
Ids `window_` + colonne « id » ci-dessous, p. ex. `window_slope_1x1` (classe `WindowShapeBlock`, mêmes propriétés, mêmes 12 formes, même
étanchéité que l'armure). Dureté 3 et résistance 300, sons et outils de `window_block` ; ni occlusion ni ombre : la lumière et
le soleil des panneaux solaires passent. Textures de `window_block` et de ses paliers, translucides ; squelette commun aux trois matériaux.
Masse = 400 kg × part, arrondie à 10 kg ; composants : `girder ×1`, `bulletproof_glass × max(1, round(2·part))` ; temps = 3 s ×
max(0,5 ; part), arrondi à 0,5 s. Variantes de `window_block` dans la palette.

| id (`window_` + …) | Nom FR / EN | Masse (kg) | Verres | Temps |
|---|---|---|---|---|
| `slope_1x1` | Pente de fenêtre blindée / Armored Window Slope | 210 | 1 | 1,5 s |
| `corner` | Coin… / … Corner | 60 | 1 | 1,5 s |
| `inv_corner` | Coin inversé… / … Inverted Corner | 340 | 2 | 2,5 s |
| `half_block` | Demi-bloc de fenêtre blindée / Half Armored Window | 200 | 1 | 1,5 s |
| `slope_2x1_base` | Pente 2×1… (base) / … Slope 2x1 Base | 300 | 2 | 2,5 s |
| `slope_2x1_tip` | Pente 2×1… (pointe) / … Slope 2x1 Tip | 110 | 1 | 1,5 s |
| `corner_2x1_base` | Coin 2×1… (base) / … Corner 2x1 Base | 120 | 1 | 1,5 s |
| `corner_2x1_tip` | Coin 2×1… (pointe) / … Corner 2x1 Tip | 20 | 1 | 1,5 s |
| `inv_corner_2x1_base` | Coin inversé 2×1… (base) / … Inv. Corner 2x1 Base | 380 | 2 | 3 s |
| `inv_corner_2x1_tip` | Coin inversé 2×1… (pointe) / … Inv. Corner 2x1 Tip | 280 | 1 | 2 s |
| `sloped_corner` | Coin incliné… / … Sloped Corner | 130 | 1 | 1,5 s |
| `inv_sloped_corner` | Noue… / … Inv. Sloped Corner | 270 | 1 | 2 s |

## Machines et logistique (P1) — blocs orientables (`facing`)
- `survival_kit` — **bloc d'une case, modèle Blockbench** (refonte M1), voir « Blocs à empreinte » ci-dessous
- `refinery` — **bloc à empreinte 2×4×2, modèle Blockbench à état visible** (refonte M7), voir « Blocs à empreinte » ci-dessous
- `assembler` — **bloc à empreinte 1×1×2 en relief** (MULTICELL_DESIGN, fiche 01), voir « Blocs à empreinte » ci-dessous
- `battery` — **bloc d'une case, modèle Blockbench à état visible** (refonte M2), voir « Blocs à empreinte » ci-dessous
- `advanced_battery` — **bloc à empreinte 2×2×2, modèle Blockbench à état visible** (refonte M3), voir « Blocs à empreinte »
  ci-dessous
- `solar_panel` — top = cellules (la face active), side, bottom = `solar_panel_bottom` ; 24 orientations (propriété `orientation`,
  face active = image du dessus du modèle) : posé à la main face vers le haut, les autres orientations à l'outil de construction ;
  produit selon l'incidence du soleil sur sa face active (FACING_ROLL_DESIGN, annexe « Panneaux solaires »)
- `advanced_solar_panel` — `advanced_solar_panel_top`, `advanced_solar_panel_side`, dessous = `solar_panel_bottom` (réutilisé) ;
  orientable comme `solar_panel` (le roulis se voit à ses collecteurs dorés). Panneau solaire avancé (cellules solaires).
- `small_cargo_container` — en relief (section « Blocs d'une case en relief »)
- `large_cargo_container` — front/side/top
- `conveyor_tube` — texture `conveyor_tube` (32 × 32, `tools/art_portes.py` ; tube central + connexions, modèle multipart). Modèles écrits à la
  main : `conveyor_tube_core` (noyau 6×6×6, UV centre 5–11), `conveyor_tube_arm` (bras vers le nord, UV bords),
  `conveyor_tube_inventory` (tube droit pour l'objet). Masse 200 kg
- `conveyor_junction` — en relief (section « Blocs d'une case en relief »). Masse 450 kg (tube et jonction : 1 t jusqu'au 2026-12-22 ; environ
  60 kg par composant monté, la proportion du trieur, 800 kg)
- `conveyor_sorter` — bloc à empreinte d'une case (`MultiCellSpecs.CONVEYOR_SORTER`, 24 orientations), modèle Blockbench
  `template_conveyor_sorter_000` (redessiné le 2026-12-24 ; rôles `sas`, `manchon`, particule `se_plate`), voir
  `docs/models/FICHE_10_TRIEUR.md`. Ports
  avant (nord du modèle) et arrière (sud) ; frontière entre deux réseaux de convoyeurs (`ConveyorConnectable#isConveyorBoundary`)

**Conteneurs reliés** (2026-12-24) : l'écran d'un conteneur cargo montre à sa gauche ceux de son réseau de convoyeurs (contact, tubes,
connecteurs verrouillés, articulations, et trieurs sans regard au filtre), 128 au plus (les autres comptés sur une dernière ligne), triés
par nom naturel puis position ; un clic ouvre l'un d'eux à la place. Service `content.menu.linked.LinkedContainers` (session par joueur,
ouverte par `CargoContainerBlockEntity#createMenu`), réglages en constantes : `REFRESH_TICKS` 20, `RECHECK_TICKS` 5,
`SWITCHES_PER_SECOND` 8.
Traductions `gui.spacecraft.linked_containers.*` et `message.spacecraft.linked_containers.gone`. Un autre conteneur cargo, avec un menu
et un écran à lui, en profite s'il passe son menu à `LinkedContainers#opened` : le panneau s'accroche à tout écran de conteneur.

Tags : `spacecraft:grid_member` (membres de grille, aussi utilisé par l'assemblage des vaisseaux ; source :
`ModBlockTagProvider#addGridMembers`) = tous les blocs ci-dessus, les armures, la fenêtre et les blocs de vaisseau, plus :
- métal : bloc de fer, barreaux de fer, trappe en fer, chaîne en fer ; bloc de cuivre, cuivre taillé, ses dalles et
  escaliers, grille en cuivre, ampoule en cuivre ;
- verre : verre, vitre, verre teinté, et les tags `c:glass_blocks` et `c:glass_panes` (verres et vitres colorés) ;
- maçonnerie : briques, briques de pierre, pierre lisse, ardoise des abîmes polie, briques et carreaux d'ardoise des abîmes,
  bloc de quartz, quartz lisse, pilier de quartz, `c:concretes` (béton), `c:glazed_terracottas` (terre cuite émaillée) ;
- bois et tissus : `minecraft:planks`, `minecraft:wool`, `minecraft:wool_carpets`, `minecraft:trapdoors` (toutes les trappes) ;
- `minecraft:slabs` et `minecraft:stairs` : **toutes** les dalles et tous les escaliers (bois, pierre, cuivre…) ;
- éclairage et rangement : lampe à redstone, lanterne aquatique, lanternes (normale et des âmes), tonneau ;
- travail : établi, four, haut fourneau, fumoir (2026-12-26 ; aussi dans `spacecraft:ship_placeable`, ils servent à bord,
  ARCHITECTURE §2.1).
Exclus : terrain naturel, minerais, coffres, portes (porte en fer comprise), lits et autres blocs en deux parties.

## Blocs d'une case en relief (2026-12-23)
24 blocs refaits en relief **sans changer d'identifiant, de propriétés ni de comportement** : ils gardent `facing` et `roll` (suspensions :
face de montage ; jonction, gyroscope, lampe : aucune orientation), leur collision (cube plein, sauf la plaque magnétique), leur
étanchéité et leurs raccords de convoyeur, même par les faces sans port dessiné.
- Chaîne : `tools/maquettes/blockbench/<bloc>.bbmodel` → `tools/maquettes/<bloc>.json` → gabarit `template_<bloc>_000` (avant du modèle au
  nord ; `_unlit` : palier partiel sans lueur ; `_<propriété>_<valeur>` : état visible) et icône `template_<bloc>_item` (les têtes
  d'articulation n'ont pas d'objet) → datagen `ModModelProvider#relief` et `MultiCellModels` (levier L2). Paliers partiel et endommagé :
  textures `_partial`/`_damaged` ; squelette : `construction_frame`.
- Modèle sans occlusion (`noOcclusion`) : les faces des voisins restent dessinées ; la caméra orbitale les traite toujours comme des
  cubes pleins. Comme sur les blocs à empreinte, le feu d'une explosion ne prend plus dessus et un champignon n'y pousse plus (vanilla
  demande pour cela un bloc opaque).
- Lumière (`ConstructibleBehaviour#lightDampening`) : atténuée de 1 à tous les paliers pour tout cube en relief (`isReliefCube` : sans
  occlusion, collision en cube plein), comme une case `lightPassing` ; sinon les faces en retrait ou inclinées, éclairées par la case du bloc
  lui-même, sortent noires, éclairage lissé coupé. La lumière entre donc par ces blocs dans une pièce fermée ; l'étanchéité ne change pas.
  Blocs posés avant de l'être : `ReliefLight` soumet leurs cases sombres au moteur de lumière au chargement du chunk et retient l'envoi du
  chunk jusqu'à ce qu'elles soient éclairées.
- Pose : les cinq blocs à socle (`programmable_block`, `timer_block`, `event_controller`, `button_panel`, `projector`) se posent debout, avant
  vers le joueur, même contre le sol ou le plafond (`LogicBlock#standsUpright`) ; le capteur s'applique sur la face visée. Rotation à
  l'outil : 24 orientations.
- Textures 32 × 32 `<bloc>_<rôle>` et leurs paliers (`tools/art_<famille>.py`), matières communes `se_*`, particule `se_plate`.

| Bloc | Rôles propres | État visible |
|---|---|---|
| `small_cargo_container` | `door`, `hull` | — |
| `conveyor_junction` | `node` | — |
| `connector` | `ring` | `link` : `_link_ready` (dents ambre), `_link_locked` (anneau vert) |
| `merge_block` | `back`, `claw` | `merge` : `_merge_aligning` |
| `air_vent` | `flanc`, `souffle` | — (`depressurize` ignorée) |
| `gyroscope` | `boule`, `monture` | — |
| `gravity_generator` | `noyau`, `plateau` | — (couronne à l'avant : vers le ciel quand `facing` = `up`) |
| `interior_light` | `lentille`, `lueur` | `lit` : `_lit_true` |
| `gatling_gun` | `ammo`, `barrel` | — |
| `magnetic_plate` | `coil`, `rim` | — (collision réduite ; squelette `_000_frame` : semelle et fût) |
| `rotor` | `crown` | — |
| `rotor_head` | `plate` | — |
| `hinge` | `yoke` | — |
| `hinge_head` | `knuckle`, `ring`, `tongue` | — |
| `piston_head` | `pad` | — |
| `wheel_suspension_1x1` | `coil`, `deck`, `hub` | — |
| `wheel_suspension_2x2` | `coil`, `deck`, `hub` | — |
| `wheel_suspension_3x3` | `coil`, `deck`, `hub` | — |
| `programmable_block` | `code`, `rack` | `running` : `_running_true` |
| `timer_block` | `bezel`, `dial` | `running` : `_running_true` |
| `sensor` | `disc`, `eye` | `active` : `_active_true` |
| `event_controller` | `quadrant`, `signal` | `active` : `_active_true` |
| `button_panel` | `glow`, `keys` | `pressed` et `button` : `_lit_0` à `_lit_3` (touche enfoncée et allumée) |
| `projector` | `optic` | `active` : `_active_true` |

## Blocs à empreinte (MULTICELL_DESIGN, 2026-11-04)
Blocs fonctionnels à leur taille SE en cases, modèles en relief (direction artistique : `docs/models/GUIDE_STYLE.md`).
- Propriétés : `part` (indice de case `x + sx·(y + sy·z)` dans le repère du modèle : avant au nord, z = 0), `orientation` (24 valeurs
  `<image du nord>_<image du haut>`, `north_up` = modèle tel quel), `build_stage`. État par défaut : case principale, `north_up`.
  `/setblock` d'une case quelconque pose tout le bloc ; d'air, le retire.
- `assembler` (« Assembleur ») : 1×1×2 couché, tête-pupitre à l'avant (case principale `part=0`), cellule ouverte à l'arrière
  (`part=1`) ; pose debout, avant vers le joueur (contre un mur : dos au mur). Ports dessinés (seuls reliés aux convoyeurs) : flancs
  est et ouest et dessous de la tête, dos de la cellule. Les deux cases laissent passer la lumière (pupitre tourné, cellule
  ouverte). 192 états, masse totale 2 t, même liste de construction, même block entity `spacecraft:assembler`. Gabarits
  `template_assembler_000`, `_000_unlit` (palier partiel : écran et voyant éteints), `_001`, icône `template_assembler_item`
  (`tools/multicell_models.py item`). Modèle Blockbench du 2026-12-23 (`tools/maquettes/blockbench/assembler.bbmodel`) : rôles
  `assembler_arm`, `_bench`, `_console`, `_rack` et leurs `_partial`/`_damaged`, matières `se_*`. Les textures `assembler_head` et
  `assembler_cell` du modèle d'avant ne servent plus.
- **Refonte Blockbench (REFONTE_BLOCS_PLAN, installée le 2026-11-12 ; cockpit le 2026-11-13)** : kit de survie, batterie, batterie
  avancée, petit et gros réacteur, raffinerie, cockpit. Chaque bloc est une maquette `tools/maquettes/<bloc>.json`, tirée de `tools/maquettes/blockbench/<bloc>.bbmodel`.
  `tools/multicell_models.py split <bloc>` la découpe en gabarits `template_<bloc>_<ijk>` (plus `_<propriété>_<valeur>` pour l'état
  visible), et `item` en tire une icône `template_<bloc>_item`. Textures 32 × 32 par rôle, `<bloc>_<rôle>` et leurs paliers
  (`tools/block_art.py textures <bloc>`), plus les matières communes `se_plate`, `se_dark`, `se_chrome`, `se_vent`, `se_port`. Levier
  L2 : chaque gabarit est cuit une fois en identité (`spacecraft:multicell_part`) ; plafond par bloc (B4) dans `ModelQuadBudgetTest`.
  Palier partiel : le modèle du repos, sans émission, quelle que soit la valeur de l'état. Lueurs : rendu du modèle seulement
  (`light_emission` des éléments), aucune lumière de bloc. Les anciennes textures 16 × 16 de ces six blocs sont supprimées (D9).
  Galerie en jeu : `MachineGalleryClientGameTest` (captures `galerie_*`) ; cockpit : `CockpitGalleryClientGameTest` (`cockpit_galerie_*`).
- `refinery` (« Raffinerie ») : **2×4×2** debout (refonte M7). Tour de fonte : socle et embase, cuve ronde en gradins d'acier brossé,
  conduites d'angle en cuivre, bouche de fonte basse à cheval sur les deux cases avant, pupitre à écran et voyants, couronne, trémie
  au coin arrière-ouest du sommet. Case principale (0,1,0) (`part=2`) ; pose debout, bouche vers le joueur, 24 orientations.
  **Ports** : bas de la façade (1,0,0) nord, dos (0,0,1) sud, dessus de la trémie (0,3,1), dessous (1,0,1). Les 16 cases laissent
  passer la lumière.
  **État visible `active`** (`RefineryBlock#ACTIVE`) :
  - vrai seulement pendant le raffinage (`MachineBlockEntity#refiningActive`) : la machine raffine, ou a raffiné il y a moins de
    `ACTIVE_HOLD_TICKS` (20 ticks), pour ne pas clignoter entre deux minerais ;
  - recopié par la block entity sur les 16 cases (`VisualStateSync`), seulement quand il change, avec un battement de 10 ticks ;
  - pas sauvegardé à part : relu allumé, il tient le temps de reprendre, puis il est recalculé ;
  - neutre au désassemblage.
  En marche : voyant du pupitre et fonte en fusion, dans sept cases, sans ombrage. Au repos : bouche froide et bain figé.
  3 072 états (16 × 24 × 4 × 2), masse totale 16 t, même liste de construction, même block entity `spacecraft:refinery`. Gabarits
  `template_refinery_<ijk>` (16 cases) et `_<ijk>_active_true` (7 cases) ; icône au 1/2
  `template_refinery_item` (en marche). Haut-fourneau rond entre quatre conduites de cuivre (redessinée le 2026-12-24), sans paroi ouest
  plate :
  rôles `forge`, `melt`, `desk` (particule `se_plate`). 2 112 quads d'identité (plafond 2 640).
- `cockpit` (« Cockpit ») : **1×2×3** debout (COCKPIT_L_DESIGN, refonte M8), boîte pleine de 6 cases, avant au nord (z = 0).
  `MultiCellSpec.box(1,2,3).uprightForward().main(0,0,1)` : (0,0,0) nez chanfreiné à ouïes, place des jambes et pédalier ; (0,1,0)
  pare-brise à 45° ; **(0,0,1) siège, case principale** (`part=2`) ; (0,1,1) verrière au-dessus de la tête ; (0,0,2) et (0,1,2) masse
  arrière opaque sur toute la hauteur (plaque de danger, grille, module de danger au dos). Pose « debout, avant selon le regard »,
  24 orientations. **Ports** : dessous du siège (0,0,1) et dos de (0,0,2) (D2). Les 6 cases laissent passer la lumière ; aucune
  n'arrête la caméra ni le halo, à bord (`CameraOccluders`) comme au sol (forme visuelle vide, comme le verre : assis, la caméra
  part du centre du poste ou de l'œil, dans ses cases). Pas d'état visible.
  **Vitrage teinté translucide** `CANOPY_*` (GUIDE_STYLE §6.5 : alpha 118, reflets 172), rôle `verriere` à faces extérieures
  seulement ; la couche translucide est déduite de la texture. **Lueurs** : écran du pupitre (case (0,1,0)) et feux du nez (case
  (0,0,0)), sans ombrage, éteints au palier partiel (`_010_unlit`, `_000_unlit`).
  576 états (6 × 24 × 4), masse totale 1 200 kg (200 kg par case, D1), même liste de construction, même block entity
  `spacecraft:cockpit` sur la case principale. Gabarits `template_cockpit_<ijk>` (6 cases, 401 quads), icône composite
  `template_cockpit_item`. Redessiné le 2026-12-24 autour des mêmes plans (pare-brise, pupitre, siège, pédalier). Rôles `verriere`,
  `coque`, `livree`, `siege` et matières communes `se_*` (particule `se_plate`). 1 203 quads d'identité (plafond 1 504).
- `survival_kit` (« Kit de survie ») : **une case** (refonte M1), mode dégénéré du cadre (pas de propriété `part`). Deux grands dévidoirs
  de tuyau autour d'une colonne à croix rouge, écran et clavier (redessiné le 2026-12-24). Pose debout,
  façade vers le joueur, 24 orientations. **Ports** : flancs est et ouest, aux moyeux des dévidoirs (D5). Case `lightPassing`. Pas
  d'état visible ; écran émissif, éteint au palier partiel (gabarit `_000_unlit`). 96 états, masse par défaut (1 t), même liste de
  construction et même block entity. Gabarits `template_survival_kit_000` et `_000_unlit`, icône composite
  `template_survival_kit_item`. Rôles `reel`, `desk`. 522 quads d'identité (plafond 653).
- `battery` (« Batterie ») : **une case** (refonte M2) à **état visible** `charge` (0 vide à 3 pleine, recopié par la block entity).
  Quatre grosses cellules à capot de cuivre entre deux plateaux gris clair (redessinée le 2026-12-24), quatre flancs identiques, chacun
  avec sa
  jauge à trois niveaux, éclairée dès le premier. Dessus plat (mur jointif). Pose debout,
  24 orientations ; **aucun port** (réseau électrique seul) ; case `lightPassing`. 384 états (24 × 4 paliers × 4 niveaux), masse par
  défaut, même liste de construction et même block entity. Gabarits `template_battery_000` (charge 0) et `_000_charge_1` à
  `_charge_3`, icône `template_battery_item` (charge 3). Rôles `cell`, `meter` (particule `se_plate`). 894 quads d'identité (plafond 1 118).
- `advanced_battery` (« Batterie avancée ») : **2×2×2** (refonte M3 ; D2 : huit batteries) à état visible `charge`.
  Râtelier de huit grandes cellules rondes, plantées dans une embase haute à jauge couchée sur chaque flanc (redessinée le 2026-12-24).
  Case principale (0,0,0) ; pose debout, 24 orientations ; **aucun
  port** ; les 8 cases laissent passer la lumière et sont visuelles, mais seules les quatre du bas portent la jauge. 3 072 états (8 × 24
  × 4 × 4), masse 8 t. Gabarits `template_advanced_battery_<ijk>` et, sur les quatre
  cases du bas, `_charge_<n>`. Rôles `cell`, `top`, `meter` (particule `se_plate`). 2 076 quads d'identité (plafond 2 595).
- `small_reactor` (« Petit réacteur ») : **2×2×2** (refonte M4, D3) à **état visible** `active` : en service et alimenté, recopié par
  la block entity (`ReactorBlock#ACTIVE`). Cœur de crayons lumineux à l'air libre entre deux couronnes sombres, dans une cage de
  quatre piliers (redessiné le 2026-12-24) ; éteint au repos.
  Case principale (0,0,0) ; pose debout, 24 orientations. **Ports** : dos de (0,0,1) sud et flanc est de (1,0,0) ; jamais par la
  façade. Les 8 cases laissent passer la lumière et sont visuelles (3 quads émissifs par case en marche, 4 dans les cases x = 1, z = 1).
  1 536 états
  (8 × 24 × 4 × 2), masse 2,5 t, même block entity `spacecraft:reactor`. Gabarits `template_small_reactor_<ijk>` et
  `_<ijk>_active_true`, icône `template_small_reactor_item` (en marche). Rôles `core`, `gear`, `desk` (particule
  `se_plate`). 1 655 quads d'identité (plafond 2 069).
- `large_reactor` (« Gros réacteur ») : **3×3×3** (refonte M5, D4) à **état visible** `active`. Sphère gris clair
  serrée dans une ceinture lumineuse, portée par quatre piliers d'angle, pupitre devant (redessiné le 2026-12-24, sans escalier ni
  garde-corps). Case principale (1,0,1), au centre du bas (`part=10`) ; pose debout,
  24 orientations. **Ports** : dos de (1,0,2) sud et flanc est de (2,0,1). Toutes les cases laissent passer la
  lumière ; la case centrale (1,1,1) est intérieure (modèle vide) ; collision en cubes pleins. Cases visuelles : la ceinture de la
  couche du milieu (8 cases). En marche : 2 quads émissifs par case de la ceinture ; le voyant du pupitre ne
  change plus d'état. 5 184 états (27 × 24 × 4 × 2), masse 9 t, même block entity `spacecraft:reactor`. Gabarits
  `template_large_reactor_<ijk>`
  (26 cases) et `_<ijk>_active_true` (ceinture) ; icône au 1/2 `template_large_reactor_item` (en marche). Rôles `shell`,
  `belt`, `desk` (particule `se_plate`), sans occlusion ambiante. L'ancien modèle orientable (`facing`, `_idle`) est retiré.
  2 532 quads d'identité (plafond 3 165).
- `atmospheric_thruster` (« Propulseur atmosphérique ») : **1×1×2** couché (fiche 07, redessiné le 2026-12-24) :
  turbosoufflante à capot gris clair et bande rouge ; tuyère de cœur chromée au milieu d'un conduit annulaire ouvert dans la case
  avant (`part=0`, sortie du flux), sous quatre longerons les grilles d'inverseur ; lèvre d'entrée polie et ventilateur de 8 pales dans
  la case arrière, **case principale** (`part=1`, le dos, block entity `spacecraft:thruster`). Pose `FACE_OUT` :
  on vise la coque, le dos se pose contre la face visée (face pleine, quel que soit le regard ; sinon repli sur le regard), le corps
  sort de la face, ventilateur en bout ; 24 orientations ; **aucun port** (jamais relié aux convoyeurs) ; les deux cases
  `lightPassing`. Poussée au centre de masse, efficacité atmosphérique inchangée ; masse 2 t répartie sur les deux cases. 192 états
  (24 × 2 × 4), même liste de construction. Pales et moyeu marqués `tintindex` 9, tournés à bord par `AtmosphericRotorRenderer` ;
  rien d'émissif. Gabarits `template_atmospheric_thruster_000` et `_001` découpés depuis `tools/maquettes/atmospheric_thruster.json`
  (tirée du `.bbmodel`), icône composite `template_atmospheric_thruster_item` ; textures `atmospheric_thruster_nacelle`,
  `_tuyere` (32 × 32, `tools/art_propulsion.py`) et leurs paliers. La première version (1×1×3, hélice ambre, platine) est décrite en
  annexe de la fiche ; ses textures sont supprimées.
- `large_atmospheric_thruster` (« Grand propulseur atmosphérique ») : **2×2×4** (fiche 07b, redessiné le 2026-12-24) : la
  turbosoufflante du petit dessinée à sa taille, 16 pans, 12 pales, huit longerons et des vérins d'inverseur ; case principale (0, 0, 3),
  au dos, en bas ; pose `FACE_OUT`,
  24 orientations ; **aucun port** ; les 16 cases `lightPassing`. 9,2 MN au niveau de la mer (10 × le petit), 1,96 MW, 16,5 t répartie
  sur les 16 cases. 1 536 états (24 × 16 × 4). 16 gabarits `template_large_atmospheric_thruster_<ijk>` (aucun `_unlit`), icône au
  1/2 ; textures `large_atmospheric_thruster_capot`, `_nacelle`, `_soufflante`, `_tuyere` (32 × 32) et leurs paliers.
- `ion_thruster` (« Propulseur ionique ») : **1×1×2** couché (fiche 08, redessiné le 2026-12-24) : nacelle claire à huit pans ;
  tuyère ronde chromée à grille bleue dans la case avant (`part=0` ; grille émission 14, moyeu 15, fentes 12 ; éteints au palier
  partiel, gabarits `_unlit`) ; milieu, arrière et bride dans la case
  principale (`part=1`, le dos, block entity `spacecraft:thruster`). Pose `FACE_OUT` comme l'atmosphérique ; 24 orientations ;
  **aucun port** (réseau électrique seul) ; les deux cases `lightPassing`. Poussée au centre de masse, efficacité ionique inchangée ;
  masse 1,5 t répartie sur les deux cases. 192 états (24 × 2 × 4), même liste de construction. Gabarits `template_ion_thruster_000`
  et `_001` (+ `_unlit`) découpés depuis `tools/maquettes/ion_thruster.json`, icône composite ; textures `ion_thruster_buse`,
  `_coque`, `_queue` (32 × 32) et leurs paliers.
- `large_ion_thruster` (« Gros propulseur ionique ») : **3×2×4** (fiche 08b, redessiné le 2026-12-24) : nacelle claire à
  douze facettes, grande tuyère ronde chromée à grille bleue ; case principale (1, 0, 3), en bas, au fond, au milieu ; pose
  `FACE_OUT`, 24 orientations ; **aucun port** ; les 24 cases `lightPassing`. 6 MN dans le vide (10 × le petit), 4,5 MW, 14,8 t
  répartie sur les 24 cases. 2 304 états (24 × 24 × 4). 24 gabarits `template_large_ion_thruster_<ijk>` et 15 `_unlit`, icône au 1/2 ;
  textures `large_ion_thruster_buse`, `_coque`, `_dessus`, `_emission`, `_queue` (32 × 32) et leurs paliers.
- `test_footprint` (« Bloc de test multi-cases ») : 2×3×4 asymétrique, gabarits de débogage numérotés (`multicell_models.py debug`,
  texture `multicell_debug`), conteneur de 9 emplacements ; hors onglet, hors palette, sans recette (tests seulement).
- Modèles partagés générés : `block/multicell_empty` (case intérieure), `block/construction_frame_cage_<1..63>` (squelette : cage
  qui ne garde que les faces de la case sur l'enveloppe).

## Blocs agrandis (BLOCS_GRANDE_TAILLE_DESIGN, 2026-12-23)

18 blocs d'une case ont un successeur à la taille de Space Engineers. L'ancien garde identifiant, états, contenu, aspect et statistiques ;
le successeur est un bloc à empreinte d'identifiant `<ancien id>_<L>x<H>x<P>`. **Un seul objet par couple**, sous l'ancien identifiant
(`SuccessorBlockItem`) : les deux blocs le rendent (copie du bloc). Table des couples : `BlockSuccessors`.

Un couple est **activé** par son nom dans `BlockSuccessors.ACTIVE` : les 18 le sont depuis le 2026-12-24. L'objet pose le successeur, la palette ne montre que lui, la
pipette, les sélections et les raccourcis de l'outil faits avec l'ancien identifiant donnent le successeur en pose automatique, et l'ancien
s'appelle « … (ancien modèle) » ; il ne se construit plus que par un plan qui le contient. Un couple non activé ne changerait rien pour le
joueur, et son successeur serait un bloc de test.

| Successeur | Liste, temps, masse |
|---|---|
| `oxygen_tank_1x2x1`, `hydrogen_tank_1x2x1` | ancien × 2, contenance comprise |
| `solar_panel_4x2x1`, `advanced_solar_panel_4x2x1`, `hydrogen_engine_1x1x2`, `oxygen_hydrogen_generator_1x2x1` | ceux de l'ancien ; électricité inchangée |
| `ship_welder_1x1x2`, `ship_grinder_1x1x2`, `piston_1x1x2` | ceux de l'ancien |
| `medical_room_2x1x2`, `beacon_1x2x1`, `antenna_1x6x2`, `large_cargo_container_3x3x3`, `ship_drill_1x1x3`, `missile_launcher_1x1x2`, `landing_gear_1x3x2`, `gatling_turret_3x3x3`, `missile_turret_3x3x3` | propres (`LargeBlockDefinitions`, plan §5) |

- **Case fonctionnelle** : seule la case principale porte la block entity et compte pour un bloc fonctionnel (`SEEntityBlock#isFunctional`,
  limites de bases et de vaisseaux). Clic, menu et réglages : depuis n'importe quelle case.
- **Collision** : cube plein, sauf les panneaux (dalle avant et longerons), le mât et la parabole de l'antenne, la fosse de la salle médicale
  (plancher et dossier) et les tourelles (dalle, couronnes et contreforts du socle, boîte centrale de 28 px de côté pour la tête). `registerSized` met `forceSolidOn` : l'eau n'emporte jamais une case à petite collision. L'antenne n'est étanche que
  par-dessous (son pied laisse aussi passer l'air sur les côtés), une tourelle aussi (sa dalle) ; la fosse ne l'est pas.
- **Panneaux** : dos au support, donc face au ciel quand on vise le sol. Production = celle de l'ancien × moyenne de l'exposition des
  8 cases de la face avant (`SolarPanel#cellBlocks`, `SolarPanelBlockEntity#meanExposure`) ; un rayon par case dans l'espace (deux à bord),
  dans le plafond commun (`SolarBudget`) ; au-delà, les panneaux jamais calculés passent d'abord, puis le calcul le plus ancien (`RayQueue`).
  Ils font de l'ombre comme un bloc plein. Au sol, un panneau collé sous un bloc en relief ou un bloc agrandi ne produit rien, comme sous le
  cube plein d'avant, bien que la lumière du ciel y entre (`SolarExposure#closesFace`) ; feuilles, eau et blocs déjà ouverts à la lumière en
  laissent toujours 40 %, le verre tout.
- **Salle médicale** : soin à 3 blocs de la case la plus proche ; réapparition devant la face avant de la case principale, sinon au-dessus ou
  à côté, jamais dans l'empreinte (`SuitStation#stationCells`, `RespawnService`).
- **Grand conteneur** : 729 emplacements (`LargeBlockDefinitions#LARGE_CARGO_ROWS`), un port au centre de chaque face sauf l'avant. Menu
  `spacecraft:large_cargo` à vrais emplacements ; la fenêtre en montre 6 rangées et défile côté client seulement (molette, barre, flèches, page,
  début, fin), jamais pendant un glisser ; Maj + double-clic : une seule demande au serveur, qui déplace toutes les piles de la même sorte
  (`LargeCargoMenu#clickMenuButton`), une fois par tick au plus. Dans un programme, `count` et `get(b, "fill")` y coûtent 14 fois leur prix (une fois par tranche de 54
  emplacements entamée). Sauvegarde : format vanilla
  jusqu'à 256 emplacements, numéro entier au-delà (`SlotStorage`). Détruit, il lâche des piles entières, les identiques regroupées
  (`BulkDrops`), au plus une fois. Un entonnoir y range et y puise comme dans tout conteneur.
- **Outils et lance-missiles** : la case principale est celle de devant : zone de travail, bouche, effets et sons sont ceux de l'ancien bloc posé
  à sa place. Dos contre la face cliquée ; ports sur les cinq faces libres de la case du fond, aucun ailleurs. Rien ne tourne : ni l'ancien
  modèle ni le nouveau n'ont d'état « en marche ».
- **Train d'atterrissage** : case principale au milieu des trois patins (face avant) ; un seul lien par train, quel que soit le patin qui
  touche (`GearLinks#scan`), et la même force de rupture. À cheval sur deux vaisseaux, il se verrouille au premier qui l'accepte ;
  avec P, d'abord à ce que le joueur peut modifier, ensuite seulement en saisie d'un vaisseau étranger. Plaque magnétique inchangée.
- **Piston** : case principale à l'avant, d'où sort la tige ; port de convoyeur à l'arrière. Vitesse, force, course et tête de l'ancien.
- **Tourelles** : socle contre la face cliquée (`AutoOrientation#MOUNT_OUT`), canon au repos dans le sens du regard au sol et au plafond, vers le
  haut sur un mur ; ports au bas du socle (dessous, flancs, dos), aucun ailleurs. Arme, portée, consommation, règles de cible et réglages de
  l'ancienne. Pivot à 22 px au-dessus de la case principale, bouches à 1,47 et 1,19 bloc (`TurretGeometry`). Un tir part du bord de l'empreinte
  et la ligne de vue y commence aussi : la tourelle ne se touche jamais, et un bloc collé à elle masque toujours, même celui que le canon
  traverse. Les six tubes, à 1,25 bloc de l'axe, convergent vers le point visé ; un tube bouché cède son tour aux autres, et une cible que l'axe
  voit mais qu'aucun tube ne voit est laissée pour une autre.
  - **Butée basse** : celles de Space Engineers, −43° (gatling) et −58° (missiles), au lieu de −10° pour les anciennes, dont le pivot est
    plus bas ; canons et paniers gardent plus de 3 px du socle sur tout le tour. Tout monstre collé à l'empreinte est tiré, au sol, au
    plafond et contre un mur, jusqu'au poisson d'argent (0,4 × 0,3 bloc) : quand le centre d'une cible est trop bas, la tourelle vise le
    haut de sa boîte (`TurretTargeting#aimPoint`), et le tir finit la descente sous le canon arrêté en butée, de 2° au plus pour la gatling
    et de 0,5° pour les missiles, la tolérance de tir (`TurretBlockEntity#lowestPitch`). Une cible que ce tir manque n'est pas
    visée. En mouvement, c'est l'endroit où le tir la rejoindra qui compte : trop bas, elle passe après toute autre cible, et une cible
    dont seul le haut dépasse après celles qui se visent au centre ; seule, la tête la suit et tire dès qu'elle remonte. La même règle vaut pour les anciennes
    tourelles, avec leur butée de −10°.
  - **Cible montée sur la tourelle** ou au ras d'elle : la gatling la tire au ras de sa tête (`TurretGeometry#closeStart`), si rien ne
    l'en sépare ; le lance-missiles la laisse, le missile naîtrait derrière elle (revérifié au moment du tir, avant de prendre la munition).
- **Réglages copiés** (« Copier », « Coller », « Appliquer à tous ») : un ancien bloc et son successeur sont du même type
  (`BlockSuccessors#sameType`).
- **Parties lumineuses** : aucun de ces dix-huit blocs n'a d'état « en marche » visible ; hublot, écrans, lanterne et feu de tête luisent aux
  paliers complet et endommagé, pas au palier partiel (gabarits `_unlit`).
- **Objet copié d'un ancien bloc** (`block_state`) : les propriétés que l'ancien et le successeur nomment pareil sans les définir pareil
  (`orientation` d'un panneau) sont ignorées à la pose (`SuccessorBlockItem#stateProperties`).

Démonter un bloc rend sa propre liste. Textures d'un successeur : `<ancien id>_<rôle>`, comme les images livrées (`MultiCellModels`).
Compatibilité couverte par `SizedBlockGameTests` : les échantillons `/legacy/anciens_blocs_*` (structure, plan, vaisseau) ont été écrits
avant les successeurs et ne se régénèrent pas.

## Recettes (P1b)
- `spacecraft:refining` : `raw_<métal>` (et les blocs de minerai) → produit raffiné, rendement 1 ; `raw_<métal>_block` → 9, en 9 fois plus de temps ; fer, or et cuivre
  vanilla idem (cuivre : 40 ticks, lingot de cuivre) ; pierre/cobblestone/deepslate/cobbled deepslate → `refined_gravel`, rendement 0,5. Le four ne cuit plus
  les minerais du mod.
- `spacecraft:assembling` : les 20 composants ; `basic: true` (kit de survie) pour plaques, composant de
  construction, grille métallique, poutrelle, tubes, moteur, ordinateur, écran, verre pare-balles. Bouteilles d'oxygène
  (fer 3, nickel, silicium) et d'hydrogène (fer 3, nickel, cobalt), 60 ticks, non basiques (P5).
- Établi (depuis P4) : seulement `survival_kit`, `solar_panel`, `battery` à partir d'objets vanilla (leur liste de
  construction égale leur recette) et `grid_converter` (écran, ordinateur, 2 composants de construction, plaque d'acier) ;
  depuis le 2026-12-22, les blocs de minerai brut, dans les deux sens (voir « Minerais »).
  Tous les autres blocs se **construisent** (listes plus bas) ; les anciennes recettes de blocs complets sont supprimées.
  Un datapack qui en rajoute une doit l'aligner sur la liste du bloc.
- `spacecraft:assembling` (P4, `basic: true`) : `welder` (5 fer, 1 nickel, 1 gravier raffiné, 60 ticks), `grinder` (3 fer,
  1 nickel, 2 gravier, 1 silicium, 60), `hand_drill` (6 fer, 2 nickel, 2 gravier, 1 silicium, 80), `construction_tool`
  (2 fer, 1 silicium, 40).
- `spacecraft:assembling` (0.3.0, `basic: true`) : `paint_gun` (3 fer, 1 nickel, 1 silicium, colorants rouge, jaune et bleu, 60 ticks).
- `spacecraft:assembling` (P9, lot 4, non basiques) : `gatling_ammo` (4 fer, 1 nickel, 2 poudre de magnésium, 60 ticks),
  `missile` (6 fer, 2 nickel, 1 silicium, 4 poudre de magnésium, 1 platine, 120 ticks).

## Composants de données
- `spacecraft:stored_energy` (double, MWh) : charge portée par un objet de batterie (mondes d'avant P4, copie créative),
  rendue à la pose. Depuis P4 les batteries n'ont plus de table de butin : meulées, elles rendent leurs composants.
- `spacecraft:construction_selection` (P4) : `{block: identifiant, facing?: direction, orientation?: orientation de forme}`,
  sélection de l'outil de construction (bloc déclaré, face imposée — `FACING`, ou `HORIZONTAL_FACING` pour les roues —, orientation
  de forme d'armure parmi 24 ; absentes = automatique). Porté aussi par chaque raccourci de construction (sa propre sélection).
- `spacecraft:gas_litres` (float, L, P5) : contenu d'une bouteille d'oxygène ou d'hydrogène (0 par défaut, 100 au plus).
- `spacecraft:blueprint` (P9, lot 5) : `{id: UUID, name, blocks}`, référence d'un plan écrit à la bibliothèque des plans (dossier
  global `blueprints/`, jamais les blocs) ; absent = plan vierge.

## NBT commun des block entities fonctionnelles (P9, lot S)
Écrit par `SEBlockEntity` pour toutes nos block entities (monde et bord), clés facultatives sauf `enabled` :
- `enabled` (booléen, vrai par défaut) : marche/arrêt ; même clé que les champs propres d'avant le lot S (émetteur, réacteur,
  générateur de gravité, moteur à hydrogène), relue sans migration. Sans effet pour le cargo et le connecteur.
- `custom_name` (≤ 32 points de code, filtré comme les noms GPS) ; `groups` (liste de 8 noms de 24 points de code au plus).
- `block_id` (long non nul) : identifiant stable, tiré à la première demande ; retiré de la copie créative avec données.
- `placer` (UUID) : joueur qui a posé le bloc dans le monde (propriétaire hors vaisseau des agents automatiques).
- Batterie : `charge_mode` (`recharge` ou `discharge` ; absent = automatique).
- Propulseurs (les six) : `power_limit` (entier de 0 à 99, limite de puissance en % ; absent = 100), réglé par l'écran générique, le terminal
  de grille et les actions.
- Connecteur : `auto_lock` (booléen) et `transfer_mode` (`drain` ou `receive` ; absent = normal), réglés par l'écran générique
  (champs « Verrouillage automatique » et « Transfert »).

Interaction : clic accroupi à main vide (ou clic simple sur un bloc sans écran propre) → écran générique de configuration
(menu `spacecraft:block_config`, payloads `spacecraft:block_config` et `spacecraft:block_screen_state`). Textes : `gui.spacecraft.config.*`,
`action.spacecraft.*`, `property.spacecraft.*`, `message.spacecraft.config.denied`, `message.spacecraft.vent.status.off` ; connecteur :
`gui.spacecraft.config.connector.*` (champs et modes) et `gui.spacecraft.connector.status.*` (lignes d'état du transfert).

## Logique (P9, lot 2) — fait
Membres de grille (`spacecraft:grid_member`), minables à la pioche, immobiles face aux pistons, sans table de butin, constructibles ;
catégorie de palette `logic` (« Logique »), la lampe en « Utilitaires ». Consommateurs d'énergie de priorité « utilitaires » ; ils
ne travaillent qu'en marche, fonctionnels et alimentés.

| Bloc | États | Liste de construction (* critique) | Intégrité | Seuil | Temps | Masse | Énergie |
|---|---|---|---|---|---|---|---|
| `timer_block` | `facing`, `running` | interior_plate ×2, construction_component ×2, computer*, interior_plate | 106 | 91 | 3 s | 300 kg | 0,2 kW |
| `sensor` | `facing`, `active` | interior_plate ×2, construction_component, computer, detector_component ×2*, interior_plate | 136 | 121 | 4 s | 300 kg | 2 kW |
| `event_controller` | `facing`, `active` | interior_plate ×2, construction_component ×2, display, computer ×2*, interior_plate | 112 | 97 | 3 s | 300 kg | 0,2 kW |
| `button_panel` | `facing`, `pressed`, `button` (0 à 3 : bouton allumé) | interior_plate ×2, construction_component, display, computer*, interior_plate | 81 | 66 | 2 s | 200 kg | 0,1 kW |
| `interior_light` | `lit` (lumière 15) | interior_plate, construction_component* | 45 | dernière | 1 s | 100 kg | 0,5 kW |

- Block entities et NBT : `spacecraft:timer` (`delay` et `remaining` en ticks, `running`, `actions`) ; `spacecraft:sensor` (`extents` : 6
  entiers devant, derrière, gauche, droite, haut, bas, 1 à 32 ; `filters` : masque équipage 1, autres joueurs 2, monstres 4,
  animaux 8, objets 16, vaisseaux 32, vaisseaux étrangers seuls 64 ; `active`, `on_detect`, `on_lost`) ;
  `spacecraft:event_controller` (`property`, `comparator` `at_least`/`at_most`, `threshold`, `combine` `any`/`all`, `targets` :
  8 cibles au plus, `active`, `on_met`, `on_cleared`) ; `spacecraft:button_panel` (`labels` : 4 libellés de 16 caractères, `anyone`,
  `button_0` à `button_3`) ; `spacecraft:interior_light` (champs communs seuls). Listes : codec `ActionList` (`{slots: [{index,
  slot: {target: {type: block|group|grid, …}, action, arg?}}]}`).
- Poste de pilotage : block entity `spacecraft:cockpit` (NBT `toolbar`, même codec, puis `toolbar2` à `toolbar6` depuis la 0.4.0,
  barres vides non écrites ; sans marche/arrêt), créée vierge pour un vaisseau d'avant P9. Même type pour le siège de pilotage (`pilot_seat`, 2026-10-30) : barre d'outils commune aux sièges de
  commande.
- Menus `spacecraft:timer`, `spacecraft:sensor`, `spacecraft:event_controller`, `spacecraft:button_panel` (écrans propres ; réglages par
  `spacecraft:block_config`) et `spacecraft:grid_terminal` (terminal de grille).
- Payloads : `spacecraft:terminal_open`, `spacecraft:terminal_edit`, `spacecraft:terminal_groups` (2026-12-21 : un groupe ajouté à
  plusieurs blocs choisis dans le terminal, ou retiré d'eux, client vers serveur), `spacecraft:terminal_power` (2026-12-22 : limite de
  puissance des propulseurs choisis, client vers serveur), `spacecraft:grid_terminal` (grand),
  `spacecraft:action_list_edit`, `spacecraft:toolbar_trigger`, `spacecraft:seat_toolbar` (champ `vehicleId` : le vaisseau, ou la
  monture d'un siège du monde), `spacecraft:seat_fire` (2026-10-30 : gâchette d'un siège de la grille du monde, client vers serveur).
- Touche `key.spacecraft.terminal` (K) ; assis à un poste dont l'une des six barres est réglée, les chiffres 1 à 9 déclenchent la
  barre affichée (F3 + chiffre reste à vanilla) ; Ctrl + 1 à 6 choisit la barre affichée (0.4.0).
- Modèles et textures : section « Blocs d'une case en relief ».
- Traductions : blocs, `action.spacecraft.*` (open, close, toggle, depressurize_toggle, lock, unlock, auto_lock_toggle,
  transfer_normal, transfer_drain, transfer_receive, start, stop, trigger_now, equip, thrust_limit_inc, thrust_limit_dec, set_thrust_limit), `property.spacecraft.*`, `gui.spacecraft.terminal.*`, `.toolbar.*`, `.actions.*`, `.timer.*`, `.sensor.*`,
  `.event.*`, `.button.*`, `.logic.*`, `gui.spacecraft.palette.category.logic`, `message.spacecraft.terminal.*`, `.toolbar.*`,
  `.button.*`, `.logic.unpowered`, `key.spacecraft.terminal`.

## Bloc programmable (P9, lot 6) — fait
Membre de grille, minable à la pioche, immobile face aux pistons, sans table de butin, constructible (catégorie `logic`) ; posé
face avant vers le joueur. Consommateur « utilitaires » ; ne lance de programme qu'en marche, fonctionnel et alimenté.

| Bloc | États | Liste de construction (* critique) | Intégrité | Seuil | Temps | Masse | Énergie |
|---|---|---|---|---|---|---|---|
| `programmable_block` | `facing`, `running` (programme prêt : écran allumé) | steel_plate ×2, construction_component ×2, large_steel_tube, motor, display, computer ×2*, steel_plate | 467 | 367 | 6 s | 800 kg | 0,5 kW |

- Classe `content.block.logic.ProgrammableBlock`, block entity `spacecraft:programmable_block`
  (`logic.program.ProgrammableBlockEntity`) ; valeurs `BlockDefinitions.PROGRAMMABLE_BLOCK` ; réglages `logic.program.ProgramSettings`
  (`mode` ON/OFF, `stepsPerRun` 10 000, `globalStepsPerTick` 100 000, `actionsPerRun` 64, `sourceMaxChars` 8 000,
  `sourceMaxLines` 400, `outputLines` 20, `persistMaxVars` 32, `memoryPerRun` 65 536, `savesPerSecond` 2,
  `pendingRunsPerBlock` 8, `queueMax` 4 096, `queuePerOwner` 512, `minRunCost` 50, `tickMillisBudget` 5 ms).
- NBT : `source` (texte du programme, 8 000 caractères au plus), `persist` (liste `{name, value: {type: nil|bool|num|str|ref, …}}`),
  `frequency` (0 à la demande, 1 chaque tick, 2 toutes les 10 ticks, 3 toutes les 100 ticks ; absent = 0), `error` (erreur
  d'exécution : `kind`, `line`, `column`, `key`, `args`), `stopped`, `output` (20 lignes), `pending_runs` (arguments des
  lancements en attente, 8 au plus ; revue finale de P9), plus les champs communs du lot S.
  L'arbre syntaxique n'est jamais sauvegardé (recompilé au chargement).
- Actions `run` (argument texte ≤ 64, différée), `run_default` (sans argument, différée), communes `onoff`/`on`/`off` ;
  propriétés `running` (prêt) et `error`.
- Éditeur à la souris : molette, trois lignes par cran ; Maj + molette, sur les côtés (2026-12-24, `CodeEditor`).
- Menu `spacecraft:programmable_block` (`ProgramMenu`, éditeur `ProgramEditorScreen`) ; réglages par `spacecraft:block_config` :
  champs 16 fréquence, 17 exécuter (argument), 18 arrêter, 19 réinitialiser ; payload `spacecraft:program_source` (source, dans les
  deux sens).
- Modèle et textures : section « Blocs d'une case en relief ».
- Traductions : bloc, `action.spacecraft.run`, `.run_default`, `property.spacecraft.error`, `gui.spacecraft.program.*` (éditeur,
  états, fréquences, panneau latéral), `script.spacecraft.error.*` (47 erreurs du langage, liste `ScriptError#ALL_KEYS`).
- `spacecraft:paint_gun` (0.3.0) : `{color, finish, secondary, eraser}`, réglage d'un pistolet à peinture ; absent = réglage neuf (rouge).


## Écrans des programmes (SCREENS_DESIGN) — faits
Blocs à empreinte (`multicell`), membres de grille, minables à la pioche, constructibles (catégorie `logic`), 24 orientations, posés dos
contre la face visée. Consommateurs « utilitaires ». Ils affichent la page d'un bloc programmable (`write`, `bar`, `color`, `size`, `clear`).

| Bloc | Cases (l × h × p) | Rangées, dalle en points de police | Liste de construction (* critique) | Intégrité | Seuil | Temps | Masse | Énergie |
|---|---|---|---|---|---|---|---|---|
| `screen_1x1` | 1 × 1 × 1 | 8, 84 × 84 | interior_plate ×2, construction_component, bulletproof_glass, computer, display ×2*, interior_plate | 146 | 131 | 3 s | 100 kg | 0,1 kW |
| `screen_2x1` | 2 × 1 × 1 | 8, 180 × 84 | interior_plate ×2, construction_component ×2, bulletproof_glass ×2, computer, display ×4*, interior_plate | 246 | 231 | 5 s | 200 kg | 0,2 kW |
| `screen_3x2` | 3 × 2 × 1 | 18, 276 × 180 | interior_plate ×4, construction_component ×5, bulletproof_glass ×6, computer ×2, display ×12*, interior_plate ×2 | 662 | 632 | 10 s | 600 kg | 0,6 kW |

- Classe `content.block.logic.TextScreenBlock` ; case principale : la première, ou la case du bas au milieu pour `screen_3x2`. Collision :
  un panneau de 4 px (z 12 à 16). Aucun port de convoyeur, aucune lumière émise.
- État `lit` (faux par défaut), écrit sur toutes les cases : en marche, fonctionnel et alimenté. Un plan et un désassemblage l'ignorent.
- Block entity commune `spacecraft:screen` (`logic.screen.TextScreenBlockEntity`) : `blocks("screen")` trouve les trois. Propriété `lit`.
- NBT : `page` (liste de lignes `{text ou bar (millièmes), size, color}`), `page_writer` (identifiant du bloc programmable), `page_writer_name`,
  `page_notice` (1 arrêté, 2 en erreur ; absent sinon). Relecture bornée : une page invalide est oubliée. Rien de tout cela dans un plan ni
  dans une copie créative.
- Payload `spacecraft:screen_pages` (serveur vers client) ; aucun paquet du client.
- Étanchéité : la règle générale des formes s'applique. Le dos plein d'un écran ferme donc une paroi, à la différence de Space Engineers
  (`IsAirTight` à faux) ; ses autres côtés laissent passer l'air. Un cadre de porte ou un trou d'un bloc peut ainsi être bouché par un écran.
- Modèles `template_screen_<taille>` : rôles propres `cadre`, `dalle`, `eteinte` (dalle éteinte), communs aux trois tailles. Le texte est
  dessiné par le client devant la dalle, il n'est pas dans le modèle.
- Traductions : blocs, `gui.spacecraft.screen.status.*` (ligne d'état du terminal), `gui.spacecraft.screen.notice.*` (bandeau).

## Attachements (API Fabric)
- `spacecraft:paint` (0.3.0, chunk, persistant, **synchronisé**) : peinture des armures et des vitres du chunk, liste
  `{pos, colors, runs}` par section peinte (`PAINT_DESIGN.md` §3). À bord : clé `paint` du NBT du vaisseau, même forme ; dans un plan : champ
  facultatif `paint`.
- `spacecraft:construction` (P4, chunk, persistant, **non synchronisé**) : entrées `{p, m, i}` des blocs incomplets ou
  endommagés (position, unités montées, intégrité). À bord, même table dans le NBT du vaisseau (clé `construction`).
- `spacecraft:room_oxygen` (P7, chunk, persistant, **non synchronisé**) : `{p, o, r}`, O2 (litres) des pièces dont la graine (plus
  petite case) est dans ce chunk. À bord : clé `room_oxygen` du NBT du vaisseau, liste `{seed, litres, rule}` (graine locale). `r` / `rule` : règle
  d'étanchéité à l'écriture (1 ; absente avant la 0.4.0, voir P7_DESIGN §6.4).
- `spacecraft:room_air` (P7, joueur, synchronisé à lui seul, **non persistant**) : `{kind, percent, flags}`, état de la pièce
  où il respire (HUD).

## Vaisseaux (P2) — blocs orientables
- `cockpit` — **bloc à empreinte 1×2×3, modèle Blockbench** (refonte M8, COCKPIT_L_DESIGN), voir « Blocs à empreinte » ci-dessous
- `pilot_seat` (2026-10-30) — siège de pilotage, section « Siège de pilotage » ci-dessous
- `passenger_seat`, `passenger_cabin` (2026-12-22) — siège passager ouvert et cabine passager fermée, section ci-dessous
- `atmospheric_thruster` — **bloc à empreinte 1×1×2 en relief** (fiche 07), voir « Blocs à empreinte » ci-dessous
- `large_atmospheric_thruster` — **grand propulseur atmosphérique, 2×2×4** (fiche 07b), voir « Blocs à empreinte » ci-dessous
- `ion_thruster` — **bloc à empreinte 1×1×2 en relief** (fiche 08), voir « Blocs à empreinte » ci-dessous
- `large_ion_thruster` — **gros propulseur ionique, 3×2×4** (fiche 08b), voir « Blocs à empreinte » ci-dessous
- `hydrogen_thruster` — **bloc à empreinte 1×1×2 en relief** (fiche 09, modèle Blockbench) : moteur-fusée (cloche ronde évasée,
  gorge rouge-orangé émissive 9, chambre, turbopompe, bâti, platine) ; pose `FACE_OUT`, 24 orientations ; cinq ports sur la case du fond (dos,
  flancs, dessus, dessous), jamais par la tuyère (P5) ; non volatil, comme dans SE
- `large_hydrogen_thruster` — **gros propulseur à hydrogène, 4×3×4** (fiche 09b, modèle Blockbench) : moteur-fusée à cloche de 3 cases de
  diamètre et deux turbopompes ; case principale (1, 0, 3),
  cinq ports sur la tranche du fond ; poussée 7,36 MN, 9,8 t, 66,7 L d'H2 par tick (valeurs proposées)
- `gyroscope` — en relief (section « Blocs d'une case en relief »)
- `landing_gear` — front (patin), side
- `connector`, `merge_block`, `magnetic_plate` — P8 (section « Interactions entre grilles »)
- `ship_drill`, `ship_welder`, `ship_grinder` — P9, lot 3 (section « Outils de vaisseau »)
- `rotor`, `hinge`, `piston` et leurs têtes — P9 (section « Sous-grilles mécaniques »)
- `wheel_suspension_1x1`, `wheel_suspension_2x2`, `wheel_suspension_3x3` — roues (section « Roues »)
- `grid_converter` — item (outil d'assemblage/désassemblage de vaisseau)

## Siège passager et cabine passager (2026-12-22) — fait
Demande du joueur : « il faut ajouter un siège passager. Tu peux réutiliser la texture du poste de pilotage mais c'est juste un
siège qui sert à s'asseoir pour avoir des passagers dans son vaisseau, ils ne peuvent pas piloter le vaisseau ». La première version
reprenait la cabine fermée du poste ; le joueur voulait le siège ouvert et garde les deux : « c'était les sièges que je voulais pas
les cockpit, garde les quand même ».
- `passenger_seat` (« Siège passager » / « Passenger Seat ») : `PassengerSeatBlock` étend `PilotSeatBlock` : une case, orientations
  horizontales, même assise, même œil, mêmes sorties, deux blocs de hauteur libre, ni air ni recharge. Masse 300 kg
  (`PASSENGER_SEAT_MASS_KG`). Composants : plaque intérieure ×2, composant de construction ×2, plaque d'acier.
- `passenger_cabin` (« Cabine passager » / « Passenger Cabin ») : `PassengerCabinBlock` étend `CockpitBlock` : même empreinte
  1×2×3, même pose, mêmes ports, mêmes sorties, même œil, oxygène et recharge de la combinaison comme au poste (à bord, pour
  l'équipage). Masse 1 000 kg (`PASSENGER_CABIN_MASS_KG`). Composants : plaque d'acier, plaque intérieure ×2, composant de
  construction, écran, verre pare-balles ×3, plaque d'acier.
- Les deux : palette Vaisseau, après le siège de pilotage ; seuil = dernière unité, comme les postes ; pas de recette d'établi. Dans
  le code, « siège passager » (`isPassengerSeat`) désigne les deux.
- Aucune commande : `ControlSeat#commands` est faux, `ShipSeats` les range à part des postes, et leur block entity commune
  `spacecraft:passenger_seat` n'est pas une `CockpitBlockEntity`, donc `SeatSession` est nul : ni pilotage, ni barre d'outils, ni
  gâchette, ni menu de construction du poste. Entrées de pilotage forgées : ignorées (seul `controllerId` pilote).
- Vaisseau à sièges passagers seuls : `hasControls` faux (ni pilotage, ni amortisseurs) ; `isOccupied` vrai quand un passager est
  assis (chunks gardés, statut du HUD envoyé, place libérée sous la Terre comme pour un pilote). Prise en main à distance et
  pilote automatique permis avec des passagers à bord ; un passager qui passe à un poste met fin à la session distante.
- Ouverts à tous les joueurs (`OWNERSHIP.md` §2.6). Montée sans siège désigné (`/ride`) : un poste libre pour qui peut piloter,
  sinon un siège passager.
- Occupant : HUD du vaisseau en lecture (« passager »), barre d'objets vanilla, regard libre (`PassengerLook`) ; pas de caméras du
  vaisseau (`]`, `[`). Étranger à l'équipage : ni énergie, ni réservoirs, ni outils, ni armes au HUD. Touche K : à bord, la liste des
  commandes à distance (on ne vise aucun bloc depuis un siège) ; au sol, comme à pied. Au sol : panneau « Siège » à deux lignes.
- Modèle du siège : gabarit `template_passenger_seat_000` (redessiné le 2026-12-24), celui du siège de pilotage sans consoles ni manches (la
  collision suit, `PilotSeatBlock#SEAT_BOXES`) ; rôle `cuir`, bleu, et matières communes `se_*`.
- Modèle de la cabine : gabarits du poste (`templatesOf(COCKPIT)`), vitrage et tôle partagés avec lui.
  Textures propres `passenger_cabin_siege`, `_livree` et paliers (`tools/art_pilotage.py`) : capitonnage et livrée bleus.
- Tests : JUnit `ShipSeatsTest` ; GameTests `PassengerSeatGameTests` (à bord, un passager sur chaque bloc) ; test client
  `SharedSeatsClientGameTest` (captures `passager_*`) ; `tools/test_pilot_seat_textures.py`, `tools/test_block_art.py`.

## Siège de pilotage (2026-10-30) — fait
Siège de commande **ouvert**, pour faire des cockpits sur mesure (demande du joueur : « un siège qui fonctionne comme un
cockpit, aussi utilisable sur les grilles qui n'ont pas été converties en vaisseau »).
- Bloc `pilot_seat` (« Siège de pilotage » / « Pilot Seat »), palette Vaisseau, orientations horizontales (`facing` = regard de
  l'occupant, comme le poste), `build_stage`, block entity `spacecraft:cockpit` (barre d'outils). Masse 400 kg
  (`BlockDefinitions.PILOT_SEAT_MASS_KG` : le tiers du poste, sans verrière ni cabine). Composants : plaque intérieure,
  composant de construction ×2, écran, ordinateur, plaque d'acier (intégrité 181 ; seuil = dernière unité, comme le poste : la
  plaque d'acier encaisse 100 points de choc avant que le siège ne serve plus). Pas de recette d'établi.
- Modèle (redessiné le 2026-12-24) : gabarit `template_pilot_seat_000`, tiré de `tools/maquettes/blockbench/pilot_seat.bbmodel` comme les
  autres blocs en relief ; écrans éteints au palier partiel (`_000_unlit`). Non occultant ; collision et contour = boîtes
  englobantes des pièces (`PilotSeatBlock#SEAT_BOXES`, `#CONTROL_BOXES`), tournées avec le siège. La hauteur de l'assise et la face
  du dossier n'ont pas bougé : l'occupant est assis au même endroit.
- Textures : rôles `cuir`, `commandes` et matières communes `se_*`, peintes par `tools/art_pilotage.py`. Les anciens atlas
  `pilot_seat_{base,frame,back,cushion,controls}` ne sont plus utilisés.
- Occupant : assis sur l'assise, œil à 1,03 bloc au-dessus d'elle (corps du joueur assis), soit 1,47 au-dessus du bas du bloc :
  il faut deux blocs de hauteur libre (un bloc à collision pleine dans la case de l'œil refuse l'assise, message
  `message.spacecraft.seat.no_headroom`). Ni air ni recharge de combinaison (pas de convoyeur, pas de statut `IN_COCKPIT`) : il
  respire l'air de sa pièce.
- À bord d'un vaisseau : exactement le poste (pilote aux commandes ou passager, barre d'outils, HUD, frein à main, roues,
  caméra, sortie devant le siège).
- Place de sortie (2026-12-21, `P3_DESIGN.md` §17.2, point 13), pour le siège **et** le poste : la première place libre dans
  l'ordre du poste, puis sa colonne de sortie, puis la place libre la plus proche sur un bloc du vaisseau (3 cases autour du
  siège). Libre veut dire : hors des blocs du vaisseau, hors des blocs du monde et hors de la coque de tout autre vaisseau, sans
  traverser le monde ni un autre vaisseau pour y aller. Aucune place libre : la touche Maj laisse le joueur assis
  (`message.spacecraft.seat.no_exit`) au lieu de le descendre dans un bloc ; c'est aussi le cas, en multijoueur, dans la
  cabine basse d'un vaisseau à l'envers posé sur le sol. Une descente forcée (poste cassé, déconnexion) garde l'ancien choix.
- Sur une grille du monde (non assemblée), pour le siège **et** le poste : clic droit, on s'assoit sur une monture invisible
  (entité `spacecraft:world_seat`, 0,25 × 0,25, sans rendu, jamais sauvegardée ; descente par Maj, sortie devant le siège ; sans
  place libre autour du poste, Maj laisse assis, avec le même message) ; pas
  de pilotage (HUD « Siège : pilotage — grille non assemblée ») ; la barre d'outils du siège (touches 1 à 9, réglée au terminal
  K ouvert assis) commande les blocs de la grille avec les seuls droits du joueur, comme le terminal ; un équipement tire par
  `spacecraft:seat_fire`. Assembler la grille ou casser/meuler le siège débarque l'occupant. Accroupi à main vide : écran
  générique de configuration. Dans le monde, la barre n'affiche que ce que le joueur peut commander (le reste : absent, sans
  nom) ; s'asseoir respecte le délai de remontée de vanilla (60 ticks après une descente) et un débit de 4 par seconde
  (`message.spacecraft.seat.cannot_sit`) ; le faux joueur d'un bloc automatique ne s'assoit pas.
- Qui s'assoit (2026-12-05, `OWNERSHIP.md` §2.6), pour le siège **et** le poste de pilotage, protection active : à bord,
  l'équipage du vaisseau (propriétaire, son équipe ou son groupe) et les opérateurs ; sur une grille du monde, l'équipe du poseur
  du poste et les opérateurs (un poste sans poseur est public). Les autres sont refusés (« Ce vaisseau / Ce bloc appartient à
  X… ») ; un occupant qui perd ses droits se lève au tick suivant comme par Maj (`message.spacecraft.seat.crew_only`) ; à bord,
  si la sortie le mettrait hors du vaisseau (toit, flanc), il reste assis sans aucune commande
  (`message.spacecraft.seat.crew_only_stay`). Vaisseau sans propriétaire ou protection inactive : ouvert à tous.
- Traductions : `block.spacecraft.pilot_seat`, `entity.spacecraft.world_seat`, `message.spacecraft.pilot_seat.occupied`,
  `message.spacecraft.seat.no_headroom`, `message.spacecraft.seat.cannot_sit`, `message.spacecraft.seat.no_exit`,
  `message.spacecraft.seat.crew_only`, `message.spacecraft.seat.crew_only_stay`,
  `hud.spacecraft.seat.*` (title, piloting, not_a_ship, toolbar, terminal, stand_up). Le message
  `message.spacecraft.cockpit.not_a_ship` (« assemblez d'abord le vaisseau ») est retiré.

## Outils (P4/P5) — items
`welder`, `grinder`, `hand_drill`, `construction_tool` (P4, en jeu), `oxygen_bottle`, `hydrogen_bottle` (P5, en jeu), `paint_gun` (0.3.0,
`PAINT_DESIGN.md`).

### Raccourcis de construction (barre d'action, 2026-10-30)
- `construction_shortcut` — item (`ConstructionShortcutItem`, sous-classe de `ConstructionToolItem`, pile de 1) : **jamais un
  vrai objet**. Ni recette, ni onglet créatif, ni table de butin ; tag `c:hidden_from_recipe_viewers`. Il porte
  `spacecraft:construction_selection` (bloc de la palette, orientation propre). Tenu en main, il se comporte exactement comme l'outil
  réglé sur ce bloc (aperçu, pose du squelette, touches de rotation, pipette, HUD, contour du générateur de gravité) : aucune
  logique n'est redéfinie.
- Création depuis la palette G (`ConstructionShortcutPayload` : `CREATE`, `MOVE`, `REMOVE`, validé par
  `content/item/ConstructionShortcuts`) : on glisse un bloc sur l'un des 9 emplacements de la barre affichés en bas de la palette,
  ou touche 1–9 sur un bloc survolé. Un raccourci se glisse vers un autre emplacement (échange avec un raccourci) ; glissé hors de
  la barre, ou clic droit dessus, il est supprimé. Un vrai objet à l'emplacement visé va dans le premier emplacement libre de
  l'inventaire principal (9 à 35) ; inventaire plein : refus (`message.spacecraft.shortcut.inventory_full`), rien ne bouge. En
  survie, il faut un vrai `construction_tool` dans l'inventaire (`message.spacecraft.shortcut.need_tool`) ; en créatif, c'est
  libre. **Seule la création exige l'outil** : un raccourci existant reste utilisable sans outil (le tenir pour poser, le tourner,
  changer son bloc en le tenant par un clic sur la palette ou la pipette). Le serveur refuse : emplacement hors de 0–8, bloc hors palette
  (`ConstructionDefinitions#isInPalette` : déclaré, ni caché ni ancien), joueur mort ou spectateur, menu de conteneur ouvert,
  plus de 8 demandes par seconde ou 240 par minute (`message.spacecraft.shortcut.too_fast`, au plus un par seconde). Sans emplacement
  libre, le vrai objet se range aussi sur les piles identiques entamées si elles peuvent tout prendre. Retour : clic du serveur si
  l'édition est faite, note grave si elle est refusée ; une demande sans effet n'est pas envoyée, la répétition du clavier non plus.
- Il n'existe que dans les emplacements 0 à 8 de la barre d'action de son joueur. Partout ailleurs il est **supprimé**, le vrai
  objet gardant sa place : inventaire principal, armure, main secondaire (F ou touche de l'écran), curseur d'un écran, grille
  d'artisanat, coffre, four, conteneurs du mod (cargo, machines), cadre, pot décoré, étagère (échange simple ou de rangée d'une
  étagère alimentée, voisines comprises), allay, porte-armure. Aucun conteneur de bloc ne l'écrit : les écritures des conteneurs
  vanilla et du mod le remplacent par une pile vide (`ConstructionShortcuts#admit`, mixin C16). Il ne tombe
  jamais (Q, Ctrl+Q, lâcher hors de l'écran, lâcher créatif, mort) et aucune entité d'objet ne le porte ; ni sac ni boîte de
  Shulker. En créatif, l'écran d'inventaire n'en écrit jamais (clic molette, copie, barre sauvegardée), ni dans un sac ou une boîte
  (retiré du contenu) ; la copie de bloc (clic molette sur un bloc) prend un emplacement sans raccourci tant qu'il en reste un
  (mixin C17). Pipette sur un bloc caché (tête d'articulation) : refusée. Les touches 1–9 dans
  l'écran d'inventaire de survie le gardent s'il reste dans la barre, le suppriment s'il en sort. Balayage côté serveur
  (`ConstructionShortcuts#sweep`) après chaque paquet d'inventaire et en début de tick ; mixins C3f, C3g, C3h, C4d, C15, C16, C17
  (ARCHITECTURE §9).
- Rendu (client) : modèle d'objet `spacecraft:construction_shortcut` (`items/construction_shortcut.json`, datagen) : icône du bloc
  choisi dans l'interface, modèle de l'outil (`fallback`) ailleurs ; petit coin ambre en haut à gauche de l'emplacement (mixin
  M18). Nom : `item.spacecraft.construction_shortcut.named` (« Raccourci de construction : %s »).
- Langues : `item.spacecraft.construction_shortcut`, `.named`, `gui.spacecraft.palette.toolbar`, `.toolbar.hint`, `.toolbar.need_tool`,
  `.toolbar.shortcut`, `.toolbar.item`, `message.spacecraft.shortcut.need_tool`, `.inventory_full`, `.too_fast` ; `gui.spacecraft.palette.hint`
  mentionne 1–9.

## Construction (P4)
- Propriété d'état `build_stage` (`complete` par défaut, `partial`, `damaged`, `frame`) sur tous les blocs constructibles :
  toute sous-classe de `SEBlock` (elle doit appeler `super.createBlockStateDefinition`, vérifié au démarrage), plus
  `ArmorSlopeBlock` et `WindowBlock`. Aucune table de butin (`noLootTable`, posé par `ModBlocks#functionalProperties` et
  `#armorProperties`) : **ne pas ajouter de `dropSelf`** pour un bloc constructible.
- Listes de construction : `core/definition/ConstructionDefinitions#declare` (source unique). Pour un nouveau bloc, une
  ligne :
  `define(ModBlocks.X, Category.LIFE_SUPPORT, secondes).with(objet, n)….critical(objet, n).with(…)` —
  `critical` marque le groupe dont la dernière unité est le seuil de fonctionnement (sans `critical` : la dernière unité ;
  obligatoire pour un bloc sans block entity). Catégories de palette : `ARMOR`, `LOGISTICS`, `PRODUCTION`, `ENERGY`,
  `LIFE_SUPPORT`, `UTILITY`, `SHIP`, `LOGIC` (P9, lot 2), `MECHANICAL` (P9, lot 1), `WEAPONS` (P9, lot 4), dans cet ordre (ajouts
  en fin d'énumération).
  Un bloc déclaré `hidden()` (têtes d'articulation) est soudé et meulé mais absent de la palette, de l'outil et des projections. Intégrité par composant : `core/definition/ComponentIntegrity`.
- Bloc constructible **non déclaré** : définition de repli (une unité, son propre objet de bloc, intégrité 200) ; il se
  fabrique comme avant, se pose complet, la meuleuse rend son objet ; absent de la palette.
- Modèles par palier (datagen) : complet = modèle du bloc ; `partial`/`damaged` = même gabarit avec les textures
  `<texture>_partial` / `<texture>_damaged` ; `frame` = `construction_frame` (`cube_all`), sauf pente (escaliers en
  treillis) et tube (enfants de `conveyor_tube_core`/`_arm`). `ModModelProvider#createOrientable`, `#createShipPart` et
  `#createRelief` le font d'office.
- Textures : `construction_frame` (treillis ajouré, cutout) ; pour **chaque** texture de bloc générée (overlays de minerai et
  blocs de minerai brut exceptés, blocs futurs compris), `<nom>_partial` (deux quadrants posés, treillis visible dans les deux autres) et
  `<nom>_damaged` (brûlures, bosse, fissures, opaque), dérivées par `tools/gen_textures.py`.
- Tags de bloc : `spacecraft:drill_immune` (2026-12-16, remplace `spacecraft:drillable` : blocs que les deux foreuses
  épargnent en plus de la règle du code, `#minecraft:wither_immune` et le vide de structure ; la règle, `DrillRules`, écarte
  aussi l'air, les fluides, les blocs de grille du mod, les blocs d'opérateur, la dureté négative et les blocs de station) ;
  `spacecraft:drill_whole_block`
  (glace, glace compactée, glace bleue : rendues entières) ; `spacecraft:drill_overrides_use` (`#c:ores` : le clic droit de la
  foreuse à main sur un minerai lance le forage au lieu d'utiliser le bloc).
- Touches : `key.spacecraft.construction_palette` (G) ; rotation du bloc à la Space Engineers (ARMOR_SHAPES_DESIGN, « Rotation à
  la Space Engineers », un quart de tour par appui, axes relatifs à la vue) : `key.spacecraft.rotate_yaw_plus` (Page ↓) et
  `rotate_yaw_minus` (Suppr) — lacet ; `rotate_pitch_plus` (Début) et `rotate_pitch_minus` (Fin) — tangage ;
  `rotate_roll_plus` (Inser) et `rotate_roll_minus` (Page ↑) — roulis ; `rotate_auto` (Retour arrière) — orientation
  automatique. L'ancienne `construction_rotate` (R, Maj+R, Ctrl+R) est supprimée ; R n'est plus prise par le mod.
- Langues de la rotation : `key.spacecraft.rotate_*`, `hud.spacecraft.construction.rotation`, `.axis.yaw|pitch|roll`,
  `.hint` (`%s : palette`), `.hint.rotation` (`%s : auto · %s : palette`), `gui.spacecraft.palette.hint.shapes` (sept libellés de
  touches), `message.spacecraft.construction.rotation.impossible|none`.

| Bloc | Liste (ordre de montage ; * = groupe dont la dernière unité est critique) | Intégrité | Seuil | Temps |
|---|---|---|---|---|
| `light_armor_block` | steel_plate ×2 | 200 | dernière | 2 s |
| `light_armor_slope` | steel_plate ×1 | 100 | dernière | 1,5 s |
| `heavy_armor_block` | steel_plate ×4, metal_grid ×2, steel_plate ×2 | 660 | dernière | 6 s |
| `window_block` | girder, bulletproof_glass ×2 | 135 | dernière | 3 s |
| `conveyor_tube` | interior_plate, construction_component, small_steel_tube | 60 | dernière | 1,5 s |
| `conveyor_junction` | interior_plate ×2, construction_component ×2, small_steel_tube ×2, motor | 160 | dernière | 3 s |
| `conveyor_sorter` | interior_plate ×3, construction_component ×3, small_steel_tube ×3, motor, computer ×2*, interior_plate | 237 | 222 | 4 s |
| `small_cargo_container` | interior_plate ×3, construction_component ×3, small_steel_tube, computer*, interior_plate | 166 | 151 | 4 s |
| `large_cargo_container` | interior_plate ×6, construction_component ×6, metal_grid ×2, small_steel_tube ×2, motor, computer*, interior_plate ×2 | 431 | 401 | 8 s |
| `survival_kit` | iron_ingot ×3, crafting_table, furnace*, redstone ×2, iron_ingot ×2 | 155 | 105 | 5 s |
| `refinery` | steel_plate ×3, construction_component ×2, large_steel_tube ×2, motor ×2, metal_grid, computer*, steel_plate | 691 | 591 | 15 s |
| `assembler` | steel_plate ×3, construction_component ×2, motor ×2, metal_grid, display, computer*, steel_plate | 576 | 476 | 12 s |
| `solar_panel` | iron_ingot ×3, glass ×3, daylight_detector*, iron_ingot ×2 | 150 | 110 | 4 s |
| `battery` | iron_ingot ×2, copper_ingot ×2, redstone ×3*, iron_ingot ×2 | 125 | 85 | 6 s |
| `advanced_solar_panel` | girder ×2, construction_component ×2, computer, solar_cell ×4*, steel_plate | 215 | 115 | 6 s |
| `advanced_battery` (2×2×2 : huit fois la liste et le temps de l'ancienne batterie avancée d'une case) | steel_plate ×24, construction_component ×16, computer ×8, power_cell ×24*, steel_plate ×8 | 4 888 | 4 088 | 64 s |
| `cockpit` (6 cases, 24 orientations) | steel_plate, interior_plate, construction_component, display ×2, computer, bulletproof_glass ×3, steel_plate | 436 | dernière | 8 s |
| `pilot_seat` (orientations horizontales) | interior_plate, construction_component ×2, display, computer, steel_plate | 181 | dernière | 5 s |
| `passenger_seat` (orientations horizontales) | interior_plate ×2, construction_component ×2, steel_plate | 190 | dernière | 4 s |
| `passenger_cabin` (6 cases, 24 orientations) | steel_plate, interior_plate ×2, construction_component, display, bulletproof_glass ×3, steel_plate | 445 | dernière | 7 s |
| `landing_gear` | steel_plate ×2, construction_component ×2, large_steel_tube, motor, steel_plate | 460 | dernière | 6 s |
| `atmospheric_thruster` | steel_plate ×3, construction_component ×2, large_steel_tube ×2, metal_grid, motor ×3*, steel_plate | 730 | 630 | 10 s |
| `ion_thruster` | steel_plate ×3, construction_component ×2, large_steel_tube, thruster_component ×4*, steel_plate | 800 | 700 | 12 s |
| `gyroscope` | steel_plate ×3, construction_component ×2, metal_grid, large_steel_tube, motor ×2, superconductor ×2, computer*, steel_plate | 751 | 651 | 10 s |
| `medical_room` (P5, survie) | interior_plate ×3, metal_grid ×2, small_steel_tube, display, medical_component*, interior_plate | 200 | 185 | 10 s |
| `oxygen_hydrogen_generator` (P5, survie) | steel_plate ×3, construction_component, large_steel_tube, motor ×2, computer*, steel_plate | 571 | 471 | 10 s |
| `oxygen_tank` (P5, survie) | steel_plate ×3, large_steel_tube ×2, small_steel_tube ×2, computer*, steel_plate | 551 | 451 | 8 s |
| `hydrogen_tank` (P5, survie) | steel_plate ×3, large_steel_tube ×4, computer*, steel_plate | 641 | 541 | 10 s |
| `hydrogen_engine` (P5, énergie) | steel_plate ×3, large_steel_tube, motor ×2, power_cell, computer*, steel_plate | 591 | 491 | 10 s |
| `hydrogen_thruster` (P5, vaisseau) | steel_plate ×3, construction_component, metal_grid, large_steel_tube ×3*, steel_plate | 640 | 540 | 10 s |
| `air_vent` (P7, catégorie survie) | steel_plate ×3, construction_component ×4, motor ×2, computer ×2*, steel_plate | 602 | 502 | 6 s |
| `sliding_door` (P7, catégorie armure ; porte de 2 blocs, une liste pour les deux cases, orientations horizontales) | interior_plate ×4, construction_component ×4, small_steel_tube, motor, computer*, steel_plate ×2 | 436 | 236 | 4 s |
| `hangar_door` (P7, catégorie armure ; ancienne porte, cachée depuis le 2026-10-30 : hors palette, outil, pipette, projection) | steel_plate ×3, construction_component ×4, small_steel_tube ×2, motor ×2, computer*, steel_plate | 631 | 531 | 6 s |
| `hangar_shutter` (porte de hangar à caisson, catégorie armure ; une entrée pour le caisson et tout son rideau) | steel_plate ×4, construction_component ×6, small_steel_tube ×4, motor ×3, computer*, steel_plate ×2 | 961 | 761 | 8 s |
| `hangar_shutter_curtain` (rideau, caché, jamais sélectionnable ni projetable ; liste nominale, lue seulement pour une case orpheline : une case rattachée renvoie tout au caisson) | steel_plate | 100 | 100 | 1 s |
| `small_reactor` (P6b, énergie) | steel_plate ×3, construction_component ×2, large_steel_tube ×2, metal_grid, computer, reactor_component ×4*, steel_plate ×2 | 871 | 671 | 15 s |
| `large_reactor` (P6b, énergie) | steel_plate ×6, construction_component ×4, large_steel_tube ×4, metal_grid ×4, motor ×2, computer ×2, superconductor ×2, reactor_component ×12*, steel_plate ×4 | 2162 | 1762 | 30 s |
| `gravity_generator` (P6b, utilitaires) | steel_plate ×3, construction_component ×3, large_steel_tube, motor ×2, computer, gravity_component ×2*, steel_plate | 1831 | 1731 | 15 s |
| `antenna` (P6b, utilitaires) | steel_plate ×2, large_steel_tube ×2, small_steel_tube ×3, construction_component ×2, computer, radio_component ×3*, steel_plate | 616 | 516 | 10 s |
| `beacon` (P6b, utilitaires) | steel_plate ×2, construction_component ×2, small_steel_tube ×2, computer, radio_component ×2*, steel_plate | 451 | 351 | 6 s |
| `connector` (P8, vaisseau) | steel_plate ×3, construction_component ×2, small_steel_tube ×4, motor, computer ×2*, steel_plate | 562 | 462 | 8 s |
| `merge_block` (P8, vaisseau) | steel_plate ×3, construction_component ×2, large_steel_tube, motor ×2*, computer, steel_plate | 601 | 500 | 8 s |
| `magnetic_plate` (P8, vaisseau) | steel_plate ×2, construction_component ×2, motor, steel_plate | 400 | dernière | 4 s |
| `rotor`, `hinge` (P9, mécanique) | steel_plate ×3, construction_component ×2, large_steel_tube, motor ×2*, computer, steel_plate | 601 | 500 | 8 s |
| `piston` (P9, mécanique) | steel_plate ×3, construction_component ×2, large_steel_tube ×3, motor ×2*, computer, steel_plate | 721 | 620 | 10 s |
| `rotor_head`, `hinge_head`, `piston_head` (P9, cachées) | steel_plate ×2, construction_component | 230 | dernière | 3 s |
| `wheel_suspension_1x1` (roues, mécanique) | steel_plate ×2, construction_component ×2, small_steel_tube ×2, large_steel_tube, motor*, steel_plate | 490 | 390 | 6 s |
| `wheel_suspension_2x2` (roues, mécanique) | steel_plate ×3, construction_component ×3, small_steel_tube ×3, large_steel_tube ×2, motor ×2*, steel_plate ×2 | 835 | 635 | 9 s |
| `wheel_suspension_3x3` (roues, mécanique) | steel_plate ×5, construction_component ×4, small_steel_tube ×4, large_steel_tube ×3, metal_grid ×2, motor ×4*, steel_plate ×3 | 1380 | 1080 | 14 s |

## Interactions entre grilles (P8, lot B) — fait
Membres de grille (`spacecraft:grid_member`), minables à la pioche, immobiles face aux pistons, sans table de butin, constructibles
(listes ci-dessus), catégorie « vaisseau » de la palette ; posés, leur face avant regarde à l'opposé de la face cliquée.
- `connector` (1 500 kg) — états `facing`, `link` ∈ {`unlinked`, `ready`, `locked`}, `build_stage` ; block entity
  `spacecraft:connector` (NBT `auto_lock`, `transfer_mode` ∈ {`drain`, `receive`} absent en mode normal ; pour un connecteur du
  monde, `link: {ship, pos}`) ; modèle : section « Blocs d'une case en relief » ; relié aux convoyeurs par toutes ses faces sauf le port. Clic droit : verrouiller /
  déverrouiller ; accroupi : écran générique (`Configurable` : champ booléen `FIELD_AUTO_LOCK` « Verrouillage automatique »,
  choix `FIELD_TRANSFER_MODE` « Transfert » normal / vider / recevoir), sans marche/arrêt. Transfert Vider/Recevoir (2026-10-14, `ship/dock/ConnectorTransfer`) : un connecteur « vider » verrouillé à un
  connecteur « recevoir » déplace jusqu'à `ShipSettings.connectorTransferPerTick` (64 ; ≤ 0 : désactivé) objets par tick des
  cargos de son réseau de convoyeurs propre vers ceux du réseau propre d'en face, si les propriétaires des deux côtés peuvent
  chacun commander le connecteur de l'autre (`TargetRights`) ; ligne d'état (`StatusDetail`, écran et terminal ; clés
  `gui.spacecraft.connector.status.*`) : `transferring`, `idle`, `full`, `refused`, `no_cargo`, `no_partner_cargo`, `disabled`,
  `waiting_receive`, `waiting_drain`. Logique : actions
  `lock`, `unlock`, `lock_toggle`, `auto_lock_toggle`, `transfer_normal`, `transfer_drain`, `transfer_receive` ; propriétés
  `state` (0 libre, 1 prêt, 2 verrouillé), `auto_lock`, `transfer_mode` (0 normal, 1 vider, 2 recevoir).
- `merge_block` (1 200 kg) — états `facing`, `merge` ∈ {`idle`, `aligning`}, `build_stage` ; block entity `spacecraft:merge_block`
  (décompte transitoire, non sauvegardé ; logique de fusion au lot C) ; modèle :
  section « Blocs d'une case en relief ».
- `magnetic_plate` (500 kg) — sous-classe du train d'atterrissage (patin à la face avant) ; forme : semelle de 4/16 à la face
  avant et fût central de 6/16 ; modèle : section « Blocs d'une case en relief »,
  squelette écrit à la main `template_magnetic_plate_000_frame`.
- Les variantes d'état (`_ready`, `_locked`, `_active`, comme `_idle` des réacteurs) n'ont pas de dérivées `_partial` /
  `_damaged` : les paliers non complets sont communs aux états.
- NBT du vaisseau : clé `dock` = `{links: [{kind, self, other: {ship} | {dimension, pos}, other_pos, rotation, translation,
  axial}]}` (liens d'amarrage, des deux côtés).
- Touche `key.spacecraft.ship_lock` (P par défaut, comme les interactions sociales vanilla, neutralisées pendant le pilotage) :
  verrouille ce qui est prêt, sinon déverrouille tout.
- Payload `spacecraft:ship_cluster` (composition des groupes amarrés, serveur → client).
- Traductions : blocs, `message.spacecraft.dock.*` (prêt, verrouillé, déverrouillé, obstrué, pas de connecteur en face, rien à
  faire, refus du propriétaire, lien perdu, train verrouillé/déverrouillé, contrôle par un autre vaisseau ; les messages
  `dock.auto_lock.*` du clic accroupi ont disparu avec l'écran générique, 2026-10-14), `message.spacecraft.merge.*` et `message.spacecraft.split.*` (lot C), `hud.spacecraft.ship.dock.*`,
  `key.spacecraft.ship_lock`.

## Outils de vaisseau (P9, lot 3) — fait
Membres de grille, minables à la pioche, immobiles face aux pistons, sans table de butin, constructibles (catégorie
« vaisseau » de la palette), posables à bord ; posés, leur face avant (face de travail) regarde à l'opposé de la face cliquée.
Classe `tools.ShipToolBlock(kind)`, block entity commune `spacecraft:ship_tool` (`ShipToolBlockEntity`) ; états `facing`,
`build_stage` ; reliés aux convoyeurs par toutes leurs faces sauf l'avant ; modèles `createShipPart` (`<nom>_front` à l'avant,
`<nom>_back` à l'arrière, `<nom>_side` sur les quatre autres faces).

| Bloc | Liste (critique *) | Intégrité / seuil / temps | Masse | Énergie | Textures |
|---|---|---|---|---|---|
| `ship_drill` | acier ×3, construction ×2, gros tube ×2, moteur ×3*, acier ×1 | 700 / 600 / 10 s | 2 500 kg | 150 kW en service | `ship_drill_front` (tête à cannelures, couronne ambrée), `_side`, `_back` |
| `ship_welder` | acier ×3, construction ×2, gros tube ×1, moteur ×2, ordinateur ×1*, acier ×1 | 601 / 501 / 8 s | 1 500 kg | 100 kW en service | `ship_welder_front` (trois buses), `_side`, `_back` |
| `ship_grinder` | acier ×3, construction ×2, gros tube ×1, moteur ×3*, acier ×1 | 640 / 540 / 8 s | 1 500 kg | 100 kW en service | `ship_grinder_front` (disque denté), `_side`, `_back` |

- Valeurs : `BlockDefinitions.SHIP_DRILL/WELDER/GRINDER` (`ShipToolDefinition` : puissance, débit, rayon 1,5, avance 1,0,
  cibles, masse ; foreuse, depuis le 2026-10-28 : zone de 3 × 3 × 2, demi-côté = rayon, profondeur = 2 × avance) ; réglages serveur `tools.ShipToolSettings` (`drillRatePerTick` 1,2, `welderSpeed` 1,5, `grinderSpeed` 3,0,
  `maxTargets` 4, `effectInterval` 4, `maxRememberedTargets` 4 096). Priorité électrique `UTILITY`.
- NBT de la block entity : `continuous` (marche continue, absent = faux), `Items` (tampon de 9 emplacements, absent s'il est
  vide), plus les champs communs du lot S. Le tampon n'est accessible à aucune face (ni entonnoir ni tube) ; meulé, son contenu
  suit la règle des conteneurs.
- Configuration (écran générique) : champ 16 `gui.spacecraft.ship_tool.continuous` (booléen) ; état détaillé de l'écran
  `gui.spacecraft.ship_tool.status.*` (`off`, `idle`, `no_power`, `no_target`, `working`, `cargo_full`, `missing` avec l'objet,
  `no_owner`, `ship_limit`, `ship_size`, `obstructed`, `head_refused`),
  clés génériques `status`, `status_arg`, `status_bad` de l'état propre (`BlockConfigService`).
- Actions `use_toggle`, `use_on`, `use_off` (plus les communes `onoff`, `on`, `off`) ; propriétés `active` (en service),
  `blocked` (en service mais empêché) et `status` (rang de `ShipToolStatus`, dans l'ordre ci-dessus de 0 à 11 : 7 sans
  propriétaire, 8 limite de vaisseaux et de bases du propriétaire, 9 vaisseau à sa taille maximale, 10 place prise sur un bras
  d'articulation projeté, 11 tête d'articulation refusée par sa base, le 2026-12-26 ; ajoutée à la fusion
  du lot 6 pour les programmes, libellé commun `property.spacecraft.status` « État »). Équipables (`Equippable`) : l'action `equip` de la barre d'outils d'un poste leur donne
  la gâchette du pilote (`setTriggerHeld`, réaffirmée à chaque tick, retombée 2 ticks après). État détaillé (`StatusDetail`)
  aussi au terminal de grille.
- HUD du pilote : `PilotStatusPayload` gagne `tools` (par outil : présent, actif, bloqué) et `cargoFill` ; textes
  `hud.spacecraft.ship.tools.{drill,welder,grinder,active,idle,blocked}`, `hud.spacecraft.ship.cargo`.
- Textes : blocs, `action.spacecraft.use_*`, `property.spacecraft.blocked` (`property.spacecraft.active`, « Actif », est commune avec
  la logique du lot 2).

## Projecteur de plans (P9, lot 5) — fait
Bloc `projector` : membre de grille, minable à la pioche, immobile face aux pistons, sans table de butin, constructible (catégorie
« utilitaires » de la palette), posable à bord ; face avant vers le joueur qui le pose. Classe `blueprint.ProjectorBlock`
(`LogicBlock`), block entity `spacecraft:projector` (`ProjectorBlockEntity`) ; états `facing`, `build_stage`, `active` (optique
allumée pendant la projection) ; modèle : section « Blocs d'une case en relief ».

| Bloc | Liste (critique *) | Intégrité / seuil / temps | Masse | Énergie | Textures |
|---|---|---|---|---|---|
| `projector` | acier ×3, construction ×2, gros tube ×1, moteur ×1, ordinateur ×2*, acier ×1 | 562 / 462 / 8 s | 1 200 kg | 10 kW (plan chargé, en marche) | `projector_optic`, matières `se_*` |

Objet `blueprint` (plan) : pile de 16, texture `item/blueprint`, lueur quand il est écrit ; recette d'établi sans forme : papier ×3
et ordinateur ×1. Vierge : clic droit en visant un vaisseau qu'on peut modifier → capture (le nom donné à l'enclume devient celui
du plan ; le fichier écrit est rappelé dans le chat), ou `/blueprint load <nom>` (plan vierge en main principale). Écrit : clic
droit sur un projecteur → copie du plan dans le projecteur (droit de configurer le bloc).

- Valeurs : `BlockDefinitions.PROJECTOR` (`LogicDefinition` : 0,01 MW, 1 200 kg) ; réglages serveur `blueprint.BlueprintSettings`
  (`MAX_BLOCKS` 4 096 et `MAX_SECTIONS` 256, réglages `blueprints.max_blocks` et `blueprints.max_sections`, `perPlayer` 32,
  `total` 4 096, `hologramRange` 64, `maxOffset` 32, `compareIntervalTicks` 20, `syncIntervalTicks` 10, `maxScanVolume` 65 536, `cacheSize` 16). Priorité électrique `UTILITY`.
- NBT de la block entity : `blueprint` (copie du plan : `{version, id, name, author, author_name, created, anchor, anchor_facing,
  blocks}`, blocs au format de `ShipBlockStorage`), `offset` (absent = 0, 0, 0), `rotation` (rang dans les 24 rotations ; absent = 0),
  plus les champs communs du lot S.
- **Bibliothèque des plans (globale, 2026-10-29)** : dossier `<dossier du jeu>/blueprints/`, commun à tous les mondes (en solo,
  celui de l'instance, p. ex. `…\Instances\Space engineers\blueprints\` ; sur un serveur dédié, celui du serveur). Un fichier
  NBT compressé par plan, au format de la copie du projecteur, au **nom lisible** tiré du nom du plan : `Mon vaisseau.nbt`,
  doublons `Mon vaisseau (2).nbt` (nom nettoyé : séparateurs et caractères interdits sous Windows remplacés par `_`, caractères
  invisibles retirés, points et espaces de tête et de fin retirés, `CON`/`NUL`/`COM1`… préfixés de `_`, 48 caractères au plus).
  Le dossier peut être un lien symbolique ou une jonction (résolu au démarrage). Index en mémoire, reconstruit au démarrage du
  serveur en parcourant le dossier (repris du monde précédent en solo : seuls les fichiers changés sont relus), relu (fichiers
  changés seulement) à chaque `/blueprint list` : on peut ajouter, renommer, copier ou supprimer des fichiers à la main pendant que
  le jeu tourne. Fichier illisible, de plus de 4 Mio, de plus de 16 384 blocs ou 1 024 sections (l'enveloppe,
  `BlueprintSettings.Limits.CEILING`, quel que soit le réglage), lien, en double (même identifiant : le fichier
  au nom du plan, sinon le plus ancien, garde l'identifiant ; supprimer l'un le rend à l'autre) ou en collision de nom (même nom à
  la casse ou aux accents près) : ignoré et signalé (journal, et aux opérateurs dans la liste) ; bloc inconnu d'un plan : remplacé
  par de l'air. Migration : au démarrage, les plans de l'ancienne bibliothèque du monde (`<monde>/data/spacecraft/blueprints/<uuid>.nbt`)
  jamais migrés y sont copiés (même identifiant : objets et projecteurs restent valides), une fois par identifiant (registre du
  monde `data/spacecraft/blueprint_migration.dat` : un plan migré puis supprimé ne revient pas) ; l'ancien dossier n'est jamais
  modifié. L'ancien index `data/spacecraft/blueprint_index.dat` n'est plus lu.
- Droits : un joueur voit, charge et supprime ses plans ; un plan **partagé** est visible et chargeable par tous, supprimable par
  un gestionnaire : sur un serveur dédié, seulement un fichier sans auteur ; en solo et en réseau local, aussi un plan dont l'auteur
  n'est jamais venu dans ce monde (fichier déposé par l'hôte). Un gestionnaire (opérateur de niveau 2, console, hôte d'une partie
  solo) voit et gère tout. Un plan qu'on ne voit pas répond comme un plan inexistant. Quotas : `perPlayer` par auteur (plans sans
  auteur hors quota ; hôte d'une partie solo et opérateurs exemptés), `total` pour tous.
- Écran : menu `spacecraft:projector` (configuration générique) ; champs 16 à 18 décalage X, Y, Z (−32..32), 19 rotation (0..23),
  20 « Retirer le plan » ; état propre `plan_name`, `plan_author`, `plan_blocks`, `plan_id`, `projecting`, `powered`, `report`
  (`total`, `built`, `weld`, `missing`, `floating`, `indicative`, `conflicts`, `unknown`, `extras`, `extras_counted`), `grid_ship` et
  `grid_pos` (vaisseau porteur ou −1, case de grille : la projection que règle la rangée des couches), et `status`.
- Couches (`P9_DESIGN.md` §9.11), réglage du projecteur commun à tous (NBT `layers` : `mode`, `layer`) :
  `blueprint.ProjectionLayers`, demandes `blueprint.ProjectionLayersService` ; touches
  `key.spacecraft.projection_layer_up` (Page ↑), `projection_layer_down` (Page ↓) et `projection_layer_mode` (Début), soudeuse à main
  tenue ; textes `gui.spacecraft.projector.layer*`, `hud.spacecraft.projection.layer|layers`,
  `message.spacecraft.projection.layers_all|layer_single|layer_up_to|by_crew|layers_refused`.
- Logique : marche/arrêt communs ; propriétés `remaining` (blocs restants), `conflicts` (mauvais blocs), `complete` ; état
  détaillé `gui.spacecraft.projector.status.{no_plan,no_power,complete,remaining}` (terminal, écran générique).
- Parties mobiles (`P9_DESIGN.md` §9.12) : textes `gui.spacecraft.projector.waiting_one|waiting|waiting_tooltip`,
  `gui.spacecraft.blueprint_preview.moving_parts|moving_parts_one|components|component_count`,
  `message.spacecraft.blueprint.projection_obstructed`, `message.spacecraft.joint.head_base_damaged|head_foreign|head_failed`,
  `command.spacecraft.blueprint.print.done_part|done_parts|too_large_part|too_many_joints|too_spread_parts|not_connected_part|overlapping_parts|part_failed`.
- Réseau : `spacecraft:projection_v5` (`ProjectionPayload` ; v2 le 2026-12-05, ancre en entiers variables ; v3 à l'audit de
  sécurité du 2026-12-05, lot D : tick du serveur, délai de grâce des plans, `P9_DESIGN.md` §9.8 ; v4 et v5 le 2026-12-26 : couches
  montrées, puis grille du plan, vaisseau de cette grille et bases qui ont déjà une tête), `spacecraft:projection_layers_request` et `spacecraft:projection_layers_answer` (couches demandées, réponse),
  `spacecraft:blueprint_contents_v3` (`BlueprintContentsPayload`, grand, 1 Mio ; v2 le 2026-12-05, ancre en entiers variables ; v3 le
  2026-12-26, parties mobiles) et
  `spacecraft:blueprint_folder` (`BlueprintFolderPayload`, vide : ouvrir le dossier des plans chez l'hôte d'une partie solo).
- Commandes **`/blueprint`** (tous les joueurs ; alias `/spacecraft blueprint`, même code). Un plan se désigne par son nom de
  fichier sans `.nbt` (unique, proposé par l'autocomplétion, entre guillemets s'il contient des espaces ou des accents), son nom
  ou son identifiant (préfixe de l'UUID) :
  - `list [page]` : plans visibles, 8 par page (nom, blocs, auteur, date UTC, identifiant court) ; clic sur une ligne = propose
    `/blueprint load <nom>`, survol = détail (fichier, identifiant complet) ;
  - `load <plan>` : exige un plan vierge en main principale ; en consomme un seul (le plan écrit reste en main si la pile n'en
    comptait qu'un, sinon il va dans l'inventaire ou au sol) ; refus clair sinon (pas de plan vierge, introuvable, ambigu,
    plan d'un autre joueur, fichier disparu ou illisible) ;
  - `info <plan>` ; `delete <plan>` (demande de confirmation, puis `delete <plan> confirm` ou clic : supprime le fichier et ses
    copies écartées, ses plans ; tout pour un gestionnaire) ; `folder` (chemin du dossier pour un gestionnaire, clic = copier ; bouton « Ouvrir » en
    solo, `folder open`) ; `give <plan>` (opérateurs, sans plan vierge).
- Textes : bloc et objet, `tooltip.spacecraft.blueprint.*`, `gui.spacecraft.projector.*`, `hud.spacecraft.projection.*`,
  `property.spacecraft.{remaining,conflicts,complete}`, `message.spacecraft.blueprint.*` (dont `captured_file`, `saved_to`),
  `command.spacecraft.blueprint.*` (`list.*`, `load.*`, `delete.*`, `folder.*`, `problem.*`, `author.*`, `details`…).

## Sous-grilles mécaniques (P9, lot 1) — fait
Bases : membres de grille, minables à la pioche, immobiles face aux pistons, sans table de butin, constructibles (listes
ci-dessus), catégorie `MECHANICAL` de la palette (« Mécanique ») et de l'onglet créatif ; posées, leur face avant regarde à
l'opposé de la face cliquée ; reliées aux convoyeurs par toutes leurs faces sauf l'avant.
- `rotor` (1 800 kg), `hinge` (1 500 kg), `piston` (2 000 kg) — `JointBaseBlock`, états `facing`, `build_stage` ; block entity
  commune `spacecraft:joint_base` (`JointBaseBlockEntity`, consommateur `UTILITY` : 0,5 kW au repos + 10 kW à la vitesse maximale,
  réglable par l'écran générique : état, valeur, mode, vitesse, cible, limites, effort, verrou, tête automatique, tête attachée,
  sur 4 pages). Rotor et charnière en relief (section « Blocs d'une case en relief ») ; piston : textures
  `piston_front`, `_side`, `_back` (modèle `createShipPart`, dessus et dessous = `_side`).
- `rotor_head`, `hinge_head`, `piston_head` (600 kg) — `JointHeadBlock`, **sans objet**, cachées (ni palette, ni outil de
  construction : `ConstructionDefinitions.Builder#hidden`), créées en squelette par la base (unité 0 payée) dans un vaisseau
  à part ; en relief (section « Blocs d'une case en relief ») ; nœud de convoyeur sauf par l'arrière.
- `piston_tube_part` — bloc interne de rendu (sans objet, jamais posé) ; gabarit écrit à la main `template_piston_tube`
  (colonne de 6/16), texture `piston_tube` (32 × 32, sans paliers, `tools/art_portes.py`).
- Valeurs (`BlockDefinitions.ROTOR`, `HINGE`, `PISTON`, `JointDefinition`) : vitesse maximale π rad/s (30 tr/min) ou 5 m/s ;
  effort 10 MN·m ou 10 MN ; limites par défaut : rotor sans limite (±361° à l'écran), charnière ±90°, piston 0 à 10 blocs.
- NBT de la base : `joint: {value, rate, mode, velocity, target, lower?, upper?, effort, locked, auto_head, link?}` (unités
  internes : radians ou blocs ; `lower`/`upper` absents = limites de la définition ; `link` pour une base du monde seulement :
  `{ship, head, axis: {kind, origin, axis}, zero_rotation, zero_translation}`).
- NBT du vaisseau : liens `dock` de nature `joint`, avec `joint: {axis: {kind, origin, axis}, base}` (géométrie dans le repère
  de la base, côté du lien) ; `rotation`/`translation` = transformation à θ = 0.
- Payloads `spacecraft:ship_cluster` (v2 : arbre et articulations) et `spacecraft:ship_joint_values` (serveur → client).
- Réglages (`JointSettings`) : `reactionTorque`, `shareConveyors`, `sweepMaxSamples`, `attachDistance`, `attachAngleDeg`,
  `autoHead`, `maxJointsPerCluster` (32 : apparition et rattachement d'une tête refusés au-delà, état `limit`).
- Rattachement d'une tête libre (2026-12-02) : refusé si elle est déjà reliée à la grille de la base (son groupe de liens cite
  le vaisseau de la base, ou les deux côtés sont fixes : monde ou station ancrée) ; état `head_looped`, revu sans tête
  automatique ; aucune autre tête n'est créée.
- Logique (branchements avec le lot 2) : actions `reverse`, `lock_toggle`, `velocity_inc`, `velocity_dec`, `set_velocity`
  (tr/min ou m/s), `set_target` (degrés ou blocs), `attach`, `detach`, `add_head` (joueur), plus les communes ; propriétés
  `value` (degrés, ou blocs pour un piston), `rate` (tr/min ou m/s), `locked`, `attached`, `blocked` ; état détaillé
  (`StatusDetail` : `gui.spacecraft.joint.status.*`, alerte pour bloquée, surchargée, en conflit, sans énergie, tête manquante
  ou refusée) au terminal et en tête de l'écran générique ; valeur principale au terminal : `value`.
- Plans (lot 5) : la base se capture comme tout bloc ; les têtes, blocs cachés, ne sont jamais posées depuis une projection
  (case indicative, `GridCells#constructible`).
- Traductions : blocs, `gui.spacecraft.palette.category.mechanical`, `gui.spacecraft.config.page`, `gui.spacecraft.joint.*`
  (dont `status.limit` et `status.head_looped`), `message.spacecraft.joint.*` (tête détachée, attachée, composant manquant,
  place occupée, bloquée, surchargée, conflit, limite, tête déjà reliée), `action.spacecraft.{reverse, velocity_inc, velocity_dec, set_velocity, set_target, attach,
  detach, add_head}`, `property.spacecraft.{value, rate, locked, attached}` (`property.spacecraft.blocked`, « Bloqué », est
  commune avec les outils du lot 3).

## Roues (WHEELS_DESIGN, lot R1) — contenu, sans physique
Conception : `docs/WHEELS_DESIGN.md` (bilan R1 en fin de document). Trois blocs « suspension + roue » électriques pour véhicules
terrestres, membres de grille, minables à la pioche, immobiles face aux pistons (`PushReaction.BLOCK`), sans table de butin, sans
recette d'établi, catégorie `MECHANICAL` de la palette et de l'onglet créatif (liste `ModBlocks.WHEELS`).
- `wheel_suspension_1x1` (600 kg), `wheel_suspension_2x2` (1,6 t), `wheel_suspension_3x3` (3,6 t) — `WheelSuspensionBlock`
  (paramétré par `ship/wheel/WheelSize`, valeurs dans `BlockDefinitions.WHEEL_1X1/2X2/3X3`), carter = cube plein, états
  `facing` (`HORIZONTAL_FACING` : face de montage = côté de la roue, quatre directions horizontales seulement) et `build_stage`.
  Pose : face cliquée si elle est horizontale, sinon tournée vers le joueur ; l'outil de construction peut imposer l'une des
  quatre faces horizontales (rotation à la Space Engineers : seul le lacet agit). Block entity commune `spacecraft:wheel_suspension`
  (`WheelSuspensionBlockEntity`), passive (aucun tick propre).
- Blocs internes de rendu (sans objet, jamais posés, hors palette) : `wheel_part_1x1`, `wheel_part_2x2`, `wheel_part_3x3`
  (pneu à 8 ou 16 facettes, flancs, moyeu en relief ; gabarits `template_wheel_1x1/2x2/3x3`), `wheel_strut_part` (corps
  d'amortisseur 6 × 6 px, `template_wheel_strut`) et `wheel_rod_part` (tige 4 × 4 px, `template_wheel_rod`), tous écrits par
  `python tools/gen_wheel_models.py` (fichiers versionnés). Disposition de la roue : `ship/wheel/WheelLayout` (jambe de 0,375 bloc
  entre la face du carter et le flanc, centre de la roue à `0,5 + 0,375 + largeur/2` du centre du carter, axe à `axleDrop` sous
  le centre à pleine détente).
- Réglages `ship/wheel/WheelParams` (record immuable, bornes par taille, codec NBT tolérant, `StreamCodec` de 23 octets) : force
  % (5–100, défaut 50), amortissement % (0–100, 40), hauteur (± course/2 arrondie au pas de 0,05, 0), course (0,05 / 0,05 / 0,10
  à la course maximale 0,40 / 0,60 / 0,90, défaut maximum), adhérence % (0–100, 80), puissance % (0–100, 100), vitesse max (0 à
  30 / 35 / 40 m/s, défaut 15 / 20 / 25), braquage max (0–45°, défaut 30 / 25 / 20), inversions de propulsion et de braquage
  (non), propulsion et braquage actifs (oui), frein permanent (non), frein à main autorisé (oui), forçages −100 à 100 % (0).
- NBT de la block entity : `wheel: {strength, damping, height, travel, friction, power, max_speed, max_steer, invert_propulsion,
  invert_steering, propulsion, steering, brake, handbrake, propulsion_override, steering_override}` (champs absents = valeurs
  d'usine de la taille ; valeurs hors bornes ramenées à la lecture). Étiquette de mise à jour client : la clé `wheel` seule.
- Énergie : consommateur de priorité `THRUSTERS` ; demande `setPowerDemand(MW, tick)` valable pour le tick et le suivant (comme
  la commande d'un propulseur), nulle tant qu'aucune physique ne l'alimente et pour une roue arrêtée ou sous son seuil critique
  (unité critique = le dernier moteur).
- Écran générique (champs 16 à 32, six pages de trois champs) : force, amortissement, hauteur, course, adhérence, puissance, vitesse
  max, braquage max, inversions, propulsion et braquage actifs, frein permanent, frein à main, forçages, puis l'état (champ 32,
  choix en lecture seule : au sol, en l'air, gênée, sans énergie, hors service). Libellés `gui.spacecraft.wheel.*`, états
  `gui.spacecraft.wheel.state.*`.
- Logique : actions `brake_toggle`, `strength_inc`/`_dec`, `height_inc`/`_dec`, `friction_inc`/`_dec`, `power_inc`/`_dec`,
  `speed_inc`/`_dec`, `steer_inc`/`_dec`, `propulsion_toggle`, `steering_toggle`, `invert_propulsion`, `invert_steering`,
  `set_propulsion_override` (−100 à 100), `set_steering_override` (−100 à 100), `set_speed_limit` (0 à 40 m/s, ramené à la borne
  de la taille), plus les communes ; propriétés `speed` (m/s), `compression` (fraction de la course), `grounded`, `steer` (degrés),
  `power` (kW), `braking`, `obstructed` ; action de grille `handbrake_toggle` (`WheelHandbrake`, indicateur provisoire que lira
  la physique du lot R2). Enregistrées par `ship/wheel/WheelActions`.
- Rendu : `WheelSuspensionRenderer` (`BlockEntityRenderer` du monde statique) dessine la jambe télescopique et la roue à pleine
  détente, à l'arrêt ; l'état de rendu porte déjà `compression`, `roll` et `steer` (lots R2 et R3).
- Carters en relief, un par taille (section « Blocs d'une case en relief », moyeu à la face de montage) ; les textures
  `wheel_suspension_mount`, `_side` et `_top` ne servent plus.
- Textures des pièces (`python tools/wheel_textures.py`, générateur séparé de `gen_textures.py`, PNG versionnés) : pièces de rendu sans paliers `wheel_tread`, `wheel_side_1x1` (16 px), `wheel_side_2x2` (32 px),
  `wheel_side_3x3` (48 px), `wheel_strut` (atlas de la jambe).
- Traductions : blocs (dont les pièces internes), `gui.spacecraft.wheel.*`, `action.spacecraft.*` et `property.spacecraft.*` ci-dessus.

## Armes (P9, lot 4) — fait
Membres de grille, minables à la pioche, immobiles face aux pistons, sans table de butin, constructibles (catégorie « Armes » de la
palette), posables à bord ; posées, leur face avant (bouche, ou monture d'une tourelle) regarde à l'opposé de la face cliquée.
Ce qui suit décrit les blocs d'une case ; lance-missiles et tourelles à leur vraie taille : section « Blocs agrandis ».
Reliées aux convoyeurs par toutes leurs faces sauf l'avant ; modèles `createShipPart` (`<nom>_front`, `<nom>_back`, `<nom>_side`).
Gatling et lance-missiles : classe `combat.WeaponBlock(kind)`, block entity `spacecraft:weapon` (`WeaponBlockEntity`) ; tourelles
(gatling, et lance-missiles depuis le 2026-10-22) : classe `combat.TurretBlock(kind)` (monture vers le haut par défaut), block
entity commune `spacecraft:turret` (`TurretBlockEntity`, réglages propres par `TurretBlockEntity.Profile`) ; états `facing`,
`build_stage`.

| Bloc | Liste (critique *) | Intégrité / seuil / temps | Masse | Énergie | Textures |
|---|---|---|---|---|---|
| `gatling_gun` | acier ×3, construction ×2, petit tube ×2, moteur ×1, ordinateur ×1*, acier ×1 | 531 / 431 / 8 s | 1 000 kg | — | `gatling_gun_ammo`, `_barrel`, matières `se_*` |
| `missile_launcher` | acier ×3, construction ×2, gros tube ×2, moteur ×1, ordinateur ×1*, acier ×1 | 621 / 521 / 10 s | 1 500 kg | — | `missile_launcher_front` (quatre tubes), `_side`, `_back` |
| `gatling_turret` | acier ×3, construction ×2, petit tube ×2, moteur ×2, détecteur ×1, ordinateur ×1*, acier ×1 | 601 / 501 / 12 s | 2 000 kg | 2 kW | `gatling_turret_front` (monture), `_side`, `_back` ; tête `gatling_turret_head_front`, `_side`, `_back` |
| `missile_turret` | acier ×3, construction ×3, grille ×1, gros tube ×2, moteur ×3, ordinateur ×2*, acier ×1 (proportions de SE : acier 20, construction 30, grille 5, gros tube 6, moteur 16, ordinateur 12) | 762 / 662 / 15 s | 3 000 kg | 5 kW | `missile_turret_front` (monture à six boulons), `_side`, `_back` ; tête `missile_turret_head_front` (six tubes), `_side`, `_back` |

Blocs internes de rendu, sans objet ni palette, jamais posés : `turret_head_part` (modèle écrit à la main `template_turret_head` :
corps, viseur, masque, deux canons vers −Z ; pivot (8, 5, 8)), `missile_turret_head_part` (`template_missile_turret_head` :
caisson de 12 × 9 × 12, six tubes jointifs de 4 × 4 en deux rangées de trois dépassant de 1,5 vers −Z, autodirecteur au-dessus,
tourillons sur l'axe du tangage ; même pivot ; bouches des tubes à 0,6 bloc du pivot, `TurretGeometry`), les têtes en deux pièces des
tourelles de 3 × 3 × 3 cases (`gatling_turret_yaw_part`, `missile_turret_yaw_part` : fourche, lacet seul ; `gatling_turret_pitch_part`,
`missile_turret_pitch_part` : canons ou paniers, lacet et tangage ; gabarits `template_<tourelle>_head_yaw` et `_pitch`, tirés des maquettes par
`blockbench_maquette.py pieces`) et `missile_part` (`template_missile`, le long de +Y : corps, ogive, ailerons ; texture `missile_body`).

| Objet | Pile | Rôle | Texture |
|---|---|---|---|
| `gatling_ammo` | 16 | 100 coups de gatling ou de tourelle | `item/gatling_ammo` |
| `missile` | 8 | 1 missile (lance-missiles ou tourelle lance-missiles) | `item/missile` |

- Valeurs : `BlockDefinitions.GATLING/MISSILE/GATLING_TURRET/MISSILE_TURRET` (`WeaponDefinition` : cadence en ticks, vitesse à la bouche,
  vitesse maximale, accélération, portée, dispersion, points par balle ou au centre de l'explosion, rayon d'explosion, PV, coups
  par objet, puissance, masse, objets d'avance) — gatling : 2 ticks, 400 m/s, 400 m, 0,6°, 30 points, 4 PV ; missile : 20 ticks,
  50 → 200 m/s (300 m/s²), 800 m, rayon 4, 500 points et 20 PV au centre ; tourelle : comme la gatling, portée 96 m par
  défaut, réglable de 16 à `TURRET_MAX_RANGE` = 1 000 m (recherche et balles, 2026-10-22) ; tourelle lance-missiles : les missiles
  du lance-missiles (0,2°), portée 800 m par défaut, réglable de 16 à `MISSILE_TURRET_MAX_RANGE` = 2 000 m (recherche et distance
  parcourue par ses missiles), guidage `MISSILE_GUIDANCE_TURN_RATE` 6°/s, cône de l'autodirecteur `MISSILE_SEEKER_HALF_ANGLE` 45° ;
  `TURRET_TURN_RATE` 2 rad/s (les deux tourelles). Priorité électrique des tourelles `UTILITY`.
- Réglages serveur `combat.WeaponSettings` : `mode` (`AUTO` : solo seulement), `damageShips`, `damagePlayers`, `friendlyFire`,
  `damageTerrain`, `turretsTargetPlayers`, `turretsTargetShips`, `damagePassiveEntities` (`respectShipProtection` retirée le
  2026-10-21, `OWNERSHIP.md` ; changés par `/spacecraft weapons`, gardés
  dans `data/spacecraft/weapon_rules.dat`, `SavedData` `spacecraft:weapon_rules`) ; `maxBullets` 2 048, `maxMissiles` 128,
  `ammoPullInterval` 10, `turretSearchInterval` 10, `fireBroadcastRange` 128, `fireBroadcastMax` 64, `turretBroadcastRange` 96.
- NBT : `Items` (emplacement de munitions, absent s'il est vide ; au plus 2 objets, inaccessible aux entonnoirs), `rounds` (coups
  de la charge entamée) ; armes fixes `continuous` ; tourelles `range` (absente à la portée par défaut : 96 ou 800), `target_mobs`
  (seulement fausse ; absente : vraie), `target_players`, `target_ships`, `yaw`, `pitch` ; plus les
  champs communs du lot S. Démontée, l'arme rend ses objets de munitions entiers ; la charge entamée est perdue.
- Configuration (écran générique) : armes fixes, champ 16 `gui.spacecraft.weapon.continuous` ; tourelles, champs 16 portée
  (gatling 16..1 000, lance-missiles 16..2 000, au mètre, boutons par 10), 19 `target_mobs` (2026-12-26), 17 `target_players`, 18 `target_ships`, dans l'ordre de l'écran ; état `gui.spacecraft.weapon.status.*` (`off`, `ready`, `firing`,
  `no_ammo`, `disabled`, `no_power`, `searching`, `tracking`, `blocked`).
- Actions `shoot_toggle`, `shoot_on`, `shoot_off`, `shoot_once` (plus les communes) ; propriétés `ammo`, `firing`, `has_target`,
  et `status` (rang de `WeaponStatus` : 0 `off`, 1 `ready`, 2 `firing`, 3 `no_ammo`, 4 `disabled`, 5 `no_power`, 6 `searching`,
  7 `tracking`, 8 `blocked` ; ajoutée à la fusion des lots 4 et 6, libellé commun `property.spacecraft.status`). Armes désactivées
  sur le serveur : état `disabled` dès le repos, `shoot_on`, `shoot_once` et `shoot_toggle` (vers le tir) refusés par la cible
  (`logic.ActionGate` : résultat `REFUSED` de `ActionService`, `act` faux dans un programme), `shoot_off` permis.
  Armes fixes équipables (`equip` de la barre d'outils : clic gauche tenu = tir).
- Entité `spacecraft:missile` (0,3 × 0,3, jamais sauvegardée) ; types de dégâts `spacecraft:bullet` (tags `is_projectile`,
  `bypasses_cooldown`, `no_knockback`) et `spacecraft:missile` (`is_explosion`) ; tag d'entités `spacecraft:turret_ignores`
  (`armor_stand`, `enderman`).
- HUD du pilote : `PilotStatusPayload` gagne `weapons` et `weaponRounds` ; textes `hud.spacecraft.ship.weapons*`.
- Réseau : `spacecraft:weapon_fire` (`WeaponFirePayload`), `spacecraft:turret_state` (`TurretStatePayload`).
- Commandes : `/spacecraft weapons`, `mode auto|on|off`, `rule <nom> true|false`, `reset`.
- Textes : blocs (dont `block.spacecraft.missile_turret`, « Tourelle lance-missiles », et `missile_turret_head_part`), objets, entité,
  `gui.spacecraft.palette.category.weapons`, `gui.spacecraft.weapon.*`, `gui.spacecraft.turret.*`,
  `action.spacecraft.shoot_*`, `property.spacecraft.{ammo,firing,has_target}`, `message.spacecraft.weapons.disabled`,
  `death.attack.spacecraft.{bullet,missile}[.player]`, `command.spacecraft.weapons.*`.
- Explosions vanilla (W7 et C5) : `ConstructionSettings.explosionPointsPerRadius` 125 ; points `max(0, 1 − d/portée) × 125·r`
  retirés aux blocs constructibles du monde et des vaisseaux, portée `min(explosionReach·r ; explosionReachOffset +
  explosionReachSlope·r)` = `min(1,5·r ; 6 + 0,5·r)` depuis l'explosion des réacteurs (2026-11-11 ; inchangée jusqu'à r = 6,
  9,5 au lieu de 10,5 pour le wither, jusqu'à 11,75 au lieu de 17,25 pour un wagonnet de TNT lancé, r ≤ 11,5 ; 14 pour un
  réacteur de rayon 16).
- Plans (lot 5) : les armes se capturent comme tout bloc constructible (orientation, palier complet ; ni munitions ni réglages) et
  se posent depuis une projection. Sur une tête d'articulation (lot 1), une arme est un bloc de la sous-grille : elle tire dans le
  repère de la tête.

## Survie spatiale (P5) — fait
Blocs orientables (`facing`, textures `<nom>_front`, `_side`, `_top`), membres de grille, immobiles face aux pistons,
reliés aux convoyeurs par toutes leurs faces (gaz et glace du réseau) :
- `medical_room` — salle médicale : soin et recharge de la combinaison (menu ouvert à 3 blocs), point de réapparition
  devant sa face avant, si une batterie chargée en marche ou un producteur l'alimente (sur sa grille, ou de l'autre côté d'une articulation
  ou d'un connecteur verrouillé) ; posée face au joueur, à l'horizontale. BE `spacecraft:medical_room`, menu `spacecraft:medical_room`.
- `oxygen_hydrogen_generator` — générateur O2/H2 : électrolyse de la glace (un emplacement). BE et menu
  `spacecraft:oxygen_hydrogen_generator`.
- `oxygen_tank` (20 000 L), `hydrogen_tank` (50 000 L) — réservoirs, remplacés à la pose par `oxygen_tank_1x2x1` (40 000 L) et
  `hydrogen_tank_1x2x1` (100 000 L), section « Blocs agrandis » ; BE commune `spacecraft:gas_tank` (gaz et capacité
  déduits du bloc). Le réservoir d'hydrogène rempli à au moins 5 % explose quand il est détruit (`COLLISION_DAMAGE.md` §2.7) :
  rayon `1,5 + 4,5 × remplissage` (6 plein depuis le 2026-11-11), terrain creusé ; le meuler ne le fait pas exploser.
- `hydrogen_engine` — moteur à hydrogène (source à carburant, 500 kW). BE `spacecraft:hydrogen_engine`.
- Salle médicale, générateur et moteur sont eux aussi remplacés à la pose par leur successeur (section « Blocs agrandis »), relié aux
  convoyeurs par ses seuls ports.
- `hydrogen_thruster` — propulseur à hydrogène (voir Vaisseaux) ; BE commune `spacecraft:thruster`.
- `cockpit` devient lui aussi relié aux convoyeurs (oxygène et recharge du joueur assis).

Valeurs de jeu : `BlockDefinitions` (section « Survie spatiale »). Ces blocs se **construisent** (P4) : leurs listes
(les « composants SE proposés » de P5, même multiensemble que les anciennes recettes d'établi, supprimées) sont dans le
tableau de la section Construction et dans `ConstructionDefinitions#declare` ; palette : survie (salle médicale,
générateur, réservoirs), énergie (moteur), vaisseau (propulseur). Propriété `build_stage`, aucune table de butin, modèles
et textures de palier. Sous leur seuil critique : réservoir et tampons du générateur hors de la réserve de gaz, générateur
et moteur à l'arrêt, salle médicale sans soin ni réapparition, propulseur sans poussée ni combustion, menus et clics
refusés (message de P4).

Items : `oxygen_bottle`, `hydrogen_bottle` (pile de 1, jauge de contenu, composant `spacecraft:gas_litres`), textures
`item/oxygen_bottle`, `item/hydrogen_bottle` ; recettes d'assembleur (non basiques).

Données :
- type de dégâts `spacecraft:asphyxiation` (`data/spacecraft/damage_type`, datagen) : comme la noyade (effets `drowning`,
  sans mise à l'échelle), tags `minecraft:bypasses_armor`, `no_impact`, `no_knockback`, `bypasses_wolf_armor` ;
  messages `death.attack.spacecraft.asphyxiation` (et `.player`) ;
- tag d'objets `spacecraft:ice_sources` = glace, glace compactée, glace bleue (unités 1, 9, 81) ;
- attachements de joueur `spacecraft:suit` (combinaison, persistant, synchronisé au joueur, non copié à la mort) et
  `spacecraft:respawn_link` (lien de réapparition, persistant, copié à la mort) ;
- données globales `spacecraft:ships` (registre des vaisseaux : dernière pose connue).

Touches : `key.spacecraft.helmet` (J), `key.spacecraft.jetpack` (X) ; `key.spacecraft.dampeners` (Z) et
`key.spacecraft.ship_down` (C) servent aussi à la combinaison.

HUD : ligne de pièce (P7, `hud.spacecraft.room.*`) sous « Environnement » ; alerte `hud.spacecraft.alert.room_depressurized`
(pièce qui fuit ou sous 50 % dans un air irrespirable).

## Espace II (P6b) — fait
Blocs orientables (`facing`, textures `<nom>_front`, `_side`, `_top` et leurs dérivées de palier), membres de grille,
immobiles face aux pistons, sans table de butin, construits au squelette et à la soudeuse (palette : énergie pour les
réacteurs, **utilitaires** — nouvelle catégorie `Category.UTILITY`, clé `gui.spacecraft.palette.category.utility` — pour les
trois autres). Valeurs : `BlockDefinitions` (section « Espace II »).
- `small_reactor` (1 MW, 3 emplacements, 2,5 t), `large_reactor` (5 MW, 9 emplacements, 9 t) — réacteurs à uranium
  (`uranium_ingot`, 1/12 MWh par lingot) ; ils tirent l'uranium des convoyeurs, le réseau n'en reprend rien. Tous deux sont des
  **blocs à empreinte refaits dans Blockbench** (refonte M4 et M5), voir « Blocs à empreinte » :
  - petit réacteur 2×2×2, ports au dos de (0,0,1) et au flanc est de (1,0,0) ;
  - gros réacteur 3×3×3, ports au dos de (1,0,2) et au flanc est de (2,0,1).
  Propriété `active` (état visible : fentes et anneau de lueur allumés) = **en service et alimenté** (fonctionnel, activé, uranium
  ou lingot entamé), indépendante de la demande, recopiée sur les cases visuelles. BE commune `spacecraft:reactor` ; menus
  `spacecraft:small_reactor` et `spacecraft:large_reactor` (nombre d'emplacements). NBT : `fuel` (MWh du lingot entamé), `enabled`.
  **Explosion** (2026-11-11, `REACTOR_EXPLOSION_DESIGN.md`, `COLLISION_DAMAGE.md` §2.7) : un réacteur en marche chargé d'uranium,
  même hors service, explose quand il est détruit (choc, arme, flamme, chaîne, TNT, meulage hors créatif), une fois, au centre de
  son empreinte ; rayon en racine cubique de la charge, 8 à 12 (petit, `ReactorDefinition.blastMinRadius` / `blastMaxRadius`) et
  13 à 16 (grand) ; l'uranium est consommé ; alliés et porteur abîmés, terrain creusé. Éteint, il se démonte sans danger. Règles de
  jeu `spacecraft:reactor_explosions` et `spacecraft:volatile_terrain_damage` (vraies par défaut ; textes `gamerule.spacecraft.*`),
  avertissement de la meuleuse `message.spacecraft.reactor.armed_grind`.
- `gravity_generator` — générateur de gravité artificielle (2 t) ; toujours posé face vers le haut (pose automatique, main et
  outil ; autre orientation imposée à l'outil), le champ tire à l'opposé de la face avant ; sur un vaisseau, il agit sur tout ce que
  contient sa boîte, à bord ou non (`P6B_DESIGN.md` §20). BE `spacecraft:gravity_generator`, menu étendu `spacecraft:gravity_generator` (données d'ouverture :
  vaisseau et position, pour l'aperçu). NBT : `hx`, `hy`, `hz` (1..32, axes de la grille, tournés au désassemblage et à la
  fusion), `strength` (g), `enabled` ; donnée de mise à jour : plus
  `active`.
- `beacon` (balise, 0,8 t), `antenna` (antenne, 1,5 t) — émetteurs GPS ; BE commune `spacecraft:transmitter`, menu étendu
  `spacecraft:transmitter` (données d'ouverture : type, nom, à bord). NBT : `name` (≤ 32), `range` (m, pas de 50), `enabled`.

Données :
- données globales `spacecraft:gps` (registre GPS : un émetteur par entrée, monde ou vaisseau) ; `spacecraft:ships` reçoit
  `name` (nom personnalisé du vaisseau) et `transit_epoch` (garde anti-duplication), facultatifs ;
- NBT du vaisseau : `transit_epoch` (long) ; ticket de chunks `spacecraft:orbit_preload` (chargement, 100 ticks).

Réseau : `spacecraft:ship_gravity_fields` (S→C, champs de bord), `spacecraft:gps_markers` (S→C), `spacecraft:transmitter_config`
(C→S) ; `spacecraft:pilot_status` gagne un octet `orbitState`.

Touche : `key.spacecraft.gps_toggle` (N). Langues : `message.spacecraft.orbit.*`, `hud.spacecraft.ship.orbit(.*)`,
`gui.spacecraft.reactor.*`, `gui.spacecraft.gravity.*`, `gui.spacecraft.transmitter.*`, `hud.spacecraft.gps.marker`,
`gps.spacecraft.default_ship` / `default_station`, `message.spacecraft.gps.*`, `message.spacecraft.ship.named` / `name_cleared`.

## Espace III : Terre, Soleil, tranches, fantômes (P6c) — fait
Plan et bilans : `docs/P6C_DESIGN.md`.
- **Dimensions** (datagen, `src/main/generated/data/spacecraft/`) : 15 tranches empilées au pas de 4 064 blocs, clés
  `spacecraft:space` (tranche 0, clé historique), `spacecraft:space_up1` à `space_up7`, `spacecraft:space_down1` à `space_down7`
  (`dimension/*.json`, champ `slice` du générateur, omis à 0) ; un seul type `spacecraft:space` (`dimension_type/space.json` :
  `min_y` −1 984, `height` 3 968, sans lumière du ciel, temps fixe). Le nombre de tranches est une constante du datagen
  (`SpaceSlices.SLICES_PER_SIDE`) ; le serveur découvre la plage présente au démarrage (`SpaceSliceLevels`).
- **Repères** : Y global = y local + 4 064·n ; passage à ±2 048 (arrivée à ∓2 016) ; blocs de −1 984 à 1 983 (96 blocs sans
  bloc autour de chaque frontière). **Boucle verticale** (2026-10-15) : au-dessus de la plus haute tranche vient la plus basse,
  et inversement (passage identique en coordonnées locales, Y global sauté de n·4 064, 60 960 pour 15 tranches) ; fantômes et
  GPS (chemin le plus court) suivent la boucle ; plus de vide sans fin au-delà des tranches extrêmes pour les vaisseaux et
  les joueurs qui volent (spectateurs et passagers d'un véhicule vanilla ne changent pas de tranche et dérivent toujours dans
  la leur ; une entité restée loin dans l'ancien vide revient d'un seul saut, deux passages au plus).
- **Données globales** : `spacecraft:earth_map` (`data/spacecraft/earth_map.dat` : `anchor_x`, `anchor_z`, `fingerprint`,
  `palette` en ARGB, `map` compressée, format `EarthMapFormat` v1) ; `spacecraft:space_layout` (version de la disposition de
  l'espace, 2 depuis P6c ; migration unique, 64 dernières sorties de la Terre, décalages en attente des membres de groupes
  amarrés).
- **Tickets de chunks** : `spacecraft:orbit_preload` (préchargement de la destination d'un passage, aussi entre tranches),
  `spacecraft:save_hold` (garde de persistance `ShipSaves`, chargement seul, rayon 0, sans délai : chunk où un vaisseau est
  encore sur disque, ou qu'il doit garder chargé, jusqu'à son écriture ; rendu à chaque sauvegarde), `spacecraft:earth_clearance`
  (arrivée d'une entité sortie de la Terre, 100 ticks, chargement seul).
- **Réseau** (S→C) : `spacecraft:earth_layout`, `spacecraft:earth_map` (grand, ≤ 2 Mio) ; fantômes `spacecraft:ghost_ship_contents`
  (grand, contenu ≤ 128 Kio), `spacecraft:ghost_ship_delta`, `spacecraft:ghost_ship_pose`, `spacecraft:ghost_player`,
  `spacecraft:ghost_remove` ; `spacecraft:pilot_status` gagne un octet `transitKind` (0 : aucun passage ; genre du passage :
  orbite ou tranche).
- **Textures** (`tools/gen_textures.py`) : `textures/environment/earth_atmosphere.png` (128²), `earth_clouds.png` (256², répétable), `earth_fallback.png` (atlas 3×2 de 256², faces
  dessus, est, ouest / sud, nord, dessous). Texture dynamique `spacecraft:dynamic/earth_map` (atlas 3×2 de 512², client) ; Soleil
  `spacecraft:dynamic/sun` (512², trois niveaux, dessiné par `LavaSun`) ; `spacecraft:dynamic/plain` (un texel blanc, cube uni affiché en
  attendant).
- **Commandes** (opérateurs) : `/spacecraft space slice <n> [joueurs]` ; `/spacecraft earth info | regenerate [recenter] | goto
  <x> <z> | audit` ; `/spacecraft ghosts`, `/spacecraft ghosts radius <128..512>` (aussi `-Dspacecraft.ghostRadius`).
- **Langues** : `message.spacecraft.earth.*` (rentrée, montée, hors de la carte, audit, sortie de la Terre),
  `message.spacecraft.slice.*` (attente d'un passage de tranche : `loading`, `obstructed`, `too_large`, `outside_border`),
  `message.spacecraft.ghosts.*`, `command.spacecraft.space.slice.*`, `earth.spacecraft.face.*`, `gps.spacecraft.earth` / `sun`,
  `hud.spacecraft.space.*` (panneau Navigation : tranche, Y global, Terre, arrivée), `hud.spacecraft.ship.orbit.*` (ligne
  « Orbite » ou « Tranche » du HUD du pilote).

## Pressurisation (P7)
- `air_vent` — bouche d'aération, orientable (`facing`) : modèle : section « Blocs d'une case en relief ». Propriété `depressurize` (mode, ignorée par le modèle). La face avant est la
  sortie d'air ; les cinq autres sont des accès convoyeur. Membre de grille, immobile face aux pistons, 1 000 kg. Clic droit :
  état ; accroupi + clic : bascule pressuriser / dépressuriser. 20 L/tick, 25 kW pendant le pompage (priorité survie).
  Réserve : l'oxygène du réseau de convoyeurs de la bouche (réservoirs d'O2, tampons des générateurs O2/H2,
  `PressureHooks.CONVEYOR_SUPPLY`) ; aucun nœud d'oxygène relié : statut « aucune réserve ».
- `sliding_door` — porte coulissante de **2 blocs** (P7_DESIGN §9.6) : une pose écrit la moitié basse (case visée) et la
  moitié haute (les deux cases libres, sinon refus ; aperçu de l'outil sur deux blocs, rouge sinon). Une seule entrée de
  construction, sur la moitié basse (soudure, meulage, dégâts sur l'une ou l'autre moitié comptent une fois ; casser ou meuler
  une moitié retire l'autre) ; seule la moitié basse a une block entity (une porte au terminal). Des portes voisines de même axe
  forment un groupe qui s'ouvre ensemble (porte double). Propriétés `half` (`single` par défaut : ancienne porte d'une case des
  mondes existants, qui garde l'ancien comportement ; `lower`, `upper`), `facing` (normale au panneau, horizontale ; une ancienne
  porte peut être une trappe), `open` (cible), `phase` (0 fermée à 3 ouverte), `powered` (redstone, monde : signal sur l'une ou
  l'autre moitié, la porte suit ses fronts, seulement si son réglage « Réagit à la redstone » est activé — désactivé par défaut ;
  écran de configuration générique, action de terminal `redstone_toggle`, propriété `redstone`). Modèles écrits à la main `template_sliding_door_lower_phase0..3` et
  `template_sliding_door_upper_phase0..3` (et, pour l'ancienne porte, `template_sliding_door_phase0..3`) : battants de 8, 5, 2 puis
  0 seizièmes, montants de 1/16 à la phase 3 ; textures `sliding_door_front_lower/_upper`, `sliding_door_side_lower/_upper`
  (32 × 32, `tools/art_portes.py`, dessinées d'un seul tenant sur deux blocs), `sliding_door_top` (et dérivées), et pour l'ancienne porte
  `sliding_door_front/_side`. Objet : icône plate `item/sliding_door`. Étanche fermée seulement (et complète ou endommagée), sur
  ses deux cases. Membre de grille, sans occlusion, 800 kg la porte (400 kg par moitié ; ancienne porte : 800 kg par case).
  Rotation : lacet seulement pour une moitié (vaisseau couché ou plan basculé : refus).
- `hangar_shutter` — **porte de hangar à caisson** (HANGAR_SHUTTER_DESIGN, P7_DESIGN §9.7, 2026-10-30 ; objet « Porte de hangar ») :
  le caisson, cube plein (linteau), déroule en se fermant un rideau de vrais blocs (`hangar_shutter_curtain`) sur une longueur
  réglable (1 à 12, défaut 4 ; NBT `length` de la block entity `spacecraft:hangar_shutter`), un quart de case toutes les
  2 ticks (`PressureSettings.hangarShutterStepTicks`, 32 ticks pour 4 blocs), et le rentre en s'ouvrant. **Posée ouverte** (la pose
  ne touche à aucune case de la course). Propriétés `orientation` (12 valeurs `ShutterOrientation` : `down_x`, `down_z` (défaut),
  `up_x`, `up_z`, `north_x`, `north_y`, `south_x`, `south_y`, `east_y`, `east_z`, `west_y`, `west_z` = sortie du rideau puis axe de
  la normale du panneau), `open` (cible, défaut vrai), `powered` (redstone, monde, réglage « Réagit à la redstone » désactivé par
  défaut, signal lu sur le caisson seulement), `build_stage`. Pose automatique : sortie par la face cliquée, panneau face au
  joueur ; l'outil de construction impose l'une des 24 orientations (touches de rotation), ramenée aux 12. Des caissons voisins de
  même orientation sur l'axe de largeur forment une porte large (`doorGroupMax`) : un clic, une action ou la redstone les ferment
  ensemble, chacun à sa longueur ; régler la longueur d'un membre règle tout le groupe (écran de configuration, accroupi + clic ;
  action `set_length` de 1 à 12). Fermeture refusée si un bloc occupe la course restante d'un membre (message
  `message.spacecraft.hangar_shutter.blocked` avec la distance au caisson) ; inversée si une entité, une case occupée en route, un
  vaisseau engagé (porte du monde) ou, à bord, un bloc du monde ou d'un autre vaisseau gêne la case suivante (« Porte obstruée »).
  Logique : actions `open`, `close`, `toggle`, `set_length`, `redstone_toggle` ; propriétés `open`, `closed` (tous les membres
  arrivés), `length`, `redstone`. Gabarit écrit à la main `template_hangar_shutter` (cube : `front` sur les faces de la normale,
  `side` sur celles de la largeur, `slot` sur la face de sortie, `top` côté support), textures
  `hangar_shutter_front/_side/_top/_slot` (et dérivées ; 32 × 32, `tools/art_portes.py`) ; objet : icône plate `item/hangar_shutter`. 2 000 kg (le rideau n'a pas de
  masse). Membre de grille, pioche.
- `hangar_shutter_curtain` — case du rideau (sans objet, sans table de butin, cachée) : propriétés `orientation`, `index` (1 à 12,
  distance au caisson), `extent` (1 à 4 quarts déroulés depuis le côté du caisson), `build_stage` (recopié du caisson). Case
  **rattachée** (`MultiCellBlock`) : soudure, meulage, dégâts, clic et pipette visés sur elle s'appliquent au caisson ; elle
  disparaît avec lui. Collision : panneau de 4/16 sur l'axe de la normale, plein ailleurs, même forme pour les quatre `extent` ;
  contour et modèle suivent le quart. Étanche seulement entièrement déroulée (`extent` 4) et opérationnelle. Incassable à la main en
  survie ; en créatif, casser une case retire la porte entière. Jamais dans un plan (porte toujours planifiée ouverte). Gabarits
  écrits à la main `template_hangar_shutter_curtain_extent1..4` (barre de joint ambre au bord mobile pour 1 à 3, joint sombre
  entre deux cases pleines pour 4), textures `hangar_shutter_curtain`, `hangar_shutter_curtain_edge`, `hangar_shutter_seal` (et
  dérivées ; lames d'une période de 4 px). Membre de grille (indispensable : sinon l'assemblage le laisserait dans le monde).
- `hangar_door` (étape 11 ; **ancienne porte** depuis le 2026-10-30 : elle fonctionne toujours mais ne se pose plus — objet refusé
  dans le monde et à bord —, cachée et hors de l'onglet créatif, nommée « Porte de hangar (ancienne) ») — porte de hangar, même logique et même block entity (`spacecraft:sliding_door`, donc mêmes actions
  `open`/`close`/`toggle` et propriété `open` en logique P9) ; une grille de blocs voisins de même axe forme une porte
  (`doorGroupMax` = 64). Propriétés `facing`, `open`, `phase`, `powered` (redstone, monde, réglage « Réagit à la redstone »
  désactivé par défaut, comme la porte coulissante), `housing` (rangée du bout du rideau : caisson). Rideau qui
  remonte : 16, 11, 6 puis 0 seizièmes, une phase toutes les 8 ticks (1,2 s) ; ouverte, aucune collision sauf le caisson
  (6/16 en haut de la rangée du haut). Modèles écrits à la main `template_hangar_door_phase0..3` et
  `template_hangar_door_housing_phase0..3` (emplacements `front`, `side`, `top`, `housing`), textures
  `hangar_door_front/_side/_top/_housing` (et dérivées). Membre de grille, sans occlusion, 1 500 kg. Ne se referme ni sur un
  joueur ni, dans le monde, sur un bloc de vaisseau engagé dans l'ouverture.
- Souffle (étape 9) : une pièce étanche qui perd au moins 200 L par une brèche pousse pendant 12 ticks les objets, orbes et
  créatures (joueurs compris, à bord : joueurs attachés et entités embarquées) vers la brèche, en suivant le chemin de l'air ;
  0,08 bloc/tick² × pression perdue au plus, jamais au-delà de 1 bloc/tick vers la brèche ; nuages à la brèche, son de rafale
  (`WIND_CHARGE_BURST`). Réglages `PressureSettings.blowout*`.
- Transfert (étape 11) : une pièce du monde fermée par les blocs assemblés passe à bord avec son O2, et revient dans le monde au
  désassemblage (`pressure/RoomTransfer`), sans souffle.
- Tags de bloc : `spacecraft:airtight` (= `#c:glass_panes` : la case vitrée devient une paroi) ; `spacecraft:not_airtight`
  (`#minecraft:leaves`, `#minecraft:wool_carpets`, `moss_carpet`, `pale_moss_carpet`, `ladder`, `scaffolding`). Surchargeables
  par datapack.
- Étanchéité (sinon) : palier non opérationnel (squelette, partiel) = trou ; fluide sans collision = paroi ; faces pleines de la
  forme de collision étanches ; deux demi-faces voisines dont les parties pleines couvrent ensemble la face ferment le passage
  (`AirtightFace`, polygones exacts), formes d'armure et de vitre comprises.
- Commandes (opérateurs) : `/spacecraft pressure info [<pos>]` (et la brèche d'une pièce qui fuit), `pressure set <pourcent> [<pos>]` (alias
  `/spacecraft room fill <pourcent> [<pos>]`), `pressure debug on|off`, `pressure recompute`, `pressure stats`.
- Langues : `block.spacecraft.air_vent`, `block.spacecraft.sliding_door`, `block.spacecraft.hangar_door`, `block.spacecraft.hangar_shutter`,
  `block.spacecraft.hangar_shutter_curtain`, `message.spacecraft.hangar_shutter.blocked` / `.length_blocked`,
  `gui.spacecraft.config.hangar_shutter.length`, `action.spacecraft.set_length`, `property.spacecraft.closed`, `property.spacecraft.length`,
  `message.spacecraft.vent.*` (états), `message.spacecraft.door.obstructed`,
  `hud.spacecraft.room.*`, `pressure.spacecraft.status.*` / `reason.*`, `command.spacecraft.pressure.*`.

## Espace (P6a, champ réécrit en P6c) — données
- Biome `spacecraft:space` (« Champ d'astéroïdes ») et générateur `spacecraft:asteroids` (`biome_source`, `slice`) dans les
  15 tranches (section précédente). Le fichier écrit à la main `dimension/space.json` de P6a et la couche orbitale de P6b
  (y −256 à −96) n'existent plus ; les chunks générés avant P6c gardent leurs blocs (réinitialisation : `P6C_DESIGN.md`).
- **Répartition v2** (`AsteroidField`, 2026-10-15, P6C_DESIGN « Répartition des astéroïdes v2 » ; remplace les cellules de
  15 km à p = 0,54) : processus de groupes modulé, continu sur la pile. Cellules cubiques de 1 024 blocs en (x, Y global, z) ;
  nombre de groupes par cellule selon une loi de Poisson de moyenne μ·f (μ = 0,174 depuis la densité uniforme du 2026-10-15,
  0,045 avant ; plafond 6), centres uniformes dans la
  cellule ; f = bruit de gradient à deux octaves (10 km et 4 km), lissé dans [0,15 ; 2,5]. Groupes : seul 35 % (rayon 12 à 70,
  une fois sur deux 1 à 3 débris de rayon 3 à 7), petit amas 45 % (2 à 5, 3-4 le plus souvent, à 40-300 blocs), champ 15 %
  (6 à 12 dans une boule de 360 blocs parfois aplatie), géant 5 % (rayon 100 à 150, satellites deux fois sur trois) ; portée
  d'un groupe ≤ 460 blocs ; pas de chevauchement dans un groupe. Mesures : plus proche voisin entre groupes d'une même tranche
  ≈ 1,4 km en moyenne (quartiles ≈ 1,0 et 1,8 km). Filtrage par astéroïde, en coordonnées globales : aucun bloc à moins de
  304 blocs d'une frontière de tranche, ni à moins de 256 blocs (plus sa portée ; 2 048 avant le masque de profondeur de la
  Terre) de la Terre ou de 512 du départ. Densité uniforme (2026-10-15) : f ∈ [0,5 ; 1,6] (au lieu de [0,15 ; 2,5]), plus de
  halo autour de la Terre, ≈ 0,17 groupe par km³ partout.
  Astéroïdes fixes de départ en tranche 0 : (0,5 ; 1 100,5 ; 0,5) et compagnon (38,5 ; 1 122,5 ; −25,5). Client : pipeline
  `spacecraft:pipeline/earth_depth_mask` (masque de profondeur de la Terre, shader vanilla `core/position`). Cartes et
  statistiques : `AsteroidMapsTest` → `build/asteroid_maps/`.
- Astéroïdes : pierre, andésite, calcite, deepslate, tuf, basalte, basalte lisse, roche noire ; glace compactée et
  glace bleue (ressource des générateurs O2/H2) ; minerais du mod et fer/or vanilla, variante deepslate dans les roches profondes.
- Traductions : `dimension.spacecraft.space`, `biome.spacecraft.space`, `command.spacecraft.space.*`, `message.spacecraft.space.no_sleep`.

## Langues
`assets/spacecraft/lang/fr_fr.json` (principal) et `en_us.json`. Noms français façon SE :
« Plaque d'acier », « Composant de construction », « Propulseur ionique », etc.

## Textures
Générées par `python tools/gen_textures.py` (Python 3 + Pillow, déterministe) — remplace le générateur Java prévu dans ARCHITECTURE.md. Planche de contrôle : `docs/textures_preview.png`.
Paliers de construction (P4) : `construction_frame` et les dérivées `<nom>_partial` / `<nom>_damaged` de chaque texture de
bloc, produites par la même exécution (section « Paliers de construction » du script). Exclues : variantes d'état
(`STATE_VARIANTS`) et textures de blocs internes de rendu (`NO_STAGE_PREFIXES` : `gatling_turret_head_`, `missile_turret_head_`,
`missile_body`).
Roues (lot R1) : 14 PNG de `python tools/wheel_textures.py` (flancs de 32 et 48 px : `gen_textures.py` ne sait faire que du 16×16), versionnés ; `gen_textures.py` ne les touche pas. Planche de contrôle : `docs/wheel_textures_preview.png`.
Anciens atlas des sièges (2026-10-30) : 21 PNG de `python tools/pilot_seat_textures.py`, versionnés, sans usage depuis le 2026-12-24.
Overlays de minerai : `block/<metal>_ore_overlay` (superposés à la pierre/deepslate vanilla).
