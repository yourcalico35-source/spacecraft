package com.spacecraft.client.suit.look.model;

import static com.spacecraft.client.suit.look.model.Material.DETAIL;
import static com.spacecraft.client.suit.look.model.Material.EYES;
import static com.spacecraft.client.suit.look.model.Material.FABRIC;
import static com.spacecraft.client.suit.look.model.Material.GLOW;
import static com.spacecraft.client.suit.look.model.Material.MAIN;
import static com.spacecraft.client.suit.look.model.Material.METAL;

import net.minecraft.core.Direction;

/**
 * Casque repliable : calotte à crête, plaque de visage, deux yeux ronds, museau à ouïes et deux filtres. Ouvert, il n'en reste que le petit
 * boîtier derrière chaque oreille. Version allégée de celui de l'addon SpaceCraft Suit de Maxou, qui comptait plus de mille faces : ses
 * disques, ouïes et reliefs fins sont ici des faces simples ({@link PieceBuilder#flat}).
 */
final class FoldingHelmet {
	private FoldingHelmet() {
	}

	static void build(PieceBuilder b) {
		// Boîtiers derrière les oreilles : tout ce qui reste, casque ouvert.
		b.pair(METAL, -5.0F, -5.4F, 0.8F, 0.5F, 2.0F, 2.2F).hollow()
			.flat(GLOW, Direction.WEST, -5.04F, -4.8F, 1.4F, 0.3F, 0.8F, 1.0F)
			.flat(GLOW, Direction.EAST, 4.74F, -4.8F, 1.4F, 0.3F, 0.8F, 1.0F);
		b.folding();
		// Calotte et crête
		b.box(MAIN, -4.8F, -9.5F, -4.9F, 9.6F, 1.3F, 10.0F).without(Direction.UP)
			.box(MAIN, -3.5F, -10.2F, -5.4F, 7.0F, 1.0F, 9.4F)
			.box(MAIN, -2.0F, -10.7F, -5.3F, 4.0F, 0.7F, 7.9F)
			.tilt(-5.0F, -8.9F, 0, 0, 0, -45).flat(MAIN, Direction.DOWN, -5.9F, -9.3F, -4.9F, 1.8F, 0.8F, 10.0F)
			.tilt(5.0F, -8.9F, 0, 0, 0, 45).flat(MAIN, Direction.DOWN, 4.1F, -9.3F, -4.9F, 1.8F, 0.8F, 10.0F)
			.straight()
			// Côtés et nuque
			.pair(MAIN, -5.65F, -8.5F, -3.6F, 1.0F, 8.7F, 8.8F).hollow()
			.box(MAIN, -4.9F, -8.7F, 4.6F, 9.8F, 8.9F, 1.1F).without(Direction.NORTH)
			.flat(DETAIL, Direction.SOUTH, -3.6F, -2.6F, 5.6F, 7.2F, 2.4F, 0.15F)
			// Arceau autour de l'oreille, sur un fond sombre
			.pair(MAIN, -6.3F, -6.4F, 0.2F, 0.8F, 1.2F, 4.2F)
			.pair(MAIN, -6.3F, -5.4F, 3.2F, 0.8F, 5.4F, 1.2F)
			.flat(FABRIC, Direction.WEST, -5.7F, -5.2F, 0.4F, 0.1F, 2.2F, 2.8F)
			.flat(FABRIC, Direction.EAST, 5.6F, -5.2F, 0.4F, 0.1F, 2.2F, 2.8F);
		// Deux cartouches de chaque côté
		for (int i = 0; i < 2; i++) {
			b.pair(METAL, -6.15F, -2.9F + i * 1.35F, -3.2F + i * 0.4F, 0.8F, 0.95F, 4.6F);
		}
		// Arcade sourcilière, qui descend de chaque côté du visage
		b.box(MAIN, -4.9F, -8.9F, -6.5F, 9.8F, 1.3F, 2.2F).without(Direction.SOUTH)
			.tilt(-3.4F, -8.2F, -6.6F, 0, 0, 9).box(MAIN, -5.5F, -8.8F, -7.0F, 4.0F, 1.0F, 1.6F).without(Direction.SOUTH)
			.tilt(3.4F, -8.2F, -6.6F, 0, 0, -9).box(MAIN, 1.5F, -8.8F, -7.0F, 4.0F, 1.0F, 1.6F).without(Direction.SOUTH)
			.straight()
			.pair(MAIN, -5.8F, -8.4F, -6.2F, 1.1F, 5.6F, 3.0F).hollow()
			// Plaque de visage
			.box(DETAIL, -4.8F, -7.8F, -5.5F, 9.6F, 8.0F, 2.0F).without(Direction.SOUTH);
		for (int side = -1; side <= 1; side += 2) {
			// Œil : un disque de lumière cerclé de métal, sur un socle que le disque cache.
			float eye = side * 2.45F;
			b.box(MAIN, eye - 1.3F, -7.1F, -6.5F, 2.6F, 2.6F, 1.2F)
				.flatDisc(METAL, eye, -5.8F, -6.55F, 1.85F)
				.flatDisc(EYES, eye, -5.8F, -6.75F, 1.3F);
			// Filtre dirigé vers l'avant
			float filter = side * 3.5F;
			b.box(MAIN, filter - 1.0F, -1.9F, -7.0F, 2.0F, 2.0F, 2.2F)
				.flatDisc(METAL, filter, -0.9F, -7.05F, 1.45F)
				.flatDisc(FABRIC, filter, -0.9F, -7.25F, 1.0F);
		}
		// Museau à ouïes, bordé de métal
		b.box(METAL, -1.3F, -4.8F, -7.2F, 2.6F, 0.5F, 2.0F)
			.box(FABRIC, -1.4F, -4.4F, -7.0F, 2.8F, 1.6F, 1.8F)
			.box(FABRIC, -2.1F, -3.1F, -7.1F, 4.2F, 2.6F, 1.9F)
			.tilt(-1.7F, -3.6F, -6.4F, 0, 0, 24).box(METAL, -2.0F, -4.9F, -7.0F, 0.6F, 3.6F, 1.8F)
			.tilt(1.7F, -3.6F, -6.4F, 0, 0, -24).box(METAL, 1.4F, -4.9F, -7.0F, 0.6F, 3.6F, 1.8F)
			.straight();
		for (int i = 0; i < 4; i++) {
			float half = 1.0F + Math.min(i, 2) * 0.35F;
			b.flat(MAIN, Direction.NORTH, -half, -4.0F + i * 0.72F, -7.15F, half * 2, 0.36F, 0.1F);
		}
		b.box(METAL, -1.5F, -1.1F, -7.6F, 3.0F, 1.2F, 2.4F);
	}
}
