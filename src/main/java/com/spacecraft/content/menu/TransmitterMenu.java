package com.spacecraft.content.menu;

import com.spacecraft.content.blockentity.comms.TransmitterBlockEntity;
import com.spacecraft.gps.GpsNames;
import com.spacecraft.gps.TransmitterKind;
import com.spacecraft.registry.ModMenus;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.ContainerData;
import net.minecraft.world.inventory.SimpleContainerData;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/**
 * Menu d'un émetteur GPS (sans emplacements, P6B_DESIGN §7) : type, nom courant et « à bord » à l'ouverture
 * ({@link Opening}, menu étendu Fabric) ; portée (m), marche, état actif et puissance demandée (0,1 kW) en données. Les
 * réglages repartent par {@code TransmitterConfigPayload}, validé côté serveur (menu ouvert et valide, débit, bornes).
 */
public class TransmitterMenu extends SEMenu {
	public static final int DATA_RANGE = 0;
	public static final int DATA_ENABLED = 1;
	public static final int DATA_ACTIVE = 2;
	public static final int DATA_DEMAND = 3;
	public static final int DATA_COUNT = 4;

	/** Données d'ouverture : type d'émetteur, nom affiché (émetteur, ou vaisseau à bord), à bord. */
	public record Opening(TransmitterKind kind, String name, boolean onShip) {
		public static final StreamCodec<RegistryFriendlyByteBuf, Opening> STREAM_CODEC = StreamCodec.composite(
			ByteBufCodecs.VAR_INT.map(TransmitterKind::byOrdinal, TransmitterKind::ordinal), Opening::kind,
			ByteBufCodecs.stringUtf8(GpsNames.MAX_LENGTH * 2).map(GpsNames::sanitize, name -> name), Opening::name,
			ByteBufCodecs.BOOL, Opening::onShip,
			Opening::new);
	}

	private final ContainerData data;
	private final Opening opening;
	private final @Nullable TransmitterBlockEntity transmitter;

	/** Constructeur client (menu étendu). */
	public TransmitterMenu(int containerId, Inventory inventory, Opening opening) {
		this(containerId, inventory, opening, new SimpleContainerData(DATA_COUNT), null);
	}

	public TransmitterMenu(int containerId, Inventory inventory, Opening opening, ContainerData data, @Nullable TransmitterBlockEntity transmitter) {
		super(ModMenus.TRANSMITTER, containerId, inventory, transmitter);
		checkContainerDataCount(data, DATA_COUNT);
		this.data = data;
		this.opening = opening;
		this.transmitter = transmitter;
		addDataSlots(data);
	}

	/** Serveur : block entity configurée par le payload, null côté client. */
	public @Nullable TransmitterBlockEntity transmitter() {
		return transmitter;
	}

	public Opening opening() {
		return opening;
	}

	public int range() {
		return data.get(DATA_RANGE);
	}

	public boolean enabled() {
		return data.get(DATA_ENABLED) != 0;
	}

	public boolean active() {
		return data.get(DATA_ACTIVE) != 0;
	}

	public double demandMW() {
		return data.get(DATA_DEMAND) / 10000.0;
	}

	@Override
	public ItemStack quickMoveStack(Player player, int slotIndex) {
		return ItemStack.EMPTY;
	}
}
