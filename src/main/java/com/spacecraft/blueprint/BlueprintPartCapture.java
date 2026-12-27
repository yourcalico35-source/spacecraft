package com.spacecraft.blueprint;

import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.mech.JointBase;
import com.spacecraft.content.block.mech.JointHeadBlock;
import com.spacecraft.content.blockentity.mech.JointBaseBlockEntity;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.dock.DockLink;
import com.spacecraft.ship.dock.DockingService;
import com.spacecraft.ship.dock.Endpoint;
import com.spacecraft.ship.dock.LocalTransform;
import com.spacecraft.ship.joint.JointAxis;
import com.spacecraft.ship.joint.JointBases;
import com.spacecraft.ship.joint.JointKind;
import com.spacecraft.ship.joint.JointKinematics;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.storage.ShipBlockStorage;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentUtils;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import org.jspecify.annotations.Nullable;

/**
 * Parties mobiles d'une capture (P9_DESIGN §9.12) : depuis le vaisseau visé, les articulations sont suivies de base en tête, de proche en
 * proche. Un vaisseau amarré (connecteur, train, plaque magnétique) n'est jamais une partie, et viser un bras ne copie que lui et ce qu'il
 * porte.
 *
 * <p><b>Mise au repos.</b> Une partie est écrite telle que son articulation la tient à zéro (rotor à 0°, charnière à plat, piston rentré), avec
 * les axes de la grille qui la porte ; de parent en enfant, tout le plan est dans les axes du vaisseau visé. Une tête rattachée de travers est
 * remise dans l'axe le plus proche : le reste compte dans l'angle du rotor, et il est signalé pour les deux autres articulations.
 *
 * <p><b>Conditions.</b> Chaque partie passe les contrôles du vaisseau visé : chargée, lisible, droit de la modifier, blocs et sections, comptés
 * avec tout ce qui est déjà pris. Une partie refusée est laissée entière, avec tout ce qu'elle porte, et le joueur en apprend la raison
 * ({@link Skip}) ; le reste est copié. Comme la grille principale, elle ne donne que ses blocs et ses peintures ({@link
 * BlueprintData#captureGrid}) : ni contenu, ni réglage, ni nom. Thread du serveur.
 */
final class BlueprintPartCapture {
	private static final String KEY = "message.spacecraft.blueprint.parts.";
	/** Écart (radians) à partir duquel une tête remise dans l'axe est signalée. */
	private static final double TILTED = Math.toRadians(1.0);

	/** Pourquoi une partie est laissée de côté, dans l'ordre du message. */
	enum Skip {
		/** Le joueur ne peut pas la modifier : bras d'un autre joueur. */
		FOREIGN("foreign"),
		UNLOADED("unloaded"),
		UNREADABLE("unreadable"),
		/** Un de ses blocs ne peut pas prendre l'orientation qu'il a au repos. */
		UNTURNABLE("unturnable"),
		/** Au-delà de {@link BlueprintSettings#MAX_PARTS}. */
		TOO_MANY("too_many"),
		/** Le plan dépasserait ses blocs ou ses sections. */
		TOO_LARGE("too_large");

		private final String key;

		Skip(String key) {
			this.key = key;
		}
	}

	/**
	 * Plan avec ses parties mobiles.
	 *
	 * @param skipped parties laissées de côté, par raison ; ce qu'elles portent n'est pas compté
	 * @param tilted  têtes de charnière ou de piston remises dans l'axe
	 */
	record Result(BlueprintData data, Map<Skip, Integer> skipped, int tilted, BlueprintSettings.Limits limits) {
		/** Lignes du chat : parties copiées, laissées de côté, redressées, chevauchement au repos. Vide sans articulation. */
		List<Component> notes() {
			List<Component> notes = new ArrayList<>();
			int copied = data.parts().size();
			if (copied > 0) {
				notes.add(Component.translatable(KEY + (copied == 1 ? "copied_one" : "copied"), copied).withStyle(ChatFormatting.GRAY));
			}
			if (!skipped.isEmpty()) {
				Component reasons = ComponentUtils.formatList(skipped.entrySet(), Component.literal(", "), entry -> reason(entry.getKey(), entry.getValue()));
				notes.add(Component.translatable(KEY + "left", reasons).withStyle(ChatFormatting.YELLOW));
			}
			if (tilted > 0) {
				notes.add(Component.translatable(KEY + "tilted", tilted).withStyle(ChatFormatting.YELLOW));
			}
			if (data.overlapsAtRest()) {
				notes.add(Component.translatable(KEY + "overlap").withStyle(ChatFormatting.YELLOW));
			}
			return List.copyOf(notes);
		}

