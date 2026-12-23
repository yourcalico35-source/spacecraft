package com.spacecraft.client.render.connected;

import com.google.common.annotations.VisibleForTesting;
import com.mojang.blaze3d.platform.Transparency;
import com.spacecraft.content.block.armor.shape.ConnectedTiles;
import com.spacecraft.content.block.armor.shape.PolygonQuads;
import com.spacecraft.content.block.armor.shape.ShapeConnections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReferenceArray;
import java.util.function.Consumer;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.Direction;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

/**
 * Les 47 tuiles d'une texture connectée ({@code <préfixe>_00} à {@code <préfixe>_46}, {@link ConnectedTiles}) et leurs quads, un jeu par
 * texture et par rechargement des ressources, partagé par toutes les formes du matériau. Un bloc peint sans finition reprend les quads du
 * bloc nu ; la vitre peinte a son propre jeu, qui ne garde pas ses quads ({@link Key#kept}).
 * <ul>
 *   <li>Cuisson ({@link Key}, pendant {@code ModelBakery#bakeModels} seulement) : les sprites et leur {@code MaterialInfo}. Rien d'autre
 *       ne touche au baker ni aux pixels.</li>
 *   <li>Quads ({@link #quads}, au maillage, sur n'importe quel fil) : à la demande, un emplacement par polygone et par tuile
 *       ({@link AtomicReferenceArray}, lecture sans verrou). Une cuisson concurrente perdante est jetée. Un jeu qui ne garde pas ses
 *       quads les refait à chaque maillage. Seuls les champs u0/u1/v0/v1 des sprites sont lus :
 *       sûr même pendant un rechargement (docs/MULTICELL_L2_DESIGN.md §1.4).</li>
 * </ul>
 * Le cache vit dans les modèles cuits : un rechargement (F3 + T, pack de ressources) en repart d'un neuf avec ses modèles.
 */
final class ConnectedTileset {
	private final Material tiles;
	private final BakedQuad.MaterialInfo[] materials;
	private final int flags;
	/** Null : quads refaits à chaque maillage. */
	private final @Nullable AtomicReferenceArray<List<BakedQuad>> quads;

	private ConnectedTileset(Material tiles, BakedQuad.MaterialInfo[] materials, boolean kept) {
		this.tiles = tiles;
		this.materials = materials;
		this.quads = kept ? new AtomicReferenceArray<>(ShapeConnections.polygonCount() * ConnectedTiles.COUNT) : null;
		int all = 0;
		for (BakedQuad.MaterialInfo material : materials) {
			all |= material.flags();
		}
		this.flags = all;
	}

	/**
	 * Clé partagée du baker : un jeu de tuiles par préfixe et par rechargement. {@code kept} : garder les quads cuits, au plus 19 520 par
	 * jeu, comptés dans le budget des modèles ({@code ModelQuadBudgetTest}).
	 */
	record Key(Material tiles, boolean kept) implements ModelBaker.SharedOperationKey<ConnectedTileset> {
		@Override
		public ConnectedTileset compute(ModelBaker baker) {
			BakedQuad.MaterialInfo[] materials = new BakedQuad.MaterialInfo[ConnectedTiles.COUNT];
			for (int tile = 0; tile < materials.length; tile++) {
				Material material = new Material(tiles.sprite().withSuffix(String.format(Locale.ROOT, "_%02d", tile)), tiles.forceTranslucent());
				Material.Baked baked = baker.materials().get(material, () -> ConnectedModel.Unbaked.ID + " " + tiles.sprite());
				materials[tile] = baker.interner().materialInfo(BakedQuad.MaterialInfo.of(baked, baked.forceTranslucent()
					? Transparency.TRANSLUCENT : baked.sprite().contents().transparency(), -1, true, 0));
			}
			return new ConnectedTileset(tiles, materials, kept);
		}
	}

	/** Toutes les tuiles sont-elles dans l'atlas des blocs ? Sinon le modèle ne se raccorde pas (les chunks n'ont que cet atlas). */
	boolean inBlockAtlas() {
		for (BakedQuad.MaterialInfo material : materials) {
			if (!material.sprite().atlasLocation().equals(TextureAtlas.LOCATION_BLOCKS)) {
				return false;
			}
		}
		return true;
	}

	/** Quads (immuables) du polygone {@code polygon} avec la tuile {@code tile}. */
	List<BakedQuad> quads(int polygon, int tile) {
		if (quads == null) {
			return bake(polygon, materials[tile]);
		}
		int slot = polygon * ConnectedTiles.COUNT + tile;
		List<BakedQuad> known = quads.get(slot);
		if (known != null) {
			return known;
		}
		List<BakedQuad> baked = bake(polygon, materials[tile]);
		List<BakedQuad> witness = quads.compareAndExchange(slot, null, baked);
		return witness != null ? witness : baked;
	}

	private static List<BakedQuad> bake(int polygon, BakedQuad.MaterialInfo material) {
		Direction direction = ShapeConnections.polygonDirection(polygon);
		TextureAtlasSprite sprite = material.sprite();
		PolygonQuads.Quad[] shapes = PolygonQuads.whole(polygon);
		BakedQuad[] result = new BakedQuad[shapes.length];
		for (int q = 0; q < shapes.length; q++) {
			PolygonQuads.Quad shape = shapes[q];
			long[] uvs = new long[4];
			for (int i = 0; i < 4; i++) {
				uvs[i] = UVPair.pack(sprite.getU((float) shape.us()[i]), sprite.getV((float) shape.vs()[i]));
			}
			Vector3fc[] positions = shape.positions();
			result[q] = new BakedQuad(positions[0], positions[1], positions[2], positions[3], uvs[0], uvs[1], uvs[2], uvs[3], direction, material);
		}
		return List.of(result);
	}

	/** Drapeaux de matériau de l'ensemble des tuiles. */
	@BakedQuad.MaterialFlags
	int materialFlags() {
		return flags;
	}

	/** Préfixe des tuiles (tests). */
	@VisibleForTesting
	Material tiles() {
		return tiles;
	}

	/** Sprite d'une tuile (tests). */
	@VisibleForTesting
	TextureAtlasSprite sprite(int tile) {
		return materials[tile].sprite();
	}

	/** Quads déjà cuits (tests). */
	@VisibleForTesting
	void forEachCached(Consumer<BakedQuad> action) {
		for (int slot = 0; slot < quads.length(); slot++) {
			List<BakedQuad> cached = quads.get(slot);
			if (cached != null) {
				cached.forEach(action);
			}
		}
	}
}
