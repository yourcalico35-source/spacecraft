package com.spacecraft.content.item;

import com.spacecraft.ship.interact.ShipTool;
import com.spacecraft.survival.SuitService;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;

/**
 * Outil à utilisation continue (soudeuse, meuleuse, foreuse ; P4_DESIGN §6.1), sur le modèle de {@code BrushItem} : le
 * clic droit démarre l'utilisation, {@link #onUseTick} est appelé des deux côtés à chaque tick tant que la touche est
 * tenue. Sans ralentissement : les objets reçoivent {@code UseEffects(true, false, 1)} (sprint permis, vitesse pleine,
 * pas de vibration de sculk).
 *
 * <p>Côté serveur, l'action du tick vise la cible annoncée par le client et revalidée ({@link ToolTargets}). Côté client,
 * les effets (étincelles, sons) passent par {@link #clientEffects}, branché par le client : aucune classe client ici.
 * Énergie de la combinaison (P5 §5) : chaque tick où l'outil agit sur une cible en prélève ({@link #drawEnergy}, coûts dans
 * {@code SuitSettings}) ; à court, l'outil s'arrête avec un message. Rien n'est prélevé en créatif.
 */
public abstract class HandToolItem extends Item implements ShipTool {
	/** Durée d'utilisation « infinie » (une heure). */
	public static final int USE_DURATION = 72_000;

	/** Effets client d'un tick d'utilisation (particules, sons). */
	@FunctionalInterface
	public interface ClientEffects {
		void tick(Player player, ItemStack stack, HandToolItem tool, int elapsedTicks);
	}

	/** Remplacé par le client à son initialisation ; sans effet sur un serveur dédié. */
	public static ClientEffects clientEffects = (player, stack, tool, elapsedTicks) -> {
	};

	protected HandToolItem(Properties properties) {
		super(properties);
	}

	@Override
	public InteractionResult useOn(UseOnContext context) {
		Player player = context.getPlayer();
		if (player != null) {
			player.startUsingItem(context.getHand());
		}
		return InteractionResult.CONSUME;
	}

	@Override
	public InteractionResult use(Level level, Player player, InteractionHand hand) {
		player.startUsingItem(hand);
		return InteractionResult.CONSUME;
	}

	@Override
	public int getUseDuration(ItemStack stack, LivingEntity user) {
		return USE_DURATION;
	}

	@Override
	public ItemUseAnimation getUseAnimation(ItemStack stack) {
		return ItemUseAnimation.NONE;
	}

	@Override
	public void onUseTick(Level level, LivingEntity entity, ItemStack stack, int ticksRemaining) {
		if (!(entity instanceof Player player)) {
			return;
		}
		int elapsed = getUseDuration(stack, entity) - ticksRemaining;
		if (level.isClientSide()) {
			clientEffects.tick(player, stack, this, elapsed);
		} else if (player instanceof ServerPlayer serverPlayer) {
			serverTick(serverPlayer, stack, elapsed);
		}
	}

	/** Action serveur d'un tick d'utilisation. */
	public abstract void serverTick(ServerPlayer player, ItemStack stack, int elapsedTicks);

	/**
	 * Énergie de la combinaison pour un tick d'action ({@link SuitService#tryConsumeEnergy}, gratuite en créatif). À court :
	 * l'utilisation s'arrête (le client relâche l'outil) et le joueur en est averti ; faux.
	 */
	public static boolean drawEnergy(ServerPlayer player, double perTick) {
		if (SuitService.tryConsumeEnergy(player, perTick)) {
			return true;
		}
		player.sendOverlayMessage(Component.translatable("message.spacecraft.tool.no_energy"));
		player.stopUsingItem();
		return false;
	}

	/** Vrai si l'outil n'agit que sur les blocs du monde (foreuse) : le client n'annonce alors pas de bloc de vaisseau. */
	public boolean worldOnly() {
		return false;
	}

	/** Un clic droit sur un bloc de vaisseau revient à l'outil (utilisation continue), jamais au menu du bloc. */
	@Override
	public boolean handlesShipClick(ItemStack stack, Player player) {
		return true;
	}
}
