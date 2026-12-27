package com.spacecraft.script;

/**
 * Page demandée par un programme pour un écran ({@link ScriptValue.Ref#id()}). Comme les actions, elle est mise de côté et
 * l'hôte ne la publie qu'à la fin du lancement, s'il se termine sans erreur ; elle remplace toute la page précédente.
 */
public record ScreenWrite(long screen, ScreenPage page) {
}
