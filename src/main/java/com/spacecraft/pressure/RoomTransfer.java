package com.spacecraft.pressure;

import com.spacecraft.pressure.ship.RoomOxygenList;
import com.spacecraft.pressure.ship.ShipRoomManager;
import com.spacecraft.pressure.world.WorldRoomManager;
import com.spacecraft.ship.ShipEntity;
import it.unimi.dsi.fastutil.longs.Long2DoubleMap;
import it.unimi.dsi.fastutil.longs.LongIterator;
import it.unimi.dsi.fastutil.longs.LongSet;
import it.unimi.dsi.fastutil.objects.ReferenceLinkedOpenHashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.function.UnaryOperator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Transfert de l'O2 des pièces entre le monde et un vaisseau (P7_DESIGN §16, étape 11), sans perte ni souffle.
 *
 * <ul>
 *   <li><b>Assemblage</b> : une pièce étanche du monde est transférée si elle est entièrement fermée par les blocs assemblés
 *       (chaque case voisine hors de la pièce est assemblée, et chaque case de la pièce est de l'air, un bloc assemblé ou un
 *       bloc sans face étanche, qui ne fermait rien). Son O2 devient un dépôt du vaisseau (graine locale), absorbé par la pièce
 *       de bord au premier passage ; la pièce du monde est vidée avant son recalcul, si bien que la disparition de ses parois
 *       ne souffle rien. Une pièce dont une paroi reste dans le monde n'est pas transférée : la retirer est une brèche.</li>
 *   <li><b>Désassemblage</b> : l'O2 des pièces de bord (et les dépôts pas encore absorbés) devient des dépôts du monde aux cases
 *       correspondantes de la pose redressée ; une case qui serait une paroi dans le monde (bloc du monde dans l'air de la
 *       pièce) est remplacée par une autre case de la pièce.</li>
 * </ul>
 * Le partage d'une pièce entre le monde et un vaisseau à quai (pièce « mixte ») n'existe pas : voir P7_DESIGN §22.4.
 */
public final class RoomTransfer {
	private static final Direction[] DIRECTIONS = Direction.values();

	private RoomTransfer() {
	}

	/** Pièces du monde à transférer et leur O2, graines locales au futur vaisseau. */
	public record Assembly(List<Room> worldRooms, RoomOxygenList oxygen) {
		public static final Assembly NONE = new Assembly(List.of(), RoomOxygenList.EMPTY);

		public boolean isEmpty() {
			return worldRooms.isEmpty();
		}

		public double litres() {
			double sum = 0.0;
			for (RoomOxygenList.Entry entry : oxygen.entries()) {
				sum += entry.litres();
			}
			return sum;
		}
	}

	/**
	 * Avant l'assemblage (rien n'est modifié) : pièces étanches du monde, avec de l'O2, voisines des blocs assemblés et
	 * entièrement fermées par eux.
	 *
	 * @param assembled positions monde des blocs assemblés ({@code BlockPos#asLong})
	 * @param origin    origine locale du vaisseau (coin minimal) : case locale = case monde − origine
	 */
	public static Assembly planAssembly(ServerLevel level, LongSet assembled, BlockPos origin) {
		WorldRoomManager world = PressureService.existingWorld(level);
		if (world == null || !world.hasRooms()) {
			return Assembly.NONE;
		}
		ReferenceLinkedOpenHashSet<Room> candidates = new ReferenceLinkedOpenHashSet<>();
		LongIterator positions = assembled.iterator();
		while (positions.hasNext()) {
			long pos = positions.nextLong();
			for (Direction direction : DIRECTIONS) {
				Room room = world.roomAt(BlockPos.offset(pos, direction));
				if (room != null && room.isSealed() && room.oxygen() > RoomManager.EPSILON) {
					candidates.add(room);
				}
			}
		}
		List<Room> rooms = new ArrayList<>();
		List<RoomOxygenList.Entry> entries = new ArrayList<>();
		for (Room room : candidates) {
			if (enclosedBy(level, room, assembled)) {
				rooms.add(room);
				long seed = room.seed();
				entries.add(new RoomOxygenList.Entry(BlockPos.asLong(BlockPos.getX(seed) - origin.getX(), BlockPos.getY(seed) - origin.getY(),
					BlockPos.getZ(seed) - origin.getZ()), room.oxygen()));
			}
		}
		return rooms.isEmpty() ? Assembly.NONE : new Assembly(List.copyOf(rooms), new RoomOxygenList(List.copyOf(entries)));
	}

