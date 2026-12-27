package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.blockentity.ship.CockpitBlockEntity;
import com.spacecraft.logic.ActionList;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.CommonFields;
import java.util.ArrayList;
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
import org.jspecify.annotations.Nullable;

/**
 * Serveur vers client : barres d'outils du siège de commande où le joueur est assis (P9_DESIGN §6.9, §12), à l'assise, à
 * chaque changement (barre, équipement) et toutes les secondes si l'affichage change (noms, cibles absentes). À l'assise, les six
 * barres ; ensuite, seulement celles qui ont changé ({@link #changesSince}, que le client applique par {@link #appliedTo}). Pour
 * chaque emplacement : l'action (le client route les bascules d'amortisseurs et de verrouillage par l'entrée du pilote, sans casser
 * la prédiction), l'icône (objet du bloc visé), la clé du libellé de l'action, le nom donné à la cible et des drapeaux ;
 * plus l'emplacement équipé ({@link CockpitBlockEntity#slotId}, −1 : aucun). {@code vehicleId} : le vaisseau, ou la monture d'un
 * siège de la grille du monde ({@code seat} : position locale au vaisseau, ou du monde) ; −1 : le joueur n'est plus assis (barre vanilla).
 * {@code reseated} : premier message d'un autre siège où le serveur a rassis le joueur d'office, toujours à son poste (vaisseau recréé,
 * scindé ou absorbé) : le client garde la barre affichée au lieu de revenir à la première.
 */
public record SeatToolbarPayload(int vehicleId, BlockPos seat, List<Bar> bars, int equipped, boolean reseated) implements CustomPacketPayload {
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

	/** Barre {@code index} (0 à 5) : ses 9 emplacements, ou aucun si elle est vide (deux octets sur le fil). */
	public record Bar(int index, List<Slot> slots) {
		public Bar {
			slots = slots.stream().allMatch(slot -> slot.action().isEmpty()) ? List.of()
				: List.copyOf(slots.subList(0, Math.min(slots.size(), ActionList.SIZE)));
		}

		public boolean isEmpty() {
			return slots.isEmpty();
		}

		/** Emplacement {@code slot}, vide hors de la liste. */
		public Slot slot(int slot) {
			return slot >= 0 && slot < slots.size() ? slots.get(slot) : Slot.EMPTY;
		}

		public static final StreamCodec<RegistryFriendlyByteBuf, Bar> STREAM_CODEC = StreamCodec.composite(
			ByteBufCodecs.VAR_INT, Bar::index,
			Slot.STREAM_CODEC.apply(ByteBufCodecs.list(ActionList.SIZE)), Bar::slots,
			Bar::new);
	}

	public static final SeatToolbarPayload CLEAR = new SeatToolbarPayload(-1, BlockPos.ZERO, List.of(), -1);

	public SeatToolbarPayload {
		bars = List.copyOf(bars);
	}

	public SeatToolbarPayload(int vehicleId, BlockPos seat, List<Bar> bars, int equipped) {
		this(vehicleId, seat, bars, equipped, false);
	}

	/** Le même message, qui dit au client que son joueur a été rassis d'office. */
	public SeatToolbarPayload asReseated() {
		return new SeatToolbarPayload(vehicleId, seat, bars, equipped, true);
	}

	/** Barre {@code index}, vide si le message ne la porte pas. */
	public Bar bar(int index) {
		Bar bar = find(index);
		return bar == null ? new Bar(index, List.of()) : bar;
	}

	private @Nullable Bar find(int index) {
		for (Bar bar : bars) {
			if (bar.index() == index) {
				return bar;
			}
		}
		return null;
	}

	/** Toutes les barres sont vides. */
	public boolean isEmpty() {
		return bars.stream().allMatch(Bar::isEmpty);
	}

	/** Même siège de la même monture. */
	public boolean sameSeat(@Nullable SeatToolbarPayload other) {
		return other != null && other.vehicleId == vehicleId && other.seat.equals(seat);
	}

	/** Message à envoyer à un client qui a reçu {@code sent} : les seules barres qui ont changé, ou tout pour un autre siège. */
	public SeatToolbarPayload changesSince(@Nullable SeatToolbarPayload sent) {
		if (!sameSeat(sent)) {
			return this;
		}
		return new SeatToolbarPayload(vehicleId, seat, bars.stream().filter(bar -> !bar.equals(sent.bar(bar.index()))).toList(), equipped);
	}

	/** Les six barres, une fois ce message appliqué à {@code shown}, l'état d'avant (oublié pour un autre siège). */
	public SeatToolbarPayload appliedTo(@Nullable SeatToolbarPayload shown) {
		List<Bar> result = new ArrayList<>(CockpitBlockEntity.BARS);
		for (int index = 0; index < CockpitBlockEntity.BARS; index++) {
			Bar bar = find(index);
			result.add(bar == null && sameSeat(shown) ? shown.bar(index) : bar(index));
		}
		return new SeatToolbarPayload(vehicleId, seat, result, equipped);
	}

	public static final Type<SeatToolbarPayload> TYPE = new Type<>(SpaceCraft.id("seat_toolbar"));
	public static final StreamCodec<RegistryFriendlyByteBuf, SeatToolbarPayload> CODEC = StreamCodec.composite(
		ByteBufCodecs.VAR_INT, SeatToolbarPayload::vehicleId,
		BlockPos.STREAM_CODEC, SeatToolbarPayload::seat,
		Bar.STREAM_CODEC.apply(ByteBufCodecs.list(CockpitBlockEntity.BARS)), SeatToolbarPayload::bars,
		ByteBufCodecs.VAR_INT, SeatToolbarPayload::equipped,
		ByteBufCodecs.BOOL, SeatToolbarPayload::reseated,
		SeatToolbarPayload::new);

	@Override
	public Type<SeatToolbarPayload> type() {
		return TYPE;
	}
}
