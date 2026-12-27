package com.spacecraft.test;

import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.space.orbit.ShipTransfer;
import com.spacecraft.survival.respawn.RespawnService;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Le point de réapparition pris à bord suit les voyages du vaisseau (2026-12-23) : loin de là et tourné, en vol, déchargé, dans une
 * autre dimension. Mort et réapparition par le code du jeu lui-même (paquet du bouton « Réapparaître ») : pendant la réapparition,
 * la connexion porte encore l'ancien joueur, ce que les tests qui appellent {@link RespawnService} directement ne montrent pas.
 */
public class RespawnVoyageGameTests {
	private static final int AWAY = 640;
	/**
	 * Écart entre les points d'arrivée de deux essais. Ceux d'un même lot tournent ensemble : au même endroit, celui qui rend ses chunks
	 * (vaisseau déchargé, fin de test) déchargeait le vaisseau d'un autre avec son pilote assis, que {@code /kill} ne tue plus.
	 */
	private static final int APART = 512;
	/** Vitesse verticale (m/s) et durée (ticks) du vol avant la mort. */
	private static final double CLIMB = 20.0;
	private static final int BEFORE_DEATH = 25;

	/** {@code FROZEN} : chunk du vaisseau chargé sans être simulé, le vaisseau lancé ne tourne pas. */
	private enum Case { LOADED, FLYING, TILTED, FROZEN, UNLOADED }

	/** Essais créés jusqu'ici : chacun a son point d'arrivée. */
	private static int voyages;

	/** Où est le joueur quand il meurt : resté au point de départ, debout à bord, ou assis aux commandes. */
	private enum Death { LEFT_BEHIND, ABOARD, SEATED }

	/** Siège de pilotage, à l'ouest de la station. */
	private static final BlockPos SEAT = RespawnMoveGameTests.STATION.west();

	/** Un essai : le vaisseau, son point d'arrivée, le joueur (instance du moment). */
	private static final class Voyage {
		final GameTestHelper helper;
		final ServerLevel dest;
		final Vec3 target;
		LongSet forced = new LongOpenHashSet();
		ShipEntity ship;
		BlockPos station;
		ServerPlayer player;
		int accepted;
		GameTestAssertException failure;

		Voyage(GameTestHelper helper, boolean nether) {
			this.helper = helper;
			dest = nether ? OrbitGameTests.nether(helper) : helper.getLevel();
			BlockPos here = helper.absolutePos(RespawnMoveGameTests.STATION);
			target = new Vec3(here.getX() + AWAY + APART * voyages++ + 0.5, nether ? 200.0 : 100.0, here.getZ() + 0.5);
		}

		void force() {
			BlockPos center = BlockPos.containing(target);
			forced = TopologyTests.forceChunks(dest, center.offset(-40, 0, -40), center.offset(40, 0, 40));
		}

		void release() {
			TopologyTests.releaseChunks(dest, forced);
			forced = new LongOpenHashSet();
		}

		/** Rend tous les chunks sauf un, à deux chunks du vaisseau : le sien reste chargé, sans être simulé. */
		void freeze() {
			LongSet all = forced;
			BlockPos near = BlockPos.containing(target).offset(32, 0, 0);
			long kept = ChunkPos.pack(near);
			helper.assertTrue(all.remove(kept), "chunk gardé forcé par cet essai");
			TopologyTests.releaseChunks(dest, all);
			forced = new LongOpenHashSet(new long[] {kept});
		}

		ShipEntity current() {
			return dest.getEntity(ship.getUUID()) instanceof ShipEntity found && !found.isRemoved() ? found : null;
		}

		void close() {
			release();
			if (player != null) {
				helper.getLevel().getServer().getPlayerList().remove(player);
			}
			ShipEntity last = ship == null ? null : current() != null ? current() : ship;
			if (last != null && !last.isRemoved()) {
				last.discard();
			}
		}

