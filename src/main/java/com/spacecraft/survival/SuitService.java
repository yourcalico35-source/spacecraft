package com.spacecraft.survival;

import com.spacecraft.network.payload.SuitControlPayload;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModDamageTypes;
import com.spacecraft.survival.impact.PlayerImpacts;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.entity.event.v1.EntityElytraEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.tags.FluidTags;
import org.jspecify.annotations.Nullable;

/**
 * API serveur de la combinaison (P5_DESIGN §5.4) : état exact par joueur ({@link SuitRuntime}), recharges et
 * consommations, réception de {@link SuitControlPayload}, et ce qui se fait par les événements Fabric sans mixin :
 * dégâts de chute vanilla annulés juste après un usage du jetpack et pendant le régime des chocs du personnage
 * ({@link PlayerImpacts}), vol plané interdit avec le jetpack, état oublié au départ.
 *
 * <p>Tout s'exécute sur le thread serveur.
 */
public final class SuitService {
	/** Jauges acceptées par {@link #charge}. */
	public record Accepted(double energy, double oxygen, double hydrogen) {
	}

	private record Entry(ServerPlayer player, SuitRuntime runtime) {
	}

	private static final Map<UUID, Entry> RUNTIMES = new HashMap<>();

	private SuitService() {
	}

	public static void initialize() {
		ServerPlayNetworking.registerGlobalReceiver(SuitControlPayload.TYPE, (payload, context) -> onControl(context.player(), payload));
		// Départ (avant la sauvegarde du joueur) : l'état exact est écrit dans l'attachement, puis oublié.
		ServerPlayerEvents.LEAVE.register(player -> {
			Entry entry = RUNTIMES.remove(player.getUUID());
			if (entry != null && entry.player == player) {
				player.setAttached(ModAttachments.SUIT, entry.runtime.exactSnapshot());
			}
		});
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> RUNTIMES.clear());
		// Chute en jetpack : plusieurs paquets de position peuvent arriver entre deux remises à zéro sous latence. Pendant le
		// régime des chocs du personnage (jetpack, dérive, chute qui en suit une), la chute vanilla est annulée : le choc
		// ({@code spacecraft:impact}, lui aussi une chute) la remplace.
		ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> !(entity instanceof ServerPlayer player
			&& source.is(DamageTypeTags.IS_FALL) && !source.is(ModDamageTypes.IMPACT)
			&& (jetpackEngagedRecently(player, SuitSettings.jetpackFallGraceTicks)
				|| PlayerImpacts.ownedRecently(player, SuitSettings.jetpackFallGraceTicks))));
		// Jetpack et élytres sont exclusifs.
		EntityElytraEvents.ALLOW.register(entity -> !(entity instanceof ServerPlayer player && jetpackUsable(player)));
	}

	/**
	 * État exact du joueur, recréé depuis l'attachement s'il n'existe pas (arrivée) ou si l'instance du joueur a changé.
	 * Après une mort, l'attachement n'a pas été copié : la combinaison repart pleine (initialiseur). Au retour de l'End,
	 * Fabric l'a copié : on reprend alors les valeurs exactes de l'ancienne instance. Les séquences de bascule continuent
	 * d'une instance à l'autre, comme celles du client.
	 */
	public static SuitRuntime runtime(ServerPlayer player) {
		Entry entry = RUNTIMES.get(player.getUUID());
		if (entry != null && entry.player == player) {
			return entry.runtime;
		}
		boolean copied = player.hasAttached(ModAttachments.SUIT);
		SuitRuntime runtime = new SuitRuntime(player.getAttachedOrCreate(ModAttachments.SUIT));
		if (entry != null) {
			runtime.lastSeq = entry.runtime.lastSeq;
			if (copied) {
				runtime.load(entry.runtime.exactSnapshot());
			}
		}
		RUNTIMES.put(player.getUUID(), new Entry(player, runtime));
		return runtime;
	}

	/** État exact s'il existe déjà, sans le créer. */
	public static @Nullable SuitRuntime existing(ServerPlayer player) {
		Entry entry = RUNTIMES.get(player.getUUID());
		return entry != null && entry.player == player ? entry.runtime : null;
	}

	/** Écrit tout de suite l'instantané exact courant (commandes, tests). */
	public static void syncNow(ServerPlayer player) {
		SuitRuntime runtime = runtime(player);
		SuitState state = runtime.snapshot();
		player.setAttached(ModAttachments.SUIT, state);
		runtime.synced(state, player.level().getGameTime());
	}

	// --- Recharges et soins --------------------------------------------------------------------------

	/** Recharge la combinaison, bornée aux capacités ; renvoie ce qui a été accepté (ce que la station a fourni). */
	public static Accepted charge(ServerPlayer player, double energyFraction, double oxygenLitres, double hydrogenLitres) {
		SuitRuntime runtime = runtime(player);
		return new Accepted(runtime.chargeEnergy(energyFraction), runtime.chargeOxygen(oxygenLitres), runtime.chargeHydrogen(hydrogenLitres));
	}

	public static void heal(ServerPlayer player, float hp) {
		if (hp > 0.0F && player.getHealth() < player.getMaxHealth()) {
			player.heal(hp);
		}
	}

	/**
	 * Outils (P4 : soudeuse, meuleuse, foreuse, à chaque tick d'action) : consomme une fraction d'énergie de la combinaison
	 * si elle est disponible en entier. Toujours vrai en créatif (rien n'est consommé).
	 */
	public static boolean tryConsumeEnergy(ServerPlayer player, double fraction) {
		return player.getAbilities().invulnerable || runtime(player).tryConsumeEnergy(fraction);
	}

	/** {@link #tryConsumeEnergy} réussirait-il ? Rien n'est consommé. */
	public static boolean hasEnergy(ServerPlayer player, double fraction) {
		return player.getAbilities().invulnerable || runtime(player).energy() >= fraction;
	}

	// --- Jetpack -------------------------------------------------------------------------------------

	/**
	 * Le jetpack peut porter le joueur : allumé, avec hydrogène et énergie ; ni passager, ni en vol créatif, ni endormi,
	 * ni spectateur, ni dans un fluide (nage vanilla).
	 */
	public static boolean jetpackUsable(ServerPlayer player) {
		return jetpackUsable(player, runtime(player));
	}

	static boolean jetpackUsable(ServerPlayer player, SuitRuntime runtime) {
		return runtime.has(SuitState.JETPACK_ON) && runtime.hydrogen > 0.0 && runtime.energy > 0.0 && player.isAlive() && !player.isPassenger()
			&& !player.getAbilities().flying && !player.isSleeping() && !player.isSpectator() && !player.isInWater() && !player.isInLava();
	}

	/**
	 * Le joueur vole au jetpack, pour la pose que voient les autres : porté en l'air au dernier tick, ou en orientation libre (en apesanteur,
	 * toucher un bloc ne pose pas). « En l'air » est établi par {@link SuitTicker}, sans le drapeau « au sol » du client, qui change d'un tick
	 * à l'autre chez un joueur posé avec le jetpack allumé : l'état partirait à tout le monde vingt fois par seconde.
	 */
	public static boolean jetpackFlying(ServerPlayer player) {
		SuitRuntime runtime = existing(player);
		return runtime != null && jetpackUsable(player, runtime)
			&& (runtime.lastAirborneTick >= player.level().getGameTime() - 1 || player.hasAttached(ModAttachments.BODY_ORIENTATION));
	}

	/** Le jetpack a porté le joueur dans les {@code ticks} derniers ticks. */
	public static boolean jetpackEngagedRecently(ServerPlayer player, int ticks) {
		SuitRuntime runtime = existing(player);
		return runtime != null && runtime.lastJetEngagedTick >= player.level().getGameTime() - ticks;
	}

	// --- Réseau ----------------------------------------------------------------------------------------

	/**
	 * Réception de {@link SuitControlPayload} (thread serveur ; public pour les tests, qui injectent des payloads) :
	 * bascules d'une séquence nouvelle appliquées une seule fois, poussée retenue si le jetpack est utilisable.
	 */
	public static void onControl(ServerPlayer player, SuitControlPayload payload) {
		if (!player.isAlive() || player.isSpectator()) {
			return;
		}
		SuitRuntime runtime = runtime(player);
		long now = player.level().getGameTime();
		if (!runtime.acceptPacket(now)) {
			return;
		}
		int applied = runtime.applyFlips(payload.seq(), payload.flipMask(), now);
		if (applied != 0) {
			toggleSounds(player, applied, runtime, false);
		}
		if (payload.engaged() && jetpackUsable(player, runtime)) {
			runtime.announceThrottle(payload.decodedThrottle(), now);
		} else {
			runtime.announceThrottle(0.0F, now);
		}
	}

	/**
	 * Sons des bascules : le client joue lui-même ceux de ses propres bascules (prédiction), le serveur les fait entendre
	 * aux autres ; une bascule décidée par le serveur (fermeture automatique du casque) est entendue de tous. Au plus
	 * {@link SuitRuntime#MAX_TOGGLE_SOUNDS_PER_SECOND} par seconde et par joueur.
	 */
	static void toggleSounds(ServerPlayer player, int mask, SuitRuntime runtime, boolean automatic) {
		if (!runtime.allowToggleSound(player.level().getGameTime())) {
			return;
		}
		ServerPlayer except = automatic ? null : player;
		if ((mask & SuitState.HELMET_CLOSED) != 0) {
			SoundEvent sound = runtime.has(SuitState.HELMET_CLOSED) ? SoundEvents.ARMOR_EQUIP_IRON.value() : SoundEvents.ARMOR_EQUIP_GENERIC.value();
			player.level().playSound(except, player.getX(), player.getY(), player.getZ(), sound, SoundSource.PLAYERS, 0.8F, 1.0F);
		}
		if ((mask & SuitState.JETPACK_ON) != 0) {
			SoundEvent sound = runtime.has(SuitState.JETPACK_ON) ? SoundEvents.BEACON_ACTIVATE : SoundEvents.BEACON_DEACTIVATE;
			player.level().playSound(except, player.getX(), player.getY(), player.getZ(), sound, SoundSource.PLAYERS, 0.3F, 1.8F);
		}
	}

	/** Recycleur sous l'eau : casque fermé avec de l'oxygène, la réserve d'air vanilla reste pleine. */
	static boolean recycles(ServerPlayer player, SuitRuntime runtime) {
		return runtime.has(SuitState.HELMET_CLOSED) && runtime.oxygen > 0.0 && player.isEyeInFluid(FluidTags.WATER);
	}
}
