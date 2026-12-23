package com.spacecraft.client.mixin;

import net.minecraft.client.resources.model.cuboid.CuboidFace;
import net.minecraft.client.resources.model.cuboid.FaceBakery;
import net.minecraft.core.Direction;
import org.joml.Vector3fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Accesseur (sans changement de comportement) : UV par défaut d'une face sans {@code uv} ({@code FaceBakery#defaultFaceUV}, visibilité
 * paquet). Le levier L2 ({@code MultiCellPartGeometry}, docs/MULTICELL_L2_DESIGN.md §4.1) enregistre les UV que la première surcharge de
 * {@code FaceBakery#bakeQuad} aurait passées à la seconde, pour rejouer celle-ci à chaque rotation.
 */
@Mixin(FaceBakery.class)
public interface FaceBakeryAccessor {
	@Invoker("defaultFaceUV")
	static CuboidFace.UVs spacecraft$defaultFaceUV(Vector3fc from, Vector3fc to, Direction facing) {
		throw new AssertionError("FaceBakeryAccessor non appliqué");
	}
}
