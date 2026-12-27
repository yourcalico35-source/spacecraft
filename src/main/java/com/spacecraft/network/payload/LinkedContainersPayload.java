package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.logic.CommonFields;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Block;

/**
 * Serveur vers client : conteneurs du même réseau que celui du menu {@code containerId} et que le joueur a le droit d'ouvrir, le sien
 * compris ({@code LinkedContainers}). Envoyé à l'ouverture, puis quand la liste change ; vide : plus de panneau. Rien n'y trahit un
 * conteneur interdit, pas même son existence. Au plus {@value #MAX_ENTRIES} lignes, sans pile ni composant d'objet : le paquet est borné ;
 * les suivants sont seulement comptés.
 *
 * @param containerId menu ouvert auquel la liste se rapporte
 * @param current     identifiant du conteneur ouvert (ligne surlignée)
 * @param entries     lignes, dans un ordre stable (copie non modifiable)
 * @param omitted     conteneurs que le joueur a aussi le droit d'ouvrir, au-delà de {@value #MAX_ENTRIES} lignes
 */
public record LinkedContainersPayload(int containerId, long current, List<Entry> entries, int omitted) implements CustomPacketPayload {
	public static final Type<LinkedContainersPayload> TYPE = new Type<>(SpaceCraft.id("linked_containers"));
	public static final StreamCodec<RegistryFriendlyByteBuf, LinkedContainersPayload> CODEC = CustomPacketPayload.codec(
		LinkedContainersPayload::write, LinkedContainersPayload::read);
	/** Conteneurs listés au plus. */
	public static final int MAX_ENTRIES = 128;
	/** Longueur au plus d'un nom (caractères UTF-16) : le double des points de code d'un nom donné. */
	public static final int MAX_NAME = 2 * CommonFields.NAME_MAX;
	private static final StreamCodec<RegistryFriendlyByteBuf, Block> BLOCK = ByteBufCodecs.registry(Registries.BLOCK);
	private static final StreamCodec<RegistryFriendlyByteBuf, Item> ITEM = ByteBufCodecs.registry(Registries.ITEM);

	/**
	 * Une ligne.
	 *
	 * @param blockId    identifiant stable du bloc, celui que le client renvoie pour l'ouvrir
	 * @param customName nom donné, vide : nom du bloc (traduit par le client)
	 * @param block      bloc du conteneur
	 * @param main       objet le plus abondant dedans ({@code minecraft:air} : vide)
	 * @param used       emplacements occupés
	 * @param size       emplacements
	 * @param pos        position dans sa grille (locale à bord)
	 * @param aboard     à bord d'un vaisseau
	 */
	public record Entry(long blockId, String customName, Block block, Item main, int used, int size, BlockPos pos, boolean aboard) {
		public Entry {
			customName = PayloadText.clip(customName, MAX_NAME);
			pos = pos.immutable();
		}

		/** Nom affiché : le nom donné, sinon celui du bloc. */
		public Component name() {
			return customName.isEmpty() ? block.getName() : Component.literal(customName);
		}
	}

	public LinkedContainersPayload {
		if (entries.size() > MAX_ENTRIES) {
			throw new IllegalArgumentException("Liste de conteneurs trop longue : " + entries.size());
		}
		if (omitted < 0) {
			throw new IllegalArgumentException("Nombre de conteneurs non listés négatif : " + omitted);
		}
		entries = List.copyOf(entries);
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeContainerId(containerId);
		buf.writeLong(current);
		buf.writeVarInt(entries.size());
		for (Entry entry : entries) {
			buf.writeLong(entry.blockId());
			buf.writeUtf(entry.customName(), MAX_NAME);
			BLOCK.encode(buf, entry.block());
			ITEM.encode(buf, entry.main());
			buf.writeVarInt(entry.used());
			buf.writeVarInt(entry.size());
			buf.writeBlockPos(entry.pos());
			buf.writeBoolean(entry.aboard());
		}
		buf.writeVarInt(omitted);
	}

	private static LinkedContainersPayload read(RegistryFriendlyByteBuf buf) {
		int containerId = buf.readContainerId();
		long current = buf.readLong();
		int count = buf.readVarInt();
		if (count < 0 || count > MAX_ENTRIES) {
			throw new DecoderException("Liste de conteneurs invalide : " + count + " lignes");
		}
		List<Entry> entries = new ArrayList<>(count);
		for (int i = 0; i < count; i++) {
			entries.add(new Entry(buf.readLong(), buf.readUtf(MAX_NAME), BLOCK.decode(buf), ITEM.decode(buf), buf.readVarInt(), buf.readVarInt(),
				buf.readBlockPos(), buf.readBoolean()));
		}
		int omitted = buf.readVarInt();
		if (omitted < 0) {
			throw new DecoderException("Liste de conteneurs invalide : " + omitted + " non listés");
		}
		return new LinkedContainersPayload(containerId, current, entries, omitted);
	}

	@Override
	public Type<LinkedContainersPayload> type() {
		return TYPE;
	}
}
