package com.spacecraft.client.camera;

import java.util.Arrays;
import net.minecraft.core.SectionPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;

/**
 * Terrain connu du client le long du recul de la caméra ({@code CAMERA_DESIGN.md}, « Terrain non chargé »). Un chunk que le client
 * n'a pas reçu se lit comme du vide ({@code Blocks.VOID_AIR}, hauteur {@code MOTION_BLOCKING} au plancher du monde, et
 * {@code ClientLevel#hasChunk} répond toujours vrai) : sans cette classe, un point voulu hors de la zone chargée passait pour « à
 * l'air libre » et la caméra d'un grand vaisseau sous terre se posait derrière la roche, d'où toutes les grottes se voient.
 *
 * <p>Un chunk n'est <b>dessiné</b> que si ses 8 voisins sont là aussi (même condition que {@code LevelExtractor} et que Sodium) : une
 * paroi de grotte reçue mais pas dessinée se traverse du regard comme un chunk absent. Dans une colonne non dessinée :
 * <ul>
 *   <li>dimension avec ciel ou plafond : la caméra ne passe qu'au-dessus de tout le terrain connu le long de son recul, et d'autant
 *       plus haut qu'elle s'éloigne de la zone dessinée ({@value #RISE} bloc par bloc) : juste au-dessus du sol, elle verrait la
 *       tranche du terrain, donc les grottes. Sous le plafond de roche du Nether, elle ne passe jamais ;</li>
 *   <li>espace (ni ciel ni plafond) : elle passe si le segment est libre (rien ne change dans le vide), et s'arrête au bord de la
 *       zone dessinée s'il traverse un astéroïde.</li>
 * </ul>
 *
 * <p>Deux lectures de la zone dessinée. <b>Exacte</b> : la colonne elle-même. <b>Stable</b> : la colonne resterait dessinée où que soit
 * le joueur dans son chunk, et que le serveur ait un chunk d'avance ou de retard sur lui ; son bord ne bouge pas par rapport au joueur,
 * alors que le bord exact saute de 16 blocs à chaque chunk franchi. La caméra vise le bord stable et ne dépasse jamais le bord exact.
 * Sans allocation.
 */
public final class DrawnTerrain {
	/** Pas (blocs) du relevé des hauteurs connues le long du recul. */
	private static final double HEIGHT_STEP = 2.0;
	/** Hauteur gagnée au-dessus du terrain connu par bloc parcouru hors de la zone dessinée stable (1 : 45°). */
	private static final double RISE = 1.0;
	/** Écart (chunks) entre le joueur et le centre de la zone reçue au-delà duquel ce centre ne le concerne pas (téléportation). */
	private static final int CENTER_LAG = 2;
	private static final double UNBOUNDED = Double.NEGATIVE_INFINITY;
	/** Côté (cases) de la mémoire de la zone stable : bien plus que le plus long recul. Puissance de deux. */
	private static final int GRID = 128;
	private static final byte UNREAD = 0;
	private static final byte DRAWN = 1;
	private static final byte ABSENT = 2;

	/**
	 * Centre de la zone de chunks envoyée par le serveur. Il a un chunk de retard sur un pilote (pose prédite, délai du réseau), et
	 * d'avance sur un passager (vaisseau affiché deux à trois ticks en retard).
	 */
	private static int centerX;
	private static int centerZ;

	// --- Repère de la zone stable, pour l'image ({@link #begin}) ---------------------------------------------
	private static double originX;
	private static double originZ;
	/** Chunks à lire autour d'une case du repère stable : voisins, position du joueur dans son chunk, écart au centre d'un chunk. */
	private static int lowX;
	private static int highX;
	private static int lowZ;
	private static int highZ;
	/** Cases du repère stable déjà lues ; oubliées à chaque tick ({@link #refresh}) et quand le repère change de chunk. */
	private static final byte[] CELLS = new byte[GRID * GRID];
	/** La zone stable contient le joueur ; sinon (tout charge encore autour de lui), la lecture exacte la remplace. */
	private static boolean stable;

	/** Hauteur du terrain connu relevée par le dernier {@link #reach} ; −∞ après un segment tout dessiné. */
	private static double knownHeight = UNBOUNDED;

	private DrawnTerrain() {
	}

	/** Le serveur a déplacé la zone de chunks envoyée (même lot de paquets que l'oubli des chunks quittés). */
	public static void center(int chunkX, int chunkZ) {
		centerX = chunkX;
		centerZ = chunkZ;
	}

