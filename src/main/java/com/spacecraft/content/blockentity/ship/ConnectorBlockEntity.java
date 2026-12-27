package com.spacecraft.content.blockentity.ship;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.conveyor.ConveyorSink;
import com.spacecraft.logic.StatusDetail;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigSchema;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.config.Configurable;
import com.spacecraft.logic.config.CopyableSettings;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.ship.ShipSettings;
import com.spacecraft.ship.dock.ConnectorEject;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.UUIDUtil;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.StringRepresentable;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/**
 * Connecteur (P8_DESIGN §5.5) : réglage du verrouillage automatique ({@value #AUTO_LOCK_KEY}, sauvegardé, à bord comme dans
 * le monde) et, pour un connecteur du monde seulement, son lien ({@value #LINK_KEY} : {@code {ship: UUID, pos: BlockPos}}, le
 * vaisseau verrouillé et la position locale de son connecteur). Le lien d'un connecteur de vaisseau est porté par le
 * vaisseau ({@code ShipDockState}, clé {@code dock}) ; un {@code link} relu à bord (connecteur du monde assemblé en
 * vaisseau) est ignoré et effacé.
 *
 * <p>Aucune énergie en v1 (P8_DESIGN §12) ; nœud passif du réseau de convoyeurs de sa grille (par ses faces arrière).
 *
 * <p>Transfert Vider/Recevoir (P8_DESIGN §5.7 bis, 2026-10-14) : mode {@link TransferMode} ({@value #TRANSFER_MODE_KEY},
 * absent en mode normal). Un connecteur « vider » verrouillé à un connecteur « recevoir » envoie le contenu des cargos de sa
 * grille dans ceux de la grille d'en face ({@code ConnectorTransfer}, fin de la phase d'amarrage), si les propriétaires des
 * deux côtés ont chacun le droit de commander le connecteur de l'autre. Le résultat de chaque passage est noté ici
 * ({@link #noteTransfer}, transitoire, jamais sauvegardé) : ligne d'état de l'écran générique et du terminal
 * ({@link StatusDetail}). Chaque changement de mode incrémente {@link #transferModeVersion} (transitoire) : le service remet
 * alors à zéro l'état de la paire (délai d'attente, droits).
 *
 * <p>Mode Éjecter (2026-12-16, en fin d'énumération) : puits de dernier recours du réseau de convoyeurs ({@link ConveyorSink}) ;
 * il détruit ce que les cargos n'ont pas pris, au débit de {@link ConnectorEject}, et ne tire jamais rien lui-même. Aucun objet ne
 * tombe dans le monde : les joueurs proches voient seulement une animation à la sortie du port.
 * Verrouillé, il n'éjecte pas (il partage les réseaux comme en mode normal) ; prêt face à un autre connecteur non plus.
 *
 * <p>Réglable par l'écran générique (clic accroupi, {@link Configurable}) : verrouillage automatique et mode de transfert. Pas
 * de marche/arrêt.
 */
public class ConnectorBlockEntity extends SEBlockEntity implements Configurable, StatusDetail, ConveyorSink {
	public static final String AUTO_LOCK_KEY = "auto_lock";
	public static final String LINK_KEY = "link";
	public static final String TRANSFER_MODE_KEY = "transfer_mode";
	/** Champ du verrouillage automatique (booléen). */
	public static final int FIELD_AUTO_LOCK = ConfigSchema.FIRST_BLOCK_FIELD;
	/** Champ du mode de transfert (index d'option : normal, vider, recevoir, éjecter). */
	public static final int FIELD_TRANSFER_MODE = ConfigSchema.FIRST_BLOCK_FIELD + 1;
	private static final ConfigSchema SCHEMA = ConfigSchema.of(
		ConfigField.bool(FIELD_AUTO_LOCK, "gui.spacecraft.config.connector.auto_lock"),
		ConfigField.choice(FIELD_TRANSFER_MODE, "gui.spacecraft.config.connector.transfer", List.of("gui.spacecraft.config.connector.transfer.normal",
			"gui.spacecraft.config.connector.transfer.drain", "gui.spacecraft.config.connector.transfer.receive",
			"gui.spacecraft.config.connector.transfer.eject")));
	/**
	 * Le mode de transfert est propre à chaque connecteur : Vider et Recevoir vont par paire, et Éjecter détruit les objets ; donné à
	 * tous, il viderait la grille. Éjecter ne se colle pas non plus ({@link #acceptsPaste}).
	 */
	private static final CopyableSettings COPYABLE = new CopyableSettings(List.of(FIELD_AUTO_LOCK), List.of(FIELD_TRANSFER_MODE), List.of(),
		"gui.spacecraft.config.paste_connector");

