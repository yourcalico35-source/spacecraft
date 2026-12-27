package com.spacecraft.logic.terminal;

import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.CommonFields;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.level.block.Block;

/**
 * En-tête du terminal de grille (P9_DESIGN §6.8) : libellés des membres de la construction (vaisseaux nommés, stations ; le
 * premier est la grille de l'ancre), emplacement de couleur de chaque membre ({@link GridSlots} : 0 pour la grille de l'ancre,
 * stable tant que le menu est ouvert ; couleur : {@link GridPalette}), table des noms de groupes (au plus 32 : bits du masque
 * des entrées), liste tronquée ou non, et, si le terminal est ouvert assis, les six barres d'outils du poste (onglet « Barre
 * d'outils » ; aucune si le terminal n'est pas ouvert assis) et son emplacement équipé ({@link CockpitBlockEntity#slotId}).
 *
 * <p>Blocs d'autrui (audit du 2026-12-05, 2.B6) : nombre de blocs du monde de la construction dont le poseur n'est pas allié au
 * propriétaire du terminal ({@code foreign}), et les {@value #MAX_FOREIGN} premiers (type, position, poseur) : le terminal ne
 * liste pas ces blocs, qu'un ancien allié a pu laisser dans la base (tourelle qui vise son hôte, poste de pilotage réservé).
 */
public record TerminalHeader(List<String> members, List<Integer> slots, List<String> groups, boolean truncated, List<ActionList> toolbars,
		int equipped, int foreign, List<Foreign> foreignBlocks) {
	public static final int MAX_MEMBERS = 64;
	public static final int MAX_GROUPS = 32;
	/** Blocs d'autrui détaillés au plus (les autres sont seulement comptés). */
	public static final int MAX_FOREIGN = 8;
	/** Longueur d'un nom de poseur (pseudo de 16 caractères, ou UUID d'un inconnu). */
	private static final int OWNER_MAX = 36;
	public static final TerminalHeader EMPTY = new TerminalHeader(List.of(), List.of(), false, List.of(), -1);

	/** Bloc d'autrui signalé : type, position dans le monde, nom de son poseur. */
	public record Foreign(Block block, BlockPos pos, String owner) {
		public Foreign {
			owner = clip(owner, OWNER_MAX);
		}

		public static final StreamCodec<RegistryFriendlyByteBuf, Foreign> STREAM_CODEC = StreamCodec.composite(
			ByteBufCodecs.registry(Registries.BLOCK), Foreign::block,
			BlockPos.STREAM_CODEC, Foreign::pos,
			ByteBufCodecs.stringUtf8(OWNER_MAX * 4), Foreign::owner,
			Foreign::new);
	}

	public TerminalHeader {
		// Bornes du paquet garanties côté serveur (revue finale) : un libellé trop long ferait échouer l'envoi.
		members = members.subList(0, Math.min(members.size(), MAX_MEMBERS)).stream().map(label -> clip(label, CommonFields.NAME_MAX * 4)).toList();
		// Un emplacement par membre (manquant : son index ; négatif : 0).
		List<Integer> fixed = new ArrayList<>(members.size());
		for (int i = 0; i < members.size(); i++) {
			fixed.add(i < slots.size() ? Math.max(0, slots.get(i)) : i);
		}
		slots = List.copyOf(fixed);
		groups = groups.subList(0, Math.min(groups.size(), MAX_GROUPS)).stream().map(group -> clip(group, CommonFields.GROUP_NAME_MAX * 4)).toList();
		toolbars = List.copyOf(toolbars);
		foreignBlocks = List.copyOf(foreignBlocks.subList(0, Math.min(foreignBlocks.size(), MAX_FOREIGN)));
		foreign = Math.max(foreign, foreignBlocks.size());
	}

	/** Sans bloc d'autrui signalé (tests). */
	public TerminalHeader(List<String> members, List<Integer> slots, List<String> groups, boolean truncated, List<ActionList> toolbars,
		int equipped) {
		this(members, slots, groups, truncated, toolbars, equipped, 0, List.of());
	}

	/** Sans emplacements de couleur : chaque membre a son index (tests). */
	public TerminalHeader(List<String> members, List<String> groups, boolean truncated, List<ActionList> toolbars, int equipped) {
		this(members, List.of(), groups, truncated, toolbars, equipped);
	}

	private static String clip(String text, int maxChars) {
		if (text.length() <= maxChars) {
			return text;
		}
		int end = maxChars;
		if (Character.isHighSurrogate(text.charAt(end - 1))) {
			end--;
		}
		return text.substring(0, end);
	}

	/** Ouvert assis à un poste : l'onglet de la barre d'outils est proposé. */
	public boolean seated() {
		return !toolbars.isEmpty();
	}

	/** Emplacement de couleur du membre {@code member} (hors de la liste : son index). */
	public int slot(int member) {
		return member >= 0 && member < slots.size() ? slots.get(member) : Math.max(0, member);
	}

	/** Index du groupe dans la table, ou −1. */
	public int groupIndex(String name) {
		return groups.indexOf(name);
	}

	public static final StreamCodec<RegistryFriendlyByteBuf, TerminalHeader> STREAM_CODEC = StreamCodec.composite(
		ByteBufCodecs.stringUtf8(CommonFields.NAME_MAX * 4).apply(ByteBufCodecs.list(MAX_MEMBERS)), TerminalHeader::members,
		ByteBufCodecs.VAR_INT.apply(ByteBufCodecs.list(MAX_MEMBERS)), TerminalHeader::slots,
		ByteBufCodecs.stringUtf8(CommonFields.GROUP_NAME_MAX * 4).apply(ByteBufCodecs.list(MAX_GROUPS)), TerminalHeader::groups,
		ByteBufCodecs.BOOL, TerminalHeader::truncated,
		ActionList.STREAM_CODEC.apply(ByteBufCodecs.list(CockpitBlockEntity.BARS)), TerminalHeader::toolbars,
		ByteBufCodecs.VAR_INT, TerminalHeader::equipped,
		ByteBufCodecs.VAR_INT, TerminalHeader::foreign,
		Foreign.STREAM_CODEC.apply(ByteBufCodecs.list(MAX_FOREIGN)), TerminalHeader::foreignBlocks,
		TerminalHeader::new);
}
