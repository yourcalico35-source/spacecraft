package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipRegistry;
import com.spacecraft.ship.assembly.ShipSplitter;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.storage.ShipBlockStorage;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.List;
import java.util.function.IntSupplier;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.Container;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.AABB;
import org.joml.Vector3d;
import org.joml.Vector3dc;
import org.jspecify.annotations.Nullable;

/** Aides communes des GameTests de scission et de fusion (P8, lot C). */
final class TopologyTests {
	static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	static final String PROTECTION = "spacecraft-test:ship_protection";
	/** Protection coupée, comme en solo (lot seul). */
	static final String PROTECTION_OFF = "spacecraft-test:ship_protection_off";
	static final String SHIP_PERF = "spacecraft-test:ship_perf";
	/**
	 * Zone de test large : 16 × 8 × 16 d'air ({@code data/spacecraft-test/gametest/structure/empty_16x8x16.snbt}), murs de barrières en
	 * x, z = −1 et 16, sol en y = −1 ; pour les vaisseaux qui roulent, glissent ou se brisent sans toucher les murs de la zone de 8.
	 */
	static final String WIDE = "spacecraft-test:empty_16x8x16";

	private TopologyTests() {
	}

	static BlockState armor() {
		return ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
	}

	/** Pavé plein [min, max] (bornes comprises) de l'état donné. */
	static void box(ShipBlockStorage storage, BlockPos min, BlockPos max, BlockState state) {
		for (BlockPos pos : BlockPos.betweenClosed(min, max)) {
			storage.setBlockState(pos, state);
		}
	}

