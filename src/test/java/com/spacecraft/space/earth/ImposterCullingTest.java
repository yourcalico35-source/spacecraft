package com.spacecraft.space.earth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.spacecraft.space.earth.EarthMapping.Imposter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.SplittableRandom;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4d;
import org.joml.Vector3f;
import org.joml.Vector4d;
import org.junit.jupiter.api.Test;

/**
 * Élimination des faces arrière du ciel de l'espace (P6C_DESIGN, « Dessins du ciel regroupés (2026-12-04) ») : la Terre, ses
 * nuages et ses couches d'atmosphère sont dessinés d'un coup (le cube entier, {@code SpaceSkyRenderer}) et le pipeline élimine les
 * faces arrière. Chaque coque est reconstruite comme dans le rendu : faces en cases ({@link EarthLight#GRID},
 * {@link EarthLight#ATMOSPHERE_GRID}), sommets ({@link EarthFace#point}) dans l'ordre de {@link EarthFace#corner}, échelle des sommets et demi-arête de la matrice
 * d'{@link EarthShells}, en float comme dans les tampons et la pile. Chaque case d'une face doit être vue de face (aire signée
 * positive à l'écran, sens direct, après rognage au plan proche) exactement quand le CPU compte la face tournée vers l'œil : {@link Imposter#isVisible} pour l'imposteur, {@link EarthShells#facesTowardEye} pour les coques. Une face vue par la
 * tranche (aire négligeable devant ses termes) ne couvre aucun pixel : elle n'est pas jugée, sauf quand l'œil est exactement dans
 * son plan, où elle doit l'être.
 *
 * <p>Caméras au hasard, puis des cas fixes que le hasard ne tire presque jamais avec h = 1 024 : œil entre la surface et chaque
 * coque, dans le seul cube de la troisième couche d'atmosphère, près d'une arête ou d'un coin (à ±0,5 bloc des plans), exactement
 * dans le plan d'une face.
 *
 * <p>Une seule projection : la profondeur, ordinaire ou inversée comme en 26.2 ({@code Projection#getMatrix}), ne touche que la
 * ligne z de la matrice ; x, y et w, donc l'aire à l'écran et le rognage, n'en dépendent pas : elle ne change pas l'orientation.
 * Sans amorçage de Minecraft.
 */
class ImposterCullingTest {
	private static final EarthLayout GAME = EarthLayout.DEFAULT.withAnchor(1234.5, -5678.25);
	/** Plan proche de la caméra (blocs) : les faces sont rognées à {@code w > NEAR}, comme par le plan proche. */
	private static final double NEAR = 0.05;
	/** Face vue par la tranche : aire à l'écran sous cette fraction de la somme de ses termes (le signe n'y est pas significatif). */
	private static final double EDGE_ON = 1.0e-6;
	/** Cases jugées de chaque face, en fraction de son côté : ses quatre coins et une au milieu. */
	private static final double[][] CELLS = {{0.0, 0.0}, {1.0, 0.0}, {0.0, 1.0}, {1.0, 1.0}, {0.5, 0.5}};
	/** Coques dans l'ordre du rendu : Terre (imposteur), nuages, puis les couches d'atmosphère. */
	private static final int SHELLS = 2 + EarthShells.ATMOSPHERE_LAYERS;

	@Test
	void randomCamerasSeeExactlyTheFacesTheCpuCounts() {
		SplittableRandom random = new SplittableRandom(262);
		Tally tally = new Tally();
		for (int i = 0; i < 3000; i++) {
			int slice = random.nextInt(-2, 3);
			double camX = GAME.centerX() + random.nextDouble(-3000, 3000);
			double camY = random.nextDouble(-2100, 2100);
			double camZ = GAME.centerZ() + random.nextDouble(-3000, 3000);
			double depthFar = random.nextDouble(128, 1024);
			Imposter imposter = EarthMapping.imposter(GAME, slice, camX, camY, camZ, depthFar);
			if (imposter == null) {
				continue;
			}
			// Vue : rotation seule, œil à l'origine, axes du monde (comme la pile de modèle-vue du ciel).
			Matrix4d view = new Matrix4d().rotationX(random.nextDouble(-Math.PI / 2, Math.PI / 2)).rotateY(random.nextDouble(0, 2 * Math.PI));
			Matrix4d projection = new Matrix4d().setPerspective(Math.toRadians(random.nextDouble(30, 110)), random.nextDouble(1.0, 2.4), NEAR, depthFar,
				false);
			check(imposter, projection.mul(view), new int[SHELLS], tally, "caméra " + i);
		}
		assertTrue(tally.judged > 20_000 && tally.front > 5_000, "faces jugées : " + tally.judged + ", dont " + tally.front + " de face");
	}

