package com.spacecraft.content.block.door;

import com.spacecraft.access.AccessRules;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.door.HangarShutterBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.pressure.PressureSettings;
import com.spacecraft.ship.interact.ShipProtection;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Groupes de portes de hangar à caisson (HANGAR_SHUTTER_DESIGN, décision 3) : rangée connexe de caissons de même bloc et de
 * même orientation le long de l'<b>axe de largeur</b> (perpendiculaire à la sortie et à la normale), plafonnée à
 * {@link PressureSettings#doorGroupMax} caissons et à {@value DoorGroups#MAX_REACH} blocs du caisson de départ (aucune lecture
 * ne charge de chunk, R5). Un clic, une action ou la redstone ferment et ouvrent tout le groupe ; chaque membre se ferme à sa
 * longueur, et un changement de longueur s'applique à tous.
 *
 * <p>Pré-contrôle d'une fermeture ({@link #firstObstacle}) : toute la course restante de chaque membre doit être libre (monde :
 * de l'air dans un chunk chargé, que les mods de protection laissent remplir au poseur du caisson, {@link #mayFill} ; à bord :
 * aucun bloc du vaisseau), sinon le groupe ne bouge pas.
 *
 * <p>Propriété (audit du 2026-12-05, 2.H1, {@link DoorOwners}) : dans le monde, un caisson d'un poseur non allié au poseur du
 * caisson de départ coupe la rangée ; un caisson public reste membre.
 */
public final class HangarShutterGroups {
	private HangarShutterGroups() {
	}

	/** Case occupée de la course d'un membre : caisson, case occupée, distance au caisson (en blocs). */
	public record Obstacle(BlockPos caisson, BlockPos cell, int distance) {
	}

	/** Caissons du groupe du caisson en {@code start} (lui compris, en tête), ou liste vide si ce n'est pas un caisson. */
	public static List<BlockPos> collect(GridContext context, BlockPos start) {
		BlockState origin = context.getBlockState(start);
		if (!(origin.getBlock() instanceof HangarShutterBlock)) {
			return List.of();
		}
		Direction.Axis width = HangarShutterBlock.orientation(origin).width();
		DoorOwners owners = DoorOwners.of(context, start);
		List<BlockPos> group = new ArrayList<>();
		group.add(start.immutable());
		for (Direction direction : new Direction[] {Direction.fromAxisAndDirection(width, Direction.AxisDirection.POSITIVE),
			Direction.fromAxisAndDirection(width, Direction.AxisDirection.NEGATIVE)}) {
			for (int step = 1; step <= DoorGroups.MAX_REACH && group.size() < PressureSettings.doorGroupMax; step++) {
				BlockPos next = start.relative(direction, step);
				// Caisson d'un poseur non allié (audit du 2026-12-05, 2.H1) : il coupe la rangée comme un autre bloc.
				if (!HangarShutterBlock.sameDoor(origin, context.getBlockState(next)) || !owners.admits(next)) {
					break;
				}
				group.add(next);
			}
		}
		return group;
	}

	/**
	 * Fixe la cible (ouverte ou fermée) de tout le groupe ; chaque block entity fera avancer son rideau. {@code user} : joueur
	 * prévenu si la fermeture est obstruée ; {@code byRedstone} : commande de la redstone ou inversion par une obstruction, qui
	 * garde une fermeture demandée par la redstone (sinon elle est oubliée). Le caisson qui jouera les sons du groupe est élu ici
	 * ({@link DoorVoice}).
	 */
	public static void setTarget(GridContext context, List<BlockPos> group, boolean open, @Nullable Player user, boolean byRedstone) {
		List<HangarShutterBlockEntity> shutters = new ArrayList<>();
		for (BlockPos pos : group) {
			BlockState state = context.getBlockState(pos);
			if (!(state.getBlock() instanceof HangarShutterBlock)) {
				continue;
			}
			if (state.getValue(HangarShutterBlock.OPEN) != open) {
				context.setBlockState(pos, state.setValue(HangarShutterBlock.OPEN, open), Block.UPDATE_ALL);
			}
			if (context.getBlockEntity(pos) instanceof HangarShutterBlockEntity shutter) {
				if (user != null) {
					shutter.setLastUser(user);
				}
				if (!byRedstone) {
					shutter.setRedstoneClose(false);
				}
				shutters.add(shutter);
			}
		}
		DoorVoice.elect(context, shutters);
	}

	/** Élit le caisson qui joue les sons de la porte en {@code start}, sans ordre : block entity neuve en pleine course ({@link DoorVoice}). */
	public static void electVoice(GridContext context, BlockPos start) {
		List<HangarShutterBlockEntity> shutters = new ArrayList<>();
		for (BlockPos pos : collect(context, start)) {
			if (context.getBlockEntity(pos) instanceof HangarShutterBlockEntity shutter) {
				shutters.add(shutter);
			}
		}
		DoorVoice.elect(context, shutters);
	}

	/**
	 * Première case occupée de la course restante des membres du groupe pour leur longueur actuelle, ou null si tout est libre.
	 */
	public static @Nullable Obstacle firstObstacle(GridContext context, List<BlockPos> group) {
		for (BlockPos pos : group) {
			Obstacle obstacle = firstObstacle(context, pos, -1);
			if (obstacle != null) {
				return obstacle;
			}
		}
		return null;
	}

