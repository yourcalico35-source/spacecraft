package com.spacecraft.test;

import com.spacecraft.registry.ModEntities;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.bee.Bee;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.Bees;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DispenserBlock;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.block.entity.BeehiveBlockEntity;
import net.minecraft.world.level.block.entity.CommandBlockEntity;
import net.minecraft.world.level.block.entity.DispenserBlockEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Vaisseaux de contenu fabriqué (audit de sécurité de la 0.3.0) : aucun vaisseau, missile ni monture de siège ne naît d'un objet, d'un
 * distributeur ni d'un générateur de monstres, avec ou sans données ({@code ModEntities#refusesSpawn}), et une ruche n'en lit aucun
 * ({@code BeehiveOccupantMixin}) ; les créations du mod et les
 * œufs ordinaires ne changent pas. Et un vaisseau qui porterait des données réservées aux opérateurs ne les rend au monde que par la
 * main de l'un d'eux ({@code ShipDisassembler#loadBlockEntity}).
 */
public class ForgedEntityGameTests {
	private static final List<EntityType<?>> OWN_TYPES = List.of(ModEntities.SHIP, ModEntities.MISSILE, ModEntities.WORLD_SEAT);

	/** Entités présentes dans la zone du test (élargie de 6 blocs) dont le type est dans {@code types}. */
	private static List<Entity> present(GameTestHelper helper, List<EntityType<?>> types) {
		AABB area = helper.getBounds().inflate(6.0);
		List<Entity> found = new ArrayList<>();
		for (Entity entity : helper.getLevel().getAllEntities()) {
			if (types.contains(entity.getType()) && area.contains(entity.position())) {
				found.add(entity);
			}
		}
		return found;
	}

	private static void assertNone(GameTestHelper helper, String what) {
		List<Entity> found = present(helper, OWN_TYPES);
		found.forEach(Entity::discard);
		helper.assertTrue(found.isEmpty(), what + " : entités du mod apparues : " + found);
	}

	/** Contenu complet d'un vrai vaisseau (armure et tonneau plein), tel qu'un objet pourrait le porter. */
	private static CompoundTag forgedShip(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(1, 0, 1), TopologyTests.armor());
		ShipEntity model = ShipEntity.create(helper.getLevel(), storage, helper.absolutePos(new BlockPos(3, 3, 3)));
		CompoundTag saved = TopologyTests.save(helper, model);
		saved.remove("UUID");
		return saved;
	}

	private static ItemStack egg(EntityType<?> type, CompoundTag data) {
		ItemStack stack = new ItemStack(Items.PIG_SPAWN_EGG);
		stack.set(DataComponents.ENTITY_DATA, TypedEntityData.<EntityType<?>>of(type, data));
		return stack;
	}

	/** Clic droit sur le dessus de {@code support}, par le vrai chemin du serveur. */
	private static InteractionResult click(GameTestHelper helper, ServerPlayer player, ItemStack stack, BlockPos support) {
		player.setItemInHand(InteractionHand.MAIN_HAND, stack);
		BlockPos pos = helper.absolutePos(support);
		return player.gameMode.useItemOn(player, helper.getLevel(), stack, InteractionHand.MAIN_HAND,
			new BlockHitResult(Vec3.atCenterOf(pos).add(0.0, 0.5, 0.0), Direction.UP, pos, false));
	}

	/**
	 * Joueur créatif non opérateur : l'œuf d'un vaisseau complet, d'un vaisseau vide, d'un missile ou d'une monture ne donne rien (clic
	 * refusé). Témoins : un œuf de cochon ordinaire donne un cochon ; relecture, commande et création du mod font toujours l'entité.
	 */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 40)
	public void spawnEggsNeverMakeModEntities(GameTestHelper helper) {
		BlockPos support = new BlockPos(3, 1, 3);
		helper.setBlock(support, Blocks.STONE);
		CompoundTag full = forgedShip(helper);
		Probe player = TestPlayers.probe(helper, GameType.CREATIVE, new BlockPos(1, 1, 1), TestPlayers.uniqueName("oeuf"), false);
		TestCleanups.always(helper, () -> TestPlayers.disconnect(helper, player));
		for (EntityType<?> type : OWN_TYPES) {
			for (CompoundTag data : List.of(full, new CompoundTag())) {
				InteractionResult result = click(helper, player, egg(type, data.copy()), support);
				assertNone(helper, "œuf de " + EntityType.getKey(type) + (data.isEmpty() ? " vide" : " avec données"));
				helper.assertFalse(result.consumesAction(), "œuf de " + EntityType.getKey(type) + " : clic accepté (" + result + ")");
			}
		}
		helper.assertTrue(click(helper, player, new ItemStack(Items.PIG_SPAWN_EGG), support).consumesAction(), "œuf ordinaire refusé");
		List<Entity> pigs = present(helper, List.of(EntityTypes.PIG));
		helper.assertValueEqual(pigs.size(), 1, "cochons d'un œuf ordinaire");
		pigs.forEach(Entity::discard);
		ServerLevel level = helper.getLevel();
		for (EntityType<?> type : OWN_TYPES) {
			for (EntitySpawnReason reason : List.of(EntitySpawnReason.LOAD, EntitySpawnReason.TRIGGERED, EntitySpawnReason.DIMENSION_TRAVEL)) {
				helper.assertTrue(type.create(level, reason) != null, EntityType.getKey(type) + " refusé pour la raison " + reason);
			}
		}
		helper.succeed();
	}

	/** Distributeur chargé d'un œuf de vaisseau : rien n'apparaît, l'œuf y reste ; chargé d'un œuf de cochon : un cochon. */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 40)
	public void dispensersNeverMakeModEntities(GameTestHelper helper) {
		BlockPos forged = new BlockPos(2, 1, 2);
		BlockPos honest = new BlockPos(5, 1, 2);
		for (BlockPos pos : List.of(forged, honest)) {
			helper.setBlock(pos, Blocks.DISPENSER.defaultBlockState().setValue(DispenserBlock.FACING, Direction.UP));
		}
		helper.getBlockEntity(forged, DispenserBlockEntity.class).setItem(0, egg(ModEntities.SHIP, forgedShip(helper)));
		helper.getBlockEntity(honest, DispenserBlockEntity.class).setItem(0, new ItemStack(Items.PIG_SPAWN_EGG));
		helper.startSequence()
			.thenExecuteAfter(1, () -> {
				helper.setBlock(forged.west(), Blocks.REDSTONE_BLOCK);
				helper.setBlock(honest.east(), Blocks.REDSTONE_BLOCK);
			})
			.thenExecuteAfter(10, () -> {
				helper.assertTrue(helper.getBlockState(forged).getValue(DispenserBlock.TRIGGERED), "distributeur non déclenché");
				assertNone(helper, "distributeur");
				helper.assertValueEqual(helper.getBlockEntity(forged, DispenserBlockEntity.class).getItem(0).getCount(), 1, "œuf resté dans le distributeur");
				List<Entity> pigs = present(helper, List.of(EntityTypes.PIG));
				helper.assertValueEqual(pigs.size(), 1, "cochon du distributeur témoin");
				pigs.forEach(Entity::discard);
			})
			.thenSucceed();
	}

	/** Générateur de monstres réglé sur un vaisseau par l'œuf, joueur à côté : rien n'apparaît à son premier essai (20 ticks après). */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 120)
	public void spawnersNeverMakeModEntities(GameTestHelper helper) {
		BlockPos spawner = new BlockPos(3, 2, 4);
		Probe player = TestPlayers.probe(helper, GameType.CREATIVE, new BlockPos(1, 1, 1), TestPlayers.uniqueName("generat"), false);
		TestCleanups.always(helper, () -> TestPlayers.disconnect(helper, player));
		helper.setBlock(spawner, Blocks.SPAWNER);
		helper.assertTrue(click(helper, player, egg(ModEntities.SHIP, new CompoundTag()), spawner).consumesAction(), "préparation : œuf refusé par le générateur");
		helper.startSequence()
			.thenExecuteAfter(60, () -> assertNone(helper, "générateur de monstres"))
			.thenSucceed();
	}

	/** Numéro que prendrait la prochaine entité créée : deux lectures disent combien d'entités sont nées entre elles. */
	private static int nextEntityId(GameTestHelper helper) {
		return EntityTypes.PIG.create(helper.getLevel(), EntitySpawnReason.TRIGGERED).getId();
	}

	/**
	 * Ruche posée par un joueur créatif depuis un objet dont un occupant est un vaisseau complet, un missile ou une monture : la ruche
	 * tourne sans jamais créer l'entité ni la lire (vanilla la crée puis l'écarte, à chaque tick), et rien n'apparaît. Une abeille en sort
	 * toujours. Compté au mieux de 5 essais : une autre entité peut naître au même moment sur un autre fil.
	 */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 60)
	public void beehivesNeverReadModEntities(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos support = new BlockPos(3, 1, 3);
		BlockPos hive = support.above();
		helper.setBlock(support, Blocks.STONE);
		CompoundTag full = forgedShip(helper);
		Probe player = TestPlayers.probe(helper, GameType.CREATIVE, new BlockPos(1, 1, 1), TestPlayers.uniqueName("ruche"), false);
		TestCleanups.always(helper, () -> TestPlayers.disconnect(helper, player));
		ItemStack stack = new ItemStack(Items.BEEHIVE);
		stack.set(DataComponents.BEES, new Bees(OWN_TYPES.stream()
			.map(type -> new BeehiveBlockEntity.Occupant(TypedEntityData.<EntityType<?>>of(type, full.copy()), 0, 0)).toList()));
		helper.assertTrue(click(helper, player, stack, support).consumesAction(), "préparation : ruche non posée");
		helper.startSequence()
			.thenExecuteAfter(10, () -> {
				BeehiveBlockEntity placed = helper.getBlockEntity(hive, BeehiveBlockEntity.class);
				helper.assertValueEqual(placed.getOccupantCount(), OWN_TYPES.size(), "préparation : occupants de la ruche");
				int created = Integer.MAX_VALUE;
				for (int attempt = 0; attempt < 5; attempt++) {
					int before = nextEntityId(helper);
					BeehiveBlockEntity.serverTick(level, placed.getBlockPos(), placed.getBlockState(), placed);
					created = Math.min(created, nextEntityId(helper) - before - 1);
				}
				helper.assertValueEqual(created, 0, "entités créées par un tick de la ruche");
				assertNone(helper, "ruche");
				Entity bee = BeehiveBlockEntity.Occupant.create(0).createEntity(level, placed.getBlockPos());
				helper.assertTrue(bee instanceof Bee, "abeille d'une ruche ordinaire : " + bee);
			})
			.thenSucceed();
	}

	/** Vaisseau d'un bloc d'armure, d'un bloc de commande qui porte une commande et d'un tonneau de 5 diamants, posé sur la grille. */
	private static ShipEntity commandShip(GameTestHelper helper, BlockPos origin) {
		BlockPos scratch = new BlockPos(6, 6, 6);
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, TopologyTests.armor());
		storage.setBlockState(new BlockPos(0, 1, 0), Blocks.COMMAND_BLOCK.defaultBlockState());
		helper.setBlock(scratch, Blocks.COMMAND_BLOCK);
		helper.getBlockEntity(scratch, CommandBlockEntity.class).getCommandBlock().setCommand("say essai");
		storage.setBlockEntityData(new BlockPos(0, 1, 0), data(helper, scratch));
		storage.setBlockState(new BlockPos(0, 2, 0), Blocks.BARREL.defaultBlockState());
		helper.setBlock(scratch, Blocks.BARREL);
		helper.getBlockEntity(scratch, BarrelBlockEntity.class).setItem(0, new ItemStack(Items.DIAMOND, 5));
		storage.setBlockEntityData(new BlockPos(0, 2, 0), data(helper, scratch));
		((Container) helper.getBlockEntity(scratch, BarrelBlockEntity.class)).clearContent();
		helper.setBlock(scratch, Blocks.AIR);
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		TestCleanups.always(helper, ship::discard);
		return ship;
	}

	private static CompoundTag data(GameTestHelper helper, BlockPos pos) {
		return helper.getLevel().getBlockEntity(helper.absolutePos(pos)).saveWithFullMetadata(helper.getLevel().registryAccess());
	}

	private static void disassembled(GameTestHelper helper, BlockPos origin, @Nullable ServerPlayer actor, String expectedCommand, String who) {
		ShipOperationResult result = ShipDisassembler.disassemble(commandShip(helper, origin), actor);
		helper.assertTrue(result.success(), who + " : désassemblage refusé : " + result.message().getString());
		helper.assertBlockPresent(Blocks.COMMAND_BLOCK, origin.above());
		helper.assertValueEqual(helper.getBlockEntity(origin.above(), CommandBlockEntity.class).getCommandBlock().getCommand(), expectedCommand,
			who + " : commande du bloc posé");
		ItemStack kept = helper.getBlockEntity(origin.above(2), BarrelBlockEntity.class).getItem(0);
		helper.assertTrue(kept.is(Items.DIAMOND) && kept.getCount() == 5, who + " : contenu du tonneau perdu : " + kept);
		for (int y = 2; y >= 0; y--) {
			if (y == 2) {
				helper.getBlockEntity(origin.above(2), BarrelBlockEntity.class).clearContent();
			}
			helper.setBlock(origin.above(y), Blocks.AIR);
		}
	}

	/**
	 * Commande portée par un vaisseau : ignorée au désassemblage par un joueur créatif non opérateur, comme par la commande
	 * d'administration (elle ne dit pas qui a écrit ce contenu) ; gardée pour un opérateur en créatif, comme vanilla à la pose. Le reste
	 * du contenu est rendu dans tous les cas.
	 */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 20)
	public void operatorDataNeedsAnOperator(GameTestHelper helper) {
		Probe player = TestPlayers.probe(helper, GameType.CREATIVE, new BlockPos(1, 1, 6), TestPlayers.uniqueName("cmd"), false);
		TestCleanups.always(helper, () -> TestPlayers.disconnect(helper, player));
		Probe operator = TestPlayers.probe(helper, GameType.CREATIVE, new BlockPos(1, 1, 7), TestPlayers.uniqueName("cmdop"), true);
		TestCleanups.always(helper, () -> TestPlayers.disconnect(helper, operator));
		disassembled(helper, new BlockPos(1, 2, 2), player, "", "joueur créatif");
		disassembled(helper, new BlockPos(3, 2, 2), null, "", "commande d'administration");
		disassembled(helper, new BlockPos(5, 2, 2), operator, "say essai", "opérateur");
		helper.succeed();
	}
}
