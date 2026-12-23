package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.network.payload.ShipContentsPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.storage.ShipBlockStorage;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * Bancs serveur du lot F de P8 (P8_DESIGN §9.6 et §16), lot isolé {@code ship_perf} : taille réseau du contenu complet d'un
 * vaisseau de 5 000 blocs (cible 256 Kio), pour la coque de référence du banc de rendu ({@link PerfShips#hull5000()}) et un
 * pavé plein de 20 × 10 × 25 ; coût du plafond d'assemblage ({@link ShipSettings#ASSEMBLY_CEILING}). Journalisé {@code [ShipPerf]}.
 */
public class ShipPerfGameTests {
	private static final String SHIP_PERF = "spacecraft-test:ship_perf";
	private static final int CONTENTS_BUDGET_BYTES = 256 * 1024;

	@GameTest(environment = SHIP_PERF, maxTicks = 20)
	public void shipContentsNetworkSize(GameTestHelper helper) {
		ShipBlockStorage solid = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 19, 9, 24)) {
			solid.setBlockState(pos, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		StringBuilder report = new StringBuilder();
		for (ShipBlockStorage storage : new ShipBlockStorage[] {PerfShips.hull5000(), solid}) {
			// Contenu tel qu'envoyé quand un joueur commence à suivre le vaisseau (ShipSync).
			long start = System.nanoTime();
			ShipContentsPayload payload = ShipContentsPayload.of(1, storage, BlockPos.ZERO);
			long encodeNanos = System.nanoTime() - start;
			int size = payload.encodedSize();
			report.append(String.format(Locale.ROOT, "%d blocs en %d sections : %.1f Kio (encodage %.2f ms) ; ",
				storage.blockCount(), storage.sectionKeys().size(), size / 1024.0, encodeNanos / 1.0e6));
			helper.assertTrue(size <= CONTENTS_BUDGET_BYTES, "contenu de " + storage.blockCount() + " blocs : " + size + " octets");
		}
		SpaceCraft.LOGGER.info("[ShipPerf] réseau, contenu complet (cible 256 Kio) : {}", report);
		helper.succeed();
	}

	/** Côté du cube du banc du plafond d'assemblage : 32³ = {@link ShipSettings#ASSEMBLY_CEILING} blocs. */
	private static final int CEILING_SIDE = 32;
	/** Borne large d'un assemblage ou d'un désassemblage au plafond (ms) ; la mesure attendue est autour d'une seconde au plus. */
	private static final long CEILING_BUDGET_MS = 2_000;

	/**
	 * Coût du plafond d'assemblage (tailles réglables, B5) : cube plein de 32 × 32 × 32 blocs d'armure légère posé dans le monde
	 * (chunks forcés), assemblé en un seul appel au plafond {@link ShipSettings#ASSEMBLY_CEILING}, contenu complet encodé, puis
	 * désassemblé ; deux tours (le premier à froid). Chaque opération sous {@value #CEILING_BUDGET_MS} ms ; mesures journalisées.
	 * Zone de 32 × 10 × 32 ({@link LoadAuditGameTests#ROOMY}) : le cube tient dans l'emprise du test. Dans la zone de 8 par défaut,
	 * il couvrait les deux tests suivants de la rangée et les rangées d'après (suite complète du 2026-12-16 : batterie de
	 * {@code ShipToolGameTests#fourDrillsInBuiltBlocksFitTheBudget} écrasée, foreuses sans énergie, et cube relié à leurs blocs,
	 * assemblage refusé au-delà de 32 768 blocs).
	 */
	@GameTest(environment = SHIP_PERF, structure = LoadAuditGameTests.ROOMY, maxTicks = 400)
	public void assemblyCeilingCost(GameTestHelper helper) {
		helper.assertValueEqual(CEILING_SIDE * CEILING_SIDE * CEILING_SIDE, ShipSettings.ASSEMBLY_CEILING, "cube du banc");
		ServerLevel level = helper.getLevel();
		BlockPos min = helper.absolutePos(new BlockPos(0, 2, 0));
		BlockPos max = min.offset(CEILING_SIDE - 1, CEILING_SIDE - 1, CEILING_SIDE - 1);
		LongSet forced = TopologyTests.forceChunks(level, min.offset(-16, 0, -16), max.offset(16, 0, 16));
		BlockState armor = ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState();
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(blockTicking(level, min.offset(-1, 0, -1)) && blockTicking(level, max.offset(1, 0, 1)),
				"chunks du banc pas encore actifs"))
			.thenExecute(() -> {
				StringBuilder report = new StringBuilder();
				try {
					for (int round = 1; round <= 2; round++) {
						for (BlockPos pos : BlockPos.betweenClosed(min, max)) {
							level.setBlock(pos, armor, Block.UPDATE_CLIENTS);
						}
						long start = System.nanoTime();
						ShipOperationResult assembled = ShipAssembler.assemble(level, min, ShipSettings.ASSEMBLY_CEILING, null);
						long assembleNanos = System.nanoTime() - start;
						helper.assertTrue(assembled.success(), "assemblage au plafond refusé : " + assembled.message().getString());
						ShipEntity ship = assembled.ship();
						helper.assertValueEqual(ship.getStorage().blockCount(), ShipSettings.ASSEMBLY_CEILING, "blocs assemblés");
						start = System.nanoTime();
						int size = ShipContentsPayload.of(ship.getId(), ship.getStorage(), ship.getSeedOrigin()).encodedSize();
						long encodeNanos = System.nanoTime() - start;
						start = System.nanoTime();
						ShipOperationResult back = ShipDisassembler.disassemble(ship);
						long disassembleNanos = System.nanoTime() - start;
						helper.assertTrue(back.success(), "désassemblage au plafond refusé : " + back.message().getString());
						report.append(String.format(Locale.ROOT, "tour %d : assemblage %.0f ms, désassemblage %.0f ms, contenu %d octets (%.1f Kio, "
							+ "encodage %.1f ms) ; ", round, assembleNanos / 1.0e6, disassembleNanos / 1.0e6, size, size / 1024.0, encodeNanos / 1.0e6));
						helper.assertTrue(assembleNanos / 1_000_000 < CEILING_BUDGET_MS, "assemblage au plafond : " + assembleNanos / 1_000_000 + " ms");
						helper.assertTrue(disassembleNanos / 1_000_000 < CEILING_BUDGET_MS,
							"désassemblage au plafond : " + disassembleNanos / 1_000_000 + " ms");
						helper.assertTrue(size <= ShipContentsPayload.MAX_SIZE, "contenu au plafond : " + size + " octets");
					}
					SpaceCraft.LOGGER.info("[ShipPerf] plafond d'assemblage, cube de {} blocs : {}", ShipSettings.ASSEMBLY_CEILING, report);
				} finally {
					for (BlockPos pos : BlockPos.betweenClosed(min, max)) {
						level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
					}
					TopologyTests.releaseChunks(level, forced);
				}
			})
			.thenSucceed();
	}

	/** Comme {@code ShipAssembler#isBlockTicking} : chunk chargé et au moins « blocs actifs ». */
	private static boolean blockTicking(ServerLevel level, BlockPos pos) {
		LevelChunk chunk = level.getChunkSource().getChunkNow(SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getZ()));
		return chunk != null && chunk.getFullStatus().isOrAfter(FullChunkStatus.BLOCK_TICKING);
	}
}
