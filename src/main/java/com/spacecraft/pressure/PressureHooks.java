package com.spacecraft.pressure;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.grid.gas.GasPool;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.ship.physics.AtmosphereModel;
import com.spacecraft.survival.Breathability;
import java.util.Objects;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import org.jspecify.annotations.Nullable;

/**
 * Points d'accroche de la pressurisation vers la survie (P7_DESIGN §21.2), branchés sur P5 par défaut :
 * <ul>
 *   <li>réserve d'O2 d'une bouche : l'oxygène du réseau de convoyeurs de la bouche ({@link #CONVEYOR_SUPPLY}, le
 *       {@link GasPool} de P5 : réservoirs d'oxygène et tampons des générateurs O2/H2), dans le monde comme à bord ;</li>
 *   <li>atmosphère : la règle de respirabilité de la combinaison ({@link #SURVIVAL_ENVIRONMENT},
 *       {@link Breathability#isBreathable}), donc une seule définition de l'air respirable pour le casque, les bouches et
 *       le HUD de pièce.</li>
 * </ul>
 * Les setters restent pour un mod tiers (autre système de gaz) ; ils ne sont pas thread-safe et s'appellent au démarrage.
 */
public final class PressureHooks {
	/** Réserve d'O2 d'un réseau de convoyeurs, vue par une bouche. */
	public interface OxygenSupply {
		/** Litres disponibles. */
		double available();

		/** Place libre (litres) dans les réservoirs. */
		double free();

		/** Retire jusqu'à {@code litres} ; renvoie ce qui a été retiré. */
		double extract(double litres);

		/** Ajoute jusqu'à {@code litres} ; renvoie ce qui a été accepté. */
		double insert(double litres);
	}

	/** Réserve d'O2 accessible depuis un bloc de grille (la bouche est un composant convoyeur). */
	@FunctionalInterface
	public interface OxygenSupplyProvider {
		@Nullable OxygenSupply supplyFor(GridContext context, BlockPos gridPos);
	}

	/** Atmosphère d'une dimension à un point du monde. */
	public interface EnvironmentAir {
		/** L'atmosphère est-elle respirable à ce point (hors pièce) ? */
		boolean breathable(ServerLevel level, double x, double y, double z);

		/** Densité de l'atmosphère, de 0 (vide) à 1 : admission d'une bouche à l'air libre. */
		default double density(ServerLevel level, double x, double y, double z) {
			return AtmosphereModel.density(level, y);
		}
	}

	/** {@link GasPool} vu comme réserve d'oxygène : chaque opération conserve exactement le gaz (P5). */
	public record GasPoolOxygen(GasPool pool) implements OxygenSupply {
		@Override
		public double available() {
			return pool.available(GasType.OXYGEN);
		}

		@Override
		public double free() {
			return pool.free(GasType.OXYGEN);
		}

		@Override
		public double extract(double litres) {
			return pool.extract(GasType.OXYGEN, litres);
		}

		@Override
		public double insert(double litres) {
			return pool.insert(GasType.OXYGEN, litres);
		}
	}

	/**
	 * Oxygène du réseau de convoyeurs que la bouche peut puiser et remplir ({@link ConveyorNetwork#gasFor} : réservoirs publics ou
	 * d'alliés) ; null si aucun de ces nœuds ne stocke ni ne fournit d'oxygène (bouche seule, ou reliée seulement à de l'hydrogène ou
	 * aux réservoirs d'un non-allié) : statut « aucune réserve d'O2 reliée ».
	 */
	public static final OxygenSupplyProvider CONVEYOR_SUPPLY = (context, gridPos) -> {
		ConveyorNetwork network = context.grid().conveyorNetwork(gridPos);
		if (network == null || !(context.getBlockEntity(gridPos) instanceof SEBlockEntity vent)) {
			return null;
		}
		GasPool pool = network.gasFor(vent);
		return pool.handles(GasType.OXYGEN) ? new GasPoolOxygen(pool) : null;
	};

	/** Atmosphère de la combinaison (P5 §4.1) : overworld jusqu'à y = 600, Nether, End selon le réglage, pas l'espace. */
	public static final EnvironmentAir SURVIVAL_ENVIRONMENT = (level, x, y, z) -> Breathability.isBreathable(level.dimension(), y);

	private static OxygenSupplyProvider oxygenSupply = CONVEYOR_SUPPLY;
	private static EnvironmentAir environment = SURVIVAL_ENVIRONMENT;

	private PressureHooks() {
	}

	public static @Nullable OxygenSupply oxygenSupply(GridContext context, BlockPos gridPos) {
		return oxygenSupply.supplyFor(context, gridPos);
	}

	public static void setOxygenSupply(OxygenSupplyProvider provider) {
		oxygenSupply = Objects.requireNonNull(provider);
	}

	public static OxygenSupplyProvider oxygenSupplyProvider() {
		return oxygenSupply;
	}

	public static EnvironmentAir environment() {
		return environment;
	}

	public static void setEnvironment(EnvironmentAir air) {
		environment = Objects.requireNonNull(air);
	}
}
