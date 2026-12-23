package com.spacecraft.client.render.connected;

import com.mojang.blaze3d.platform.Transparency;
import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.shape.ConnectedTiles;
import com.spacecraft.content.block.armor.shape.PolygonQuads;
import com.spacecraft.content.block.armor.shape.ShapeConnections;
import com.spacecraft.paint.PaintFinish;
import it.unimi.dsi.fastutil.HashCommon;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReferenceArray;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.Identifier;
import org.jetbrains.annotations.VisibleForTesting;
import org.joml.Vector3fc;
import org.jspecify.annotations.Nullable;

/**
 * Finitions de peinture (docs/PAINT_DESIGN.md) : textures {@code block/paint/<finition>_<variante>}, un jeu par rechargement des
 * ressources, commun à toutes les formes et à toutes les couleurs.
 * <ul>
 *   <li><b>Une texture couvre 2 × 2 blocs</b> : la parité de la position choisit le quart, le motif continue donc d'un bloc à l'autre.</li>
 *   <li><b>Bordures.</b> Les 47 cas de raccord ({@link ConnectedTiles}) ne prennent que 17 textures : une par combinaison de côtés libres
 *       ({@code 00} à {@code 15} : 1 gauche, 2 droite, 4 haut, 8 bas) et {@code inner}, les coins rentrants. Une face qui a un coin
 *       rentrant est découpée en quatre quarts, chacun avec sa texture. {@code alone} : cube sans aucun voisin raccordé (néon excepté),
 *       et seule texture des finitions sans bordure.</li>
 *   <li><b>Reflets</b> ({@code _overlay}) : posés sur la base, mêmes sommets, sans teinte. Base opaque et reflet ajouré, comme l'herbe sur
 *       le côté d'un bloc d'herbe vanilla.</li>
 * </ul>
 * <b>Peu de quads sont gardés</b> : toutes les combinaisons de forme, de tuile, de finition et de parité en feraient 2,5 millions, pour un
 * budget de 300 000 (docs/models/GUIDE_STYLE.md §8). Chaque maillage refait donc les siens à partir de {@link PolygonQuads}, sauf ceux des
 * {@value #RECENT} dernières faces : Sodium calcule la normale de chaque quad créé, et une coque répète souvent les mêmes faces. Partagé
 * entre fils sans verrou : une face est immuable, et deux fils qui la refont ensemble rendent les mêmes quads.
 */
final class PaintTileset {
	/** Rang, après les 47 tuiles, de la texture d'un cube sans voisin raccordé. */
	static final int ALONE = ConnectedTiles.COUNT;
	private static final int TILES = ConnectedTiles.COUNT + 1;
	private static final int PARITIES = 4;
	/** Faces gardées au plus (puissance de deux), de dix quads au plus chacune ; comptées par {@code ModelQuadBudgetTest}. */
	private static final int RECENT = 1024;

	private static final int FREE_LEFT = 1;
	private static final int FREE_RIGHT = 2;
	private static final int FREE_TOP = 4;
	private static final int FREE_BOTTOM = 8;
	private static final int VARIANT_INNER = 16;
	private static final int VARIANT_ALONE = 17;
	private static final int VARIANTS = 18;
	/** Décalage vers l'intérieur d'un côté raccordé dont la case voisine de la texture porte une bordure (un demi-pixel de texture). */
	private static final double INSET = 0.5 / 32.0;

	/** Finitions sans reflet, ou dont toutes les variantes se passent de reflet : {@code NO_OVERLAY}. */
	private static final String NO_OVERLAY = "..................";
	/**
	 * Reflet de chaque variante ({@code 00} à {@code 15}, {@code inner}, {@code alone}) : variante dont prendre l'image (chiffre
	 * hexadécimal, {@code i} : inner, {@code *} : alone), ou {@code .} : aucun. Beaucoup de reflets sont identiques : une image suffit.
	 */
	private static final Map<PaintFinish, String> OVERLAYS = new EnumMap<>(Map.of(
		PaintFinish.GLOSSY, ".....5.5.....5.5.*",
		PaintFinish.CHROME, "*127*127*127*127**",
		PaintFinish.CERAMIC, ".................*",
		PaintFinish.ANODIZED, "....456*....456*i*",
		PaintFinish.PEARL, "******************",
		PaintFinish.RUST, "******************",
		PaintFinish.NEON, ".123456789abcdefi*"));

	/** Par finition puis variante ; null pour {@link PaintFinish#STANDARD} et les variantes absentes. */
	private final BakedQuad.MaterialInfo @Nullable [][] bases;
	private final BakedQuad.MaterialInfo @Nullable [][] overlays;
	private final int flags;
	/** Une place par clé, à son empreinte : la face demandée en dernier y remplace la précédente. */
	private final AtomicReferenceArray<Face> recent = new AtomicReferenceArray<>(RECENT);

