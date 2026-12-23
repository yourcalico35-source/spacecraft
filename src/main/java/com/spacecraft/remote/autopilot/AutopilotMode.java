package com.spacecraft.remote.autopilot;

import com.mojang.serialization.Codec;
import java.util.List;
import net.minecraft.util.StringRepresentable;

/**
 * Mode de parcours du pilote automatique (REMOTE_CONTROL_DESIGN, lot 5) :
 * <ul>
 *   <li>{@link #ONE_WAY} : aller simple, jusqu'au dernier point, puis arrêt ;</li>
 *   <li>{@link #ROUND_TRIP} : aller-retour, jusqu'au dernier point, retour au premier par le même chemin, puis arrêt ;</li>
 *   <li>{@link #PATROL} : patrouille, boucle sans fin (après le dernier point, le premier) ;</li>
 *   <li>{@link #TARGET} : poursuite de la cible verrouillée de la commande (lot 7), en éperon : point d'interception d'un vaisseau
 *       mobile, ou point fixe ; sans point ni arrivée. Il ne se choisit pas dans la liste des modes : « Attaquer » l'engage (écran,
 *       barre d'outils, action {@code attack}).</li>
 * </ul>
 * Sauvegardé par son nom ({@link #CODEC}).
 */
public enum AutopilotMode implements StringRepresentable {
	ONE_WAY("one_way"),
	ROUND_TRIP("round_trip"),
	PATROL("patrol"),
	TARGET("target");

	public static final Codec<AutopilotMode> CODEC = StringRepresentable.fromEnum(AutopilotMode::values);
	/** Modes de parcours offerts par l'écran de la commande, dans l'ordre du choix (index du champ {@code CHOICE}) ; sans le mode cible. */
	public static final List<AutopilotMode> SELECTABLE = List.of(ONE_WAY, ROUND_TRIP, PATROL);

	private final String name;

	AutopilotMode(String name) {
		this.name = name;
	}

	@Override
	public String getSerializedName() {
		return name;
	}

	/** Clé du libellé du mode. */
	public String translationKey() {
		return "gui.spacecraft.autopilot.mode." + name;
	}
}