	@Test
	void eyeNearShellsEdgesCornersAndPlanes() {
		double h = GAME.halfSize();
		// Demi-arêtes relatives des coques telles que dessinées : 1 (Terre), 1 + agrandissement des nuages, échelle des sommets
		// de chaque couche d'atmosphère (float).
		double[] bounds = new double[SHELLS];
		bounds[0] = 1.0;
		bounds[1] = 1.0 + EarthShells.CLOUD_GROW;
		for (int layer = 0; layer < EarthShells.ATMOSPHERE_LAYERS; layer++) {
			bounds[2 + layer] = EarthShells.atmosphereVertexScale(layer);
		}
		// Distances au centre sur un axe : chaque plan, à ±0,5 bloc et exactement ; entre deux coques ; au-delà de toutes.
		List<Level> levels = new ArrayList<>();
		for (int shell = 0; shell < SHELLS; shell++) {
			levels.add(new Level(h * bounds[shell] - 0.5, -1));
			levels.add(new Level(h * bounds[shell], shell));
			levels.add(new Level(h * bounds[shell] + 0.5, -1));
			double next = shell + 1 < SHELLS ? bounds[shell + 1] : bounds[shell] + 0.05;
			levels.add(new Level(h * 0.5 * (bounds[shell] + next), -1));
		}
		// Position dans la face sur les axes non choisis : loin des arêtes, sans symétrie.
		double[] inside = {0.31 * h, -0.47 * h, 0.23 * h};
		Tally tally = new Tally();
		Matrix4d projection = new Matrix4d().setPerspective(Math.toRadians(70.0), 16.0 / 9.0, NEAR, 512.0, false);
		for (int axes = 1; axes < 8; axes++) {
			int chosen = Integer.bitCount(axes);
			for (int signs = 0; signs < 8; signs++) {
				if ((signs & ~axes) != 0) {
					continue;
				}
				int combinations = (int) Math.pow(levels.size(), chosen);
				for (int combination = 0; combination < combinations; combination++) {
					double[] eye = new double[3];
					// Faces dont l'œil est exactement dans le plan, par coque (masque de EarthFace#bit).
					int[] exactPlanes = new int[SHELLS];
					int rest = combination;
					for (int axis = 0; axis < 3; axis++) {
						if ((axes & (1 << axis)) == 0) {
							eye[axis] = inside[axis];
							continue;
						}
						Level level = levels.get(rest % levels.size());
						rest /= levels.size();
						int sign = (signs & (1 << axis)) != 0 ? -1 : 1;
						eye[axis] = sign * level.distance();
						if (level.planeOf() >= 0) {
							exactPlanes[level.planeOf()] |= EarthFace.of(axis, sign).bit();
						}
					}
					Imposter imposter = EarthMapping.imposter(GAME, 0, GAME.centerX() + eye[0], GAME.centerY() + eye[1], GAME.centerZ() + eye[2], 512.0);
					if (imposter == null) {
						continue;
					}
					// Regard vers le centre de la Terre (direction exacte de l'imposteur) : les faces proches sont devant l'œil.
					Vec3 toCenter = new Vec3(imposter.offsetX(), imposter.offsetY(), imposter.offsetZ()).normalize();
					Vec3 up = Math.abs(toCenter.y) > 0.9 ? new Vec3(1.0, 0.0, 0.0) : new Vec3(0.0, 1.0, 0.0);
					Matrix4d view = new Matrix4d().lookAt(0.0, 0.0, 0.0, toCenter.x, toCenter.y, toCenter.z, up.x, up.y, up.z);
					String where = String.format("œil à (%.4f ; %.4f ; %.4f) du centre", eye[0], eye[1], eye[2]);
					int[] towardEye = check(imposter, new Matrix4d(projection).mul(view), exactPlanes, tally, where);
					tally.cases(chosen, towardEye);
				}
			}
		}
		assertTrue(tally.judged > 200_000 && tally.front > 50_000, "faces jugées : " + tally.judged + ", dont " + tally.front + " de face");
		// Bande la plus large qu'une face vue exactement dans son plan pourrait couvrir : 3e-4 rad mesuré, ≈ 0,3 pixel en 1080p à 70°.
		assertTrue(tally.exactPlanes > 1_000 && tally.widestEdgeOn < 1.0e-3, "faces vues exactement dans leur plan : " + tally.exactPlanes
			+ ", bande la plus large " + tally.widestEdgeOn + " rad");
		for (int shell = 1; shell < SHELLS; shell++) {
			assertTrue(tally.insideShell[shell] > 0, "aucun œil entre la surface et la coque " + shell);
		}
		assertTrue(tally.onlyOutermost > 0, "aucun œil dans le seul cube de la dernière couche d'atmosphère");
		assertTrue(tally.edges > 0 && tally.corners > 0, "arêtes : " + tally.edges + ", coins : " + tally.corners);
	}

