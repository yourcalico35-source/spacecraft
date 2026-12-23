package com.spacecraft.ship.joint;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.ship.dock.LocalTransform;

/**
 * Données d'articulation d'un lien {@code JOINT} ({@code DockLink}, P9_DESIGN §5.3) : géométrie dans le repère local de la
 * base ({@link JointAxis}) et côté du lien ({@code base} : porté par la base, sinon par la tête). La transformation du lien
 * ({@code DockLink#transform}) est la transformation zéro (θ = 0) de ce côté : {@code Z} côté tête, {@code Z⁻¹} côté base ;
 * la valeur θ elle-même est dans la block entity de la base (source unique, D4).
 */
public record JointEnd(JointAxis axis, boolean base) {
	public static final Codec<JointEnd> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		JointAxis.CODEC.fieldOf("axis").forGetter(JointEnd::axis),
		Codec.BOOL.fieldOf("base").forGetter(JointEnd::base)
	).apply(instance, JointEnd::new));

	/** Le même lien vu de l'autre côté. */
	public JointEnd flipped() {
		return new JointEnd(axis, !base);
	}

	/** Base réindexée ({@code mapping} : ancien repère local de la base → nouveau) : géométrie transportée. */
	public JointEnd baseMapped(LocalTransform mapping) {
		return new JointEnd(axis.mapped(mapping), base);
	}

	/**
	 * Transformation vivante du lien à la valeur {@code value}, d'après sa transformation zéro {@code zero} (celle du lien) :
	 * côté tête {@code J(θ) ∘ Z} (tête → base), côté base {@code Z⁻¹ ∘ J(θ)⁻¹} (base → tête).
	 */
	public LocalTransform live(LocalTransform zero, double value) {
		return base ? zero.compose(axis.motion(-value)) : axis.motion(value).compose(zero);
	}

	/** Transformation zéro tête → base, d'après la transformation du lien de ce côté. */
	public LocalTransform headToBaseZero(LocalTransform linkTransform) {
		return base ? linkTransform.inverse() : linkTransform;
	}
}
