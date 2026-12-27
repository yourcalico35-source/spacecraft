package com.spacecraft.blueprint;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Decoder;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.OrientedBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.armor.ArmorShapeBlock;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.content.block.logistics.ConveyorTubeBlock;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.power.SolarPanelBlock;
import com.spacecraft.forcefield.ForceFieldFrameBlock;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.paint.LegacyPainter;
import com.spacecraft.paint.PaintSection;
import com.spacecraft.paint.PaintSections;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import io.netty.buffer.Unpooled;
import io.netty.handler.codec.DecoderException;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.PipeBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.jspecify.annotations.Nullable;

/**
 * Plan de vaisseau (P9_DESIGN §9.1) : <b>états de blocs seulement</b> — ni NBT de block entity, ni entrée de construction,
 * ni contenu — normalisés ({@link #normalize} : palier complet, propriétés dynamiques ramenées au défaut), en coordonnées de
 * plan (coin minimal de la boîte des blocs en (0, 0, 0)), et métadonnées (identifiant, nom, auteur, date).
 *
 * <p>Ancre ({@link #anchor}) : case du plan posée sur l'origine de la projection. Si le plan contient un projecteur, c'est
 * le premier d'entre eux (ordre y, z, x) et son orientation ({@link #anchorFacing}) : un vaisseau capturé puis projeté par
 * son propre projecteur, sans décalage ni rotation, coïncide exactement avec lui-même (réparation). Sinon l'ancre est sous
 * le milieu de la boîte, une case en dessous de sa couche la plus basse : le plan apparaît posé sur le projecteur.
 *
 * <p>Peinture ({@link #getPaint}) : gardée avec chaque bloc, dans une clé facultative {@code paint} (docs/PAINT_DESIGN.md) ; un plan sans
 * peinture s'écrit comme avant. Elle ne change ni le format, ni la comparaison du plan avec la réalité.
 *
 * <p>Parties mobiles ({@link #parts}, P9_DESIGN §9.12) : ce que portent les rotors, charnières et pistons, dans une clé facultative
 * {@code parts}. Un plan sans partie s'écrit comme avant ; une version du mod qui ne connaît pas la clé lit la grille principale seule. Boîte,
 * blocs, sections et peintures du plan sont ceux de la <b>grille principale</b> ; tout ce qui borne ou annonce la taille d'un plan passe par
 * {@link #totalBlockCount} et {@link #totalSectionCount}.
 *
 * <p>Immuable : jamais modifié après sa création (la bibliothèque n'écrit qu'une fois, D12). Le stockage interne n'est pas
 * exposé ; la lecture ({@link #getBlockState}, {@link #forEachBlock}) est sûre depuis n'importe quel fil une fois l'objet
 * publié.
 *
 * <p>Format ({@link #version}, clé {@code version}, absente avant le roulis) : {@value #LEGACY_VERSION} pour un plan capturé avant le
 * roulis des blocs à face (FACING_ROLL_DESIGN), {@value #ROLL_VERSION} pour un plan capturé avant l'orientation des panneaux
 * solaires (annexe « Panneaux solaires »), {@value #SOLAR_VERSION} depuis. Un plan garde son format pour toujours (copies, réseau,
 * réécriture) et tourne ses blocs comme alors ({@link #rotateState}) : ses projections tournées correspondent toujours aux blocs
 * déjà construits. Un format inconnu (plus récent que ce jar) est refusé à la lecture ({@link #isKnownVersion}).
 */
public final class BlueprintData {
	/** Format d'un plan d'avant le roulis (clé {@code version} absente) : face tournée, roulis gardé (0) ; panneaux figés. */
	public static final int LEGACY_VERSION = 1;
	/** Format d'un plan d'avant l'orientation des panneaux solaires : blocs à face et roulis tournés en entier ; panneaux figés. */
	public static final int ROLL_VERSION = 2;
	/** Format d'un plan dont les panneaux solaires tournent avec lui (24 orientations, comme les autres blocs orientés). */
	public static final int SOLAR_VERSION = 3;
	/** Format des plans capturés aujourd'hui. */
	public static final int VERSION = SOLAR_VERSION;
	/** Longueur maximale du nom (points de code), comme le nom d'un bloc. */
	public static final int NAME_MAX = 32;
	/**
	 * Plafond absolu de lecture (disque, réseau, NBT d'un projecteur), au-delà de l'enveloppe des plans
	 * ({@link BlueprintSettings#MAX_BLOCKS_CEILING}) et du réglage {@link BlueprintSettings#MAX_BLOCKS}.
	 */
	public static final int HARD_MAX_BLOCKS = 65_536;
	/**
	 * Plafond absolu de sections de 16³ à la lecture (disque, NBT d'un projecteur), au-delà de l'enveloppe
	 * ({@link BlueprintSettings#MAX_SECTIONS_CEILING}) et du réglage {@link BlueprintSettings#MAX_SECTIONS}.
	 */
	public static final int HARD_MAX_SECTIONS = 4_096;
	private static final BlueprintSettings.Limits HARD_LIMITS = new BlueprintSettings.Limits(HARD_MAX_BLOCKS, HARD_MAX_SECTIONS);
	/**
	 * Portée absolue d'un plan par axe à la relecture (cases), indépendante des réglages : un vaisseau capturé est d'un seul tenant
	 * (scission, P8 §6.2), donc au plus aussi long que son nombre de blocs, lui-même au plus {@link #HARD_MAX_BLOCKS}.
	 */
	public static final int HARD_MAX_SPAN = HARD_MAX_BLOCKS;
	/** Début du message d'une géométrie refusée ({@code BlueprintFiles} en tire la raison {@code BAD_GEOMETRY}). */
	public static final String IMPOSSIBLE_GEOMETRY = "géométrie impossible";
	/** Longueur maximale du nom de l'auteur, en points de code. */
	private static final int AUTHOR_NAME_MAX = 64;

	/**
	 * Propriétés « dynamiques », ramenées au défaut dans un plan et ignorées par la comparaison plan ↔ réalité : ouverture
	 * et phase des portes, charge, marche, allumage, état actif, appui, lien de connecteur, alignement de fusion, courant.
	 */
	static final Set<String> DYNAMIC = Set.of("open", "phase", "charge", "running", "lit", "active", "pressed", "link", "merge", "powered",
		"waterlogged", "triggered");
	/**
	 * Propriétés gardées dans le plan mais ignorées par la comparaison : réglage que le joueur change en jeu (mode de la bouche
	 * d'aération) ; les connexions par face (tubes, barreaux), qui dépendent des voisins déjà posés, le sont aussi.
	 */
	private static final Set<String> IGNORED_IN_MATCH = Set.of("depressurize");
	/** Plans déjà signalés à la relecture ({@link #firstWarning}), du plus ancien au plus récent ; au plus {@value #WARNED_MAX}. */
	private static final int WARNED_MAX = 1024;
	private static final Set<UUID> WARNED = new LinkedHashSet<>();