	static ShipEntity spawn(GameTestHelper helper, ShipBlockStorage storage, BlockPos relativeOrigin) {
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, helper.absolutePos(relativeOrigin));
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "ajout du vaisseau");
		return ship;
	}

	/**
	 * Relevé du vol libre de {@code ship} : plus grand nombre de contacts avec le monde d'un sous-pas sur son corps de collision
	 * ({@code CollisionBody#tickContactCount}, celui du groupe pour un repère amarré), de chaque tick à partir de maintenant jusqu'à la
	 * lecture comprise. Un vaisseau sans poussée qui heurte un mur s'arrête ou rebondit, puis n'a plus de contact : lu au seul tick de
	 * la mesure, le compteur ne verrait pas le choc.
	 */
	static IntSupplier worldContacts(GameTestHelper helper, ShipEntity ship) {
		int[] most = {0};
		helper.onEachTick(() -> {
			if (!ship.isRemoved()) {
				most[0] = Math.max(most[0], ship.getCollisionBody().tickContactCount());
			}
		});
		return () -> ship.isRemoved() ? most[0] : Math.max(most[0], ship.getCollisionBody().tickContactCount());
	}

	/** Retire un bloc comme une casse et vérifie tout de suite la connexité (scission éventuelle dans le même tick). */
	static void removeAndSplit(ShipEntity ship, BlockPos local) {
		ship.setBlockState(local, Blocks.AIR.defaultBlockState());
		ShipSplitter.processNow(ship);
	}

	/** Morceaux détachés de {@code ship} (relocalisations de scission notées au registre), du plus ancien au plus récent. */
	static List<ShipEntity> children(GameTestHelper helper, ShipEntity ship) {
		return ShipRegistry.get(helper.getLevel().getServer()).relocationsFrom(ship.getUUID()).stream()
			.map(relocation -> helper.getLevel().getEntity(relocation.to()))
			.filter(entity -> entity instanceof ShipEntity)
			.map(entity -> (ShipEntity) entity)
			.toList();
	}

	static ShipEntity onlyChild(GameTestHelper helper, ShipEntity ship) {
		List<ShipEntity> children = children(helper, ship);
		helper.assertValueEqual(children.size(), 1, "morceaux détachés");
		return children.getFirst();
	}

	/** Tolérance « 1e-9 » portée à la précision des coordonnées monde (voir {@code DockingTests#precision}). */
	static double precision(Vector3dc world) {
		double magnitude = Math.max(Math.abs(world.x()), Math.max(Math.abs(world.y()), Math.abs(world.z())));
		return 1.0e-9 + 16.0 * Math.ulp(magnitude);
	}

	/**
	 * Block entity hébergée à bord de {@code ship} en {@code local}, du type {@code type} ; sinon le test échoue (exception de test :
	 * une {@code AssertionError} échapperait au compte rendu du test et arrêterait le serveur).
	 */
	static <T extends SEBlockEntity> T hosted(GameTestHelper helper, ShipEntity ship, BlockPos local, Class<T> type) {
		ShipBlockEntityHost host = ship.blockEntityHost();
		SEBlockEntity blockEntity = host == null ? null : host.get(local);
		if (!type.isInstance(blockEntity)) {
			throw helper.assertionException(Component.literal("block entity " + type.getSimpleName() + " absente à bord de " + ship.getId() + " en "
				+ local.toShortString() + " : " + blockEntity));
		}
		return type.cast(blockEntity);
	}

	static int count(Container container, @Nullable Item item) {
		int total = 0;
		for (int slot = 0; slot < container.getContainerSize(); slot++) {
			if (item == null || container.getItem(slot).is(item)) {
				total += container.getItem(slot).getCount();
			}
		}
		return total;
	}

	/** Objets {@code item} au sol dans la boîte monde. */
	static int droppedItems(GameTestHelper helper, AABB area, Item item) {
		int total = 0;
		for (ItemEntity entity : helper.getLevel().getEntitiesOfClass(ItemEntity.class, area)) {
			if (entity.getItem().is(item)) {
				total += entity.getItem().getCount();
			}
		}
		return total;
	}

	static CompoundTag save(GameTestHelper helper, ShipEntity ship) {
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			TagValueOutput output = TagValueOutput.createWithContext(reporter, helper.getLevel().registryAccess());
			ship.saveWithoutId(output);
			return output.buildResult();
		}
	}

	/** Nouvelle entité relue du NBT (sans l'ajouter au niveau). */
	static ShipEntity read(GameTestHelper helper, CompoundTag saved) {
		ShipEntity loaded = new ShipEntity(ModEntities.SHIP, helper.getLevel());
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			loaded.load(TagValueInput.create(reporter, helper.getLevel().registryAccess(), saved));
		}
		return loaded;
	}

	static Vector3d copy(Vector3dc v) {
		return new Vector3d(v);
	}

	/** Force les chunks de la boîte ; renvoie ceux qui ne l'étaient pas (seuls à libérer), comme {@code ShipPhysicsWorldGameTests}. */
	static LongSet forceChunks(ServerLevel level, BlockPos from, BlockPos to) {
		LongSet added = new LongOpenHashSet();
		for (int cx = Math.min(from.getX(), to.getX()) >> 4; cx <= Math.max(from.getX(), to.getX()) >> 4; cx++) {
			for (int cz = Math.min(from.getZ(), to.getZ()) >> 4; cz <= Math.max(from.getZ(), to.getZ()) >> 4; cz++) {
				if (level.setChunkForced(cx, cz, true)) {
					added.add(ChunkPos.pack(cx, cz));
				}
			}
		}
		return added;
	}

	/**
	 * {@code body} une fois tous les chunks de la boîte simulés, tenus jusqu'à la fin du test ; puis le test est réussi. Pour un montage
	 * qui dépasse sa structure : selon la place de celle-ci dans son chunk, une partie tomberait sinon dans un chunk pas encore chargé, où
	 * ni les vaisseaux ni les blocs ne sont vus.
	 */
	static void whenTicking(GameTestHelper helper, BlockPos from, BlockPos to, Runnable body) {
		ServerLevel level = helper.getLevel();
		BlockPos first = helper.absolutePos(from);
		BlockPos last = helper.absolutePos(to);
		LongSet forced = forceChunks(level, first, last);
		TestCleanups.always(helper, () -> releaseChunks(level, forced));
		helper.startSequence()
			.thenWaitUntil(() -> {
				for (int cx = Math.min(first.getX(), last.getX()) >> 4; cx <= Math.max(first.getX(), last.getX()) >> 4; cx++) {
					for (int cz = Math.min(first.getZ(), last.getZ()) >> 4; cz <= Math.max(first.getZ(), last.getZ()) >> 4; cz++) {
						LevelChunk chunk = level.getChunkSource().getChunkNow(cx, cz);
						helper.assertTrue(chunk != null && chunk.getFullStatus().isOrAfter(FullChunkStatus.ENTITY_TICKING), "chunk pas encore simulé : " + cx + ", " + cz);
					}
				}
			})
			.thenExecuteAfter(1, body)
			.thenSucceed();
	}

	static void releaseChunks(ServerLevel level, LongSet chunks) {
		for (long chunk : chunks) {
			level.setChunkForced(ChunkPos.getX(chunk), ChunkPos.getZ(chunk), false);
		}
	}
}
