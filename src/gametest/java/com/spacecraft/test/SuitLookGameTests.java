package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.life.MedicalRoomBlockEntity;
import com.spacecraft.content.menu.MedicalRoomMenu;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.logic.GridKey;
import com.spacecraft.logic.RateLimits;
import com.spacecraft.logic.terminal.RemoteAccess;
import com.spacecraft.logic.terminal.TerminalAnchor;
import com.spacecraft.registry.ModAttachments;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.survival.SuitRuntime;
import com.spacecraft.survival.SuitService;
import com.spacecraft.survival.SuitState;
import com.spacecraft.survival.look.Finish;
import com.spacecraft.survival.look.LegacySuit;
import com.spacecraft.survival.look.PieceLook;
import com.spacecraft.survival.look.SuitLook;
import com.spacecraft.survival.look.SuitLookService;
import com.spacecraft.survival.look.SuitLookService.Answer;
import com.spacecraft.survival.look.SuitSlot;
import com.spacecraft.survival.look.SuitStatus;
import java.util.Locale;
import java.util.UUID;
import net.fabricmc.fabric.api.attachment.v1.AttachmentType;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Tenue des joueurs côté serveur (docs/SUIT_LOOK_DESIGN.md) : un changement n'est accepté qu'à une salle médicale en service, alimentée et
 * à portée, menu ouvert ; il ne coupe pas le soin. Puis la conservation (déconnexion, mort), la reprise de l'addon et l'état visible.
 */
public class SuitLookGameTests {
	private static final BlockPos ROOM = new BlockPos(2, 1, 2);
	private static final SuitLook WANTED = SuitLook.DEFAULT.withEnabled(true).withLights(0x00FF00)
		.withPiece(SuitSlot.HELMET, SuitLook.DEFAULT.piece(SuitSlot.HELMET).withChoice(3).withMain(0x336699));

	/** Salle médicale en {@link #ROOM}, alimentée ou non. */
	private static MedicalRoomBlockEntity room(GameTestHelper helper, boolean powered) {
		helper.setBlock(ROOM, ModBlocks.MEDICAL_ROOM.defaultBlockState().setValue(SEBlock.FACING, Direction.SOUTH));
		if (powered) {
			battery(helper, ROOM.east());
		}
		return helper.getBlockEntity(ROOM, MedicalRoomBlockEntity.class);
	}

	private static void battery(GameTestHelper helper, BlockPos pos) {
		helper.setBlock(pos, ModBlocks.BATTERY);
		helper.getBlockEntity(pos, BatteryBlockEntity.class).setStored(BlockDefinitions.BATTERY.capacityMWh());
	}

	/** Place l'œil du joueur à {@code distance} blocs du centre de la salle, vers le sud, et ouvre son menu. */
	private static ServerPlayer openAt(GameTestHelper helper, ServerPlayer player, MedicalRoomBlockEntity room, double distance) {
		BlockPos at = helper.absolutePos(ROOM);
		player.snapTo(at.getX() + 0.5, at.getY() + 0.5 - player.getEyeHeight(), at.getZ() + 0.5 + distance, 180.0F, 0.0F);
		player.openMenu(room);
		helper.assertTrue(player.containerMenu instanceof MedicalRoomMenu, "menu de la salle ouvert");
		return player;
	}

	private static ServerPlayer visitor(GameTestHelper helper, MedicalRoomBlockEntity room, double distance) {
		return openAt(helper, ShipAttachGameTests.survivalPlayer(helper), room, distance);
	}

	private static void remove(GameTestHelper helper, ServerPlayer player) {
		helper.getLevel().getServer().getPlayerList().remove(player);
	}