	private final UUID id;
	private final String name;
	private final @Nullable UUID author;
	private final String authorName;
	private final long created;
	private final BlockPos anchor;
	private final @Nullable Direction anchorFacing;
	private final PlanGrid main;
	private final List<BlueprintPart> parts;
	private final int version;
	/** Octets réseau du plan ({@link #write}), calculés une fois (audit 5.M1) ; le plan ne change jamais après sa création. */
	private volatile byte @Nullable [] networkBytes;
	/** Voir {@link #restBounds}. */
	private volatile @Nullable BoundingBox restBounds;

	private BlueprintData(UUID id, String name, @Nullable UUID author, String authorName, long created, BlockPos anchor,
		@Nullable Direction anchorFacing, PlanGrid main, List<BlueprintPart> parts, int version) {
		if (!isKnownVersion(version)) {
			throw new IllegalArgumentException("format de plan inconnu : " + version);
		}
		this.version = version;
		this.id = id;
		this.name = sanitizeName(name);
		this.author = author;
		this.authorName = cleanText(authorName, AUTHOR_NAME_MAX);
		this.created = created;
		this.anchor = anchor.immutable();
		this.anchorFacing = anchorFacing;
		this.main = main;
		this.parts = parts;
	}

	/**
	 * Plan des blocs de {@code source} (coordonnées quelconques, vaisseau capturé) : chaque état non vide normalisé, recopié
	 * avec le coin minimal de la boîte en (0, 0, 0) ; l'ancre est le premier bloc qui passe {@code isAnchor} (projecteur), à
	 * défaut sous le milieu de la boîte. Les cases rattachées ({@link MultiCellBlock#isAttached} : rideau d'une porte de hangar
	 * fermée) ne sont pas gardées : une porte de hangar est toujours planifiée ouverte, sans rideau (HANGAR_SHUTTER_DESIGN). La
	 * boîte est celle des blocs gardés. {@code source} n'est pas modifié.
	 *
	 * @throws IllegalArgumentException si {@code source} est vide (ou n'a que des cases rattachées) ou dépasse {@link #HARD_MAX_BLOCKS}
	 */
	public static BlueprintData capture(UUID id, String name, @Nullable UUID author, String authorName, long created, ShipBlockStorage source,
		Predicate<BlockState> isAnchor) {
		if (source.bounds() == null || source.isEmpty()) {
			throw new IllegalArgumentException("plan vide");
		}
		if (source.builtCount() > HARD_MAX_BLOCKS) {
			throw new IllegalArgumentException("plan trop grand : " + source.builtCount());
		}
		Captured captured = captureGrid(source, AxisRotation.IDENTITY);
		if (captured == null) {
			throw new IllegalStateException("grille principale non tournable sans rotation");
		}
		BoundingBox box = captured.blocks().bounds();
		BlockPos[] anchor = new BlockPos[1];
		Direction[] facing = new Direction[1];
		captured.blocks().forEachBlock((x, y, z, state) -> {
			if (isAnchor.test(state)) {
				BlockPos local = new BlockPos(x, y, z);
				if (anchor[0] == null || before(local, anchor[0])) {
					anchor[0] = local;
					facing[0] = state.hasProperty(BlockStateProperties.FACING) ? state.getValue(BlockStateProperties.FACING) : null;
				}
			}
		});
		BlockPos chosen = anchor[0] != null ? anchor[0] : new BlockPos(box.getXSpan() / 2, -1, box.getZSpan() / 2);
		return new BlueprintData(id, name, author, authorName, created, chosen, anchor[0] != null ? facing[0] : null, new PlanGrid(captured.blocks()),
			List.of(), VERSION);
	}

	/**
	 * Grille de vaisseau recopiée pour un plan, tournée de {@code rotation}, coin minimal de sa boîte en (0, 0, 0).
	 *
	 * @param blocks à l'appelant, qui peut encore les changer avant d'en faire un {@link PlanGrid}
	 * @param corner coin retiré après la rotation ({@link #cell})
	 */
	record Captured(ShipBlockStorage blocks, AxisRotation rotation, BlockPos corner) {
		/** Case de la grille du plan où est passée la case {@code shipCell} du vaisseau. */
		BlockPos cell(BlockPos shipCell) {
			return rotation.apply(shipCell.getX(), shipCell.getY(), shipCell.getZ()).subtract(corner);
		}
	}

	/**
	 * Blocs gardés d'une grille de vaisseau (ni case rattachée ni débris), états normalisés puis tournés, et peintures : rien d'autre du
	 * vaisseau n'entre dans un plan, grille principale comme partie mobile. Null si un bloc ne peut pas prendre la rotation ({@link #rotate}).
	 *
	 * @throws IllegalArgumentException si aucun bloc n'est gardé
	 */
	static @Nullable Captured captureGrid(ShipBlockStorage source, AxisRotation rotation) {
		BoundingBox box = keptBounds(source);
		if (box == null) {
			throw new IllegalArgumentException("plan vide");
		}
		BlockPos corner = BlockPos.min(rotation.apply(box.minX(), box.minY(), box.minZ()), rotation.apply(box.maxX(), box.maxY(), box.maxZ()));
		Captured captured = new Captured(new ShipBlockStorage(), rotation, corner);
		boolean[] stuck = new boolean[1];
		source.forEachBlock((x, y, z, state) -> {
			if (stuck[0] || MultiCellBlock.isAttached(state) || isDebris(source, x, y, z, state)) {
				return;
			}
			BlockState turned = rotate(normalize(state), rotation);
			if (turned == null) {
				stuck[0] = true;
				return;
			}
			BlockPos cell = captured.cell(new BlockPos(x, y, z));
			// Normalisé de nouveau : une rotation peut rendre une orientation équivalente à la canonique.
			captured.blocks().setBlockState(cell, rotation == AxisRotation.IDENTITY ? turned : normalize(turned));
			captured.blocks().setPaint(cell, source.getPaint(x, y, z));
		});
		if (stuck[0]) {
			return null;
		}
		// Bras des tubes du vaisseau terminé (tous les paliers sont complets dans un plan) : hologramme bien formé.
		ConveyorTubeBlock.reconnectAll(captured.blocks());
		return captured;
	}

