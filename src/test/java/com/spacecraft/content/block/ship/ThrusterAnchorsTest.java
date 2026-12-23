package com.spacecraft.content.block.ship;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.content.block.multicell.MultiCellSpecs;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

/**
 * Ancres des effets de poussée (THRUSTER_EFFECTS_DESIGN §5.3 et §5.5) : 24 orientations × 6 empreintes. L'origine d'une bouche est
 * dans l'empreinte posée, sur le plan de l'avant tourné à sa profondeur, l'axe est l'avant tourné, le haut le haut tourné, le rayon à
 * l'échelle ; les visuels déclarés des six propulseurs tiennent dans l'empreinte de leur bloc et sont centrés sur sa face avant ;
 * validation des visuels.
 */
class ThrusterAnchorsTest {
	private static final double EPS = 1.0e-9;
	/**
	 * Empreintes : une case, celles des propulseurs (petits 1×1×2, grand atmosphérique 2×2×4, gros ionique 3×2×4, gros hydrogène
	 * 4×3×4, cases principales comprises), une asymétrique.
	 */
	private static final List<Footprint> FOOTPRINTS = List.of(Footprint.of(1, 1, 1), MultiCellSpecs.ION_THRUSTER.footprint(),
		MultiCellSpecs.LARGE_ATMOSPHERIC_THRUSTER.footprint(), MultiCellSpecs.LARGE_ION_THRUSTER.footprint(),
		MultiCellSpecs.LARGE_HYDROGEN_THRUSTER.footprint(), Footprint.of(2, 3, 4, 0, 1, 1));

	/** Un propulseur déclaré : son visuel, sa famille et l'empreinte de son bloc ({@code MultiCellSpecs}). */
	private record Declared(String name, ThrusterVisual visual, ThrusterType type, MultiCellSpec spec) {
	}

	/**
	 * Les six propulseurs, avec la constante que leur constructeur passe à {@link FootprintThrusterBlock} (le lien bloc → constante est
	 * vérifié sur les blocs enregistrés par {@code ThrusterEffectsGameTests#eachThrusterBlockCarriesItsVisual}).
	 */
	private static final List<Declared> DECLARED = List.of(
		new Declared("atmospheric_thruster", ThrusterVisuals.SMALL_ATMOSPHERIC, ThrusterType.ATMOSPHERIC, MultiCellSpecs.ATMOSPHERIC_THRUSTER),
		new Declared("large_atmospheric_thruster", ThrusterVisuals.LARGE_ATMOSPHERIC, ThrusterType.ATMOSPHERIC,
			MultiCellSpecs.LARGE_ATMOSPHERIC_THRUSTER),
		new Declared("ion_thruster", ThrusterVisuals.SMALL_ION, ThrusterType.ION, MultiCellSpecs.ION_THRUSTER),
		new Declared("large_ion_thruster", ThrusterVisuals.LARGE_ION, ThrusterType.ION, MultiCellSpecs.LARGE_ION_THRUSTER),
		new Declared("hydrogen_thruster", ThrusterVisuals.SMALL_HYDROGEN, ThrusterType.HYDROGEN, MultiCellSpecs.HYDROGEN_THRUSTER),
		new Declared("large_hydrogen_thruster", ThrusterVisuals.LARGE_HYDROGEN, ThrusterType.HYDROGEN, MultiCellSpecs.LARGE_HYDROGEN_THRUSTER));

	/** Atmosphérique d'essai : la bouche du petit (z 0,2) devant l'hélice {@code rotor}. */
	private static ThrusterVisual fan(ThrusterVisual.Rotor rotor) {
		return ThrusterVisual.fan(new ThrusterVisual.Nozzle(8.0F, 8.0F, 0.2F, 2.5F, ThrusterVisual.Shape.ROUND), rotor);
	}

