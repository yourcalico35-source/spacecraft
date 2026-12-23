package com.spacecraft.client.hud;

import com.spacecraft.client.ModUiScale;
import com.spacecraft.client.suit.ClientSuit;
import com.spacecraft.pressure.PressureSettings;
import com.spacecraft.pressure.RoomAir;
import com.spacecraft.pressure.RoomAirStatus;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.survival.SuitSettings;
import com.spacecraft.survival.SuitState;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import org.jspecify.annotations.Nullable;

/**
 * Alertes de la combinaison (P5_DESIGN §11.2) : une seule ligne, la plus grave, centrée 30 px sous le réticule et
 * clignotant à 2 Hz ; bip toutes les 2 s pour les alertes critiques. Ordre : asphyxie, oxygène critique, atmosphère
 * irrespirable (casque ouvert), hydrogène épuisé (jetpack allumé), énergie critique, pièce dépressurisée, puis jauges
 * basses. Les alertes d'oxygène ne valent que si la combinaison respire sur sa réserve (casque fermé ou air irrespirable).
 *
 * <p>Pièce dépressurisée (P7) : le joueur est dans une pièce qui fuit ou qui est sous le seuil respirable, et l'air
 * extérieur ne se respire pas (brèche dans une station spatiale : le casque s'est fermé seul, la réserve prend le relais).
 *
 * <p>Interfaces du mod masquées ({@link ModHud}, F7) : la ligne disparaît avec le reste du HUD (choix du joueur), le bip des
 * alertes critiques continue.
 */
public final class SuitAlerts implements HudElement {
	/** Écart sous le réticule, au moins autant à l'échelle de Minecraft (sous le nom du bouton visé, {@code ButtonPanelHud}). */
	private static final int OFFSET_BELOW_CROSSHAIR = 30;
	private static final int BEEP_INTERVAL = 40;
	private static int beepCooldown;
	/** Bips joués depuis le lancement (tests). */
	public static int beeps;

	/** Alerte en cours. */
	public enum Alert {
		ASPHYXIA(true),
		OXYGEN_CRITICAL(true),
		UNBREATHABLE(true),
		HYDROGEN_EMPTY(true),
		ENERGY_CRITICAL(true),
		ROOM_DEPRESSURIZED(false),
		OXYGEN_LOW(false),
		HYDROGEN_LOW(false),
		ENERGY_LOW(false);

		private final boolean critical;

		Alert(boolean critical) {
			this.critical = critical;
		}

		public boolean critical() {
			return critical;
		}

		String key() {
			return "hud.spacecraft.alert." + name().toLowerCase(java.util.Locale.ROOT);
		}
	}

	/** Alerte la plus grave pour le joueur local, ou null. */
	public static @Nullable Alert current(LocalPlayer player) {
		if (!player.isAlive() || player.isSpectator()) {
			return null;
		}
		SuitState state = ClientSuit.snapshot(player);
		byte toggles = ClientSuit.toggles(player);
		boolean helmet = (toggles & SuitState.HELMET_CLOSED) != 0;
		boolean breathable = state.hasStatus(SuitState.BREATHABLE);
		boolean onReserve = (helmet || !breathable) && !state.hasStatus(SuitState.IN_COCKPIT);
		boolean jetpack = (toggles & SuitState.JETPACK_ON) != 0;
		if (state.hasStatus(SuitState.ASPHYXIA)) {
			return Alert.ASPHYXIA;
		}
		if (onReserve && state.oxygenFraction() < SuitSettings.criticalFraction) {
			return Alert.OXYGEN_CRITICAL;
		}
		if (!helmet && !breathable && !state.hasStatus(SuitState.IN_COCKPIT)) {
			return Alert.UNBREATHABLE;
		}
		if (jetpack && state.hydrogen() <= 0.0F) {
			return Alert.HYDROGEN_EMPTY;
		}
		if (state.energy() < SuitSettings.criticalFraction) {
			return Alert.ENERGY_CRITICAL;
		}
		if (depressurized(player.getAttached(ModAttachments.ROOM_AIR))) {
			return Alert.ROOM_DEPRESSURIZED;
		}
		if (onReserve && state.oxygenFraction() < SuitSettings.lowFraction) {
			return Alert.OXYGEN_LOW;
		}
		if (jetpack && state.hydrogenFraction() < SuitSettings.lowFraction) {
			return Alert.HYDROGEN_LOW;
		}
		return state.energy() < SuitSettings.lowFraction ? Alert.ENERGY_LOW : null;
	}

	/** Pièce qui fuit ou sous le seuil respirable, dans un environnement irrespirable. */
	private static boolean depressurized(@Nullable RoomAirStatus room) {
		if (room == null || room.has(RoomAirStatus.BREATHABLE)) {
			return false;
		}
		return room.airKind() == RoomAir.Kind.LEAKING
			|| room.airKind() == RoomAir.Kind.SEALED && room.percent() < Math.round(PressureSettings.breathableRoomLevel * 100.0);
	}

	/** Fin de tick client : bip des alertes critiques, même interfaces du mod masquées. */
	public static void tick(Minecraft minecraft) {
		LocalPlayer player = minecraft.player;
		Alert alert = player == null ? null : current(player);
		if (alert == null || !alert.critical()) {
			beepCooldown = 0;
			return;
		}
		if (--beepCooldown <= 0) {
			beepCooldown = BEEP_INTERVAL;
			minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_BIT.value(), 1.6F, 0.6F));
			beeps++;
		}
	}

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
		Minecraft minecraft = Minecraft.getInstance();
		LocalPlayer player = minecraft.player;
		if (player == null || minecraft.gui.hud.isHidden()) {
			return;
		}
		Alert alert = current(player);
		if (alert == null || !SuitHudElement.blinkOn()) {
			return;
		}
		Font font = minecraft.font;
		Component text = Component.translatable(alert.key());
		int x = (graphics.guiWidth() - font.width(text)) / 2;
		int y = graphics.guiHeight() / 2 + Math.max(OFFSET_BELOW_CROSSHAIR, ModUiScale.minecraftPixels(OFFSET_BELOW_CROSSHAIR));
		graphics.fill(x - 4, y - 3, x + font.width(text) + 4, y + font.lineHeight + 1, HudPalette.PANEL);
		graphics.text(font, text, x, y, alert.critical() ? HudPalette.BAD : HudPalette.AMBER, false);
	}
}
