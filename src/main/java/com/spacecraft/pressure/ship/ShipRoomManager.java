package com.spacecraft.pressure.ship;

import com.spacecraft.pressure.Airtightness;
import com.spacecraft.pressure.Blowout;
import com.spacecraft.pressure.Decompression;
import com.spacecraft.pressure.OxygenStore;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomManager;
import com.spacecraft.pressure.RoomSpace;
import com.spacecraft.pressure.RoomStatus;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.LocalMapping;
import com.spacecraft.ship.storage.ShipBlockStorage;
import it.unimi.dsi.fastutil.longs.Long2DoubleLinkedOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2DoubleMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongPredicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

/**
 * Pièces d'un vaisseau (serveur), en coordonnées locales (P7_DESIGN §5, §6.2). Recalculées en tête du tick du vaisseau,
 * invalidées par {@code ShipEntity#setBlockState}. Aucun enregistrement en cours de jeu : l'O2 est relu des pièces à chaque
 * sauvegarde de l'entité ({@link #snapshot}) et revient en dépôts au chargement ({@link #loadDeposits}) ; tous les blocs
 * étant présents, ces dépôts sont absorbés au premier passage.
 *
 * <p>Scission et fusion (P8, lot C) : {@link #splitOff} répartit l'O2 entre le vaisseau et la partie qui s'en détache,
 * {@link #mapSeeds} transporte l'O2 de l'absorbé dans le repère du survivant.
 */
public final class ShipRoomManager extends RoomManager {
	/** Portée (cases) de la recherche de parois autour d'un dépôt pas encore absorbé. */
	private static final int DEPOSIT_PROBE = 64;
	private static final Direction[] DIRECTIONS = Direction.values();

	private final ShipEntity ship;

	public ShipRoomManager(ShipEntity ship) {
		super(OxygenStore.NONE);
		this.ship = ship;
	}

	public ShipEntity ship() {
		return ship;
	}

	@Override
	protected RoomSpace openSpace() {
		return new ShipRoomSpace(ship.getStorage());
	}

	@Override
	protected RoomSpace openOldSpace() {
		return new ShipRoomSpace(ship.getStorage(), Airtightness::oldProfile);
	}

	@Override
	protected void applyBlowout(Decompression blowout) {
		Blowout.applyShip(ship, blowout);
	}

	/**
	 * O2 à sauvegarder : pièces étanches (ou en attente) qui en ont, plus les dépôts pas encore absorbés (une même graine est
	 * additionnée : relus, tous redeviennent des dépôts absorbés par la région qui les contient).
	 */
	public RoomOxygenList snapshot() {
		Long2DoubleLinkedOpenHashMap litres = new Long2DoubleLinkedOpenHashMap();
		for (Room room : rooms()) {
			if (room.status() != RoomStatus.LEAKING && room.oxygen() > EPSILON) {
				litres.addTo(room.seed(), room.oxygen());
			}
		}
		for (Long2DoubleMap.Entry deposit : deposits().long2DoubleEntrySet()) {
			litres.addTo(deposit.getLongKey(), deposit.getDoubleValue());
		}
		return toList(litres, this::isOldDeposit);
	}

	/** O2 relu de la sauvegarde : devient des dépôts. */
	public void loadDeposits(RoomOxygenList list) {
		for (RoomOxygenList.Entry entry : list.entries()) {
			putDeposit(entry.seed(), entry.litres(), entry.old());
		}
	}

	/** Répartition de l'O2 d'une scission : ce qui part avec la partie détachée, ce qui reste (graines locales inchangées). */
	public record OxygenSplit(RoomOxygenList moved, RoomOxygenList kept) {
		public double movedLitres() {
			return total(moved);
		}

		public double keptLitres() {
			return total(kept);
		}

		private static double total(RoomOxygenList list) {
			double sum = 0.0;
			for (RoomOxygenList.Entry entry : list.entries()) {
				sum += entry.litres();
			}
			return sum;
		}
	}

