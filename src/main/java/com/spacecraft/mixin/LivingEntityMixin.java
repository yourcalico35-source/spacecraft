package com.spacecraft.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.spacecraft.content.item.ConstructionShortcuts;
import com.spacecraft.ship.attach.AttachmentHooks;
import com.spacecraft.ship.attach.CarriedEntities;
import com.spacecraft.ship.attach.HullGuard;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.space.EntityGravity;
import com.spacecraft.survival.SuitMotion;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * C4 — entités embarquées (P8, lot D), créatures, communs au client et au serveur.
 * <ul>
 *   <li>C4a {@code travel(Vec3)} (HEAD, annulable) : côté serveur, une créature embarquée (non joueur) fait son pas
 *       dans le repère du vaisseau ({@link CarriedEntities#travelMob}), puis le déplacement vanilla est annulé (fluides,
 *       vol plané et air lus dans le monde, à des positions monde). Les classes qui redéfinissent {@code travel} sans
 *       {@code super} ne passent pas ici : elles ne sont pas embarquables ({@code CarriedRules}), sauf le porte-armure qui
 *       appelle {@code super} quand il a une physique. Une créature qui n'est à bord d'aucun vaisseau reçoit, avant son
 *       déplacement vanilla, la gravité de côté ou vers le haut du champ d'un vaisseau ({@link EntityGravity#pullAside}) : vanilla ne
 *       lui applique que la part vers le bas. Les joueurs gardent C2a ({@code PlayerMixin}).</li>
 *   <li>C4b {@code aiStep}, appel {@code jumpFromGround} ({@code @WrapOperation}, déplacé depuis K2a, client) : le saut
 *       d'une entité attachée est appliqué par la physique locale, dans le repère du vaisseau (vanilla écrirait une
 *       vitesse monde, avec le facteur de saut du bloc du monde). Sert au joueur local (client, inchangé) et aux créatures
 *       embarquées (serveur). Un joueur attaché côté serveur garde le saut vanilla, comme avant (sa position vient du
 *       client). Même injection : le joueur local qui dérive en apesanteur sans jetpack ne saute pas
 *       ({@code AttachmentHooks#jumpBlocked}, posé par le client).</li>
 *   <li>C4c {@code knockback} (HEAD, annulable) : côté serveur, un joueur porté par son jetpack ou en dérive en apesanteur
 *       reçoit le recul comme une poussée ajoutée à sa vitesse ({@link SuitMotion#knockback}), sans la division par deux de
 *       sa vitesse horizontale ; ses amortisseurs la freinent ensuite, comme dans Space Engineers. Depuis 26.2, la cible est la
 *       surcharge à six arguments (source, dégâts, effet) : c'est l'implémentation, celle à cinq lui délègue.</li>
 *   <li>C4d {@code drop(ItemStack, boolean, boolean)} (HEAD, annulable, serveur) : un raccourci de construction ne devient
 *       jamais une entité d'objet ({@link ConstructionShortcuts}) : ni Q, ni lâcher hors de l'écran, ni lâcher créatif, ni mort
 *       ({@code Inventory#dropAll} passe ici). Seul passage commun de tous ces lâchers ; garde : comparaison d'objet.</li>
 *   <li>C4e {@code dismountVehicle}, appel {@code dismountTo(DDD)} (unique, serveur, vérifié au bytecode) : un joueur ne descend
 *       jamais de sa monture dans la coque d'un vaisseau ({@link HullGuard#dismountTarget}, dixième passage, I-2) ; la place de
 *       vanilla ne voit pas les vaisseaux. Garde : la classe ({@code ServerPlayer}), puis un vaisseau chargé.</li>
 * </ul>
 * Aucun événement Fabric ne couvre le mouvement d'une entité ni le recul. Garde : attache non nulle (une lecture de champ),
 * puis la classe et le côté ; C4c : la classe ({@code ServerPlayer}), puis le régime du jetpack.
 */
@Mixin(LivingEntity.class)
abstract class LivingEntityMixin {
	@Inject(method = "travel(Lnet/minecraft/world/phys/Vec3;)V", at = @At("HEAD"), cancellable = true)
	private void spacecraft$travelAboard(Vec3 input, CallbackInfo ci) {
		LivingEntity self = (LivingEntity) (Object) this;
		if (self instanceof Player || self.level().isClientSide()) {
			return;
		}
		if (ShipAttachable.isAttached(self)) {
			CarriedEntities.travelMob(self, input);
			ci.cancel();
		} else {
			EntityGravity.pullAside(self);
		}
	}

	@Inject(method = "drop(Lnet/minecraft/world/item/ItemStack;ZZ)Lnet/minecraft/world/entity/item/ItemEntity;", at = @At("HEAD"),
		cancellable = true)
	private void spacecraft$shortcutNeverDrops(ItemStack stack, boolean randomly, boolean thrownFromHand, CallbackInfoReturnable<ItemEntity> cir) {
		if (ConstructionShortcuts.isShortcut(stack) && !((LivingEntity) (Object) this).level().isClientSide()) {
			cir.setReturnValue(null);
		}
	}

	@Inject(method = "knockback(DDDLnet/minecraft/world/damagesource/DamageSource;FZ)V", at = @At("HEAD"), cancellable = true)
	private void spacecraft$jetpackKnockback(double power, double xd, double zd, DamageSource source, float damage, boolean comesFromEffect,
		CallbackInfo ci) {
		if ((Object) this instanceof ServerPlayer player && SuitMotion.knockback(player, power, xd, zd)) {
			ci.cancel();
		}
	}

	@WrapOperation(method = "dismountVehicle", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;dismountTo(DDD)V"))
	private void spacecraft$dismountOutsideHulls(LivingEntity self, double x, double y, double z, Operation<Void> original,
		@Local(argsOnly = true) Entity vehicle) {
		if (self instanceof ServerPlayer player) {
			Vec3 target = HullGuard.dismountTarget(player, vehicle, new Vec3(x, y, z));
			original.call(self, target.x, target.y, target.z);
			return;
		}
		original.call(self, x, y, z);
	}

	@WrapOperation(method = "aiStep", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;jumpFromGround()V"))
	private void spacecraft$jumpAboard(LivingEntity self, Operation<Void> original) {
		ShipAttachment attachment = ShipAttachable.of(self);
		if (attachment != null && (self.level().isClientSide() || !(self instanceof Player))) {
			attachment.jumpRequested = true;
		} else if (!(self.level().isClientSide() && self instanceof Player player && AttachmentHooks.jumpBlocked(player))) {
			original.call(self);
		}
	}
}
