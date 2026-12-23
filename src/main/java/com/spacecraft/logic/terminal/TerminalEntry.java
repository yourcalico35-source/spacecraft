package com.spacecraft.logic.terminal;

import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.CommonFields;
import com.spacecraft.logic.StatusDetail;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntityType;

/**
 * Ligne du terminal de grille (P9_DESIGN §6.8) : un bloc fonctionnel de la construction, tel que le client l'affiche et
 * le choisit comme cible d'action. Identifiant stable, membre de la construction (index de l'en-tête), position dans sa
 * grille, bloc et type de block entity (actions déclarées : {@code BlockActions#of}), nom donné (vide : nom du bloc), masque
 * des groupes (bits de la table de l'en-tête), drapeaux, valeur principale (propriété et valeur ; propriété vide : aucune) et
 * état détaillé ({@link StatusDetail}, P9 lot 3 : outils de vaisseau ; {@link StatusDetail.Status#NONE} sinon). Limite de puissance
 * d'un propulseur (%, {@link #NO_POWER_LIMIT} pour tout autre bloc) : à part, la valeur principale d'un propulseur étant sa poussée.
 */
public record TerminalEntry(long blockId, int member, BlockPos pos, Block block, BlockEntityType<?> type, String name, int groups, int flags,
		String mainProperty, float mainValue, StatusDetail.Status status, byte powerLimit) {
	public static final int ENABLED = 1;
	public static final int FUNCTIONAL = 1 << 1;
	public static final int WORKING = 1 << 2;
	public static final int HAS_SCREEN = 1 << 3;
	public static final int HAS_ACTIONS = 1 << 4;
	public static final int ON_OFF = 1 << 5;
	/** Le bloc peut être équipé depuis une barre d'outils ({@code Equippable}). */
	public static final int EQUIPPABLE = 1 << 6;
	/** Bloc sans limite de puissance (tout bloc sauf un propulseur). */
	public static final byte NO_POWER_LIMIT = -1;

	public TerminalEntry {
		pos = pos.immutable();
	}

	/** Sans état détaillé. */
	public TerminalEntry(long blockId, int member, BlockPos pos, Block block, BlockEntityType<?> type, String name, int groups, int flags,
		String mainProperty, float mainValue) {
		this(blockId, member, pos, block, type, name, groups, flags, mainProperty, mainValue, StatusDetail.Status.NONE);
	}

	/** Sans limite de puissance. */
	public TerminalEntry(long blockId, int member, BlockPos pos, Block block, BlockEntityType<?> type, String name, int groups, int flags,
		String mainProperty, float mainValue, StatusDetail.Status status) {
		this(blockId, member, pos, block, type, name, groups, flags, mainProperty, mainValue, status, NO_POWER_LIMIT);
	}

	/** Propulseur : sa limite de puissance se règle au terminal. */
	public boolean hasPowerLimit() {
		return powerLimit >= 0;
	}

	public boolean has(int flag) {
		return (flags & flag) != 0;
	}

	public boolean inGroup(int groupIndex) {
		return groupIndex >= 0 && groupIndex < 32 && (groups & (1 << groupIndex)) != 0;
	}

	public static final StreamCodec<RegistryFriendlyByteBuf, TerminalEntry> STREAM_CODEC = StreamCodec.composite(
		ByteBufCodecs.LONG, TerminalEntry::blockId,
		ByteBufCodecs.VAR_INT, TerminalEntry::member,
		BlockPos.STREAM_CODEC, TerminalEntry::pos,
		ByteBufCodecs.registry(Registries.BLOCK), TerminalEntry::block,
		ByteBufCodecs.registry(Registries.BLOCK_ENTITY_TYPE), TerminalEntry::type,
		ByteBufCodecs.stringUtf8(CommonFields.NAME_MAX * 4), TerminalEntry::name,
		ByteBufCodecs.INT, TerminalEntry::groups,
		ByteBufCodecs.VAR_INT, TerminalEntry::flags,
		ByteBufCodecs.stringUtf8(ActionSlot.MAX_ID), TerminalEntry::mainProperty,
		ByteBufCodecs.FLOAT, TerminalEntry::mainValue,
		StatusDetail.Status.STREAM_CODEC, TerminalEntry::status,
		ByteBufCodecs.BYTE, TerminalEntry::powerLimit,
		TerminalEntry::new);
}
