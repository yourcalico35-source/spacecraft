package com.spacecraft.ship.attach;

import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.gravity.FieldFallMotion;
import com.spacecraft.survival.SuitSettings;
import com.spacecraft.survival.jetpack.JetpackMotion;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.SlimeBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Mouvement d'un joueur attaché, entièrement dans le repère local du vaisseau (pur : ni {@code Level} ni entité). C'est
 * {@code LivingEntity#travelInAir} recopié (constantes et ordre vanilla), plus ce que {@code Player#travel},
 * {@code LivingEntity#aiStep} et {@code LocalPlayer#aiStep} font autour : saut, vol créatif, recul au bord accroupi,
 * escalade, collision ({@link ShipLocalCollider}), drapeaux, retombée sur un bloc, facteur de vitesse du bloc, gravité
 * locale avec adhérence statique, traînée. Friction, saut et vitesse sont lus sur les blocs du vaisseau.
 *
 * <p>Blocs du monde ({@code world}, facultatif : {@link ShipWorldShapes}) : ils entrent dans les collisions et le recul au
 * bord comme ceux du vaisseau. Sans eux, un joueur attaché qui saute, court ou tombe près du vaisseau traversait les blocs
 * du monde voisins de la grille (P3_DESIGN §19).
 *
 * <p>Le repère du vaisseau est traité comme inertiel : aucune force fictive (le vaisseau « porte » le joueur). La
 * gravité est un vecteur local quelconque ({@code Rᵀ·g}) : sur un pont incliné, sa composante tangente fait glisser,
 * sauf si l'adhérence la retient. En l'air dans le champ d'un vaisseau, on tombe dans sa direction, même de biais.
 *
 * <p>Jetpack (P5) : quand il porte le joueur ({@link Params#jet()} non nul, en l'air, montée demandée ou base du corps
 * fournie par l'orientation libre), le pas suit {@link JetpackMotion} dans ce même repère (amortisseurs relatifs au
 * vaisseau), avec le même collisionneur, les mêmes drapeaux et la même chute locale, sans escalade, friction ni traînée.
 *
 * <p>Dérive (joueur en apesanteur sans jetpack, {@link Params#drift()}) : comme dans Space Engineers, aucune entrée de
 * déplacement, aucun saut, aucune gravité ni traînée : la vitesse locale se conserve ; seul le collisionneur l'arrête ou la
 * dévie (même {@code move} que la marche).
 */
public final class ShipLocalMotion {
	private static final float INPUT_SPRINT_JUMP_BOOST = 0.2F;
	/** Gravité (blocs/tick²) comptée comme nulle : elle n'a plus de direction. */
	private static final double NO_GRAVITY = 1.0E-12;

	private ShipLocalMotion() {
	}

	/**
	 * Paramètres du pas, lus sur l'entité par l'appelant.
	 *
	 * @param gravity          gravité locale (blocs/tick², vecteur), {@code Rᵀ·(0, −G, 0)}
	 * @param speed            vitesse de marche ({@code getSpeed()}, sprint compris)
	 * @param flyingSpeed      vitesse en l'air ({@code Player#getFlyingSpeed})
	 * @param creativeFlySpeed vitesse de vol des capacités (montée et descente en vol créatif)
	 * @param jumpStrength     attribut {@code JUMP_STRENGTH}
	 * @param jumpBoost        bonus de saut des effets ({@code getJumpBoostPower})
	 * @param shiftKeyDown     touche s'accroupir : recul au bord, pas de glissade sur une échelle
	 * @param flying           vol créatif
	 * @param levitation       amplificateur de lévitation, ou −1
	 * @param jet              commande du jetpack (repère local) s'il est engagé, sinon null
	 * @param drift            dérive en apesanteur sans jetpack (joueur seulement) : ni entrée, ni saut, ni gravité, ni
	 *                         traînée ; seules les collisions arrêtent ou dévient
	 * @param field            part du champ d'un vaisseau dans cette gravité ({@link ShipLocalGravity.Felt#field}), 0 sans champ : elle fixe
	 *                         l'adhérence statique ({@link AttachSettings#grip}), et la traînée en l'air suit alors la gravité
	 */
	public record Params(float width, float height, float maxUpStep, Vec3 gravity, float speed, float flyingSpeed, float creativeFlySpeed,
		float jumpStrength, float jumpBoost, boolean sprinting, boolean shiftKeyDown, boolean flying, float movementEfficiency,
		int levitation, boolean slowFalling, JetpackMotion.@Nullable Command jet, boolean drift, double field) {

		/** Hors du champ d'un vaisseau. */
		public Params(float width, float height, float maxUpStep, Vec3 gravity, float speed, float flyingSpeed, float creativeFlySpeed,
			float jumpStrength, float jumpBoost, boolean sprinting, boolean shiftKeyDown, boolean flying, float movementEfficiency,
			int levitation, boolean slowFalling, JetpackMotion.@Nullable Command jet, boolean drift) {
			this(width, height, maxUpStep, gravity, speed, flyingSpeed, creativeFlySpeed, jumpStrength, jumpBoost, sprinting, shiftKeyDown,
				flying, movementEfficiency, levitation, slowFalling, jet, drift, 0.0);
		}

		/** Sans dérive : créatures embarquées, et joueur hors dérive. */
		public Params(float width, float height, float maxUpStep, Vec3 gravity, float speed, float flyingSpeed, float creativeFlySpeed,
			float jumpStrength, float jumpBoost, boolean sprinting, boolean shiftKeyDown, boolean flying, float movementEfficiency,
			int levitation, boolean slowFalling, JetpackMotion.@Nullable Command jet) {
			this(width, height, maxUpStep, gravity, speed, flyingSpeed, creativeFlySpeed, jumpStrength, jumpBoost, sprinting, shiftKeyDown,
				flying, movementEfficiency, levitation, slowFalling, jet, false);
		}

		/** Les mêmes, dans le champ d'un vaisseau ({@link ShipLocalGravity.Felt#field}). */
		public Params withField(double field) {
			return field == this.field ? this : new Params(width, height, maxUpStep, gravity, speed, flyingSpeed, creativeFlySpeed, jumpStrength,
				jumpBoost, sprinting, shiftKeyDown, flying, movementEfficiency, levitation, slowFalling, jet, drift, field);
		}

		/** Boîte de collision pieds en {@code feet}, comme {@code EntityDimensions#makeBoundingBox}. */
		public AABB box(Vec3 feet) {
			return AttachFrames.box(width, height, feet);
		}
	}

	/**
	 * Entrées du tick : {@code xxa}/{@code zza} déjà mis à l'échelle par vanilla (0,98, accroupi, objet utilisé),
	 * saut tenu (escalade), et montée (+1) ou descente (−1) en vol créatif.
	 */
	public record Input(float xxa, float zza, boolean jumping, int flyVertical) {
		public static final Input NONE = new Input(0.0F, 0.0F, false, 0);
	}

	/** Un pas local (un tick) contre les seuls blocs du vaisseau (créatures et objets embarqués, tests). */
	public static void step(ShipBlockStorage storage, ShipAttachment state, Params params, Input input) {
		step(storage, null, state, params, input);
	}

	/**
	 * Un pas local (un tick) : met à jour pieds, vitesse, drapeaux et chute de {@code state}. {@code world} : blocs
	 * du monde autour du corps, à la pose du vaisseau (joueur attaché, {@link ShipWorldShapes}), ou null.
	 */
	public static void step(ShipBlockStorage storage, ShipLocalCollider.@Nullable ExtraShapes world, ShipAttachment state, Params params,
		Input input) {
		state.jumped = false;
		Vec3 v = state.velocity;
		// LivingEntity#aiStep : petites vitesses annulées (joueur : seuil horizontal 9e-6, vertical 0,003).
		double vx = v.horizontalDistanceSqr() < 9.0E-6 ? 0.0 : v.x;
		double vz = v.horizontalDistanceSqr() < 9.0E-6 ? 0.0 : v.z;
		double vy = Math.abs(v.y) < 0.003 ? 0.0 : v.y;
		v = new Vec3(vx, vy, vz);

		// Dérive en apesanteur sans jetpack (vide spatial) : la vitesse se conserve, seules les collisions l'arrêtent.
		if (params.drift) {
			state.jumpRequested = false;
			state.jetThrottle = 0.0F;
			state.velocity = move(storage, world, state, params, input, v);
			return;
		}

		// LocalPlayer#aiStep : montée et descente en vol créatif.
		if (params.flying && input.flyVertical != 0) {
			v = v.add(0.0, input.flyVertical * params.creativeFlySpeed * 3.0F, 0.0);
		}
		// Saut (LivingEntity#jumpFromGround, déclenché par vanilla), lacet local pour l'élan de sprint.
		if (state.jumpRequested) {
			state.jumpRequested = false;
			float power = params.jumpStrength * blockJumpFactor(storage, state.feet, params) + params.jumpBoost;
			if (power > 1.0E-5F) {
				v = new Vec3(v.x, Math.max(power, v.y), v.z);
				if (params.sprinting) {
					float angle = state.yaw * Mth.DEG_TO_RAD;
					v = v.add(-Mth.sin(angle) * INPUT_SPRINT_JUMP_BOOST, 0.0, Mth.cos(angle) * INPUT_SPRINT_JUMP_BOOST);
				}
				state.jumped = true;
			}
		}
		// Jetpack : il porte le joueur en l'air, ou au sol quand la montée est demandée (décollage) ; en orientation libre
		// (base du corps), même au contact : en apesanteur, « au sol » n'a plus de sens (P6, point 7).
		JetpackMotion.Command jet = params.jet;
		if (jet != null && (!state.onGround || jet.vertical() > 0 || jet.basis() != null)) {
			JetpackMotion.Result result = JetpackMotion.step(v, params.gravity, jet, state.yaw, SuitSettings.jetpack());
			state.velocity = move(storage, world, state, params, input, result.velocity());
			state.jetThrottle = result.throttle();
			return;
		}
		state.jetThrottle = 0.0F;

		// Player#travel : en vol créatif, la vitesse verticale finale vaut celle d'avant × 0,6.
		double flyingY = v.y;

		// LivingEntity#travelInAir.
		BlockState below = state.onGround ? storage.getBlockState(blockBelowAffectingMovement(storage, state.feet, params)) : null;
		float blockFriction = below != null ? below.getBlock().getFriction() : 1.0F;
		float friction = blockFriction * 0.91F;
		float speed = state.onGround ? params.speed * (0.21600002F / (blockFriction * blockFriction * blockFriction)) : params.flyingSpeed;
		v = v.add(inputVector(input.xxa, input.zza, speed, state.yaw));
		if (!params.flying && onClimbable(storage, state.feet)) {
			v = handleOnClimbable(v, params.shiftKeyDown);
			state.localFall = 0.0;
		}
		v = move(storage, world, state, params, input, v);
		if ((state.horizontalCollision || input.jumping) && !params.flying && onClimbable(storage, state.feet)) {
			v = new Vec3(v.x, 0.2, v.z);
		}
		if (below == null && !state.onGround && fallsAskew(params) && !onClimbable(storage, state.feet)) {
			state.velocity = FieldFallMotion.fall(v, effectiveGravity(state, params, v), Vec3.ZERO);
			return;
		}

		// Gravité (ou lévitation), puis traînée : x/z × friction, y × 0,98.
		if (params.levitation >= 0) {
			v = v.add(0.0, (0.05 * (params.levitation + 1) - v.y) * 0.2, 0.0);
		} else {
			v = v.add(effectiveGravity(state, params, v));
		}
		v = new Vec3(v.x * friction, v.y * 0.98F, v.z * friction);
		if (params.flying) {
			v = new Vec3(v.x, flyingY * 0.6, v.z);
		}
		state.velocity = v;
	}

	/**
	 * {@code Entity#move} en local : recul au bord, collision, pieds, drapeaux, chute, arrêt sur un mur, retombée sur un
	 * bloc et facteur de vitesse. Renvoie la nouvelle vitesse.
	 */
	private static Vec3 move(ShipBlockStorage storage, ShipLocalCollider.@Nullable ExtraShapes world, ShipAttachment state, Params params,
		Input input, Vec3 v) {
		Vec3 delta = backOffFromEdge(storage, world, state, params, v);
		AABB box = params.box(state.feet);
		ShipLocalCollider.Result result = ShipLocalCollider.collide(storage, world, box, delta, params.maxUpStep, state.onGround);
		Vec3 movement = result.movement();
		double movementLength = movement.lengthSqr();
		if (movementLength > 1.0E-7 || delta.lengthSqr() - movementLength < 1.0E-7) {
			state.feet = state.feet.add(movement);
		}
		boolean xCollision = !Mth.equal(delta.x, movement.x);
		boolean zCollision = !Mth.equal(delta.z, movement.z);
		state.horizontalCollision = xCollision || zCollision;
		state.verticalCollision = delta.y != movement.y;
		state.onGround = state.verticalCollision && delta.y < 0.0;
		state.minorHorizontalCollision = state.horizontalCollision && isHorizontalCollisionMinor(input, state.yaw, movement);
		// Chute locale (recul au bord en l'air) ; les dégâts de chute sont calculés par le serveur.
		if (state.onGround) {
			state.localFall = 0.0;
		} else if (movement.y < 0.0) {
			state.localFall -= movement.y;
		}
		Vec3 slide = result.slide();
		if (slide != null) {
			// Mur du monde de biais : seule la vitesse vers le mur est perdue.
			double into = Math.min(0.0, v.x * slide.x + v.z * slide.z);
			v = new Vec3(v.x - slide.x * into, v.y, v.z - slide.z * into);
		} else if (state.horizontalCollision) {
			v = new Vec3(xCollision ? 0.0 : v.x, v.y, zCollision ? 0.0 : v.z);
		}
		if (delta.y != movement.y) {
			v = afterFallOn(storage, state, params, v);
		}
		float factor = blockSpeedFactor(storage, state.feet, params);
		factor = Mth.lerp(params.movementEfficiency, factor, 1.0F);
		return new Vec3(v.x * factor, v.y, v.z * factor);
	}

	/**
	 * Le champ d'un vaisseau tire-t-il de biais ? En l'air, la traînée freine alors le long et en travers de la gravité, comme hors du bord
	 * ({@link FieldFallMotion#fall}) : celle de vanilla, plus forte en x et z, coucherait la chute vers la verticale du pont. Droite, les
	 * deux sont la même, et le calcul de vanilla reste.
	 */
	private static boolean fallsAskew(Params params) {
		return params.field > 0.0 && (params.gravity.x != 0.0 || params.gravity.z != 0.0) && params.gravity.length() >= NO_GRAVITY
			&& !params.flying && params.levitation < 0;
	}

	/** Gravité du tick, retenue par l'adhérence statique au sol, réduite par la chute lente. */
	private static Vec3 effectiveGravity(ShipAttachment state, Params params, Vec3 v) {
		Vec3 g = params.gravity;
		double magnitude = g.length();
		if (magnitude < NO_GRAVITY) {
			return Vec3.ZERO;
		}
		if (params.slowFalling && v.dot(g) >= 0.0 && magnitude > 0.01) {
			// LivingEntity#getEffectiveGravity : en chute (vitesse dans le sens de la gravité), au plus 0,01.
			g = g.scale(0.01 / magnitude);
		}
		if (state.onGround && g.y < 0.0) {
			double tangent = Math.sqrt(g.x * g.x + g.z * g.z);
			if (tangent <= AttachSettings.grip(params.field) * -g.y) {
				return new Vec3(0.0, g.y, 0.0);
			}
		}
		return g;
	}

	/**
	 * {@code Player#maybeBackOffFromEdge} : accroupi, on ne quitte pas le bord d'un bloc du vaisseau (ni d'un bloc du monde
	 * quand {@code world} est donné).
	 */
	private static Vec3 backOffFromEdge(ShipBlockStorage storage, ShipLocalCollider.@Nullable ExtraShapes world, ShipAttachment state,
		Params params, Vec3 delta) {
		float maxDownStep = params.maxUpStep;
		if (params.flying || delta.y > 0.0 || !params.shiftKeyDown || !isAboveGround(storage, world, state, params, maxDownStep)) {
			return delta;
		}
		AABB box = params.box(state.feet);
		double deltaX = delta.x;
		double deltaZ = delta.z;
		double stepX = Math.signum(deltaX) * 0.05;
		double stepZ = Math.signum(deltaZ) * 0.05;
		while (deltaX != 0.0 && canFallAtLeast(storage, world, box, deltaX, 0.0, maxDownStep)) {
			if (Math.abs(deltaX) <= 0.05) {
				deltaX = 0.0;
				break;
			}
			deltaX -= stepX;
		}
		while (deltaZ != 0.0 && canFallAtLeast(storage, world, box, 0.0, deltaZ, maxDownStep)) {
			if (Math.abs(deltaZ) <= 0.05) {
				deltaZ = 0.0;
				break;
			}
			deltaZ -= stepZ;
		}
		while (deltaX != 0.0 && deltaZ != 0.0 && canFallAtLeast(storage, world, box, deltaX, deltaZ, maxDownStep)) {
			if (Math.abs(deltaX) <= 0.05) {
				deltaX = 0.0;
			} else {
				deltaX -= stepX;
			}
			if (Math.abs(deltaZ) <= 0.05) {
				deltaZ = 0.0;
			} else {
				deltaZ -= stepZ;
			}
		}
		return new Vec3(deltaX, delta.y, deltaZ);
	}

	private static boolean isAboveGround(ShipBlockStorage storage, ShipLocalCollider.@Nullable ExtraShapes world, ShipAttachment state,
		Params params, float maxDownStep) {
		return state.onGround || state.localFall < maxDownStep
			&& !canFallAtLeast(storage, world, params.box(state.feet), 0.0, 0.0, maxDownStep - state.localFall);
	}

	private static boolean canFallAtLeast(ShipBlockStorage storage, ShipLocalCollider.@Nullable ExtraShapes world, AABB box, double deltaX,
		double deltaZ, double minHeight) {
		return ShipLocalCollider.isFree(storage, world, new AABB(box.minX + 1.0E-7 + deltaX, box.minY - minHeight - 1.0E-7, box.minZ + 1.0E-7 + deltaZ,
			box.maxX - 1.0E-7 + deltaX, box.minY, box.maxZ - 1.0E-7 + deltaZ));
	}

	/** {@code LocalPlayer#isHorizontalCollisionMinor}, avec le lacet local. */
	private static boolean isHorizontalCollisionMinor(Input input, float yaw, Vec3 movement) {
		float radians = yaw * Mth.DEG_TO_RAD;
		double sin = Mth.sin(radians);
		double cos = Mth.cos(radians);
		double globalXA = input.xxa * cos - input.zza * sin;
		double globalZA = input.zza * cos + input.xxa * sin;
		double inputLengthSq = globalXA * globalXA + globalZA * globalZA;
		double movementLengthSq = movement.x * movement.x + movement.z * movement.z;
		if (inputLengthSq < 1.0E-5F || movementLengthSq < 1.0E-5F) {
			return false;
		}
		double dot = globalXA * movement.x + globalZA * movement.z;
		return Math.acos(dot / Math.sqrt(inputLengthSq * movementLengthSq)) < 0.13962634F;
	}

	/** {@code Entity#getInputVector} avec le lacet local. */
	public static Vec3 inputVector(float xxa, float zza, float speed, float yaw) {
		double lengthSq = xxa * xxa + zza * zza;
		if (lengthSq < 1.0E-7) {
			return Vec3.ZERO;
		}
		Vec3 movement = new Vec3(xxa, 0.0, zza);
		movement = (lengthSq > 1.0 ? movement.normalize() : movement).scale(speed);
		float sin = Mth.sin(yaw * Mth.DEG_TO_RAD);
		float cos = Mth.cos(yaw * Mth.DEG_TO_RAD);
		return new Vec3(movement.x * cos - movement.z * sin, movement.y, movement.z * cos + movement.x * sin);
	}

	/** {@code LivingEntity#handleOnClimbable} (sans l'exception de l'échafaudage). */
	private static Vec3 handleOnClimbable(Vec3 delta, boolean suppressSliding) {
		double xd = Mth.clamp(delta.x, -0.15F, 0.15F);
		double zd = Mth.clamp(delta.z, -0.15F, 0.15F);
		double yd = Math.max(delta.y, -0.15F);
		if (yd < 0.0 && suppressSliding) {
			yd = 0.0;
		}
		return new Vec3(xd, yd, zd);
	}

	/** Bloc escaladable (échelle, lianes) à la position des pieds, comme {@code LivingEntity#onClimbable}. */
	public static boolean onClimbable(ShipBlockStorage storage, Vec3 feet) {
		BlockState state = storage.getBlockState(BlockPos.containing(feet));
		return state.is(BlockTags.CLIMBABLE);
	}

	/**
	 * {@code Block#updateEntityMovementAfterFallOn} des blocs courants : arrêt vertical, rebond du slime et du lit (sauf
	 * accroupi, {@code isSuppressingBounce}).
	 */
	private static Vec3 afterFallOn(ShipBlockStorage storage, ShipAttachment state, Params params, Vec3 v) {
		Block block = storage.getBlockState(onPos(storage, state.feet, params, 0.2F)).getBlock();
		boolean bouncy = block instanceof SlimeBlock || block instanceof BedBlock;
		if (!bouncy || params.shiftKeyDown) {
			return new Vec3(v.x, 0.0, v.z);
		}
		if (v.y < 0.0) {
			return new Vec3(v.x, -v.y * (block instanceof BedBlock ? 0.66F : 1.0F), v.z);
		}
		return v;
	}

	/** {@code Entity#getBlockJumpFactor} sur les blocs du vaisseau. */
	private static float blockJumpFactor(ShipBlockStorage storage, Vec3 feet, Params params) {
		float here = storage.getBlockState(BlockPos.containing(feet)).getBlock().getJumpFactor();
		return here == 1.0F ? storage.getBlockState(blockBelowAffectingMovement(storage, feet, params)).getBlock().getJumpFactor() : here;
	}

	/** {@code Entity#getBlockSpeedFactor} sur les blocs du vaisseau (pas de fluide à bord). */
	private static float blockSpeedFactor(ShipBlockStorage storage, Vec3 feet, Params params) {
		float here = storage.getBlockState(BlockPos.containing(feet)).getBlock().getSpeedFactor();
		return here == 1.0F ? storage.getBlockState(blockBelowAffectingMovement(storage, feet, params)).getBlock().getSpeedFactor() : here;
	}

	/** {@code Entity#getBlockPosBelowThatAffectsMyMovement} : 0,500001 sous les pieds, sur le bloc porteur. */
	public static BlockPos blockBelowAffectingMovement(ShipBlockStorage storage, Vec3 feet, Params params) {
		return onPos(storage, feet, params, 0.500001F);
	}

	/** {@code Entity#getOnPos(offset)} : colonne du bloc porteur s'il y en a un, sinon celle des pieds. */
	public static BlockPos onPos(ShipBlockStorage storage, Vec3 feet, Params params, float offset) {
		return onPos(storage, params.box(feet), feet, offset);
	}

	/** {@code Entity#getOnPos(offset)} pour une boîte quelconque (pieds en {@code feet}) : objets embarqués (P8). */
	public static BlockPos onPos(ShipBlockStorage storage, AABB box, Vec3 feet, float offset) {
		BlockPos support = ShipLocalCollider.supportingBlock(storage, box, feet);
		if (support == null) {
			return BlockPos.containing(feet.x, feet.y - offset, feet.z);
		}
		BlockState below = storage.getBlockState(support);
		boolean tall = offset <= 0.5 && below.is(BlockTags.FENCES) || below.is(BlockTags.WALLS) || below.getBlock() instanceof FenceGateBlock;
		return tall ? support : support.atY(Mth.floor(feet.y - offset));
	}

	/** Bloc porteur (sons de pas, particules), ou null en l'air. */
	public static @Nullable BlockPos supportingBlock(ShipBlockStorage storage, Vec3 feet, Params params) {
		return ShipLocalCollider.supportingBlock(storage, params.box(feet), feet);
	}
}