	/** Clés des lignes d'état du transfert. */
	public static final String STATUS_TRANSFERRING = "gui.spacecraft.connector.status.transferring";
	public static final String STATUS_IDLE = "gui.spacecraft.connector.status.idle";
	public static final String STATUS_FULL = "gui.spacecraft.connector.status.full";
	public static final String STATUS_WAITING_RECEIVE = "gui.spacecraft.connector.status.waiting_receive";
	public static final String STATUS_WAITING_DRAIN = "gui.spacecraft.connector.status.waiting_drain";
	public static final String STATUS_REFUSED = "gui.spacecraft.connector.status.refused";
	public static final String STATUS_NO_CARGO = "gui.spacecraft.connector.status.no_cargo";
	public static final String STATUS_NO_PARTNER_CARGO = "gui.spacecraft.connector.status.no_partner_cargo";
	public static final String STATUS_DISABLED = "gui.spacecraft.connector.status.disabled";
	/** Début commun des clés des lignes d'état du mode Éjecter, que lui seul affiche. */
	public static final String STATUS_EJECT = "gui.spacecraft.connector.status.eject";
	/** Clés des lignes d'état du mode Éjecter. */
	public static final String STATUS_EJECTING = "gui.spacecraft.connector.status.ejecting";
	public static final String STATUS_EJECT_IDLE = "gui.spacecraft.connector.status.eject_idle";
	public static final String STATUS_EJECT_BLOCKED = "gui.spacecraft.connector.status.eject_blocked";
	public static final String STATUS_EJECT_LOCKED = "gui.spacecraft.connector.status.eject_locked";
	public static final String STATUS_EJECT_DOCKING = "gui.spacecraft.connector.status.eject_docking";
	public static final String STATUS_EJECT_OFF = "gui.spacecraft.connector.status.eject_off";
	public static final String STATUS_EJECT_DISABLED = "gui.spacecraft.connector.status.eject_disabled";
	public static final String STATUS_EJECT_UNLOADED = "gui.spacecraft.connector.status.eject_unloaded";
	/** Argument : nom du bloc à souder. */
	public static final String STATUS_EJECT_STORAGE = "gui.spacecraft.connector.status.eject_storage";
	public static final String STATUS_EJECT_ARMING = "gui.spacecraft.connector.status.eject_arming";
	/**
	 * Au-delà de tant de ticks sans passage de {@code ConnectorTransfer}, le connecteur n'est plus dans une paire verrouillée
	 * active (déverrouillé, partenaire non chargé ou non fonctionnel) : « En attente ».
	 */
	private static final int PAIRED_TICKS = 5;
	/**
	 * Objets passés depuis moins de tant de ticks : encore « Transfert en cours » (pas de clignotement en fin de transfert, ni
	 * quand la réception se libère au compte-gouttes). Au moins le délai d'attente du service après un passage sans objet.
	 */
	private static final int RECENT_MOVE_TICKS = 40;
	private static final long NEVER = Long.MIN_VALUE;

	/** Lien d'un connecteur du monde : vaisseau verrouillé et position locale de son connecteur. */
	public record WorldLink(UUID ship, BlockPos pos) {
	}

	/** Mode de transfert : l'ordre est celui des options du champ (et la valeur de la propriété {@code transfer_mode}). */
	public enum TransferMode implements StringRepresentable {
		/** Ne fait que partager les réseaux (P8). */
		NORMAL("normal"),
		/** Vide les cargos de sa grille vers un connecteur « recevoir ». */
		DRAIN("drain"),
		/** Range dans les cargos de sa grille ce qu'envoie un connecteur « vider ». */
		RECEIVE("receive"),
		/** Détruit ce que les cargos de son réseau ne prennent plus (dernier recours) ; ne tire jamais rien. */
		EJECT("eject");

