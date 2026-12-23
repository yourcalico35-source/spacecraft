package com.spacecraft.client.render.connected;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.serialization.JsonOps;
import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.shape.ConnectedTileQuads;
import com.spacecraft.content.block.armor.shape.PolygonQuads;
import com.spacecraft.paint.PaintFinish;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.metadata.animation.FrameSize;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.ResolvedModel;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.client.resources.model.sprite.MaterialBaker;
import net.minecraft.resources.Identifier;
import org.joml.Vector3fc;

/**
 * Quads que la peinture garde en mémoire dans un monde qui contiendrait toutes les formes, dans toutes les orientations et tous les
 * voisinages, sous toutes les finitions. Compté en exécutant le vrai code du client ({@link PaintTileset}, {@link ConnectedTileset}), avec
 * des textures vides : une face est gardée si la redemander rend les mêmes objets.
 */
public final class PaintQuads {
	private PaintQuads() {
	}

	/**
	 * Pire cas, table des formes ({@link PolygonQuads}) comprise. {@code connected} : entrées {@code spacecraft:connected} des états de
	 * bloc. S'arrête peu après {@code limit} : la mémoire d'un cache trop grand n'y suffirait pas.
	 */
	public static int worstCase(Collection<JsonObject> connected, int limit) {
		Baker baker = new Baker();
		Set<ConnectedTileset> plain = Collections.newSetFromMap(new IdentityHashMap<>());
		Set<ConnectedTileset> painted = Collections.newSetFromMap(new IdentityHashMap<>());
		for (JsonObject entry : connected) {
			ConnectedModel.Unbaked unbaked = ConnectedModel.Unbaked.MAP_CODEC.codec().parse(JsonOps.INSTANCE, entry).getOrThrow();
			plain.add(ConnectedModel.plainTiles(unbaked, baker));
			painted.add(ConnectedModel.paintedTiles(unbaked, baker));
		}
		// Les tuiles du bloc nu sont comptées avec lui.
		painted.removeIf(plain::contains);
		Map<Integer, List<Integer>> reachable = ConnectedTileQuads.reachable();
		Requests requests = new Requests();
		for (ConnectedTileset tileset : painted) {
			reachable.forEach((polygon, tiles) -> tiles.forEach(tile -> requests.ask(() -> tileset.quads(polygon, tile))));
		}
		PaintTileset finishes = baker.compute(new PaintTileset.Key());
		int kept = 0;
		for (PaintFinish finish : PaintFinish.values()) {
			if (finish == PaintFinish.STANDARD) {
				continue;
			}
			reachable.forEach((polygon, connectedTiles) -> {
				List<Integer> tiles = new ArrayList<>(finish.framed() ? connectedTiles : List.of());
				tiles.add(PaintTileset.ALONE);
				for (int tile : tiles) {
					for (int parity = 0; parity < 4; parity++) {
						int square = parity;
						requests.ask(() -> finishes.quads(finish, tile, polygon, square));
					}
				}
			});
			kept = requests.kept(limit);
			if (kept > limit) {
				break;
			}
		}
		return PolygonQuads.count() + kept;
	}

	/** Faces demandées, dans l'ordre. */
	private static final class Requests {
		private final List<Supplier<List<BakedQuad>>> faces = new ArrayList<>();
		/** Identité du premier quad rendu : garder le quad lui-même fausserait la mémoire. */
		private final IntArrayList identities = new IntArrayList();
		private int largest;

		void ask(Supplier<List<BakedQuad>> face) {
			List<BakedQuad> quads = face.get();
			faces.add(face);
			identities.add(System.identityHashCode(quads.getFirst()));
			largest = Math.max(largest, quads.size());
		}

		/**
		 * Faces encore gardées × la plus grande face, ou une valeur au-dessus de {@code limit}. Redemandées à rebours : un cache de taille
		 * fixe garde les dernières, et une face refaite n'y chasse que des faces déjà comptées. Vide ce cache : une fois par série de demandes.
		 */
		int kept(int limit) {
			int kept = 0;
			for (int i = faces.size() - 1; i >= 0 && kept * largest <= limit; i--) {
				kept += System.identityHashCode(faces.get(i).get().getFirst()) == identities.getInt(i) ? 1 : 0;
			}
			return kept * largest;
		}
	}

	/** Baker sans ressources : une image vide pour chaque texture, un résultat partagé par clé comme celui de vanilla. */
	private static final class Baker implements ModelBaker, ModelBaker.Interner {
		private final Map<SharedOperationKey<?>, Object> shared = new HashMap<>();
		private final MaterialBaker materials = new MaterialBaker(sprite(SpaceCraft.id("missing"))) {
			@Override
			protected Material.Baked bake(Material material) {
				return new Material.Baked(sprite(material.sprite()), material.forceTranslucent());
			}
		};

		/** Image RVB d'adresse non nulle : sa transparence se sait sans lire de pixel. */
		private static TextureAtlasSprite sprite(Identifier name) {
			NativeImage image = new NativeImage(NativeImage.Format.RGB, 16, 16, false, 1L);
			return new TextureAtlasSprite(TextureAtlas.LOCATION_BLOCKS, new SpriteContents(name, new FrameSize(16, 16), image), 16, 16, 0, 0, 0) {
			};
		}

		@SuppressWarnings("unchecked")
		@Override
		public <T> T compute(SharedOperationKey<T> key) {
			T known = (T) shared.get(key);
			if (known == null) {
				known = key.compute(this);
				shared.put(key, known);
			}
			return known;
		}

		@Override
		public MaterialBaker materials() {
			return materials;
		}

		@Override
		public Interner interner() {
			return this;
		}

		@Override
		public Vector3fc vector(Vector3fc vector) {
			return vector;
		}

		@Override
		public BakedQuad.MaterialInfo materialInfo(BakedQuad.MaterialInfo material) {
			return material;
		}

		@Override
		public ResolvedModel getModel(Identifier location) {
			throw new UnsupportedOperationException();
		}

		@Override
		public BlockStateModelPart missingBlockModelPart() {
			throw new UnsupportedOperationException();
		}
	}
}