	/**
	 * Vérifie les faces de toutes les coques pour un imposteur et une vue-projection {@code viewProjection} (œil à l'origine) ;
	 * {@code exactPlanes} : par coque, les faces dont l'œil est exactement dans le plan. Renvoie les faces tournées vers l'œil
	 * comptées par le CPU, par coque.
	 */
	private static int[] check(Imposter imposter, Matrix4d viewProjection, int[] exactPlanes, Tally tally, String where) {
		int[] towardEye = new int[SHELLS];
		for (int shell = 0; shell < SHELLS; shell++) {
			Shell geometry = Shell.of(imposter, shell);
			towardEye[shell] = geometry.towardEye();
			// Matrice de modèle-vue du rendu : translation et échelle en float (pile de modèle-vue).
			Matrix4d mvp = new Matrix4d(viewProjection).translate((float) imposter.offsetX(), (float) imposter.offsetY(), (float) imposter.offsetZ())
				.scale((float) geometry.matrixHalfSize());
			for (EarthFace face : EarthFace.values()) {
				boolean cpu = (geometry.towardEye() & face.bit()) != 0;
				String what = geometry.name() + ", " + face + ", " + where;
				if ((exactPlanes[shell] & face.bit()) != 0) {
					// Œil dans le plan : la face est vue par la tranche et son orientation n'est pas significative. Le plan dessiné
					// (float) passe à δ de l'œil, à l'arrondi près : quel que soit le choix du GPU, la face ne peut couvrir qu'une
					// bande de largeur angulaire δ / plan proche au plus.
					double delta = distanceToDrawnPlane(imposter, geometry, face);
					double size = (float) geometry.matrixHalfSize() * geometry.vertexScale();
					assertTrue(Math.abs(delta) <= 1.0e-6 * size, () -> what + " : l'œil devrait être dans le plan dessiné, à " + delta);
					// Plan de la Terre exactement représentable : le CPU ne compte pas la face (inégalité stricte, comme avant).
					assertTrue(shell != 0 || !cpu, () -> what + " : face comptée alors que l'œil est dans son plan");
					tally.exactPlanes++;
					tally.widestEdgeOn = Math.max(tally.widestEdgeOn, Math.abs(delta) / NEAR);
					continue;
				}
				boolean judged = false;
				for (double[] cell : CELLS) {
					double[] area = screenArea(mvp, face, cell, geometry);
					if (area == null || Math.abs(area[0]) <= EDGE_ON * area[1]) {
						continue;
					}
					assertEquals(cpu, area[0] > 0.0, () -> what + ", case " + Arrays.toString(cell) + " : aire à l'écran " + area[0] + " pour l'imposteur " + imposter);
					judged = true;
				}
				tally.judged += judged ? 1 : 0;
				tally.front += judged && cpu ? 1 : 0;
			}
		}
		return towardEye;
	}

	/**
	 * Distance signée de l'œil (origine) au plan de la face telle que dessinée (positive devant) : décalage et demi-arête de la
	 * matrice en float, sommets à {@code vertexScale}.
	 */
	private static double distanceToDrawnPlane(Imposter imposter, Shell geometry, EarthFace face) {
		Vec3 n = face.normal();
		double offset = (float) imposter.offsetX() * n.x + (float) imposter.offsetY() * n.y + (float) imposter.offsetZ() * n.z;
		return -offset - (float) geometry.matrixHalfSize() * geometry.vertexScale();
	}

