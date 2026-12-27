package com.spacecraft.content.block.door;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.spacecraft.grid.GridContext;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import net.minecraft.core.BlockPos;
import org.junit.jupiter.api.Test;

/** Élection du bloc qui joue les sons d'une porte ({@link DoorVoice}) : un seul, et le même quel que soit le bloc d'où part l'ordre. */
class DoorVoiceTest {
	private static final class Door implements DoorVoice {
		private final BlockPos pos;
		private boolean working = true;
		private boolean speaking;
		private boolean moving = true;
		private boolean voice;

		Door(int x, int y) {
			pos = new BlockPos(x, y, -7);
		}

		@Override
		public void setVoice(boolean voice) {
			this.voice = voice;
		}

		@Override
		public BlockPos gridPos() {
			return pos;
		}

		@Override
		public boolean isWorking() {
			return working;
		}

		@Override
		public boolean speaking() {
			return speaking;
		}

		@Override
		public boolean moving(GridContext context) {
			return moving;
		}
	}

	private static List<Door> row(int width) {
		List<Door> row = new ArrayList<>();
		for (int i = 0; i < width; i++) {
			row.add(new Door(-3 + i, 64));
		}
		return row;
	}

	/** Bloc élu ; vérifie qu'il est seul, et le même pour vingt ordres de la liste. */
	private static Door elected(List<Door> doors) {
		DoorVoice.elect(null, doors);
		Door voice = doors.stream().filter(door -> door.voice).findFirst().orElseThrow();
		Random random = new Random(3);
		List<Door> shuffled = new ArrayList<>(doors);
		for (int i = 0; i < 20; i++) {
			Collections.shuffle(shuffled, random);
			DoorVoice.elect(null, shuffled);
			assertEquals(List.of(voice), doors.stream().filter(door -> door.voice).toList(), "dépend de l'ordre de la liste");
		}
		return voice;
	}

	@Test
	void theVoiceDoesNotDependOnWhereTheOrderComesFrom() {
		for (int width = 1; width <= 12; width++) {
			List<Door> row = row(width);
			assertEquals(row.get((width - 1) / 2), elected(row), "largeur " + width);
		}
		// Porte de quatre blocs en carré : quatre blocs à égale distance, la plus petite position.
		List<Door> square = Arrays.asList(new Door(1, 5), new Door(2, 5), new Door(2, 6), new Door(1, 6));
		assertEquals(square.getFirst(), elected(square));
	}

	@Test
	void aVoiceOnTheWayKeepsSpeaking() {
		List<Door> row = row(6);
		row.get(5).speaking = true;
		assertEquals(row.get(5), elected(row), "l'ordre suivant garde le bloc qui parle");
		// Groupe coupé par le plafond : le bloc qui parle n'y est plus, un autre est élu.
		List<Door> cut = row.subList(0, 5);
		assertEquals(row.get(2), elected(new ArrayList<>(cut)));
	}

	@Test
	void onlyADoorThatMovesSpeaks() {
		List<Door> row = row(3);
		row.get(1).working = false;
		assertEquals(row.get(0), elected(row), "bloc hors service au centre");
		row.get(0).speaking = true;
		row.get(0).moving = false;
		assertEquals(row.get(2), elected(row), "bloc déjà arrivé");
		row.get(2).working = false;
		assertEquals(1, row.stream().filter(door -> door == elected(row)).count(), "aucun ne bouge : un seul élu tout de même");
	}
}