	private static double step(Direction direction, Vector3d v) {
		return direction.getStepX() * v.x + direction.getStepY() * v.y + direction.getStepZ() * v.z;
	}

	@Test
	void mouthsFollowTheTurnedModel() {
		BlockPos main = new BlockPos(-37, 12, 905);
		for (Footprint footprint : FOOTPRINTS) {
			int sx = footprint.sizeX();
			int sy = footprint.sizeY();
			int sz = footprint.sizeZ();
			// Bouche décentrée (quart de la face, fond à 3 px), hélice au centre.
			ThrusterVisual visual = new ThrusterVisual(List.of(new ThrusterVisual.Nozzle(4.0F * sx, 12.0F * sy, 3.0F, 2.5F, ThrusterVisual.Shape.SQUARE)),
				new ThrusterVisual.Rotor(8.0F * sx, 8.0F * sy, 2.0F, 2.0F, 10.0F, 4));
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				String what = footprint + " " + orientation;
				ThrusterAnchors.Resolved resolved = ThrusterAnchors.resolve(visual, footprint, orientation, main);
				assertEquals(1, resolved.mouths().size(), what);
				ThrusterAnchors.Mouth mouth = resolved.mouths().getFirst();
				assertEquals(orientation.north(), mouth.axis(), what + " : axe = avant tourné");
				assertEquals(orientation.up(), mouth.up(), what + " : haut = haut tourné");
				assertEquals(2.5 / 16.0, mouth.radius(), EPS, what + " : rayon à l'échelle");
				assertEquals(ThrusterVisual.Shape.SQUARE, mouth.shape(), what);

				// Dans l'empreinte posée.
				int[] box = footprint.bounds(orientation);
				assertTrue(mouth.x() >= main.getX() + box[0] - EPS && mouth.x() <= main.getX() + box[3] + 1 + EPS, what + " : x " + mouth.x());
				assertTrue(mouth.y() >= main.getY() + box[1] - EPS && mouth.y() <= main.getY() + box[4] + 1 + EPS, what + " : y " + mouth.y());
				assertTrue(mouth.z() >= main.getZ() + box[2] - EPS && mouth.z() <= main.getZ() + box[5] + 1 + EPS, what + " : z " + mouth.z());

				// Repère du bloc entier : centre, avant (A), haut (U), droite (A × U), comme la maquette (x est, y haut, z sud = −avant).
				Vector3d center = footprint.center(orientation).add(main.getX(), main.getY(), main.getZ());
				Vector3d offset = new Vector3d(mouth.x(), mouth.y(), mouth.z()).sub(center);
				Direction right = Direction.getApproximateNearest(
					orientation.north().getStepY() * orientation.up().getStepZ() - orientation.north().getStepZ() * orientation.up().getStepY(),
					orientation.north().getStepZ() * orientation.up().getStepX() - orientation.north().getStepX() * orientation.up().getStepZ(),
					orientation.north().getStepX() * orientation.up().getStepY() - orientation.north().getStepY() * orientation.up().getStepX());
				assertEquals(sz / 2.0 - 3.0 / 16.0, step(orientation.north(), offset), EPS, what + " : profondeur du fond de bouche");
				assertEquals(4.0 * sx / 16.0 - sx / 2.0, step(right, offset), EPS, what + " : x de la maquette");
				assertEquals(12.0 * sy / 16.0 - sy / 2.0, step(orientation.up(), offset), EPS, what + " : y de la maquette");

				// Centre de la maquette = centre de l'empreinte posée ; l'hélice est sur l'axe passant par ce centre.
				Vector3d middle = ThrusterAnchors.toGrid(footprint, orientation, main, sx / 2.0, sy / 2.0, sz / 2.0, new Vector3d());
				assertTrue(middle.distance(center) < EPS, what + " : centre " + middle + " ≠ " + center);
				ThrusterAnchors.RotorAnchor rotor = resolved.rotor();
				assertNotNull(rotor, what);
				Vector3d lever = new Vector3d(rotor.x(), rotor.y(), rotor.z()).sub(center);
				assertEquals(orientation.north(), rotor.axis(), what + " : axe de l'hélice");
				assertEquals(sz / 2.0 - 2.0 / 16.0, step(orientation.north(), lever), EPS, what + " : profondeur de l'hélice");
				assertEquals(0.0, step(right, lever), EPS, what + " : hélice centrée (x)");
				assertEquals(0.0, step(orientation.up(), lever), EPS, what + " : hélice centrée (y)");
				assertEquals(2.0 / 16.0, rotor.radius(), EPS, what);
			}
		}
	}

	/**
	 * Les visuels déclarés tiennent dans l'empreinte de leur bloc (validation de l'enregistrement) ; bouches et hélice sont sur l'axe
	 * de la face avant, comme sur les maquettes (tuyères et ventilateurs centrés) ; posées dans les 24 orientations, leur origine est
	 * sur l'axe de la face avant tournée, reculée de la profondeur déclarée, et leur axe est l'avant tourné. Toutes les familles ont une
	 * bouche ; les atmosphériques retournés ont en plus leur hélice dans la tranche du fond (case principale), derrière la bouche.
	 */
	@Test
	void declaredVisualsAreValidAndCentered() {
		BlockPos main = new BlockPos(5, 70, -12);
		for (Declared declared : DECLARED) {
			Footprint footprint = declared.spec().footprint();
			int sx = footprint.sizeX();
			int sy = footprint.sizeY();
			int sz = footprint.sizeZ();
			ThrusterVisual visual = declared.visual().validated(declared.type(), sx, sy, sz, declared.name());
			assertEquals(declared.type() == ThrusterType.ATMOSPHERIC, visual.rotor() != null, declared.name() + " : hélice");
			assertFalse(visual.nozzles().isEmpty(), declared.name() + " : bouches");
			for (ThrusterVisual.Nozzle nozzle : visual.nozzles()) {
				assertEquals(8.0F * sx, nozzle.x(), declared.name() + " : bouche centrée (x)");
				assertEquals(8.0F * sy, nozzle.y(), declared.name() + " : bouche centrée (y)");
			}
			ThrusterVisual.Rotor rotor = visual.rotor();
			if (rotor != null) {
				assertEquals(8.0F * sx, rotor.x(), declared.name() + " : hélice centrée (x)");
				assertEquals(8.0F * sy, rotor.y(), declared.name() + " : hélice centrée (y)");
				assertTrue(rotor.maxOmega() < ThrusterVisual.maxOmega(rotor.blades()), declared.name() + " : sous le repliement");
				// Retourné : hélice dans la tranche du fond (case principale), contre la coque, derrière la bouche de la flamme blanche.
				assertTrue(rotor.z() >= 16.0F * (sz - 1) && rotor.z() < 16.0F * sz, declared.name() + " : hélice hors de la tranche du fond");
				for (ThrusterVisual.Nozzle nozzle : visual.nozzles()) {
					assertTrue(rotor.z() > nozzle.z(), declared.name() + " : hélice devant la bouche");
				}
			}
			for (ShapeOrientation orientation : ShapeOrientation.values()) {
				String what = declared.name() + " " + orientation;
				ThrusterAnchors.Resolved resolved = ThrusterAnchors.resolve(visual, footprint, orientation, main);
				Vector3d center = footprint.center(orientation).add(main.getX(), main.getY(), main.getZ());
				Direction front = orientation.north();
				assertEquals(visual.nozzles().size(), resolved.mouths().size(), what);
				for (int i = 0; i < resolved.mouths().size(); i++) {
					ThrusterAnchors.Mouth mouth = resolved.mouths().get(i);
					Vector3d offset = new Vector3d(mouth.x(), mouth.y(), mouth.z()).sub(center);
					assertEquals(front, mouth.axis(), what);
					assertEquals(sz / 2.0 - visual.nozzles().get(i).z() / 16.0, step(front, offset), 1.0e-6, what + " : profondeur");
					assertEquals(0.0, offset.length() - Math.abs(step(front, offset)), 1.0e-6, what + " : sur l'axe de la face avant");
				}
				ThrusterAnchors.RotorAnchor anchor = resolved.rotor();
				assertEquals(rotor != null, anchor != null, what);
				if (anchor != null) {
					Vector3d lever = new Vector3d(anchor.x(), anchor.y(), anchor.z()).sub(center);
					assertEquals(front, anchor.axis(), what);
					assertEquals(sz / 2.0 - rotor.z() / 16.0, step(front, lever), 1.0e-6, what + " : profondeur de l'hélice");
					assertEquals(0.0, lever.length() - Math.abs(step(front, lever)), 1.0e-6, what + " : hélice sur l'axe");
				}
			}
		}
	}

	/** Un visuel faux est refusé d'un seul message qui nomme le bloc et liste tous ses problèmes. */
	@Test
	void invalidVisualsAreRefusedWithOneMessage() {
		ThrusterVisual wrong = new ThrusterVisual(List.of(new ThrusterVisual.Nozzle(20.0F, 8.0F, 40.0F, 9.0F, ThrusterVisual.Shape.ROUND)),
			new ThrusterVisual.Rotor(8.0F, 8.0F, 1.0F, 9.0F, 40.0F, 4));
		IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
			() -> wrong.validated(ThrusterType.ION, 1, 1, 2, "bloc_essai"));
		String message = error.getMessage();
		assertTrue(message.contains("bloc_essai"), message);
		assertTrue(message.contains("centre"), message);
		assertTrue(message.contains("rayon"), message);
		assertTrue(message.contains("profondeur"), message);
		assertTrue(message.contains("hélice sur un propulseur"), message);
		assertTrue(message.contains("ωmax"), message);
		// Atmosphérique retourné : bouche et hélice obligatoires, l'hélice derrière la bouche ; jamais d'hélice sur une autre famille.
		IllegalArgumentException noRotor = assertThrows(IllegalArgumentException.class,
			() -> ThrusterVisuals.SMALL_ION.validated(ThrusterType.ATMOSPHERIC, 1, 1, 2, "sans hélice"));
		assertTrue(noRotor.getMessage().contains("aucune hélice"), noRotor.getMessage());
		IllegalArgumentException rotorOnly = assertThrows(IllegalArgumentException.class,
			() -> ThrusterVisual.rotor(8.0F, 8.0F, 27.0F, 6.0F, 5.5F, 16).validated(ThrusterType.ATMOSPHERIC, 1, 1, 2, "sans bouche"));
		assertTrue(rotorOnly.getMessage().contains("aucune bouche"), rotorOnly.getMessage());
		IllegalArgumentException fanOnHydrogen = assertThrows(IllegalArgumentException.class,
			() -> ThrusterVisuals.SMALL_ATMOSPHERIC.validated(ThrusterType.HYDROGEN, 1, 1, 2, "hélice sur un hydrogène"));
		assertTrue(fanOnHydrogen.getMessage().contains("hélice sur un propulseur hydrogen"), fanOnHydrogen.getMessage());
		for (float rotorDepth : new float[] {0.2F, 0.1F}) {
			IllegalArgumentException ahead = assertThrows(IllegalArgumentException.class, () -> ThrusterVisual.fan(new ThrusterVisual.Nozzle(8.0F, 8.0F,
				0.2F, 2.5F, ThrusterVisual.Shape.ROUND), new ThrusterVisual.Rotor(8.0F, 8.0F, rotorDepth, 6.0F, 5.5F, 16)).validated(
					ThrusterType.ATMOSPHERIC, 1, 1, 2, "hélice devant"));
			assertTrue(ahead.getMessage().contains("pas derrière la bouche"), ahead.getMessage());
		}
		ThrusterVisuals.SMALL_ATMOSPHERIC.validated(ThrusterType.ATMOSPHERIC, 1, 1, 2, "petit atmosphérique");
		ThrusterVisuals.LARGE_ATMOSPHERIC.validated(ThrusterType.ATMOSPHERIC, 2, 2, 4, "grand atmosphérique");
		assertThrows(IllegalArgumentException.class, () -> ThrusterVisuals.LARGE_ATMOSPHERIC.validated(ThrusterType.ATMOSPHERIC, 1, 1, 2, "trop petit"));
		// Centre dans la face et rayon admis, mais disque débordant (centre ± r hors de la face) : refusé, rond ou carré.
		for (ThrusterVisual.Shape shape : ThrusterVisual.Shape.values()) {
			IllegalArgumentException overflow = assertThrows(IllegalArgumentException.class,
				() -> ThrusterVisual.nozzle(3.0F, 8.0F, 2.0F, 4.0F, shape).validated(ThrusterType.ION, 1, 1, 2, "débord"));
			assertTrue(overflow.getMessage().contains("disque"), overflow.getMessage());
			assertThrows(IllegalArgumentException.class, () -> ThrusterVisual.nozzle(8.0F, 13.0F, 2.0F, 4.0F, shape).validated(ThrusterType.ION, 1, 1, 2,
				"débord en haut"));
			ThrusterVisual.nozzle(4.0F, 12.0F, 2.0F, 4.0F, shape).validated(ThrusterType.ION, 1, 1, 2, "au ras des bords");
		}
		// Un visuel de gros bloc ne tient pas dans un petit : la bouche du gros hydrogène déborde de la face d'une case.
		assertThrows(IllegalArgumentException.class, () -> ThrusterVisuals.LARGE_HYDROGEN.validated(ThrusterType.HYDROGEN, 1, 1, 2, "trop petit"));
		// 16 pales : 5,5 rad/s passe (borne 5,89), 6 rad/s non.
		fan(new ThrusterVisual.Rotor(8.0F, 8.0F, 27.0F, 6.0F, 5.5F, 16)).validated(ThrusterType.ATMOSPHERIC, 1, 1, 2, "16 pales");
		IllegalArgumentException sixteen = assertThrows(IllegalArgumentException.class,
			() -> fan(new ThrusterVisual.Rotor(8.0F, 8.0F, 27.0F, 6.0F, 6.0F, 16)).validated(ThrusterType.ATMOSPHERIC, 1, 1, 2, "16 pales"));
		assertTrue(sixteen.getMessage().contains("16 pales"), sixteen.getMessage());
		// Repliement selon le nombre de pales : 20 rad/s passe à 4 pales (borne 23,6), pas à 8 (borne 11,8) ; une seule pale est refusée.
		fan(new ThrusterVisual.Rotor(8.0F, 8.0F, 2.0F, 5.0F, 20.0F, 4)).validated(ThrusterType.ATMOSPHERIC, 1, 1, 1, "4 pales");
		IllegalArgumentException eight = assertThrows(IllegalArgumentException.class,
			() -> fan(new ThrusterVisual.Rotor(8.0F, 8.0F, 2.0F, 5.0F, 20.0F, 8)).validated(ThrusterType.ATMOSPHERIC, 1, 1, 1, "8 pales"));
		assertTrue(eight.getMessage().contains("8 pales"), eight.getMessage());
		assertThrows(IllegalArgumentException.class,
			() -> fan(new ThrusterVisual.Rotor(8.0F, 8.0F, 2.0F, 5.0F, 5.0F, 1)).validated(ThrusterType.ATMOSPHERIC, 1, 1, 1, "une pale"));
		assertEquals(Math.PI * 30.0 / 4.0, ThrusterVisual.maxOmega(4), 1.0e-12);
	}
}
