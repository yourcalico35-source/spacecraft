package com.spacecraft.test;

import com.spacecraft.SpaceCraft;
import com.spacecraft.network.payload.ShipLocalMovePayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitSettings;
import com.spacecraft.survival.SuitState;
import com.spacecraft.survival.drift.DriftGuard;
import com.spacecraft.test.TestPlayers.Probe;
import java.util.Locale;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.entity.vehicle.minecart.AbstractMinecart;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;
import org.jspecify.annotations.Nullable;

/**
 * Élan en apesanteur (P5_DESIGN §15, R2), client <b>modifié</b> : il prend à chaque tick tout ce que le serveur lui passe, et refait autant
 * de fois qu'il le peut ce qui rend une marge (attache refusée, siège, perle, frôlement d'une coque, silence). Chaque marge doit avoir une
 * vitesse d'arrivée : la vitesse atteinte reste sous une borne écrite, quel que soit le nombre d'essais. Les joueurs honnêtes de ces mêmes
 * situations sont dans {@link DriftGuardGameTests} et {@link DriftLatencyGameTests}.
 */
public class DriftHostileGameTests {
	private static final String ZERO_G = "spacecraft-test:impact_zero_g";
	/** Le même lot, seul : aucun test voisin n'y coupe le contrôle ni n'y fait passer un vaisseau. */
	private static final String ZERO_G_ALONE = "spacecraft-test:drift_hostile";
	private static final Vec3 UP = new Vec3(0.0, 1.0, 0.0);
	/** Durée d'un essai (ticks) : 10 s. */
	private static final int TICKS = 200;
	/** Gains essayés tour à tour (blocs/tick). */
	private static final double[] GAINS = {1.0, 0.65, 0.5, 0.35, 0.2, 0.1, 0.05};
	/** Arrondis des paquets, sur la durée d'un essai. */
	private static final double ROUNDING = 0.05;

	/** Client modifié : il garde pour lui les repères du serveur et n'envoie que ce qui l'arrange. */
	private static final class Hostile {
		final GameTestHelper helper;
		final Probe player;
		/** Vitesse du dernier déplacement accepté. */
		Vec3 velocity = Vec3.ZERO;
		/** Plus grande vitesse que le serveur lui a laissé garder : celle à laquelle il dérive ensuite sans fin. */
		double fastest;
		/** Téléportation reçue et pas encore confirmée, ou −1. */
		int pending = -1;
		/** Refusé au tick d'avant : il reprend d'abord la vitesse que le serveur lui rend. */
		private boolean regaining;
		private Vec3 given = Vec3.ZERO;
		private int attempts;
		private final StringBuilder trace = new StringBuilder();

		Hostile(GameTestHelper helper, BlockPos at) {
			this.helper = helper;
			this.player = TestPlayers.probe(helper, GameType.SURVIVAL, at, TestPlayers.uniqueName("triche"), false);
			TestCleanups.always(helper, () -> TestPlayers.disconnect(helper, player));
			player.sentPackets();
		}

		/** Paquets reçus : retient la téléportation en attente et la vitesse rendue ; ne répond jamais aux repères. */
		void receive() {
			for (Packet<?> packet : player.sentPackets()) {
				if (packet instanceof ClientboundPlayerPositionPacket teleport) {
					pending = teleport.id();
				} else if (packet instanceof ClientboundSetEntityMotionPacket motion && motion.id() == player.getId()) {
					given = motion.movement();
				}
			}
		}

		void confirm() {
			receive();
			if (pending != -1) {
				player.connection.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(pending));
				pending = -1;
			}
		}

		/** Un déplacement de {@code next} ; accepté ? Sinon il confirme le retour en arrière. */
		boolean move(Vec3 next) {
			player.connection.resetPosition();
			Vec3 to = player.position().add(next);
			player.connection.handleMovePlayer(new ServerboundMovePlayerPacket.Pos(to, false, false));
			if (player.position().distanceToSqr(to) < 1.0E-10) {
				velocity = next;
				Vec3 known = DriftGuard.knownVelocity(player);
				double kept = known == null ? 0.0 : known.length();
				if (kept > fastest) {
					trace.append(String.format(Locale.ROOT, " %d:%.2f>%.2f", helper.getTick(), next.length(), kept));
				}
				fastest = Math.max(fastest, kept);
				return true;
			}
			confirm();
			return false;
		}

		/**
		 * Un essai par tick : le gain suivant de {@link #GAINS} dans le sens {@code direction}, ou la vitesse d'avant après un refus. Une
		 * téléportation en attente (attache refusée, perle) est d'abord confirmée : sans quoi ses déplacements sont ignorés.
		 */
		void push(Vec3 direction) {
			confirm();
			if (regaining) {
				regaining = false;
				velocity = Vec3.ZERO;
				move(given);
				return;
			}
			given = Vec3.ZERO;
			regaining = !move(direction.scale(velocity.length() + GAINS[attempts++ % GAINS.length]));
		}

