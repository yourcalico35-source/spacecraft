package com.spacecraft.test;

import com.mojang.authlib.GameProfile;
import com.spacecraft.network.payload.ShipLocalMovePayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ServerShipAttachments;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.attach.ShipLocalCollider;
import com.spacecraft.ship.attach.ShipPoseHistory;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.ShipPhysics;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitState;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.Locale;
import java.util.UUID;
import java.util.function.IntSupplier;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.MoverType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.zombie.Zombie;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3d;

/**
 * Vie à bord, côté serveur (P3, étape 6) : un joueur fictif en survie, dont les payloads de position locale sont
 * injectés directement. Synchronisation monde/local sur un vaisseau rapide qui tourne, refus d'un pas impossible (saut
 * de 5 blocs, traversée d'un mur), paquets de position vanilla ignorés pendant l'attache, revendication lointaine
 * refusée, élan au détachement puis trajectoire balistique acceptée par l'anticheat vanilla, détachements imposés
 * (téléportation, vaisseau supprimé, mort, désassemblage), et remise à zéro de l'entrée du pilote qui quitte son poste.
 *
 * <p>Environnement « gravité des vaisseaux coupée » : les vaisseaux flottent au-dessus de la structure.
 */
public class ShipAttachGameTests {
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	/** Plancher 5×5 en y = 1 (relatif) : dessus en y = 2. */
	private static final BlockPos DECK_MIN = new BlockPos(1, 1, 1);

	// --- Mise en place ---------------------------------------------------------------------------

