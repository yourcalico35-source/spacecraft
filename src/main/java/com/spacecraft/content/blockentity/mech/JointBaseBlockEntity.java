package com.spacecraft.content.blockentity.mech;

import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.mech.JointBase;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.SuppliedPower;
import com.spacecraft.grid.staticgrid.StaticGridBases;
import com.spacecraft.logic.StatusDetail;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigSchema;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.config.Configurable;
import com.spacecraft.logic.config.ConfigurableMenu;
import com.spacecraft.logic.config.CopyableSettings;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.joint.JointAxis;
import com.spacecraft.ship.joint.JointDrive;
import com.spacecraft.ship.joint.JointHeads;
import com.spacecraft.ship.joint.JointKind;
import com.spacecraft.ship.joint.JointService;
import com.spacecraft.ship.joint.JointSettings;
import com.spacecraft.ship.joint.WorldJointLink;
import com.spacecraft.ship.math.AxisRotation;
import java.util.List;
import java.util.Locale;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/**
 * Base d'articulation (P9_DESIGN §5.3, §5.5) : <b>source unique de la valeur articulaire</b> θ (D4) et de sa commande,
 * consommateur d'énergie ({@code idle + max·|θ̇|/maxRate}) et bloc réglable par l'écran générique.
 *
 * <p>NBT ({@value #KEY}) : {@code value}, {@code rate}, {@code mode} ({@code velocity} | {@code target}), {@code velocity},
 * {@code target}, {@code lower}/{@code upper} (absents : limites de la définition ; un rotor est alors sans limite),
 * {@code effort} (fraction de l'effort maximal), {@code locked}, {@code auto_head}, et pour une base posée dans le monde
 * {@code link} ({@link WorldJointLink}). Le lien d'une base à bord est le {@code DockLink} {@code JOINT} de son vaisseau.
 * Unités internes : radians ou blocs, rad/s ou m/s ; l'écran affiche degrés et tr/min (rotor, charnière).
 *
 * <p>Tick serveur : inscription au service des articulations ({@link JointService#noteTicked} : seule une base tickée ce
 * tick peut bouger), puis, sans tête et en verrouillage automatique de la tête, un essai toutes les
 * {@value #HEAD_RETRY_TICKS} ticks d'attacher une tête libre alignée ou d'en créer une (payée, {@link JointHeads}). Sans
 * essai automatique, l'état « tête déjà reliée » ({@link Status#HEAD_LOOPED}, laissé par une demande d'un joueur) est revu
 * au même rythme, sans rien rattacher : il retombe à « sans tête » quand plus aucune tête alignée bouclée n'est là.
 *
 * <p>État détaillé ({@link StatusDetail}) : au terminal de grille et en tête de l'écran générique (en rouge quand
 * l'articulation est empêchée : bloquée, surchargée, en conflit, sans énergie, tête manquante ou refusée).
 */
public class JointBaseBlockEntity extends SEBlockEntity implements PowerConsumer, Configurable, StatusDetail {
	public static final String KEY = "joint";
	private static final String AXIS_REVERSED = "axis_reversed";
	/** Délai entre deux essais automatiques d'apparition ou d'attache d'une tête (ticks). */
	public static final int HEAD_RETRY_TICKS = 100;
	/** Valeur des limites d'un rotor affichée « sans limite » (comme ±361° dans SE). */
	public static final double UNLIMITED_DEGREES = 361.0;

	// Champs du schéma de configuration (≥ 16).
	public static final int FIELD_STATUS = 16;
	public static final int FIELD_VALUE = 17;
	public static final int FIELD_MODE = 18;
	public static final int FIELD_VELOCITY = 19;
	public static final int FIELD_TARGET = 20;
	public static final int FIELD_LOWER = 21;
	public static final int FIELD_UPPER = 22;
	public static final int FIELD_EFFORT = 23;
	public static final int FIELD_LOCKED = 24;
	public static final int FIELD_AUTO_HEAD = 25;
	public static final int FIELD_ATTACHED = 26;

