package com.spacecraft.client.render.connected;

import java.util.List;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.Direction;
import org.jspecify.annotations.Nullable;

/**
 * Part d'un bloc raccordé à ses voisins, à une position donnée ({@link ConnectedModel#resolve}) : les quads des seules faces visibles, par
 * face du cube ({@code Direction#ordinal}), puis les faces inclinées ou intérieures (rang 6).
 */
record ConnectedPart(BlockStateModelPart base, List<BakedQuad>[] faces, @BakedQuad.MaterialFlags int materialFlags) implements BlockStateModelPart {
	@Override
	public List<BakedQuad> getQuads(@Nullable Direction direction) {
		return faces[direction == null ? 6 : direction.ordinal()];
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
