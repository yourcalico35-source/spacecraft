package com.spacecraft.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.spacecraft.projectile.ShipBlockHitResult;
import com.spacecraft.projectile.ShipLaunch;
import com.spacecraft.projectile.ShipProjectiles;
import java.util.UUID;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * C26 (projectiles vanilla contre les coques, docs/PROJECTILES_DESIGN.md).
 * <ul>
 *   <li>C26a {@code onHitBlock}, appel {@code BlockState#onProjectileHit} (seul appel, vérifié au bytecode) : sauté pour un impact
 *       sur un bloc de vaisseau ({@link ShipBlockHitResult}) ; le bloc du monde de la case rendue (souvent de l'air, parfois un bloc
 *       qui se trouve là) n'est pas celui que le projectile a touché (TNT, cible, cloche, pot décoré, dripstone…). Les blocs vanilla
 *       embarqués ne réagissent pas aux projectiles (hors du chantier).</li>
 *   <li>C26b {@code shootFromRotation} (TAIL, serveur) : élan hérité du vaisseau du tireur ({@link ShipLaunch}) à la place de
 *       l'apport vanilla de {@code getKnownMovement} ; champs {@code @Unique} « élan déjà hérité », vaisseau occupé au lancer, centre
 *       de la boîte du tireur dans son repère, tireur assis ({@link ShipLaunch.Marked}).</li>
 *   <li>C26c {@code onHitBlock} (HEAD) : œuf et potions lancés ({@link ShipProjectiles#settleSpawner}) partent du point d'impact
 *       mis à jour à la pose de fin de tick du vaisseau touché ; les poussins et le nuage naissent à leur position.</li>
 * </ul>
 * Tampons {@code @Unique} des balayages ({@link ShipProjectiles.Swept}) : tick du premier balayage en vol (règle du départ
 * intérieur) et du dernier (la poussée des coques laisse un projectile balayé récemment).
 */
@Mixin(Projectile.class)
public abstract class ProjectileMixin implements ShipLaunch.Marked, ShipProjectiles.Swept {
	@Unique
	private boolean spacecraft$launchInherited;
	@Unique
	private @Nullable UUID spacecraft$launchShip;
	@Unique
	private @Nullable Vec3 spacecraft$launchPoint;
	@Unique
	private boolean spacecraft$launchSeated;
	@Unique
	private long spacecraft$firstSweep = ShipProjectiles.NEVER;
	@Unique
	private long spacecraft$lastSweep = ShipProjectiles.NEVER;

	@Override
	public boolean spacecraft$launchInherited() {
		return spacecraft$launchInherited;
	}

	@Override
	public void spacecraft$markLaunchInherited() {
		spacecraft$launchInherited = true;
	}

	@Override
	public @Nullable UUID spacecraft$launchShip() {
		return spacecraft$launchShip;
	}

	@Override
	public @Nullable Vec3 spacecraft$launchPoint() {
		return spacecraft$launchPoint;
	}

	@Override
	public boolean spacecraft$launchSeated() {
		return spacecraft$launchSeated;
	}

	@Override
	public void spacecraft$markLaunchShip(UUID ship, Vec3 localPoint, boolean seated) {
		spacecraft$launchShip = ship;
		spacecraft$launchPoint = localPoint;
		spacecraft$launchSeated = seated;
	}

	@Override
	public long spacecraft$firstSweep() {
		return spacecraft$firstSweep;
	}

	@Override
	public void spacecraft$setFirstSweep(long tick) {
		spacecraft$firstSweep = tick;
	}

	@Override
	public long spacecraft$lastSweep() {
		return spacecraft$lastSweep;
	}

	@Override
	public void spacecraft$setLastSweep(long tick) {
		spacecraft$lastSweep = tick;
	}

	@Inject(method = "onHitBlock", at = @At("HEAD"))
	private void spacecraft$settleSpawner(BlockHitResult hitResult, CallbackInfo ci) {
		if (hitResult instanceof ShipBlockHitResult shipHit) {
			ShipProjectiles.settleSpawner((Projectile) (Object) this, shipHit);
		}
	}

	@WrapOperation(method = "onHitBlock", at = @At(value = "INVOKE",
		target = "Lnet/minecraft/world/level/block/state/BlockState;onProjectileHit(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/phys/BlockHitResult;Lnet/minecraft/world/entity/projectile/Projectile;)V"))
	private void spacecraft$skipWorldBlockReaction(BlockState state, Level level, BlockState same, BlockHitResult hitResult, Projectile projectile,
		Operation<Void> original) {
		if (!(hitResult instanceof ShipBlockHitResult)) {
			original.call(state, level, same, hitResult, projectile);
		}
	}

	@Inject(method = "shootFromRotation", at = @At("TAIL"))
	private void spacecraft$inheritShipMotion(Entity source, float xRot, float yRot, float yOffset, float pow, float uncertainty, CallbackInfo ci) {
		ShipLaunch.afterShootFromRotation((Projectile) (Object) this, source);
	}
}
