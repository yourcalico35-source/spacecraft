package com.spacecraft.blueprint;

import com.spacecraft.registry.ModDataComponents;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.interact.ShipTool;
import java.util.Optional;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;
import org.jspecify.annotations.Nullable;

/**
 * Objet de plan (P9_DESIGN §9.3). Vierge, un clic droit en visant un vaisseau le capture ({@link BlueprintCapture}) : le plan
 * est écrit dans le dossier global de la bibliothèque ({@code blueprints/}, nom du fichier rappelé dans le chat) et l'objet ne
 * garde que sa référence (composant {@code spacecraft:blueprint}, lueur) ; {@code /blueprint load <nom>} écrit aussi un plan
 * vierge tenu en main avec un plan de la bibliothèque. Écrit, un clic droit sur un projecteur charge le plan dans le projecteur
 * (géré par le bloc) ; dans le vide, il rappelle ce que porte l'objet. Le nom donné à l'enclume devient le nom du plan à la
 * capture.
 *
 * <p>Joueur distant (serveur dédié, invité d'une partie en réseau local ; bibliothèque côté client, 2026-12-05,
 * {@link BlueprintTransfer}) : la capture part sur son PC et l'objet reste vierge ; vierge, un clic dans le vide ouvre l'écran
 * « Bibliothèque » des plans de son PC, d'où le plan choisi revient écrire l'objet. L'hôte d'une partie solo garde tout ce qui
 * précède.
 *
 * <p>Outil de vaisseau ({@link ShipTool}) : un clic droit sur un bloc de vaisseau non interactif revient à l'objet, qui
 * retrouve le vaisseau visé par son propre lancer de rayon ; un bloc interactif (projecteur, poste) visé reste prioritaire.
 */
public class BlueprintItem extends Item implements ShipTool {
	/** Délai après une capture (ticks) : la capture parcourt jusqu'à {@link BlueprintSettings#MAX_BLOCKS} blocs. */
	public static final int COOLDOWN_TICKS = 20;

	public BlueprintItem(Properties properties) {
		super(properties);
	}

	public static @Nullable BlueprintRef ref(ItemStack stack) {
		return stack.get(ModDataComponents.BLUEPRINT);
	}

	/** Plan vierge : l'objet de plan, sans référence. */
	public static boolean isBlank(ItemStack stack) {
		return stack.is(ModItems.BLUEPRINT) && !stack.has(ModDataComponents.BLUEPRINT);
	}

	@Override
	public boolean isFoil(ItemStack stack) {
		return stack.has(ModDataComponents.BLUEPRINT) || super.isFoil(stack);
	}

	@Override
	public boolean handlesShipClick(ItemStack stack, Player player) {
		return true;
	}

	@Override
	public InteractionResult useOn(UseOnContext context) {
		Player player = context.getPlayer();
		return player == null ? InteractionResult.PASS : use(context.getLevel(), player, context.getHand());
	}

	@Override
	public InteractionResult use(Level level, Player player, InteractionHand hand) {
		ItemStack stack = player.getItemInHand(hand);
		if (level.isClientSide()) {
			return InteractionResult.SUCCESS;
		}
		if (!(player instanceof ServerPlayer serverPlayer)) {
			return InteractionResult.PASS;
		}
		BlueprintRef written = ref(stack);
		if (written != null) {
			serverPlayer.sendOverlayMessage(Component.translatable("message.spacecraft.blueprint.info", written.name(), written.blocks()));
			return InteractionResult.SUCCESS_SERVER;
		}
		Optional<ShipEntity> ship = BlueprintCapture.targetedShip(level, serverPlayer);
		boolean host = BlueprintCapture.sharesFolder(serverPlayer);
		if (ship.isEmpty()) {
			// Joueur distant : l'écran « Bibliothèque » des plans de son PC (D1-A) ; l'hôte garde le rappel.
			if (!host && BlueprintTransfer.openLibrary(serverPlayer, hand)) {
				return InteractionResult.SUCCESS_SERVER;
			}
			serverPlayer.sendOverlayMessage(Component.translatable("message.spacecraft.blueprint.no_ship"));
			return InteractionResult.FAIL;
		}
		Component customName = stack.get(DataComponents.CUSTOM_NAME);
		if (!host) {
			// Joueur distant : le plan part sur son PC, rien n'est écrit sur le serveur et l'objet reste vierge (D2).
			serverPlayer.sendOverlayMessage(BlueprintTransfer.captureToClient(serverPlayer, ship.get(), customName == null ? null : customName.getString()));
			serverPlayer.getCooldowns().addCooldown(stack, COOLDOWN_TICKS);
			return InteractionResult.SUCCESS_SERVER;
		}
		BlueprintCapture.Result result = BlueprintCapture.capture(serverPlayer, ship.get(), customName == null ? null : customName.getString());
		serverPlayer.sendOverlayMessage(result.message());
		serverPlayer.getCooldowns().addCooldown(stack, COOLDOWN_TICKS);
		if (result.saved() != null) {
			write(serverPlayer, hand, stack, BlueprintRef.of(result.saved()));
			serverPlayer.sendSystemMessage(savedTo(result.fileName()));
			result.notes().forEach(serverPlayer::sendSystemMessage);
		}
		return InteractionResult.SUCCESS_SERVER;
	}

	/** Ligne du chat après une capture : fichier écrit dans le dossier {@code blueprints}, et {@code /blueprint list} cliquable. */
	private static Component savedTo(@Nullable String fileName) {
		Component list = Component.literal("/blueprint list").withStyle(style -> style.withColor(ChatFormatting.AQUA).withUnderlined(true)
			.withClickEvent(new ClickEvent.RunCommand("/blueprint list")));
		return Component.translatable("message.spacecraft.blueprint.saved_to", fileName == null ? "?" : fileName, list).withStyle(ChatFormatting.GRAY);
	}

	/**
	 * Écrit la référence : sur l'objet tenu s'il est seul (il reste en main), sinon sur un objet pris de la pile, rangé dans
	 * l'inventaire ou lâché s'il est plein ; le reste de la pile reste vierge en main.
	 */
	public static void write(ServerPlayer player, InteractionHand hand, ItemStack stack, BlueprintRef ref) {
		if (stack.getCount() == 1) {
			stack.set(ModDataComponents.BLUEPRINT, ref);
			return;
		}
		ItemStack written = stack.split(1);
		written.set(ModDataComponents.BLUEPRINT, ref);
		player.setItemInHand(hand, stack);
		giveOrDrop(player, written);
	}

	/**
	 * Range l'objet dans l'inventaire s'il y a de la place, sinon le lâche aux pieds du joueur. Explicite parce que
	 * {@code Inventory#add} détruit en créatif ce qui ne rentre pas, tout en répondant « rangé ».
	 */
	public static void giveOrDrop(ServerPlayer player, ItemStack stack) {
		Inventory inventory = player.getInventory();
		if ((inventory.getFreeSlot() >= 0 || inventory.getSlotWithRemainingSpace(stack) >= 0) && inventory.add(stack) && stack.isEmpty()) {
			return;
		}
		if (!stack.isEmpty()) {
			player.drop(stack, false);
		}
	}
}
