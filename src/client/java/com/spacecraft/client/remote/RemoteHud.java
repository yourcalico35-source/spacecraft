package com.spacecraft.client.remote;

import com.spacecraft.client.ModUiScale;
import com.spacecraft.client.hud.GpsHudElement;
import com.spacecraft.client.hud.HudPalette;
import com.spacecraft.client.logic.LogicUi;
import com.spacecraft.client.mixin.BossHealthOverlayAccessor;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.ship.ShipEntity;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * Panneau de la commande à distance (REMOTE_CONTROL_DESIGN, lot 4, étape 7), en haut au centre (à droite de la colonne des panneaux
 * de gauche sur un écran étroit ; sous les barres de boss, revue du lot 4) pendant une session : nom du drone, distance du corps à
 * l'antenne qui le relie sur la portée de cette antenne, barre de signal (1 − distance / portée), touche pour rendre la main ;
 * « Liaison… » tant que le drone n'est pas reçu. Distance et portée sont la mesure du serveur ({@code AntennaLink}, envoyée au début
 * puis à chaque écart d'un mètre au contrôle périodique : revue du lot 4), pas celle du client jusqu'au drone. Le HUD du pilote ({@code ShipHudElement}) montre le reste du drone, à
 * gauche comme au poste. Style {@link HudPalette}.
 */
public final class RemoteHud implements HudElement {
	private static final int ROWS = 3;
	/** Signal faible : la barre passe au rouge. */
	private static final double WEAK = 0.2;
	/** Écart avec la colonne des panneaux de gauche. */
	private static final int GAP = 4;
	/** Barres de boss affichées au plus par vanilla : jusqu'au tiers de l'écran. */
	private static final int BOSS_TOP = 12;
	private static final int BOSS_STEP = 19;
	/** Bas d'une barre de boss sous son {@code y} (barre de 5 px). */
	private static final int BOSS_BAR = 5;
	/** Images où le panneau a été dessiné (tests). */
	public static int drawn;
	/** Haut du panneau à la dernière image. */
	public static int lastTop;

	/** Bas du panneau à la dernière image : ce qui se dessine en haut pendant une prise en main passe dessous. */
	public static int bottom() {
		return lastTop + HudPalette.panelHeight(ROWS);
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
		Minecraft minecraft = Minecraft.getInstance();
		LocalPlayer player = minecraft.player;
		if (!ClientRemoteView.hasSession() || player == null || minecraft.gui.hud.isHidden()) {
			return;
		}
		drawn++;
		Font font = minecraft.font;
		ShipEntity drone = ClientRemoteView.drone();
		// Au centre, sans chevaucher la colonne des panneaux de gauche (combinaison, vaisseau) sur un écran étroit.
		int x0 = Math.max((graphics.guiWidth() - HudPalette.WIDTH) / 2, HudPalette.MARGIN + HudPalette.WIDTH + GAP);
		int y0 = Math.max(HudPalette.MARGIN, ModUiScale.minecraftPixels(bossBottom(minecraft, ModUiScale.minecraftHeight())) + GAP);
		lastTop = y0;
		Component title = Component.translatable("hud.spacecraft.remote.title", name(drone));
		HudPalette.panel(graphics, font, x0, y0, HudPalette.panelHeight(ROWS),
			Component.literal(LogicUi.trim(font, title.getString(), HudPalette.WIDTH - 10)));
		int y = y0 + HudPalette.TITLE + HudPalette.PADDING;
		int range = ClientRemoteView.range();
		if (drone == null) {
			row(graphics, font, x0, y, Component.translatable("hud.spacecraft.remote.link"), Component.translatable("hud.spacecraft.remote.linking"),
				HudPalette.AMBER);
			y += HudPalette.ROW;
			row(graphics, font, x0, y, Component.translatable("hud.spacecraft.remote.range"),
				Component.literal(range > 0 ? GpsHudElement.formatDistance(range) : "—"), HudPalette.AMBER);
		} else {
			double distance = ClientRemoteView.distance();
			double signal = range > 0 ? 1.0 - distance / range : 0.0;
			int color = signal > WEAK ? HudPalette.AMBER : HudPalette.BAD;
			String value = GpsHudElement.formatDistance(distance) + (range > 0 ? " / " + GpsHudElement.formatDistance(range) : "");
			row(graphics, font, x0, y, Component.translatable("hud.spacecraft.remote.distance"), Component.literal(value), color);
			y += HudPalette.ROW;
			graphics.text(font, Component.translatable("hud.spacecraft.remote.signal"), x0 + HudPalette.PADDING, y, HudPalette.LABEL, false);
			HudPalette.bar(graphics, x0 + 62, y + 2, HudPalette.WIDTH - 62 - HudPalette.PADDING, signal, color);
		}
		y += HudPalette.ROW;
		row(graphics, font, x0, y, Component.translatable("hud.spacecraft.remote.release"), minecraft.options.keyShift.getTranslatedKeyMessage(),
			HudPalette.AMBER);
	}

	/**
	 * Bas des barres de boss (pixels à l'échelle de Minecraft, comme {@code guiHeight}), ou 0 s'il n'y en a pas : vanilla les empile
	 * depuis {@value #BOSS_TOP} px, tous les {@value #BOSS_STEP} px, et s'arrête au tiers de l'écran
	 * ({@code BossHealthOverlay#extractRenderState}).
	 */
	public static int bossBottom(Minecraft minecraft, int guiHeight) {
		int count = ((BossHealthOverlayAccessor) minecraft.gui.hud.getBossOverlay()).spacecraft$events().size();
		if (count == 0) {
			return 0;
		}
		int y = BOSS_TOP;
		for (int i = 1; i < count && y + BOSS_STEP < guiHeight / 3; i++) {
			y += BOSS_STEP;
		}
		return y + BOSS_BAR;
	}

	/** Nom du drone : son nom donné, celui de la ligne choisie, sinon le nom par défaut d'un vaisseau. */
	static Component name(@Nullable ShipEntity drone) {
		Component custom = drone == null ? null : drone.getCustomName();
		if (custom != null) {
			return custom;
		}
		String hint = ClientRemoteView.nameHint();
		return hint.isEmpty() ? ModEntities.SHIP.getDescription() : Component.literal(hint);
	}

	private static void row(GuiGraphicsExtractor graphics, Font font, int x0, int y, Component label, Component value, int color) {
		graphics.text(font, label, x0 + HudPalette.PADDING, y, HudPalette.LABEL, false);
		graphics.text(font, value, x0 + HudPalette.WIDTH - HudPalette.PADDING - font.width(value), y, color, false);
	}
}
