package com.spacecraft.client.render.ship;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.shape.ShapeNormals;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.light.ShipLightEngine;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.storage.ShipSection;
import it.unimi.dsi.fastutil.longs.Long2LongMap;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.joml.Quaterniond;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;

/**
 * Maillages par section d'un vaisseau et leur mise à jour (thread de rendu).
 *
 * <p>P8 lot F : la tessellation des sections modifiées passe par {@link ShipMeshCompiler} (instantanés pris ici, tessellation
 * sur les fils de {@link ShipMeshExecutor}, installation par lots entiers ; repli synchrone sous {@link ShipMeshBudget}).
 * Le maillage porte aussi la lumière interne du vaisseau ({@link ShipLightEngine}, F3) : recalculée sur un fil de maillage, au
 * plus une fois par tick, quand une modification peut la changer, elle rend sales les sections dont la lumière a changé et
 * leurs voisines.
 *
 * <p>P8 lot G (C8, continuité visuelle) : un morceau détaché reprend les sections déjà construites de son parent
 * ({@link #adoptFrom}) et un survivant de fusion émet les maillages de l'absorbé, « hérités », jusqu'à ce que ses propres
 * sections soient prêtes ({@link #inherit}, au plus {@link #INHERITED_MAX_NANOS}).
 */
public final class ShipMesh {
	/** Lumière interne des vaisseaux (réglage {@code -Dspacecraft.shipInternalLight=false} pour la couper). */
	private static final boolean INTERNAL_LIGHT = !"false".equalsIgnoreCase(System.getProperty("spacecraft.shipInternalLight", "true"));
	private static @Nullable Boolean internalLightOverride;
	/** Au plus un recalcul de la lumière interne par tick (les modifications d'un tick sont groupées). */
	private static final long LIGHT_MIN_INTERVAL_NANOS = 50_000_000L;
	/** Au-delà, les positions modifiées ne sont plus examinées une à une : recalcul complet. */
	private static final int LIGHT_CANDIDATES_MAX = 4096;

	private final Long2ObjectOpenHashMap<ShipSectionMesh> sections = new Long2ObjectOpenHashMap<>();
	private final ShipMeshCompiler compiler = new ShipMeshCompiler();
	/**
	 * Les quads d'hélice des propulseurs restent dans le maillage (hélice fixe) : vaisseaux fantômes de la tranche voisine, qui n'ont
	 * pas de pièce tournante (THRUSTER_EFFECTS_DESIGN §6). Faux pour un vaisseau ordinaire : {@code AtmosphericRotorRenderer} les
	 * dessine tournés.
	 */
	private final boolean keepRotors;

	/** Maillage d'un vaisseau ordinaire : quads d'hélice retirés (dessinés tournés par leur pièce). */
	public ShipMesh() {
		this(false);
	}

	/** Maillage qui garde ({@code true}) ou retire les quads d'hélice des propulseurs. */
	public ShipMesh(boolean keepRotors) {
		this.keepRotors = keepRotors;
	}

	/** Les quads d'hélice restent dans ce maillage (fantômes). */
	public boolean keepsRotors() {
		return keepRotors;
	}
	private @Nullable BlockStateModelSet builtWithModels;
	private boolean builtWithAmbientOcclusion;
	private boolean builtWithCutoutLeaves;
	private long lastBuildNanos;
	private int lastBuiltSections;
	private long lastUpdateNanos;

	private ShipLightEngine.Field light = ShipLightEngine.Field.EMPTY;
	/** Recalcul complet de la lumière demandé (contenu remplacé, tout sale). */
	private boolean lightFull = true;
	/** Positions modifiées depuis le dernier recalcul, à examiner : peuvent-elles changer la lumière ? */
	private final LongArrayList lightCandidates = new LongArrayList();
	/** Recalcul de la lumière en vol (fil de maillage), ou null. */
	private @Nullable LightJob lightJob;
	private long lastLightNanos = System.nanoTime() - 2 * LIGHT_MIN_INTERVAL_NANOS;
	private long lastLightComputeNanos;
	private int lightComputations;

	/** Durée maximale d'émission des maillages hérités d'un vaisseau absorbé (2 s, P8_DESIGN §6.8). */
	public static final long INHERITED_MAX_NANOS = 2_000_000_000L;

