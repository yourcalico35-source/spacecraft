package com.spacecraft.client.ship;

import com.spacecraft.combat.ShipCrackCache;
import com.spacecraft.network.payload.ShipBreakProgressPayload;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.ship.interact.ShipBlockGetter;
import com.spacecraft.ship.interact.ShipInteractionRules;
import it.unimi.dsi.fastutil.ints.IntSet;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientEntityEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Casse d'un bloc de vaisseau par le joueur local (client, mixins K5b/K5c), sur le modèle de
 * {@code MultiPlayerGameMode} : début annoncé au serveur, progression locale avec la vitesse vanilla
 * ({@code getDestroyProgress} lue sur les blocs du vaisseau), sons et particules de frappe, fin annoncée à 100 % (le
 * serveur l'accepte dès 70 %), abandon si la cible change ou si le bouton est relâché. En créatif, casse immédiate avec le
 * délai vanilla de 5 ticks entre deux blocs. Garde aussi les fissures que les autres joueurs, les armes, les flammes et les chocs
 * font sur les vaisseaux ({@link ShipBreakProgressPayload}, {@link ShipCrackCache}) : l'usure des blocs vanilla embarqués ne se répare
 * jamais, ses fissures restent jusqu'à leur effacement par le serveur, ou jusqu'au déchargement du vaisseau chez ce client (le serveur
 * les renvoie quand le joueur recommence à le suivre) ; au plus {@link ShipCrackCache#DEFAULT_MAX_PER_SHIP} par vaisseau, les plus
 * usées, indexées par bloc. Une fissure d'un vaisseau inconnu de ce client est ignorée (elle ne serait jamais oubliée).
 */
public final class ShipBreakController {
	/** Délai entre deux casses (créatif, ou après une casse), comme {@code MultiPlayerGameMode#destroyDelay}. */
	private static final int DESTROY_DELAY = 5;

	/** Fissure à dessiner : vaisseau, bloc local, étape 0..9. */
	public record Crack(int shipId, BlockPos local, int stage) {
	}

	private static @Nullable ShipEntity ship;
	private static @Nullable BlockPos local;
	private static @Nullable BlockState state;
	private static float progress;
	private static float soundTicks;
	private static int destroyDelay;
	private static final ShipCrackCache REMOTE = new ShipCrackCache(ShipCrackCache.DEFAULT_MAX_PER_SHIP);

	private ShipBreakController() {
	}

	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(ShipBreakProgressPayload.TYPE, (payload, context) -> {
			LocalPlayer player = context.client().player;
			if (player != null && payload.breakerId() == player.getId()) {
				return;
			}
			if (payload.stage() >= 0 && (context.client().level == null || ShipManager.get(context.client().level).byId(payload.shipId()) == null)) {
				return;
			}
			REMOTE.accept(payload.shipId(), payload.breakerId(), payload.localPos(), payload.stage());
		});
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> reset());
		ClientEntityEvents.ENTITY_UNLOAD.register((entity, level) -> {
			if (entity instanceof ShipEntity) {
				REMOTE.forgetShip(entity.getId());
			}
		});
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(ShipBreakController::reset));
	}

	private static void reset() {
		clearLocal();
		destroyDelay = 0;
		REMOTE.clear();
	}

	public static boolean isBreaking() {
		return ship != null;
	}

	/**
	 * Clic gauche sur un bloc de vaisseau (K5b). Renvoie vrai si le bloc est cassé tout de suite (créatif, casse
	 * instantanée), comme le retour de {@code Minecraft#startAttack}.
	 */
	public static boolean start(LocalPlayer player, ShipRaycast.Hit hit) {
		abort();
		BlockState target = hit.ship().getBlockState(hit.localPos());
		if (target.isAir()) {
			return false;
		}
		ShipTargeting.send(hit, ShipInteractPayload.Action.START_BREAK, InteractionHand.MAIN_HAND);
		if (player.isCreative() || speed(player, hit.ship(), hit.localPos(), target) >= 1.0F) {
			destroyDelay = DESTROY_DELAY;
			return true;
		}
		ship = hit.ship();
		local = hit.localPos();
		state = target;
		progress = 0.0F;
		soundTicks = 0.0F;
		return false;
	}

	/** Bouton tenu sur un bloc de vaisseau (K5c) : progression, ou reprise sur une nouvelle cible. */
	public static void continueBreaking(LocalPlayer player, ShipRaycast.Hit hit) {
		if (destroyDelay > 0) {
			destroyDelay--;
			return;
		}
		if (player.isCreative()) {
			start(player, hit);
			player.swing(InteractionHand.MAIN_HAND);
			return;
		}
		BlockState target = hit.ship().getBlockState(hit.localPos());
		if (ship != hit.ship() || !hit.localPos().equals(local) || state == null || !ShipInteractionRules.sameBreakTarget(state, target)) {
			start(player, hit);
			player.swing(InteractionHand.MAIN_HAND);
			return;
		}
		progress += speed(player, hit.ship(), hit.localPos(), target);
		if (soundTicks % 4.0F == 0.0F) {
			SoundType sound = target.getSoundType();
			Minecraft.getInstance().getSoundManager().play(new SimpleSoundInstance(sound.getHitSound(), SoundSource.BLOCKS,
				(sound.getVolume() + 1.0F) / 8.0F, sound.getPitch() * 0.5F, player.getRandom(), hit.location().x, hit.location().y, hit.location().z));
		}
		soundTicks++;
		Vec3 at = hit.location();
		player.level().addParticle(new BlockParticleOption(ParticleTypes.BLOCK, target), at.x, at.y, at.z, 0.0, 0.0, 0.0);
		player.swing(InteractionHand.MAIN_HAND);
		if (progress >= 1.0F) {
			ShipTargeting.send(hit, ShipInteractPayload.Action.STOP_BREAK, InteractionHand.MAIN_HAND);
			clearLocal();
			destroyDelay = DESTROY_DELAY;
		}
	}

	/** Bouton relâché, cible perdue ou changement d'écran : la casse en cours est abandonnée. */
	public static void abort() {
		if (ship != null && local != null && !ship.isRemoved()) {
			ShipRaycast.Hit hit = new ShipRaycast.Hit(ship, local, ship.getTransform().toWorld(Vec3.atCenterOf(local)), 0.0, Direction.UP,
				Vec3.atCenterOf(local));
			ShipTargeting.send(hit, ShipInteractPayload.Action.ABORT_BREAK, InteractionHand.MAIN_HAND);
		}
		clearLocal();
	}

	private static void clearLocal() {
		ship = null;
		local = null;
		state = null;
		progress = 0.0F;
	}

	private static float speed(LocalPlayer player, ShipEntity ship, BlockPos pos, BlockState target) {
		return target.getDestroyProgress(player, new ShipBlockGetter(ship.getStorage()), pos);
	}

	/** Toutes les fissures connues (tests) : usure, casses des autres joueurs, casse locale en cours. */
	public static List<Crack> cracks() {
		List<Crack> cracks = new ArrayList<>();
		for (int shipId : crackedShips()) {
			forEachCrack(shipId, (pos, stage) -> cracks.add(new Crack(shipId, pos.immutable(), stage)));
		}
		return cracks;
	}

	/** Vaisseaux qui ont au moins une fissure à dessiner. */
	public static IntSet crackedShips() {
		IntSet ships = REMOTE.ships();
		if (ship != null && local != null && progress > 0.0F) {
			ships.add(ship.getId());
		}
		return ships;
	}

	/** Fissures à dessiner du vaisseau {@code shipId} ({@code local} mutable : à copier pour le garder). */
	public static void forEachCrack(int shipId, ShipCrackCache.Visitor visitor) {
		REMOTE.forEach(shipId, visitor);
		if (ship != null && local != null && progress > 0.0F && ship.getId() == shipId) {
			visitor.accept(local, Mth.clamp((int) (progress * 10.0F), 0, 9));
		}
	}
}
