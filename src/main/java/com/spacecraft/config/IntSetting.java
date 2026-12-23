package com.spacecraft.config;

/**
 * Réglage serveur entier borné : nom (clé de commande et du fichier), défaut, bornes incluses, clé de traduction de sa
 * description. La valeur courante est statique, lue et écrite sur le thread du serveur ({@link ServerSettings}).
 */
public final class IntSetting {
	private final String name;
	private final int defaultValue;
	private final int min;
	private final int max;
	private final String descriptionKey;
	private volatile int value;

	public IntSetting(String name, int defaultValue, int min, int max, String descriptionKey) {
		if (min > max || defaultValue < min || defaultValue > max) {
			throw new IllegalArgumentException("Réglage " + name + " : défaut " + defaultValue + " hors de [" + min + ", " + max + "]");
		}
		this.name = name;
		this.defaultValue = defaultValue;
		this.min = min;
		this.max = max;
		this.descriptionKey = descriptionKey;
		this.value = defaultValue;
	}

	public String name() {
		return name;
	}

	public int defaultValue() {
		return defaultValue;
	}

	public int min() {
		return min;
	}

	public int max() {
		return max;
	}

	/** Clé de traduction de la description (affichée par {@code /spacecraft config}). */
	public String descriptionKey() {
		return descriptionKey;
	}

	/** Valeur courante. */
	public int get() {
		return value;
	}

	public boolean inBounds(long candidate) {
		return candidate >= min && candidate <= max;
	}

	/** Change la valeur courante ; refuse (rien ne change) une valeur hors bornes. */
	public void set(int newValue) {
		if (!inBounds(newValue)) {
			throw new IllegalArgumentException("Réglage " + name + " : " + newValue + " hors de [" + min + ", " + max + "]");
		}
		value = newValue;
	}

	public void reset() {
		value = defaultValue;
	}
}