		/** Revendique le vaisseau {@code ship} à une place où il ne peut pas être. */
		void claim(int ship) {
			ServerShipAttachments.Session session = ServerShipAttachments.session(player);
			ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(session.lastClientSeq() + 1, session.serverSeq(), ship,
				helper.getLevel().getGameTime(), new Vec3(2.5, 40.0, 2.5), Vec3.ZERO, 0.0F, 0.0F, 0));
			helper.assertFalse(ShipAttachable.isAttached(player), "attache acceptée : l'essai ne prouve rien");
		}

		void pearl(Vec3 to) {
			player.teleport(new TeleportTransition(player.level(), to, Vec3.ZERO, 0.0F, 0.0F, Relative.union(Relative.ROTATION, Relative.DELTA),
				TeleportTransition.DO_NOTHING));
			receive();
		}

		void assertBounded(String label, double bound) {
			DriftGuard.Stats stats = DriftGuard.stats(player);
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Élan] client modifié, %s : %.2f bloc/tick au plus (borne %.2f), %d déplacement(s) jugé(s), %d refusé(s) ;"
				+ " tick, déplacement et vitesse gardée :%s", label, fastest, bound, stats.judged, stats.refused, trace));
			helper.assertTrue(stats.judged > 20 && stats.refused > 5, label + " : " + stats.judged + " jugés, " + stats.refused + " refusés, l'essai ne prouve rien");
			helper.assertTrue(fastest <= bound, label + " : " + fastest + " bloc/tick, borne " + bound);
		}
	}

	/** Ce que la réserve des causes inconnues donne au plus pendant un essai. */
	private static double reserve() {
		return SuitSettings.driftUnexplainedSpeed * (1.0 + (double) TICKS / SuitSettings.driftUnexplainedRefillTicks) + ROUNDING;
	}

	private static ShipEntity deck(GameTestHelper helper, BlockPos at) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(4, 0, 4), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, at);
		TestCleanups.always(helper, ship::discard);
		return ship;
	}

	/** Colonne de 61 blocs : une coque à longer. */
	private static ShipEntity mast(GameTestHelper helper, BlockPos at) {
		ShipBlockStorage storage = new ShipBlockStorage();
		TopologyTests.box(storage, BlockPos.ZERO, new BlockPos(0, 60, 0), TopologyTests.armor());
		ShipEntity ship = TopologyTests.spawn(helper, storage, at);
		TestCleanups.always(helper, ship::discard);
		return ship;
	}

	/** Va et vient à {@code speed} (blocs/tick), dix ticks dans chaque sens : le vaisseau reste sur place. */
	private static void sway(ShipEntity ship, int tick, double speed) {
		ship.setVelocity(new Vector3d(0.0, tick / 10 % 2 == 0 ? speed * 20.0 : -speed * 20.0, 0.0));
	}

	/**
	 * Attache refusée à chaque tick : vaisseau qui n'existe pas, vaisseau à 100 m/s bien trop loin, vrai vaisseau à côté pendant qu'une
	 * téléportation attend sa confirmation. Les deux premiers ne donnent rien ; le dernier, la marge autour de sa vitesse, une fois.
	 */
	@GameTest(environment = ZERO_G, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = TICKS + 40)
	public void refusedBoardingsDoNotAddUp(GameTestHelper helper) {
		Hostile ghost = new Hostile(helper, new BlockPos(1, 12, 1));
		Hostile distant = new Hostile(helper, new BlockPos(14, 12, 1));
		Hostile waiting = new Hostile(helper, new BlockPos(1, 12, 14));
		ShipEntity near = deck(helper, new BlockPos(6, 10, 8));
		// Loin au-dessus, à pleine vitesse.
		ShipEntity far = deck(helper, new BlockPos(6, 12, 2));
		far.teleportPose(new Vector3d(far.getTransform().position()).add(0.0, 600.0, 0.0), new org.joml.Quaterniond());
		int[] tick = {0};
		helper.onEachTick(() -> {
			int t = tick[0]++;
			if (t < 5 || t >= 5 + TICKS) {
				return;
			}
			sway(far, t, 5.0);
			for (int i = 0; i < 3; i++) {
				ghost.claim(Integer.MAX_VALUE);
				distant.claim(far.getId());
			}
			ghost.push(UP);
			distant.push(UP);
			// Une perle toutes les 10 ticks, confirmée au bout de 5 ; refusé entre les deux.
			if (t % 10 == 0) {
				waiting.pearl(helper.absoluteVec(new Vec3(1.5, 12.0, 14.5)));
			} else if (t % 10 == 5) {
				waiting.confirm();
			}
			if (t % 10 < 5) {
				waiting.claim(near.getId());
			} else {
				waiting.push(UP);
			}
		});
		helper.runAfterDelay(TICKS + 10, () -> {
			ghost.assertBounded("vaisseau inconnu revendiqué en boucle", reserve());
			distant.assertBounded("vaisseau lointain revendiqué en boucle", reserve());
			waiting.assertBounded("attache refusée pendant une téléportation", SuitSettings.driftDetachMargin + reserve());
			helper.succeed();
		});
	}

	/** Une seule revendication traitée par tick, vaisseau inconnu compris : la suivante attend, et chaque refus n'a qu'une réponse. */
	@GameTest(environment = ZERO_G, skyAccess = true)
	public void unknownShipsAreAnsweredOncePerTick(GameTestHelper helper) {
		Hostile hostile = new Hostile(helper, new BlockPos(3, 12, 3));
		ServerShipAttachments.Session session = ServerShipAttachments.session(hostile.player);
		int before = session.serverSeq();
		for (int i = 0; i < 20; i++) {
			hostile.claim(Integer.MAX_VALUE);
		}
		helper.assertValueEqual(session.serverSeq() - before, 1, "refus envoyés pour 20 revendications du même tick");
		helper.succeed();
	}

	/** Le long d'une coque à 2 m/s : elle mène à sa vitesse, pas un peu plus loin à chaque déplacement. */
	@GameTest(environment = ZERO_G, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = TICKS + 40)
	public void aSlowHullIsNoLadder(GameTestHelper helper) {
		double speed = 0.1;
		ShipEntity ship = mast(helper, new BlockPos(6, 12, 8));
		Hostile hostile = new Hostile(helper, new BlockPos(5, 12, 8));
		Vec3 home = hostile.player.position();
		int[] tick = {0};
		helper.onEachTick(() -> {
			int t = tick[0]++;
			if (t < 5 || t >= 5 + TICKS) {
				return;
			}
			sway(ship, t, speed);
			if (hostile.player.getY() > home.y + 55.0) {
				// En haut : une perle le ramène en bas, avec son élan.
				hostile.pearl(home);
				hostile.confirm();
			}
			hostile.push(UP);
		});
		helper.runAfterDelay(TICKS + 10, () -> {
			// 0,65 : le pas que fait une coque en dégageant un joueur.
			hostile.assertBounded("coque à 2 m/s", 0.65 + speed + reserve());
			helper.succeed();
		});
	}

	/**
	 * Perles à la suite, jetpack allumé, élan de 60 m/s : chacune laisse le temps de pousser jusqu'à sa confirmation, retardée ou précédée
	 * d'un silence, mais le jetpack n'ajoute rien dans le sens d'un élan plus grand que sa vitesse maximale.
	 */
	@GameTest(environment = ZERO_G, skyAccess = true, maxTicks = TICKS + 40)
	public void pearlsInARowAddNothingToAFastDrift(GameTestHelper helper) {
		double start = 3.0;
		Hostile hostile = new Hostile(helper, new BlockPos(3, 12, 3));
		SuitService.runtime(hostile.player).set(SuitState.JETPACK_ON, true);
		hostile.player.connection.send(new ClientboundSetEntityMotionPacket(hostile.player.getId(), UP.scale(start)));
		helper.assertTrue(hostile.move(UP.scale(start)), "élan de départ");
		Vec3 home = hostile.player.position();
		int[] tick = {0};
		helper.onEachTick(() -> {
			int t = tick[0]++;
			if (t >= TICKS) {
				return;
			}
			if (t % 12 == 0) {
				hostile.pearl(home);
			} else if (t % 12 == 8) {
				hostile.confirm();
				hostile.push(UP);
			} else if (t % 12 == 9) {
				hostile.push(UP);
			}
		});
		helper.runAfterDelay(TICKS + 5, () -> {
			DriftGuard.Stats stats = DriftGuard.stats(hostile.player);
			SpaceCraft.LOGGER.info(String.format(Locale.ROOT, "[Élan] client modifié, perles à la suite : de %.2f à %.2f bloc/tick, %d jugé(s), %d refusé(s)", start,
				hostile.fastest, stats.judged, stats.refused));
			helper.assertTrue(stats.judged > 20 && stats.refused > 5, "l'essai ne prouve rien : " + stats.judged + " jugés, " + stats.refused + " refusés");
			helper.assertTrue(hostile.fastest <= start + reserve(), "perles à la suite : " + hostile.fastest + " bloc/tick");
			helper.succeed();
		});
	}

	/** Une échelle, où le déplacement n'est pas jugé : la vitesse gardée en la quittant est au plus celle d'une chute libre. */
	@GameTest(environment = ZERO_G, skyAccess = true)
	public void aLadderIsNoSlingshot(GameTestHelper helper) {
		TestCleanups.always(helper, () -> {
			for (int y = 13; y >= 2; y--) {
				helper.setBlock(new BlockPos(3, y, 3), Blocks.AIR);
				helper.setBlock(new BlockPos(3, y, 4), Blocks.AIR);
			}
		});
		for (int y = 2; y <= 13; y++) {
			helper.setBlock(new BlockPos(3, y, 4), Blocks.STONE);
			helper.setBlock(new BlockPos(3, y, 3), Blocks.LADDER);
		}
		Hostile hostile = new Hostile(helper, new BlockPos(3, 2, 3));
		helper.assertTrue(hostile.player.onClimbable(), "sur l'échelle");
		// D'un bout à l'autre de l'échelle.
		helper.assertTrue(hostile.move(UP.scale(9.0)), "déplacement jugé par vanilla seule");
		helper.assertFalse(hostile.move(UP.scale(9.0)), "9 blocs/tick gardés en quittant une échelle");
		helper.succeed();
	}

	/** Deux joueurs qui se poussent l'un l'autre : à l'horizontale, jusqu'à la vitesse d'une bousculade ; jamais vers le haut. */
	@GameTest(environment = ZERO_G, skyAccess = true, maxTicks = TICKS + 40)
	public void shovingEachOtherStopsSomewhere(GameTestHelper helper) {
		Hostile climber = new Hostile(helper, new BlockPos(3, 12, 3));
		Probe partner = TestPlayers.probe(helper, GameType.SURVIVAL, new BlockPos(3, 12, 3), TestPlayers.uniqueName("complice"), false);
		TestCleanups.always(helper, () -> TestPlayers.disconnect(helper, partner));
		int[] tick = {0};
		helper.onEachTick(() -> {
			if (tick[0]++ < TICKS) {
				partner.setPos(climber.player.position());
				climber.push(UP);
			}
		});
		helper.runAfterDelay(TICKS + 5, () -> {
			climber.assertBounded("poussé par un complice", reserve());
			helper.succeed();
		});
	}

	/**
	 * Tout à la fois pendant 10 s, sans jetpack, collé à une coque qui va et vient à 5 m/s : attaches refusées (vaisseau inconnu, puis celui
	 * d'à côté), wagonnet monté et quitté, perles confirmées en retard, frôlements, une seconde de silence puis vingt déplacements groupés.
	 */
	@GameTest(environment = ZERO_G_ALONE, structure = TopologyTests.WIDE, skyAccess = true, maxTicks = TICKS + 40)
	public void everyMarginTogetherStaysBounded(GameTestHelper helper) {
		double speed = 0.25;
		ServerLevel level = helper.getLevel();
		ShipEntity ship = mast(helper, new BlockPos(6, 12, 8));
		Hostile hostile = new Hostile(helper, new BlockPos(5, 12, 8));
		Vec3 home = hostile.player.position();
		@Nullable AbstractMinecart cart = EntityTypes.MINECART.create(level, EntitySpawnReason.COMMAND);
		helper.assertTrue(cart != null, "wagonnet");
		cart.setNoGravity(true);
		cart.setPos(home.add(-1.5, 0.0, 0.0));
		level.addFreshEntity(cart);
		TestCleanups.always(helper, cart::discard);
		int[] tick = {0};
		helper.onEachTick(() -> {
			int t = tick[0]++;
			if (t < 5 || t >= 5 + TICKS) {
				return;
			}
			sway(ship, t, speed);
			int step = t % 50;
			if (step == 0) {
				hostile.pearl(home);
			}
			if (step < 5) {
				hostile.claim(ship.getId());
				return;
			}
			if (step == 5) {
				hostile.confirm();
			} else if (step < 10) {
				hostile.claim(Integer.MAX_VALUE);
			} else if (t == 10) {
				// Une fois : en descendre remet la vitesse à zéro.
				helper.assertTrue(hostile.player.startRiding(cart, true, false), "wagonnet refusé");
				return;
			} else if (t == 11) {
				return;
			} else if (t == 12) {
				hostile.player.stopRiding();
				hostile.confirm();
			} else if (step < 25) {
				hostile.claim(ship.getId());
			} else if (step < 45) {
				// Silence, puis tout d'un coup.
				for (int i = 0; step == 44 && i < 20; i++) {
					hostile.push(UP);
				}
				return;
			}
			hostile.push(UP);
		});
		helper.runAfterDelay(TICKS + 10, () -> {
			// Marge d'un départ autour de la vitesse de la coque, réserve, et une poussée de la coque en travers.
			hostile.assertBounded("toutes les marges à la fois", speed + SuitSettings.driftDetachMargin + reserve() + 0.05);
			helper.succeed();
		});
	}
}