	/** Tick client ou changement de niveau : des chunks ont pu arriver ou partir, la zone dessinée est à relire. */
	static void refresh() {
		Arrays.fill(CELLS, UNREAD);
	}

	/** Début d'image : position de l'œil du joueur. Vrai si son chunk est dessiné (sinon la zone dessinée n'est pas jugée). */
	static boolean begin(Level level, double eyeX, double eyeZ) {
		int chunkX = SectionPos.blockToSectionCoord(Mth.floor(eyeX));
		int chunkZ = SectionPos.blockToSectionCoord(Mth.floor(eyeZ));
		boolean follows = Math.abs(centerX - chunkX) <= CENTER_LAG && Math.abs(centerZ - chunkZ) <= CENTER_LAG;
		originX = eyeX;
		originZ = eyeZ;
		// Au moins les chunks de la case (deux par axe) et leurs voisins ; comptés depuis le centre envoyé, avec un chunk de marge.
		int fromX = Math.min(chunkX - 1, (follows ? centerX : chunkX) - 2);
		int toX = Math.max(chunkX + 2, (follows ? centerX : chunkX) + 3);
		int fromZ = Math.min(chunkZ - 1, (follows ? centerZ : chunkZ) - 2);
		int toZ = Math.max(chunkZ + 2, (follows ? centerZ : chunkZ) + 3);
		if (fromX != lowX || toX != highX || fromZ != lowZ || toZ != highZ) {
			lowX = fromX;
			highX = toX;
			lowZ = fromZ;
			highZ = toZ;
			refresh();
		}
		// Les quatre cases qui touchent l'œil.
		stable = stableCell(level, -1, -1) && stableCell(level, -1, 0) && stableCell(level, 0, -1) && stableCell(level, 0, 0);
		return stable || drawn(level, chunkX, chunkZ);
	}

	/** La case du repère stable reste-t-elle dessinée où que soit le joueur dans son chunk ? */
	private static boolean stableCell(Level level, int cellX, int cellZ) {
		int index = (cellX & GRID - 1) * GRID + (cellZ & GRID - 1);
		if (CELLS[index] == UNREAD) {
			CELLS[index] = received(level, cellX + lowX, cellX + highX, cellZ + lowZ, cellZ + highZ) ? DRAWN : ABSENT;
		}
		return CELLS[index] == DRAWN;
	}

	/** Le chunk et ses 8 voisins sont-ils reçus, donc dessinés ? */
	private static boolean drawn(Level level, int chunkX, int chunkZ) {
		return received(level, chunkX - 1, chunkX + 1, chunkZ - 1, chunkZ + 1);
	}

	static boolean drawnAt(Level level, double x, double z) {
		return drawn(level, SectionPos.blockToSectionCoord(Mth.floor(x)), SectionPos.blockToSectionCoord(Mth.floor(z)));
	}

	private static boolean received(Level level, int minX, int maxX, int minZ, int maxZ) {
		ChunkSource chunks = level.getChunkSource();
		for (int x = minX; x <= maxX; x++) {
			for (int z = minZ; z <= maxZ; z++) {
				if (chunks.getChunkNow(x, z) == null) {
					return false;
				}
			}
		}
		return true;
	}

	/** Hauteur du terrain connu du dernier relevé ({@link #reach}), à transmettre au segment suivant ; −∞ s'il était tout dessiné. */
	static double knownHeight() {
		return knownHeight;
	}

