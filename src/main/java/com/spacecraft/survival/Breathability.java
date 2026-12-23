package com.spacecraft.survival;

import com.spacecraft.pressure.PressureService;
import com.spacecraft.pressure.RoomAir;
import com.spacecraft.ship.physics.AtmosphereModel;
import com.spacecraft.space.SpaceRules;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;

/**
 * Respirabilité de l'air (P5_DESIGN §4.1). L'environnement :
 * <ul>
 *   <li>overworld : densité de l'atmosphère ({@link AtmosphereModel}) au moins {@link SuitSettings#breathableMinDensity},
 *       soit jusqu'à y = 600 par défaut ;</li>
 *   <li>nether : oui ; End : selon {@link SuitSettings#endBreathable} (oui par défaut, pour le combat du dragon ; non :
 *       air raréfié) ;</li>
 *   <li>toutes les tranches de l'espace ({@link SpaceRules#isSpaceLike}) : non, lu en premier (une dimension qui joue une
 *       tranche en test l'est aussi) ;</li>
 *   <li>dimensions des autres mods : oui.</li>
 * </ul>
 * Pièces pressurisées (P7, contrat unique {@link com.spacecraft.pressure.RoomOxygenProvider} implémenté par
 * {@link PressureService#PROVIDER}) : elles s'ajoutent à l'environnement par un OU ({@link RoomAir#combine}). Une pièce
 * ne rend donc jamais irrespirable un air qui l'est (une pièce vide sur Terre n'asphyxie pas), l'environnement n'est
 * jamais une source d'oxygène pour la pièce, et une pièce en cours de calcul garde le verdict précédent.
 */
public final class Breathability {
	private Breathability() {
	}

	/**
	 * Verdict d'un tick.
	 *
	 * @param breathable l'air que respire le joueur casque ouvert est respirable
	 * @param fromRoom   il ne l'est que grâce à une pièce pressurisée : casque ouvert, le joueur en respire l'O2
	 *                   ({@link PressureService#consumeBreath})
	 */
	public record Breath(boolean breathable, boolean fromRoom) {
		public static final Breath ENVIRONMENT = new Breath(true, false);
		public static final Breath ROOM = new Breath(true, true);
		/** Pièce en cours de calcul, verdict précédent respirable : gardé, sans rien consommer. */
		public static final Breath HELD = new Breath(true, false);
		public static final Breath NONE = new Breath(false, false);
	}

	/** Air respirable à hauteur des yeux {@code eyeY} de la dimension {@code dimension}, hors pièces pressurisées. */
	public static boolean isBreathable(ResourceKey<Level> dimension, double eyeY) {
		if (SpaceRules.isSpaceLike(dimension)) {
			return false;
		}
		if (dimension == Level.OVERWORLD) {
			return AtmosphereModel.density(dimension, eyeY) >= SuitSettings.breathableMinDensity;
		}
		if (dimension == Level.NETHER) {
			return true;
		}
		if (dimension == Level.END) {
			return SuitSettings.endBreathable;
		}
		return true;
	}

	/**
	 * Respirabilité pour ce joueur : {@code RoomAir.combine(environnement, PressureService.airAt(p), previous)}. La pièce
	 * n'est consultée que si l'environnement est irrespirable (quelques recherches dans des tables, au plus une fois par
	 * joueur et par tick).
	 *
	 * @param previous verdict du tick précédent ({@code SuitRuntime#lastBreathable}, vrai au premier tick)
	 */
	public static Breath at(ServerPlayer player, boolean previous) {
		if (isBreathable(player.level().dimension(), player.getEyeY())) {
			return Breath.ENVIRONMENT;
		}
		RoomAir air = PressureService.PROVIDER.airAt(player);
		if (!RoomAir.combine(false, air, previous)) {
			return Breath.NONE;
		}
		return air.kind() == RoomAir.Kind.PENDING ? Breath.HELD : Breath.ROOM;
	}
}
