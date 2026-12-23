package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.CargoContainerBlockEntity;
import com.spacecraft.content.item.DrillEffects;
import com.spacecraft.content.item.HandDrill;
import com.spacecraft.content.item.HandToolItem;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.content.item.ToolTargets;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.tools.ShipToolBlockEntity;
import com.spacecraft.tools.ShipToolStatus;
import com.spacecraft.tools.ToolVolume;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LevelEvent;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Animation de minage des foreuses (retour du joueur du 2026-10-28 : « les blocs cassés avec la foreuse n'ont pas l'animation
 * de minage » ; {@link DrillEffects}), vue par des joueurs sondes ({@link PacketProbe}) :
 * <ul>
 *   <li>foreuse à main dans la pierre : fissure du bloc entamé aux étapes 4 puis 8, effacée à la casse, événement de casse
 *       vanilla 2001 au même tick ; le foreur reçoit fissures et casse (son client ne prédit rien) mais pas les éclats de forage
 *       (il a les siens), le témoin les reçoit ; butin inchangé. Forage arrêté au milieu d'un bloc d'ardoise des abîmes :
 *       fissure effacée deux ticks après le dernier tick de forage, progression oubliée, bloc intact ;</li>
 *   <li>foreuse de vaisseau du monde : même identifiant de fissure d'un bloc au suivant, une casse par bloc, fissure effacée
 *       quand il n'y a plus rien, puis quand la foreuse est arrêtée au milieu d'un bloc ;</li>
 *   <li>bornes : dans la neige (6 blocs par tick), au plus {@link DrillEffects#breakEventsPerTick} événement de casse,
 *       {@link DrillEffects#burstsPerTick} gerbes et une fissure par tick ; tout est miné et rangé.</li>
 * </ul>
 * Lot seul ({@value #EFFECTS}) : les plafonds d'effets par niveau et par tick ({@link DrillEffects#levelBreakEventsPerTick},
 * {@link DrillEffects#levelBurstsPerTick}) sont communs à toutes les foreuses du niveau ; dans le lot par défaut, celles des autres
 * tests les épuisaient au tick d'une casse attendue ici (suite complète du 2026-12-16 : casse de la pierre et de l'ardoise refusées
 * par le plafond du niveau, 6 déjà émises). Les trois tests ensemble restent sous ces plafonds (une casse par foreuse et par tick).
 */
public class DrillEffectsGameTests {
	/** Environnement du lot ({@code SettingEnvironment}, réglage {@code drill_effects} : rien de changé). */
	private static final String EFFECTS = "spacecraft-test:drill_effects";
	/** Bloc foré par la foreuse à main : le joueur en (3, 2, 0) vise sa face nord. */
	private static final BlockPos HAND_TARGET = new BlockPos(3, 3, 1);
	/** Foreuse de vaisseau du monde vers l'est, cargo à l'ouest, batterie sur le cargo. */
	private static final BlockPos TOOL = new BlockPos(2, 1, 3);
	/** Particules d'une gerbe d'éclats ({@code DrillEffects#BURST_PARTICLES}). */
	private static final int BURST_PARTICLES = 6;

	/** Un tick d'utilisation de l'outil tenu (même chemin que {@code LivingEntity#updatingUsingItem}). */
	private static void useTick(ServerPlayer player, int elapsed) {
		ItemStack stack = player.getMainHandItem();
		stack.getItem().onUseTick(player.level(), player, stack, HandToolItem.USE_DURATION - elapsed);
	}

	/** Vise la face nord du bloc relatif {@code face} depuis l'œil du joueur ; renvoie le point d'impact. */
	private static Vec3 aimAt(GameTestHelper helper, ServerPlayer player, BlockPos face) {
		Vec3 hit = Vec3.atCenterOf(helper.absolutePos(face)).add(0.0, 0.0, -0.5);
		Vec3 look = hit.subtract(player.getEyePosition()).normalize();
		player.snapTo(player.getX(), player.getY(), player.getZ(), AttachFrames.yawOf(look), AttachFrames.pitchOf(look));
		return hit;
	}

	private static void drillTick(GameTestHelper helper, ServerPlayer player, BlockPos face, Vec3 hit, int elapsed) {
		ToolTargets.set(player, new ToolTarget.World(helper.absolutePos(face), Direction.NORTH, hit));
		useTick(player, elapsed);
	}

	/** Étapes successives des paquets de fissure. */
	private static List<Integer> stages(List<PacketProbe.Received> cracks) {
		return cracks.stream().map(r -> PacketProbe.crack(r).getProgress()).toList();
	}

	/** Exécute {@code step} ; en cas d'échec, retire les sondes avant de rendre l'erreur (sinon elles resteraient connectées). */
	private static void guarded(GameTestHelper helper, Runnable step, PacketProbe... probes) {
		try {
			step.run();
		} catch (RuntimeException | AssertionError e) {
			for (PacketProbe probe : probes) {
				probe.remove(helper);
			}
			throw e;
		}
	}

	// --- Foreuse à main -------------------------------------------------------------------------------------

	/**
	 * Pierre forée à la main (1,5 de dureté, 0,6 par tick) : fissures 4 et 8, puis casse au 3e tick (fissure effacée et
	 * événement 2001 au même tick), chez le témoin comme chez le foreur ; éclats de forage au témoin seulement ; une pierre
	 * taillée. Puis ardoise des abîmes (3,0) forée deux ticks et relâchée : fissures 2 et 4, effacée deux ticks plus tard,
	 * progression oubliée, bloc intact et sans événement de casse.
	 */
	@GameTest(environment = EFFECTS, maxTicks = 40)
	public void handDrillCracksThenBreaks(GameTestHelper helper) {
		helper.setBlock(HAND_TARGET, Blocks.STONE);
		BlockPos target = helper.absolutePos(HAND_TARGET);
		Predicate<BlockPos> atTarget = target::equals;
		PacketProbe driller = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(3, 2, 0), "foreur");
		PacketProbe witness = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(6, 1, 0), "temoin");
		ServerPlayer player = driller.player;
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.HAND_DRILL));
		Vec3 hit = aimAt(helper, player, HAND_TARGET);
		AABB around = new AABB(target).inflate(1.0);
		helper.onEachTick(() -> {
			long t = helper.getTick();
			if (t >= 1 && t <= 5) {
				drillTick(helper, player, HAND_TARGET, hit, (int) t);
			} else if (t == 9) {
				guarded(helper, () -> {
					for (PacketProbe probe : List.of(witness, driller)) {
						List<PacketProbe.Received> cracks = probe.cracks(atTarget);
						String who = probe == witness ? "témoin" : "foreur";
						helper.assertValueEqual(stages(cracks), List.of(4, 8, -1), who + " : étapes de la fissure");
						int id = PacketProbe.crack(cracks.getFirst()).getId();
						helper.assertTrue(id < 0, who + " : identifiant de fissure négatif : " + id);
						helper.assertTrue(cracks.stream().allMatch(r -> PacketProbe.crack(r).getId() == id), who + " : identifiant stable");
						List<PacketProbe.Received> breaks = probe.levelEvents(LevelEvent.PARTICLES_DESTROY_BLOCK, atTarget);
						helper.assertValueEqual(breaks.size(), 1, who + " : événements de casse");
						helper.assertValueEqual(PacketProbe.event(breaks.getFirst()).getData(), Block.getId(Blocks.STONE.defaultBlockState()),
							who + " : bloc de l'événement de casse");
						helper.assertValueEqual(breaks.getFirst().tick(), cracks.getLast().tick(), who + " : fissure effacée au tick de la casse");
					}
					helper.assertTrue(!witness.blockParticles(around).isEmpty(), "éclats de forage absents chez le témoin");
					helper.assertValueEqual(driller.blockParticles(around).size(), 0, "éclats de forage envoyés au foreur (il a les siens)");
					helper.assertValueEqual(ConstructionTests.count(player, Items.COBBLESTONE), 1, "butin de la pierre");
					helper.assertTrue(HandDrill.crackOf(player.getUUID()) == null, "forage arrêté non oublié");
					witness.reset();
					helper.setBlock(HAND_TARGET, Blocks.DEEPSLATE);
				}, driller, witness);
			} else if (t == 10 || t == 11) {
				drillTick(helper, player, HAND_TARGET, hit, (int) t);
			} else if (t == 16) {
				try {
					List<PacketProbe.Received> cracks = witness.cracks(atTarget);
					helper.assertValueEqual(stages(cracks), List.of(2, 4, -1), "étapes de la fissure de l'ardoise relâchée");
					helper.assertValueEqual(cracks.get(2).tick() - cracks.get(1).tick(), 2L, "fissure effacée deux ticks après le dernier forage");
					helper.assertValueEqual(witness.levelEvents(LevelEvent.PARTICLES_DESTROY_BLOCK, atTarget).size(), 0, "casse d'un bloc intact");
					helper.assertBlockPresent(Blocks.DEEPSLATE, HAND_TARGET);
					helper.assertTrue(HandDrill.crackOf(player.getUUID()) == null, "forage relâché non oublié");
				} finally {
					driller.remove(helper);
					witness.remove(helper);
				}
				helper.succeed();
			}
		});
	}

	// --- Foreuse de vaisseau ------------------------------------------------------------------------------

	/** Foreuse du monde en {@link #TOOL} vers l'est, cargo à l'ouest, batterie chargée sur le cargo, en marche continue. */
	private static ShipToolBlockEntity worldDrill(GameTestHelper helper) {
		helper.setBlock(TOOL.west(), ModBlocks.SMALL_CARGO_CONTAINER);
		helper.setBlock(TOOL, ModBlocks.SHIP_DRILL.defaultBlockState().setValue(SEBlock.FACING, Direction.EAST));
		helper.setBlock(TOOL.west().above(), ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(TOOL.west().above(), BatteryBlockEntity.class);
		battery.setStored(battery.capacity());
		battery.setPlacer(ShipToolGameTests.TOOL_OWNER);
		ShipToolBlockEntity tool = helper.getBlockEntity(TOOL, ShipToolBlockEntity.class);
		tool.setPlacer(ShipToolGameTests.TOOL_OWNER);
		tool.setContinuous(true);
		return tool;
	}

	private static CargoContainerBlockEntity cargo(GameTestHelper helper) {
		return helper.getBlockEntity(TOOL.west(), CargoContainerBlockEntity.class);
	}

	/**
	 * Ardoise des abîmes puis pierre devant la foreuse : fissures croissantes sur l'ardoise, puis sur la pierre avec le même
	 * identifiant (la fissure passe d'un bloc à l'autre), effacée quand il n'y a plus rien ; un événement de casse par bloc, au
	 * tick de sa casse ; butin au cargo. Ardoise reposée : arrêtée au milieu du bloc, la foreuse efface sa fissure.
	 */
	@GameTest(environment = EFFECTS, maxTicks = 120)
	public void shipDrillCracksFollowAndClear(GameTestHelper helper) {
		ShipToolBlockEntity tool = worldDrill(helper);
		BlockPos first = new BlockPos(3, 1, 3);
		BlockPos second = new BlockPos(4, 1, 3);
		helper.setBlock(first, Blocks.DEEPSLATE);
		helper.setBlock(second, Blocks.STONE);
		BlockPos firstAbs = helper.absolutePos(first);
		BlockPos secondAbs = helper.absolutePos(second);
		Set<BlockPos> targets = Set.of(firstAbs, secondAbs);
		PacketProbe witness = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(1, 1, 6), "temoin");
		int[] phase = {0};
		long[] stoppedAt = {0};
		helper.onEachTick(() -> guarded(helper, () -> {
			long t = helper.getTick();
			switch (phase[0]) {
				case 0 -> {
					if (!helper.getBlockState(first).isAir() || !helper.getBlockState(second).isAir()) {
						helper.assertTrue(t < 80, "blocs non forés : état " + tool.status());
						return;
					}
					List<PacketProbe.Received> cracks = witness.cracks(targets::contains);
					helper.assertTrue(cracks.size() >= 3, "fissures reçues : " + stages(cracks));
					int id = PacketProbe.crack(cracks.getFirst()).getId();
					helper.assertTrue(id < 0, "identifiant de fissure négatif : " + id);
					helper.assertTrue(cracks.stream().allMatch(r -> PacketProbe.crack(r).getId() == id), "identifiant stable d'un bloc à l'autre");
					List<Integer> onFirst = cracks.stream().map(PacketProbe::crack).filter(c -> c.getPos().equals(firstAbs) && c.getProgress() >= 0)
						.map(ClientboundBlockDestructionPacket::getProgress).toList();
					helper.assertTrue(!onFirst.isEmpty() && onFirst.equals(onFirst.stream().sorted().distinct().toList()),
						"fissures croissantes sur l'ardoise : " + onFirst);
					helper.assertTrue(cracks.stream().map(PacketProbe::crack).anyMatch(c -> c.getPos().equals(secondAbs) && c.getProgress() >= 0),
						"fissure passée sur la pierre : " + stages(cracks));
					ClientboundBlockDestructionPacket last = PacketProbe.crack(cracks.getLast());
					helper.assertTrue(last.getPos().equals(secondAbs) && last.getProgress() == -1, "fissure effacée à la fin : " + stages(cracks));
					helper.assertValueEqual(PacketProbe.event(witness.levelEvents(LevelEvent.PARTICLES_DESTROY_BLOCK, firstAbs::equals).getFirst()).getData(),
						Block.getId(Blocks.DEEPSLATE.defaultBlockState()), "casse de l'ardoise");
					List<PacketProbe.Received> stoneBreaks = witness.levelEvents(LevelEvent.PARTICLES_DESTROY_BLOCK, secondAbs::equals);
					helper.assertValueEqual(stoneBreaks.size(), 1, "casse de la pierre");
					helper.assertValueEqual(stoneBreaks.getFirst().tick(), cracks.getLast().tick(), "fissure effacée au tick de la casse");
					helper.assertValueEqual(witness.levelEvents(LevelEvent.PARTICLES_DESTROY_BLOCK, firstAbs::equals).size(), 1, "une casse de l'ardoise");
					helper.assertValueEqual(TopologyTests.count(cargo(helper), Items.COBBLED_DEEPSLATE), 1, "ardoise au cargo");
					helper.assertValueEqual(TopologyTests.count(cargo(helper), Items.COBBLESTONE), 1, "pierre au cargo");
					helper.assertTrue(tool.drillCrack().pos() == null, "fissure gardée sans bloc entamé");
					witness.reset();
					helper.setBlock(first, Blocks.DEEPSLATE);
					phase[0] = 1;
				}
				case 1 -> {
					if (!firstAbs.equals(tool.drillCrack().pos())) {
						helper.assertTrue(t < 100, "ardoise reposée jamais entamée : état " + tool.status());
						return;
					}
					tool.setContinuous(false);
					stoppedAt[0] = t;
					phase[0] = 2;
				}
				default -> {
					if (tool.drillCrack().pos() != null) {
						helper.assertTrue(t - stoppedAt[0] <= 2, "fissure gardée par la foreuse arrêtée");
						return;
					}
					List<PacketProbe.Received> cracks = witness.cracks(firstAbs::equals);
					helper.assertTrue(!cracks.isEmpty() && PacketProbe.crack(cracks.getLast()).getProgress() == -1,
						"fissure effacée à l'arrêt : " + stages(cracks));
					helper.assertBlockPresent(Blocks.DEEPSLATE, first);
					helper.assertValueEqual(tool.status(), ShipToolStatus.IDLE, "foreuse arrêtée");
					witness.remove(helper);
					helper.succeed();
				}
			}
		}, witness));
	}

	/**
	 * Neige (0,2 de dureté : 6 blocs par tick à plein débit) : par tick, au plus {@link DrillEffects#breakEventsPerTick}
	 * événement de casse, {@link DrillEffects#burstsPerTick} gerbes d'éclats et une fissure ; la borne joue (un tick casse au
	 * moins 4 blocs) et rien n'est perdu : les 18 blocs de la zone (deux couches de 3 × 3, coins compris) sont minés, 4 boules
	 * de neige chacun au cargo.
	 */
	@GameTest(environment = EFFECTS, maxTicks = 80)
	public void shipDrillEffectsAreBoundedPerTick(GameTestHelper helper) {
		ShipToolBlockEntity tool = worldDrill(helper);
		List<BlockPos> snow = new ArrayList<>();
		for (int x = 3; x <= 4; x++) {
			for (int y = 0; y <= 2; y++) {
				for (int z = 2; z <= 4; z++) {
					BlockPos pos = new BlockPos(x, y, z);
					helper.setBlock(pos, Blocks.SNOW_BLOCK);
					snow.add(pos);
				}
			}
		}
		AABB area = new AABB(helper.absolutePos(new BlockPos(3, 0, 2))).minmax(new AABB(helper.absolutePos(new BlockPos(4, 2, 4)))).inflate(0.6);
		BlockDefinitions.ShipToolDefinition def = BlockDefinitions.SHIP_DRILL;
		Set<BlockPos> zone = Set.copyOf(ToolVolume.drillBox(helper.absolutePos(TOOL), Direction.EAST, def.radius(), 2.0 * def.forward()).cells());
		long inZone = snow.stream().filter(pos -> zone.contains(helper.absolutePos(pos))).count();
		helper.assertValueEqual(inZone, 18L, "neige dans la zone de 3 × 3 × 2");
		PacketProbe witness = PacketProbe.spawn(helper, GameType.SURVIVAL, new BlockPos(1, 1, 7), "temoin");
		int[] previous = {snow.size()};
		int[] maxPerTick = {0};
		long[] quietSince = {-1};
		helper.onEachTick(() -> guarded(helper, () -> {
			long t = helper.getTick();
			int left = (int) snow.stream().filter(pos -> helper.getBlockState(pos).is(Blocks.SNOW_BLOCK)).count();
			maxPerTick[0] = Math.max(maxPerTick[0], previous[0] - left);
			previous[0] = left;
			if (tool.status() != ShipToolStatus.NO_TARGET) {
				helper.assertTrue(t < 60, "la foreuse n'a pas fini : état " + tool.status() + ", " + left + " blocs");
				quietSince[0] = -1;
				return;
			}
			if (quietSince[0] < 0) {
				quietSince[0] = t;
			}
			if (t - quietSince[0] < 2) {
				return;
			}
			int mined = snow.size() - left;
			Map<Long, Integer> events = new HashMap<>();
			for (PacketProbe.Received r : witness.levelEvents(LevelEvent.PARTICLES_DESTROY_BLOCK, pos -> area.contains(Vec3.atCenterOf(pos)))) {
				events.merge(r.tick(), 1, Integer::sum);
			}
			Map<Long, Integer> bursts = new HashMap<>();
			for (PacketProbe.Received r : witness.blockParticles(area)) {
				if (PacketProbe.particles(r).getCount() == BURST_PARTICLES) {
					bursts.merge(r.tick(), 1, Integer::sum);
				}
			}
			Map<Long, Integer> cracks = new HashMap<>();
			for (PacketProbe.Received r : witness.cracks(pos -> area.contains(Vec3.atCenterOf(pos)))) {
				cracks.merge(r.tick(), 1, Integer::sum);
			}
			int eventCount = events.values().stream().mapToInt(Integer::intValue).sum();
			int burstCount = bursts.values().stream().mapToInt(Integer::intValue).sum();
			SpaceCraft.LOGGER.info("[DrillEffectsTest] neige : {} blocs minés (au plus {} par tick), {} événements de casse {}, {} gerbes {}, fissures {}",
				mined, maxPerTick[0], eventCount, events, burstCount, bursts, cracks);
			helper.assertValueEqual((long) mined, inZone, "blocs de neige minés (ceux de la zone)");
			helper.assertValueEqual(TopologyTests.count(cargo(helper), Items.SNOWBALL), 4 * mined, "boules de neige au cargo");
			helper.assertTrue(maxPerTick[0] >= 4, "la borne n'a pas joué : au plus " + maxPerTick[0] + " blocs par tick");
			helper.assertTrue(eventCount >= 1, "aucun événement de casse");
			helper.assertTrue(events.values().stream().allMatch(n -> n <= DrillEffects.breakEventsPerTick), "événements de casse par tick : " + events);
			helper.assertTrue(bursts.values().stream().allMatch(n -> n <= DrillEffects.burstsPerTick), "gerbes par tick : " + bursts);
			helper.assertTrue(cracks.values().stream().allMatch(n -> n <= 1), "fissures par tick : " + cracks);
			helper.assertTrue(eventCount + burstCount < mined, "chaque bloc a eu son effet : la borne n'a rien retenu");
			witness.remove(helper);
			helper.succeed();
		}, witness));
	}
}
