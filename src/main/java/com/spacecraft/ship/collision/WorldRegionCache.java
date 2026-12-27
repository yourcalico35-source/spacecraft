package com.spacecraft.ship.collision;

import java.util.ArrayDeque;
import java.util.Arrays;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.BitStorage;
import net.minecraft.util.Mth;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import org.jspecify.annotations.Nullable;

/**
 * Cache, pour un tick, des boîtes de collision du monde dans la zone balayée par un corps (P8 lot A, performances) : relu une fois
 * en début de tick, il remplace les lectures du monde (chunk, section, palette, forme) des sous-pas par une lecture de bit, et
 * répond vite à « y a-t-il un bloc du monde dans cette boîte ? » : la phase étroite écarte ainsi les briques de coque et les
 * échantillons loin du monde.
 *
 * <p><b>Masques de bits.</b> Une rangée de cases le long de x tient dans un ou quelques {@code long}, alignés sur les sections 16³ du
 * monde : un masque des cases occupées (au moins une boîte) et un masque des cubes pleins. Les autres cases à boîtes (dalles,
 * escaliers…) sont dans une liste ({@link Buffers#listed}). Une section est décodée d'un coup depuis son stockage et sa palette
 * ({@link #readSection}) ; une section vide, ou dont aucun état n'a de collision, ne coûte presque rien.
 *
 * <p>Hors de la zone, les lectures retombent sur le monde, et les questions d'occupation répondent « peut-être » (vrai).
 * Activé seulement si la zone est assez petite ({@link #MAX_VOLUME}, {@link #MAX_WORDS}). Rien n'est gardé d'un tick à l'autre : les
 * tampons sont prêtés par le fil le temps du tick ({@link #clear} les rend), un corps endormi n'en a aucun.
 */
final class WorldRegionCache implements ShapeSource {
	/** Volume maximal de la zone mise en cache (cases) ; au-delà, lecture directe du monde. */
	static final int MAX_VOLUME = 1 << 20;
	/**
	 * Taille maximale d'un masque ({@code long}), pour une zone très étroite en x dont les rangées seraient presque vides : au plus
	 * 256 Ko par masque, donc 1,5 Mo pour les tampons d'un corps (quatre masques et {@link Buffers#listStarts}), sans la liste.
	 */
	static final int MAX_WORDS = 1 << 15;
	/** Tampons gardés par fil entre deux ticks : 7 Mo au pire, quelques dizaines de Ko chacun pour des vaisseaux moyens. */
	private static final int SPARES = 4;
	/** Liste de boîtes la plus longue gardée entre deux ticks (256 Ko) : au-delà (zone immense de dalles), elle est oubliée. */
	private static final int MAX_SPARE_LIST = 1 << 16;
	private static final ThreadLocal<ArrayDeque<Buffers>> SPARE_BUFFERS = ThreadLocal.withInitial(ArrayDeque::new);

	private static final ShapeSource NOWHERE = (x, y, z) -> BlockBoxes.EMPTY;

	/** Identifiants d'une palette locale (8 bits au plus) ; au-delà, palette globale : section lue case par case. */
	private static final int MAX_PALETTE = 256;
	/** Contenu d'une case d'après son état : bit 0 pour un cube plein, bit 16 pour tout ce qui demande à être regardé de près. */
	private static final int KIND_EMPTY = 0;
	private static final int KIND_FULL = 1;
	private static final int KIND_OTHER = 1 << 16;
	/** Les seize cases d'une rangée de section. */
	private static final int LANE = 0xFFFF;
	private static final Direction[] DIRECTIONS = Direction.values();

	/** Tampons d'une zone. Les tableaux ne sont valables que pour les rangées de la zone en cours. */
	private static final class Buffers {
		/** Cases qui ont au moins une boîte, un bit par case (rangées le long de x). */
		long[] occupied = new long[0];
		/** Cubes pleins ({@link BlockBoxes#FULL}). */
		long[] full = new long[0];
		/** Cases dont une des 27 cases voisines, elle comprise, est occupée ; rempli à la première question. */
		long[] around = new long[0];
		/** Cases dont les boîtes sont dans {@link #list} : ni vides, ni pleines (ou d'un chunk indisponible). */
		long[] listed = new long[0];
		/** Place dans {@link #list} de la première case listée de chaque rangée de section (16 cases). */
		int[] listStarts = new int[0];
		BlockBoxes[] list = new BlockBoxes[64];
		/** Palette de la section en cours de lecture : contenu et boîtes par identifiant (null : à demander au monde, case par case). */
		final int[] kinds = new int[MAX_PALETTE];
		final @Nullable BlockBoxes[] shapes = new BlockBoxes[MAX_PALETTE];
	}

