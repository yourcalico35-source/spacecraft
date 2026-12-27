package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.multicell.AutoOrientation;
import com.spacecraft.content.block.ship.ThrusterType;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.link.GridLinkTable;
import com.spacecraft.network.ShipServerHandlers;
import com.spacecraft.network.payload.PilotInputPayload;
import com.spacecraft.network.payload.PilotStatusPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.SESound;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.control.PilotInput;
import com.spacecraft.ship.control.ShipController;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockSettings;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.GrabStrain;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.dock.ShipCluster;
import com.spacecraft.ship.dock.ShipDockState;
import com.spacecraft.ship.physics.AtmosphereModel;
import com.spacecraft.ship.storage.ShipBlockStorage;
import com.spacecraft.test.OwnershipGameTests.Cast;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.gametest.framework.GameTestSequence;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Remorquage par patin (P8_DESIGN §5.6, chantier « magnetic-tow ») : la plaque magnétique du remorqueur T de A saisit avec la touche P
 * l'épave W de B (autre équipage) ; lien {@code GRAB}, côté du patin chez T, côté du pont chez W ; le groupe se pilote depuis T
 * (exemption de la règle 2.C1 pour le seul vaisseau saisi), la propriété ne change pas. Seul qui peut modifier T libère la prise.
 * Refus : épave ancrée ou amarrée, zone protégée (mod de protection, mode aventure), règle « casser les biens d'autrui » fausse.
 * Le lien survit à une sauvegarde. Non-régression 2.C1 : un vaisseau public posé à la main sur un vaisseau possédé laisse un
 * étranger sans commandes. Lots {@code ship_protection} (protection active, gravité des vaisseaux coupée) et {@code ownership_coop}.
 * Force de rupture (lots {@code grab_breakaway}, {@code _sized}, {@code _still} et {@code _shear}, un par test : chacun
 * change {@code docking.grab_break_force_kn}, remis au démontage) : le pilote saisi s'arrache en poussant au-delà de la tenue des
 * patins pendant {@code BREAKAWAY_TICKS} ticks d'affilée, pas en dessous, ni sans pilote, ni sans propulseur fonctionnel, ni d'une
 * prise incassable ; remorqueur tourné et deux patins. Règles de la revue (tête d'articulation, contre-saisie, automates, occupants,
 * groupe statique) : {@code GrabTowRulesGameTests}.
 */
public class GrabTowGameTests {
	private static final String PROTECTION = "spacecraft-test:ship_protection";
	private static final String COOP = "spacecraft-test:ownership_coop";
	/** Plaque du remorqueur (local), tournée vers le bas, et son poste juste au-dessus. */
	static final BlockPos PLATE = BlockPos.ZERO;
	static final BlockPos TOW_SEAT = new BlockPos(0, 1, 0);
	/** Poste de l'épave (local) : coin du pont, loin du remorqueur. */
	static final BlockPos WRECK_SEAT = new BlockPos(0, 1, 0);
	/** Connecteur de l'épave (local) : coin opposé du pont, tourné vers l'est. */
	static final BlockPos WRECK_CONNECTOR = new BlockPos(4, 0, 4);
	/** Origines (structure) : pont 5 × 5 de l'épave, remorqueur posé en son milieu. */
	static final BlockPos WRECK_ORIGIN = new BlockPos(1, 1, 1);
	static final BlockPos TOW_ORIGIN = new BlockPos(3, 2, 3);
	/** Ticks de remorquage à 20 m/s en virage. */
	private static final int TOW_TICKS = 20;
	private static final String GRAB_DOCKED = "message.spacecraft.dock.grab_docked";
	private static final String GRAB_PROTECTED = "message.spacecraft.dock.grab_protected";
	private static final String GRAB_HELD = "message.spacecraft.dock.grab_held";

	/** « Mod de protection » de test : joueurs refusés partout (clic droit simulé de l'amarrage compris). */
	private static final Set<UUID> DENY_USE = ConcurrentHashMap.newKeySet();

	static {
		UseBlockCallback.EVENT.register((player, level, hand, hit) -> DENY_USE.contains(player.getUUID()) ? InteractionResult.FAIL : InteractionResult.PASS);
	}

	// --- Aides -----------------------------------------------------------------------------------------------------

	/** Remorqueur et épave du scénario. */
	record Grab(ShipEntity tow, ShipEntity wreck) {
	}

	static Cast cast(GameTestHelper helper) {
		return OwnershipGameTests.cast(helper, new BlockPos(0, 1, 7));
	}

	/** Mise en place d'un test : le scénario se referme si elle échoue. */
	static <T> T setup(GameTestHelper helper, Cast cast, Supplier<T> body) {
		try {
			return body.get();
		} catch (RuntimeException | Error failure) {
			cast.close(helper);
			throw failure;
		}
	}

	static BlockState facing(net.minecraft.world.level.block.Block block, Direction direction) {
		return block.defaultBlockState().setValue(SEBlock.FACING, direction);
	}

