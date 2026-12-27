package com.spacecraft.mixin;

import com.spacecraft.registry.ModEntities;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * C33 (audit de sécurité de la 0.3.0) : {@code EntityType#create(Level, EntitySpawnRequest)} (HEAD, annulable), passage de toutes les
 * créations d'entité par leur type : aucune entité du mod ne naît d'un œuf d'apparition, d'un seau, d'un distributeur ni d'un
 * générateur, passagers compris, d'après la raison de la création ({@link ModEntities#refusesSpawn}). Vanilla ne l'empêche pas : un
 * œuf d'apparition prend le type et les données qu'il porte, et {@code noSummon()} n'arrête que {@code /summon}. Le résultat null est
 * prévu par tous les appelants (type refusé par une difficulté ou un ensemble de fonctionnalités) : l'œuf n'est pas consommé, le
 * distributeur le garde, le générateur attend.
 *
 * <p>Garde : la raison de la création, puis l'identité du type. Relecture du disque, paquet d'apparition côté client, changement de
 * dimension et créations du mod gardent leur raison : inchangés. La raison ne suffit donc pas pour une ruche, qui crée ses occupants
 * comme une relecture du disque ({@code LOAD}) : {@link BeehiveOccupantMixin}. Les autres créations sous cette raison lisent des
 * données que seul le serveur écrit (chunks, monture, perles et perroquets d'un joueur) ou un paquet, côté client.
 */
@Mixin(EntityType.class)
abstract class EntityTypeMixin {
	@Inject(method = "create(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/EntitySpawnRequest;)Lnet/minecraft/world/entity/Entity;",
		at = @At("HEAD"), cancellable = true)
	private void spacecraft$neverFromAnItem(Level level, EntitySpawnRequest request, CallbackInfoReturnable<Entity> cir) {
		if (ModEntities.refusesSpawn((EntityType<?>) (Object) this, request.reason())) {
			cir.setReturnValue(null);
		}
	}
}
