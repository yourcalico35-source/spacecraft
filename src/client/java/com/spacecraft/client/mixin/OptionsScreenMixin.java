package com.spacecraft.client.mixin;

import com.spacecraft.client.options.ModOptionsScreen;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.layouts.LayoutElement;
import net.minecraft.client.gui.layouts.LinearLayout;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * M24 : bouton « SpaceCraft… » du menu Options, vers {@link ModOptionsScreen}. {@code OptionsScreen#init}, pied de page : à gauche de
 * « Terminé », les deux à la largeur des colonnes du menu. Une rangée de plus dans la page la ferait remonter sous le curseur du champ de
 * vision dans une fenêtre basse en police Unicode ; le pied, lui, ne prend aucune hauteur. Pas dans Options &gt; Vidéo : Sodium remplace
 * cette page. Fabric n'a pas d'événement qui donne la mise en page, et un bouton posé après coup ne la suivrait pas.
 */
@Mixin(OptionsScreen.class)
abstract class OptionsScreenMixin extends Screen {
	@Shadow
	@Final
	private Options options;

	private OptionsScreenMixin(Component title) {
		super(title);
	}

	@ModifyArg(method = "init", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/client/gui/layouts/HeaderAndFooterLayout;addToFooter(Lnet/minecraft/client/gui/layouts/LayoutElement;)Lnet/minecraft/client/gui/layouts/LayoutElement;"))
	private LayoutElement spacecraft$modOptionsButton(LayoutElement done) {
		LinearLayout footer = LinearLayout.horizontal().spacing(8);
		footer.addChild(Button.builder(ModOptionsScreen.BUTTON, button -> minecraft.gui.setScreen(new ModOptionsScreen(this, options))).build());
		if (done instanceof AbstractWidget button) {
			button.setWidth(Button.DEFAULT_WIDTH);
		}
		footer.addChild(done);
		return footer;
	}
}