	/**
	 * Répartition de l'O2 avant une scission (P8_DESIGN §6.3, étape 3), sans rien modifier : pour chaque pièce étanche (ou en
	 * attente) qui a de l'O2, on compte ses parois (cases voisines occupées) dans la partie {@code piece} et dans le reste ;
	 * la majorité reçoit tout son O2, avec pour graine la plus petite de ses cases (à égalité, il reste). Un dépôt pas encore
	 * absorbé est attribué de même, d'après les premières parois rencontrées dans les six directions. Une pièce dont les
	 * parois se partagent fuira au recalcul d'un côté comme de l'autre (brèche : perte, comme en P7). Le repère local étant
	 * conservé, les graines restent valides dans le morceau ; un dépôt d'avant la 0.4.0 y reste à partager.
	 */
	public OxygenSplit splitOff(LongSet piece) {
		ShipBlockStorage storage = ship.getStorage();
		Long2DoubleLinkedOpenHashMap moved = new Long2DoubleLinkedOpenHashMap();
		Long2DoubleLinkedOpenHashMap kept = new Long2DoubleLinkedOpenHashMap();
		for (Room room : rooms()) {
			if (room.status() == RoomStatus.LEAKING || room.oxygen() <= EPSILON) {
				continue;
			}
			int inPiece = 0;
			int inRest = 0;
			long seed = Long.MAX_VALUE;
			for (LongIterator it = room.cells().iterator(); it.hasNext(); ) {
				long cell = it.nextLong();
				seed = Math.min(seed, cell);
				for (Direction direction : DIRECTIONS) {
					long neighbor = BlockPos.offset(cell, direction);
					if (room.contains(neighbor) || !occupied(storage, neighbor)) {
						continue;
					}
					if (piece.contains(neighbor)) {
						inPiece++;
					} else {
						inRest++;
					}
				}
			}
			(inPiece > inRest ? moved : kept).addTo(seed, room.oxygen());
		}
		for (Long2DoubleMap.Entry deposit : deposits().long2DoubleEntrySet()) {
			long seed = deposit.getLongKey();
			int inPiece = 0;
			int inRest = 0;
			for (Direction direction : DIRECTIONS) {
				long cell = seed;
				for (int step = 0; step < DEPOSIT_PROBE; step++) {
					cell = BlockPos.offset(cell, direction);
					if (occupied(storage, cell)) {
						if (piece.contains(cell)) {
							inPiece++;
						} else {
							inRest++;
						}
						break;
					}
				}
			}
			(inPiece > inRest ? moved : kept).addTo(seed, deposit.getDoubleValue());
		}
		return new OxygenSplit(toList(moved, this::isOldDeposit), toList(kept, this::isOldDeposit));
	}

	/** O2 d'un vaisseau absorbé (fusion) ramené dans le repère du survivant : graines transformées par {@code mapping}. */
	public static RoomOxygenList mapSeeds(RoomOxygenList list, LocalMapping mapping) {
		if (list.isEmpty() || mapping.isIdentity()) {
			return list;
		}
		Long2DoubleLinkedOpenHashMap litres = new Long2DoubleLinkedOpenHashMap();
		LongOpenHashSet old = new LongOpenHashSet();
		for (RoomOxygenList.Entry entry : list.entries()) {
			long seed = mapping.apply(entry.seed());
			litres.addTo(seed, entry.litres());
			if (entry.old()) {
				old.add(seed);
			}
		}
		return toList(litres, old::contains);
	}

	private static boolean occupied(ShipBlockStorage storage, long pos) {
		return !storage.getBlockState(BlockPos.getX(pos), BlockPos.getY(pos), BlockPos.getZ(pos)).isAir();
	}

	/** @param old graines dont l'O2 vient d'une sauvegarde d'avant la 0.4.0 et attend son partage */
	private static RoomOxygenList toList(Long2DoubleLinkedOpenHashMap litres, LongPredicate old) {
		if (litres.isEmpty()) {
			return RoomOxygenList.EMPTY;
		}
		List<RoomOxygenList.Entry> entries = new ArrayList<>(litres.size());
		for (Long2DoubleMap.Entry entry : litres.long2DoubleEntrySet()) {
			entries.add(new RoomOxygenList.Entry(entry.getLongKey(), entry.getDoubleValue(), old.test(entry.getLongKey())));
		}
		return new RoomOxygenList(List.copyOf(entries));
	}
}
