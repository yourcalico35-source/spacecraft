package com.spacecraft.test;

import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.comms.TransmitterBlockEntity;
import com.spacecraft.content.menu.TransmitterMenu;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.gps.GpsEntry;
import com.spacecraft.gps.GpsRegistry;
import com.spacecraft.gps.GpsService;
import com.spacecraft.gps.TransmitterKind;
import com.spacecraft.network.payload.GpsMarkersPayload;
import com.spacecraft.network.payload.TransmitterConfigPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.orbit.ShipTransfer;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.IntSupplier;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * GPS (P6B_DESIGN §7, étape 12) : inscription d'une balise alimentée, inactive sans énergie, retrait à la casse ; balise
 * de vaisseau qui suit le vaisseau, y compris d'une dimension à l'autre ; sélection par portée ; réglages filtrés ; entre
 * tranches de l'espace, chemin le plus court à travers la boucle verticale.
 */
public class GpsGameTests {
	/** Lot isolé : End = tranche 0, Nether = tranche 1 ({@code SettingEnvironment}, réglage {@code space_slices}). */
	private static final String SPACE_SLICES = "spacecraft-test:space_slices";
	/** Intervalle de réinscription d'un émetteur dans le registre GPS ({@code TransmitterBlockEntity#REGISTRY_INTERVAL}). */
	private static final int TRANSMITTER_INTERVAL = 20;

