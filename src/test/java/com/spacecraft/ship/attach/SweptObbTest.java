package com.spacecraft.ship.attach;

import static org.junit.jupiter.api.Assertions.assertEquals;

import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.junit.jupiter.api.Test;

/**
 * Premier nouveau contact d'une boîte balayée ({@link SweptContact}, {@link SweptObb}) : mur fin franchi d'un pas de 4 blocs,
 * contact de surface, bloc déjà recoupé au départ ; et, sous 45° de lacet, ce que la boîte locale englobante ferait de travers
 * (bloc ignoré parce qu'elle le recoupe au départ alors que la vraie boîte non, contact annoncé là où la vraie boîte passe).
 */
class SweptObbTest {
	private static final double H = Math.sqrt(0.5);
	/** Boîte du joueur (0,6 × 1,8 × 0,6) vue dans le repère d'un vaisseau tourné de 45° autour de y. */
	private static final Vec3[] YAW_45 = {new Vec3(H, 0.0, -H), new Vec3(0.0, 1.0, 0.0), new Vec3(H, 0.0, H)};
	private static final Vec3[] FLAT = {new Vec3(1.0, 0.0, 0.0), new Vec3(0.0, 1.0, 0.0), new Vec3(0.0, 0.0, 1.0)};
	private static final double[] PLAYER = {0.3, 0.9, 0.3};

	private static double obb(Vec3 center, Vec3[] axes, Vec3 delta, VoxelShape shape) {
		SweptObb.Obb box = new SweptObb.Obb(center, axes, PLAYER);
		SweptObb sweep = new SweptObb(box, box, delta);
		sweep.accept(shape);
		return sweep.first();
	}

	/** La même chose avec la boîte alignée qui englobe la boîte orientée (ce que fait {@code toLocalAabb}). */
	private static double enclosing(Vec3 center, Vec3[] axes, Vec3 delta, VoxelShape shape) {
		SweptContact sweep = new SweptContact(new SweptObb.Obb(center, axes, PLAYER).bounds(), delta);
		sweep.accept(shape);
		return sweep.first();
	}

	@Test
	void thinWallIsNotSkippedByALongStep() {
		VoxelShape wall = Shapes.create(new AABB(2.0, 0.0, 0.0, 3.0, 2.0, 1.0));
		Vec3 center = new Vec3(0.0, 0.9, 0.5);
		Vec3 delta = new Vec3(4.0, 0.0, 0.0);
		// Face avant à x = 0,3, mur à x = 2 : contact après 1,7 bloc sur 4.
		assertEquals(0.425, obb(center, FLAT, delta, wall), 1.0e-12);
		assertEquals(0.425, enclosing(center, FLAT, delta, wall), 1.0e-12);
	}

	@Test
	void surfaceContactIsNotAContact() {
		VoxelShape wall = Shapes.create(new AABB(2.0, 0.0, 0.0, 3.0, 2.0, 1.0));
		Vec3 touching = new Vec3(1.7, 0.9, 0.5);
		Vec3 along = new Vec3(0.0, 0.0, 3.0);
		assertEquals(SweptContact.NONE, obb(touching, FLAT, along, wall));
		assertEquals(SweptContact.NONE, enclosing(touching, FLAT, along, wall));
	}

	@Test
	void blockAlreadyOverlappedAtTheStartIsIgnored() {
		// Arête de la boîte tournée face au coin (1, 1) : x + z = 2,2 − 0,3·√2 ≈ 1,776 < 2 : elle recoupe déjà le bloc.
		assertEquals(SweptContact.NONE, obb(new Vec3(1.1, 0.9, 1.1), YAW_45, new Vec3(-2.0, 0.0, 0.0), Shapes.block()));
	}

	@Test
	void rotatedBoxEntersABlockItsEnclosingBoxAlreadyOverlaps() {
		// Centre (1,3 ; 1,3) : la vraie boîte est à 0,124 bloc du coin (1, 1), la boîte englobante (demi-côté 0,424) recoupe déjà
		// le bloc. En descendant de 2 blocs en z, l'arête x + z = 2,6 − 0,3·√2 − d touche le coin pour d = 0,6 − 0,3·√2.
		Vec3 center = new Vec3(1.3, 0.9, 1.3);
		Vec3 delta = new Vec3(0.0, 0.0, -2.0);
		assertEquals((0.6 - 0.3 * Math.sqrt(2.0)) / 2.0, obb(center, YAW_45, delta, Shapes.block()), 1.0e-9);
		// La boîte englobante ignore ce bloc (recoupé au départ) : le joueur le traverserait.
		assertEquals(SweptContact.NONE, enclosing(center, YAW_45, delta, Shapes.block()));
	}

	@Test
	void rotatedBoxPassingCloseToABlockIsNotStopped() {
		// Vers le coin (1, 1) jusqu'au centre (1,25 ; 1,25) : la vraie boîte s'arrête à 0,05 bloc du coin ; l'englobante y entre.
		Vec3 center = new Vec3(1.6, 0.9, 1.6);
		Vec3 delta = new Vec3(-0.35, 0.0, -0.35);
		assertEquals(SweptContact.NONE, obb(center, YAW_45, delta, Shapes.block()));
		assertEquals((0.6 - 0.3 * Math.sqrt(2.0)) / 0.35, enclosing(center, YAW_45, delta, Shapes.block()), 1.0e-9);
	}

	@Test
	void reorientedBoxContainsTheStartBox() {
		SweptObb.Obb start = new SweptObb.Obb(Vec3.ZERO, FLAT, PLAYER);
		SweptObb.Obb same = start.alignedWith(new SweptObb.Obb(Vec3.ZERO, FLAT, PLAYER));
		assertEquals(0.3, same.half[0], 1.0e-12);
		assertEquals(0.9, same.half[1], 1.0e-12);
		SweptObb.Obb turned = start.alignedWith(new SweptObb.Obb(Vec3.ZERO, YAW_45, PLAYER));
		assertEquals(0.6 * H, turned.half[0], 1.0e-12);
		assertEquals(0.9, turned.half[1], 1.0e-12);
		assertEquals(0.6 * H, turned.half[2], 1.0e-12);
	}
}
