package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.BlastJobs;
import com.spacecraft.combat.CrashBlasts;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.WeaponRules;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.life.GasTankBlockEntity;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.grid.gas.GasType;
import com.spacecraft.grid.construction.ChunkConstructionStore;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.grid.construction.GridDamage;
import com.spacecraft.grid.construction.ItemSink;
import com.spacecraft.grid.construction.PlayerComponentSource;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipSplitter;
import com.spacecraft.ship.collision.ShipImpact;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.ReactorExplosionGameTests.Lane;
import com.spacecraft.test.TestPlayers.Probe;
import com.spacecraft.test.ThrusterDamageGameTests.Layout;
import com.spacecraft.test.ThrusterDamageGameTests.Rig;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;
import org.joml.Vector3d;

/**
 * Serveur multijoueur aux armes coupées (audit de sécurité de la 0.3.0, fiche 53, COLLISION_DAMAGE §2.10) : chocs, flammes et blocs
 * volatils n'abîment plus le vaisseau ni la base d'un joueur qui n'est pas un allié, une flamme ne blesse plus un joueur hors de
 * l'équipage (chocs et explosions : {@link UnarmedPlayersGameTests}). Lot {@code unarmed} : armes {@code OFF}, tir ami au réglage livré, flammes et explosions actives, gravité des vaisseaux
 * coupée ; {@code unarmed_solo} : le même en partie solo, où rien ne change. Les mêmes chocs, armes actives, sont joués par
 * {@link CollisionDamageGameTests} et {@link ThrusterEntityDamageGameTests}.
 *
 * <p>Témoins de chaque dégât : ses propres biens, ceux d'un allié, une épave sans propriétaire, un responsable opérateur.
 */
public class UnarmedServerGameTests {
	private static final String UNARMED = "spacecraft-test:unarmed";
	private static final String UNARMED_SOLO = "spacecraft-test:unarmed_solo";

	/** À qui est le bien heurté, vu du responsable, et s'il est épargné. */
	enum Victim {
		STRANGER(true), OWN(false), ALLY(false), WRECK(false), BY_OPERATOR(false);

		final boolean spared;

		Victim(boolean spared) {
			this.spared = spared;
		}
	}

