package com.spacecraft.client.render.armor;

import com.google.gson.JsonDeserializationContext;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.spacecraft.content.block.armor.shape.ArmorShape;
import net.fabricmc.fabric.api.client.model.loading.v1.UnbakedModelDeserializer;
import net.minecraft.client.resources.model.UnbakedModel;
import net.minecraft.client.resources.model.cuboid.ItemTransforms;
import net.minecraft.client.resources.model.geometry.UnbakedGeometry;
import net.minecraft.client.resources.model.sprite.TextureSlots;
import net.minecraft.resources.Identifier;
import net.minecraft.util.GsonHelper;
import org.jspecify.annotations.Nullable;

/**
 * Modèle d'une forme d'armure (ARMOR_SHAPES_DESIGN, décision 3) : un {@link UnbakedModel} vanilla dont la géométrie
 * ({@link ArmorShapeGeometry}) cuit des {@code BakedQuad} ordinaires, donc lus à l'identique par le rendu des chunks (vanilla,
 * Indigo, Sodium), le maillage des vaisseaux, les objets, l'aperçu fantôme, les fissures et le halo. Branché par l'API Fabric
 * des désérialiseurs ({@code "fabric:type": "spacecraft:armor_shape"}) dans les gabarits écrits à la main
 * {@code models/block/template_armor_<forme>.json} ; les modèles par palier (générés) n'ont que leurs textures et héritent
 * de la géométrie du premier parent qui en a une ({@code ResolvedModel.findTopGeometry}).
 *
 * <p>Champs lus : {@code shape} (identifiant de la forme), {@code parent}, {@code textures}, {@code ambientocclusion},
 * {@code display}, {@code gui_light}, comme un modèle vanilla.
 */
public record ArmorShapeModel(ArmorShape shape, @Nullable Identifier parent, TextureSlots.Data textureSlots, @Nullable Boolean ambientOcclusion,
	@Nullable ItemTransforms transforms, UnbakedModel.@Nullable GuiLight guiLight) implements UnbakedModel {

	@Override
	public UnbakedGeometry geometry() {
		return new ArmorShapeGeometry(shape);
	}

	/** Lecture du JSON ({@code UnbakedModelDeserializer.register(SpaceCraft.id("armor_shape"), …)}). */
	public static final class Deserializer implements UnbakedModelDeserializer {
		@Override
		public UnbakedModel deserialize(JsonObject json, JsonDeserializationContext context) {
			String id = GsonHelper.getAsString(json, "shape");
			ArmorShape shape = ArmorShape.CODEC.byName(id);
			if (shape == null) {
				throw new JsonParseException("Forme d'armure inconnue : " + id);
			}
			String parentName = GsonHelper.getAsString(json, "parent", "");
			Identifier parent = parentName.isEmpty() ? null : Identifier.parse(parentName);
			TextureSlots.Data textures = json.has("textures") ? TextureSlots.parseTextureMap(GsonHelper.getAsJsonObject(json, "textures"))
				: TextureSlots.Data.EMPTY;
			Boolean ambientOcclusion = json.has("ambientocclusion") ? GsonHelper.getAsBoolean(json, "ambientocclusion") : null;
			ItemTransforms transforms = json.has("display") ? context.deserialize(GsonHelper.getAsJsonObject(json, "display"), ItemTransforms.class) : null;
			UnbakedModel.GuiLight guiLight = json.has("gui_light") ? UnbakedModel.GuiLight.getByName(GsonHelper.getAsString(json, "gui_light")) : null;
			return new ArmorShapeModel(shape, parent, textures, ambientOcclusion, transforms, guiLight);
		}
	}
}
