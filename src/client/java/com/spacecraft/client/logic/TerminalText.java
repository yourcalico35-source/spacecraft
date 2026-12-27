package com.spacecraft.client.logic;

import com.spacecraft.content.block.mech.JointBase;
import com.spacecraft.core.PowerFormat;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionDef;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.BlockActions;
import com.spacecraft.logic.EquipService;
import com.spacecraft.logic.GridActions;
import com.spacecraft.logic.PropertyDef;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.logic.StatusDetail;
import com.spacecraft.logic.terminal.GridPalette;
import com.spacecraft.logic.terminal.TerminalEntry;
import com.spacecraft.logic.terminal.TerminalHeader;
import java.util.Locale;
import java.util.Set;
import net.minecraft.network.chat.Component;
import org.jspecify.annotations.Nullable;

/**
 * Libellés du terminal et de l'éditeur d'actions (P9, lot 2) : membres de la construction, noms des blocs, valeurs
 * principales, cibles et actions. Le client ne connaît des actions que leurs définitions ({@link BlockActions},
 * {@link GridActions}), enregistrées au démarrage commun.
 */
public final class TerminalText {
	/** Propriétés affichées en pourcentage. */
	private static final Set<String> PERCENT = Set.of("charge", "fill", "integrity", "thrust", "thrust_limit", "power_satisfaction");

	private TerminalText() {
	}

	/**
	 * Libellé d'un membre : le nom d'un vaisseau nommé ({@code S:<nom>}), sinon « Grille sans nom #<id> » (vaisseau sans nom
	 * {@code S#<id>}, grille du monde {@code W#<id>}).
	 */
	public static Component member(String raw) {
		if (raw.startsWith("S:")) {
			return Component.literal(raw.substring(2));
		}
		String id = raw.length() > 2 && raw.charAt(1) == '#' ? raw.substring(2) : "?";
		return Component.translatable("gui.spacecraft.terminal.member.unnamed", id);
	}

	/** Couleur du membre {@code member} de la construction reçue ({@link GridPalette} ; grille de l'ancre : blanc). */
	public static int memberColor(TerminalHeader header, int member) {
		return GridPalette.color(header.slot(member));
	}

	/** Nom affiché d'une entrée : le nom donné, sinon celui du bloc. */
	public static Component name(TerminalEntry entry) {
		return entry.name().isEmpty() ? entry.block().getName() : Component.literal(entry.name());
	}

	/**
	 * État d'une entrée, comme l'écran générique : sous le seuil critique, à l'arrêt, sinon l'état détaillé du bloc
	 * ({@link StatusDetail} : « Au travail », « Arrêté : cargo plein », « Manque : Plaque d'acier »…) ou « En marche ».
	 */
	public static Component state(TerminalEntry entry) {
		if (!entry.has(TerminalEntry.FUNCTIONAL)) {
			return Component.translatable("gui.spacecraft.config.status.damaged");
		}
		if (!entry.has(TerminalEntry.ENABLED)) {
			return Component.translatable("gui.spacecraft.config.status.off");
		}
		StatusDetail.Status status = entry.status();
		if (status.isEmpty()) {
			return Component.translatable("gui.spacecraft.config.status.working");
		}
		return status.argument().isEmpty() ? Component.translatable(status.key())
			: Component.translatable(status.key(), Component.translatable(status.argument()));
	}

	/** Valeur principale formatée, ou vide (articulation : angle en degrés, ou extension en mètres pour un piston). */
	public static String value(TerminalEntry entry) {
		if (entry.mainProperty().isEmpty() || Float.isNaN(entry.mainValue())) {
			return "";
		}
		if (entry.mainProperty().equals("value") && entry.block() instanceof JointBase joint) {
			return String.format(Locale.ROOT, joint.kind().rotates() ? "%.1f°" : "%.2f m", entry.mainValue());
		}
		return format(entry.mainProperty(), entry.mainValue(), PropertyRegistry.find(entry.type(), entry.mainProperty()));
	}

	/** Puissance donnée en watts, au format des écrans du mod ({@link PowerFormat#megawatts}). */
	public static String watts(long watts) {
		return PowerFormat.megawatts(watts / 1.0E6);
	}

	/** Valeur d'une propriété formatée selon son unité. */
	public static String format(String property, double value, @Nullable PropertyDef def) {
		if (def != null && def.kind() == PropertyDef.Kind.BOOL) {
			return Component.translatable(value >= 0.5 ? "gui.spacecraft.config.yes" : "gui.spacecraft.config.no").getString();
		}
		if (PERCENT.contains(property)) {
			return Math.round(value * 100.0) + " %";
		}
		String unit = switch (property) {
			case "stored_mwh" -> " MWh";
			case "input_mw", "output_mw" -> " MW";
			case "litres" -> " L";
			case "remaining_s" -> " s";
			default -> "";
		};
		return (Math.abs(value) >= 100.0 ? String.format(Locale.ROOT, "%.0f", value) : String.format(Locale.ROOT, "%.2f", value)) + unit;
	}

	/** Cible d'une action, lue dans la construction reçue (bloc absent : « ? »). */
	public static Component target(ActionTarget target, ClientTerminal.View view) {
		return switch (target) {
			case ActionTarget.GridRef grid -> Component.translatable("gui.spacecraft.actions.grid");
			case ActionTarget.GroupRef group -> Component.literal("[" + group.name() + "]");
			case ActionTarget.BlockRef block -> {
				TerminalEntry entry = view.get(block.blockId());
				yield entry == null ? Component.translatable("gui.spacecraft.actions.missing") : name(entry);
			}
		};
	}

	/** Libellé d'une action (définition de la cible si elle est connue, sinon clé par défaut). */
	public static Component action(ActionSlot slot, ClientTerminal.View view) {
		Component label = Component.translatable(labelKey(slot, view));
		return switch (slot.arg()) {
			case ActionArg.None none -> label;
			case ActionArg.Bool bool -> label.copy().append(" = ").append(Component.translatable(bool.value() ? "gui.spacecraft.config.yes" : "gui.spacecraft.config.no"));
			case ActionArg.Num num -> label.copy().append(" = " + String.format(Locale.ROOT, "%.2f", num.value()));
			case ActionArg.Text text -> label.copy().append(" = « " + text.value() + " »");
		};
	}

	/** Clé du libellé d'une action. */
	static String labelKey(ActionSlot slot, ClientTerminal.View view) {
		if (slot.actionId().equals(EquipService.EQUIP)) {
			return EquipService.EQUIP_LABEL;
		}
		ActionDef def = switch (slot.target()) {
			case ActionTarget.GridRef grid -> GridActions.find(slot.actionId());
			case ActionTarget.BlockRef block -> {
				TerminalEntry entry = view.get(block.blockId());
				yield entry == null ? null : BlockActions.find(entry.type(), slot.actionId());
			}
			case ActionTarget.GroupRef group -> null;
		};
		return def != null ? def.labelKey() : "action.spacecraft." + slot.actionId();
	}
}
