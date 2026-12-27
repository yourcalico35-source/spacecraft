package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.combat.Shooter;
import com.spacecraft.combat.WeaponExplosions;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.power.ReactorBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.construction.GridDamage;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModDamageTypes;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.collision.ShipImpact;
import com.spacecraft.ship.collision.ShipImpactListener;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.ReactorExplosionGameTests.Lane;
import com.spacecraft.test.TestPlayers.Probe;
import com.spacecraft.test.UnarmedServerGameTests.Cast;
import com.spacecraft.test.UnarmedServerGameTests.Victim;
import java.util.List;
import java.util.Locale;
import java.util.function.IntSupplier;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Joueurs et armes coupées (COLLISION_DAMAGE §2.8 et §9.1, {@code WeaponRules#sparesPlayer}) : sur un serveur multijoueur, chocs et
 * explosions ne blessent ni ne repoussent un joueur hors de l'équipage du responsable, même PvP permis (il l'est dans tous ces lots). Un
 * allié, le responsable lui-même et les monstres restent blessés, et personne n'échappe à son propre crash en se faisant passer pour la
 * victime d'un autre.
 *
 * <p>Lots {@code unarmed} (armes coupées), {@code unarmed_gravity} (de même, les vaisseaux tombent), {@code unarmed_solo} (partie solo) et
 * {@code armed} (les mêmes règles, armes actives : tout le monde est blessé, comme avant). Les flammes sont jouées par
 * {@link UnarmedServerGameTests}, la coque qui heurte un joueur à pied par {@link PlayerImpactGameTests}.
 */
public class UnarmedPlayersGameTests {
	private static final String UNARMED = "spacecraft-test:unarmed";
	private static final String UNARMED_GRAVITY = "spacecraft-test:unarmed_gravity";
	private static final String UNARMED_SOLO = "spacecraft-test:unarmed_solo";
	private static final String ARMED = "spacecraft-test:armed";
	/** Siège du poste noyé dans un cube de {@link #pod}. */
	private static final BlockPos SEAT = new BlockPos(1, 1, 1);

	/** Cube 3 × 3 × 3 de {@code block} autour d'un poste de pilotage, à {@code pilot}, assis aux commandes. */
	private static ShipEntity pod(GameTestHelper helper, Block block, BlockPos origin, Probe pilot) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(2, 2, 2), block.defaultBlockState());
		Cockpits.replace(storage, SEAT, Direction.NORTH);
		ShipEntity ship = TopologyTests.spawn(helper, storage, origin);
		TestCleanups.always(helper, () -> {
			if (!ship.isRemoved()) {
				ship.discard();
			}
		});
		ship.setOwner(pilot.getUUID(), pilot.getScoreboardName());
		helper.assertTrue(ship.trySeat(pilot, SEAT) == InteractionResult.SUCCESS, pilot.getScoreboardName() + " doit s'asseoir");
		return ship;
	}

	/** Dalle de pierre de deux blocs d'épaisseur au-dessus (ou au-dessous) de la zone, retirée à la fin. */
	private static void slab(GameTestHelper helper, int y) {
		for (BlockPos pos : BlockPos.betweenClosed(0, y, 0, 7, y + 1, 7)) {
			helper.setBlock(pos.immutable(), Blocks.STONE);
		}
		TestCleanups.always(helper, () -> {
			for (BlockPos pos : BlockPos.betweenClosed(0, y, 0, 7, y + 1, 7)) {
				helper.getLevel().setBlock(helper.absolutePos(pos), Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
			}
		});
	}

	/** Blocs abîmés ou perdus par {@code ship} depuis l'appel. */
	private static IntSupplier hullDamage(ShipEntity ship) {
		int damaged = ship.getStorage().constructionCount();
		int blocks = ship.getStorage().blockCount();
		return () -> ship.isRemoved() ? blocks : ship.getStorage().constructionCount() - damaged + blocks - ship.getStorage().blockCount();
	}

	/** Plus grande approche (m/s) de {@code ship} contre le monde depuis l'appel. */
	private static double[] worldSpeed(GameTestHelper helper, ShipEntity ship) {
		double[] fastest = {0.0};
		ShipImpactListener listener = (target, impacts) -> {
			if (target == ship) {
				for (ShipImpact impact : impacts) {
					if (impact.otherShip() == null) {
						fastest[0] = Math.max(fastest[0], impact.approachSpeed());
					}
				}
			}
		};
		ShipImpactListener.register(listener);
		TestCleanups.always(helper, () -> ShipImpactListener.LISTENERS.remove(listener));
		return fastest;
	}

	private static void assertSpared(GameTestHelper helper, Probe player, String what) {
		helper.assertTrue(player.getHealth() >= player.getMaxHealth(), what + " : blessé, " + player.getHealth() + " PV");
	}

	/** Blessé, l'attaquant étant {@code attacker} (null : un accident). */
	private static void assertHurt(GameTestHelper helper, Probe player, Probe attacker, String what) {
		helper.assertTrue(player.getHealth() < player.getMaxHealth() - 1.0F, what + " : indemne, " + player.getHealth() + " PV");
		helper.assertTrue(player.getLastDamageSource() != null && player.getLastDamageSource().is(ModDamageTypes.SHIP_CRASH)
			&& player.getLastDamageSource().getEntity() == attacker, what + " : attaquant " + (player.getLastDamageSource() == null ? "aucun choc"
				: player.getLastDamageSource().getEntity()));
	}

	// --- Occupants d'un vaisseau éperonné ----------------------------------------------------------------------------------

	private static void ramCrew(GameTestHelper helper, Victim kind, boolean hurt) {
		Cast cast = Cast.of(helper, kind);
		ShipEntity rammer = UnarmedServerGameTests.cube(helper, ModBlocks.HEAVY_ARMOR_BLOCK, new BlockPos(2, 12, 2));
		rammer.setOwner(cast.rammer().getUUID(), cast.rammer().getScoreboardName());
		ShipEntity victim = pod(helper, ModBlocks.LIGHT_ARMOR_BLOCK, new BlockPos(2, 17, 2), cast.victim());
		victim.setVelocity(new Vector3d(0.0, -0.2, 0.0));
		rammer.setVelocity(new Vector3d(0.0, 40.0, 0.0));
		helper.runAfterDelay(20, () -> {
			SpaceCraft.LOGGER.info("[Armes coupées] pilote éperonné à 40 m/s, {} : {} PV", kind, cast.victim().getHealth());
			helper.assertTrue(victim.getVelocity().y() > 5.0, "l'éperonné est poussé : " + victim.getVelocity());
			if (hurt) {
				assertHurt(helper, cast.victim(), cast.rammer(), kind + " éperonné");
			} else {
				assertSpared(helper, cast.victim(), kind + " éperonné");
			}
			helper.succeed();
		});
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 60)
	public void rammingSparesAStrangersCrew(GameTestHelper helper) {
		ramCrew(helper, Victim.STRANGER, false);
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 60)
	public void rammingStillHurtsAnAllyAboard(GameTestHelper helper) {
		ramCrew(helper, Victim.ALLY, true);
	}

	@GameTest(environment = ARMED, skyAccess = true, maxTicks = 60)
	public void armedRammingHurtsAStrangersCrew(GameTestHelper helper) {
		ramCrew(helper, Victim.STRANGER, true);
	}

	@GameTest(environment = ARMED, skyAccess = true, maxTicks = 60)
	public void armedRammingHurtsAnAllyAboard(GameTestHelper helper) {
		ramCrew(helper, Victim.ALLY, true);
	}

	@GameTest(environment = UNARMED_SOLO, skyAccess = true, maxTicks = 60)
	public void singleplayerRammingStillHurts(GameTestHelper helper) {
		ramCrew(helper, Victim.STRANGER, true);
	}

	/**
	 * Éperonné, puis projeté contre un plafond de pierre : épargné les deux fois. {@code speed} : ce que faisait son vaisseau, vers
	 * l'éperonneur ; de face, sa vitesse propre ne compte ni contre l'éperonneur, qui fonçait plus vite, ni contre le plafond, où c'est
	 * l'éperonnage qui l'envoie.
	 */
	private static void thrown(GameTestHelper helper, double speed) {
		Cast cast = Cast.of(helper, Victim.STRANGER);
		slab(helper, 27);
		ShipEntity rammer = UnarmedServerGameTests.cube(helper, ModBlocks.HEAVY_ARMOR_BLOCK, new BlockPos(2, 10, 2));
		rammer.setOwner(cast.rammer().getUUID(), cast.rammer().getScoreboardName());
		ShipEntity victim = pod(helper, ModBlocks.LIGHT_ARMOR_BLOCK, new BlockPos(2, 18, 2), cast.victim());
		IntSupplier hull = hullDamage(victim);
		double[] ceiling = worldSpeed(helper, victim);
		helper.onEachTick(() -> {
			if (!rammer.isRemoved() && victim.getVelocity().y() > 10.0) {
				rammer.discard();
			}
		});
		victim.setVelocity(new Vector3d(0.0, -speed, 0.0));
		rammer.setVelocity(new Vector3d(0.0, 40.0, 0.0));
		helper.runAfterDelay(30, () -> {
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Armes coupées] éperonné à %.1f m/s de face, puis projeté contre un mur à %.1f m/s : %.1f PV",
				speed, ceiling[0], cast.victim().getHealth()));
			helper.assertTrue(ceiling[0] > 15.0, "projeté contre le plafond : " + ceiling[0] + " m/s");
			assertSpared(helper, cast.victim(), "éperonné puis projeté");
			helper.assertValueEqual(hull.getAsInt(), 0, "coque de l'éperonné, éperonnage et mur");
			helper.succeed();
		});
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 60)
	public void aStrangersCrewSurvivesBeingThrownIntoAWall(GameTestHelper helper) {
		thrown(helper, 0.2);
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 60)
	public void aHeadOnRamIsNotYourOwnCrash(GameTestHelper helper) {
		thrown(helper, 15.0);
	}

	/**
	 * Un vaisseau en pousse un autre sans jamais le heurter, propulseurs à fond, jusqu'à 22 m/s, puis disparaît : l'élan le porte contre un
	 * plafond de pierre. Poussé par un inconnu, il en est épargné comme d'un éperonnage ; par un allié, ou armes actives, c'est son crash.
	 */
	private static void pushedAway(GameTestHelper helper, Victim kind, boolean hurt) {
		Cast cast = Cast.of(helper, kind);
		slab(helper, 27);
		ShipEntity pusher = UnarmedServerGameTests.cube(helper, ModBlocks.HEAVY_ARMOR_BLOCK, new BlockPos(2, 4, 2));
		pusher.setOwner(cast.rammer().getUUID(), cast.rammer().getScoreboardName());
		ShipEntity ship = pod(helper, ModBlocks.LIGHT_ARMOR_BLOCK, new BlockPos(2, 7, 2), cast.victim());
		IntSupplier hull = hullDamage(ship);
		double[] ceiling = worldSpeed(helper, ship);
		boolean[] rammed = {false};
		ShipImpactListener shocks = (target, impacts) -> rammed[0] |= target == ship && impacts.stream().anyMatch(ShipImpact::betweenShips);
		ShipImpactListener.register(shocks);
		CollisionDamageGameTests.THRUST.put(pusher, new Vector3d(0.0, 20.0 * (pusher.getMass() + ship.getMass()), 0.0));
		TestCleanups.always(helper, () -> {
			ShipImpactListener.LISTENERS.remove(shocks);
			CollisionDamageGameTests.THRUST.remove(pusher);
		});
		int[] guards = {-1};
		helper.onEachTick(() -> {
			if (!pusher.isRemoved() && ship.getVelocity().y() > 22.0) {
				guards[0] = GridDamage.blameOf(helper.getLevel(), ship).guards().size();
				pusher.discard();
			}
		});
		helper.runAfterDelay(45, () -> {
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Armes coupées] poussé doucement (%s), puis plafond à %.1f m/s : %.1f PV, %d bloc(s) touché(s), "
				+ "%d éperonneur(s)", kind, ceiling[0], cast.victim().getHealth(), hull.getAsInt(), guards[0]));
			helper.assertFalse(rammed[0], "la poussée est un choc");
			helper.assertTrue(ceiling[0] > 20.0, "lancé contre le plafond : " + ceiling[0] + " m/s");
			helper.assertValueEqual(guards[0], hurt ? 0 : 1, "responsables de l'élan reçu");
			if (hurt) {
				assertHurt(helper, cast.victim(), null, "poussé puis lâché");
				helper.assertTrue(hull.getAsInt() > 0, "coque intacte");
			} else {
				assertSpared(helper, cast.victim(), "poussé puis lâché");
				helper.assertValueEqual(hull.getAsInt(), 0, "blocs touchés");
			}
			helper.succeed();
		});
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 60)
	public void aGentlePushThatThrowsYouIsARam(GameTestHelper helper) {
		pushedAway(helper, Victim.STRANGER, false);
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 60)
	public void aGentlePushByAnAllyIsYourCrash(GameTestHelper helper) {
		pushedAway(helper, Victim.ALLY, true);
	}

	@GameTest(environment = ARMED, skyAccess = true, maxTicks = 60)
	public void armedGentlePushIsYourCrash(GameTestHelper helper) {
		pushedAway(helper, Victim.STRANGER, true);
	}

	/** Posé trois secondes sur le vaisseau garé d'un inconnu, qui le porte : personne ne l'a lancé. */
	@GameTest(environment = UNARMED_GRAVITY, skyAccess = true, maxTicks = 80)
	public void restingOnAStrangersDeckIsNoPush(GameTestHelper helper) {
		Cast cast = Cast.of(helper, Victim.STRANGER);
		ShipEntity deck = UnarmedServerGameTests.cube(helper, ModBlocks.HEAVY_ARMOR_BLOCK, new BlockPos(2, 4, 2));
		deck.setOwner(cast.rammer().getUUID(), cast.rammer().getScoreboardName());
		deck.setAnchored(true);
		ShipEntity ship = pod(helper, ModBlocks.LIGHT_ARMOR_BLOCK, new BlockPos(2, 8, 2), cast.victim());
		boolean[] blamed = {false};
		helper.onEachTick(() -> blamed[0] |= !GridDamage.blameOf(helper.getLevel(), ship).guards().isEmpty());
		helper.runAfterDelay(65, () -> {
			helper.assertTrue(ship.getWorldBounds().minY - deck.getWorldBounds().maxY < 0.1, "le vaisseau n'est pas posé");
			helper.assertFalse(blamed[0], "le vaisseau garé répond de celui qu'il porte");
			helper.succeed();
		});
	}

	/**
	 * Un vaisseau que personne ne possède en éperonne un autre, son pilote ayant sauté juste avant : c'est encore lui qui en répond, et
	 * l'éperonné est épargné jusqu'au plafond.
	 */
	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 60)
	public void bailingOutOfAWreckDoesNotClearItsPilot(GameTestHelper helper) {
		Cast cast = Cast.of(helper, Victim.STRANGER);
		slab(helper, 27);
		ShipEntity rammer = pod(helper, ModBlocks.HEAVY_ARMOR_BLOCK, new BlockPos(2, 6, 2), cast.rammer());
		rammer.setOwner(null, null);
		ShipEntity victim = pod(helper, ModBlocks.LIGHT_ARMOR_BLOCK, new BlockPos(2, 18, 2), cast.victim());
		double[] ceiling = worldSpeed(helper, victim);
		helper.onEachTick(() -> {
			if (!rammer.isRemoved() && victim.getVelocity().y() > 10.0) {
				rammer.discard();
			}
		});
		helper.runAfterDelay(3, () -> {
			rammer.setVelocity(new Vector3d(0.0, 40.0, 0.0));
			cast.rammer().stopRiding();
			helper.assertTrue(rammer.commander() == null, "le pilote est encore aux commandes");
		});
		helper.runAfterDelay(35, () -> {
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Armes coupées] éperonné par une épave que son pilote vient de quitter, puis plafond à %.1f m/s : "
				+ "%.1f PV", ceiling[0], cast.victim().getHealth()));
			helper.assertTrue(ceiling[0] > 15.0, "projeté contre le plafond : " + ceiling[0] + " m/s");
			assertSpared(helper, cast.victim(), "éperonné par une épave");
			helper.succeed();
		});
	}

	/**
	 * Billard : le vaisseau éperonné en éperonne un autre du même joueur. L'éperonneur d'origine est la garde du second choc : le pilote du
	 * second vaisseau est épargné comme celui du premier.
	 */
	private static void billiard(GameTestHelper helper, boolean hurt) {
		Cast cast = Cast.of(helper, Victim.STRANGER);
		ShipEntity rammer = UnarmedServerGameTests.cube(helper, ModBlocks.HEAVY_ARMOR_BLOCK, new BlockPos(2, 6, 2));
		rammer.setOwner(cast.rammer().getUUID(), cast.rammer().getScoreboardName());
		ShipEntity first = UnarmedServerGameTests.cube(helper, ModBlocks.HEAVY_ARMOR_BLOCK, new BlockPos(2, 11, 2));
		cast.own(first);
		ShipEntity second = pod(helper, ModBlocks.LIGHT_ARMOR_BLOCK, new BlockPos(2, 16, 2), cast.victim());
		first.setVelocity(new Vector3d(0.0, -0.2, 0.0));
		second.setVelocity(new Vector3d(0.0, -0.2, 0.0));
		rammer.setVelocity(new Vector3d(0.0, 70.0, 0.0));
		helper.runAfterDelay(25, () -> {
			SpaceCraft.LOGGER.info("[Armes coupées] ricochet : pilote du second vaisseau {} PV, vitesse {}", cast.victim().getHealth(), second.getVelocity());
			helper.assertTrue(second.getVelocity().y() > 12.0, "le second vaisseau est projeté : " + second.getVelocity());
			helper.assertFalse(GridDamage.blameOf(helper.getLevel(), second).guards().isEmpty(), "l'éperonneur d'origine n'est pas transmis");
			if (hurt) {
				assertHurt(helper, cast.victim(), cast.rammer(), "ricochet");
			} else {
				assertSpared(helper, cast.victim(), "ricochet");
			}
			helper.succeed();
		});
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 60)
	public void aRicochetSparesTheSecondCrewToo(GameTestHelper helper) {
		billiard(helper, false);
	}

	@GameTest(environment = ARMED, skyAccess = true, maxTicks = 60)
	public void armedRicochetHurtsTheSecondCrew(GameTestHelper helper) {
		billiard(helper, true);
	}

	// --- Son propre crash --------------------------------------------------------------------------------------------------

	/** Foncer dans le vaisseau garé d'un autre : le pilote qui fonce est blessé, un accident ; celui du vaisseau garé, non. */
	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 60)
	public void rammingAParkedShipIsYourOwnCrash(GameTestHelper helper) {
		Cast cast = Cast.of(helper, Victim.STRANGER);
		ShipEntity ship = pod(helper, ModBlocks.LIGHT_ARMOR_BLOCK, new BlockPos(2, 8, 2), cast.rammer());
		ShipEntity parked = pod(helper, ModBlocks.HEAVY_ARMOR_BLOCK, new BlockPos(2, 17, 2), cast.victim());
		parked.setAnchored(true);
		ship.setVelocity(new Vector3d(0.0, 30.0, 0.0));
		helper.runAfterDelay(20, () -> {
			SpaceCraft.LOGGER.info("[Armes coupées] fonce à 30 m/s dans un vaisseau garé : {} PV, pilote du vaisseau garé {} PV", cast.rammer().getHealth(),
				cast.victim().getHealth());
			assertHurt(helper, cast.rammer(), null, "celui qui fonce");
			assertSpared(helper, cast.victim(), "pilote du vaisseau garé");
			helper.succeed();
		});
	}

	/**
	 * De face, l'éperonneur un peu moins rapide que la victime ({@code own} m/s contre {@code own} + 0,5) : il n'éperonne pas, mais sa vitesse
	 * double le choc. La victime n'en garde que la sienne.
	 */
	private static void headOn(GameTestHelper helper, double own, boolean hurt) {
		Cast cast = Cast.of(helper, Victim.STRANGER);
		ShipEntity other = UnarmedServerGameTests.cube(helper, ModBlocks.HEAVY_ARMOR_BLOCK, new BlockPos(2, 10, 2));
		other.setOwner(cast.rammer().getUUID(), cast.rammer().getScoreboardName());
		ShipEntity ship = pod(helper, ModBlocks.LIGHT_ARMOR_BLOCK, new BlockPos(2, 18, 2), cast.victim());
		ship.setVelocity(new Vector3d(0.0, -own, 0.0));
		other.setVelocity(new Vector3d(0.0, own + 0.5, 0.0));
		helper.runAfterDelay(20, () -> {
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Armes coupées] de face à %.1f m/s chacun : %.1f PV, vitesse %.1f m/s", own, cast.victim().getHealth(),
				ship.getVelocity().y()));
			helper.assertTrue(ship.getVelocity().y() > 0.0, "le choc le renvoie : " + ship.getVelocity());
			if (hurt) {
				assertHurt(helper, cast.victim(), null, "de face");
			} else {
				assertSpared(helper, cast.victim(), "de face");
			}
			helper.succeed();
		});
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 60)
	public void headOnYouOnlyPayForYourOwnSpeed(GameTestHelper helper) {
		headOn(helper, 10.0, false);
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 60)
	public void headOnYourOwnSpeedStillHurts(GameTestHelper helper) {
		headOn(helper, 20.0, true);
	}

	/**
	 * Le même choc, donné tout entier en un tick : 10 m/s contre 8, l'autre n'éperonne personne. La victime change de vitesse de 18 m/s, assez
	 * pour la blesser ; de la sienne seule, non.
	 */
	private static void struckHeadOn(GameTestHelper helper, Victim kind, boolean hurt) {
		Cast cast = Cast.of(helper, kind);
		ShipEntity other = UnarmedServerGameTests.cube(helper, ModBlocks.HEAVY_ARMOR_BLOCK, new BlockPos(2, 4, 2));
		other.setOwner(cast.rammer().getUUID(), cast.rammer().getScoreboardName());
		ShipEntity ship = pod(helper, ModBlocks.LIGHT_ARMOR_BLOCK, new BlockPos(2, 18, 2), cast.victim());
		ship.setVelocity(new Vector3d(0.0, -10.0, 0.0));
		other.setVelocity(new Vector3d(0.0, 8.0, 0.0));
		helper.runAfterDelay(3, () -> {
			Vec3 local = new Vec3(1.5, 0.0, 1.5);
			List<ShipImpact> impacts = List.of(new ShipImpact(local, ship.getTransform().toWorld(local), new Vec3(0.0, 1.0, 0.0),
				18.0 * ship.getMass(), 18.0, ship, other.getUUID()));
			// Comme la physique les donne : les occupants sont jugés à la fin du tick, avec la coque.
			ShipImpactListener.LISTENERS.forEach(listener -> listener.onImpacts(ship, impacts));
		});
		helper.runAfterDelay(5, () -> {
			helper.assertTrue(GridDamage.blameOf(helper.getLevel(), ship).guards().isEmpty(), "ce n'est pas un éperonnage");
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Armes coupées] de face, 10 m/s contre 8, %s : %.1f PV", kind, cast.victim().getHealth()));
			if (hurt) {
				assertHurt(helper, cast.victim(), null, "de face");
			} else {
				assertSpared(helper, cast.victim(), "de face");
			}
			helper.succeed();
		});
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 30)
	public void headOnAStrangerAddsNothingForThePilot(GameTestHelper helper) {
		struckHeadOn(helper, Victim.STRANGER, false);
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 30)
	public void headOnAnAllyHurtsThePilotWithBothSpeeds(GameTestHelper helper) {
		struckHeadOn(helper, Victim.ALLY, true);
	}

	@GameTest(environment = ARMED, skyAccess = true, maxTicks = 30)
	public void armedHeadOnHurtsWithBothSpeeds(GameTestHelper helper) {
		struckHeadOn(helper, Victim.STRANGER, true);
	}

	/**
	 * Le vaisseau d'un complice pousse doucement par derrière celui qui file vers un mur, et le suit jusqu'au bout : les suites de
	 * l'éperonnage courent, mais la vitesse était la sienne. Il est blessé, par accident, et sa coque s'abîme.
	 */
	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 60)
	public void aNudgeDoesNotExcuseYourCrash(GameTestHelper helper) {
		Cast cast = Cast.of(helper, Victim.STRANGER);
		slab(helper, 27);
		ShipEntity accomplice = UnarmedServerGameTests.cube(helper, ModBlocks.LIGHT_ARMOR_BLOCK, new BlockPos(2, 2, 2));
		accomplice.setOwner(cast.rammer().getUUID(), cast.rammer().getScoreboardName());
		ShipEntity ship = pod(helper, ModBlocks.HEAVY_ARMOR_BLOCK, new BlockPos(2, 6, 2), cast.victim());
		IntSupplier hull = hullDamage(ship);
		double[] ceiling = worldSpeed(helper, ship);
		boolean[] nudged = {false};
		helper.onEachTick(() -> nudged[0] |= ceiling[0] == 0.0 && !GridDamage.blameOf(helper.getLevel(), ship).guards().isEmpty());
		ship.setVelocity(new Vector3d(0.0, 28.0, 0.0));
		accomplice.setVelocity(new Vector3d(0.0, 34.0, 0.0));
		helper.runAfterDelay(30, () -> {
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Armes coupées] poussé par un complice puis mur à %.1f m/s : %.1f PV", ceiling[0],
				cast.victim().getHealth()));
			helper.assertTrue(nudged[0], "le complice ne l'a pas touché avant le mur");
			helper.assertTrue(ceiling[0] > 25.0, "il s'écrase contre le mur : " + ceiling[0] + " m/s");
			assertHurt(helper, cast.victim(), null, "poussé par un complice");
			helper.assertTrue(hull.getAsInt() > 0, "le complice rend la coque indestructible");
			helper.succeed();
		});
	}

	/** Vaisseau heurté d'en haut à {@code speed} m/s, qui tombe ensuite de 30 blocs. */
	private static void fall(GameTestHelper helper, double speed, boolean hurt) {
		Cast cast = Cast.of(helper, Victim.STRANGER);
		slab(helper, 1);
		ShipEntity ship = pod(helper, ModBlocks.LIGHT_ARMOR_BLOCK, new BlockPos(2, 34, 2), cast.victim());
		ShipEntity other = UnarmedServerGameTests.cube(helper, ModBlocks.HEAVY_ARMOR_BLOCK, new BlockPos(2, 38, 2));
		other.setOwner(cast.rammer().getUUID(), cast.rammer().getScoreboardName());
		double[] ground = worldSpeed(helper, ship);
		boolean[] struck = {false};
		int[] since = {0};
		helper.onEachTick(() -> {
			struck[0] |= !GridDamage.blameOf(helper.getLevel(), ship).guards().isEmpty();
			if (struck[0] && ++since[0] == 4) {
				other.discard();
			}
		});
		other.setVelocity(new Vector3d(0.0, -speed, 0.0));
		// Au sol vers le tick 50 ; la source du dernier dégât s'oublie au bout de 2 s.
		helper.runAfterDelay(75, () -> {
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Armes coupées] heurté d'en haut à %.1f m/s, puis sol à %.1f m/s : %.1f PV", speed, ground[0],
				cast.victim().getHealth()));
			helper.assertTrue(struck[0], "le vaisseau n'a pas été heurté");
			helper.assertTrue(ground[0] > 18.0, "il s'écrase au sol : " + ground[0] + " m/s");
			if (hurt) {
				assertHurt(helper, cast.victim(), null, "à peine heurté puis tombé");
			} else {
				assertSpared(helper, cast.victim(), "abattu puis tombé");
			}
			helper.succeed();
		});
	}

	/** Abattu par un vrai choc : la chute en est la suite, il est épargné jusqu'au sol. */
	@GameTest(environment = UNARMED_GRAVITY, skyAccess = true, maxTicks = 120)
	public void aFallCausedByARamIsExcused(GameTestHelper helper) {
		fall(helper, 12.0, false);
	}

	/** À peine touché : la chute est la sienne. */
	@GameTest(environment = UNARMED_GRAVITY, skyAccess = true, maxTicks = 120)
	public void aFallAfterANudgeIsYours(GameTestHelper helper) {
		fall(helper, 2.5, true);
	}

	// --- Groupe conduit par un autre -----------------------------------------------------------------------------------------

	/** Fin du remorquage : le groupe s'écrase avec son remorqueur, ou celui-ci disparaît et le vaisseau saisi continue sur sa lancée. */
	private enum End {
		TOGETHER, LET_GO
	}

	/**
	 * Vaisseau saisi avec P, son propriétaire à bord, et lancé à 20 m/s contre un plafond de pierre par un inconnu ou par un allié
	 * ({@code ally} : verrou à la main, permis par l'équipage). Le remorqueur en répond tant qu'il le mène, puis comme d'un éperonnage une
	 * fois qu'il l'a lâché ; son pilote, lui, est blessé par son propre accident. Lâché par un allié, ou armes actives, le vaisseau s'écrase
	 * à son compte.
	 */
	private static void towedInto(GameTestHelper helper, boolean ally, End end, boolean hurt) {
		towedInto(helper, ally, end, hurt, !ally);
	}

	/** {@code blamed} : la blessure du propriétaire est imputée au pilote du remorqueur. */
	private static void towedInto(GameTestHelper helper, boolean ally, End end, boolean hurt, boolean blamed) {
		OwnershipGameTests.Cast cast = GrabTowGameTests.cast(helper);
		// A et C sont du même équipage, B d'un autre.
		Probe tower = ally ? cast.c : cast.b;
		GrabTowGameTests.Grab grab = GrabTowGameTests.setup(helper, cast, () -> GrabTowGameTests.spawn(helper, cast, tower, cast.a, false));
		ServerLevel level = helper.getLevel();
		ShipEntity tow = grab.tow();
		ShipEntity wreck = grab.wreck();
		double[] ceiling = {0.0};
		ShipImpactListener listener = (target, impacts) -> {
			if (target == wreck || target == tow) {
				for (ShipImpact impact : impacts) {
					if (impact.otherShip() == null) {
						ceiling[0] = Math.max(ceiling[0], impact.approachSpeed());
					}
				}
			}
		};
		Runnable command = () -> {
			if (!tow.isRemoved()) {
				GrabTowGameTests.pilot(tower, tow, new PilotInput(0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F));
			}
		};
		helper.startSequence()
			.thenExecute(cast.guard(helper, () -> helper.assertValueEqual(tow.trySeat(tower, GrabTowGameTests.TOW_SEAT), InteractionResult.SUCCESS,
				"pilote aux commandes du remorqueur")))
			.thenWaitUntil(() -> helper.assertTrue(GrabTowGameTests.ready(tow), "plaque pas encore au contact"))
			.thenExecute(() -> GrabTowGameTests.press(tower, tow))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks() && tow.dock().cluster() != null, "vaisseau pas encore saisi"))
			.thenExecute(cast.guard(helper, () -> {
				helper.assertValueEqual(wreck.trySeat(cast.a, GrabTowGameTests.WRECK_SEAT), InteractionResult.SUCCESS, "propriétaire à bord");
				tow.dock().cluster().frame().setVelocity(new Vector3d(0.0, 20.0, 0.0));
			}))
			.thenExecuteFor(5, command)
			.thenExecute(cast.guard(helper, () -> {
				helper.assertTrue(GridDamage.driverOf(GridDamage.frameOf(wreck)) == tow, "le remorqueur ne conduit pas");
				if (end == End.LET_GO) {
					tower.stopRiding();
					tow.discard();
				}
			}))
			.thenWaitUntil(() -> helper.assertTrue(end == End.TOGETHER || !wreck.dock().hasLinks() && wreck.dock().cluster() == null,
				"vaisseau pas encore lâché"))
			.thenExecute(cast.guard(helper, () -> {
				helper.assertTrue(GridDamage.frameOf(wreck).getVelocity().y() > 15.0, "vaisseau à l'arrêt : " + wreck.getVelocity());
				double top = tow.isRemoved() ? wreck.getWorldBounds().maxY : Math.max(wreck.getWorldBounds().maxY, tow.getWorldBounds().maxY);
				Vec3 center = wreck.getWorldBounds().getCenter();
				BlockPos above = BlockPos.containing(center.x, top + 5.0, center.z);
				for (BlockPos pos : BlockPos.betweenClosed(above.offset(-4, 0, -4), above.offset(4, 1, 4))) {
					level.setBlock(pos, Blocks.STONE.defaultBlockState(), Block.UPDATE_CLIENTS);
				}
				ShipImpactListener.register(listener);
				TestCleanups.always(helper, () -> {
					ShipImpactListener.LISTENERS.remove(listener);
					for (BlockPos pos : BlockPos.betweenClosed(above.offset(-4, 0, -4), above.offset(4, 1, 4))) {
						level.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
					}
				});
			}))
			.thenExecuteFor(15, command)
			.thenExecute(cast.last(helper, () -> {
				String who = (ally ? "allié" : "inconnu") + ", " + end;
				SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Armes coupées] remorqué par un %s, mur à %.1f m/s : propriétaire à bord %.1f PV, pilote du "
					+ "remorqueur %.1f PV", who, ceiling[0], cast.a.getHealth(), tower.getHealth()));
				helper.assertTrue(ceiling[0] > 15.0, "le vaisseau s'écrase : " + ceiling[0] + " m/s");
				if (hurt) {
					assertHurt(helper, cast.a, blamed ? tower : null, who);
				} else {
					assertSpared(helper, cast.a, who);
				}
				if (end == End.TOGETHER) {
					assertHurt(helper, tower, null, "celui qui conduit");
				}
				cast.a.stopRiding();
				tower.stopRiding();
			}))
			.thenSucceed();
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 200)
	public void aTowedStrangerIsSpared(GameTestHelper helper) {
		towedInto(helper, false, End.TOGETHER, false);
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 200)
	public void aTowedAllyIsStillHurt(GameTestHelper helper) {
		towedInto(helper, true, End.TOGETHER, true);
	}

	@GameTest(environment = ARMED, skyAccess = true, maxTicks = 200)
	public void armedTowHurtsAStranger(GameTestHelper helper) {
		towedInto(helper, false, End.TOGETHER, true);
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 200)
	public void theOwnerAboardAThrownShipIsSpared(GameTestHelper helper) {
		towedInto(helper, false, End.LET_GO, false);
	}

	@GameTest(environment = UNARMED, skyAccess = true, maxTicks = 200)
	public void theOwnerAboardAShipThrownByAnAllyIsHurt(GameTestHelper helper) {
		towedInto(helper, true, End.LET_GO, true);
	}

	/** Armes actives, lâcher un vaisseau saisi reste ce qu'il était : ni suites, ni responsable, le propriétaire se blesse seul. */
	@GameTest(environment = ARMED, skyAccess = true, maxTicks = 200)
	public void armedThrowIsStillTheOwnersCrash(GameTestHelper helper) {
		towedInto(helper, false, End.LET_GO, true, false);
	}

	// --- Explosions --------------------------------------------------------------------------------------------------------

	/** Joueur à {@link ReactorExplosionGameTests#VICTIM_DISTANCE} blocs du centre, dans la direction {@code side}. */
	private static Probe near(GameTestHelper helper, Probe player, Vec3 center, Direction side) {
		Vec3 at = center.add(Vec3.atLowerCornerOf(side.getUnitVec3i()).scale(ReactorExplosionGameTests.VICTIM_DISTANCE));
		player.snapTo(at.x, at.y - 0.9, at.z, 0.0F, 0.0F);
		player.setDeltaMovement(Vec3.ZERO);
		return player;
	}

	private static Probe bystander(GameTestHelper helper, String name) {
		Probe player = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(1, 1, 7), TestPlayers.uniqueName(name), false);
		TestCleanups.always(helper, () -> TestPlayers.disconnect(helper, player));
		return player;
	}

	private static void assertBlast(GameTestHelper helper, LivingEntity entity, boolean hurt, String what) {
		double pushed = entity.getDeltaMovement().length();
		SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Armes coupées] explosion, %s : %.1f PV, poussée %.3f", what, entity.getHealth(), pushed));
		if (hurt) {
			helper.assertTrue(entity.getHealth() < entity.getMaxHealth() && pushed > 1.0e-3, what + " : indemne (" + entity.getHealth()
				+ " PV, poussée " + pushed + ")");
		} else {
			helper.assertTrue(entity.getHealth() >= entity.getMaxHealth(), what + " : blessé, " + entity.getHealth() + " PV");
			helper.assertTrue(pushed < 1.0e-3, what + " : repoussé de " + pushed);
		}
	}

	/**
	 * Trois réacteurs de station de 10 lingots. Le premier saute par un joueur : lui, son allié et un monstre sont blessés et repoussés, un
	 * inconnu ({@code strangers}) non. Le deuxième, posé par un joueur, saute sans auteur : son poseur est blessé, un inconnu non. Le
	 * troisième n'est à personne et saute sans auteur : règle vanilla, un joueur est blessé.
	 */
	private static void reactors(GameTestHelper helper, int laneIndex, boolean strangers) {
		ServerLevel level = helper.getLevel();
		Lane[] lanes = {Lane.of(helper, laneIndex), Lane.of(helper, laneIndex + 1), Lane.of(helper, laneIndex + 2)};
		Cast cast = Cast.of(helper, Victim.ALLY);
		Probe stranger = bystander(helper, "inconnu");
		Probe placer = bystander(helper, "poseur");
		Probe passer = bystander(helper, "passant");
		Probe unlucky = bystander(helper, "malchance");
		LivingEntity[] husk = {null};
		helper.startSequence()
			.thenWaitUntil(() -> helper.assertTrue(lanes[0].ready() && lanes[1].ready() && lanes[2].ready(), "chunks des couloirs pas encore prêts"))
			.thenExecute(() -> {
				BlockPos[] mains = new BlockPos[3];
				Vec3[] centers = new Vec3[3];
				for (int i = 0; i < 3; i++) {
					TestCleanups.always(helper, lanes[i]::release);
					mains[i] = Footprints.mainAt(ModBlocks.SMALL_REACTOR, lanes[i].at(0, 0, 0), ShapeOrientation.NORTH_UP);
					centers[i] = ReactorExplosionGameTests.boxCenter(helper, ModBlocks.SMALL_REACTOR, mains[i], ShapeOrientation.NORTH_UP);
					ReactorBlockEntity reactor = ReactorExplosionGameTests.stationReactor(helper, ModBlocks.SMALL_REACTOR, mains[i], ShapeOrientation.NORTH_UP, 10);
					if (i == 1) {
						reactor.setPlacer(placer.getUUID(), placer.getScoreboardName());
					}
				}
				near(helper, stranger, centers[0], Direction.EAST);
				near(helper, cast.victim(), centers[0], Direction.WEST);
				near(helper, cast.rammer(), centers[0], Direction.SOUTH);
				near(helper, placer, centers[1], Direction.EAST);
				near(helper, passer, centers[1], Direction.WEST);
				near(helper, unlucky, centers[2], Direction.EAST);
				husk[0] = helper.spawnWithNoFreeWill(EntityTypes.HUSK, Vec3.ZERO);
				husk[0].setNoGravity(true);
				husk[0].snapTo(centers[0].x, centers[0].y - 0.9, centers[0].z - ReactorExplosionGameTests.VICTIM_DISTANCE, 0.0F, 0.0F);
				TestCleanups.always(helper, husk[0]::discard);
				ReactorExplosionGameTests.shootStation(helper, mains[0], Shooter.ofPlayer(cast.rammer()));
				ReactorExplosionGameTests.shootStation(helper, mains[1], Shooter.natural(level));
				ReactorExplosionGameTests.shootStation(helper, mains[2], Shooter.natural(level));
			})
			.thenIdle(1)
			.thenWaitUntil(() -> helper.assertTrue(ReactorExplosionGameTests.settled(level), "explosions en cours"))
			.thenExecute(() -> {
				assertBlast(helper, stranger, strangers, "inconnu");
				assertBlast(helper, cast.victim(), true, "allié");
				assertBlast(helper, cast.rammer(), true, "responsable");
				helper.assertTrue(husk[0].getHealth() < husk[0].getMaxHealth(), "monstre indemne");
				assertBlast(helper, placer, true, "poseur du réacteur");
				assertBlast(helper, passer, strangers, "passant");
				assertBlast(helper, unlucky, true, "réacteur à personne");
			})
			.thenSucceed();
	}

	@GameTest(environment = UNARMED, maxTicks = 400)
	public void reactorBlastsSpareStrangers(GameTestHelper helper) {
		reactors(helper, 5, false);
	}

	@GameTest(environment = ARMED, maxTicks = 400)
	public void armedReactorBlastsHurtStrangers(GameTestHelper helper) {
		reactors(helper, 5, true);
	}

	/** Missile encore en vol quand les armes sont coupées : son explosion ne blesse ni ne repousse un inconnu ; un allié, si. */
	private static void missile(GameTestHelper helper, boolean strangers) {
		Cast cast = Cast.of(helper, Victim.ALLY);
		Probe stranger = bystander(helper, "inconnu");
		Vec3 center = helper.absoluteVec(new Vec3(4.0, 5.0, 4.0));
		stranger.snapTo(center.x + 1.5, center.y - 0.9, center.z, 0.0F, 0.0F);
		cast.victim().snapTo(center.x - 1.5, center.y - 0.9, center.z, 0.0F, 0.0F);
		cast.rammer().snapTo(center.x, center.y + 30.0, center.z, 0.0F, 0.0F);
		stranger.setDeltaMovement(Vec3.ZERO);
		cast.victim().setDeltaMovement(Vec3.ZERO);
		WeaponExplosions.explode(helper.getLevel(), null, center, BlockDefinitions.MISSILE, Shooter.ofPlayer(cast.rammer()));
		assertBlast(helper, stranger, strangers, "inconnu près du missile");
		assertBlast(helper, cast.victim(), true, "allié près du missile");
		helper.succeed();
	}

	@GameTest(environment = UNARMED, maxTicks = 20)
	public void aMissileInFlightSparesStrangers(GameTestHelper helper) {
		missile(helper, false);
	}

	@GameTest(environment = ARMED, maxTicks = 20)
	public void anArmedMissileHurtsStrangers(GameTestHelper helper) {
		missile(helper, true);
	}
}
