package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.control.PilotInput;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Client vers serveur, à chaque tick de pilotage : commandes des 6 axes (repère du siège, bornées à [-1, 1] par le
 * serveur) et drapeaux. Le serveur ne l'accepte que du pilote aux commandes du vaisseau désigné.
 *
 * <p>Version 2 (P8, lot 0 ; champ ajouté en fin) : {@code seq}, numéro de l'entrée (un par tick client du pilote), et le
 * drapeau {@link #FLAG_TOGGLE_LOCK} (touche de verrouillage des connecteurs et trains, lot B). Depuis le lot E, une entrée
 * numérotée ({@code seq > 0}) est mise en file et appliquée au pré-tick, une par tick, drapeaux compris ; son numéro revient
 * dans la pose (accusé de la prédiction du client). {@code seq = 0} : entrée appliquée tout de suite, comme avant P8.
 */
public record PilotInputPayload(int shipId, PilotInput input, int flags, int seq) implements CustomPacketPayload {
	public static final Type<PilotInputPayload> TYPE = new Type<>(SpaceCraft.id("pilot_input"));
	public static final StreamCodec<RegistryFriendlyByteBuf, PilotInputPayload> CODEC = CustomPacketPayload.codec(
		PilotInputPayload::write, PilotInputPayload::read);

	/** Bascule des amortisseurs (front montant de la touche). */
	public static final int FLAG_TOGGLE_DAMPENERS = 1;
	/** Verrouillage ou déverrouillage de l'amarrage (front montant de la touche, lot B). */
	public static final int FLAG_TOGGLE_LOCK = 2;
	/**
	 * Tir ou utilisation maintenu de l'équipement du poste (P9_DESIGN §6.9, D9 ; réservé au lot S, posé par le client et
	 * appliqué au lot 2) : tenu, pas un front.
	 */
	public static final int FLAG_FIRE = 4;
	/**
	 * Bascule du frein à main des roues (front montant ; WHEELS_DESIGN, « Commandes » et « Réseau ») : appliquée à la consommation
	 * de l'entrée, comme les amortisseurs. Posé par le client au lot R3 (touche P si le vaisseau a des roues, ou touche dédiée).
	 */
	public static final int FLAG_TOGGLE_HANDBRAKE = 8;
	/**
	 * Drapeaux de front (bascules) : cumulés en « ou exclusif » quand la file du serveur jette des entrées (deux appuis
	 * s'annulent). Les autres drapeaux ({@link #FLAG_FIRE}) sont tenus : seule l'entrée la plus récente compte.
	 */
	public static final int EDGE_FLAGS = FLAG_TOGGLE_DAMPENERS | FLAG_TOGGLE_LOCK | FLAG_TOGGLE_HANDBRAKE;

	/** Entrée non numérotée. */
	public PilotInputPayload(int shipId, PilotInput input, int flags) {
		this(shipId, input, flags, 0);
	}

	public PilotInputPayload {
		flags &= 0xFF;
		seq = Math.max(seq, 0);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(shipId);
		buf.writeFloat(input.right());
		buf.writeFloat(input.up());
		buf.writeFloat(input.forward());
		buf.writeFloat(input.pitch());
		buf.writeFloat(input.yaw());
		buf.writeFloat(input.roll());
		buf.writeByte(flags);
		// v2 (P8)
		buf.writeVarInt(seq);
	}

	private static PilotInputPayload read(RegistryFriendlyByteBuf buf) {
		int shipId = buf.readVarInt();
		PilotInput input = new PilotInput(buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readFloat());
		int flags = buf.readUnsignedByte();
		return new PilotInputPayload(shipId, input, flags, buf.readVarInt());
	}

	/**
	 * Drapeaux d'une entrée {@code newer} qui absorbe une entrée plus ancienne jetée ({@code older}) : fronts cumulés en « ou
	 * exclusif », drapeaux tenus pris de la plus récente.
	 */
	public static int carryFlags(int older, int newer) {
		return ((older ^ newer) & EDGE_FLAGS) | (newer & ~EDGE_FLAGS);
	}

	public boolean toggleDampeners() {
		return (flags & FLAG_TOGGLE_DAMPENERS) != 0;
	}

	public boolean toggleLock() {
		return (flags & FLAG_TOGGLE_LOCK) != 0;
	}

	public boolean fireHeld() {
		return (flags & FLAG_FIRE) != 0;
	}

	public boolean toggleHandbrake() {
		return (flags & FLAG_TOGGLE_HANDBRAKE) != 0;
	}

	@Override
	public Type<PilotInputPayload> type() {
		return TYPE;
	}
}
