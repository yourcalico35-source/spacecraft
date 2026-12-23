package com.spacecraft.test;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.spacecraft.SpaceCraft;
import com.spacecraft.content.item.HandToolItem;
import com.spacecraft.content.item.ToolTarget;
import com.spacecraft.content.item.ToolTargets;
import com.spacecraft.grid.construction.ChunkConstructionStore;
import com.spacecraft.grid.construction.GridDamage;
import com.spacecraft.network.payload.ShipInteractPayload;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModEntities;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.collision.ShipImpact;
import com.spacecraft.ship.interact.ShipInteractionService;
import com.spacecraft.ship.interact.ShipProtection;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.PlayerTeam;

/**
 * Protection des vaisseaux (revue de P6b) : propriétaire noté à l'assemblage et sauvegardé ; protection active
 * ({@code ship_protection}) : un inconnu ne peut ni poser, ni désassembler, ni renommer, alors que le propriétaire et son
 * coéquipier le peuvent ; casser et meuler sont permis à tous depuis le 2026-10-21 (docs/OWNERSHIP.md : casser oui, fouiller
 * non ; règle d'activation selon le serveur : JUnit {@code ShipOwnershipTest}) ;
 * les mods de protection reçoivent la position monde des blocs de vaisseau (casse, pose, meulage, assemblage) ; un choc ne
 * blesse pas un bloc du monde que le joueur responsable n'aurait pas le droit de casser.
 */
public class ShipProtectionGameTests {
	private static final String PROTECTION = "spacecraft-test:ship_protection";
	private static final String NO_GRAVITY = "spacecraft-test:ship_gravity_off";
	private static final BlockPos BARREL = new BlockPos(4, 2, 3);

	/** « Mod de protection » de test : joueurs refusés, positions vues (casse et clic droit). */
	private static final Set<UUID> DENY_BREAK = ConcurrentHashMap.newKeySet();
	private static final Set<UUID> DENY_USE = ConcurrentHashMap.newKeySet();
	private static final Map<UUID, List<BlockPos>> BREAK_SEEN = new ConcurrentHashMap<>();
	private static final Map<UUID, List<BlockPos>> USE_SEEN = new ConcurrentHashMap<>();

