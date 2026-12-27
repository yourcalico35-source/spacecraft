package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.interact.ShipProtection;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BarrelBlockEntity;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.jspecify.annotations.Nullable;

/**
 * Désassemblage d'un vaisseau dans une zone protégée par un mod (audit de sécurité de la 0.3.0) : chaque case remplie est jugée comme
 * une pose du joueur ({@code ShipProtection#firstDeniedPlacement}), un seul refus refuse tout, rien n'a changé. Un « mod de protection »
 * de test refuse une boîte à un joueur, soit à la casse, soit au clic. Têtes d'articulation : {@code
 * JointConversionGameTests#protectedHeadCellRefusesDisassembly}.
 */
public class DisassemblyProtectionGameTests {
	private static final String PROTECTED = "message.spacecraft.ship.protected";

	/** Zone refusée à un joueur : à la casse ou au clic ; appels reçus pour lui, et ceux qui n'avaient pas la forme d'une pose simulée. */
	private static final class Claim {
		final BoundingBox box;
		final boolean clicks;
		final AtomicInteger calls = new AtomicInteger();
		final AtomicInteger unexpected = new AtomicInteger();

		Claim(BoundingBox box, boolean clicks) {
			this.box = box;
			this.clicks = clicks;
		}
	}

	private static final Map<UUID, Claim> CLAIMS = new ConcurrentHashMap<>();