		private Component reason(Skip skip, int count) {
			String key = KEY + "left." + skip.key;
			return switch (skip) {
				case TOO_MANY -> Component.translatable(key, count, BlueprintSettings.MAX_PARTS);
				case TOO_LARGE -> Component.translatable(key, count, limits.maxBlocks(), limits.maxSections());
				default -> Component.translatable(key, count);
			};
		}
	}

	/**
	 * Grille déjà au plan.
	 *
	 * @param index    son rang ({@link BlueprintData#grid})
	 * @param rotation repère du vaisseau au repos → axes du plan
	 * @param corner   coin retiré après cette rotation
	 */
	private record Node(int index, ShipEntity ship, AxisRotation rotation, BlockPos corner) {
	}

	private final ServerPlayer player;
	private final ServerLevel level;
	private final BlueprintData main;
	private final BlueprintSettings.Limits limits;
	private final List<BlueprintPart> parts = new ArrayList<>();
	private final Map<Skip, Integer> skipped = new EnumMap<>(Skip.class);
	private final Set<UUID> seen = new HashSet<>();
	private final ArrayDeque<Node> queue = new ArrayDeque<>();
	private int blocks;
	private int sections;
	private int tilted;

	private BlueprintPartCapture(ServerPlayer player, ServerLevel level, BlueprintData main, BlueprintSettings.Limits limits) {
		this.player = player;
		this.level = level;
		this.main = main;
		this.limits = limits;
		this.blocks = main.totalBlockCount();
		this.sections = main.totalSectionCount();
	}

	/** Plan {@code main} (sans partie) de {@code ship}, complété de ce que portent ses articulations. */
	static Result capture(ServerPlayer player, ShipEntity ship, BlueprintData main, BlueprintSettings.Limits limits) {
		BoundingBox box = BlueprintData.keptBounds(ship.getStorage());
		if (box == null || !(ship.level() instanceof ServerLevel level)) {
			return new Result(main, Map.of(), 0, limits);
		}
		BlueprintPartCapture capture = new BlueprintPartCapture(player, level, main, limits);
		capture.seen.add(ship.getUUID());
		capture.queue.add(new Node(0, ship, AxisRotation.IDENTITY, new BlockPos(box.minX(), box.minY(), box.minZ())));
		while (!capture.queue.isEmpty()) {
			capture.follow(capture.queue.poll());
		}
		return new Result(capture.parts.isEmpty() ? main : main.withParts(capture.parts), capture.skipped, capture.tilted, limits);
	}

	/** Têtes des bases de {@code node} : chacune devient une partie, ou est laissée de côté. */
	private void follow(Node node) {
		DockingService docking = DockingService.get(level);
		for (DockLink link : node.ship().dock().links()) {
			UUID uuid = link.other().shipOrNull();
			if (link.kind() != DockLink.Kind.JOINT || link.joint() == null || !link.joint().base() || uuid == null || seen.contains(uuid)) {
				continue;
			}
			Skip refusal;
			if (level.getEntity(uuid) instanceof ShipEntity head && !head.isRemoved() && !head.isStaleCopy()) {
				if (!head.isUnreadable() && !reciprocal(node.ship(), link, head)) {
					// Lien périmé, que l'articulation va rompre : cette tête n'est plus à cette base.
					continue;
				}
				refusal = add(node, link, head);
			} else if (docking.mayComeBack(uuid)) {
				refusal = Skip.UNLOADED;
			} else {
				continue;
			}
			seen.add(uuid);
			if (refusal != null) {
				skipped.merge(refusal, 1, Integer::sum);
			}
		}
	}

