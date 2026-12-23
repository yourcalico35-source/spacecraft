package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.life.GasGeneratorBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.pressure.PressureSettings;
import com.spacecraft.pressure.Room;
import com.spacecraft.pressure.RoomAir;
import com.spacecraft.pressure.RoomAirStatus;
import com.spacecraft.pressure.RoomStatus;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.survival.SuitRuntime;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitSettings;
import com.spacecraft.survival.SuitState;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;

/**
 * Respiration dans une pièce pressurisée : P7 (pièces, bouche d'aération) branché sur P5 (gaz, combinaison), avec un
 * joueur fictif en survie. L'environnement {@code spacecraft-test:unbreathable_air} rend l'overworld irrespirable comme
 * l'espace : seule la pièce fait respirer.
 *
 * <ul>
 *   <li>chaîne réelle : générateur O2/H2 (glace, batterie) → réservoir d'oxygène → bouche → pièce pressurisée → le joueur
 *       respire casque ouvert, sans dégât et sans toucher à sa réserve ;</li>
 *   <li>casque ouvert, il respire l'O2 de la pièce ({@code PressureService#consumeBreath}, une respiration par tick) ;</li>
 *   <li>brèche : la pièce fuit et se vide, le casque se ferme seul, la réserve prend le relais, et l'état de pièce du joueur
 *       ({@code ROOM_AIR}, source du HUD et de l'alerte « pièce dépressurisée ») le dit.</li>
 * </ul>
 *
 * <p>Petite pièce : coquille d'armure légère (1, 1, 1)–(3, 4, 3), intérieur (2, 2, 2) et (2, 3, 2), soit 200 L. Le joueur a
 * les pieds dans la case basse et l'œil dans la case haute. Bouche dans la paroi nord en (2, 2, 1), face vers la pièce,
 * réservoir derrière elle en (2, 2, 0), générateur en (1, 2, 0), batterie en (3, 2, 0) (tous reliés par contact).
 */
public class BreathingGameTests {
	private static final String UNBREATHABLE = "spacecraft-test:unbreathable_air";
	private static final double BREATH = SuitSettings.breathPerTick;
	private static final BlockPos MIN = new BlockPos(1, 1, 1);
	private static final BlockPos MAX = new BlockPos(3, 4, 3);
	private static final BlockPos FEET = new BlockPos(2, 2, 2);
	private static final BlockPos VENT = new BlockPos(2, 2, 1);
	private static final BlockPos TANK = new BlockPos(2, 2, 0);
	private static final BlockPos GENERATOR = new BlockPos(1, 2, 0);
	private static final BlockPos BATTERY = new BlockPos(3, 2, 0);
	private static final BlockPos CEILING = new BlockPos(2, 4, 2);

