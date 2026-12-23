package com.spacecraft.ship.weather;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

/**
 * Règles d'arrondi des toits de vaisseau (chantier « weather ») : bas entier d'une colonne de pluie ({@link ShipRainShelter#rainFloor})
 * et case de « carte des hauteurs » des particules et du son ({@link ShipRainShelter#heightmapCell}).
 */
class ShipRainShelterTest {
	private static final double TAN_30 = Math.tan(Math.toRadians(30.0));

	@Test
	void fullRoofStopsTheRainOnItsTopFace() {
		assertEquals(70, ShipRainShelter.rainFloor(70.0, 69.0, 0.0), "toit entier, un bloc");
		assertEquals(70, ShipRainShelter.rainFloor(70.0, 66.0, 0.0), "toit entier, quatre blocs");
		// Arrondis de la pose : un dessus à 1e-7 près reste le même bloc.
		assertEquals(70, ShipRainShelter.rainFloor(69.9999999, 68.9999999, 0.0));
		assertEquals(70, ShipRainShelter.rainFloor(70.0000001, 69.0000001, 0.0));
		assertEquals(70, ShipRainShelter.heightmapCell(70.0));
		assertEquals(70, ShipRainShelter.heightmapCell(69.9999999));
		assertEquals(70, ShipRainShelter.heightmapCell(70.0000001));
	}

	@Test
	void fractionalRoofStopsTheRainInsideItsThickness() {
		assertEquals(70, ShipRainShelter.rainFloor(70.4, 69.4, 0.0), "dessus à 0,4 : dans l'épaisseur");
		assertEquals(70, ShipRainShelter.rainFloor(70.02, 69.02, 0.0), "dessus à 0,02 : dans l'épaisseur");
		assertEquals(70, ShipRainShelter.rainFloor(70.4, 67.4, 0.0), "toit épais");
		assertEquals(71, ShipRainShelter.heightmapCell(70.4));
	}

	@Test
	void thinRoofFallsBackAboveTheRoof() {
		// Un bloc d'épaisseur, dessus à 0,97 : le bas entier 70 serait sous le toit (69,97 + 0,05 > 70) ; la pluie s'arrête à 71.
		assertEquals(71, ShipRainShelter.rainFloor(70.97, 69.97, 0.0));
		assertEquals(71, ShipRainShelter.heightmapCell(70.97));
	}

	@Test
	void tiltedRoofKeepsTheSheetEdgeAboveItsCeiling() {
		// Toit d'un bloc incliné de 30° : 1,155 bloc d'épaisseur verticale, marge 0,05 + 0,5·tan 30° = 0,339.
		assertEquals(71, ShipRainShelter.rainFloor(70.9, 70.9 - 1.0 / Math.cos(Math.toRadians(30.0)), TAN_30), "repli au-dessus");
		assertEquals(70, ShipRainShelter.rainFloor(70.9, 67.4, TAN_30), "toit épais incliné : dans l'épaisseur");
		assertEquals(70, ShipRainShelter.rainFloor(70.5, 69.1, TAN_30), "assez épais sous le bas entier");
		assertEquals(71, ShipRainShelter.rainFloor(70.5, 69.7, TAN_30), "trop mince sous le bas entier");
		// Marge plafonnée à un bloc.
		assertEquals(71, ShipRainShelter.rainFloor(70.5, 69.1, 10.0));
		assertEquals(70, ShipRainShelter.rainFloor(70.5, 68.9, 10.0));
	}
}
