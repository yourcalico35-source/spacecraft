package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.ship.ShipChunkTicket;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.level.ChunkLevel;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.Ticket;
import net.minecraft.server.level.TicketType;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.TicketStorage;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Vaisseaux et chunks (revue P2b/P2c) : tickets partagés entre vaisseaux d'un même chunk, zone chargée à la taille du
 * vaisseau, durée de vie des tickets d'un vaisseau inoccupé (dérive en apesanteur, gel sans fin), vaisseau figé sous le
 * monde, vitesses imposées bornées, garage revérifié au chargement, délai entre deux changements de poste.
 *
 * <p>Les vaisseaux qui bougent sont placés au-delà de l'altitude d'orbite (y = 1400 : gravité nulle, aucun bloc) à la
 * verticale de la structure de test, dont les chunks sont forcés par le serveur de test : ils restent tickés même sans
 * ticket, et ne gênent aucun autre test.
 */
public class ShipTicketGameTests {
	private static final double ORBIT_Y = 1400.0;

	private static ShipEntity spawn(GameTestHelper helper, ShipBlockStorage storage, BlockPos origin) {
		ShipEntity ship = ShipEntity.create(helper.getLevel(), storage, origin);
		helper.assertTrue(helper.getLevel().addFreshEntity(ship), "ajout du vaisseau");
		return ship;
	}

