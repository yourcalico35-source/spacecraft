package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.CommonFields;
import java.util.List;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;

/**
 * Serveur vers client : barre d'outils du siège de commande où le joueur est assis (P9_DESIGN §6.9, §12), à l'assise, à
 * chaque changement (barre, équipement) et toutes les secondes si l'affichage change (noms, cibles absentes). Pour chaque
 * emplacement : l'action (le client route les bascules d'amortisseurs et de verrouillage par l'entrée du pilote, sans casser
 * la prédiction), l'icône (objet du bloc visé), la clé du libellé de l'action, le nom donné à la cible et des drapeaux ;
 * plus l'emplacement équipé. {@code vehicleId} : le vaisseau, ou la monture d'un siège de la grille du monde ({@code seat} :
 * position locale au vaisseau, ou du monde) ; −1 : le joueur n'est plus assis (barre vanilla).
 */
public record SeatToolbarPayload(int vehicleId, BlockPos seat, List<Slot> slots, int equipped) implements CustomPacketPayload {
	/** Cible introuvable dans la construction. */
	public static final int MISSING = 1;
	/** Cible en marche (bloc), pour les actions de marche/arrêt. */
	public static final int ON = 1 << 1;
	/** Emplacement {@code equip}. */
	public static final int EQUIP = 1 << 2;

	public record Slot(Optional<ActionSlot> action, Item icon, String labelKey, String name, int flags) {
		public static final Slot EMPTY = new Slot(Optional.empty(), Items.AIR, "", "", 0);

		public boolean has(int flag) {
			return (flags & flag) != 0;
		}

		public static final StreamCodec<RegistryFriendlyByteBuf, Slot> STREAM_CODEC = StreamCodec.composite(
			ByteBufCodecs.optional(ActionSlot.STREAM_CODEC), Slot::action,
			ByteBufCodecs.registry(Registries.ITEM), Slot::icon,
			ByteBufCodecs.stringUtf8(256), Slot::labelKey,
			ByteBufCodecs.stringUtf8(CommonFields.NAME_MAX * 4), Slot::name,
			ByteBufCodecs.VAR_INT, Slot::flags,
			Slot::new);
	}

	public static final SeatToolbarPayload CLEAR = new SeatToolbarPayload(-1, BlockPos.ZERO, List.of(), -1);

	public SeatToolbarPayload {
		slots = List.copyOf(slots.subList(0, Math.min(slots.size(), ActionList.SIZE)));
	}

	public boolean isEmpty() {
		return slots.stream().allMatch(slot -> slot.action().isEmpty());
	}

	public static final Type<SeatToolbarPayload> TYPE = new Type<>(SpaceCraft.id("seat_toolbar"));
	public static final StreamCodec<RegistryFriendlyByteBuf, SeatToolbarPayload> CODEC = StreamCodec.composite(
		ByteBufCodecs.VAR_INT, SeatToolbarPayload::vehicleId,
		BlockPos.STREAM_CODEC, SeatToolbarPayload::seat,
		Slot.STREAM_CODEC.apply(ByteBufCodecs.list(ActionList.SIZE)), SeatToolbarPayload::slots,
		ByteBufCodecs.VAR_INT, SeatToolbarPayload::equipped,
		SeatToolbarPayload::new);

	@Override
	public Type<SeatToolbarPayload> type() {
		return TYPE;
	}
}
