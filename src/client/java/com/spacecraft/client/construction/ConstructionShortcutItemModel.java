package com.spacecraft.client.construction;

import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.SpaceCraft;
import com.spacecraft.content.item.ConstructionToolItem;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemModels;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.resources.model.ResolvableModel;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.ItemOwner;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import org.joml.Matrix4fc;
import org.jspecify.annotations.Nullable;

/**
 * Modèle d'objet {@code spacecraft:construction_shortcut} (raccourci de construction) : dans l'interface (barre d'action, écrans,
 * palette), l'icône du bloc choisi, comme le modèle vanilla de l'objet choisi d'un sac ({@code bundle/selected_item}) ; ailleurs
 * (en main), le modèle de repli, celui de l'outil de construction : on tient l'outil, réglé sur ce bloc. Le petit repère qui
 * distingue un raccourci d'un vrai objet est dessiné avec les décorations de l'emplacement ({@link ShortcutMarker}).
 */
public final class ConstructionShortcutItemModel implements ItemModel {
	public static final Identifier TYPE = SpaceCraft.id("construction_shortcut");

	private final ItemModel fallback;

	private ConstructionShortcutItemModel(ItemModel fallback) {
		this.fallback = fallback;
	}

	/** Enregistre le type de modèle (client et datagen ; idempotent : même identifiant, même codec). */
	public static void register() {
		ItemModels.ID_MAPPER.put(TYPE, Unbaked.MAP_CODEC);
	}

	@Override
	public void update(ItemStackRenderState output, ItemStack item, ItemModelResolver resolver, ItemDisplayContext displayContext,
		@Nullable ClientLevel level, @Nullable ItemOwner owner, int seed) {
		Block block = displayContext == ItemDisplayContext.GUI ? ConstructionToolItem.selectedBlock(item) : null;
		if (block == null || block.asItem() == Items.AIR) {
			fallback.update(output, item, resolver, displayContext, level, owner, seed);
			return;
		}
		output.appendModelIdentityElement(this);
		resolver.appendItemLayers(output, new ItemStack(block), displayContext, level, owner, seed);
	}

	/** Modèle non cuit : le modèle de repli (celui de l'outil de construction). */
	public record Unbaked(ItemModel.Unbaked fallback) implements ItemModel.Unbaked {
		public static final MapCodec<Unbaked> MAP_CODEC = RecordCodecBuilder.mapCodec(i -> i.group(
			ItemModels.CODEC.fieldOf("fallback").forGetter(Unbaked::fallback)
		).apply(i, Unbaked::new));

		@Override
		public MapCodec<Unbaked> type() {
			return MAP_CODEC;
		}

		@Override
		public ItemModel bake(ItemModel.BakingContext context, Matrix4fc transformation) {
			return new ConstructionShortcutItemModel(fallback.bake(context, transformation));
		}

		@Override
		public void resolveDependencies(ResolvableModel.Resolver resolver) {
			fallback.resolveDependencies(resolver);
		}
	}
}
