package com.spacecraft.content.blockentity.door;

import com.spacecraft.content.block.door.DoorObstruction;
import com.spacecraft.content.block.door.DoorVoice;
import com.spacecraft.content.block.door.HangarShutterBlock;
import com.spacecraft.content.block.door.HangarShutterCurtainBlock;
import com.spacecraft.content.block.door.HangarShutterGroups;
import com.spacecraft.content.block.door.ShutterOrientation;
import com.spacecraft.content.block.door.ShutterShapes;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigSchema;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.config.Configurable;
import com.spacecraft.logic.config.CopyableSettings;
import com.spacecraft.network.payload.ShutterMovePayload;
import com.spacecraft.pressure.PressureSettings;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.SESound;
import com.spacecraft.remote.RemoteView;
import com.spacecraft.ship.ShipEntity;
import java.util.List;
import java.util.UUID;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Block entity du caisson d'une porte de hangar (HANGAR_SHUTTER_DESIGN, « Tick ») : fait tendre l'avancement du rideau vers la
 * cible, un quart de case toutes les {@link PressureSettings#hangarShutterStepTicks} ticks, par le contexte de grille (même code
 * dans le monde et à bord). L'avancement {@code P} (0 à {@code 4·L} quarts) se lit dans les blocs du rideau ; la cible vaut 0
 * ouverte et {@code 4·longueur} fermée.
 *
 * <ul>
 *   <li>Fermeture : une nouvelle case n'est posée qu'après la case précédente entièrement déroulée, et seulement si elle est libre
 *       (air ; chunk chargé), sans entité qui gêne, sans bloc de vaisseau engagé (porte du monde) et, à bord, sans bloc du monde ni
 *       d'un autre vaisseau à son emplacement : sinon tout le groupe rouvre (porte d'ascenseur) et le dernier utilisateur est
 *       prévenu. Les quarts suivants d'une case ne changent que son {@code extent} (même collision : rien à revérifier).</li>
 *   <li>Ouverture : toujours depuis la pointe ; un quart à la fois, la case retirée quand son dernier quart rentre.</li>
 *   <li>Longueur ({@value #LENGTH_KEY}, 1 à 12, défaut 4) : réglée pour tout le groupe ; plus courte porte fermée, le surplus se
 *       rentre ; une block entity neuve reprend à son premier tick la longueur d'un caisson voisin du même groupe.</li>
 *   <li>Redstone ({@value #REDSTONE_KEY}, <b>désactivée par défaut</b>) : comme la porte coulissante (P7_DESIGN §9.6), signal relu
 *       au premier tick dans le monde ; une fermeture due à la perte du signal, refusée ou inversée, reprend d'elle-même quand la
 *       course est libre.</li>
 *   <li>Un caisson hors service (sous son seuil critique ou arrêté) est figé.</li>
 *   <li>Sons (docs/BLOCK_SOUNDS_DESIGN.md §7) : un seul caisson parle pour le groupe ({@link DoorVoice}) ; au départ d'une course, il
 *       envoie {@link ShutterMovePayload} aux joueurs à portée, et leur client enchaîne départ, course et arrivée.</li>
 * </ul>
 */
public class HangarShutterBlockEntity extends SEBlockEntity implements Configurable, DoorVoice {
	public static final String LENGTH_KEY = "length";
	public static final String REDSTONE_KEY = "redstone";
	public static final int FIELD_REDSTONE = ConfigSchema.FIRST_BLOCK_FIELD;
	public static final int FIELD_LENGTH = ConfigSchema.FIRST_BLOCK_FIELD + 1;
	private static final ConfigSchema SCHEMA = ConfigSchema.of(
		ConfigField.number(FIELD_LENGTH, "gui.spacecraft.config.hangar_shutter.length", 1, HangarShutterBlock.MAX_LENGTH, 1),
		ConfigField.bool(FIELD_REDSTONE, "gui.spacecraft.config.door.redstone"));
	/**
	 * La longueur est propre à chaque porte : elle vaut pour tout son groupe, dépend du passage qu'elle ferme et peut être refusée
	 * (course occupée).
	 */
	private static final CopyableSettings COPYABLE = new CopyableSettings(List.of(FIELD_REDSTONE), List.of(FIELD_LENGTH));
	/** Cadence de relecture du rideau à l'arrêt (ticks) : répare un rideau changé par une commande ou une scission. */
	static final int IDLE_CHECK_TICKS = 20;
	/**
	 * Cadence (ticks) du contrôle de reprise d'une fermeture demandée par la redstone (course de tout le groupe) ; seul le caisson
	 * qui a reçu le front la porte : le coût ne croît pas avec le carré de la largeur de la porte.
	 */
	static final int REDSTONE_RETRY_TICKS = 10;

	private int length = HangarShutterBlock.DEFAULT_LENGTH;
	/** Longueur lue du NBT ou réglée : sinon, au premier tick, celle d'un caisson voisin du même groupe est reprise. */
	private boolean lengthSet;
	private boolean redstone;
	private int timer;
	private @Nullable UUID lastUser;
	/** Fermeture demandée par la perte du signal, refusée ou inversée : à reprendre quand la course est libre. */
	private boolean redstoneClose;
	/** Signal relu depuis le chargement ou le dernier changement de réglage (monde). */
	private boolean redstoneChecked;
	/** Dernier avancement lu ({@code -1} : inconnu) et sa cible : à l'arrêt, le rideau n'est relu que toutes les secondes. */
	private int lastProgress = -1;
	private int lastTarget = -1;
	/** Cible de la course que ce caisson a annoncée aux joueurs, ou −1 : une annonce au départ de chaque mouvement, et si la cible change. */
	private int announcedTarget = -1;
	/** Ce caisson joue-t-il les sons de son groupe ? */
	private boolean voice;
	/** Le groupe a-t-il élu son caisson depuis la création de cette block entity ? */
	private boolean elected;

	public HangarShutterBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.HANGAR_SHUTTER, pos, state);
	}

	// --- Réglages ---------------------------------------------------------------------------------------

	/** Longueur du rideau (blocs). */
	public int length() {
		return length;
	}

	/** Écrit la longueur de ce caisson (déjà validée par le groupe) ; vrai si elle change. */
	public boolean applyLength(int length) {
		int clamped = Math.clamp(length, 1, HangarShutterBlock.MAX_LENGTH);
		lengthSet = true;
		if (this.length == clamped) {
			return false;
		}
		this.length = clamped;
		lastProgress = -1;
		setChanged();
		return true;
	}

	/** La porte réagit-elle à la redstone ? */
	public boolean reactsToRedstone() {
		return redstone;
	}

	/** Active ou coupe la réaction à la redstone ; le signal sera relu au prochain tick dans le monde. Vrai si le réglage change. */
	public boolean setReactsToRedstone(boolean redstone) {
		if (this.redstone == redstone) {
			return false;
		}
		this.redstone = redstone;
		redstoneChecked = false;
		redstoneClose = false;
		setChanged();
		return true;
	}

	/** Fermeture due à la perte du signal (gardée si elle est refusée ou inversée) ; effacée par toute autre commande. */
	public void setRedstoneClose(boolean redstoneClose) {
		this.redstoneClose = redstoneClose;
	}

	/** Une fermeture demandée par la redstone attend-elle que la course se libère (ce caisson la surveille) ? */
	public boolean redstoneClosePending() {
		return redstoneClose;
	}

	/** Joueur qui a actionné la porte en dernier : prévenu si la fermeture est obstruée. */
	public void setLastUser(Player player) {
		this.lastUser = player.getUUID();
	}

	@Override
	public void setVoice(boolean voice) {
		this.voice = voice;
		elected = true;
	}

	@Override
	public boolean speaking() {
		return announcedTarget >= 0;
	}

	@Override
	public boolean moving(GridContext context) {
		BlockState state = context.getBlockState(gridPos());
		return state.getBlock() instanceof HangarShutterBlock && HangarShutterBlock.progress(state, gridPos(), context::getBlockState) != target(state);
	}

	/** Avancement visé (quarts de case). */
	private int target(BlockState state) {
		return state.getValue(HangarShutterBlock.OPEN) ? 0 : length * ShutterShapes.QUARTERS;
	}

	// --- Tick -------------------------------------------------------------------------------------------

	@Override
	public void serverTick(GridContext context) {
		BlockState state = getBlockState();
		if (!(state.getBlock() instanceof HangarShutterBlock caisson)) {
			return;
		}
		BlockPos pos = gridPos();
		// 1. Redstone : signal relu au premier tick dans le monde (pose, chargement, désassemblage, réglage changé).
		if (!redstoneChecked && !context.isShip() && context.level() instanceof ServerLevel level) {
			redstoneChecked = true;
			if (redstone || state.getValue(HangarShutterBlock.POWERED)) {
				caisson.updateRedstone(level, pos);
				state = getBlockState();
			}
		}
		// 2. Héritage de la longueur d'un caisson voisin du groupe (block entity neuve : pose, projection).
		if (!lengthSet) {
			lengthSet = true;
			inheritLength(context, state, pos);
		}
		boolean open = state.getValue(HangarShutterBlock.OPEN);
		int target = target(state);
		// 3. Avancement lu dans le rideau : à chaque pas, et toutes les secondes à l'arrêt (toutes les demi-secondes si une
		// fermeture demandée par la redstone attend que la course se libère).
		boolean idle = lastProgress >= 0 && lastProgress == lastTarget && target == lastTarget;
		long phase = context.level().getGameTime() + pos.hashCode();
		if (idle && phase % (redstoneClose ? REDSTONE_RETRY_TICKS : IDLE_CHECK_TICKS) != 0) {
			timer = 0;
			return;
		}
		int progress = HangarShutterBlock.progress(state, pos, context::getBlockState);
		lastProgress = progress;
		lastTarget = target;
		if (redstoneClose && (!redstone || state.getValue(HangarShutterBlock.POWERED))) {
			redstoneClose = false;
		}
		if (redstoneClose && open && progress == 0 && isWorking()) {
			// 8. Fermeture demandée par la perte du signal, refusée ou inversée : on referme dès que toute la course est libre.
			List<BlockPos> group = HangarShutterGroups.collect(context, pos);
			if (HangarShutterGroups.firstObstacle(context, group) == null && !anyEntityInCourse(context, group)) {
				HangarShutterGroups.setTarget(context, group, false, null, true);
			}
			return;
		}
		// 4. Arrêt.
		if (progress == target || !isWorking()) {
			timer = 0;
			if (progress == target && announcedTarget >= 0 && announcedTarget != target) {
				// Ordre annulé avant le premier pas : le client n'attend plus l'ancienne cible.
				announce(context, pos, target);
			}
			announcedTarget = -1;
			if (!open && progress == target) {
				// Fermée : une fermeture demandée par la redstone est accomplie.
				redstoneClose = false;
			}
			return;
		}
		int direction = target > progress ? 1 : -1;
		// Dès l'ordre, avant le premier pas. Une fermeture qui va buter n'est pas annoncée (relue à chaque tick jusqu'au pas), ni le retour
		// du seul quart fait par un caisson pendant qu'un autre butait.
		if (target != announcedTarget && speaks(context, pos)
			&& (direction > 0 ? !groupBlocked(context, pos) : progress > 1 || announcedTarget >= 0)) {
			announce(context, pos, target);
		}
		if (++timer < PressureSettings.hangarShutterStepTicks) {
			return;
		}
		timer = 0;
		ShutterOrientation orientation = HangarShutterBlock.orientation(state);
		if (direction > 0) {
			// 5. Fermeture : quart suivant.
			int next = progress + 1;
			int k = (next + ShutterShapes.QUARTERS - 1) / ShutterShapes.QUARTERS;
			int extent = next - ShutterShapes.QUARTERS * (k - 1);
			BlockPos cell = pos.relative(orientation.exit(), k);
			if (extent == 1) {
				if (cellBlocked(context, pos, k, orientation)) {
					// Inversion « porte d'ascenseur » de tout le groupe ; une fermeture due à la redstone reste demandée.
					HangarShutterGroups.setTarget(context, HangarShutterGroups.collect(context, pos), true, null, true);
					notifyObstructed(context);
					lastProgress = -1;
					return;
				}
				context.setBlockState(cell, HangarShutterCurtainBlock.curtain(orientation, k, 1, BuildStage.of(state)), Block.UPDATE_ALL);
			} else {
				BlockState current = context.getBlockState(cell);
				// Les quarts d'une case existante ne changent que le modèle et le contour (même collision) : pas de mise à jour de
				// voisinage, la case suivante n'existe pas encore.
				context.setBlockState(cell, current.setValue(HangarShutterCurtainBlock.EXTENT, extent), Block.UPDATE_CLIENTS);
			}
		} else {
			// 6. Ouverture : depuis la pointe.
			int k = (progress + ShutterShapes.QUARTERS - 1) / ShutterShapes.QUARTERS;
			int extent = progress - ShutterShapes.QUARTERS * (k - 1);
			BlockPos cell = pos.relative(orientation.exit(), k);
			BlockState current = context.getBlockState(cell);
			if (extent == 1) {
				context.setBlockState(cell, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
			} else {
				context.setBlockState(cell, current.setValue(HangarShutterCurtainBlock.EXTENT, extent - 1), Block.UPDATE_CLIENTS);
			}
		}
		lastProgress = progress + direction;
		// 7. Arrivée : la course annoncée est finie.
		if (lastProgress == target) {
			announcedTarget = -1;
		}
	}

	/** La case {@code k} de la course du caisson {@code caisson} arrête-t-elle sa fermeture ? */
	private static boolean cellBlocked(GridContext context, BlockPos caisson, int k, ShutterOrientation orientation) {
		BlockPos cell = caisson.relative(orientation.exit(), k);
		return k > HangarShutterBlock.MAX_LENGTH || !HangarShutterGroups.cellFree(context, cell) || obstructed(context, cell, orientation)
			|| !HangarShutterGroups.mayFill(context, caisson, cell);
	}

	/** Un caisson du groupe va-t-il buter au pas suivant ? Toute la porte se rouvrirait. */
	private static boolean groupBlocked(GridContext context, BlockPos start) {
		for (BlockPos member : HangarShutterGroups.collect(context, start)) {
			if (!(context.getBlockEntity(member) instanceof HangarShutterBlockEntity shutter) || !shutter.isWorking()) {
				continue;
			}
			BlockState state = context.getBlockState(member);
			int progress = HangarShutterBlock.progress(state, member, context::getBlockState);
			// Au milieu d'une case, la suite est déjà libre.
			if (progress < shutter.target(state) && progress % ShutterShapes.QUARTERS == 0
				&& cellBlocked(context, member, progress / ShutterShapes.QUARTERS + 1, HangarShutterBlock.orientation(state))) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Ce caisson parle-t-il ? Celui qui a annoncé une course en dit aussi les changements, même si un autre a été élu depuis (deux groupes
	 * réunis en route) : sinon le client garderait l'ancienne cible.
	 */
	private boolean speaks(GridContext context, BlockPos pos) {
		if (!elected) {
			HangarShutterGroups.electVoice(context, pos);
		}
		return voice || announcedTarget >= 0;
	}

	/**
	 * Annonce le départ du rideau vers {@code target} aux joueurs que le son peut atteindre : la portée et le nombre de paquets d'un son
	 * vanilla joué ici, pour un seul caisson du groupe.
	 */
	private void announce(GridContext context, BlockPos pos, int target) {
		announcedTarget = target;
		if (!(context.level() instanceof ServerLevel level)) {
			return;
		}
		int shipId = context.ship().orElse(null) instanceof ShipEntity ship ? ship.getId() : ShutterMovePayload.WORLD;
		ShutterMovePayload payload = new ShutterMovePayload(shipId, pos.immutable(), target, Math.max(1, PressureSettings.hangarShutterStepTicks));
		Vec3 at = context.toWorld(Vec3.atCenterOf(pos));
		double range = SESound.SHUTTER_LOOP.event().getRange(SESound.SHUTTER_LOOP.volume());
		for (ServerPlayer player : level.players()) {
			if (RemoteView.nearestDistanceSqr(at, player.position(), RemoteView.viewEyeOrNull(player)) < range * range
				&& ServerPlayNetworking.canSend(player, ShutterMovePayload.TYPE)) {
				ServerPlayNetworking.send(player, payload);
			}
		}
	}

	/**
	 * Case {@code cell} du rideau d'orientation {@code orientation} obstruée : entité qui gêne ({@link GridContext#isObstructed}),
	 * bloc de vaisseau engagé (porte du monde) ou, à bord, bloc du monde ou d'un autre vaisseau à son emplacement.
	 */
	private static boolean obstructed(GridContext context, BlockPos cell, ShutterOrientation orientation) {
		return DoorObstruction.obstructed(context, cell, ShutterShapes.collision(orientation))
			|| context.isShip() && DoorObstruction.worldInsideShipCell(context, cell);
	}

	/** Une entité (ou, à bord, le monde) gêne-t-elle l'une des cases restantes de la course d'un membre du groupe ? */
	private static boolean anyEntityInCourse(GridContext context, List<BlockPos> group) {
		for (BlockPos member : group) {
			BlockState state = context.getBlockState(member);
			if (!(state.getBlock() instanceof HangarShutterBlock) || !(context.getBlockEntity(member) instanceof HangarShutterBlockEntity shutter)) {
				continue;
			}
			ShutterOrientation orientation = HangarShutterBlock.orientation(state);
			int present = (HangarShutterBlock.progress(state, member, context::getBlockState) + ShutterShapes.QUARTERS - 1) / ShutterShapes.QUARTERS;
			for (int k = present + 1; k <= shutter.length(); k++) {
				if (obstructed(context, member.relative(orientation.exit(), k), orientation)) {
					return true;
				}
			}
		}
		return false;
	}

	/** Longueur d'un caisson voisin du même groupe (sur l'axe de largeur) dont la longueur est connue. */
	private void inheritLength(GridContext context, BlockState state, BlockPos pos) {
		Direction.Axis width = HangarShutterBlock.orientation(state).width();
		for (Direction.AxisDirection sign : Direction.AxisDirection.values()) {
			BlockPos neighbour = pos.relative(Direction.fromAxisAndDirection(width, sign));
			if (HangarShutterBlock.sameDoor(state, context.getBlockState(neighbour))
				&& context.getBlockEntity(neighbour) instanceof HangarShutterBlockEntity other && other.lengthSet) {
				if (other.length != length) {
					length = other.length;
					setChanged();
				}
				return;
			}
		}
	}

	private void notifyObstructed(GridContext context) {
		if (lastUser != null && context.level().getPlayerByUUID(lastUser) instanceof ServerPlayer player) {
			player.sendOverlayMessage(Component.translatable("message.spacecraft.door.obstructed"));
		}
	}

	// --- Configuration (écran générique) -------------------------------------------------------------

	@Override
	public ConfigSchema schema() {
		return SCHEMA;
	}

	/** Longueur : appliquée à tout le groupe (refusée si la course ajoutée d'une porte fermée est occupée) ; redstone : ce caisson. */
	@Override
	public boolean configure(ServerPlayer player, int fieldId, ConfigValue value) {
		if (fieldId == FIELD_REDSTONE) {
			return value instanceof ConfigValue.Bool bool && setReactsToRedstone(bool.value());
		}
		if (fieldId == FIELD_LENGTH && value instanceof ConfigValue.Num num) {
			GridContext context = gridContext();
			int wanted = (int) Math.round(num.value());
			if (context == null) {
				return applyLength(wanted);
			}
			return HangarShutterGroups.setLength(context, HangarShutterGroups.collect(context, gridPos()), wanted, player);
		}
		return false;
	}

	@Override
	public @Nullable ConfigValue configValue(int fieldId) {
		if (fieldId == FIELD_REDSTONE) {
			return new ConfigValue.Bool(redstone);
		}
		return fieldId == FIELD_LENGTH ? new ConfigValue.Num(length) : null;
	}

	@Override
	public CopyableSettings copyable() {
		return COPYABLE;
	}

	// --- Sauvegarde -------------------------------------------------------------------------------------

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		int stored = input.getIntOr(LENGTH_KEY, -1);
		lengthSet = stored >= 1;
		length = lengthSet ? Math.clamp(stored, 1, HangarShutterBlock.MAX_LENGTH) : HangarShutterBlock.DEFAULT_LENGTH;
		redstone = input.getBooleanOr(REDSTONE_KEY, false);
		redstoneChecked = false;
		lastProgress = -1;
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.putInt(LENGTH_KEY, length);
		output.putBoolean(REDSTONE_KEY, redstone);
	}
}
