package com.spacecraft.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.spacecraft.access.AccessRules;
import com.spacecraft.access.BlockOwner;
import com.spacecraft.access.ContainerOwnership;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.group.GroupBook;
import com.spacecraft.group.GroupRegistry;
import com.spacecraft.group.GroupTeams;
import com.spacecraft.logic.Construct;
import com.spacecraft.logic.ConstructResolver;
import java.util.UUID;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.coordinates.BlockPosArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.jspecify.annotations.Nullable;

/**
 * {@code /spacecraft owner} (opérateurs, niveau 2) : reprise de propriété des blocs du monde (audit du 2026-12-05, 2.B6,
 * docs/OWNERSHIP.md §2.6). Recours pour les blocs qu'un ancien allié a laissés dans une base (tourelle qui vise son hôte, poste de
 * pilotage du monde réservé à l'équipage de son poseur), que le terminal signale.
 * <ul>
 *   <li>{@code set <pos> <joueur>} : le bloc du mod en {@code pos} (case principale d'un bloc de plusieurs cases) ou le conteneur
 *       vanilla (les deux moitiés d'un double coffre) passe à ce joueur ;</li>
 *   <li>{@code transfer <pos> <ancien> <nouveau>} : tous les blocs du mod posés par {@code ancien} dans la construction du bloc
 *       du mod en {@code pos} (grilles du monde reliées par connecteurs ou articulations) passent à {@code nouveau}. Les blocs
 *       des vaisseaux amarrés ne changent pas : ils appartiennent au propriétaire du vaisseau. {@code ancien} : UUID, joueur
 *       connu, ou, s'il ne désigne aucun des deux, nom du poseur enregistré avec ses blocs (celui que montre l'info-bulle du
 *       terminal, pour un joueur que le serveur n'a jamais vu).</li>
 * </ul>
 * Un joueur se désigne par son pseudo (connecté, ou déjà vu par le serveur : table des joueurs vus des groupes, sans requête au
 * réseau) ou par son UUID. Le nom enregistré avec le bloc est le nom courant du joueur, s'il est connu.
 */
public final class OwnerCommands {
	private OwnerCommands() {
	}

	public static void initialize() {
		CommandRegistrationCallback.EVENT.register((dispatcher, buildContext, selection) -> register(dispatcher));
	}

