package com.spacecraft.client.mixin;

import java.util.List;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

/**
 * Application conditionnelle des mixins client. Sodium (0.9, en 26.1) remplace {@code LevelRenderer#cullTerrain} par un
 * {@code @Overwrite} : Mixin refuse alors toute injection dans cette méthode, même facultative ({@code require = 0}). Sodium
 * n'en a pas besoin : il recalcule sa visibilité dès que la matrice vue × projection change, roulis compris
 * ({@code SodiumWorldRenderer#setupTerrain}). {@link LevelExtractorMixin} n'est donc appliqué que sans Sodium. En 26.2, ce
 * calcul vanilla est passé dans {@code LevelExtractor#extract} ; la règle est gardée telle quelle.
 */
public final class SpaceCraftClientMixinPlugin implements IMixinConfigPlugin {
	private static final String FRUSTUM_MIXIN = "com.spacecraft.client.mixin.LevelExtractorMixin";

	@Override
	public void onLoad(String mixinPackage) {
	}

	@Override
	public String getRefMapperConfig() {
		return null;
	}

	@Override
	public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
		return !FRUSTUM_MIXIN.equals(mixinClassName) || !FabricLoader.getInstance().isModLoaded("sodium");
	}

	@Override
	public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
	}

	@Override
	public List<String> getMixins() {
		return null;
	}

	@Override
	public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
	}

	@Override
	public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
	}
}
