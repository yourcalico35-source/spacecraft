package com.spacecraft.content.item;

import com.spacecraft.core.RateLimiter;
import com.spacecraft.core.definition.BlockSuccessors;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.network.payload.ConstructionShortcutPayload;
import com.spacecraft.registry.ModDataComponents;
import com.spacecraft.registry.ModItems;
import com.spacecraft.registry.SESound;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.NonNullList;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.npc.InventoryCarrier;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.level.block.Block;
import org.jspecify.annotations.Nullable;

/**
 * Raccourcis de construction de la barre d'action (palette G, à la Space Engineers), côté serveur, source de vérité.
 *
 * <p><b>Édition</b> ({@link ConstructionShortcutPayload}, validée ici) : créer le raccourci d'un bloc de la palette dans un
 * emplacement 0 à 8, le déplacer vers un autre emplacement (échange avec un autre raccourci), le supprimer. Un vrai objet à
 * l'emplacement visé est rangé dans le premier emplacement libre de l'inventaire principal ; inventaire plein : refus avec
 * message, rien ne bouge. En survie, créer exige un vrai outil de construction dans l'inventaire ; en créatif, c'est libre.
 * Joueur vivant, hors spectateur, sans menu de conteneur ouvert (la palette n'est qu'un écran client), débit limité.
 *
 * <p><b>Jamais un vrai objet</b> : un raccourci n'existe que dans les emplacements 0 à 8 de la barre d'action de son joueur.
 * Ailleurs (inventaire principal, armure, main secondaire, curseur d'un menu, grille d'artisanat, conteneur ouvert), il est
 * supprimé par {@link #sweep}, juste après chaque paquet qui peut le déplacer (clic dans un menu, créatif, échange de main,
 * lâcher, copie de bloc ; mixin C3f) et à chaque début de tick serveur (filet). Il n'entre dans aucun conteneur de bloc : les
 * écritures des conteneurs vanilla (C16 : {@code BaseContainerBlockEntity}, fours, entonnoirs ; échange d'une étagère, simple ou
 * de rangée ; objet d'un pot décoré) et du mod ({@code SEContainerBlockEntity}, armes, outils de vaisseau) le remplacent par une
 * pile vide ({@link #admit}). Ce qu'une interaction lui ferait quitter la main vers le monde est aussi retiré de la cible juste
 * après ({@link #afterBlockUse}, {@link #afterEntityInteraction} : cadre, équipement d'une créature ; C3g, C3h). Il ne tombe
 * jamais (C4d : {@code drop} le
 * refuse, donc ni Q, ni lâcher hors de l'écran, ni mort), une entité d'objet qui en recevrait un se vide (C15), il n'entre dans
 * aucun sac ni boîte ({@link ConstructionShortcutItem#canFitInsideContainerItems}). En créatif, l'écran d'inventaire n'écrit
 * jamais de raccourci ({@link #rejectCreativeSlot}) : ni clic molette, ni copie, ni barre sauvegardée ne le dupliquent, ni un
 * sac ou une boîte qui en contiendrait. La copie de bloc (clic molette) épargne les raccourcis tant qu'un emplacement de la barre
 * n'en est pas un ({@link #suitableHotbarSlot}, C17).
 *
 * <p>Seule la <b>création</b> exige un vrai outil de construction en survie. Un raccourci existant reste utilisable sans outil :
 * le tenir pour poser, le tourner, ou changer son bloc (clic sur la palette, pipette) en le tenant, c'est s'en servir.
 */
public final class ConstructionShortcuts {
	/** Emplacements de la barre d'action (0 à 8), les seuls où un raccourci existe. */
	public static final int SLOTS = Inventory.getSelectionSize();
	/** Débit des éditions par joueur : comme les éditions de points GPS personnels. */
	private static final RateLimiter EDITS = new RateLimiter(RateLimiter.Window.perSecond(8), RateLimiter.Window.perMinute(240));
	/** Message « trop rapide » : au plus un par seconde et par joueur, même sous un déluge de demandes. */
	private static final RateLimiter TOO_FAST_NOTICES = new RateLimiter(RateLimiter.Window.perSecond(1));
	/** Intervalle de purge des débits échus (ticks). */
	private static final int PURGE_TICKS = 1_200;
	/** Profondeur d'imbrication explorée (sac dans une boîte dans un sac…) pour retirer des raccourcis. */
	private static final int MAX_NESTING = 8;

