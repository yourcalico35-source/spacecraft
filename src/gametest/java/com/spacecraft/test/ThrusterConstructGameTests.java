package com.spacecraft.test;

import static com.spacecraft.test.DockingTests.CONNECTOR_A;
import static com.spacecraft.test.DockingTests.CONNECTOR_B;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.ThrusterFlames;
import com.spacecraft.combat.ThrusterRules;
import com.spacecraft.combat.WeaponRules;
import com.spacecraft.grid.staticgrid.StaticGrid;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.interact.ShipProtection;
import com.spacecraft.test.ThrusterDamageGameTests.Layout;
import com.spacecraft.test.ThrusterDamageGameTests.Rig;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.GameType;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;
import org.joml.Vector3d;

/**
 * Règles des flammes face à la construction du porteur (THRUSTER_DAMAGE_DESIGN D11, relecture des lots B, bloquant 1) : seul le
 * vaisseau porteur est « soi ». Un vaisseau amarré au porteur, la station où il est amarré et les autres vaisseaux amarrés à cette
 * station font partie de sa construction ({@link Shooter#ofShip} les exclut des armes) mais restent des tiers pour ses flammes :
 * responsabilité du tireur, alliance sans tir ami, protections du monde ({@code PlayerBlockBreakEvents.BEFORE}, simulées par
 * {@link ThrusterEntityDamageGameTests#DENIED}). Amarrages réels ({@link DockingService#lockForTests}) : la construction est celle
 * que résout le jeu. Lot {@code thruster_damage} (gravité des vaisseaux coupée).
 */
public class ThrusterConstructGameTests {
	static final String DAMAGE = ThrusterDamageGameTests.DAMAGE;
	static final UUID OWNER = ThrusterDamageGameTests.OWNER;
	static final String OWNER_NAME = ThrusterDamageGameTests.OWNER_NAME;
	/** Propriétaire des vaisseaux voisins : ni le même joueur ni la même équipe que {@link #OWNER}. */
	static final UUID NEIGHBOUR = UUID.fromString("5e5e5e5e-0000-4000-8000-0000000000f2");
	static final String NEIGHBOUR_NAME = "flame-neighbour";

	/** Refus de casse simulé à la position monde {@code pos} le temps de {@code check}. */
	static boolean denied(BlockPos pos, java.util.function.BooleanSupplier check) {
		ThrusterEntityDamageGameTests.DENIED.add(pos);
		try {
			return check.getAsBoolean();
		} finally {
			ThrusterEntityDamageGameTests.DENIED.remove(pos);
		}
	}