	/**
	 * Aire signée d'une case de la face à l'écran (coordonnées normalisées, positive dans le sens direct) et somme des valeurs
	 * absolues de ses termes, après rognage au plan proche ({@code w > NEAR}) ; null si la case est entièrement derrière lui. Sommets
	 * {@code vertexScale · point} en float, comme dans les tampons.
	 */
	private static double[] screenArea(Matrix4d mvp, EarthFace face, double[] cell, Shell geometry) {
		int grid = geometry.grid();
		List<Vector4d> polygon = new ArrayList<>(EarthFace.CORNERS);
		for (int corner = 0; corner < EarthFace.CORNERS; corner++) {
			int i = (int) (cell[0] * (grid - 1)) + (EarthFace.cornerA(corner) + 1) / 2;
			int j = (int) (cell[1] * (grid - 1)) + (EarthFace.cornerB(corner) + 1) / 2;
			Vector3f position = face.point(2.0F * i / grid - 1.0F, 2.0F * j / grid - 1.0F).mul(geometry.vertexScale());
			polygon.add(mvp.transform(new Vector4d(position.x, position.y, position.z, 1.0)));
		}
		List<Vector4d> clipped = new ArrayList<>(8);
		for (int k = 0; k < polygon.size(); k++) {
			Vector4d p = polygon.get(k);
			Vector4d q = polygon.get((k + 1) % polygon.size());
			boolean pIn = p.w > NEAR;
			boolean qIn = q.w > NEAR;
			if (pIn) {
				clipped.add(p);
			}
			if (pIn != qIn) {
				double t = (NEAR - p.w) / (q.w - p.w);
				clipped.add(new Vector4d(p).lerp(q, t));
			}
		}
		if (clipped.size() < 3) {
			return null;
		}
		double area = 0.0;
		double scale = 0.0;
		for (int k = 0; k < clipped.size(); k++) {
			Vector4d p = clipped.get(k);
			Vector4d q = clipped.get((k + 1) % clipped.size());
			double term = (p.x / p.w) * (q.y / q.w) - (q.x / q.w) * (p.y / p.w);
			area += term;
			scale += Math.abs(term);
		}
		return new double[] {0.5 * area, 0.5 * scale};
	}

	/** Distance au centre sur un axe ; {@code planeOf} : coque dont c'est exactement le plan, ou −1. */
	private record Level(double distance, int planeOf) {
	}

	/** Une coque telle que dessinée : cases par côté de face, échelle des sommets, demi-arête de la matrice et faces tournées vers l'œil selon le CPU. */
	private record Shell(String name, int grid, float vertexScale, double matrixHalfSize, int towardEye) {
		static Shell of(Imposter imposter, int shell) {
			if (shell == 0) {
				return new Shell("Terre", EarthLight.GRID, 1.0F, imposter.halfSize(), imposter.visibleFaces());
			}
			if (shell == 1) {
				double half = EarthShells.cloudHalfSize(imposter);
				return new Shell("nuages", EarthLight.GRID, 1.0F, half, EarthShells.facesTowardEye(imposter, half));
			}
			int layer = shell - 2;
			return new Shell("atmosphère " + (layer + 1), EarthLight.ATMOSPHERE_GRID, EarthShells.atmosphereVertexScale(layer),
				imposter.halfSize(), EarthShells.facesTowardEye(imposter, EarthShells.atmosphereHalfSize(imposter, layer)));
		}
	}

	/** Comptes du test : faces jugées et cas couverts. */
	private static final class Tally {
		int judged;
		int front;
		int exactPlanes;
		/** Plus grande largeur angulaire possible (radians) d'une face dont l'œil est dans le plan. */
		double widestEdgeOn;
		/** Par coque : œil hors de la Terre et dans la coque (aucune de ses faces tournée vers lui). */
		final int[] insideShell = new int[SHELLS];
		/** Œil dans la seule dernière couche : hors de toutes les autres coques, dans celle-ci. */
		int onlyOutermost;
		/** Œil près d'une arête (deux faces de la Terre tournées vers lui) ou d'un coin (trois). */
		int edges;
		int corners;

		void cases(int chosenAxes, int[] towardEye) {
			if (towardEye[0] == 0) {
				return;
			}
			for (int shell = 1; shell < SHELLS; shell++) {
				insideShell[shell] += towardEye[shell] == 0 ? 1 : 0;
			}
			if (towardEye[SHELLS - 1] == 0 && towardEye[SHELLS - 2] != 0) {
				onlyOutermost++;
			}
			int earth = Integer.bitCount(towardEye[0]);
			edges += chosenAxes >= 2 && earth == 2 ? 1 : 0;
			corners += chosenAxes == 3 && earth == 3 ? 1 : 0;
		}
	}
}
