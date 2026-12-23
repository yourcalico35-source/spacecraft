package com.spacecraft.content.item;

import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipRaycast;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.interact.ShipTool;
import com.spacecraft.ship.joint.JointConversion;
import java.util.Optional;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Convertisseur de grille : clic droit sur un bloc de grille → assemble un vaisseau ; clic droit
 * accroupi (sur un bloc ou dans le vide) → désassemble le vaisseau visé (bloc de vaisseau sous le regard, à
 * portée d'interaction et devant tout bloc du monde).
 *
 * <p>Une construction articulée change d'état en entier ({@link JointConversion}), qu'on vise sa base ou l'une de ses têtes : un clic
 * droit sur une tête de piston, de rotor ou de charnière dont la base est dans le monde assemble la grille de cette base.
 *
 * <p>Les opérations se font au nom du joueur : il doit pouvoir construire (pas en aventure ni en spectateur) et
 * interagir avec chaque bloc retiré ou posé (protection du spawn, bordure du monde). Sans joueur (automate), rien
 * n'est fait. Un délai de recharge suit chaque tentative : l'assemblage parcourt jusqu'à des milliers de blocs.
 */
public class GridConverterItem extends Item implements ShipTool {
	/** Délai de recharge après une tentative (ticks). */
	public static final int COOLDOWN_TICKS = 20;

	public GridConverterItem(Properties properties) {
		super(properties);
	}

	/**
	 * Visant un bloc de vaisseau, le clic droit revient toujours au convertisseur ({@link #use}) : accroupi, il désassemble
	 * le vaisseau visé ; debout (tête d'une base du monde), un bloc interactif visé reste prioritaire (règle vanilla).
	 */
	@Override
	public boolean handlesShipClick(ItemStack stack, Player player) {
		return true;
	}

	@Override
	public InteractionResult useOn(UseOnContext context) {
		Player player = context.getPlayer();
		if (player == null) {
			return InteractionResult.PASS;
		}
		if (player.isSecondaryUseActive()) {
			return disassembleTargeted(context.getLevel(), player, context.getItemInHand());
		}
		if (!(context.getLevel() instanceof ServerLevel level)) {
			return InteractionResult.SUCCESS;
		}
		finish(player, context.getItemInHand(), ShipAssembler.assemble(level, context.getClickedPos(), player));
		return InteractionResult.SUCCESS_SERVER;
	}

	@Override
	public InteractionResult use(Level level, Player player, InteractionHand hand) {
		if (player.isSecondaryUseActive()) {
			return disassembleTargeted(level, player, player.getItemInHand(hand));
		}
		Optional<ShipEntity> ship = targetedShip(level, player);
		if (ship.isEmpty()) {
			return InteractionResult.PASS;
		}
		if (level instanceof ServerLevel serverLevel) {
			JointConversion.Root root = JointConversion.rootOf(serverLevel, ship.get());
			if (root.refusal() != null) {
				finish(player, player.getItemInHand(hand), ShipOperationResult.failure(root.refusal()));
			} else if (root.worldBase() != null) {
				finish(player, player.getItemInHand(hand), ShipAssembler.assemble(serverLevel, root.worldBase(), player));
				return InteractionResult.SUCCESS_SERVER;
			}
		}
		// Le clic sur un vaisseau revient à cet objet : l'autre main ne sert pas en plus.
		return InteractionResult.CONSUME;
	}

	private static InteractionResult disassembleTargeted(Level level, Player player, ItemStack stack) {
		if (level.isClientSide()) {
			return InteractionResult.SUCCESS;
		}
		Optional<ShipEntity> ship = targetedShip(level, player);
		if (ship.isEmpty()) {
			player.sendOverlayMessage(Component.translatable("message.spacecraft.ship.not_found"));
			return InteractionResult.FAIL;
		}
		finish(player, stack, ShipDisassembler.disassemble(ship.get(), player));
		return InteractionResult.SUCCESS_SERVER;
	}

	/**
	 * Vaisseau dont un bloc est sous le regard du joueur, à portée d'interaction de blocs. Le rayon s'arrête au
	 * premier bloc du monde : on ne désassemble pas un vaisseau caché derrière un mur.
	 */
	static Optional<ShipEntity> targetedShip(Level level, Player player) {
		Vec3 eye = player.getEyePosition();
		Vec3 end = eye.add(player.getViewVector(1.0F).scale(player.blockInteractionRange()));
		BlockHitResult worldHit = level.clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, player));
		if (worldHit.getType() != HitResult.Type.MISS) {
			end = worldHit.getLocation();
		}
		return ShipManager.get(level).raycast(eye, end).map(ShipRaycast.Hit::ship);
	}

	private static void finish(Player player, ItemStack stack, ShipOperationResult result) {
		player.sendOverlayMessage(result.message());
		player.getCooldowns().addCooldown(stack, COOLDOWN_TICKS);
	}
}
