package com.spacecraft.content.block.door;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.door.SlidingDoorBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.pressure.PressureSettings;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Groupes de portes (P7_DESIGN §9.1) : composante connexe de blocs d'une même porte (même bloc — porte coulissante ou porte
 * de hangar —, même axe de panneau, {@link SlidingDoorBlock#sameDoor}), par les quatre voisins du plan du panneau, plafonnée à
 * {@link PressureSettings#doorGroupMax} blocs. Deux portes voisines de même axe forment donc une seule porte (porte double ;
 * limite documentée) ; une porte coulissante et une porte de hangar voisines restent deux portes. Une porte de 2 blocs
 * (P7_DESIGN §9.6) compte pour un tout : ses deux moitiés sont voisines dans le plan du panneau, et {@link #setTarget} les
 * bascule toujours ensemble, même si le plafond du groupe en a coupé une.
 *
 * <p>Propriété (audit du 2026-12-05, 2.H1, {@link DoorOwners}) : dans le monde, le groupe ne prend pas la porte d'un poseur
 * non allié au poseur de la porte d'origine ; une porte publique reste membre. Clic, redstone, blocs logiques et terminal ne
 * commandent donc jamais la porte d'un étranger collée à la sienne.
 *
 * <p>Le parcours reste à moins de {@value #MAX_REACH} blocs du bloc de départ (son chunk et les chunks voisins, toujours
 * chargés autour d'un bloc qui tique ou qu'un joueur utilise) : aucune lecture ne peut charger un chunk (R5).
 */
public final class DoorGroups {
	/** Distance maximale (blocs, par axe) d'un bloc du groupe au bloc de départ. */
	static final int MAX_REACH = 15;

	private DoorGroups() {
	}

	/** Blocs du groupe de la porte en {@code start} (lui compris), ou liste vide si ce n'est pas une porte. */
	public static List<BlockPos> collect(GridContext context, BlockPos start) {
		BlockState origin = context.getBlockState(start);
		if (!(origin.getBlock() instanceof SlidingDoorBlock door)) {
			return List.of();
		}
		Direction.Axis axis = SEBlock.facing(origin).getAxis();
		DoorOwners owners = DoorOwners.of(context, start);
		List<BlockPos> group = new ArrayList<>();
		Set<BlockPos> visited = new HashSet<>();
		Deque<BlockPos> queue = new ArrayDeque<>();
		BlockPos first = start.immutable();
		visited.add(first);
		queue.add(first);
		while (!queue.isEmpty() && group.size() < PressureSettings.doorGroupMax) {
			BlockPos pos = queue.poll();
			group.add(pos);
			for (Direction direction : Direction.values()) {
				if (direction.getAxis() == axis) {
					continue;
				}
				BlockPos next = pos.relative(direction);
				if (Math.abs(next.getX() - start.getX()) > MAX_REACH || Math.abs(next.getY() - start.getY()) > MAX_REACH
					|| Math.abs(next.getZ() - start.getZ()) > MAX_REACH || !visited.add(next)) {
					continue;
				}
				if (door.sameDoor(origin, context.getBlockState(next)) && owners.admits(next)) {
					queue.add(next);
				}
			}
		}
		return group;
	}

	/**
	 * Fixe la cible (ouverte ou fermée) de tout le groupe ; chaque block entity fera avancer sa phase. Porte de hangar : le
	 * caisson est recalculé au passage (rangée du bout du rideau). {@code user} : joueur prévenu si la fermeture est obstruée.
	 * Commande d'un joueur, d'un bloc logique ou du terminal : une fermeture demandée par la redstone est oubliée. Le bloc qui jouera
	 * les sons du groupe est élu ici ({@link DoorVoice}).
	 */
	public static void setTarget(GridContext context, List<BlockPos> group, boolean open, @Nullable Player user) {
		setTarget(context, group, open, user, false);
	}

	/**
	 * Comme {@link #setTarget(GridContext, List, boolean, Player)} ; {@code byRedstone} : commande de la redstone ou inversion
	 * par une obstruction, qui garde une fermeture demandée par la redstone (P7_DESIGN §9.6).
	 */
	public static void setTarget(GridContext context, List<BlockPos> group, boolean open, @Nullable Player user, boolean byRedstone) {
		List<SlidingDoorBlockEntity> doors = new ArrayList<>();
		for (BlockPos pos : withOtherHalves(context, group)) {
			BlockState state = context.getBlockState(pos);
			if (!(state.getBlock() instanceof SlidingDoorBlock)) {
				continue;
			}
			BlockState target = state.setValue(SlidingDoorBlock.OPEN, open);
			if (state.getBlock() instanceof HangarDoorBlock hangar) {
				target = target.setValue(HangarDoorBlock.HOUSING, hangar.housingAt(context, pos, state));
			}
			if (target != state) {
				context.setBlockState(pos, target, Block.UPDATE_ALL);
			}
			if (context.getBlockEntity(pos) instanceof SlidingDoorBlockEntity door) {
				if (user != null) {
					door.setLastUser(user);
				}
				if (!byRedstone) {
					door.setRedstoneClose(false);
				}
				doors.add(door);
			}
		}
		DoorVoice.elect(context, doors);
	}

	/** Élit le bloc qui joue les sons de la porte en {@code start}, sans ordre : block entity neuve en pleine course ({@link DoorVoice}). */
	public static void electVoice(GridContext context, BlockPos start) {
		List<SlidingDoorBlockEntity> doors = new ArrayList<>();
		for (BlockPos pos : withOtherHalves(context, collect(context, start))) {
			if (context.getBlockEntity(pos) instanceof SlidingDoorBlockEntity door) {
				doors.add(door);
			}
		}
		DoorVoice.elect(context, doors);
	}

	/** Blocs du groupe, plus l'autre moitié de chaque porte de 2 blocs qui n'y serait pas (plafond du groupe). */
	private static List<BlockPos> withOtherHalves(GridContext context, List<BlockPos> group) {
		List<BlockPos> cells = null;
		Set<BlockPos> known = null;
		for (BlockPos pos : group) {
			BlockState state = context.getBlockState(pos);
			BlockPos other = SlidingDoorBlock.otherHalfPos(state, pos);
			if (other == null || !(state.getBlock() instanceof SlidingDoorBlock door) || !door.isOtherHalf(state, context.getBlockState(other))) {
				continue;
			}
			if (known == null) {
				known = new HashSet<>(group);
				cells = new ArrayList<>(group);
			}
			if (known.add(other)) {
				cells.add(other);
			}
		}
		return cells == null ? group : cells;
	}
}