	/**
	 * Maillages hérités d'un vaisseau absorbé par une fusion (P8 C8) : ses sections installées, émises par le survivant dans son
	 * repère local ({@code mapping} : repère de l'absorbé → repère du survivant, {@code rotation} : sa rotation axiale) ;
	 * {@code faces} donne, par indice d'ombrage de l'absorbé (directions locales, {@link ShipLayerMesh#UNSHADED}, normales
	 * inclinées des formes d'armure), l'indice du survivant dont l'ombrage s'applique. Immuable : lu par les rappels de rendu de l'image.
	 */
	public record Inherited(List<ShipSectionMesh> sections, LocalMapping mapping, Quaternionf rotation, int[] faces, float[] shadeBuffer) {
		Inherited(List<ShipSectionMesh> sections, LocalMapping mapping, Quaternionf rotation, int[] faces) {
			this(sections, mapping, rotation, faces, new float[faces.length]);
		}

		/**
		 * Ombrage par indice de l'absorbé, tiré de celui du survivant ({@link ShipLayerMesh#SHADE_COUNT} valeurs) ; écrit dans un tableau
		 * réutilisé (fil de rendu seulement, lu dans l'image même).
		 */
		public float[] shades(float[] survivorShades) {
			float[] shades = shadeBuffer;
			for (int i = 0; i < faces.length; i++) {
				shades[i] = survivorShades[faces[i]];
			}
			return shades;
		}
	}

	private @Nullable Inherited inherited;
	/** Sections du survivant en attente à la fusion, et la version de leur marque : les maillages hérités les couvrent. */
	private final Long2LongOpenHashMap inheritedRequired = new Long2LongOpenHashMap();
	/** Sections du survivant où tombent les blocs de l'absorbé (couvertes tant que les maillages hérités sont émis). */
	private final LongOpenHashSet inheritedCoverage = new LongOpenHashSet();
	private long inheritedDeadline;
	private long inheritedGeneration;
	private int inheritedFrames;
	/** Passes d'image où une section à afficher n'avait aucune géométrie (en attente de son premier maillage), tests. */
	private int framesWithoutGeometry;
	/** Sections reprises par la dernière reprise ({@link #adopt}) de ce maillage, -1 sans reprise (tests). */
	private int lastAdoptKept = -1;

	/** Compteurs (tests) : reprises à la scission, héritages à la fusion, levés une fois les sections prêtes ou à échéance. */
	public static int splitAdoptions;
	public static int inheritedHandovers;
	public static int inheritedReleased;
	public static int inheritedTimeouts;
	/** Passes d'image pendant lesquelles les derniers maillages hérités levés ont été émis. */
	public static int lastInheritedFrames;

	/** Lumière interne active (réglage {@code spacecraft.shipInternalLight}, sauf forçage de test). */
	public static boolean internalLight() {
		return internalLightOverride != null ? internalLightOverride : INTERNAL_LIGHT;
	}

	/** Tests : force la lumière interne ({@code null} rend le réglage). Les maillages existants sont à marquer sales. */
	public static void setInternalLightOverride(@Nullable Boolean enabled) {
		internalLightOverride = enabled;
	}

	/** Tout reconstruire (contenu remplacé, ressources rechargées, option d'occlusion changée), lumière interne comprise. */
	public void markAllDirty(ShipBlockStorage storage) {
		LongIterator installed = sections.keySet().iterator();
		while (installed.hasNext()) {
			compiler.markDirty(installed.nextLong());
		}
		LongIterator keys = storage.sectionKeys().iterator();
		while (keys.hasNext()) {
			compiler.markDirty(keys.nextLong());
		}
		lightFull = true;
		lightCandidates.clear();
	}

	/** Un bloc a changé : sa section et les voisines qu'il influence (faces cachées, occlusion des coins), et peut-être la lumière. */
	public void markBlockDirty(int x, int y, int z) {
		for (int dx = -1; dx <= 1; dx++) {
			for (int dy = -1; dy <= 1; dy++) {
				for (int dz = -1; dz <= 1; dz++) {
					compiler.markDirty(SectionPos.asLong((x + dx) >> 4, (y + dy) >> 4, (z + dz) >> 4));
				}
			}
		}
		if (!lightFull) {
			if (lightCandidates.size() >= LIGHT_CANDIDATES_MAX) {
				lightFull = true;
				lightCandidates.clear();
			} else {
				lightCandidates.add(BlockPos.asLong(x, y, z));
			}
		}
	}

	public Collection<ShipSectionMesh> sections() {
		return Collections.unmodifiableCollection(sections.values());
	}

	public boolean isEmpty() {
		return sections.isEmpty() && compiler.isIdle();
	}

	/** Sections marquées à reconstruire et pas encore lancées (tests). */
	public int dirtyCount() {
		return compiler.dirtyCount();
	}

