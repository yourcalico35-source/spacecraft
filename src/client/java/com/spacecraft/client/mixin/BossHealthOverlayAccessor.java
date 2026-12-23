package com.spacecraft.client.mixin;

import java.util.Map;
import java.util.UUID;
import net.minecraft.client.gui.components.BossHealthOverlay;
import net.minecraft.client.gui.components.LerpingBossEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/**
 * Accesseur (sans changement de comportement) : barres de boss affichées, privées chez vanilla. Le panneau de la commande à distance
 * ({@code RemoteHud}, en haut au centre) se place sous elles (revue du lot 4) ; vanilla n'en donne pas le nombre.
 */
@Mixin(BossHealthOverlay.class)
public interface BossHealthOverlayAccessor {
	@Accessor("events")
	Map<UUID, LerpingBossEvent> spacecraft$events();
}