	/**
	 * Distance, le long de la droite (x, y, z) + (dx, dy, dz)·s (sens unitaire), jusqu'où la caméra reste dans un terrain dessiné ou
	 * assez haut au-dessus de tout le terrain connu ; {@code length} si rien ne l'arrête. {@code height} : hauteur connue avant ce
	 * segment (−∞ : aucune). {@code margin} : demi-côté de la sonde de la caméra. {@code obstructed} : le segment touche du terrain
	 * (espace). {@code steady} : bord stable et hauteur croissante (point voulu) ; sinon bord exact et simple dépassement du terrain
	 * connu (limite que la caméra ne franchit jamais). Parcours chunk par chunk ; en lecture stable, les cases sont comptées depuis
	 * l'œil du joueur. Les hauteurs ne sont relevées que si le segment sort de la zone dessinée.
	 */
	static double reach(Level level, double x, double y, double z, double dx, double dy, double dz, double length, double height, double margin,
		boolean obstructed, boolean steady) {
		knownHeight = UNBOUNDED;
		if (stable && beside(x, z) && beside(x + dx * length, z + dz * length)) {
			// Recul court (à pied, petit vaisseau) : dans les cases déjà lues au début de l'image.
			return length;
		}
		// Départ hors de la zone stable (vaisseau très long, distance d'affichage faible) : lecture exacte plutôt qu'un recul nul.
		boolean aligned = steady && stable
			&& stableCell(level, SectionPos.blockToSectionCoord(Mth.floor(x - originX)), SectionPos.blockToSectionCoord(Mth.floor(z - originZ)));
		double fromX = aligned ? x - originX : x;
		double fromZ = aligned ? z - originZ : z;
		int cellX = SectionPos.blockToSectionCoord(Mth.floor(fromX));
		int cellZ = SectionPos.blockToSectionCoord(Mth.floor(fromZ));
		int stepX = dx > 0.0 ? 1 : -1;
		int stepZ = dz > 0.0 ? 1 : -1;
		double nextX = dx == 0.0 ? Double.POSITIVE_INFINITY : (SectionPos.sectionToBlockCoord(stepX > 0 ? cellX + 1 : cellX) - fromX) / dx;
		double nextZ = dz == 0.0 ? Double.POSITIVE_INFINITY : (SectionPos.sectionToBlockCoord(stepZ > 0 ? cellZ + 1 : cellZ) - fromZ) / dz;
		double deltaX = dx == 0.0 ? Double.POSITIVE_INFINITY : 16.0 / Math.abs(dx);
		double deltaZ = dz == 0.0 ? Double.POSITIVE_INFINITY : 16.0 / Math.abs(dz);
		// Hauteur gagnée par bloc le long du segment, par rapport à la hauteur exigée hors de la zone dessinée.
		double rise = steady ? RISE * Math.sqrt(dx * dx + dz * dz) : 0.0;
		double left = -1.0;
		double entry = 0.0;
		while (entry < length) {
			double exit = Math.min(length, Math.min(nextX, nextZ));
			if (!(aligned ? stableCell(level, cellX, cellZ) : drawn(level, cellX, cellZ))) {
				if (left < 0.0) {
					left = entry;
					knownHeight = level.dimensionType().hasSkyLight() || level.dimensionType().hasCeiling()
						? Math.max(height, highestGround(level, x, z, dx, dz, length)) : obstructed ? Double.POSITIVE_INFINITY : UNBOUNDED;
				}
				double above = y - margin + dy * entry - knownHeight - rise * (entry - left);
				if (above < 0.0) {
					return entry;
				}
				if (above + (dy - rise) * (exit - entry) < 0.0) {
					return Math.min(exit, entry + above / (rise - dy));
				}
			}
			if (nextX <= nextZ) {
				cellX += stepX;
				nextX += deltaX;
			} else {
				cellZ += stepZ;
				nextZ += deltaZ;
			}
			entry = exit;
		}
		return length;
	}

	/** Le point est-il dans l'une des quatre cases du repère stable qui touchent l'œil ? */
	private static boolean beside(double x, double z) {
		return Math.abs(x - originX) < 16.0 && Math.abs(z - originZ) < 16.0;
	}

	/** Plus haute surface ({@code MOTION_BLOCKING}) des chunks reçus le long du segment, relevée tous les {@value #HEIGHT_STEP} blocs. */
	private static double highestGround(Level level, double x, double z, double dx, double dz, double length) {
		ChunkSource chunks = level.getChunkSource();
		Heightmap heights = null;
		int chunkX = Integer.MIN_VALUE;
		int chunkZ = Integer.MIN_VALUE;
		double highest = UNBOUNDED;
		int samples = Mth.ceil(length / HEIGHT_STEP);
		for (int i = 0; i <= samples; i++) {
			double s = Math.min(length, i * HEIGHT_STEP);
			int blockX = Mth.floor(x + dx * s);
			int blockZ = Mth.floor(z + dz * s);
			if (SectionPos.blockToSectionCoord(blockX) != chunkX || SectionPos.blockToSectionCoord(blockZ) != chunkZ) {
				chunkX = SectionPos.blockToSectionCoord(blockX);
				chunkZ = SectionPos.blockToSectionCoord(blockZ);
				LevelChunk chunk = chunks.getChunkNow(chunkX, chunkZ);
				heights = chunk == null ? null : chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.MOTION_BLOCKING);
			}
			if (heights != null) {
				highest = Math.max(highest, heights.getFirstAvailable(blockX & 15, blockZ & 15));
			}
		}
		return highest;
	}
}
