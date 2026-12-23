package com.spacecraft.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.spacecraft.ship.Occupancy;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSaves;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipEntityCollisions;
import com.spacecraft.space.EntityGravity;
import com.spacecraft.space.SpaceRules;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * C1 — vie à bord (P3) : champ « duck » {@link ShipAttachable} portant l'attache d'une entité à un vaisseau, collisions
 * des entités non attachées avec les vaisseaux, et neutralisation du monde pour une entité attachée, qui vit dans le
 * repère du vaisseau (sa position monde traverse le terrain et les blocs que le vaisseau survole) :
 * <ul>
 *   <li>C1a {@code collide} : voir {@link #spacecraft$collideWithShips} ;</li>
 *   <li>C1b {@code isAffectedByBlocks} : pas d'effets des blocs du monde traversés (portail, feu, toile, baies) ;</li>
 *   <li>C1c {@code isInWall} : pas d'étouffement par le terrain ;</li>
 *   <li>C1d {@code move} (P8, lot D) : voir {@link #spacecraft$carriedDoNotMove}.</li>
 * </ul>
 * Aucun événement Fabric ne couvre ces points. Garde : le champ d'attache est non nul (une lecture de champ).
 *
 * <p>M3 (P5) {@code getGravity} : voir {@link #spacecraft$fieldGravity} ; son complément M3b {@code applyGravity} : voir
 * {@link #spacecraft$pullAside}. C6 (P6c) {@code checkBelowWorld} : voir
 * {@link #spacecraft$noWorldBottomInSpace}. Garde de persistance (audit du 2026-12-05, lot F) {@code setPosRaw} : voir
 * {@link #spacecraft$shipChangedChunk}.
 */
@Mixin(Entity.class)
abstract class EntityMixin implements ShipAttachable {
	@Unique
	private @Nullable ShipAttachment spacecraft$attachment;

	@Override
	public @Nullable ShipAttachment spacecraft$getAttachment() {
		return spacecraft$attachment;
	}

	@Override
	public void spacecraft$setAttachment(@Nullable ShipAttachment attachment) {
		spacecraft$attachment = attachment;
		if ((Object) this instanceof ServerPlayer) {
			// Joueur attaché ou détaché : occupation des vaisseaux à refaire (AttachedShips, ShipCluster ; audit 5.H1, 5.M3).
			Occupancy.changed();
		}
	}

	/**
	 * C1a (M1) : le déplacement résolu contre le monde est rogné contre les blocs des vaisseaux proches (entités non
	 * attachées). {@code collide} est privée et a deux retours (avec et sans montée de marche), tous deux couverts.
	 * Garde, du moins au plus coûteux : non attachée, pas un vaisseau, niveau avec des vaisseaux chargés ; la suite
	 * ({@link ShipEntityCollisions}) teste les AABB sans allocation avant tout calcul.
	 */
	@ModifyReturnValue(method = "collide", at = @At("RETURN"))
	private Vec3 spacecraft$collideWithShips(Vec3 resolved) {
		Entity self = (Entity) (Object) this;
		if (spacecraft$attachment != null || self instanceof ShipEntity || ShipManager.get(self.level()).size() == 0) {
			return resolved;
		}
		return ShipEntityCollisions.collide(self, resolved);
	}

	/**
	 * C1d (P8, lot D) : {@code Entity#move} (HEAD, annulable) n'a aucun effet sur une entité embarquée non joueur (objet,
	 * créature) : sa position vient du placement local ({@code CarriedEntities}, client : {@code RemoteAttachments}), ni la
	 * physique du monde ({@code ItemEntity#tick}), ni les pistons, ni les poussées ne la déplacent. La vitesse vue au
	 * premier appel du tick est relevée (impulsion d'un objet, avant le frottement vanilla). Les joueurs gardent leur
	 * chemin P3 (C2a). Garde : une lecture de champ, puis la classe.
	 */
	@Inject(method = "move(Lnet/minecraft/world/entity/MoverType;Lnet/minecraft/world/phys/Vec3;)V", at = @At("HEAD"), cancellable = true)
	private void spacecraft$carriedDoNotMove(MoverType moverType, Vec3 delta, CallbackInfo ci) {
		ShipAttachment attachment = spacecraft$attachment;
		if (attachment != null && !((Object) this instanceof Player)) {
			if (attachment.preMoveDelta == null) {
				attachment.preMoveDelta = ((Entity) (Object) this).getDeltaMovement();
			}
			ci.cancel();
		}
	}

	@ModifyReturnValue(method = "isAffectedByBlocks", at = @At("RETURN"))
	private boolean spacecraft$noWorldBlockEffectsAboard(boolean original) {
		return original && spacecraft$attachment == null;
	}

	@ModifyReturnValue(method = "isInWall", at = @At("RETURN"))
	private boolean spacecraft$noSuffocationAboard(boolean original) {
		return original && spacecraft$attachment == null;
	}

	/**
	 * M3 (P5) : gravité de champ pour toutes les entités (joueurs, mobs, objets, projectiles), multipliée par
	 * {@link EntityGravity#factor} (apesanteur dans l'espace et en orbite de l'overworld). {@code getGravity} est finale
	 * (une injection y est permise, pas un {@code @Overwrite}) et c'est le seul point commun : l'attribut {@code gravity}
	 * n'existe que sur {@code LivingEntity}. Le minuteur de vol de l'anticheat vanilla la lit aussi.
	 * Une entité à bord n'y lit que la gravité du monde : les champs des vaisseaux lui viennent de sa physique locale
	 * ({@code ShipLocalGravity}), et l'impulsion reçue par un objet embarqué retire exactement cette valeur
	 * ({@code CarriedEntities#absorbItemImpulse}).
	 * Garde, du moins au plus coûteux : gravité nulle (sans gravité, vaisseaux) ; bloc qui tombe (sable et gravier gardent
	 * leur chute, sinon ils resteraient figés en apesanteur) ; facteur, avec ses chemins rapides (profil naturel, niveau sans
	 * champ de gravité artificielle).
	 */
	@ModifyReturnValue(method = "getGravity", at = @At("RETURN"))
	private double spacecraft$fieldGravity(double gravity) {
		if (gravity == 0.0) {
			return gravity;
		}
		Entity self = (Entity) (Object) this;
		if (self instanceof FallingBlockEntity) {
			return gravity;
		}
		// Facteur naturel et, s'il y a des générateurs dans le niveau, part vers le bas de leurs champs (P6b).
		return gravity * EntityGravity.factor(self);
	}

	/**
	 * M3b : {@code applyGravity} ne sait que tirer vers le bas du monde ({@code getGravity}, M3). Dans le champ d'un vaisseau penché, sur
	 * le flanc ou retourné, le reste de la gravité (de côté, vers le haut) s'ajoute ici : objets, orbes, TNT, flèches et objets lancés
	 * tombent vers le bas du générateur. Les créatures n'appellent pas cette méthode : C4a ({@code LivingEntityMixin}). Client et serveur,
	 * comme la gravité vanilla. Garde : {@link EntityGravity#pullAside} (à bord, gravité naturelle, niveau sans champ de vaisseau).
	 */
	@Inject(method = "applyGravity", at = @At("TAIL"))
	private void spacecraft$pullAside(CallbackInfo ci) {
		EntityGravity.pullAside((Entity) (Object) this);
	}

	/**
	 * C6 (P6c, pas de fond du monde dans l'espace, P6C_DESIGN §D.2) : {@code Entity#checkBelowWorld} (HEAD, annulable) ne fait
	 * rien dans une tranche de l'espace ({@link SpaceRules#isSpaceLike}) : sous {@code minY − 64}, vanilla appelle
	 * {@code onBelowWorld}, qui retire l'entité (objets, projectiles) ou blesse un vivant de 4 points par tick
	 * ({@code LivingEntity}, dégâts « hors du monde » qui passent l'invulnérabilité). Dans une tranche, ce fond vanilla
	 * (−1 984 − 64 = −2 048) coïncide avec le seuil de passage vers la tranche du dessous (boucle verticale comprise, dès que
	 * la pile compte au moins deux tranches ; une pile d'une seule tranche, ou une tranche hors de la plage contiguë, n'a aucun
	 * passage) : un joueur ou un vaisseau qui attend son passage (destination en chargement, obstruée, vaisseau trop grand) ne
	 * doit être ni blessé ni retiré, et les entités qui ne passent pas (objets, créatures, spectateurs, passagers d'un véhicule
	 * vanilla) dérivent dans le vide de leur tranche ({@code VoidDrift} borne les entités autres que les joueurs). Couvre les trois appelants ({@code Entity#baseTick}, minecarts, entités accrochées), côté
	 * serveur comme côté client (un objet n'y disparaît pas de l'écran). L'overworld, le Nether et l'End gardent la règle
	 * vanilla. Aucun événement Fabric ne couvre ce point. Garde : une lecture de table par la clé de dimension (internée), sans
	 * allocation.
	 */
	@Inject(method = "checkBelowWorld", at = @At("HEAD"), cancellable = true)
	private void spacecraft$noWorldBottomInSpace(CallbackInfo ci) {
		if (SpaceRules.isSpaceLike(((Entity) (Object) this).level())) {
			ci.cancel();
		}
	}

	/**
	 * Garde de persistance (audit de sécurité du 2026-12-05, lot F) {@code setPosRaw} : un vaisseau qui change de chunk, par quelque
	 * chemin que ce soit ({@code setPos} de sa physique, {@code teleportSetPosition} d'un {@code /tp} dans la même dimension,
	 * {@code snapTo}…), prévient {@link ShipSaves#onMoved} : le chunk où il est sur disque reste chargé jusqu'à son écriture ailleurs.
	 * {@code setPosRaw} est finale ; seul point de passage commun. Garde : injecté juste après la mise à jour du chunk de l'entité,
	 * donc seulement quand il change, puis un test de type.
	 */
	@Inject(method = "setPosRaw", at = @At(value = "FIELD", target = "Lnet/minecraft/world/entity/Entity;chunkPosition:Lnet/minecraft/world/level/ChunkPos;",
		opcode = Opcodes.PUTFIELD, shift = At.Shift.AFTER))
	private void spacecraft$shipChangedChunk(double x, double y, double z, CallbackInfo ci) {
		if ((Object) this instanceof ShipEntity ship) {
			ShipSaves.onMoved(ship);
		}
	}
}