	private static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("spacecraft")
			.then(Commands.literal("owner").requires(Commands.hasPermission(Commands.LEVEL_GAMEMASTERS))
				.then(Commands.literal("set")
					.then(Commands.argument("pos", BlockPosArgument.blockPos())
						.then(Commands.argument("player", StringArgumentType.word())
							.executes(context -> set(context.getSource(), BlockPosArgument.getLoadedBlockPos(context, "pos"),
								StringArgumentType.getString(context, "player"))))))
				.then(Commands.literal("transfer")
					.then(Commands.argument("pos", BlockPosArgument.blockPos())
						.then(Commands.argument("from", StringArgumentType.word())
							.then(Commands.argument("to", StringArgumentType.word())
								.executes(context -> transfer(context.getSource(), BlockPosArgument.getLoadedBlockPos(context, "pos"),
									StringArgumentType.getString(context, "from"), StringArgumentType.getString(context, "to")))))))));
	}

	/** Le bloc ou le conteneur en {@code pos} passe à {@code playerText}. */
	private static int set(CommandSourceStack source, BlockPos pos, String playerText) {
		ServerLevel level = source.getLevel();
		BlockOwner owner = player(source.getServer(), playerText);
		if (owner == null) {
			source.sendFailure(Component.translatable("message.spacecraft.group.refused.unknown_player", playerText));
			return 0;
		}
		BlockPos main = MultiCellBlock.owner(pos, level.getBlockState(pos), level::getBlockState);
		BlockEntity blockEntity = level.getBlockEntity(main);
		if (blockEntity instanceof SEBlockEntity block && !block.isHosted()) {
			block.setPlacer(owner.id(), owner.knownName());
		} else if (blockEntity != null && ContainerOwnership.isProtectable(blockEntity)) {
			setContainerOwner(blockEntity, owner);
			BlockEntity other = ContainerOwnership.otherHalf(level, blockEntity.getBlockPos(), blockEntity.getBlockState());
			if (other != null) {
				setContainerOwner(other, owner);
			}
		} else {
			source.sendFailure(Component.translatable("command.spacecraft.owner.none", pos.getX(), pos.getY(), pos.getZ()));
			return 0;
		}
		Component label = AccessRules.ownerLabel(source.getServer(), owner);
		source.sendSuccess(() -> Component.translatable("command.spacecraft.owner.set", level.getBlockState(main).getBlock().getName(),
			main.getX(), main.getY(), main.getZ(), label), true);
		return 1;
	}

	/** Blocs de {@code fromText} dans la construction du bloc en {@code pos}, passés à {@code toText}. */
	private static int transfer(CommandSourceStack source, BlockPos pos, String fromText, String toText) {
		MinecraftServer server = source.getServer();
		ServerLevel level = source.getLevel();
		// Ancien poseur : par UUID ou joueur connu ; sinon par le nom enregistré avec ses blocs (poseur que le serveur n'a jamais vu).
		BlockOwner from = player(server, fromText);
		String fromName = from == null ? fromText : null;
		BlockOwner to = player(server, toText);
		if (to == null) {
			source.sendFailure(Component.translatable("message.spacecraft.group.refused.unknown_player", toText));
			return 0;
		}
		BlockPos main = MultiCellBlock.owner(pos, level.getBlockState(pos), level::getBlockState);
		GridContext context = level.getBlockEntity(main) instanceof SEBlockEntity block && !block.isHosted() ? block.gridContext() : null;
		if (context == null) {
			source.sendFailure(Component.translatable("command.spacecraft.owner.none", pos.getX(), pos.getY(), pos.getZ()));
			return 0;
		}
		int moved = 0;
		for (Construct.Member member : ConstructResolver.resolve(context).members()) {
			if (member.context().isShip()) {
				continue;
			}
			for (SEBlockEntity blockEntity : member.grid().blockEntities()) {
				UUID placer = blockEntity.placer();
				if (blockEntity.isRemoved() || blockEntity.isHosted() || placer == null) {
					continue;
				}
				if (from != null && from.id().equals(placer) || fromName != null && fromName.equalsIgnoreCase(blockEntity.placerName())) {
					blockEntity.setPlacer(to.id(), to.knownName());
					moved++;
				}
			}
		}
		if (from == null && moved == 0) {
			source.sendFailure(Component.translatable("message.spacecraft.group.refused.unknown_player", fromText));
			return 0;
		}
		int count = moved;
		Component fromLabel = from != null ? AccessRules.ownerLabel(server, from) : Component.literal(fromText);
		Component toLabel = AccessRules.ownerLabel(server, to);
		source.sendSuccess(() -> Component.translatable("command.spacecraft.owner.transferred", count, fromLabel, toLabel), true);
		return count;
	}

	private static void setContainerOwner(BlockEntity blockEntity, BlockOwner owner) {
		ContainerOwnership.setOwner(blockEntity, owner);
		blockEntity.setChanged();
	}

	/**
	 * Joueur désigné par {@code text} : UUID, sinon pseudo d'un joueur connecté ou déjà vu ({@link GroupTeams#resolve}, sans
	 * requête au réseau) ; null s'il est inconnu. Son nom : celui du joueur connecté, sinon le dernier vu, sinon celui du cache des
	 * profils (lu par UUID), sinon aucun.
	 */
	static @Nullable BlockOwner player(MinecraftServer server, String text) {
		GroupBook book = GroupRegistry.get(server).book();
		UUID id = null;
		try {
			id = UUID.fromString(text);
		} catch (IllegalArgumentException notAnId) {
			// Un pseudo, pas un UUID.
		}
		if (id == null) {
			id = GroupTeams.resolve(server, book, text);
		}
		if (id == null) {
			return null;
		}
		ServerPlayer online = server.getPlayerList().getPlayer(id);
		String name = online != null ? online.getScoreboardName() : book.knownName(id);
		if (name == null) {
			name = server.services().nameToIdCache().get(id).map(NameAndId::name).orElse("");
		}
		return new BlockOwner(id, name);
	}
}