		/** Mort, puis paquet du bouton « Réapparaître », comme un client. */
		void dieAndRespawn() {
			ServerPlayer dead = player;
			// Un joueur qui change de dimension est invulnérable tant qu'il n'a pas confirmé la téléportation.
			acceptTeleport();
			dead.kill(dead.level());
			helper.assertTrue(dead.isDeadOrDying(), "joueur mort");
			dead.connection.handleClientCommand(new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
			player = helper.getLevel().getServer().getPlayerList().getPlayer(dead.getUUID());
			helper.assertTrue(player != null && player != dead && player.isAlive(), "joueur réapparu");
			helper.assertValueEqual(player.getLastSectionPos(), SectionPos.of(player), "chunks chargés autour de la place du joueur");
			player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
			acceptTeleport();
			if (ServerShipAttachments.isRestorePending(player) && player.gameMode() == GameType.SURVIVAL) {
				helper.assertTrue(ServerShipAttachments.isShieldedWait(player), "joueur protégé pendant l'attente du vaisseau");
			}
		}

		/** Confirme la dernière téléportation, une seule fois : une seconde confirmation expulserait le joueur. */
		private void acceptTeleport() {
			int sent = ServerShipAttachments.session(player).teleports;
			if (sent != accepted) {
				ShipAttachGameTests.acceptTeleport(player);
				accepted = sent;
			}
		}

		/** Vaisseau déchargé : la réapparition attend qu'il se charge. */
		void restored(Case kind) {
			if (kind == Case.UNLOADED && ServerShipAttachments.isRestorePending(player)) {
				OrbitGameTests.letLoadersWork();
				throw helper.assertionException("réapparition en attente du vaisseau");
			}
		}

		void place(Death where) {
			if (where == Death.ABOARD) {
				Vec3 feet = new Vec3(station.getX() + 0.5, station.getY(), station.getZ() - 0.5);
				helper.assertTrue(ServerShipAttachments.serverAttach(player, ship, feet, 0.0F, 0.0F), "joueur à bord");
			} else if (where == Death.SEATED) {
				helper.assertValueEqual(ship.trySeat(player, GasGameTests.local(helper, ship, SEAT)), InteractionResult.SUCCESS, "joueur assis");
			}
		}

		/** Étape de l'essai. Premier échec gardé : la séquence continue après un échec, et n'afficherait que le dernier. */
		void step(Runnable step) {
			if (failure == null) {
				try {
					step.run();
				} catch (GameTestAssertException e) {
					failure = e;
				}
			}
			if (failure != null) {
				throw failure;
			}
		}

		void checkAboard(String label) {
			step(() -> assertAboard(label));
		}

		/** L'essai est bien celui qui est décrit : sinon le joueur ne meurt pas là où le test le croit. */
		void assertReadyToDie(Case kind, Death where) {
			if (kind != Case.UNLOADED) {
				helper.assertTrue(!ship.isRemoved() && current() == ship, "vaisseau resté chargé avant la mort : retrait " + ship.getRemovalReason());
			}
			helper.assertTrue(!player.isRemoved(), "joueur présent avant la mort : retrait " + player.getRemovalReason());
			helper.assertTrue(where != Death.ABOARD || ShipAttachable.isAttached(player), "joueur encore à bord avant la mort");
			helper.assertTrue(where != Death.SEATED || player.getVehicle() == ship, "joueur encore assis avant la mort");
			double climbed = ship.getTransform().position().y() - target.y;
			if (kind == Case.FLYING) {
				helper.assertTrue(climbed > CLIMB / 20.0 * BEFORE_DEATH / 2.0, "vaisseau en vol : monté de " + climbed + " blocs");
			}
			if (kind == Case.FROZEN) {
				helper.assertTrue(climbed == 0.0 && !dest.isPositionEntityTicking(ship.blockPosition()), "vaisseau figé : monté de " + climbed + " blocs");
			}
		}

		private void assertAboard(String label) {
			ShipEntity now = current();
			helper.assertTrue(now != null, label + " : vaisseau chargé");
			ShipAttachment attachment = ShipAttachable.of(player);
			helper.assertTrue(attachment != null && attachment.shipId == now.getId() && player.level() == dest,
				label + " : joueur à bord ; il est en " + player.position() + " dans " + player.level().dimension().identifier() + ", vaisseau en "
					+ now.position() + ", attente " + ServerShipAttachments.isRestorePending(player) + ", dernier détachement "
					+ ServerShipAttachments.session(player).lastForcedReason + ", lien "
					+ player.getAttached(ModAttachments.RESPAWN_LINK));
			Vec3 feet = new Vec3(station.getX() + 0.5, station.getY(), station.getZ() - 0.5);
			helper.assertTrue(attachment.feet.distanceTo(feet) < 0.05, label + " : pieds locaux " + attachment.feet + " au lieu de " + feet);
			Vec3 world = AttachFrames.worldPosition(now.getTransform(), attachment.feet, player.getEyeHeight());
			helper.assertTrue(player.position().distanceTo(world) < 3.0, label + " : placé en " + player.position() + " au lieu de " + world);
			helper.assertTrue(player.hasAttached(ModAttachments.RESPAWN_LINK), label + " : lien gardé");
		}
	}

