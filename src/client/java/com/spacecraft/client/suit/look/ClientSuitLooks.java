package com.spacecraft.client.suit.look;

import com.spacecraft.client.suit.ClientSuit;
import com.spacecraft.client.suit.look.gui.SuitLookScreen;
import com.spacecraft.client.suit.look.model.SuitModels;
import com.spacecraft.network.payload.SetSuitLookPayload;
import com.spacecraft.network.payload.SuitLookRefusedPayload;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModSounds;
import com.spacecraft.survival.SuitState;
import com.spacecraft.survival.look.SuitLook;
import com.spacecraft.survival.look.SuitStatus;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.LivingEntityRenderLayerRegistrationCallback;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.player.Player;
import org.jspecify.annotations.Nullable;

/**
 * Tenues côté client (docs/SUIT_LOOK_DESIGN.md) : apparence en vigueur de chaque joueur (attachement synchronisé), retouche en cours du
 * joueur local, et mouvement des visières. Le serveur décide : la retouche ne s'affiche en avance que le temps de sa réponse, et
 * disparaît s'il la refuse ou ne répond pas. Thread client.
 */
public final class ClientSuitLooks {
	private static final float VISOR_SECONDS = 0.45F;
	/** Le casque repliable met plus longtemps : ses plaques partent l'une après l'autre. */
	private static final float FOLD_SECONDS = 1.3F;
	private static final float FOG_SECONDS = 3.0F;
	private static final float FLAME_SECONDS = 0.15F;
	/** Ticks sans nouvelle retouche avant l'envoi : glisser sur la palette n'envoie que la couleur retenue. */
	private static final int SEND_DELAY = 5;
	/** Ticks d'attente de la réponse du serveur ; passé ce délai, la retouche est tenue pour refusée. */
	private static final int CONFIRM_TIMEOUT = 100;
	/** Ticks sans être vu avant d'oublier le mouvement d'un joueur (parti, trop loin). */
	private static final int FORGET_AFTER = 100;

	private static final Map<UUID, Living> LIVING = new HashMap<>();
	private static final Living PREVIEW = new Living();
	private static int tick;

	private static @Nullable SuitLook draft;
	/** Ticks avant l'envoi de la retouche, ou -1 si elle est partie. */
	private static int sendIn = -1;
	private static int waited;
	/** Tick du dernier refus, pour que l'écran le dise ({@link #recentlyRefused}). */
	private static int refusedAt = -FORGET_AFTER;
	private static boolean previewing;
	private static byte previewStatus = SuitStatus.CALM;
	/** Tests : ouverture (0 à 1) à laquelle toutes les visières restent arrêtées, le temps d'une capture ; NaN en jeu. */
	public static float heldOpen = Float.NaN;

	private ClientSuitLooks() {
	}