	public static final String NEED_TOOL_KEY = "message.spacecraft.shortcut.need_tool";
	public static final String INVENTORY_FULL_KEY = "message.spacecraft.shortcut.inventory_full";
	public static final String TOO_FAST_KEY = "message.spacecraft.shortcut.too_fast";

	/** Issue d'une édition (tests). */
	public enum Outcome {
		DONE, UNCHANGED, INVALID, RATE_LIMITED, NEED_TOOL, INVENTORY_FULL
	}

	private ConstructionShortcuts() {
	}

	public static void register() {
		ServerPlayNetworking.registerGlobalReceiver(ConstructionShortcutPayload.TYPE, (payload, context) -> handle(context.player(), payload));
		// Début de tick : après les paquets du joueur, avant les entonnoirs et les convoyeurs qui videraient un conteneur.
		ServerTickEvents.START_SERVER_TICK.register(ConstructionShortcuts::tick);
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
			EDITS.clear();
			TOO_FAST_NOTICES.clear();
		});
	}

	public static boolean isShortcut(ItemStack stack) {
		return stack.is(ModItems.CONSTRUCTION_SHORTCUT);
	}

	/**
	 * Pile qu'un conteneur du monde accepte d'écrire : une pile vide à la place d'un raccourci (il est supprimé), la pile
	 * elle-même sinon. Appelé par les écritures des conteneurs de blocs (C16 et conteneurs du mod).
	 */
	public static ItemStack admit(ItemStack stack) {
		return isShortcut(stack) ? ItemStack.EMPTY : stack;
	}

	/** Raccourci neuf du bloc, orientation automatique (les touches de rotation la règlent ensuite, raccourci tenu). */
	public static ItemStack shortcut(Block block) {
		ItemStack stack = new ItemStack(ModItems.CONSTRUCTION_SHORTCUT);
		stack.set(ModDataComponents.CONSTRUCTION_SELECTION, new ConstructionSelection(BuiltInRegistries.BLOCK.getKey(block), Optional.empty()));
		return stack;
	}

	// --- Édition (payload) ----------------------------------------------------------------------------

	/**
	 * Édition demandée par la palette : débit, joueur, puis l'action ; les changements partent vers le client aussitôt. Retour au
	 * joueur : un clic si l'édition est faite, un son sourd si elle est refusée (avec son message : outil manquant, inventaire
	 * plein, trop rapide), rien si elle ne change rien.
	 */
	public static Outcome handle(ServerPlayer player, ConstructionShortcutPayload payload) {
		long now = player.level().getServer().getTickCount();
		if (!EDITS.tryAcquire(player.getUUID(), now)) {
			if (TOO_FAST_NOTICES.tryAcquire(player.getUUID(), now)) {
				player.sendOverlayMessage(Component.translatable(TOO_FAST_KEY));
				feedback(player, false);
			}
			return Outcome.RATE_LIMITED;
		}
		Outcome outcome = !mayEdit(player) ? Outcome.INVALID : switch (payload.action()) {
			case CREATE -> create(player, payload.slot(), payload.block());
			case MOVE -> move(player, payload.slot(), payload.target());
			case REMOVE -> remove(player, payload.slot());
		};
		if (outcome == Outcome.DONE) {
			sync(player);
			feedback(player, true);
		} else if (outcome != Outcome.UNCHANGED) {
			feedback(player, false);
		}
		return outcome;
	}

	/** Son d'interface pour ce seul joueur : clic (accepté) ou note grave (refusé). */
	private static void feedback(ServerPlayer player, boolean accepted) {
		Holder<SoundEvent> sound = accepted ? SESound.UI_CLICK.holder() : SoundEvents.NOTE_BLOCK_BASS;
		player.connection.send(new ClientboundSoundPacket(sound, SoundSource.UI, player.getX(), player.getEyeY(), player.getZ(),
			accepted ? SESound.UI_CLICK.volume() : 0.6F, accepted ? SESound.UI_CLICK.pitch() : 0.6F, player.getRandom().nextLong()));
	}

	/** Joueur vivant, hors spectateur, sans menu de conteneur ouvert (la palette est un écran client, sans menu). */
	static boolean mayEdit(ServerPlayer player) {
		return player.isAlive() && !player.isSpectator() && !player.hasDisconnected() && player.containerMenu == player.inventoryMenu;
	}

	/**
	 * Raccourci du bloc {@code blockId} (de la palette) dans l'emplacement {@code slot} de la barre. Même bloc qu'un raccourci déjà
	 * là : rien ne change (il garde son orientation). Un autre raccourci est remplacé ; un vrai objet est rangé dans l'inventaire
	 * principal (refus si plein).
	 */
	public static Outcome create(ServerPlayer player, int slot, Identifier blockId) {
		Block block = BuiltInRegistries.BLOCK.getOptional(blockId).map(BlockSuccessors::current).orElse(null);
		if (!Inventory.isHotbarSlot(slot) || block == null || !ConstructionDefinitions.isInPalette(block)) {
			return Outcome.INVALID;
		}
		if (!player.hasInfiniteMaterials() && !hasRealTool(player)) {
			player.sendOverlayMessage(Component.translatable(NEED_TOOL_KEY));
			return Outcome.NEED_TOOL;
		}
		Inventory inventory = player.getInventory();
		ItemStack current = inventory.getItem(slot);
		if (isShortcut(current) && ConstructionToolItem.selectedBlock(current) == block) {
			return Outcome.UNCHANGED;
		}
		if (!current.isEmpty() && !isShortcut(current) && !stash(player, slot)) {
			return Outcome.INVENTORY_FULL;
		}
		inventory.setItem(slot, shortcut(block));
		return Outcome.DONE;
	}

	/** Déplace le raccourci de {@code from} vers {@code to} : échange avec un raccourci, vrai objet rangé (refus si plein). */
	public static Outcome move(ServerPlayer player, int from, int to) {
		if (!Inventory.isHotbarSlot(from) || !Inventory.isHotbarSlot(to)) {
			return Outcome.INVALID;
		}
		Inventory inventory = player.getInventory();
		ItemStack moved = inventory.getItem(from);
		if (!isShortcut(moved)) {
			return Outcome.INVALID;
		}
		if (from == to) {
			return Outcome.UNCHANGED;
		}
		ItemStack target = inventory.getItem(to);
		if (!target.isEmpty() && !isShortcut(target)) {
			if (!stash(player, to)) {
				return Outcome.INVENTORY_FULL;
			}
			target = ItemStack.EMPTY;
		}
		inventory.setItem(to, moved);
		inventory.setItem(from, target);
		return Outcome.DONE;
	}

	/** Supprime le raccourci de l'emplacement (un vrai objet n'est jamais touché). */
	public static Outcome remove(ServerPlayer player, int slot) {
		if (!Inventory.isHotbarSlot(slot) || !isShortcut(player.getInventory().getItem(slot))) {
			return Outcome.INVALID;
		}
		player.getInventory().setItem(slot, ItemStack.EMPTY);
		return Outcome.DONE;
	}

	/** Un vrai outil de construction (pas un raccourci) quelque part dans l'inventaire, main secondaire comprise. */
	public static boolean hasRealTool(Player player) {
		return player.getInventory().contains(stack -> stack.is(ModItems.CONSTRUCTION_TOOL));
	}

	/**
	 * Range le vrai objet de l'emplacement dans l'inventaire principal (9 à 35) : le premier emplacement libre, sinon réparti sur
	 * les piles identiques entamées si elles peuvent tout prendre. Faux (message, rien ne bouge) si ni l'un ni l'autre.
	 */
	private static boolean stash(ServerPlayer player, int slot) {
		Inventory inventory = player.getInventory();
		ItemStack item = inventory.getItem(slot);
		for (int i = SLOTS; i < Inventory.INVENTORY_SIZE; i++) {
			if (inventory.getItem(i).isEmpty()) {
				inventory.setItem(i, item);
				inventory.setItem(slot, ItemStack.EMPTY);
				return true;
			}
		}
		int room = 0;
		for (int i = SLOTS; i < Inventory.INVENTORY_SIZE; i++) {
			room += roomFor(inventory, inventory.getItem(i), item);
		}
		if (room < item.getCount()) {
			player.sendOverlayMessage(Component.translatable(INVENTORY_FULL_KEY, item.getHoverName()));
			return false;
		}
		for (int i = SLOTS; i < Inventory.INVENTORY_SIZE && !item.isEmpty(); i++) {
			ItemStack target = inventory.getItem(i);
			int moved = Math.min(roomFor(inventory, target, item), item.getCount());
			if (moved > 0) {
				target.grow(moved);
				item.shrink(moved);
			}
		}
		inventory.setItem(slot, ItemStack.EMPTY);
		inventory.setChanged();
		return true;
	}

	/** Place qu'offre la pile {@code target} à {@code item} : même objet et mêmes composants, empilable, pas pleine. */
	private static int roomFor(Inventory inventory, ItemStack target, ItemStack item) {
		if (target.isEmpty() || !target.isStackable() || !ItemStack.isSameItemSameComponents(target, item)) {
			return 0;
		}
		return Math.max(0, inventory.getMaxStackSize(target) - target.getCount());
	}

	/**
	 * Copie de bloc (clic molette, C17 sur {@code Inventory#getSuitableHotbarSlot}) : vanilla y chasserait l'objet de l'emplacement
	 * choisi vers l'inventaire, donc supprimerait un raccourci. Tant qu'un emplacement de la barre n'est pas un raccourci, on
	 * prend le premier dans l'ordre vanilla (depuis l'emplacement sélectionné, un objet non enchanté d'abord) ; si tous en sont,
	 * le choix vanilla reste.
	 */
	public static int suitableHotbarSlot(Inventory inventory, int original) {
		if (!Inventory.isHotbarSlot(original) || !isShortcut(inventory.getItem(original))) {
			return original;
		}
		int selected = inventory.getSelectedSlot();
		int enchanted = -1;
		for (int i = 0; i < SLOTS; i++) {
			int index = (selected + i) % SLOTS;
			ItemStack stack = inventory.getItem(index);
			if (isShortcut(stack)) {
				continue;
			}
			if (!stack.isEnchanted()) {
				return index;
			}
			if (enchanted < 0) {
				enchanted = index;
			}
		}
		return enchanted >= 0 ? enchanted : original;
	}

	// --- Règle « jamais un vrai objet » --------------------------------------------------------------

	/**
	 * Supprime tout raccourci qui n'est pas dans la barre d'action du joueur, ou dont le bloc n'est plus valide (plus un bloc
	 * déclaré et visible : {@link ConstructionToolItem#selectedBlock} nul, bloc retiré du jeu ou devenu caché) : inventaire
	 * principal, armure, main secondaire, curseur et emplacements (hors inventaire du joueur) du menu d'inventaire et du menu
	 * ouvert. Vrai si quelque chose a changé ({@link #sweepAndSync} envoie alors les emplacements au client).
	 */
	public static boolean sweep(ServerPlayer player) {
		boolean changed = false;
		Inventory inventory = player.getInventory();
		for (int i = 0; i < inventory.getContainerSize(); i++) {
			ItemStack stack = inventory.getItem(i);
			if (isShortcut(stack) && (!Inventory.isHotbarSlot(i) || ConstructionToolItem.selectedBlock(stack) == null)) {
				inventory.setItem(i, ItemStack.EMPTY);
				changed = true;
			}
		}
		changed |= sweepMenu(player.inventoryMenu, inventory);
		if (player.containerMenu != player.inventoryMenu) {
			changed |= sweepMenu(player.containerMenu, inventory);
		}
		return changed;
	}

	/** {@link #sweep}, puis envoi des emplacements changés au client. */
	public static void sweepAndSync(ServerPlayer player) {
		if (sweep(player)) {
			sync(player);
		}
	}

	/** Curseur et emplacements d'un menu qui ne sont pas l'inventaire du joueur (conteneur, grille d'artisanat, résultat). */
	private static boolean sweepMenu(AbstractContainerMenu menu, Inventory inventory) {
		boolean changed = false;
		if (isShortcut(menu.getCarried())) {
			menu.setCarried(ItemStack.EMPTY);
			changed = true;
		}
		for (Slot slot : menu.slots) {
			if (slot.container != inventory && isShortcut(slot.getItem())) {
				slot.set(ItemStack.EMPTY);
				changed = true;
			}
		}
		return changed;
	}

	/** Vide les raccourcis d'un conteneur (pot décoré, étagère, inventaire d'une créature) ; vrai si quelque chose a changé. */
	private static boolean sweepContainer(Container container) {
		boolean changed = false;
		for (int i = 0; i < container.getContainerSize(); i++) {
			if (isShortcut(container.getItem(i))) {
				container.setItem(i, ItemStack.EMPTY);
				changed = true;
			}
		}
		if (changed) {
			container.setChanged();
		}
		return changed;
	}

	/**
	 * Après un clic droit sur un bloc (C3g) : un raccourci resté dans le conteneur du bloc visé y est supprimé, l'objet échangé garde
	 * sa place. Second filet : C16 refuse déjà son écriture ({@link #admit}). Puis {@link #sweepAndSync}.
	 */
	public static void afterBlockUse(ServerPlayer player, BlockPos pos) {
		ServerLevel level = player.level();
		if (level.isLoaded(pos) && level.getBlockEntity(pos) instanceof Container container) {
			sweepContainer(container);
		}
		sweepAndSync(player);
	}

	/**
	 * Après une interaction avec une entité (C3h) : un raccourci posé dans un cadre, donné à un allay ou à un porte-armure en est
	 * retiré (supprimé). Puis {@link #sweepAndSync}.
	 */
	public static void afterEntityInteraction(ServerPlayer player, @Nullable Entity entity) {
		if (entity instanceof ItemFrame frame && isShortcut(frame.getItem())) {
			frame.setItem(ItemStack.EMPTY);
		}
		if (entity instanceof LivingEntity living && !(entity instanceof Player)) {
			for (EquipmentSlot slot : EquipmentSlot.VALUES) {
				if (isShortcut(living.getItemBySlot(slot))) {
					living.setItemSlot(slot, ItemStack.EMPTY);
				}
			}
		}
		if (entity instanceof InventoryCarrier carrier) {
			sweepContainer(carrier.getInventory());
		}
		if (entity instanceof Container container) {
			sweepContainer(container);
		}
		sweepAndSync(player);
	}

	/**
	 * Écran d'inventaire créatif (C3f) : le client y écrit les emplacements lui-même. Il n'y écrit jamais de raccourci, sauf le
	 * renvoi identique de celui qu'a déjà l'emplacement de la barre : un raccourci pris au curseur, copié au clic molette ou chargé
	 * d'une barre sauvegardée est supprimé (emplacement vidé, client corrigé). Vrai si le paquet est traité ici (vanilla annulé).
	 */
	public static boolean rejectCreativeSlot(ServerPlayer player, int slotNum, ItemStack stack) {
		if (!player.hasInfiniteMaterials()) {
			return false;
		}
		boolean menuSlot = slotNum >= InventoryMenu.CRAFT_SLOT_START && slotNum <= InventoryMenu.SHIELD_SLOT;
		if (!isShortcut(stack)) {
			return rejectNestedShortcuts(player, slotNum, menuSlot, stack);
		}
		if (slotNum >= InventoryMenu.USE_ROW_SLOT_START && slotNum < InventoryMenu.USE_ROW_SLOT_END
			&& ItemStack.matches(player.getInventory().getItem(slotNum - InventoryMenu.USE_ROW_SLOT_START), stack)) {
			return false;
		}
		if (menuSlot) {
			player.inventoryMenu.getSlot(slotNum).setByPlayer(ItemStack.EMPTY);
			// Le client croit l'emplacement occupé par le raccourci : la différence part au prochain envoi.
			player.inventoryMenu.setRemoteSlot(slotNum, stack);
			player.inventoryMenu.broadcastChanges();
		}
		return true;
	}

	/**
	 * Sac, boîte de Shulker ou conteneur porté (composants {@code bundle_contents}, {@code container}) qui contient des raccourcis :
	 * ils en sont retirés. Dans un emplacement, la pile nettoyée est écrite ici et le client corrigé (vrai : vanilla annulé) ;
	 * lâchée, la pile du paquet est nettoyée sur place et vanilla la lâche (faux).
	 */
	private static boolean rejectNestedShortcuts(ServerPlayer player, int slotNum, boolean menuSlot, ItemStack stack) {
		ItemStack cleaned = withoutNestedShortcuts(stack, 0);
		if (cleaned == stack) {
			return false;
		}
		if (menuSlot && stack.getCount() <= stack.getMaxStackSize()) {
			player.inventoryMenu.getSlot(slotNum).setByPlayer(cleaned);
			player.inventoryMenu.setRemoteSlot(slotNum, stack);
			player.inventoryMenu.broadcastChanges();
			return true;
		}
		stack.set(DataComponents.BUNDLE_CONTENTS, cleaned.get(DataComponents.BUNDLE_CONTENTS));
		stack.set(DataComponents.CONTAINER, cleaned.get(DataComponents.CONTAINER));
		return false;
	}

	/** Copie de la pile sans aucun raccourci imbriqué (sac, conteneur porté, récursivement), ou la pile elle-même s'il n'y en a pas. */
	public static ItemStack withoutNestedShortcuts(ItemStack stack, int depth) {
		if (depth > MAX_NESTING || stack.isEmpty()) {
			return stack;
		}
		ItemStack result = stack;
		BundleContents bundle = stack.get(DataComponents.BUNDLE_CONTENTS);
		if (bundle != null) {
			List<ItemStackTemplate> kept = new ArrayList<>();
			boolean changed = false;
			for (ItemStackTemplate template : bundle.items()) {
				ItemStack inner = template.create();
				if (isShortcut(inner)) {
					changed = true;
					continue;
				}
				ItemStack cleaned = withoutNestedShortcuts(inner, depth + 1);
				changed |= cleaned != inner;
				kept.add(ItemStackTemplate.fromNonEmptyStack(cleaned));
			}
			if (changed) {
				result = result.copy();
				result.set(DataComponents.BUNDLE_CONTENTS, new BundleContents(kept));
			}
		}
		ItemContainerContents container = stack.get(DataComponents.CONTAINER);
		if (container != null) {
			NonNullList<ItemStack> items = NonNullList.withSize(256, ItemStack.EMPTY);
			container.copyInto(items);
			boolean changed = false;
			for (int i = 0; i < items.size(); i++) {
				ItemStack inner = items.get(i);
				if (isShortcut(inner)) {
					items.set(i, ItemStack.EMPTY);
					changed = true;
				} else if (!inner.isEmpty()) {
					ItemStack cleaned = withoutNestedShortcuts(inner, depth + 1);
					if (cleaned != inner) {
						items.set(i, cleaned);
						changed = true;
					}
				}
			}
			if (changed) {
				result = result == stack ? result.copy() : result;
				result.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(items));
			}
		}
		return result;
	}

	private static void sync(ServerPlayer player) {
		player.containerMenu.broadcastChanges();
		if (player.containerMenu != player.inventoryMenu) {
			player.inventoryMenu.broadcastChanges();
		}
	}

	private static void tick(MinecraftServer server) {
		for (ServerPlayer player : server.getPlayerList().getPlayers()) {
			sweepAndSync(player);
		}
		if (server.getTickCount() % PURGE_TICKS == 0) {
			EDITS.purgeExpired(server.getTickCount());
			TOO_FAST_NOTICES.purgeExpired(server.getTickCount());
		}
	}

	/** Remet à zéro les débits (tests). */
	public static void resetRateLimits() {
		EDITS.clear();
		TOO_FAST_NOTICES.clear();
	}
}
