package com.spacecraft.pressure;

import com.spacecraft.registry.SESound;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.CarriedEntities;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.survival.impact.PlayerImpacts;
import java.util.function.UnaryOperator;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ExperienceOrb;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/**
 * Application d'un souffle de décompression aux entités (P7_DESIGN §10, D12), côté serveur.
 *
 * <ul>
 *   <li><b>Monde</b> : objets, orbes d'expérience et créatures (joueurs compris) de la région, non attachés à un vaisseau, ni
 *       passagers, ni spectateurs, ni joueurs en vol créatif (règle du recul des explosions vanilla). Un joueur reçoit sa vitesse
 *       par {@code hurtMarked} ({@code ClientboundSetEntityMotionPacket}), calculée depuis son dernier mouvement connu.</li>
 *   <li><b>Vaisseau</b> : joueurs attachés et entités embarquées dont la case locale est dans la région ; l'impulsion entre dans
 *       leur vitesse locale (repère du vaisseau). Le joueur la reçoit aussi par {@code hurtMarked}, et l'absorbe comme un recul
 *       (P3 §2.6) ; poussé hors du vaisseau, il s'en détache selon les règles de P3.</li>
 * </ul>
 * <p>Chocs du personnage : la vitesse qu'un souffle peut donner ({@link PressureSettings#blowoutMaxSpeed}) est retirée des
 * chocs du joueur soufflé, jusqu'à son premier choc ou son premier arrêt une fois le souffle passé
 * ({@link PlayerImpacts#excuse}) : la décompression pousse sans blesser, mais une vitesse ajoutée au jetpack compte.
 *
 * <p><b>Bornes (anticheat).</b> L'accélération d'un tick vaut au plus {@link PressureSettings#blowoutAccel} × intensité, et elle
 * cesse dès que la vitesse vers la brèche atteint {@link PressureSettings#blowoutMaxSpeed} (1 bloc/tick, loin des 10 blocs/tick
 * du contrôle « moved too quickly ») : jamais de téléportation, jamais de composante transverse, rien d'additionnel pour une
 * entité qui file déjà vers la brèche.
 */
public final class Blowout {
	/** Brèches au plus qui émettent des particules (une pièce n'en a en général qu'une). */
	static final int MAX_EMITTING_BREACHES = 4;
	/**
	 * Hauteur du son de chaque brèche : elles sonnent au même tick, et deux tirages du même fichier à la même hauteur s'ajouteraient
	 * exactement.
	 */
	static final float[] BREACH_PITCHES = {1.0F, 0.94F, 1.06F, 0.97F};

	private Blowout() {
	}

	/** Un tick de souffle d'une pièce du monde. */
	public static void applyWorld(ServerLevel level, Decompression blowout) {
		double accel = PressureSettings.blowoutAccel * blowout.strength();
		double maxSpeed = PressureSettings.blowoutMaxSpeed;
		if (accel > 0.0) {
			for (Entity entity : level.getEntities((Entity) null, blowout.bounds(), Blowout::blownInWorld)) {
				if (!blowout.containsEntityAt(entity.getX(), entity.getY(), entity.getZ(), entity.getBbHeight())) {
					continue;
				}
				Vec3 direction = blowout.direction(entity.getX(), entity.getY() + entity.getBbHeight() * 0.5, entity.getZ());
				if (entity instanceof ServerPlayer player) {
					// La vitesse serveur d'un joueur n'est pas simulée : on part de son dernier mouvement connu.
					Vec3 current = player.getKnownMovement();
					Vec3 push = Decompression.impulse(current, direction, accel, maxSpeed);
					PlayerImpacts.excuse(player, maxSpeed);
					if (push != Vec3.ZERO) {
						player.setDeltaMovement(current.add(push));
						player.hurtMarked = true;
					}
					continue;
				}
				Vec3 push = Decompression.impulse(entity.getDeltaMovement(), direction, accel, maxSpeed);
				if (push != Vec3.ZERO) {
					entity.push(push);
					if (entity instanceof LivingEntity) {
						entity.hurtMarked = true;
					}
				}
			}
		}
		effects(level, blowout, point -> point, direction -> direction);
	}