	private static boolean reciprocal(ShipEntity ship, DockLink link, ShipEntity head) {
		DockLink back = head.dock().linkAt(DockLink.Kind.JOINT, link.otherPos());
		return back != null && link.isReciprocal(back, new Endpoint.ShipEndpoint(ship.getUUID()));
	}

	/** Ajoute la partie de tête {@code head}, à parcourir à son tour ; sinon la raison de la laisser de côté, et rien n'a changé. */
	private @Nullable Skip add(Node parent, DockLink link, ShipEntity head) {
		if (head.isUnreadable()) {
			return Skip.UNREADABLE;
		}
		if (!ShipOwnership.mayModify(player, head)) {
			return Skip.FOREIGN;
		}
		if (parts.size() >= BlueprintSettings.MAX_PARTS) {
			return Skip.TOO_MANY;
		}
		ShipBlockStorage storage = head.getStorage();
		if (blocks + storage.builtCount() > limits.maxBlocks()) {
			return Skip.TOO_LARGE;
		}
		BlockPos baseCell = parent.rotation().apply(link.selfPos().getX(), link.selfPos().getY(), link.selfPos().getZ()).subtract(parent.corner());
		BlockState baseState = BlueprintParts.grid(main.grid(0), parts, parent.index()).getBlockState(baseCell);
		BlockState headState = storage.getBlockState(link.otherPos());
		if (!(baseState.getBlock() instanceof JointBase) || !(headState.getBlock() instanceof JointHeadBlock)) {
			return Skip.UNREADABLE;
		}
		LocalTransform zero = link.joint().headToBaseZero(link.transform());
		AxisRotation straight = AxisRotation.nearest(zero.rotation());
		AxisRotation rotation = parent.rotation().compose(straight);
		if (rotation.apply(SEBlock.facing(headState)) != SEBlock.facing(baseState)) {
			return Skip.UNREADABLE;
		}
		BlueprintData.Captured captured = BlueprintData.captureGrid(storage, rotation);
		if (captured == null) {
			return Skip.UNTURNABLE;
		}
		BlockPos headCell = captured.cell(link.otherPos());
		captured.blocks().setBlockState(headCell, FacingRollBlock.withOrientation(captured.blocks().getBlockState(headCell),
			FacingRollBlock.orientation(baseState)));
		PlanGrid grid = new PlanGrid(captured.blocks());
		if (sections + grid.sectionCount() > limits.maxSections()) {
			return Skip.TOO_LARGE;
		}

		// Reste d'angle d'une tête rattachée de travers : dans l'angle d'un rotor, perdu pour les autres.
		JointAxis axis = link.joint().axis();
		LocalTransform rest = new LocalTransform(straight.toQuaternion(), zero.translation());
		double offset = axis.kind() == JointKind.ROTOR ? JointKinematics.valueBetween(axis, rest, zero) : 0.0;
		JointBaseBlockEntity base = JointBases.onShip(parent.ship(), link.selfPos());
		BlueprintPart part = BlueprintParts.admit(main.grid(0), parts,
			new BlueprintPart(parent.index(), baseCell, headCell, (base == null ? 0.0 : base.value()) + offset, grid));
		if (part == null) {
			return Skip.UNREADABLE;
		}
		if (axis.kind() != JointKind.ROTOR && rest.angleTo(zero) > TILTED) {
			tilted++;
		}
		parts.add(part);
		blocks += grid.blockCount();
		sections += grid.sectionCount();
		queue.add(new Node(parts.size(), head, rotation, captured.corner()));
		return null;
	}
}
