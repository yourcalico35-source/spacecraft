package com.spacecraft.content.menu;

import com.spacecraft.content.blockentity.life.MedicalRoomBlockEntity;
import com.spacecraft.registry.ModMenus;
import com.spacecraft.survival.respawn.RespawnService;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/**
 * Menu de la salle médicale (sans emplacements) : tant qu'il est ouvert à portée, le joueur est soigné. Données propres
 * à son joueur (portée, lien), gaz du réseau, et le bouton « Définir comme point de réapparition »
 * ({@code clickMenuButton}, paquet vanilla).
 */
public class MedicalRoomMenu extends SEMenu {
	public static final int DATA_SATISFACTION = 0;
	public static final int DATA_FLAGS = 1;
	/** Gaz disponible sur le réseau : O2 puis H2, deux emplacements chacun ({@link MenuValues}). */
	public static final int DATA_GAS = 2;
	public static final int DATA_COUNT = DATA_GAS + 4;

	public static final int FLAG_TREATING = 1;
	public static final int FLAG_TOO_FAR = 2;
	public static final int FLAG_LINKED = 4;
	/** La grille a de l'énergie ; ne dit rien de la salle elle-même ({@link #FLAG_WORKING}). */
	public static final int FLAG_POWERED = 8;
	public static final int FLAG_NO_ROOM = 16;
	/** En marche et en état ({@code SEBlockEntity#isWorking}) : sinon, ni soin ni changement de tenue, même alimentée. */
	public static final int FLAG_WORKING = 32;

	public static final int BUTTON_SET_RESPAWN = 0;

	private final ContainerData data;
	private final @Nullable MedicalRoomBlockEntity room;

	/** Constructeur client. */
	public MedicalRoomMenu(int containerId, Inventory inventory) {
		this(containerId, inventory, new SimpleContainerData(DATA_COUNT), null);
	}

	public MedicalRoomMenu(int containerId, Inventory inventory, ContainerData data, @Nullable MedicalRoomBlockEntity room) {
		super(ModMenus.MEDICAL_ROOM, containerId, inventory, room);
		checkContainerDataCount(data, DATA_COUNT);
		this.data = data;
		this.room = room;
		addDataSlots(data);
	}

	@Override
	public boolean clickMenuButton(Player player, int buttonId) {
		if (buttonId == BUTTON_SET_RESPAWN && room != null && player instanceof ServerPlayer serverPlayer) {
			Component result = RespawnService.link(serverPlayer, room);
			serverPlayer.sendSystemMessage(result);
			return true;
		}
		return false;
	}

	@Override
	public ItemStack quickMoveStack(Player player, int slotIndex) {
		return ItemStack.EMPTY;
	}

	public double satisfaction() {
		return data.get(DATA_SATISFACTION) / 1000.0;
	}

	public boolean has(int flag) {
		return (data.get(DATA_FLAGS) & flag) != 0;
	}

	/** Gaz disponible sur le réseau (L) : 0 = O2, 1 = H2. */
	public int gas(int index) {
		return MenuValues.join(data.get(DATA_GAS + index * 2), data.get(DATA_GAS + index * 2 + 1));
	}
}
