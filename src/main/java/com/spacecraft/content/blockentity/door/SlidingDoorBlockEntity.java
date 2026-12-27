package com.spacecraft.content.blockentity.door;

import com.spacecraft.content.block.door.DoorGroups;
import com.spacecraft.content.block.door.DoorHalf;
import com.spacecraft.content.block.door.DoorObstruction;
import com.spacecraft.content.block.door.DoorVoice;
import com.spacecraft.content.block.door.HangarDoorBlock;
import com.spacecraft.content.block.door.SlidingDoorBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigSchema;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.logic.config.Configurable;
import com.spacecraft.logic.config.CopyableSettings;
import com.spacecraft.registry.ModBlockEntities;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/**
 * Animation d'un bloc de porte (P7_DESIGN §9.2), commune à la porte coulissante et à la porte de hangar : tant que sa phase ne
 * correspond pas à sa cible, elle avance d'une phase toutes les {@link SlidingDoorBlock#phaseTicks} ticks par le contexte de
 * grille (même code dans le monde et à bord). Avant chaque phase de fermeture, la forme suivante est testée : obstruée (un
 * joueur dans le passage ; dans le monde, aussi un bloc de vaisseau, {@link DoorObstruction}), la cible de tout le groupe
 * repasse à « ouverte », comme une porte d'ascenseur. Phase et cible sont dans l'état de bloc, une animation interrompue par un
 * rechargement reprend d'elle-même. Un bloc sous son seuil critique est figé. Porte de hangar : le caisson est revérifié toutes
 * les {@value #HOUSING_CHECK_TICKS} ticks (à bord, les voisins ne sont pas prévenus).
 *
 * <p>Porte de 2 blocs (P7_DESIGN §9.6) : seule la moitié basse a une block entity ; elle anime tout le panneau (phase et cible
 * écrites sur les deux moitiés) et teste l'obstruction sur les deux cases avant chaque phase de
 * fermeture. Une moitié haute en retard sur la basse (cible posée sur une seule moitié) est remise d'accord à chaque tick.
 *
 * <p>Sons (docs/BLOCK_SOUNDS_DESIGN.md §7) : un seul par groupe ({@link DoorVoice}), lancé dès l'ordre et non au premier changement de
 * phase, pour que le choc de la butée tombe quand le panneau s'arrête. Une fermeture qu'un obstacle va inverser reste muette.
 *
 * <p>Redstone (monde, §9.6) : réglage « Réagit à la redstone » ({@value #REDSTONE_KEY}, sauvegardé, <b>désactivé par
 * défaut</b>), à l'écran de configuration générique et au terminal ; sans lui, la redstone n'a aucun effet. Le signal est relu
 * au premier tick dans le monde (pose, chargement, désassemblage, réglage changé). Une fermeture due à la perte du signal
 * qu'une obstruction a inversée reprend d'elle-même quand le passage se libère (la porte ne reste pas ouverte sans signal).
 */
public class SlidingDoorBlockEntity extends SEBlockEntity implements Configurable, DoorVoice {
	/** Cadence de revérification du caisson d'une porte de hangar (ticks). */
	static final int HOUSING_CHECK_TICKS = 20;
	public static final String REDSTONE_KEY = "redstone";
	public static final int FIELD_REDSTONE = ConfigSchema.FIRST_BLOCK_FIELD;
	private static final ConfigSchema SCHEMA = ConfigSchema.of(ConfigField.bool(FIELD_REDSTONE, "gui.spacecraft.config.door.redstone"));
	/** Réaction à la redstone : commune à toutes les portes d'une grille. */
	private static final CopyableSettings COPYABLE = new CopyableSettings(List.of(FIELD_REDSTONE), List.of());
	private int timer;
	private @Nullable UUID lastUser;
	/** La porte réagit-elle à la redstone (monde) ? Désactivé par défaut. */
	private boolean redstone;
	/** Fermeture demandée par la perte du signal, inversée par une obstruction : à reprendre quand le passage est libre. */
	private boolean redstoneClose;
	/** Signal relu depuis le chargement ou le dernier changement de réglage (monde). */
	private boolean redstoneChecked;
	/** Ce bloc joue-t-il les sons de son groupe ? */
	private boolean voice;
	/** Le groupe a-t-il élu son bloc depuis la création de cette block entity ? */
	private boolean elected;
	/** Le son de la course en cours a-t-il été joué ? */
	private boolean announced;

