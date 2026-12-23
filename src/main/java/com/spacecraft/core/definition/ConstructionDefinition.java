package com.spacecraft.core.definition;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.Direction;
import net.minecraft.world.item.Item;

/**
 * Liste de construction d'un bloc (P4_DESIGN §2.1) : groupes de composants dans l'ordre de montage, unité critique, temps
 * de soudure et orientations admises par l'outil de construction. Immuable ; les valeurs dérivées (unités aplaties,
 * intégrités, seuils cumulés) sont calculées une fois.
 *
 * <p>Notation : {@code units[i]} est la i-ème unité de la liste aplatie (N unités), {@code w[i]} son intégrité,
 * {@code c[k] = Σ_{i<k} w[i]} le seuil cumulé ({@code c[0] = 0}, {@code c[N] = max}). Le bloc est fonctionnel au-delà
 * de {@code c[criticalUnit + 1]}.
 */
public final class ConstructionDefinition {
	/** Groupe de {@code count} unités identiques. */
	public record ComponentGroup(Item item, int count) {
		public ComponentGroup {
			if (count <= 0) {
				throw new IllegalArgumentException("Groupe vide : " + item);
			}
		}
	}

	/** Toutes les orientations (blocs à 6 faces). */
	public static final Set<Direction> ALL_FACINGS = Collections.unmodifiableSet(EnumSet.allOf(Direction.class));
	/** Orientations horizontales (poste de pilotage). */
	public static final Set<Direction> HORIZONTAL_FACINGS = Collections.unmodifiableSet(
		EnumSet.of(Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST));

	private final List<ComponentGroup> groups;
	private final Item[] units;
	private final float[] cumulative;
	private final int criticalUnit;
	private final float buildSeconds;
	private final Set<Direction> allowedFacings;
	private final boolean declared;

	/**
	 * @param groups         groupes dans l'ordre de montage (au moins une unité)
	 * @param weights        intégrité de chaque unité de la liste aplatie
	 * @param criticalUnit   indice (0-based, liste aplatie) de l'unité critique
	 * @param buildSeconds   temps de soudure de 0 à 100 % à vitesse 1
	 * @param allowedFacings orientations que l'outil de construction peut imposer
	 * @param declared       faux pour la définition de repli d'un bloc qui ne déclare pas de liste
	 */
	public ConstructionDefinition(List<ComponentGroup> groups, float[] weights, int criticalUnit, float buildSeconds,
		Set<Direction> allowedFacings, boolean declared) {
		if (groups.isEmpty()) {
			throw new IllegalArgumentException("Liste de construction vide");
		}
		this.groups = List.copyOf(groups);
		List<Item> flat = new ArrayList<>();
		for (ComponentGroup group : groups) {
			for (int i = 0; i < group.count(); i++) {
				flat.add(group.item());
			}
		}
		this.units = flat.toArray(Item[]::new);
		if (weights.length != units.length) {
			throw new IllegalArgumentException("Intégrités : " + weights.length + " valeurs pour " + units.length + " unités");
		}
		if (criticalUnit < 0 || criticalUnit >= units.length) {
			throw new IllegalArgumentException("Unité critique hors liste : " + criticalUnit);
		}
		if (!(buildSeconds > 0.0F)) {
			throw new IllegalArgumentException("Temps de soudure invalide : " + buildSeconds);
		}
		this.cumulative = new float[units.length + 1];
		for (int i = 0; i < units.length; i++) {
			if (!(weights[i] > 0.0F)) {
				throw new IllegalArgumentException("Intégrité d'unité invalide : " + weights[i]);
			}
			cumulative[i + 1] = cumulative[i] + weights[i];
		}
		this.criticalUnit = criticalUnit;
		this.buildSeconds = buildSeconds;
		this.allowedFacings = Set.copyOf(allowedFacings);
		this.declared = declared;
	}

	/** Définition dont l'intégrité de chaque unité vient de {@link ComponentIntegrity}. */
	public static ConstructionDefinition of(List<ComponentGroup> groups, int criticalUnit, float buildSeconds, Set<Direction> allowedFacings) {
		List<Float> weights = new ArrayList<>();
		for (ComponentGroup group : groups) {
			for (int i = 0; i < group.count(); i++) {
				weights.add(ComponentIntegrity.of(group.item()));
			}
		}
		float[] array = new float[weights.size()];
		for (int i = 0; i < array.length; i++) {
			array[i] = weights.get(i);
		}
		return new ConstructionDefinition(groups, array, criticalUnit, buildSeconds, allowedFacings, true);
	}

	public List<ComponentGroup> groups() {
		return groups;
	}

	/** Nombre d'unités N. */
	public int unitCount() {
		return units.length;
	}

	/** Objet de l'unité {@code index} (liste aplatie). */
	public Item unit(int index) {
		return units[index];
	}

	/** Intégrité de l'unité {@code index}. */
	public float weight(int index) {
		return cumulative[index + 1] - cumulative[index];
	}

	/** Seuil cumulé {@code c[k]}, {@code 0 ≤ k ≤ N}. */
	public float cumulative(int k) {
		return cumulative[k];
	}

	public float maxIntegrity() {
		return cumulative[units.length];
	}

	public int criticalUnit() {
		return criticalUnit;
	}

	/** Intégrité à partir de laquelle le bloc est fonctionnel. */
	public float criticalIntegrity() {
		return cumulative[criticalUnit + 1];
	}

	public float buildSeconds() {
		return buildSeconds;
	}

	public Set<Direction> allowedFacings() {
		return allowedFacings;
	}

	/** Vrai si le bloc déclare sa liste (il apparaît dans la palette de l'outil de construction). */
	public boolean isDeclared() {
		return declared;
	}

	/** Points soudés par tick à la vitesse donnée (soudeuse de base : 1). */
	public float weldPerTick(double speed) {
		return (float) (maxIntegrity() / (buildSeconds * 20.0) * speed);
	}

	/** Nombre total d'unités de cet objet dans la liste. */
	public int totalOf(Item item) {
		int total = 0;
		for (Item unit : units) {
			if (unit == item) {
				total++;
			}
		}
		return total;
	}

	/** Nombre d'unités de cet objet parmi les {@code mounted} premières. */
	public int mountedOf(Item item, int mounted) {
		int total = 0;
		for (int i = 0; i < Math.min(mounted, units.length); i++) {
			if (units[i] == item) {
				total++;
			}
		}
		return total;
	}
}