	private static void voyage(GameTestHelper helper, boolean nether, Case kind) {
		voyage(helper, nether, kind, Death.LEFT_BEHIND, RespawnMoveGameTests.ROOM, GameType.SURVIVAL, false);
	}

	/** {@code flooded} : la case d'arrivée est sous l'eau dans le monde quand le joueur meurt (vaisseau posé dans un lac). */
	private static void voyage(GameTestHelper helper, boolean nether, Case kind, Death where, BlockState stationBlock, GameType mode, boolean flooded) {
		RespawnMoveGameTests.deck(helper, stationBlock);
		if (where == Death.SEATED) {
			helper.setBlock(SEAT, ModBlocks.PILOT_SEAT.defaultBlockState());
		}
		Voyage v = new Voyage(helper, nether);
		TestCleanups.always(helper, v::close);
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				v.force();
				v.ship = RespawnMoveGameTests.assemble(helper, helper.absolutePos(RespawnMoveGameTests.STATION.below()));
				v.station = GasGameTests.local(helper, v.ship, RespawnMoveGameTests.STATION);
				v.player = ShipAttachGameTests.survivalPlayer(helper);
				v.accepted = ServerShipAttachments.session(v.player).teleports;
				v.player.setGameMode(mode);
				RespawnService.link(v.player, (SEBlockEntity) v.ship.blockEntityHost().get(v.station));
				v.place(where);
			})
			.thenWaitUntil(() -> {
				OrbitGameTests.letLoadersWork();
				helper.assertTrue(v.dest.isPositionEntityTicking(BlockPos.containing(v.target)), "chunks d'arrivée");
			})
			.thenExecute(() -> v.step(() -> {
				if (nether) {
					v.ship = ShipTransfer.transfer(v.ship, v.dest, v.target, null);
					helper.assertTrue(v.ship != null, "transfert");
				} else {
					v.ship.teleportPose(new Vector3d(v.target.x, v.target.y, v.target.z), kind == Case.TILTED
						? new Quaterniond().rotationZ(Math.toRadians(35.0)) : new Quaterniond().rotationY(Math.PI / 2.0));
				}
				if (kind == Case.FLYING || kind == Case.TILTED || kind == Case.FROZEN) {
					// À la verticale : à l'horizontale, il quitterait les chunks forcés.
					v.ship.setVelocity(new Vector3d(0.0, CLIMB, 0.0));
				}
				if (kind == Case.UNLOADED) {
					v.release();
				}
				if (kind == Case.FROZEN) {
					v.freeze();
				}
			}))
			.thenExecuteAfter(BEFORE_DEATH, () -> v.step(() -> v.assertReadyToDie(kind, where)))
			.thenWaitUntil(() -> helper.assertTrue(kind != Case.UNLOADED || v.ship.isRemoved() && v.current() == null, "vaisseau pas encore déchargé"))
			.thenExecute(() -> v.step(() -> {
				if (flooded) {
					Vec3 cell = v.ship.getTransform().toWorld(new Vec3(v.station.getX() + 0.5, v.station.getY() + 0.05, v.station.getZ() - 0.5));
					v.dest.setBlockAndUpdate(BlockPos.containing(cell), Blocks.WATER.defaultBlockState());
				}
				v.dieAndRespawn();
			}))
			.thenWaitUntil(() -> v.restored(kind))
			.thenExecute(() -> v.checkAboard("première mort"))
			.thenExecuteAfter(30, () -> {
				v.checkAboard("une seconde et demie après");
				v.step(v::dieAndRespawn);
			})
			.thenWaitUntil(() -> v.restored(kind))
			.thenExecute(() -> v.checkAboard("seconde mort"))
			.thenExecuteAfter(10, () -> v.checkAboard("après la seconde mort"))
			.thenSucceed();
	}

	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 400)
	public void pointFollowsAShipThatWentFarAway(GameTestHelper helper) {
		voyage(helper, false, Case.LOADED);
	}

	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 400)
	public void pointFollowsAShipInFlight(GameTestHelper helper) {
		voyage(helper, false, Case.FLYING);
	}

	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 1600)
	public void pointFollowsAnUnloadedShip(GameTestHelper helper) {
		voyage(helper, false, Case.UNLOADED);
	}

	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 600)
	public void pointFollowsAShipToAnotherDimension(GameTestHelper helper) {
		voyage(helper, true, Case.LOADED);
	}

	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 1600)
	public void pointFollowsAnUnloadedShipInAnotherDimension(GameTestHelper helper) {
		voyage(helper, true, Case.UNLOADED);
	}

	/** Mort debout à bord, le vaisseau en vol. */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 400)
	public void dyingAboardAFlyingShip(GameTestHelper helper) {
		voyage(helper, false, Case.FLYING, Death.ABOARD, RespawnMoveGameTests.ROOM, GameType.SURVIVAL, false);
	}

	/** Mort debout à bord, le vaisseau en vol et penché de 35° : sa boîte droite recouperait le pont, son corps non. */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 400)
	public void dyingAboardATiltedFlyingShip(GameTestHelper helper) {
		voyage(helper, false, Case.TILTED, Death.ABOARD, RespawnMoveGameTests.ROOM, GameType.SURVIVAL, false);
	}

	/** Mort assis aux commandes, le vaisseau en vol. */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 400)
	public void dyingInThePilotSeat(GameTestHelper helper) {
		voyage(helper, false, Case.FLYING, Death.SEATED, RespawnMoveGameTests.ROOM, GameType.SURVIVAL, false);
	}

	/** Mort assis aux commandes d'un vaisseau chargé mais figé : le joueur est encore à l'ancienne place du siège, il réapparaît à bord. */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 400)
	public void dyingInThePilotSeatOfAFrozenShip(GameTestHelper helper) {
		voyage(helper, false, Case.FROZEN, Death.SEATED, RespawnMoveGameTests.ROOM, GameType.SURVIVAL, false);
	}

	/** Kit de survie, mort à bord. */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 400)
	public void survivalKitAboardAFlyingShip(GameTestHelper helper) {
		voyage(helper, false, Case.FLYING, Death.ABOARD, SurvivalKitGameTests.block().mainState(ShapeOrientation.NORTH_UP), GameType.SURVIVAL, false);
	}

	/** Joueur en créatif : ses déplacements ne sont pas contrôlés, la réapparition prend un autre chemin. */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 400)
	public void creativePlayerAboardAFlyingShip(GameTestHelper helper) {
		voyage(helper, false, Case.FLYING, Death.ABOARD, RespawnMoveGameTests.ROOM, GameType.CREATIVE, false);
	}

	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 1600)
	public void creativePlayerAndAnUnloadedShip(GameTestHelper helper) {
		voyage(helper, false, Case.UNLOADED, Death.LEFT_BEHIND, RespawnMoveGameTests.ROOM, GameType.CREATIVE, false);
	}

	/** Station sans énergie : le point est pris, mais le joueur est averti qu'une mort l'effacerait ; plus d'avertissement une fois alimentée. */
	@GameTest(environment = TopologyTests.NO_GRAVITY)
	public void unpoweredStationWarnsWhenLinked(GameTestHelper helper) {
		RespawnMoveGameTests.deck(helper, RespawnMoveGameTests.ROOM);
		BatteryBlockEntity battery = helper.getBlockEntity(RespawnMoveGameTests.STATION.east(), BatteryBlockEntity.class);
		double charge = battery.stored();
		battery.setStored(0.0);
		helper.runAfterDelay(3, () -> {
			ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
			try {
				SEBlockEntity station = helper.getBlockEntity(RespawnMoveGameTests.STATION, SEBlockEntity.class);
				helper.assertTrue(warned(RespawnService.link(player, station)), "station sans énergie : averti");
				helper.assertTrue(RespawnService.isLinked(player, station), "point pris quand même");
				battery.setStored(charge);
				helper.assertTrue(!warned(RespawnService.link(player, station)), "station alimentée : pas d'avertissement");
			} finally {
				helper.getLevel().getServer().getPlayerList().remove(player);
			}
			helper.succeed();
		});
	}

	private static boolean warned(Component message) {
		return message.getSiblings().stream().anyMatch(part -> part.getContents() instanceof TranslatableContents text
			&& text.getKey().equals("message.spacecraft.respawn.no_power"));
	}

	/** Vaisseau déchargé posé dans l'eau : vanilla juge la case prise et oublie la configuration, le lien doit tenir à la seconde mort. */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 1600)
	public void unloadedShipStandingInWater(GameTestHelper helper) {
		voyage(helper, false, Case.UNLOADED, Death.LEFT_BEHIND, RespawnMoveGameTests.ROOM, GameType.SURVIVAL, true);
	}

	/** De même en créatif : le joueur est envoyé tout de suite près du vaisseau, dont les chunks doivent se charger avec lui. */
	@GameTest(environment = TopologyTests.NO_GRAVITY, maxTicks = 1600)
	public void creativePlayerAndAnUnloadedShipStandingInWater(GameTestHelper helper) {
		voyage(helper, false, Case.UNLOADED, Death.LEFT_BEHIND, RespawnMoveGameTests.ROOM, GameType.CREATIVE, true);
	}
}
