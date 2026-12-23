package com.spacecraft.client.render.ship;

import com.spacecraft.client.render.connected.PaintView;
import com.spacecraft.ship.light.ShipLightEngine;
import com.spacecraft.ship.math.ShipTransform;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Vue « niveau » des blocs d'un vaisseau pour la tessellation ({@code ModelBlockRenderer}).
 *
 * <p>Coordonnées : les positions demandées sont {@code seedOrigin + local}, c'est-à-dire les positions monde
 * des blocs au moment de l'assemblage. Ainsi les variantes aléatoires de modèle et les décalages
 * ({@code getSeed}, {@code getOffset}) sont identiques avant et après l'assemblage.
 *
 * <p>Les voisins sont ceux du vaisseau (élimination des faces internes et occlusion ambiante corrects), lus dans un
 * instantané ({@link SectionSnapshot}, P8 lot F1 : la tessellation tourne sur un fil de maillage, jamais sur le stockage
 * vivant) ; hors du vaisseau, c'est de l'air. La lumière du ciel est neutre (15) et celle des blocs est la lumière interne
 * du vaisseau ({@link ShipLightEngine}, P8 lot F3 ; 0 sans émetteur) : la lumière réelle du monde est appliquée à
 * l'émission, par section, ce qui la garde dynamique sans reconstruire le maillage.
 * L'ombrage directionnel (cardinal) est neutralisé ici et appliqué à l'émission selon l'orientation monde
 * de chaque face.
 *
 * <p>Une instance par section maillée et par fil (positions de travail mutables).
 */
public final class ShipBlockAndTintGetter implements BlockAndTintGetter, PaintView {
	/** Aucun assombrissement par face : appliqué plus tard selon l'orientation du vaisseau. */
	public static final CardinalLighting FLAT_LIGHTING = new CardinalLighting(1.0F, 1.0F, 1.0F, 1.0F, 1.0F, 1.0F);
	private static final int NEUTRAL_SKY = 15;

	private final SectionSnapshot blocks;
	private final ShipLightEngine.Field light;
	private final BlockPos seedOrigin;
	private final ClientLevel level;
	private final ShipTransform transform;
	private final BlockPos.MutableBlockPos scratch = new BlockPos.MutableBlockPos();
	private final Vector3d scratchVector = new Vector3d();

	ShipBlockAndTintGetter(SectionSnapshot blocks, ShipLightEngine.Field light, BlockPos seedOrigin, ClientLevel level, ShipTransform transform) {
		this.blocks = blocks;
		this.light = light;
		this.seedOrigin = seedOrigin;
		this.level = level;
		this.transform = transform;
	}

	/** Position passée au moteur de rendu pour un bloc local. */
	public BlockPos.MutableBlockPos toGetterPos(int localX, int localY, int localZ, BlockPos.MutableBlockPos dest) {
		return dest.set(seedOrigin.getX() + localX, seedOrigin.getY() + localY, seedOrigin.getZ() + localZ);
	}

	@Override
	public BlockState getBlockState(BlockPos pos) {
		return blocks.getBlockState(pos.getX() - seedOrigin.getX(), pos.getY() - seedOrigin.getY(), pos.getZ() - seedOrigin.getZ());
	}

	@Override
	public int paint(BlockPos pos) {
		return blocks.getPaint(pos.getX() - seedOrigin.getX(), pos.getY() - seedOrigin.getY(), pos.getZ() - seedOrigin.getZ());
	}

	@Override
	public boolean painted() {
		return blocks.painted();
	}

	@Override
	public FluidState getFluidState(BlockPos pos) {
		return getBlockState(pos).getFluidState();
	}

	@Override
	public @Nullable BlockEntity getBlockEntity(BlockPos pos) {
		// Règle R4 : aucune block entity côté client pour les blocs de vaisseau.
		return null;
	}

	@Override
	public int getBrightness(LightLayer layer, BlockPos pos) {
		if (layer == LightLayer.SKY) {
			return NEUTRAL_SKY;
		}
		return light.get(pos.getX() - seedOrigin.getX(), pos.getY() - seedOrigin.getY(), pos.getZ() - seedOrigin.getZ());
	}

	@Override
	public LevelLightEngine getLightEngine() {
		return LevelLightEngine.EMPTY;
	}

	@Override
	public CardinalLighting cardinalLighting() {
		return FLAT_LIGHTING;
	}

	/** Teinte (herbe, feuillage, eau…) du biome sous la position monde actuelle du bloc. */
	@Override
	public int getBlockTint(BlockPos pos, ColorResolver color) {
		transform.localToWorld(pos.getX() - seedOrigin.getX() + 0.5, pos.getY() - seedOrigin.getY() + 0.5,
			pos.getZ() - seedOrigin.getZ() + 0.5, scratchVector);
		return level.getBlockTint(scratch.set(scratchVector.x, scratchVector.y, scratchVector.z), color);
	}

	@Override
	public int getHeight() {
		return level.getHeight();
	}

	@Override
	public int getMinY() {
		return level.getMinY();
	}
}
