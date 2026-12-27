package com.spacecraft.test;

import static com.spacecraft.test.DockingTests.CONNECTOR_A;
import static com.spacecraft.test.DockingTests.CONNECTOR_B;

import com.spacecraft.SpaceCraft;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.CarriedEntities;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.space.orbit.LevelOccupancyProbe;
import com.spacecraft.space.orbit.OccupancyProbe;
import com.spacecraft.space.orbit.OrbitPreload;
import com.spacecraft.space.orbit.OrbitState;
import com.spacecraft.space.orbit.OrbitTransitions;
import com.spacecraft.space.orbit.PlayerTransit;
import com.spacecraft.space.orbit.ShipTransfer;
import com.spacecraft.space.slice.SliceMapping;
import com.spacecraft.space.slice.SpaceSliceLevels;
import com.spacecraft.space.slice.SpaceSlices;
import com.spacecraft.space.transit.TransitPlan;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Passages entre tranches (P6C_DESIGN, étape 6), côté serveur, avec l'environnement {@code space_slices} : l'End joue la
 * tranche 0 et le Nether la tranche 1 (le serveur de GameTest n'a pas l'espace). Même machinerie que les transitions
 * orbitales (suivi, préchargement anticipé, recherche d'arrivée, délai), rotation identité : même x/z, Y global conservé
 * (y local rebasé de ±4064), vitesse et orientation conservées.
 *
 * <p>Les vaisseaux sont mis en place dans la structure (équipage, groupe amarré, objet embarqué), puis déplacés dans l'End à
 * y ≈ 2040, au-dessus des blocs de l'End ; ils arrivent dans le Nether à y ≈ −2016, sous son monde, où ils continuent sur
 * leur lancée (pas de fond du monde, étape 4 : ni gel des vaisseaux ni retrait des entités dans un niveau qui joue une
 * tranche).
 *
 * <p><b>Boucle verticale</b> (P6C_DESIGN, « Boucle verticale ») : avec ces deux tranches, la voisine du dessus du Nether (la
 * plus haute) est l'End, et celle du dessous de l'End (la plus basse) est le Nether. Les passages par la boucle (section 8)
 * sont, en coordonnées locales, des passages ordinaires ; seul le Y global saute de toute la hauteur de la boucle
 * (2 × 4 064).
 * Les comparaisons à 1e-9 portent sur les états relevés dans le tick même du passage ({@link TransitCapture}) : relus au
 * tick suivant, ils auraient déjà avancé. Chaque test a son propre site (colonne décalée de 64·k blocs en z de sa
 * structure) : les chunks forcés de deux tests ne se recouvrent pas.
 */
public class SliceTransitGameTests {
	private static final String SPACE_SLICES = "spacecraft-test:space_slices";
	private static final double EPS = 1.0e-9;

	// --- Mise en place ---------------------------------------------------------------------------

	/** Site du test : colonne de sa structure décalée de {@code 64·k} blocs en z (chunks propres au test). */
	private static Vec3 site(GameTestHelper helper, int k) {
		BlockPos base = helper.absolutePos(new BlockPos(2, 0, 2));
		return new Vec3(base.getX() + 0.5, 0.0, base.getZ() + 0.5 + 64.0 * k);
	}

	private static Vec3 at(Vec3 site, double y) {
		return new Vec3(site.x, y, site.z);
	}

	/** Force (ou rend) les chunks d'une colonne (±1) dans un niveau. */
	private static void force(ServerLevel level, Vec3 point, boolean force) {
		ChunkPos chunk = ChunkPos.containing(BlockPos.containing(point));
		for (int dx = -1; dx <= 1; dx++) {
			for (int dz = -1; dz <= 1; dz++) {
				level.setChunkForced(chunk.x() + dx, chunk.z() + dz, force);
			}
		}
	}

	/** Colonne prête (chunks complets ±1, entités chargées, point simulé), forçage reposé à chaque appel. */
	private static boolean ready(ServerLevel level, Vec3 point) {
		return OrbitGameTests.netherReady(level, point);
	}

	private static double globalY(int slice, double localY) {
		return SpaceSlices.toGlobalY(slice, localY);
	}

	/** Contrôles communs d'un passage montant de la tranche 0 (End) à la 1 (Nether) : Y global, x/z, vitesse, orientation. */
	private static void assertContinuous(GameTestHelper helper, TransitCapture.State departure, TransitCapture.State arrival, int from, int to,
		double offsetY) {
		helper.assertTrue(Math.abs(departure.position().x - arrival.position().x) < EPS
			&& Math.abs(departure.position().z - arrival.position().z) < EPS, "même x/z : " + departure.position() + " → " + arrival.position());
		double before = globalY(from, departure.position().y) + offsetY;
		double after = globalY(to, arrival.position().y);
		helper.assertTrue(Math.abs(before - after) < EPS, "Y global " + before + " → " + after);
		EarthTransitGameTests.assertVec(helper, departure.velocity(), arrival.velocity(), EPS, "vitesse conservée");
		EarthTransitGameTests.assertVec(helper, departure.angularVelocity(), arrival.angularVelocity(), EPS, "vitesse angulaire conservée");
		helper.assertTrue(EarthTransitGameTests.quaternionError(departure.rotation(), arrival.rotation()) < EPS, "orientation conservée (rotation identité)");
	}

	// --- 1. Vaisseau piloté, équipage, objet embarqué --------------------------------------------------

	/**
	 * Vaisseau piloté qui monte de la tranche 0 à la 1, un joueur attaché sur le pont et un objet embarqué : Y global continu
	 * à 1e-9, même x/z, même vitesse, rotation identité ; pilote rassis au même poste, joueur aux mêmes pieds, objet embarqué
	 * aux mêmes pieds sur le nouveau vaisseau ; délai après le passage, et aucun passage de retour à l'arrivée (bande morte).
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void crewedShipClimbsToTheNextSlice(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		ServerLevel nether = OrbitGameTests.nether(helper);
		Vec3 site = site(helper, 1);
		Vec3 start = at(site, 2040.0);
		Vec3 arrivalColumn = at(site, -2020.0);
		ShipEntity original = EarthTransitGameTests.crewedShip(helper);
		ItemEntity item = CarriedEntitiesGameTests.item(helper, new Vec3(4.5, 4.6, 2.5));
		ServerPlayer pilot = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer walker = ShipAttachGameTests.survivalPlayer(helper);
		TransitCapture capture = TransitCapture.watch(original.getUUID());
		ShipEntity[] ship = new ShipEntity[1];
		Vec3[] itemFeet = new Vec3[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(CarriedEntities.isCarried(item) && ShipAttachable.of(item).onGround, "objet pas encore embarqué"))
			.thenExecute(() -> {
				itemFeet[0] = ShipAttachable.of(item).feet;
				helper.assertTrue(original.trySeat(pilot, EarthTransitGameTests.COCKPIT).consumesAction(), "pilote assis");
				helper.assertTrue(ServerShipAttachments.serverAttach(walker, original, EarthTransitGameTests.WALKER_FEET, 90.0F, 0.0F), "joueur attaché");
			})
			.thenWaitUntil(() -> helper.assertTrue(ready(end, start) && ready(nether, arrivalColumn), "chunks pas encore prêts"))
			.thenExecute(() -> {
				ship[0] = ShipTransfer.transfer(original, end, start, null);
				helper.assertTrue(ship[0] != null, "mise en place dans l'End refusée");
				helper.assertValueEqual(CarriedEntities.carriedBy(ship[0]).size(), 1, "objet embarqué dans l'End");
				ship[0].setPose(new Vector3d(start.x, start.y, start.z), new Quaterniond().rotationY(0.7).rotateX(0.2));
				ship[0].setVelocity(new Vector3d(1.0, 20.0, 0.5));
				capture.clear();
			})
			.thenWaitUntil(() -> helper.assertTrue(EarthTransitGameTests.shipIn(nether, ship[0].getUUID()) != null,
				"pas encore passé (état " + OrbitTransitions.state(ship[0]) + ", y " + ship[0].getY() + ")"))
			.thenExecute(() -> {
				UUID uuid = ship[0].getUUID();
				ShipEntity arrived = EarthTransitGameTests.shipIn(nether, uuid);
				TransitCapture.State departure = capture.departure(uuid);
				TransitCapture.State arrival = capture.arrival(uuid);
				helper.assertTrue(departure != null && arrival != null, "passage non relevé");
				helper.assertTrue(departure.position().y > SpaceSlices.THRESHOLD, "passé au-delà du seuil : " + departure.position().y);
				assertContinuous(helper, departure, arrival, 0, 1, 0.0);
				helper.assertTrue(OrbitTransitions.inCooldown(arrived), "délai après le passage");
				helper.assertTrue(SliceMapping.route(1, arrival.position().y, new SpaceSlices.Range(0, 1)) == null, "pas de passage de retour à l'arrivée");
				ServerPlayer seated = nether.getServer().getPlayerList().getPlayer(pilot.getUUID());
				helper.assertTrue(seated != null && seated.level() == nether && seated.getVehicle() == arrived, "pilote rassis");
				helper.assertTrue(EarthTransitGameTests.COCKPIT.equals(arrived.seats().seatOf(seated.getId())), "même poste");
				ServerPlayer onDeck = nether.getServer().getPlayerList().getPlayer(walker.getUUID());
				ShipAttachment attachment = onDeck == null ? null : ShipAttachable.of(onDeck);
				helper.assertTrue(attachment != null && attachment.shipId == arrived.getId()
					&& attachment.feet.distanceTo(EarthTransitGameTests.WALKER_FEET) < EPS, "joueur attaché aux mêmes pieds : " + attachment);
				// Objet aux mêmes pieds à l'instant du passage, puis toujours embarqué sur le nouveau vaisseau, sous le monde du Nether
				// (pas de fond du monde dans une tranche : vanilla ne le retire plus).
				helper.assertTrue(departure.carriedFeet().size() == 1 && arrival.carriedFeet().size() == 1,
					"objet embarqué arrivé avec le vaisseau : " + departure.carriedFeet() + " → " + arrival.carriedFeet());
				helper.assertTrue(arrival.carriedFeet().getFirst().distanceTo(itemFeet[0]) < EPS, "objet aux mêmes pieds");
				List<Entity> aboard = CarriedEntities.carriedBy(arrived);
				helper.assertTrue(aboard.size() == 1 && aboard.getFirst() instanceof ItemEntity && aboard.getFirst().level() == nether
					&& !aboard.getFirst().isRemoved(), "objet toujours embarqué dans la tranche 1 : " + aboard);
				SpaceCraft.LOGGER.info("[SliceTransitTest] montée équipée : Y global {} → {}, transfert {} ms", globalY(0, departure.position().y),
					globalY(1, arrival.position().y), String.format(Locale.ROOT, "%.2f", ShipTransfer.lastDurationNanos / 1.0e6));
				capture.close();
				nether.getServer().getPlayerList().remove(seated);
				nether.getServer().getPlayerList().remove(onDeck);
				CarriedEntities.carriedBy(arrived).forEach(Entity::discard);
				arrived.discard();
				force(end, start, false);
				force(nether, arrivalColumn, false);
			})
			.thenSucceed();
	}

	// --- 2. Groupe amarré ------------------------------------------------------------------------------

	/** Groupe amarré qui monte d'une tranche : les deux membres passent, le groupe se reforme, poses relatives conservées. */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void dockedGroupClimbsToTheNextSlice(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		ServerLevel nether = OrbitGameTests.nether(helper);
		Vec3 site = site(helper, 2);
		Vec3 start = at(site, 2042.0);
		Vec3 arrivalColumn = at(site, -2020.0);
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 3, 3), DockingTests.simpleA(), DockingTests.simpleB(),
			new Vector3d(0.2, 0.0, 0.0), 0.0);
		UUID a = pair.a().getUUID();
		UUID b = pair.b().getUUID();
		TransitCapture capture = TransitCapture.watch(a, b);
		LocalTransform[] before = new LocalTransform[1];
		ShipEntity[] frame = new ShipEntity[1];
		helper.startSequence()
			.thenExecuteAfter(3, () -> helper.assertValueEqual(DockingTests.docking(helper).lockForTests(pair.a(), CONNECTOR_A, pair.b(), CONNECTOR_B),
				DockingService.LockResult.LOCKED, "verrouillage"))
			.thenWaitUntil(() -> helper.assertTrue(ready(end, start) && ready(nether, arrivalColumn), "chunks pas encore prêts"))
			.thenExecute(() -> {
				ShipCluster cluster = DockingTests.cluster(pair.a());
				helper.assertTrue(cluster != null && cluster.size() == 2, "groupe formé : " + cluster);
				helper.assertTrue(ShipTransfer.transferCluster(cluster.members(), end, start, null) != null, "mise en place dans l'End refusée");
			})
			.thenWaitUntil(() -> {
				ShipEntity inEnd = EarthTransitGameTests.shipIn(end, a);
				ShipCluster cluster = inEnd == null ? null : DockingTests.cluster(inEnd);
				helper.assertTrue(cluster != null && cluster.size() == 2, "groupe pas encore reformé dans l'End");
			})
			.thenExecute(() -> {
				ShipEntity inEnd = EarthTransitGameTests.shipIn(end, a);
				frame[0] = DockingTests.cluster(inEnd).frame();
				before[0] = DockingTests.relative(EarthTransitGameTests.shipIn(end, b), inEnd);
				capture.clear();
				frame[0].setVelocity(new Vector3d(0.0, 15.0, 0.0));
			})
			.thenWaitUntil(() -> helper.assertTrue(EarthTransitGameTests.shipIn(nether, a) != null && EarthTransitGameTests.shipIn(nether, b) != null,
				"pas encore passés (état " + OrbitTransitions.state(frame[0]) + ")"))
			.thenExecute(() -> {
				ShipEntity arrivedA = EarthTransitGameTests.shipIn(nether, a);
				ShipEntity arrivedB = EarthTransitGameTests.shipIn(nether, b);
				ShipCluster reformed = DockingTests.cluster(arrivedA);
				helper.assertTrue(reformed != null && reformed.contains(arrivedB), "groupe reformé dans la tranche 1 : " + reformed);
				double deviation = DockingTests.deviation(DockingTests.relative(arrivedB, arrivedA), before[0]);
				helper.assertTrue(deviation < DockingTests.precision(arrivedA), "poses relatives conservées : écart " + deviation);
				for (UUID member : new UUID[] {a, b}) {
					TransitCapture.State departure = capture.departure(member);
					TransitCapture.State arrival = capture.arrival(member);
					helper.assertTrue(departure != null && arrival != null, "passage du membre " + member + " non relevé");
					assertContinuous(helper, departure, arrival, 0, 1, 0.0);
				}
				capture.close();
				arrivedA.discard();
				arrivedB.discard();
				force(end, start, false);
				force(nether, arrivalColumn, false);
			})
			.thenSucceed();
	}

	// --- 3. Joueur à pied ------------------------------------------------------------------------------

	/**
	 * Joueur seul (jetpack) : monte de la tranche 0 à la 1 puis, après le délai, redescend ; à chaque passage, même x/z,
	 * Y global conservé, vitesse connue transmise telle quelle, regard inchangé (rotation identité).
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void playerOnFootCrossesBothWays(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		ServerLevel nether = OrbitGameTests.nether(helper);
		Vec3 site = site(helper, 3);
		Vec3 feet = at(site, 2048.5);
		Vec3 arrivalColumn = at(site, -2015.5);
		Vec3 up = new Vec3(0.1, 0.8, -0.2);
		Vec3 down = new Vec3(-0.05, -0.6, 0.1);
		ServerPlayer[] player = new ServerPlayer[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(end, feet) && ready(nether, arrivalColumn), "chunks pas encore prêts"))
			.thenExecute(() -> {
				player[0] = EarthTransitGameTests.playerIn(helper, end, feet, 30.0F, -20.0F);
				helper.assertValueEqual(PlayerTransit.transitsOf(player[0].getUUID()), 0, "joueur neuf (UUID au hasard) sans passage");
				player[0].setKnownMovement(up);
			})
			.thenWaitUntil(() -> helper.assertTrue(player[0].level() == nether, "pas encore monté"))
			.thenExecute(() -> {
				ServerPlayer p = player[0];
				helper.assertTrue(Math.abs(p.getX() - feet.x) < EPS && Math.abs(p.getZ() - feet.z) < EPS, "même x/z : " + p.position());
				helper.assertTrue(Math.abs(globalY(1, p.getY()) - globalY(0, feet.y)) < EPS, "Y global conservé : " + p.getY());
				EarthTransitGameTests.assertVec(helper, up, p.getDeltaMovement(), EPS, "vitesse transmise");
				helper.assertTrue(p.getYRot() == 30.0F && p.getXRot() == -20.0F, "regard inchangé : " + p.getYRot() + ", " + p.getXRot());
				// Compteurs propres à ce joueur (les compteurs globaux changent sous les tests qui tournent en parallèle).
				helper.assertTrue(PlayerTransit.lastKindOf(p.getUUID()) == TransitPlan.Kind.SLICE_UP,
					"genre du passage : " + PlayerTransit.lastKindOf(p.getUUID()));
				helper.assertValueEqual(PlayerTransit.transitsOf(p.getUUID()), 1, "un passage de ce joueur");
				helper.assertTrue(PlayerTransit.inCooldown(p), "délai après le passage");
				ShipAttachGameTests.acceptTeleport(p);
			})
			.thenExecuteAfter(45, () -> {
				ServerPlayer p = player[0];
				helper.assertTrue(p.level() == nether, "aucun retour pendant le délai ni à l'arrivée");
				p.connection.teleport(feet.x, -2048.5, feet.z, 30.0F, -20.0F);
				ShipAttachGameTests.acceptTeleport(p);
				p.setKnownMovement(down);
			})
			.thenWaitUntil(() -> helper.assertTrue(player[0].level() == end, "pas encore redescendu"))
			.thenExecute(() -> {
				ServerPlayer p = player[0];
				helper.assertTrue(Math.abs(globalY(0, p.getY()) - globalY(1, -2048.5)) < EPS, "Y global conservé en descendant : " + p.getY());
				EarthTransitGameTests.assertVec(helper, down, p.getDeltaMovement(), EPS, "vitesse transmise en descendant");
				helper.assertValueEqual(PlayerTransit.transitsOf(p.getUUID()), 2, "deux passages de ce joueur");
				helper.assertTrue(PlayerTransit.lastKindOf(p.getUUID()) == TransitPlan.Kind.SLICE_DOWN,
					"genre du second passage : " + PlayerTransit.lastKindOf(p.getUUID()));
				end.getServer().getPlayerList().remove(p);
				force(end, feet, false);
				force(nether, arrivalColumn, false);
			})
			.thenSucceed();
	}

	// --- 4. Descente et délai ------------------------------------------------------------------------------

	/**
	 * Descente de la tranche 1 à la 0, à 5 m/s depuis le seuil : Y global conservé, même x/z, même vitesse ; à l'arrivée
	 * (sous +2016, d'autant que le passage a attendu la destination), délai puis aucun passage de retour (bande morte : il
	 * faudrait remonter au-delà de +2048 ; il continue de descendre).
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void descendingShipCrossesDown(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		ServerLevel nether = OrbitGameTests.nether(helper);
		Vec3 site = site(helper, 4);
		Vec3 start = at(site, -2049.0);
		Vec3 arrivalColumn = at(site, 2015.0);
		ShipEntity[] ship = new ShipEntity[1];
		TransitCapture[] capture = new TransitCapture[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(nether, start) && ready(end, arrivalColumn), "chunks pas encore prêts"))
			.thenExecute(() -> {
				ship[0] = EarthTransitGameTests.box(helper, nether, start, 3, 2, 3);
				capture[0] = TransitCapture.watch(ship[0].getUUID());
				ship[0].setVelocity(new Vector3d(0.0, -5.0, 0.0));
			})
			.thenWaitUntil(() -> helper.assertTrue(EarthTransitGameTests.shipIn(end, ship[0].getUUID()) != null, "pas encore descendu"))
			.thenExecute(() -> {
				UUID uuid = ship[0].getUUID();
				TransitCapture.State departure = capture[0].departure(uuid);
				TransitCapture.State arrival = capture[0].arrival(uuid);
				helper.assertTrue(departure != null && arrival != null, "passage non relevé");
				assertContinuous(helper, departure, arrival, 1, 0, 0.0);
				helper.assertTrue(departure.position().y < -SpaceSlices.THRESHOLD, "passé au-delà du seuil descendant : " + departure.position().y);
				helper.assertTrue(Math.abs(departure.velocity().y + 5.0) < EPS, "descend toujours à 5 m/s au passage : " + departure.velocity());
				// Depuis y < −2048, l'arrivée est sous +2016 : 32 blocs au moins avant le seuil montant (bande morte).
				helper.assertTrue(arrival.position().y <= SpaceSlices.ARRIVAL_Y, "arrivée dans la bande morte : " + arrival.position().y);
				helper.assertTrue(OrbitTransitions.inCooldown(EarthTransitGameTests.shipIn(end, uuid)), "délai après le passage");
				capture[0].close();
			})
			.thenExecuteAfter(60, () -> {
				ShipEntity inEnd = EarthTransitGameTests.shipIn(end, ship[0].getUUID());
				helper.assertTrue(inEnd != null, "repassé dans l'autre tranche");
				helper.assertValueEqual(OrbitTransitions.state(inEnd), OrbitState.NONE, "aucun passage en vue");
				helper.assertTrue(inEnd.getY() < SpaceSlices.ARRIVAL_Y - 10.0, "continue de descendre dans la tranche 0 : " + inEnd.getY());
				inEnd.discard();
				force(end, arrivalColumn, false);
				force(nether, start, false);
			})
			.thenSucceed();
	}

	/**
	 * Délai : un vaisseau ramené au-delà du seuil inverse juste après son arrivée ne repasse pas avant la fin du délai,
	 * puis repasse.
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void cooldownDelaysTheReturn(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		ServerLevel nether = OrbitGameTests.nether(helper);
		Vec3 site = site(helper, 5);
		Vec3 start = at(site, 2049.0);
		Vec3 arrivalColumn = at(site, -2015.0);
		ShipEntity[] ship = new ShipEntity[1];
		long[] arrivedAt = new long[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(end, start) && ready(nether, arrivalColumn), "chunks pas encore prêts"))
			.thenExecute(() -> ship[0] = EarthTransitGameTests.box(helper, end, start, 3, 2, 3))
			.thenWaitUntil(() -> helper.assertTrue(EarthTransitGameTests.shipIn(nether, ship[0].getUUID()) != null, "pas encore monté"))
			.thenExecute(() -> {
				ShipEntity inNether = EarthTransitGameTests.shipIn(nether, ship[0].getUUID());
				arrivedAt[0] = nether.getGameTime();
				// Ramené sous le seuil descendant pendant le délai : il ne doit pas repasser tout de suite.
				inNether.setPose(new Vector3d(start.x, -2050.0, start.z), new Quaterniond());
			})
			.thenExecuteAfter(10, () -> helper.assertTrue(EarthTransitGameTests.shipIn(nether, ship[0].getUUID()) != null, "repassé pendant le délai"))
			.thenWaitUntil(() -> helper.assertTrue(EarthTransitGameTests.shipIn(end, ship[0].getUUID()) != null, "pas encore repassé après le délai"))
			.thenExecute(() -> {
				long waited = end.getGameTime() - arrivedAt[0];
				helper.assertTrue(waited >= com.spacecraft.space.orbit.OrbitSettings.transitCooldownTicks - 2, "repassé après " + waited + " ticks seulement");
				EarthTransitGameTests.shipIn(end, ship[0].getUUID()).discard();
				force(end, start, false);
				force(nether, arrivalColumn, false);
			})
			.thenSucceed();
	}

	// --- 5. Préchargement anticipé ------------------------------------------------------------------------

	/**
	 * Préchargement anticipé : à 100 m/s, la colonne de destination est préchargée dès 3 s du seuil (300 blocs), le passage
	 * suit, et le ticket est rendu après le passage ({@code preloadReleaseTicks}). Durée du transfert journalisée.
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void preloadStartsThreeSecondsAhead(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		ServerLevel nether = OrbitGameTests.nether(helper);
		Vec3 site = site(helper, 6);
		Vec3 start = at(site, SpaceSlices.THRESHOLD - 290.0);
		ShipEntity[] ship = new ShipEntity[1];
		OrbitPreload[] preload = new OrbitPreload[1];
		long[] arrivedAt = new long[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(end, start), "chunks de l'End pas encore prêts"))
			.thenExecute(() -> {
				ship[0] = EarthTransitGameTests.box(helper, end, start, 3, 2, 3);
				ship[0].setVelocity(new Vector3d(0.0, 100.0, 0.0));
			})
			.thenWaitUntil(() -> {
				helper.assertTrue(OrbitTransitions.transitKind(ship[0]) == TransitPlan.Kind.SLICE_UP, "genre du passage approché : "
					+ OrbitTransitions.transitKind(ship[0]));
				helper.assertValueEqual(OrbitTransitions.state(ship[0]), OrbitState.APPROACH, "approche");
				preload[0] = OrbitTransitions.preload(ship[0]);
				helper.assertTrue(preload[0] != null && preload[0].isHeld(), "préchargement posé");
				helper.assertTrue(ChunkPos.containing(BlockPos.containing(start)).equals(preload[0].chunk()), "colonne de destination : " + preload[0].chunk());
				helper.assertTrue(SpaceSlices.THRESHOLD - ship[0].getY() > 200.0, "préchargement trop tardif : y " + ship[0].getY());
			})
			.thenWaitUntil(() -> helper.assertTrue(EarthTransitGameTests.shipIn(nether, ship[0].getUUID()) != null,
				"pas encore passé (état " + OrbitTransitions.state(ship[0]) + ")"))
			.thenExecute(() -> {
				arrivedAt[0] = nether.getGameTime();
				SpaceCraft.LOGGER.info("[SliceTransitTest] passage à 100 m/s : transfert {} ms", String.format(Locale.ROOT, "%.2f",
					ShipTransfer.lastDurationNanos / 1.0e6));
				helper.assertTrue(preload[0].isHeld(), "préchargement gardé juste après le passage");
			})
			.thenWaitUntil(() -> helper.assertTrue(!preload[0].isHeld(), "préchargement pas encore rendu"))
			.thenExecute(() -> {
				helper.assertTrue(nether.getGameTime() - arrivedAt[0] >= com.spacecraft.space.orbit.OrbitSettings.preloadReleaseTicks - 1,
					"rendu trop tôt");
				ShipEntity arrived = EarthTransitGameTests.shipIn(nether, ship[0].getUUID());
				if (arrived != null) {
					arrived.discard();
				}
				force(end, start, false);
			})
			.thenSucceed();
	}

	// --- 6. Arrivée encombrée --------------------------------------------------------------------------------

	/**
	 * Arrivée occupée par un autre vaisseau : décalage dans le sens du déplacement (+8 blocs en montant), Y global sinon conservé.
	 * Vitesse lente : un passage remis de quelques essais (chunks d'arrivée pas prêts : 10 ticks chacun) arrive toujours dans l'obstacle,
	 * ce que le test contrôle. À 10 m/s, un seul essai remis l'amenait 5 blocs plus loin, au-dessus de l'obstacle, à une place libre.
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void obstructedArrivalIsOffset(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		ServerLevel nether = OrbitGameTests.nether(helper);
		Vec3 site = site(helper, 7);
		Vec3 start = at(site, SpaceSlices.THRESHOLD - 0.1);
		Vec3 blockerAt = at(site, -2016.0);
		ShipEntity[] ship = new ShipEntity[1];
		ShipEntity[] blocker = new ShipEntity[1];
		TransitCapture[] capture = new TransitCapture[1];
		AABB[] hull = new AABB[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(end, start) && ready(nether, blockerAt), "chunks pas encore prêts"))
			.thenExecute(() -> {
				blocker[0] = EarthTransitGameTests.box(helper, nether, blockerAt, 5, 5, 5);
				hull[0] = TransitCapture.State.of(blocker[0]).box();
				ship[0] = EarthTransitGameTests.box(helper, end, start, 3, 2, 3);
				capture[0] = TransitCapture.watch(ship[0].getUUID());
				ship[0].setVelocity(new Vector3d(0.0, 0.5, 0.0));
			})
			.thenWaitUntil(() -> helper.assertTrue(EarthTransitGameTests.shipIn(nether, ship[0].getUUID()) != null,
				"pas encore passé (état " + OrbitTransitions.state(ship[0]) + ")"))
			.thenExecute(() -> {
				UUID uuid = ship[0].getUUID();
				TransitCapture.State departure = capture[0].departure(uuid);
				TransitCapture.State arrival = capture[0].arrival(uuid);
				helper.assertTrue(departure != null && arrival != null, "passage non relevé");
				assertPlannedInside(helper, departure, hull[0]);
				assertContinuous(helper, departure, arrival, 0, 1, 8.0);
				helper.assertTrue(!arrival.box().intersects(hull[0]), "arrivé dans l'autre vaisseau : " + arrival.box() + " et " + hull[0]);
				capture[0].close();
				EarthTransitGameTests.shipIn(nether, uuid).discard();
				blocker[0].discard();
				force(end, start, false);
				force(nether, blockerAt, false);
			})
			.thenSucceed();
	}

	/** Mise en place : sans décalage, l'arrivée (un pas de tranche plus bas) serait bien dans cette coque. */
	private static void assertPlannedInside(GameTestHelper helper, TransitCapture.State departure, AABB hull) {
		AABB planned = departure.box().move(0.0, -SpaceSlices.PITCH, 0.0);
		helper.assertTrue(planned.intersects(hull), "mise en place : l'arrivée prévue " + planned + " n'est pas dans l'obstacle " + hull);
	}

	// --- 6 bis. Arrivée pendant que la zone se charge ------------------------------------------------------------

	/** Rien n'est chargé à l'arrivée quand le passage est demandé : l'autre vaisseau, relu avec sa zone, est évité. */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void arrivalInAnUnloadedZoneSeesTheShip(GameTestHelper helper) {
		arriveOnAnUnloadedShip(helper, 1, 5, 0.0);
	}

	/**
	 * Un long vaisseau dont la coque recouvre l'arrivée, mais dont le chunk, trois chunks plus loin, n'est pas encore chargé alors que tous
	 * ceux de l'arrivée le sont : le passage l'attend, au lieu de poser le vaisseau dedans.
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void arrivalWaitsForALongShipStillLoading(GameTestHelper helper) {
		arriveOnAnUnloadedShip(helper, 2, 105, 48.0);
	}

	/**
	 * Passage vers une place prise par un vaisseau déchargé, long de {@code length} blocs en z et centré à {@code distance} blocs de
	 * l'arrivée. Le vaisseau qui passe est créé au-delà du seuil : son premier essai a lieu au tick où le préchargement est posé, donc
	 * toujours avant que l'autre soit relu. Avec {@code distance} non nul, les chunks de l'arrivée sont déjà prêts.
	 */
	private static void arriveOnAnUnloadedShip(GameTestHelper helper, int k, int length, double distance) {
		ServerLevel end = OrbitGameTests.end(helper);
		ServerLevel nether = OrbitGameTests.nether(helper);
		Vec3 column = farColumn(helper, k);
		Vec3 start = at(column, SpaceSlices.THRESHOLD + 0.5);
		Vec3 planned = at(column, start.y - SpaceSlices.PITCH);
		OrbitPreload arrivalZone = new OrbitPreload();
		Vec3 blockerAt = at(column, -SpaceSlices.ARRIVAL_Y).add(0.0, 0.0, distance);
		ShipEntity[] ship = new ShipEntity[1];
		ShipEntity[] blocker = new ShipEntity[1];
		TransitCapture[] capture = new TransitCapture[1];
		AABB[] hull = new AABB[1];
		TestCleanups.always(helper, () -> {
			if (capture[0] != null) {
				capture[0].close();
			}
			for (ShipEntity each : new ShipEntity[] {ship[0], blocker[0]}) {
				for (ServerLevel level : List.of(end, nether)) {
					ShipEntity copy = each == null ? null : EarthTransitGameTests.shipIn(level, each.getUUID());
					if (copy != null) {
						copy.discard();
					}
				}
			}
			force(end, start, false);
			force(nether, blockerAt, false);
			arrivalZone.release();
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(end, start) && ready(nether, blockerAt), "chunks pas encore prêts"))
			.thenExecute(() -> {
				blocker[0] = EarthTransitGameTests.box(helper, nether, blockerAt, 5, 5, length);
				hull[0] = TransitCapture.State.of(blocker[0]).box();
				force(nether, blockerAt, false);
			})
			.thenWaitUntil(() -> assertUnloaded(helper, nether, blocker[0], blockerAt))
			.thenWaitUntil(() -> {
				if (distance > 0.0) {
					// Ticket au rayon exact : un chunk forcé rendrait aussi complets ses voisins, dont celui de l'autre vaisseau.
					arrivalZone.update(nether, ChunkPos.containing(BlockPos.containing(planned)), 2, nether.getGameTime());
					OrbitGameTests.letLoadersWork();
					helper.assertTrue(LevelOccupancyProbe.chunksReady(nether, AABB.ofSize(planned, 3.0, 2.0, 3.0).inflate(16.0)),
						"chunks de l'arrivée pas encore prêts");
				}
				assertUnloaded(helper, nether, blocker[0], blockerAt);
				ship[0] = EarthTransitGameTests.box(helper, end, start, 3, 2, 3);
				capture[0] = TransitCapture.watch(ship[0].getUUID());
				ship[0].setVelocity(new Vector3d(0.0, 0.1, 0.0));
			})
			.thenWaitUntil(() -> {
				OrbitGameTests.letLoadersWork();
				helper.assertTrue(EarthTransitGameTests.shipIn(nether, ship[0].getUUID()) != null,
					"pas encore passé (état " + OrbitTransitions.state(ship[0]) + ")");
			})
			.thenExecute(() -> {
				UUID uuid = ship[0].getUUID();
				TransitCapture.State departure = capture[0].departure(uuid);
				TransitCapture.State arrival = capture[0].arrival(uuid);
				helper.assertTrue(departure != null && arrival != null, "passage non relevé");
				assertPlannedInside(helper, departure, hull[0]);
				helper.assertTrue(!arrival.box().intersects(hull[0]), "arrivé dans l'autre vaisseau : " + arrival.box() + " et " + hull[0]);
				assertContinuous(helper, departure, arrival, 0, 1, 8.0);
			})
			.thenWaitUntil(() -> {
				// L'autre vaisseau existait bien, à la même place.
				helper.assertTrue(ready(nether, blockerAt), "chunks de l'autre vaisseau pas encore prêts");
				ShipEntity reloaded = EarthTransitGameTests.shipIn(nether, blocker[0].getUUID());
				helper.assertTrue(reloaded != null, "autre vaisseau pas encore relu");
				AABB box = TransitCapture.State.of(reloaded).box();
				helper.assertTrue(box.getCenter().distanceTo(hull[0].getCenter()) < 0.01, "autre vaisseau déplacé : " + box + " au lieu de " + hull[0]);
			})
			.thenSucceed();
	}

	/**
	 * Chunk complet dont les entités ne sont pas encore lues : la sonde d'arrivée attend, elle ne déclare pas libre la place d'un vaisseau
	 * (cas des décalages latéraux de la recherche d'arrivée, au-delà des chunks contrôlés d'avance).
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void probeWaitsForTheEntitiesOfAChunk(GameTestHelper helper) {
		ServerLevel nether = OrbitGameTests.nether(helper);
		Vec3 blockerAt = at(farColumn(helper, 3), -SpaceSlices.ARRIVAL_Y);
		ChunkPos home = ChunkPos.containing(BlockPos.containing(blockerAt));
		// Au centre du vaisseau, dans son seul chunk.
		AABB inside = AABB.ofSize(blockerAt, 0.5, 0.5, 0.5);
		ShipEntity[] blocker = new ShipEntity[1];
		TestCleanups.always(helper, () -> {
			ShipEntity copy = blocker[0] == null ? null : EarthTransitGameTests.shipIn(nether, blocker[0].getUUID());
			if (copy != null) {
				copy.discard();
			}
			force(nether, blockerAt, false);
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(nether, blockerAt), "chunks pas encore prêts"))
			.thenExecute(() -> {
				blocker[0] = EarthTransitGameTests.box(helper, nether, blockerAt, 5, 5, 5);
				helper.assertValueEqual(new LevelOccupancyProbe(nether).test(inside), OccupancyProbe.Occupancy.BLOCKED, "vaisseau chargé");
				force(nether, blockerAt, false);
			})
			.thenWaitUntil(() -> assertUnloaded(helper, nether, blocker[0], blockerAt))
			.thenExecute(() -> {
				// Chargement attendu sur place : les entités ne sont ajoutées qu'au tick suivant du niveau.
				nether.getChunk(home.x(), home.z());
				helper.assertTrue(nether.getChunkSource().getChunkNow(home.x(), home.z()) != null && !nether.areEntitiesLoaded(home.pack()),
					"mise en place : chunk complet sans ses entités");
				helper.assertValueEqual(new LevelOccupancyProbe(nether).test(inside), OccupancyProbe.Occupancy.NOT_READY, "entités pas encore lues");
			})
			.thenWaitUntil(() -> helper.assertTrue(ready(nether, blockerAt), "chunks pas encore relus"))
			.thenExecute(() -> helper.assertValueEqual(new LevelOccupancyProbe(nether).test(inside), OccupancyProbe.Occupancy.BLOCKED, "vaisseau relu"))
			.thenSucceed();
	}

	/** Colonne à l'écart de celles des autres tests (décalées en z) : aucun ne charge ni ne libère ses chunks. */
	private static Vec3 farColumn(GameTestHelper helper, int k) {
		return site(helper, 0).add(-1024.0 * k, 0.0, 0.0);
	}

	/** Vaisseau écrit avec son chunk et retiré du niveau. */
	private static void assertUnloaded(GameTestHelper helper, ServerLevel level, ShipEntity ship, Vec3 point) {
		OrbitGameTests.letLoadersWork();
		ChunkPos chunk = ChunkPos.containing(BlockPos.containing(point));
		helper.assertTrue(ship.getRemovalReason() == Entity.RemovalReason.UNLOADED_TO_CHUNK
			&& level.getChunkSource().getChunkNow(chunk.x(), chunk.z()) == null && !level.areEntitiesLoaded(chunk.pack()),
			"autre vaisseau pas encore déchargé (" + ship.getRemovalReason() + ")");
	}

	// --- 7. Trop grand ------------------------------------------------------------------------------------

	/** Vaisseau trop grand (ligne de 600 blocs) au-delà du seuil : refus annoncé ({@code TOO_LARGE}, passage de tranche), pas de passage. */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void tooLargeShipStaysInItsSlice(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		Vec3 site = site(helper, 8);
		Vec3 center = at(site, 2060.0);
		ShipEntity[] ship = new ShipEntity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(end, center), "chunks de l'End pas encore prêts"))
			.thenExecute(() -> {
				ShipBlockStorage storage = new ShipBlockStorage();
				for (int x = 0; x < 600; x++) {
					storage.setBlockState(new BlockPos(x, 0, 0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
				}
				ship[0] = ShipEntity.create(end, storage, BlockPos.containing(center).offset(-300, 0, 0));
				helper.assertTrue(end.addFreshEntity(ship[0]), "ajout du vaisseau");
			})
			.thenExecuteAfter(15, () -> {
				helper.assertValueEqual(OrbitTransitions.state(ship[0]), OrbitState.TOO_LARGE, "état");
				helper.assertTrue(OrbitTransitions.transitKind(ship[0]) == TransitPlan.Kind.SLICE_UP, "genre : " + OrbitTransitions.transitKind(ship[0]));
				OrbitPreload preload = OrbitTransitions.preload(ship[0]);
				helper.assertTrue(preload == null || !preload.isHeld(), "préchargement posé pour un vaisseau trop grand");
				helper.assertTrue(!ship[0].isRemoved() && ship[0].level() == end, "le vaisseau trop grand ne doit pas passer");
				ship[0].discard();
				force(end, center, false);
			})
			.thenSucceed();
	}

	// --- 8. Boucle verticale -------------------------------------------------------------------------------

	/**
	 * Contrôles d'un passage par la boucle (plage de test 0 à 1) : c'est bien la boucle (la plus haute vers la plus basse en
	 * montant, l'inverse en descendant), mêmes x/z, y local rebasé d'un pas exactement comme un passage ordinaire
	 * ({@link SliceMapping#mapY}), Y global sauté de toute la hauteur de la boucle, vitesse, vitesse angulaire et orientation
	 * conservées à 1e-9.
	 */
	private static void assertLooped(GameTestHelper helper, TransitCapture.State departure, TransitCapture.State arrival, int from, int to,
		SliceMapping.Direction direction) {
		SpaceSlices.Range range = SpaceSliceLevels.range();
		helper.assertTrue(range != null && SliceMapping.throughLoop(from, direction, range) && range.neighbour(from, direction.step()) == to,
			"passage par la boucle " + from + " → " + to + " (" + direction + ") dans " + range);
		helper.assertTrue(Math.abs(departure.position().x - arrival.position().x) < EPS
			&& Math.abs(departure.position().z - arrival.position().z) < EPS, "même x/z : " + departure.position() + " → " + arrival.position());
		helper.assertTrue(Math.abs(arrival.position().y - SliceMapping.mapY(direction, departure.position().y)) < EPS,
			"y local rebasé comme un passage ordinaire : " + departure.position().y + " → " + arrival.position().y);
		double jump = globalY(to, arrival.position().y) - globalY(from, departure.position().y);
		helper.assertTrue(Math.abs(jump + direction.step() * range.loopHeight()) < EPS, "Y global sauté de la hauteur de la boucle : " + jump);
		EarthTransitGameTests.assertVec(helper, departure.velocity(), arrival.velocity(), EPS, "vitesse conservée");
		EarthTransitGameTests.assertVec(helper, departure.angularVelocity(), arrival.angularVelocity(), EPS, "vitesse angulaire conservée");
		helper.assertTrue(EarthTransitGameTests.quaternionError(departure.rotation(), arrival.rotation()) < EPS, "orientation conservée (rotation identité)");
	}

	/**
	 * Vaisseau inoccupé qui monte au-delà du seuil de la tranche la plus haute (Nether, 1) : il arrive au bas de la plus basse
	 * (End, 0) à y ≈ −2 016, vitesse conservée ; délai, aucun passage de retour à l'arrivée, puis il continue de monter dans
	 * l'End (plus de vide infini au-dessus de la pile).
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void shipLoopsFromTheTopSliceToTheBottomOne(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		ServerLevel nether = OrbitGameTests.nether(helper);
		Vec3 site = site(helper, 9);
		Vec3 start = at(site, 2049.0);
		Vec3 arrivalColumn = at(site, -2015.0);
		ShipEntity[] ship = new ShipEntity[1];
		TransitCapture[] capture = new TransitCapture[1];
		double[] arrivalY = new double[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(nether, start) && ready(end, arrivalColumn), "chunks pas encore prêts"))
			.thenExecute(() -> {
				ship[0] = EarthTransitGameTests.box(helper, nether, start, 3, 2, 3);
				capture[0] = TransitCapture.watch(ship[0].getUUID());
				ship[0].setPose(new Vector3d(start.x, start.y, start.z), new Quaterniond().rotationY(-0.4).rotateZ(0.15));
				ship[0].setVelocity(new Vector3d(0.3, 10.0, -0.2));
				ship[0].setAngularVelocity(new Vector3d(0.0, 0.05, 0.0));
			})
			.thenWaitUntil(() -> helper.assertTrue(EarthTransitGameTests.shipIn(end, ship[0].getUUID()) != null,
				"pas encore passé par la boucle (état " + OrbitTransitions.state(ship[0]) + ", y " + ship[0].getY() + ")"))
			.thenExecute(() -> {
				UUID uuid = ship[0].getUUID();
				TransitCapture.State departure = capture[0].departure(uuid);
				TransitCapture.State arrival = capture[0].arrival(uuid);
				helper.assertTrue(departure != null && arrival != null, "passage non relevé");
				helper.assertTrue(departure.position().y > SpaceSlices.THRESHOLD, "passé au-delà du seuil haut : " + departure.position().y);
				assertLooped(helper, departure, arrival, 1, 0, SliceMapping.Direction.UP);
				ShipEntity arrived = EarthTransitGameTests.shipIn(end, uuid);
				helper.assertTrue(OrbitTransitions.inCooldown(arrived), "délai après le passage");
				helper.assertTrue(SliceMapping.route(0, arrival.position().y, SpaceSliceLevels.range()) == null, "pas de passage de retour à l'arrivée");
				arrivalY[0] = arrived.getY();
				SpaceCraft.LOGGER.info("[SliceTransitTest] boucle par le haut : tranche 1, y {} (Y global {}) → tranche 0, y {} (Y global {}), transfert {} ms",
					String.format(Locale.ROOT, "%.3f", departure.position().y), String.format(Locale.ROOT, "%.3f", globalY(1, departure.position().y)),
					String.format(Locale.ROOT, "%.3f", arrival.position().y), String.format(Locale.ROOT, "%.3f", globalY(0, arrival.position().y)),
					String.format(Locale.ROOT, "%.2f", ShipTransfer.lastDurationNanos / 1.0e6));
				capture[0].close();
			})
			.thenExecuteAfter(40, () -> {
				ShipEntity inEnd = EarthTransitGameTests.shipIn(end, ship[0].getUUID());
				helper.assertTrue(inEnd != null, "repassé dans le Nether");
				helper.assertValueEqual(OrbitTransitions.state(inEnd), OrbitState.NONE, "aucun passage en vue");
				helper.assertTrue(inEnd.getY() > arrivalY[0] + 15.0, "continue de monter dans la tranche 0 : " + inEnd.getY());
				inEnd.discard();
				force(nether, start, false);
				force(end, arrivalColumn, false);
			})
			.thenSucceed();
	}

	/**
	 * Vaisseau piloté qui descend sous le seuil de la tranche la plus basse (End, 0), un joueur attaché sur le pont et un objet
	 * embarqué : il arrive en haut de la plus haute (Nether, 1) à y ≈ +2 016 par les mêmes chemins qu'un passage ordinaire ;
	 * pilote rassis au même poste, joueur aux mêmes pieds, objet embarqué aux mêmes pieds, vitesse et orientation conservées.
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void crewedShipLoopsFromTheBottomSliceToTheTopOne(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		ServerLevel nether = OrbitGameTests.nether(helper);
		Vec3 site = site(helper, 10);
		Vec3 start = at(site, -2040.0);
		Vec3 arrivalColumn = at(site, 2020.0);
		ShipEntity original = EarthTransitGameTests.crewedShip(helper);
		ItemEntity item = CarriedEntitiesGameTests.item(helper, new Vec3(4.5, 4.6, 2.5));
		ServerPlayer pilot = ShipAttachGameTests.survivalPlayer(helper);
		ServerPlayer walker = ShipAttachGameTests.survivalPlayer(helper);
		TransitCapture capture = TransitCapture.watch(original.getUUID());
		ShipEntity[] ship = new ShipEntity[1];
		Vec3[] itemFeet = new Vec3[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(CarriedEntities.isCarried(item) && ShipAttachable.of(item).onGround, "objet pas encore embarqué"))
			.thenExecute(() -> {
				itemFeet[0] = ShipAttachable.of(item).feet;
				helper.assertTrue(original.trySeat(pilot, EarthTransitGameTests.COCKPIT).consumesAction(), "pilote assis");
				helper.assertTrue(ServerShipAttachments.serverAttach(walker, original, EarthTransitGameTests.WALKER_FEET, 90.0F, 0.0F), "joueur attaché");
			})
			.thenWaitUntil(() -> helper.assertTrue(ready(end, start) && ready(nether, arrivalColumn), "chunks pas encore prêts"))
			.thenExecute(() -> {
				ship[0] = ShipTransfer.transfer(original, end, start, null);
				helper.assertTrue(ship[0] != null, "mise en place dans l'End refusée");
				helper.assertValueEqual(CarriedEntities.carriedBy(ship[0]).size(), 1, "objet embarqué dans l'End");
				ship[0].setPose(new Vector3d(start.x, start.y, start.z), new Quaterniond().rotationY(0.7).rotateX(0.2));
				ship[0].setVelocity(new Vector3d(1.0, -20.0, 0.5));
				capture.clear();
			})
			.thenWaitUntil(() -> helper.assertTrue(EarthTransitGameTests.shipIn(nether, ship[0].getUUID()) != null,
				"pas encore passé par la boucle (état " + OrbitTransitions.state(ship[0]) + ", y " + ship[0].getY() + ")"))
			.thenExecute(() -> {
				UUID uuid = ship[0].getUUID();
				ShipEntity arrived = EarthTransitGameTests.shipIn(nether, uuid);
				TransitCapture.State departure = capture.departure(uuid);
				TransitCapture.State arrival = capture.arrival(uuid);
				helper.assertTrue(departure != null && arrival != null, "passage non relevé");
				helper.assertTrue(departure.position().y < -SpaceSlices.THRESHOLD, "passé au-delà du seuil bas : " + departure.position().y);
				assertLooped(helper, departure, arrival, 0, 1, SliceMapping.Direction.DOWN);
				helper.assertTrue(arrival.position().y <= SpaceSlices.ARRIVAL_Y, "arrivée en haut de la tranche 1, dans la bande morte : " + arrival.position().y);
				helper.assertTrue(OrbitTransitions.inCooldown(arrived), "délai après le passage");
				ServerPlayer seated = nether.getServer().getPlayerList().getPlayer(pilot.getUUID());
				helper.assertTrue(seated != null && seated.level() == nether && seated.getVehicle() == arrived, "pilote rassis");
				helper.assertTrue(EarthTransitGameTests.COCKPIT.equals(arrived.seats().seatOf(seated.getId())), "même poste");
				ServerPlayer onDeck = nether.getServer().getPlayerList().getPlayer(walker.getUUID());
				ShipAttachment attachment = onDeck == null ? null : ShipAttachable.of(onDeck);
				helper.assertTrue(attachment != null && attachment.shipId == arrived.getId()
					&& attachment.feet.distanceTo(EarthTransitGameTests.WALKER_FEET) < EPS, "joueur attaché aux mêmes pieds : " + attachment);
				helper.assertTrue(departure.carriedFeet().size() == 1 && arrival.carriedFeet().size() == 1,
					"objet embarqué arrivé avec le vaisseau : " + departure.carriedFeet() + " → " + arrival.carriedFeet());
				helper.assertTrue(arrival.carriedFeet().getFirst().distanceTo(itemFeet[0]) < EPS, "objet aux mêmes pieds");
				List<Entity> aboard = CarriedEntities.carriedBy(arrived);
				helper.assertTrue(aboard.size() == 1 && aboard.getFirst() instanceof ItemEntity && aboard.getFirst().level() == nether
					&& !aboard.getFirst().isRemoved(), "objet toujours embarqué dans la tranche 1 : " + aboard);
				SpaceCraft.LOGGER.info("[SliceTransitTest] boucle par le bas, équipée : Y global {} → {}, transfert {} ms", globalY(0, departure.position().y),
					globalY(1, arrival.position().y), String.format(Locale.ROOT, "%.2f", ShipTransfer.lastDurationNanos / 1.0e6));
				capture.close();
				nether.getServer().getPlayerList().remove(seated);
				nether.getServer().getPlayerList().remove(onDeck);
				CarriedEntities.carriedBy(arrived).forEach(Entity::discard);
				arrived.discard();
				force(end, start, false);
				force(nether, arrivalColumn, false);
			})
			.thenSucceed();
	}

	/** Groupe amarré qui passe par la boucle (du haut du Nether au bas de l'End) : les deux membres passent, le groupe se reforme. */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void dockedGroupLoopsThroughTheTop(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		ServerLevel nether = OrbitGameTests.nether(helper);
		Vec3 site = site(helper, 11);
		Vec3 start = at(site, 2042.0);
		Vec3 arrivalColumn = at(site, -2020.0);
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 3, 3), DockingTests.simpleA(), DockingTests.simpleB(),
			new Vector3d(0.2, 0.0, 0.0), 0.0);
		UUID a = pair.a().getUUID();
		UUID b = pair.b().getUUID();
		TransitCapture capture = TransitCapture.watch(a, b);
		LocalTransform[] before = new LocalTransform[1];
		ShipEntity[] frame = new ShipEntity[1];
		helper.startSequence()
			.thenExecuteAfter(3, () -> helper.assertValueEqual(DockingTests.docking(helper).lockForTests(pair.a(), CONNECTOR_A, pair.b(), CONNECTOR_B),
				DockingService.LockResult.LOCKED, "verrouillage"))
			.thenWaitUntil(() -> helper.assertTrue(ready(nether, start) && ready(end, arrivalColumn), "chunks pas encore prêts"))
			.thenExecute(() -> {
				ShipCluster cluster = DockingTests.cluster(pair.a());
				helper.assertTrue(cluster != null && cluster.size() == 2, "groupe formé : " + cluster);
				helper.assertTrue(ShipTransfer.transferCluster(cluster.members(), nether, start, null) != null, "mise en place dans le Nether refusée");
			})
			.thenWaitUntil(() -> {
				ShipEntity inNether = EarthTransitGameTests.shipIn(nether, a);
				ShipCluster cluster = inNether == null ? null : DockingTests.cluster(inNether);
				helper.assertTrue(cluster != null && cluster.size() == 2, "groupe pas encore reformé dans le Nether");
			})
			.thenExecute(() -> {
				ShipEntity inNether = EarthTransitGameTests.shipIn(nether, a);
				frame[0] = DockingTests.cluster(inNether).frame();
				before[0] = DockingTests.relative(EarthTransitGameTests.shipIn(nether, b), inNether);
				capture.clear();
				frame[0].setVelocity(new Vector3d(0.0, 15.0, 0.0));
			})
			.thenWaitUntil(() -> helper.assertTrue(EarthTransitGameTests.shipIn(end, a) != null && EarthTransitGameTests.shipIn(end, b) != null,
				"pas encore passés par la boucle (état " + OrbitTransitions.state(frame[0]) + ")"))
			.thenExecute(() -> {
				ShipEntity arrivedA = EarthTransitGameTests.shipIn(end, a);
				ShipEntity arrivedB = EarthTransitGameTests.shipIn(end, b);
				ShipCluster reformed = DockingTests.cluster(arrivedA);
				helper.assertTrue(reformed != null && reformed.contains(arrivedB), "groupe reformé dans la tranche 0 : " + reformed);
				double deviation = DockingTests.deviation(DockingTests.relative(arrivedB, arrivedA), before[0]);
				helper.assertTrue(deviation < DockingTests.precision(arrivedA), "poses relatives conservées : écart " + deviation);
				for (UUID member : new UUID[] {a, b}) {
					TransitCapture.State departure = capture.departure(member);
					TransitCapture.State arrival = capture.arrival(member);
					helper.assertTrue(departure != null && arrival != null, "passage du membre " + member + " non relevé");
					assertLooped(helper, departure, arrival, 1, 0, SliceMapping.Direction.UP);
				}
				capture.close();
				arrivedA.discard();
				arrivedB.discard();
				force(nether, start, false);
				force(end, arrivalColumn, false);
			})
			.thenSucceed();
	}

	/**
	 * Joueur seul (jetpack) par la boucle : descend sous le seuil de l'End (la plus basse) et arrive en haut du Nether (la plus
	 * haute), puis, après le délai, monte au-delà du seuil du Nether et revient au bas de l'End ; à chaque passage, même x/z,
	 * y local rebasé d'un pas, vitesse connue transmise telle quelle, regard inchangé.
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void playerOnFootLoopsBothWays(GameTestHelper helper) {
		ServerLevel end = OrbitGameTests.end(helper);
		ServerLevel nether = OrbitGameTests.nether(helper);
		Vec3 site = site(helper, 12);
		Vec3 feet = at(site, -2048.5);
		Vec3 arrivalColumn = at(site, 2015.5);
		Vec3 down = new Vec3(-0.05, -0.6, 0.1);
		Vec3 up = new Vec3(0.1, 0.8, -0.2);
		ServerPlayer[] player = new ServerPlayer[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(end, feet) && ready(nether, arrivalColumn), "chunks pas encore prêts"))
			.thenExecute(() -> {
				player[0] = EarthTransitGameTests.playerIn(helper, end, feet, 30.0F, -20.0F);
				helper.assertValueEqual(PlayerTransit.transitsOf(player[0].getUUID()), 0, "joueur neuf (UUID au hasard) sans passage");
				player[0].setKnownMovement(down);
			})
			.thenWaitUntil(() -> helper.assertTrue(player[0].level() == nether, "pas encore passé par la boucle (bas de l'End)"))
			.thenExecute(() -> {
				ServerPlayer p = player[0];
				helper.assertTrue(Math.abs(p.getX() - feet.x) < EPS && Math.abs(p.getZ() - feet.z) < EPS, "même x/z : " + p.position());
				helper.assertTrue(Math.abs(p.getY() - SliceMapping.mapY(SliceMapping.Direction.DOWN, feet.y)) < EPS,
					"arrivée en haut du Nether, y local rebasé : " + p.getY());
				helper.assertTrue(Math.abs(globalY(1, p.getY()) - globalY(0, feet.y) - SpaceSliceLevels.range().loopHeight()) < EPS,
					"Y global sauté de la hauteur de la boucle");
				EarthTransitGameTests.assertVec(helper, down, p.getDeltaMovement(), EPS, "vitesse transmise");
				helper.assertTrue(p.getYRot() == 30.0F && p.getXRot() == -20.0F, "regard inchangé : " + p.getYRot() + ", " + p.getXRot());
				helper.assertTrue(PlayerTransit.lastKindOf(p.getUUID()) == TransitPlan.Kind.SLICE_DOWN, "genre du passage : " + PlayerTransit.lastKindOf(p.getUUID()));
				helper.assertValueEqual(PlayerTransit.transitsOf(p.getUUID()), 1, "un passage de ce joueur");
				helper.assertTrue(PlayerTransit.inCooldown(p), "délai après le passage");
				ShipAttachGameTests.acceptTeleport(p);
			})
			.thenExecuteAfter(45, () -> {
				ServerPlayer p = player[0];
				helper.assertTrue(p.level() == nether, "aucun retour pendant le délai ni à l'arrivée");
				p.connection.teleport(feet.x, 2048.5, feet.z, 30.0F, -20.0F);
				ShipAttachGameTests.acceptTeleport(p);
				p.setKnownMovement(up);
			})
			.thenWaitUntil(() -> helper.assertTrue(player[0].level() == end, "pas encore repassé par la boucle (haut du Nether)"))
			.thenExecute(() -> {
				ServerPlayer p = player[0];
				helper.assertTrue(Math.abs(p.getY() - SliceMapping.mapY(SliceMapping.Direction.UP, 2048.5)) < EPS, "arrivée au bas de l'End : " + p.getY());
				EarthTransitGameTests.assertVec(helper, up, p.getDeltaMovement(), EPS, "vitesse transmise en montant");
				helper.assertValueEqual(PlayerTransit.transitsOf(p.getUUID()), 2, "deux passages de ce joueur");
				helper.assertTrue(PlayerTransit.lastKindOf(p.getUUID()) == TransitPlan.Kind.SLICE_UP,
					"genre du second passage : " + PlayerTransit.lastKindOf(p.getUUID()));
				end.getServer().getPlayerList().remove(p);
				force(end, feet, false);
				force(nether, arrivalColumn, false);
			})
			.thenSucceed();
	}

	// --- 9. Retour dans la pile depuis l'ancien vide infini -------------------------------------------------

	/**
	 * Entités restées loin dans l'ancien vide infini des tranches extrêmes (mondes joués avant la boucle verticale) : au lieu de
	 * repasser de tranche en tranche tous les 40 ticks, elles rejoignent la pile d'un seul saut, vers la tranche qui possède leur
	 * point (Y global gardé modulo la hauteur de la boucle). Plage de test 0 à 1 : à y local +46 000 dans le Nether, le point
	 * appartient à la tranche 12, soit l'End par la boucle (12 ≡ 0 modulo 2), à y local 46 000 − 11 × 4 064 = 1 296 ; le vaisseau
	 * inoccupé (au repos) y arrive en un passage, puis plus rien pendant 100 ticks.
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void farShipReturnsToThePileInOneJump(GameTestHelper helper) {
		farShipReturns(helper, 13, 46_000.0, 1);
	}

	/**
	 * Même retour pour un vaisseau dont le point appartient à sa propre tranche par la boucle (y local +50 000 dans le Nether :
	 * tranche 13 ≡ 1) : un saut dans son propre niveau n'est pas un passage (pas de changement de dimension) ; il s'arrête donc
	 * une tranche avant, dans l'End, au même point global (y local 5 296, au-delà du seuil), puis un passage ordinaire le
	 * ramène dans le Nether à y local 1 232 : deux passages, puis plus rien pendant 100 ticks.
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void farShipOnItsOwnSliceTakesTwoPassages(GameTestHelper helper) {
		farShipReturns(helper, 15, 50_000.0, 2);
	}

	/**
	 * Vaisseau inoccupé au repos dans le Nether (tranche la plus haute) à y local {@code y} : {@code passages} passages
	 * (relevés dans le tick même), arrivée finale dans la tranche qui possède son point, y local rebasé d'un nombre entier de
	 * pas, Y global gardé modulo la hauteur de la boucle ; puis aucun passage pendant 100 ticks.
	 */
	private static void farShipReturns(GameTestHelper helper, int k, double y, int passages) {
		ServerLevel end = OrbitGameTests.end(helper);
		ServerLevel nether = OrbitGameTests.nether(helper);
		Vec3 site = site(helper, k);
		Vec3 start = at(site, y);
		ShipEntity[] ship = new ShipEntity[1];
		TransitCapture[] capture = new TransitCapture[1];
		double[] departureY = new double[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(nether, start) && ready(end, start), "chunks pas encore prêts"))
			.thenExecute(() -> {
				ship[0] = EarthTransitGameTests.box(helper, nether, start, 3, 2, 3);
				capture[0] = TransitCapture.watch(ship[0].getUUID());
				departureY[0] = ship[0].getTransform().position().y();
			})
			.thenWaitUntil(() -> helper.assertTrue(capture[0].arrivals(ship[0].getUUID()).size() >= passages,
				"passages : " + capture[0].arrivals(ship[0].getUUID()).size() + " sur " + passages + " (y " + departureY[0] + ")"))
			.thenExecuteAfter(100, () -> {
				UUID uuid = ship[0].getUUID();
				List<TransitCapture.State> arrivals = capture[0].arrivals(uuid);
				helper.assertValueEqual(arrivals.size(), passages, "nombre de passages, 100 ticks après le dernier");
				SpaceSlices.Range range = SpaceSliceLevels.range();
				// Arrivée attendue : tranche qui possède le point (ownerOf), ramenée dans la pile par la boucle (wrap).
				int owner = SpaceSlices.ownerOf(globalY(1, departureY[0]));
				int slice = range.wrap(owner);
				double localY = departureY[0] + SpaceSlices.PITCH * (1.0 - owner);
				TransitCapture.State last = arrivals.getLast();
				ServerLevel expected = slice == 0 ? end : nether;
				helper.assertTrue(last.level() == expected.dimension(), "tranche d'arrivée " + last.level().identifier() + " au lieu de " + slice);
				helper.assertTrue(Math.abs(last.position().y - localY) < EPS, "y local d'arrivée " + last.position().y + " au lieu de " + localY);
				helper.assertTrue(Math.abs(last.position().y) < SpaceSlices.HALF_PITCH, "arrivée dans la tranche, pas au-delà de ses frontières");
				double turns = (globalY(slice, last.position().y) - globalY(1, departureY[0])) / range.loopHeight();
				helper.assertTrue(Math.abs(turns - Math.rint(turns)) < 1.0e-9, "Y global gardé modulo la boucle : " + turns + " tours");
				ShipEntity arrived = EarthTransitGameTests.shipIn(expected, uuid);
				helper.assertTrue(arrived != null, "vaisseau présent dans la tranche d'arrivée");
				helper.assertValueEqual(OrbitTransitions.state(arrived), OrbitState.NONE, "aucun passage en vue");
				SpaceCraft.LOGGER.info("[SliceTransitTest] retour depuis l'ancien vide : tranche 1, y local {} → tranche {}, y local {} en {} passage(s)",
					String.format(Locale.ROOT, "%.3f", departureY[0]), slice, String.format(Locale.ROOT, "%.3f", last.position().y), arrivals.size());
				capture[0].close();
				arrived.discard();
				force(nether, start, false);
				force(end, start, false);
			})
			.thenSucceed();
	}

	/**
	 * Joueur seul resté loin sous la tranche la plus basse (End) : à y local −46 000, un seul passage vers le Nether (tranche −11
	 * ≡ 1), à y local −1 296, puis plus rien pendant 100 ticks.
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void farPlayerReturnsToThePileInOneJump(GameTestHelper helper) {
		farPlayerReturns(helper, 14, -46_000.5, 1);
	}

	/**
	 * Joueur seul dont le point appartient à sa propre tranche par la boucle (y local −50 000 dans l'End : tranche −12 ≡ 0) :
	 * passage vers le Nether au même point global (y local −5 296), puis passage ordinaire vers l'End à y local −1 232 ; deux
	 * passages, puis plus rien pendant 100 ticks.
	 */
	@GameTest(environment = SPACE_SLICES, maxTicks = 3000)
	public void farPlayerOnItsOwnSliceTakesTwoPassages(GameTestHelper helper) {
		farPlayerReturns(helper, 16, -50_000.5, 2);
	}

	private static void farPlayerReturns(GameTestHelper helper, int k, double y, int passages) {
		ServerLevel end = OrbitGameTests.end(helper);
		ServerLevel nether = OrbitGameTests.nether(helper);
		Vec3 site = site(helper, k);
		Vec3 feet = at(site, y);
		ServerPlayer[] player = new ServerPlayer[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ready(end, feet) && ready(nether, feet), "chunks pas encore prêts"))
			.thenExecute(() -> {
				player[0] = EarthTransitGameTests.playerIn(helper, end, feet, 10.0F, 5.0F);
				player[0].setKnownMovement(Vec3.ZERO);
			})
			.thenWaitUntil(() -> {
				ServerPlayer p = player[0];
				if (p.isChangingDimension()) {
					// Comme un client : la téléportation du passage est confirmée (sinon le joueur n'est plus éligible).
					ShipAttachGameTests.acceptTeleport(p);
				}
				helper.assertTrue(PlayerTransit.transitsOf(p.getUUID()) >= passages, "passages : " + PlayerTransit.transitsOf(p.getUUID()) + " sur " + passages);
			})
			.thenExecuteAfter(100, () -> {
				ServerPlayer p = player[0];
				helper.assertValueEqual(PlayerTransit.transitsOf(p.getUUID()), passages, "nombre de passages, 100 ticks après le dernier");
				SpaceSlices.Range range = SpaceSliceLevels.range();
				int owner = SpaceSlices.ownerOf(globalY(0, y));
				int slice = range.wrap(owner);
				double localY = y - SpaceSlices.PITCH * (double) owner;
				ServerLevel expected = slice == 0 ? end : nether;
				helper.assertTrue(p.level() == expected, "tranche d'arrivée " + p.level().dimension().identifier() + " au lieu de " + slice);
				helper.assertTrue(Math.abs(p.getY() - localY) < EPS, "y local d'arrivée " + p.getY() + " au lieu de " + localY);
				helper.assertTrue(Math.abs(p.getX() - feet.x) < EPS && Math.abs(p.getZ() - feet.z) < EPS, "même x/z : " + p.position());
				helper.assertTrue(PlayerTransit.lastKindOf(p.getUUID()) == TransitPlan.Kind.SLICE_DOWN, "genre : " + PlayerTransit.lastKindOf(p.getUUID()));
				SpaceCraft.LOGGER.info("[SliceTransitTest] joueur revenu de l'ancien vide : tranche 0, y local {} → tranche {}, y local {} en {} passage(s)",
					String.format(Locale.ROOT, "%.1f", y), slice, String.format(Locale.ROOT, "%.3f", p.getY()), PlayerTransit.transitsOf(p.getUUID()));
				p.level().getServer().getPlayerList().remove(p);
				force(end, feet, false);
				force(nether, feet, false);
			})
			.thenSucceed();
	}
}
