package com.spacecraft.client.logic;

import com.spacecraft.client.hud.GpsHudElement;
import com.spacecraft.content.blockentity.ship.CameraBlockEntity;
import com.spacecraft.content.menu.BlockConfigMenu;
import com.spacecraft.remote.camera.ScanResult;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;

/**
 * Écran de la caméra (REMOTE_CONTROL_DESIGN, lot 6) : l'écran générique (nom, marche/arrêt, groupes) et, à la place des réglages
 * (elle n'en a pas), sa charge de balayage sur le plafond du serveur, son dernier balayage (ce qu'il a touché et à quelle distance, ou
 * la longueur balayée sans rien toucher, arrêt à une zone non chargée, il y a combien de secondes) et le verrou qu'elle tient. Lu
 * dans l'état propre envoyé par le serveur ({@link CameraBlockEntity#screenState}).
 */
public class CameraScreen extends BlockConfigScreen {
	public CameraScreen(BlockConfigMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title);
	}

	@Override
	protected List<InfoLine> infoLines(CompoundTag custom) {
		List<InfoLine> lines = new ArrayList<>();
		int charge = custom.getIntOr(CameraBlockEntity.SCREEN_CHARGE, 0);
		int max = custom.getIntOr(CameraBlockEntity.SCREEN_MAX, 0);
		lines.add(new InfoLine(Component.translatable("gui.spacecraft.camera.charge", GpsHudElement.formatDistance(charge),
			GpsHudElement.formatDistance(max)), max > 0 && charge >= max ? GOOD : AMBER));
		if (custom.contains(CameraBlockEntity.SCREEN_KIND)) {
			int code = custom.getIntOr(CameraBlockEntity.SCREEN_KIND, 0);
			ScanResult.Kind[] kinds = ScanResult.Kind.values();
			ScanResult.Kind kind = code >= 0 && code < kinds.length ? kinds[code] : ScanResult.Kind.NONE;
			double distance = custom.getDoubleOr(CameraBlockEntity.SCREEN_DISTANCE, 0.0);
			int range = custom.getIntOr(CameraBlockEntity.SCREEN_RANGE, 0);
			int age = custom.getIntOr(CameraBlockEntity.SCREEN_AGE, 0);
			Component result;
			if (kind != ScanResult.Kind.NONE) {
				result = Component.translatable("gui.spacecraft.camera.scan.hit", Component.translatable("gui.spacecraft.camera.kind."
					+ kind.getSerializedName()), GpsHudElement.formatDistance(distance));
			} else if (custom.getBooleanOr(CameraBlockEntity.SCREEN_UNLOADED, false)) {
				result = Component.translatable("gui.spacecraft.camera.scan.unloaded", GpsHudElement.formatDistance(distance));
			} else {
				result = Component.translatable("gui.spacecraft.camera.scan.nothing", GpsHudElement.formatDistance(range));
			}
			lines.add(new InfoLine(Component.translatable("gui.spacecraft.camera.scan", result), TEXT));
			lines.add(new InfoLine(Component.translatable("gui.spacecraft.camera.scan.age", String.format(Locale.ROOT, "%d", age)), TEXT_DIM));
		} else {
			lines.add(new InfoLine(Component.translatable("gui.spacecraft.camera.scan.never"), TEXT_DIM));
		}
		if (custom.getBooleanOr(CameraBlockEntity.SCREEN_LOCKED, false)) {
			lines.add(new InfoLine(Component.translatable("gui.spacecraft.camera.locked", custom.getIntOr(CameraBlockEntity.SCREEN_LOCK_LEFT, 0)),
				AMBER));
		} else {
			lines.add(new InfoLine(Component.translatable("gui.spacecraft.camera.unlocked"), TEXT_DIM));
		}
		return lines;
	}
}