	static {
		PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, blockEntity) -> {
			Claim claim = claimOf(player);
			return claim == null || claim.clicks || !claim.box.isInside(pos);
		});
		UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
			Claim claim = claimOf(player);
			if (claim != null && !(player.getItemInHand(hand).getItem() instanceof BlockItem)) {
				claim.unexpected.incrementAndGet();
			}
			return claim != null && claim.clicks && claim.box.isInside(hit.getBlockPos()) ? InteractionResult.FAIL : InteractionResult.PASS;
		});
	}

	private static @Nullable Claim claimOf(Player player) {
		Claim claim = CLAIMS.get(player.getUUID());
		if (claim != null) {
			claim.calls.incrementAndGet();
			if (!ShipProtection.simulating()) {
				claim.unexpected.incrementAndGet();
			}
		}
		return claim;
	}

	/** Refuse au joueur les cases {@code from} à {@code to} (relatives au test, comprises), à la casse ou au clic, jusqu'à {@link #release}. */
	static void claim(GameTestHelper helper, Player player, BlockPos from, BlockPos to, boolean clicks) {
		CLAIMS.put(player.getUUID(), new Claim(BoundingBox.fromCorners(helper.absolutePos(from), helper.absolutePos(to)), clicks));
		TestCleanups.always(helper, () -> release(player));
	}

	static void release(Player player) {
		CLAIMS.remove(player.getUUID());
	}

	/** Plaque d'armure de 3 × 3 et tonneau de 5 diamants au milieu, exactement sur la grille du monde. */
	private static ShipEntity plate(GameTestHelper helper, BlockPos origin) {
		BlockPos scratch = new BlockPos(7, 7, 7);
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(2, 0, 2), TopologyTests.armor());
		storage.setBlockState(new BlockPos(1, 1, 1), Blocks.BARREL.defaultBlockState());
		helper.setBlock(scratch, Blocks.BARREL);
		BarrelBlockEntity barrel = helper.getBlockEntity(scratch, BarrelBlockEntity.class);
		barrel.setItem(0, new ItemStack(Items.DIAMOND, 5));
		storage.setBlockEntityData(new BlockPos(1, 1, 1), barrel.saveWithFullMetadata(helper.getLevel().registryAccess()));
		barrel.clearContent();
		helper.setBlock(scratch, Blocks.AIR);
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		TestCleanups.always(helper, ship::discard);
		return ship;
	}

	private static void assertPlaced(GameTestHelper helper, ShipOperationResult result, ShipEntity ship, BlockPos origin, String what) {
		helper.assertTrue(result.success(), what + " : désassemblage refusé : " + result.message().getString());
		helper.assertTrue(ship.isRemoved(), what + " : vaisseau resté");
		for (BlockPos cell : BlockPos.betweenClosed(origin, origin.offset(2, 0, 2))) {
			helper.assertValueEqual(helper.getBlockState(cell), TopologyTests.armor(), what + " : bloc posé en " + cell.toShortString());
		}
		BarrelBlockEntity barrel = helper.getBlockEntity(origin.offset(1, 1, 1), BarrelBlockEntity.class);
		helper.assertValueEqual(TopologyTests.count(barrel, Items.DIAMOND), 5, what + " : contenu du tonneau");
		barrel.clearContent();
		for (BlockPos cell : BlockPos.betweenClosed(origin, origin.offset(2, 1, 2))) {
			helper.setBlock(cell, Blocks.AIR);
		}
	}

	/**
	 * Une seule case protégée, dans un coin : désassemblage refusé en entier avec la position, vaisseau et monde intacts, objet en main
	 * rendu tel quel, que le mod de protection refuse la casse ou le clic. Témoins : zone voisine du vaisseau, désassemblage permis et
	 * contenu gardé ; commande d'administration, permise dans la zone protégée comme avant.
	 */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 20)
	public void oneProtectedCellRefusesEverything(GameTestHelper helper) {
		Probe player = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(0, 1, 0), TestPlayers.uniqueName("claim"), false);
		TestCleanups.always(helper, () -> TestPlayers.disconnect(helper, player));
		ItemStack held = new ItemStack(ModItems.GRID_CONVERTER);
		player.setItemInHand(InteractionHand.MAIN_HAND, held);
		BlockPos origin = new BlockPos(3, 2, 3);
		BlockPos corner = origin.offset(2, 0, 2);
		for (boolean clicks : new boolean[] {false, true}) {
			String what = clicks ? "clic refusé" : "casse refusée";
			ShipEntity ship = plate(helper, origin);
			int blocks = ship.getStorage().blockCount();
			claim(helper, player, corner, corner, clicks);
			ShipOperationResult refused = ShipDisassembler.disassemble(ship, player);
			helper.assertFalse(refused.success(), what + " : désassemblage permis dans la zone protégée");
			helper.assertTrue(refused.message().getContents() instanceof TranslatableContents contents && contents.getKey().equals(PROTECTED)
				&& contents.getArgs()[0].equals(helper.absolutePos(corner).toShortString()), what + " : message " + refused.message());
			helper.assertTrue(!ship.isRemoved() && ship.getStorage().blockCount() == blocks && ship.getStorage().getBlockEntityData(new BlockPos(1, 1, 1)) != null,
				what + " : vaisseau changé par un refus");
			for (BlockPos cell : BlockPos.betweenClosed(origin.offset(-1, -1, -1), origin.offset(3, 2, 3))) {
				helper.assertTrue(helper.getBlockState(cell).isAir(), what + " : monde changé en " + cell.toShortString());
			}
			helper.assertTrue(player.getMainHandItem() == held && held.getCount() == 1, what + " : objet en main " + player.getMainHandItem());
			Claim claim = CLAIMS.get(player.getUUID());
			helper.assertTrue(claim.calls.get() > 0, what + " : mod de protection jamais consulté");
			helper.assertValueEqual(claim.unexpected.get(), 0, what + " : appels sans marque de simulation ou sans bloc en main");

			// Zone collée au vaisseau, sans aucune de ses cases.
			claim(helper, player, corner.east(), corner.east().above(2), clicks);
			assertPlaced(helper, ShipDisassembler.disassemble(ship, player), ship, origin, what + ", zone voisine");
			helper.assertTrue(player.getMainHandItem() == held, what + " : objet en main après la réussite " + player.getMainHandItem());
		}
		ShipEntity ship = plate(helper, origin);
		claim(helper, player, origin, corner.above(), false);
		assertPlaced(helper, ShipDisassembler.disassemble(ship), ship, origin, "commande d'administration");
		helper.succeed();
	}

	/**
	 * Coût du contrôle pour le plus gros vaisseau par défaut (16 384 cases, aucune refusée) : meilleure de cinq mesures, borne large (le
	 * contrôle n'a lieu qu'une fois par désassemblage). Un refus à la première case s'arrête là.
	 */
	@GameTest(environment = TopologyTests.SHIP_PERF, structure = TopologyTests.WIDE, maxTicks = 100)
	public void protectionCheckOfTheLargestShip(GameTestHelper helper) {
		Probe player = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), TestPlayers.uniqueName("cout"), false);
		TestCleanups.always(helper, () -> TestPlayers.disconnect(helper, player));
		List<BlockPos> cells = new ArrayList<>(16_384);
		for (BlockPos cell : BlockPos.betweenClosed(new BlockPos(0, 10, 0), new BlockPos(15, 73, 15))) {
			cells.add(helper.absolutePos(cell));
		}
		helper.assertValueEqual(cells.size(), 16_384, "cases");
		long best = Long.MAX_VALUE;
		for (int i = 0; i < 5; i++) {
			long start = System.nanoTime();
			BlockPos denied = ShipProtection.firstDeniedPlacement(player, helper.getLevel(), cells);
			best = Math.min(best, System.nanoTime() - start);
			helper.assertTrue(denied == null, "case refusée : " + denied);
		}
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[DisassemblyProtection] 16 384 cases : %.2f ms", best / 1.0e6));
		helper.assertTrue(best < 400_000_000L, "contrôle de 16 384 cases : " + best / 1.0e6 + " ms");
		claim(helper, player, new BlockPos(0, 10, 0), new BlockPos(15, 73, 15), false);
		helper.assertValueEqual(ShipProtection.firstDeniedPlacement(player, helper.getLevel(), cells), cells.getFirst(), "première case refusée");
		helper.assertValueEqual(CLAIMS.get(player.getUUID()).calls.get(), 1, "consultations après un refus");
		helper.succeed();
	}
}
