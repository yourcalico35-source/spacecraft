package com.spacecraft.client.logic.screen;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.logic.screen.ScreenSize;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * Plan du texte d'un écran dans le repère de sa grille (monde ou vaisseau), pour l'une de ses 24 orientations : coin haut gauche vu de
 * face, juste devant la dalle (z = 12,5 dans le modèle ; le cadre avance jusqu'à 12).
 */
record ScreenPlane(Vec3 corner, Vec3 center, Direction front, Direction up, AABB bounds) {
	/** Fonds des barres, en blocs dans le modèle ; le texte passe un peu devant ({@link ScreenLayout}). */
	private static final double DEPTH = 12.48 / 16.0;
	private static final float SCALE = 1.0F / ScreenSize.POINTS_PER_BLOCK;
	/** Largeur du cadre, en blocs. */
	private static final double FRAME = 1.0 / 16.0;

	/** Écran de cette taille et de cette orientation, dont la case principale est en {@code pos}. */
	static ScreenPlane of(ScreenSize size, ShapeOrientation orientation, BlockPos pos) {
		Footprint footprint = size.spec().footprint();
		double width = size.width() * (double) SCALE;
		double height = size.height() * (double) SCALE;
		// Vu de face (depuis le nord), la gauche est à l'est du modèle.
		Vec3 corner = FootprintBlock.toGrid(footprint, orientation, pos, new Vec3(FRAME + width, FRAME + height, DEPTH));
		Vec3 opposite = FootprintBlock.toGrid(footprint, orientation, pos, new Vec3(FRAME, FRAME, DEPTH));
		return new ScreenPlane(corner, corner.lerp(opposite, 0.5), orientation.north(), orientation.up(),
			new AABB(corner, opposite).inflate(FRAME));
	}

	/** Côté d'un cube centré sur l'écran qui le contient quelle que soit l'orientation de sa grille. */
	double reach() {
		return Math.sqrt(bounds.getXsize() * bounds.getXsize() + bounds.getYsize() * bounds.getYsize() + bounds.getZsize() * bounds.getZsize());
	}

	/** La caméra (repère de la grille) voit-elle la face de l'écran ? */
	boolean isFacing(Vec3 camera) {
		return (camera.x - corner.x) * front.getStepX() + (camera.y - corner.y) * front.getStepY() + (camera.z - corner.z) * front.getStepZ() > 0.0;
	}

	/** Passage des points de police (y vers le bas, z vers le lecteur) à la grille vue depuis {@code origin}. */
	Matrix4f matrix(Vec3 origin) {
		// Droite du lecteur : l'ouest du modèle, soit haut × avant.
		float rightX = up.getStepY() * front.getStepZ() - up.getStepZ() * front.getStepY();
		float rightY = up.getStepZ() * front.getStepX() - up.getStepX() * front.getStepZ();
		float rightZ = up.getStepX() * front.getStepY() - up.getStepY() * front.getStepX();
		return new Matrix4f(
			rightX * SCALE, rightY * SCALE, rightZ * SCALE, 0.0F,
			-up.getStepX() * SCALE, -up.getStepY() * SCALE, -up.getStepZ() * SCALE, 0.0F,
			front.getStepX() * SCALE, front.getStepY() * SCALE, front.getStepZ() * SCALE, 0.0F,
			(float) (corner.x - origin.x), (float) (corner.y - origin.y), (float) (corner.z - origin.z), 1.0F);
	}
}
