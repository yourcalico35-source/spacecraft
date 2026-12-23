package com.spacecraft.ship.light;

import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.ship.storage.ShipSection;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import it.unimi.dsi.fastutil.longs.LongIterable;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.function.Predicate;
import net.minecraft.core.Direction;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.phys.shapes.Shapes;
import org.jspecify.annotations.Nullable;

/**
 * Lumière de blocs interne d'un vaisseau (P8 lot F3, P8_DESIGN §9.4) : niveau 0 à 15 par case de la boîte des blocs élargie
 * d'une case (les faces extérieures lisent la case d'air voisine), calculé entièrement à partir des blocs du vaisseau, comme
 * le moteur de lumière de blocs vanilla ({@code BlockLightEngine}) :
 * <ul>
 *   <li>une case émettrice vaut {@code getLightEmission()} ;</li>
 *   <li>de A vers sa voisine B : {@code niveau(A) − max(1, atténuation(B))}, sauf si les formes d'occlusion des deux faces en
 *       contact se recouvrent ({@code Shapes.faceShapeOccludes}, dalles, escaliers…) ;</li>
 *   <li>hors du vaisseau, de l'air.</li>
 * </ul>
 * Le résultat ({@link Field}) est immuable : il est lu par les fils du maillage asynchrone. Calcul complet, en
 * O(cases éclairées), par niveaux décroissants (chaque case n'est fixée qu'une fois, à son niveau maximal).
 *
 * <p>Code commun sans dépendance au client (testé en JUnit) ; utilisé par le client seulement.
 */
public final class ShipLightEngine {
	/** Au-delà de ce nombre de cases (boîte élargie), la lumière interne est désactivée pour le vaisseau. */
	public static final int MAX_CELLS = 262_144;
	private static final Direction[] DIRECTIONS = Direction.values();
	private static final BlockState AIR = Blocks.AIR.defaultBlockState();
	private static final Predicate<BlockState> EMITS = state -> state.getLightEmission() > 0;

	private ShipLightEngine() {
	}

	/** Lumière de blocs d'une boîte de cases (coordonnées locales du vaisseau) ; 0 hors de la boîte. Immuable. */
	public static final class Field {
		/** Aucune lumière (vaisseau sans émetteur, vide, trop grand ou option désactivée). */
		public static final Field EMPTY = new Field(0, 0, 0, 0, 0, 0, null, 0);

		private final int minX;
		private final int minY;
		private final int minZ;
		private final int sizeX;
		private final int sizeY;
		private final int sizeZ;
		private final byte @Nullable [] levels;
		private final int litCells;

		private Field(int minX, int minY, int minZ, int sizeX, int sizeY, int sizeZ, byte @Nullable [] levels, int litCells) {
			this.minX = minX;
			this.minY = minY;
			this.minZ = minZ;
			this.sizeX = sizeX;
			this.sizeY = sizeY;
			this.sizeZ = sizeZ;
			this.levels = levels;
			this.litCells = litCells;
		}

		/** Niveau de lumière de blocs (0 à 15) de la case locale. */
		public int get(int x, int y, int z) {
			if (levels == null) {
				return 0;
			}
			int dx = x - minX;
			int dy = y - minY;
			int dz = z - minZ;
			if (dx < 0 || dy < 0 || dz < 0 || dx >= sizeX || dy >= sizeY || dz >= sizeZ) {
				return 0;
			}
			return levels[(dy * sizeZ + dz) * sizeX + dx];
		}

		/** Plus fort niveau de la case et de ses six voisines (une modification à cet endroit peut-elle changer la lumière ?). */
		public int maxAround(int x, int y, int z) {
			if (levels == null) {
				return 0;
			}
			int max = get(x, y, z);
			for (Direction direction : DIRECTIONS) {
				max = Math.max(max, get(x + direction.getStepX(), y + direction.getStepY(), z + direction.getStepZ()));
			}
			return max;
		}

		public boolean isEmpty() {
			return levels == null;
		}

		/** Nombre de cases éclairées (niveau ≥ 1). */
		public int litCells() {
			return litCells;
		}

		/** Mémoire du tableau des niveaux (octets). */
		public long memoryBytes() {
			return levels == null ? 0L : levels.length;
		}

