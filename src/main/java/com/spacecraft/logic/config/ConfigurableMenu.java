package com.spacecraft.logic.config;

import com.spacecraft.content.blockentity.SEBlockEntity;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;

/**
 * Menu ouvert sur un bloc réglable par {@code BlockConfigPayload} (P9_DESIGN §4.4) : l'écran générique de configuration
 * du lot S, et les écrans propres des lots L1 à L6 (minuterie, capteur…), qui reçoivent ainsi le même payload et le même
 * état d'écran ({@code BlockScreenStatePayload}).
 */
public interface ConfigurableMenu {
	/** Numéro du menu (celui du conteneur vanilla). */
	int configContainerId();

	/** Block entity réglée, côté serveur ; null côté client. */
	@Nullable SEBlockEntity configTarget();

	/** Le menu est-il encore valide pour ce joueur (portée, bloc présent) ? */
	boolean stillValid(Player player);
}
