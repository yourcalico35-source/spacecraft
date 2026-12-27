package com.spacecraft.survival.look;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.client.suit.look.model.AtlasPlan;
import com.spacecraft.client.suit.look.model.PieceModel;
import com.spacecraft.client.suit.look.model.SuitModels;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/**
 * Quota de polygones des tenues (docs/models/GUIDE_STYLE.md §8.1) : compte les faces des modèles tels qu'ils sont dessinés, flammes
 * comprises. Une tenue est redessinée à chaque image pour chaque joueur visible, sans tri des faces cachées, à la différence d'un bloc
 * dont le maillage reste en mémoire vidéo : d'où des bornes plus serrées que celles des blocs.
 */
class SuitQuadBudgetTest {
	private static final int HELMET = 240;
	private static final int TORSO = 200;
	private static final int LIMB = 90;
	private static final int BOOT = 45;
	private static final int BACKPACK = 160;
	/** Tenue complète, la plus lourde de chaque emplacement, sans accessoire ni marquage. */
	private static final int SUIT = 1_000;
	/** Tenue la plus lourde que l'écran et le serveur laissent porter : accessoires, plaques de marquage et texte compris. */
	private static final int WORN = 1_250;
	/** La même, vue à plus de 48 blocs. */
	private static final int FAR = 350;
	/** Moments comptés d'un repli de casque : ses plaques ne se cachent pas toutes en même temps. */
	private static final int FOLD_STEPS = 100;

	private static int budget(SuitSlot slot) {
		return switch (slot) {
			case HELMET -> HELMET;
			case TORSO -> TORSO;
			case RIGHT_ARM, LEFT_ARM, RIGHT_LEG, LEFT_LEG -> LIMB;
			case RIGHT_BOOT, LEFT_BOOT -> BOOT;
			case BACKPACK -> BACKPACK;
			// Un accessoire n'a pas de borne à lui : c'est leur somme qui compte (WORN).
			case ACCESSORY -> WORN - SUIT;
		};
	}

	/** Faces de chaque modèle, au pire moment : formé, ou à n'importe quel instant du repli du casque repliable. */
	private static int[] quads(SuitSlot slot) {
		return IntStream.range(0, slot.models()).map(model -> most(SuitModels.get(slot, model)::quads)).toArray();
	}

	private static int[] farQuads(SuitSlot slot) {
		return IntStream.range(0, slot.models()).map(model -> most(SuitModels.get(slot, model)::farQuads)).toArray();
	}

	private static int most(FoldCount count) {
		return IntStream.rangeClosed(0, FOLD_STEPS).map(step -> count.at((float) step / FOLD_STEPS)).max().orElseThrow();
	}

	private interface FoldCount {
		int at(float open);
	}

	private static int heaviest(SuitSlot slot) {
		return Arrays.stream(quads(slot)).max().orElseThrow();
	}

	@Test
	void everyPieceStaysWithinItsBudget() {
		List<String> tooHeavy = new ArrayList<>();
		for (SuitSlot slot : SuitSlot.ALL) {
			int[] quads = quads(slot);
			System.out.println("[quota des tenues] " + slot + " : " + Arrays.toString(quads) + ", borne " + budget(slot) + ", de loin "
				+ Arrays.toString(farQuads(slot)));
			for (int model = 0; model < quads.length; model++) {
				assertTrue(quads[model] > 0, slot + " " + model + " n'a aucune face");
				if (quads[model] > budget(slot)) {
					tooHeavy.add(slot + " " + model + " : " + quads[model] + " faces au lieu de " + budget(slot) + " au plus");
				}
			}
		}
		assertTrue(tooHeavy.isEmpty(), String.join("\n", tooHeavy));
	}

	/** Casque repliable : le quota tient formé, replié et à chaque pas entre les deux. */
	@Test
	void foldingHelmetStaysWithinTheBudgetAllAlong() {
		PieceModel helmet = SuitModels.get(SuitSlot.HELMET, SuitSlot.HELMET.models() - 1);
		int most = most(helmet::quads);
		System.out.println("[quota des tenues] casque repliable : " + helmet.quads() + " faces formé, " + most + " au plus pendant le repli, "
			+ helmet.quads(1.0F) + " replié ; de loin " + helmet.farQuads() + ", " + most(helmet::farQuads) + " au plus (borne " + HELMET + ")");
		assertTrue(helmet.quads() <= HELMET && most <= HELMET, helmet.quads() + " faces formé, " + most + " pendant le repli");
		assertEquals(helmet.fixed().quads(), helmet.quads(1.0F), "replié, il ne reste que les boîtiers");
	}