	private PaintTileset(BakedQuad.MaterialInfo[][] bases, BakedQuad.MaterialInfo[][] overlays, int flags) {
		this.bases = bases;
		this.overlays = overlays;
		this.flags = flags;
	}

	/** Une face gardée ; {@code key} : sa finition, sa tuile, son polygone et sa parité. */
	private record Face(int key, List<BakedQuad> quads) {
	}

	/** Clé partagée du baker : un jeu par rechargement. */
	record Key() implements ModelBaker.SharedOperationKey<PaintTileset> {
		@Override
		public PaintTileset compute(ModelBaker baker) {
			PaintFinish[] finishes = PaintFinish.values();
			BakedQuad.MaterialInfo[][] bases = new BakedQuad.MaterialInfo[finishes.length][];
			BakedQuad.MaterialInfo[][] overlays = new BakedQuad.MaterialInfo[finishes.length][];
			int flags = 0;
			for (PaintFinish finish : finishes) {
				if (finish == PaintFinish.STANDARD) {
					continue;
				}
				BakedQuad.MaterialInfo[] base = new BakedQuad.MaterialInfo[VARIANTS];
				BakedQuad.MaterialInfo[] overlay = new BakedQuad.MaterialInfo[VARIANTS];
				for (int variant = finish.framed() ? 0 : VARIANT_ALONE; variant < VARIANTS; variant++) {
					base[variant] = material(baker, texture(finish, variant), PaintedPart.TINT, finish.emission());
					flags |= base[variant].flags();
					Identifier image = overlayTexture(finish, variant);
					if (image != null) {
						overlay[variant] = material(baker, image, -1, finish.emission());
						flags |= overlay[variant].flags();
					}
				}
				bases[finish.ordinal()] = base;
				overlays[finish.ordinal()] = overlay;
			}
			return new PaintTileset(bases, overlays, flags);
		}

		private static BakedQuad.MaterialInfo material(ModelBaker baker, Identifier texture, int tint, int emission) {
			Material.Baked baked = baker.materials().get(new Material(texture, false), () -> "peinture " + texture);
			Transparency transparency = baked.sprite().contents().transparency();
			return baker.interner().materialInfo(BakedQuad.MaterialInfo.of(baked, transparency, tint, true, emission));
		}
	}

	/** Texture de base d'une variante (0 à 15 : côtés libres, puis {@code inner} et {@code alone}). */
	@VisibleForTesting
	static Identifier texture(PaintFinish finish, int variant) {
		String name = variant == VARIANT_ALONE ? "alone" : variant == VARIANT_INNER ? "inner" : String.format(Locale.ROOT, "%02d", variant);
		return SpaceCraft.id("block/paint/" + finish.getSerializedName() + "_" + name);
	}

	/** Texture du reflet d'une variante, ou null. */
	@VisibleForTesting
	static @Nullable Identifier overlayTexture(PaintFinish finish, int variant) {
		char image = OVERLAYS.getOrDefault(finish, NO_OVERLAY).charAt(variant);
		return image == '.' ? null
			: texture(finish, image == '*' ? VARIANT_ALONE : image == 'i' ? VARIANT_INNER : Character.digit(image, 16)).withSuffix("_overlay");
	}

	/** Parité de la position dans le plan de la face, qui choisit le quart de la texture. */
	static int parity(BlockPos pos, Direction direction) {
		return switch (direction.getAxis()) {
			case X -> pos.getZ() & 1 | (pos.getY() & 1) << 1;
			case Y -> pos.getX() & 1 | (pos.getZ() & 1) << 1;
			case Z -> pos.getX() & 1 | (pos.getY() & 1) << 1;
		};
	}

	/**
	 * Quads (immuables) du polygone : base, puis reflets. {@code tile} : tuile de raccord ({@link ConnectedTiles}) ou {@link #ALONE},
	 * toujours {@link #ALONE} pour une finition sans bordure.
	 */
	List<BakedQuad> quads(PaintFinish finish, int tile, int polygon, int parity) {
		int key = ((finish.ordinal() * TILES + tile) * ShapeConnections.polygonCount() + polygon) * PARITIES + parity;
		int slot = HashCommon.mix(key) & RECENT - 1;
		Face face = recent.get(slot);
		if (face == null || face.key() != key) {
			face = new Face(key, bake(finish, tile, polygon, parity));
			recent.set(slot, face);
		}
		return face.quads();
	}

