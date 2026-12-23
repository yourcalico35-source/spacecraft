package com.spacecraft.network;

import com.spacecraft.SpaceCraft;
import com.spacecraft.core.TestHooks;
import com.spacecraft.network.payload.VersionCheckPayload;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerConfigurationNetworking;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ConfigurationTask;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import net.minecraft.server.players.NameAndId;

/**
 * Contrôle de version côté serveur, en phase de configuration (docs/ARCHITECTURE.md §5) :
 * <ol>
 *   <li>au début de la configuration, avant la synchronisation des registres de Fabric (phase {@link #PHASE}, ordonnée avant la
 *       phase par défaut de {@code BEFORE_CONFIGURE}), une tâche de configuration envoie l'empreinte et le build du serveur ;</li>
 *   <li>le client répond avec les siens ; empreintes différentes : déconnexion ; builds différents : connexion, avertissement
 *       dans le chat après l'entrée en jeu ; identiques : rien ;</li>
 *   <li>client qui n'annonce pas le canal du contrôle (ancien SpaceCraft, ou sans le mod) : déconnexion ; client muet :
 *       déconnexion au bout de {@link VersionCheck#TIMEOUT_MILLIS}.</li>
 * </ol>
 * L'hôte d'une partie solo ou d'un monde ouvert au réseau local (même jar) n'est pas contrôlé ; ses invités le sont. Un serveur
 * sans le mod n'envoie rien : le client ne bloque jamais de lui-même.
 */
public final class ServerVersionCheck {
	/** Phase de {@code BEFORE_CONFIGURE}, avant la phase par défaut (synchronisation des registres de Fabric). */
	public static final Identifier PHASE = SpaceCraft.id("version_check");
	public static final ConfigurationTask.Type TASK_TYPE = new ConfigurationTask.Type(PHASE.toString());

	/** Contrôles en attente de réponse, par connexion (retirés à la réponse, au délai ou à la déconnexion). */
	private static final Map<ServerConfigurationPacketListenerImpl, CheckTask> RUNNING = new ConcurrentHashMap<>();
	/** Avertissements à montrer après l'entrée en jeu, par joueur. */
	private static final Map<UUID, Component> WARNINGS = new ConcurrentHashMap<>();

	private ServerVersionCheck() {
	}