	/** Responsable et victime connectés, alliés (même équipe) au besoin. */
	record Cast(Probe rammer, Probe victim, Victim kind) {
		static Cast of(GameTestHelper helper, Victim kind) {
			Probe rammer = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(1, 1, 1), TestPlayers.uniqueName("fonce"), kind == Victim.BY_OPERATOR);
			Probe victim = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(6, 1, 6), TestPlayers.uniqueName("cible"), false);
			PlayerTeam team = helper.getLevel().getScoreboard().addPlayerTeam(TestPlayers.uniqueName("eq"));
			if (kind == Victim.ALLY) {
				helper.getLevel().getScoreboard().addPlayerToTeam(rammer.getScoreboardName(), team);
				helper.getLevel().getScoreboard().addPlayerToTeam(victim.getScoreboardName(), team);
			}
			TestCleanups.always(helper, () -> {
				helper.getLevel().getScoreboard().removePlayerTeam(team);
				TestPlayers.disconnect(helper, rammer);
				TestPlayers.disconnect(helper, victim);
			});
			return new Cast(rammer, victim, kind);
		}

		/** Propriétaire du bien heurté (null : épave). */
		Probe owner() {
			return kind == Victim.WRECK ? null : kind == Victim.OWN ? rammer : victim;
		}

		void own(ShipEntity ship) {
			if (owner() != null) {
				ship.setOwner(owner().getUUID(), owner().getScoreboardName());
			}
		}
	}

	static ShipEntity cube(GameTestHelper helper, Block block, BlockPos origin) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(2, 2, 2), block.defaultBlockState());
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		TestCleanups.always(helper, () -> {
			if (!ship.isRemoved()) {
				ship.discard();
			}
		});
		return ship;
	}

	/** Blocs abîmés ou perdus d'un cube de 27 blocs. */
	private static int hits(ShipEntity ship) {
		return ship.isRemoved() ? 27 : ship.getStorage().constructionCount() + 27 - ship.getStorage().blockCount();
	}

	// --- Éperonnage ------------------------------------------------------------------------------------------------------

	private static void ram(GameTestHelper helper, Victim kind, boolean spared) {
		Cast cast = Cast.of(helper, kind);
		ShipEntity rammer = cube(helper, ModBlocks.HEAVY_ARMOR_BLOCK, new BlockPos(2, 12, 2));
		rammer.setOwner(cast.rammer().getUUID(), cast.rammer().getScoreboardName());
		ShipEntity victim = cube(helper, ModBlocks.LIGHT_ARMOR_BLOCK, new BlockPos(2, 17, 2));
		cast.own(victim);
		victim.setVelocity(new Vector3d(0.0, -0.2, 0.0));
		rammer.setVelocity(new Vector3d(0.0, 40.0, 0.0));
		helper.runAfterDelay(20, () -> {
			SpaceCraft.LOGGER.info("[Armes coupées] éperonnage, {} : éperonneur {} bloc(s) touché(s), éperonné {}, vitesse {}", kind, hits(rammer), hits(victim),
				victim.getVelocity());
			helper.assertTrue(hits(rammer) > 0, kind + " : l'éperonneur encaisse son choc");
			helper.assertTrue(spared ? hits(victim) == 0 : hits(victim) > 0, kind + " : " + hits(victim) + " bloc(s) touché(s) chez l'éperonné");
			// Épargné n'est pas traversé : le choc le pousse, l'éperonneur ne le dépasse pas.
			if (spared) {
				helper.assertTrue(victim.getVelocity().y() > 5.0, "l'éperonné est poussé : " + victim.getVelocity());
				helper.assertTrue(rammer.getWorldBounds().minY < victim.getWorldBounds().minY, "l'éperonneur a traversé l'éperonné");
			}
			helper.succeed();
		});
	}

	/** Vaisseau d'un autre joueur éperonné : intact, mais poussé ; l'éperonneur encaisse. */
	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 60)
	public void rammingSparesAStrangersShip(GameTestHelper helper) {
		ram(helper, Victim.STRANGER, true);
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 60)
	public void rammingAnAllyStillHurts(GameTestHelper helper) {
		ram(helper, Victim.ALLY, false);
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 60)
	public void rammingAWreckStillHurts(GameTestHelper helper) {
		ram(helper, Victim.WRECK, false);
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 60)
	public void rammingYourOwnShipStillHurts(GameTestHelper helper) {
		ram(helper, Victim.OWN, false);
	}

	/** Comme pour la règle {@code break_others_property} : un opérateur n'est pas retenu. */
	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 60)
	public void anOperatorIsNotHeldBack(GameTestHelper helper) {
		ram(helper, Victim.BY_OPERATOR, false);
	}

	/** Partie solo : les biens d'un autre propriétaire (invité, ancien propriétaire) gardent leur comportement. */
	@GameTest(environment = UNARMED_SOLO, skyAccess = true, maxTicks = 60)
	public void singleplayerIsUnchanged(GameTestHelper helper) {
		ram(helper, Victim.STRANGER, false);
	}

	/** Choc de synthèse de {@code energy} J à 30 m/s, par en dessous, sur le bloc {@code local} de {@code owner}. */
	private static ShipImpact impact(ShipEntity owner, Vec3 local, double energy, ShipEntity rammer) {
		double approach = 30.0;
		double impulse = 2.0 * energy / (approach - ConstructionSettings.impactSafeSpeed * ConstructionSettings.impactSafeSpeed / approach);
		return new ShipImpact(local, owner.getTransform().toWorld(local), new Vec3(0.0, 1.0, 0.0), impulse, approach, owner,
			rammer == null ? null : rammer.getUUID());
	}

	/**
	 * Suites d'un éperonnage : le vaisseau projeté est épargné quelques secondes par ce qu'il heurte, puis s'abîme de nouveau, même s'il
	 * vole encore sur sa lancée.
	 */
	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 260)
	public void theAftermathOfARammingIsSparedForAWhile(GameTestHelper helper) {
		Cast cast = Cast.of(helper, Victim.STRANGER);
		ServerLevel level = helper.getLevel();
		ShipEntity rammer = cube(helper, ModBlocks.HEAVY_ARMOR_BLOCK, new BlockPos(2, 4, 2));
		ShipEntity victim = cube(helper, ModBlocks.LIGHT_ARMOR_BLOCK, new BlockPos(2, 12, 2));
		rammer.setOwner(cast.rammer().getUUID(), cast.rammer().getScoreboardName());
		cast.own(victim);
		Vec3 bottom = new Vec3(1.5, 0.0, 1.5);
		boolean[] thrown = {false};
		helper.onEachTick(() -> {
			if (thrown[0]) {
				victim.setVelocity(new Vector3d(0.0, 20.0, 0.0));
			}
		});
		// L'éperonneur se juge à sa vitesse du tick d'avant.
		helper.runAfterDelay(1, () -> rammer.setVelocity(new Vector3d(0.0, 30.0, 0.0)));
		helper.runAfterDelay(3, () -> {
			GridDamage.applyImpacts(level, victim, List.of(impact(victim, bottom, 2.0e5, rammer)));
			helper.assertValueEqual(hits(victim), 0, "éperonné");
			rammer.discard();
			thrown[0] = true;
		});
		helper.runAfterDelay(ConstructionSettings.rammingSpareTicks - 10, () -> {
			GridDamage.applyImpacts(level, victim, List.of(impact(victim, bottom, 2.0e5, null)));
			helper.assertValueEqual(hits(victim), 0, "projeté contre un mur juste après");
		});
		helper.runAfterDelay(ConstructionSettings.rammingSpareTicks + 10, () -> {
			helper.assertTrue(!GridDamage.blameOf(level, victim).guards().isEmpty(), "l'éperonneur répond encore des suites");
			GridDamage.applyImpacts(level, victim, List.of(impact(victim, bottom, 2.0e5, null)));
			helper.assertTrue(hits(victim) > 0, "indestructible longtemps après l'éperonnage");
			helper.succeed();
		});
	}

	/** De face à vitesses voisines, personne n'éperonne : un inconnu n'abîme pas plus que la vitesse propre de l'autre, un allié si. */
	private static void headOn(GameTestHelper helper, Victim kind) {
		Cast cast = Cast.of(helper, kind);
		ShipEntity other = cube(helper, ModBlocks.HEAVY_ARMOR_BLOCK, new BlockPos(2, 4, 2));
		ShipEntity victim = cube(helper, ModBlocks.LIGHT_ARMOR_BLOCK, new BlockPos(2, 16, 2));
		other.setOwner(cast.rammer().getUUID(), cast.rammer().getScoreboardName());
		cast.own(victim);
		victim.setVelocity(new Vector3d(0.0, -4.5, 0.0));
		other.setVelocity(new Vector3d(0.0, 5.0, 0.0));
		helper.runAfterDelay(3, () -> {
			GridDamage.applyImpacts(helper.getLevel(), victim, List.of(impact(victim, new Vec3(1.5, 0.0, 1.5), 2.0e5, other)));
			helper.assertTrue(GridDamage.blameOf(helper.getLevel(), victim).guards().isEmpty(), "ce n'est pas un éperonnage");
			helper.assertTrue(kind.spared ? hits(victim) == 0 : hits(victim) > 0, kind + " : " + hits(victim) + " bloc(s) touché(s)");
			helper.succeed();
		});
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 30)
	public void headOnAStrangerAddsNothingToYourSpeed(GameTestHelper helper) {
		headOn(helper, Victim.STRANGER);
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 30)
	public void headOnAnAllyHurtsWithBothSpeeds(GameTestHelper helper) {
		headOn(helper, Victim.ALLY);
	}

	/** Passé ce délai, un réservoir du vaisseau éperonné qui saute dans un crash l'abîme aussi : ses explosions sont à lui. */
	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 300)
	public void anOldRammingIsNoShieldAgainstYourOwnTank(GameTestHelper helper) {
		Cast cast = Cast.of(helper, Victim.STRANGER);
		ServerLevel level = helper.getLevel();
		ShipEntity rammer = cube(helper, ModBlocks.HEAVY_ARMOR_BLOCK, new BlockPos(2, 4, 2));
		ShipEntity victim = cube(helper, ModBlocks.LIGHT_ARMOR_BLOCK, new BlockPos(2, 12, 2));
		BlockPos tank = new BlockPos(1, 0, 1);
		victim.setBlockState(tank, ModBlocks.HYDROGEN_TANK.defaultBlockState());
		rammer.setOwner(cast.rammer().getUUID(), cast.rammer().getScoreboardName());
		cast.own(victim);
		Vec3 bottom = new Vec3(1.5, 0.0, 1.5);
		boolean[] thrown = {false};
		helper.onEachTick(() -> {
			if (thrown[0] && !victim.isRemoved()) {
				victim.setVelocity(new Vector3d(0.0, 20.0, 0.0));
			}
		});
		helper.runAfterDelay(1, () -> rammer.setVelocity(new Vector3d(0.0, 30.0, 0.0)));
		helper.runAfterDelay(3, () -> {
			GridDamage.applyImpacts(level, victim, List.of(impact(victim, bottom, 2.0e5, rammer)));
			rammer.discard();
			thrown[0] = true;
		});
		helper.startSequence()
			.thenIdle(ConstructionSettings.rammingSpareTicks + 10)
			.thenExecute(() -> {
				helper.assertTrue(!GridDamage.blameOf(level, victim).guards().isEmpty(), "l'éperonneur répond encore des suites");
				GasTankBlockEntity hydrogen = (GasTankBlockEntity) victim.blockEntityHost().get(tank);
				hydrogen.setGasAmount(GasType.HYDROGEN, hydrogen.capacity());
				GridDamage.applyImpacts(level, victim, List.of(impact(victim, bottom, 6.5e6, null)));
				helper.assertTrue(victim.getBlockState(tank).isAir(), "le réservoir n'a pas cédé");
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(BlastJobs.idle(level), "explosion en cours"))
			.thenExecute(() -> {
				int lost = victim.isRemoved() ? 27 : 27 - victim.getStorage().blockCount();
				SpaceCraft.LOGGER.info("[Armes coupées] réservoir d'un vaisseau éperonné il y a longtemps : {} bloc(s) perdus", lost);
				helper.assertTrue(lost >= 15, "son propre réservoir ne l'abîme pas : " + lost + " bloc(s) perdus");
			})
			.thenSucceed();
	}

	/** Vaisseau d'un autre amarré au sien : pas de bélier gratuit, le choc qu'il ne prend pas passe au remorqueur, par le connecteur. */
	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 60)
	public void aStrangersShipIsNoFreeRam(GameTestHelper helper) {
		Cast cast = Cast.of(helper, Victim.STRANGER);
		ShipBlockStorage cargoBlocks = DockingTests.simpleA();
		cargoBlocks.setBlockState(new BlockPos(-1, 0, 0), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
		ShipBlockStorage tugBlocks = DockingTests.simpleB();
		Cockpits.put(tugBlocks, new BlockPos(1, 1, 0), Direction.NORTH);
		DockingTests.Pair pair = DockingTests.facingPair(helper, new BlockPos(1, 11, 3), cargoBlocks, tugBlocks, new Vector3d(0.2, 0.0, 0.0), 0.0);
		ShipEntity cargo = pair.a();
		ShipEntity tug = pair.b();
		cast.own(cargo);
		tug.setOwner(cast.rammer().getUUID(), cast.rammer().getScoreboardName());
		TestCleanups.always(helper, () -> {
			cargo.discard();
			tug.discard();
		});
		helper.startSequence()
			.thenIdle(3)
			.thenExecute(() -> helper.assertValueEqual(DockingTests.docking(helper).lockForTests(cargo, DockingTests.CONNECTOR_A, tug,
				DockingTests.CONNECTOR_B), DockingService.LockResult.LOCKED, "verrouillage"))
			.thenWaitUntil(() -> helper.assertTrue(GridDamage.frameOf(tug) == cargo && GridDamage.driverOf(cargo) == tug, "groupe pas encore formé"))
			.thenExecute(() -> {
				int cargoDamage = cargo.getStorage().constructionCount();
				int tugDamage = tug.getStorage().constructionCount();
				int tugBlocksBefore = tug.getStorage().blockCount();
				GridDamage.applyImpacts(helper.getLevel(), cargo, List.of(impact(cargo, new Vec3(0.5, 0.0, 0.5), 2.0e5, null)));
				helper.assertValueEqual(cargo.getStorage().constructionCount(), cargoDamage, "vaisseau d'un autre joueur abîmé");
				helper.assertTrue(tug.isRemoved() || tug.getStorage().constructionCount() > tugDamage || tug.getStorage().blockCount() < tugBlocksBefore,
					"le remorqueur n'a rien pris du choc");
			})
			.thenSucceed();
	}

	/** Fin d'un remorquage : la prise est rendue avec P, ou le remorqueur disparaît. */
	private enum LetGo {
		KEY, TOW_GONE
	}

	/**
	 * Vaisseau garé saisi avec P, lancé, puis lâché : le remorqueur répond de ce qu'il heurte ensuite, comme d'un éperonnage. Celui d'un autre
	 * joueur est épargné quelques secondes ; pris par un allié (verrou à la main, permis par l'équipage), il s'écrase à son compte.
	 */
	private static void letGo(GameTestHelper helper, boolean ally, LetGo end) {
		OwnershipGameTests.Cast cast = GrabTowGameTests.cast(helper);
		// A et C sont du même équipage, B d'un autre.
		Probe tower = ally ? cast.c : cast.b;
		GrabTowGameTests.Grab grab = GrabTowGameTests.setup(helper, cast, () -> GrabTowGameTests.spawn(helper, cast, tower, cast.a, false));
		ServerLevel level = helper.getLevel();
		ShipEntity tow = grab.tow();
		ShipEntity wreck = grab.wreck();
		Vec3 bottom = new Vec3(2.5, 0.0, 2.5);
		int[] damage = {0};
		helper.startSequence()
			.thenExecute(cast.guard(helper, () -> helper.assertValueEqual(tow.trySeat(tower, GrabTowGameTests.TOW_SEAT), InteractionResult.SUCCESS,
				"pilote aux commandes du remorqueur")))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaque pas encore au contact"))
			.thenExecute(() -> GrabTowGameTests.press(tower, tow))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks() && tow.dock().cluster() != null, "vaisseau pas encore saisi"))
			.thenExecute(cast.guard(helper, () -> {
				GrabTowGameTests.assertGrabbed(helper, grab, ally ? DockLink.LockMode.MANUAL : DockLink.LockMode.GRAB);
				tow.dock().cluster().frame().setVelocity(new Vector3d(0.0, 20.0, 0.0));
			}))
			.thenExecuteFor(10, () -> GrabTowGameTests.pilot(tower, tow, new PilotInput(0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F)))
			.thenExecute(cast.guard(helper, () -> {
				helper.assertTrue(GridDamage.driverOf(GridDamage.frameOf(wreck)) == tow, "le remorqueur ne conduit pas");
				helper.assertTrue(GridDamage.blameOf(level, wreck).guards().isEmpty(), "suites posées pendant le remorquage");
				if (end == LetGo.KEY) {
					GrabTowGameTests.pilot(tower, tow, PilotInput.ZERO);
					GrabTowGameTests.press(tower, tow);
				} else {
					tower.stopRiding();
					tow.discard();
				}
			}))
			.thenWaitUntil(() -> helper.assertTrue(!wreck.dock().hasLinks() && wreck.dock().cluster() == null, "vaisseau pas encore lâché"))
			.thenExecute(cast.guard(helper, () -> {
				helper.assertTrue(wreck.getVelocity().length() > 15.0, "vaisseau lâché à l'arrêt : " + wreck.getVelocity());
				List<Shooter> guards = GridDamage.blameOf(level, wreck).guards();
				helper.assertTrue(ally ? guards.isEmpty() : guards.size() == 1 && tower.getUUID().equals(guards.getFirst().owner()),
					"responsables du vaisseau lâché : " + guards.size());
				damage[0] = wreck.getStorage().constructionCount();
				int blocks = wreck.getStorage().blockCount();
				GridDamage.applyImpacts(level, wreck, List.of(impact(wreck, bottom, 2.0e5, null)));
				int hits = wreck.isRemoved() ? blocks : wreck.getStorage().constructionCount() - damage[0] + blocks - wreck.getStorage().blockCount();
				SpaceCraft.LOGGER.info("[Armes coupées] vaisseau lâché en vol, {}, {} : {} bloc(s) touché(s)", ally ? "par un allié" : "par un étranger", end, hits);
				helper.assertTrue(ally ? hits > 0 : hits == 0, "vaisseau lâché en vol : " + hits + " bloc(s) touché(s)");
			}))
			.thenExecuteAfter(ConstructionSettings.rammingSpareTicks + 10, cast.last(helper, () -> {
				if (!ally) {
					int blocks = wreck.getStorage().blockCount();
					GridDamage.applyImpacts(level, wreck, List.of(impact(wreck, bottom, 2.0e5, null)));
					helper.assertTrue(wreck.isRemoved() || wreck.getStorage().constructionCount() > damage[0] || wreck.getStorage().blockCount() < blocks,
						"indestructible longtemps après avoir été lâché");
				}
				tower.stopRiding();
			}))
			.thenSucceed();
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 400)
	public void aStrangersShipThrownByATowIsSpared(GameTestHelper helper) {
		letGo(helper, false, LetGo.KEY);
	}

	/** Se débarrasser du remorqueur ne lave pas du lancer. */
	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 400)
	public void losingTheTowIsLettingGo(GameTestHelper helper) {
		letGo(helper, false, LetGo.TOW_GONE);
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 400)
	public void anAllysTowChangesNothing(GameTestHelper helper) {
		letGo(helper, true, LetGo.KEY);
	}

	/** Morceau coupé d'un vaisseau saisi : lâché par le remorqueur, lui aussi. */
	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 200)
	public void aPieceOfAGrabbedShipIsLetGoToo(GameTestHelper helper) {
		OwnershipGameTests.Cast cast = GrabTowGameTests.cast(helper);
		GrabTowGameTests.Grab grab = GrabTowGameTests.setup(helper, cast, () -> GrabTowGameTests.spawn(helper, cast, cast.b, cast.a, false));
		ShipEntity tow = grab.tow();
		ShipEntity wreck = grab.wreck();
		helper.startSequence()
			.thenExecute(cast.guard(helper, () -> helper.assertValueEqual(tow.trySeat(cast.b, GrabTowGameTests.TOW_SEAT), InteractionResult.SUCCESS,
				"pilote aux commandes du remorqueur")))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaque pas encore au contact"))
			.thenExecute(() -> GrabTowGameTests.press(cast.b, tow))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks() && tow.dock().cluster() != null, "vaisseau pas encore saisi"))
			.thenExecuteFor(5, () -> GrabTowGameTests.pilot(cast.b, tow, new PilotInput(0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F)))
			.thenExecute(cast.guard(helper, () -> {
				helper.assertTrue(GridDamage.driverOf(GridDamage.frameOf(wreck)) == tow, "le remorqueur ne conduit pas");
				// Le coin du pont, avec le poste.
				wreck.setBlockState(new BlockPos(1, 0, 0), Blocks.AIR.defaultBlockState());
				wreck.setBlockState(new BlockPos(0, 0, 1), Blocks.AIR.defaultBlockState());
				ShipSplitter.processNow(wreck);
			}))
			.thenWaitUntil(() -> helper.assertValueEqual(TopologyTests.children(helper, wreck).size(), 1, "morceau détaché"))
			.thenExecute(cast.last(helper, () -> {
				ShipEntity piece = TopologyTests.onlyChild(helper, wreck);
				cast.later(piece, piece::discard);
				List<Shooter> guards = GridDamage.blameOf(helper.getLevel(), piece).guards();
				helper.assertTrue(guards.size() == 1 && cast.b.getUUID().equals(guards.getFirst().owner()), "responsables du morceau : " + guards.size());
				cast.b.stopRiding();
			}))
			.thenSucceed();
	}

	// --- Base --------------------------------------------------------------------------------------------------------------

	/**
	 * Vaisseau lancé à 40 m/s contre une base (plafond d'armure, batterie de son propriétaire dessus) : la base d'un autre joueur, armure
	 * comprise, est intacte et reste un obstacle ; le vaisseau s'écrase, s'arrête et ne reste pas imbriqué. Sa propre base est abîmée.
	 */
	private static void hitBase(GameTestHelper helper, Victim kind, boolean spared) {
		hitBase(helper, kind, spared, 0);
	}

	/** {@code added} : batteries que l'éperonneur a posées sur cette base. */
	private static void hitBase(GameTestHelper helper, Victim kind, boolean spared, int added) {
		Cast cast = Cast.of(helper, kind);
		ServerLevel level = helper.getLevel();
		int y0 = 18;
		BlockPos battery = new BlockPos(0, y0 + 2, 0);
		for (BlockPos pos : BlockPos.betweenClosed(0, y0, 0, 7, y0 + 1, 7)) {
			helper.setBlock(pos.immutable(), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		helper.setBlock(battery, ModBlocks.BATTERY);
		TestCleanups.always(helper, () -> {
			for (BlockPos pos : BlockPos.betweenClosed(0, y0, 0, 7, y0 + 2, 7)) {
				level.setBlock(helper.absolutePos(pos), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
			}
		});
		if (!(level.getBlockEntity(helper.absolutePos(battery)) instanceof SEBlockEntity placed)) {
			throw helper.assertionException("batterie de la base introuvable");
		}
		if (cast.owner() != null) {
			placed.setPlacer(cast.owner().getUUID(), cast.owner().getScoreboardName());
		}
		for (int i = 1; i <= added; i++) {
			BlockPos more = battery.east(i);
			helper.setBlock(more, ModBlocks.BATTERY);
			helper.getBlockEntity(more, SEBlockEntity.class).setPlacer(cast.rammer().getUUID(), cast.rammer().getScoreboardName());
		}
		ShipEntity ship = cube(helper, ModBlocks.HEAVY_ARMOR_BLOCK, new BlockPos(2, 8, 2));
		ship.setOwner(cast.rammer().getUUID(), cast.rammer().getScoreboardName());
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(StaticGridManager.get(level).gridAt(helper.absolutePos(battery)) != null, "base pas encore formée"))
			.thenExecute(() -> ship.setVelocity(new Vector3d(0.0, 40.0, 0.0)))
			.thenExecuteAfter(30, () -> {
				int damaged = 0;
				for (BlockPos pos : BlockPos.betweenClosed(0, y0, 0, 7, y0 + 1, 7)) {
					if (!helper.getBlockState(pos).is(ModBlocks.LIGHT_ARMOR_BLOCK) || ChunkConstructionStore.get(level, helper.absolutePos(pos)) != null) {
						damaged++;
					}
				}
				double bottom = helper.absolutePos(new BlockPos(0, y0, 0)).getY();
				double top = ship.isRemoved() ? Double.NaN : ship.getWorldBounds().maxY;
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Armes coupées] base heurtée à 40 m/s, %s : %d bloc(s) de la base, %d du vaisseau, arrêté à %.3f sous "
					+ "la base", kind, damaged, hits(ship), bottom - top));
				if (spared) {
					helper.assertValueEqual(damaged, 0, kind + " : blocs de la base abîmés");
					helper.assertTrue(hits(ship) > 0, kind + " : le vaisseau encaisse son choc");
					helper.assertTrue(ship.isRemoved() || top < bottom + 0.1, kind + " : vaisseau imbriqué dans la base, de " + (top - bottom));
					helper.assertTrue(ship.isRemoved() || ship.getVelocity().length() < 10.0, kind + " : vaisseau agité : " + ship.getVelocity());
				} else {
					helper.assertTrue(damaged > 0, kind + " : base intacte");
				}
			})
			.thenSucceed();
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 100)
	public void crashingIntoAStrangersBaseSparesIt(GameTestHelper helper) {
		hitBase(helper, Victim.STRANGER, true);
	}

	/** Poser plus de blocs fonctionnels que son propriétaire sur une base ne la rend pas sienne : son armure reste épargnée. */
	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 100)
	public void aMixedBaseIsSparedWhole(GameTestHelper helper) {
		hitBase(helper, Victim.STRANGER, true, 5);
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 100)
	public void crashingIntoYourOwnBaseStillHurts(GameTestHelper helper) {
		hitBase(helper, Victim.OWN, false);
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 100)
	public void crashingIntoAnAllysBaseStillHurts(GameTestHelper helper) {
		hitBase(helper, Victim.ALLY, false);
	}

	// --- Flammes -----------------------------------------------------------------------------------------------------------

	/**
	 * Devant un gros hydrogène à pleine poussée pendant 3 s : un joueur hors de l'équipage n'est pas blessé, un allié l'est ; derrière
	 * eux, la batterie de station d'un autre joueur est intacte et la pierre, elle, chauffe.
	 */
	@GameTest(environment = UNARMED, structure = TopologyTests.WIDE, maxTicks = 200)
	public void flamesSpareStrangers(GameTestHelper helper) {
		Layout layout = new Layout(ModBlocks.LARGE_HYDROGEN_THRUSTER, 1);
		Rig rig = ThrusterDamageGameTests.rig(helper, layout, 2, 2);
		TestCleanups.always(helper, rig::discard);
		Cast cast = Cast.of(helper, Victim.ALLY);
		rig.ship.setOwner(cast.rammer().getUUID(), cast.rammer().getScoreboardName());
		double d = ThrusterEntityDamageGameTests.nearFront(rig);
		Probe stranger = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(1, 1, 7), TestPlayers.uniqueName("inconnu"), false);
		TestCleanups.always(helper, () -> TestPlayers.disconnect(helper, stranger));
		ThrusterEntityDamageGameTests.onAxis(rig, stranger, d);
		ThrusterEntityDamageGameTests.onAxis(rig, cast.victim(), d + 1.0);
		float[] lowest = {20.0F, 20.0F};
		helper.onEachTick(() -> {
			rig.tick();
			List<Probe> players = List.of(stranger, cast.victim());
			for (int i = 0; i < 2; i++) {
				Probe player = players.get(i);
				if (player.isAlive() && !player.isRemoved()) {
					player.getFoodData().setFoodLevel(17);
					player.doTick();
				}
				lowest[i] = Math.min(lowest[i], player.getHealth());
			}
		});
		helper.runAfterDelay(100, () -> {
			SpaceCraft.LOGGER.info("[Armes coupées] flamme, {} ticks : joueur hors équipage {} PV au plus bas, allié {}", rig.active, lowest[0], lowest[1]);
			helper.assertTrue(rig.active > 60, "flamme allumée : " + rig.describe());
			helper.assertTrue(lowest[0] >= 20.0F, "joueur hors de l'équipage brûlé : " + lowest[0] + " PV");
			helper.assertTrue(lowest[1] < 20.0F, "allié dans la flamme indemne");
			helper.succeed();
		});
	}

	/** Flamme sur un bloc de station : celui d'un autre joueur est intact et arrête la flamme, le sien fond. */
	@GameTest(environment = UNARMED, structure = TopologyTests.WIDE, maxTicks = 200)
	public void flamesSpareAStrangersStation(GameTestHelper helper) {
		Layout layout = new Layout(ModBlocks.HYDROGEN_THRUSTER, 1);
		ServerLevel level = helper.getLevel();
		Rig[] rigs = {ThrusterDamageGameTests.rig(helper, layout, 2, 1), ThrusterDamageGameTests.rig(helper, new Layout(ModBlocks.HYDROGEN_THRUSTER, 1), 9, 1)};
		Cast cast = Cast.of(helper, Victim.STRANGER);
		List<BlockPos> targets = new ArrayList<>();
		for (int i = 0; i < 2; i++) {
			Rig rig = rigs[i];
			TestCleanups.always(helper, rig::discard);
			rig.ship.setOwner(cast.rammer().getUUID(), cast.rammer().getScoreboardName());
			BlockPos target = rig.world(rig.layout.ahead(1));
			targets.add(target);
			helper.setBlock(target, ModBlocks.BATTERY);
			if (!(level.getBlockEntity(helper.absolutePos(target)) instanceof SEBlockEntity battery)) {
				throw helper.assertionException("batterie de station introuvable");
			}
			Probe owner = i == 0 ? cast.victim() : cast.rammer();
			battery.setPlacer(owner.getUUID(), owner.getScoreboardName());
		}
		helper.onEachTick(() -> {
			rigs[0].tick();
			rigs[1].tick();
		});
		helper.runAfterDelay(120, () -> {
			helper.assertTrue(rigs[0].active > 60 && rigs[1].active > 60, "flammes allumées : " + rigs[0].describe() + " ; " + rigs[1].describe());
			helper.assertTrue(helper.getBlockState(targets.get(0)).is(ModBlocks.BATTERY)
				&& ChunkConstructionStore.get(level, helper.absolutePos(targets.get(0))) == null, "batterie d'un autre joueur brûlée");
			helper.assertTrue(!helper.getBlockState(targets.get(1)).is(ModBlocks.BATTERY)
				|| ChunkConstructionStore.get(level, helper.absolutePos(targets.get(1))) != null, "sa propre batterie intacte");
			helper.succeed();
		});
	}

	// --- Blocs volatils ------------------------------------------------------------------------------------------------------

	/**
	 * Réacteur allumé démonté à la meuleuse : sur le vaisseau d'un autre joueur, il saute, mais ce vaisseau perd le réacteur et rien d'autre ;
	 * sur le sien, l'explosion l'abîme.
	 */
	@GameTest(environment = UNARMED, maxTicks = 400)
	public void grindingAStrangersReactorSparesTheirShip(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, 2);
		Cast cast = Cast.of(helper, Victim.STRANGER);
		BlockPos reactor = new BlockPos(0, 1, 0);
		ShipEntity[] ships = new ShipEntity[2];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				TestCleanups.always(helper, lane::release);
				for (int i = 0; i < 2; i++) {
					ShipBlockStorage storage = new ShipBlockStorage();
					TopologyTests.box(storage, new BlockPos(-3, 0, -3), new BlockPos(3, 0, 3), ModBlocks.HEAVY_ARMOR_BLOCK.defaultBlockState());
					Footprints.put(storage, ModBlocks.SMALL_REACTOR, reactor, ShapeOrientation.NORTH_UP);
					// Hors de portée l'un de l'autre.
					ShipEntity ship = TopologyTests.spawn(helper, storage, lane.at(0, 24 * i, 0));
					Probe owner = i == 0 ? cast.victim() : cast.rammer();
					ship.setOwner(owner.getUUID(), owner.getScoreboardName());
					ships[i] = ship;
					TestCleanups.always(helper, ship::discard);
				}
			})
			.thenExecuteAfter(2, () -> {
				for (ShipEntity ship : ships) {
					if (!(ship.gridContext().getBlockEntity(reactor) instanceof ReactorBlockEntity entity)) {
						throw helper.assertionException("réacteur introuvable");
					}
					ReactorExplosionGameTests.load(entity, 4);
					helper.assertTrue(CrashBlasts.blastRadius(entity) > 0.0F, "réacteur armé");
					ConstructionService.grind(ship.gridContext(), reactor, new PlayerComponentSource(cast.rammer()), 1.0e6F,
						ItemSink.dropOrGive(ship.gridContext(), reactor, null), Shooter.ofPlayer(cast.rammer()));
					helper.assertTrue(ship.getBlockState(reactor).isAir(), "réacteur démonté");
				}
			})
			.thenIdle(2)
			.thenWaitUntil(() -> helper.assertTrue(ReactorExplosionGameTests.settled(level), "explosion en cours"))
			.thenExecute(() -> {
				SpaceCraft.LOGGER.info("[Armes coupées] réacteur meulé : chez un autre {} bloc(s) abîmé(s), {} restants ; chez soi {}, {}",
					ships[0].getStorage().constructionCount(), ships[0].getStorage().blockCount(),
					ships[1].getStorage().constructionCount(), ships[1].getStorage().blockCount());
				helper.assertTrue(ships[0].getStorage().constructionCount() == 0 && ships[0].getStorage().blockCount() == 49,
					"vaisseau d'un autre joueur soufflé par son réacteur meulé");
				helper.assertTrue(ships[1].isRemoved() || ships[1].getStorage().constructionCount() > 0 || ships[1].getStorage().blockCount() < 49,
					"son propre vaisseau intact");
			})
			.thenSucceed();
	}

	/**
	 * Réservoir d'hydrogène qui saute près de trois vaisseaux : celui d'un autre joueur est intact, une épave et le sien sont abîmés. Un
	 * wagonnet, qui n'a pas de propriétaire, est détruit comme avant.
	 */
	@GameTest(environment = UNARMED, maxTicks = 400)
	public void aTankBlastSparesAStrangersShip(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		Lane lane = Lane.of(helper, 1);
		Cast cast = Cast.of(helper, Victim.STRANGER);
		ShipEntity[] ships = new ShipEntity[4];
		float[] wreck = {0.0F};
		Entity[] cart = new Entity[1];
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lane.ready(), "chunks du couloir pas encore prêts"))
			.thenExecute(() -> {
				TestCleanups.always(helper, lane::release);
				ships[0] = ReactorExplosionGameTests.heavyBlockShip(helper, lane.at(3, 0, 0), cast.victim().getUUID(), cast.victim().getScoreboardName());
				ships[1] = ReactorExplosionGameTests.heavyBlockShip(helper, lane.at(-3, 0, 0), cast.rammer().getUUID(), cast.rammer().getScoreboardName());
				ships[2] = ReactorExplosionGameTests.lightBlockShip(helper, lane.at(0, 0, 3));
				// Le vaisseau responsable : n'importe lequel du joueur, hors de portée.
				ships[3] = ReactorExplosionGameTests.heavyBlockShip(helper, lane.at(0, 14, 0), cast.rammer().getUUID(), cast.rammer().getScoreboardName());
				cart[0] = EntityTypes.MINECART.create(level, EntitySpawnReason.COMMAND);
				cart[0].setNoGravity(true);
				cart[0].setPos(Vec3.atBottomCenterOf(helper.absolutePos(lane.at(0, 0, -2))));
				level.addFreshEntity(cart[0]);
				TestCleanups.always(helper, cart[0]::discard);
			})
			.thenExecuteAfter(2, () -> {
				wreck[0] = ReactorExplosionGameTests.shipIntegrity(ships[2]);
				BlockPos tank = helper.absolutePos(lane.at(0, 0, 0));
				level.setBlock(tank, ModBlocks.HYDROGEN_TANK.defaultBlockState(), Block.UPDATE_ALL);
				if (!(level.getBlockEntity(tank) instanceof GasTankBlockEntity gas)) {
					throw helper.assertionException("réservoir introuvable");
				}
				gas.setGasAmount(GasType.HYDROGEN, gas.capacity());
				ReactorExplosionGameTests.shoot(level, StaticGridManager.get(level).contextAt(tank), tank, Shooter.ofShip(ships[3], null));
				helper.assertTrue(level.getBlockState(tank).isAir(), "réservoir détruit");
			})
			.thenIdle(2)
			.thenWaitUntil(() -> helper.assertTrue(ReactorExplosionGameTests.settled(level), "explosion en cours"))
			.thenExecute(() -> {
				float full = ReactorExplosionGameTests.shipIntegrity(ships[3]);
				SpaceCraft.LOGGER.info("[Armes coupées] réservoir : vaisseau d'autrui {}, le sien {}, épave {} (plein : {})",
					ReactorExplosionGameTests.shipIntegrity(ships[0]), ReactorExplosionGameTests.shipIntegrity(ships[1]),
					ReactorExplosionGameTests.shipIntegrity(ships[2]), full);
				helper.assertTrue(ReactorExplosionGameTests.shipIntegrity(ships[0]) >= full, "vaisseau d'un autre joueur abîmé par le réservoir");
				helper.assertTrue(ReactorExplosionGameTests.shipIntegrity(ships[1]) < full, "son propre vaisseau intact");
				helper.assertTrue(ReactorExplosionGameTests.shipIntegrity(ships[2]) < wreck[0], "épave intacte");
				helper.assertTrue(cart[0].isRemoved(), "wagonnet intact : le README dit qu'il reste destructible");
			})
			.thenSucceed();
	}

	// --- Règle -----------------------------------------------------------------------------------------------------------------

	/** Coût de la règle, posée pour chaque bloc d'une base que touche une explosion ; propriétaires hors ligne, le cas le plus long. */
	@GameTest(environment = UNARMED)
	public void askingForEachBlockOfABaseCostsLittle(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		for (BlockPos pos : BlockPos.betweenClosed(0, 2, 0, 7, 3, 7)) {
			helper.setBlock(pos.immutable(), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		for (int x = 0; x < 8; x++) {
			BlockPos battery = new BlockPos(x, 4, 0);
			helper.setBlock(battery, ModBlocks.BATTERY);
			helper.getBlockEntity(battery, SEBlockEntity.class).setPlacer(UUID.randomUUID(), "absent" + x);
		}
		Shooter shooter = Shooter.natural(level);
		BlockPos armor = helper.absolutePos(new BlockPos(4, 2, 4));
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(StaticGridManager.get(level).gridAt(armor) != null, "base pas encore formée"))
			.thenExecute(() -> {
				long[] rounds = new long[40];
				for (int i = 0; i < rounds.length; i++) {
					long start = System.nanoTime();
					for (int k = 0; k < 500; k++) {
						if (WeaponRules.mayDamageStation(level, shooter, armor)) {
							throw helper.assertionException("base d'un autre joueur non épargnée");
						}
					}
					rounds[i] = (System.nanoTime() - start) / 500;
				}
				Arrays.sort(rounds);
				SpaceCraft.LOGGER.info("[Armes coupées] règle d'un bloc de base : {} ns (médiane), {} ns au pire", rounds[20], rounds[39]);
				helper.assertTrue(rounds[20] < 20_000L, "coût par bloc : " + rounds[20] + " ns");
			})
			.thenSucceed();
	}

	/**
	 * La règle elle-même, propriétaire par propriétaire, pour un vaisseau sans personne aux commandes ; un opérateur, lui, n'est reconnu
	 * qu'aux commandes, comme pour {@code break_others_property}.
	 */
	@GameTest(environment = UNARMED, skyAccess = true)
	public void theRuleFollowsTheOwner(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		for (Victim kind : Victim.values()) {
			Cast cast = Cast.of(helper, kind);
			ShipEntity source = cube(helper, ModBlocks.LIGHT_ARMOR_BLOCK, new BlockPos(2, 12, 2));
			source.setOwner(cast.rammer().getUUID(), cast.rammer().getScoreboardName());
			ShipEntity target = cube(helper, ModBlocks.LIGHT_ARMOR_BLOCK, new BlockPos(2, 20, 2));
			cast.own(target);
			Shooter shooter = Shooter.ofShip(source, kind == Victim.BY_OPERATOR ? cast.rammer() : null);
			helper.assertTrue(WeaponRules.sparesOthers(level), "armes coupées, multijoueur");
			helper.assertValueEqual(WeaponRules.mayDamageShipOfAnyConstruct(level, shooter, target), !kind.spared, kind + " : dégâts permis");
			source.discard();
			target.discard();
		}
		helper.succeed();
	}
}