	/**
	 * Maillage à jour : aucune section sale, aucun lot en vol ni en attente, lumière interne à jour (tests). Le maillage n'avance
	 * que pendant l'extraction de rendu du vaisseau : un vaisseau hors du champ de vision reste en attente.
	 */
	public boolean isSettled() {
		return compiler.isIdle() && !lightPending();
	}

	/**
	 * Reprend le maillage d'une instance précédente du même vaisseau (changement de dimension, P6b) : une section dont le
	 * contenu est identique ({@link ShipSection#contentEquals}) garde sa géométrie ; une section différente, apparue,
	 * disparue ou encore en attente de maillage dans l'instance précédente (sale ou en vol) est reconstruite avec ses 26
	 * voisines (faces cachées, occlusion ambiante des coins). La lumière interne précédente sert de référence : seules les
	 * sections dont la lumière change sont refaites. Entre fantôme et vaisseau (quads d'hélice gardés d'un côté seulement), une
	 * section identique qui porte une hélice garde sa géométrie, affichée jusqu'à l'installation de la nouvelle, et repart seule.
	 * Renvoie le nombre de sections réutilisées (y compris ces dernières).
	 */
	public int adopt(ShipMesh previous, ShipBlockStorage previousStorage, ShipBlockStorage storage) {
		sections.clear();
		compiler.reset();
		dropInherited();
		builtWithModels = previous.builtWithModels;
		builtWithAmbientOcclusion = previous.builtWithAmbientOcclusion;
		builtWithCutoutLeaves = previous.builtWithCutoutLeaves;
		light = previous.light;
		lightFull = true;
		lightCandidates.clear();
		lightJob = null;
		LongSet pending = previous.compiler.pendingKeys();
		LongLinkedOpenHashSet changed = new LongLinkedOpenHashSet(pending);
		// Fantôme ↔ vaisseau (passage de tranche) : une section qui porte une hélice n'a pas la même géométrie des deux côtés (quads
		// d'hélice gardés par le fantôme, retirés à bord). Elle garde sa géométrie, affichée jusqu'à l'installation de la nouvelle, et
		// repart seule : les quads d'hélice n'influent ni sur les faces cachées ni sur l'occlusion des voisines.
		boolean rotorsDiffer = previous.keepRotors != keepRotors;
		LongOpenHashSet rotorOnly = new LongOpenHashSet();
		LongIterator keys = storage.sectionKeys().iterator();
		while (keys.hasNext()) {
			long key = keys.nextLong();
			ShipSection section = storage.section(key);
			ShipSection before = previousStorage.section(key);
			if (section != null && before != null && section.contentEquals(before) && !pending.contains(key)) {
				ShipSectionMesh mesh = previous.sections.get(key);
				if (mesh != null) {
					sections.put(key, mesh);
				}
				if (rotorsDiffer && section.maybeHas(ShipMeshBuilder::rotorTest)) {
					rotorOnly.add(key);
				}
			} else {
				changed.add(key);
			}
		}
		LongIterator previousKeys = previousStorage.sectionKeys().iterator();
		while (previousKeys.hasNext()) {
			long key = previousKeys.nextLong();
			if (storage.section(key) == null) {
				changed.add(key);
			}
		}
		LongIterator iterator = changed.iterator();
		while (iterator.hasNext()) {
			long key = iterator.nextLong();
			int x = SectionPos.x(key);
			int y = SectionPos.y(key);
			int z = SectionPos.z(key);
			for (int dx = -1; dx <= 1; dx++) {
				for (int dy = -1; dy <= 1; dy++) {
					for (int dz = -1; dz <= 1; dz++) {
						long neighbour = SectionPos.asLong(x + dx, y + dy, z + dz);
						if (sections.remove(neighbour) != null || storage.section(neighbour) != null) {
							compiler.markDirty(neighbour);
						}
					}
				}
			}
		}
		// Différence d'hélice seule : la section repart sans perdre sa géométrie (ni celle de ses voisines).
		LongIterator rotorKeys = rotorOnly.iterator();
		while (rotorKeys.hasNext()) {
			compiler.markDirty(rotorKeys.nextLong());
		}
		int kept = 0;
		LongIterator all = storage.sectionKeys().iterator();
		while (all.hasNext()) {
			long key = all.nextLong();
			// Reprise : propre, ou géométrie gardée et refaite pour l'hélice seule (une voisine de section changée l'a perdue plus haut).
			if (!compiler.isDirty(key) || rotorOnly.contains(key) && sections.containsKey(key)) {
				kept++;
			}
		}
		lastAdoptKept = kept;
		return kept;
	}