	/** Le joueur se déconnecte puis revient : données écrites, relues par une nouvelle instance, puis arrivée annoncée. */
	private static ServerPlayer reconnect(GameTestHelper helper, ServerPlayer player) {
		TagValueOutput output = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, helper.getLevel().registryAccess());
		player.saveWithoutId(output);
		CompoundTag saved = output.buildResult();
		remove(helper, player);
		ServerPlayer back = ShipAttachGameTests.survivalPlayer(helper);
		back.load(TagValueInput.create(ProblemReporter.DISCARDING, helper.getLevel().registryAccess(), saved));
		ServerPlayerEvents.JOIN.invoker().onJoin(back);
		return back;
	}

	private static @Nullable SuitLook look(ServerPlayer player) {
		return player.getAttached(ModAttachments.SUIT_LOOK);
	}

	private static void assertRefused(GameTestHelper helper, ServerPlayer player, Answer expected, String why) {
		SuitLook before = look(player);
		Answer answer = SuitLookService.request(player, WANTED.withLights(0xFF0000));
		helper.assertTrue(answer == expected, why + " : " + answer + " au lieu de " + expected);
		helper.assertTrue(look(player) == before, why + " : la tenue en vigueur ne change pas");
	}

	/** Le joueur se personnalise pendant qu'on le soigne : chaque retouche passe, le menu reste ouvert et le soin n'est pas interrompu. */
	@GameTest(maxTicks = 160)
	public void changeAcceptedWhileHealing(GameTestHelper helper) {
		ServerPlayer player = visitor(helper, room(helper, true), 2.0);
		player.setHealth(10.0F);
		for (int i = 0; i < 10; i++) {
			int color = 0x101010 * (i + 1);
			helper.runAfterDelay(1 + i * 10, () -> {
				Answer answer = SuitLookService.request(player, WANTED.withLights(color));
				helper.assertTrue(answer == Answer.ACCEPTED, "à la salle : " + answer);
				helper.assertTrue(WANTED.withLights(color).equals(look(player)), "tenue en vigueur");
			});
		}
		helper.runAfterDelay(101, () -> {
			float healed = player.getHealth() - 10.0F;
			boolean open = player.containerMenu instanceof MedicalRoomMenu;
			remove(helper, player);
			helper.assertTrue(open, "le menu de la salle reste ouvert");
			helper.assertTrue(healed > 4.5F, String.format(Locale.ROOT, "soin en 5 s pendant la personnalisation : +%.2f PV", healed));
			helper.succeed();
		});
	}

	@GameTest
	public void refusedAwayFromTheStation(GameTestHelper helper) {
		MedicalRoomBlockEntity room = room(helper, true);
		ServerPlayer player = visitor(helper, room, 2.0);
		helper.assertTrue(SuitLookService.request(player, WANTED) == Answer.ACCEPTED, "à la salle");
		player.closeContainer();
		assertRefused(helper, player, Answer.NO_STATION, "menu fermé");
		// Cinq blocs : le menu reste valide (portée d'interaction), le soin et la personnalisation non.
		openAt(helper, player, room, 5.0);
		helper.assertTrue(player.containerMenu.stillValid(player), "menu encore valide à 5 blocs");
		assertRefused(helper, player, Answer.TOO_FAR, "à 5 blocs");
		openAt(helper, player, room, 2.0);
		helper.destroyBlock(ROOM);
		assertRefused(helper, player, Answer.NO_STATION, "salle détruite, menu pas encore fermé");
		remove(helper, player);
		helper.succeed();
	}

	@GameTest(maxTicks = 60)
	public void refusedOutOfService(GameTestHelper helper) {
		MedicalRoomBlockEntity room = room(helper, false);
		ServerPlayer player = visitor(helper, room, 2.0);
		assertRefused(helper, player, Answer.OUT_OF_SERVICE, "sans énergie");
		battery(helper, ROOM.east());
		// La grille reprend la batterie à sa prochaine reconstruction, pas avant quelques ticks (StaticGridManager).
		helper.runAfterDelay(20, () -> {
			Answer powered = SuitLookService.request(player, WANTED);
			helper.assertTrue(powered == Answer.ACCEPTED, "alimentée : " + powered);
			MedicalRoomMenu menu = (MedicalRoomMenu) player.containerMenu;
			helper.assertTrue(menu.has(MedicalRoomMenu.FLAG_WORKING), "le menu annonce la salle en marche");
			helper.assertTrue(room.setEnabled(false), "la salle s'éteint");
			helper.assertTrue(!menu.has(MedicalRoomMenu.FLAG_WORKING) && menu.has(MedicalRoomMenu.FLAG_POWERED),
				"le menu annonce la salle à l'arrêt, bien qu'alimentée");
			assertRefused(helper, player, Answer.OUT_OF_SERVICE, "salle éteinte");
			helper.assertTrue(room.setEnabled(true), "la salle se rallume");
			helper.assertTrue(SuitLookService.request(player, WANTED.withLights(0x0000FF)) == Answer.ACCEPTED, "rallumée");
			remove(helper, player);
			helper.succeed();
		});
	}

	/** Le terminal de la grille ouvre le menu de la salle à toute distance : le menu y est valide, mais on ne s'habille pas de loin. */
	@GameTest
	public void refusedThroughTheRemoteTerminal(GameTestHelper helper) {
		MedicalRoomBlockEntity room = room(helper, true);
		for (int x = 4; x < 7; x++) {
			helper.setBlock(new BlockPos(x, 1, 2), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		BlockPos terminal = new BlockPos(7, 1, 2);
		battery(helper, terminal);
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		BlockPos at = helper.absolutePos(terminal);
		player.snapTo(at.getX() + 6.5, at.getY(), at.getZ() + 0.5, 90.0F, 0.0F);
		player.openMenu(room);
		helper.assertTrue(!room.stillValid(player), "hors de portée sans le terminal");
		assertRefused(helper, player, Answer.NO_STATION, "hors de portée, sans terminal");
		RemoteAccess.grant(player, room, new TerminalAnchor(new GridKey.World(helper.getLevel().dimension(), at), at, false));
		helper.assertTrue(player.containerMenu.stillValid(player), "menu valide par le terminal");
		assertRefused(helper, player, Answer.TOO_FAR, "par le terminal");
		remove(helper, player);
		helper.succeed();
	}

	/** Droit d'accès de la salle, revu à chaque changement : la salle passe à un autre propriétaire pendant que le menu est ouvert. */
	@GameTest(environment = TopologyTests.PROTECTION)
	public void refusedOnceAccessIsLost(GameTestHelper helper) {
		MedicalRoomBlockEntity room = room(helper, true);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, ROOM.south(), "tenue-" + UUID.randomUUID().toString().substring(0, 8));
		room.setPlacer(player.getUUID());
		openAt(helper, player, room, 2.0);
		helper.assertTrue(SuitLookService.request(player, WANTED) == Answer.ACCEPTED, "propriétaire");
		room.setPlacer(UUID.randomUUID());
		assertRefused(helper, player, Answer.NO_STATION, "salle d'un autre");
		remove(helper, player);
		helper.succeed();
	}

	@GameTest
	public void refusedDeadOrSpectator(GameTestHelper helper) {
		MedicalRoomBlockEntity room = room(helper, true);
		ServerPlayer dead = visitor(helper, room, 2.0);
		dead.setHealth(0.0F);
		assertRefused(helper, dead, Answer.UNABLE, "mort");
		remove(helper, dead);
		ServerPlayer spectator = ConstructionTests.player(helper, GameType.SPECTATOR, ROOM.south());
		openAt(helper, spectator, room, 2.0);
		assertRefused(helper, spectator, Answer.UNABLE, "spectateur");
		remove(helper, spectator);
		helper.succeed();
	}

	/** Cinq accessoires demandés : quatre portés. La borne est dans la tenue elle-même, un client modifié n'y change rien. */
	@GameTest
	public void fifthAccessoryIsNotWorn(GameTestHelper helper) {
		ServerPlayer player = visitor(helper, room(helper, true), 2.0);
		helper.assertTrue(SuitLookService.request(player, WANTED.withAccessories(0b11111)) == Answer.ACCEPTED, "le reste de la tenue passe");
		SuitLook worn = look(player);
		helper.assertTrue(worn != null && worn.accessories() == 0b01111, "accessoires portés : " + worn);
		remove(helper, player);
		helper.succeed();
	}

	@GameTest
	public void changesAreRateLimited(GameTestHelper helper) {
		ServerPlayer player = visitor(helper, room(helper, true), 2.0);
		RateLimits.forget(player);
		for (int i = 0; i < SuitLookService.CHANGES_PER_SECOND; i++) {
			Answer answer = SuitLookService.request(player, WANTED.withLights(i));
			helper.assertTrue(answer == Answer.ACCEPTED, "demande " + i + " : " + answer);
		}
		assertRefused(helper, player, Answer.TOO_FAST, "onzième demande dans la même seconde");
		RateLimits.forget(player);
		helper.assertTrue(SuitLookService.request(player, WANTED) == Answer.ACCEPTED, "une seconde plus tard");
		remove(helper, player);
		helper.succeed();
	}

	/** La tenue suit le joueur à sa mort et à sa reconnexion. */
	@GameTest(maxTicks = 60)
	public void keptAcrossDeathAndReconnection(GameTestHelper helper) {
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		player.setAttached(ModAttachments.SUIT_LOOK, WANTED);
		player.kill(helper.getLevel());
		helper.runAfterDelay(3, () -> {
			ServerPlayer respawned = helper.getLevel().getServer().getPlayerList().respawn(player, false, Entity.RemovalReason.KILLED);
			SuitLook afterDeath = look(respawned);
			ServerPlayer back = reconnect(helper, respawned);
			SuitLook afterReturn = look(back);
			remove(helper, back);
			helper.assertTrue(WANTED.equals(afterDeath), "après la mort : " + afterDeath);
			helper.assertTrue(WANTED.equals(afterReturn), "après la reconnexion : " + afterReturn);
			helper.succeed();
		});
	}

	/** Tenue composée avec l'addon : reprise à l'arrivée du joueur, sans toucher à celle qu'il aurait déjà composée ici. */
	@GameTest(maxTicks = 60)
	public void addonLookIsConvertedOnArrival(GameTestHelper helper) {
		AttachmentType<SuitLook> legacy = LegacySuit.attachment();
		helper.assertTrue(legacy != null, "attachement de l'addon connu quand il n'est pas installé");
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		player.setAttached(legacy, WANTED);
		ServerPlayer back = reconnect(helper, player);
		SuitLook converted = look(back);
		boolean oldLeft = back.hasAttached(legacy);
		SuitLook own = WANTED.withPiece(SuitSlot.TORSO, new PieceLook(5, 1, 2, Finish.METAL));
		back.setAttached(ModAttachments.SUIT_LOOK, own);
		back.setAttached(legacy, WANTED);
		ServerPlayer again = reconnect(helper, back);
		SuitLook kept = look(again);
		remove(helper, again);
		helper.assertTrue(WANTED.equals(converted), "tenue reprise : " + converted);
		helper.assertTrue(!oldLeft, "ancienne donnée retirée");
		helper.assertTrue(own.equals(kept), "la tenue composée ici passe devant : " + kept);
		helper.succeed();
	}

	/** Ce que les autres voient : visière et voyants, seulement tant que la tenue se porte. */
	@GameTest(maxTicks = 60)
	public void visibleStatusFollowsTheSuit(GameTestHelper helper) {
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		BlockPos at = helper.absolutePos(ROOM);
		player.snapTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 0.0F, 0.0F);
		SuitRuntime suit = SuitService.runtime(player);
		suit.set(SuitState.HELMET_CLOSED, true);
		helper.startSequence()
			.thenExecuteAfter(3, () -> {
				helper.assertTrue(!player.hasAttached(ModAttachments.SUIT_STATUS), "sans tenue, rien à diffuser");
				player.setAttached(ModAttachments.SUIT_LOOK, WANTED);
			})
			.thenExecuteAfter(3, () -> {
				Byte status = player.getAttached(ModAttachments.SUIT_STATUS);
				helper.assertTrue(status != null && SuitStatus.helmetClosed(status) && SuitStatus.oxygen(status) == SuitStatus.Oxygen.GOOD,
					"casque fermé, réserve pleine : " + status);
				suit.set(SuitState.HELMET_CLOSED, false);
			})
			.thenExecuteAfter(3, () -> {
				Byte status = player.getAttached(ModAttachments.SUIT_STATUS);
				helper.assertTrue(status != null && !SuitStatus.helmetClosed(status), "casque ouvert : " + status);
				player.setAttached(ModAttachments.SUIT_LOOK, WANTED.withEnabled(false));
			})
			.thenExecuteAfter(3, () -> {
				boolean left = player.hasAttached(ModAttachments.SUIT_STATUS);
				remove(helper, player);
				helper.assertTrue(!left, "tenue cachée : plus rien à diffuser");
			})
			.thenSucceed();
	}

	/** Vol au jetpack : annoncé avec ou sans tenue, d'après l'appui vu par le serveur et non le drapeau « au sol » du client. */
	@GameTest(maxTicks = 80)
	public void jetpackFlightIsAnnouncedWithoutASuit(GameTestHelper helper) {
		ServerPlayer player = ShipAttachGameTests.survivalPlayer(helper);
		BlockPos at = helper.absolutePos(ROOM);
		helper.getLevel().setBlockAndUpdate(at, Blocks.STONE.defaultBlockState());
		Vec3 floor = Vec3.atBottomCenterOf(at.above());
		player.snapTo(floor.x, floor.y, floor.z, 0.0F, 0.0F);
		SuitRuntime suit = SuitService.runtime(player);
		suit.set(SuitState.JETPACK_ON, true);
		suit.set(SuitState.HELMET_CLOSED, true);
		helper.startSequence()
			// Posé jetpack allumé, le client s'annonce au sol puis en l'air d'un tick à l'autre : l'état ne suit pas.
			.thenExecuteFor(8, () -> {
				player.setOnGround(helper.getTick() % 2L == 0L);
				helper.assertTrue(!player.hasAttached(ModAttachments.SUIT_STATUS), "posé sans tenue, rien à diffuser");
			})
			.thenExecute(() -> player.snapTo(floor.x, floor.y + 2.0, floor.z, 0.0F, 0.0F))
			.thenExecuteAfter(3, () -> {
				Byte status = player.getAttached(ModAttachments.SUIT_STATUS);
				helper.assertTrue(status != null && status == SuitStatus.ONLY_FLYING, "sans tenue, le vol et rien d'autre : " + status);
				player.setAttached(ModAttachments.SUIT_LOOK, WANTED);
			})
			.thenExecuteAfter(3, () -> {
				Byte status = player.getAttached(ModAttachments.SUIT_STATUS);
				helper.assertTrue(status != null && SuitStatus.flying(status) && SuitStatus.helmetClosed(status), "en tenue, le vol et le casque : " + status);
				player.snapTo(floor.x, floor.y, floor.z, 0.0F, 0.0F);
			})
			.thenExecuteAfter(3, () -> {
				Byte status = player.getAttached(ModAttachments.SUIT_STATUS);
				helper.assertTrue(status != null && !SuitStatus.flying(status) && SuitStatus.helmetClosed(status), "posé, il ne vole plus : " + status);
				player.setAttached(ModAttachments.SUIT_LOOK, WANTED.withEnabled(false));
				suit.set(SuitState.JETPACK_ON, false);
				player.snapTo(floor.x, floor.y + 2.0, floor.z, 0.0F, 0.0F);
			})
			.thenExecuteAfter(3, () -> {
				boolean left = player.hasAttached(ModAttachments.SUIT_STATUS);
				remove(helper, player);
				helper.assertTrue(!left, "en chute, jetpack coupé : rien à diffuser");
			})
			.thenSucceed();
	}
}