	/** Un tick de souffle d'une pièce de vaisseau (repère local). */
	public static void applyShip(ShipEntity ship, Decompression blowout) {
		if (!(ship.level() instanceof ServerLevel level)) {
			return;
		}
		ShipTransform pose = ship.getTransform();
		double accel = PressureSettings.blowoutAccel * blowout.strength();
		double maxSpeed = PressureSettings.blowoutMaxSpeed;
		if (accel > 0.0) {
			for (ServerPlayer player : ServerShipAttachments.attachedTo(ship)) {
				ShipAttachment attachment = ShipAttachable.of(player);
				if (attachment == null || player.isSpectator() || player.getAbilities().flying) {
					continue;
				}
				Vec3 push = localPush(blowout, attachment, player.getBbHeight(), accel, maxSpeed);
				Vec3 feet = attachment.actualFeet();
				if (blowout.containsEntityAt(feet.x, feet.y, feet.z, player.getBbHeight())) {
					PlayerImpacts.excuse(player, maxSpeed);
				}
				if (push != Vec3.ZERO) {
					attachment.velocity = attachment.velocity.add(push);
					// Convention P3 : deltaMovement = vitesse relative au vaisseau, axes du monde ; le client l'absorbe.
					player.setDeltaMovement(pose.toWorldDir(attachment.velocity));
					player.hurtMarked = true;
				}
			}
			for (Entity entity : CarriedEntities.carriedBy(ship)) {
				ShipAttachment attachment = ShipAttachable.of(entity);
				if (attachment == null || !entity.isAlive()) {
					continue;
				}
				Vec3 push = localPush(blowout, attachment, entity.getBbHeight(), accel, maxSpeed);
				if (push != Vec3.ZERO) {
					// Vitesse locale de l'entité embarquée : réécrite dans le monde au pas suivant (CarriedEntities).
					attachment.velocity = attachment.velocity.add(push);
				}
			}
		}
		effects(level, blowout, pose::toWorld, pose::toWorldDir);
	}

	private static Vec3 localPush(Decompression blowout, ShipAttachment attachment, double height, double accel, double maxSpeed) {
		Vec3 feet = attachment.actualFeet();
		if (!blowout.containsEntityAt(feet.x, feet.y, feet.z, height)) {
			return Vec3.ZERO;
		}
		Vec3 direction = blowout.direction(feet.x, feet.y + height * 0.5, feet.z);
		return Decompression.impulse(attachment.velocity, direction, accel, maxSpeed);
	}

	/** Entité du monde soufflée : objets, orbes et créatures libres (voir la documentation de la classe). */
	private static boolean blownInWorld(Entity entity) {
		if (!entity.isAlive() || entity.noPhysics || entity.isSpectator() || entity.isPassenger() || entity instanceof ShipEntity
			|| ShipAttachable.isAttached(entity)) {
			return false;
		}
		if (entity instanceof Player player) {
			return !player.getAbilities().flying;
		}
		if (entity instanceof ArmorStand stand) {
			return !stand.isMarker();
		}
		return entity instanceof LivingEntity || entity instanceof ItemEntity || entity instanceof ExperienceOrb;
	}

	/**
	 * Volume du son d'une brèche parmi {@code breaches} : 64 à 100 % de celui de la table selon la force, divisé par la racine du nombre
	 * de brèches. Ensemble, elles restent ainsi sous une explosion au même endroit, au pire des tirages (docs/BLOCK_SOUNDS_DESIGN.md §7).
	 */
	static float soundVolume(float strength, int breaches) {
		return SESound.BLOWOUT.volume() * (0.64F + 0.36F * strength) / (float) Math.sqrt(Math.max(1, breaches));
	}

	/**
	 * Jet de nuages sortant de chaque brèche (repère du monde), plus dense au début ; bruit de rafale au premier tick.
	 * {@code toWorld} et {@code toWorldDir} passent du repère de grille au monde (identité dans le monde).
	 */
	private static void effects(ServerLevel level, Decompression blowout, UnaryOperator<Vec3> toWorld, UnaryOperator<Vec3> toWorldDir) {
		RandomSource random = level.getRandom();
		float strength = blowout.strength();
		int perBreach = 1 + Math.round(5.0F * strength);
		int breaches = Math.min(blowout.breachCount(), MAX_EMITTING_BREACHES);
		for (int i = 0; i < breaches; i++) {
			Vec3 mouth = toWorld.apply(Vec3.atCenterOf(BlockPos.of(blowout.breachInside(i)))
				.add(Vec3.atCenterOf(BlockPos.of(blowout.breachOutside(i)))).scale(0.5));
			Vec3 out = toWorldDir.apply(blowout.breachDirection(i));
			// Les nuages naissent juste en deçà de l'ouverture (visibles de l'intérieur) et filent vers le dehors.
			Vec3 origin = mouth.subtract(out.scale(0.5));
			for (int n = 0; n < perBreach; n++) {
				double speed = 0.15 + 0.35 * strength * random.nextDouble();
				level.sendParticles(ParticleTypes.CLOUD,
					origin.x + (random.nextDouble() - 0.5) * 0.7, origin.y + (random.nextDouble() - 0.5) * 0.7, origin.z + (random.nextDouble() - 0.5) * 0.7,
					0, out.x + (random.nextDouble() - 0.5) * 0.3, out.y + (random.nextDouble() - 0.5) * 0.3, out.z + (random.nextDouble() - 0.5) * 0.3,
					speed);
			}
			if (blowout.firstTick()) {
				SESound.BLOWOUT.play(level, null, mouth, SoundSource.BLOCKS, soundVolume(blowout.initialStrength(), breaches), BREACH_PITCHES[i]);
			}
		}
	}
}
