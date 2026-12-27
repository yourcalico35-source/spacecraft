package com.spacecraft.logic.program;

import com.spacecraft.content.menu.ProgramMenu;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionDef;
import com.spacecraft.logic.ArgType;
import com.spacecraft.logic.BlockActions;
import com.spacecraft.logic.LogicPermissions;
import com.spacecraft.logic.PropertyDef;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.network.payload.ProgramSourcePayload;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.script.ScriptCompiler;
import java.util.List;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;

/**
 * Bloc programmable côté serveur (P9, lot 6) : actions ({@code run} avec argument, {@code run_default} sans argument,
 * différées comme toute action qui déclenche de la logique, D8) et propriétés ({@code running} : prêt, {@code error}),
 * ordonnanceur, et réception des enregistrements ({@link ProgramSourcePayload}). Appelé une fois par
 * {@code SpaceCraft#onInitialize}, après le socle logique.
 */
public final class ProgramService {
	/** Résultat d'un enregistrement reçu (tests). */
	public enum Outcome {
		NO_MENU, RATE_LIMITED, DENIED, TOO_LONG, COMPILED, COMPILE_ERROR
	}

	private ProgramService() {
	}

	public static void initialize() {
		ProgramScheduler.initialize();
		ServerPlayNetworking.registerGlobalReceiver(ProgramSourcePayload.TYPE, (payload, context) -> onSave(context.player(), payload));
		BlockActions.register(ModBlockEntities.PROGRAMMABLE_BLOCK, List.of(
			ActionDef.deferred("run", ArgType.TEXT, call -> call.block() instanceof ProgrammableBlockEntity program
				&& call.arg() instanceof ActionArg.Text text && program.requestRun(text.value())),
			ActionDef.deferred("run_default", ArgType.NONE, call -> call.block() instanceof ProgrammableBlockEntity program
				&& program.requestRun(""))));
		PropertyRegistry.register(ModBlockEntities.PROGRAMMABLE_BLOCK, List.of(
			PropertyDef.bool("running", be -> be instanceof ProgrammableBlockEntity program && program.canRun()),
			PropertyDef.bool("error", be -> be instanceof ProgrammableBlockEntity program && program.error() != null)));
	}

	/**
	 * Enregistrement reçu d'un client (public pour les GameTests, qui simulent le paquet). Validation, dans cet ordre : menu
	 * de l'éditeur de ce numéro ouvert et valide ; débit ({@link ProgramSettings#savesPerSecond}, compté pour tout paquet qui
	 * vise un menu valide) ; droit de configurer le bloc ; taille et nombre de lignes ; puis recompilation côté serveur. Une
	 * source qui ne compile pas est gardée (le joueur ne perd pas son travail) mais ne s'exécute pas.
	 */
	public static Outcome onSave(ServerPlayer player, ProgramSourcePayload payload) {
		if (!(player.containerMenu instanceof ProgramMenu menu) || menu.containerId != payload.containerId() || !menu.stillValid(player)) {
			return Outcome.NO_MENU;
		}
		ProgrammableBlockEntity program = menu.program();
		GridContext context = program == null ? null : program.gridContext();
		if (program == null || context == null) {
			return Outcome.NO_MENU;
		}
		if (!RateLimits.tryConsume(player, RateLimits.Channel.PROGRAM_SAVE, Math.max(1, ProgramSettings.savesPerSecond))) {
			return Outcome.RATE_LIMITED;
		}
		if (!LogicPermissions.checkConfigure(player, context, program.gridPos())) {
			return Outcome.DENIED;
		}
		String source = payload.source();
		if (tooLong(source)) {
			return Outcome.TOO_LONG;
		}
		Outcome outcome = program.setSource(source) == null ? Outcome.COMPILED : Outcome.COMPILE_ERROR;
		BlockConfigService.broadcastState(player, program);
		return outcome;
	}

	/** Programme au-delà des limites du serveur (caractères, lignes). */
	static boolean tooLong(String source) {
		return source.length() > Math.min(ProgramSourcePayload.MAX_CHARS, ProgramSettings.sourceMaxChars)
			|| ScriptCompiler.lineCount(source) > ProgramSettings.sourceMaxLines;
	}
}