	@Test
	void heaviestSuitsStayWithinTheirBudget() {
		int suit = Arrays.stream(SuitSlot.ALL).filter(slot -> slot != SuitSlot.ACCESSORY).mapToInt(SuitQuadBudgetTest::heaviest).sum();
		int[] accessories = quads(SuitSlot.ACCESSORY);
		Arrays.sort(accessories);
		int carried = IntStream.range(accessories.length - SuitLook.MAX_ACCESSORIES, accessories.length).map(i -> accessories[i]).sum();
		int plates = IntStream.range(0, SuitSlot.TORSO.models()).map(torso -> SuitModels.chestPlate(torso, true).quads()).max().orElseThrow()
			+ IntStream.range(0, SuitSlot.BACKPACK.choices()).map(back -> SuitModels.backPlate(back).quads()).max().orElseThrow();
		// Une face par caractère, sur la poitrine et sur le dos.
		int text = Marking.MAX_LENGTH * 2;
		int worn = suit + carried + plates + text;
		System.out.println("[quota des tenues] tenue la plus lourde sans accessoire : " + suit + " (borne " + SUIT + ") ; " + SuitLook.MAX_ACCESSORIES
			+ " accessoires : " + carried + ", plaques : " + plates + ", texte : " + text + " ; portée : " + worn + " (borne " + WORN + ")");
		assertTrue(suit <= SUIT, "tenue sans accessoire : " + suit);
		assertTrue(worn <= WORN, "tenue la plus lourde : " + worn);
	}

	/** De loin, il reste une silhouette : une version simple existe pour chaque pièce, bien plus légère que la pièce entière. */
	@Test
	void farSuitIsLightAndNeverEmpty() {
		int far = 0;
		for (SuitSlot slot : SuitSlot.ALL) {
			if (slot == SuitSlot.ACCESSORY) {
				continue;
			}
			int max = 0;
			for (int model = 0; model < slot.models(); model++) {
				assertTrue(SuitModels.get(slot, model).farQuads() > 0, slot + " " + model + " disparaît de loin");
				max = Math.max(max, farQuads(slot)[model]);
			}
			far += max;
		}
		System.out.println("[quota des tenues] tenue la plus lourde de loin : " + far + " (borne " + FAR + ")");
		assertTrue(far <= FAR, "tenue vue de loin : " + far);
	}

	/** La pièce gauche est le miroir de la droite : mêmes faces, mêmes carreaux de texture. */
	@Test
	void leftPiecesMirrorTheRightOnes() {
		SuitSlot[][] pairs = {{SuitSlot.RIGHT_ARM, SuitSlot.LEFT_ARM}, {SuitSlot.RIGHT_LEG, SuitSlot.LEFT_LEG}, {SuitSlot.RIGHT_BOOT, SuitSlot.LEFT_BOOT}};
		for (SuitSlot[] pair : pairs) {
			for (int model = 0; model < pair[0].models(); model++) {
				PieceModel.Part right = SuitModels.get(pair[0], model).fixed();
				PieceModel.Part left = SuitModels.get(pair[1], model).fixed();
				assertEquals(right.solid().size(), left.solid().size(), pair[0] + " " + model);
				for (int i = 0; i < right.solid().size(); i++) {
					for (int corner = 0; corner < 4; corner++) {
						String where = pair[0] + " " + model + ", face " + i + ", coin " + corner;
						assertEquals(right.solid().get(i).x(corner), -left.solid().get(i).x(3 - corner), 1.0E-6F, where);
						assertEquals(right.solid().get(i).y(corner), left.solid().get(i).y(3 - corner), 1.0E-6F, where);
						assertEquals(right.solid().get(i).u(corner), left.solid().get(i).u(3 - corner), 1.0E-6F, where);
						assertEquals(right.solid().get(i).v(corner), left.solid().get(i).v(3 - corner), 1.0E-6F, where);
					}
				}
			}
		}
	}

	/** Texture : carreaux sans recouvrement, surface remplie à plus de la moitié (l'addon en gâchait 82 %). */
	@Test
	void atlasIsCompact() {
		AtlasPlan atlas = SuitModels.atlas();
		boolean[] used = new boolean[atlas.width() * atlas.height()];
		int area = 0;
		for (AtlasPlan.Tile tile : atlas.tiles()) {
			for (int y = tile.y(); y < tile.y() + tile.height(); y++) {
				for (int x = tile.x(); x < tile.x() + tile.width(); x++) {
					assertTrue(!used[y * atlas.width() + x], "deux carreaux au même endroit : " + x + ", " + y);
					used[y * atlas.width() + x] = true;
					area++;
				}
			}
		}
		System.out.println("[quota des tenues] texture : " + atlas.width() + " x " + atlas.height() + ", " + atlas.tiles().size() + " carreaux, remplie à "
			+ area * 100 / used.length + " %");
		assertTrue(area * 2 > used.length, "texture mal remplie");
	}
}