	private ShapeSource world = NOWHERE;
	private boolean active;
	private int minX, minY, minZ;
	private int maxX, maxY, maxZ;
	private int sizeY, sizeZ;
	/** Première case des rangées : {@link #minX} ramené au début de sa section. */
	private int originX;
	/** Nombre de {@code long} par rangée. */
	private int words;
	private @Nullable Buffers buffers;
	/** Étages qui ont des cases occupées (bornes incluses ; {@code lowY > highY} s'il n'y en a pas). */
	private int lowY, highY;
	private int listSize;
	private boolean aroundReady;

	boolean active() {
		return active;
	}

	/** Oublie la zone et rend ses tampons. */
	void clear() {
		active = false;
		world = NOWHERE;
		Buffers used = buffers;
		if (used != null) {
			buffers = null;
			ArrayDeque<Buffers> spares = SPARE_BUFFERS.get();
			if (spares.size() < SPARES) {
				if (used.list.length > MAX_SPARE_LIST) {
					used.list = new BlockBoxes[64];
				}
				spares.push(used);
			}
		}
	}

	/**
	 * Relit la zone {@code [min, max]} (bornes incluses), dont toutes les colonnes sont disponibles ; faux (cache inactif)
	 * si elle dépasse {@link #MAX_VOLUME} ou {@link #MAX_WORDS}.
	 */
	boolean fill(CollisionWorld world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ) {
		clear();
		this.world = world;
		long volume = (long) (maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1);
		if (volume > MAX_VOLUME || volume <= 0) {
			return false;
		}
		originX = minX & ~15;
		words = (maxX - originX >> 6) + 1;
		sizeY = maxY - minY + 1;
		sizeZ = maxZ - minZ + 1;
		if ((long) sizeY * sizeZ * words > MAX_WORDS) {
			return false;
		}
		this.minX = minX;
		this.minY = minY;
		this.minZ = minZ;
		this.maxX = maxX;
		this.maxY = maxY;
		this.maxZ = maxZ;
		lowY = Integer.MAX_VALUE;
		highY = Integer.MIN_VALUE;
		listSize = 0;
		aroundReady = false;
		Buffers spare = SPARE_BUFFERS.get().poll();
		buffers = spare != null ? spare : new Buffers();
		int size = sizeY * sizeZ * words;
		buffers.occupied = cleared(buffers.occupied, size);
		buffers.full = cleared(buffers.full, size);
		// Par section 16³ du monde : une section vide (cas courant) ne coûte aucune lecture de bloc.
		for (int sx = minX >> 4; sx <= maxX >> 4; sx++) {
			for (int sy = minY >> 4; sy <= maxY >> 4; sy++) {
				for (int sz = minZ >> 4; sz <= maxZ >> 4; sz++) {
					int x0 = Math.max(minX, sx << 4);
					int y0 = Math.max(minY, sy << 4);
					int z0 = Math.max(minZ, sz << 4);
					int x1 = Math.min(maxX, (sx << 4) + 15);
					int y1 = Math.min(maxY, (sy << 4) + 15);
					int z1 = Math.min(maxZ, (sz << 4) + 15);
					if (world.scan(x0, y0, z0, x1, y1, z1) == CollisionWorld.Region.EMPTY) {
						continue;
					}
					PalettedContainer<BlockState> states = world.statesAt(x0, y0, z0);
					if (states == null || !readSection(world, states, x0, y0, z0, x1, y1, z1)) {
						readCells(world, x0, y0, z0, x1, y1, z1);
					}
				}
			}
		}
		active = true;
		return true;
	}

	private static long[] cleared(long[] array, int size) {
		if (array.length < size) {
			return new long[size];
		}
		Arrays.fill(array, 0, size, 0L);
		return array;
	}