	public static void register() {
		Event<ServerConfigurationConnectionEvents.Configure> beforeConfigure = ServerConfigurationConnectionEvents.BEFORE_CONFIGURE;
		beforeConfigure.addPhaseOrdering(PHASE, Event.DEFAULT_PHASE);
		beforeConfigure.register(PHASE, ServerVersionCheck::beforeConfigure);
		// Fabric appelle les récepteurs de configuration sur le fil réseau. On y note seulement l'arrivée de la réponse (un tick
		// du serveur plus long que le délai ne coupe pas un client qui a répondu à temps) ; la décision et la déconnexion se font
		// sur le fil du serveur. Réponse non demandée ou en double (rafale d'un client hostile) : ignorée ici, rien n'est confié
		// au fil du serveur.
		ServerConfigurationNetworking.registerGlobalReceiver(VersionCheckPayload.TYPE, (payload, context) -> {
			ServerConfigurationPacketListenerImpl handler = context.packetListener();
			CheckTask task = RUNNING.get(handler);
			if (task != null && task.answer()) {
				context.server().execute(() -> onReply(handler, task, payload));
			}
		});
		ServerConfigurationConnectionEvents.DISCONNECT.register((handler, server) -> {
			RUNNING.remove(handler);
			WARNINGS.remove(handler.getOwner().id());
		});
		ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
			Component warning = WARNINGS.remove(handler.getPlayer().getUUID());
			if (warning != null) {
				handler.getPlayer().sendSystemMessage(warning);
			}
		});
		ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> WARNINGS.remove(handler.getPlayer().getUUID()));
	}

	private static void beforeConfigure(ServerConfigurationPacketListenerImpl handler, MinecraftServer server) {
		// Reconfiguration d'un joueur déjà contrôlé, ou hôte de la partie (même jar) : rien à contrôler, aucune attente.
		if (ServerConfigurationNetworking.isReconfiguring(handler) || server.isSingleplayerOwner(new NameAndId(handler.getOwner()))) {
			return;
		}
		LocalVersion.Identity local = LocalVersion.get();
		if (!ServerConfigurationNetworking.canSend(handler, VersionCheckPayload.TYPE)) {
			// Refus dès BEFORE_CONFIGURE (fil réseau), avant la synchronisation des registres de Fabric, pour que le joueur lise
			// notre message et non celui de Fabric. Effets connus, sans conséquence :
			// - vanilla journalise « handleDisconnection() called twice » (WARN) : la déconnexion est traitée une fois ici, puis
			//   au tick de la connexion fermée ;
			// - client vanilla : Fabric veut aussi le déconnecter (registres incompatibles), deuxième appel ignoré ;
			// - client Fabric sans le mod : Fabric ajoute quand même sa tâche de synchronisation des registres ; elle ne démarre pas
			//   (connexion fermée) et Fabric peut lever une IllegalStateException (tâche restante), que le réseau avale ;
			// dans tous les cas, notre message, envoyé le premier, est celui que le client affiche.
			SpaceCraft.LOGGER.warn("Contrôle de version : connexion refusée à {} : son jeu n'a pas le contrôle de version de SpaceCraft "
				+ "(ancienne version, ou sans le mod) ; serveur {}", handler.getOwner().name(), local.build());
			handler.disconnect(requiredMessage(local.build()));
			return;
		}
		handler.addTask(new CheckTask(handler, local));
	}

	/** Réponse du client (fil du serveur), la première arrivée pour cette tâche. Après le délai ou la déconnexion : ignorée. */
	private static void onReply(ServerConfigurationPacketListenerImpl handler, CheckTask task, VersionCheckPayload reply) {
		RUNNING.remove(handler, task);
		if (!task.finish() || !handler.isAcceptingMessages()) {
			return;
		}
		VersionCheck.Announcement server = task.local.announcement();
		VersionCheck.Announcement client = VersionCheck.Announcement.parse(reply.fingerprint(), reply.build());
		String name = handler.getOwner().name();
		String[] builds = VersionCheck.describeBuilds(server, reply.fingerprint(), reply.build());
		switch (VersionCheck.compare(server, client)) {
			case INCOMPATIBLE -> {
				SpaceCraft.LOGGER.warn("Contrôle de version : connexion refusée à {} : SpaceCraft incompatible. Serveur {} (empreinte {}), "
					+ "client {} (empreinte {})", name, server.build(), server.fingerprint(), VersionCheck.displayBuild(reply.build()),
					VersionCheck.displayFingerprint(reply.fingerprint()));
				handler.disconnect(Component.translatableWithFallback(VersionCheck.KEY_INCOMPATIBLE, VersionCheck.EN_INCOMPATIBLE,
					builds[0], builds[1]));
			}
			case BUILD_DIFFERS -> {
				SpaceCraft.LOGGER.warn("Contrôle de version : {} a SpaceCraft {}, le serveur {} : versions différentes mais compatibles "
					+ "(empreinte {})", name, builds[1], builds[0], VersionCheck.shortFingerprint(server.fingerprint()));
				WARNINGS.put(handler.getOwner().id(), Component.translatableWithFallback(VersionCheck.KEY_BUILD_DIFFERS,
					VersionCheck.EN_BUILD_DIFFERS, builds[0], builds[1]).withStyle(ChatFormatting.YELLOW));
				handler.completeTask(TASK_TYPE);
			}
			case COMPATIBLE -> {
				SpaceCraft.LOGGER.info("Contrôle de version : {} a le même SpaceCraft que le serveur, {}", name, server.build());
				handler.completeTask(TASK_TYPE);
			}
		}
	}

	/** Message de déconnexion d'un client sans le contrôle (lisible sans les clés du mod). */
	public static Component requiredMessage(String serverBuild) {
		return Component.translatableWithFallback(VersionCheck.KEY_REQUIRED, VersionCheck.EN_REQUIRED, VersionCheck.displayBuild(serverBuild));
	}

	private static long timeoutMillis() {
		long hooked = TestHooks.versionCheckTimeoutMillis();
		return hooked > 0 ? hooked : VersionCheck.TIMEOUT_MILLIS;
	}

	/**
	 * Tâche de configuration : envoie l'annonce du serveur, puis attend la réponse ({@link #onReply} la termine par
	 * {@code completeTask}, la seule voie que Fabric accepte aussi pour une tâche de {@code BEFORE_CONFIGURE}). {@link #tick},
	 * appelé à chaque tick de la connexion tant que la tâche est en cours, borne l'attente, sauf si la réponse est déjà arrivée.
	 */
	private static final class CheckTask implements ConfigurationTask {
		private final ServerConfigurationPacketListenerImpl handler;
		private final LocalVersion.Identity local;
		/** Réponse arrivée (fil réseau) : la tâche n'expire plus, même si sa décision attend encore le fil du serveur. */
		private final AtomicBoolean answered = new AtomicBoolean();
		private final AtomicBoolean finished = new AtomicBoolean();
		private volatile long startNanos;
		private volatile boolean started;

		CheckTask(ServerConfigurationPacketListenerImpl handler, LocalVersion.Identity local) {
			this.handler = handler;
			this.local = local;
		}

		@Override
		public void start(Consumer<Packet<?>> sender) {
			startNanos = System.nanoTime();
			started = true;
			RUNNING.put(handler, this);
			sender.accept(ServerConfigurationNetworking.createClientboundPacket(new VersionCheckPayload(local.fingerprint(), local.build())));
		}

		/** Vrai pour la première réponse reçue (fil réseau) ; les suivantes sont ignorées. */
		boolean answer() {
			return answered.compareAndSet(false, true);
		}

		/** Vrai pour le premier qui termine la tâche (réponse ou délai). */
		boolean finish() {
			return finished.compareAndSet(false, true);
		}

		@Override
		public boolean tick() {
			long timeout = timeoutMillis();
			boolean waiting = started && !answered.get() && !finished.get();
			if (waiting && VersionCheck.expired(startNanos, System.nanoTime(), timeout) && finish()) {
				RUNNING.remove(handler);
				SpaceCraft.LOGGER.warn("Contrôle de version : {} n'a pas répondu en {} : déconnecté (serveur {})", handler.getOwner().name(),
					VersionCheck.seconds(timeout), local.build());
				handler.disconnect(Component.translatableWithFallback(VersionCheck.KEY_TIMEOUT, VersionCheck.EN_TIMEOUT,
					VersionCheck.displayBuild(local.build())));
			}
			// Jamais vrai : une tâche terminée par vanilla (finishCurrentTask) bloquerait les tâches de BEFORE_CONFIGURE de Fabric.
			return false;
		}

		@Override
		public Type type() {
			return TASK_TYPE;
		}
	}
}