		/** Boîte des cases (bornes incluses), ou null pour {@link #EMPTY}. */
		public @Nullable BoundingBox box() {
			return levels == null ? null : new BoundingBox(minX, minY, minZ, minX + sizeX - 1, minY + sizeY - 1, minZ + sizeZ - 1);
		}
	}

	/** Sections d'un vaisseau : le stockage vivant (thread qui le possède) ou des copies (instantané d'un autre thread). */
	public interface Sections {
		LongIterable keys();

		@Nullable ShipSection section(long key);

		static Sections of(ShipBlockStorage storage) {
			return new Sections() {
				@Override
				public LongIterable keys() {
					return storage.sectionKeys();
				}

				@Override
				public @Nullable ShipSection section(long key) {
					return storage.section(key);
				}
			};
		}

		static Sections of(Long2ObjectMap<ShipSection> sections) {
			return new Sections() {
				@Override
				public LongIterable keys() {
					return sections.keySet();
				}

				@Override
				public @Nullable ShipSection section(long key) {
					return sections.get(key);
				}
			};
		}
	}

	/** Calcule la lumière interne du stockage (thread du stockage : il ne doit pas être modifié pendant le calcul). */
	public static Field compute(ShipBlockStorage storage) {
		return compute(storage.bounds(), Sections.of(storage));
	}

