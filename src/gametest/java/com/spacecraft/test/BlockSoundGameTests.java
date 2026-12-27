package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.WeaponBlockEntity;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.door.DoorGroups;
import com.spacecraft.content.block.door.DoorHalf;
import com.spacecraft.content.block.door.HangarDoorBlock;
import com.spacecraft.content.block.door.HangarShutterBlock;
import com.spacecraft.content.block.door.ShutterOrientation;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.content.item.ToolTargets;
import com.spacecraft.core.OreType;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.network.payload.ShutterMovePayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.registry.ModSoundTypes;
import com.spacecraft.registry.SESound;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.impl.networking.RegistrationPayload;
import net.fabricmc.fabric.impl.networking.server.ServerNetworkingImpl;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Sons du mod côté serveur (docs/BLOCK_SOUNDS_DESIGN.md §7) : la matière de chaque bloc, et les paquets reçus par un joueur à côté
 * ({@link PacketProbe}) : son, volume, hauteur, cadence, et leur nombre, jamais plus grand qu'avec les sons de Minecraft.
 */
public class BlockSoundGameTests {
	private static final String WEAPONS = "spacecraft-test:weapons";

	/** Émis dans la zone de ce test ? Un joueur sonde entend aussi les tests voisins, à moins de 16 blocs. */
	private static boolean here(GameTestHelper helper, double x, double y, double z) {
		return helper.getBounds().inflate(1.0).contains(x, y, z);
	}

	private static boolean soundHere(GameTestHelper helper, PacketProbe.Received received) {
		return received.packet() instanceof ClientboundSoundPacket packet && here(helper, packet.getX(), packet.getY(), packet.getZ());
	}

	/** Sons du mod {@code sound} reçus, dans l'ordre. */
	static List<PacketProbe.Received> sounds(GameTestHelper helper, PacketProbe probe, SESound sound) {
		return probe.received().stream().filter(r -> soundHere(helper, r)
			&& ((ClientboundSoundPacket) r.packet()).getSound().value() == sound.event()).toList();
	}

	/** Paquets de son et de particules reçus, tous confondus. */
	private static int effects(GameTestHelper helper, PacketProbe probe) {
		return (int) probe.received().stream().filter(r -> soundHere(helper, r)
			|| r.packet() instanceof ClientboundLevelParticlesPacket particles && here(helper, particles.getX(), particles.getY(), particles.getZ())).count();
	}

	static void assertAsInTheTable(GameTestHelper helper, List<PacketProbe.Received> received, SESound sound) {
		for (PacketProbe.Received one : received) {
			ClientboundSoundPacket packet = (ClientboundSoundPacket) one.packet();
			helper.assertValueEqual(packet.getVolume(), sound.volume(), sound + " : volume");
			helper.assertValueEqual(packet.getPitch(), sound.pitch(), sound + " : hauteur");
		}
	}

	/**
	 * Chaque état de chaque bloc du mod porte une matière du mod. Seules exceptions : les minerais et les blocs de minerai brut, qui
	 * sont de la roche et gardent les sons de la roche.
	 */
	@GameTest
	public void everyBlockPlaysTheSoundsOfTheMod(GameTestHelper helper) {
		Set<Block> rock = new HashSet<>();
		for (OreType ore : OreType.values()) {
			for (Block block : new Block[] {ModBlocks.ore(ore), ModBlocks.deepslateOre(ore), ModBlocks.rawBlock(ore)}) {
				if (block != null) {
					rock.add(block);
				}
			}
		}
		Set<SoundType> ours = Set.of(ModSoundTypes.METAL, ModSoundTypes.HEAVY_ARMOR, ModSoundTypes.ARMORED_GLASS);
		List<String> wrong = new ArrayList<>();
		int checked = 0;
		int metal = 0;
		for (Block block : BuiltInRegistries.BLOCK) {
			String id = BuiltInRegistries.BLOCK.getKey(block).toString();
			if (!id.startsWith(SpaceCraft.MOD_ID + ":")) {
				continue;
			}
			checked++;
			for (BlockState state : block.getStateDefinition().getPossibleStates()) {
				SoundType type = state.getSoundType();
				if (ours.contains(type) == rock.contains(block)) {
					wrong.add(id);
					break;
				}
			}
			metal += block.defaultBlockState().getSoundType() == ModSoundTypes.METAL ? 1 : 0;
		}
		SpaceCraft.LOGGER.info("[sons] {} blocs du mod, dont {} en métal et {} de roche", checked, metal, rock.size());
		helper.assertTrue(wrong.isEmpty(), "matière sonore inattendue : " + wrong);
		helper.assertTrue(ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState().getSoundType() == ModSoundTypes.METAL, "armure légère");
		helper.assertTrue(ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState().getSoundType() == ModSoundTypes.HEAVY_ARMOR, "armure lourde");
		helper.succeed();
	}