	/**
	 * Première case occupée de la course restante du caisson {@code pos} jusqu'à la longueur {@code length} (−1 : sa longueur
	 * réglée), ou null. Les cases déjà occupées par son propre rideau ne comptent pas.
	 */
	public static @Nullable Obstacle firstObstacle(GridContext context, BlockPos pos, int length) {
		BlockState state = context.getBlockState(pos);
		if (!(state.getBlock() instanceof HangarShutterBlock)) {
			return null;
		}
		int wanted = length;
		if (wanted < 0) {
			wanted = context.getBlockEntity(pos) instanceof HangarShutterBlockEntity shutter ? shutter.length() : HangarShutterBlock.DEFAULT_LENGTH;
		}
		ShutterOrientation orientation = HangarShutterBlock.orientation(state);
		int present = (HangarShutterBlock.progress(state, pos, context::getBlockState) + ShutterShapes.QUARTERS - 1) / ShutterShapes.QUARTERS;
		for (int k = present + 1; k <= Math.min(wanted, HangarShutterBlock.MAX_LENGTH); k++) {
			BlockPos cell = pos.relative(orientation.exit(), k);
			if (!cellFree(context, cell) || !mayFill(context, pos, cell)) {
				return new Obstacle(pos, cell, k);
			}
		}
		return null;
	}

	/**
	 * Le rideau du caisson {@code caisson} peut-il remplir la case {@code cell} (audit du 2026-12-05, 4.B11) ? À bord : oui.
	 * Dans le monde, protection active : les mods de protection (claims) doivent permettre l'usage de la case au poseur du
	 * caisson (faux joueur de son propriétaire, {@link GridAgent}, comme la soudeuse de vaisseau ; caisson public, posé avant la
	 * propriété ou par un automate : l'agent par défaut, sans droits propres) ; le rideau d'un étranger ne remplit donc pas l'air
	 * de la zone revendiquée d'un autre (une case refusée compte comme occupée). Protection inactive (solo) : rien n'est
	 * consulté, comme avant.
	 */
	public static boolean mayFill(GridContext context, BlockPos caisson, BlockPos cell) {
		if (context.isShip() || !(context.level() instanceof ServerLevel level) || !AccessRules.active(level.getServer())
			|| !(context.getBlockEntity(caisson) instanceof SEBlockEntity shutter)) {
			return true;
		}
		FakePlayer agent = GridAgent.of(context, shutter);
		return ShipProtection.allowUseAt(agent, level, InteractionHand.MAIN_HAND,
			new BlockHitResult(Vec3.atCenterOf(cell), Direction.UP, cell, false));
	}

	/**
	 * Case libre pour le rideau : à bord, de l'air ; dans le monde, de l'air dans un chunk chargé (inconnu = occupé, R5), dans la
	 * hauteur de construction et la bordure du monde (comme les cases secondaires, {@code ConstructionService#secondariesFree}).
	 */
	public static boolean cellFree(GridContext context, BlockPos cell) {
		if (!context.isShip() && (!context.level().isLoaded(cell) || context.level().isOutsideBuildHeight(cell)
			|| !context.level().getWorldBorder().isWithinBounds(cell))) {
			return false;
		}
		return context.getBlockState(cell).isAir();
	}

	/**
	 * Règle la longueur de tout le groupe ({@code 1..MAX_LENGTH}). Porte fermée ou en fermeture et longueur plus grande : la course
	 * ajoutée de chaque membre doit être libre, sinon refus (valeur gardée, message au joueur s'il y en a un). Vrai si la longueur
	 * a changé.
	 */
	public static boolean setLength(GridContext context, List<BlockPos> group, int length, @Nullable Player player) {
		if (length < 1 || length > HangarShutterBlock.MAX_LENGTH || group.isEmpty()) {
			return false;
		}
		BlockState first = context.getBlockState(group.getFirst());
		boolean closing = first.getBlock() instanceof HangarShutterBlock && !first.getValue(HangarShutterBlock.OPEN);
		if (closing) {
			for (BlockPos pos : group) {
				if (!(context.getBlockEntity(pos) instanceof HangarShutterBlockEntity shutter) || length <= shutter.length()) {
					continue;
				}
				Obstacle obstacle = firstObstacle(context, pos, length);
				if (obstacle != null) {
					if (player != null) {
						player.sendOverlayMessage(Component.translatable("message.spacecraft.hangar_shutter.length_blocked", obstacle.distance()));
					}
					return false;
				}
			}
		}
		boolean changed = false;
		List<HangarShutterBlockEntity> shutters = new ArrayList<>();
		for (BlockPos pos : group) {
			if (context.getBlockEntity(pos) instanceof HangarShutterBlockEntity shutter) {
				changed |= shutter.applyLength(length);
				shutters.add(shutter);
			}
		}
		DoorVoice.elect(context, shutters);
		return changed;
	}

	/** Tous les membres du groupe sont-ils fermés (cible fermée et rideau entièrement déroulé à leur longueur) ? */
	public static boolean allClosed(GridContext context, List<BlockPos> group) {
		if (group.isEmpty()) {
			return false;
		}
		for (BlockPos pos : group) {
			BlockState state = context.getBlockState(pos);
			if (!(state.getBlock() instanceof HangarShutterBlock) || state.getValue(HangarShutterBlock.OPEN)
				|| !(context.getBlockEntity(pos) instanceof HangarShutterBlockEntity shutter)
				|| HangarShutterBlock.progress(state, pos, context::getBlockState) != shutter.length() * ShutterShapes.QUARTERS) {
				return false;
			}
		}
		return true;
	}
}