		private final String name;

		TransferMode(String name) {
			this.name = name;
		}

		@Override
		public String getSerializedName() {
			return name;
		}

		static TransferMode byName(String name) {
			for (TransferMode mode : values()) {
				if (mode.name.equals(name)) {
					return mode;
				}
			}
			return NORMAL;
		}
	}

	/** Résultat d'un passage de {@code ConnectorTransfer} sur une paire dont ce connecteur vide ou reçoit, vu de ce côté. */
	public enum TransferOutcome {
		/** Partenaire verrouillé dans un mode qui ne complète pas celui-ci (normal, ou le même). */
		WAITING,
		/** Des objets sont passés. */
		MOVED,
		/** Des objets attendent côté « vider », mais les cargos de réception n'en prennent aucun. */
		FULL,
		/** Rien à transférer : cargos du côté « vider » vides. */
		IDLE,
		/** Les propriétaires des deux côtés n'ont pas le droit de commander chacun le connecteur de l'autre. */
		REFUSED,
		/** Aucun cargo disponible relié à ce connecteur (par son réseau de convoyeurs propre). */
		NO_CARGO,
		/** Aucun cargo disponible relié au connecteur d'en face. */
		NO_PARTNER_CARGO
	}

	private boolean autoLock;
	private TransferMode transferMode = TransferMode.NORMAL;
	private @Nullable WorldLink worldLink;
	/** État transitoire du transfert (serveur) : dernier résultat, son tick, dernier tick où des objets sont passés. */
	private TransferOutcome lastOutcome = TransferOutcome.WAITING;
	private long outcomeTick = NEVER;
	private long movedTick = NEVER;
	/** Incrémenté à chaque changement de mode (transitoire) : le service repart de zéro pour la paire. */
	private int transferModeVersion;
	/** État transitoire du mode Éjecter (débit, conditions du tick, délai d'armement, animation à annoncer). */
	private final ConnectorEject eject = new ConnectorEject();