	// --- Lecture du monde ----------------------------------------------------------------------

	/** Relit une partie d'une seule section case par case (monde synthétique, chunk indisponible, palette globale, petite tranche). */
	private void readCells(CollisionWorld world, int x0, int y0, int z0, int x1, int y1, int z1) {
		int cells = lane(x0, x1);
		for (int y = y0; y <= y1; y++) {
			for (int z = z0; z <= z1; z++) {
				putCells(world, x0 & ~15, y, z, cells, null, 0);
			}
		}
	}

	/**
	 * Relit une partie d'une seule section depuis son stockage et sa palette : chaque état de la palette est classé une fois (vide,
	 * plein, autre), puis les rangées de seize cases deviennent des bits. Un état à forme dynamique (bambou, stalactite, boîte de
	 * Shulker : la forme dépend de la position ou du monde) n'a pas d'entrée dans la table : le monde donne ses boîtes, case par case.
	 *
	 * @return faux si la section doit être lue case par case (palette globale, stockage inconnu, moins de cases que d'états)
	 */
	private boolean readSection(CollisionWorld world, PalettedContainer<BlockState> states, int x0, int y0, int z0, int x1, int y1, int z1) {
		Object data = SectionStates.data(states);
		if (data == null) {
			return false;
		}
		BitStorage storage = SectionStates.storage(data);
		Palette<BlockState> palette = SectionStates.palette(data);
		int bits = storage.getBits();
		int ids = 1 << bits;
		if (ids > MAX_PALETTE) {
			// Palette globale : cas normal d'une section très variée.
			return false;
		}
		if (bits > 0 && storage.getClass() != SimpleBitStorage.class) {
			SectionStates.warnUnknownStorage(storage);
			return false;
		}
		int[] kinds = buffers.kinds;
		@Nullable BlockBoxes[] shapes = buffers.shapes;
		int known = Math.min(ids, palette.getSize());
		if ((x1 - x0 + 1) * (y1 - y0 + 1) * (z1 - z0 + 1) < known) {
			// Quelques cases d'une section très variée (petit engin dans une base) : classer un état coûte autant que lire une case (mesuré).
			return false;
		}
		int any = 0;
		int all = KIND_FULL;
		for (int id = 0; id < known; id++) {
			BlockState state = palette.valueFor(id);
			BlockBoxes boxes = state.isAir() ? BlockBoxes.EMPTY : state.getBlock().hasDynamicShape() ? null : BlockBoxes.of(state, BlockPos.ZERO);
			int kind = boxes == BlockBoxes.EMPTY ? KIND_EMPTY : boxes == BlockBoxes.FULL ? KIND_FULL : KIND_OTHER;
			kinds[id] = kind;
			shapes[id] = boxes;
			any |= kind;
			all &= kind;
		}
		if (any == KIND_EMPTY) {
			return true;
		}
		for (int id = known; id < ids; id++) {
			// Identifiant sans état (section corrompue) : le monde répond, ou échoue, comme il le ferait pour une seule case.
			kinds[id] = KIND_OTHER;
			shapes[id] = null;
		}
		int cells = lane(x0, x1);
		int base = x0 & ~15;
		if (all == KIND_FULL || bits == 0) {
			for (int y = y0; y <= y1; y++) {
				for (int z = z0; z <= z1; z++) {
					if (all == KIND_FULL) {
						put(base, y, z, cells, cells, 0, 0);
					} else {
						putCells(world, base, y, z, cells, storage, 0);
					}
				}
			}
			return true;
		}
		long[] raw = storage.getRaw();
		int perLong = 64 / bits;
		long mask = (1L << bits) - 1L;
		boolean repeatable = false;
		long lastWord = 0L;
		int lastRow = 0;
		for (int y = y0; y <= y1; y++) {
			for (int z = z0; z <= z1; z++) {
				int first = ((y & 15) << 4 | z & 15) << 4;
				int index = first / perLong;
				int skipped = first - index * perLong;
				long word = raw[index] >>> skipped * bits;
				int row = 0;
				if (perLong == 16) {
					// Un long par rangée (seize états au plus) : la rangée précédente est souvent la même (terrain en couches).
					if (repeatable && word == lastWord) {
						row = lastRow;
					} else {
						repeatable = true;
						lastWord = word;
						for (int x = 0; x < 16; x++) {
							row |= kinds[(int) (word & 15L)] << x;
							word >>>= 4;
						}
						lastRow = row;
					}
				} else {
					int left = perLong - skipped;
					for (int x = 0; x < 16; x++) {
						if (left == 0) {
							word = raw[++index];
							left = perLong;
						}
						row |= kinds[(int) (word & mask)] << x;
						word >>>= bits;
						left--;
					}
				}
				int full = row & cells;
				int others = row >>> 16 & cells;
				if (others != 0) {
					putCells(world, base, y, z, others, storage, full);
				} else if (full != 0) {
					put(base, y, z, full, full, 0, 0);
				}
			}
		}
		return true;
	}

