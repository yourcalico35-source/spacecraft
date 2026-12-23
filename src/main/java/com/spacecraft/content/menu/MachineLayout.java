package com.spacecraft.content.menu;

/**
 * Disposition des emplacements d'une machine : rôles (plages d'indices) et positions à l'écran,
 * partagées par le menu (serveur et client) et l'écran. Les plages sont semi-ouvertes [from, to).
 */
public enum MachineLayout {
	/**
	 * Kit de survie : minerai (0), lingots (1–6, sortie du raffinage et entrée de l'assemblage),
	 * composants (7–9).
	 */
	SURVIVAL_KIT(176, 216, 134,
		new int[][]{{8, 82}, {52, 82}, {70, 82}, {88, 82}, {106, 82}, {124, 82}, {142, 82}, {116, 102}, {134, 102}, {152, 102}},
		0, 1, 7, 1, 7, 7, 10, 2),
	/** Raffinerie : minerai (0), lingots (1–4). */
	REFINERY(176, 176, 94,
		new int[][]{{26, 30}, {116, 21}, {134, 21}, {116, 39}, {134, 39}},
		0, 1, 5, 0, 0, 1, 5, 0),
	/** Assembleur : lingots (0–8), composants (9–11). */
	ASSEMBLER(176, 234, 152,
		new int[][]{{8, 100}, {26, 100}, {44, 100}, {62, 100}, {80, 100}, {98, 100}, {116, 100}, {134, 100}, {152, 100},
			{116, 120}, {134, 120}, {152, 120}},
		-1, 0, 0, 0, 9, 9, 12, 3);

	private final int imageWidth;
	private final int imageHeight;
	private final int inventoryY;
	private final int[][] slots;
	private final int refineInput;
	private final int refineOutFrom;
	private final int refineOutTo;
	private final int assemblyInFrom;
	private final int assemblyInTo;
	private final int outputFrom;
	private final int outputTo;
	private final int recipeRows;

	MachineLayout(int imageWidth, int imageHeight, int inventoryY, int[][] slots, int refineInput, int refineOutFrom, int refineOutTo,
		int assemblyInFrom, int assemblyInTo, int outputFrom, int outputTo, int recipeRows) {
		this.imageWidth = imageWidth;
		this.imageHeight = imageHeight;
		this.inventoryY = inventoryY;
		this.slots = slots;
		this.refineInput = refineInput;
		this.refineOutFrom = refineOutFrom;
		this.refineOutTo = refineOutTo;
		this.assemblyInFrom = assemblyInFrom;
		this.assemblyInTo = assemblyInTo;
		this.outputFrom = outputFrom;
		this.outputTo = outputTo;
		this.recipeRows = recipeRows;
	}

	public int size() {
		return slots.length;
	}

	public int slotX(int slot) {
		return slots[slot][0];
	}

	public int slotY(int slot) {
		return slots[slot][1];
	}

	public int imageWidth() {
		return imageWidth;
	}

	public int imageHeight() {
		return imageHeight;
	}

	/** Ordonnée de la première rangée de l'inventaire du joueur. */
	public int inventoryY() {
		return inventoryY;
	}

	/** Emplacement du minerai à raffiner, -1 si la machine ne raffine pas. */
	public int refineInput() {
		return refineInput;
	}

	public boolean refines() {
		return refineInput >= 0;
	}

	public int refineOutFrom() {
		return refineOutFrom;
	}

	public int refineOutTo() {
		return refineOutTo;
	}

	public boolean assembles() {
		return assemblyInTo > assemblyInFrom;
	}

	public int assemblyInFrom() {
		return assemblyInFrom;
	}

	public int assemblyInTo() {
		return assemblyInTo;
	}

	/** Sorties : extractibles par le réseau et poussées vers les cargos. */
	public int outputFrom() {
		return outputFrom;
	}

	public int outputTo() {
		return outputTo;
	}

	public boolean isOutput(int slot) {
		return slot >= outputFrom && slot < outputTo;
	}

	/** Rangées de la grille de recettes (9 colonnes) ; 0 si la machine n'assemble pas. */
	public int recipeRows() {
		return recipeRows;
	}
}