	/** Plancher 5×5 d'armure légère (et un mur au nord du centre si demandé), assemblé. */
	private static ShipEntity deck(GameTestHelper helper, boolean wall) {
		for (int x = 0; x < 5; x++) {
			for (int z = 0; z < 5; z++) {
				helper.setBlock(DECK_MIN.offset(x, 0, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		if (wall) {
			for (int x = 0; x < 5; x++) {
				helper.setBlock(DECK_MIN.offset(x, 1, 1), ModBlocks.HEAVY_ARMOR_BLOCK);
				helper.setBlock(DECK_MIN.offset(x, 2, 1), ModBlocks.HEAVY_ARMOR_BLOCK);
			}
		}
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(DECK_MIN));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		return result.ship();
	}

	/**
	 * Joueur fictif en survie (le joueur fictif vanilla est en créatif, où l'anticheat ne contrôle pas les collisions),
	 * client « chargé » pour que ses paquets de position soient traités. À retirer par {@code PlayerList#remove}.
	 */
	static ServerPlayer survivalPlayer(GameTestHelper helper) {
		return survivalPlayer(helper, UUID.randomUUID());
	}

	/** Comme {@link #survivalPlayer(GameTestHelper)}, d'identifiant {@code id} (reconnexion d'un joueur parti). */
	@SuppressWarnings("removal")
	static ServerPlayer survivalPlayer(GameTestHelper helper, UUID id) {
		CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(id, "test-mock-survival"), false);
		ServerPlayer player = new ServerPlayer(helper.getLevel().getServer(), helper.getLevel(), cookie.gameProfile(), cookie.clientInformation()) {
			@Override
			public GameType gameMode() {
				return GameType.SURVIVAL;
			}
		};
		Connection connection = new Connection(PacketFlow.SERVERBOUND);
		new EmbeddedChannel(connection);
		helper.getLevel().getServer().getPlayerList().placeNewPlayer(connection, player, cookie);
		player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
		// Capacités de survie (le mode par défaut du serveur de test donne les objets infinis et supprime le butin).
		player.setGameMode(GameType.SURVIVAL);
		acceptTeleport(player);
		return player;
	}

	/**
	 * Confirme la dernière téléportation comme le ferait le client (sinon les paquets de position ne seraient pas traités) :
	 * son numéro est le nombre de téléportations de la connexion, que le mixin C3c compte.
	 */
	static void acceptTeleport(ServerPlayer player) {
		player.connection.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(ServerShipAttachments.session(player).teleports));
	}

	private static void remove(GameTestHelper helper, ServerPlayer player) {
		helper.getLevel().getServer().getPlayerList().remove(player);
	}

	/** Pieds locaux au centre du pont (dessus du plancher). */
	private static Vec3 centerFeet(ShipEntity ship) {
		BlockPos min = localMin(ship);
		return new Vec3(min.getX() + 2.5, min.getY() + 1.0, min.getZ() + 2.5);
	}

	private static BlockPos localMin(ShipEntity ship) {
		var bounds = ship.getStorage().bounds();
		return new BlockPos(bounds.minX(), bounds.minY(), bounds.minZ());
	}

	private static ShipLocalMovePayload move(ServerPlayer player, ShipEntity ship, int clientSeq, Vec3 feet, Vec3 velocity, int flags) {
		ServerShipAttachments.Session session = ServerShipAttachments.session(player);
		return new ShipLocalMovePayload(clientSeq, session.serverSeq(), ship.getId(), ship.level().getGameTime(), feet, velocity, 180.0F, 10.0F, flags);
	}

	/** Place le joueur sur le pont dans le monde, puis revendique l'attache comme le ferait le client ; vérifie l'acceptation. */
	private static Vec3 attach(GameTestHelper helper, ShipEntity ship, ServerPlayer player, Vec3 feet) {
		Vec3 world = AttachFrames.worldPosition(ship.getTransform(), feet, player.getEyeHeight());
		player.snapTo(world.x, world.y, world.z, 0.0F, 10.0F);
		int seq = ServerShipAttachments.session(player).lastClientSeq() + 1;
		ServerShipAttachments.onLocalMove(player, move(player, ship, seq, feet, Vec3.ZERO, ShipLocalMovePayload.ON_GROUND));
		helper.assertTrue(ShipAttachable.isAttached(player), "revendication d'attache refusée au centre du pont");
		return feet;
	}

	// --- Tests -----------------------------------------------------------------------------------

	/**
	 * 400 ticks à 50 m/s (vers le haut) et 0,5 rad/s : le joueur marche en rond ; à chaque tick, sa position monde est
	 * exactement {@code T(pieds)} (ancrage à l'œil), sa chute est nulle, il reste connecté ; aucune correction, aucune
	 * téléportation.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 460)
	public void walkingAboardFastSpinningShipStaysInSync(GameTestHelper helper) {
		ShipEntity ship = deck(helper, false);
		ServerPlayer player = survivalPlayer(helper);
		Vec3 center = attach(helper, ship, player, centerFeet(ship));
		int teleportsBefore = ServerShipAttachments.session(player).teleports;
		ship.setVelocity(new Vector3d(0, 50, 0));
		ship.setAngularVelocity(new Vector3d(0, 0.5, 0));
		int[] tick = {0};
		helper.onEachTick(() -> {
			if (tick[0] > 400 || ship.isRemoved()) {
				return;
			}
			ShipAttachment attachment = ShipAttachable.of(player);
			helper.assertTrue(attachment != null, "détaché au tick " + tick[0]);
			if (tick[0] > 0) {
				ShipTransform pose = ship.poseHistory().newest().pose();
				Vec3 expected = AttachFrames.worldPosition(pose, attachment.feet, player.getEyeHeight());
				double error = player.position().distanceTo(expected);
				helper.assertTrue(error < 1.0e-9, String.format(Locale.ROOT, "tick %d : position monde à %.3e de T(local)", tick[0], error));
				helper.assertTrue(player.fallDistance == 0.0, "distance de chute non nulle : " + player.fallDistance);
				helper.assertTrue(!player.hasDisconnected(), "joueur déconnecté");
			}
			// Marche en rond (rayon 1, 0,05 bloc par tick) : le client annonce sa position locale à chaque tick.
			double angle = tick[0] * 0.05;
			Vec3 next = center.add(Math.cos(angle) - 1.0, 0.0, Math.sin(angle));
			Vec3 step = next.subtract(attachment.feet);
			ServerShipAttachments.onLocalMove(player, move(player, ship, ServerShipAttachments.session(player).lastClientSeq(), next, step,
				ShipLocalMovePayload.ON_GROUND));
			tick[0]++;
		});
		helper.runAfterDelay(405, () -> {
			try {
				ServerShipAttachments.Session session = ServerShipAttachments.session(player);
				helper.assertValueEqual(session.corrections, 0, "corrections");
				helper.assertValueEqual(session.teleports - teleportsBefore, 0, "téléportations");
				helper.assertTrue(ship.getTransform().position().y() - helper.absolutePos(BlockPos.ZERO).getY() > 900.0, "le vaisseau a bien filé");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/** Un « saut » de 5 blocs en un tick est refusé : correction, position locale inchangée. */
	@GameTest(environment = NO_GRAVITY)
	public void implausibleJumpIsCorrected(GameTestHelper helper) {
		ShipEntity ship = deck(helper, false);
		ServerPlayer player = survivalPlayer(helper);
		try {
			Vec3 feet = attach(helper, ship, player, centerFeet(ship));
			int seq = ServerShipAttachments.session(player).lastClientSeq();
			ServerShipAttachments.onLocalMove(player, move(player, ship, seq, feet.add(0, 5, 0), Vec3.ZERO, 0));
			helper.assertValueEqual(ServerShipAttachments.session(player).corrections, 1, "corrections");
			helper.assertValueEqual(ShipAttachable.of(player).feet, feet, "position locale acceptée");
		} finally {
			remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/** Traverser un mur en 1,5 bloc (sous le pas maximal) est refusé par le rejeu des collisions. */
	@GameTest(environment = NO_GRAVITY)
	public void walkingThroughAWallIsCorrected(GameTestHelper helper) {
		ShipEntity ship = deck(helper, true);
		ServerPlayer player = survivalPlayer(helper);
		try {
			// Mur local en z = min + 1 (blocs) : on part juste au sud (bord de boîte à 0,2 du mur), on annonce le nord.
			BlockPos min = localMin(ship);
			Vec3 south = new Vec3(min.getX() + 2.5, min.getY() + 1.0, min.getZ() + 2.5);
			Vec3 feet = attach(helper, ship, player, south);
			int seq = ServerShipAttachments.session(player).lastClientSeq();
			Vec3 north = south.add(0, 0, -1.5);
			ServerShipAttachments.onLocalMove(player, move(player, ship, seq, north, new Vec3(0, 0, -1.5), ShipLocalMovePayload.ON_GROUND));
			helper.assertValueEqual(ServerShipAttachments.session(player).corrections, 1, "corrections");
			helper.assertValueEqual(ShipAttachable.of(player).feet, feet, "position locale acceptée");
		} finally {
			remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Mur du monde contigu au vaisseau (pierre, non assemblée, contre le bord est du pont) : un pas annoncé qui y entre de
	 * 0,6 bloc est refusé par le rejeu des collisions, qui voit aussi les blocs du monde dans le repère local (P3_DESIGN
	 * §19) ; le même pas vers l'ouest, libre, est accepté.
	 */
	@GameTest(environment = NO_GRAVITY)
	public void walkingIntoAWorldWallIsCorrected(GameTestHelper helper) {
		for (int y = 1; y <= 3; y++) {
			for (int z = 0; z < 5; z++) {
				helper.setBlock(DECK_MIN.offset(5, y - 1, z), Blocks.STONE);
			}
		}
		ShipEntity ship = deck(helper, false);
		ServerPlayer player = survivalPlayer(helper);
		try {
			// Bord est du pont : boîte à 0,2 du mur du monde (face locale en x = min + 5).
			BlockPos min = localMin(ship);
			Vec3 edge = new Vec3(min.getX() + 4.5, min.getY() + 1.0, min.getZ() + 2.5);
			Vec3 feet = attach(helper, ship, player, edge);
			int seq = ServerShipAttachments.session(player).lastClientSeq();
			ServerShipAttachments.onLocalMove(player, move(player, ship, seq, feet.add(0.8, 0.0, 0.0), new Vec3(0.8, 0.0, 0.0),
				ShipLocalMovePayload.ON_GROUND));
			helper.assertValueEqual(ServerShipAttachments.session(player).corrections, 1, "pas dans le mur du monde corrigé");
			helper.assertValueEqual(ShipAttachable.of(player).feet, feet, "position locale acceptée");
			ServerShipAttachments.onLocalMove(player, move(player, ship, seq, feet.add(-0.8, 0.0, 0.0), new Vec3(-0.8, 0.0, 0.0),
				ShipLocalMovePayload.ON_GROUND));
			helper.assertValueEqual(ServerShipAttachments.session(player).corrections, 1, "pas libre vers l'ouest accepté");
			helper.assertValueEqual(ShipAttachable.of(player).feet, feet.add(-0.8, 0.0, 0.0), "pas libre appliqué");
		} finally {
			remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/** Pendant l'attache, un paquet de position vanilla ne déplace pas le joueur (branche « passager »), sans téléportation. */
	@GameTest(environment = NO_GRAVITY)
	public void vanillaMovePacketsAreIgnoredWhileAttached(GameTestHelper helper) {
		ShipEntity ship = deck(helper, false);
		ServerPlayer player = survivalPlayer(helper);
		try {
			attach(helper, ship, player, centerFeet(ship));
			int teleports = ServerShipAttachments.session(player).teleports;
			Vec3 before = player.position();
			player.connection.handleMovePlayer(new ServerboundMovePlayerPacket.Pos(before.add(30, 4, -12), false, false));
			helper.assertValueEqual(player.position(), before, "position monde");
			helper.assertValueEqual(ServerShipAttachments.session(player).teleports, teleports, "téléportations");
			helper.assertTrue(ShipAttachable.isAttached(player), "toujours attaché");
		} finally {
			remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/** Revendiquer une attache à 10 blocs de la position serveur : refus et téléportation à la position connue. */
	@GameTest(environment = NO_GRAVITY)
	public void distantClaimIsRejected(GameTestHelper helper) {
		ShipEntity ship = deck(helper, false);
		ServerPlayer player = survivalPlayer(helper);
		try {
			Vec3 feet = centerFeet(ship);
			Vec3 world = AttachFrames.worldPosition(ship.getTransform(), feet, player.getEyeHeight());
			player.snapTo(world.x + 10.0, world.y, world.z, 0.0F, 0.0F);
			ServerShipAttachments.Session session = ServerShipAttachments.session(player);
			int teleports = session.teleports;
			ServerShipAttachments.onLocalMove(player, move(player, ship, 1, feet, Vec3.ZERO, ShipLocalMovePayload.ON_GROUND));
			helper.assertTrue(!ShipAttachable.isAttached(player), "revendication lointaine acceptée");
			helper.assertValueEqual(session.rejectedClaims, 1, "refus");
			helper.assertValueEqual(session.teleports, teleports + 1, "téléportations (retour à la position serveur)");
		} finally {
			remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Détachement d'un vaisseau à 50 m/s qui tourne : vitesse monde = {@code (v + ω × r)·0,05 + R·v_local} à 1e-6 près, puis
	 * 20 paquets de position vanilla le long de la trajectoire balistique sont acceptés sans téléportation.
	 */
	@GameTest(environment = NO_GRAVITY, skyAccess = true, maxTicks = 80)
	public void detachKeepsShipMomentum(GameTestHelper helper) {
		ShipEntity ship = deck(helper, false);
		ServerPlayer player = survivalPlayer(helper);
		Vec3 feet = attach(helper, ship, player, centerFeet(ship).add(1.0, 0.0, 0.5));
		// Vers le haut : la trajectoire balistique qui suit reste au-dessus des murs de la structure.
		ship.setVelocity(new Vector3d(0, 50, 0));
		ship.setAngularVelocity(new Vector3d(0, 0.5, 0));
		helper.runAfterDelay(10, () -> {
			Vec3 localVelocity = new Vec3(0.1, 0.42, -0.2);
			long tick = ship.poseHistory().newest().tick();
			ShipTransform pose = ship.poseHistory().at(tick);
			Vec3 eye = AttachFrames.eyeWorld(pose, feet, player.getEyeHeight());
			// Vitesse du point : v + ω × r recalculée ici à partir de l'historique (formule indépendante du code testé).
			ShipPoseHistory.Entry entry = ship.poseHistory().newest();
			Vector3d r = new Vector3d(eye.x, eye.y, eye.z).sub(entry.pose().position());
			Vector3d omegaCrossR = new Vector3d(entry.angularVelocity()).cross(r);
			Vec3 pointVelocity = new Vec3(entry.velocity().x() + omegaCrossR.x, entry.velocity().y() + omegaCrossR.y, entry.velocity().z() + omegaCrossR.z)
				.scale(ShipPhysics.TICK_SECONDS);
			Vec3 expected = pointVelocity.add(pose.toWorldDir(localVelocity));
			ServerShipAttachments.Session session = ServerShipAttachments.session(player);
			int teleports = session.teleports;
			ServerShipAttachments.onLocalMove(player, new ShipLocalMovePayload(session.lastClientSeq() + 1, session.serverSeq(), -1, tick, feet,
				localVelocity, 0.0F, 0.0F, 0));
			helper.assertTrue(!ShipAttachable.isAttached(player), "toujours attaché après le détachement annoncé");
			helper.assertTrue(player.getDeltaMovement().distanceTo(expected) < 1.0e-6,
				"élan " + player.getDeltaMovement() + " au lieu de " + expected);
			helper.assertTrue(player.getEyePosition().distanceTo(eye) < 1.0e-9, "point de détachement " + player.getEyePosition() + " au lieu de " + eye);
			// Trajectoire balistique vanilla (traînée 0,91 et 0,98, gravité 0,08), annoncée tick par tick comme le client.
			Vec3 position = player.position();
			Vec3 velocity = expected;
			for (int i = 0; i < 20; i++) {
				position = position.add(velocity);
				velocity = new Vec3(velocity.x * 0.91F, (velocity.y - 0.08) * 0.98F, velocity.z * 0.91F);
				player.connection.handleMovePlayer(new ServerboundMovePlayerPacket.Pos(position, false, false));
				// Ce que fait tickPlayer à chaque tick (le joueur fictif n'a pas de connexion tickée).
				player.connection.resetPosition();
			}
			try {
				helper.assertValueEqual(session.teleports, teleports, "téléportations (anticheat vanilla)");
				helper.assertTrue(player.position().distanceTo(position) < 1.0e-6, "trajectoire refusée : " + player.position() + " au lieu de " + position);
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/** Une téléportation détache le joueur (avant le paquet de position). */
	@GameTest(environment = NO_GRAVITY)
	public void teleportDetaches(GameTestHelper helper) {
		ShipEntity ship = deck(helper, false);
		ServerPlayer player = survivalPlayer(helper);
		try {
			attach(helper, ship, player, centerFeet(ship));
			Vec3 target = helper.absoluteVec(new Vec3(6.5, 1.0, 6.5));
			player.connection.teleport(target.x, target.y, target.z, 0.0F, 0.0F);
			helper.assertTrue(!ShipAttachable.isAttached(player), "toujours attaché après une téléportation");
			ServerShipAttachments.Session session = ServerShipAttachments.session(player);
			helper.assertValueEqual(session.lastForcedReason, ServerShipAttachments.Reason.TELEPORT, "raison");
			helper.assertValueEqual(session.teleportsWhileAttached, 1, "téléportations pendant l'attache");
			helper.assertTrue(player.position().distanceTo(target) < 1.0e-9, "destination de la téléportation");
		} finally {
			remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/** Supprimer le vaisseau détache ses joueurs, posés au point du vaisseau où ils étaient. */
	@GameTest(environment = NO_GRAVITY)
	public void deletingTheShipDetaches(GameTestHelper helper) {
		ShipEntity ship = deck(helper, false);
		ServerPlayer player = survivalPlayer(helper);
		try {
			Vec3 feet = attach(helper, ship, player, centerFeet(ship));
			Vec3 expected = AttachFrames.worldPosition(ship.getTransform(), feet, player.getEyeHeight());
			ship.discard();
			helper.assertTrue(!ShipAttachable.isAttached(player), "toujours attaché à un vaisseau supprimé");
			helper.assertValueEqual(ServerShipAttachments.session(player).lastForcedReason, ServerShipAttachments.Reason.SHIP_GONE, "raison");
			helper.assertTrue(player.position().distanceTo(expected) < 1.0e-9, "position au détachement : " + player.position());
		} finally {
			remove(helper, player);
		}
		helper.succeed();
	}

	/** Un joueur mort à bord est détaché en fin de tick. */
	@GameTest(environment = NO_GRAVITY)
	public void deathDetaches(GameTestHelper helper) {
		ShipEntity ship = deck(helper, false);
		ServerPlayer player = survivalPlayer(helper);
		attach(helper, ship, player, centerFeet(ship));
		player.hurtServer(helper.getLevel(), player.damageSources().genericKill(), Float.MAX_VALUE);
		helper.runAfterDelay(1, () -> {
			try {
				helper.assertTrue(player.isDeadOrDying(), "le joueur devrait être mort");
				helper.assertTrue(!ShipAttachable.isAttached(player), "un joueur mort reste attaché");
				helper.assertValueEqual(ServerShipAttachments.session(player).lastForcedReason, ServerShipAttachments.Reason.DEAD, "raison");
			} finally {
				remove(helper, player);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/** Désassembler un vaisseau occupé : le joueur est détaché et posé debout sur les blocs posés, immobile. */
	@GameTest(environment = NO_GRAVITY)
	public void disassemblyLandsPlayersOnTheBlocks(GameTestHelper helper) {
		ShipEntity ship = deck(helper, false);
		ServerPlayer player = survivalPlayer(helper);
		try {
			attach(helper, ship, player, centerFeet(ship));
			ShipOperationResult result = ShipDisassembler.disassemble(ship);
			helper.assertTrue(result.success(), "désassemblage refusé : " + result.message().getString());
			helper.assertTrue(!ShipAttachable.isAttached(player), "toujours attaché après le désassemblage");
			helper.assertValueEqual(ServerShipAttachments.session(player).lastForcedReason, ServerShipAttachments.Reason.DISASSEMBLED, "raison");
			BlockPos below = BlockPos.containing(player.position().subtract(0, 0.5, 0));
			helper.assertTrue(helper.getLevel().getBlockState(below).is(ModBlocks.LIGHT_ARMOR_BLOCK), "bloc sous les pieds : "
				+ helper.getLevel().getBlockState(below));
			helper.assertTrue(Math.abs(player.getY() - (below.getY() + 1.0)) < 1.0e-6, "pieds sur le pont : " + player.position());
			helper.assertTrue(helper.getLevel().noCollision(player, player.getBoundingBox().deflate(1.0e-7)), "joueur dans un bloc");
			helper.assertValueEqual(player.getDeltaMovement(), Vec3.ZERO, "vitesse");
		} finally {
			remove(helper, player);
		}
		helper.succeed();
	}

	/** Le pilote aux commandes qui quitte son poste ne laisse aucune entrée en vigueur (elle aurait survécu 10 ticks). */
	@GameTest(environment = NO_GRAVITY)
	public void pilotInputClearedWhenPilotLeaves(GameTestHelper helper) {
		BlockPos cockpit = new BlockPos(3, 2, 3);
		helper.setBlock(cockpit.below(), ModBlocks.LIGHT_ARMOR_BLOCK);
		Cockpits.place(helper, cockpit, Direction.NORTH);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(cockpit));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		ServerPlayer pilot = survivalPlayer(helper);
		try {
			helper.assertTrue(ship.trySeat(pilot, ship.seats().firstCockpit()) == InteractionResult.SUCCESS, "le pilote doit s'asseoir");
			ship.applyPilotInput(new PilotInput(0, 0, 1, 0, 0, 0), false);
			long now = helper.getLevel().getGameTime();
			helper.assertTrue(!ship.control().inputAt(now).isZero(), "entrée du pilote enregistrée");
			pilot.stopRiding();
			helper.assertTrue(ship.control().inputAt(now).isZero(), "entrée encore en vigueur après la sortie du pilote");
		} finally {
			remove(helper, pilot);
			ship.discard();
		}
		helper.succeed();
	}


	// --- Entités non attachées (étape 8) ---------------------------------------------------------

	/** Un objet lâché au-dessus d'un vaisseau au repos se pose sur le pont (collisions M1). */
	@GameTest(environment = NO_GRAVITY, maxTicks = 80)
	public void droppedItemLandsOnTheDeck(GameTestHelper helper) {
		ShipEntity ship = deck(helper, false);
		ItemEntity item = helper.spawnItem(Items.DIAMOND, new Vec3(3.5, 5.0, 3.5));
		helper.runAfterDelay(60, () -> {
			try {
				double deckTop = helper.absoluteVec(new Vec3(0, DECK_MIN.getY() + 1.0, 0)).y;
				helper.assertTrue(!item.isRemoved(), "objet disparu");
				helper.assertTrue(Math.abs(item.getY() - deckTop) < 0.01, "objet à y = " + item.getY() + " au lieu du pont " + deckTop);
				helper.assertTrue(item.onGround(), "objet posé (au sol)");
			} finally {
				item.discard();
				ship.discard();
			}
			helper.succeed();
		});
	}

	/** Un zombie qui avance contre la coque s'arrête à sa surface. */
	@GameTest(environment = NO_GRAVITY)
	public void zombieStopsAtTheHull(GameTestHelper helper) {
		// Mur flottant de 1 × 3 × 3 (x = 4), au-dessus du sol de la structure.
		for (int y = 1; y <= 3; y++) {
			for (int z = 2; z <= 4; z++) {
				helper.setBlock(new BlockPos(4, y, z), ModBlocks.HEAVY_ARMOR_BLOCK);
			}
		}
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(4, 1, 3)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		Zombie zombie = helper.spawn(EntityTypes.ZOMBIE, new Vec3(3.0, 1.0, 3.5));
		try {
			zombie.move(MoverType.SELF, new Vec3(1.5, 0.0, 0.0));
			double face = helper.absoluteVec(new Vec3(4.0, 0, 0)).x;
			helper.assertTrue(zombie.getBoundingBox().maxX <= face + 1.0e-6, "zombie dans la coque : bord " + zombie.getBoundingBox().maxX + ", coque " + face);
			helper.assertTrue(zombie.getBoundingBox().maxX > face - 1.0e-3, "zombie arrêté avant la coque : " + zombie.getBoundingBox().maxX);
			helper.assertTrue(zombie.horizontalCollision, "collision horizontale signalée");
		} finally {
			zombie.discard();
			ship.discard();
		}
		helper.succeed();
	}

	/**
	 * Un vaisseau à 5 m/s pousse un porte-armure : jamais de recouvrement au tick suivant, et le porte-armure avance. Le vaisseau part
	 * en x = 1, à un bloc du mur de barrières ouest (en x = 0, il le touchait par sa face arrière). Mesure après 20 ticks (5 blocs
	 * parcourus, avant de la coque en x = 7), vol libre vérifié sur tout le trajet : le porte-armure finit à 0,5 bloc du mur de
	 * barrières est (x = 8), qu'il atteindrait vers le 22e tick, la coque à 1 bloc.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 60)
	public void movingShipPushesArmorStand(GameTestHelper helper) {
		for (int y = 1; y <= 3; y++) {
			for (int z = 2; z <= 4; z++) {
				helper.setBlock(new BlockPos(1, y, z), ModBlocks.HEAVY_ARMOR_BLOCK);
			}
		}
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 3)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		ArmorStand stand = helper.spawn(EntityTypes.ARMOR_STAND, new Vec3(3.5, 0.0, 3.5));
		double startX = stand.getX();
		ship.setVelocity(new Vector3d(5.0, 0.0, 0.0));
		IntSupplier contacts = TopologyTests.worldContacts(helper, ship);
		int[] pushedTicks = {0};
		helper.onEachTick(() -> {
			if (ship.isRemoved() || stand.isRemoved()) {
				return;
			}
			ShipTransform pose = ship.getTransform();
			boolean free = ShipLocalCollider.isFree(ship.getStorage(), pose.toLocalAabb(stand.getBoundingBox()).deflate(1.0e-4));
			helper.assertTrue(free, "porte-armure dans la coque : " + stand.position());
			if (stand.getX() > startX + 1.0e-3) {
				pushedTicks[0]++;
			}
		});
		helper.runAfterDelay(20, () -> {
			try {
				helper.assertValueEqual(contacts.getAsInt(), 0, "vol libre, sans contact pendant le trajet");
				helper.assertTrue(pushedTicks[0] > 0 && stand.getX() > startX + 0.5, "porte-armure non poussé : x " + startX + " → " + stand.getX());
			} finally {
				stand.discard();
				ship.discard();
			}
			helper.succeed();
		});
	}

	// --- Sortie de poste (étape 10) --------------------------------------------------------------

	/** Le pilote qui quitte son poste reste à bord : attaché debout à sa première sortie (à droite du siège), en fin de tick. */
	@GameTest(environment = NO_GRAVITY)
	public void seatExitLeavesThePilotStandingAboard(GameTestHelper helper) {
		BlockPos cockpit = new BlockPos(3, 2, 3);
		for (int x = 2; x <= 4; x++) {
			for (int z = 1; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		Cockpits.place(helper, cockpit, Direction.NORTH);
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(cockpit));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity ship = result.ship();
		ServerPlayer pilot = survivalPlayer(helper);
		BlockPos seat = ship.seats().firstCockpit();
		helper.assertTrue(ship.trySeat(pilot, seat) == InteractionResult.SUCCESS, "le pilote doit s'asseoir");
		pilot.stopRiding();
		helper.runAfterDelay(1, () -> {
			try {
				ShipAttachment attachment = ShipAttachable.of(pilot);
				helper.assertTrue(attachment != null && attachment.shipId == ship.getId(), "pilote non attaché après la sortie");
				// À droite du siège, première sortie du poste de 6 cases (nez devant, masse arrière derrière).
				BlockPos exit = seat.east();
				helper.assertTrue(attachment.feet.distanceTo(new Vec3(exit.getX() + 0.5, exit.getY() + 0.1, exit.getZ() + 0.5)) < 1.0e-6,
					"pieds locaux " + attachment.feet + " au lieu de la première sortie du poste " + exit);
				helper.assertTrue(Math.abs(Mth.wrapDegrees(attachment.yaw - 180.0F)) < 1.0e-3, "regard local dans l'axe du poste : " + attachment.yaw);
			} finally {
				remove(helper, pilot);
				ship.discard();
			}
			helper.succeed();
		});
	}

	/**
	 * Transfert : un joueur attaché au vaisseau A revendique le vaisseau B voisin au tick suivant (une revendication par tick
	 * en multijoueur, audit 1.H2) ; le serveur l'attache à B.
	 */
	@GameTest(environment = NO_GRAVITY)
	public void claimingAnotherShipTransfersTheAttachment(GameTestHelper helper) {
		// Deux ponts séparés d'un bloc de vide (x = 4) : vaisseaux distincts.
		for (int z = 2; z <= 4; z++) {
			for (int x = 1; x <= 3; x++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
				helper.setBlock(new BlockPos(x + 4, 1, z), ModBlocks.HEAVY_ARMOR_BLOCK);
			}
		}
		ShipOperationResult first = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(2, 1, 3)));
		ShipOperationResult second = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(6, 1, 3)));
		helper.assertTrue(first.success() && second.success(), "assemblage refusé");
		ShipEntity shipA = first.ship();
		ShipEntity shipB = second.ship();
		ServerPlayer player = survivalPlayer(helper);
		attach(helper, shipA, player, centerOfThree(shipA));
		helper.runAfterDelay(1, () -> {
			try {
				// Le joueur passe sur B : pieds au-dessus de son centre, position monde mise à jour comme par le client.
				Vec3 feetB = centerOfThree(shipB);
				Vec3 world = AttachFrames.worldPosition(shipB.getTransform(), feetB, player.getEyeHeight());
				ShipAttachment onA = ShipAttachable.of(player);
				helper.assertTrue(onA != null && onA.shipId == shipA.getId(), "attache à A perdue avant le transfert");
				onA.feet = shipA.getTransform().toLocal(world);
				player.snapTo(world.x, world.y, world.z, 0.0F, 0.0F);
				int seq = ServerShipAttachments.session(player).lastClientSeq() + 1;
				ServerShipAttachments.onLocalMove(player, move(player, shipB, seq, feetB, Vec3.ZERO, ShipLocalMovePayload.ON_GROUND));
				ShipAttachment attachment = ShipAttachable.of(player);
				helper.assertTrue(attachment != null && attachment.shipId == shipB.getId(), "transfert refusé : " + (attachment == null ? "détaché"
					: "toujours sur " + attachment.shipId));
				helper.assertValueEqual(ServerShipAttachments.attachedTo(shipA).size(), 0, "joueurs restant attachés à A");
			} finally {
				remove(helper, player);
				shipA.discard();
				shipB.discard();
			}
			helper.succeed();
		});
	}

	/** Centre du dessus d'un pont de 3 × 3 (repère local). */
	private static Vec3 centerOfThree(ShipEntity ship) {
		var bounds = ship.getStorage().bounds();
		return new Vec3(bounds.minX() + 1.5, bounds.minY() + 1.0, bounds.minZ() + 1.5);
	}

	// --- Jetpack à bord (P5) -------------------------------------------------------------------------

	/** Pont 5×5 avec un pilier de 6 blocs dans un coin : le volume du vaisseau monte bien au-dessus du pont. */
	private static ShipEntity tallDeck(GameTestHelper helper) {
		for (int y = 1; y <= 6; y++) {
			helper.setBlock(DECK_MIN.offset(0, y, 0), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		return deck(helper, false);
	}

	/** Place le joueur à {@code feet} (repère local) et revendique l'attache ; renvoie vrai si elle est acceptée. */
	private static boolean claimAt(ShipEntity ship, ServerPlayer player, Vec3 feet) {
		Vec3 world = AttachFrames.worldPosition(ship.getTransform(), feet, player.getEyeHeight());
		player.snapTo(world.x, world.y, world.z, 0.0F, 10.0F);
		int seq = ServerShipAttachments.session(player).lastClientSeq() + 1;
		ServerShipAttachments.onLocalMove(player, move(player, ship, seq, feet, Vec3.ZERO, 0));
		return ShipAttachable.isAttached(player);
	}

	/** Revendication sans appui, 4 blocs au-dessus du pont : refusée à pied, acceptée jetpack allumé (la zone suffit). */
	@GameTest(environment = NO_GRAVITY)
	public void jetpackClaimNeedsNoSupport(GameTestHelper helper) {
		ShipEntity ship = tallDeck(helper);
		ServerPlayer walker = survivalPlayer(helper);
		ServerPlayer flyer = survivalPlayer(helper);
		try {
			Vec3 high = centerFeet(ship).add(0.0, 4.0, 0.0);
			helper.assertTrue(!claimAt(ship, walker, high), "à pied, sans appui à moins de 3 blocs : refusée");
			SuitService.runtime(flyer).set(SuitState.JETPACK_ON, true);
			helper.assertTrue(claimAt(ship, flyer, high), "en jetpack : acceptée");
		} finally {
			remove(helper, walker);
			remove(helper, flyer);
			ship.discard();
		}
		helper.succeed();
	}

	/** En jetpack à bord : un pas de 1,0 bloc par tick (vitesse maximale du jetpack) est accepté, un pas de 2,5 est corrigé. */
	@GameTest(environment = NO_GRAVITY)
	public void jetpackStepsAreValidatedLikeWalking(GameTestHelper helper) {
		ShipEntity ship = tallDeck(helper);
		ServerPlayer player = survivalPlayer(helper);
		try {
			SuitService.runtime(player).set(SuitState.JETPACK_ON, true);
			Vec3 start = centerFeet(ship).add(0.0, 3.0, 0.0);
			helper.assertTrue(claimAt(ship, player, start), "attache en jetpack");
			int seq = ServerShipAttachments.session(player).lastClientSeq();
			Vec3 step = start.add(1.0, 0.0, 0.0);
			ServerShipAttachments.onLocalMove(player, move(player, ship, seq, step, new Vec3(1.0, 0.0, 0.0), 0));
			helper.assertValueEqual(ShipAttachable.of(player).feet, step, "pas de 1,0 accepté");
			helper.assertValueEqual(ServerShipAttachments.session(player).corrections, 0, "aucune correction");
			ServerShipAttachments.onLocalMove(player, move(player, ship, seq, step.add(-2.5, 0.0, 0.0), new Vec3(-2.5, 0.0, 0.0), 0));
			helper.assertValueEqual(ServerShipAttachments.session(player).corrections, 1, "pas de 2,5 corrigé");
			helper.assertValueEqual(ShipAttachable.of(player).feet, step, "position locale inchangée");
		} finally {
			remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}

	/** Descente en jetpack de 4 blocs jusqu'au pont : aucune chute locale cumulée, aucun dégât à l'atterrissage. */
	@GameTest(environment = NO_GRAVITY)
	public void jetpackDescentAccumulatesNoLocalFall(GameTestHelper helper) {
		ShipEntity ship = tallDeck(helper);
		ServerPlayer player = survivalPlayer(helper);
		try {
			SuitService.runtime(player).set(SuitState.JETPACK_ON, true);
			Vec3 deck = centerFeet(ship);
			helper.assertTrue(claimAt(ship, player, deck.add(0.0, 4.0, 0.0)), "attache en jetpack");
			float health = player.getHealth();
			int seq = ServerShipAttachments.session(player).lastClientSeq();
			for (int i = 1; i <= 8; i++) {
				Vec3 feet = deck.add(0.0, 4.0 - 0.5 * i, 0.0);
				ServerShipAttachments.onLocalMove(player, move(player, ship, seq, feet, new Vec3(0.0, -0.5, 0.0), i == 8 ? ShipLocalMovePayload.ON_GROUND : 0));
			}
			helper.assertValueEqual(ShipAttachable.of(player).feet, deck, "posé sur le pont");
			helper.assertValueEqual(player.getHealth(), health, "aucun dégât de chute en jetpack");
		} finally {
			remove(helper, player);
			ship.discard();
		}
		helper.succeed();
	}
}