	public void clear() {
		sections.clear();
		compiler.reset();
		dropInherited();
		lightJob = null;
		lightFull = true;
	}

	// --- Continuité visuelle à la scission et à la fusion (P8, lot G : C8) --------------------------

	/**
	 * Morceau issu d'une scission (même repère local et même origine des graines que le parent, D8) : reprend les maillages
	 * installés du parent pour ses sections. Le stockage du parent a encore tous ses blocs (les retraits arrivent après le
	 * contenu du morceau). Une section identique à celle du parent, à jour chez lui et dont aucune voisine n'a changé garde sa
	 * géométrie ; une section mixte (le parent y garde des blocs), et ses 26 voisines (faces cachées, occlusion des coins), est
	 * reconstruite, la géométrie du parent restant affichée jusque-là si elle contient tous les blocs du morceau : jamais
	 * d'image sans la section, au pire une ou deux images où la part du parent est dessinée en double, au même endroit. La
	 * lumière interne du parent sert de référence (seules les sections dont la lumière change sont refaites). Renvoie le nombre
	 * de sections gardées telles quelles.
	 */
	public int adoptFrom(ShipMesh parent, ShipBlockStorage parentStorage, ShipBlockStorage storage) {
		sections.clear();
		compiler.reset();
		dropInherited();
		builtWithModels = parent.builtWithModels;
		builtWithAmbientOcclusion = parent.builtWithAmbientOcclusion;
		builtWithCutoutLeaves = parent.builtWithCutoutLeaves;
		light = parent.light;
		lightFull = true;
		lightCandidates.clear();
		lightJob = null;
		LongSet pending = parent.compiler.pendingKeys();
		LongLinkedOpenHashSet changed = new LongLinkedOpenHashSet();
		LongIterator keys = storage.sectionKeys().iterator();
		while (keys.hasNext()) {
			long key = keys.nextLong();
			ShipSection section = storage.section(key);
			ShipSection before = parentStorage.section(key);
			boolean identical = section != null && before != null && section.contentEquals(before);
			ShipSectionMesh mesh = parent.sections.get(key);
			if (mesh != null && (identical || contains(before, section))) {
				// Gardée telle quelle (identique) ou provisoirement (mixte : reconstruite plus bas).
				sections.put(key, mesh);
			}
			if (!identical || pending.contains(key)) {
				changed.add(key);
			}
		}
		// Sections du parent sans bloc du morceau (reste, pont retiré) : leurs voisines dans le morceau perdent ces blocs
		// voisins (faces révélées à la coupe, occlusion des coins).
		LongIterator parentKeys = parentStorage.sectionKeys().iterator();
		while (parentKeys.hasNext()) {
			long key = parentKeys.nextLong();
			if (storage.section(key) == null) {
				changed.add(key);
			}
		}
		LongIterator iterator = changed.iterator();
		while (iterator.hasNext()) {
			long key = iterator.nextLong();
			int x = SectionPos.x(key);
			int y = SectionPos.y(key);
			int z = SectionPos.z(key);
			for (int dx = -1; dx <= 1; dx++) {
				for (int dy = -1; dy <= 1; dy++) {
					for (int dz = -1; dz <= 1; dz++) {
						long neighbour = SectionPos.asLong(x + dx, y + dy, z + dz);
						if (storage.section(neighbour) != null) {
							compiler.markDirty(neighbour);
						}
					}
				}
			}
		}
		int kept = 0;
		LongIterator all = storage.sectionKeys().iterator();
		while (all.hasNext()) {
			if (!compiler.isDirty(all.nextLong())) {
				kept++;
			}
		}
		splitAdoptions++;
		return kept;
	}

	/** Tous les blocs de {@code part} sont dans {@code whole}, au même endroit (géométrie de {@code whole} affichable à sa place). */
	private static boolean contains(@Nullable ShipSection whole, @Nullable ShipSection part) {
		if (whole == null || part == null) {
			return false;
		}
		for (int y = 0; y < 16; y++) {
			for (int z = 0; z < 16; z++) {
				for (int x = 0; x < 16; x++) {
					BlockState state = part.get(x, y, z);
					if (!state.isAir() && whole.get(x, y, z) != state) {
						return false;
					}
				}
			}
		}
		return true;
	}