	/**
	 * Range les cases {@code cells} (un bit par case) d'une rangée de section qui demandent leurs boîtes une à une : celles de la palette
	 * classée si {@code storage} n'est pas null, sinon celles que donne le monde. {@code full} : cubes pleins déjà connus de la rangée.
	 */
	private void putCells(CollisionWorld world, int base, int y, int z, int cells, @Nullable BitStorage storage, int full) {
		Buffers buffers = this.buffers;
		int start = listSize;
		int occupied = full;
		int listed = 0;
		for (int left = cells; left != 0; left &= left - 1) {
			int x = Integer.numberOfTrailingZeros(left);
			BlockBoxes boxes = storage == null ? null : buffers.shapes[storage.get(((y & 15) << 4 | z & 15) << 4 | x)];
			if (boxes == null) {
				boxes = world.boxesAt(base + x, y, z);
			}
			if (boxes == BlockBoxes.EMPTY) {
				continue;
			}
			int bit = 1 << x;
			if (!boxes.isEmpty()) {
				occupied |= bit;
			}
			if (boxes.isFull()) {
				full |= bit;
				continue;
			}
			listed |= bit;
			if (listSize == buffers.list.length) {
				buffers.list = Arrays.copyOf(buffers.list, listSize * 2);
			}
			buffers.list[listSize++] = boxes;
		}
		put(base, y, z, occupied, full, listed, start);
	}

	/** Écrit une rangée de section dans les masques. {@code start} : place dans la liste de la première de ses cases listées. */
	private void put(int base, int y, int z, int occupied, int full, int listed, int start) {
		int lane = base - originX >> 4;
		int at = ((y - minY) * sizeZ + z - minZ) * words + (lane >> 2);
		int shift = (lane & 3) << 4;
		if (occupied != 0) {
			buffers.occupied[at] |= (long) occupied << shift;
			buffers.full[at] |= (long) full << shift;
			lowY = Math.min(lowY, y);
			highY = Math.max(highY, y);
		}
		if (listed != 0) {
			if (start == 0) {
				// Première case listée de la zone : les tampons de la liste ne sont préparés que s'ils servent.
				int size = sizeY * sizeZ * words;
				buffers.listed = cleared(buffers.listed, size);
				if (buffers.listStarts.length < size * 4) {
					buffers.listStarts = new int[size * 4];
				}
			}
			buffers.listed[at] |= (long) listed << shift;
			buffers.listStarts[at * 4 + (lane & 3)] = start;
		}
	}

	/** Bits des cases {@code [x0, x1]} d'une même rangée de section. */
	private static int lane(int x0, int x1) {
		return LANE >>> 15 - (x1 & 15) & LANE << (x0 & 15);
	}

	// --- Questions -----------------------------------------------------------------------------

	@Override
	public BlockBoxes boxesAt(int x, int y, int z) {
		if (active && x >= minX && y >= minY && z >= minZ && x <= maxX && y <= maxY && z <= maxZ) {
			int cell = x - originX;
			int at = ((y - minY) * sizeZ + z - minZ) * words + (cell >> 6);
			Buffers buffers = this.buffers;
			long bit = 1L << cell;
			if ((buffers.full[at] & bit) != 0L) {
				return BlockBoxes.FULL;
			}
			if (listSize == 0 || (buffers.listed[at] & bit) == 0L) {
				return BlockBoxes.EMPTY;
			}
			int lane = cell >> 4 & 3;
			int before = (int) (buffers.listed[at] >>> (lane << 4)) & (1 << (cell & 15)) - 1;
			return buffers.list[buffers.listStarts[at * 4 + lane] + Integer.bitCount(before)];
		}
		return world.boxesAt(x, y, z);
	}