	/** Grille de 4 × 3 portes de hangar : un seul son à l'ouverture, au tick même de l'ordre, et un seul à la fermeture. */
	@GameTest(maxTicks = 160)
	public void aDoorGroupPlaysOneSoundAtTheOrder(GameTestHelper helper) {
		BlockState door = ModBlocks.HANGAR_DOOR.defaultBlockState().setValue(SEBlock.FACING, Direction.SOUTH);
		for (int x = 1; x <= 4; x++) {
			for (int y = 1; y <= 3; y++) {
				helper.setBlock(new BlockPos(x, y, 4), door);
			}
		}
		BlockPos corner = new BlockPos(1, 1, 4);
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SPECTATOR, new BlockPos(3, 2, 1), "sons_porte");
		TestCleanups.always(helper, () -> probe.remove(helper));
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		long[] order = new long[1];
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> {
				probe.reset();
				order[0] = helper.getLevel().getGameTime();
				clickDoor(helper, corner, player);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(helper.getBlockState(corner).getValue(SlidingDoorBlock.PHASE), SlidingDoorBlock.OPEN_PHASE, "phase"))
			.thenIdle(5)
			.thenExecute(() -> {
				List<PacketProbe.Received> open = sounds(helper, probe, SESound.HANGAR_DOOR_OPEN);
				helper.assertValueEqual(open.size(), 1, "sons d'ouverture pour 12 blocs");
				helper.assertTrue(open.getFirst().tick() - order[0] <= 1, "son " + (open.getFirst().tick() - order[0]) + " ticks après l'ordre");
				assertAsInTheTable(helper, open, SESound.HANGAR_DOOR_OPEN);
				helper.assertValueEqual(sounds(helper, probe, SESound.HANGAR_DOOR_CLOSE).size(), 0, "sons de fermeture à l'ouverture");
				probe.reset();
				clickDoor(helper, new BlockPos(3, 3, 4), player);
			})
			.thenWaitUntil(() -> helper.assertValueEqual(helper.getBlockState(corner).getValue(SlidingDoorBlock.PHASE), 0, "phase"))
			.thenIdle(5)
			.thenExecute(() -> {
				helper.assertValueEqual(sounds(helper, probe, SESound.HANGAR_DOOR_CLOSE).size(), 1, "sons de fermeture pour 12 blocs");
				helper.assertValueEqual(sounds(helper, probe, SESound.HANGAR_DOOR_OPEN).size(), 0, "sons d'ouverture à la fermeture");
			})
			.thenSucceed();
	}

	private static void clickDoor(GameTestHelper helper, BlockPos relative, Player player) {
		BlockPos absolute = helper.absolutePos(relative);
		GridContext context = ConstructionTests.context(helper, relative);
		BlockState state = context.getBlockState(absolute);
		((HangarDoorBlock) state.getBlock()).useInGrid(context, state, absolute, player,
			new BlockHitResult(Vec3.atCenterOf(absolute), Direction.SOUTH, absolute, false));
	}

	/**
	 * Porte de trois caissons : une seule annonce par mouvement (le client joue départ, course et arrivée), aucun paquet de son, avec
	 * la bonne cible à la fermeture comme à l'ouverture.
	 */
	@GameTest(maxTicks = 200)
	public void aShutterGroupIsAnnouncedOnce(GameTestHelper helper) {
		List<BlockPos> row = List.of(new BlockPos(2, 6, 4), new BlockPos(3, 6, 4), new BlockPos(4, 6, 4));
		row.forEach(pos -> HangarShutterGameTests.setShutter(helper, pos, ShutterOrientation.DOWN_Z));
		helper.assertTrue(HangarShutterGameTests.setLength(helper, row.getFirst(), 3), "longueur refusée");
		PacketProbe probe = shutterProbe(helper, "sons_rideau");
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> {
				probe.reset();
				HangarShutterGameTests.click(helper, row.getLast(), player);
			})
			.thenWaitUntil(() -> row.forEach(pos -> helper.assertValueEqual(HangarShutterGameTests.progress(helper, pos), 12, "rideau fermé")))
			.thenIdle(5)
			.thenExecute(() -> {
				assertAnnounced(helper, probe, row, 12);
				probe.reset();
				HangarShutterGameTests.click(helper, row.getFirst(), player);
			})
			.thenWaitUntil(() -> row.forEach(pos -> helper.assertValueEqual(HangarShutterGameTests.progress(helper, pos), 0, "rideau ouvert")))
			.thenIdle(5)
			.thenExecute(() -> assertAnnounced(helper, probe, row, 0))
			.thenSucceed();
	}

	private static void assertAnnounced(GameTestHelper helper, PacketProbe probe, List<BlockPos> row, int target) {
		List<ShutterMovePayload> moves = probe.payloads(ShutterMovePayload.class).stream()
			.filter(move -> here(helper, move.pos().getX(), move.pos().getY(), move.pos().getZ())).toList();
		helper.assertValueEqual(moves.size(), 1, "annonces pour " + row.size() + " caissons");
		ShutterMovePayload move = moves.getFirst();
		helper.assertValueEqual(move.target(), target, "cible annoncée");
		helper.assertValueEqual(move.shipId(), ShutterMovePayload.WORLD, "caisson du monde");
		helper.assertTrue(row.stream().map(helper::absolutePos).anyMatch(move.pos()::equals), "caisson annoncé : " + move.pos());
		helper.assertValueEqual((int) probe.received().stream().filter(r -> soundHere(helper, r)).count(), 0, "paquets de son");
	}

	/** Joueur sonde qui reçoit les annonces des portes à caisson ; retiré à la fin du test. */
	private static PacketProbe shutterProbe(GameTestHelper helper, String name) {
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SPECTATOR, new BlockPos(3, 3, 1), name);
		// Le client d'un vrai joueur déclare ce canal à la connexion ; un joueur sonde n'a pas de client.
		ServerNetworkingImpl.getAddon(probe.player.connection).handle(
			new RegistrationPayload(RegistrationPayload.REGISTER, List.of(ShutterMovePayload.TYPE.id())));
		TestCleanups.always(helper, () -> probe.remove(helper));
		return probe;
	}

	/** Annonces reçues des portes à caisson du monde de ce test, dans l'ordre. */
	private static List<ShutterMovePayload> announced(GameTestHelper helper, PacketProbe probe) {
		return probe.payloads(ShutterMovePayload.class).stream().filter(move -> move.shipId() == ShutterMovePayload.WORLD
			&& here(helper, move.pos().getX(), move.pos().getY(), move.pos().getZ())).toList();
	}

	/** Les annonces : ces cibles, dans l'ordre, toutes du même caisson (le client suit une porte par caisson annoncé). */
	private static void assertOneVoice(GameTestHelper helper, List<ShutterMovePayload> moves, String what, int... targets) {
		helper.assertValueEqual(moves.stream().map(ShutterMovePayload::target).toList(), Arrays.stream(targets).boxed().toList(), what + " : cibles annoncées");
		helper.assertValueEqual(moves.stream().map(ShutterMovePayload::pos).distinct().count(), 1L, what + " : caissons qui parlent");
	}

	private static List<BlockPos> row(GameTestHelper helper, int width, int length) {
		List<BlockPos> row = new ArrayList<>();
		for (int i = 0; i < width; i++) {
			row.add(new BlockPos(4 - width / 2 + i, 6, 4));
		}
		row.forEach(pos -> HangarShutterGameTests.setShutter(helper, pos, ShutterOrientation.DOWN_Z));
		// Longueur déjà en place : rien à changer, l'ordre répondrait non.
		helper.assertTrue(length == HangarShutterBlock.DEFAULT_LENGTH || HangarShutterGameTests.setLength(helper, row.getFirst(), length), "longueur refusée");
		return row;
	}

	private static void assertProgress(GameTestHelper helper, List<BlockPos> row, int expected) {
		for (BlockPos pos : row) {
			// Porte partie à bord : un échec du test, pas une exception qui arrêterait le serveur.
			helper.assertBlockPresent(ModBlocks.HANGAR_SHUTTER, pos);
			helper.assertValueEqual(HangarShutterGameTests.progress(helper, pos), expected, "avancement du rideau en " + pos.toShortString());
		}
	}

	/**
	 * Largeur paire, deux caissons à égale distance du centre : commandée d'un bout puis inversée en route depuis l'autre, rallongée en
	 * route depuis l'autre, ou rouverte par un joueur sous l'autre, la porte garde le caisson qui parle.
	 */
	@GameTest(maxTicks = 400)
	public void aShutterOfTwoKeepsItsVoice(GameTestHelper helper) {
		keepsItsVoice(helper, 2);
	}

	@GameTest(maxTicks = 400)
	public void aShutterOfFourKeepsItsVoice(GameTestHelper helper) {
		keepsItsVoice(helper, 4);
	}

	private static void keepsItsVoice(GameTestHelper helper, int width) {
		List<BlockPos> row = row(helper, width, 3);
		BlockPos first = row.getFirst();
		BlockPos last = row.getLast();
		PacketProbe probe = shutterProbe(helper, "sons_pair_" + width);
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		ServerPlayer[] below = new ServerPlayer[1];
		TestCleanups.always(helper, () -> {
			if (below[0] != null) {
				ConstructionTests.remove(helper, below[0]);
			}
		});
		List<String> wrong = new ArrayList<>();
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> {
				probe.reset();
				HangarShutterGameTests.click(helper, first, player);
			})
			.thenWaitUntil(() -> assertProgress(helper, row, 6))
			.thenExecute(() -> HangarShutterGameTests.click(helper, last, player))
			.thenWaitUntil(() -> assertProgress(helper, row, 0))
			.thenIdle(5)
			.thenExecute(() -> {
				collect(wrong, () -> assertOneVoice(helper, announced(helper, probe), "inversée depuis l'autre bout", 12, 0));
				probe.reset();
				HangarShutterGameTests.click(helper, last, player);
			})
			.thenWaitUntil(() -> assertProgress(helper, row, 6))
			.thenExecute(() -> helper.assertTrue(HangarShutterGameTests.setLength(helper, first, 4), "longueur refusée"))
			.thenWaitUntil(() -> assertProgress(helper, row, 16))
			.thenIdle(5)
			.thenExecute(() -> {
				collect(wrong, () -> assertOneVoice(helper, announced(helper, probe), "rallongée depuis l'autre bout", 12, 16));
				HangarShutterGameTests.click(helper, first, player);
			})
			.thenWaitUntil(() -> assertProgress(helper, row, 0))
			.thenIdle(5)
			.thenExecute(() -> {
				probe.reset();
				HangarShutterGameTests.click(helper, first, player);
			})
			.thenWaitUntil(() -> assertProgress(helper, row, 6))
			.thenExecute(() -> below[0] = ConstructionTests.survivalPlayer(helper, last.below(4)))
			.thenWaitUntil(() -> helper.assertTrue(HangarShutterGameTests.isOpen(helper, first), "porte pas encore rouverte"))
			.thenWaitUntil(() -> assertProgress(helper, row, 0))
			.thenIdle(5)
			.thenExecute(() -> {
				collect(wrong, () -> assertOneVoice(helper, announced(helper, probe), "rouverte par un joueur sous l'autre bout", 16, 0));
				helper.assertTrue(wrong.isEmpty(), String.join(" ; ", wrong));
			})
			.thenSucceed();
	}

	/** Garde l'échec de {@code check} sans arrêter le test : tous sont rapportés ensemble. */
	private static void collect(List<String> wrong, Runnable check) {
		try {
			check.run();
		} catch (GameTestException e) {
			wrong.add(e.getMessage());
		}
	}

	/**
	 * Un joueur sous un caisson qui ne parle pas : la porte se rouvre avant sa première case, donc rien n'est annoncé ; parti, une seule
	 * annonce.
	 */
	@GameTest(maxTicks = 200)
	public void aBlockedShutterStaysSilent(GameTestHelper helper) {
		List<BlockPos> row = row(helper, 3, 4);
		PacketProbe probe = shutterProbe(helper, "sons_bloque");
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		ServerPlayer[] below = {ConstructionTests.survivalPlayer(helper, row.getFirst().below(2))};
		TestCleanups.always(helper, () -> {
			if (below[0] != null) {
				ConstructionTests.remove(helper, below[0]);
			}
		});
		int[] most = new int[1];
		helper.onEachTick(() -> row.forEach(pos -> most[0] = Math.max(most[0], HangarShutterGameTests.progress(helper, pos))));
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> {
				probe.reset();
				most[0] = 0;
				HangarShutterGameTests.click(helper, row.getLast(), player);
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(HangarShutterGameTests.isOpen(helper, row.getFirst()), "porte pas encore rouverte"))
			.thenIdle(8)
			.thenExecute(() -> {
				assertProgress(helper, row, 0);
				helper.assertTrue(most[0] <= 1, "avancement d'une porte bloquée : " + most[0]);
				helper.assertValueEqual(announced(helper, probe), List.of(), "annonces d'une porte bloquée");
				ConstructionTests.remove(helper, below[0]);
				below[0] = null;
				HangarShutterGameTests.click(helper, row.getLast(), player);
			})
			.thenWaitUntil(() -> assertProgress(helper, row, 16))
			.thenIdle(5)
			.thenExecute(() -> assertOneVoice(helper, announced(helper, probe), "passage libéré", 16))
			.thenSucceed();
	}

	/** Ordre annulé avant le premier pas : le client apprend que la porte ne part plus, sinon il jouerait une course fantôme. */
	@GameTest(maxTicks = 60)
	public void anOrderTakenBackBeforeTheFirstStepIsAnnounced(GameTestHelper helper) {
		List<BlockPos> row = row(helper, 2, 4);
		PacketProbe probe = shutterProbe(helper, "sons_annule");
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> {
				probe.reset();
				HangarShutterGameTests.click(helper, row.getFirst(), player);
			})
			.thenIdle(1)
			.thenExecute(() -> {
				assertProgress(helper, row, 0);
				HangarShutterGameTests.click(helper, row.getLast(), player);
			})
			.thenIdle(10)
			.thenExecute(() -> {
				assertProgress(helper, row, 0);
				assertOneVoice(helper, announced(helper, probe), "annulée avant le premier pas", 16, 0);
			})
			.thenSucceed();
	}

	/** Porte double : un second ordre de même sens, donné à l'autre vantail avant le premier pas, ne rejoue pas le son. */
	@GameTest(maxTicks = 100)
	public void aSecondOrderDoesNotReplayTheDoorSound(GameTestHelper helper) {
		BlockState lower = ModBlocks.SLIDING_DOOR.defaultBlockState().setValue(SEBlock.FACING, Direction.SOUTH).setValue(SlidingDoorBlock.HALF, DoorHalf.LOWER);
		BlockPos left = new BlockPos(3, 1, 4);
		BlockPos right = left.east();
		for (BlockPos pos : List.of(left, right)) {
			helper.setBlock(pos, lower);
			helper.setBlock(pos.above(), lower.setValue(SlidingDoorBlock.HALF, DoorHalf.UPPER));
		}
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SPECTATOR, new BlockPos(3, 2, 1), "sons_double");
		TestCleanups.always(helper, () -> probe.remove(helper));
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> {
				probe.reset();
				order(helper, left, true);
			})
			.thenIdle(1)
			.thenExecute(() -> order(helper, right, true))
			.thenWaitUntil(() -> helper.assertValueEqual(helper.getBlockState(right).getValue(SlidingDoorBlock.PHASE), SlidingDoorBlock.OPEN_PHASE, "phase"))
			.thenIdle(5)
			.thenExecute(() -> {
				helper.assertValueEqual(sounds(helper, probe, SESound.SLIDING_DOOR_OPEN).size(), 1, "sons d'ouverture pour deux ordres");
				probe.reset();
				order(helper, right, false);
			})
			.thenIdle(1)
			.thenExecute(() -> order(helper, left, false))
			.thenWaitUntil(() -> helper.assertValueEqual(helper.getBlockState(right).getValue(SlidingDoorBlock.PHASE), 0, "phase"))
			.thenIdle(5)
			.thenExecute(() -> helper.assertValueEqual(sounds(helper, probe, SESound.SLIDING_DOOR_CLOSE).size(), 1, "sons de fermeture pour deux ordres"))
			.thenSucceed();
	}

	private static void order(GameTestHelper helper, BlockPos relative, boolean open) {
		GridContext context = ConstructionTests.context(helper, relative);
		DoorGroups.setTarget(context, DoorGroups.collect(context, helper.absolutePos(relative)), open, null);
	}

	/**
	 * Porte de quatre caissons assemblée en route, puis désassemblée en route : ses block entities sont neuves, une seule annonce chaque
	 * fois, au vaisseau puis au monde, avec la position et la cible.
	 */
	@GameTest(environment = HangarShutterGameTests.NO_GRAVITY, maxTicks = 200)
	public void aShutterRebuiltOnTheWayIsAnnouncedOnce(GameTestHelper helper) {
		List<BlockPos> row = row(helper, 4, 4);
		row.forEach(pos -> helper.setBlock(pos.above(), ModBlocks.LIGHT_ARMOR_BLOCK));
		PacketProbe probe = shutterProbe(helper, "sons_assemble");
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		ShipEntity[] ship = new ShipEntity[1];
		BlockPos[] local = new BlockPos[1];
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> HangarShutterGameTests.click(helper, row.getFirst(), player))
			.thenWaitUntil(() -> assertProgress(helper, row, 5))
			.thenExecute(() -> {
				probe.reset();
				ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(row.getFirst().above()));
				helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
				ship[0] = result.ship();
				local[0] = PressureTests.local(helper, ship[0], row.getFirst());
			})
			.thenWaitUntil(() -> helper.assertValueEqual(HangarShutterGameTests.progress(ship[0], local[0]), 10, "rideau à bord"))
			.thenExecute(() -> {
				List<ShutterMovePayload> moves = probe.payloads(ShutterMovePayload.class).stream().filter(move -> move.shipId() == ship[0].getId()).toList();
				assertOneVoice(helper, moves, "assemblée en route", 16);
				helper.assertTrue(row.stream().map(pos -> PressureTests.local(helper, ship[0], pos)).anyMatch(moves.getFirst().pos()::equals),
					"caisson annoncé : " + moves.getFirst().pos());
				probe.reset();
				ShipOperationResult back = ShipDisassembler.disassemble(ship[0]);
				helper.assertTrue(back.success(), "désassemblage refusé : " + back.message().getString());
			})
			.thenWaitUntil(() -> assertProgress(helper, row, 16))
			.thenIdle(5)
			.thenExecute(() -> assertOneVoice(helper, announced(helper, probe), "désassemblée en route", 16))
			.thenSucceed();
	}

	/** À bord : le vaisseau, la position locale du caisson et la cible sont ceux de l'annonce, à l'aller comme au retour. */
	@GameTest(environment = HangarShutterGameTests.NO_GRAVITY, maxTicks = 200)
	public void aShutterOnBoardIsAnnouncedWithItsShip(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, new BlockPos(0, 1, 0), new BlockPos(2, 1, 0), TopologyTests.armor());
		List<BlockPos> row = List.of(new BlockPos(0, 0, 0), new BlockPos(1, 0, 0), new BlockPos(2, 0, 0));
		row.forEach(pos -> storage.setBlockState(pos, HangarShutterGameTests.shutter(ShutterOrientation.DOWN_Z)));
		ShipEntity ship = TopologyTests.spawn(helper, storage, new BlockPos(3, 6, 4));
		TestCleanups.always(helper, ship::discard);
		PacketProbe probe = shutterProbe(helper, "sons_bord");
		Player player = helper.makeMockPlayer(GameType.SURVIVAL);
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> {
				probe.reset();
				HangarShutterGameTests.click(ship, row.getFirst(), player);
			})
			.thenWaitUntil(() -> row.forEach(pos -> helper.assertValueEqual(HangarShutterGameTests.progress(ship, pos), 16, "rideau à bord")))
			.thenIdle(5)
			.thenExecute(() -> HangarShutterGameTests.click(ship, row.getLast(), player))
			.thenWaitUntil(() -> row.forEach(pos -> helper.assertValueEqual(HangarShutterGameTests.progress(ship, pos), 0, "rideau à bord")))
			.thenIdle(5)
			.thenExecute(() -> {
				List<ShutterMovePayload> moves = probe.payloads(ShutterMovePayload.class).stream().filter(move -> move.shipId() == ship.getId()).toList();
				assertOneVoice(helper, moves, "à bord", 16, 0);
				helper.assertValueEqual(moves.getFirst().pos(), row.get(1), "caisson du milieu, en position du vaisseau");
				helper.assertValueEqual(moves.getFirst().stepTicks(), HangarShutterGameTests.STEP, "durée d'un pas");
			})
			.thenSucceed();
	}

	/**
	 * Soudeuse et meuleuse vues par un autre joueur pendant 12 ticks : trois sons, à 4 ticks d'intervalle, hauteur 1, et cinq paquets en
	 * tout avec les étincelles, autant qu'avant (deux sons et trois gerbes).
	 */
	@GameTest
	public void handToolsKeepTheirPackets(GameTestHelper helper) {
		handTool(helper, ModItems.WELDER, SESound.HAND_WELDER, new BlockPos(1, 1, 1));
		handTool(helper, ModItems.GRINDER, SESound.HAND_GRINDER, new BlockPos(5, 1, 1));
		helper.succeed();
	}

	private static void handTool(GameTestHelper helper, Item item, SESound sound, BlockPos armor) {
		boolean welder = item == ModItems.WELDER;
		helper.setBlock(armor, ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState().setValue(BuildStage.PROPERTY, welder ? BuildStage.FRAME : BuildStage.COMPLETE));
		GridContext context = ConstructionTests.context(helper, armor);
		if (welder) {
			ConstructionService.set(context, helper.absolutePos(armor), new ConstructionState(1, 1.0F));
		}
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, armor.south(2));
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SPECTATOR, armor.south(3), "sons_outil");
		try {
			player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(item));
			ConstructionTests.giveList(player, ModBlocks.HEAVY_ARMOR_BLOCK);
			BlockPos absolute = helper.absolutePos(armor);
			for (int tick = 0; tick < 12; tick++) {
				ToolTargets.set(player, new ToolTarget.World(absolute, Direction.SOUTH, Vec3.atCenterOf(absolute).add(0.0, 0.0, 0.5)));
				HandToolGameTests.useTick(player, tick);
			}
			List<PacketProbe.Received> played = sounds(helper, probe, sound);
			helper.assertValueEqual(played.size(), 3, sound + " en 12 ticks");
			assertAsInTheTable(helper, played, sound);
			helper.assertValueEqual(effects(helper, probe), 5, sound + " : paquets de son et de particules en 12 ticks");
		} finally {
			probe.remove(helper);
			ConstructionTests.remove(helper, player);
		}
	}

	/** Foreuse à main dans la pierre : le grondement du mod, toutes les 4 ticks, à hauteur 1. */
	@GameTest(maxTicks = 60)
	public void handDrillPlaysTheContactSound(GameTestHelper helper) {
		BlockPos stone = new BlockPos(1, 1, 1);
		helper.setBlock(stone, Blocks.OBSIDIAN);
		ServerPlayer player = ConstructionTests.survivalPlayer(helper, stone.south(2));
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SPECTATOR, stone.south(3), "sons_foreuse");
		TestCleanups.always(helper, () -> {
			probe.remove(helper);
			ConstructionTests.remove(helper, player);
		});
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.HAND_DRILL));
		BlockPos absolute = helper.absolutePos(stone);
		int[] tick = new int[1];
		helper.startSequence()
			.thenExecuteFor(12, () -> {
				// La cadence de la foreuse suit l'horloge du monde : un usage par tick, comme en jeu.
				ToolTargets.set(player, new ToolTarget.World(absolute, Direction.SOUTH, Vec3.atCenterOf(absolute).add(0.0, 0.0, 0.5)));
				HandToolGameTests.useTick(player, tick[0]++);
			})
			.thenExecute(() -> {
				List<PacketProbe.Received> played = sounds(helper, probe, SESound.HAND_DRILL);
				int due = tick[0] / SESound.TOOL_INTERVAL;
				helper.assertTrue(tick[0] >= 12 && Math.abs(played.size() - due) <= 1, played.size() + " sons de foreuse en " + tick[0] + " ticks");
				assertAsInTheTable(helper, played, SESound.HAND_DRILL);
				for (int i = 1; i < played.size(); i++) {
					helper.assertValueEqual(played.get(i).tick() - played.get(i - 1).tick(), (long) SESound.TOOL_INTERVAL, "ticks entre deux sons");
				}
			})
			.thenSucceed();
	}

	/**
	 * Gatling : un son toutes les 4 ticks pour un tir toutes les 2 ticks (deux coups par fichier), dès le premier coup de chaque rafale,
	 * aux 19 blocs de portée d'avant.
	 */
	@GameTest(environment = WEAPONS, maxTicks = 120)
	public void gatlingPlaysOneSoundForTwoShots(GameTestHelper helper) {
		for (int y = 0; y <= 4; y++) {
			for (int z = 1; z <= 5; z++) {
				helper.setBlock(new BlockPos(7, y, z), Blocks.BEDROCK);
			}
		}
		BlockPos pos = new BlockPos(2, 2, 3);
		helper.setBlock(pos.west(), ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(pos, ModBlocks.GATLING_GUN.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST));
		helper.getBlockEntity(pos.west(), CargoContainerBlockEntity.class).setItem(0, new ItemStack(ModItems.GATLING_AMMO, 3));
		WeaponBlockEntity gun = helper.getBlockEntity(pos, WeaponBlockEntity.class);
		gun.setPlacer(WeaponGameTests.GUN_OWNER);
		PacketProbe probe = PacketProbe.spawn(helper, GameType.SPECTATOR, new BlockPos(2, 3, 1), "sons_gatling");
		TestCleanups.always(helper, () -> probe.remove(helper));
		long[] fired = new long[1];
		helper.startSequence()
			.thenIdle(12)
			.thenExecute(() -> {
				probe.reset();
				fired[0] = gun.shotsFired();
				gun.setContinuous(true);
			})
			.thenIdle(41)
			.thenExecute(() -> gun.setContinuous(false))
			.thenIdle(3)
			.thenExecute(() -> {
				int shots = (int) (gun.shotsFired() - fired[0]);
				List<PacketProbe.Received> played = sounds(helper, probe, SESound.GATLING);
				helper.assertTrue(shots >= 18, "coups tirés : " + shots);
				helper.assertTrue(Math.abs(played.size() * 2 - shots) <= 1, played.size() + " sons pour " + shots + " coups");
				assertAsInTheTable(helper, played, SESound.GATLING);
				for (int i = 1; i < played.size(); i++) {
					helper.assertValueEqual(played.get(i).tick() - played.get(i - 1).tick(), 4L, "ticks entre deux sons");
				}
				helper.assertValueEqual(sounds(helper, probe, SESound.GATLING_FAR).size(), 0, "version lointaine, inactive");
				probe.reset();
				gun.shootOnce();
			})
			.thenIdle(5)
			.thenExecute(() -> {
				helper.assertValueEqual(sounds(helper, probe, SESound.GATLING).size(), 1, "son d'un coup isolé");
				probe.reset();
				gun.shootOnce();
			})
			.thenIdle(5)
			.thenExecute(() -> helper.assertValueEqual(sounds(helper, probe, SESound.GATLING).size(), 1, "son du coup isolé suivant"))
			.thenSucceed();
	}
}
