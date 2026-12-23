package com.spacecraft.logic;

/**
 * Définition d'une action (P9_DESIGN §4.3) : identifiant ({@link ActionSlot#ID_PATTERN}), clé de libellé, type d'argument,
 * différée ou non (D8 : une action qui déclenche de la logique — minuterie, programme — passe par la file du tick suivant),
 * et exécuteur serveur. Le client ne lit que la définition (libellé, argument).
 *
 * @param exec renvoie vrai si l'action a eu un effet
 */
public record ActionDef(String id, String labelKey, ArgType arg, boolean deferred, Executor exec) {
	@FunctionalInterface
	public interface Executor {
		boolean execute(ActionCall call);
	}

	public ActionDef {
		if (!ActionSlot.isValidId(id)) {
			throw new IllegalArgumentException("identifiant d'action invalide : " + id);
		}
	}

	/** Action immédiate, libellé {@code action.spacecraft.<id>}. */
	public static ActionDef of(String id, ArgType arg, Executor exec) {
		return new ActionDef(id, "action.spacecraft." + id, arg, false, exec);
	}

	/** Action différée au tick suivant (D8), libellé {@code action.spacecraft.<id>}. */
	public static ActionDef deferred(String id, ArgType arg, Executor exec) {
		return new ActionDef(id, "action.spacecraft." + id, arg, true, exec);
	}
}
