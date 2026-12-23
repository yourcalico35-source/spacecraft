package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;

/**
 * Client vers serveur : édition des raccourcis de construction de la barre d'action depuis la palette G
 * ({@code ConstructionShortcuts}). {@code CREATE} : raccourci du bloc {@code block} dans l'emplacement {@code slot} ;
 * {@code MOVE} : raccourci de {@code slot} déplacé vers {@code target} (échange avec un autre raccourci) ; {@code REMOVE} :
 * raccourci de {@code slot} supprimé. {@code block} ne sert qu'à {@code CREATE} (air sinon), {@code target} qu'à {@code MOVE}.
 * Le serveur valide tout (emplacements 0 à 8, bloc de la palette, joueur, débit) ; le client ne fait qu'afficher.
 */
public record ConstructionShortcutPayload(Action action, byte slot, byte target, Identifier block) implements CustomPacketPayload {
	public enum Action {
		CREATE, MOVE, REMOVE
	}

	public static final Type<ConstructionShortcutPayload> TYPE = new Type<>(SpaceCraft.id("construction_shortcut"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ConstructionShortcutPayload> CODEC = CustomPacketPayload.codec(
		ConstructionShortcutPayload::write, ConstructionShortcutPayload::read);

	private static final Identifier NONE = Identifier.withDefaultNamespace("air");

	public static ConstructionShortcutPayload create(int slot, Identifier block) {
		return new ConstructionShortcutPayload(Action.CREATE, (byte) slot, (byte) slot, block);
	}

	public static ConstructionShortcutPayload move(int from, int to) {
		return new ConstructionShortcutPayload(Action.MOVE, (byte) from, (byte) to, NONE);
	}

	public static ConstructionShortcutPayload remove(int slot) {
		return new ConstructionShortcutPayload(Action.REMOVE, (byte) slot, (byte) slot, NONE);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeEnum(action);
		buf.writeByte(slot);
		buf.writeByte(target);
		buf.writeIdentifier(block);
	}

	private static ConstructionShortcutPayload read(RegistryFriendlyByteBuf buf) {
		return new ConstructionShortcutPayload(buf.readEnum(Action.class), buf.readByte(), buf.readByte(), buf.readIdentifier());
	}

	@Override
	public Type<ConstructionShortcutPayload> type() {
		return TYPE;
	}
}