	/**
	 * Réglages copiés d'une articulation à l'autre (« Coller » seulement : ils la font bouger). Jamais « Attaché » ni « Tête
	 * automatique », qui créent ou détachent une tête. La cible avant le mode et la vitesse : la poser choisit le mode cible, et donne
	 * une allure à une articulation qui n'en avait pas.
	 */
	private static final CopyableSettings COPYABLE = new CopyableSettings(List.of(),
		List.of(FIELD_LOWER, FIELD_UPPER, FIELD_EFFORT, FIELD_TARGET, FIELD_MODE, FIELD_VELOCITY), List.of(), "gui.spacecraft.config.paste_joint");

	/**
	 * État affiché (écran, propriétés, terminal, messages) ; {@code LIMIT} : tête refusée, le groupe a déjà
	 * {@code JointSettings#maxJointsPerCluster} articulations ; {@code HEAD_LOOPED} : tête alignée refusée, déjà reliée à la
	 * grille de la base ({@code JointHeads.Result#LOOP}, 2026-12-02) ; {@code SHIP_LIMIT} : tête refusée par la limite de vaisseaux
	 * du propriétaire de la grille (base seule de sa grille, à bord ou dans le monde, {@code JointHeads#headRefusal}). Ajoutés en
	 * fin : les rangs transmis restent stables (l'écran reçoit le rang avec la liste des libellés du serveur, et affiche « ? »
	 * hors liste).
	 */
	public enum Status {
		IDLE, MOVING, LOCKED, AT_LIMIT, BLOCKED, OVERLOADED, CONFLICT, UNPOWERED, OFF, NOT_FUNCTIONAL, NO_HEAD, HEAD_MISSING, HEAD_OBSTRUCTED, HELD,
		LIMIT, HEAD_LOOPED, SHIP_LIMIT;

		public String key() {
			return "gui.spacecraft.joint.status." + name().toLowerCase(Locale.ROOT);
		}

		/** Articulation empêchée (alerte rouge au terminal et à l'écran). */
		public boolean bad() {
			return switch (this) {
				case BLOCKED, OVERLOADED, CONFLICT, UNPOWERED, HEAD_MISSING, HEAD_OBSTRUCTED, LIMIT, HEAD_LOOPED, SHIP_LIMIT -> true;
				default -> false;
			};
		}

		static List<String> keys() {
			return java.util.Arrays.stream(values()).map(Status::key).toList();
		}
	}

	private double value;
	private double rate;
	private JointDrive.Mode mode = JointDrive.Mode.VELOCITY;
	private double velocity;
	private double target;
	private double lower;
	private double upper;
	private double effort = 1.0;
	private boolean locked;
	private boolean autoHead = true;
	/** Charnière : axe opposé à {@link JointAxis#hingeAxis(Direction, int)} (base tournée avec sa grille), voir {@link #axis()}. */
	private boolean axisReversed;
	/** {@link #adoptLinkedAxis} déjà fait depuis le chargement : tout lien posé ensuite l'est avec {@link #axis()}. */
	private boolean axisAdopted;
	private @Nullable WorldJointLink worldLink;
	private long nextHeadAttempt = Long.MIN_VALUE;
	/** Une tête refusée le reste à l'écran jusqu'à ce tick, sauf nouvelle demande refusée ({@link #noteHeadRequest}, tête automatique). */
	private long refusalUntil = Long.MIN_VALUE;
	private final SuppliedPower supplied = new SuppliedPower();
	private Status status = Status.NO_HEAD;
	private long lastScreenRefresh;