	public SlidingDoorBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.SLIDING_DOOR, pos, state);
	}

	/** Joueur qui a actionné la porte en dernier : prévenu si la fermeture est obstruée. */
	public void setLastUser(Player player) {
		this.lastUser = player.getUUID();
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

	/** Fermeture due à la perte du signal (gardée si une obstruction l'inverse) ; effacée par toute autre commande de la porte. */
	public void setRedstoneClose(boolean redstoneClose) {
		this.redstoneClose = redstoneClose;
	}

	@Override
	public void setVoice(boolean voice) {
		this.voice = voice;
		elected = true;
	}

	@Override
	public boolean speaking() {
		return announced;
	}

	@Override
	public boolean moving(GridContext context) {
		BlockState state = context.getBlockState(gridPos());
		return state.getBlock() instanceof SlidingDoorBlock
			&& state.getValue(SlidingDoorBlock.PHASE) != (state.getValue(SlidingDoorBlock.OPEN) ? SlidingDoorBlock.OPEN_PHASE : 0);
	}

	/** Ce bloc joue-t-il les sons de son groupe ? Élu ici s'il ne l'a pas été : rechargé, assemblé ou désassemblé en pleine course. */
	private boolean speaks(GridContext context, BlockPos pos) {
		if (!elected) {
			DoorGroups.electVoice(context, pos);
		}
		return voice;
	}

	@Override
	public void serverTick(GridContext context) {
		BlockState state = getBlockState();
		if (!(state.getBlock() instanceof SlidingDoorBlock door)) {
			return;
		}
		BlockPos pos = gridPos();
		if (!redstoneChecked && !context.isShip() && context.level() instanceof ServerLevel level) {
			redstoneChecked = true;
			if (redstone || state.getValue(SlidingDoorBlock.POWERED)) {
				door.updateRedstone(level, pos);
				state = getBlockState();
			}
		}
		if (door instanceof HangarDoorBlock hangar && (context.level().getGameTime() + pos.hashCode()) % HOUSING_CHECK_TICKS == 0) {
			boolean housing = hangar.housingAt(context, pos, state);
			if (housing != state.getValue(HangarDoorBlock.HOUSING)) {
				state = state.setValue(HangarDoorBlock.HOUSING, housing);
				context.setBlockState(pos, state, Block.UPDATE_ALL);
			}
		}
		int phase = state.getValue(SlidingDoorBlock.PHASE);
		boolean open = state.getValue(SlidingDoorBlock.OPEN);
		int target = open ? SlidingDoorBlock.OPEN_PHASE : 0;
		// Porte de 2 blocs : la moitié haute (sans block entity) suit cette moitié basse.
		BlockPos upperPos = SlidingDoorBlock.half(state) == DoorHalf.LOWER ? pos.above() : null;
		BlockState upper = upperPos == null ? null : context.getBlockState(upperPos);
		if (upper != null && !door.isOtherHalf(state, upper)) {
			upper = null;
		}
		if (upper != null && (upper.getValue(SlidingDoorBlock.PHASE) != phase || upper.getValue(SlidingDoorBlock.OPEN) != open)) {
			upper = upper.setValue(SlidingDoorBlock.PHASE, phase).setValue(SlidingDoorBlock.OPEN, open);
			context.setBlockState(upperPos, upper, Block.UPDATE_ALL);
		}
		if (redstoneClose && (!redstone || state.getValue(SlidingDoorBlock.POWERED))) {
			redstoneClose = false;
		}
		if (redstoneClose && open && phase == SlidingDoorBlock.OPEN_PHASE && isWorking()
			&& !obstructed(context, door, pos, state, upperPos, upper, 0)) {
			// Fermeture due à la perte du signal, suspendue par une obstruction : le passage est libre (porte fermée, la plus grande
			// des formes, sans personne dedans), on referme.
			DoorGroups.setTarget(context, DoorGroups.collect(context, pos), false, null, true);
			return;
		}
		if (phase == target || !isWorking()) {
			timer = 0;
			announced = false;
			if (phase == 0) {
				redstoneClose = false;
			}
			return;
		}
		// Départ d'une course entière (une inversion en chemin reste muette) : son dès l'ordre, ou au premier pas si un obstacle a gêné
		// la fermeture entre-temps.
		boolean leaving = phase == (open ? 0 : SlidingDoorBlock.OPEN_PHASE);
		boolean due = timer == 0 || timer + 1 >= door.phaseTicks();
		if (leaving && !announced && due && speaks(context, pos) && (open || !groupObstructed(context, pos))) {
			announced = true;
			door.moveSound(open).play(context, pos);
		}
		if (++timer < door.phaseTicks()) {
			return;
		}
		timer = 0;
		int next = phase + (target > phase ? 1 : -1);
		if (next < phase && obstructed(context, door, pos, state, upperPos, upper, next)) {
			// Inversion « porte d'ascenseur » ; une fermeture due à la redstone reste demandée (reprise plus haut).
			DoorGroups.setTarget(context, DoorGroups.collect(context, pos), true, null, true);
			notifyObstructed(context);
			return;
		}
		context.setBlockState(pos, state.setValue(SlidingDoorBlock.PHASE, next), Block.UPDATE_ALL);
		if (upper != null) {
			// Dans le monde, la moitié haute a déjà repris l'état de la basse (mise à jour de voisinage) ; à bord, on l'écrit.
			BlockState current = context.getBlockState(upperPos);
			if (door.isOtherHalf(state, current) && current.getValue(SlidingDoorBlock.PHASE) != next) {
				context.setBlockState(upperPos, current.setValue(SlidingDoorBlock.PHASE, next), Block.UPDATE_ALL);
			}
		}
	}

	/** La première phase de fermeture d'un bloc du groupe serait-elle obstruée (la porte entière se rouvrirait) ? */
	private static boolean groupObstructed(GridContext context, BlockPos start) {
		for (BlockPos pos : DoorGroups.collect(context, start)) {
			if (!(context.getBlockEntity(pos) instanceof SlidingDoorBlockEntity) || !(context.getBlockState(pos).getBlock() instanceof SlidingDoorBlock door)) {
				continue;
			}
			BlockState state = context.getBlockState(pos);
			BlockPos upperPos = SlidingDoorBlock.half(state) == DoorHalf.LOWER ? pos.above() : null;
			BlockState upper = upperPos == null ? null : context.getBlockState(upperPos);
			if (obstructed(context, door, pos, state, upperPos, upper != null && door.isOtherHalf(state, upper) ? upper : null,
				SlidingDoorBlock.OPEN_PHASE - 1)) {
				return true;
			}
		}
		return false;
	}

	/** La porte (et sa moitié haute) serait-elle obstruée à la phase {@code phase} ? */
	private static boolean obstructed(GridContext context, SlidingDoorBlock door, BlockPos pos, BlockState state, @Nullable BlockPos upperPos,
		@Nullable BlockState upper, int phase) {
		return DoorObstruction.obstructed(context, pos, door.shapeAt(state, phase))
			|| upper != null && upperPos != null && DoorObstruction.obstructed(context, upperPos, door.shapeAt(upper, phase));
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

	@Override
	public boolean configure(ServerPlayer player, int fieldId, ConfigValue value) {
		return fieldId == FIELD_REDSTONE && value instanceof ConfigValue.Bool bool && setReactsToRedstone(bool.value());
	}

	@Override
	public @Nullable ConfigValue configValue(int fieldId) {
		return fieldId == FIELD_REDSTONE ? new ConfigValue.Bool(redstone) : null;
	}

	@Override
	public CopyableSettings copyable() {
		return COPYABLE;
	}

	// --- Sauvegarde -------------------------------------------------------------------------------------

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		redstone = input.getBooleanOr(REDSTONE_KEY, false);
		redstoneChecked = false;
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		output.putBoolean(REDSTONE_KEY, redstone);
	}
}
