package com.spacecraft.client.logic;

import com.spacecraft.client.ModUiScale;
import com.spacecraft.client.construction.ConstructionClient;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.logic.ButtonPanelBlock;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.logic.ButtonPanelLayout;
import com.spacecraft.network.payload.ButtonLabelsPayload;
import java.util.List;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Indication de visée du panneau de boutons, sous le réticule : le bouton visé (« Bouton 2 ») et son libellé s'il en a un
 * (« Bouton 2 · Sas »), calculé comme le serveur ({@link ButtonPanelLayout#buttonAt}) sur le point visé dans le monde ou à
 * bord ({@link ConstructionClient#aim}) ; rien hors des boutons, sur un panneau en construction, ni écran ouvert. Les
 * libellés sont demandés au serveur ({@link ButtonLabelsPayload}) quand on vise un nouveau panneau, puis toutes les
 * {@value #REFRESH_TICKS} ticks tant qu'on le vise (libellé changé par un autre joueur).
 */
public final class ButtonPanelHud implements HudElement {
	private static final int TEXT = 0xFFFFB000;
	private static final int PANEL = 0xA0181B1F;
	private static final int REFRESH_TICKS = 40;
	/** Écart sous le centre de l'écran (sous le réticule), au moins autant à l'échelle de Minecraft, celle du réticule. */
	private static final int BELOW_CROSSHAIR = 10;

	/** Panneau visé : vaisseau ({@link ButtonLabelsPayload#WORLD} pour le monde) et position de grille. */
	private record Key(int shipId, BlockPos pos) {
	}

	private static @Nullable Key aimed;
	private static int button = -1;
	private static @Nullable Key known;
	private static List<String> labels = List.of();
	private static int sinceRequest;

	/** Bouton visé au dernier tick (0 à 3), ou −1 (tests). */
	public static int aimedButton() {
		return button;
	}

	/** Libellé connu du bouton visé, vide sinon (tests). */
	public static String aimedLabel() {
		return button >= 0 && aimed != null && aimed.equals(known) && button < labels.size() ? labels.get(button) : "";
	}

	/** Réponse du serveur : libellés du panneau (gardés s'il est encore visé). */
	public static void accept(ButtonLabelsPayload payload) {
		Key key = new Key(payload.shipId(), payload.pos());
		if (key.equals(aimed)) {
			known = key;
			labels = payload.labels();
		}
	}

	public static void reset() {
		aimed = null;
		known = null;
		button = -1;
		labels = List.of();
		sinceRequest = 0;
	}

	/** Fin de tick client : panneau et bouton visés, demande des libellés au besoin. */
	public static void tick(Minecraft minecraft) {
		ConstructionClient.Aim aim = minecraft.player == null ? null : ConstructionClient.aim(minecraft);
		BlockState state = aim == null ? null : aim.state();
		if (state == null || !(state.getBlock() instanceof ButtonPanelBlock) || !showsButtons(state)) {
			aimed = null;
			button = -1;
			return;
		}
		Key key = new Key(aim.shipId(), aim.pos());
		Vec3 local = aim.hit().subtract(Vec3.atLowerCornerOf(aim.pos()));
		button = ButtonPanelLayout.buttonAt(FacingRollBlock.orientation(state), local.x, local.y, local.z);
		if (!key.equals(aimed)) {
			aimed = key;
			sinceRequest = REFRESH_TICKS;
		}
		if (++sinceRequest >= REFRESH_TICKS && ClientPlayNetworking.canSend(ButtonLabelsPayload.TYPE)) {
			sinceRequest = 0;
			ClientPlayNetworking.send(ButtonLabelsPayload.request(key.shipId(), key.pos()));
		}
	}

	/** Boutons dessinés : palier complet ou endommagé (le squelette et le bloc partiel n'en montrent pas d'utilisables). */
	private static boolean showsButtons(BlockState state) {
		BuildStage stage = state.getValue(BuildStage.PROPERTY);
		return stage == BuildStage.COMPLETE || stage == BuildStage.DAMAGED;
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
		Minecraft minecraft = Minecraft.getInstance();
		if (button < 0 || aimed == null || minecraft.player == null || minecraft.gui.hud.isHidden() || minecraft.gui.screen() != null) {
			return;
		}
		String label = aimedLabel();
		Component text = label.isEmpty() ? Component.translatable("hud.spacecraft.button.aim", button + 1)
			: Component.translatable("hud.spacecraft.button.aim_label", button + 1, label);
		Font font = minecraft.font;
		int width = font.width(text);
		int x = (graphics.guiWidth() - width) / 2;
		int y = graphics.guiHeight() / 2 + Math.max(BELOW_CROSSHAIR, ModUiScale.minecraftPixels(BELOW_CROSSHAIR));
		graphics.fill(x - 3, y - 2, x + width + 3, y + font.lineHeight, PANEL);
		graphics.text(font, text, x, y, TEXT, false);
	}
}