	/**
	 * Fusion (P8 C8) : les maillages installés de l'absorbé ({@code absorbed}, de stockage {@code absorbedStorage}) deviennent
	 * « hérités » de ce survivant, émis dans son repère local par {@code mapping} jusqu'à ce que toutes ses sections en attente
	 * à cet instant (les blocs de l'absorbé viennent d'arriver par les deltas) soient installées, et au plus
	 * {@link #INHERITED_MAX_NANOS}. Faux (rien d'hérité) si l'absorbé n'a rien d'affiché ou si le survivant n'attend rien.
	 */
	public boolean inherit(ShipMesh absorbed, ShipBlockStorage absorbedStorage, LocalMapping mapping) {
		if (absorbed.sections.isEmpty()) {
			return false;
		}
		LongSet pending = compiler.pendingKeys();
		if (pending.isEmpty()) {
			return false;
		}
		dropInherited();
		LongIterator pendingKeys = pending.iterator();
		while (pendingKeys.hasNext()) {
			long key = pendingKeys.nextLong();
			inheritedRequired.put(key, compiler.version(key));
		}
		LongIterator keys = absorbedStorage.sectionKeys().iterator();
		while (keys.hasNext()) {
			long key = keys.nextLong();
			int ox = SectionPos.x(key) << 4;
			int oy = SectionPos.y(key) << 4;
			int oz = SectionPos.z(key) << 4;
			BlockPos a = mapping.apply(new BlockPos(ox, oy, oz));
			BlockPos b = mapping.apply(new BlockPos(ox + 15, oy + 15, oz + 15));
			for (int sx = Math.min(a.getX(), b.getX()) >> 4; sx <= Math.max(a.getX(), b.getX()) >> 4; sx++) {
				for (int sy = Math.min(a.getY(), b.getY()) >> 4; sy <= Math.max(a.getY(), b.getY()) >> 4; sy++) {
					for (int sz = Math.min(a.getZ(), b.getZ()) >> 4; sz <= Math.max(a.getZ(), b.getZ()) >> 4; sz++) {
						inheritedCoverage.add(SectionPos.asLong(sx, sy, sz));
					}
				}
			}
		}
		int[] faces = new int[ShipLayerMesh.SHADE_COUNT];
		for (Direction direction : Direction.values()) {
			faces[direction.ordinal()] = mapping.apply(direction).ordinal();
		}
		faces[ShipLayerMesh.UNSHADED] = ShipLayerMesh.UNSHADED;
		// Faces inclinées des formes d'armure : la normale tournée par la relocalisation (table fermée par les 24 rotations).
		for (int i = 0; i < ShipLayerMesh.SHADE_COUNT - ShipLayerMesh.FIRST_SHAPE_NORMAL; i++) {
			faces[ShipLayerMesh.FIRST_SHAPE_NORMAL + i] = ShipLayerMesh.FIRST_SHAPE_NORMAL + ShapeNormals.rotatedIndex(i, mapping.rotation());
		}
		Quaterniond rotation = mapping.rotation().toQuaternion();
		inherited = new Inherited(List.copyOf(absorbed.sections.values()), mapping,
			new Quaternionf((float) rotation.x, (float) rotation.y, (float) rotation.z, (float) rotation.w), faces);
		inheritedDeadline = System.nanoTime() + INHERITED_MAX_NANOS;
		inheritedGeneration = compiler.generation();
		inheritedFrames = 0;
		inheritedHandovers++;
		return true;
	}

	/** Maillages hérités d'un vaisseau absorbé à émettre cette image, ou null. */
	public @Nullable Inherited inherited() {
		return inherited;
	}

	/** Passes d'image où une section à afficher n'avait aucune géométrie (tests : ≤ 2 visé à la scission, 0 avec la reprise). */
	public int framesWithoutGeometry() {
		return framesWithoutGeometry;
	}

	/** Sections reprises par la dernière reprise ({@link #adopt}) de ce maillage, -1 s'il n'en a pas fait (tests). */
	public int lastAdoptKept() {
		return lastAdoptKept;
	}

	/** Levée des maillages hérités : sections du survivant prêtes, échéance, ou nouvelle génération (UV d'un ancien atlas). */
	private void updateInherited() {
		if (inherited == null) {
			return;
		}
		if (compiler.generation() != inheritedGeneration) {
			dropInherited();
			return;
		}
		if (System.nanoTime() > inheritedDeadline) {
			inheritedTimeouts++;
			lastInheritedFrames = inheritedFrames;
			dropInherited();
			return;
		}
		for (Long2LongMap.Entry entry : inheritedRequired.long2LongEntrySet()) {
			if (compiler.resolvedVersion(entry.getLongKey()) < entry.getLongValue()) {
				inheritedFrames++;
				return;
			}
		}
		inheritedReleased++;
		lastInheritedFrames = inheritedFrames;
		dropInherited();
	}

	private void dropInherited() {
		inherited = null;
		inheritedRequired.clear();
		inheritedCoverage.clear();
	}