	/** Pavé plein de {@code block}, coin minimal en (0, 0, 0). */
	private static ShipBlockStorage box(int sizeX, int sizeY, int sizeZ, Block block) {
		ShipBlockStorage storage = new ShipBlockStorage();
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, sizeX - 1, sizeY - 1, sizeZ - 1)) {
			storage.setBlockState(pos, block.defaultBlockState());
		}
		return storage;
	}

	/** Coin d'un vaisseau en orbite à la verticale du point relatif (x, z) de la structure. */
	private static BlockPos orbit(GameTestHelper helper, int x, int z, int extraY) {
		return helper.absolutePos(new BlockPos(x, 0, z)).atY((int) ORBIT_Y + extraY);
	}

	/** Le ticket vanilla de ce type et de ce rayon est-il présent sur le chunk ? */
	private static boolean hasVanillaTicket(ServerLevel level, ChunkPos chunk, TicketType type, int radius) {
		int ticketLevel = ChunkLevel.byStatus(FullChunkStatus.FULL) - radius;
		TicketStorage storage = level.getDataStorage().computeIfAbsent(TicketStorage.TYPE);
		for (Ticket ticket : storage.getTickets(chunk.pack())) {
			if (ticket.getType() == type && ticket.getTicketLevel() == ticketLevel) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Deux vaisseaux de même taille dans le même chunk partagent les mêmes tickets vanilla (dédoublonnés par type et
	 * rayon) : quand l'un s'endort, l'autre, toujours en mouvement, garde les siens. Le dernier parti les retire.
	 */
	@GameTest(maxTicks = 200)
	public void twoShipsInOneChunkShareTheirTickets(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		// Même colonne (x, z), 10 blocs d'écart en hauteur : même chunk quelle que soit la position de la structure.
		ShipEntity mover = spawn(helper, box(2, 1, 2, ModBlocks.LIGHT_ARMOR_BLOCK), orbit(helper, 3, 3, 0));
		ShipEntity sleeper = spawn(helper, box(2, 1, 2, ModBlocks.LIGHT_ARMOR_BLOCK), orbit(helper, 3, 3, 10));
		// Le premier monte lentement (éveillé tout le test) ; le second, lancé 10 ticks plus tard sous le seuil de sommeil,
		// s'endort au bout d'1 s : à mi-chemin entre deux renouvellements des tickets du premier, qui ne masquent rien.
		mover.setVelocity(new Vector3d(0.0, 0.05, 0.0));
		ChunkPos[] chunk = new ChunkPos[1];
		int[] radius = new int[1];
		helper.startSequence()
			.thenExecuteAfter(10, () -> sleeper.setVelocity(new Vector3d(0.0, 0.005, 0.0)))
			.thenExecuteAfter(2, () -> {
				chunk[0] = mover.ticketChunk();
				radius[0] = mover.ticketRadius();
				helper.assertTrue(chunk[0] != null && chunk[0].equals(sleeper.ticketChunk()), "les deux vaisseaux retiennent le même chunk : "
					+ chunk[0] + " / " + sleeper.ticketChunk());
				helper.assertValueEqual(sleeper.ticketRadius(), radius[0], "même rayon de chargement");
				// Au moins deux : un vaisseau d'un test voisin peut partager le chunk.
				helper.assertTrue(ShipChunkTicket.holders(level, ShipChunkTicket.SIMULATION, chunk[0], ShipChunkTicket.SIMULATION_RADIUS) >= 2,
					"deux références sur le ticket de simulation");
				helper.assertTrue(hasVanillaTicket(level, chunk[0], ShipChunkTicket.SIMULATION, ShipChunkTicket.SIMULATION_RADIUS),
					"ticket de simulation posé");
			})
			.thenWaitUntil(() -> helper.assertTrue(sleeper.isAsleep(), "le second vaisseau doit s'endormir"))
			.thenExecute(() -> {
				helper.assertTrue(sleeper.ticketChunk() == null, "le vaisseau endormi rend ses tickets");
				helper.assertTrue(!mover.isAsleep() && chunk[0].equals(mover.ticketChunk()), "le vaisseau en mouvement garde son chunk");
				helper.assertTrue(hasVanillaTicket(level, chunk[0], ShipChunkTicket.SIMULATION, ShipChunkTicket.SIMULATION_RADIUS),
					"le ticket de simulation partagé doit rester pour le vaisseau en mouvement");
				helper.assertTrue(hasVanillaTicket(level, chunk[0], ShipChunkTicket.LOADING, radius[0]),
					"le ticket de chargement partagé doit rester pour le vaisseau en mouvement");
				helper.assertTrue(ShipChunkTicket.holders(level, ShipChunkTicket.LOADING, chunk[0], radius[0]) >= 1, "référence restante");
				mover.stopMotion();
			})
			.thenWaitUntil(() -> helper.assertTrue(mover.isAsleep(), "le premier vaisseau arrêté doit s'endormir"))
			.thenExecuteAfter(1, () -> {
				helper.assertTrue(mover.ticketChunk() == null, "le vaisseau endormi ne retient plus le chunk");
				// Sans plus aucune référence (un test voisin pourrait en garder une), les tickets vanilla sont retirés.
				helper.assertTrue(ShipChunkTicket.holders(level, ShipChunkTicket.SIMULATION, chunk[0], ShipChunkTicket.SIMULATION_RADIUS) > 0
					|| !hasVanillaTicket(level, chunk[0], ShipChunkTicket.SIMULATION, ShipChunkTicket.SIMULATION_RADIUS),
					"le dernier vaisseau parti retire le ticket de simulation");
				helper.assertTrue(ShipChunkTicket.holders(level, ShipChunkTicket.LOADING, chunk[0], radius[0]) > 0
					|| !hasVanillaTicket(level, chunk[0], ShipChunkTicket.LOADING, radius[0]), "le dernier vaisseau parti retire le ticket de chargement");
				mover.discard();
				sleeper.discard();
			})
			.thenSucceed();
	}

	/**
	 * Un grand vaisseau inoccupé (barre de 100 blocs) en mouvement : sa zone chargée suit sa taille, il avance ; avec
	 * l'ancien rayon fixe de 2 chunks, sa zone balayée touchait un chunk jamais chargé et il gelait pour toujours.
	 * Après le délai d'un vaisseau inoccupé, il rend ses chunks. Placé loin de la grille de tests (dont les chunks forcés
	 * couvriraient ses extrémités) : seul le chunk de son centre est forcé, comme une zone tenue par un joueur. Le serveur
	 * de test enchaîne les ticks sans attendre : la génération des chunks neufs peut prendre des milliers de ticks, bien
	 * plus que le délai d'inoccupation ; tant qu'il est gelé, une vitesse réimposée (activité) le prolonge.
	 */
	@GameTest(maxTicks = 6000)
	public void largeUnoccupiedShipIsNotFrozenThenReleasesItsChunks(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		BlockPos center = helper.absolutePos(new BlockPos(3, 0, 3)).offset(4096, 0, 0).atY((int) ORBIT_Y);
		ChunkPos centerChunk = ChunkPos.containing(center);
		// Bord de la zone balayée (bout de la barre + marge) : à 3 chunks au moins du centre, quel que soit x dans le chunk.
		ChunkPos farEnd = ChunkPos.containing(center.offset(51, 0, 0));
		level.setChunkForced(centerChunk.x(), centerChunk.z(), true);
		level.getChunk(centerChunk.x(), centerChunk.z());
		ShipEntity[] holder = new ShipEntity[1];
		double[] startY = new double[1];
		boolean[] waitingForChunks = {true};
		int[] frozenTicks = {0};
		helper.onEachTick(() -> {
			if (waitingForChunks[0] && holder[0] != null && holder[0].isFrozen() && ++frozenTicks[0] % 50 == 0) {
				holder[0].setVelocity(new Vector3d(0.0, 0.2, 0.0));
			}
		});
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				helper.assertTrue(farEnd.x() - centerChunk.x() >= 3, "précondition : bord de la zone à 3 chunks du centre");
				helper.assertTrue(level.getChunkSource().getChunkNow(farEnd.x(), farEnd.z()) == null,
					"précondition : le chunk du bord de la zone n'est pas chargé");
				ShipEntity ship = spawn(helper, box(100, 1, 1, ModBlocks.LIGHT_ARMOR_BLOCK), center.offset(-50, 0, 0));
				ship.setVelocity(new Vector3d(0.0, 0.2, 0.0));
				holder[0] = ship;
				startY[0] = ship.getTransform().position().y();
			})
			// Le chunk forcé à l'instant devient « entity ticking » en quelques ticks : le vaisseau prend alors ses tickets.
			.thenWaitUntil(() -> helper.assertTrue(holder[0].ticketRadius() >= 4, "zone chargée à la taille du vaisseau : rayon "
				+ holder[0].ticketRadius() + " pour un rayon englobant de " + Math.round(holder[0].getBoundingRadius()) + " blocs"))
			.thenWaitUntil(() -> {
				helper.assertTrue(!holder[0].isFrozen(), "le grand vaisseau ne doit pas rester gelé");
				helper.assertTrue(holder[0].getTransform().position().y() > startY[0] + 0.05, "le grand vaisseau doit avancer");
			})
			.thenExecute(() -> {
				waitingForChunks[0] = false;
				SpaceCraft.LOGGER.info("[ShipTicketTest] grand vaisseau dégelé après {} ticks de gel (génération des chunks)", frozenTicks[0]);
			})
			.thenWaitUntil(() -> helper.assertTrue(holder[0].ticketChunk() == null, "inoccupé depuis "
				+ ShipSettings.unoccupiedTicketTicks + " ticks, il doit rendre ses chunks"))
			.thenExecute(() -> {
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ShipTicketTest] grand vaisseau : chunks rendus, état %s, montée %.2f blocs",
					holder[0].getMotionState(), holder[0].getTransform().position().y() - startY[0]));
				holder[0].discard();
				level.setChunkForced(centerChunk.x(), centerChunk.z(), false);
			})
			.thenSucceed();
	}

	/**
	 * Un vaisseau inoccupé dont une extrémité est hors de toute zone que le ticket peut charger (bloc à 640 blocs) est
	 * gelé ; il rend ses chunks au bout de {@link ShipSettings#frozenTicketReleaseTicks} ticks de gel, avant la fin du
	 * délai d'un vaisseau inoccupé, sans jamais charger le chunk lointain.
	 */
	@GameTest(maxTicks = 200)
	public void frozenUnoccupiedShipReleasesItsChunks(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		int far = 640;
		ShipBlockStorage storage = box(3, 3, 3, ModBlocks.HEAVY_ARMOR_BLOCK);
		storage.setBlockState(new BlockPos(0, 0, far), ModBlocks.WINDOW_BLOCK.defaultBlockState());
		BlockPos origin = orbit(helper, 2, 2, 0);
		int farChunkX = origin.getX() >> 4;
		int farChunkZ = (origin.getZ() + far) >> 4;
		if (level.getChunkSource().getChunkNow(farChunkX, farChunkZ) != null) {
			helper.fail("précondition : le chunk lointain " + farChunkX + ", " + farChunkZ + " est déjà chargé");
		}
		ShipEntity ship = spawn(helper, storage, origin);
		ship.setVelocity(new Vector3d(0.5, 0.0, 0.0));
		helper.assertTrue(ShipSettings.frozenTicketReleaseTicks + 20 < ShipSettings.unoccupiedTicketTicks,
			"précondition : le gel rend les chunks avant la fin du délai d'inoccupation");
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				helper.assertTrue(ship.isFrozen(), "le vaisseau aurait dû être gelé (état " + ship.getMotionState() + ")");
				helper.assertTrue(ship.ticketChunk() != null, "gelé depuis peu, il garde ses chunks (la zone peut encore se charger)");
				helper.assertValueEqual(ship.ticketRadius(), ShipSettings.maxTicketRadius, "zone chargée plafonnée");
			})
			.thenExecuteAfter(ShipSettings.frozenTicketReleaseTicks + 5, () -> {
				helper.assertTrue(ship.isFrozen(), "toujours gelé");
				helper.assertTrue(ship.ticketChunk() == null, "gelé depuis " + ShipSettings.frozenTicketReleaseTicks + " ticks, il rend ses chunks");
				helper.assertTrue(ship.getVelocity().x() > 0.49, "gelé : vitesse conservée " + ship.getVelocity());
				helper.assertTrue(level.getChunkSource().getChunkNow(farChunkX, farChunkZ) == null, "le chunk lointain n'a jamais été chargé");
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Vaisseau inoccupé en apesanteur, sans amortisseurs ni frottement : il dérive sans fin. Il retient ses chunks pendant
	 * le délai d'un vaisseau inoccupé, puis plus rien (il continue de dériver tant que son chunk est simulé) ; une
	 * vitesse imposée (activité) relance le délai.
	 */
	@GameTest(maxTicks = 300)
	public void driftingShipInZeroGravityStopsHoldingChunks(GameTestHelper helper) {
		ShipEntity ship = spawn(helper, box(2, 2, 2, ModBlocks.LIGHT_ARMOR_BLOCK), orbit(helper, 3, 3, 0));
		ship.setVelocity(new Vector3d(0.0, 0.05, 0.0));
		helper.startSequence()
			.thenExecuteAfter(10, () -> helper.assertTrue(ship.ticketChunk() != null, "en dérive, il retient d'abord ses chunks"))
			.thenExecuteAfter(ShipSettings.unoccupiedTicketTicks, () -> {
				helper.assertTrue(ship.getMotionState() == ShipEntity.MotionState.ACTIVE, "toujours en dérive : " + ship.getMotionState());
				helper.assertTrue(ship.ticketChunk() == null, "inoccupé depuis " + ShipSettings.unoccupiedTicketTicks
					+ " ticks, il ne doit plus retenir de chunks");
				ship.setVelocity(new Vector3d(0.0, 0.1, 0.0));
			})
			.thenExecuteAfter(1, () -> {
				helper.assertTrue(ship.ticketChunk() != null, "une vitesse imposée relance la rétention des chunks");
				ship.discard();
			})
			.thenSucceed();
	}

	/** Un joueur attaché (vie à bord) garde le vaisseau chargé et simulé au-delà du délai d'un vaisseau inoccupé. */
	@SuppressWarnings("removal")
	@GameTest(maxTicks = 300)
	public void attachedPlayerKeepsTheShipLoaded(GameTestHelper helper) {
		ShipEntity ship = spawn(helper, box(3, 1, 3, ModBlocks.LIGHT_ARMOR_BLOCK), orbit(helper, 2, 2, 0));
		ServerPlayer player = helper.makeMockServerPlayerInLevel();
		helper.assertTrue(ServerShipAttachments.serverAttach(player, ship, new Vec3(1.5, 1.0, 1.5), 0.0F, 0.0F), "attache du joueur");
		ship.setVelocity(new Vector3d(0.0, 0.05, 0.0));
		helper.startSequence()
			.thenExecuteAfter(ShipSettings.unoccupiedTicketTicks + 20, () -> {
				try {
					helper.assertTrue(ShipAttachable.isAttached(player), "le joueur est resté attaché");
					helper.assertTrue(ship.ticketChunk() != null, "un vaisseau avec un joueur attaché retient ses chunks");
				} finally {
					helper.getLevel().getServer().getPlayerList().remove(player);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Sous {@code minY − 64}, un vaisseau qui tombe est arrêté et figé (gravité comprise), ne retient aucun chunk et n'est
	 * pas supprimé ; ramené au-dessus, il reprend sa physique.
	 */
	@GameTest(maxTicks = 100)
	public void shipBelowTheWorldIsStoppedAndFrozen(GameTestHelper helper) {
		helper.assertTrue(ShipSettings.gravityEnabled, "précondition : gravité des vaisseaux activée (valeur par défaut)");
		ServerLevel level = helper.getLevel();
		int floor = level.getMinY() - ShipEntity.BELOW_WORLD_MARGIN;
		ShipBlockStorage storage = box(2, 1, 2, ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipEntity ship = spawn(helper, storage, helper.absolutePos(new BlockPos(3, 0, 3)).atY(floor - 10));
		ship.setVelocity(new Vector3d(1.0, -20.0, 0.0));
		int blocks = ship.getStorage().blockCount();
		Vector3d[] stoppedAt = new Vector3d[1];
		helper.startSequence()
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(ship.isBelowWorld(), "le vaisseau aurait dû être détecté sous le monde");
				helper.assertTrue(ship.getMotionState() == ShipEntity.MotionState.BELOW_WORLD, "état BELOW_WORLD attendu : " + ship.getMotionState());
				helper.assertTrue(ship.getVelocity().length() == 0.0 && ship.getAngularVelocity().length() == 0.0, "arrêté : " + ship.getVelocity());
				helper.assertTrue(ship.ticketChunk() == null, "inoccupé sous le monde, il ne retient aucun chunk");
				stoppedAt[0] = new Vector3d(ship.getTransform().position());
				ship.wakeUp();
			})
			.thenExecuteAfter(20, () -> {
				helper.assertTrue(!ship.isRemoved(), "jamais supprimé");
				helper.assertValueEqual(ship.getStorage().blockCount(), blocks, "blocs conservés");
				helper.assertTrue(ship.getTransform().position().distance(stoppedAt[0]) < 1.0e-12, "figé malgré la gravité : "
					+ ship.getTransform().position() + " au lieu de " + stoppedAt[0]);
				ship.setPose(new Vector3d(stoppedAt[0]).setComponent(1, ORBIT_Y), ship.getTransform().rotation());
				ship.setVelocity(new Vector3d(0.0, 1.0, 0.0));
			})
			.thenExecuteAfter(5, () -> {
				helper.assertTrue(!ship.isBelowWorld(), "ramené au-dessus, il n'est plus sous le monde");
				helper.assertTrue(ship.getTransform().position().y() > ORBIT_Y + 0.1, "il reprend sa physique");
				ship.discard();
			})
			.thenSucceed();
	}

	/** Vitesses imposées (commande, sauvegarde) bornées à la vitesse maximale, dans la même direction ; non finies refusées. */
	@GameTest
	public void imposedVelocitiesAreClamped(GameTestHelper helper) {
		ShipEntity ship = spawn(helper, box(2, 1, 2, ModBlocks.LIGHT_ARMOR_BLOCK), orbit(helper, 3, 3, 0));
		ship.setVelocity(new Vector3d(3000.0, 0.0, 4000.0));
		helper.assertTrue(Math.abs(ship.getVelocity().length() - ShipSettings.maxLinearSpeed) < 1.0e-9, "vitesse bornée : " + ship.getVelocity());
		helper.assertTrue(Math.abs(ship.getVelocity().x() / ship.getVelocity().z() - 0.75) < 1.0e-9, "direction conservée : " + ship.getVelocity());
		ship.setAngularVelocity(new Vector3d(0.0, 50.0, 0.0));
		helper.assertTrue(Math.abs(ship.getAngularVelocity().length() - ShipSettings.maxAngularSpeed) < 1.0e-9,
			"vitesse angulaire bornée : " + ship.getAngularVelocity());
		Vector3d before = new Vector3d(ship.getVelocity());
		ship.setVelocity(new Vector3d(Double.NaN, 0.0, 0.0));
		helper.assertTrue(ship.getVelocity().equals(before), "vitesse non finie refusée : " + ship.getVelocity());

		// Sauvegarde modifiée, ou d'une configuration plus permissive : vitesses un peu au-delà des bornes, ramenées dedans.
		CompoundTag saved = save(helper, ship);
		saved.remove("UUID");
		saved.put("velocity", vector(0.0, -1.5 * ShipSettings.maxLinearSpeed, 0.0));
		saved.put("angular_velocity", vector(1.5 * ShipSettings.maxAngularSpeed, 0.0, 0.0));
		ShipEntity loaded = load(helper, saved);
		helper.assertTrue(Math.abs(loaded.getVelocity().length() - ShipSettings.maxLinearSpeed) < 1.0e-9 && loaded.getVelocity().y() < 0.0,
			"vitesse sauvegardée bornée : " + loaded.getVelocity());
		helper.assertTrue(Math.abs(loaded.getAngularVelocity().length() - ShipSettings.maxAngularSpeed) < 1.0e-9,
			"vitesse angulaire sauvegardée bornée : " + loaded.getAngularVelocity());

		// Vitesse hors de toute borne (emballement des contacts de la 0.2.0, jusqu'à 235 000 m/s enregistrés) : le vaisseau est
		// arrêté, pas relancé à la vitesse maximale.
		saved.put("velocity", vector(0.0, -1.0e6, 0.0));
		saved.put("angular_velocity", vector(1.0e3, 0.0, 0.0));
		ShipEntity runaway = load(helper, saved);
		helper.assertTrue(runaway.getVelocity().length() == 0.0 && runaway.getAngularVelocity().length() == 0.0,
			"vitesse sauvegardée emballée, vaisseau arrêté : " + runaway.getVelocity() + ", " + runaway.getAngularVelocity());
		// La rotation seule ne décide pas de l'arrêt (un petit vaisseau heurté de biais tourne vraiment très vite) : elle est bornée.
		saved.put("velocity", vector(0.0, -50.0, 0.0));
		ShipEntity spinning = load(helper, saved);
		helper.assertTrue(Math.abs(spinning.getVelocity().y() + 50.0) < 1.0e-9
			&& Math.abs(spinning.getAngularVelocity().length() - ShipSettings.maxAngularSpeed) < 1.0e-9,
			"rotation sauvegardée bornée, vitesse gardée : " + spinning.getVelocity() + ", " + spinning.getAngularVelocity());
		ship.stopMotion();
		ship.discard();
		helper.succeed();
	}

	/**
	 * Un vaisseau garé sur ses trains est sauvegardé ; le sol disparaît pendant qu'il est déchargé. Rechargé, il vérifie
	 * dès son premier tick qu'un patin touche encore : il ne reste pas suspendu dans le vide.
	 */
	@GameTest(skyAccess = true, maxTicks = 300)
	public void parkedShipRechecksItsGroundWhenLoaded(GameTestHelper helper) {
		for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 7, 0, 7)) {
			helper.setBlock(pos, Blocks.STONE);
		}
		for (BlockPos pos : BlockPos.betweenClosed(2, 4, 2, 4, 4, 4)) {
			helper.setBlock(pos, ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		for (int[] corner : new int[][] {{2, 2}, {4, 2}, {2, 4}, {4, 4}}) {
			helper.setBlock(new BlockPos(corner[0], 3, corner[1]), ModBlocks.LANDING_GEAR.defaultBlockState().setValue(SEBlock.FACING, Direction.DOWN));
		}
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(2, 4, 2)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		ShipEntity[] loaded = new ShipEntity[1];
		double[] parkedY = new double[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ship.isParked(), "le vaisseau posé sur ses trains doit se garer (état " + ship.getMotionState() + ")"))
			.thenExecute(() -> {
				parkedY[0] = ship.getTransform().position().y();
				CompoundTag saved = save(helper, ship);
				ship.discard();
				// Le sol disparaît pendant que le vaisseau est « déchargé ».
				for (BlockPos pos : BlockPos.betweenClosed(0, 0, 0, 7, 0, 7)) {
					helper.setBlock(pos, Blocks.AIR);
				}
				loaded[0] = load(helper, saved);
				helper.assertTrue(loaded[0].isParked(), "l'état garé est sauvegardé");
				helper.assertTrue(helper.getLevel().addFreshEntity(loaded[0]), "rechargement du vaisseau");
			})
			.thenExecuteAfter(2, () -> helper.assertTrue(!loaded[0].isParked(), "plus aucun patin au sol : le vaisseau rechargé doit repartir"))
			.thenWaitUntil(() -> helper.assertTrue(loaded[0].getTransform().position().y() < parkedY[0] - 0.5, "il doit tomber"))
			.thenExecute(() -> loaded[0].discard())
			.thenSucceed();
	}

	/** Changer de poste à bord : pas plus d'un changement par délai de recharge ({@link ShipEntity#SEAT_CHANGE_COOLDOWN_TICKS}). */
	@SuppressWarnings("removal")
	@GameTest(maxTicks = 60)
	public void seatChangesHaveACooldown(GameTestHelper helper) {
		// Sol de pierre sous les postes : le vaisseau tombait sur le sol de barrières de la zone.
		for (BlockPos pos : BlockPos.betweenClosed(1, 0, 2, 5, 0, 4)) {
			helper.setBlock(pos, Blocks.STONE);
		}
		BlockPos first = new BlockPos(2, 1, 3);
		BlockPos second = first.east(2);
		Cockpits.place(helper, first, Direction.NORTH);
		helper.setBlock(first.east(), ModBlocks.LIGHT_ARMOR_BLOCK);
		Cockpits.place(helper, second, Direction.NORTH);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(first));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		// Sièges des postes de 6 cases : leurs nez sont devant, en z = 0 local.
		BlockPos firstLocal = new BlockPos(0, 0, 1);
		BlockPos secondLocal = new BlockPos(2, 0, 1);
		ServerPlayer player = helper.makeMockServerPlayerInLevel();
		helper.assertTrue(ship.trySeat(player, firstLocal) == InteractionResult.SUCCESS, "le joueur doit s'asseoir");
		helper.assertTrue(ship.trySeat(player, secondLocal) == InteractionResult.FAIL, "changement de poste immédiat refusé (délai)");
		helper.assertValueEqual(ship.seats().seatOf(player.getId()), firstLocal, "toujours au premier poste");
		helper.startSequence()
			.thenExecuteAfter(ShipEntity.SEAT_CHANGE_COOLDOWN_TICKS, () -> {
				try {
					helper.assertTrue(ship.trySeat(player, secondLocal) == InteractionResult.SUCCESS, "changement accepté après le délai");
					helper.assertValueEqual(ship.seats().seatOf(player.getId()), secondLocal, "au second poste");
					helper.assertTrue(ship.trySeat(player, firstLocal) == InteractionResult.FAIL, "nouveau délai après le changement");
				} finally {
					helper.getLevel().getServer().getPlayerList().remove(player);
					ship.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Index des vaisseaux au repos (réveil par les changements de blocs du monde) : un vaisseau garé y est, un bloc posé
	 * contre lui le réveille (il n'a pas de train : il repart) et il en sort ; une station ancrée n'y est jamais.
	 */
	@GameTest(maxTicks = 100)
	public void restingIndexFollowsTheShip(GameTestHelper helper) {
		ShipEntity ship = spawn(helper, box(2, 1, 2, ModBlocks.LIGHT_ARMOR_BLOCK), helper.absolutePos(new BlockPos(3, 3, 3)));
		ShipManager manager = ShipManager.get(helper.getLevel());
		ship.setParked(true);
		helper.startSequence()
			.thenExecuteAfter(1, () -> {
				helper.assertTrue(manager.isIndexedAsResting(ship), "un vaisseau garé est indexé au repos");
				helper.setBlock(new BlockPos(3, 2, 3), Blocks.STONE);
			})
			.thenExecuteAfter(2, () -> {
				helper.assertTrue(!ship.isParked(), "le bloc posé contre lui doit avoir réveillé le vaisseau garé");
				helper.assertTrue(!manager.isIndexedAsResting(ship), "réveillé, il quitte l'index");
				ship.setAnchored(true);
			})
			.thenExecuteAfter(1, () -> {
				helper.assertTrue(!manager.isIndexedAsResting(ship), "une station ancrée ne réagit pas aux changements du monde");
				ship.discard();
			})
			.thenSucceed();
	}

	private static ListTag vector(double x, double y, double z) {
		ListTag list = new ListTag();
		list.add(DoubleTag.valueOf(x));
		list.add(DoubleTag.valueOf(y));
		list.add(DoubleTag.valueOf(z));
		return list;
	}

	private static CompoundTag save(GameTestHelper helper, ShipEntity ship) {
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			TagValueOutput output = TagValueOutput.createWithContext(reporter, helper.getLevel().registryAccess());
			ship.saveWithoutId(output);
			return output.buildResult();
		}
	}

	private static ShipEntity load(GameTestHelper helper, CompoundTag data) {
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			ShipEntity ship = new ShipEntity(ModEntities.SHIP, helper.getLevel());
			ship.load(TagValueInput.create(reporter, helper.getLevel().registryAccess(), data));
			return ship;
		}
	}
}
