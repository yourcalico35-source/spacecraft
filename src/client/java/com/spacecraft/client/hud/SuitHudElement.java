package com.spacecraft.client.hud;

import com.spacecraft.client.remote.ClientRemoteView;
import com.spacecraft.client.ship.ClientSeat;
import com.spacecraft.client.suit.ClientSuit;
import com.spacecraft.client.suit.ZeroGravityDrift;
import com.spacecraft.pressure.RoomAirStatus;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.ship.physics.AtmosphereModel;
import com.spacecraft.survival.SuitSettings;
import com.spacecraft.survival.SuitState;
import java.util.Locale;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;
import org.jspecify.annotations.Nullable;

/**
 * HUD de la combinaison (P5_DESIGN §11.2), en haut à gauche, même style que le HUD du pilote ({@link HudPalette}) :
 * énergie, oxygène et hydrogène (jauges), santé, casque, jetpack (avec la poussée du tick), amortisseurs (dont relatifs
 * à un vaisseau), environnement et gravité ressentie. Une jauge passe en rouge sous 10 % et clignote entre 10 et 25 %.
 * Assis à un poste, le panneau se réduit aux jauges et au casque (le panneau du pilote, placé dessous par
 * {@link #height}, donne déjà la gravité, et le jetpack ne sert pas) : les deux tiennent sur un petit écran.
 *
 * <p>Pièce pressurisée (P7) : sous la ligne « Environnement » (sous le casque quand on est assis), une ligne de plus
 * donne la pièce où l'on respire ({@link RoomHudText} : « Pièce pressurisée 87 % », « Pièce non étanche »…), d'après
 * l'état synchronisé {@code ROOM_AIR} ; rien hors de toute pièce. « Environnement » décrit alors l'atmosphère hors de la
 * pièce (indicateur de l'état de pièce), la pièce ayant sa propre ligne : dans une station spatiale pressurisée, on lit
 * « Vide » en rouge puis « Pièce pressurisée 100 % » en ambre.
 *
 * <p>Les jauges viennent de l'instantané synchronisé, les bascules de leur prédiction ({@link ClientSuit}).
 */
public final class SuitHudElement implements HudElement {
	private static final int ROWS = 9;
	/** Assis à un poste : énergie, O2, H2 et casque. */
	private static final int SEATED_ROWS = 4;
	/** Colonne des jauges et leur largeur. */
	private static final int BAR_X = 50;
	private static final int BAR_WIDTH = 38;
	/** Gravité vanilla d'un joueur, prise pour 1 g. */
	private static final double ONE_G = 0.08;

	/** Le panneau est-il affiché (joueur vivant, hors spectateur, interface visible) ? */
	public static boolean visible(Minecraft minecraft) {
		LocalPlayer player = minecraft.player;
		return player != null && !minecraft.gui.hud.isHidden() && player.isAlive() && !player.isSpectator();
	}

	/** Hauteur occupée en haut à gauche, 0 s'il n'est pas affiché (placement du HUD du pilote). */
	public static int height(Minecraft minecraft) {
		return visible(minecraft) ? HudPalette.panelHeight(rows(roomLine(minecraft.player))) : 0;
	}

	/**
	 * Assis à un siège de commande (vaisseau ou grille du monde), ou en vue déportée (lot 4 : jetpack coupé, Z aux amortisseurs du
	 * drone) : panneau réduit (ni jetpack ni amortisseurs).
	 */
	private static boolean seated() {
		return ClientSeat.isSeated() || ClientRemoteView.isViewing();
	}

	private static int rows(RoomHudText.@Nullable Line room) {
		return (seated() ? SEATED_ROWS : ROWS) + (room != null ? 1 : 0);
	}