	/** Une section à afficher attend son premier maillage, sans maillage hérité qui la couvre : image sans sa géométrie. */
	private void countMissingGeometry(ShipBlockStorage storage) {
		if (compiler.isIdle()) {
			return;
		}
		LongIterator keys = storage.sectionKeys().iterator();
		while (keys.hasNext()) {
			long key = keys.nextLong();
			if (sections.containsKey(key) || (inherited != null && inheritedCoverage.contains(key))) {
				continue;
			}
			ShipSection section = storage.section(key);
			if (section != null && !section.isEmpty() && (compiler.isDirty(key) || compiler.isInFlight(key))) {
				framesWithoutGeometry++;
				return;
			}
		}
	}

	/** Date ({@link System#nanoTime}) de la dernière passe d'image : le vaisseau était à l'écran (tests). */
	public long lastUpdateNanos() {
		return lastUpdateNanos;
	}

	/** Durée de la dernière reconstruction synchrone ({@link #rebuild}, ns) et nombre de sections traitées. */
	public long lastBuildNanos() {
		return lastBuildNanos;
	}

	public int lastBuiltSections() {
		return lastBuiltSections;
	}

	// --- Mise à jour ----------------------------------------------------------------------------

	/**
	 * Passe de l'image (thread de rendu, extraction du vaisseau) : installe les lots terminés, met la lumière interne à jour,
	 * puis lance un lot (asynchrone, budget d'instantanés de {@link ShipMeshBudget}) ou reconstruit sous le budget de l'image
	 * (synchrone). Renvoie le temps passé (ns).
	 */
	public long update(ShipEntity ship, ClientLevel level) {
		return update(ship.getStorage(), ship.getSeedOrigin(), ship.getTransform(), level);
	}

	/**
	 * {@link #update(ShipEntity, ClientLevel)} sans entité (P6c, étape 12 : vaisseau fantôme de la tranche voisine) : stockage,
	 * origine des graines de modèle et pose (teintes de biome) fournis par l'appelant.
	 */
	public long update(ShipBlockStorage storage, BlockPos seedOrigin, ShipTransform pose, ClientLevel level) {
		long start = System.nanoTime();
		lastUpdateNanos = start;
		checkGeneration(storage);
		compiler.installCompleted(this);
		updateInherited();
		countMissingGeometry(storage);
		boolean async = ShipMeshCompiler.isAsync();
		// Lumière en cours de calcul : pas de lot cette image (blocs et lumière d'un même lot restent cohérents).
		if (updateLight(storage, !async)) {
			if (async) {
				long budget = ShipMeshBudget.snapshotRemaining();
				if (budget > 0L && compiler.dirtyCount() > 0 && !compiler.hasBatchInFlight()) {
					ShipMeshBudget.consumeSnapshot(compiler.schedule(this, context(seedOrigin, pose, level), storage, budget));
					// Un lot sans tessellation (sections vidées) est installé tout de suite.
					compiler.installCompleted(this);
				}
			} else {
				long budget = ShipMeshBudget.remaining();
				if (budget > 0L && compiler.dirtyCount() > 0) {
					long buildStart = System.nanoTime();
					compiler.buildNow(this, context(seedOrigin, pose, level), storage, budget);
					ShipMeshBudget.consume(System.nanoTime() - buildStart);
				}
			}
		}
		return System.nanoTime() - start;
	}

	/**
	 * Reconstruit tout de suite, sur le thread courant, des sections sales jusqu'à épuisement du budget (au moins une ; tests,
	 * bancs). Renvoie le temps passé (ns), nul s'il n'y avait rien à faire.
	 */
	public long rebuild(ShipEntity ship, ClientLevel level, long budgetNanos) {
		ShipBlockStorage storage = ship.getStorage();
		checkGeneration(storage);
		compiler.installCompleted(this);
		updateInherited();
		if (compiler.dirtyCount() == 0 && !lightPending()) {
			return 0L;
		}
		long start = System.nanoTime();
		updateLight(storage, true);
		lastBuiltSections = compiler.dirtyCount() == 0 ? 0
			: compiler.buildNow(this, context(ship.getSeedOrigin(), ship.getTransform(), level), storage, budgetNanos);
		lastBuildNanos = System.nanoTime() - start;
		return lastBuildNanos;
	}