	static {
		PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, blockEntity) -> {
			List<BlockPos> seen = BREAK_SEEN.get(player.getUUID());
			if (seen != null) {
				seen.add(pos.immutable());
			}
			return !DENY_BREAK.contains(player.getUUID());
		});
		UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
			List<BlockPos> seen = USE_SEEN.get(player.getUUID());
			if (seen != null) {
				seen.add(hit.getBlockPos().immutable());
			}
			return DENY_USE.contains(player.getUUID()) ? InteractionResult.FAIL : InteractionResult.PASS;
		});
	}

	/** Pont 5 × 3 d'armure légère (y = 1, x 1..5, z 2..4) et un tonneau dessus, assemblé au nom de {@code actor} (ou par commande). */
	private static ShipEntity deck(GameTestHelper helper, ServerPlayer actor) {
		for (int x = 1; x <= 5; x++) {
			for (int z = 2; z <= 4; z++) {
				helper.setBlock(new BlockPos(x, 1, z), ModBlocks.LIGHT_ARMOR_BLOCK);
			}
		}
		helper.setBlock(BARREL, Blocks.BARREL);
		ShipOperationResult result = actor == null ? ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 3)))
			: ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(1, 1, 3)), actor);
		helper.assertTrue(result.success(), "assemblage refusé : " + result.message().getString());
		return result.ship();
	}

	private static String uniqueName(String prefix) {
		return prefix + "-" + UUID.randomUUID().toString().substring(0, 6);
	}

	private static void useTicks(ServerPlayer player, ShipEntity ship, BlockPos local, int ticks) {
		Vec3 hit = Vec3.atCenterOf(local).add(0.0, 0.5, 0.0);
		for (int tick = 0; tick < ticks; tick++) {
			ToolTargets.set(player, new ToolTarget.Ship(ship.getId(), ship.level().getGameTime(), local, Direction.UP, hit));
			ItemStack stack = player.getMainHandItem();
			stack.getItem().onUseTick(player.level(), player, stack, HandToolItem.USE_DURATION - tick);
		}
	}

	private static int run(MinecraftServer server, CommandSourceStack source, String command) {
		try {
			return server.getCommands().getDispatcher().execute(command, source);
		} catch (CommandSyntaxException e) {
			return -1;
		}
	}

	/**
	 * Protection active : le propriétaire (joueur qui assemble, noté et sauvegardé) et son coéquipier modifient le vaisseau ;
	 * un inconnu ne peut ni poser une batterie, ni désassembler, ni renommer, mais il meule le pont et casse le tonneau
	 * (casser oui, fouiller non : docs/OWNERSHIP.md, tests complets dans {@code OwnershipGameTests}) ; la commande
	 * {@code ship info} (opérateurs) affiche le propriétaire.
	 */
	@GameTest(environment = PROTECTION, maxTicks = 120)
	public void protectedShipRefusesStrangersButNotTheCrew(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		MinecraftServer server = level.getServer();
		ServerPlayer owner = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 2, 3), uniqueName("owner"));
		ServerPlayer stranger = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 2, 3), uniqueName("stranger"));
		ServerPlayer mate = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 2, 3), uniqueName("mate"));
		PlayerTeam team = level.getScoreboard().addPlayerTeam(uniqueName("crew"));
		level.getScoreboard().addPlayerToTeam(owner.getScoreboardName(), team);
		level.getScoreboard().addPlayerToTeam(mate.getScoreboardName(), team);
		ShipEntity ship = deck(helper, owner);
		helper.assertTrue(ShipOwnership.protectionActive(server), "protection inactive dans l'environnement de test");
		helper.assertValueEqual(ship.owner(), owner.getUUID(), "propriétaire noté à l'assemblage");
		BlockPos barrel = ShipInteractGameTests.local(helper, ship, BARREL);
		BlockPos deckBlock = ShipInteractGameTests.local(helper, ship, new BlockPos(2, 1, 3));
		BlockPos freeDeck = ShipInteractGameTests.local(helper, ship, new BlockPos(5, 1, 2));
		ShipInteractGameTests.attach(helper, ship, stranger, Vec3.atBottomCenterOf(barrel.west(2)), -90.0F, 20.0F);
		ShipInteractGameTests.attach(helper, ship, owner, Vec3.atBottomCenterOf(barrel.west(2).north()), -90.0F, 20.0F);
		ShipInteractGameTests.attach(helper, ship, mate, Vec3.atBottomCenterOf(barrel.west(2).south()), -90.0F, 20.0F);
		helper.startSequence()
			.thenExecute(() -> {
				// Sauvegarde : le propriétaire et son nom suivent le NBT.
				CompoundTag tag;
				try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
					TagValueOutput output = TagValueOutput.createWithContext(reporter, level.registryAccess());
					ship.saveWithoutId(output);
					tag = output.buildResult();
				}
				ShipEntity copy = new ShipEntity(ModEntities.SHIP, level);
				try (ProblemReporter.ScopedCollector reporter = new ProblemReporter.ScopedCollector(SpaceCraft.LOGGER)) {
					copy.load(TagValueInput.create(reporter, level.registryAccess(), tag));
				}
				helper.assertValueEqual(copy.owner(), owner.getUUID(), "propriétaire relu");
				helper.assertValueEqual(copy.ownerName(), owner.getScoreboardName(), "nom du propriétaire relu");

				// Inconnu : pose, désassemblage, renommage refusés ; meulage permis (casser oui, fouiller non).
				stranger.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModBlocks.BATTERY, 2));
				ShipInteractionService.handle(stranger, ShipInteractGameTests.action(ship, freeDeck, Direction.UP, ShipInteractPayload.Action.PLACE));
				helper.assertTrue(ship.getBlockState(freeDeck.above()).isAir(), "batterie posée par un inconnu");
				stranger.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.GRINDER));
				useTicks(stranger, ship, deckBlock, 10);
				helper.assertTrue(ship.getConstructionState(deckBlock) != null, "pont non meulé par un inconnu : casser est permis à tous");
				helper.assertTrue(!ShipDisassembler.disassemble(ship, stranger).success(), "désassemblé par un inconnu");
				helper.assertValueEqual(run(server, stranger.createCommandSourceStack(), "spacecraft ship name Pirate"), 0, "renommage par un inconnu");
				helper.assertTrue(ship.getCustomName() == null, "vaisseau renommé par un inconnu");
				helper.assertValueEqual(run(server, stranger.createCommandSourceStack(), "spacecraft ship info " + ship.getId()), -1,
					"ship info ouverte à un non-opérateur");
				stranger.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_AXE));
				ShipInteractionService.handle(stranger, ShipInteractGameTests.action(ship, barrel, Direction.WEST, ShipInteractPayload.Action.START_BREAK));
			})
			.thenExecuteAfter(15, () -> {
				ShipInteractionService.handle(stranger, ShipInteractGameTests.action(ship, barrel, Direction.WEST, ShipInteractPayload.Action.STOP_BREAK));
				helper.assertTrue(ship.getBlockState(barrel).isAir(), "tonneau non cassé par un inconnu : casser est permis à tous");
			})
			.thenExecuteAfter(1, () -> {
				try {
					// Coéquipier : meulage permis.
					mate.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.GRINDER));
					useTicks(mate, ship, freeDeck, 10);
					helper.assertTrue(ship.getConstructionState(freeDeck) != null, "le coéquipier ne peut pas meuler");
					// Propriétaire : renommage, puis ship info (opérateur, sortie capturée) affiche son nom.
					helper.assertValueEqual(run(server, owner.createCommandSourceStack(), "spacecraft ship name Nostromo"), 1, "renommage du propriétaire");
					helper.assertValueEqual(ship.getCustomName().getString(), "Nostromo", "nom du vaisseau");
					List<Component> lines = new ArrayList<>();
					CommandSource capture = new CommandSource() {
						@Override
						public void sendSystemMessage(Component message) {
							lines.add(message);
						}

						@Override
						public boolean acceptsSuccess() {
							return true;
						}

						@Override
						public boolean acceptsFailure() {
							return true;
						}

						@Override
						public boolean shouldInformAdmins() {
							return false;
						}
					};
					helper.assertValueEqual(run(server, server.createCommandSourceStack().withSource(capture), "spacecraft ship info " + ship.getId()), 1,
						"ship info");
					boolean shown = lines.stream().anyMatch(line -> line.getContents() instanceof TranslatableContents contents
						&& contents.getKey().equals("message.spacecraft.ship.owner") && contents.getArgs().length > 0
						&& contents.getArgs()[0] instanceof Component name && name.getString().equals(owner.getScoreboardName()));
					helper.assertTrue(shown, "propriétaire absent de ship info : " + lines);
					// Le propriétaire désassemble.
					ShipOperationResult result = ShipDisassembler.disassemble(ship, owner);
					helper.assertTrue(result.success(), "désassemblage du propriétaire refusé : " + result.message().getString());
				} finally {
					level.getScoreboard().removePlayerTeam(team);
					for (ServerPlayer player : List.of(owner, stranger, mate)) {
						ConstructionTests.remove(helper, player);
					}
					if (!ship.isRemoved()) {
						ship.discard();
					}
				}
			})
			.thenSucceed();
	}

	/**
	 * Mods de protection : la casse d'un bloc de vaisseau, sa pose et le meulage sont soumis aux événements Fabric à la
	 * <em>position monde</em> du bloc ; un refus laisse tout en place. L'assemblage consulte la casse de chaque bloc.
	 */
	@GameTest(environment = NO_GRAVITY, maxTicks = 80)
	public void protectionModsSeeShipBlocksAtTheirWorldPosition(GameTestHelper helper) {
		ShipEntity ship = deck(helper, null);
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 2, 3), uniqueName("claimed"));
		UUID uuid = player.getUUID();
		List<BlockPos> breaks = new ArrayList<>();
		List<BlockPos> uses = new ArrayList<>();
		BREAK_SEEN.put(uuid, Collections.synchronizedList(breaks));
		USE_SEEN.put(uuid, Collections.synchronizedList(uses));
		DENY_BREAK.add(uuid);
		DENY_USE.add(uuid);
		BlockPos barrel = ShipInteractGameTests.local(helper, ship, BARREL);
		BlockPos deckBlock = ShipInteractGameTests.local(helper, ship, new BlockPos(2, 1, 3));
		BlockPos freeDeck = ShipInteractGameTests.local(helper, ship, new BlockPos(5, 1, 2));
		BlockPos barrelWorld = ShipProtection.worldPos(ship, barrel);
		ShipInteractGameTests.attach(helper, ship, player, Vec3.atBottomCenterOf(barrel.west(2)), -90.0F, 20.0F);
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_AXE));
		ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, barrel, Direction.WEST, ShipInteractPayload.Action.START_BREAK));
		helper.startSequence()
			.thenExecuteAfter(15, () -> {
				ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, barrel, Direction.WEST, ShipInteractPayload.Action.STOP_BREAK));
				helper.assertTrue(ship.getBlockState(barrel).is(Blocks.BARREL), "casse permise malgré le refus");
				helper.assertTrue(breaks.contains(barrelWorld), "BEFORE sans la position monde du tonneau " + barrelWorld + " : " + breaks);
				// Pose refusée (clic droit) ; l'événement voit la position monde du bloc cliqué.
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModBlocks.BATTERY, 2));
				ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, freeDeck, Direction.UP, ShipInteractPayload.Action.PLACE));
				helper.assertTrue(ship.getBlockState(freeDeck.above()).isAir(), "pose permise malgré le refus");
				helper.assertTrue(uses.contains(ShipProtection.worldPos(ship, freeDeck)), "UseBlockCallback sans la position monde : " + uses);
				// Meulage refusé.
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.GRINDER));
				useTicks(player, ship, deckBlock, 10);
				helper.assertTrue(ship.getConstructionState(deckBlock) == null, "meulage permis malgré le refus");
				helper.assertTrue(breaks.contains(ShipProtection.worldPos(ship, deckBlock)), "meuleuse : BEFORE sans la position monde");
				// Refus levé : la casse passe.
				DENY_BREAK.remove(uuid);
				player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.DIAMOND_AXE));
				ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, barrel, Direction.WEST, ShipInteractPayload.Action.START_BREAK));
			})
			.thenExecuteAfter(15, () -> {
				try {
					ShipInteractionService.handle(player, ShipInteractGameTests.action(ship, barrel, Direction.WEST, ShipInteractPayload.Action.STOP_BREAK));
					helper.assertTrue(ship.getBlockState(barrel).isAir(), "casse refusée une fois le refus levé");
					// Assemblage au nom d'un joueur refusé par le mod de protection : rien n'est retiré du monde.
					ship.discard();
					DENY_BREAK.add(uuid);
					helper.setBlock(new BlockPos(6, 3, 6), ModBlocks.LIGHT_ARMOR_BLOCK);
					ShipOperationResult result = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(new BlockPos(6, 3, 6)), player);
					helper.assertTrue(!result.success(), "assemblage permis malgré le refus");
					helper.assertBlockPresent(ModBlocks.LIGHT_ARMOR_BLOCK, new BlockPos(6, 3, 6));
				} finally {
					DENY_BREAK.remove(uuid);
					DENY_USE.remove(uuid);
					BREAK_SEEN.remove(uuid);
					USE_SEEN.remove(uuid);
					ConstructionTests.remove(helper, player);
				}
			})
			.thenSucceed();
	}

	/**
	 * Choc contre une station (armure du monde) : le joueur responsable (propriétaire connecté) en mode aventure n'aurait
	 * pas le droit de casser le bloc, qui n'est pas abîmé ; en survie, il l'est. Chocs injectés directement.
	 */
	@GameTest(environment = NO_GRAVITY)
	public void impactsSpareWorldBlocksTheResponsiblePlayerCannotBreak(GameTestHelper helper) {
		ServerLevel level = helper.getLevel();
		helper.setBlock(new BlockPos(3, 2, 3), ModBlocks.LIGHT_ARMOR_BLOCK);
		ShipOperationResult assembled = ShipAssembler.assemble(level, helper.absolutePos(new BlockPos(3, 2, 3)));
		helper.assertTrue(assembled.success(), "assemblage refusé : " + assembled.message().getString());
		ShipEntity ship = assembled.ship();
		BlockPos station = new BlockPos(4, 2, 3);
		helper.setBlock(station, ModBlocks.LIGHT_ARMOR_BLOCK);
		ServerPlayer adventurer = ConstructionTests.player(helper, GameType.ADVENTURE, new BlockPos(1, 2, 1), uniqueName("adventurer"));
		ServerPlayer builder = ConstructionTests.player(helper, GameType.SURVIVAL, new BlockPos(1, 2, 1), uniqueName("builder"));
		try {
			// Contact sur la face est du vaisseau (normale du monde vers le vaisseau : −X), 20 kN·s à 15 m/s.
			Vec3 world = Vec3.atCenterOf(helper.absolutePos(station)).add(-0.5, 0.0, 0.0);
			List<ShipImpact> impacts = List.of(new ShipImpact(ship.getTransform().toLocal(world), world, new Vec3(-1.0, 0.0, 0.0), 20_000.0, 15.0));
			ship.setOwner(adventurer.getUUID(), adventurer.getScoreboardName());
			helper.assertTrue(!GridDamage.worldDamageAllowed(level, adventurer, helper.absolutePos(station)), "aventure : casse permise");
			GridDamage.applyImpacts(level, ship, impacts);
			helper.assertTrue(ChunkConstructionStore.get(level, helper.absolutePos(station)) == null, "station abîmée par un joueur en aventure");
			ship.setOwner(builder.getUUID(), builder.getScoreboardName());
			GridDamage.applyImpacts(level, ship, impacts);
			helper.assertTrue(ChunkConstructionStore.get(level, helper.absolutePos(station)) != null, "station intacte malgré le choc");
		} finally {
			ConstructionTests.remove(helper, adventurer);
			ConstructionTests.remove(helper, builder);
			ship.discard();
		}
		helper.succeed();
	}
}