	/**
	 * GPS à travers la boucle verticale (P6C_DESIGN, « Boucle verticale »), avec les tranches de test (End 0, Nether 1 : boucle
	 * de 2 × 4 064 blocs) : une balise en haut du Nether est montrée à un joueur au bas de l'End 63,5 blocs sous lui, dans son
	 * repère (chemin le plus court, par la boucle) ; une balise au bas du Nether, à 4 063,5 blocs par le plus court chemin, ne
	 * l'est pas (portée 200).
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 100)
	public void markersFollowTheVerticalLoop(GameTestHelper helper) {
		ServerLevel end = helper.getLevel().getServer().getLevel(Level.END);
		helper.assertTrue(end != null, "End chargé");
		GpsRegistry registry = registry(helper);
		BlockPos highPos = new BlockPos(7000, 2000, 7000);
		BlockPos lowPos = new BlockPos(7000, -2000, 7010);
		GpsEntry high = new GpsEntry(Optional.empty(), Level.NETHER, highPos, TransmitterKind.BEACON, "haut du Nether", 200, true,
			Vec3.atCenterOf(highPos), 0L);
		GpsEntry low = new GpsEntry(Optional.empty(), Level.NETHER, lowPos, TransmitterKind.BEACON, "bas du Nether", 200, true,
			Vec3.atCenterOf(lowPos), 0L);
		registry.update(high);
		registry.update(low);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		try {
			player.teleport(new TeleportTransition(end, new Vec3(7000.5, -2000.0, 7000.5), Vec3.ZERO, 0.0F, 0.0F, TeleportTransition.DO_NOTHING));
			helper.assertTrue(player.level() == end, "joueur au bas de l'End");
			List<GpsMarkersPayload.Marker> markers = GpsService.update(player, registry, helper.getLevel().getGameTime(), true);
			GpsMarkersPayload.Marker seen = markers.stream().filter(marker -> marker.key() == high.key().networkId()).findFirst().orElse(null);
			helper.assertTrue(seen != null, "balise du haut du Nether absente : " + markers);
			helper.assertTrue(Math.abs(seen.position().y - (-2063.5)) < 1.0e-9, "63,5 blocs sous le joueur, par la boucle : " + seen.position());
			helper.assertTrue(markers.stream().noneMatch(marker -> marker.key() == low.key().networkId()), "balise du bas du Nether hors de portée");
			SpaceCraft.LOGGER.info("[GpsTest] boucle : balise du haut du Nether vue du bas de l'End à {}", seen.position());
		} finally {
			helper.getLevel().getServer().getPlayerList().remove(player);
			registry.remove(high.key());
			registry.remove(low.key());
		}
		helper.succeed();
	}
	/**
	 * Purge des entrées « à bord » orphelines (vaisseau disparu sans suppression) : vaisseau inconnu du registre, ou
	 * vaisseau chargé qui ne porte plus d'émetteur à cette position ; l'entrée d'un vaisseau chargé encore récente reste.
	 */
	@GameTest
	public void orphanShipEntriesArePurged(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		GpsRegistry registry = GpsRegistry.get(level.getServer());
		long old = level.getServer().overworld().getGameTime() - 1000L;
		UUID ghost = UUID.randomUUID();
		registry.update(new GpsEntry(Optional.of(ghost), Level.OVERWORLD, BlockPos.ZERO, TransmitterKind.BEACON, "", 100, true, Vec3.ZERO, old));
		ShipBlockStorage storage = new ShipBlockStorage();
		storage.setBlockState(BlockPos.ZERO, ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		ShipEntity ship = ShipEntity.create(level, storage, helper.absolutePos(new BlockPos(2, 4, 2)));
		helper.assertTrue(level.addFreshEntity(ship), "ajout du vaisseau");
		helper.runAfterDelay(2, () -> {
			try {
				registry.update(new GpsEntry(Optional.of(ship.getUUID()), Level.OVERWORLD, BlockPos.ZERO, TransmitterKind.BEACON, "", 100, true,
					ship.position(), old));
				registry.update(new GpsEntry(Optional.of(ship.getUUID()), Level.OVERWORLD, new BlockPos(0, 1, 0), TransmitterKind.ANTENNA, "", 100,
					true, ship.position(), level.getServer().overworld().getGameTime()));
				registry.purge(level.getServer());
				helper.assertTrue(registry.find(ghost, BlockPos.ZERO).isEmpty(), "entrée d'un vaisseau inconnu gardée");
				helper.assertTrue(registry.find(ship.getUUID(), BlockPos.ZERO).isEmpty(), "entrée sans émetteur à bord gardée");
				helper.assertTrue(registry.find(ship.getUUID(), new BlockPos(0, 1, 0)).isPresent(), "entrée récente purgée");
			} finally {
				ship.discard();
			}
			helper.succeed();
		});
	}

	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";

	private static GpsRegistry registry(GameTestHelper helper) {
		return GpsRegistry.get(helper.getLevel().getServer());
	}

	private static GpsEntry.Key worldKey(GameTestHelper helper, BlockPos relative) {
		return GpsEntry.Key.world(helper.getLevel().dimension(), helper.absolutePos(relative));
	}

	private static void battery(GameTestHelper helper, BlockPos pos) {
		helper.setBlock(pos, ModBlocks.BATTERY);
		helper.getBlockEntity(pos, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
	}

	/** Balise alimentée : inscrite et active, avec son nom ; cassée, elle quitte le registre. Réglages filtrés et bornés. */
	@GameTest(maxTicks = 100)
	public void poweredBeaconRegistersAndLeavesWhenBroken(GameTestHelper helper) {
		BlockPos beacon = new BlockPos(1, 1, 1);
		helper.setBlock(beacon, ModBlocks.BEACON);
		battery(helper, beacon.east());
		TransmitterBlockEntity entity = helper.getBlockEntity(beacon, TransmitterBlockEntity.class);
		entity.configure(null, " Base §aAlpha ", 777, true);
		helper.assertValueEqual(entity.name(), "Base aAlpha", "nom filtré");
		helper.assertValueEqual(entity.range(), 800, "portée arrondie au pas de 50 m");
		helper.startSequence()
			.thenWaitUntil(() -> {
				GpsEntry entry = registry(helper).get(worldKey(helper, beacon));
				helper.assertTrue(entry != null && entry.active(), "balise non inscrite ou inactive : " + entry);
				helper.assertValueEqual(entry.label(), "Base aAlpha", "libellé");
				helper.assertValueEqual(entry.range(), 800, "portée inscrite");
			})
			.thenExecute(() -> helper.getLevel().destroyBlock(helper.absolutePos(beacon), false))
			.thenExecuteAfter(1, () -> helper.assertTrue(registry(helper).get(worldKey(helper, beacon)) == null, "balise cassée encore inscrite"))
			.thenSucceed();
	}

	/**
	 * Revue du lot 4 : antenne du monde assemblée dans un vaisseau. Son entrée du monde quitte le registre au tick même de
	 * l'assemblage (plus de « station » fantôme jusqu'à la purge) ; l'entrée à bord la remplace à son prochain relevé.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 100)
	public void assembledAntennaLeavesItsWorldEntry(GameTestHelper helper) {
		BlockPos antenna = new BlockPos(1, 2, 1);
		helper.setBlock(new BlockPos(1, 1, 1), ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(antenna, ModBlocks.ANTENNA);
		battery(helper, new BlockPos(2, 1, 1));
		ShipEntity[] ship = new ShipEntity[1];
		BlockPos[] local = new BlockPos[1];
		helper.startSequence()
			.thenWaitUntil(() -> {
				GpsEntry entry = registry(helper).get(worldKey(helper, antenna));
				helper.assertTrue(entry != null && entry.active(), "antenne du monde pas encore inscrite : " + entry);
			})
			.thenExecute(() -> {
				ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 1)));
				helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
				ship[0] = result.ship();
				local[0] = BlockPos.containing(ship[0].getTransform().toLocal(Vec3.atCenterOf(helper.absolutePos(antenna))));
				helper.assertTrue(registry(helper).get(worldKey(helper, antenna)) == null, "entrée du monde gardée après l'assemblage");
			})
			.thenWaitUntil(() -> helper.assertTrue(registry(helper).find(ship[0].getUUID(), local[0]).isPresent(), "entrée à bord pas encore inscrite"))
			.thenExecute(() -> {
				helper.assertTrue(registry(helper).get(worldKey(helper, antenna)) == null, "entrée du monde revenue");
				ship[0].discard();
			})
			.thenSucceed();
	}

	/** Sans énergie : inscrite, mais inactive (elle n'apparaît dans aucun HUD). */
	@GameTest(maxTicks = 100)
	public void unpoweredBeaconIsInactive(GameTestHelper helper) {
		BlockPos beacon = new BlockPos(1, 1, 1);
		helper.setBlock(beacon, ModBlocks.ANTENNA);
		helper.runAfterDelay(30, () -> {
			GpsEntry entry = registry(helper).get(worldKey(helper, beacon));
			helper.assertTrue(entry != null, "antenne non inscrite");
			helper.assertTrue(!entry.active(), "antenne active sans énergie");
			helper.getLevel().destroyBlock(helper.absolutePos(beacon), false);
			helper.succeed();
		});
	}

	/**
	 * Sélection par portée : un joueur près de la balise la voit ; à 900 m (portée 500 m), plus rien. Les émetteurs de son
	 * propre vaisseau ne sont jamais affichés (non testé ici : voir {@code GpsSelectionTest}).
	 */
	@GameTest(maxTicks = 100)
	public void outOfRangePlayerSeesNothing(GameTestHelper helper) {
		BlockPos beacon = new BlockPos(1, 1, 1);
		helper.setBlock(beacon, ModBlocks.BEACON);
		battery(helper, beacon.east());
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		Vec3 near = Vec3.atCenterOf(helper.absolutePos(new BlockPos(4, 1, 4)));
		player.snapTo(near.x, near.y, near.z, 0.0F, 0.0F);
		long key = worldKey(helper, beacon).networkId();
		helper.startSequence()
			.thenWaitUntil(() -> {
				GpsEntry entry = registry(helper).get(worldKey(helper, beacon));
				helper.assertTrue(entry != null && entry.active(), "balise non active");
			})
			.thenExecute(() -> {
				List<GpsMarkersPayload.Marker> markers = GpsService.update(player, registry(helper), helper.getLevel().getGameTime(), true);
				helper.assertTrue(markers.stream().anyMatch(marker -> marker.key() == key), "balise proche absente des marqueurs");
				player.snapTo(near.x + 900.0, near.y, near.z, 0.0F, 0.0F);
				List<GpsMarkersPayload.Marker> far = GpsService.update(player, registry(helper), helper.getLevel().getGameTime(), true);
				helper.assertTrue(far.stream().noneMatch(marker -> marker.key() == key), "balise hors de portée affichée");
				helper.getLevel().getServer().getPlayerList().remove(player);
				helper.getLevel().destroyBlock(helper.absolutePos(beacon), false);
			})
			.thenSucceed();
	}

	/**
	 * À bord, le nom saisi dans l'écran d'un émetteur renomme le vaisseau (nom personnalisé vanilla, noté au registre des
	 * vaisseaux et repris comme libellé GPS) ; un nom vide le retire. Les commandes {@code /spacecraft gps list} et
	 * {@code /spacecraft orbit status} répondent.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 100)
	public void shipTransmitterRenamesTheShip(GameTestHelper helper) {
		helper.setBlock(new BlockPos(1, 1, 1), ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(new BlockPos(1, 2, 1), ModBlocks.ANTENNA);
		battery(helper, new BlockPos(2, 1, 1));
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 1)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos local = BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)))));
		TransmitterBlockEntity antenna = (TransmitterBlockEntity) ship.blockEntityHost().get(local);
		antenna.configure(null, "  Nostromo§r ", 2000, true);
		helper.assertTrue(ship.getCustomName() != null && ship.getCustomName().getString().equals("Nostromor"), "nom du vaisseau : " + ship.getCustomName());
		helper.assertValueEqual(com.spacecraft.ship.ShipRegistry.get(helper.getLevel().getServer()).get(ship.getUUID()).name().orElse(""), "Nostromor",
			"nom noté au registre");
		helper.startSequence()
			.thenWaitUntil(() -> {
				Optional<GpsEntry> entry = registry(helper).find(ship.getUUID(), local);
				helper.assertTrue(entry.isPresent() && entry.get().label().equals("Nostromor"), "libellé GPS : " + entry);
			})
			.thenExecute(() -> {
				var source = helper.getLevel().getServer().createCommandSourceStack().withLevel(helper.getLevel()).withSuppressedOutput();
				try {
					int listed = helper.getLevel().getServer().getCommands().getDispatcher().execute("spacecraft gps list", source);
					helper.assertTrue(listed >= 1, "gps list : " + listed);
					helper.getLevel().getServer().getCommands().getDispatcher().execute("spacecraft orbit status " + ship.getId(), source);
				} catch (com.mojang.brigadier.exceptions.CommandSyntaxException e) {
					throw helper.assertionException("commande refusée : " + e.getMessage());
				}
				antenna.configure(null, "", 2000, true);
				helper.assertTrue(ship.getCustomName() == null, "nom vide : nom retiré");
				ship.discard();
			})
			.thenSucceed();
	}

	/**
	 * Balise à bord : inscrite au nom du vaisseau (UUID, position locale), sa position monde suit le vaisseau en vol, puis
	 * passe dans la dimension d'arrivée avec lui (transfert vers le Nether) ; le vaisseau supprimé, l'entrée disparaît.
	 * <p>
	 * L'émetteur se réinscrit toutes les {@link #TRANSMITTER_INTERVAL} ticks : en vol, l'entrée a donc jusqu'à un intervalle de
	 * retard sur le vaisseau (6 blocs à 6 blocs/s). L'ancienne version volait vers l'est, s'arrêtait contre le mur de barrières
	 * x = 8 au bout de 17 ticks, et l'écart de moins de 2,5 blocs n'était tenu que parce que le vaisseau y restait immobile plus
	 * d'un intervalle. Elle vole maintenant vers le haut (zone sans plafond) : en vol, entrée rafraîchie depuis moins d'un intervalle,
	 * sur la trajectoire et en retard d'un intervalle au plus ; arrêté, la balise rattrape le vaisseau en un intervalle.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 3000)
	public void shipBeaconFollowsTheShipAcrossDimensions(GameTestHelper helper) {
		ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
		if (nether == null) {
			throw helper.assertionException("pas de Nether dans le serveur de test");
		}
		for (int x = 1; x <= 3; x++) {
			helper.setBlock(new BlockPos(x, 1, 1), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		helper.setBlock(new BlockPos(1, 2, 1), ModBlocks.BEACON);
		battery(helper, new BlockPos(2, 2, 1));
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 1)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos local = BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(helper.absolutePos(new BlockPos(1, 2, 1)))));
		Vec3 destination = new Vec3(ship.getX(), 200.0, ship.getZ());
		ChunkPos chunk = ChunkPos.containing(BlockPos.containing(destination));
		nether.setChunkForced(chunk.x(), chunk.z(), true);
		OrbitGameTests.generate(nether, destination, 0);
		ShipEntity[] arrived = new ShipEntity[1];
		Vec3[] departure = new Vec3[1];
		double speed = 6.0;
		IntSupplier contacts = TopologyTests.worldContacts(helper, ship);
		helper.startSequence()
			.thenWaitUntil(() -> {
				Optional<GpsEntry> entry = registry(helper).find(ship.getUUID(), local);
				helper.assertTrue(entry.isPresent() && entry.get().active(), "balise de bord non inscrite");
				helper.assertValueEqual(entry.get().label(), "", "libellé par défaut (vaisseau sans nom)");
			})
			// Vers le haut (zone sans plafond) : vers l'est, 12 blocs en 40 ticks menaient au mur de barrières x = 8.
			.thenExecute(() -> {
				departure[0] = ship.getTransform().toWorld(Vec3.atCenterOf(local));
				ship.setVelocity(new Vector3d(0.0, speed, 0.0));
			})
			.thenExecuteAfter(40, () -> {
				// Retard mesuré en vol libre : arrêté contre un mur, le vaisseau laissait la balise le rattraper.
				if (contacts.getAsInt() > 0) {
					ship.discard();
					nether.setChunkForced(chunk.x(), chunk.z(), false);
					helper.fail("vol libre attendu : " + contacts.getAsInt() + " contact(s) avec le monde pendant le vol");
				}
				GpsEntry entry = registry(helper).find(ship.getUUID(), local).orElseThrow();
				Vec3 actual = ship.getTransform().toWorld(Vec3.atCenterOf(local));
				long age = helper.getLevel().getGameTime() - entry.updated();
				helper.assertTrue(age <= TRANSMITTER_INTERVAL, "balise pas réinscrite en vol depuis " + age + " ticks");
				helper.assertTrue(Math.abs(entry.position().x - actual.x) < 1.0e-3 && Math.abs(entry.position().z - actual.z) < 1.0e-3,
					"balise hors de la trajectoire : " + entry.position() + " / " + actual);
				helper.assertTrue(entry.position().y - departure[0].y > 4.0, "balise restée au départ : " + entry.position() + " / " + departure[0]);
				double lag = actual.y - entry.position().y;
				helper.assertTrue(lag >= -1.0e-6 && lag <= speed * TRANSMITTER_INTERVAL / 20.0 + 0.5,
					"position de la balise en retard de plus d'un intervalle : " + entry.position() + " / " + actual);
				ship.stopMotion();
			})
			.thenExecuteAfter(TRANSMITTER_INTERVAL + 1, () -> {
				GpsEntry entry = registry(helper).find(ship.getUUID(), local).orElseThrow();
				Vec3 actual = ship.getTransform().toWorld(Vec3.atCenterOf(local));
				helper.assertTrue(entry.position().distanceTo(actual) < 1.0e-3, "balise pas rattrapée à l'arrêt : " + entry.position() + " / " + actual);
			})
			.thenWaitUntil(() -> {
				// Forçage reposé : un test voisin du même lot a pu le lever en finissant (setChunkForced n'a pas de compteur).
				nether.setChunkForced(chunk.x(), chunk.z(), true);
				if (!nether.isPositionEntityTicking(BlockPos.containing(destination))) {
					OrbitGameTests.letLoadersWork();
				}
				helper.assertTrue(nether.isPositionEntityTicking(BlockPos.containing(destination)), "Nether pas encore prêt");
			})
			.thenExecute(() -> {
				arrived[0] = ShipTransfer.transfer(ship, nether, destination, null);
				helper.assertTrue(arrived[0] != null, "transfert refusé");
				GpsEntry entry = registry(helper).find(arrived[0].getUUID(), local).orElseThrow();
				helper.assertTrue(entry.dimension() == Level.NETHER, "balise restée dans l'overworld : " + entry.dimension());
				helper.assertTrue(entry.position().distanceTo(arrived[0].getTransform().toWorld(Vec3.atCenterOf(local))) < 1.0e-6, "position après transfert");
			})
			.thenExecuteAfter(5, () -> {
				arrived[0].discard();
				helper.assertTrue(registry(helper).find(arrived[0].getUUID(), local).isEmpty(), "balise d'un vaisseau supprimé encore inscrite");
				nether.setChunkForced(chunk.x(), chunk.z(), false);
			})
			.thenSucceed();
	}

	/**
	 * Retour de jeu : au-delà des 4 premiers réglages d'émetteur de la partie, plus rien n'était pris en compte (la fenêtre
	 * anti-rafale ne se rouvrait jamais : « now − Long.MIN_VALUE » débordait). 4 réglages par seconde au plus, puis chaque
	 * fenêtre suivante en accepte de nouveau.
	 */
	@GameTest(maxTicks = 200)
	public void transmitterConfigWindowReopens(GameTestHelper helper) {
		BlockPos pos = new BlockPos(1, 1, 1);
		helper.setBlock(pos, ModBlocks.BEACON);
		battery(helper, pos.east());
		TransmitterBlockEntity beacon = helper.getBlockEntity(pos, TransmitterBlockEntity.class);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 3), "emetteur");
		player.openMenu(beacon);
		helper.assertTrue(player.containerMenu instanceof TransmitterMenu, "menu de l'émetteur ouvert");
		helper.startSequence()
			.thenExecute(() -> {
				for (int i = 1; i <= 6; i++) {
					config(player, "Essai " + i, 500 + 50 * i);
				}
				helper.assertValueEqual(beacon.name(), "Essai 4", "4 réglages acceptés dans la seconde, les suivants ignorés");
				helper.assertValueEqual(beacon.range(), 700, "portée du 4e réglage");
			})
			.thenExecuteAfter(25, () -> {
				config(player, "Deuxième", 900);
				helper.assertValueEqual(beacon.name(), "Deuxième", "seconde suivante : réglage accepté");
			})
			.thenExecuteAfter(25, () -> {
				for (int i = 1; i <= 4; i++) {
					config(player, "Troisième " + i, 1000);
				}
				helper.assertValueEqual(beacon.name(), "Troisième 4", "encore 4 réglages acceptés");
				ConstructionTests.remove(helper, player);
			})
			.thenSucceed();
	}

