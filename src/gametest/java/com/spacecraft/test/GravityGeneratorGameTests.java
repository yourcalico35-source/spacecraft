package com.spacecraft.test;

import com.spacecraft.content.block.FacingRoll;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.life.GravityGeneratorBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.life.GravityGeneratorBlockEntity;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.core.TestHooks;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.mixin.ServerGamePacketListenerImplAccessor;
import com.spacecraft.network.payload.ShipGravityFieldsPayload;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.attach.CarriedEntities;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipLocalGravity;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.grid.ShipBlockEntityHost;
import com.spacecraft.ship.grid.ShipGravityFields;
import com.spacecraft.ship.interact.ShipPlaceContext;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.space.EntityGravity;
import com.spacecraft.space.VoidDrift;
import com.spacecraft.space.gravity.ArtificialGravity;
import com.spacecraft.space.gravity.GravityFieldSpec;
import com.spacecraft.survival.SuitMotion;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitState;
import com.spacecraft.survival.SuitTicker;
import com.spacecraft.survival.impact.PlayerImpacts;
import com.spacecraft.survival.orientation.FreeFlightRules;
import io.netty.buffer.Unpooled;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.animal.pig.Pig;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.projectile.throwableitemprojectile.Snowball;
import net.minecraft.world.entity.vehicle.boat.Boat;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Gravité artificielle (P6B_DESIGN §6, étape 11), dans l'environnement {@code natural_gravity_off} (facteur naturel nul,
 * comme dans l'espace) : un objet tombe dans le champ d'un générateur alimenté et flotte hors du champ ; couché ou non
 * alimenté, le générateur n'agit pas sur le monde ; à bord, un joueur attaché ressent le champ dans le repère local du
 * vaisseau ; hors de ce vaisseau, tout ce qui est dans la boîte de son champ le ressent aussi ; la consommation suit la formule.
 */
public class GravityGeneratorGameTests {
	private static final String NATURAL_OFF = "spacecraft-test:natural_gravity_off";
	private static final BlockPos GENERATOR = new BlockPos(1, 1, 1);

	/** Générateur tourné vers {@code facing} (le champ tire à l'opposé), petit champ 5 × 9 × 5, batterie pleine si alimenté. */
	static GravityGeneratorBlockEntity generator(GameTestHelper helper, Direction facing, boolean powered) {
		helper.setBlock(GENERATOR, ModBlocks.GRAVITY_GENERATOR.defaultBlockState().setValue(SEBlock.FACING, facing));
		if (powered) {
			helper.setBlock(GENERATOR.east(), ModBlocks.BATTERY);
			helper.getBlockEntity(GENERATOR.east(), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		}
		GravityGeneratorBlockEntity entity = helper.getBlockEntity(GENERATOR, GravityGeneratorBlockEntity.class);
		entity.configure(2, 4, 2, 1.0F, true);
		return entity;
	}

	private static ItemEntity item(GameTestHelper helper, double x, double y, double z) {
		Vec3 pos = Vec3.atLowerCornerOf(helper.absolutePos(BlockPos.ZERO)).add(x, y, z);
		ItemEntity item = new ItemEntity(helper.getLevel(), pos.x, pos.y, pos.z, new ItemStack(Items.IRON_INGOT), 0.0, 0.0, 0.0);
		item.setPickUpDelay(1000);
		helper.getLevel().addFreshEntity(item);
		return item;
	}

	/** Dans le champ, un objet tombe (gravité vanilla pleine) ; à 5 blocs, hors du champ, il flotte. */
	@GameTest(environment = NATURAL_OFF, maxTicks = 200)
	public void itemFallsInsideTheFieldAndFloatsOutside(GameTestHelper helper) {
		GravityGeneratorBlockEntity generator = generator(helper, Direction.UP, true);
		ItemEntity[] items = new ItemEntity[2];
		double[] startY = new double[2];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(generator.isActive(), "générateur non actif : " + generator.status()))
			.thenExecute(() -> {
				items[0] = item(helper, 1.5, 5.0, 1.5);
				items[1] = item(helper, 6.5, 5.0, 6.5);
				startY[0] = items[0].getY();
				startY[1] = items[1].getY();
				helper.assertTrue(Math.abs(items[0].getGravity() - 0.04) < 1.0e-9, "gravité dans le champ : " + items[0].getGravity());
				helper.assertValueEqual(items[1].getGravity(), 0.0, "gravité hors du champ");
				// Puissance : celle du champ réglé (5 × 9 × 5 à 1 g).
				StaticGrid grid = StaticGridManager.get(helper.getLevel()).gridAt(helper.absolutePos(GENERATOR));
				double demand = grid.power().lastReport().demand(PowerPriority.UTILITY);
				helper.assertTrue(Math.abs(demand - ArtificialGravity.powerMW(2, 4, 2, 1.0)) < 1.0e-9, String.format(Locale.ROOT,
					"demande %.6f MW", demand));
			})
			.thenExecuteAfter(15, () -> {
				helper.assertTrue(items[0].getY() < startY[0] - 1.0, "l'objet dans le champ n'est pas tombé : " + (items[0].getY() - startY[0]));
				helper.assertTrue(Math.abs(items[1].getY() - startY[1]) < 1.0e-6, "l'objet hors du champ a bougé : " + (items[1].getY() - startY[1]));
				items[0].discard();
				items[1].discard();
			})
			.thenSucceed();
	}

