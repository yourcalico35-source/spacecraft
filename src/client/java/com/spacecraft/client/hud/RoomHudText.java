package com.spacecraft.client.hud;

import com.spacecraft.pressure.PressureSettings;
import com.spacecraft.pressure.RoomAirStatus;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * Ligne de HUD de la pièce où respire le joueur (P7_DESIGN §11.1), d'après son état synchronisé ({@code ROOM_AIR}) :
 * « Pièce pressurisée 87 % » (ambre), « Pièce dépressurisée 12 % » (rouge si l'environnement est irrespirable),
 * « Pièce non étanche » (rouge), « Pièce : calcul… », rien hors de toute pièce. Affichée par le HUD de combinaison
 * ({@link SuitHudElement}, sous la ligne « Environnement »).
 */
public final class RoomHudText {
	public static final int AMBER = 0xFFFFB000;
	public static final int BAD = 0xFFE5583F;
	public static final int NEUTRAL = 0xFF8D97A1;

	/** Texte et couleur d'une ligne. */
	public record Line(Component text, int color) {
	}

	private RoomHudText() {
	}

	public static @Nullable Line of(@Nullable RoomAirStatus status) {
		if (status == null) {
			return null;
		}
		boolean environment = status.has(RoomAirStatus.BREATHABLE);
		Component percent = Component.literal(status.percent() + " %");
		return switch (status.airKind()) {
			case NONE -> null;
			case SEALED -> status.percent() >= Math.round(PressureSettings.breathableRoomLevel * 100.0)
				? new Line(Component.translatable("hud.spacecraft.room.pressurized", percent), AMBER)
				: new Line(Component.translatable("hud.spacecraft.room.depressurized", percent), environment ? NEUTRAL : BAD);
			case LEAKING -> new Line(Component.translatable("hud.spacecraft.room.leaking"), environment ? NEUTRAL : BAD);
			case PENDING -> new Line(Component.translatable("hud.spacecraft.room.pending"), NEUTRAL);
		};
	}
}
