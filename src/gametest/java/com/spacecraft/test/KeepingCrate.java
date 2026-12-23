package com.spacecraft.test;

import com.mojang.serialization.MapCodec;
import net.fabricmc.fabric.api.object.builder.v1.block.entity.FabricBlockEntityTypeBuilder;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.Container;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.block.BaseEntityBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;

/**
 * Caisses d'un « autre mod », pour les foreuses (revues du chantier des foreuses, I1, I-b et M-a) : block entity conteneur de
 * {@value #SIZE} emplacements, d'un type hors des espaces de noms {@code minecraft} et {@code spacecraft}, dont la table de butin
 * ({@code data/spacecraft-test/loot_table/blocks/*_crate.json}) recopie l'inventaire dans l'objet rendu (un tonneau) par
 * {@code copy_custom_data} depuis la block entity. Trois blocs, une seule block entity ({@link Behavior}) :
 * <ul>
 *   <li>{@link #block} ({@code keeping_crate}) : ne lâche rien à son retrait ({@code preRemoveSideEffects} vide, comme la boîte de
 *       Shulker) : tout le contenu sort par le butin ;</li>
 *   <li>{@link #spilling} ({@code spilling_crate}) : lâche aussi son contenu au retrait ({@code preRemoveSideEffects} par défaut
 *       d'un conteneur) : recopié ET lâché, le contenu ne doit sortir qu'une fois ;</li>
 *   <li>{@link #replacing} ({@code replacing_crate}) : comme la première, mais son retrait pose de la pierre taillée à sa place
 *       ({@code affectNeighborsAfterRemoval}) : {@code Level#removeBlock} répond faux alors que la caisse est partie.</li>
 * </ul>
 * Sans objet à elles, hors des onglets, dureté d'un tonneau. Enregistrées par {@link SpaceCraftTestMod} (empreinte de
 * compatibilité inchangée : seul l'espace de noms {@code spacecraft} y entre).
 */
public final class KeepingCrate {
	public static final Identifier ID = Identifier.fromNamespaceAndPath("spacecraft-test", "keeping_crate");
	public static final Identifier SPILLING_ID = Identifier.fromNamespaceAndPath("spacecraft-test", "spilling_crate");
	public static final Identifier REPLACING_ID = Identifier.fromNamespaceAndPath("spacecraft-test", "replacing_crate");
	static final int SIZE = 9;
	public static Block block;
	public static Block spilling;
	public static Block replacing;
	public static BlockEntityType<Entity> type;

	private KeepingCrate() {
	}

	/** Comportement d'une caisse à son retrait. */
	public enum Behavior {
		/** Rien au sol : le butin emporte le contenu. */
		KEEPING,
		/** Contenu lâché au sol au retrait, et recopié par le butin. */
		SPILLING,
		/** Rien au sol, et de la pierre taillée posée à sa place après le retrait. */
		REPLACING
	}

	static void register() {
		block = registerBlock(ID, Behavior.KEEPING);
		spilling = registerBlock(SPILLING_ID, Behavior.SPILLING);
		replacing = registerBlock(REPLACING_ID, Behavior.REPLACING);
		type = Registry.register(BuiltInRegistries.BLOCK_ENTITY_TYPE, ID, FabricBlockEntityTypeBuilder.create(Entity::new, block, spilling, replacing).build());
	}

	private static Block registerBlock(Identifier id, Behavior behavior) {
		ResourceKey<Block> key = ResourceKey.create(Registries.BLOCK, id);
		return Registry.register(BuiltInRegistries.BLOCK, key, new CrateBlock(BlockBehaviour.Properties.of().strength(2.5F).setId(key), behavior));
	}

