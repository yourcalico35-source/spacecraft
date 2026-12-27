package com.spacecraft.client.hud;

import com.spacecraft.client.shield.ShieldHud;
import com.spacecraft.client.ship.ClientPilotStatus;
import com.spacecraft.client.ship.ClientShipPrediction;
import com.spacecraft.client.ship.ClientWheels;
import com.spacecraft.client.ship.PilotView;
import com.spacecraft.combat.WeaponService;
import com.spacecraft.core.PowerFormat;
import com.spacecraft.network.payload.PilotStatusPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.physics.GravityField;
import com.spacecraft.space.orbit.OrbitState;
import com.spacecraft.space.transit.TransitPlan;
import com.spacecraft.tools.ShipToolKind;
import com.spacecraft.tools.ShipTools;
import java.util.Locale;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * HUD du pilote, visible seulement assis à un poste ou aux commandes d'un drone à distance (REMOTE_CONTROL_DESIGN, lot 4) :
 * vitesse, amortisseurs, poussée, énergie (stock des batteries et alimentation de la propulsion), masse, altitude et gravité locale. Panneau sobre gris acier, valeurs en ambre, en
 * haut à gauche de l'écran (libre en jeu : le chat est en bas, les effets en haut à droite), sous le panneau de la
 * combinaison ({@link SuitHudElement}) ; style commun {@link HudPalette}.
 *
 * <p>Vitesse et altitude viennent de la pose du vaisseau (interpolée, ou prédite pour le pilote aux commandes, P8 lot E), ainsi
 * que les amortisseurs pendant la prédiction ; le reste de {@link PilotStatusPayload}.
 *
 * <p>Véhicule à roues (WHEELS_DESIGN, lot R3) : frein à main (prédit à l'appui, sur sa propre ligne : la touche P le partage avec le
 * verrouillage des connecteurs et patins, affiché sur la ligne d'amarrage), roues au sol sur le total, puissance de leur propulsion ; en
 * rouge, les roues hors service (abîmées ou arrêtées) : une roue abîmée ne porte plus et sort du total des roues au sol.
 */
public final class ShipHudElement implements HudElement {
	private static final int AMBER = HudPalette.AMBER;
	private static final int LABEL = HudPalette.LABEL;
	private static final int BAD = HudPalette.BAD;
	/** Amarrage verrouillé (vert des voyants des connecteurs verrouillés). */
	private static final int LOCKED = 0xFF62EE74;
	private static final int MARGIN = HudPalette.MARGIN;
	private static final int WIDTH = HudPalette.WIDTH;
	private static final int PADDING = HudPalette.PADDING;
	private static final int ROW = HudPalette.ROW;
	/** Écart vertical sous le panneau de la combinaison. */
	private static final int GAP = 4;

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
		// Vaisseau du poste (pilote ou passager), ou drone d'une session distante (lot 4 : son statut est envoyé au commandant).
		ShipEntity ship = PilotView.commandedShip();
		Minecraft minecraft = Minecraft.getInstance();
		if (ship == null || minecraft.gui.hud.isHidden()) {
			return;
		}
		PilotStatusPayload status = ClientPilotStatus.forShip(ship.getId());
		Font font = minecraft.font;
		OrbitState orbit = status == null ? OrbitState.NONE : OrbitState.byOrdinal(status.orbitState());
		String dock = status == null ? null : dockLine(status);
		ShipTools.Summary tools = status == null ? ShipTools.Summary.NONE : new ShipTools.Summary(status.tools(), status.cargoFill());
		ClientWheels.Wheels wheels = ClientWheels.of(ship.getId());
		int wheelsOut = wheels == null ? 0 : wheels.outOfService;
		int rows = status == null ? 3 : (status.hydrogenFraction() >= 0.0F ? 10 : 9) - (status.powerHidden() ? 2 : 0) + (orbit != OrbitState.NONE ? 1 : 0)
			+ (dock != null ? 1 : 0) + toolRows(tools) + (status.weapons() != WeaponService.Summary.NONE ? 1 : 0) + (status.wheelCount() > 0 ? WHEEL_ROWS : 0)
			+ (wheelsOut > 0 ? 1 : 0);
		int x0 = MARGIN;
		int suit = SuitHudElement.height(minecraft);
		int y0 = suit > 0 ? MARGIN + suit + GAP : MARGIN;
		int height = HudPalette.panelHeight(rows);
		HudPalette.panel(graphics, font, x0, y0, height, Component.translatable("hud.spacecraft.ship.title"));
		ShieldHud.draw(graphics, font, ship, x0, y0 + height);

		int y = y0 + HudPalette.TITLE + PADDING;
		double speed = ship.getVelocity().length();
		row(graphics, font, y, "speed", String.format(Locale.ROOT, "%.1f m/s", speed), AMBER);
		y += ROW;
		row(graphics, font, y, "altitude", String.format(Locale.ROOT, "%.0f m", ship.getY()), AMBER);
		y += ROW;
		if (status == null) {
			row(graphics, font, y, "status", Component.translatable("hud.spacecraft.ship.waiting").getString(), LABEL);
			return;
		}
		// Vaisseau prédit (P8, lot E) : la bascule des amortisseurs se voit dès l'appui, comme son effet sur le vol.
		Boolean predicted = ClientShipPrediction.predictedDampeners(ship.getId());
		boolean dampenersOn = predicted != null ? predicted : status.dampeners();
		Component dampeners = Component.translatable(dampenersOn ? "hud.spacecraft.ship.on" : "hud.spacecraft.ship.off");
		row(graphics, font, y, "dampeners", dampeners.getString(), dampenersOn ? AMBER : BAD);
		y += ROW;
		row(graphics, font, y, "thrust", PowerFormat.percent(status.thrust()), AMBER);
		HudPalette.bar(graphics, x0 + 62, y + 2, 40, status.thrust(), AMBER);
		y += ROW;
		if (!status.powerHidden()) {
			// Caché à un passager étranger à l'équipage (docs/OWNERSHIP.md §2.2).
			row(graphics, font, y, "energy", energy(status.storedMWh(), status.capacityMWh()),
				status.capacityMWh() > 0 && status.storedMWh() > 0 ? AMBER : BAD);
			y += ROW;
			row(graphics, font, y, "power", PowerFormat.percent(status.powerFactor()), status.powerFactor() >= 0.999 ? AMBER : BAD);
			y += ROW;
		}
		if (status.hydrogenFraction() >= 0.0F) {
			// Hydrogène des réservoirs du vaisseau (propulseurs H2, moteurs, combinaisons).
			row(graphics, font, y, "hydrogen", PowerFormat.percent(status.hydrogenFraction()), status.hydrogenFraction() >= 0.1F ? AMBER : BAD);
			HudPalette.bar(graphics, x0 + 62, y + 2, 40, status.hydrogenFraction(), status.hydrogenFraction() >= 0.1F ? AMBER : BAD);
			y += ROW;
		}
		row(graphics, font, y, "mass", String.format(Locale.ROOT, "%.1f t", status.massKg() / 1000.0), AMBER);
		y += ROW;
		row(graphics, font, y, "gravity", String.format(Locale.ROOT, "%.2f g", status.gravity() / GravityField.STANDARD), AMBER);
		y += ROW;
		if (orbit != OrbitState.NONE) {
			// Passage (P6b, P6c) : approche (destination préchargée), puis attente de la destination ou refus. Libellé « Orbite »
			// (Terre, montée) ou « Tranche » (frontière de tranche) selon le genre du passage (octet transitKind).
			TransitPlan.Kind kind = TransitPlan.Kind.byNetworkId(status.transitKind());
			String value = Component.translatable("hud.spacecraft.ship.orbit." + orbit.name().toLowerCase(Locale.ROOT)).getString();
			row(graphics, font, y, kind != null && kind.isSlice() ? "slice" : "orbit", value,
				orbit == OrbitState.APPROACH || orbit == OrbitState.WAITING ? AMBER : BAD);
			y += ROW;
		}
		if (dock != null) {
			// Amarrage (P8, lot B) : connecteur ou patin prêt (ambre, en priorité) ou verrouillé.
			row(graphics, font, y, "dock", dock, dockLocked(status) ? LOCKED : AMBER);
			y += ROW;
		}
		if (status.wheelCount() > 0) {
			y = wheelRows(graphics, font, ship, status, x0, y);
		}
		if (wheelsOut > 0) {
			// Même s'il ne reste plus une roue physique (les lignes ci-dessus disparaissent alors).
			row(graphics, font, y, "wheels_out", wheelsOut + " / " + wheels.wheels.size(), BAD);
			y += ROW;
		}
		if (tools.any()) {
			// Outils de vaisseau (P9, lot 3) : « Foreuses : actives », puis le remplissage des cargos.
			for (ShipToolKind kind : ShipToolKind.values()) {
				if (tools.present(kind)) {
					String state = tools.blocked(kind) ? "blocked" : tools.active(kind) ? "active" : "idle";
					row(graphics, font, y, "tools." + kind.id(), Component.translatable("hud.spacecraft.ship.tools." + state).getString(),
						tools.blocked(kind) ? BAD : tools.active(kind) ? AMBER : LABEL);
					y += ROW;
				}
			}
			if (tools.cargoFill() >= 0.0F) {
				boolean full = tools.cargoFill() >= 0.999F;
				row(graphics, font, y, "cargo", PowerFormat.percent(tools.cargoFill()), full ? BAD : AMBER);
				HudPalette.bar(graphics, x0 + 62, y + 2, 40, tools.cargoFill(), full ? BAD : AMBER);
				y += ROW;
			}
		}
		if (status.weapons() != WeaponService.Summary.NONE) {
			// Armes (P9, lot 4) : coups disponibles dans les armes, tir en cours, plus de munitions, ou désactivées sur ce serveur.
			byte weapons = status.weapons();
			String value = switch (weapons) {
				case WeaponService.Summary.FIRING -> Component.translatable("hud.spacecraft.ship.weapons.firing", status.weaponRounds()).getString();
				case WeaponService.Summary.NO_AMMO -> Component.translatable("hud.spacecraft.ship.weapons.no_ammo").getString();
				case WeaponService.Summary.DISABLED -> Component.translatable("hud.spacecraft.ship.weapons.disabled").getString();
				default -> Component.translatable("hud.spacecraft.ship.weapons.ready", status.weaponRounds()).getString();
			};
			row(graphics, font, y, "weapons", value,
				weapons == WeaponService.Summary.NO_AMMO || weapons == WeaponService.Summary.DISABLED ? BAD : AMBER);
			y += ROW;
		}
		if (!status.controlling()) {
			row(graphics, font, y, "status", Component.translatable("hud.spacecraft.ship.passenger").getString(), LABEL);
		} else if (status.hasDockFlag(PilotStatusPayload.CONTROLLED_BY_OTHER)) {
			// Membre passif d'un groupe amarré : les commandes sont celles d'un autre vaisseau du groupe (D4).
			row(graphics, font, y, "status", Component.translatable("hud.spacecraft.ship.dock.controlled_by_other").getString(), BAD);
		} else {
			row(graphics, font, y, "status", Component.translatable("hud.spacecraft.ship.in_control").getString(), AMBER);
		}
	}

	/** Lignes des roues : frein à main, roues au sol sur le total, puissance de leur propulsion. */
	private static final int WHEEL_ROWS = 3;

	/**
	 * Roues (WHEELS_DESIGN, lot R3) : frein à main (prédit pour le pilote aux commandes, sinon celui de l'état reçu), roues au sol sur
	 * le total (ambre si toutes portent, rouge si aucune), puissance de la propulsion des roues.
	 */
	private static int wheelRows(GuiGraphicsExtractor graphics, Font font, ShipEntity ship, PilotStatusPayload status, int x0, int y) {
		Boolean predicted = ClientShipPrediction.predictedHandbrakeOrNull(ship.getId());
		boolean handbrake = predicted != null ? predicted : status.handbrake();
		row(graphics, font, y, "handbrake", Component.translatable(handbrake ? "hud.spacecraft.ship.handbrake.on" : "hud.spacecraft.ship.handbrake.off")
			.getString(), handbrake ? BAD : AMBER);
		y += ROW;
		int touching = Byte.toUnsignedInt(status.wheelsTouching());
		int count = Byte.toUnsignedInt(status.wheelCount());
		row(graphics, font, y, "wheels", touching + " / " + count, touching == count ? AMBER : touching == 0 ? BAD : LABEL);
		y += ROW;
		// Sans barre : le libellé est trop long pour en laisser la place.
		row(graphics, font, y, "wheel_power", PowerFormat.megawatts(status.wheelPowerKW() / 1000.0), AMBER);
		return y + ROW;
	}

	/**
	 * Ligne d'amarrage (prêt avant verrouillé, comme la touche P qui verrouille d'abord ce qui est prêt ; connecteur avant
	 * patin), ou null s'il n'y a rien à dire.
	 */
	private static @Nullable String dockLine(PilotStatusPayload status) {
		String key;
		if (status.hasDockFlag(PilotStatusPayload.CONNECTOR_READY)) {
			key = "connector_ready";
		} else if (status.hasDockFlag(PilotStatusPayload.GEAR_READY)) {
			key = "gear_ready";
		} else if (status.hasDockFlag(PilotStatusPayload.CONNECTOR_LOCKED)) {
			key = "connector_locked";
		} else if (status.hasDockFlag(PilotStatusPayload.GEAR_LOCKED)) {
			key = "gear_locked";
		} else if (status.hasDockFlag(PilotStatusPayload.MERGE_ALIGNING)) {
			key = "merge_aligning";
		} else {
			return null;
		}
		return Component.translatable("hud.spacecraft.ship.dock." + key).getString();
	}

	/** La ligne d'amarrage affichée dit « verrouillé » : rien de prêt, un lien de connecteur ou de patin. */
	private static boolean dockLocked(PilotStatusPayload status) {
		return !status.hasDockFlag(PilotStatusPayload.CONNECTOR_READY) && !status.hasDockFlag(PilotStatusPayload.GEAR_READY)
			&& (status.hasDockFlag(PilotStatusPayload.CONNECTOR_LOCKED) || status.hasDockFlag(PilotStatusPayload.GEAR_LOCKED));
	}

	/** Lignes des outils de vaisseau : une par type présent, plus le remplissage des cargos s'il y en a. */
	private static int toolRows(ShipTools.Summary tools) {
		if (!tools.any()) {
			return 0;
		}
		int rows = tools.cargoFill() >= 0.0F ? 1 : 0;
		for (ShipToolKind kind : ShipToolKind.values()) {
			if (tools.present(kind)) {
				rows++;
			}
		}
		return rows;
	}

	private static void row(GuiGraphicsExtractor graphics, Font font, int y, String key, String value, int color) {
		graphics.text(font, Component.translatable("hud.spacecraft.ship." + key), MARGIN + PADDING, y, LABEL, false);
		graphics.text(font, value, MARGIN + WIDTH - PADDING - font.width(value), y, color, false);
	}

	/** Stock et capacité dans une même unité, choisie d'après la capacité : « 12.5 / 40.0 kWh », « 0.98 / 1.20 MWh ». */
	private static String energy(double storedMWh, double capacityMWh) {
		return PowerFormat.megawattHoursOf(storedMWh, capacityMWh);
	}
}