	/** Générateur couché : dans le monde, seule la composante verticale compte ; aucun effet, et l'écran le dit. */
	@GameTest(environment = NATURAL_OFF, maxTicks = 200)
	public void lyingGeneratorHasNoWorldEffect(GameTestHelper helper) {
		GravityGeneratorBlockEntity generator = generator(helper, Direction.NORTH, true);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(generator.isActive(), "générateur non actif : " + generator.status()))
			.thenExecute(() -> {
				helper.assertValueEqual(generator.status(), GravityGeneratorBlockEntity.Status.NO_EFFECT_OUTSIDE_SHIP, "état affiché");
				ItemEntity item = item(helper, 1.5, 3.0, 2.5);
				helper.assertValueEqual(item.getGravity(), 0.0, "gravité d'un objet dans le champ couché");
				item.discard();
			})
			.thenSucceed();
	}

	/** Sans énergie, pas de champ (binaire : pas de champ partiel). */
	@GameTest(environment = NATURAL_OFF, maxTicks = 60)
	public void unpoweredGeneratorHasNoEffect(GameTestHelper helper) {
		GravityGeneratorBlockEntity generator = generator(helper, Direction.UP, false);
		helper.runAfterDelay(30, () -> {
			helper.assertTrue(!generator.isActive(), "actif sans énergie");
			helper.assertValueEqual(generator.status(), GravityGeneratorBlockEntity.Status.UNPOWERED, "état affiché");
			ItemEntity item = item(helper, 1.5, 4.0, 1.5);
			helper.assertValueEqual(item.getGravity(), 0.0, "gravité sans énergie");
			item.discard();
			helper.succeed();
		});
	}

	/**
	 * Plafond (serveur) : au plus 64 champs actifs par vaisseau, les suivants notés inactifs ; table diffusée bornée à 64,
	 * actifs d'abord ; décodage d'une table forgée (nombre annoncé démesuré, ou plus de 64 entrées) sans exception, ignorée.
	 */
	@GameTest
	public void shipFieldsAreCappedAndDecodingIsBounded(GameTestHelper helper) {
		ShipGravityFields fields = new ShipGravityFields();
		for (int i = 0; i < 70; i++) {
			BlockPos center = new BlockPos(i, 0, 0);
			boolean admitted = fields.put(center, new GravityFieldSpec(center, Direction.DOWN, 2, 2, 2, 1.0F, true));
			helper.assertValueEqual(admitted, i < ShipGravityFields.MAX_FIELDS, "champ " + i + " admis");
		}
		helper.assertValueEqual(fields.activeCount(), ShipGravityFields.MAX_FIELDS, "champs actifs");
		helper.assertValueEqual(fields.specs().size(), 70, "champs notés");
		List<GravityFieldSpec> synced = fields.synced();
		helper.assertValueEqual(synced.size(), ShipGravityFields.MAX_FIELDS, "table diffusée");
		helper.assertTrue(synced.stream().allMatch(GravityFieldSpec::active), "table diffusée : actifs d'abord");
		fields.remove(new BlockPos(0, 0, 0));
		helper.assertTrue(fields.admitsActive(new BlockPos(65, 0, 0)), "place libérée");

		RegistryFriendlyByteBuf buf = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
		ShipGravityFieldsPayload.CODEC.encode(buf, new ShipGravityFieldsPayload(7, synced));
		ShipGravityFieldsPayload decoded = ShipGravityFieldsPayload.CODEC.decode(buf);
		helper.assertTrue(decoded.valid() && decoded.fields().size() == ShipGravityFields.MAX_FIELDS, "aller-retour de la table diffusée");

		RegistryFriendlyByteBuf forged = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
		forged.writeVarInt(7);
		forged.writeVarInt(100_000);
		forged.writeLong(0L);
		forged.writeByte(0);
		decoded = ShipGravityFieldsPayload.CODEC.decode(forged);
		helper.assertTrue(!decoded.valid() && decoded.fields().isEmpty() && forged.readableBytes() == 0, "nombre démesuré : table ignorée");

		RegistryFriendlyByteBuf tooMany = new RegistryFriendlyByteBuf(Unpooled.buffer(), helper.getLevel().registryAccess());
		ShipGravityFieldsPayload.CODEC.encode(tooMany, new ShipGravityFieldsPayload(7, fields.specs()));
		decoded = ShipGravityFieldsPayload.CODEC.decode(tooMany);
		helper.assertTrue(!decoded.valid() && tooMany.readableBytes() == 0, "plus de 64 champs : table ignorée");
		helper.succeed();
	}

	/**
	 * Pont 5 × 5, générateur tourné vers le haut en (1, 2, 1) et batterie pleine, assemblé et ancré. Champ de 9 × 9 × 9 : il couvre le
	 * pont sans atteindre les tests voisins (le champ par défaut, 21 × 11 × 21, agirait sur leurs entités).
	 */
	static ShipEntity generatorShip(GameTestHelper helper) {
		for (int x = 1; x <= 5; x++) {
			for (int z = 1; z <= 5; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		helper.setBlock(new BlockPos(1, 2, 1), ModBlocks.GRAVITY_GENERATOR.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
		helper.setBlock(new BlockPos(2, 2, 1), ModBlocks.BATTERY);
		helper.getBlockEntity(new BlockPos(2, 2, 1), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(3, 1, 3)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		result.ship().setAnchored(true);
		hosted(helper, result.ship()).configure(4, 4, 4, 1.0F, true);
		return result.ship();
	}

	static GravityGeneratorBlockEntity hosted(GameTestHelper helper, ShipEntity ship) {
		BlockPos local = BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)))));
		return (GravityGeneratorBlockEntity) ship.blockEntityHost().get(local);
	}

	/**
	 * À bord, 64 champs déjà actifs : un générateur alimenté reste inactif, sans demande d'énergie, et son écran le dit ;
	 * une place libérée, il s'active.
	 */
	@GameTest(environment = NATURAL_OFF, maxTicks = 200)
	public void generatorBeyondTheCapStaysInactive(GameTestHelper helper) {
		ShipEntity ship = generatorShip(helper);
		ShipGravityFields fields = ship.gravityFields();
		for (int i = 0; i < ShipGravityFields.MAX_FIELDS; i++) {
			BlockPos center = new BlockPos(1000 + i, 0, 0);
			fields.put(center, new GravityFieldSpec(center, Direction.DOWN, 1, 1, 1, 1.0F, true));
		}
		GravityGeneratorBlockEntity generator = hosted(helper, ship);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertValueEqual(generator.status(), GravityGeneratorBlockEntity.Status.TOO_MANY_FIELDS, "état affiché"))
			.thenExecuteAfter(5, () -> {
				helper.assertTrue(!generator.isActive(), "actif au-delà du plafond");
				helper.assertValueEqual(generator.demand(), 0.0, "demande au-delà du plafond");
				helper.assertValueEqual(fields.activeCount(), ShipGravityFields.MAX_FIELDS, "champs actifs à bord");
				fields.remove(new BlockPos(1000, 0, 0));
			})
			.thenWaitUntil(() -> helper.assertTrue(generator.isActive(), "inactif malgré la place libérée : " + generator.status()))
			.thenExecute(ship::discard)
			.thenSucceed();
	}

	/**
	 * Réglé vers le haut à bord (−1 g) puis désassemblé : dans le monde, un champ ne pousse jamais vers le haut (intensité
	 * ramenée à 0) ; un objet dans le champ garde sa gravité naturelle au lieu de flotter.
	 */
	@GameTest(maxTicks = 200)
	public void disassembledUpwardGeneratorNeverPushesUp(GameTestHelper helper) {
		ShipEntity ship = generatorShip(helper);
		ship.setAnchored(false);
		GravityGeneratorBlockEntity onBoard = hosted(helper, ship);
		onBoard.configure(2, 4, 2, -1.0F, true);
		helper.assertValueEqual(onBoard.spec().strength(), -1.0F, "intensité réglée à bord");
		ShipOperationResult result = ShipDisassembler.disassemble(ship);
		helper.assertTrue(result.success(), "désassemblage refusé : " + result.message().getString());
		GravityGeneratorBlockEntity generator = helper.getBlockEntity(new BlockPos(1, 2, 1), GravityGeneratorBlockEntity.class);
		helper.assertTrue(generator.spec().strength() >= 0.0F, "intensité vers le haut dans le monde : " + generator.spec().strength());
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(generator.isActive(), "générateur non actif : " + generator.status()))
			.thenExecute(() -> {
				ItemEntity item = item(helper, 1.5, 4.0, 1.5);
				helper.assertTrue(Math.abs(item.getGravity() - 0.04) < 1.0e-9, "gravité d'un objet dans le champ : " + item.getGravity());
				item.discard();
			})
			.thenSucceed();
	}

	/**
	 * À bord : un joueur attaché ressent le champ du générateur du vaisseau dans le repère local ({@link ShipLocalGravity}) :
	 * {@code Rᵀ·(0, −g_monde, 0)} (nul ici) plus 0,08 × le champ ; le vaisseau tourné de 90°, le vecteur local ne change
	 * pas. Le vaisseau lui-même n'en est pas affecté.
	 */
	@GameTest(environment = NATURAL_OFF, maxTicks = 200)
	public void attachedPlayerFeelsTheShipField(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		for (int x = 1; x <= 5; x++) {
			for (int z = 1; z <= 5; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		helper.setBlock(new BlockPos(1, 2, 1), ModBlocks.GRAVITY_GENERATOR.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
		helper.setBlock(new BlockPos(2, 2, 1), ModBlocks.BATTERY);
		helper.getBlockEntity(new BlockPos(2, 2, 1), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		ShipOperationResult result = ShipAssembler.assemble(level, helper.absolutePos(new BlockPos(3, 1, 3)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		ship.setAnchored(true);
		// Champ réduit : le champ par défaut atteindrait les tests voisins.
		hosted(helper, ship).configure(4, 4, 4, 1.0F, true);
		BlockPos min = new BlockPos(ship.getStorage().bounds().minX(), ship.getStorage().bounds().minY(), ship.getStorage().bounds().minZ());
		Vec3 feet = new Vec3(min.getX() + 3.5, min.getY() + 1.0, min.getZ() + 3.5);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		helper.assertTrue(ServerShipAttachments.serverAttach(player, ship, feet, 0.0F, 0.0F), "attache refusée");
		helper.startSequence()
			.thenWaitUntil(() -> {
				helper.assertTrue(!ship.gravityFields().isEmpty(), "aucun champ publié à bord");
				GravityFieldSpec spec = ship.gravityFields().specs().getFirst();
				helper.assertTrue(spec.active(), "champ de bord inactif");
			})
			.thenExecute(() -> {
				Vec3 local = ShipLocalGravity.at(ship, ship.getTransform(), player, feet);
				helper.assertTrue(local.distanceTo(new Vec3(0.0, -0.08, 0.0)) < 1.0e-9, "gravité locale à plat : " + local);
				ShipBlockEntityHost host = ship.blockEntityHost();
				double demand = host.grid().power().lastReport().demand(PowerPriority.UTILITY);
				helper.assertTrue(Math.abs(demand - ArtificialGravity.powerMW(4, 4, 4, 1.0)) < 1.0e-9, "demande du générateur de bord : " + demand);
				ship.setPose(ship.getTransform().position(), new Quaterniond().rotationZ(Math.PI / 2));
				Vec3 rotated = ShipLocalGravity.at(ship, ship.getTransform(), player, feet);
				helper.assertTrue(rotated.distanceTo(new Vec3(0.0, -0.08, 0.0)) < 1.0e-9, "gravité locale, vaisseau tourné : " + rotated);
				helper.assertValueEqual(ship.getVelocity().length(), 0.0, "le champ ne pousse pas le vaisseau");
				// Juste hors de la boîte du champ (9 × 9 × 9 autour du générateur) : rien. Plus loin sur le côté, on serait dans celui d'un
				// vaisseau d'un test voisin, qui agit aussi à bord de celui-ci.
				Vec3 far = new Vec3(min.getX() + 3.5, min.getY() + 7.0, min.getZ() + 3.5);
				helper.assertValueEqual(ShipLocalGravity.at(ship, ship.getTransform(), player, far), Vec3.ZERO, "hors du champ de bord");
			})
			.thenExecute(() -> {
				level.getServer().getPlayerList().remove(player);
				ship.discard();
			})
			.thenSucceed();
	}

	// --- Pose automatique ----------------------------------------------------------------------------------------

	/**
	 * Posé à la main ou à l'outil sans orientation choisie, le générateur est face vers le haut quel que soit le regard (horizontal,
	 * plongeant, levé) et la face visée, dans le monde et à bord : son champ tire vers le bas. Le haut du modèle suit le regard
	 * horizontal, comme un bloc posé au sol.
	 */
	@GameTest(environment = NATURAL_OFF, maxTicks = 20)
	public void automaticPlacementPullsDown(GameTestHelper helper) {
		ShipEntity ship = generatorShip(helper);
		ServerPlayer player = ConstructionTests.player(helper, GameType.CREATIVE, new BlockPos(6, 1, 6));
		try {
			BlockPos support = helper.absolutePos(new BlockPos(6, 3, 3));
			BlockPos deck = BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(helper.absolutePos(new BlockPos(3, 1, 3)))));
			for (Direction horizontal : Direction.Plane.HORIZONTAL) {
				for (double pitch : new double[] {0.0, -1.0, -3.0, 3.0}) {
					Vec3 look = new Vec3(horizontal.getStepX(), pitch, horizontal.getStepZ()).normalize();
					FacingRollGameTests.look(player, look);
					for (Direction face : Direction.values()) {
						String label = "regard " + look + ", face visée " + face;
						Vec3 offset = Vec3.atLowerCornerOf(face.getUnitVec3i()).scale(0.5);
						ItemStack stack = new ItemStack(ModBlocks.GRAVITY_GENERATOR);
						BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(support).add(offset), face, support, false);
						assertPullsDown(helper, ModBlocks.GRAVITY_GENERATOR.getStateForPlacement(new BlockPlaceContext(player, InteractionHand.MAIN_HAND, stack, hit)),
							horizontal, "monde, " + label);
						assertPullsDown(helper, ModBlocks.GRAVITY_GENERATOR.getStateForPlacement(new ShipPlaceContext(ship, player, InteractionHand.MAIN_HAND,
							stack, deck, face, new Vec3(0.5, 0.5, 0.5).add(offset), look)), horizontal, "à bord, " + label);
					}
				}
			}
		} finally {
			ConstructionTests.remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	private static void assertPullsDown(GameTestHelper helper, BlockState state, Direction horizontal, String label) {
		helper.assertTrue(state != null, "pose refusée : " + label);
		helper.assertValueEqual(GravityGeneratorBlock.down(state), Direction.DOWN, "sens du champ, " + label);
		helper.assertValueEqual(FacingRollBlock.orientation(state), FacingRoll.placement(Direction.UP, horizontal), "orientation, " + label);
	}

	// --- Vaisseau penché ------------------------------------------------------------------------------------------

	/**
	 * Dans l'espace, l'inclinaison d'un vaisseau par rapport au monde ne veut rien dire : un objet lâché au-dessus de son pont est
	 * embarqué et tombe sur le pont, champ de bord actif, que le vaisseau soit à plat, sur le flanc ou retourné.
	 */
	@GameTest(environment = NATURAL_OFF, maxTicks = 200)
	public void itemFallsOnTheDeckOfALevelShip(GameTestHelper helper) {
		itemFallsOnTheDeck(helper, 0.0);
	}

	/** Comme {@link #itemFallsOnTheDeckOfALevelShip}, vaisseau sur le flanc. */
	@GameTest(environment = NATURAL_OFF, maxTicks = 200)
	public void itemFallsOnTheDeckOfAShipOnItsSide(GameTestHelper helper) {
		itemFallsOnTheDeck(helper, 90.0);
	}

	/** Comme {@link #itemFallsOnTheDeckOfALevelShip}, vaisseau retourné. */
	@GameTest(environment = NATURAL_OFF, maxTicks = 200)
	public void itemFallsOnTheDeckOfAnUpturnedShip(GameTestHelper helper) {
		itemFallsOnTheDeck(helper, 180.0);
	}

	private static void itemFallsOnTheDeck(GameTestHelper helper, double degrees) {
		ShipEntity ship = generatorShip(helper);
		BlockPos deck = BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(helper.absolutePos(new BlockPos(3, 1, 3)))));
		// Au-dessus des murs de la zone de test, puis penché.
		ship.setPose(new Vector3d(ship.getTransform().position()).add(0.0, 6.0, 0.0), new Quaterniond().rotationZ(Math.toRadians(degrees)));
		ItemEntity[] dropped = new ItemEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ship.gravityFields().activeCount() == 1, "champ de bord inactif"))
			.thenExecute(() -> dropped[0] = drop(helper, ship, deck))
			.thenExecuteAfter(40, () -> {
				assertOnDeck(helper, dropped[0], deck, "vaisseau penché de " + degrees + "°");
				dropped[0].discard();
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Vaisseau sur le flanc dans le champ d'une station : la gravité du monde agit, mais l'inclinaison n'empêche l'attache que si elle
	 * l'emporte. Champ de bord de 1 g contre 0,2 g de la station : l'objet est embarqué et tombe sur le pont. Champ de bord coupé et
	 * station à 1 g : il n'est pas embarqué, il tombe vers le sol de la station.
	 */
	@GameTest(environment = NATURAL_OFF, maxTicks = 200)
	public void strongestFieldDecidesOnATiltedShip(GameTestHelper helper) {
		ShipEntity ship = generatorShip(helper);
		BlockPos deck = BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(helper.absolutePos(new BlockPos(3, 1, 3)))));
		GravityGeneratorBlockEntity station = station(helper, 0.2F);
		ship.setPose(new Vector3d(ship.getTransform().position()).add(0.0, 6.0, 0.0), new Quaterniond().rotationZ(-Math.PI / 2.0));
		GravityGeneratorBlockEntity onBoard = (GravityGeneratorBlockEntity) ship.blockEntityHost().get(deck.offset(-2, 1, -2));
		ItemEntity[] dropped = new ItemEntity[1];
		double[] startY = new double[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ship.gravityFields().activeCount() == 1 && station.isActive(), "champs pas encore actifs"))
			.thenExecute(() -> {
				dropped[0] = drop(helper, ship, deck);
				helper.assertTrue(Math.abs(dropped[0].getGravity() - 0.04 * 0.2F) < 1.0e-6, "objet hors du champ de la station : " + dropped[0].getGravity());
			})
			.thenExecuteAfter(40, () -> {
				assertOnDeck(helper, dropped[0], deck, "champ de bord plus fort que celui de la station");
				dropped[0].discard();
				onBoard.configure(10, 5, 10, 1.0F, false);
				station.configure(5, 12, 5, 1.0F, true);
			})
			.thenWaitUntil(() -> helper.assertTrue(ship.gravityFields().activeCount() == 0 && station.isActive() && station.spec().strength() == 1.0F,
				"champ de bord pas encore coupé"))
			.thenExecuteAfter(2, () -> {
				dropped[0] = drop(helper, ship, deck);
				startY[0] = dropped[0].getY();
			})
			.thenExecuteAfter(4, () -> {
				helper.assertTrue(!CarriedEntities.isCarried(dropped[0]), "objet embarqué malgré la gravité du monde de côté");
				helper.assertTrue(dropped[0].getY() < startY[0] - 0.1, "objet qui ne tombe pas vers le sol de la station");
				dropped[0].discard();
				ship.discard();
			})
			.thenSucceed();
	}

	/** Générateur alimenté au sol d'une station en (7, 1, 7), champ de 11 × 25 × 11 : couvre le vaisseau sans atteindre les tests voisins. */
	static GravityGeneratorBlockEntity station(GameTestHelper helper, float strength) {
		BlockPos pos = new BlockPos(7, 1, 7);
		helper.setBlock(pos, ModBlocks.GRAVITY_GENERATOR.defaultBlockState().setValue(SEBlock.FACING, Direction.UP));
		helper.setBlock(pos.above(), ModBlocks.BATTERY);
		helper.getBlockEntity(pos.above(), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		GravityGeneratorBlockEntity generator = helper.getBlockEntity(pos, GravityGeneratorBlockEntity.class);
		generator.configure(5, 12, 5, strength, true);
		return generator;
	}

	/** Objet lâché sans vitesse 0,8 bloc au-dessus du milieu du pont, dans le repère du vaisseau. */
	private static ItemEntity drop(GameTestHelper helper, ShipEntity ship, BlockPos deck) {
		Vec3 at = ship.getTransform().toWorld(new Vec3(deck.getX() + 0.5, deck.getY() + 1.8, deck.getZ() + 0.5));
		ItemEntity item = new ItemEntity(helper.getLevel(), at.x, at.y, at.z, new ItemStack(Items.IRON_INGOT), 0.0, 0.0, 0.0);
		item.setPickUpDelay(1000);
		helper.getLevel().addFreshEntity(item);
		return item;
	}

	private static void assertOnDeck(GameTestHelper helper, ItemEntity item, BlockPos deck, String label) {
		helper.assertTrue(CarriedEntities.isCarried(item), "objet non embarqué, " + label + " : il flotte");
		ShipAttachment attachment = ShipAttachable.of(item);
		helper.assertTrue(attachment.onGround && Math.abs(attachment.feet.y - (deck.getY() + 1.0)) < 1.0e-6, "objet pas posé sur le pont, " + label + " : "
			+ attachment.feet);
	}

	// --- Dimensions du champ et vaisseau tourné ------------------------------------------------------------------

	/**
	 * Vaisseau désassemblé après un quart de tour : le champ, exprimé en axes de grille, tourne avec lui. Sa boîte dans le monde est
	 * celle qu'il avait à bord ; avant, un champ de 7 × 9 × 3 redevenait 7 × 9 × 3 en axes du monde, donc tourné d'un quart de tour
	 * par rapport au vaisseau.
	 */
	@GameTest(environment = NATURAL_OFF, maxTicks = 40)
	public void disassemblyOfATurnedShipTurnsTheField(GameTestHelper helper) {
		ShipEntity ship = generatorShip(helper);
		ship.setAnchored(false);
		GravityGeneratorBlockEntity onBoard = hosted(helper, ship);
		onBoard.configure(3, 4, 1, 0.5F, true);
		ship.setPose(ship.getTransform().position(), new Quaterniond().rotationY(Math.PI / 2.0));
		AABB expected = ship.getTransform().toWorldAabb(box(onBoard.spec()));
		ShipOperationResult result = ShipDisassembler.disassemble(ship);
		helper.assertTrue(result.success(), "désassemblage refusé : " + result.message().getString());
		GravityFieldSpec spec = null;
		for (BlockPos pos : BlockPos.betweenClosed(helper.absolutePos(new BlockPos(-2, 0, -2)), helper.absolutePos(new BlockPos(9, 9, 9)))) {
			if (helper.getLevel().getBlockEntity(pos) instanceof GravityGeneratorBlockEntity generator) {
				spec = generator.spec();
			}
		}
		helper.assertTrue(spec != null, "générateur absent après le désassemblage");
		helper.assertTrue(spec.hx() == 1 && spec.hy() == 4 && spec.hz() == 3, "demi-côtés après un quart de tour : " + spec);
		helper.assertValueEqual(spec.strength(), 0.5F, "intensité gardée");
		helper.assertTrue(same(box(spec), expected), "boîte du champ : " + box(spec) + ", attendue " + expected);
		helper.succeed();
	}

	/** Les 24 rotations : les dimensions sauvegardées suivent la boîte tournée ; le reste des réglages est gardé, l'original intact. */
	@GameTest
	public void savedFieldTurnsWithEveryRotation(GameTestHelper helper) {
		CompoundTag saved = new CompoundTag();
		saved.putInt("hx", 3);
		saved.putInt("hy", 7);
		saved.putInt("hz", 12);
		saved.putFloat("strength", -0.25F);
		CompoundTag original = saved.copy();
		for (AxisRotation rotation : AxisRotation.ALL) {
			CompoundTag turned = GravityGeneratorBlockEntity.rotated(saved, rotation);
			AABB expected = new ShipTransform(new Vector3d(), rotation.toQuaternion(), new Vector3d()).toWorldAabb(new AABB(-3, -7, -12, 3, 7, 12));
			helper.assertTrue(Math.abs(turned.getIntOr("hx", 0) - expected.maxX) < 1.0e-9 && Math.abs(turned.getIntOr("hy", 0) - expected.maxY) < 1.0e-9
				&& Math.abs(turned.getIntOr("hz", 0) - expected.maxZ) < 1.0e-9, rotation + " : " + turned + ", attendu " + expected);
			helper.assertValueEqual(turned.getFloatOr("strength", 0.0F), -0.25F, "intensité gardée");
		}
		helper.assertValueEqual(saved, original, "réglages d'origine");
		helper.succeed();
	}

	/** Boîte d'un champ, en axes de sa grille. */
	private static AABB box(GravityFieldSpec spec) {
		return new AABB(spec.center()).inflate(spec.hx(), spec.hy(), spec.hz());
	}

	/** Mêmes boîtes, au recalage près du désassemblage sur la grille du monde (un demi-bloc au plus par axe). */
	private static boolean same(AABB a, AABB b) {
		return Math.abs(a.minX - b.minX) <= 0.51 && Math.abs(a.minY - b.minY) <= 0.51 && Math.abs(a.minZ - b.minZ) <= 0.51
			&& Math.abs(a.maxX - b.maxX) <= 0.51 && Math.abs(a.maxY - b.maxY) <= 0.51 && Math.abs(a.maxZ - b.maxZ) <= 0.51;
	}

	// --- Champs superposés ------------------------------------------------------------------------------------------

	/**
	 * Vaisseau à générateur garé dans le champ d'une station : la somme des champs artificiels reste bornée à 1 g pour le joueur à
	 * bord (le plafond vaut pour l'ensemble, pas pour chaque grille), à plat comme sur le flanc, où les deux champs sont
	 * perpendiculaires.
	 */
	@GameTest(environment = NATURAL_OFF, maxTicks = 200)
	public void shipFieldInsideAStationFieldStaysWithinOneG(GameTestHelper helper) {
		ShipEntity ship = generatorShip(helper);
		GravityGeneratorBlockEntity generator = station(helper, 1.0F);
		BlockPos deck = BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(helper.absolutePos(new BlockPos(3, 1, 3)))));
		Vec3 feet = new Vec3(deck.getX() + 0.5, deck.getY() + 1.0, deck.getZ() + 0.5);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		helper.assertTrue(ServerShipAttachments.serverAttach(player, ship, feet, 0.0F, 0.0F), "attache refusée");
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ship.gravityFields().activeCount() == 1 && generator.isActive(), "champs pas encore actifs"))
			.thenExecute(() -> {
				helper.assertTrue(Math.abs(player.getGravity() - 0.08) < 1.0e-9, "joueur hors du champ de la station : " + player.getGravity());
				Vec3 level = ShipLocalGravity.at(ship, ship.getTransform(), player, feet);
				helper.assertTrue(level.distanceTo(new Vec3(0.0, -0.08, 0.0)) < 1.0e-9, "deux champs de 1 g, à plat : " + level.length() / 0.08 + " g");
				ShipTransform pose = ship.getTransform();
				Vec3 side = ShipLocalGravity.at(ship, new ShipTransform(pose.position(), new Quaterniond().rotationZ(Math.PI / 2.0), pose.centerOfMass()), player, feet);
				// Bas du pont (−y local) et bas du monde (−x local sur le flanc) à parts égales : les deux champs comptent, 1 g en tout.
				double half = 0.08 / Math.sqrt(2.0);
				helper.assertTrue(side.distanceTo(new Vec3(-half, -half, 0.0)) < 1.0e-9, "deux champs de 1 g, vaisseau sur le flanc : " + side);
				// Hors du champ du vaisseau, seul celui de la station agit, comme avant.
				Vec3 far = ShipLocalGravity.at(ship, ship.getTransform(), player, feet.add(0.0, 30.0, 0.0));
				helper.assertTrue(far.distanceTo(new Vec3(0.0, -0.08, 0.0)) < 1.0e-9, "champ de la station seul : " + far);
			})
			.thenExecute(() -> {
				helper.getLevel().getServer().getPlayerList().remove(player);
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Gravité naturelle partielle (0,25 g, entre y = 320 et y = 1 200 dans l'Overworld), champ artificiel affaibli de moitié : à bord,
	 * naturel plus 0,5 g ; dans une station en plus, le plafond affaibli (0,5 g) vaut pour les deux champs. Vaisseau sur le flanc : le
	 * champ de bord l'emporte, l'attache est permise ; coupé, la gravité naturelle est de côté, elle est refusée ; à plat, toujours
	 * permise. L'écran dit « atténué », et « sans effet » dès 0,5 g.
	 */
	@GameTest(environment = NATURAL_OFF, maxTicks = 200)
	public void partialNaturalGravityAddsToTheFields(GameTestHelper helper) {
		ShipEntity ship = generatorShip(helper);
		GravityGeneratorBlockEntity station = station(helper, 1.0F);
		GravityGeneratorBlockEntity onBoard = hosted(helper, ship);
		BlockPos deck = BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(helper.absolutePos(new BlockPos(3, 1, 3)))));
		Vec3 feet = new Vec3(deck.getX() + 0.5, deck.getY() + 1.0, deck.getZ() + 0.5);
		ShipTransform level = ship.getTransform();
		ShipTransform side = new ShipTransform(level.position(), new Quaterniond().rotationZ(Math.PI / 2.0), level.centerOfMass());
		// Dans la boîte du champ de bord, l'un dans le champ de la station, l'autre au-dessus d'elle (seule la position monde les sépare).
		ItemEntity both = item(helper, 3.5, 3.0, 3.5);
		ItemEntity alone = item(helper, 3.5, 20.0, 3.5);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ship.gravityFields().activeCount() == 1 && station.isActive(), "champs pas encore actifs"))
			.thenExecute(() -> {
				TestHooks.setNaturalGravity(0.25);
				try {
					double g = 0.04;
					assertGravity(helper, ShipLocalGravity.at(ship, level, alone, feet), new Vec3(0.0, -0.75 * g, 0.0), "champ de bord et gravité naturelle, à plat");
					assertGravity(helper, ShipLocalGravity.at(ship, side, alone, feet), new Vec3(-0.25 * g, -0.5 * g, 0.0), "champ de bord et gravité naturelle, sur le flanc");
					assertGravity(helper, ShipLocalGravity.at(ship, level, both, feet), new Vec3(0.0, -0.75 * g, 0.0), "les deux champs et gravité naturelle, à plat");
					helper.assertTrue(ShipLocalGravity.tiltAllowsAttach(ship, level, alone, feet), "attache à plat refusée");
					helper.assertTrue(ShipLocalGravity.tiltAllowsAttach(ship, side, alone, feet), "attache sur le flanc refusée malgré le champ de bord");
					helper.assertTrue(!ShipLocalGravity.tiltAllowsAttach(ship, side, alone, feet.add(0.0, 6.0, 0.0)), "attache sur le flanc permise hors du champ de bord");
					helper.assertValueEqual(onBoard.status(), GravityGeneratorBlockEntity.Status.ATTENUATED, "état à 0,25 g, à bord");
					helper.assertValueEqual(station.status(), GravityGeneratorBlockEntity.Status.ATTENUATED, "état à 0,25 g, dans la station");
					TestHooks.setNaturalGravity(0.5);
					helper.assertValueEqual(onBoard.status(), GravityGeneratorBlockEntity.Status.CANCELLED, "état à 0,5 g");
				} finally {
					TestHooks.setNaturalGravity(0.0);
				}
				both.discard();
				alone.discard();
				ship.discard();
			})
			.thenSucceed();
	}

	private static void assertGravity(GameTestHelper helper, Vec3 actual, Vec3 expected, String label) {
		helper.assertTrue(actual.distanceTo(expected) < 1.0e-9, label + " : " + actual + ", attendu " + expected);
	}

	// --- Champ d'un vaisseau, hors de ce vaisseau --------------------------------------------------------------------

	/**
	 * Champ actif de 1 g inscrit directement à bord, vers le bas local, centré sur {@code center} : sans générateur ni énergie, donc un
	 * pont vraiment nu et un champ actif tout de suite.
	 */
	static void field(ShipEntity ship, BlockPos center, int hx, int hy, int hz) {
		ship.gravityFields().put(center, new GravityFieldSpec(center, Direction.DOWN, hx, hy, hz, 1.0F, true));
	}

	/** Vaisseau ancré d'un bloc, en {@code origin} (relatif), tourné de {@code degrees} autour de Z sur place. */
	static ShipEntity singleBlock(GameTestHelper helper, BlockPos origin, double degrees) {
		ShipEntity ship = TopologyTests.spawn(helper, DockingTests.blocks(BlockPos.ZERO, DockingTests.armor()), origin);
		ship.setAnchored(true);
		ship.setPose(ship.getTransform().position(), new Quaterniond().rotationZ(Math.toRadians(degrees)));
		return ship;
	}

	/** Gravité locale attendue à bord de {@code ship} sous une gravité {@code world} (axes du monde). */
	private static Vec3 localOf(ShipEntity ship, Vec3 world) {
		return ship.getTransform().toLocalDir(world);
	}

	/**
	 * Joueur attaché à un vaisseau sans générateur, sur le flanc dans le champ d'un autre : il ressent 1 g vers le bas du générateur,
	 * dans le repère du vaisseau qui le porte.
	 */
	@GameTest(environment = NATURAL_OFF, maxTicks = 20)
	public void playerAboardAnotherShipFeelsTheField(GameTestHelper helper) {
		ShipEntity source = singleBlock(helper, new BlockPos(1, 1, 1), 0.0);
		ShipEntity carrier = singleBlock(helper, new BlockPos(3, 3, 3), 90.0);
		field(source, BlockPos.ZERO, 4, 5, 4);
		Vec3 feet = new Vec3(0.5, 1.0, 0.5);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		try {
			helper.assertTrue(ServerShipAttachments.serverAttach(player, carrier, feet, 0.0F, 0.0F), "attache refusée");
			assertGravity(helper, ShipLocalGravity.at(carrier, carrier.getTransform(), player, feet), localOf(carrier, new Vec3(0.0, -0.08, 0.0)),
				"à bord d'un vaisseau sur le flanc, dans le champ d'un autre");
			assertGravity(helper, ShipLocalGravity.at(carrier, carrier.getTransform(), player, feet), new Vec3(-0.08, 0.0, 0.0), "même vecteur, écrit à la main");
		} finally {
			helper.getLevel().getServer().getPlayerList().remove(player);
			source.discard();
			carrier.discard();
		}
		helper.succeed();
	}

	/**
	 * Tête d'un rotor couché monté sur le vaisseau du générateur : c'est un autre vaisseau, son occupant ressent quand même le champ.
	 * La tête tourne, le vecteur local tourne à l'inverse : la gravité reste dirigée vers le bas du générateur.
	 */
	@GameTest(environment = NATURAL_OFF, maxTicks = 300)
	public void rotorHeadFeelsTheFieldOfItsShip(GameTestHelper helper) {
		ShipEntity ship = JointTests.shipWithBase(helper, new BlockPos(2, 3, 2), ModBlocks.ROTOR, Direction.SOUTH, 1, storage -> {
			// Rien sous la tête : ses coins balaient la case du dessous en tournant.
			TopologyTests.box(storage, new BlockPos(0, 0, 2), new BlockPos(2, 0, 2), Blocks.AIR.defaultBlockState());
		});
		ship.setAnchored(true);
		field(ship, JointTests.SHIP_BASE, 3, 3, 3);
		JointBaseBlockEntity base = JointTests.shipBase(helper, ship);
		ItemEntity probe = item(helper, 3.5, 5.5, 4.5);
		Vec3 feet = new Vec3(0.5, 1.0, 0.5);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(JointTests.head(helper, base) != null, "tête pas encore apparue"))
			.thenExecute(() -> base.setVelocity(1.0))
			.thenWaitUntil(() -> helper.assertTrue(base.value() > 1.0, "rotor pas encore tourné : " + base.value()))
			.thenExecute(() -> {
				ShipEntity head = JointTests.requireHead(helper, base);
				Vec3 local = ShipLocalGravity.at(head, head.getTransform(), probe, feet);
				assertGravity(helper, local, localOf(head, new Vec3(0.0, -0.04, 0.0)), "sur la tête du rotor");
				helper.assertTrue(local.distanceTo(new Vec3(0.0, -0.04, 0.0)) > 0.02, "le vecteur local n'a pas tourné avec la tête : " + local);
				probe.discard();
				JointTests.discardHead(helper, base);
				ship.discard();
			})
			.thenSucceed();
	}

	/** Objet lâché sur un vaisseau amarré à celui du générateur : embarqué par le vaisseau amarré, posé dessus sous 1 g. */
	@GameTest(environment = NATURAL_OFF, maxTicks = 80)
	public void itemOnADockedShipFeelsTheField(GameTestHelper helper) {
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(2, 2, 3), DockingTests.simpleA(), DockingTests.simpleB(), new Vector3d(), 0.0);
		// Ancrés le temps du verrouillage : l'environnement ne coupe que la gravité des entités, pas celle des vaisseaux.
		pair.a().setAnchored(true);
		pair.b().setAnchored(true);
		field(pair.a(), BlockPos.ZERO, 4, 4, 2);
		ItemEntity[] dropped = new ItemEntity[1];
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				helper.assertValueEqual(DockingTests.docking(helper).lockForTests(pair.a(), DockingTests.CONNECTOR_A, pair.b(), DockingTests.CONNECTOR_B),
					DockingService.LockResult.LOCKED, "verrouillage");
				dropped[0] = drop(helper, pair.b(), new BlockPos(1, 0, 0));
			})
			.thenExecuteAfter(40, () -> {
				assertOnDeck(helper, dropped[0], new BlockPos(1, 0, 0), "vaisseau amarré");
				ShipAttachment attachment = ShipAttachable.of(dropped[0]);
				helper.assertValueEqual(attachment.shipId, pair.b().getId(), "vaisseau porteur");
				assertGravity(helper, ShipLocalGravity.at(pair.b(), pair.b().getTransform(), dropped[0], attachment.feet), new Vec3(0.0, -0.04, 0.0), "vaisseau amarré");
				dropped[0].discard();
				pair.a().discard();
				pair.b().discard();
			})
			.thenSucceed();
	}

	/** Objet sur un sol du monde (station sans générateur) dans la boîte du champ d'un vaisseau : il y tombe ; hors de la boîte, il flotte. */
	@GameTest(environment = NATURAL_OFF, maxTicks = 60)
	public void itemOnAWorldFloorFeelsTheShipField(GameTestHelper helper) {
		ShipEntity ship = singleBlock(helper, new BlockPos(1, 5, 1), 0.0);
		field(ship, BlockPos.ZERO, 3, 5, 3);
		BlockPos floor = new BlockPos(3, 1, 3);
		helper.setBlock(floor, ModBlocks.LIGHT_ARMOR_BLOCK);
		ItemEntity inside = item(helper, 3.5, 3.0, 3.5);
		ItemEntity outside = item(helper, 6.5, 3.0, 6.5);
		double startY = outside.getY();
		assertVertical(helper, inside, 0.04, "dans la boîte");
		assertVertical(helper, outside, 0.0, "hors de la boîte");
		helper.runAfterDelay(30, () -> {
			helper.assertTrue(inside.onGround() && Math.abs(inside.getY() - helper.absolutePos(floor.above()).getY()) < 1.0e-6, "objet pas posé sur le sol : "
				+ inside.position());
			assertVertical(helper, inside, 0.04, "posé, dans la boîte");
			helper.assertTrue(Math.abs(outside.getY() - startY) < 1.0e-6, "l'objet hors de la boîte a bougé");
			inside.discard();
			outside.discard();
			ship.discard();
			helper.succeed();
		});
	}

	private static void assertVertical(GameTestHelper helper, Entity entity, double expected, String label) {
		helper.assertTrue(Math.abs(entity.getGravity() - expected) < 1.0e-9, "gravité " + label + " : " + entity.getGravity() + ", attendu " + expected);
	}

	/** Objet, cochon et villageois lâchés 4 blocs au-dessus du pont d'un vaisseau à plat : ils tombent dessus et y sont embarqués. */
	@GameTest(environment = NATURAL_OFF, maxTicks = 100)
	public void entitiesFallOnTheDeckOfALevelShip(GameTestHelper helper) {
		entitiesFallOnTheDeck(helper, 0.0);
	}

	/** Comme {@link #entitiesFallOnTheDeckOfALevelShip}, vaisseau penché de 45°. */
	@GameTest(environment = NATURAL_OFF, maxTicks = 100)
	public void entitiesFallOnTheDeckOfATiltedShip(GameTestHelper helper) {
		entitiesFallOnTheDeck(helper, 45.0);
	}

	/** Comme {@link #entitiesFallOnTheDeckOfALevelShip}, vaisseau sur le flanc. */
	@GameTest(environment = NATURAL_OFF, maxTicks = 100)
	public void entitiesFallOnTheDeckOfAShipOnItsSide(GameTestHelper helper) {
		entitiesFallOnTheDeck(helper, 90.0);
	}

	/** Comme {@link #entitiesFallOnTheDeckOfALevelShip}, vaisseau retourné. */
	@GameTest(environment = NATURAL_OFF, maxTicks = 100)
	public void entitiesFallOnTheDeckOfAnUpturnedShip(GameTestHelper helper) {
		entitiesFallOnTheDeck(helper, 180.0);
	}

	/**
	 * Un pont nu (rien n'en dépasse, le cas d'un générateur encastré) et un pont à murets, haut au-dessus des murs de la zone de test :
	 * objet, créature basse et créature haute lâchés sans vitesse à 4 blocs, donc hors du vaisseau, sont embarqués et posés après 60 ticks.
	 */
	private static void entitiesFallOnTheDeck(GameTestHelper helper, double degrees) {
		ShipEntity[] ships = new ShipEntity[2];
		Entity[][] dropped = new Entity[2][];
		for (int i = 0; i < ships.length; i++) {
			ShipEntity ship = CarriedEntitiesGameTests.deck(helper, 5, i == 1);
			ship.setAnchored(true);
			// Pont et entités centrés sur la zone de test : sur le flanc, elles tombaient 2 blocs à côté, dans un chunk voisin qui ne
			// tourne pas (seuls ceux de la zone sont forcés) selon la place donnée au test.
			Quaterniond rotation = new Quaterniond().rotationZ(Math.toRadians(degrees));
			Vector3d up = rotation.transform(new Vector3d(0.0, 1.0, 0.0));
			Vec3 middle = helper.absoluteVec(new Vec3(4.0, 0.0, 4.0));
			ship.setPose(new Vector3d(middle.x - 2.25 * up.x, ship.getTransform().position().y() + 14.0 + 20.0 * i, middle.z), rotation);
			field(ship, new BlockPos(2, 0, 2), 3, 6, 3);
			ships[i] = ship;
			Pig pig = EntityTypes.PIG.create(helper.getLevel(), EntitySpawnReason.COMMAND);
			pig.removeFreeWill();
			Villager villager = EntityTypes.VILLAGER.create(helper.getLevel(), EntitySpawnReason.COMMAND);
			villager.removeFreeWill();
			ItemEntity item = new ItemEntity(helper.getLevel(), 0.0, 0.0, 0.0, new ItemStack(Items.IRON_INGOT), 0.0, 0.0, 0.0);
			item.setPickUpDelay(1000);
			dropped[i] = new Entity[] {item, pig, villager};
			centerAt(item, ship, new Vec3(1.7, 5.0, 2.5));
			centerAt(pig, ship, new Vec3(3.1, 5.0, 3.3));
			centerAt(villager, ship, new Vec3(2.6, 5.0, 1.6));
			for (Entity entity : dropped[i]) {
				helper.assertTrue(helper.getLevel().addFreshEntity(entity), "entité ajoutée : " + entity);
			}
		}
		helper.runAfterDelay(60, () -> {
			for (int i = 0; i < ships.length; i++) {
				for (Entity entity : dropped[i]) {
					String label = entity.getType().toShortString() + ", pont " + (i == 0 ? "nu" : "à murets") + " penché de " + degrees + "°";
					helper.assertTrue(CarriedEntities.isCarried(entity), "pas embarqué : " + label + ", centre local "
						+ ships[i].getTransform().toLocal(entity.getBoundingBox().getCenter()));
					ShipAttachment attachment = ShipAttachable.of(entity);
					helper.assertTrue(attachment.onGround && Math.abs(attachment.feet.y - 1.0) < 1.0e-6, "pas posé sur le pont : " + label + " : "
						+ attachment.feet);
				}
			}
			for (int i = 0; i < ships.length; i++) {
				for (Entity entity : dropped[i]) {
					entity.discard();
				}
				ships[i].discard();
			}
			helper.succeed();
		});
	}

	/** Place l'entité, centre de sa boîte au point local {@code local} du vaisseau. */
	private static void centerAt(Entity entity, ShipEntity ship, Vec3 local) {
		Vec3 center = ship.getTransform().toWorld(local);
		entity.setPos(center.x, center.y - entity.getBbHeight() * 0.5, center.z);
	}

	/**
	 * TNT amorcée, flèche et orbe d'expérience sans vitesse, au-dessus d'un vaisseau sur le flanc puis retourné : un tick plus tard, leur
	 * vitesse est celle d'un tick de chute vanilla, dirigée vers le bas du générateur.
	 */
	@GameTest(environment = NATURAL_OFF, maxTicks = 20)
	public void projectilesAccelerateTowardsTheGeneratorsDown(GameTestHelper helper) {
		ShipEntity ship = singleBlock(helper, new BlockPos(3, 12, 3), 0.0);
		field(ship, BlockPos.ZERO, 3, 3, 3);
		ServerLevel level = helper.getLevel();
		for (double degrees : new double[] {0.0, 90.0, 180.0}) {
			ship.setPose(ship.getTransform().position(), new Quaterniond().rotationZ(Math.toRadians(degrees)));
			Vec3 down = ship.getTransform().toWorldDir(new Vec3(0.0, -1.0, 0.0));
			Entity[] entities = {EntityTypes.TNT.create(level, EntitySpawnReason.COMMAND), EntityTypes.ARROW.create(level, EntitySpawnReason.COMMAND),
				EntityTypes.EXPERIENCE_ORB.create(level, EntitySpawnReason.COMMAND)};
			// Un tick de chute vanilla : TNT et orbe freinées après la gravité, flèche avant.
			double[] expected = {0.04 * 0.98F, 0.05, 0.03 * 0.98F};
			for (int i = 0; i < entities.length; i++) {
				centerAt(entities[i], ship, new Vec3(0.5, 3.0, 0.5));
				entities[i].setDeltaMovement(Vec3.ZERO);
				entities[i].tick();
				Vec3 velocity = entities[i].getDeltaMovement();
				helper.assertTrue(velocity.distanceTo(down.scale(expected[i])) < 1.0e-6, entities[i].getType().toShortString() + ", vaisseau tourné de " + degrees
					+ "° : vitesse " + velocity + ", attendue " + down.scale(expected[i]));
				entities[i].discard();
			}
		}
		ship.discard();
		helper.succeed();
	}

	/** Deux vaisseaux à 1 g de sens opposés : le joueur attaché à l'un ne pèse plus rien ; hors du champ de l'autre, il pèse 1 g. */
	@GameTest(environment = NATURAL_OFF, maxTicks = 20)
	public void opposedShipFieldsCancel(GameTestHelper helper) {
		ShipEntity level = singleBlock(helper, new BlockPos(2, 1, 3), 0.0);
		ShipEntity upturned = singleBlock(helper, new BlockPos(4, 5, 3), 180.0);
		field(level, BlockPos.ZERO, 4, 6, 4);
		field(upturned, BlockPos.ZERO, 4, 6, 4);
		Vec3 feet = new Vec3(0.5, 1.0, 0.5);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		try {
			helper.assertTrue(ServerShipAttachments.serverAttach(player, level, feet, 0.0F, 0.0F), "attache refusée");
			assertGravity(helper, ShipLocalGravity.at(level, level.getTransform(), player, feet), Vec3.ZERO, "champs opposés");
			upturned.gravityFields().remove(BlockPos.ZERO);
			assertGravity(helper, ShipLocalGravity.at(level, level.getTransform(), player, feet), new Vec3(0.0, -0.08, 0.0), "champ de bord seul");
		} finally {
			helper.getLevel().getServer().getPlayerList().remove(player);
			level.discard();
			upturned.discard();
		}
		helper.succeed();
	}

	/** Deux vaisseaux à 1 g de même sens : 1 g en tout pour un objet qui n'est à bord d'aucun. */
	@GameTest(environment = NATURAL_OFF, maxTicks = 20)
	public void parallelShipFieldsStayWithinOneG(GameTestHelper helper) {
		ShipEntity first = singleBlock(helper, new BlockPos(2, 1, 3), 0.0);
		ShipEntity second = singleBlock(helper, new BlockPos(5, 1, 3), 0.0);
		field(first, BlockPos.ZERO, 3, 4, 3);
		field(second, BlockPos.ZERO, 3, 4, 3);
		ItemEntity item = item(helper, 4.0, 4.0, 3.5);
		assertVertical(helper, item, 0.04, "sous deux champs de même sens");
		item.discard();
		first.discard();
		second.discard();
		helper.succeed();
	}

	/**
	 * Le même point, à bord ou non : la gravité ressentie dans le monde ({@link EntityGravity#felt}) et celle du repère du vaisseau, ramenée
	 * dans le monde, sont le même vecteur, quelles que soient les poses, avec deux champs, une station et une gravité naturelle partielle.
	 */
	@GameTest(environment = NATURAL_OFF, maxTicks = 200)
	public void gravityIsTheSameAboardAndOutside(GameTestHelper helper) {
		GravityGeneratorBlockEntity station = station(helper, 0.6F);
		ShipEntity carrier = singleBlock(helper, new BlockPos(3, 3, 3), 0.0);
		ShipEntity other = singleBlock(helper, new BlockPos(5, 5, 5), 0.0);
		field(carrier, BlockPos.ZERO, 3, 3, 3);
		field(other, BlockPos.ZERO, 4, 4, 4);
		ItemEntity item = item(helper, 4.5, 4.6, 4.5);
		ItemEntity afar = item(helper, 4.5, 24.6, 4.5);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(station.isActive(), "station pas encore active : " + station.status()))
			.thenExecute(() -> {
				Quaterniond[] rotations = {new Quaterniond(), new Quaterniond().rotationXYZ(0.4, 1.1, -0.8), new Quaterniond().rotationXYZ(2.6, -0.5, 1.7),
					new Quaterniond().rotationZ(Math.PI)};
				try {
					for (double natural : new double[] {0.0, 0.2, 0.5}) {
						TestHooks.setNaturalGravity(natural);
						for (int i = 0; i < rotations.length; i++) {
							carrier.setPose(carrier.getTransform().position(), rotations[i]);
							other.setPose(other.getTransform().position(), rotations[(i + 1) % rotations.length]);
							Vec3 half = new Vec3(0.0, item.getBbHeight() * 0.5, 0.0);
							Vec3 local = carrier.getTransform().toLocal(item.position().add(half)).subtract(half);
							Vec3 aboard = carrier.getTransform().toWorldDir(ShipLocalGravity.at(carrier, carrier.getTransform(), item, local));
							Vec3 felt = EntityGravity.felt(item);
							assertGravity(helper, aboard, felt, "pose " + i + ", gravité naturelle " + natural);
							assertVertical(helper, item, Math.max(0.0, -felt.y), "vers le bas, pose " + i + ", gravité naturelle " + natural);
							helper.assertTrue(Math.abs(EntityGravity.feltStrength(item) - felt.length()) < 1.0e-12, "norme");
							helper.assertTrue(Math.abs(EntityGravity.feltStrengthAt(afar, item.position()) - felt.length()) < 1.0e-12, "norme, jugée de loin");
							helper.assertTrue(EntityGravity.shipFields(item) == null == (natural == 0.5), "champs des vaisseaux sous " + natural + " g naturel");
						}
					}
				} finally {
					TestHooks.setNaturalGravity(0.0);
				}
				item.discard();
				afar.discard();
				carrier.discard();
				other.discard();
			})
			.thenSucceed();
	}

	/**
	 * L'index des champs suit le vaisseau : déplacé de 100 blocs, tourné, champ réduit, coupé, vaisseau retiré. Le champ n'agit plus à
	 * l'ancien endroit et l'index ne garde rien ; désassemblé avec un générateur couché, plus aucun champ non plus.
	 */
	@GameTest(environment = NATURAL_OFF, maxTicks = 20)
	public void fieldIndexFollowsTheShip(GameTestHelper helper) {
		int before = ShipManager.get(helper.getLevel()).fieldShips();
		ShipEntity ship = singleBlock(helper, new BlockPos(3, 3, 3), 0.0);
		ItemEntity item = item(helper, 3.5, 6.0, 3.5);
		assertVertical(helper, item, 0.0, "sans champ");
		helper.assertValueEqual(ShipManager.get(helper.getLevel()).fieldShips(), before, "vaisseau sans champ hors de l'index");
		field(ship, BlockPos.ZERO, 1, 4, 1);
		assertVertical(helper, item, 0.04, "champ posé");
		helper.assertValueEqual(ShipManager.get(helper.getLevel()).fieldShips(), before + 1, "vaisseau dans l'index");
		helper.assertValueEqual(EntityGravity.shipFields(item).strongest(), ship, "vaisseau qui attire");
		Vector3d start = new Vector3d(ship.getTransform().position());
		ship.setPose(new Vector3d(start).add(0.0, 100.0, 0.0), new Quaterniond());
		assertVertical(helper, item, 0.0, "vaisseau parti 100 blocs plus haut");
		item.setPos(item.getX(), item.getY() + 100.0, item.getZ());
		assertVertical(helper, item, 0.04, "objet au nouvel endroit");
		ship.setPose(ship.getTransform().position(), new Quaterniond().rotationZ(Math.PI / 2.0));
		assertVertical(helper, item, 0.0, "boîte tournée avec le vaisseau");
		ship.setPose(start, new Quaterniond());
		item.setPos(item.getX(), item.getY() - 100.0, item.getZ());
		assertVertical(helper, item, 0.04, "vaisseau revenu");
		field(ship, BlockPos.ZERO, 1, 1, 1);
		assertVertical(helper, item, 0.0, "champ réduit");
		field(ship, BlockPos.ZERO, 1, 4, 1);
		ship.gravityFields().put(BlockPos.ZERO, new GravityFieldSpec(BlockPos.ZERO, Direction.DOWN, 1, 4, 1, 1.0F, false));
		assertVertical(helper, item, 0.0, "champ coupé");
		helper.assertValueEqual(ShipManager.get(helper.getLevel()).fieldShips(), before, "champ coupé : vaisseau hors de l'index");
		field(ship, BlockPos.ZERO, 1, 4, 1);
		assertVertical(helper, item, 0.04, "champ remis");
		ship.discard();
		assertVertical(helper, item, 0.0, "vaisseau retiré");
		helper.assertValueEqual(ShipManager.get(helper.getLevel()).fieldShips(), before, "vaisseau retiré : hors de l'index");
		item.discard();
		helper.succeed();
	}

	/** Désassemblé, un générateur couché n'agit plus : son champ de bord sort de l'index, et dans le monde il est sans effet. */
	@GameTest(environment = NATURAL_OFF, maxTicks = 200)
	public void disassembledLyingGeneratorStopsActing(GameTestHelper helper) {
		helper.setBlock(new BlockPos(3, 1, 3), ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(new BlockPos(3, 2, 3), ModBlocks.GRAVITY_GENERATOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		helper.setBlock(new BlockPos(4, 2, 3), ModBlocks.BATTERY);
		helper.getBlockEntity(new BlockPos(4, 2, 3), BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		ShipOperationResult assembled = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(3, 1, 3)));
		helper.assertTrue(assembled.success(), "assemblage refusé : " + assembled.message().getString());
		ShipEntity ship = assembled.ship();
		ship.setAnchored(true);
		BlockPos local = BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(helper.absolutePos(new BlockPos(3, 2, 3)))));
		TopologyTests.hosted(helper, ship, local, GravityGeneratorBlockEntity.class).configure(2, 4, 2, 1.0F, true);
		ItemEntity item = item(helper, 3.5, 5.0, 3.5);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ship.gravityFields().activeCount() == 1, "champ de bord inactif"))
			.thenExecute(() -> {
				assertGravity(helper, EntityGravity.felt(item), new Vec3(0.0, 0.0, 0.04), "générateur couché à bord : de côté");
				ship.setAnchored(false);
				ShipOperationResult result = ShipDisassembler.disassemble(ship);
				helper.assertTrue(result.success(), "désassemblage refusé : " + result.message().getString());
				assertGravity(helper, EntityGravity.felt(item), Vec3.ZERO, "désassemblé");
			})
			.thenExecuteAfter(20, () -> {
				assertGravity(helper, EntityGravity.felt(item), Vec3.ZERO, "désassemblé, générateur du monde alimenté");
				item.discard();
			})
			.thenSucceed();
	}

	/**
	 * Gravité naturelle de 0,25 g, objet qui n'est à bord d'aucun vaisseau : champ affaibli de moitié, à plat (0,75 g vers le bas) comme sur
	 * le flanc (0,25 g vers le bas et 0,5 g de côté) ; dès 0,5 g naturel, le champ est nul.
	 */
	@GameTest(environment = NATURAL_OFF, maxTicks = 20)
	public void partialNaturalGravityOutsideTheShip(GameTestHelper helper) {
		ShipEntity ship = singleBlock(helper, new BlockPos(3, 3, 3), 0.0);
		field(ship, BlockPos.ZERO, 4, 4, 4);
		ItemEntity item = item(helper, 3.5, 5.0, 3.5);
		try {
			TestHooks.setNaturalGravity(0.25);
			assertGravity(helper, EntityGravity.felt(item), new Vec3(0.0, -0.75 * 0.04, 0.0), "à plat sous 0,25 g");
			assertVertical(helper, item, 0.75 * 0.04, "à plat sous 0,25 g");
			ship.setPose(ship.getTransform().position(), new Quaterniond().rotationZ(Math.PI / 2.0));
			assertGravity(helper, EntityGravity.felt(item), new Vec3(0.5 * 0.04, -0.25 * 0.04, 0.0), "sur le flanc sous 0,25 g");
			assertVertical(helper, item, 0.25 * 0.04, "sur le flanc sous 0,25 g");
			TestHooks.setNaturalGravity(0.5);
			assertGravity(helper, EntityGravity.felt(item), new Vec3(0.0, -0.5 * 0.04, 0.0), "champ nul sous 0,5 g");
		} finally {
			TestHooks.setNaturalGravity(0.0);
			item.discard();
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Ce que la part de côté ne touche pas : objet au sol que l'adhérence retient (champ penché de 25°), bateau (sa physique suppose le bas
	 * du monde ; il garde la part vers le bas). Penché de 60°, l'objet glisse.
	 */
	@GameTest(environment = NATURAL_OFF, maxTicks = 60)
	public void sidewaysPullRespectsGripAndVehicles(GameTestHelper helper) {
		BlockPos.betweenClosed(new BlockPos(1, 1, 1), new BlockPos(6, 1, 6)).forEach(pos -> helper.setBlock(pos, ModBlocks.LIGHT_ARMOR_BLOCK));
		ShipEntity ship = singleBlock(helper, new BlockPos(3, 5, 3), 25.0);
		field(ship, BlockPos.ZERO, 5, 5, 5);
		ItemEntity item = item(helper, 3.5, 2.0, 3.5);
		Boat boat = EntityTypes.OAK_BOAT.create(helper.getLevel(), EntitySpawnReason.COMMAND);
		centerAt(boat, ship, new Vec3(0.5, 3.0, 0.5));
		helper.assertTrue(Math.abs(boat.getGravity() - 0.04 * Math.cos(Math.toRadians(25.0))) < 1.0e-9, "part vers le bas d'un bateau : " + boat.getGravity());
		EntityGravity.pullAside(boat);
		helper.assertValueEqual(boat.getDeltaMovement(), Vec3.ZERO, "bateau tiré de côté");
		double[] startX = new double[1];
		helper.startSequence()
			.thenExecuteAfter(10, () -> {
				helper.assertTrue(item.onGround(), "objet pas posé");
				startX[0] = item.getX();
			})
			.thenExecuteAfter(15, () -> {
				// Reste du glissement de sa chute, freiné par le sol ; sans adhérence, il ferait plus d'un demi-bloc.
				helper.assertTrue(Math.abs(item.getX() - startX[0]) < 0.01, "objet retenu par l'adhérence, il a glissé de " + (item.getX() - startX[0]));
				ship.setPose(ship.getTransform().position(), new Quaterniond().rotationZ(Math.toRadians(60.0)));
			})
			.thenExecuteAfter(15, () -> {
				helper.assertTrue(item.getX() > startX[0] + 0.5, "champ penché de 60° : l'objet ne glisse pas (" + (item.getX() - startX[0]) + ")");
				item.discard();
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Joueur hors du vaisseau, dans son champ, jetpack éteint : le serveur lui compte 1 g dans n'importe quelle direction, et ne simule pas
	 * sa chute à sa place quand vanilla ne sait pas la faire (vaisseau penché ou lancé, joueur en l'air). Vaisseau à plat et immobile,
	 * ou joueur debout sur un sol : physique vanilla.
	 */
	@GameTest(environment = NATURAL_OFF, maxTicks = 20)
	public void playerFallOutsideTheShipIsDrivenByTheClient(GameTestHelper helper) {
		ShipEntity ship = singleBlock(helper, new BlockPos(3, 3, 3), 0.0);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 5, 3), "champ-" + UUID.randomUUID().toString().substring(0, 6));
		SuitService.runtime(player).set(SuitState.JETPACK_ON, false);
		try {
			Vec3 at = helper.absoluteVec(new Vec3(3.5, 5.0, 3.5));
			player.snapTo(at.x, at.y, at.z, 0.0F, 0.0F);
			helper.assertTrue(SuitMotion.clientDriven(player), "sans champ : dérive, menée par le client");
			field(ship, BlockPos.ZERO, 4, 4, 4);
			for (double degrees : new double[] {0.0, 45.0, 90.0, 180.0}) {
				ship.setPose(ship.getTransform().position(), new Quaterniond().rotationZ(Math.toRadians(degrees)));
				double felt = FreeFlightRules.feltGravity(player, null, null, null);
				helper.assertTrue(Math.abs(felt - 0.08) < 1.0e-9, "gravité ressentie, vaisseau penché de " + degrees + "° : " + felt);
				helper.assertFalse(PlayerImpacts.drifting(player, null, null), "dérive dans le champ, vaisseau penché de " + degrees + "°");
				helper.assertValueEqual(SuitMotion.clientDriven(player), degrees != 0.0, "chute menée par le client, vaisseau penché de " + degrees + "°");
			}
			helper.setBlock(new BlockPos(3, 4, 3), ModBlocks.LIGHT_ARMOR_BLOCK);
			helper.assertFalse(SuitMotion.clientDriven(player), "debout sur un sol : vanilla");
			helper.setBlock(new BlockPos(3, 4, 3), Blocks.AIR);
			ship.setPose(ship.getTransform().position(), new Quaterniond());
			ship.setAnchored(false);
			ship.setVelocity(new Vector3d(0.0, 0.0, 20.0));
			helper.assertTrue(SuitMotion.clientDriven(player), "vaisseau à plat lancé à 20 m/s : mené par le client");
		} finally {
			ConstructionTests.remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/** Un tick du serveur pour un joueur fictif que son dernier paquet disait en l'air : combinaison (fin de niveau), puis connexion. */
	private static void floatingTick(ServerPlayer player, long now) {
		((ServerGamePacketListenerImplAccessor) player.connection).spacecraft$setClientFloating(true);
		SuitTicker.tickPlayer(player.level(), player, now);
		player.connection.tick();
	}

	private static int flyingTicks(ServerPlayer player) {
		return ((ServerGamePacketListenerImplAccessor) player.connection).spacecraft$aboveGroundTicks();
	}

	private static boolean connected(ServerPlayer player) {
		return player.level().getServer().getPlayerList().getPlayers().contains(player);
	}

	/**
	 * Contrôle de vol vanilla ({@code multiplayer.disconnect.flying}) : 100 ticks de dérive en apesanteur, puis entrée par déplacement dans
	 * le champ d'un vaisseau : le joueur reste connecté. Sous gravité, un joueur qui y plane sans jetpack reste compté, et expulsé au-delà de
	 * 80 ticks.
	 */
	@GameTest(environment = NATURAL_OFF, maxTicks = 20)
	public void longDriftIsForgottenButHoveringUnderGravityIsNot(GameTestHelper helper) {
		longDrift(helper);
	}

	/** Même oubli en orbite basse : à 0,04 g naturel, le client dérive sans tomber ({@code ZeroGravityDrift}), vanilla compte déjà. */
	@GameTest(environment = NATURAL_OFF, maxTicks = 20)
	public void longDriftInFaintGravityIsForgotten(GameTestHelper helper) {
		TestHooks.setNaturalGravity(0.04);
		try {
			longDrift(helper);
		} finally {
			TestHooks.setNaturalGravity(0.0);
		}
	}

	private static void longDrift(GameTestHelper helper) {
		ShipEntity ship = singleBlock(helper, new BlockPos(3, 1, 3), 0.0);
		field(ship, BlockPos.ZERO, 2, 2, 2);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 6, 3), "vol-" + UUID.randomUUID().toString().substring(0, 6));
		SuitService.runtime(player).set(SuitState.JETPACK_ON, false);
		long now = helper.getLevel().getGameTime();
		try {
			for (int i = 0; i < 100; i++) {
				floatingTick(player, now);
			}
			helper.assertTrue(connected(player), "expulsé en apesanteur");
			Vec3 inside = player.position().subtract(0.0, 3.5, 0.0);
			player.connection.handleMovePlayer(new ServerboundMovePlayerPacket.Pos(inside, false, false));
			helper.assertTrue(player.position().distanceTo(inside) < 1.0e-6 && player.getGravity() > 0.07, "pas entré dans le champ : " + player.position());
			floatingTick(player, now);
			helper.assertTrue(connected(player), "expulsé à l'entrée dans le champ");
			helper.assertTrue(flyingTicks(player) <= 2, "dérive comptée sous gravité : " + flyingTicks(player) + " ticks");
			int before = flyingTicks(player);
			for (int i = 0; i < 50; i++) {
				floatingTick(player, now);
			}
			helper.assertValueEqual(flyingTicks(player), before + 50, "ticks comptés en planant sous gravité");
			// Limite de vanilla : 80 ticks à 1 g, un peu plus si la gravité est moindre.
			for (int i = 0; i < 40 && connected(player); i++) {
				floatingTick(player, now);
			}
			helper.assertFalse(connected(player), "plane sans jetpack sous gravité : toujours connecté");
		} finally {
			if (connected(player)) {
				ConstructionTests.remove(helper, player);
			}
			ship.discard();
		}
		helper.succeed();
	}

	/** Même oubli pour la monture que pilote le joueur : un bateau à la dérive pendant 200 ticks (160 permis sous sa gravité). */
	@GameTest(environment = NATURAL_OFF, maxTicks = 20)
	public void longDriftOfAPilotedBoatIsForgotten(GameTestHelper helper) {
		ShipEntity ship = singleBlock(helper, new BlockPos(3, 1, 3), 0.0);
		field(ship, BlockPos.ZERO, 2, 2, 2);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(3, 6, 3), "bateau-" + UUID.randomUUID().toString().substring(0, 6));
		SuitService.runtime(player).set(SuitState.JETPACK_ON, false);
		Boat boat = EntityTypes.OAK_BOAT.create(helper.getLevel(), EntitySpawnReason.COMMAND);
		boat.snapTo(player.getX(), player.getY(), player.getZ(), 0.0F, 0.0F);
		helper.getLevel().addFreshEntity(boat);
		long now = helper.getLevel().getGameTime();
		try {
			helper.assertTrue(player.startRiding(boat, true, false) && boat.getControllingPassenger() == player, "le joueur ne pilote pas le bateau");
			for (int i = 0; i < 200; i++) {
				boatFloats(player);
				SuitTicker.tickPlayer(player.level(), player, now);
				player.connection.tick();
			}
			helper.assertTrue(connected(player), "expulsé en apesanteur");
			boat.setPos(boat.getX(), boat.getY() - 3.0, boat.getZ());
			helper.assertTrue(boat.getGravity() > 0.03, "bateau hors du champ : " + boat.getGravity());
			boatFloats(player);
			SuitTicker.tickPlayer(player.level(), player, now);
			player.connection.tick();
			helper.assertTrue(connected(player), "expulsé à l'entrée du bateau dans le champ");
		} finally {
			if (connected(player)) {
				ConstructionTests.remove(helper, player);
			}
			boat.discard();
			ship.discard();
		}
		helper.succeed();
	}

	/** Dernier paquet de monture : en l'air (champ privé de vanilla, sans accesseur dans le mod). */
	private static void boatFloats(ServerPlayer player) {
		try {
			Field floating = ServerGamePacketListenerImpl.class.getDeclaredField("clientVehicleIsFloating");
			floating.setAccessible(true);
			floating.setBoolean(player.connection, true);
		} catch (ReflectiveOperationException e) {
			throw new IllegalStateException(e);
		}
	}

	/** Un projectile tiré de côté ou vers le haut par le champ d'un vaisseau n'est pas perdu en vol libre ({@code VoidDrift}). */
	@GameTest(environment = NATURAL_OFF, maxTicks = 20)
	public void projectilePulledSidewaysIsNotAdrift(GameTestHelper helper) {
		ShipEntity ship = singleBlock(helper, new BlockPos(3, 3, 3), 90.0);
		Snowball ball = new Snowball(EntityTypes.SNOWBALL, helper.getLevel());
		Vec3 at = helper.absoluteVec(new Vec3(3.5, 5.5, 3.5));
		ball.snapTo(at.x, at.y, at.z, 0.0F, 0.0F);
		helper.getLevel().addFreshEntity(ball);
		VoidDrift.sweep(helper.getLevel());
		helper.assertTrue(VoidDrift.isTracked(helper.getLevel(), ball), "sans champ : vol libre");
		for (double degrees : new double[] {90.0, 180.0}) {
			ship.setPose(ship.getTransform().position(), new Quaterniond().rotationZ(Math.toRadians(degrees)));
			field(ship, BlockPos.ZERO, 4, 4, 4);
			VoidDrift.sweep(helper.getLevel());
			helper.assertFalse(VoidDrift.isTracked(helper.getLevel(), ball), "dans le champ, vaisseau penché de " + degrees + "° : encore en vol libre");
			ship.gravityFields().remove(BlockPos.ZERO);
			VoidDrift.sweep(helper.getLevel());
			helper.assertTrue(VoidDrift.isTracked(helper.getLevel(), ball), "champ retiré : vol libre");
		}
		ball.discard();
		ship.discard();
		helper.succeed();
	}

	/** Les champs n'agissent pas sur les vaisseaux sans roue : un vaisseau libre dans le champ d'un autre, en orbite, ne bouge pas. */
	@GameTest(environment = NATURAL_OFF, maxTicks = 60)
	public void shipFieldNeverMovesAnotherShip(GameTestHelper helper) {
		// En orbite (y = 1 300) : l'environnement ne coupe pas la gravité des vaisseaux.
		double lift = 1300.0 - helper.absolutePos(BlockPos.ZERO).getY();
		ShipEntity source = singleBlock(helper, new BlockPos(1, 1, 3), 0.0);
		ShipEntity free = singleBlock(helper, new BlockPos(5, 3, 3), 90.0);
		for (ShipEntity ship : new ShipEntity[] {source, free}) {
			ship.setPose(new Vector3d(ship.getTransform().position()).add(0.0, lift, 0.0), ship.getTransform().rotation());
		}
		field(source, BlockPos.ZERO, 6, 6, 6);
		free.setAnchored(false);
		Vec3 start = free.position();
		helper.runAfterDelay(40, () -> {
			helper.assertTrue(free.getVelocity().length() == 0.0 && free.position().distanceTo(start) < 1.0e-9, "vaisseau déplacé par le champ : vitesse "
				+ free.getVelocity());
			source.discard();
			free.discard();
			helper.succeed();
		});
	}

	// --- État affiché -------------------------------------------------------------------------------------------------

	/**
	 * Au sol de l'Overworld (gravité naturelle pleine), un générateur alimenté n'a aucun effet : l'écran le dit, au lieu d'annoncer un
	 * champ seulement atténué.
	 */
	@GameTest(maxTicks = 200)
	public void generatorOnEarthSaysItHasNoEffect(GameTestHelper helper) {
		GravityGeneratorBlockEntity generator = generator(helper, Direction.UP, true);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(generator.isActive(), "générateur non actif : " + generator.status()))
			.thenExecute(() -> {
				ItemEntity item = item(helper, 1.5, 3.0, 1.5);
				helper.assertTrue(Math.abs(item.getGravity() - 0.04) < 1.0e-9, "gravité naturelle seule : " + item.getGravity());
				item.discard();
				helper.assertValueEqual(generator.status(), GravityGeneratorBlockEntity.Status.CANCELLED, "état affiché");
			})
			.thenSucceed();
	}

	/** Générateur retourné dans une station : il ne tire personne vers le haut, et l'écran le dit au lieu de « Champ actif ». */
	@GameTest(environment = NATURAL_OFF, maxTicks = 200)
	public void upturnedGeneratorSaysItHasNoWorldEffect(GameTestHelper helper) {
		GravityGeneratorBlockEntity generator = generator(helper, Direction.DOWN, true);
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(generator.isActive(), "générateur non actif : " + generator.status()))
			.thenExecute(() -> {
				ItemEntity item = item(helper, 1.5, 3.0, 1.5);
				helper.assertValueEqual(item.getGravity(), 0.0, "gravité d'un objet dans le champ retourné");
				item.discard();
				helper.assertValueEqual(generator.status(), GravityGeneratorBlockEntity.Status.NO_EFFECT_OUTSIDE_SHIP, "état affiché");
			})
			.thenSucceed();
	}
}