	/** Ligne de la pièce où respire le joueur (P7), ou null hors de toute pièce. */
	private static RoomHudText.@Nullable Line roomLine(LocalPlayer player) {
		return RoomHudText.of(player.getAttached(ModAttachments.ROOM_AIR));
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
		Minecraft minecraft = Minecraft.getInstance();
		if (!visible(minecraft)) {
			return;
		}
		LocalPlayer player = minecraft.player;
		Font font = minecraft.font;
		SuitState state = ClientSuit.snapshot(player);
		byte toggles = ClientSuit.toggles(player);
		int x0 = HudPalette.MARGIN;
		int y0 = HudPalette.MARGIN;
		boolean seated = seated();
		RoomAirStatus roomStatus = player.getAttached(ModAttachments.ROOM_AIR);
		RoomHudText.Line room = RoomHudText.of(roomStatus);
		HudPalette.panel(graphics, font, x0, y0, HudPalette.panelHeight(rows(room)), Component.translatable("hud.spacecraft.suit.title"));

		int y = y0 + HudPalette.TITLE + HudPalette.PADDING;
		gauge(graphics, font, y, "energy", state.energy(), percent(state.energy()));
		y += HudPalette.ROW;
		gauge(graphics, font, y, "oxygen", state.oxygenFraction(), litres(state.oxygen()));
		y += HudPalette.ROW;
		gauge(graphics, font, y, "hydrogen", state.hydrogenFraction(), litres(state.hydrogen()));
		y += HudPalette.ROW;
		boolean helmet = (toggles & SuitState.HELMET_CLOSED) != 0;
		if (seated) {
			row(graphics, font, y, "helmet", text(helmet ? "closed" : "open"), helmet ? HudPalette.AMBER : HudPalette.LABEL);
			if (room != null) {
				roomRow(graphics, font, y + HudPalette.ROW, room);
			}
			return;
		}
		double health = player.getHealth() / Math.max(1.0F, player.getMaxHealth());
		row(graphics, font, y, "health", percent(health), color(health));
		y += HudPalette.ROW;
		row(graphics, font, y, "helmet", text(helmet ? "closed" : "open"), helmet ? HudPalette.AMBER : HudPalette.LABEL);
		y += HudPalette.ROW;
		boolean jetpack = (toggles & SuitState.JETPACK_ON) != 0;
		boolean starved = jetpack && (state.hydrogen() <= 0.0F || state.energy() <= 0.0F);
		row(graphics, font, y, "jetpack", text(starved ? "starved" : jetpack ? "active" : "inactive"),
			starved ? HudPalette.BAD : jetpack ? HudPalette.AMBER : HudPalette.LABEL);
		if (jetpack) {
			// Poussée du tick (somme des axes ; 1,5 = vol stationnaire en 1 g plus une montée franche).
			HudPalette.bar(graphics, x0 + BAR_X, y + 2, BAR_WIDTH, ClientSuit.throttle() / 1.5, HudPalette.AMBER);
		}
		y += HudPalette.ROW;
		boolean dampeners = (toggles & SuitState.DAMPENERS_ON) != 0;
		String dampenerKey = !dampeners ? "off" : ClientSuit.relativeDampeners() ? "relative" : "on";
		row(graphics, font, y, "dampeners", text(dampenerKey), dampeners ? HudPalette.AMBER : HudPalette.BAD);
		y += HudPalette.ROW;
		String environment = environment(player, state, room != null ? roomStatus : null);
		row(graphics, font, y, "environment", text(environment), environment.equals("breathable") ? HudPalette.AMBER : HudPalette.BAD);
		y += HudPalette.ROW;
		if (room != null) {
			roomRow(graphics, font, y, room);
			y += HudPalette.ROW;
		}
		row(graphics, font, y, "gravity", String.format(Locale.ROOT, "%.2f g", gravity(player)), HudPalette.AMBER);
	}

	/** Gravité affichée (g) : celle que ressent le joueur, champ des générateurs du vaisseau compris à bord. */
	public static double gravity(LocalPlayer player) {
		double felt = ZeroGravityDrift.feltGravity(player);
		return (Double.isNaN(felt) ? player.getGravity() : felt) / ONE_G;
	}

	/**
	 * Atmosphère : vide, respirable ou irrespirable. Dans une pièce, celle de l'extérieur (indicateur calculé par le
	 * serveur), sinon l'air respiré (statut de la combinaison).
	 */
	private static String environment(LocalPlayer player, SuitState state, @Nullable RoomAirStatus room) {
		if (AtmosphereModel.density(player.level().dimension(), player.getEyeY()) <= 0.0) {
			return "vacuum";
		}
		boolean breathable = room != null ? room.has(RoomAirStatus.BREATHABLE) : state.hasStatus(SuitState.BREATHABLE);
		return breathable ? "breathable" : "unbreathable";
	}

	/** Ligne de pièce sur toute la largeur, réduite si la traduction est plus large que le panneau. */
	private static void roomRow(GuiGraphicsExtractor graphics, Font font, int y, RoomHudText.Line room) {
		int x = HudPalette.MARGIN + HudPalette.PADDING;
		int available = HudPalette.WIDTH - 2 * HudPalette.PADDING;
		int width = font.width(room.text());
		if (width <= available) {
			graphics.text(font, room.text(), x, y, room.color(), false);
			return;
		}
		float scale = (float) available / width;
		graphics.pose().pushMatrix();
		graphics.pose().translate(x, y + font.lineHeight * (1.0F - scale) / 2.0F);
		graphics.pose().scale(scale, scale);
		graphics.text(font, room.text(), 0, 0, room.color(), false);
		graphics.pose().popMatrix();
	}

	private static void gauge(GuiGraphicsExtractor graphics, Font font, int y, String key, double fraction, String value) {
		int color = color(fraction);
		HudPalette.bar(graphics, HudPalette.MARGIN + BAR_X, y + 2, BAR_WIDTH, fraction, color == HudPalette.BAD ? HudPalette.BAD : HudPalette.AMBER);
		row(graphics, font, y, key, value, color);
	}

	private static void row(GuiGraphicsExtractor graphics, Font font, int y, String key, String value, int color) {
		graphics.text(font, Component.translatable("hud.spacecraft.suit." + key), HudPalette.MARGIN + HudPalette.PADDING, y, HudPalette.LABEL, false);
		graphics.text(font, value, HudPalette.MARGIN + HudPalette.WIDTH - HudPalette.PADDING - font.width(value), y, color, false);
	}

	/** Rouge sous le seuil critique, ambre clignotant (2 Hz) sous le seuil bas, ambre sinon. */
	static int color(double fraction) {
		if (fraction < SuitSettings.criticalFraction) {
			return HudPalette.BAD;
		}
		if (fraction < SuitSettings.lowFraction) {
			return blinkOn() ? HudPalette.AMBER : HudPalette.AMBER_DIM;
		}
		return HudPalette.AMBER;
	}

	/** Clignotement à 2 Hz (allumé un quart de seconde sur deux). */
	static boolean blinkOn() {
		return (Util.getMillis() / 250L) % 2L == 0L;
	}

	private static String text(String key) {
		return Component.translatable("hud.spacecraft.suit." + key).getString();
	}

	private static String percent(double fraction) {
		return Math.round(fraction * 100.0) + "%";
	}

	private static String litres(double litres) {
		return String.format(Locale.ROOT, "%.0f L", Math.floor(litres));
	}
}
