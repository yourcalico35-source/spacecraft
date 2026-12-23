package com.spacecraft.client.suit.look.model;

import com.spacecraft.survival.look.SuitSlot;
import java.util.EnumMap;
import java.util.Map;

/**
 * Tassement d'une pièce au poste de pilotage fermé. La coque y a été réglée au plus près du corps et de l'armure de Minecraft
 * ({@code CockpitBodyClientGameTest}) : un casque, une épaulière ou une antenne la traverseraient. Ce qui dépasse du membre est donc
 * ramené à moins du cinquième de son épaisseur, sans rien retirer ni changer l'ordre des reliefs. Mesures en unités de modèle, repère de l'os.
 */
public record CockpitFit(float minX, float maxX, float minY, float maxY, float minZ, float maxZ) {
	private static final float SHARE = 0.18F;
	/** Seconde couche de la tête de l'apparence (cheveux), qui doit rester sous le casque. */
	private static final float HAIR = 0.5F;
	private static final Map<SuitSlot, CockpitFit> LIMBS = new EnumMap<>(SuitSlot.class);

	static {
		CockpitFit leg = new CockpitFit(-2.0F, 2.0F, 0.0F, 12.0F, -2.0F, 2.0F);
		LIMBS.put(SuitSlot.HELMET, new CockpitFit(-4.0F - HAIR, 4.0F + HAIR, -8.0F - HAIR, HAIR, -4.0F - HAIR, 4.0F + HAIR));
		LIMBS.put(SuitSlot.TORSO, new CockpitFit(-4.0F, 4.0F, 0.0F, 12.0F, -2.0F, 2.0F));
		LIMBS.put(SuitSlot.RIGHT_ARM, new CockpitFit(-3.0F, 1.0F, -2.0F, 10.0F, -2.0F, 2.0F));
		LIMBS.put(SuitSlot.LEFT_ARM, new CockpitFit(-1.0F, 3.0F, -2.0F, 10.0F, -2.0F, 2.0F));
		LIMBS.put(SuitSlot.RIGHT_LEG, leg);
		LIMBS.put(SuitSlot.LEFT_LEG, leg);
		LIMBS.put(SuitSlot.RIGHT_BOOT, leg);
		LIMBS.put(SuitSlot.LEFT_BOOT, leg);
	}

	/** Membre que couvre cette pièce ; celles qui ne se dessinent pas assis (sac, accessoires) n'en ont pas. */
	public static CockpitFit of(SuitSlot slot) {
		CockpitFit limb = LIMBS.get(slot);
		if (limb == null) {
			throw new IllegalArgumentException("pièce masquée au poste : " + slot);
		}
		return limb;
	}

	/** Coordonnées en blocs, comme celles des modèles. */
	public float x(float x) {
		return fit(x, minX, maxX);
	}

	public float y(float y) {
		return fit(y, minY, maxY);
	}

	public float z(float z) {
		return fit(z, minZ, maxZ);
	}

	private static float fit(float blocks, float min, float max) {
		float low = min / 16.0F;
		float high = max / 16.0F;
		return blocks < low ? low + (blocks - low) * SHARE : blocks > high ? high + (blocks - high) * SHARE : blocks;
	}
}