	private List<BakedQuad> bake(PaintFinish finish, int tile, int polygon, int parity) {
		List<BakedQuad> output = new ArrayList<>(4);
		int mask = tile == ALONE ? 0 : ConnectedTiles.mask(tile);
		int variant = tile == ALONE ? VARIANT_ALONE : free(mask);
		int inner = innerCorners(mask);
		addLayer(bases[finish.ordinal()], variant, inner, polygon, parity, output);
		addLayer(overlays[finish.ordinal()], variant, inner, polygon, parity, output);
		return List.copyOf(output);
	}

	private static void addLayer(BakedQuad.@Nullable MaterialInfo[] layer, int variant, int inner, int polygon, int parity, List<BakedQuad> output) {
		if (inner == 0) {
			addPiece(layer, variant, PolygonQuads.whole(polygon), polygon, parity, output);
			return;
		}
		for (int quarter = 0; quarter < 4; quarter++) {
			addPiece(layer, (inner >> quarter & 1) != 0 ? VARIANT_INNER : variant, PolygonQuads.quarter(polygon, quarter), polygon, parity, output);
		}
	}

	/** Un morceau de face, entière ou quart, avec la texture de sa variante. */
	private static void addPiece(BakedQuad.@Nullable MaterialInfo[] layer, int variant, PolygonQuads.Quad[] shapes, int polygon, int parity,
		List<BakedQuad> output) {
		BakedQuad.MaterialInfo material = layer[variant];
		if (material == null) {
			return;
		}
		Direction direction = ShapeConnections.polygonDirection(polygon);
		TextureAtlasSprite sprite = material.sprite();
		int free = variant < VARIANT_INNER ? variant : 0;
		for (PolygonQuads.Quad shape : shapes) {
			Vector3fc[] positions = shape.positions();
			output.add(new BakedQuad(positions[0], positions[1], positions[2], positions[3], uv(shape, 0, free, parity, sprite),
				uv(shape, 1, free, parity, sprite), uv(shape, 2, free, parity, sprite), uv(shape, 3, free, parity, sprite), direction, material));
		}
	}

	/** Côtés libres d'un masque de raccord, dans l'ordre des noms de textures. */
	private static int free(int mask) {
		return ((mask & ConnectedTiles.LEFT) == 0 ? FREE_LEFT : 0) | ((mask & ConnectedTiles.RIGHT) == 0 ? FREE_RIGHT : 0)
			| ((mask & ConnectedTiles.TOP) == 0 ? FREE_TOP : 0) | ((mask & ConnectedTiles.BOTTOM) == 0 ? FREE_BOTTOM : 0);
	}

	/** Coins rentrants (deux côtés raccordés, coin ouvert), un bit par quart : colonne + 2 × ligne. */
	private static int innerCorners(int mask) {
		return inner(mask, ConnectedTiles.TOP | ConnectedTiles.LEFT, ConnectedTiles.TOP_LEFT)
			| inner(mask, ConnectedTiles.TOP | ConnectedTiles.RIGHT, ConnectedTiles.TOP_RIGHT) << 1
			| inner(mask, ConnectedTiles.BOTTOM | ConnectedTiles.LEFT, ConnectedTiles.BOTTOM_LEFT) << 2
			| inner(mask, ConnectedTiles.BOTTOM | ConnectedTiles.RIGHT, ConnectedTiles.BOTTOM_RIGHT) << 3;
	}

	private static int inner(int mask, int sides, int corner) {
		return (mask & sides) == sides && (mask & corner) == 0 ? 1 : 0;
	}

	/** Coordonnées de texture d'un sommet. {@code free} : côtés libres de la variante. */
	private static long uv(PolygonQuads.Quad shape, int vertex, int free, int parity, TextureAtlasSprite sprite) {
		double u = halved(shape.us()[vertex], parity & 1, (free & FREE_LEFT) != 0, (free & FREE_RIGHT) != 0);
		double v = halved(shape.vs()[vertex], parity >> 1, (free & FREE_TOP) != 0, (free & FREE_BOTTOM) != 0);
		return UVPair.pack(sprite.getU((float) u), sprite.getV((float) v));
	}

	/**
	 * Coordonnée d'une face ramenée dans sa moitié de la texture. Côté raccordé en face d'un côté libre : la case voisine de la texture y
	 * porte une bordure, que le filtrage laisserait voir comme un trait fin ; la face s'arrête un demi-pixel avant.
	 */
	private static double halved(double coordinate, int half, boolean freeLow, boolean freeHigh) {
		double low = !freeLow && freeHigh ? INSET : 0.0;
		double high = !freeHigh && freeLow ? 1.0 - INSET : 1.0;
		return (half + low + coordinate * (high - low)) / 2.0;
	}

	/** Drapeaux de matériau de l'ensemble des textures. */
	@BakedQuad.MaterialFlags
	int materialFlags() {
		return flags;
	}
}