	/**
	 * Nombre d'objets {@code item} dans ces piles, y compris ceux qu'une pile garde dans ses données propres (liste {@code Items}
	 * de {@code custom_data}, comme le tonneau rendu par la caisse).
	 */
	public static int count(Iterable<ItemStack> stacks, Item item) {
		String id = BuiltInRegistries.ITEM.getKey(item).toString();
		int total = 0;
		for (ItemStack stack : stacks) {
			if (stack.isEmpty()) {
				continue;
			}
			if (stack.is(item)) {
				total += stack.getCount();
			}
			CustomData data = stack.get(DataComponents.CUSTOM_DATA);
			if (data != null) {
				for (Tag entry : data.copyTag().getListOrEmpty("Items")) {
					if (entry instanceof CompoundTag tag && tag.getStringOr("id", "").equals(id)) {
						total += tag.getIntOr("count", 1) * stack.getCount();
					}
				}
			}
		}
		return total;
	}

	/** Bloc d'une caisse. */
	public static final class CrateBlock extends BaseEntityBlock {
		private final Behavior behavior;
		private final MapCodec<CrateBlock> codec;

		CrateBlock(Properties properties, Behavior behavior) {
			super(properties);
			this.behavior = behavior;
			this.codec = simpleCodec(copy -> new CrateBlock(copy, behavior));
		}

		@Override
		protected MapCodec<? extends BaseEntityBlock> codec() {
			return codec;
		}

		@Override
		public BlockEntity newBlockEntity(BlockPos pos, BlockState state) {
			return new Entity(pos, state);
		}

		/** Caisse qui se remplace : pierre taillée posée à sa place, après le retrait de sa block entity. */
		@Override
		protected void affectNeighborsAfterRemoval(BlockState state, ServerLevel level, BlockPos pos, boolean movedByPiston) {
			super.affectNeighborsAfterRemoval(state, level, pos, movedByPiston);
			if (behavior == Behavior.REPLACING && level.getBlockState(pos).isAir()) {
				level.setBlock(pos, Blocks.COBBLESTONE.defaultBlockState(), Block.UPDATE_ALL);
			}
		}
	}

	/** Contenu de la caisse : emplacements fixes, enregistrés sous {@code Items} (recopiés par la table de butin). */
	public static final class Entity extends BlockEntity implements Container {
		private final NonNullList<ItemStack> items = NonNullList.withSize(SIZE, ItemStack.EMPTY);

		public Entity(BlockPos pos, BlockState state) {
			super(type, pos, state);
		}

		@Override
		protected void loadAdditional(ValueInput input) {
			super.loadAdditional(input);
			items.clear();
			ContainerHelper.loadAllItems(input, items);
		}

		@Override
		protected void saveAdditional(ValueOutput output) {
			super.saveAdditional(output);
			ContainerHelper.saveAllItems(output, items);
		}

		/**
		 * Retrait : la caisse qui déborde lâche son contenu au sol (comportement par défaut d'un conteneur) ; les autres, rien (le
		 * butin emporte le contenu, comme une boîte de Shulker).
		 */
		@Override
		public void preRemoveSideEffects(BlockPos pos, BlockState state) {
			if (state.getBlock() instanceof CrateBlock crate && crate.behavior == Behavior.SPILLING) {
				super.preRemoveSideEffects(pos, state);
			}
		}

		@Override
		public int getContainerSize() {
			return SIZE;
		}

		@Override
		public boolean isEmpty() {
			return items.stream().allMatch(ItemStack::isEmpty);
		}

		@Override
		public ItemStack getItem(int slot) {
			return items.get(slot);
		}

		@Override
		public ItemStack removeItem(int slot, int count) {
			ItemStack removed = ContainerHelper.removeItem(items, slot, count);
			if (!removed.isEmpty()) {
				setChanged();
			}
			return removed;
		}

		@Override
		public ItemStack removeItemNoUpdate(int slot) {
			return ContainerHelper.takeItem(items, slot);
		}

		@Override
		public void setItem(int slot, ItemStack stack) {
			items.set(slot, stack);
			setChanged();
		}

		@Override
		public boolean stillValid(Player player) {
			return Container.stillValidBlockEntity(this, player);
		}

		@Override
		public void clearContent() {
			items.clear();
		}
	}
}
