package com.spacecraft.test;

import com.mojang.authlib.GameProfile;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.ComponentSource;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.grid.construction.ConstructionState;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.ship.attach.ServerShipAttachments;
import io.netty.channel.embedded.EmbeddedChannel;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;

/** Aides communes des GameTests de construction (P4). */
final class ConstructionTests {
	private ConstructionTests() {
	}

	/** Joueur fictif en survie, les pieds au centre du bloc relatif {@code feet}. */
	static ServerPlayer survivalPlayer(GameTestHelper helper, BlockPos feet) {
		return player(helper, GameType.SURVIVAL, feet);
	}

	/**
	 * Joueur fictif connecté (comme {@code ShipAttachGameTests#survivalPlayer}) dans le mode donné, les pieds au centre du
	 * bloc relatif {@code feet}.
	 */
	static ServerPlayer player(GameTestHelper helper, GameType mode, BlockPos feet) {
		return player(helper, mode, feet, "mock-" + mode.getName());
	}

	/** Comme {@link #player(GameTestHelper, GameType, BlockPos)}, avec un nom de joueur (équipes vanilla, propriétaires). */
	static ServerPlayer player(GameTestHelper helper, GameType mode, BlockPos feet, String name) {
		return player(helper, mode, feet, name, UUID.randomUUID());
	}

	/** Comme {@link #player(GameTestHelper, GameType, BlockPos, String)}, avec un UUID donné (propriétaire d'une grille, P9). */
	static ServerPlayer player(GameTestHelper helper, GameType mode, BlockPos feet, String name, UUID id) {
		return player(helper, mode, feet, name, id, new Connection(PacketFlow.SERVERBOUND));
	}

	/**
	 * Comme {@link #player(GameTestHelper, GameType, BlockPos, String, UUID)}, sur la connexion donnée (sonde des paquets reçus :
	 * {@code PacketProbe}).
	 */
	static ServerPlayer player(GameTestHelper helper, GameType mode, BlockPos feet, String name, UUID id, Connection connection) {
		return player(helper, () -> mode, feet, name, id, connection);
	}

	/** Comme {@link #player(GameTestHelper, GameType, BlockPos, String)}, dont le mode change en cours de test. */
	static ServerPlayer player(GameTestHelper helper, Supplier<GameType> mode, BlockPos feet, String name) {
		return player(helper, mode, feet, name, UUID.randomUUID(), new Connection(PacketFlow.SERVERBOUND));
	}

	private static ServerPlayer player(GameTestHelper helper, Supplier<GameType> mode, BlockPos feet, String name, UUID id, Connection connection) {
		CommonListenerCookie cookie = CommonListenerCookie.createInitial(new GameProfile(id, name), false);
		ServerPlayer player = new ServerPlayer(helper.getLevel().getServer(), helper.getLevel(), cookie.gameProfile(), cookie.clientInformation()) {
			@Override
			public GameType gameMode() {
				return mode.get();
			}
		};
		new EmbeddedChannel(connection);
		helper.getLevel().getServer().getPlayerList().placeNewPlayer(connection, player, cookie);
		player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
		player.setGameMode(mode.get());
		player.connection.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(ServerShipAttachments.session(player).teleports));
		Vec3 at = Vec3.atBottomCenterOf(helper.absolutePos(feet));
		player.snapTo(at.x, at.y, at.z, 0.0F, 0.0F);
		return player;
	}

	static void remove(GameTestHelper helper, ServerPlayer player) {
		helper.getLevel().getServer().getPlayerList().remove(player);
	}

	static void give(Player player, Item item, int count) {
		while (count > 0) {
			int stack = Math.min(count, item.getDefaultMaxStackSize());
			player.getInventory().add(new ItemStack(item, stack));
			count -= stack;
		}
	}

	/** Donne toutes les unités de la liste du bloc. */
	static void giveList(Player player, Block block) {
		for (Map.Entry<Item, Integer> entry : listOf(block).entrySet()) {
			give(player, entry.getKey(), entry.getValue());
		}
	}

	/** Multiensemble des unités de la liste du bloc. */
	static Map<Item, Integer> listOf(Block block) {
		ConstructionDefinition def = ConstructionDefinitions.get(block);
		Map<Item, Integer> units = new HashMap<>();
		for (int i = 0; i < def.unitCount(); i++) {
			units.merge(def.unit(i), 1, Integer::sum);
		}
		return units;
	}

	static int count(Player player, Item item) {
		return player.getInventory().countItem(item);
	}

	static GridContext context(GameTestHelper helper, BlockPos relative) {
		return StaticGridManager.get(helper.getLevel()).contextAt(helper.absolutePos(relative));
	}

	static ConstructionState read(GameTestHelper helper, BlockPos relative) {
		return ConstructionService.read(context(helper, relative), helper.absolutePos(relative));
	}

	/** Soude à la vitesse de la soudeuse jusqu'au bout ou au premier manque ; renvoie le dernier résultat. */
	static ConstructionRules.WeldResult weld(GridContext context, BlockPos pos, ComponentSource source, int maxTicks) {
		ConstructionDefinition def = ConstructionDefinitions.get(context.getBlockState(pos));
		ConstructionRules.WeldResult result = null;
		for (int tick = 0; tick < maxTicks; tick++) {
			result = ConstructionService.weld(context, pos, source, def.weldPerTick(ConstructionSettings.welderSpeed));
			if (result == null || result.outcome() != ConstructionRules.WeldOutcome.PROGRESS) {
				return result;
			}
		}
		return result;
	}

	/** Meule jusqu'au retrait (ou au premier arrêt) ; renvoie le nombre de ticks. */
	static int grind(GridContext context, BlockPos pos, ComponentSource source, Player receiver, int maxTicks) {
		for (int tick = 0; tick < maxTicks; tick++) {
			ConstructionDefinition def = ConstructionDefinitions.get(context.getBlockState(pos));
			if (def == null) {
				return tick;
			}
			ConstructionRules.GrindResult result = ConstructionService.grind(context, pos, source, def.weldPerTick(ConstructionSettings.grinderSpeed),
				receiver);
			if (result.outcome() != ConstructionRules.GrindOutcome.PROGRESS) {
				return tick + 1;
			}
		}
		return maxTicks;
	}
}