	public ConnectorBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.CONNECTOR, pos, state);
	}

	public boolean autoLock() {
		return autoLock;
	}

	public void setAutoLock(boolean autoLock) {
		if (this.autoLock != autoLock) {
			this.autoLock = autoLock;
			setChanged();
		}
	}

	public TransferMode transferMode() {
		return transferMode;
	}

	/**
	 * Change le mode de transfert ; vrai s'il a changé. Tous les chemins passent par ici (écran, terminal, minuterie, barre, programme) :
	 * le passage en Éjecter y ouvre le délai d'armement ({@link ConnectorEject#ARM_TICKS}).
	 */
	public boolean setTransferMode(TransferMode mode) {
		if (transferMode == mode) {
			return false;
		}
		transferMode = mode;
		transferModeVersion++;
		eject.rearm(level);
		// L'état affiché repart de zéro : rien de l'ancien mode (« Transfert en cours » récent compris).
		outcomeTick = NEVER;
		movedTick = NEVER;
		setChanged();
		return true;
	}

	/** Compteur des changements de mode (transitoire), pour remettre à zéro l'état de la paire dans le service. */
	public int transferModeVersion() {
		return transferModeVersion;
	}

	/** Lien du connecteur du monde, ou null (aucun, ou connecteur de vaisseau). */
	public @Nullable WorldLink worldLink() {
		return isHosted() ? null : worldLink;
	}

	/** Pose ou retire ({@code null}) le lien d'un connecteur du monde. */
	public void setWorldLink(@Nullable WorldLink link) {
		if (!java.util.Objects.equals(worldLink, link)) {
			worldLink = link;
			setChanged();
		}
	}

	// --- Transfert (état transitoire) ---------------------------------------------------------------

	/** Note le résultat du passage de ce tick ({@code ConnectorTransfer}, thread du serveur). */
	public void noteTransfer(TransferOutcome outcome, long gameTime) {
		lastOutcome = outcome;
		outcomeTick = gameTime;
		if (outcome == TransferOutcome.MOVED) {
			movedTick = gameTime;
		}
	}

	private static boolean within(long tick, long now, int window) {
		return tick != NEVER && now >= tick && now - tick <= window;
	}

	/**
	 * État du transfert : rien en mode normal ; « Transfert désactivé » si le serveur l'a coupé
	 * ({@code ShipSettings#connectorTransferPerTick} ≤ 0) ; sinon « Transfert en cours » (objets passés récemment), « Connecté :
	 * rien à transférer », et en alerte « Cargos de réception pleins » (des objets attendent, aucun n'entre, rien n'est passé
	 * récemment), « Refusé : autre propriétaire », « Aucun cargo relié » (ici ou en face), ou « En attente d'un connecteur en
	 * mode Recevoir / Vider » (pas de paire verrouillée active, ou partenaire dans un mode incompatible).
	 */
	@Override
	public Status statusDetail() {
		if (transferMode == TransferMode.NORMAL) {
			return Status.NONE;
		}
		if (transferMode == TransferMode.EJECT) {
			return ejectStatus();
		}
		if (ShipSettings.connectorTransferPerTick <= 0) {
			return new Status(STATUS_DISABLED, "", true);
		}
		long now = level != null ? level.getGameTime() : 0L;
		if (level == null || !within(outcomeTick, now, PAIRED_TICKS) || lastOutcome == TransferOutcome.WAITING) {
			return waiting();
		}
		boolean recentMove = within(movedTick, now, RECENT_MOVE_TICKS);
		return switch (lastOutcome) {
			case MOVED -> new Status(STATUS_TRANSFERRING, "", false);
			case FULL -> recentMove ? new Status(STATUS_TRANSFERRING, "", false) : new Status(STATUS_FULL, "", true);
			case IDLE -> new Status(recentMove ? STATUS_TRANSFERRING : STATUS_IDLE, "", false);
			case REFUSED -> new Status(STATUS_REFUSED, "", true);
			case NO_CARGO -> new Status(STATUS_NO_CARGO, "", true);
			case NO_PARTNER_CARGO -> new Status(STATUS_NO_PARTNER_CARGO, "", true);
			case WAITING -> waiting();
		};
	}

	private Status waiting() {
		return new Status(transferMode == TransferMode.DRAIN ? STATUS_WAITING_RECEIVE : STATUS_WAITING_DRAIN, "", true);
	}

	/**
	 * État du mode Éjecter : « Éjection en cours » (objets détruits récemment), « Rien à éjecter », et en alerte
	 * « Hors service : n'éjecte rien », « Éjection désactivée sur ce serveur », « Verrouillé : éjection suspendue », « Connecteur prêt en
	 * face : éjection suspendue », « Port obstrué », « Partie non chargée : éjection en attente », « À souder avant d'éjecter : (bloc) ».
	 * Pendant le délai d'armement : « Éjection dans quelques secondes ».
	 */
	private Status ejectStatus() {
		long now = level != null ? level.getGameTime() : 0L;
		return switch (eject.condition(this)) {
			case CLEAR -> new Status(eject.ejectedRecently(now) ? STATUS_EJECTING : STATUS_EJECT_IDLE, "", false);
			case OFF -> new Status(STATUS_EJECT_OFF, "", true);
			case DISABLED -> new Status(STATUS_EJECT_DISABLED, "", true);
			case LOCKED -> new Status(STATUS_EJECT_LOCKED, "", true);
			case DOCKING -> new Status(STATUS_EJECT_DOCKING, "", true);
			case BLOCKED -> new Status(STATUS_EJECT_BLOCKED, "", true);
			case UNLOADED -> new Status(STATUS_EJECT_UNLOADED, "", true);
			case STORAGE -> new Status(STATUS_EJECT_STORAGE, eject.waitedStorage().getBlockState().getBlock().getDescriptionId(), true);
			case ARMING -> new Status(STATUS_EJECT_ARMING, "", false);
		};
	}

	// --- Mode Éjecter (puits du réseau de convoyeurs) ---------------------------------------------------

	/** Objets que le connecteur peut détruire maintenant (0 hors du mode Éjecter). */
	@Override
	public int conveyorSinkRoom() {
		return transferMode == TransferMode.EJECT ? eject.room(this) : 0;
	}

	@Override
	public ItemStack acceptFromConveyor(ItemStack stack) {
		return transferMode == TransferMode.EJECT ? eject.accept(this, stack) : stack.copy();
	}

	/** Destination d'un trieur seulement en mode Éjecter. */
	@Override
	public boolean conveyorSinkEnabled() {
		return transferMode == TransferMode.EJECT;
	}

	/** Réserve de débit épuisée ou délai d'armement (le trieur attend son tour, sans alerte). */
	@Override
	public boolean conveyorSinkThrottled() {
		return transferMode == TransferMode.EJECT && eject.throttled(this);
	}

	/** Objets détruits par ce connecteur depuis son chargement (tests). */
	public long ejectedItems() {
		return eject.ejectedItems();
	}

	/** Conditions du mode Éjecter pour ce tick (tests, terminal). */
	public ConnectorEject.Condition ejectCondition() {
		return eject.condition(this);
	}

	// --- Configuration (écran générique) -------------------------------------------------------------

	@Override
	public ConfigSchema schema() {
		return SCHEMA;
	}

	@Override
	public boolean configure(ServerPlayer player, int fieldId, ConfigValue value) {
		if (fieldId == FIELD_AUTO_LOCK && value instanceof ConfigValue.Bool bool) {
			if (bool.value() == autoLock) {
				return false;
			}
			setAutoLock(bool.value());
			return true;
		}
		if (fieldId == FIELD_TRANSFER_MODE && value instanceof ConfigValue.Num num) {
			int index = (int) num.value();
			// Bornes déjà vérifiées par le service (options du schéma) ; défense en profondeur.
			return index >= 0 && index < TransferMode.values().length && setTransferMode(TransferMode.values()[index]);
		}
		return false;
	}

	@Override
	public boolean acceptsPaste(int fieldId, ConfigValue value) {
		return fieldId != FIELD_TRANSFER_MODE || !(value instanceof ConfigValue.Num num) || (int) num.value() != TransferMode.EJECT.ordinal();
	}

	@Override
	public @Nullable ConfigValue configValue(int fieldId) {
		return switch (fieldId) {
			case FIELD_AUTO_LOCK -> new ConfigValue.Bool(autoLock);
			case FIELD_TRANSFER_MODE -> new ConfigValue.Num(transferMode.ordinal());
			default -> null;
		};
	}

	@Override
	public CopyableSettings copyable() {
		return COPYABLE;
	}

	/** Ligne d'état de l'écran générique ({@link BlockConfigService#STATUS}) : celle du transfert, rien en mode normal. */
	@Override
	public CompoundTag screenState() {
		Status detail = statusDetail();
		CompoundTag tag = new CompoundTag();
		if (!detail.isEmpty()) {
			tag.putString(BlockConfigService.STATUS, detail.key());
			if (!detail.argument().isEmpty()) {
				tag.putString(BlockConfigService.STATUS_ARG, detail.argument());
			}
			if (detail.bad()) {
				tag.putBoolean(BlockConfigService.STATUS_BAD, true);
			}
		}
		return tag;
	}

	// --- Sauvegarde -------------------------------------------------------------------------------------

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		autoLock = input.getBooleanOr(AUTO_LOCK_KEY, false);
		transferMode = TransferMode.byName(input.getStringOr(TRANSFER_MODE_KEY, TransferMode.NORMAL.getSerializedName()));
		eject.rearm(level);
		worldLink = input.child(LINK_KEY).flatMap(link -> link.read("ship", UUIDUtil.CODEC)
			.flatMap(ship -> link.read("pos", BlockPos.CODEC).map(pos -> new WorldLink(ship, pos)))).orElse(null);
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.putBoolean(AUTO_LOCK_KEY, autoLock);
		if (transferMode != TransferMode.NORMAL) {
			output.putString(TRANSFER_MODE_KEY, transferMode.getSerializedName());
		}
		WorldLink link = worldLink();
		if (link != null) {
			ValueOutput child = output.child(LINK_KEY);
			child.store("ship", UUIDUtil.CODEC, link.ship());
			child.store("pos", BlockPos.CODEC, link.pos());
		}
	}
}