	/** Coquille, bouche face à la pièce, réservoir d'oxygène derrière elle (rempli à {@code tankLitres}), batterie pleine. */
	private static GasTankBlockEntity buildRoom(GameTestHelper helper, double tankLitres) {
		PressureTests.shell(helper, MIN, MAX, ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(VENT, ModBlocks.AIR_VENT.defaultBlockState().setValue(SEBlock.FACING, Direction.SOUTH));
		helper.setBlock(BATTERY, ModBlocks.BATTERY);
		helper.getBlockEntity(BATTERY, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		return AirVentGameTests.tank(helper, TANK, tankLitres);
	}

	/** Joueur fictif en survie, pieds dans la case basse de la pièce, avec {@code oxygen} L dans sa combinaison. */
	private static ServerPlayer playerInRoom(GameTestHelper helper, double oxygen, boolean helmetClosed) {
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		BlockPos feet = helper.absolutePos(FEET);
		player.snapTo(feet.getX() + 0.5, feet.getY(), feet.getZ() + 0.5, 0.0F, 0.0F);
		suit(player).setOxygen(oxygen);
		suit(player).set(SuitState.HELMET_CLOSED, helmetClosed);
		return player;
	}

	private static SuitRuntime suit(ServerPlayer player) {
		return SuitService.runtime(player);
	}

	private static boolean hasStatus(ServerPlayer player, byte flag) {
		return (suit(player).status() & flag) != 0;
	}

	private static void remove(GameTestHelper helper, ServerPlayer player) {
		helper.getLevel().getServer().getPlayerList().remove(player);
	}

	/** Exécute {@code body} ; en cas d'échec, retire le joueur fictif avant de propager l'erreur. */
	private static void guarded(GameTestHelper helper, ServerPlayer player, Runnable body) {
		try {
			body.run();
		} catch (RuntimeException | Error e) {
			remove(helper, player);
			throw e;
		}
	}

	/**
	 * Chaîne complète : le générateur électrolyse la glace, son oxygène passe par le réservoir et la bouche remplit la
	 * pièce ; dès 50 %, l'air de la pièce se respire. Casque ouvert, le joueur ne subit aucun dégât pendant 100 ticks et sa
	 * réserve ne bouge pas ; son état de pièce (HUD) dit « pièce étanche, pressurisée », environnement irrespirable.
	 */
	@GameTest(environment = UNBREATHABLE, maxTicks = 400)
	public void generatorTankVentAndRoomLetThePlayerBreatheHelmetOpen(GameTestHelper helper) {
		GasTankBlockEntity tank = buildRoom(helper, 0.0);
		helper.setBlock(GENERATOR, ModBlocks.OXYGEN_HYDROGEN_GENERATOR.defaultBlockState().setValue(SEBlock.FACING, Direction.NORTH));
		GasGeneratorBlockEntity generator = helper.getBlockEntity(GENERATOR, GasGeneratorBlockEntity.class);
		generator.setItem(GasGeneratorBlockEntity.SLOT_ICE, new ItemStack(Items.ICE, 64));
		ServerPlayer player = playerInRoom(helper, 50.0, true);
		float[] health = new float[1];
		double[] reserve = new double[1];
		helper.runAfterDelay(5, () -> guarded(helper, player, () ->
			helper.assertTrue(suit(player).has(SuitState.HELMET_CLOSED), "casque fermé tant que la pièce est vide")));
		helper.runAfterDelay(160, () -> guarded(helper, player, () -> {
			Room room = PressureTests.roomAt(helper, FEET);
			helper.assertTrue(room != null && room.status() == RoomStatus.SEALED, "pièce étanche : " + room);
			helper.assertTrue(room.oxygen() >= room.capacity() - 1.0e-6, "pièce remplie par la bouche : " + room.oxygen() + " L");
			helper.assertTrue(tank.litres() > 0.0, "l'oxygène du générateur passe par le réservoir : " + tank.litres());
			helper.assertTrue(generator.iceReserve() > 0.0 || generator.getItem(GasGeneratorBlockEntity.SLOT_ICE).getCount() < 64, "glace consommée");
			helper.assertTrue(hasStatus(player, SuitState.BREATHABLE), "air de la pièce respirable");
			suit(player).set(SuitState.HELMET_CLOSED, false);
			health[0] = player.getHealth();
			reserve[0] = suit(player).oxygen();
		}));
		helper.runAfterDelay(260, () -> {
			try {
				helper.assertTrue(!suit(player).has(SuitState.HELMET_CLOSED), "casque resté ouvert");
				helper.assertTrue(hasStatus(player, SuitState.BREATHABLE) && !hasStatus(player, SuitState.ASPHYXIA), "respiration sans asphyxie");
				helper.assertValueEqual(player.getHealth(), health[0], "santé");
				helper.assertTrue(Math.abs(suit(player).oxygen() - reserve[0]) < 1.0e-9, "réserve de la combinaison intacte : " + suit(player).oxygen());
				RoomAirStatus status = player.getAttached(ModAttachments.ROOM_AIR);
				helper.assertTrue(status != null && status.airKind() == RoomAir.Kind.SEALED
					&& status.percent() >= Math.round(PressureSettings.breathableRoomLevel * 100.0), "état de pièce du HUD : " + status);
				helper.assertTrue(!status.has(RoomAirStatus.BREATHABLE), "environnement irrespirable signalé au HUD");
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	/** Casque ouvert dans une pièce pleine (sans bouche) : la pièce perd une respiration par tick, la réserve rien. */
	@GameTest(environment = UNBREATHABLE, maxTicks = 160)
	public void breathingHelmetOpenConsumesTheRoomOxygen(GameTestHelper helper) {
		PressureTests.shell(helper, MIN, MAX, ModBlocks.LIGHT_ARMOR_BLOCK);
		Room room = PressureTests.compute(helper, FEET);
		helper.assertTrue(room != null && room.status() == RoomStatus.SEALED, "pièce étanche : " + room);
		PressureTests.fill(helper, PressureTests.world(helper), room);
		ServerPlayer player = playerInRoom(helper, 50.0, false);
		double[] start = new double[2];
		helper.runAfterDelay(10, () -> guarded(helper, player, () -> {
			Room current = PressureTests.roomAt(helper, FEET);
			helper.assertTrue(current != null && current.status() == RoomStatus.SEALED, "pièce gardée : " + current);
			start[0] = current.oxygen();
			start[1] = suit(player).oxygen();
		}));
		helper.runAfterDelay(110, () -> {
			try {
				Room current = PressureTests.roomAt(helper, FEET);
				helper.assertTrue(current != null, "pièce disparue");
				double drop = start[0] - current.oxygen();
				helper.assertTrue(drop >= 99 * BREATH - 1.0e-9 && drop <= 101 * BREATH + 1.0e-9,
					String.format(Locale.ROOT, "O2 respiré dans la pièce en 100 ticks : %.5f L (attendu %.5f)", drop, 100 * BREATH));
				helper.assertTrue(Math.abs(suit(player).oxygen() - start[1]) < 1.0e-9, "réserve de la combinaison intacte");
				helper.assertTrue(!suit(player).has(SuitState.HELMET_CLOSED) && !hasStatus(player, SuitState.ASPHYXIA), "casque ouvert, pas d'asphyxie");
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}

	/**
	 * Brèche au plafond d'une pièce pressurisée par sa bouche (réservoir plein) : la pièce fuit et se vide, l'air redevient
	 * irrespirable, le casque se ferme seul et la réserve prend le relais sans asphyxie. La bouche garde la pièce qui fuit
	 * connue (statut « non étanche ») : l'état de pièce du joueur passe à « non étanche », environnement irrespirable, ce qui
	 * déclenche l'alerte « pièce dépressurisée » du HUD.
	 */
	@GameTest(environment = UNBREATHABLE, skyAccess = true, maxTicks = 260)
	public void breachEmptiesTheRoomAndClosesTheHelmet(GameTestHelper helper) {
		GasTankBlockEntity tank = buildRoom(helper, BlockDefinitions.OXYGEN_TANK.capacityLitres());
		// Casque fermé tant que la bouche remplit la pièce (vide au départ), ouvert une fois pleine.
		ServerPlayer player = playerInRoom(helper, 50.0, true);
		double[] reserve = new double[1];
		helper.runAfterDelay(40, () -> guarded(helper, player, () -> {
			Room room = PressureTests.roomAt(helper, FEET);
			helper.assertTrue(room != null && room.status() == RoomStatus.SEALED && room.oxygen() >= room.capacity() - 1.0e-6,
				"pièce pressurisée par la bouche : " + room);
			suit(player).set(SuitState.HELMET_CLOSED, false);
		}));
		helper.runAfterDelay(60, () -> guarded(helper, player, () -> {
			helper.assertTrue(!suit(player).has(SuitState.HELMET_CLOSED) && hasStatus(player, SuitState.BREATHABLE), "casque ouvert, air de la pièce");
			reserve[0] = suit(player).oxygen();
			helper.setBlock(CEILING, Blocks.AIR);
		}));
		helper.runAfterDelay(160, () -> {
			try {
				Room room = PressureTests.roomAt(helper, FEET);
				helper.assertTrue(room != null && room.status() == RoomStatus.LEAKING, "pièce qui fuit : " + room);
				helper.assertTrue(room.oxygen() <= 1.0e-9, "pièce vidée : " + room.oxygen() + " L");
				helper.assertTrue(suit(player).has(SuitState.HELMET_CLOSED), "casque fermé seul à la brèche");
				helper.assertTrue(!hasStatus(player, SuitState.BREATHABLE) && !hasStatus(player, SuitState.ASPHYXIA), "réserve de la combinaison, sans asphyxie");
				helper.assertTrue(suit(player).oxygen() < reserve[0], "la combinaison respire sa réserve");
				helper.assertTrue(tank.litres() < BlockDefinitions.OXYGEN_TANK.capacityLitres(), "la pièce a été remplie par le réservoir");
				RoomAirStatus status = player.getAttached(ModAttachments.ROOM_AIR);
				helper.assertTrue(status != null && status.airKind() == RoomAir.Kind.LEAKING && !status.has(RoomAirStatus.BREATHABLE),
					"état de pièce du HUD (alerte « pièce dépressurisée ») : " + status);
			} finally {
				remove(helper, player);
			}
			helper.succeed();
		});
	}
}