	/**
	 * Surface d'un bloc pour les roues : lue dans le monde du tick (rien n'est mis en cache : une lecture par roue et par
	 * sous-pas, que les contacts de coque ne font jamais) ; neutre hors d'un tick.
	 */
	CollisionWorld.Surface surfaceAt(int x, int y, int z) {
		return world instanceof CollisionWorld collisionWorld ? collisionWorld.surfaceAt(x, y, z) : CollisionWorld.Surface.NEUTRAL;
	}

	/**
	 * Vrai si une case non vide du monde peut se trouver dans la boîte de cases {@code [min, max]} : exact dans la zone,
	 * prudent (vrai) si la boîte en déborde ou si le cache est inactif.
	 */
	boolean anyBlocks(int x0, int y0, int z0, int x1, int y1, int z1) {
		if (!active) {
			return true;
		}
		if (x0 < minX || y0 < minY || z0 < minZ || x1 > maxX || y1 > maxY || z1 > maxZ) {
			return true;
		}
		if (x0 > x1 || y0 > y1 || z0 > z1) {
			return false;
		}
		long[] occupied = buffers.occupied;
		int firstWord = x0 - originX >> 6;
		int lastWord = x1 - originX >> 6;
		long firstMask = -1L << x0 - originX;
		long lastMask = -1L >>> ~(x1 - originX);
		int top = Math.min(y1, highY);
		for (int y = Math.max(y0, lowY); y <= top; y++) {
			int row = ((y - minY) * sizeZ + z0 - minZ) * words;
			for (int z = z0; z <= z1; z++, row += words) {
				if (firstWord == lastWord) {
					if ((occupied[row + firstWord] & firstMask & lastMask) != 0L) {
						return true;
					}
					continue;
				}
				if ((occupied[row + firstWord] & firstMask) != 0L || (occupied[row + lastWord] & lastMask) != 0L) {
					return true;
				}
				for (int word = firstWord + 1; word < lastWord; word++) {
					if (occupied[row + word] != 0L) {
						return true;
					}
				}
			}
		}
		return false;
	}

	/** Même question pour une boîte continue (coordonnées monde). */
	boolean anyBlocks(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
		return anyBlocks(Mth.floor(minX), Mth.floor(minY), Mth.floor(minZ), Mth.floor(maxX), Mth.floor(maxY), Mth.floor(maxZ));
	}

	/**
	 * Vrai si une case non vide peut se trouver parmi les 27 cases autour de la case {@code (x, y, z)} : même réponse que
	 * {@link #anyBlocks(int, int, int, int, int, int)} pour ces 27 cases, en une lecture (question posée par échantillon de coque).
	 */
	boolean anyBlocksAround(int x, int y, int z) {
		if (!active || x <= minX || y <= minY || z <= minZ || x >= maxX || y >= maxY || z >= maxZ) {
			return true;
		}
		if (y < lowY - 1 || y > highY + 1) {
			return false;
		}
		if (!aroundReady) {
			buildAround();
		}
		int cell = x - originX;
		return (buffers.around[((y - minY) * sizeZ + z - minZ) * words + (cell >> 6)] >>> cell & 1L) != 0L;
	}

	/** Masque des 27 cases voisines, pour l'intérieur de la zone et les étages à portée d'une case occupée (les autres n'y sont pas lus). */
	private void buildAround() {
		int size = sizeY * sizeZ * words;
		if (buffers.around.length < size) {
			buffers.around = new long[size];
		}
		long[] around = buffers.around;
		long[] occupied = buffers.occupied;
		int plane = sizeZ * words;
		int top = Math.min(highY + 1, maxY - 1) - minY;
		for (int j = Math.max(lowY - 1, minY + 1) - minY; j <= top; j++) {
			for (int k = 1; k < sizeZ - 1; k++) {
				int at = (j * sizeZ + k) * words;
				long previous = 0L;
				long current = column(occupied, at, plane);
				for (int word = 0; word < words; word++) {
					long next = word + 1 < words ? column(occupied, at + word + 1, plane) : 0L;
					around[at + word] = current | current << 1 | current >>> 1 | previous >>> 63 | next << 63;
					previous = current;
					current = next;
				}
			}
		}
		aroundReady = true;
	}

