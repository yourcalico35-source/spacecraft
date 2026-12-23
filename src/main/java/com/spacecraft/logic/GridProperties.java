package com.spacecraft.logic;

import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.power.PowerReport;
import com.spacecraft.ship.ShipEntity;
import java.util.List;
import java.util.OptionalDouble;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.ToDoubleFunction;
import net.minecraft.core.BlockPos;
import org.jspecify.annotations.Nullable;

/**
 * Propriétés de grille (cible {@link ActionTarget.GridRef}, P9_DESIGN §6.1) : lues sur la grille de la source, sans effet
 * de bord. Vitesse (m/s), masse (kg), altitude (Y monde du centre), gravité (m/s², au centre), amortisseurs, amarré (lien
 * de connecteur ou de patin), satisfaction électrique (0 à 1) et énergie stockée (MWh) ; une grille du monde n'a ni vitesse
 * ni masse (0), ni amortisseurs.
 */
public final class GridProperties {
	/** Propriété de grille. */
	public record Def(String id, String labelKey, PropertyDef.Kind kind, ToDoubleFunction<GridContext> read) {
		public Def {
			if (!ActionSlot.isValidId(id)) {
				throw new IllegalArgumentException("identifiant de propriété invalide : " + id);
			}
		}

		static Def number(String id, ToDoubleFunction<GridContext> read) {
			return new Def(id, "property.spacecraft." + id, PropertyDef.Kind.NUMBER, read);
		}

		static Def bool(String id, java.util.function.Predicate<GridContext> read) {
			return new Def(id, "property.spacecraft." + id, PropertyDef.Kind.BOOL, context -> read.test(context) ? 1.0 : 0.0);
		}
	}

	private static final List<Def> DEFS = new CopyOnWriteArrayList<>();

	private GridProperties() {
	}

	public static void register(Def def) {
		DEFS.removeIf(existing -> existing.id().equals(def.id()));
		DEFS.add(def);
	}

	public static List<Def> all() {
		return List.copyOf(DEFS);
	}

	public static @Nullable Def find(String id) {
		for (Def def : DEFS) {
			if (def.id().equals(id)) {
				return def;
			}
		}
		return null;
	}

	/** Valeur de la propriété de grille {@code id}, ou vide (inconnue, non finie). */
	public static OptionalDouble read(GridContext context, String id) {
		Def def = find(id);
		if (def == null) {
			return OptionalDouble.empty();
		}
		double value = def.read().applyAsDouble(context);
		return Double.isFinite(value) ? OptionalDouble.of(value) : OptionalDouble.empty();
	}

	/** Propriétés du lot 2. */
	static void registerDefaults() {
		register(Def.number("speed", context -> ship(context) instanceof ShipEntity ship ? ship.getVelocity().length() : 0.0));
		register(Def.number("mass", context -> ship(context) instanceof ShipEntity ship ? ship.getMass() : 0.0));
		register(Def.number("altitude", context -> ship(context) instanceof ShipEntity ship ? ship.getTransform().position().y()
			: anchor(context).getY()));
		register(Def.number("gravity", context -> context.gravityAt(ship(context) instanceof ShipEntity ? centerBlock(context) : anchor(context)).length()));
		register(Def.bool("dampeners", context -> ship(context) instanceof ShipEntity ship && ship.control().dampeners()));
		register(Def.bool("docked", context -> ship(context) instanceof ShipEntity ship && !ship.dock().links().isEmpty()));
		register(Def.number("power_satisfaction", context -> {
			PowerReport report = context.grid().power().lastReport();
			return report.totalDemand() > 0.0 ? Math.min(1.0, report.totalSupplied() / report.totalDemand()) : 1.0;
		}));
		register(Def.number("stored_mwh", context -> context.grid().power().lastReport().storedMWh()));
	}

	private static @Nullable ShipEntity ship(GridContext context) {
		return context.ship().orElse(null) instanceof ShipEntity ship ? ship : null;
	}

	private static BlockPos anchor(GridContext context) {
		for (var blockEntity : context.grid().blockEntities()) {
			return blockEntity.gridPos();
		}
		return BlockPos.ZERO;
	}

	private static BlockPos centerBlock(GridContext context) {
		ShipEntity ship = ship(context);
		return ship == null ? BlockPos.ZERO : BlockPos.containing(ship.getCenterOfMass().x(), ship.getCenterOfMass().y(), ship.getCenterOfMass().z());
	}
}
