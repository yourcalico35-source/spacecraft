package com.spacecraft.logic;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.ConstructionAccess;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.SettingsCopyService;
import com.spacecraft.logic.screen.ScreenIndex;
import com.spacecraft.logic.screen.ScreenSync;
import com.spacecraft.logic.terminal.RemoteAccess;
import com.spacecraft.logic.terminal.TerminalService;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.DockingService;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Initialisation du socle P9 (lot S) : services (actions différées, configuration), actions et propriétés communes,
 * actions de grille, extension de construction par les connecteurs verrouillés, blocs sans marche/arrêt. Lot 2 : catalogue
 * ({@link LogicCatalog}), éditeur de listes, terminal, barre d'outils. Appelé une fois par {@code SpaceCraft#onInitialize},
 * après les registres.
 */
public final class LogicBootstrap {
	private LogicBootstrap() {
	}

	public static void initialize() {
		ActionService.initialize();
		BlockConfigService.initialize();
		SettingsCopyService.initialize();

		// Blocs passifs sans marche/arrêt (comme dans SE) : cargo ; connecteur (son verrouillage a ses propres actions, lot 2).
		BlockActions.excludeOnOff(ModBlockEntities.CARGO_CONTAINER);
		BlockActions.excludeOnOff(ModBlockEntities.CONNECTOR);

		BlockActions.registerCommon(ActionDef.of("onoff", ArgType.NONE, call -> call.block().setEnabled(!call.block().isEnabled())));
		BlockActions.registerCommon(ActionDef.of("on", ArgType.NONE, call -> call.block().setEnabled(true)));
		BlockActions.registerCommon(ActionDef.of("off", ArgType.NONE, call -> call.block().setEnabled(false)));

		PropertyRegistry.registerCommon(PropertyDef.bool("enabled", SEBlockEntity::isEnabled));
		PropertyRegistry.registerCommon(PropertyDef.bool("functional", SEBlockEntity::isFunctional));
		PropertyRegistry.registerCommon(PropertyDef.bool("working", SEBlockEntity::isWorking));
		PropertyRegistry.registerCommon(PropertyDef.number("integrity", LogicBootstrap::integrity));

		GridActions.register(ActionDef.of("dampeners_toggle", ArgType.NONE, call -> {
			if (!(call.context().ship().orElse(null) instanceof ShipEntity ship)) {
				return false;
			}
			ship.control().setDampeners(!ship.control().dampeners());
			return true;
		}));
		GridActions.register(ActionDef.of("lock_toggle", ArgType.NONE, call -> {
			if (!(call.context().ship().orElse(null) instanceof ShipEntity ship) || !(ship.level() instanceof ServerLevel level)) {
				return false;
			}
			// Comme la touche P (P8) : demande traitée en phase d'amarrage, droits de l'auteur vérifiés alors ; mais sur la seule
			// grille du bloc, pas sur les têtes de ses articulations (un automatisme vise un connecteur de tête par ses actions).
			DockingService.get(level).requestGridLockToggle(ship, call.agent().actingPlayer(level));
			return true;
		}));

		ConstructExtensions.register(ConstructResolver::connectorLinks);

		// Lot 2 : catalogue d'actions et de propriétés, éditeur de listes, terminal, barre d'outils des postes.
		LogicCatalog.register();
		RateLimits.initialize();
		ActionListService.initialize();
		ButtonLabels.initialize();
		TerminalService.initialize();
		RemoteAccess.initialize();
		ToolbarService.initialize();
		EquipService.initialize();
		// Écrans des programmes (SCREENS_DESIGN) : pages affichées, envoi aux joueurs proches.
		ScreenIndex.initialize();
		ScreenSync.initialize();
	}

	/** Intégrité relative (0 à 1) : entrée de construction de la grille, sans accès au monde par position hors de la grille. */
	static double integrity(SEBlockEntity blockEntity) {
		BlockState state = blockEntity.getBlockState();
		ConstructionDefinition def = ConstructionDefinitions.get(state);
		GridContext context = blockEntity.gridContext();
		if (def == null || context == null || def.maxIntegrity() <= 0.0F) {
			return blockEntity.isFunctional() ? 1.0 : 0.0;
		}
		ConstructionState read = ConstructionAccess.read(def, state, context.constructionState(blockEntity.gridPos()));
		return Math.min(1.0, read.integrity() / def.maxIntegrity());
	}
}