	/** Réunion des neuf rangées autour d'une rangée (étages et rangées voisins). */
	private long column(long[] mask, int at, int plane) {
		int below = at - plane;
		int above = at + plane;
		return mask[below - words] | mask[below] | mask[below + words] | mask[at - words] | mask[at] | mask[at + words]
			| mask[above - words] | mask[above] | mask[above + words];
	}

	/**
	 * Cases d'une coupe de section (bornes incluses, dans la zone) qui peuvent avoir une arête convexe : les cases occupées, sauf les
	 * cubes pleins dont les faces libres sont toutes sur un même axe (une arête convexe demande deux faces libres qui se touchent) :
	 * intérieur de la roche, sol plat. Une voisine hors de la zone compte pour libre : la case est gardée, à l'appelant de vérifier.
	 *
	 * @param columns 256 cases à zéro, remplies à l'indice {@code (x & 15) << 4 | y & 15} par les {@code z & 15} trouvés (un bit chacun)
	 * @return faux si la coupe n'en a aucune ({@code columns} intact)
	 */
	boolean edgeCandidates(int x0, int y0, int z0, int x1, int y1, int z1, int[] columns) {
		long[] occupied = buffers.occupied;
		long[] full = buffers.full;
		int plane = sizeZ * words;
		int lane = (x0 & ~15) - originX >> 4;
		int word = lane >> 2;
		int shift = (lane & 3) << 4;
		long cells = (long) lane(x0, x1) << shift;
		boolean any = false;
		int top = Math.min(y1, highY);
		for (int y = Math.max(y0, lowY); y <= top; y++) {
			for (int z = z0; z <= z1; z++) {
				int at = ((y - minY) * sizeZ + z - minZ) * words + word;
				long here = occupied[at] & cells;
				if (here == 0L) {
					continue;
				}
				long solid = full[at];
				long west = solid << 1 | (word > 0 ? full[at - 1] >>> 63 : 0L);
				long east = solid >>> 1 | (word + 1 < words ? full[at + 1] << 63 : 0L);
				long freeX = ~(west & east);
				long freeY = y > minY && y < maxY ? ~(full[at - plane] & full[at + plane]) : -1L;
				long freeZ = z > minZ && z < maxZ ? ~(full[at - words] & full[at + words]) : -1L;
				long found = here & (~solid | freeX & freeY | freeX & freeZ | freeY & freeZ);
				for (int left = (int) (found >>> shift) & LANE; left != 0; left &= left - 1) {
					columns[Integer.numberOfTrailingZeros(left) << 4 | y & 15] |= 1 << (z & 15);
					any = true;
				}
			}
		}
		return any;
	}

	/** Voisins pleins d'une case de la zone, un bit par ordinal de {@link Direction}. */
	int fullNeighbors(int x, int y, int z) {
		if (x <= minX || y <= minY || z <= minZ || x >= maxX || y >= maxY || z >= maxZ) {
			int neighbors = 0;
			for (Direction direction : DIRECTIONS) {
				if (boxesAt(x + direction.getStepX(), y + direction.getStepY(), z + direction.getStepZ()).isFull()) {
					neighbors |= 1 << direction.ordinal();
				}
			}
			return neighbors;
		}
		long[] full = buffers.full;
		int cell = x - originX;
		int row = ((y - minY) * sizeZ + z - minZ) * words;
		int at = row + (cell >> 6);
		int plane = sizeZ * words;
		// Ordre de Direction : bas, haut, nord (−z), sud (+z), ouest (−x), est (+x).
		return bit(full[at - plane], cell) | bit(full[at + plane], cell) << 1 | bit(full[at - words], cell) << 2 | bit(full[at + words], cell) << 3
			| bit(full[row + (cell - 1 >> 6)], cell - 1) << 4 | bit(full[row + (cell + 1 >> 6)], cell + 1) << 5;
	}

	private static int bit(long mask, int cell) {
		return (int) (mask >>> cell) & 1;
	}
}
