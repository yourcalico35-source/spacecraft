package com.spacecraft.content.menu;

import com.spacecraft.content.blockentity.life.GravityGeneratorBlockEntity;
import com.spacecraft.registry.ModMenus;
import net.minecraft.core.BlockPos;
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
 * Menu du générateur de gravité (sans emplacements, P6B_DESIGN §6.4) : dimensions du champ, intensité (centièmes de g),
 * puissance demandée en marche (0,1 kW), état, et « à bord ». Boutons (paquet vanilla, validé par {@code stillValid}) :
 * {@value #BUTTON_TOGGLE} marche/arrêt, 1 à 6 demi-côtés ±1, 7 et 8 intensité ±0,05 ; bornes appliquées par la block
 * entity.
 */
public class GravityGeneratorMenu extends SEMenu {
	public static final int DATA_HX = 0;
	public static final int DATA_HY = 1;
	public static final int DATA_HZ = 2;
	public static final int DATA_STRENGTH = 3;
	public static final int DATA_DEMAND = 4;
	public static final int DATA_STATUS = 5;
	public static final int DATA_ON_SHIP = 6;
	public static final int DATA_COUNT = 7;

	public static final int BUTTON_TOGGLE = 0;
	/** Plus grand identifiant de bouton accepté. */
	public static final int BUTTON_MAX = 8;

	/**
	 * Données d'ouverture (menu étendu Fabric) : où est le générateur, pour l'aperçu de son champ côté client.
	 *
	 * @param shipId vaisseau porteur (identifiant d'entité), −1 dans le monde
	 * @param pos    position de grille (monde, ou locale à bord)
	 */
	public record Target(int shipId, BlockPos pos) {
		public static final StreamCodec<RegistryFriendlyByteBuf, Target> STREAM_CODEC = StreamCodec.composite(
			ByteBufCodecs.VAR_INT, Target::shipId,
			BlockPos.STREAM_CODEC, Target::pos,
			Target::new);
	}

	private final ContainerData data;
	private final Target target;
	private final @Nullable GravityGeneratorBlockEntity generator;

	/** Constructeur client (menu étendu). */
	public GravityGeneratorMenu(int containerId, Inventory inventory, Target target) {
		this(containerId, inventory, target, new SimpleContainerData(DATA_COUNT), null);
	}

	public GravityGeneratorMenu(int containerId, Inventory inventory, Target target, ContainerData data, @Nullable GravityGeneratorBlockEntity generator) {
		super(ModMenus.GRAVITY_GENERATOR, containerId, inventory, generator);
		checkContainerDataCount(data, DATA_COUNT);
		this.data = data;
		this.target = target;
		this.generator = generator;
		addDataSlots(data);
	}

	public Target target() {
		return target;
	}

	@Override
	public boolean clickMenuButton(Player player, int buttonId) {
		return generator != null && buttonId >= 0 && buttonId <= BUTTON_MAX && generator.applyButton(buttonId);
	}

	@Override
	public ItemStack quickMoveStack(Player player, int slotIndex) {
		return ItemStack.EMPTY;
	}

	public int halfX() {
		return data.get(DATA_HX);
	}

	public int halfY() {
		return data.get(DATA_HY);
	}

	public int halfZ() {
		return data.get(DATA_HZ);
	}

	/** Intensité (g). */
	public float strength() {
		return data.get(DATA_STRENGTH) / 100.0F;
	}

	/** Puissance demandée en marche (MW). */
	public double demandMW() {
		return data.get(DATA_DEMAND) / 10000.0;
	}

	public GravityGeneratorBlockEntity.Status status() {
		return GravityGeneratorBlockEntity.Status.byOrdinal(data.get(DATA_STATUS));
	}

	public boolean onShip() {
		return data.get(DATA_ON_SHIP) != 0;
	}
}
