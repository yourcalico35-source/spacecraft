package com.spacecraft.client.construction;

import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.projection.ProjectionTargeting;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.ShipTargeting;
import com.spacecraft.content.block.OrientedBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.item.ConstructionSelection;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.content.item.HandToolItem;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.core.definition.BlockSuccessors;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.network.payload.ConstructionInfoPayload;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.network.payload.ConstructionShortcutPayload;
import com.spacecraft.network.payload.ToolTargetPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRaycast;
import java.util.Optional;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Client des outils de construction (P4_DESIGN §6.2, §8) : à chaque fin de tick, si un outil est tenu, annonce au serveur
 * le bloc visé ({@link ToolTargetPayload}) quand il change, puis toutes les {@value #REFRESH_TICKS} ticks (date de pose
 * des vaisseaux tenue à jour) ; {@link ToolTarget#NONE} une fois l'outil rangé. Touche G (palette) et touches de rotation à la
 * Space Engineers ({@link ConstructionRotation}) avec l'outil de construction en main. Garde la dernière sélection envoyée « en
 * attente » ({@link #effectiveSelection}). Branche aussi les points d'accroche client des objets (palette, effets).
 */
public final class ConstructionClient {
	/** Intervalle de rafraîchissement de la cible annoncée (ticks), sous le délai de péremption du serveur. */
	static final int REFRESH_TICKS = 5;

	/** Bloc visé : vaisseau (null : monde), position (locale ou monde), face et point d'impact dans le même repère. */
	public record Aim(@Nullable ShipEntity ship, BlockPos pos, Direction face, Vec3 hit, BlockState state) {
		/** Clé du détail de construction ({@link ConstructionInfoPayload}). */
		public int shipId() {
			return ship == null ? ConstructionInfoPayload.WORLD : ship.getId();
		}
	}

	private static @Nullable ToolTarget lastSent;
	private static int sinceSent;
	/** Délai (ticks) au-delà duquel une sélection envoyée sans retour du serveur est oubliée (refusée). */
	private static final int PENDING_TICKS = 20;

	/**
	 * Sélection envoyée au serveur et pas encore revenue sur l'objet (corrections après revue, point 5) : deux quarts de tour rapides
	 * partent de la dernière orientation demandée, pas de celle d'avant (qui ferait perdre un quart de tour), et l'aperçu la montre
	 * sans attendre le serveur. Liée à l'emplacement de la barre rapide d'où elle est partie (plusieurs outils servent de favoris).
	 */
	private record PendingSelection(Block block, Optional<Direction> facing, Optional<ShapeOrientation> orientation, int slot, int expiresAt) {
	}

	private static @Nullable PendingSelection pending;
	private static int clientTicks;

	private ConstructionClient() {
	}

	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(ConstructionInfoPayload.TYPE, (payload, context) -> ClientConstructionInfo.accept(payload));
		ClientTickEvents.END_CLIENT_TICK.register(ConstructionClient::tick);
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(ConstructionClient::reset));
		HandToolItem.clientEffects = ToolEffects::tick;
		ConstructionToolItem.openPalette = hand -> Minecraft.getInstance().gui.setScreen(new ConstructionPaletteScreen(hand));
	}

	private static void reset() {
		lastSent = null;
		sinceSent = 0;
		pending = null;
		ConstructionRotation.reset();
		ClientConstructionInfo.clear();
	}

	/** Bloc visé : bloc de vaisseau (plus proche que le monde, {@link ShipTargeting}), sinon bloc du monde, sinon null. */
	public static @Nullable Aim aim(Minecraft minecraft) {
		if (minecraft.level == null) {
			return null;
		}
		ShipRaycast.Hit hit = ShipTargeting.current();
		if (hit != null) {
			return new Aim(hit.ship(), hit.localPos(), hit.face(), hit.localLocation(), hit.ship().getBlockState(hit.localPos()));
		}
		if (minecraft.hitResult instanceof BlockHitResult block && block.getType() == HitResult.Type.BLOCK) {
			return new Aim(null, block.getBlockPos(), block.getDirection(), block.getLocation(), minecraft.level.getBlockState(block.getBlockPos()));
		}
		return null;
	}

	private static void tick(Minecraft minecraft) {
		LocalPlayer player = minecraft.player;
		if (player == null || minecraft.level == null) {
			return;
		}
		ItemStack held = player.getMainHandItem();
		boolean constructionTool = held.getItem() instanceof ConstructionToolItem;
		clientTicks++;
		forgetSyncedPending(held);
		while (ModKeyMappings.CONSTRUCTION_PALETTE.consumeClick()) {
			if (constructionTool && minecraft.gui.screen() == null) {
				minecraft.gui.setScreen(new ConstructionPaletteScreen(InteractionHand.MAIN_HAND));
			}
		}
		ConstructionRotation.tick(minecraft, held, constructionTool && minecraft.gui.screen() == null);
		if (!(held.getItem() instanceof HandToolItem) && !constructionTool) {
			if (lastSent != null && !(lastSent instanceof ToolTarget.None)) {
				send(ToolTarget.NONE);
			}
			return;
		}
		boolean worldOnly = held.getItem() instanceof HandToolItem tool && tool.worldOnly();
		ToolTarget target = target(minecraft, worldOnly);
		sinceSent++;
		if (lastSent == null || !sameBlock(target, lastSent) || sinceSent >= REFRESH_TICKS) {
			send(target);
		}
	}

	/**
	 * Cible à annoncer ; la foreuse n'annonce jamais de bloc de vaisseau (une coque visée cache le monde). Soudeuse : une case
	 * projetée posable plus proche que le bloc visé est annoncée à sa place (P9, lot 5, {@link ProjectionTargeting}).
	 */
	static ToolTarget target(Minecraft minecraft, boolean worldOnly) {
		ToolTarget projected = worldOnly ? null : ProjectionTargeting.target(minecraft);
		if (projected != null) {
			return projected;
		}
		Aim aim = aim(minecraft);
		if (aim == null) {
			return ToolTarget.NONE;
		}
		if (aim.ship() == null) {
			return new ToolTarget.World(aim.pos(), aim.face(), aim.hit());
		}
		if (worldOnly) {
			return ToolTarget.NONE;
		}
		// Pose vue : interpolée, ou prédite pour le vaisseau piloté (tick serveur courant estimé, P8 E5).
		double poseTick = aim.ship().getClientExtension() instanceof ClientShipState state ? state.interactionPoseTick() : 0.0;
		return new ToolTarget.Ship(aim.ship().getId(), Double.isFinite(poseTick) ? poseTick : 0.0, aim.pos(), aim.face(), aim.hit());
	}

	private static boolean sameBlock(ToolTarget a, ToolTarget b) {
		return switch (a) {
			case ToolTarget.None none -> b instanceof ToolTarget.None;
			case ToolTarget.World world -> b instanceof ToolTarget.World other && world.pos().equals(other.pos()) && world.face() == other.face();
			case ToolTarget.Ship ship -> b instanceof ToolTarget.Ship other && ship.shipId() == other.shipId() && ship.local().equals(other.local())
				&& ship.face() == other.face();
		};
	}

	private static void send(ToolTarget target) {
		if (ClientPlayNetworking.canSend(ToolTargetPayload.TYPE)) {
			ClientPlayNetworking.send(new ToolTargetPayload(target));
		}
		lastSent = target;
		sinceSent = 0;
	}

	/**
	 * Pipette à bord : demande la sélection de ce bloc (validée par le serveur), en gardant l'orientation si possible ; un bloc
	 * orientable (forme d'armure, bloc à face et roulis…) copie son orientation. Un bloc caché (tête d'articulation) n'est pas
	 * sélectionnable.
	 */
	public static void pick(BlockState aimed) {
		// Rideau d'une porte de hangar (caché) : la pipette sélectionne sa porte, même orientation.
		BlockState state = ConstructionToolItem.pickedState(aimed);
		Block block = state.getBlock();
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.player == null || !ConstructionDefinitions.isDeclared(block) || ConstructionDefinitions.isHidden(block)) {
			return;
		}
		if (BlockSuccessors.current(block) != block) {
			// Ancien bloc remplacé : son successeur, en pose automatique (même règle au serveur).
			select(InteractionHand.MAIN_HAND, BlockSuccessors.current(block), Optional.empty());
			return;
		}
		if (block instanceof OrientedBlock oriented) {
			select(InteractionHand.MAIN_HAND, block, Optional.empty(), Optional.of(oriented.orientationOf(state)));
			return;
		}
		// Bloc sans orientation parmi les 24 : orientation imposée gardée si elle lui est permise (ConstructionToolItem#carried).
		ConstructionSelection carried = ConstructionToolItem.carried(effectiveSelection(minecraft.player.getMainHandItem()), block);
		select(InteractionHand.MAIN_HAND, block, carried.facing(), carried.orientation());
	}

	/** Envoie une nouvelle sélection pour l'outil tenu dans {@code hand}. */
	public static void select(InteractionHand hand, Block block, Optional<Direction> facing) {
		select(hand, block, facing, Optional.empty());
	}

	/** Envoie une nouvelle sélection, avec l'orientation imposée d'une forme d'armure ({@code empty} : pose automatique). */
	public static void select(InteractionHand hand, Block block, Optional<Direction> facing, Optional<ShapeOrientation> orientation) {
		LocalPlayer player = Minecraft.getInstance().player;
		if (hand == InteractionHand.MAIN_HAND && player != null) {
			pending = new PendingSelection(block, facing, orientation, player.getInventory().getSelectedSlot(), clientTicks + PENDING_TICKS);
		}
		if (ClientPlayNetworking.canSend(ConstructionSelectPayload.TYPE)) {
			ClientPlayNetworking.send(new ConstructionSelectPayload(hand, BuiltInRegistries.BLOCK.getKey(block),
				facing.map(direction -> (byte) direction.ordinal()).orElse(ConstructionSelectPayload.AUTO),
				orientation.map(value -> (byte) value.ordinal()).orElse(ConstructionSelectPayload.AUTO)));
		}
	}

	/**
	 * Envoie une édition des raccourcis de la barre d'action (palette G) ; le serveur valide et renvoie les emplacements. Une
	 * édition qui touche l'emplacement d'une sélection en attente l'oublie : l'objet de cet emplacement va changer, l'aperçu et
	 * les touches de rotation ne doivent pas repartir de l'ancienne sélection.
	 */
	public static void sendShortcut(ConstructionShortcutPayload payload) {
		PendingSelection waiting = pending;
		if (waiting != null && (payload.slot() == waiting.slot() || payload.action() == ConstructionShortcutPayload.Action.MOVE
			&& payload.target() == waiting.slot())) {
			pending = null;
		}
		if (ClientPlayNetworking.canSend(ConstructionShortcutPayload.TYPE)) {
			ClientPlayNetworking.send(payload);
		}
	}

	/** Sélection en attente pour cet emplacement de la barre (tests client). */
	public static boolean hasPendingSelection(int slot) {
		PendingSelection waiting = pending;
		return waiting != null && waiting.slot() == slot && clientTicks <= waiting.expiresAt();
	}

	/**
	 * Sélection de l'outil tenu en main telle qu'elle sera : la dernière envoyée au serveur s'il ne l'a pas encore rendue (au plus
	 * {@value #PENDING_TICKS} ticks, même emplacement de la barre rapide), sinon celle de l'objet. L'aperçu, le HUD et les touches de
	 * rotation partent d'elle.
	 */
	public static @Nullable ConstructionSelection effectiveSelection(ItemStack held) {
		ConstructionSelection selection = ConstructionToolItem.selection(held);
		PendingSelection waiting = pending;
		LocalPlayer player = Minecraft.getInstance().player;
		if (waiting == null || player == null || !(held.getItem() instanceof ConstructionToolItem) || clientTicks > waiting.expiresAt()
			|| player.getInventory().getSelectedSlot() != waiting.slot() || held != player.getMainHandItem()) {
			return selection;
		}
		return new ConstructionSelection(BuiltInRegistries.BLOCK.getKey(waiting.block()), waiting.facing(), waiting.orientation());
	}

	/** Oublie la sélection en attente une fois revenue du serveur (objet à jour), périmée, ou si l'outil n'est plus en main. */
	private static void forgetSyncedPending(ItemStack held) {
		PendingSelection current = pending;
		if (current == null) {
			return;
		}
		ConstructionSelection selection = held.getItem() instanceof ConstructionToolItem ? ConstructionToolItem.selection(held) : null;
		boolean synced = selection != null && selection.block().equals(BuiltInRegistries.BLOCK.getKey(current.block()))
			&& selection.facing().equals(current.facing()) && selection.orientation().equals(current.orientation());
		if (synced || clientTicks > current.expiresAt() || !(held.getItem() instanceof ConstructionToolItem)) {
			pending = null;
		}
	}
}
