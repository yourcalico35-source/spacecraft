package com.spacecraft.test;

import com.spacecraft.pressure.Decompression;
import com.spacecraft.pressure.PressureService;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomManager;
import com.spacecraft.pressure.world.WorldRoomManager;
import com.spacecraft.ship.ShipEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Aides des GameTests de pressurisation (P7). Rappel : la structure de test est entourée de barrières, pleines donc
 * étanches ; tout test de fuite vers le ciel exige {@code skyAccess = true}.
 */
final class PressureTests {
	private PressureTests() {
	}

	/** Coquille creuse (parois d'un bloc) entre deux coins relatifs. */
	static void shell(GameTestHelper helper, BlockPos min, BlockPos max, BlockState wall) {
		for (int x = min.getX(); x <= max.getX(); x++) {
			for (int y = min.getY(); y <= max.getY(); y++) {
				for (int z = min.getZ(); z <= max.getZ(); z++) {
					if (x == min.getX() || x == max.getX() || y == min.getY() || y == max.getY() || z == min.getZ() || z == max.getZ()) {
						helper.setBlock(new BlockPos(x, y, z), wall);
					}
				}
			}
		}
	}

	static void shell(GameTestHelper helper, BlockPos min, BlockPos max, Block wall) {
		shell(helper, min, max, wall.defaultBlockState());
	}

	static WorldRoomManager world(GameTestHelper helper) {
		return PressureService.world(helper.getLevel());
	}

	/** Pièce du monde à la case relative, calculée tout de suite si besoin. */
	static @Nullable Room compute(GameTestHelper helper, BlockPos relative) {
		return world(helper).computeNow(helper.absolutePos(relative).asLong(), helper.getLevel().getGameTime());
	}

	/** Pièce du monde indexée à la case relative (sans calcul). */
	static @Nullable Room roomAt(GameTestHelper helper, BlockPos relative) {
		return world(helper).roomAt(helper.absolutePos(relative));
	}

	/** Case locale du vaisseau qui occupe la case relative du monde. */
	static BlockPos local(GameTestHelper helper, ShipEntity ship, BlockPos relative) {
		return BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(helper.absolutePos(relative))));
	}

	static @Nullable Room computeOnShip(GameTestHelper helper, ShipEntity ship, BlockPos local) {
		return ship.rooms().computeNow(local.asLong(), helper.getLevel().getGameTime());
	}

	/** Temps du niveau (début d'une attente bornée en ticks de jeu, indépendante du moment où le test démarre dans le tick). */
	static long now(GameTestHelper helper) {
		return helper.getLevel().getGameTime();
	}

	/** L'attente commencée à {@code since} a duré au plus {@code maxTicks} ticks de jeu. */
	static void assertWithin(GameTestHelper helper, long since, int maxTicks, String what) {
		long elapsed = helper.getLevel().getGameTime() - since;
		helper.assertTrue(elapsed <= maxTicks, what + " après " + elapsed + " ticks (au plus " + maxTicks + ")");
	}

	/**
	 * Un souffle en cours du gestionnaire couvre-t-il cette case (absolue pour le monde, locale à bord) ? Les compteurs de
	 * {@code stats()} du monde sont communs à tous les tests du niveau qui tournent ensemble : un test vérifie ses propres
	 * souffles par leurs cases.
	 */
	static boolean blowsAt(RoomManager manager, BlockPos cell) {
		for (Decompression blowout : manager.decompressions()) {
			if (blowout.contains(cell.asLong())) {
				return true;
			}
		}
		return false;
	}

	static void fill(GameTestHelper helper, RoomManager manager, Room room) {
		helper.assertTrue(manager.setOxygen(room, room.capacity()), "O2 refusé par " + room);
	}
}
