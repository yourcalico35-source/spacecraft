package com.spacecraft.client.render.connected;

import java.util.List;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.client.renderer.v1.mesh.QuadEmitter;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.Direction;
import org.jspecify.annotations.Nullable;

/**
 * Part d'un bloc peint, à une position donnée ({@link ConnectedModel#resolve}). Ses quads prennent {@code color} (0xFFRRGGBB) à
 * l'émission : ici pour les chunks, dans {@code ShipMeshBuilder} à bord. {@code whole} : tous (couleur seule) ; sinon,
 * ceux d'indice de teinte {@link #TINT}, et les reflets gardent la couleur de leur texture.
 */
public record PaintedPart(BlockStateModelPart base, List<BakedQuad>[] faces, @BakedQuad.MaterialFlags int materialFlags, int color, boolean whole)
	implements BlockStateModelPart {
	/** Indice de teinte des quads à colorer d'une finition. */
	static final int TINT = 0;

	/** Couleur à appliquer à {@code quad}, un des quads de la part ; −1 (blanc) : la garder telle quelle. */
	public int color(BakedQuad quad) {
		return whole || quad.materialInfo().tintIndex() == TINT ? color : -1;
	}

	@Override
	public List<BakedQuad> getQuads(@Nullable Direction direction) {
		return faces[direction == null ? 6 : direction.ordinal()];
	}

	@Override
	public void emitQuads(QuadEmitter emitter, Predicate<@Nullable Direction> cullTest) {
		emitter.pushTransform(quad -> {
			if (whole || quad.tintIndex() == TINT) {
				quad.multiplyColor(color);
				quad.tintIndex(-1);
			}
			return true;
		});
		BlockStateModelPart.super.emitQuads(emitter, cullTest);
		emitter.popTransform();
	}

	@Override
	public boolean useAmbientOcclusion() {
		return base.useAmbientOcclusion();
	}

	@Override
	public Material.Baked particleMaterial() {
		return base.particleMaterial();
	}
}
