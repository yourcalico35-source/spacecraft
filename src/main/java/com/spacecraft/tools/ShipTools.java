package com.spacecraft.tools;

import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.logic.ActionDef;
import com.spacecraft.logic.ArgType;
import com.spacecraft.logic.BlockActions;
import com.spacecraft.logic.PropertyDef;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.registry.ModBlockEntities;
import java.util.List;
import net.minecraft.world.item.ItemStack;

/**
 * Outils de vaisseau (P9, lot 3) : actions et propriétés (P9_DESIGN §6.1), résumé du HUD du pilote (§7.5). Appelé une fois
 * par {@code SpaceCraft#onInitialize}, après le socle logique.
 * <ul>
 *   <li>Actions : {@code use_toggle} (marche continue), et ses deux moitiés {@code use_on}, {@code use_off} (minuterie,
 *       programme) ; marche/arrêt communs. Les outils sont équipables ({@code Equippable}) : l'action {@code equip} de la
 *       barre d'outils d'un poste (lot 2) leur donne la gâchette du pilote ({@link ShipToolBlockEntity#setTriggerHeld}).</li>
 *   <li>Propriétés : {@code active} (utilisé : marche continue ou gâchette), {@code blocked} (utilisé mais empêché : cargo
 *       plein, composant manquant, sans énergie), {@code status} (rang de {@link ShipToolStatus}).</li>
 * </ul>
 */
public final class ShipTools {
	/** Bits par outil dans {@link #summaryFlags} : présent, actif, bloqué. */
	private static final int BITS_PER_KIND = 3;

	private ShipTools() {
	}

	public static void initialize() {
		BlockActions.register(ModBlockEntities.SHIP_TOOL, List.of(
			ActionDef.of("use_toggle", ArgType.NONE, call -> tool(call.block()).setContinuous(!tool(call.block()).isContinuous())),
			ActionDef.of("use_on", ArgType.NONE, call -> tool(call.block()).setContinuous(true)),
			ActionDef.of("use_off", ArgType.NONE, call -> tool(call.block()).setContinuous(false))));
		PropertyRegistry.register(ModBlockEntities.SHIP_TOOL, List.of(
			PropertyDef.bool("active", be -> be instanceof ShipToolBlockEntity tool && tool.isActive()),
			PropertyDef.bool("blocked", be -> be instanceof ShipToolBlockEntity tool && tool.isActive() && tool.status().blocked()),
			// Rang de ShipToolStatus (0 arrêt … 5 cargo plein, 6 composant manquant, 7 sans propriétaire, 8 limite de vaisseaux et de
			// bases du propriétaire ; valeurs ajoutées en fin), comme le status des bouches d'aération : un programme distingue ainsi
			// « cargo plein » de « composant manquant » (fusion du lot 6).
			PropertyDef.number("status", be -> be instanceof ShipToolBlockEntity tool ? tool.status().ordinal() : 0.0)));
	}

	private static ShipToolBlockEntity tool(SEBlockEntity blockEntity) {
		if (blockEntity instanceof ShipToolBlockEntity tool) {
			return tool;
		}
		throw new IllegalStateException("action d'outil sur " + blockEntity.getType());
	}

	// --- HUD du pilote (§7.5) -----------------------------------------------------------------------------------

	/**
	 * Résumé des outils d'une grille pour le HUD : {@code flags} (par outil, présent / actif / bloqué) et remplissage des
	 * cargos ({@code cargoFill} dans [0, 1], −1 sans cargo ou sans outil).
	 */
	public record Summary(short flags, float cargoFill) {
		public static final Summary NONE = new Summary((short) 0, -1.0F);

		public boolean any() {
			return flags != 0;
		}

		public boolean present(ShipToolKind kind) {
			return bit(kind, 0);
		}

		public boolean active(ShipToolKind kind) {
			return bit(kind, 1);
		}

		public boolean blocked(ShipToolKind kind) {
			return bit(kind, 2);
		}

		private boolean bit(ShipToolKind kind, int offset) {
			return (flags & (1 << (kind.ordinal() * BITS_PER_KIND + offset))) != 0;
		}
	}

	/** Parcours des cargos faits par {@link #summarize} depuis le démarrage : tests (un seul par vaisseau et par envoi du HUD). */
	private static long cargoReads;

	public static long cargoReads() {
		return cargoReads;
	}

	/** Outils et cargos parmi ces block entities (celles d'un vaisseau) ; sans outil, {@link Summary#NONE} (aucun calcul de cargo). */
	public static Summary summarize(Iterable<? extends SEBlockEntity> blockEntities) {
		int flags = 0;
		for (SEBlockEntity blockEntity : blockEntities) {
			if (blockEntity instanceof ShipToolBlockEntity tool && !tool.isRemoved()) {
				int base = tool.kind().ordinal() * BITS_PER_KIND;
				flags |= 1 << base;
				if (tool.isActive()) {
					flags |= 1 << (base + 1);
					if (tool.status().blocked()) {
						flags |= 1 << (base + 2);
					}
				}
			}
		}
		if (flags == 0) {
			return Summary.NONE;
		}
		cargoReads++;
		double used = 0.0;
		int slots = 0;
		for (SEBlockEntity blockEntity : blockEntities) {
			if (blockEntity instanceof CargoContainerBlockEntity cargo && !cargo.isRemoved() && cargo.isFunctional()) {
				for (int slot = 0; slot < cargo.getContainerSize(); slot++) {
					ItemStack stack = cargo.getItem(slot);
					if (!stack.isEmpty()) {
						used += (double) stack.getCount() / Math.max(1, cargo.getMaxStackSize(stack));
					}
				}
				slots += cargo.getContainerSize();
			}
		}
		return new Summary((short) flags, slots > 0 ? (float) Math.min(1.0, used / slots) : -1.0F);
	}
}
