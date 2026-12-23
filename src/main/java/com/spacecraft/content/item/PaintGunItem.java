package com.spacecraft.content.item;

import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.paint.Paint;
import com.spacecraft.paint.PaintGunSettings;
import com.spacecraft.paint.Paintable;
import com.spacecraft.paint.WorldPaintStore;
import com.spacecraft.registry.ModDataComponents;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.survival.SuitSettings;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Pistolet à peinture (docs/PAINT_DESIGN.md), d'après SC Painter de g0shtj0sh. Clic droit, tenu si l'on veut : peint le bloc visé
 * ({@link Paintable}), à bord comme au sol ; accroupi : pipette, copie sa peinture. Réglage ({@link PaintGunSettings}) choisi dans l'écran
 * de la touche B.
 *
 * <p>Cible annoncée par le client et revalidée par le serveur ({@link ToolTargets#resolve} : portée, mode aventure, zone protégée), comme
 * la soudeuse. Droits : à bord, celui de modifier le vaisseau ; partout, l'accord des mods de protection ({@link ToolTargets#approveUse}).
 * La pipette ne change rien au bloc : elle est permise à tous. Chaque bloc dont la peinture change coûte
 * {@link SuitSettings#paintEnergyPerBlock} ; un bloc déjà peint ainsi, rien.
 */
public class PaintGunItem extends HandToolItem {
	/** Réglages acceptés d'un joueur par seconde (l'écran envoie à la fermeture et à la bascule de la gomme). */
	private static final int SELECTIONS_PER_SECOND = 10;
	/** Retours affichés une fois par bloc visé. */
	private static final Object NOT_PAINTABLE = new Object();
	private static final Object DENIED = new Object();
	private static final Object CHUNK_FULL = new Object();

	public PaintGunItem(Properties properties) {
		super(properties);
	}

	public static PaintGunSettings settings(ItemStack stack) {
		return stack.getOrDefault(ModDataComponents.PAINT_GUN, PaintGunSettings.DEFAULT);
	}

	/** Réglage reçu du client pour le pistolet tenu dans {@code hand} ; faux (rien ne change) sans pistolet ou au-delà du débit. */
	public static boolean select(ServerPlayer player, InteractionHand hand, PaintGunSettings settings) {
		ItemStack stack = player.getItemInHand(hand);
		if (!(stack.getItem() instanceof PaintGunItem) || !RateLimits.tryConsume(player, RateLimits.Channel.PAINT_GUN, SELECTIONS_PER_SECOND)) {
			return false;
		}
		stack.set(ModDataComponents.PAINT_GUN, settings);
		return true;
	}

	@Override
	public Component getName(ItemStack stack) {
		return Component.translatable("item.spacecraft.paint_gun.named", super.getName(stack), settings(stack).describe());
	}

	@Override
	public void serverTick(ServerPlayer player, ItemStack stack, int elapsedTicks) {
		ToolTargets.Resolved target = ToolTargets.resolve(player);
		if (target == null) {
			return;
		}
		ToolTargets.Session session = ToolTargets.session(player);
		BlockPos pos = target.gridPos();
		BlockState state = target.context().getBlockState(pos);
		if (!Paintable.accepts(state) || !BuildStage.isOperational(state)) {
			if (session.feedbackChanged(NOT_PAINTABLE)) {
				player.sendOverlayMessage(Component.translatable("message.spacecraft.paint.not_paintable"));
			}
			return;
		}
		ShipEntity ship = target.ship();
		int current = target.context().paint(pos);
		if (player.isSecondaryUseActive()) {
			PaintGunSettings picked = settings(stack).with(current);
			if (!picked.equals(settings(stack))) {
				stack.set(ModDataComponents.PAINT_GUN, picked);
				player.sendOverlayMessage(Component.translatable("message.spacecraft.paint.picked", picked.describe()));
			}
			return;
		}
		int paint = Paintable.fit(state, settings(stack).paint());
		if (paint == current) {
			return;
		}
		if (ship != null && !ShipOwnership.mayModify(player, ship)) {
			if (session.feedbackChanged(DENIED)) {
				player.sendOverlayMessage(ShipOwnership.deniedMessage(ship));
			}
			return;
		}
		if (ship == null && !Paint.isPainted(current) && WorldPaintStore.isFull(player.level(), pos)) {
			if (session.feedbackChanged(CHUNK_FULL)) {
				player.sendOverlayMessage(Component.translatable("message.spacecraft.paint.chunk_full"));
			}
			return;
		}
		if (!ToolTargets.approveUse(player, target, player.getUsedItemHand(), this) || !drawEnergy(player, SuitSettings.paintEnergyPerBlock)) {
			return;
		}
		if (target.context().setPaint(pos, paint)) {
			player.level().playSound(null, target.worldHit().x, target.worldHit().y, target.worldHit().z, SoundEvents.SLIME_SQUISH_SMALL,
				SoundSource.PLAYERS, 0.5F, 1.4F);
		}
	}
}