	/**
	 * Case orpheline d'un bloc à empreinte (débris, MULTICELL_DESIGN, décision 3) : jamais gardée dans un plan (sinon la projection ne
	 * serait jamais achevée : un débris ne se pose pas).
	 */
	private static boolean isDebris(ShipBlockStorage source, int x, int y, int z, BlockState state) {
		return state.getBlock() instanceof MultiCellBlock && MultiCellBlock.isDebris(new BlockPos(x, y, z), state, source::getBlockState);
	}

	/** Boîte des blocs gardés dans un plan (sans les cases rattachées ni les débris), ou null s'il n'y en a aucun. */
	static @Nullable BoundingBox keptBounds(ShipBlockStorage source) {
		int[] box = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE, Integer.MIN_VALUE};
		source.forEachBlock((x, y, z, state) -> {
			if (!MultiCellBlock.isAttached(state) && !isDebris(source, x, y, z, state)) {
				box[0] = Math.min(box[0], x);
				box[1] = Math.min(box[1], y);
				box[2] = Math.min(box[2], z);
				box[3] = Math.max(box[3], x);
				box[4] = Math.max(box[4], y);
				box[5] = Math.max(box[5], z);
			}
		});
		return box[0] > box[3] ? null : new BoundingBox(box[0], box[1], box[2], box[3], box[4], box[5]);
	}

	/** Ordre déterministe des candidats d'ancre : y, puis z, puis x. */
	private static boolean before(BlockPos a, BlockPos b) {
		if (a.getY() != b.getY()) {
			return a.getY() < b.getY();
		}
		if (a.getZ() != b.getZ()) {
			return a.getZ() < b.getZ();
		}
		return a.getX() < b.getX();
	}

	// --- Lecture --------------------------------------------------------------------------------------

	public UUID id() {
		return id;
	}

	public String name() {
		return name;
	}

	public @Nullable UUID author() {
		return author;
	}

	public String authorName() {
		return authorName;
	}

	/** Date de capture (millisecondes depuis l'époque Unix). */
	public long created() {
		return created;
	}

	public BlockPos anchor() {
		return anchor;
	}

	/**
	 * Format du plan : {@link #LEGACY_VERSION} (d'avant le roulis), {@link #ROLL_VERSION} (d'avant les panneaux orientés) ou
	 * {@link #VERSION}.
	 */
	public int version() {
		return version;
	}

	/**
	 * Format lisible par ce jar : de {@link #LEGACY_VERSION} à {@link #VERSION}. Un format plus récent (plan écrit par une version
	 * plus récente du mod) est refusé à la lecture, sur le disque comme sur le réseau, au lieu d'être lu comme le format actuel.
	 */
	public static boolean isKnownVersion(int version) {
		return version >= LEGACY_VERSION && version <= VERSION;
	}

	private static String unknownVersion(int version) {
		return "format de plan " + version + " inconnu (ce jar lit les formats " + LEGACY_VERSION + " à " + VERSION
			+ " ; plan d'une version plus récente du mod ?)";
	}

	/** Orientation du projecteur d'ancre, ou null (plan sans projecteur : aucun alignement d'orientation). */
	public @Nullable Direction anchorFacing() {
		return anchorFacing;
	}

	/** Blocs de la grille principale, sans les parties mobiles ({@link #totalBlockCount}). */
	public int blockCount() {
		return main.blockCount();
	}

	/** Sections de 16³ non vides de la grille principale, sans les parties mobiles ({@link #totalSectionCount}). */
	public int sectionCount() {
		return main.sectionCount();
	}

	/** Blocs de tout le plan, parties mobiles comprises (borne {@link BlueprintSettings#MAX_BLOCKS}). */
	public int totalBlockCount() {
		int total = main.blockCount();
		for (BlueprintPart part : parts) {
			total += part.grid().blockCount();
		}
		return total;
	}

	/** Sections de 16³ non vides de tout le plan, parties mobiles comprises (borne {@link BlueprintSettings#MAX_SECTIONS}). */
	public int totalSectionCount() {
		int total = main.sectionCount();
		for (BlueprintPart part : parts) {
			total += part.grid().sectionCount();
		}
		return total;
	}

	/** Parties mobiles, parents d'abord (liste vide : aucune) ; immuable. */
	public List<BlueprintPart> parts() {
		return parts;
	}

	/** Grille {@code index} du plan : 0 pour la principale, k pour la k-ième partie mobile. */
	public PlanGrid grid(int index) {
		return BlueprintParts.grid(main, parts, index);
	}

	/**
	 * Place au repos de la grille {@code index} : sa case p est en {@code p + restOffset(index)} dans le repère du plan. Somme, de la partie à la
	 * grille principale, de {@code base + face avant de la base − tête} ; nulle pour la grille principale.
	 */
	public BlockPos restOffset(int index) {
		return BlueprintParts.restOffset(main, parts, index);
	}

	/**
	 * Deux grilles du plan ont-elles une case commune au repos ? Un bras bâti piston sorti ou rotor tourné peut entrer dans sa base une fois
	 * replié : le plan reste valable, l'appelant décide quoi en faire.
	 */
	public boolean overlapsAtRest() {
		return BlueprintParts.overlapAtRest(main, parts);
	}

	/** Boîte de tout le plan au repos, parties mobiles comprises (coordonnées de plan) ; {@link #bounds} sans partie. Calculée une fois. */
	public BoundingBox restBounds() {
		BoundingBox box = restBounds;
		if (box == null) {
			box = main.bounds();
			for (int index = 1; index <= parts.size(); index++) {
				BlockPos offset = restOffset(index);
				BoundingBox part = grid(index).bounds().moved(offset.getX(), offset.getY(), offset.getZ());
				box = new BoundingBox(Math.min(box.minX(), part.minX()), Math.min(box.minY(), part.minY()), Math.min(box.minZ(), part.minZ()),
					Math.max(box.maxX(), part.maxX()), Math.max(box.maxY(), part.maxY()), Math.max(box.maxZ(), part.maxZ()));
			}
			restBounds = box;
		}
		return box;
	}

	/** Placement au repos de la grille {@code index} quand {@code placement} place la grille principale. */
	public BlueprintTransform atRest(int index, BlueprintTransform placement) {
		return new BlueprintTransform(placement.origin(), placement.rotation(), placement.anchor().subtract(restOffset(index)));
	}

	/**
	 * Le même plan avec les parties mobiles {@code wanted}, parents d'abord ; la grille principale est partagée.
	 *
	 * @throws IllegalArgumentException partie incohérente ({@link BlueprintParts#admit}), ou plan au-delà des plafonds absolus
	 */
	public BlueprintData withParts(List<BlueprintPart> wanted) {
		List<BlueprintPart> admitted = new ArrayList<>(wanted.size());
		for (BlueprintPart part : wanted) {
			BlueprintPart kept = BlueprintParts.admit(main, admitted, part);
			if (kept == null) {
				throw new IllegalArgumentException("partie mobile " + (admitted.size() + 1) + " incohérente");
			}
			admitted.add(kept);
		}
		BlueprintData plan = new BlueprintData(id, name, author, authorName, created, anchor, anchorFacing, main, List.copyOf(admitted), version);
		if (plan.totalBlockCount() > HARD_MAX_BLOCKS || plan.totalSectionCount() > HARD_MAX_SECTIONS) {
			throw new IllegalArgumentException("plan trop grand : " + plan.totalBlockCount() + " blocs, " + plan.totalSectionCount() + " sections");
		}
		return plan;
	}

	/**
	 * Même plan (identifiant, nombre de blocs, boîte, ancre, format, peinture, parties mobiles) : deux copies d'un plan immuable lues de deux NBT
	 * peuvent alors partager une seule instance ({@code SharedPlans}). Les parties comptent : une version du mod qui ne les connaît pas réécrit
	 * le même plan sans elles.
	 */
	public boolean sameAs(BlueprintData other) {
		return id.equals(other.id) && main.sameAs(other.main) && anchor.equals(other.anchor)
			&& java.util.Objects.equals(anchorFacing, other.anchorFacing) && name.equals(other.name) && version == other.version
			&& BlueprintParts.same(parts, other.parts);
	}

	/** Boîte des blocs de la grille principale (coordonnées de plan, bornes comprises ; coin minimal en (0, 0, 0)). */
	public BoundingBox bounds() {
		return main.bounds();
	}

	public BlockState getBlockState(BlockPos planPos) {
		return main.getBlockState(planPos);
	}

	public BlockState getBlockState(int x, int y, int z) {
		return main.getBlockState(x, y, z);
	}

	/** Peinture prévue ({@code Paint}, 0 : bloc non peint). */
	public int getPaint(int x, int y, int z) {
		return main.getPaint(x, y, z);
	}

	public int getPaint(BlockPos planPos) {
		return main.getPaint(planPos);
	}

	/** Un bloc au moins de la grille principale est-il peint ? */
	public boolean hasPaint() {
		return main.hasPaint();
	}

	/** Blocs de la grille principale. */
	public void forEachBlock(ShipBlockStorage.BlockVisitor visitor) {
		main.forEachBlock(visitor);
	}

	/** Métadonnées seules (index de la bibliothèque, objet) ; nombre de blocs de tout le plan. */
	public BlueprintInfo info() {
		return new BlueprintInfo(id, name, author, authorName, created, totalBlockCount());
	}

	/**
	 * Le même plan sous l'identifiant {@code newId} (plan reçu d'un client : identifiant dérivé par le serveur,
	 * {@code BlueprintIds#uploadId}) ; le stockage immuable est partagé, rien n'est recopié.
	 */
	public BlueprintData withId(UUID newId) {
		return newId.equals(id) ? this : new BlueprintData(newId, name, author, authorName, created, anchor, anchorFacing, main, parts, version);
	}

	/**
	 * Même plan, attribué à {@code newAuthor} : plan reçu d'un client ({@code BlueprintTransfer}), dont l'auteur déclaré dans le fichier
	 * ne prouve rien. Les blocs sont partagés : un plan ne change jamais après sa création.
	 */
	public BlueprintData withAuthor(UUID newAuthor, String newAuthorName) {
		return new BlueprintData(id, name, newAuthor, newAuthorName, created, anchor, anchorFacing, main, parts, version);
	}

	// --- Normalisation, comparaison, rotation ---------------------------------------------------------

	/** État tel qu'il est gardé dans un plan : palier complet, propriétés dynamiques ({@link #DYNAMIC}) au défaut du bloc. */
	public static BlockState normalize(BlockState state) {
		BlockState result = state;
		if (result.hasProperty(BuildStage.PROPERTY)) {
			result = result.setValue(BuildStage.PROPERTY, BuildStage.COMPLETE);
		}
		if (result.getBlock() instanceof OrientedBlock oriented) {
			// Bloc à 24 orientations (forme d'armure, porte de hangar) : orientation canonique (un /setblock peut poser une
			// orientation équivalente).
			result = oriented.canonical(result);
		}
		BlockState defaults = state.getBlock().defaultBlockState();
		for (Property<?> property : state.getProperties()) {
			if (DYNAMIC.contains(property.getName()) && defaults.hasProperty(property)) {
				result = copy(property, defaults, result);
			}
		}
		return result;
	}

	private static <T extends Comparable<T>> BlockState copy(Property<T> property, BlockState from, BlockState to) {
		return to.setValue(property, from.getValue(property));
	}

	/**
	 * Le bloc réel {@code real} est-il celui que prévoit le plan ({@code planned}, déjà tourné) ? Même bloc et mêmes valeurs
	 * des propriétés de structure (orientation, forme) ; le palier, les propriétés dynamiques, les réglages en jeu et les
	 * connexions par face (qui suivent les voisins déjà posés) sont ignorés.
	 */
	public static boolean matches(BlockState planned, BlockState real) {
		if (planned.getBlock() != real.getBlock()) {
			return false;
		}
		if (planned.getBlock() instanceof ArmorShapeBlock shape) {
			// Formes d'armure : orientations comparées par leur forme canonique (pas de conflit fantôme après un /setblock).
			return shape.shape().canonical(ArmorShapeBlock.orientation(planned)) == shape.shape().canonical(ArmorShapeBlock.orientation(real));
		}
		if (planned.getBlock() instanceof ForceFieldFrameBlock) {
			// Axe et tubes d'un cadre de champ de force : relevés d'après ses voisins, jamais choisis par le joueur.
			return true;
		}
		for (Property<?> property : planned.getProperties()) {
			if (property == BuildStage.PROPERTY || DYNAMIC.contains(property.getName()) || IGNORED_IN_MATCH.contains(property.getName())
				|| PIPE_SIDES.containsKey(property) || !real.hasProperty(property)) {
				continue;
			}
			if (!planned.getValue(property).equals(real.getValue(property))) {
				return false;
			}
		}
		return true;
	}

	/** Propriété de connexion par face → sa face. */
	private static final Map<Property<?>, Direction> PIPE_SIDES = pipeSides();

	private static Map<Property<?>, Direction> pipeSides() {
		java.util.HashMap<Property<?>, Direction> map = new java.util.HashMap<>();
		for (Map.Entry<Direction, BooleanProperty> entry : PipeBlock.PROPERTY_BY_DIRECTION.entrySet()) {
			map.put(entry.getValue(), entry.getKey());
		}
		return Map.copyOf(map);
	}

	/**
	 * État tourné par une des 24 rotations axiales, ou null s'il n'est pas tournable (la case du plan est alors « en
	 * conflit », §9.1). D'abord la règle du désassemblage ({@code ShipDisassembler#rotate}) ; si elle refuse un basculement,
	 * une règle plus large propre aux plans : les propriétés booléennes et entières (états visibles des blocs logiques du
	 * lot 2 : marche, actif, appui…) et les énumérations de nos blocs qui ne portent pas d'orientation sont neutres.
	 */
	public static @Nullable BlockState rotate(BlockState state, AxisRotation rotation) {
		if (rotation == AxisRotation.IDENTITY) {
			return state;
		}
		BlockState direct = ShipDisassembler.rotate(state, rotation);
		if (direct != null) {
			return direct;
		}
		Rotation yaw = rotation.asYawRotation();
		if (yaw != null) {
			return state.rotate(yaw);
		}
		BlockState result = state;
		for (Property<?> property : state.getProperties()) {
			if (property == BlockStateProperties.AXIS) {
				result = result.setValue(BlockStateProperties.AXIS, rotation.apply(state.getValue(BlockStateProperties.AXIS)));
			} else if (property == BlockStateProperties.FACING) {
				result = result.setValue(BlockStateProperties.FACING, rotation.apply(state.getValue(BlockStateProperties.FACING)));
			} else if (property == BlockStateProperties.HORIZONTAL_FACING) {
				Direction facing = rotation.apply(state.getValue(BlockStateProperties.HORIZONTAL_FACING));
				if (facing.getAxis().isVertical()) {
					return null;
				}
				result = result.setValue(BlockStateProperties.HORIZONTAL_FACING, facing);
			} else if (PIPE_SIDES.containsKey(property)) {
				BooleanProperty target = PipeBlock.PROPERTY_BY_DIRECTION.get(rotation.apply(PIPE_SIDES.get(property)));
				if (!state.hasProperty(target)) {
					return null;
				}
				result = result.setValue(target, state.getValue((BooleanProperty) property));
			} else if (property == SlidingDoorBlock.HALF && SlidingDoorBlock.isTall(state)) {
				// Moitié de porte de 2 blocs : jamais couchée (sa moitié haute doit rester au-dessus), comme au désassemblage.
				return null;
			} else if (!isNeutral(property)) {
				return null;
			}
		}
		return result;
	}

	/**
	 * État de ce plan tourné par {@code rotation} : {@link #rotate(BlockState, AxisRotation)}, sauf dans un plan d'un format plus ancien,
	 * où le bloc tourne comme alors, comme les blocs déjà construits depuis cette projection (FACING_ROLL_DESIGN, migration des
	 * plans) :
	 * <ul>
	 *   <li>panneau solaire d'un plan d'avant {@link #SOLAR_VERSION} : figé (face vers le haut, il ne tournait jamais) ;</li>
	 *   <li>bloc à face et roulis d'un plan d'avant {@link #ROLL_VERSION} : face tournée, roulis gardé (0).</li>
	 * </ul>
	 */
	public @Nullable BlockState rotateState(BlockState state, AxisRotation rotation) {
		if (rotation != AxisRotation.IDENTITY) {
			if (version < SOLAR_VERSION && state.getBlock() instanceof SolarPanelBlock) {
				return state;
			}
			if (version < ROLL_VERSION && state.getBlock() instanceof FacingRollBlock) {
				return state.setValue(SEBlock.FACING, rotation.apply(state.getValue(SEBlock.FACING)));
			}
		}
		return rotate(state, rotation);
	}

	/** Propriété sans orientation pour un plan : palier, booléen, entier, ou énumération de nos blocs hors directions. */
	private static boolean isNeutral(Property<?> property) {
		if (property == BuildStage.PROPERTY || property instanceof BooleanProperty || property instanceof IntegerProperty) {
			return true;
		}
		if (property instanceof EnumProperty<?> enumProperty) {
			Class<?> type = enumProperty.getValueClass();
			return type != Direction.class && type != Direction.Axis.class && type.getName().startsWith("com.spacecraft.");
		}
		return false;
	}

	/** Nom de plan filtré ({@link #cleanText}), coupé à {@link #NAME_MAX} points de code ; « Plan » s'il est vide. */
	public static String sanitizeName(@Nullable String raw) {
		String result = cleanText(raw, NAME_MAX);
		return result.isEmpty() ? "Plan" : result;
	}

	/**
	 * Texte d'un plan (nom, auteur) tel qu'il sera affiché et journalisé, coupé à {@code maxCodePoints} points de code : sans caractère de
	 * contrôle, sans code de mise en forme de Minecraft ({@code §}), sans séparateur de ligne ou de paragraphe Unicode, sans caractère de
	 * mise en forme invisible (sens d'écriture forcé, comme {@code GpsNames}). Rien de tout cela n'entre dans l'identifiant d'un plan :
	 * un plan enregistré avant ce filtre est relu avec son nom nettoyé, et son fichier reste tel quel.
	 */
	private static String cleanText(@Nullable String raw, int maxCodePoints) {
		if (raw == null) {
			return "";
		}
		StringBuilder out = new StringBuilder();
		raw.strip().codePoints().filter(BlueprintData::isPrintable).limit(maxCodePoints).forEach(out::appendCodePoint);
		return out.toString().strip();
	}

	private static boolean isPrintable(int codePoint) {
		return codePoint != '§' && switch (Character.getType(codePoint)) {
			case Character.CONTROL, Character.FORMAT, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> false;
			default -> true;
		};
	}

	// --- Codecs ----------------------------------------------------------------------------------------

	/**
	 * Géométrie qu'aucune capture ne produit, quel que soit le format (défense en profondeur de la relecture : disque, NBT d'un
	 * projecteur, plan reçu par un client) ; null si elle est possible. Seulement une enveloppe : depuis le premier format, la
	 * capture ramène le coin minimal de la boîte des blocs en (0, 0, 0) et place l'ancre sur un projecteur du plan ou sous la boîte
	 * (y = −1) ; une case de coordonnée négative ou au-delà de {@link #HARD_MAX_SPAN}, ou une ancre hors de
	 * [−1, {@link #HARD_MAX_SPAN}], viennent d'un fichier forgé. Rien de plus n'est exigé (ni coin minimal en (0, 0, 0), ni ancre dans
	 * la boîte réelle) : un plan relu dont des cases ont été retirées (blocs à empreinte incomplets, cases rattachées, blocs inconnus
	 * changés en air) garde ses coordonnées et son ancre, et passe toujours. Ces bornes gardent aussi les calculs de position
	 * ({@code BlueprintTransform}) loin des débordements.
	 */
	static @Nullable String impossibleGeometry(@Nullable BoundingBox box, BlockPos anchor) {
		if (box == null) {
			return null;
		}
		if (box.minX() < 0 || box.minY() < 0 || box.minZ() < 0 || box.maxX() >= HARD_MAX_SPAN || box.maxY() >= HARD_MAX_SPAN
			|| box.maxZ() >= HARD_MAX_SPAN) {
			return IMPOSSIBLE_GEOMETRY + " : blocs de " + box.minX() + ", " + box.minY() + ", " + box.minZ() + " à " + box.maxX() + ", "
				+ box.maxY() + ", " + box.maxZ() + " (de 0 à " + (HARD_MAX_SPAN - 1) + " par axe)";
		}
		if (!within(anchor.getX(), -1, HARD_MAX_SPAN) || !within(anchor.getY(), -1, HARD_MAX_SPAN) || !within(anchor.getZ(), -1, HARD_MAX_SPAN)) {
			return IMPOSSIBLE_GEOMETRY + " : ancre en " + anchor.toShortString();
		}
		return null;
	}

	private static boolean within(int value, int min, int max) {
		return value >= min && value <= max;
	}

	/**
	 * Enveloppe d'une capture, pour un plan échangé entre un client et un serveur ({@code BlueprintFiles#decodeTransfer}) : cases
	 * dans [0, {@code maxSpan}[ et ancre dans [−1, {@code maxSpan}] par axe, {@code maxSpan} étant la portée d'un vaisseau d'un seul
	 * tenant d'au plus autant de blocs que les bornes de la lecture (réglage figé d'un envoi, ou enveloppe). Toute capture la
	 * respecte, de n'importe quel format, même relue avec des cases retirées ou des blocs inconnus changés en air : le plan n'est
	 * jamais recalé ni modifié, seulement refusé s'il en sort. Chaque partie mobile est contrôlée au repos
	 * ({@link BlueprintParts#geometryProblem}). Message du refus, ou null.
	 */
	public @Nullable String captureGeometryProblem(int maxSpan) {
		BoundingBox bounds = main.bounds();
		if (bounds.minX() < 0 || bounds.minY() < 0 || bounds.minZ() < 0 || bounds.maxX() >= maxSpan || bounds.maxY() >= maxSpan
			|| bounds.maxZ() >= maxSpan) {
			return IMPOSSIBLE_GEOMETRY + " : blocs de " + bounds.minX() + ", " + bounds.minY() + ", " + bounds.minZ() + " à " + bounds.maxX()
				+ ", " + bounds.maxY() + ", " + bounds.maxZ() + " (de 0 à " + (maxSpan - 1) + " par axe)";
		}
		if (!within(anchor.getX(), -1, maxSpan) || !within(anchor.getY(), -1, maxSpan) || !within(anchor.getZ(), -1, maxSpan)) {
			return IMPOSSIBLE_GEOMETRY + " : ancre en " + anchor.toShortString() + " (de −1 à " + maxSpan + " par axe)";
		}
		for (int index = 1; index <= parts.size(); index++) {
			String problem = BlueprintParts.geometryProblem(grid(index).bounds(), restOffset(index), maxSpan);
			if (problem != null) {
				return problem;
			}
		}
		return null;
	}

	/**
	 * Relecture : blocs nettoyés ({@link #cleaned}), taille totale bornée. Une partie mobile incohérente est retirée ; le résultat est alors
	 * partiel, comme pour un bloc inconnu : le plan est utilisable, et signalé comme réparé.
	 */
	private static DataResult<BlueprintData> decoded(Raw raw) {
		if (!isKnownVersion(raw.version())) {
			return DataResult.error(() -> unknownVersion(raw.version()));
		}
		ShipBlockStorage stored = raw.blocks();
		if (stored.isEmpty()) {
			return DataResult.error(() -> "plan vide");
		}
		long blockCount = stored.blockCount();
		long sectionCount = stored.sectionKeys().size();
		for (BlueprintParts.Element part : raw.parts()) {
			blockCount += part.blockCount();
			sectionCount += part.sectionCount();
		}
		if (blockCount > HARD_MAX_BLOCKS || sectionCount > HARD_MAX_SECTIONS) {
			String size = blockCount + " blocs, " + sectionCount + " sections";
			return DataResult.error(() -> "plan trop grand : " + size);
		}
		String geometry = impossibleGeometry(stored.bounds(), raw.anchor());
		if (geometry != null) {
			return DataResult.error(() -> geometry);
		}
		int[] removed = new int[2];
		ShipBlockStorage blocks = cleaned(stored, removed);
		if (blocks.isEmpty()) {
			warnRemoved(raw, removed, 0);
			return DataResult.error(() -> "plan vide");
		}
		if (raw.paint().isPresent()) {
			blocks.applyPaint(raw.paint().get());
		} else {
			raw.legacyPaint().ifPresent(marks -> marks.applyTo(blocks));
		}
		PlanGrid main = new PlanGrid(blocks);
		BlueprintParts.Kept parts = BlueprintParts.keep(main, raw.parts(), removed);
		warnRemoved(raw, removed, parts.dropped());
		BlueprintData plan = new BlueprintData(raw.id(), raw.name(), raw.author().orElse(null), raw.authorName(), raw.created(), raw.anchor(),
			raw.anchorFacing().orElse(null), main, parts.parts(), raw.version());
		return parts.intact() ? DataResult.success(plan) : DataResult.error(() -> "partie mobile écartée ou changée", plan);
	}

	/**
	 * Blocs relus d'une grille du plan : états renormalisés (un fichier modifié à la main ne peut pas porter d'état dynamique), sans case
	 * rattachée (rideau), sans bloc à empreinte incomplet ni case orpheline (plan d'avant le cockpit de 6 cases, fichier modifié à la main), bras
	 * des tubes recalculés (plans capturés avant leur correctif, 2026-10-22). Sans la peinture.
	 *
	 * @param removed les blocs incomplets ({@code [0]}) et les cases ({@code [1]}) retirés s'y ajoutent
	 */
	static ShipBlockStorage cleaned(ShipBlockStorage stored, int[] removed) {
		ShipBlockStorage blocks = new ShipBlockStorage();
		stored.forEachBlock((x, y, z, state) -> {
			if (!MultiCellBlock.isAttached(state)) {
				blocks.setBlockState(x, y, z, normalize(state));
			}
		});
		int[] cells = {0};
		removed[0] += dropIncompleteFootprints(blocks, cells);
		removed[1] += cells[0];
		ConveyorTubeBlock.reconnectAll(blocks);
		return blocks;
	}

	/** Ce que la relecture a retiré ({@link #cleaned}, parties mobiles incohérentes), dit au journal une fois par plan. */
	private static void warnRemoved(Raw raw, int[] removed, int parts) {
		if (removed[1] == 0 && parts == 0 || !firstWarning(raw.id())) {
			return;
		}
		String name = sanitizeName(raw.name());
		if (removed[0] > 0) {
			SpaceCraft.LOGGER.warn("Plans : {} « {} » : {} bloc(s) à empreinte incomplet(s) retiré(s) ({} case(s))", raw.id(), name, removed[0],
				removed[1]);
		} else if (removed[1] > 0) {
			SpaceCraft.LOGGER.warn("Plans : {} « {} » : {} case(s) orpheline(s) de bloc à empreinte retirée(s)", raw.id(), name, removed[1]);
		}
		if (parts > 0) {
			SpaceCraft.LOGGER.warn("Plans : {} « {} » : {} partie(s) mobile(s) illisible(s) ou incohérente(s) retirée(s)", raw.id(), name, parts);
		}
	}

	/**
	 * Vrai la première fois qu'un plan d'identifiant {@code id} est signalé dans la session (les {@value #WARNED_MAX} derniers sont
	 * retenus). La copie d'un plan dans un projecteur est relue à chaque chargement de son chunk ou de son vaisseau tant qu'elle n'a pas
	 * été réécrite, et en solo le client et le serveur partagent ce journal : une ligne par plan suffit.
	 */
	private static boolean firstWarning(UUID id) {
		synchronized (WARNED) {
			if (!WARNED.add(id)) {
				return false;
			}
			if (WARNED.size() > WARNED_MAX) {
				WARNED.remove(WARNED.iterator().next());
			}
			return true;
		}
	}

	/**
	 * Garde de robustesse à la relecture d'un plan (COCKPIT_L_DESIGN, D4 et lot 4) : retire de {@code blocks} chaque bloc à empreinte
	 * ({@link FootprintBlock}) incomplet, c'est-à-dire une case principale à qui manque une de ses cases secondaires (avec celles
	 * qui sont là), et chaque case secondaire sans case principale (débris, que la capture ne garde déjà jamais). Un plan d'avant le
	 * cockpit de 6 cases (états {@code spacecraft:cockpit[facing=…]}, relus comme une case principale seule) perd ainsi ses cockpits au
	 * lieu de projeter un bloc qui chevaucherait ses voisins ; sa soudure ne serait jamais achevée. Les autres blocs ne changent pas.
	 *
	 * @param removedCells reçoit en {@code [0]} le nombre de cases retirées (peut être null)
	 * @return le nombre de blocs incomplets retirés (cases principales), sans compter les débris
	 */
	public static int dropIncompleteFootprints(ShipBlockStorage blocks, int @Nullable [] removedCells) {
		Set<BlockPos> drop = new HashSet<>();
		int[] incomplete = {0};
		blocks.forEachBlock((x, y, z, state) -> {
			if (!(state.getBlock() instanceof FootprintBlock footprint)) {
				return;
			}
			BlockPos pos = new BlockPos(x, y, z);
			if (footprint.mainCell(state, pos).equals(pos)) {
				List<MultiCellBlock.Cell> expected = MultiCellBlock.secondaries(state, pos);
				List<BlockPos> present = MultiCellBlock.linkedSecondaries(pos, state, blocks::getBlockState);
				if (present.size() < expected.size()) {
					incomplete[0]++;
					drop.add(pos);
					drop.addAll(present);
				}
			} else if (MultiCellBlock.isDebris(pos, state, blocks::getBlockState)) {
				drop.add(pos);
			}
		});
		for (BlockPos pos : drop) {
			blocks.setBlockState(pos, Blocks.AIR.defaultBlockState());
		}
		if (removedCells != null && removedCells.length > 0) {
			removedCells[0] = drop.size();
		}
		return incomplete[0];
	}

	/** Clé de l'orientation du projecteur d'ancre, lue seule par {@link ProjectorBlockEntity#rotated}. */
	static final String ANCHOR_FACING_KEY = "anchor_facing";
	/** Clé des parties mobiles, absente d'un plan qui n'en a pas ; la 0.3.0 l'ignore. */
	static final String PARTS_KEY = "parts";

	private static final Codec<Raw> RAW_CODEC = RecordCodecBuilder.create(instance -> instance.group(
		Codec.INT.optionalFieldOf("version", LEGACY_VERSION).forGetter(Raw::version),
		UUIDUtil.CODEC.fieldOf("id").forGetter(Raw::id),
		Codec.STRING.optionalFieldOf("name", "Plan").forGetter(Raw::name),
		UUIDUtil.CODEC.optionalFieldOf("author").forGetter(Raw::author),
		Codec.STRING.optionalFieldOf("author_name", "").forGetter(Raw::authorName),
		Codec.LONG.optionalFieldOf("created", 0L).forGetter(Raw::created),
		BlockPos.CODEC.fieldOf("anchor").forGetter(Raw::anchor),
		Direction.CODEC.optionalFieldOf(ANCHOR_FACING_KEY).forGetter(Raw::anchorFacing),
		ShipBlockStorage.CODEC.fieldOf("blocks").forGetter(Raw::blocks),
		PaintSections.CODEC.lenientOptionalFieldOf("paint").forGetter(Raw::paint),
		// Plan peint avec SC Painter : relu, jamais écrit.
		LegacyPainter.Marks.CODEC.fieldOf("m").codec().lenientOptionalFieldOf(LegacyPainter.KEY).forGetter(raw -> Optional.empty()),
		BlueprintParts.CODEC.optionalFieldOf(PARTS_KEY, List.of()).forGetter(Raw::parts)
	).apply(instance, Raw::new));

	/**
	 * Format disque et NBT de la block entity du projecteur (§9.2, §9.4). Tailles du NBT contrôlées avant tout décodage
	 * ({@link BlueprintShape}, aux bornes absolues). Le message du codec brut n'est jamais repris : il cite chaque élément illisible, et
	 * l'assembler coûterait le carré de leur nombre.
	 */
	public static final Codec<BlueprintData> CODEC = Codec.of(
		RAW_CODEC.comap(data -> new Raw(data.version, data.id, data.name, Optional.ofNullable(data.author), data.authorName, data.created, data.anchor,
			Optional.ofNullable(data.anchorFacing), data.main.storage(), data.main.paint(), Optional.empty(), BlueprintParts.elements(data.parts))),
		new Decoder<>() {
			@Override
			public <T> DataResult<Pair<BlueprintData, T>> decode(DynamicOps<T> ops, T input) {
				BlueprintShape.Defect defect = input instanceof CompoundTag tag ? BlueprintShape.find(tag, HARD_LIMITS) : null;
				if (defect != null) {
					return DataResult.error(defect::message);
				}
				DataResult<Pair<Raw, T>> parsed = RAW_CODEC.decode(ops, input);
				Pair<Raw, T> read = parsed.resultOrPartial().orElse(null);
				if (read == null) {
					return DataResult.error(() -> "champ obligatoire absent ou illisible (id, anchor ou blocks)");
				}
				DataResult<Pair<BlueprintData, T>> plan = decoded(read.getFirst()).map(data -> Pair.of(data, read.getSecond()));
				return parsed.isSuccess() ? plan : plan.flatMap(partial -> DataResult.error(() -> "éléments illisibles ou blocs inconnus écartés", partial));
			}
		});

	/** Forme brute du codec (le stockage n'est pas recopié à l'écriture ; le format est celui du plan, jamais remis à jour). */
	private record Raw(int version, UUID id, String name, Optional<UUID> author, String authorName, long created, BlockPos anchor, Optional<Direction> anchorFacing,
		ShipBlockStorage blocks, Optional<Long2ObjectMap<PaintSection>> paint, Optional<LegacyPainter.Marks> legacyPaint,
		List<BlueprintParts.Element> parts) {
	}

	/**
	 * Réseau (§12, {@code BlueprintContentsPayload}) : format, métadonnées, blocs et peintures ({@link ShipBlockStorage#writeBlocks}), puis
	 * nombre de parties mobiles et chacune d'elles ({@link BlueprintParts#write}).
	 */
	public void write(FriendlyByteBuf buf) {
		buf.writeVarInt(version);
		buf.writeUUID(id);
		buf.writeUtf(name, NAME_MAX * 4);
		buf.writeUtf(authorName, AUTHOR_NAME_MAX * 4);
		buf.writeLong(created);
		// Ancre en entiers variables : writeBlockPos tronquerait une ancre haute (12 bits en y).
		buf.writeVarInt(anchor.getX());
		buf.writeVarInt(anchor.getY());
		buf.writeVarInt(anchor.getZ());
		buf.writeByte(anchorFacing == null ? -1 : anchorFacing.get3DDataValue());
		main.storage().writeBlocks(buf);
		BlueprintParts.write(buf, parts);
	}

	/**
	 * Octets réseau du plan, ceux de {@link #write}, calculés au premier appel puis partagés par tous les envois
	 * ({@code BlueprintContentsPayload}, audit de sécurité du 2026-12-05, 5.M1). Deux fils qui les calculent en même temps obtiennent
	 * les mêmes octets. Ne pas modifier le tableau rendu.
	 */
	public byte[] networkBytes() {
		byte[] bytes = networkBytes;
		if (bytes == null) {
			FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
			try {
				write(buf);
				bytes = new byte[buf.readableBytes()];
				buf.readBytes(bytes);
			} finally {
				buf.release();
			}
			networkBytes = bytes;
		}
		return bytes;
	}

	/**
	 * Lecture réseau : format connu ({@link #isKnownVersion}), taille totale bornée par {@link #HARD_MAX_BLOCKS}, géométrie possible
	 * ({@link #impossibleGeometry}) et parties mobiles cohérentes ({@link BlueprintParts#read}) ; exception de décodage sinon : paquet refusé.
	 */
	public static BlueprintData read(FriendlyByteBuf buf) {
		int version = buf.readVarInt();
		if (!isKnownVersion(version)) {
			throw new DecoderException(unknownVersion(version));
		}
		UUID id = buf.readUUID();
		String name = buf.readUtf(NAME_MAX * 4);
		String authorName = buf.readUtf(AUTHOR_NAME_MAX * 4);
		long created = buf.readLong();
		BlockPos anchor = new BlockPos(buf.readVarInt(), buf.readVarInt(), buf.readVarInt());
		int facing = buf.readByte();
		// Sections bornées avant d'en allouer aucune : un paquet ne fait jamais lire plus que les plafonds absolus.
		ShipBlockStorage blocks = ShipBlockStorage.readBlocks(buf, HARD_MAX_SECTIONS);
		if (blocks.isEmpty() || blocks.blockCount() > HARD_MAX_BLOCKS || blocks.sectionKeys().size() > HARD_MAX_SECTIONS) {
			throw new DecoderException("Plan invalide : " + blocks.blockCount() + " blocs");
		}
		String geometry = impossibleGeometry(blocks.bounds(), anchor);
		if (geometry != null) {
			throw new DecoderException("Plan invalide : " + geometry);
		}
		PlanGrid main = new PlanGrid(blocks);
		return new BlueprintData(id, name, null, authorName, created, anchor, facing < 0 || facing > 5 ? null : Direction.from3DDataValue(facing),
			main, BlueprintParts.read(buf, main), version);
	}

	@Override
	public String toString() {
		return "Plan[" + id + " « " + name + " », " + blockCount() + " blocs, " + parts.size() + " partie(s) mobile(s)]";
	}
}