	/** Remorqueur : plaque magnétique tournée vers le bas, poste au-dessus. */
	static ShipBlockStorage towStorage() {
		return DockingTests.blocks(PLATE, facing(ModBlocks.MAGNETIC_PLATE, Direction.DOWN), TOW_SEAT, facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
	}

	/** Épave : pont 5 × 5 d'armure légère, poste au coin ; connecteur au coin opposé si {@code connector}. */
	static ShipBlockStorage wreckStorage(boolean connector) {
		ShipBlockStorage deck = new ShipBlockStorage();
		for (int x = 0; x < 5; x++) {
			for (int z = 0; z < 5; z++) {
				deck.setBlockState(new BlockPos(x, 0, z), DockingTests.armor());
			}
		}
		deck.setBlockState(WRECK_SEAT, facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
		if (connector) {
			deck.setBlockState(WRECK_CONNECTOR, DockingTests.connector(Direction.EAST));
		}
		return deck;
	}

	/** Épave de {@code wreckOwner} et remorqueur de {@code towOwner} posé dessus (null : public), retirés à la fermeture du scénario. */
	static Grab spawn(GameTestHelper helper, Cast cast, ServerPlayer towOwner, ServerPlayer wreckOwner, boolean connector) {
		ShipEntity wreck = DockingTests.spawn(helper, wreckStorage(connector), WRECK_ORIGIN);
		cast.later(wreck, wreck::discard);
		ShipEntity tow = DockingTests.spawn(helper, towStorage(), TOW_ORIGIN);
		cast.later(tow, tow::discard);
		if (towOwner != null) {
			tow.setOwner(towOwner.getUUID(), towOwner.getScoreboardName());
		}
		if (wreckOwner != null) {
			wreck.setOwner(wreckOwner.getUUID(), wreckOwner.getScoreboardName());
		}
		tow.wakeUp();
		return new Grab(tow, wreck);
	}

	/** Touche P du pilote aux commandes de {@code ship}. */
	static void press(ServerPlayer player, ShipEntity ship) {
		ShipServerHandlers.onPilotInput(player, new PilotInputPayload(ship.getId(), PilotInput.ZERO, PilotInputPayload.FLAG_TOGGLE_LOCK));
	}

	/** Commande du pilote aux commandes de {@code ship} (entrée non numérotée). */
	static void pilot(ServerPlayer player, ShipEntity ship, PilotInput input) {
		ShipServerHandlers.onPilotInput(player, new PilotInputPayload(ship.getId(), input, 0));
	}

	/** Un patin du vaisseau touche un autre vaisseau, lentement, sans y être verrouillé (HUD : « train au contact »). */
	static boolean ready(ShipEntity ship) {
		return (DockingService.hudFlags(ship) & PilotStatusPayload.GEAR_READY) != 0;
	}

	/** Liens de saisie des deux côtés : {@code mode}, côté du patin chez le remorqueur, côté du pont chez l'épave. */
	static void assertGrabbed(GameTestHelper helper, Grab grab, DockLink.LockMode mode) {
		DockLink pad = grab.tow().dock().linkAt(DockLink.Kind.GEAR, PLATE);
		helper.assertTrue(pad != null && pad.mode() == mode && pad.side() == DockLink.GearSide.PAD, "lien du remorqueur : " + pad);
		DockLink deck = grab.wreck().dock().linkAt(DockLink.Kind.GEAR, pad.otherPos());
		helper.assertTrue(deck != null && deck.mode() == mode && deck.side() == DockLink.GearSide.DECK, "lien de l'épave : " + deck);
	}

	static boolean free(Grab grab) {
		return !grab.tow().dock().hasLinks() && !grab.wreck().dock().hasLinks();
	}

	// --- Saisie et remorquage --------------------------------------------------------------------------------------

	/**
	 * Remorquage à 20 m/s en virage : T (A) posé sur W (B, sans pilote), aucun verrouillage automatique ; A appuie sur P : liens
	 * {@code GRAB}, groupe dynamique, A garde ses commandes. Repère du groupe lancé à 20 m/s vers le haut et 0,5 rad/s de lacet, avec
	 * une entrée de A à chaque tick pendant {@value #TOW_TICKS} ticks : liens gardés, T membre de commande, entrée de A gardée, pose
	 * relative fixe, les deux vaisseaux à plus de 19 m/s ; W reste à B, n'est pas une sous-grille et ne partage aucun réseau avec T.
	 */
	@GameTest(environment = PROTECTION, skyAccess = true, maxTicks = 200)
	public void towsEnemyWreckAt20msInTurn(GameTestHelper helper) {
		Cast cast = cast(helper);
		Grab grab = setup(helper, cast, () -> spawn(helper, cast, cast.a, cast.b, false));
		ShipEntity tow = grab.tow();
		ShipEntity wreck = grab.wreck();
		LocalTransform[] locked = new LocalTransform[1];
		double[] worst = new double[1];
		helper.startSequence()
			.thenExecute(cast.guard(helper, () ->
				helper.assertValueEqual(tow.trySeat(cast.a, TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur")))
			.thenWaitUntil(() -> helper.assertTrue(ready(tow), "plaque pas encore au contact de l'épave"))
			.thenExecuteAfter(ShipSettings.parkTicks + 5, cast.guard(helper, () -> {
				helper.assertTrue(free(grab), "verrouillage automatique sur l'épave d'un autre équipage");
				press(cast.a, tow);
			}))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "A n'a pas saisi l'épave"))
			.thenExecute(cast.guard(helper, () -> {
				assertGrabbed(helper, grab, DockLink.LockMode.GRAB);
				ShipCluster cluster = DockingTests.cluster(tow);
				helper.assertTrue(cluster != null && cluster.contains(wreck) && cluster.isDynamic(), "groupe dynamique : " + cluster);
				helper.assertTrue(!DockingService.barredFromCommand(tow), "A privé de commandes par l'épave saisie");
				locked[0] = DockingTests.relative(tow, wreck);
				cluster.frame().setVelocity(new Vector3d(0.0, 20.0, 0.0));
				cluster.frame().setAngularVelocity(new Vector3d(0.0, 0.5, 0.0));
			}))
			.thenExecuteFor(TOW_TICKS, cast.guard(helper, () -> {
				pilot(cast.a, tow, new PilotInput(0.0F, 0.0F, 1.0F, 0.0F, 0.0F, 0.0F));
				helper.assertTrue(tow.dock().hasLinks() && wreck.dock().hasLinks(), "prise perdue pendant le remorquage");
				worst[0] = Math.max(worst[0], DockingTests.deviation(DockingTests.relative(tow, wreck), locked[0]));
			}))
			.thenExecute(cast.last(helper, () -> {
				ShipCluster cluster = DockingTests.cluster(tow);
				helper.assertTrue(cluster != null && cluster.controlMember() == tow, "T ne commande pas le groupe : " + cluster);
				helper.assertTrue(!tow.control().inputAt(helper.getLevel().getGameTime()).isZero(), "entrée de A remise à zéro");
				double tolerance = DockingTests.precision(wreck);
				helper.assertTrue(worst[0] < tolerance, "l'épave ne suit pas T : écart " + worst[0] + " (tolérance " + tolerance + ")");
				helper.assertTrue(tow.getVelocity().length() > 19.0 && wreck.getVelocity().length() > 19.0,
					"vitesses : " + tow.getVelocity() + " / " + wreck.getVelocity());
				helper.assertTrue(cast.b.getUUID().equals(wreck.owner()), "l'épave a changé de propriétaire : " + wreck.owner());
				helper.assertTrue(!wreck.dock().isSubgrid(), "épave comptée comme sous-grille");
				GridLinkTable table = GridLinkTable.of(helper.getLevel());
				helper.assertTrue(table == null || table.pairs().stream().noneMatch(pair -> pair.a().ship() == tow && pair.b().ship() == wreck
					|| pair.a().ship() == wreck && pair.b().ship() == tow), "réseaux partagés entre T et l'épave");
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	/** B s'assoit dans son épave saisie et appuie sur P : toujours liée (« seul le remorqueur libère ») ; A appuie sur P : libérée. */
	@GameTest(environment = PROTECTION, maxTicks = 160)
	public void keyReleasesGrabButCaptiveCannot(GameTestHelper helper) {
		Cast cast = cast(helper);
		Grab grab = setup(helper, cast, () -> spawn(helper, cast, cast.a, cast.b, false));
		ShipEntity tow = grab.tow();
		ShipEntity wreck = grab.wreck();
		helper.startSequence()
			.thenExecute(cast.guard(helper, () ->
				helper.assertValueEqual(tow.trySeat(cast.a, TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur")))
			.thenWaitUntil(() -> helper.assertTrue(ready(tow), "plaque pas encore au contact de l'épave"))
			.thenExecute(() -> press(cast.a, tow))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "A n'a pas saisi l'épave"))
			.thenExecute(cast.guard(helper, () -> {
				assertGrabbed(helper, grab, DockLink.LockMode.GRAB);
				helper.assertValueEqual(wreck.trySeat(cast.b, WRECK_SEAT), InteractionResult.SUCCESS, "B aux commandes de son épave");
			}))
			.thenExecuteAfter(2, cast.guard(helper, () -> {
				helper.assertTrue(DockingService.barredFromCommand(wreck), "B commande le groupe de A");
				helper.assertTrue(!DockingService.barredFromCommand(tow), "A privé de commandes");
				press(cast.b, wreck);
			}))
			.thenExecuteAfter(4, cast.guard(helper, () -> {
				assertGrabbed(helper, grab, DockLink.LockMode.GRAB);
				helper.assertTrue(cast.b.shown(GRAB_HELD), "B n'est pas prévenu : " + cast.b.overlays);
				press(cast.a, tow);
			}))
			.thenWaitUntil(() -> helper.assertTrue(free(grab), "A n'a pas libéré l'épave"))
			.thenExecute(cast.last(helper, () -> {
				helper.assertTrue(DockingTests.cluster(tow) == null && DockingTests.cluster(wreck) == null, "groupe gardé");
				cast.a.stopRiding();
				cast.b.stopRiding();
			}))
			.thenSucceed();
	}

	/**
	 * Épave ancrée de B : P ne la saisit pas (« ancré, station ou déjà amarré »). Non-régression : station ancrée de A, P la verrouille à
	 * la main ({@code MANUAL}). Épave de B libre, mais reliée par connecteur à un autre vaisseau : P ne la saisit pas.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 200)
	public void anchoredStationCannotBeGrabbed(GameTestHelper helper) {
		Cast cast = cast(helper);
		Grab grab = setup(helper, cast, () -> {
			Grab spawned = spawn(helper, cast, cast.a, cast.b, true);
			spawned.wreck().setAnchored(true);
			return spawned;
		});
		ShipEntity tow = grab.tow();
		ShipEntity wreck = grab.wreck();
		helper.startSequence()
			.thenExecute(cast.guard(helper, () ->
				helper.assertValueEqual(tow.trySeat(cast.a, TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur")))
			.thenWaitUntil(() -> helper.assertTrue(ready(tow), "plaque pas encore au contact de la station"))
			.thenExecute(() -> press(cast.a, tow))
			.thenExecuteAfter(4, cast.guard(helper, () -> {
				helper.assertTrue(free(grab), "station ancrée de B saisie");
				helper.assertTrue(cast.a.shown(GRAB_DOCKED), "A n'est pas prévenu : " + cast.a.overlays);
				cast.a.clearMessages();
				// Non-régression : sa propre station ancrée se verrouille à la main, comme avant.
				wreck.setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
				press(cast.a, tow);
			}))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "station de A pas verrouillée par P"))
			.thenExecute(cast.guard(helper, () -> {
				assertGrabbed(helper, grab, DockLink.LockMode.MANUAL);
				press(cast.a, tow);
			}))
			.thenWaitUntil(() -> helper.assertTrue(free(grab), "station de A pas libérée par P"))
			.thenExecute(cast.guard(helper, () -> {
				wreck.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
				wreck.setAnchored(false);
				ShipEntity other = DockingTests.spawn(helper, DockingTests.simpleB(), WRECK_ORIGIN.offset(WRECK_CONNECTOR).east());
				cast.later(other, other::discard);
				helper.assertValueEqual(DockingTests.docking(helper).lockForTests(wreck, WRECK_CONNECTOR, other, DockingTests.CONNECTOR_B),
					DockingService.LockResult.LOCKED, "épave amarrée par connecteur");
				ShipCluster cluster = DockingTests.cluster(wreck);
				helper.assertTrue(cluster != null && cluster.isDynamic() && cluster.contains(other), "groupe de l'épave : " + cluster);
			}))
			.thenExecuteAfter(3, () -> press(cast.a, tow))
			.thenExecuteAfter(4, cast.last(helper, () -> {
				helper.assertTrue(!tow.dock().hasLinks() && wreck.dock().links().stream().noneMatch(link -> link.kind() == DockLink.Kind.GEAR),
					"épave amarrée par connecteur saisie");
				helper.assertTrue(cast.a.shown(GRAB_DOCKED), "A n'est pas prévenu : " + cast.a.overlays);
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	/**
	 * Zone protégée (« mod de protection » de test qui refuse A) : P ne saisit pas l'épave ; refus levé : saisie, puis P la libère ;
	 * A en mode aventure : pas de saisie.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 200)
	public void protectedZoneIsRespected(GameTestHelper helper) {
		Cast cast = cast(helper);
		Grab grab = setup(helper, cast, () -> spawn(helper, cast, cast.a, cast.b, false));
		ShipEntity tow = grab.tow();
		helper.startSequence()
			.thenExecute(cast.guard(helper, () ->
				helper.assertValueEqual(tow.trySeat(cast.a, TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur")))
			.thenWaitUntil(() -> helper.assertTrue(ready(tow), "plaque pas encore au contact de l'épave"))
			.thenExecute(() -> {
				DENY_USE.add(cast.a.getUUID());
				press(cast.a, tow);
			})
			.thenExecuteAfter(4, cast.guard(helper, () -> {
				DENY_USE.remove(cast.a.getUUID());
				helper.assertTrue(free(grab), "épave saisie en zone protégée");
				helper.assertTrue(cast.a.shown(GRAB_PROTECTED), "A n'est pas prévenu : " + cast.a.overlays);
				cast.a.clearMessages();
				press(cast.a, tow);
			}))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "refus levé : A n'a pas saisi l'épave"))
			.thenExecute(cast.guard(helper, () -> {
				assertGrabbed(helper, grab, DockLink.LockMode.GRAB);
				press(cast.a, tow);
			}))
			.thenWaitUntil(() -> helper.assertTrue(free(grab), "A n'a pas libéré l'épave"))
			// Groupe dissous après le balayage des patins : la plaque se retrouve au contact au balayage suivant.
			.thenWaitUntil(() -> helper.assertTrue(ready(tow), "plaque plus au contact de l'épave"))
			.thenExecute(cast.guard(helper, () -> {
				cast.a.setGameMode(GameType.ADVENTURE);
				helper.assertTrue(!cast.a.mayBuild(), "A en mode aventure");
				press(cast.a, tow);
			}))
			.thenExecuteAfter(4, cast.last(helper, () -> {
				cast.a.setGameMode(GameType.SURVIVAL);
				helper.assertTrue(free(grab), "épave saisie en mode aventure");
				helper.assertTrue(cast.a.shown(GRAB_PROTECTED), "A n'est pas prévenu : " + cast.a.overlays);
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	/** Serveur coopératif (règle « casser les biens d'autrui » fausse) : P ne saisit pas l'épave de B, refus au nom de B. */
	@GameTest(environment = COOP, maxTicks = 120)
	public void coopRuleForbidsGrab(GameTestHelper helper) {
		Cast cast = cast(helper);
		Grab grab = setup(helper, cast, () -> spawn(helper, cast, cast.a, cast.b, false));
		ShipEntity tow = grab.tow();
		helper.startSequence()
			.thenExecute(cast.guard(helper, () ->
				helper.assertValueEqual(tow.trySeat(cast.a, TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur")))
			.thenWaitUntil(() -> helper.assertTrue(ready(tow), "plaque pas encore au contact de l'épave"))
			.thenExecute(() -> press(cast.a, tow))
			.thenExecuteAfter(4, cast.last(helper, () -> {
				helper.assertTrue(free(grab), "épave saisie malgré la règle coopérative");
				helper.assertTrue(cast.a.denied("message.spacecraft.dock.denied", cast.b.getScoreboardName()), "refus au nom de B : " + cast.a.overlays);
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	/**
	 * Prise sauvegardée puis relue (remorqueur et épave déchargés avec leur chunk, puis relus de leur NBT) : {@code mode: "grab"} et
	 * {@code side} écrits ; mêmes modes et côtés relus, groupe reformé, même pose relative à 1e-6 près, aucun des deux sans lien.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 160)
	public void grabSurvivesSaveAndReload(GameTestHelper helper) {
		Cast cast = cast(helper);
		Grab grab = setup(helper, cast, () -> spawn(helper, cast, cast.a, cast.b, false));
		ShipEntity[] reloaded = new ShipEntity[2];
		LocalTransform[] before = new LocalTransform[1];
		helper.startSequence()
			.thenExecute(cast.guard(helper, () ->
				helper.assertValueEqual(grab.tow().trySeat(cast.a, TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur")))
			.thenWaitUntil(() -> helper.assertTrue(ready(grab.tow()), "plaque pas encore au contact de l'épave"))
			.thenExecute(() -> press(cast.a, grab.tow()))
			.thenWaitUntil(() -> helper.assertTrue(grab.tow().dock().hasLinks(), "A n'a pas saisi l'épave"))
			.thenExecute(cast.guard(helper, () -> {
				assertGrabbed(helper, grab, DockLink.LockMode.GRAB);
				cast.a.stopRiding();
				before[0] = DockingTests.relative(grab.tow(), grab.wreck());
				CompoundTag savedTow = DockingGameTests.save(helper, grab.tow());
				CompoundTag savedWreck = DockingGameTests.save(helper, grab.wreck());
				CompoundTag towLink = savedTow.getCompoundOrEmpty(ShipDockState.NBT_KEY).getListOrEmpty("links").getCompoundOrEmpty(0);
				CompoundTag wreckLink = savedWreck.getCompoundOrEmpty(ShipDockState.NBT_KEY).getListOrEmpty("links").getCompoundOrEmpty(0);
				helper.assertTrue(towLink.getStringOr("mode", "").equals("grab") && towLink.getStringOr("side", "").equals("pad"),
					"NBT du remorqueur : " + towLink);
				helper.assertTrue(wreckLink.getStringOr("mode", "").equals("grab") && wreckLink.getStringOr("side", "").equals("deck"),
					"NBT de l'épave : " + wreckLink);
				grab.tow().remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
				grab.wreck().remove(Entity.RemovalReason.UNLOADED_TO_CHUNK);
				reloaded[0] = cast.later(DockingGameTests.reload(helper, savedTow), () -> reloaded[0].discard());
				reloaded[1] = cast.later(DockingGameTests.reload(helper, savedWreck), () -> reloaded[1].discard());
			}))
			.thenExecuteAfter(4, cast.last(helper, () -> {
				Grab again = new Grab(reloaded[0], reloaded[1]);
				assertGrabbed(helper, again, DockLink.LockMode.GRAB);
				ShipCluster cluster = DockingTests.cluster(again.tow());
				helper.assertTrue(cluster != null && cluster.contains(again.wreck()) && cluster.isDynamic(), "groupe reformé : " + cluster);
				double deviation = DockingTests.deviation(DockingTests.relative(again.tow(), again.wreck()), before[0]);
				helper.assertTrue(deviation < 1.0e-6, "pose relative : écart " + deviation);
				helper.assertTrue(!again.tow().dock().isEmpty() && !again.wreck().dock().isEmpty(), "un vaisseau saisi ou remorqueur sans lien");
				helper.assertTrue(cast.b.getUUID().equals(again.wreck().owner()), "propriétaire de l'épave relu : " + again.wreck().owner());
			}))
			.thenSucceed();
	}

	/**
	 * Non-régression 2.C1 : vaisseau public P posé à la main (P de A, verrou {@code MANUAL}) sur le vaisseau de A ; B, étranger, s'assoit
	 * dans P : toujours privé de commandes (l'exemption ne vaut que pour une saisie), son entrée remise à zéro, prévenu.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 200)
	public void publicShipPlacedByHandKeepsStrangerBarred(GameTestHelper helper) {
		Cast cast = cast(helper);
		Grab grab = setup(helper, cast, () -> spawn(helper, cast, null, cast.a, false));
		ShipEntity tow = grab.tow();
		ShipEntity owned = grab.wreck();
		helper.startSequence()
			.thenExecute(cast.guard(helper, () ->
				helper.assertValueEqual(tow.trySeat(cast.a, TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du vaisseau public")))
			// A, aux commandes du vaisseau public, consent au verrouillage automatique sur son vaisseau ; P le libère puis le pose à la main.
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "pas de verrouillage automatique"))
			.thenExecute(() -> press(cast.a, tow))
			.thenWaitUntil(() -> helper.assertTrue(free(grab), "P n'a pas libéré le vaisseau public"))
			.thenExecuteAfter(2, () -> press(cast.a, tow))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "P n'a pas reverrouillé le vaisseau public"))
			.thenExecute(cast.guard(helper, () -> {
				assertGrabbed(helper, grab, DockLink.LockMode.MANUAL);
				cast.a.stopRiding();
				helper.assertValueEqual(tow.trySeat(cast.b, TOW_SEAT), InteractionResult.SUCCESS, "B s'assoit dans le vaisseau public");
			}))
			.thenExecuteFor(5, () -> pilot(cast.b, tow, new PilotInput(0.0F, 1.0F, 1.0F, 0.0F, 0.0F, 0.0F)))
			.thenExecute(cast.last(helper, () -> {
				helper.assertTrue(tow.dock().hasLinks() && owned.dock().hasLinks(), "verrou posé à la main perdu");
				helper.assertTrue(DockingService.barredFromCommand(tow), "B commande le groupe qui porte le vaisseau de A");
				helper.assertTrue(tow.control().inputAt(helper.getLevel().getGameTime()).isZero(), "entrée de B gardée");
				helper.assertTrue(cast.b.heard(DockingService.BARRED_MESSAGE), "B n'est pas prévenu : " + cast.b.overlays);
				cast.b.stopRiding();
			}))
			.thenSucceed();
	}

	// --- Arrachement (un lot par test : la force de rupture y change en cours de test) ------------------------------

	/** Lots de l'arrachement : chacun seul à changer {@code docking.grab_break_force_kn} pendant qu'il joue (remise au démontage). */
	private static final String BREAKAWAY = "spacecraft-test:grab_breakaway";
	private static final String BREAKAWAY_SIZED = "spacecraft-test:grab_breakaway_sized";
	private static final String BREAKAWAY_STILL = "spacecraft-test:grab_breakaway_still";
	private static final String BREAKAWAY_SHEAR = "spacecraft-test:grab_breakaway_shear";
	/** Épave qui lutte, bâtie dans le monde puis assemblée (structure) : pont 5 × 5 en y = 3, poste, batterie. */
	static final BlockPos STRUGGLER_SEAT = new BlockPos(1, 4, 1);
	static final BlockPos STRUGGLER_BATTERY = new BlockPos(2, 4, 1);
	/** Propulseur atmosphérique sous le pont, tuyère vers le bas (il pousse vers le haut), au coin opposé au remorqueur. */
	static final BlockPos STRUGGLER_THRUSTER = new BlockPos(5, 2, 5);
	/** Remorqueur sous l'épave : armure, plaque tournée vers le haut au-dessus, poste à côté. */
	static final BlockPos UNDER_TOW_ORIGIN = new BlockPos(3, 1, 3);
	static final BlockPos UNDER_PLATE = new BlockPos(0, 1, 0);
	static final BlockPos UNDER_SEAT = new BlockPos(1, 0, 0);
	/** Poussée « monter » du pilote saisi : à l'opposé du remorqueur. */
	static final PilotInput PUSH_UP = new PilotInput(0.0F, 1.0F, 0.0F, 0.0F, 0.0F, 0.0F);
	/** Poussée vers l'ouest (poste tourné vers le nord : « droite » négative). */
	static final PilotInput PUSH_WEST = new PilotInput(-1.0F, 0.0F, 0.0F, 0.0F, 0.0F, 0.0F);
	/** Ticks de poussée sous la tenue sans que la prise cède. */
	private static final int HOLD_TICKS = 60;
	/** Ticks de poussée au-dessus de la tenue, puis relâche : moins que {@code BREAKAWAY_TICKS}, la prise tient. */
	private static final int PARTIAL_TICKS = 15;

	/** Remorqueur à plaque tournée vers le haut, sous l'épave. */
	static ShipBlockStorage underTowStorage() {
		ShipBlockStorage storage = DockingTests.blocks(BlockPos.ZERO, DockingTests.armor(), UNDER_PLATE, facing(ModBlocks.MAGNETIC_PLATE, Direction.UP));
		storage.setBlockState(UNDER_SEAT, facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
		return storage;
	}

	/** Épave de B qui lutte (assemblée du monde) et remorqueur de A dessous ; retirés à la fermeture du scénario. */
	static Grab spawnStruggle(GameTestHelper helper, Cast cast) {
		return spawnStruggle(helper, cast, underTowStorage());
	}

	/** Comme ci-dessus, remorqueur {@code towStorage} : patin principal en {@link #UNDER_PLATE}, tourné vers le haut, poste en {@link #UNDER_SEAT}. */
	private static Grab spawnStruggle(GameTestHelper helper, Cast cast, ShipBlockStorage towStorage) {
		for (int x = 1; x <= 5; x++) {
			for (int z = 1; z <= 5; z++) {
				helper.setBlock(new BlockPos(x, 3, z), DockingTests.armor());
			}
		}
		helper.setBlock(STRUGGLER_SEAT, facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
		helper.setBlock(STRUGGLER_BATTERY, ModBlocks.BATTERY);
		helper.getBlockEntity(STRUGGLER_BATTERY, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		helper.setBlock(STRUGGLER_THRUSTER, AtmoThrusters.state(Direction.DOWN));
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(3, 3, 3)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity wreck = result.ship();
		cast.later(wreck, wreck::discard);
		wreck.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
		ShipEntity tow = DockingTests.spawn(helper, towStorage, UNDER_TOW_ORIGIN);
		cast.later(tow, tow::discard);
		tow.setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
		tow.wakeUp();
		return new Grab(tow, wreck);
	}

	/** Poste de l'épave qui lutte, en coordonnées locales. */
	static BlockPos strugglerSeat(GameTestHelper helper, ShipEntity wreck) {
		return PressureTests.local(helper, wreck, STRUGGLER_SEAT);
	}

	/** A, assis dans le remorqueur, saisit l'épave avec P (séquence commune). */
	static GameTestSequence grabFromBelow(GameTestHelper helper, Cast cast, Grab grab) {
		return helper.startSequence()
			.thenExecute(cast.guard(helper, () ->
				helper.assertValueEqual(grab.tow().trySeat(cast.a, UNDER_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur")))
			.thenWaitUntil(() -> helper.assertTrue(ready(grab.tow()), "plaque pas encore au contact de l'épave"))
			.thenExecute(() -> press(cast.a, grab.tow()))
			.thenWaitUntil(() -> helper.assertTrue(grab.tow().dock().hasLinks(), "A n'a pas saisi l'épave"))
			.thenExecute(cast.guard(helper, () -> {
				DockLink pad = grab.tow().dock().linkAt(DockLink.Kind.GEAR, UNDER_PLATE);
				helper.assertTrue(pad != null && pad.mode() == DockLink.LockMode.GRAB, "lien du remorqueur : " + pad);
				helper.assertValueEqual(grab.tow().dock().links().size(), 1, "liens du remorqueur");
				ShipCluster cluster = DockingTests.cluster(grab.tow());
				helper.assertTrue(cluster != null && cluster.isDynamic() && cluster.contains(grab.wreck()), "groupe : " + cluster);
			}));
	}

	/**
	 * Poussée attendue d'un propulseur atmosphérique du vaisseau, calculée sans le contrôleur de vol : poussée nominale × efficacité
	 * dans l'air à son altitude × énergie (1 : batterie chargée, seul consommateur).
	 */
	static double expectedAtmoThrust(ShipEntity ship) {
		return BlockDefinitions.ATMOSPHERIC_THRUSTER.maxThrustN()
			* ThrusterType.ATMOSPHERIC.efficiency(AtmosphereModel.density(ship.level(), ship.getY()));
	}

	/** La poussée de lutte {@code input} du vaisseau vaut celle d'un propulseur atmosphérique ({@link #expectedAtmoThrust}). */
	static void assertOneThruster(GameTestHelper helper, ShipEntity ship, PilotInput input, double expected) {
		double measured = ShipController.struggleThrust(ship, input, new Vector3d()).length();
		helper.assertTrue(expected > 1_000.0 && Math.abs(measured - expected) <= 1.0e-6 * expected,
			"poussée de lutte : " + measured + " N, attendu " + expected + " N");
	}

	/**
	 * Force de rupture (P8_DESIGN §5.6) : B, aux commandes de son épave saisie par A, pousse à fond à l'opposé du remorqueur. Poussée
	 * attendue calculée à part ({@link #expectedAtmoThrust}) et comparée à celle de la lutte. Tenue réglée à 125 % : la prise tient
	 * {@value #HOLD_TICKS} ticks (B lit « poussée insuffisante »). Réglée à 75 % : {@value #PARTIAL_TICKS} ticks de poussée puis
	 * relâche, la prise tient ; nouvelle poussée : elle cède après {@code BREAKAWAY_TICKS} à {@code BREAKAWAY_TICKS} + 5 ticks (compteur
	 * remis à zéro par la relâche ; compteur d'arrachements, groupe dissous, avancement à B, alerte puis « arraché » à A). A rappuie
	 * sur P aussitôt : refusé (délai) ; délai passé, P saisit de nouveau la même épave ; P la libère, et B, libre, s'éloigne.
	 */
	@GameTest(environment = BREAKAWAY, skyAccess = true, maxTicks = 600)
	public void enemyBreaksFreeAboveThresholdHoldsBelow(GameTestHelper helper) {
		breaksFreeAboveThresholdHoldsBelow(helper, underTowStorage());
	}

	/**
	 * Mêmes seuils et mêmes délais pour une épave saisie par un train d'atterrissage à sa vraie taille, dont les trois cases de patin la
	 * touchent : un seul lien, donc la tenue d'un seul patin.
	 */
	@GameTest(environment = BREAKAWAY_SIZED, skyAccess = true, maxTicks = 600)
	public void sizedGearHoldsLikeOnePad(GameTestHelper helper) {
		ShipBlockStorage storage = new ShipBlockStorage();
		Footprints.put(storage, ModBlocks.LANDING_GEAR_1X3X2, UNDER_PLATE, AutoOrientation.of(Direction.UP, Direction.NORTH));
		storage.setBlockState(UNDER_SEAT, facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
		breaksFreeAboveThresholdHoldsBelow(helper, storage);
	}

	private static void breaksFreeAboveThresholdHoldsBelow(GameTestHelper helper, ShipBlockStorage towStorage) {
		Cast cast = cast(helper);
		Grab grab = setup(helper, cast, () -> spawnStruggle(helper, cast, towStorage));
		ShipEntity tow = grab.tow();
		ShipEntity wreck = grab.wreck();
		DockingService docking = DockingTests.docking(helper);
		double[] thrust = new double[1];
		int[] ticks = new int[1];
		int[] breakaways = new int[1];
		double[] height = new double[1];
		PacketProbe ear = PacketProbe.spawn(helper, GameType.SPECTATOR, new BlockPos(1, 1, 1), "grab_ear");
		TestCleanups.always(helper, () -> ear.remove(helper));
		grabFromBelow(helper, cast, grab)
			.thenExecute(cast.guard(helper, () -> {
				helper.assertValueEqual(wreck.trySeat(cast.b, strugglerSeat(helper, wreck)), InteractionResult.SUCCESS, "B aux commandes de son épave");
				thrust[0] = expectedAtmoThrust(wreck);
				assertOneThruster(helper, wreck, PUSH_UP, thrust[0]);
				DockSettings.GRAB_BREAK_FORCE_KN.set((int) Math.ceil(1.25 * thrust[0] / 1000.0));
			}))
			.thenExecuteFor(HOLD_TICKS, cast.guard(helper, () -> {
				pilot(cast.b, wreck, PUSH_UP);
				helper.assertTrue(tow.dock().hasLinks() && wreck.dock().hasLinks(), "prise cédée sous la tenue");
			}))
			.thenExecute(cast.guard(helper, () -> {
				helper.assertTrue(DockingService.barredFromCommand(wreck), "B commande le groupe de A");
				helper.assertTrue(cast.b.shown("message.spacecraft.dock.breakaway_weak"), "B n'est pas prévenu : " + cast.b.overlays);
				helper.assertTrue(!cast.b.shown(DockingService.BARRED_MESSAGE), "rappel « privé de commandes » pendant la lutte");
				int weaker = (int) Math.floor(0.75 * thrust[0] / 1000.0);
				helper.assertTrue(weaker >= 1, "poussée trop faible pour le test : " + thrust[0] + " N");
				DockSettings.GRAB_BREAK_FORCE_KN.set(weaker);
				breakaways[0] = docking.breakaways;
			}))
			.thenExecuteFor(PARTIAL_TICKS, cast.guard(helper, () -> {
				pilot(cast.b, wreck, PUSH_UP);
				helper.assertTrue(tow.dock().hasLinks() && wreck.dock().hasLinks(), "prise cédée avant " + GrabStrain.BREAKAWAY_TICKS + " ticks");
			}))
			.thenExecuteFor(3, cast.guard(helper, () -> {
				pilot(cast.b, wreck, PilotInput.ZERO);
				helper.assertTrue(tow.dock().hasLinks() && wreck.dock().hasLinks(), "prise cédée pendant la relâche");
			}))
			.thenWaitUntil(() -> {
				if (wreck.dock().hasLinks()) {
					pilot(cast.b, wreck, PUSH_UP);
					ticks[0]++;
				}
				helper.assertTrue(!wreck.dock().hasLinks() && !tow.dock().hasLinks(), "prise pas encore cédée");
			})
			.thenExecute(cast.guard(helper, () -> {
				helper.assertTrue(ticks[0] >= GrabStrain.BREAKAWAY_TICKS && ticks[0] <= GrabStrain.BREAKAWAY_TICKS + 5,
					"prise cédée après " + ticks[0] + " ticks de poussée (attendu " + GrabStrain.BREAKAWAY_TICKS + " à "
						+ (GrabStrain.BREAKAWAY_TICKS + 5) + " : compteur non remis à zéro par la relâche ?)");
				helper.assertValueEqual(docking.breakaways, breakaways[0] + 1, "arrachements comptés");
				helper.assertValueEqual(ear.received().stream().filter(r -> r.packet() instanceof ClientboundSoundPacket sound
					&& sound.getSound().value() == SESound.LANDING_GEAR_BREAK.event()).count(), 1L, "bruit d'arrachement");
				helper.assertTrue(DockingTests.cluster(tow) == null && DockingTests.cluster(wreck) == null, "groupe gardé");
				helper.assertTrue(cast.b.shown("message.spacecraft.dock.breakaway_progress"), "avancement pas montré à B : " + cast.b.overlays);
				helper.assertTrue(cast.b.shown("message.spacecraft.dock.broke_free"), "B n'est pas prévenu : " + cast.b.overlays);
				helper.assertTrue(cast.a.shown("message.spacecraft.dock.grab_straining"), "A n'est pas alerté : " + cast.a.overlays);
				helper.assertTrue(cast.a.shown("message.spacecraft.dock.broke_free"), "A n'est pas prévenu : " + cast.a.overlays);
				cast.a.clearMessages();
			}))
			.thenWaitUntil(() -> helper.assertTrue(ready(tow), "plaque plus au contact de l'épave"))
			.thenExecute(() -> press(cast.a, tow))
			.thenExecuteAfter(4, cast.guard(helper, () -> {
				helper.assertTrue(!tow.dock().hasLinks(), "saisie reprise aussitôt après l'arrachement");
				helper.assertTrue(cast.a.shown("message.spacecraft.dock.grab_too_soon"), "A n'est pas prévenu : " + cast.a.overlays);
			}))
			// Délai propre à la paire de vaisseaux : passé, la même épave se saisit de nouveau.
			.thenExecuteAfter(GrabStrain.GRAB_COOLDOWN_TICKS, () -> press(cast.a, tow))
			.thenWaitUntil(() -> helper.assertTrue(tow.dock().hasLinks(), "délai passé : A ne ressaisit pas l'épave"))
			.thenExecute(cast.guard(helper, () -> {
				DockLink pad = tow.dock().linkAt(DockLink.Kind.GEAR, UNDER_PLATE);
				helper.assertTrue(pad != null && pad.mode() == DockLink.LockMode.GRAB, "nouvelle saisie : " + pad);
				press(cast.a, tow);
			}))
			.thenWaitUntil(() -> helper.assertTrue(free(grab), "A n'a pas relâché l'épave"))
			.thenExecute(() -> height[0] = wreck.getTransform().position().y())
			.thenExecuteFor(5, () -> pilot(cast.b, wreck, PUSH_UP))
			.thenExecute(cast.last(helper, () -> {
				helper.assertTrue(wreck.getTransform().position().y() > height[0] + 0.05 && wreck.getVelocity().y() > 0.0,
					"l'épave libre ne s'éloigne pas : " + wreck.getTransform().position() + ", " + wreck.getVelocity());
				cast.b.stopRiding();
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	/**
	 * Tenue de 1 kN : épave saisie sans pilote, rien ne cède en 40 ticks. Tenue nulle (incassable) : B pousse à fond 30 ticks, rien ne
	 * cède, et il ne lit ni « poussée insuffisante » ni « poussez fort » (P : « seul le remorqueur peut vous libérer »). Tenue de 1 kN,
	 * mais le seul propulseur de B meulé sous son seuil critique : poussée nulle, rien ne cède en 40 ticks de poussée.
	 */
	@GameTest(environment = BREAKAWAY_STILL, maxTicks = 400)
	public void unpilotedOrThrusterlessCannotBreakFree(GameTestHelper helper) {
		Cast cast = cast(helper);
		Grab grab = setup(helper, cast, () -> spawnStruggle(helper, cast));
		ShipEntity tow = grab.tow();
		ShipEntity wreck = grab.wreck();
		DockingService docking = DockingTests.docking(helper);
		int[] breakaways = new int[1];
		grabFromBelow(helper, cast, grab)
			.thenExecute(() -> {
				DockSettings.GRAB_BREAK_FORCE_KN.set(1);
				breakaways[0] = docking.breakaways;
			})
			.thenExecuteFor(40, cast.guard(helper, () ->
				helper.assertTrue(tow.dock().hasLinks() && wreck.dock().hasLinks(), "épave sans pilote arrachée")))
			.thenExecute(cast.guard(helper, () -> {
				DockSettings.GRAB_BREAK_FORCE_KN.set(0);
				helper.assertValueEqual(wreck.trySeat(cast.b, strugglerSeat(helper, wreck)), InteractionResult.SUCCESS, "B aux commandes de son épave");
			}))
			.thenExecuteFor(30, cast.guard(helper, () -> {
				pilot(cast.b, wreck, PUSH_UP);
				helper.assertTrue(tow.dock().hasLinks() && wreck.dock().hasLinks(), "épave arrachée d'une prise incassable");
			}))
			.thenExecute(() -> press(cast.b, wreck))
			.thenExecuteAfter(4, cast.guard(helper, () -> {
				helper.assertTrue(!cast.b.shown("message.spacecraft.dock.breakaway_weak"), "« poussée insuffisante » d'une prise incassable : "
					+ cast.b.overlays);
				helper.assertTrue(cast.b.shown("message.spacecraft.dock.grab_held_unbreakable") && !cast.b.shown(GRAB_HELD),
					"B doit lire que seul le remorqueur le libère, sans « poussez fort » : " + cast.b.overlays);
				cast.b.stopRiding();
				DockSettings.GRAB_BREAK_FORCE_KN.set(1);
				BlockPos thruster = PressureTests.local(helper, wreck, STRUGGLER_THRUSTER);
				helper.assertTrue(ConstructionService.set(wreck.gridContext(), thruster, new ConstructionState(11, 600.0F)), "propulseur pas meulé");
				helper.assertValueEqual(wreck.trySeat(cast.b, strugglerSeat(helper, wreck)), InteractionResult.SUCCESS, "B aux commandes de son épave");
			}))
			.thenExecuteAfter(2, cast.guard(helper, () ->
				helper.assertValueEqual(ShipController.struggleThrust(wreck, PUSH_UP, new Vector3d()).length(), 0.0, "poussée d'un propulseur meulé")))
			.thenExecuteFor(40, cast.guard(helper, () -> {
				pilot(cast.b, wreck, PUSH_UP);
				helper.assertTrue(tow.dock().hasLinks() && wreck.dock().hasLinks(), "épave arrachée sans poussée");
			}))
			.thenExecute(cast.last(helper, () -> {
				helper.assertTrue(!cast.b.shown("message.spacecraft.dock.breakaway_progress"), "avancement montré sans poussée : " + cast.b.overlays);
				helper.assertValueEqual(docking.breakaways, breakaways[0], "arrachement compté");
				cast.b.stopRiding();
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}

	// --- Remorqueur tourné, deux patins (lot grab_breakaway_shear) ---------------------------------------------------

	/** Épave qui lutte de côté (structure) : pont 5 × 5 en y = 3 de x = 2 à 6, poste et batterie dessus. */
	static final BlockPos SIDE_SEAT = new BlockPos(3, 4, 2);
	static final BlockPos SIDE_BATTERY = new BlockPos(4, 4, 2);
	/** Propulseur qui pousse vers l'ouest (tuyère à l'est, sur le pont) et propulseur qui pousse vers le haut (sous le pont). */
	static final BlockPos SIDE_WEST_THRUSTER = new BlockPos(6, 4, 4);
	static final BlockPos SIDE_UP_THRUSTER = new BlockPos(5, 2, 5);
	/** Remorqueur (local, avant rotation) : armure en x = 1, plaques tournées vers le haut en (1, 1, 0) et (1, 1, 2), poste en (0, 0, 1). */
	static final BlockPos SIDE_PLATE_A = new BlockPos(1, 1, 0);
	static final BlockPos SIDE_PLATE_B = new BlockPos(1, 1, 2);
	static final BlockPos SIDE_TOW_SEAT = new BlockPos(0, 0, 1);

	/**
	 * Remorqueur tourné d'un quart de tour (−90° autour de Z : le haut local regarde l'est) à l'ouest de l'épave : ses deux plaques
	 * touchent la face ouest du pont en (2, 3, 2) et (2, 3, 4). Coin local → monde : {@code (x, y, z) ↦ (y, 5 − x, z + 2)}.
	 */
	static Grab spawnSideStruggle(GameTestHelper helper, Cast cast) {
		for (int x = 2; x <= 6; x++) {
			for (int z = 1; z <= 5; z++) {
				helper.setBlock(new BlockPos(x, 3, z), DockingTests.armor());
			}
		}
		helper.setBlock(SIDE_SEAT, facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
		helper.setBlock(SIDE_BATTERY, ModBlocks.BATTERY);
		helper.getBlockEntity(SIDE_BATTERY, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
		helper.setBlock(SIDE_WEST_THRUSTER, AtmoThrusters.state(Direction.EAST));
		helper.setBlock(SIDE_UP_THRUSTER, AtmoThrusters.state(Direction.DOWN));
		ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(4, 3, 3)));
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		ShipEntity wreck = result.ship();
		cast.later(wreck, wreck::discard);
		wreck.setOwner(cast.b.getUUID(), cast.b.getScoreboardName());
		ShipBlockStorage storage = new ShipBlockStorage();
		for (int z = 0; z < 3; z++) {
			storage.setBlockState(new BlockPos(1, 0, z), DockingTests.armor());
		}
		storage.setBlockState(SIDE_PLATE_A, facing(ModBlocks.MAGNETIC_PLATE, Direction.UP));
		storage.setBlockState(SIDE_PLATE_B, facing(ModBlocks.MAGNETIC_PLATE, Direction.UP));
		storage.setBlockState(SIDE_TOW_SEAT, facing(ModBlocks.PILOT_SEAT, Direction.NORTH));
		ShipEntity tow = DockingTests.spawn(helper, storage, new BlockPos(0, 6, 2));
		cast.later(tow, tow::discard);
		Quaterniond rotation = new Quaterniond().rotateZ(-Math.PI / 2.0);
		BlockPos cornerPos = helper.absolutePos(new BlockPos(0, 5, 2));
		Vector3d corner = new Vector3d(cornerPos.getX(), cornerPos.getY(), cornerPos.getZ());
		tow.setPose(rotation.transform(new Vector3d(tow.getCenterOfMass())).add(corner), rotation);
		tow.setOwner(cast.a.getUUID(), cast.a.getScoreboardName());
		tow.wakeUp();
		return new Grab(tow, wreck);
	}

	/**
	 * Remorqueur tourné et deux patins (revue du remorquage, I6) : la normale de séparation suit la rotation du remorqueur (faces des
	 * plaques vers l'est), et la tenue compte les deux patins. A saisit l'épave de B par ses deux plaques (deux liens {@code GRAB}).
	 * Tenue de 1 kN par patin : B pousse 30 ticks vers le remorqueur (ouest), rien ne cède (pousser contre lui ne compte pas ; une
	 * normale restée « en haut » compterait toute la poussée). Tenue de 75 % de la poussée par patin (150 % pour deux) : B pousse
	 * de côté (vers le haut, cisaillement entier) {@value #HOLD_TICKS} ticks, rien ne cède. Tenue de 40 % par patin (80 % pour deux) :
	 * la prise cède après {@code BREAKAWAY_TICKS} à {@code BREAKAWAY_TICKS} + 5 ticks.
	 */
	@GameTest(environment = BREAKAWAY_SHEAR, skyAccess = true, maxTicks = 400)
	public void rotatedTowWithTwoPadsResistsShear(GameTestHelper helper) {
		Cast cast = cast(helper);
		Grab grab = setup(helper, cast, () -> spawnSideStruggle(helper, cast));
		ShipEntity tow = grab.tow();
		ShipEntity wreck = grab.wreck();
		double[] thrust = new double[1];
		int[] ticks = new int[1];
		helper.startSequence()
			.thenExecute(cast.guard(helper, () ->
				helper.assertValueEqual(tow.trySeat(cast.a, SIDE_TOW_SEAT), InteractionResult.SUCCESS, "A aux commandes du remorqueur")))
			.thenWaitUntil(() -> helper.assertTrue(ready(tow), "plaques pas encore au contact de l'épave"))
			.thenExecute(() -> press(cast.a, tow))
			.thenWaitUntil(() -> helper.assertValueEqual(tow.dock().links().size(), 2, "liens du remorqueur"))
			.thenExecute(cast.guard(helper, () -> {
				for (BlockPos plate : List.of(SIDE_PLATE_A, SIDE_PLATE_B)) {
					DockLink pad = tow.dock().linkAt(DockLink.Kind.GEAR, plate);
					helper.assertTrue(pad != null && pad.mode() == DockLink.LockMode.GRAB, "lien de la plaque " + plate.toShortString() + " : " + pad);
				}
				helper.assertValueEqual(wreck.dock().links().size(), 2, "liens de l'épave");
				helper.assertValueEqual(wreck.trySeat(cast.b, PressureTests.local(helper, wreck, SIDE_SEAT)), InteractionResult.SUCCESS,
					"B aux commandes de son épave");
				thrust[0] = expectedAtmoThrust(wreck);
				assertOneThruster(helper, wreck, PUSH_WEST, thrust[0]);
				assertOneThruster(helper, wreck, PUSH_UP, thrust[0]);
				helper.assertTrue(ShipController.struggleThrust(wreck, PUSH_WEST, new Vector3d()).x() < -0.99 * thrust[0], "poussée pas vers l'ouest");
				DockSettings.GRAB_BREAK_FORCE_KN.set(1);
			}))
			.thenExecuteFor(30, cast.guard(helper, () -> {
				pilot(cast.b, wreck, PUSH_WEST);
				helper.assertTrue(tow.dock().hasLinks() && wreck.dock().hasLinks(), "prise cédée en poussant contre le remorqueur");
			}))
			.thenExecute(cast.guard(helper, () -> {
				helper.assertTrue(!cast.b.shown("message.spacecraft.dock.breakaway_progress"), "tension comptée contre le remorqueur : " + cast.b.overlays);
				DockSettings.GRAB_BREAK_FORCE_KN.set((int) Math.ceil(0.75 * thrust[0] / 1000.0));
			}))
			.thenExecuteFor(HOLD_TICKS, cast.guard(helper, () -> {
				pilot(cast.b, wreck, PUSH_UP);
				helper.assertTrue(tow.dock().hasLinks() && wreck.dock().hasLinks(), "deux patins à 75 % cèdent à 100 % de poussée de côté");
			}))
			.thenExecute(cast.guard(helper, () -> {
				helper.assertTrue(cast.b.shown("message.spacecraft.dock.breakaway_weak"), "cisaillement pas compté : " + cast.b.overlays);
				DockSettings.GRAB_BREAK_FORCE_KN.set((int) Math.floor(0.4 * thrust[0] / 1000.0));
			}))
			.thenWaitUntil(() -> {
				if (wreck.dock().hasLinks()) {
					pilot(cast.b, wreck, PUSH_UP);
					ticks[0]++;
				}
				helper.assertTrue(!wreck.dock().hasLinks() && !tow.dock().hasLinks(), "prise pas encore cédée");
			})
			.thenExecute(cast.last(helper, () -> {
				helper.assertTrue(ticks[0] >= GrabStrain.BREAKAWAY_TICKS && ticks[0] <= GrabStrain.BREAKAWAY_TICKS + 5,
					"prise cédée après " + ticks[0] + " ticks de poussée");
				helper.assertTrue(cast.b.shown("message.spacecraft.dock.broke_free"), "B n'est pas prévenu : " + cast.b.overlays);
				cast.b.stopRiding();
				cast.a.stopRiding();
			}))
			.thenSucceed();
	}
}