	private static void config(ServerPlayer player, String name, int range) {
		GpsService.onConfig(player, new TransmitterConfigPayload(player.containerMenu.containerId, name, range, true));
	}

	/**
	 * Un seul nom par émetteur : le nom saisi dans son écran est le nom du bloc (terminal, écran générique) ; renommé par
	 * l'écran générique, son point GPS suit. Une balise à bord garde son propre nom (le vaisseau n'est pas renommé, seule
	 * l'antenne diffuse le nom du vaisseau). L'ancien nom propre (NBT {@code name}) d'une sauvegarde est repris.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 100)
	public void transmitterHasOneName(GameTestHelper helper) {
		BlockPos worldPos = new BlockPos(1, 1, 1);
		helper.setBlock(worldPos, ModBlocks.BEACON);
		battery(helper, worldPos.east());
		TransmitterBlockEntity worldBeacon = helper.getBlockEntity(worldPos, TransmitterBlockEntity.class);
		worldBeacon.configure(null, "Phare", 500, true);
		helper.assertValueEqual(worldBeacon.customName(), "Phare", "nom de l'écran = nom du bloc");
		helper.assertTrue(worldBeacon.setCustomName("Phare Sud"), "renommé par l'écran générique");
		helper.assertValueEqual(worldBeacon.name(), "Phare Sud", "un seul nom");

		helper.setBlock(new BlockPos(4, 1, 1), ModBlocks.LIGHT_ARMOR_BLOCK);
		helper.setBlock(new BlockPos(4, 2, 1), ModBlocks.BEACON);
		battery(helper, new BlockPos(5, 1, 1));
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(4, 1, 1)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		BlockPos local = BlockPos.containing(ship.getTransform().toLocal(Vec3.atCenterOf(helper.absolutePos(new BlockPos(4, 2, 1)))));
		TransmitterBlockEntity shipBeacon = (TransmitterBlockEntity) ship.blockEntityHost().get(local);
		shipBeacon.configure(null, "Bouée", 500, true);
		helper.assertTrue(ship.getCustomName() == null, "une balise à bord ne renomme pas le vaisseau : " + ship.getCustomName());
		helper.assertValueEqual(shipBeacon.name(), "Bouée", "nom propre de la balise à bord");

		BlockPos legacyPos = new BlockPos(1, 1, 4);
		helper.setBlock(legacyPos, ModBlocks.BEACON);
		TransmitterBlockEntity fresh = helper.getBlockEntity(legacyPos, TransmitterBlockEntity.class);
		CompoundTag saved = fresh.saveWithFullMetadata(helper.getLevel().registryAccess());
		saved.putString("name", "Ancien");
		TransmitterBlockEntity reloaded = new TransmitterBlockEntity(helper.absolutePos(legacyPos), helper.getBlockState(legacyPos));
		try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
			reloaded.loadWithComponents(TagValueInput.create(reporter, helper.getLevel().registryAccess(), saved));
		}
		helper.assertValueEqual(reloaded.name(), "Ancien", "ancien nom propre repris");

		helper.startSequence()
			.thenWaitUntil(() -> {
				GpsEntry entry = registry(helper).get(worldKey(helper, worldPos));
				helper.assertTrue(entry != null && entry.label().equals("Phare Sud"), "libellé GPS de la balise du monde : " + entry);
				Optional<GpsEntry> onShip = registry(helper).find(ship.getUUID(), local);
				helper.assertTrue(onShip.isPresent() && onShip.get().label().equals("Bouée"), "libellé GPS de la balise à bord : " + onShip);
			})
			.thenExecute(ship::discard)
			.thenSucceed();
	}
}