	/** La pièce est-elle entièrement fermée par les blocs assemblés (voir la documentation de la classe) ? */
	static boolean enclosedBy(ServerLevel level, Room room, LongSet assembled) {
		BlockPos.MutableBlockPos cursor = new BlockPos.MutableBlockPos();
		LongIterator cells = room.cells().iterator();
		while (cells.hasNext()) {
			long cell = cells.nextLong();
			if (!assembled.contains(cell)) {
				BlockState state = level.getBlockState(cursor.set(cell));
				if (!state.isAir() && Airtightness.profile(state) != AirtightProfile.EMPTY) {
					// Un bloc du monde qui ferme une face reste en place : la pièce de bord aurait un trou.
					return false;
				}
			}
			for (Direction direction : DIRECTIONS) {
				long neighbour = BlockPos.offset(cell, direction);
				if (!room.contains(neighbour) && !assembled.contains(neighbour)) {
					return false;
				}
			}
		}
		return true;
	}

	/**
	 * Après l'ajout du vaisseau : O2 retiré des pièces du monde (enregistrements effacés, pièces vides : leur recalcul après
	 * le retrait des parois ne perd rien, donc ne souffle pas) et déposé à bord.
	 */
	public static void commitAssembly(ServerLevel level, Assembly plan, ShipEntity ship) {
		if (plan.isEmpty()) {
			return;
		}
		WorldRoomManager world = PressureService.existingWorld(level);
		if (world != null) {
			for (Room room : plan.worldRooms()) {
				world.setOxygen(room, 0.0);
			}
		}
		ship.rooms().loadDeposits(plan.oxygen());
	}

	/**
	 * Avant le retrait du vaisseau, ses blocs déjà posés dans le monde : O2 de ses pièces étanches et de ses dépôts, graines
	 * monde données par {@code toWorld} (case locale → case monde de la pose redressée).
	 */
	public static RoomOxygenList planDisassembly(ServerLevel level, ShipEntity ship, UnaryOperator<BlockPos> toWorld) {
		ShipRoomManager rooms = ship.existingRooms();
		if (rooms == null) {
			return RoomOxygenList.EMPTY;
		}
		List<RoomOxygenList.Entry> entries = new ArrayList<>();
		for (Room room : rooms.rooms()) {
			if (room.status() == RoomStatus.LEAKING || room.oxygen() <= RoomManager.EPSILON) {
				continue;
			}
			BlockPos target = worldSeed(level, room, toWorld);
			if (target != null) {
				entries.add(new RoomOxygenList.Entry(target.asLong(), room.oxygen()));
			}
		}
		for (Long2DoubleMap.Entry deposit : rooms.deposits().long2DoubleEntrySet()) {
			entries.add(new RoomOxygenList.Entry(toWorld.apply(BlockPos.of(deposit.getLongKey())).asLong(), deposit.getDoubleValue(),
				rooms.isOldDeposit(deposit.getLongKey())));
		}
		return entries.isEmpty() ? RoomOxygenList.EMPTY : new RoomOxygenList(List.copyOf(entries));
	}

	/** Case monde de la pièce qui n'est pas une paroi dans le monde : la graine si possible, sinon une autre case ; null sinon. */
	private static BlockPos worldSeed(ServerLevel level, Room room, UnaryOperator<BlockPos> toWorld) {
		BlockPos seed = toWorld.apply(BlockPos.of(room.seed()));
		if (!Airtightness.profile(level.getBlockState(seed)).wall()) {
			return seed;
		}
		LongIterator cells = room.cells().iterator();
		while (cells.hasNext()) {
			BlockPos target = toWorld.apply(BlockPos.of(cells.nextLong()));
			if (!Airtightness.profile(level.getBlockState(target)).wall()) {
				return target;
			}
		}
		return null;
	}

	/** Après le retrait du vaisseau : l'O2 devient des dépôts du monde, absorbés au prochain passage du gestionnaire. */
	public static void commitDisassembly(ServerLevel level, RoomOxygenList oxygen) {
		if (oxygen.isEmpty()) {
			return;
		}
		WorldRoomManager world = PressureService.world(level);
		for (RoomOxygenList.Entry entry : oxygen.entries()) {
			world.addDeposit(entry.seed(), entry.litres(), entry.old());
		}
	}
}