	/**
	 * Vaisseau B amarré au porteur A par connecteurs : le porteur brûle toujours ; B, d'un autre propriétaire, brûle sans protection,
	 * pas dans une zone protégée, pas s'il est au même propriétaire (allié, sans tir ami), pas si le porteur n'a ni propriétaire ni
	 * pilote (tireur non responsable, serveur dédié). Les armes, elles, épargnent toujours la construction.
	 */
	@GameTest(environment = DAMAGE, maxTicks = 40)
	public void dockedShipIsAThirdParty(GameTestHelper helper) {
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(2, 3, 3), DockingTests.simpleA(), DockingTests.simpleB(),
			new Vector3d(0.2, 0.0, 0.0), 0.0);
		ShipEntity carrier = pair.a();
		ShipEntity docked = pair.b();
		carrier.setOwner(OWNER, OWNER_NAME);
		docked.setOwner(NEIGHBOUR, NEIGHBOUR_NAME);
		BlockPos carrierArmor = BlockPos.ZERO;
		BlockPos dockedArmor = new BlockPos(1, 0, 0);
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				try {
					ServerLevel level = helper.getLevel();
					helper.assertValueEqual(DockingTests.docking(helper).lockForTests(carrier, CONNECTOR_A, docked, CONNECTOR_B),
						DockingService.LockResult.LOCKED, "verrouillage");
					Shooter shooter = Shooter.ofShip(carrier, null);
					helper.assertTrue(shooter.excludes(docked), "précondition : le vaisseau amarré est de la construction du porteur");
					helper.assertFalse(WeaponRules.mayDamageShipBlock(level, shooter, docked, dockedArmor), "les armes épargnent la construction");
					helper.assertTrue(ThrusterRules.mayBurnShipBlock(level, shooter, carrier, carrier, carrierArmor), "soi : le porteur brûle");
					helper.assertTrue(ThrusterRules.mayBurnShipBlock(level, shooter, carrier, docked, dockedArmor),
						"vaisseau amarré d'un autre propriétaire, sans protection : brûlé");
					BlockPos dockedWorld = ShipProtection.worldPos(docked, dockedArmor);
					helper.assertFalse(denied(dockedWorld, () -> ThrusterRules.mayBurnShipBlock(level, Shooter.ofShip(carrier, null), carrier, docked,
						dockedArmor)), "vaisseau amarré dans une zone protégée : épargné");
					docked.setOwner(OWNER, OWNER_NAME);
					helper.assertFalse(ThrusterRules.mayBurnShipBlock(level, Shooter.ofShip(carrier, null), carrier, docked, dockedArmor),
						"vaisseau amarré du même propriétaire (allié, sans tir ami) : épargné");
					docked.setOwner(NEIGHBOUR, NEIGHBOUR_NAME);
					carrier.setOwner(null, null);
					Shooter unaccountable = Shooter.ofShip(carrier, null);
					helper.assertTrue(unaccountable.excludes(docked), "précondition : toujours amarré");
					helper.assertTrue(ThrusterRules.mayBurnShipBlock(level, unaccountable, carrier, carrier, carrierArmor),
						"porteur sans propriétaire : il se brûle lui-même");
					helper.assertFalse(ThrusterRules.mayBurnShipBlock(level, unaccountable, carrier, docked, dockedArmor),
						"porteur sans propriétaire ni pilote : le vaisseau amarré est épargné");
				} finally {
					carrier.discard();
					docked.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Porteur amarré à une station (connecteur du monde), un second vaisseau amarré à la même station : la station et ce second vaisseau
	 * sont de la construction du porteur, et ses flammes les traitent en tiers. Station : brûlée sans protection, pas dans une zone
	 * protégée ni si le porteur n'est pas responsable. Second vaisseau : brûlé s'il est à un autre propriétaire sans protection, pas en
	 * zone protégée, pas s'il est allié.
	 */
	@GameTest(environment = DAMAGE, maxTicks = 40)
	public void stationAndItsOtherShipsAreThirdParties(GameTestHelper helper) {
		BlockPos firstConnector = new BlockPos(2, 2, 2);
		BlockPos secondConnector = new BlockPos(2, 2, 4);
		for (int z = 2; z <= 4; z++) {
			helper.setBlock(new BlockPos(1, 2, z), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		helper.setBlock(firstConnector, DockingTests.connector(Direction.EAST));
		helper.setBlock(secondConnector, DockingTests.connector(Direction.EAST));
		BlockPos stationArmor = helper.absolutePos(new BlockPos(1, 2, 3));
		ShipEntity carrier = DockingTests.spawn(helper, DockingTests.simpleB(), firstConnector.east());
		ShipEntity neighbour = DockingTests.spawn(helper, DockingTests.simpleB(), secondConnector.east());
		carrier.setOwner(OWNER, OWNER_NAME);
		neighbour.setOwner(NEIGHBOUR, NEIGHBOUR_NAME);
		BlockPos neighbourArmor = new BlockPos(1, 0, 0);
		helper.startSequence()
			.thenExecuteAfter(5, () -> {
				try {
					ServerLevel level = helper.getLevel();
					DockingService docking = DockingTests.docking(helper);
					helper.assertValueEqual(docking.lockForTests(null, helper.absolutePos(firstConnector), carrier, CONNECTOR_B),
						DockingService.LockResult.LOCKED, "porteur amarré à la station");
					helper.assertValueEqual(docking.lockForTests(null, helper.absolutePos(secondConnector), neighbour, CONNECTOR_B),
						DockingService.LockResult.LOCKED, "voisin amarré à la station");
					StaticGrid grid = StaticGridManager.get(level).gridAt(stationArmor);
					Shooter shooter = Shooter.ofShip(carrier, null);
					helper.assertTrue(grid != null && shooter.ownsGrid(grid), "précondition : la station est de la construction du porteur");
					helper.assertTrue(shooter.excludes(neighbour), "précondition : le voisin amarré à la même station aussi");
					helper.assertFalse(WeaponRules.mayDamageWorldBlock(level, shooter, stationArmor, grid), "les armes épargnent la station");
					helper.assertTrue(ThrusterRules.mayBurnStationBlock(level, shooter, stationArmor), "station sans protection : brûlée");
					helper.assertFalse(denied(stationArmor, () -> ThrusterRules.mayBurnStationBlock(level, Shooter.ofShip(carrier, null), stationArmor)),
						"station dans une zone protégée : épargnée");
					helper.assertTrue(ThrusterRules.mayBurnShipBlock(level, shooter, carrier, neighbour, neighbourArmor),
						"voisin d'un autre propriétaire, sans protection : brûlé");
					BlockPos neighbourWorld = ShipProtection.worldPos(neighbour, neighbourArmor);
					helper.assertFalse(denied(neighbourWorld, () -> ThrusterRules.mayBurnShipBlock(level, Shooter.ofShip(carrier, null), carrier,
						neighbour, neighbourArmor)), "voisin dans une zone protégée : épargné");
					neighbour.setOwner(OWNER, OWNER_NAME);
					helper.assertFalse(ThrusterRules.mayBurnShipBlock(level, Shooter.ofShip(carrier, null), carrier, neighbour, neighbourArmor),
						"voisin du même propriétaire (allié, sans tir ami) : épargné");
					neighbour.setOwner(NEIGHBOUR, NEIGHBOUR_NAME);
					carrier.setOwner(null, null);
					Shooter unaccountable = Shooter.ofShip(carrier, null);
					helper.assertFalse(ThrusterRules.mayBurnStationBlock(level, unaccountable, stationArmor),
						"porteur sans propriétaire ni pilote : la station est épargnée");
					helper.assertFalse(ThrusterRules.mayBurnShipBlock(level, unaccountable, carrier, neighbour, neighbourArmor),
						"porteur sans propriétaire ni pilote : le voisin est épargné");
				} finally {
					carrier.discard();
					neighbour.discard();
				}
			})
			.thenSucceed();
	}

	/**
	 * Relecture finale (important 1) : le porteur n'est « soi » que sans pilote ou piloté par son équipage. Trois bancs, armure légère
	 * du porteur contre la tuyère d'un petit hydrogène à fond, chacun piloté (assis) : par un pilote hors de l'équipage (un opérateur,
	 * seul non-allié admis au poste d'autrui depuis le 2026-12-05, OWNERSHIP §2.6 : un non-allié ordinaire y est refusé), l'armure
	 * reste intacte (le porteur, allié du propriétaire au nom duquel il pilote, est épargné sans tir ami) ; par le propriétaire
	 * lui-même, puis par un coéquipier (équipe vanilla du propriétaire, hors ligne), l'armure brûle.
	 */
	@GameTest(environment = DAMAGE, maxTicks = 160)
	public void foreignPilotSparesTheCarrierAndCrewPilotBurnsIt(GameTestHelper helper) {
		// Un plan par banc : un vaisseau garde le stockage de son plan (intégrités comprises).
		Layout[] layouts = new Layout[3];
		for (int i = 0; i < layouts.length; i++) {
			layouts[i] = new Layout(ModBlocks.HYDROGEN_THRUSTER, 1);
			layouts[i].set(layouts[i].ahead(0), ModBlocks.LIGHT_ARMOR_BLOCK.defaultBlockState());
		}
		Layout layout = layouts[0];
		BlockPos armor = layout.ahead(0);
		Rig foreign = ThrusterDamageGameTests.rig(helper, layouts[0], 0, 1);
		Rig owned = ThrusterDamageGameTests.rig(helper, layouts[1], 3, 1);
		Rig crewed = ThrusterDamageGameTests.rig(helper, layouts[2], 6, 1);
		List<Rig> rigs = List.of(foreign, owned, crewed);
		String tag = UUID.randomUUID().toString().substring(0, 6);
		ServerPlayer stranger = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 1, 7), "flame-stranger-" + tag);
		// Pilote hors de l'équipage : un opérateur (droits de maître du jeu), pas de l'équipe du propriétaire.
		ServerPlayer outsider = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(2, 1, 7), "flame-op-" + tag, true);
		ServerPlayer owner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(4, 1, 7), "flame-captain-" + tag);
		ServerPlayer mate = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(7, 1, 7), "flame-mate-" + tag);
		List<ServerPlayer> players = new ArrayList<>(List.of(stranger, outsider, owner, mate));
		owned.ship.setOwner(owner.getUUID(), owner.getScoreboardName());
		// Propriétaire hors ligne du troisième banc, dans l'équipe du pilote (lue par son nom, Crew#teamOf).
		String crewOwnerName = "flame-crew-owner-" + tag;
		crewed.ship.setOwner(UUID.randomUUID(), crewOwnerName);
		Scoreboard scoreboard = helper.getLevel().getScoreboard();
		PlayerTeam team = scoreboard.addPlayerTeam("flame-crew-" + tag);
		scoreboard.addPlayerToTeam(crewOwnerName, team);
		scoreboard.addPlayerToTeam(mate.getScoreboardName(), team);
		float max = ThrusterDamageGameTests.maxIntegrity(ModBlocks.LIGHT_ARMOR_BLOCK);
		Runnable cleanup = () -> {
			for (Rig rig : rigs) {
				rig.discard();
			}
			for (ServerPlayer player : players) {
				ConstructionTests.remove(helper, player);
			}
			scoreboard.removePlayerTeam(team);
		};
		try {
			helper.assertTrue(foreign.ship.trySeat(stranger, layout.seat) == InteractionResult.FAIL, "le non-allié s'assoit au poste d'autrui");
			// Refusé, il resterait debout près des bancs : retiré tout de suite.
			ConstructionTests.remove(helper, stranger);
			players.remove(stranger);
			helper.assertTrue(foreign.ship.trySeat(outsider, layout.seat) == InteractionResult.SUCCESS, "l'opérateur hors de l'équipage s'assoit");
			helper.assertTrue(owned.ship.trySeat(owner, layout.seat) == InteractionResult.SUCCESS, "le propriétaire s'assoit");
			helper.assertTrue(crewed.ship.trySeat(mate, layout.seat) == InteractionResult.SUCCESS, "le coéquipier s'assoit");
		} catch (RuntimeException | AssertionError e) {
			cleanup.run();
			throw e;
		}
		helper.onEachTick(() -> {
			for (Rig rig : rigs) {
				rig.tick();
			}
		});
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(ThrusterDamageGameTests.integrity(owned.ship, armor) < max
				&& ThrusterDamageGameTests.integrity(crewed.ship, armor) < max && foreign.active >= 20, String.format(Locale.ROOT,
					"armure du propriétaire %.1f, du coéquipier %.1f sur %.0f ; %d ticks de flamme de l'opérateur hors de l'équipage", ThrusterDamageGameTests.integrity(
						owned.ship, armor), ThrusterDamageGameTests.integrity(crewed.ship, armor), max, foreign.active)))
			.thenExecute(() -> {
				try {
					float spared = ThrusterDamageGameTests.integrity(foreign.ship, armor);
					SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[ThrusterDamage] pilotes : opérateur hors de l'équipage %d ticks de flamme, %d évaluations, armure %.1f / %.0f ; "
						+ "propriétaire %.1f ; coéquipier %.1f", foreign.active, ThrusterFlames.shipEvaluations(foreign.ship), spared, max,
						ThrusterDamageGameTests.integrity(owned.ship, armor), ThrusterDamageGameTests.integrity(crewed.ship, armor)));
					for (Rig rig : rigs) {
						rig.assertStill();
					}
					helper.assertTrue(foreign.ship.controllingPilot() == outsider, "l'opérateur hors de l'équipage pilote toujours");
					helper.assertTrue(ThrusterFlames.shipEvaluations(foreign.ship) >= 4L, "flammes de l'opérateur hors de l'équipage évaluées : "
						+ ThrusterFlames.shipEvaluations(foreign.ship));
					helper.assertValueEqual(spared, max, "armure du porteur piloté hors de l'équipage intacte");
					ServerLevel level = helper.getLevel();
					helper.assertFalse(ThrusterRules.mayBurnShipBlock(level, Shooter.ofShip(foreign.ship, outsider), foreign.ship, foreign.ship, armor),
						"règle : porteur piloté hors de l'équipage, tiers allié du propriétaire (sans tir ami)");
					helper.assertTrue(ThrusterRules.mayBurnShipBlock(level, Shooter.ofShip(foreign.ship, null), foreign.ship, foreign.ship, armor),
						"règle : le même porteur sans pilote est soi");
					helper.assertTrue(ThrusterRules.mayBurnShipBlock(level, Shooter.ofShip(crewed.ship, mate), crewed.ship, crewed.ship, armor),
						"règle : porteur piloté par un coéquipier du propriétaire, soi");
				} finally {
					cleanup.run();
				}
			})
			.thenSucceed();
	}
}
