package com.spacecraft.ship;

import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Champs de gravité des vaisseaux en un point du monde ({@link ShipManager#fieldsAt}). Tampon du gestionnaire, réutilisé d'une requête à
 * l'autre (une requête par entité et par tick, sans allocation) : à lire tout de suite, jamais à garder.
 */
public final class ShipFieldSum {
	private final Vector3d vector = new Vector3d();
	private @Nullable ShipEntity strongest;
	private double strongestSq;
	/** Vaisseaux du point et leur champ (x, y, z), dans l'ordre d'ajout. */
	private final ObjectArrayList<ShipEntity> ships = new ObjectArrayList<>();
	private final DoubleArrayList fields = new DoubleArrayList();

	ShipFieldSum() {
	}

	/** Somme (en g, axes du monde) des champs des vaisseaux au point, chaque vaisseau borné à 1 g ; pas de plafond commun ici. */
	public Vector3d vector() {
		return vector;
	}

	/**
	 * Vaisseau dont le champ est le plus fort au point (égalité : le plus petit identifiant d'entité, le même côté client et côté
	 * serveur). Jamais null dans une réponse de {@link ShipManager#fieldsAt}.
	 */
	public @Nullable ShipEntity strongest() {
		return strongest;
	}

	/** Nombre de vaisseaux dont un champ contient le point. */
	public int size() {
		return ships.size();
	}

	public ShipEntity ship(int index) {
		return ships.get(index);
	}

	/** Champ (en g, axes du monde) du vaisseau {@link #ship ship(index)} au point, écrit dans {@code dest}. */
	public Vector3d field(int index, Vector3d dest) {
		return dest.set(fields.getDouble(3 * index), fields.getDouble(3 * index + 1), fields.getDouble(3 * index + 2));
	}

	void clear() {
		vector.zero();
		strongest = null;
		strongestSq = 0.0;
		ships.clear();
		fields.clear();
	}

	/** Ajoute le champ {@code field} (axes du monde) de {@code ship}, de norme au carré {@code strengthSq}. */
	void add(ShipEntity ship, Vector3d field, double strengthSq) {
		vector.add(field);
		ships.add(ship);
		fields.add(field.x);
		fields.add(field.y);
		fields.add(field.z);
		if (strongest == null || strengthSq > strongestSq || strengthSq == strongestSq && ship.getId() < strongest.getId()) {
			strongest = ship;
			strongestSq = strengthSq;
		}
	}
}