	public static void initialize() {
		LivingEntityRenderLayerRegistrationCallback.EVENT.register((type, renderer, helper, context) -> {
			if (renderer instanceof AvatarRenderer<?> avatar) {
				helper.register(new SuitLayer(avatar));
			}
		});
		ClientPlayNetworking.registerGlobalReceiver(SuitLookRefusedPayload.TYPE, (payload, context) -> refuse(context.player()));
		ClientTickEvents.END_CLIENT_TICK.register(ClientSuitLooks::endTick);
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(ClientSuitLooks::reset));
	}

	private static void reset() {
		dropDraft();
		LIVING.clear();
		PREVIEW.restart();
	}

	/** Retouche perdue : l'écran de tenue le dit, ou la discussion s'il est déjà fermé (la salle médicale couvre la barre d'objets). */
	private static void refuse(LocalPlayer player) {
		dropDraft();
		refusedAt = tick;
		if (!(Minecraft.getInstance().gui.screen() instanceof SuitLookScreen)) {
			player.sendSystemMessage(Component.translatable("gui.spacecraft.look.refused"));
		}
	}

	private static void dropDraft() {
		draft = null;
		sendIn = -1;
		waited = 0;
	}

	// --- Tenue du joueur local -------------------------------------------------------------------

	/** Tenue du joueur local, retouche en cours comprise. */
	public static SuitLook own() {
		LocalPlayer player = Minecraft.getInstance().player;
		return player == null ? SuitLook.DEFAULT : of(player);
	}

	/** Vrai tant que ce joueur n'a jamais composé de tenue. */
	public static boolean isNew() {
		LocalPlayer player = Minecraft.getInstance().player;
		return draft == null && player != null && !player.hasAttached(ModAttachments.SUIT_LOOK);
	}

	/** Retouche affichée tout de suite et envoyée au serveur peu après la dernière. */
	public static void edit(SuitLook look) {
		draft = look;
		sendIn = SEND_DELAY;
		waited = 0;
	}

	/** Envoie sans attendre la retouche en cours : l'écran se ferme, et le serveur ne l'accepte que menu ouvert. */
	public static void flush() {
		if (draft != null && sendIn >= 0) {
			send(draft);
		}
	}

	/** Le serveur vient de refuser une retouche. */
	public static boolean recentlyRefused() {
		return tick - refusedAt < FORGET_AFTER / 2;
	}

	private static void send(SuitLook look) {
		sendIn = -1;
		if (ClientPlayNetworking.canSend(SetSuitLookPayload.TYPE)) {
			ClientPlayNetworking.send(new SetSuitLookPayload(look));
		}
	}

	private static void endTick(Minecraft minecraft) {
		tick++;
		SuitOutfits.endTick();
		LocalPlayer player = minecraft.player;
		if (player == null || minecraft.level == null) {
			return;
		}
		if (draft != null) {
			if (sendIn > 0) {
				sendIn--;
			} else if (sendIn == 0) {
				send(draft);
			} else if (draft.equals(player.getAttached(ModAttachments.SUIT_LOOK))) {
				dropDraft();
			} else if (++waited > CONFIRM_TIMEOUT) {
				// Un serveur en 0.3.0 ne connaît pas le casque repliable : il répond par une autre tenue, sans refuser.
				refuse(player);
			}
		}
		listen(minecraft.level);
		if (tick % FORGET_AFTER == 0) {
			LIVING.values().removeIf(living -> tick - living.seen > FORGET_AFTER);
		}
	}

	// --- Rendu -----------------------------------------------------------------------------------

	private static SuitLook of(Player player) {
		if (draft != null && player == Minecraft.getInstance().player) {
			return draft;
		}
		SuitLook look = player.getAttached(ModAttachments.SUIT_LOOK);
		return look != null ? look : SuitLook.DEFAULT;
	}

	/** Pendant l'aperçu de l'écran, la tenue se montre même désactivée, avec la visière et les flammes voulues par l'écran. */
	public static void preview(boolean visorClosed, boolean flames, Runnable extraction) {
		previewing = true;
		previewStatus = SuitStatus.pack(visorClosed, SuitStatus.Oxygen.GOOD, flames);
		try {
			extraction.run();
		} finally {
			previewing = false;
		}
	}

	/** L'extraction en cours est celle de l'aperçu de l'écran : tous les détails, quelle que soit la distance de la caméra. */
	public static boolean previewing() {
		return previewing;
	}

	/** Ce que ce joueur doit montrer, ou null pour l'affichage normal de Minecraft. */
	public static SuitRender.@Nullable State renderState(Player player) {
		SuitLook look = of(player);
		if (previewing) {
			return PREVIEW.update(look, previewStatus);
		}
		return look.enabled() ? living(player).update(look, status(player)) : null;
	}

	private static Living living(Player player) {
		Living living = LIVING.computeIfAbsent(player.getUUID(), id -> new Living());
		living.seen = tick;
		return living;
	}

	/** Pour soi, l'état vient de la combinaison locale, sans délai ; pour les autres, du serveur. */
	private static byte status(Player player) {
		if (player instanceof LocalPlayer local) {
			SuitState suit = ClientSuit.snapshot(local);
			boolean closed = ClientSuit.has(local, SuitState.HELMET_CLOSED);
			return SuitStatus.pack(closed, suit.oxygenFraction(), suit.hasStatus(SuitState.ASPHYXIA), !closed && suit.hasStatus(SuitState.BREATHABLE),
				ClientSuit.engaged());
		}
		Byte status = player.getAttached(ModAttachments.SUIT_STATUS);
		return status == null ? SuitStatus.CALM : status;
	}

	private static SoundEvent sound(SuitLook look, boolean closed) {
		if (SuitModels.foldsHelmet(look)) {
			return closed ? ModSounds.HELMET_UNFOLD : ModSounds.HELMET_FOLD;
		}
		return closed ? ModSounds.VISOR_CLOSE : ModSounds.VISOR_OPEN;
	}

	/**
	 * Souffle d'air des visières qui s'ouvrent ou se ferment, ou cliquetis du casque repliable, pour soi et pour les joueurs du niveau ; un
	 * joueur qui arrive est muet.
	 */
	private static void listen(ClientLevel level) {
		for (Player player : level.players()) {
			SuitLook look = of(player);
			if (!look.enabled() || player.isInvisible() || player.isSpectator()) {
				continue;
			}
			Living living = living(player);
			boolean closed = SuitStatus.helmetClosed(status(player));
			if (living.heardAt == tick - 1 && living.heardClosed != closed) {
				level.playLocalSound(player.getX(), player.getEyeY(), player.getZ(), sound(look, closed), SoundSource.PLAYERS, 1.0F, 1.0F,
					false);
			}
			living.heardAt = tick;
			living.heardClosed = closed;
		}
	}

	/** Mouvement d'un joueur : visière, buée et flammes glissent vers leur état voulu, au rythme du temps réel. */
	private static final class Living {
		private float open;
		private float fog;
		private float thrust;
		private long last;
		private boolean started;
		private int seen;
		private int heardAt = -FORGET_AFTER;
		private boolean heardClosed;

		void restart() {
			started = false;
		}

		SuitRender.State update(SuitLook look, byte status) {
			long now = System.nanoTime();
			float seconds = started ? (now - last) / 1.0E9F : 0.0F;
			last = now;
			float target = SuitStatus.helmetClosed(status) ? 0.0F : 1.0F;
			if (!started) {
				open = target;
				started = true;
			}
			open = approach(open, target, seconds / (SuitModels.foldsHelmet(look) ? FOLD_SECONDS : VISOR_SECONDS));
			fog = approach(fog, SuitStatus.fogged(status) ? 1.0F : 0.0F, seconds / FOG_SECONDS);
			thrust = approach(thrust, SuitStatus.thrusting(status) ? 1.0F : 0.0F, seconds / FLAME_SECONDS);
			return SuitRender.State.of(look, Float.isNaN(heldOpen) ? open * open * (3.0F - 2.0F * open) : heldOpen, SuitStatus.oxygen(status), fog, thrust);
		}

		private static float approach(float from, float to, float step) {
			return from < to ? Math.min(to, from + step) : Math.max(to, from - step);
		}
	}
}
