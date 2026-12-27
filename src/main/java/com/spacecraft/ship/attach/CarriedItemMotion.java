package com.spacecraft.ship.attach;

import com.spacecraft.ship.storage.ShipBlockStorage;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlimeBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Pas local d'un objet au sol embarqué (P8, lot D, P8_DESIGN §7.4), pur (ni {@code Level} ni entité) : recopie de
 * {@code ItemEntity#tick} (l. 110-181) dans le repère du vaisseau, dans l'ordre vanilla :
 * <ol>
 *   <li>gravité locale ({@code Rᵀ·g} × gravité de l'objet, M3 et champs de bord compris), retenue au sol par
 *       l'adhérence statique ({@link AttachSettings#stiction}, ≈ 31° ; ≈ 46° dans le champ d'un vaisseau) comme pour les joueurs ;</li>
 *   <li>{@code Entity#move} : collision {@link ShipLocalCollider} sans montée de marche, drapeaux, arrêt sur un mur,
 *       retombée sur un bloc ({@code updateEntityMovementAfterFallOn} : arrêt vertical, rebond du slime et du lit au
 *       facteur 0,8 des non-vivants), facteur de vitesse du bloc ;</li>
 *   <li>frottement : 0,98, ou friction du bloc porteur ({@code getOnPos(0,999999)}) × 0,98 au sol ; traînée verticale
 *       0,98 ;</li>
 *   <li>rebond {@code v_y ← −0,5·v_y} au sol ({@code ItemEntity.java:150-155}).</li>
 * </ol>
 * L'âge, la fusion des piles et le ramassage restent vanilla (positions monde justes, placement de fin de tick). Le
 * repère du vaisseau est traité comme inertiel : aucune force fictive, comme pour les joueurs (P3 §2.6).
 */
public final class CarriedItemMotion {
	/** {@code ItemEntity#getBlockPosBelowThatAffectsMyMovement} : {@code getOnPos(0,999999)}. */
	private static final float FRICTION_OFFSET = 0.999999F;
	/** {@code Entity#getOnPosLegacy} : bloc dont la retombée s'applique. */
	private static final float LEGACY_OFFSET = 0.2F;
	/** Facteur de rebond d'un non-vivant sur le slime et le lit ({@code SlimeBlock#bounceUp}, {@code BedBlock#bounceUp}). */
	private static final double NON_LIVING_BOUNCE = 0.8;

	private CarriedItemMotion() {
	}

	/**
	 * Dimensions de l'objet et gravité locale du tick (blocs/tick², vecteur).
	 *
	 * @param gravity {@code Rᵀ·(0, −G, 0)} plus les champs de bord ({@link ShipLocalGravity})
	 * @param grip    adhérence statique au sol ({@link ShipLocalGravity.Felt#grip})
	 */
	public record Params(float width, float height, Vec3 gravity, double grip) {
		/** Adhérence habituelle ({@link AttachSettings#stiction}). */
		public Params(float width, float height, Vec3 gravity) {
			this(width, height, gravity, AttachSettings.stiction);
		}

		public AABB box(Vec3 feet) {
			return AttachFrames.box(width, height, feet);
		}
	}

	/**
	 * Au repos : au sol, vitesse horizontale négligeable. Vanilla ne déplace alors l'objet qu'un tick sur quatre
	 * ({@code ItemEntity.java:139}) ; le pas local fait de même (l'appelant choisit le tick).
	 */
	public static boolean isResting(ShipAttachment state) {
		return state.onGround && state.velocity.horizontalDistanceSqr() <= 1.0E-5F;
	}

	/** Un pas (un tick) : met à jour pieds, vitesse et drapeaux de {@code state}. */
	public static void step(ShipBlockStorage storage, ShipAttachment state, Params params) {
		Vec3 v = state.velocity.add(effectiveGravity(state.onGround, params.gravity, params.grip));

		// Entity#move.
		AABB box = params.box(state.feet);
		ShipLocalCollider.Result result = ShipLocalCollider.collide(storage, box, v, 0.0F, state.onGround);
		Vec3 movement = result.movement();
		double movementLength = movement.lengthSqr();
		if (movementLength > 1.0E-7 || v.lengthSqr() - movementLength < 1.0E-7) {
			state.feet = state.feet.add(movement);
		}
		boolean xCollision = !Mth.equal(v.x, movement.x);
		boolean zCollision = !Mth.equal(v.z, movement.z);
		state.horizontalCollision = xCollision || zCollision;
		state.verticalCollision = v.y != movement.y;
		state.onGround = state.verticalCollision && v.y < 0.0;
		state.minorHorizontalCollision = false;
		if (state.horizontalCollision) {
			v = new Vec3(xCollision ? 0.0 : v.x, v.y, zCollision ? 0.0 : v.z);
		}
		if (v.y != movement.y) {
			v = afterFallOn(storage, params, state.feet, v);
		}
		float speedFactor = blockSpeedFactor(storage, params, state.feet);
		v = new Vec3(v.x * speedFactor, v.y, v.z * speedFactor);

		// ItemEntity#tick : frottement, traînée verticale, rebond au sol.
		float friction = 0.98F;
		if (state.onGround) {
			BlockPos below = ShipLocalMotion.onPos(storage, params.box(state.feet), state.feet, FRICTION_OFFSET);
			friction = storage.getBlockState(below).getBlock().getFriction() * 0.98F;
		}
		v = new Vec3(v.x * friction, v.y * 0.98, v.z * friction);
		if (state.onGround && v.y < 0.0) {
			v = new Vec3(v.x, -0.5 * v.y, v.z);
		}
		state.velocity = v;
	}

	/** Gravité du tick, réduite à sa composante normale au sol tant que l'adhérence statique la retient. */
	static Vec3 effectiveGravity(boolean onGround, Vec3 g, double grip) {
		if (onGround && g.y < 0.0) {
			double tangent = Math.sqrt(g.x * g.x + g.z * g.z);
			if (tangent <= grip * -g.y) {
				return new Vec3(0.0, g.y, 0.0);
			}
		}
		return g;
	}

	/** {@code Block#updateEntityMovementAfterFallOn} pour un objet : arrêt vertical, rebond du slime et du lit. */
	private static Vec3 afterFallOn(ShipBlockStorage storage, Params params, Vec3 feet, Vec3 v) {
		Block block = storage.getBlockState(ShipLocalMotion.onPos(storage, params.box(feet), feet, LEGACY_OFFSET)).getBlock();
		if (block instanceof SlimeBlock) {
			return v.y < 0.0 ? new Vec3(v.x, -v.y * NON_LIVING_BOUNCE, v.z) : v;
		}
		if (block instanceof BedBlock) {
			return v.y < 0.0 ? new Vec3(v.x, -v.y * 0.66F * NON_LIVING_BOUNCE, v.z) : v;
		}
		return new Vec3(v.x, 0.0, v.z);
	}

	/** {@code Entity#getBlockSpeedFactor} sur les blocs du vaisseau (pas de fluide à bord). */
	private static float blockSpeedFactor(ShipBlockStorage storage, Params params, Vec3 feet) {
		BlockState here = storage.getBlockState(BlockPos.containing(feet));
		float factor = here.getBlock().getSpeedFactor();
		if (factor != 1.0F || here.is(Blocks.WATER) || here.is(Blocks.BUBBLE_COLUMN)) {
			return factor;
		}
		return storage.getBlockState(ShipLocalMotion.onPos(storage, params.box(feet), feet, FRICTION_OFFSET)).getBlock().getSpeedFactor();
	}
}
