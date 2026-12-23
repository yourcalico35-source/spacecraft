package com.spacecraft.client.hud;

import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.client.space.ClientEarth;
import com.spacecraft.space.earth.EarthLayout;
import com.spacecraft.space.earth.EarthMapping;
import com.spacecraft.space.slice.SpaceSlices;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalInt;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Panneau de navigation de l'espace (P6C_DESIGN §I), en bas à droite (le haut à droite est la place naturelle des marqueurs
 * GPS collés au bord pour un objet derrière et au-dessus : le Soleil y serait caché), style du HUD du pilote
 * ({@link HudPalette}) :
 * <ul>
 *   <li>dans toutes les tranches, « Tranche +1 · Y global 5 210 » (le Y de F3 est local à la tranche, donc trompeur) ;</li>
 *   <li>à moins de {@value #EARTH_RANGE} m de la surface de la Terre (distance globale) : « Terre 412 m » et le point
 *       d'arrivée dans l'Overworld si l'on y entrait maintenant, « Arrivée ≈ X 1 230, Z −5 680 » (point d'entrée : face de
 *       plus grand écart, point projeté et borné, {@link EarthMapping#entryPoint}).</li>
 * </ul>
 * Position : les pieds du joueur (comme F3). Données de la Terre reçues du serveur ({@link ClientEarth}).
 */
public final class EarthHudElement implements HudElement {
	/** Distance à la surface de la Terre sous laquelle la distance et le point d'arrivée s'affichent (blocs). */
	public static final double EARTH_RANGE = 5000.0;

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
		Minecraft minecraft = Minecraft.getInstance();
		LocalPlayer player = minecraft.player;
		if (minecraft.gui.hud.isHidden() || player == null || minecraft.level == null) {
			return;
		}
		OptionalInt slice = ClientEarth.slice(minecraft.level);
		if (slice.isEmpty()) {
			return;
		}
		// Vue déportée (revue du lot 4) : la Terre vue depuis le drone.
		List<Line> lines = lines(slice.getAsInt(), ClientRemoteView.viewPoint(player.position()), ClientEarth.layout());
		Font font = minecraft.font;
		int width = HudPalette.WIDTH;
		for (Line line : lines) {
			int textWidth = line.label() == null ? font.width(line.value()) : font.width(line.label()) + 8 + font.width(line.value());
			width = Math.max(width, textWidth + 2 * HudPalette.PADDING);
		}
		int height = HudPalette.panelHeight(lines.size());
		int x0 = graphics.guiWidth() - HudPalette.MARGIN - width;
		int y0 = graphics.guiHeight() - HudPalette.MARGIN - height;
		graphics.fill(x0, y0, x0 + width, y0 + height, HudPalette.PANEL);
		graphics.outline(x0, y0, width, height, HudPalette.EDGE);
		graphics.fill(x0 + 1, y0 + 1, x0 + width - 1, y0 + HudPalette.TITLE, HudPalette.PANEL_INSET);
		graphics.fill(x0 + 1, y0 + HudPalette.TITLE, x0 + width - 1, y0 + HudPalette.TITLE + 1, HudPalette.AMBER_DIM);
		graphics.fill(x0 + 1, y0 + 1, x0 + 3, y0 + HudPalette.TITLE, HudPalette.AMBER);
		graphics.text(font, Component.translatable("hud.spacecraft.space.title"), x0 + 6, y0 + 3, HudPalette.AMBER, false);
		int y = y0 + HudPalette.TITLE + HudPalette.PADDING;
		for (Line line : lines) {
			if (line.label() == null) {
				graphics.text(font, line.value(), x0 + HudPalette.PADDING, y, HudPalette.AMBER, false);
			} else {
				graphics.text(font, line.label(), x0 + HudPalette.PADDING, y, HudPalette.LABEL, false);
				graphics.text(font, line.value(), x0 + width - HudPalette.PADDING - font.width(line.value()), y, HudPalette.AMBER, false);
			}
			y += HudPalette.ROW;
		}
	}

	/** Une ligne : libellé gris à gauche et valeur ambre à droite, ou valeur seule sur toute la largeur. */
	record Line(@Nullable Component label, Component value) {
	}

	/** Lignes du panneau pour des pieds en {@code feet} (repère local de la tranche {@code slice}). */
	static List<Line> lines(int slice, Vec3 feet, EarthLayout layout) {
		List<Line> lines = new ArrayList<>(3);
		double globalY = SpaceSlices.toGlobalY(slice, feet.y);
		lines.add(new Line(null, Component.translatable("hud.spacecraft.space.slice", signed(slice), group(Math.floor(globalY)))));
		double distance = EarthMapping.distanceToSurface(layout, feet.x, globalY, feet.z);
		if (distance < EARTH_RANGE) {
			lines.add(new Line(Component.translatable("hud.spacecraft.space.earth"), Component.literal(GpsHudElement.formatDistance(Math.max(0.0, distance)))));
			EarthMapping.OverworldPoint arrival = EarthMapping.toOverworld(layout, EarthMapping.entryPoint(layout, new Vec3(feet.x, globalY, feet.z)));
			lines.add(new Line(Component.translatable("hud.spacecraft.space.arrival"),
				Component.translatable("hud.spacecraft.space.arrival_value", group(Math.floor(arrival.x())), group(Math.floor(arrival.z())))));
		}
		return lines;
	}

	/** Indice de tranche signé : « 0 », « +1 », « −3 » (tiret ASCII). */
	static String signed(int slice) {
		return slice > 0 ? "+" + slice : Integer.toString(slice);
	}

	/** Entier groupé par milliers avec des espaces : « 1 230 », « -5 680 », « 12 345 678 ». */
	static String group(double value) {
		long v = (long) value;
		String digits = Long.toString(Math.abs(v));
		StringBuilder out = new StringBuilder(digits.length() + digits.length() / 3 + 1);
		int head = digits.length() % 3 == 0 ? 3 : digits.length() % 3;
		out.append(digits, 0, head);
		for (int i = head; i < digits.length(); i += 3) {
			out.append(' ').append(digits, i, i + 3);
		}
		return v < 0 ? "-" + out : out.toString();
	}
}
