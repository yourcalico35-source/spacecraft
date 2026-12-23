package com.spacecraft.space;

import com.spacecraft.SpaceCraft;
import com.spacecraft.survival.SuitSettings;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerEntityEvents;
import net.minecraft.core.Holder;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;

/**
 * Chutes des êtres vivants dans l'espace. La gravité elle-même passe par le mixin M3 ({@link EntityGravity}, facteur
 * {@link SuitSettings#spaceGravityFactor}, 0 par défaut) : ici, seulement les attributs de chute, pour garder des chutes
 * équivalentes en énergie (vitesse d'impact ∝ √(g·h)) avec le facteur f :
 * <ul>
 *   <li>{@code fall_damage_multiplier} × f : en apesanteur, aucune chute ne blesse (une lente dérive vers le bas cumule
 *       une distance de chute qui blesserait sinon au contact d'un astéroïde) ;</li>
 *   <li>{@code safe_fall_distance} × 1/f si f > 0 (3 blocs deviennent 18 pour f = 1/6).</li>
 * </ul>
 * L'attribut {@code gravity} n'est plus touché (il reste à 0,08 pour un joueur).
 *
 * <p>« Dans l'espace » : dans l'une des tranches ({@link SpaceRules#isSpaceLike}).
 *
 * <p>Modificateurs <em>transitoires</em> (jamais sauvegardés), posés ou retirés chaque fois qu'une entité entre dans un
 * niveau serveur ({@code ENTITY_LOAD} couvre la connexion, la réapparition, le chargement et le changement de dimension).
 *
 * <p>Gravité artificielle (générateurs du monde, P6b) : le facteur f est celui que la gravité applique vraiment à
 * l'entité ({@link EntityGravity#factor(Entity)}, naturel plus composante verticale des champs). Pour les joueurs, il est
 * réévalué à chaque tick de la combinaison ({@link #tick}) : dans une station spatiale à 1 g, une chute blesse comme sur
 * Terre ; en apesanteur, jamais. Les autres êtres vivants gardent le facteur naturel de l'espace (posé au chargement).
 * Le facteur est arrondi au vingtième, et l'attribut n'est réécrit que s'il change (pas de synchronisation à chaque tick).
 */
public final class SpaceGravity {
	public static final Identifier MODIFIER_ID = SpaceCraft.id("space_gravity");

	private SpaceGravity() {
	}

	static void initialize() {
		ServerEntityEvents.ENTITY_LOAD.register(SpaceGravity::onEntityLoad);
	}

	private static void onEntityLoad(Entity entity, ServerLevel level) {
		if (entity instanceof LivingEntity living) {
			update(living, SpaceRules.isSpaceLike(level));
		}
	}

	/** Pose (dans l'espace) ou retire (ailleurs) les modificateurs de chute, selon le facteur de gravité naturel de l'espace. */
	public static void update(LivingEntity entity, boolean inSpace) {
		update(entity, inSpace, SuitSettings.spaceGravityFactor);
	}

	/** Pose (dans l'espace) ou retire (ailleurs) les modificateurs de chute pour le facteur de gravité {@code factor}. */
	public static void update(LivingEntity entity, boolean inSpace, double factor) {
		apply(entity, Attributes.FALL_DAMAGE_MULTIPLIER, multiplier(factor), inSpace);
		apply(entity, Attributes.SAFE_FALL_DISTANCE, factor > 0.0 ? multiplier(1.0 / factor) : null, inSpace);
	}

	/**
	 * Tick d'un joueur (combinaison) : dans l'espace, modificateurs de chute recalés sur la gravité effective à sa
	 * position (champs artificiels compris), arrondie au vingtième.
	 */
	public static void tick(ServerLevel level, LivingEntity entity) {
		if (!SpaceRules.isSpaceLike(level)) {
			return;
		}
		double factor = Math.round(EntityGravity.factor(entity) * 20.0) / 20.0;
		AttributeInstance damage = entity.getAttribute(Attributes.FALL_DAMAGE_MULTIPLIER);
		AttributeModifier current = damage == null ? null : damage.getModifier(MODIFIER_ID);
		if (current == null || Math.abs(current.amount() - (factor - 1.0)) > 1.0e-9) {
			update(entity, true, factor);
		}
	}

	/** Facteur appliqué aux chutes de l'entité (1 sans modificateur) : tests, débogage. */
	public static double fallFactor(LivingEntity entity) {
		AttributeInstance damage = entity.getAttribute(Attributes.FALL_DAMAGE_MULTIPLIER);
		AttributeModifier current = damage == null ? null : damage.getModifier(MODIFIER_ID);
		return current == null ? 1.0 : current.amount() + 1.0;
	}

	private static void apply(LivingEntity entity, Holder<Attribute> attribute, AttributeModifier modifier, boolean inSpace) {
		AttributeInstance instance = entity.getAttribute(attribute);
		if (instance == null) {
			return;
		}
		if (inSpace && modifier != null) {
			AttributeModifier current = instance.getModifier(MODIFIER_ID);
			if (current == null || current.amount() != modifier.amount()) {
				instance.addOrUpdateTransientModifier(modifier);
			}
		} else {
			instance.removeModifier(MODIFIER_ID);
		}
	}

	/** Modificateur qui multiplie la valeur finale par {@code factor}. */
	private static AttributeModifier multiplier(double factor) {
		return new AttributeModifier(MODIFIER_ID, factor - 1.0, AttributeModifier.Operation.ADD_MULTIPLIED_TOTAL);
	}
}
