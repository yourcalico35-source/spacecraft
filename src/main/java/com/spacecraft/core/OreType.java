package com.spacecraft.core;

/**
 * Minerais propres au mod (le fer et l'or restent ceux de vanilla).
 * Les identifiants dérivés suivent docs/CONTENT.md.
 *
 * <p>Expérience à la casse (demande du joueur du 2026-10-28), tirée uniformément dans [{@link #minExperience} ;
 * {@link #maxExperience}] comme les minerais vanilla ({@code DropExperienceBlock}, variante deepslate identique), selon la part
 * du minerai dans les gisements des astéroïdes rocheux (familles pondérées, {@code OreExperienceTest}) : nickel et silicium
 * ≈ 18 % chacun, 0 à 2 (comme le charbon) ; cobalt et magnésium ≈ 9,5 %, 1 à 3 ; argent ≈ 7,6 %, plus rare qu'eux, 2 à 5 (comme
 * le lapis-lazuli) ; platine et uranium ≈ 4,5 %, 3 à 7 (comme le diamant). Le fer et l'or vanilla gardent 0.
 */
public enum OreType {
	NICKEL("nickel", "nickel_ingot", Rarity.COMMON, 0, 2),
	SILICON("silicon", "silicon_wafer", Rarity.COMMON, 0, 2),
	COBALT("cobalt", "cobalt_ingot", Rarity.MEDIUM, 1, 3),
	MAGNESIUM("magnesium", "magnesium_powder", Rarity.MEDIUM, 1, 3),
	SILVER("silver", "silver_ingot", Rarity.MEDIUM, 2, 5),
	PLATINUM("platinum", "platinum_ingot", Rarity.RARE, 3, 7),
	URANIUM("uranium", "uranium_ingot", Rarity.RARE, 3, 7);

	private final String material;
	private final String refinedId;
	private final Rarity rarity;
	private final int minExperience;
	private final int maxExperience;

	OreType(String material, String refinedId, Rarity rarity, int minExperience, int maxExperience) {
		this.material = material;
		this.refinedId = refinedId;
		this.rarity = rarity;
		this.minExperience = minExperience;
		this.maxExperience = maxExperience;
	}

	/** Nom du matériau, ex. {@code nickel}. */
	public String material() {
		return material;
	}

	public String oreId() {
		return material + "_ore";
	}

	public String deepslateOreId() {
		return "deepslate_" + material + "_ore";
	}

	public String rawId() {
		return "raw_" + material;
	}

	/** Bloc de stockage du minerai brut (9 minerais bruts), ex. {@code raw_nickel_block}. */
	public String rawBlockId() {
		return rawId() + "_block";
	}

	/** Produit raffiné (lingot, plaquette ou poudre selon le matériau). */
	public String refinedId() {
		return refinedId;
	}

	/** Faux pour la plaquette de silicium et la poudre de magnésium. */
	public boolean refinesToIngot() {
		return refinedId.endsWith("_ingot");
	}

	public Rarity rarity() {
		return rarity;
	}

	/** Expérience minimale à la casse (points, bornes comprises). */
	public int minExperience() {
		return minExperience;
	}

	/** Expérience maximale à la casse (points, bornes comprises). */
	public int maxExperience() {
		return maxExperience;
	}

	/** Pilote la fréquence de génération et l'outil requis pour miner. */
	public enum Rarity {
		COMMON,
		MEDIUM,
		RARE
	}
}
