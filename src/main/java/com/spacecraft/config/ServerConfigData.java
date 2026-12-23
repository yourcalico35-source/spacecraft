package com.spacecraft.config;

import com.mojang.serialization.Codec;
import com.mojang.serialization.Dynamic;
import com.spacecraft.SpaceCraft;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;
import net.minecraft.world.level.saveddata.SavedDataType;

/**
 * Réglages serveur gardés avec le monde : {@code data/spacecraft/server_config.dat}, écrit par {@code /spacecraft config} et
 * relu au démarrage du serveur ({@link #load}). Seules les valeurs qui diffèrent du défaut sont écrites. Un réglage inconnu, non
 * entier ou hors bornes dans le fichier est ignoré (défaut, avertissement dans le journal) : le monde se charge toujours.
 */
public final class ServerConfigData extends SavedData {
	/** Lecture indulgente : chaque entrée est jugée seule ; écriture : les valeurs telles quelles. */
	static final Codec<ServerConfigData> CODEC = Codec.of(
		Codec.unboundedMap(Codec.STRING, Codec.INT).comap(data -> data.values),
		Codec.unboundedMap(Codec.STRING, Codec.PASSTHROUGH).map(ServerConfigData::validated)
	).fieldOf("settings").codec();
	public static final SavedDataType<ServerConfigData> TYPE = new SavedDataType<>(SpaceCraft.id("server_config"), ServerConfigData::new, CODEC, null);

	/** Appelés (thread serveur) après chaque changement par commande : une famille y renvoie ce qui en dépend (écran, etc.). */
	private static final List<Consumer<MinecraftServer>> LISTENERS = new CopyOnWriteArrayList<>();

	private Map<String, Integer> values;

	public ServerConfigData() {
		this(Map.of());
	}

	private ServerConfigData(Map<String, Integer> values) {
		this.values = values;
	}

	/** Valeurs gardées (hors défaut). */
	public Map<String, Integer> values() {
		return values;
	}

	/** Entrées valides seulement ; les autres sont écartées avec un avertissement. */
	static ServerConfigData validated(Map<String, Dynamic<?>> raw) {
		Map<String, Integer> valid = new HashMap<>();
		raw.forEach((name, dynamic) -> {
			IntSetting setting = ServerSettings.find(name);
			if (setting == null) {
				SpaceCraft.LOGGER.warn("server_config : réglage inconnu « {} » ignoré", name);
				return;
			}
			Number number = dynamic.asNumber().result().orElse(null);
			if (number == null || number.doubleValue() != Math.rint(number.doubleValue())) {
				SpaceCraft.LOGGER.warn("server_config : valeur non entière pour « {} » ignorée (défaut {})", name, setting.defaultValue());
			} else if (!setting.inBounds(number.longValue())) {
				SpaceCraft.LOGGER.warn("server_config : {} hors bornes pour « {} » ({} à {}), défaut {} gardé", number, name, setting.min(),
					setting.max(), setting.defaultValue());
			} else {
				valid.put(name, number.intValue());
			}
		});
		return new ServerConfigData(Map.copyOf(valid));
	}

	public static void initialize() {
		ServerLifecycleEvents.SERVER_STARTED.register(ServerConfigData::load);
		// Un monde n'hérite pas des réglages du précédent (solo : même processus pour plusieurs mondes).
		ServerLifecycleEvents.SERVER_STOPPED.register(server -> ServerSettings.resetAll());
	}

	/** S'abonne aux changements faits par commande. */
	public static void onChanged(Consumer<MinecraftServer> listener) {
		LISTENERS.add(listener);
	}

	/** Valeurs du monde appliquées aux réglages statiques (démarrage du serveur). */
	public static void load(MinecraftServer server) {
		ServerSettings.apply(server.getDataStorage().computeIfAbsent(TYPE).values);
	}

	/** Réglages courants gardés avec le monde (après un changement par {@link IntSetting#set} ou {@link ServerSettings#resetAll}). */
	public static void store(MinecraftServer server) {
		ServerConfigData data = server.getDataStorage().computeIfAbsent(TYPE);
		data.values = Map.copyOf(ServerSettings.overrides());
		data.setDirty();
		LISTENERS.forEach(listener -> listener.accept(server));
	}
}
