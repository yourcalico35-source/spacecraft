package com.spacecraft.pressure;

import it.unimi.dsi.fastutil.longs.LongArrayList;
import it.unimi.dsi.fastutil.longs.LongList;
import it.unimi.dsi.fastutil.longs.LongLists;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.longs.LongSets;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

/**
 * Pièce : volume d'air d'un seul tenant (P7_DESIGN §5.1), en coordonnées de grille (monde, ou locales au vaisseau).
 * Créée par un recalcul de son {@link RoomManager}, jamais modifiée dans sa forme : un recalcul crée de nouvelles pièces.
 * Seuls son O2 et, quand le recalcul est impossible, son statut ({@link RoomStatus#PENDING}) évoluent.
 *
 * <p>Une pièce qui fuit n'indexe que les cases visitées par le parcours (jusqu'à la fuite, puis ses anciennes cases) : de
 * quoi la retrouver depuis une bouche et la recalculer quand un bloc voisin change.
 */
public final class Room {
	private static final AtomicInteger NEXT_ID = new AtomicInteger(1);
	private static final AtomicInteger NEXT_VERSION = new AtomicInteger(1);
	/** Échéance de recalcul d'une pièce propre. */
	static final long NOT_DIRTY = Long.MAX_VALUE;

	private final int id = NEXT_ID.getAndIncrement();
	private final LongOpenHashSet cells;
	private final long seed;
	private final LongList breaches;
	private final int minX;
	private final int minY;
	private final int minZ;
	private final int maxX;
	private final int maxY;
	private final int maxZ;
	private RoomStatus status;
	private final @Nullable LeakReason reason;
	private double oxygen;
	private int version = NEXT_VERSION.getAndIncrement();

	// Tenue par le gestionnaire.
	/** Tick du recalcul qui a créé la pièce. */
	long createdTick;
	/** Dernière demande d'une bouche (rétention). */
	long lastVentTick;
	/** Échéance du recalcul ({@link #NOT_DIRTY} si propre) ; jamais repoussée. */
	long dueTick = NOT_DIRTY;
	/** Prochaine revérification périodique. */
	long checkTick;
	/** Cases modifiées depuis le dernier calcul : graines prioritaires (une brèche y est trouvée en une ou deux lectures). */
	@Nullable LongOpenHashSet changedCells;
	/** Valeur du dernier enregistrement d'O2 écrit (NaN : aucun). */
	double recordedOxygen = Double.NaN;

	Room(LongOpenHashSet cells, RoomStatus status, @Nullable LeakReason reason, LongList breaches, double oxygen) {
		this.cells = cells;
		this.status = status;
		this.reason = reason;
		this.breaches = breaches.isEmpty() ? LongLists.EMPTY_LIST : new LongArrayList(breaches);
		this.oxygen = oxygen;
		long smallest = Long.MAX_VALUE;
		int x0 = Integer.MAX_VALUE;
		int y0 = Integer.MAX_VALUE;
		int z0 = Integer.MAX_VALUE;
		int x1 = Integer.MIN_VALUE;
		int y1 = Integer.MIN_VALUE;
		int z1 = Integer.MIN_VALUE;
		var iterator = cells.iterator();
		while (iterator.hasNext()) {
			long cell = iterator.nextLong();
			smallest = Math.min(smallest, cell);
			int x = BlockPos.getX(cell);
			int y = BlockPos.getY(cell);
			int z = BlockPos.getZ(cell);
			x0 = Math.min(x0, x);
			y0 = Math.min(y0, y);
			z0 = Math.min(z0, z);
			x1 = Math.max(x1, x);
			y1 = Math.max(y1, y);
			z1 = Math.max(z1, z);
		}
		this.seed = smallest;
		this.minX = x0;
		this.minY = y0;
		this.minZ = z0;
		this.maxX = x1;
		this.maxY = y1;
		this.maxZ = z1;
	}

	/** Identifiant d'exécution (affichage, superposition de débogage). */
	public int id() {
		return id;
	}

	/** Incrémentée à chaque changement visible (création, statut) : la superposition ne renvoie que ce qui a changé. */
	public int version() {
		return version;
	}

	/** Cases de la pièce (lecture seule). */
	public LongSet cells() {
		return LongSets.unmodifiable(cells);
	}

	public boolean contains(long cell) {
		return cells.contains(cell);
	}

	public int volume() {
		return cells.size();
	}

	public RoomStatus status() {
		return status;
	}

	public boolean isSealed() {
		return status == RoomStatus.SEALED;
	}

	/** Cause de la fuite (pièce qui fuit), sinon null. */
	public @Nullable LeakReason reason() {
		return reason;
	}

	/** Plus petite case ({@code BlockPos#asLong}) : clé de l'enregistrement de son O2. */
	public long seed() {
		return seed;
	}

	/** Couples (case intérieure, case extérieure) de la brèche trouvée (pièce qui fuit). */
	public LongList breaches() {
		return LongLists.unmodifiable(breaches);
	}

	/** O2 en litres. */
	public double oxygen() {
		return oxygen;
	}

	public double capacity() {
		return PressureSettings.capacity(cells.size());
	}

	/** Niveau d'O2 de 0 à 1 ; 0 pour une pièce qui fuit. */
	public float level() {
		if (status == RoomStatus.LEAKING || cells.isEmpty()) {
			return 0.0F;
		}
		return (float) Math.min(1.0, oxygen / capacity());
	}

	/** Air respirable : pièce étanche à {@link PressureSettings#breathableRoomLevel} ou plus. */
	public boolean breathable() {
		return status == RoomStatus.SEALED && level() >= PressureSettings.breathableRoomLevel;
	}

	/** Distance au carré (en blocs) du point de grille à la boîte de la pièce. */
	public double distanceToSqr(double x, double y, double z) {
		double dx = Math.max(0.0, Math.max(minX - x, x - (maxX + 1)));
		double dy = Math.max(0.0, Math.max(minY - y, y - (maxY + 1)));
		double dz = Math.max(0.0, Math.max(minZ - z, z - (maxZ + 1)));
		return dx * dx + dy * dy + dz * dz;
	}

	void setOxygen(double oxygen) {
		this.oxygen = oxygen;
	}

	void setStatus(RoomStatus status) {
		if (this.status != status) {
			this.status = status;
			version = NEXT_VERSION.getAndIncrement();
		}
	}

	boolean isDirty() {
		return dueTick != NOT_DIRTY;
	}

	/** Tick (temps du niveau, ou horloge du gestionnaire) du recalcul qui a créé la pièce. */
	public long createdTick() {
		return createdTick;
	}

	@Override
	public String toString() {
		return "Room#" + id + "[" + status + (reason != null ? "/" + reason : "") + ", " + cells.size() + " cases, "
			+ String.format(java.util.Locale.ROOT, "%.1f", oxygen) + " L]";
	}
}