	public JointBaseBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.JOINT_BASE, pos, state);
		BlockDefinitions.JointDefinition definition = definition();
		this.lower = definition.minValue();
		this.upper = definition.maxValue();
	}

	// --- Nature et commande -------------------------------------------------------------------------------

	public JointKind kind() {
		return getBlockState().getBlock() instanceof JointBase block ? block.kind() : JointKind.ROTOR;
	}

	public BlockDefinitions.JointDefinition definition() {
		return BlockDefinitions.joint(kind());
	}

	/** Valeur articulaire θ (radians ou blocs). */
	public double value() {
		return value;
	}

	/** Vitesse articulaire θ̇ (rad/s ou m/s). */
	public double rate() {
		return rate;
	}

	/** Nouvelle valeur et vitesse (service des articulations, ou rattachement d'une tête). */
	public void setMotion(double value, double rate) {
		if (value != this.value || rate != this.rate) {
			this.value = value;
			this.rate = rate;
			setChanged();
		}
	}

	public JointDrive.Mode mode() {
		return mode;
	}

	/** Vitesse commandée (rad/s ou m/s, signée). */
	public double velocity() {
		return velocity;
	}

	public double target() {
		return target;
	}

	public double lower() {
		return lower;
	}

	public double upper() {
		return upper;
	}

	/** Fraction de l'effort maximal (0 à 1). */
	public double effort() {
		return effort;
	}

	/** Couple (N·m) ou force (N) maximal réglé. */
	public double maxEffort() {
		return definition().maxEffort() * effort;
	}

	public boolean isLocked() {
		return locked;
	}

	public boolean autoHead() {
		return autoHead;
	}

	/**
	 * Consigne du tick pour {@link JointDrive}. Rotor sans limite en mode cible (revue finale, I8) : la valeur cumule les tours
	 * (elle n'est jamais ramenée dans un tour, la pose de la tête en dépend) ; la cible visée est donc
	 * {@code valeur + écart ramené dans ]−π, π]}, le chemin le plus court vers l'angle demandé, quel que soit le nombre de
	 * tours déjà faits.
	 */
	public JointDrive.Command command() {
		return command(value);
	}

	/** {@link #command()} pour la valeur courante {@code current} (celle de l'articulation du groupe, au pas du service). */
	public JointDrive.Command command(double current) {
		double goal = mode == JointDrive.Mode.TARGET && unlimitedRotor() ? JointDrive.shortestGoal(current, target) : target;
		return new JointDrive.Command(mode, velocity, goal, lower, upper, definition().maxRate());
	}

	/** Rotor sans limite (les deux limites infinies) : son angle se lit dans un tour. */
	public boolean unlimitedRotor() {
		return kind() == JointKind.ROTOR && !Double.isFinite(lower) && !Double.isFinite(upper);
	}

	/**
	 * Valeur articulaire affichée et lue par la logique (propriété {@code value}, écran) : celle d'un rotor sans limite ramenée
	 * dans ]−π, π] (]−180°, 180°]), pour qu'elle se compare à un angle demandé après plusieurs tours ; sinon {@link #value()}.
	 */
	public double turnValue() {
		return unlimitedRotor() ? JointDrive.wrapAngle(value) : value;
	}

	/** Vitesse commandée, bornée à la vitesse maximale ; passe en mode vitesse. Vrai si quelque chose a changé. */
	public boolean setVelocity(double velocity) {
		double clamped = Math.clamp(velocity, -definition().maxRate(), definition().maxRate());
		if (clamped == this.velocity && mode == JointDrive.Mode.VELOCITY) {
			return false;
		}
		this.velocity = clamped;
		this.mode = JointDrive.Mode.VELOCITY;
		setChanged();
		return true;
	}

	/** Cible (radians ou blocs, ramenée dans les limites de la définition) ; passe en mode cible. */
	public boolean setTarget(double target) {
		BlockDefinitions.JointDefinition definition = definition();
		double bounded = Double.isFinite(definition.minValue()) ? Math.clamp(target, definition.minValue(), definition.maxValue())
			: Math.clamp(target, -2.0 * Math.PI, 2.0 * Math.PI);
		if (bounded == this.target && mode == JointDrive.Mode.TARGET) {
			return false;
		}
		this.target = bounded;
		this.mode = JointDrive.Mode.TARGET;
		if (velocity == 0.0) {
			velocity = definition.maxRate() / 2.0;
		}
		setChanged();
		return true;
	}

	/** Inverse la vitesse commandée (action {@code reverse}). */
	public boolean reverse() {
		if (velocity == 0.0) {
			return false;
		}
		velocity = -velocity;
		mode = JointDrive.Mode.VELOCITY;
		setChanged();
		return true;
	}

	public boolean setLocked(boolean locked) {
		if (this.locked == locked) {
			return false;
		}
		this.locked = locked;
		setChanged();
		return true;
	}

	public boolean setAutoHead(boolean autoHead) {
		if (this.autoHead == autoHead) {
			return false;
		}
		this.autoHead = autoHead;
		nextHeadAttempt = Long.MIN_VALUE;
		setChanged();
		return true;
	}

	/** Limites (radians ou blocs ; infinies pour un rotor sans limite), bornées par la définition. */
	public boolean setLimits(double lower, double upper) {
		BlockDefinitions.JointDefinition definition = definition();
		double low = Double.isFinite(definition.minValue()) ? Math.clamp(lower, definition.minValue(), definition.maxValue()) : lower;
		double high = Double.isFinite(definition.maxValue()) ? Math.clamp(upper, definition.minValue(), definition.maxValue()) : upper;
		if (low == this.lower && high == this.upper) {
			return false;
		}
		this.lower = low;
		this.upper = high;
		setChanged();
		return true;
	}

	public boolean setEffort(double effort) {
		double clamped = Math.clamp(effort, 0.0, 1.0);
		if (clamped == this.effort) {
			return false;
		}
		this.effort = clamped;
		setChanged();
		return true;
	}

	// --- Lien ----------------------------------------------------------------------------------------------

	/** Lien d'une base posée dans le monde, ou null (aucun, ou base à bord : le lien est porté par le vaisseau). */
	public @Nullable WorldJointLink worldLink() {
		return isHosted() ? null : worldLink;
	}

	public void setWorldLink(@Nullable WorldJointLink link) {
		if (!java.util.Objects.equals(worldLink, link)) {
			boolean headChanged = (worldLink == null) != (link == null);
			worldLink = link;
			setChanged();
			if (headChanged && level instanceof ServerLevel serverLevel) {
				// Limite de vaisseaux et de bases : une base réduite à ce bloc compte si elle porte une tête.
				StaticGridBases.headChanged(serverLevel, gridPos());
			}
		}
	}

	/** Lien de la base à bord ({@code DockLink} {@code JOINT} de son vaisseau), ou null. */
	public @Nullable DockLink shipLink() {
		GridContext context = gridContext();
		return context != null && context.ship().orElse(null) instanceof ShipEntity ship ? ship.dock().linkAt(DockLink.Kind.JOINT, gridPos()) : null;
	}

	/** Une tête est liée (dans le monde ou à bord). */
	public boolean hasHead() {
		return isHosted() ? shipLink() != null : worldLink != null;
	}

	/**
	 * Géométrie de l'articulation pour une tête à créer ou à rattacher. Le sens de l'axe d'une charnière est celui d'avant une
	 * conversion qui a tourné la base : angle, cible, limites et vitesse gardent leur signe.
	 */
	public JointAxis axis() {
		JointAxis axis = defaultAxis();
		return axisReversed ? axis.reversed() : axis;
	}

	private JointAxis defaultAxis() {
		return JointAxis.spawn(kind(), gridPos(), SEBlock.facing(getBlockState()), FacingRollBlock.roll(getBlockState()));
	}

	/** Le lien fait foi : une base sauvegardée avant que le sens de l'axe ne soit noté le reprend de sa tête. */
	private void adoptLinkedAxis() {
		if (axisAdopted || kind() != JointKind.HINGE) {
			return;
		}
		JointAxis linked = null;
		if (!isHosted()) {
			linked = worldLink == null ? null : worldLink.axis();
		} else if (shipLink() instanceof DockLink link && link.joint() != null) {
			linked = link.joint().axis();
		}
		if (linked == null) {
			return;
		}
		axisAdopted = true;
		double side = linked.axis().dot(defaultAxis().axis());
		boolean reversed = side < 0.0;
		if (Math.abs(side) > 0.5 && reversed != axisReversed) {
			axisReversed = reversed;
			setChanged();
		}
	}

	/** Copie de réglages sauvegardés d'une base dans l'état {@code state}, tournée par {@code rotation} avec la grille : sens de l'axe. */
	public static CompoundTag rotated(CompoundTag data, BlockState state, AxisRotation rotation) {
		if (!(state.getBlock() instanceof JointBase block) || block.kind() != JointKind.HINGE) {
			return data;
		}
		boolean before = data.getCompoundOrEmpty(KEY).getBooleanOr(AXIS_REVERSED, false);
		boolean after = JointAxis.hingeReversedAfter(SEBlock.facing(state), FacingRollBlock.roll(state), before, rotation);
		if (after == before) {
			return data;
		}
		CompoundTag turned = data.copy();
		CompoundTag joint = turned.getCompoundOrEmpty(KEY);
		joint.putBoolean(AXIS_REVERSED, after);
		turned.put(KEY, joint);
		return turned;
	}

	// --- État -----------------------------------------------------------------------------------------------

	public Status status() {
		return status;
	}

	public void setStatus(Status status) {
		this.status = status;
	}

	/**
	 * Note ce qu'a donné une demande de tête (joueur, soudeuse) : l'écran de la base dit pourquoi elle est refusée, {@value #HEAD_RETRY_TICKS}
	 * ticks après la dernière demande au plus.
	 */
	public void noteHeadRequest(JointHeads.Result result) {
		Status refusal = switch (result) {
			case MISSING_ITEM -> Status.HEAD_MISSING;
			case OBSTRUCTED, FOREIGN_HEAD -> Status.HEAD_OBSTRUCTED;
			case LIMIT -> Status.LIMIT;
			case LOOP -> Status.HEAD_LOOPED;
			case SHIP_LIMIT -> Status.SHIP_LIMIT;
			default -> null;
		};
		if (refusal != null && level != null) {
			status = refusal;
			refusalUntil = level.getGameTime() + HEAD_RETRY_TICKS;
		}
	}

	/** État détaillé (terminal de grille, écran générique) : l'état de l'articulation, en alerte s'il l'empêche. */
	@Override
	public StatusDetail.Status statusDetail() {
		return new StatusDetail.Status(status.key(), "", status.bad());
	}

	/** Ligne d'état de l'écran générique ({@link BlockConfigService#STATUS}), comme les outils de vaisseau. */
	@Override
	public CompoundTag screenState() {
		StatusDetail.Status detail = statusDetail();
		CompoundTag tag = new CompoundTag();
		tag.putString(BlockConfigService.STATUS, detail.key());
		if (detail.bad()) {
			tag.putBoolean(BlockConfigService.STATUS_BAD, true);
		}
		return tag;
	}

	/** Pleinement alimentée au dernier bilan (demande servie à 99 % au moins). */
	public boolean isPowered() {
		return level != null && supplied.get(level.getGameTime()) >= 0.99;
	}

	// --- Énergie --------------------------------------------------------------------------------------------

	@Override
	public PowerPriority priority() {
		return PowerPriority.UTILITY;
	}

	@Override
	public double demand() {
		return isWorking() ? definition().powerMW(rate) : 0.0;
	}

	/**
	 * À la vitesse réglée ; verrouillée, elle ne tourne pas. En mode cible, une vitesse nulle veut dire la vitesse maximale
	 * ({@link JointDrive.Command}).
	 */
	@Override
	public double maxDemand() {
		if (locked) {
			return definition().powerMW(0.0);
		}
		return definition().powerMW(mode == JointDrive.Mode.TARGET && velocity == 0.0 ? definition().maxRate() : velocity);
	}

	@Override
	public void onPowerSupplied(double satisfaction) {
		if (level != null) {
			supplied.set(demand() > 0.0 ? satisfaction : 0.0, level.getGameTime());
		}
	}

	// --- Tick -----------------------------------------------------------------------------------------------

	@Override
	public void serverTick(GridContext context) {
		if (!(context.level() instanceof ServerLevel level)) {
			return;
		}
		JointService.get(level).noteTicked(this, context);
		long now = level.getGameTime();
		if (!hasHead()) {
			if (status != Status.HEAD_MISSING && status != Status.HEAD_OBSTRUCTED && status != Status.LIMIT && status != Status.HEAD_LOOPED
				&& status != Status.SHIP_LIMIT) {
				status = Status.NO_HEAD;
			}
			if (isWorking() && autoHead && JointSettings.autoHead && now >= nextHeadAttempt) {
				nextHeadAttempt = now + HEAD_RETRY_TICKS;
				status = Status.NO_HEAD;
				noteHeadRequest(JointHeads.autoHead(this, context));
			} else if (status == Status.HEAD_LOOPED) {
				// Pas d'essai automatique (tête automatique coupée, base à l'arrêt) : l'alerte suit la tête bouclée, sans rattacher.
				if (now >= nextHeadAttempt) {
					nextHeadAttempt = now + HEAD_RETRY_TICKS;
					if (!JointHeads.hasLoopedHead(this, context)) {
						status = Status.NO_HEAD;
					}
				}
			} else if (now >= refusalUntil) {
				// Plus personne ne demande cette tête : la raison du dernier refus ne dit plus rien.
				status = Status.NO_HEAD;
			}
		} else {
			adoptLinkedAxis();
		}
		if (now - lastScreenRefresh >= 10) {
			lastScreenRefresh = now;
			refreshOpenScreens(level);
		}
	}

	/** État d'écran renvoyé aux joueurs dont l'écran de configuration est ouvert sur ce bloc (valeur, état). */
	private void refreshOpenScreens(ServerLevel level) {
		for (ServerPlayer player : level.players()) {
			if (player.containerMenu instanceof ConfigurableMenu menu && menu.configTarget() == this) {
				BlockConfigService.sendState(player, menu);
			}
		}
	}

	// --- Configuration (P9, lot S) --------------------------------------------------------------------------

	private boolean rotates() {
		return kind().rotates();
	}

	/** Unité affichée par unité interne : degrés par radian, ou 1 (blocs). */
	private double valueScale() {
		return rotates() ? 180.0 / Math.PI : 1.0;
	}

	/** Vitesse affichée par unité interne : tr/min par rad/s, ou 1 (m/s). */
	private double rateScale() {
		return rotates() ? 60.0 / (2.0 * Math.PI) : 1.0;
	}

	@Override
	public ConfigSchema schema() {
		BlockDefinitions.JointDefinition definition = definition();
		double maxRate = definition.maxRate() * rateScale();
		double rateStep = rotates() ? 0.5 : 0.1;
		double valueStep = rotates() ? 1.0 : 0.1;
		double min;
		double max;
		double limitMin;
		double limitMax;
		if (kind() == JointKind.ROTOR) {
			min = -360.0;
			max = 360.0;
			limitMin = -UNLIMITED_DEGREES;
			limitMax = UNLIMITED_DEGREES;
		} else {
			min = definition.minValue() * valueScale();
			max = definition.maxValue() * valueScale();
			limitMin = min;
			limitMax = max;
		}
		String prefix = "gui.spacecraft.joint.";
		String unit = rotates() ? "" : "_piston";
		return new ConfigSchema(List.of(
			ConfigField.choice(FIELD_STATUS, prefix + "status", Status.keys()),
			ConfigField.number(FIELD_VALUE, prefix + "value" + unit, -1.0e9, 1.0e9, 0.0),
			ConfigField.choice(FIELD_MODE, prefix + "mode", List.of(prefix + "mode.velocity", prefix + "mode.target")),
			ConfigField.number(FIELD_VELOCITY, prefix + "velocity" + unit, -maxRate, maxRate, rateStep),
			ConfigField.number(FIELD_TARGET, prefix + "target" + unit, min, max, valueStep),
			ConfigField.number(FIELD_LOWER, prefix + "lower" + unit, limitMin, limitMax, valueStep),
			ConfigField.number(FIELD_UPPER, prefix + "upper" + unit, limitMin, limitMax, valueStep),
			ConfigField.number(FIELD_EFFORT, prefix + "effort", 0.0, 100.0, 5.0),
			ConfigField.bool(FIELD_LOCKED, prefix + "locked"),
			ConfigField.bool(FIELD_AUTO_HEAD, prefix + "auto_head"),
			ConfigField.bool(FIELD_ATTACHED, prefix + "attached")));
	}

	@Override
	public boolean configure(ServerPlayer player, int fieldId, ConfigValue configValue) {
		double number = configValue instanceof ConfigValue.Num num ? num.value() : 0.0;
		boolean flag = configValue instanceof ConfigValue.Bool bool && bool.value();
		return switch (fieldId) {
			case FIELD_MODE -> {
				JointDrive.Mode wanted = number >= 1.0 ? JointDrive.Mode.TARGET : JointDrive.Mode.VELOCITY;
				if (wanted == mode) {
					yield false;
				}
				mode = wanted;
				if (mode == JointDrive.Mode.TARGET && velocity == 0.0) {
					velocity = definition().maxRate() / 2.0;
				}
				setChanged();
				yield true;
			}
			case FIELD_VELOCITY -> {
				JointDrive.Mode previous = mode;
				double velocity = number / rateScale();
				if (previous == JointDrive.Mode.TARGET) {
					// En mode cible, la vitesse règle seulement l'allure de la poursuite.
					double clamped = Math.clamp(velocity, -definition().maxRate(), definition().maxRate());
					boolean changed = clamped != this.velocity;
					this.velocity = clamped;
					setChanged();
					yield changed;
				}
				yield setVelocity(velocity);
			}
			case FIELD_TARGET -> setTarget(number / valueScale());
			case FIELD_LOWER -> setLimits(limitFromDisplay(number, true), upper);
			case FIELD_UPPER -> setLimits(lower, limitFromDisplay(number, false));
			case FIELD_EFFORT -> setEffort(number / 100.0);
			case FIELD_LOCKED -> setLocked(flag);
			case FIELD_AUTO_HEAD -> setAutoHead(flag);
			case FIELD_ATTACHED -> {
				GridContext context = gridContext();
				if (context == null || flag == hasHead()) {
					yield false;
				}
				if (flag) {
					JointHeads.Result result = JointHeads.attachOrAdd(this, context, player);
					noteHeadRequest(result);
					yield result == JointHeads.Result.ATTACHED || result == JointHeads.Result.SPAWNED;
				}
				// Limite de vaisseaux : une sous-grille détachée deviendrait un vaisseau de plus (ShipLimits, règle « un groupe = une grille »).
				Component refusal = JointHeads.detachRefusal(this, context);
				if (refusal != null) {
					player.sendOverlayMessage(refusal);
					yield false;
				}
				yield JointHeads.detach(this, context, "écran de " + player.getScoreboardName());
			}
			default -> false;
		};
	}

	@Override
	public CopyableSettings copyable() {
		return COPYABLE;
	}

	/**
	 * Articulation réglée par un collage : verrouillée, elle attend que le joueur la libère. Sinon elle partirait aussitôt vers la cible
	 * ou à la vitesse d'une autre, dans ce qui l'entoure.
	 */
	@Override
	public void settingsPasted() {
		setLocked(true);
	}

	private double limitFromDisplay(double display, boolean low) {
		if (kind() == JointKind.ROTOR && Math.abs(display) >= UNLIMITED_DEGREES) {
			return low ? Double.NEGATIVE_INFINITY : Double.POSITIVE_INFINITY;
		}
		return display / valueScale();
	}

	private double limitToDisplay(double limit) {
		if (!Double.isFinite(limit)) {
			return limit < 0.0 ? -UNLIMITED_DEGREES : UNLIMITED_DEGREES;
		}
		return limit * valueScale();
	}

	@Override
	public @Nullable ConfigValue configValue(int fieldId) {
		return switch (fieldId) {
			case FIELD_STATUS -> new ConfigValue.Num(status.ordinal());
			case FIELD_VALUE -> new ConfigValue.Num(Math.round(turnValue() * valueScale() * 100.0) / 100.0);
			case FIELD_MODE -> new ConfigValue.Num(mode == JointDrive.Mode.TARGET ? 1 : 0);
			case FIELD_VELOCITY -> new ConfigValue.Num(velocity * rateScale());
			case FIELD_TARGET -> new ConfigValue.Num(target * valueScale());
			case FIELD_LOWER -> new ConfigValue.Num(limitToDisplay(lower));
			case FIELD_UPPER -> new ConfigValue.Num(limitToDisplay(upper));
			case FIELD_EFFORT -> new ConfigValue.Num(effort * 100.0);
			case FIELD_LOCKED -> new ConfigValue.Bool(locked);
			case FIELD_AUTO_HEAD -> new ConfigValue.Bool(autoHead);
			case FIELD_ATTACHED -> new ConfigValue.Bool(hasHead());
			default -> null;
		};
	}

	// --- Sauvegarde ----------------------------------------------------------------------------------------

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		BlockDefinitions.JointDefinition definition = definition();
		ValueInput joint = input.childOrEmpty(KEY);
		value = finite(joint.getDoubleOr("value", 0.0), 0.0);
		rate = finite(joint.getDoubleOr("rate", 0.0), 0.0);
		mode = "target".equals(joint.getStringOr("mode", "velocity")) ? JointDrive.Mode.TARGET : JointDrive.Mode.VELOCITY;
		velocity = Math.clamp(finite(joint.getDoubleOr("velocity", 0.0), 0.0), -definition.maxRate(), definition.maxRate());
		target = finite(joint.getDoubleOr("target", 0.0), 0.0);
		lower = joint.getDoubleOr("lower", definition.minValue());
		upper = joint.getDoubleOr("upper", definition.maxValue());
		if (Double.isNaN(lower) || Double.isNaN(upper)) {
			lower = definition.minValue();
			upper = definition.maxValue();
		}
		effort = Math.clamp(finite(joint.getDoubleOr("effort", 1.0), 1.0), 0.0, 1.0);
		locked = joint.getBooleanOr("locked", false);
		autoHead = joint.getBooleanOr("auto_head", true);
		axisReversed = kind() == JointKind.HINGE && joint.getBooleanOr(AXIS_REVERSED, false);
		worldLink = joint.read("link", WorldJointLink.CODEC).orElse(null);
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		BlockDefinitions.JointDefinition definition = definition();
		ValueOutput joint = output.child(KEY);
		joint.putDouble("value", value);
		joint.putDouble("rate", rate);
		joint.putString("mode", mode == JointDrive.Mode.TARGET ? "target" : "velocity");
		joint.putDouble("velocity", velocity);
		joint.putDouble("target", target);
		if (lower != definition.minValue() && Double.isFinite(lower)) {
			joint.putDouble("lower", lower);
		}
		if (upper != definition.maxValue() && Double.isFinite(upper)) {
			joint.putDouble("upper", upper);
		}
		joint.putDouble("effort", effort);
		joint.putBoolean("locked", locked);
		joint.putBoolean("auto_head", autoHead);
		if (axisReversed) {
			joint.putBoolean(AXIS_REVERSED, true);
		}
		WorldJointLink link = worldLink();
		if (link != null) {
			joint.store("link", WorldJointLink.CODEC, link);
		}
	}

	private static double finite(double value, double fallback) {
		return Double.isFinite(value) ? value : fallback;
	}
}