	/** Atlas et modèles rechargés, occlusion ambiante ou feuillage changés : nouvelle génération, tout à refaire. */
	private void checkGeneration(ShipBlockStorage storage) {
		Minecraft minecraft = Minecraft.getInstance();
		BlockStateModelSet models = minecraft.getModelManager().getBlockStateModelSet();
		boolean ambientOcclusion = minecraft.options.ambientOcclusion().get();
		boolean cutoutLeaves = minecraft.options.cutoutLeaves().get();
		if (models == builtWithModels && ambientOcclusion == builtWithAmbientOcclusion && cutoutLeaves == builtWithCutoutLeaves) {
			return;
		}
		boolean modelsReloaded = builtWithModels != null && models != builtWithModels;
		builtWithModels = models;
		builtWithAmbientOcclusion = ambientOcclusion;
		builtWithCutoutLeaves = cutoutLeaves;
		compiler.newGeneration();
		if (modelsReloaded) {
			// Les UV cuits pointent dans l'ancien atlas : ne plus les afficher (comme les sections du terrain).
			sections.clear();
		}
		markAllDirty(storage);
	}

	private ShipMeshCompiler.Context context(BlockPos seedOrigin, ShipTransform pose, ClientLevel level) {
		Minecraft minecraft = Minecraft.getInstance();
		return new ShipMeshCompiler.Context(seedOrigin, pose, level, builtWithModels, minecraft.getBlockColors(),
			builtWithAmbientOcclusion, builtWithCutoutLeaves, light, compiler.generation(), keepRotors);
	}

	// --- Lumière interne ------------------------------------------------------------------------

	private boolean lightPending() {
		return lightFull || !lightCandidates.isEmpty() || lightJob != null;
	}

	/**
	 * Lumière interne à jour avant une passe de maillage. Le recalcul (complet) tourne sur un fil de maillage à partir d'une copie
	 * des sections ; tant qu'il est en vol, aucun lot de maillage ne part (les blocs et la lumière d'un même lot restent
	 * cohérents), et il y en a au plus un par tick. Sans émetteur à bord, la lumière est nulle sans calcul. {@code inline}
	 * (chemin synchrone, tests) : calcul sur ce thread. Renvoie vrai si un lot de maillage peut partir.
	 */
	private boolean updateLight(ShipBlockStorage storage, boolean inline) {
		LightJob job = lightJob;
		if (job != null) {
			if (inline) {
				// Calcul en vol abandonné : refait ici, sur le contenu courant.
				lightJob = null;
				lightFull = true;
			} else if (!job.done) {
				return false;
			} else {
				lightJob = null;
				if (job.failure != null) {
					SpaceCraft.LOGGER.error("Lumière interne d'un vaisseau impossible à calculer ; l'ancienne reste", job.failure);
				} else {
					// Différences calculées sur le fil de maillage, par rapport à la lumière d'alors (toujours la même, sauf calcul
					// synchrone entre-temps).
					applyLight(job.result, job.previous == light ? job.changed : null, job.computeNanos, storage);
				}
				// Le lot de maillage part avec cette lumière ; une modification survenue pendant le calcul attend la passe suivante.
				return true;
			}
		}
		if (!lightFull && lightCandidates.isEmpty()) {
			return true;
		}
		if (!lightFull && !candidatesAffectLight(storage)) {
			lightCandidates.clear();
			return true;
		}
		if (!internalLight() || !ShipLightEngine.mayHaveEmitters(storage)) {
			lightFull = false;
			lightCandidates.clear();
			applyLight(ShipLightEngine.Field.EMPTY, null, 0L, storage);
			return true;
		}
		if (inline) {
			lightFull = false;
			lightCandidates.clear();
			long start = System.nanoTime();
			ShipLightEngine.Field next = ShipLightEngine.compute(storage);
			applyLight(next, null, System.nanoTime() - start, storage);
			return true;
		}
		long now = System.nanoTime();
		if (now - lastLightNanos < LIGHT_MIN_INTERVAL_NANOS) {
			return false;
		}
		lightFull = false;
		lightCandidates.clear();
		lastLightNanos = now;
		Long2ObjectOpenHashMap<ShipSection> copies = new Long2ObjectOpenHashMap<>();
		LongIterator keys = storage.sectionKeys().iterator();
		while (keys.hasNext()) {
			long key = keys.nextLong();
			ShipSection section = storage.section(key);
			if (section != null) {
				copies.put(key, section.copy());
			}
		}
		job = new LightJob(storage.bounds(), copies, light);
		lightJob = job;
		if (!ShipMeshExecutor.execute(job)) {
			job.run();
		}
		return false;
	}