	/** Le vaisseau contient-il peut-être un émetteur (lecture des palettes seulement) ? */
	public static boolean mayHaveEmitters(ShipBlockStorage storage) {
		LongIterator keys = storage.sectionKeys().iterator();
		while (keys.hasNext()) {
			ShipSection section = storage.section(keys.nextLong());
			if (section != null && section.maybeHas(EMITS)) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Calcule la lumière interne de sections dont {@code bounds} est la boîte des blocs (null : vaisseau vide). Pur : peut
	 * tourner sur un autre thread que celui du stockage si {@code sections} est un instantané.
	 */
	public static Field compute(@Nullable BoundingBox bounds, Sections sections) {
		if (bounds == null) {
			return Field.EMPTY;
		}
		int minX = bounds.minX() - 1;
		int minY = bounds.minY() - 1;
		int minZ = bounds.minZ() - 1;
		int sizeX = bounds.getXSpan() + 2;
		int sizeY = bounds.getYSpan() + 2;
		int sizeZ = bounds.getZSpan() + 2;
		long cells = (long) sizeX * sizeY * sizeZ;
		if (cells > MAX_CELLS) {
			return Field.EMPTY;
		}
		StateReader reader = new StateReader(sections);
		IntArrayList[] buckets = new IntArrayList[16];
		byte[] levels = null;
		// Émetteurs : section par section.
		LongIterator keys = sections.keys().iterator();
		while (keys.hasNext()) {
			long key = keys.nextLong();
			ShipSection section = sections.section(key);
			if (section == null || !section.maybeHas(EMITS)) {
				continue;
			}
			int ox = SectionPos.x(key) << 4;
			int oy = SectionPos.y(key) << 4;
			int oz = SectionPos.z(key) << 4;
			for (int y = 0; y < 16; y++) {
				for (int z = 0; z < 16; z++) {
					for (int x = 0; x < 16; x++) {
						BlockState state = section.get(x, y, z);
						int emission = state.isAir() ? 0 : state.getLightEmission();
						if (emission > 0) {
							if (levels == null) {
								levels = new byte[(int) cells];
							}
							int index = ((oy + y - minY) * sizeZ + (oz + z - minZ)) * sizeX + (ox + x - minX);
							if (emission > levels[index]) {
								levels[index] = (byte) emission;
								bucket(buckets, emission).add(index);
							}
						}
					}
				}
			}
		}
		if (levels == null) {
			return Field.EMPTY;
		}
		int lit = 0;
		int strideZ = sizeX;
		int strideY = sizeX * sizeZ;
		for (int level = 15; level >= 1; level--) {
			IntArrayList bucket = buckets[level];
			if (bucket == null) {
				continue;
			}
			// Une propagation baisse le niveau d'au moins 1 : elle n'ajoute qu'à des seaux inférieurs, pas à celui-ci.
			for (int i = 0; i < bucket.size(); i++) {
				int index = bucket.getInt(i);
				if (levels[index] != level) {
					continue;
				}
				lit++;
				if (level <= 1) {
					continue;
				}
				int dx = index % sizeX;
				int dz = (index / strideZ) % sizeZ;
				int dy = index / strideY;
				BlockState from = reader.get(minX + dx, minY + dy, minZ + dz);
				for (Direction direction : DIRECTIONS) {
					int nx = dx + direction.getStepX();
					int ny = dy + direction.getStepY();
					int nz = dz + direction.getStepZ();
					if (nx < 0 || ny < 0 || nz < 0 || nx >= sizeX || ny >= sizeY || nz >= sizeZ) {
						continue;
					}
					int neighbour = (ny * sizeZ + nz) * sizeX + nx;
					int current = levels[neighbour];
					if (level - 1 <= current) {
						continue;
					}
					BlockState to = reader.get(minX + nx, minY + ny, minZ + nz);
					int next = level - Math.max(1, to.getLightDampening());
					if (next > current && !shapeOccludes(from, to, direction)) {
						levels[neighbour] = (byte) next;
						bucket(buckets, next).add(neighbour);
					}
				}
			}
		}
		return new Field(minX, minY, minZ, sizeX, sizeY, sizeZ, levels, lit);
	}

	/**
	 * Sections dont le maillage dépend d'une case dont la lumière diffère entre {@code before} et {@code after} : la section
	 * de la case et celles des cases à une distance d'au plus 1 sur chaque axe (le lissage d'un sommet lit les cases voisines
	 * de la face et ses coins). Clés {@link SectionPos#asLong(int, int, int)} locales.
	 */
	public static LongSet changedSections(Field before, Field after) {
		LongOpenHashSet changed = new LongOpenHashSet();
		if (before == after || (before.isEmpty() && after.isEmpty())) {
			return changed;
		}
		BoundingBox box = union(before.box(), after.box());
		for (int y = box.minY(); y <= box.maxY(); y++) {
			for (int z = box.minZ(); z <= box.maxZ(); z++) {
				for (int x = box.minX(); x <= box.maxX(); x++) {
					if (before.get(x, y, z) != after.get(x, y, z)) {
						for (int sx = (x - 1) >> 4; sx <= (x + 1) >> 4; sx++) {
							for (int sy = (y - 1) >> 4; sy <= (y + 1) >> 4; sy++) {
								for (int sz = (z - 1) >> 4; sz <= (z + 1) >> 4; sz++) {
									changed.add(SectionPos.asLong(sx, sy, sz));
								}
							}
						}
					}
				}
			}
		}
		return changed;
	}

	private static BoundingBox union(@Nullable BoundingBox a, @Nullable BoundingBox b) {
		if (a == null) {
			return b;
		}
		if (b == null) {
			return a;
		}
		return new BoundingBox(Math.min(a.minX(), b.minX()), Math.min(a.minY(), b.minY()), Math.min(a.minZ(), b.minZ()),
			Math.max(a.maxX(), b.maxX()), Math.max(a.maxY(), b.maxY()), Math.max(a.maxZ(), b.maxZ()));
	}

	/** Règle vanilla ({@code LightEngine#shapeOccludes}) : faces en contact dont les formes d'occlusion se recouvrent. */
	private static boolean shapeOccludes(BlockState from, BlockState to, Direction direction) {
		if (from.isAir() && to.isAir()) {
			return false;
		}
		return Shapes.faceShapeOccludes(LightEngine.getOcclusionShape(from, direction), LightEngine.getOcclusionShape(to, direction.getOpposite()));
	}

	private static IntArrayList bucket(IntArrayList[] buckets, int level) {
		IntArrayList bucket = buckets[level];
		if (bucket == null) {
			bucket = new IntArrayList();
			buckets[level] = bucket;
		}
		return bucket;
	}

	/** Lecture des états avec la dernière section en cache (le parcours est local). */
	private static final class StateReader {
		private final Sections sections;
		private long lastKey = Long.MIN_VALUE;
		private @Nullable ShipSection lastSection;

		StateReader(Sections sections) {
			this.sections = sections;
		}

		BlockState get(int x, int y, int z) {
			long key = SectionPos.asLong(x >> 4, y >> 4, z >> 4);
			if (key != lastKey) {
				lastKey = key;
				lastSection = sections.section(key);
			}
			return lastSection == null ? AIR : lastSection.get(x & 15, y & 15, z & 15);
		}
	}
}