	/**
	 * Installe une lumière interne : les sections dont la lumière change, et leurs voisines, deviennent sales ({@code changed},
	 * ou calculées ici si null).
	 */
	private void applyLight(ShipLightEngine.Field next, @Nullable LongSet changedKeys, long computeNanos, ShipBlockStorage storage) {
		LongIterator changed = (changedKeys != null ? changedKeys : ShipLightEngine.changedSections(light, next)).iterator();
		while (changed.hasNext()) {
			long key = changed.nextLong();
			if (storage.section(key) != null || sections.containsKey(key)) {
				compiler.markDirty(key);
			}
		}
		light = next;
		lastLightComputeNanos = computeNanos;
		lightComputations++;
	}

	/** Recalcul de la lumière interne sur un fil de maillage, à partir de copies des sections. */
	private static final class LightJob implements Runnable {
		private final @Nullable BoundingBox bounds;
		private final Long2ObjectOpenHashMap<ShipSection> sections;
		/** Lumière installée au lancement : référence des différences par section. */
		private final ShipLightEngine.Field previous;
		private volatile ShipLightEngine.Field result = ShipLightEngine.Field.EMPTY;
		private volatile @Nullable LongSet changed;
		private volatile @Nullable Throwable failure;
		private volatile long computeNanos;
		/** Écrit en dernier : publie le résultat au thread de rendu. */
		private volatile boolean done;

		LightJob(@Nullable BoundingBox bounds, Long2ObjectOpenHashMap<ShipSection> sections, ShipLightEngine.Field previous) {
			this.bounds = bounds;
			this.sections = sections;
			this.previous = previous;
		}

		@Override
		public void run() {
			long start = System.nanoTime();
			try {
				ShipLightEngine.Field next = ShipLightEngine.compute(bounds, ShipLightEngine.Sections.of(sections));
				changed = ShipLightEngine.changedSections(previous, next);
				result = next;
			} catch (Throwable t) {
				failure = t;
			}
			computeNanos = System.nanoTime() - start;
			done = true;
		}
	}

	/**
	 * Une des positions modifiées peut-elle changer la lumière ? Oui si le nouvel état émet, ou si la case ou une voisine est
	 * éclairée (un retrait d'émetteur, un bloc opaque posé ou retiré dans une zone éclairée). Dans le noir, non.
	 */
	private boolean candidatesAffectLight(ShipBlockStorage storage) {
		if (!internalLight()) {
			return false;
		}
		for (int i = 0; i < lightCandidates.size(); i++) {
			long position = lightCandidates.getLong(i);
			int x = BlockPos.getX(position);
			int y = BlockPos.getY(position);
			int z = BlockPos.getZ(position);
			if (storage.getBlockState(x, y, z).getLightEmission() > 0 || light.maxAround(x, y, z) > 0) {
				return true;
			}
		}
		return false;
	}

	/** Lumière interne (0 à 15) de la case locale (entités à bord). */
	public int blockLight(int x, int y, int z) {
		return light.get(x, y, z);
	}

	public ShipLightEngine.Field light() {
		return light;
	}

	/** Durée du dernier calcul de la lumière interne (ns, fil de maillage en asynchrone) et nombre de calculs (tests, bancs). */
	public long lastLightComputeNanos() {
		return lastLightComputeNanos;
	}

	public int lightComputations() {
		return lightComputations;
	}

	// --- Sections installées ----------------------------------------------------------------------

	void put(long key, @Nullable ShipSectionMesh mesh) {
		if (mesh == null) {
			sections.remove(key);
		} else {
			sections.put(key, mesh);
		}
	}

	boolean has(long key) {
		return sections.containsKey(key);
	}

	/** Section installée (tests). */
	public @Nullable ShipSectionMesh section(long key) {
		return sections.get(key);
	}

	/** Mémoire des maillages installés et de la lumière interne (octets). */
	public long memoryBytes() {
		long bytes = light.memoryBytes();
		for (ShipSectionMesh mesh : sections.values()) {
			bytes += mesh.memoryBytes();
		}
		return bytes;
	}

	/** Lots installés, sections refusées (périmées ou d'une génération précédente) et échecs de tessellation (tests). */
	public int installedBatches() {
		return compiler.installedBatches();
	}

	public int rejectedSections() {
		return compiler.rejectedSections();
	}

	public int failures() {
		return compiler.failures();
	}

	/** Durée du dernier lot asynchrone installé (lancement → fin de la dernière section, ns) et ses sections. */
	public long lastBatchNanos() {
		return compiler.lastBatchNanos();
	}

	public int lastBatchSections() {
		return compiler.lastBatchSections();
	}

	/** Durée des instantanés du dernier lot lancé (ns, thread de rendu). */
	public long lastSnapshotNanos() {
		return compiler.lastScheduleNanos();
	}
}
