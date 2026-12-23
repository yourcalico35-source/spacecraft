package com.spacecraft.client.construction;

import com.spacecraft.client.input.ModKeyMappings;
import com.spacecraft.client.ship.ClientAttachment;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.content.block.FacingRollBlock;
import com.spacecraft.content.block.OrientedBlock;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.item.BuildRotation;
import com.spacecraft.content.item.ConstructionSelection;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.math.ShipTransform;
import java.util.Optional;
import net.minecraft.client.Camera;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.EnumProperty;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * Rotation du bloc de l'outil de construction à la Space Engineers, côté client (ARMOR_SHAPES_DESIGN, « Rotation à la Space
 * Engineers ») : six touches réassignables, un quart de tour chacune autour d'un axe relatif à la vue ramené à la grille visée
 * ({@link BuildRotation}), et une touche de retour à l'orientation automatique.
 * <ul>
 *   <li>Bloc à 24 orientations ({@link OrientedBlock} : forme d'armure, porte de hangar, bloc à empreinte, bloc à face et roulis
 *       {@link FacingRollBlock}, FACING_ROLL_DESIGN, panneau solaire) : orientation parmi les 24, autour de l'axe de la face compris
 *       (roulis) ; bloc {@code FACING} sans roulis (siège, portes) : la face tourne avec l'axe ; bloc {@code HORIZONTAL_FACING}
 *       (roues) : seule une rotation qui la laisse horizontale agit. Une rotation sans effet (axe de la face d'un bloc sans roulis) ou interdite (face
 *       hors de la liste) est refusée avec un retour visuel ({@link RotationFeedback#deny}).</li>
 *   <li>Depuis l'orientation automatique, le premier quart de tour part de l'orientation que l'aperçu affichait : pas de saut.</li>
 *   <li>Sélection « en attente » ({@link ConstructionClient#effectiveSelection}) : deux appuis rapides partent de la dernière demande,
 *       pas de la sélection de l'objet que le serveur n'a pas encore rendue.</li>
 *   <li>Le repère de la vue garde le précédent tant que la vue n'est pas nettement plus proche d'un autre
 *       ({@link BuildRotation#HYSTERESIS}) : une touche ne change pas d'axe pour un regard presque à 45°.</li>
 *   <li>Touche tenue : la répétition du clavier fait au plus {@value #REPEATS_PER_SECOND} quarts de tour par seconde.</li>
 * </ul>
 */
public final class ConstructionRotation {
	/** Quarts de tour par seconde au plus pour une touche tenue (répétition du clavier). */
	static final int REPEATS_PER_SECOND = 4;
	private static final long REPEAT_NANOS = 1_000_000_000L / REPEATS_PER_SECOND;
	/** Clé de grille du monde (les vaisseaux ont un identifiant d'entité positif). */
	private static final int WORLD = Integer.MIN_VALUE;

	/** Une touche : axe et sens. */
	private record Binding(KeyMapping mapping, BuildRotation.Axis axis, boolean plus) {
	}

	private static final Binding[] BINDINGS = {
		new Binding(ModKeyMappings.ROTATE_YAW_PLUS, BuildRotation.Axis.YAW, true),
		new Binding(ModKeyMappings.ROTATE_YAW_MINUS, BuildRotation.Axis.YAW, false),
		new Binding(ModKeyMappings.ROTATE_PITCH_PLUS, BuildRotation.Axis.PITCH, true),
		new Binding(ModKeyMappings.ROTATE_PITCH_MINUS, BuildRotation.Axis.PITCH, false),
		new Binding(ModKeyMappings.ROTATE_ROLL_PLUS, BuildRotation.Axis.ROLL, true),
		new Binding(ModKeyMappings.ROTATE_ROLL_MINUS, BuildRotation.Axis.ROLL, false)};

	private static final boolean[] WAS_DOWN = new boolean[BINDINGS.length];
	private static final long[] LAST_TURN = new long[BINDINGS.length];
	private static @Nullable AxisRotation lastFrame;
	private static int lastGrid = WORLD;

	private ConstructionRotation() {
	}

	/** Genre d'orientation que l'outil peut imposer au bloc sélectionné. */
	public enum Kind {
		/** Aucune (bloc sans orientation simple, ancien bloc). */
		NONE,
		/**
		 * Bloc à 24 orientations ({@code OrientedBlock} : forme d'armure, porte de hangar, bloc à empreinte, bloc à face et roulis,
		 * panneau solaire).
		 */
		SHAPE,
		/** Face {@code FACING} ou {@code HORIZONTAL_FACING} parmi celles que la liste admet. */
		FACING
	}

	public static Kind kind(@Nullable Block block) {
		if (block == null) {
			return Kind.NONE;
		}
		if (block instanceof OrientedBlock) {
			return Kind.SHAPE;
		}
		return ConstructionToolItem.imposableFacings(block).isEmpty() ? Kind.NONE : Kind.FACING;
	}

	/** Touche du sens « + » de l'axe. */
	public static KeyMapping plusKey(BuildRotation.Axis axis) {
		return BINDINGS[axis.ordinal() * 2].mapping();
	}

	/** Touche du sens « − » de l'axe. */
	public static KeyMapping minusKey(BuildRotation.Axis axis) {
		return BINDINGS[axis.ordinal() * 2 + 1].mapping();
	}

	/** Indice de la palette (formes dépliées) : les six touches par paire et celle du retour automatique, libellés des touches liées. */
	public static Component paletteHint() {
		return Component.translatable("gui.spacecraft.palette.hint.shapes",
			plusKey(BuildRotation.Axis.YAW).getTranslatedKeyMessage(), minusKey(BuildRotation.Axis.YAW).getTranslatedKeyMessage(),
			plusKey(BuildRotation.Axis.PITCH).getTranslatedKeyMessage(), minusKey(BuildRotation.Axis.PITCH).getTranslatedKeyMessage(),
			plusKey(BuildRotation.Axis.ROLL).getTranslatedKeyMessage(), minusKey(BuildRotation.Axis.ROLL).getTranslatedKeyMessage(),
			ModKeyMappings.ROTATE_AUTO.getTranslatedKeyMessage());
	}

	/** Fige les animations de l'aperçu (tests client), ou les rend à l'horloge ({@code null}). */
	public static void freezeAnimationForTests(@Nullable Float progress) {
		RotationFeedback.freeze(progress);
	}

	/**
	 * Touches, en fin de tick ; {@code active} : outil de construction en main, aucun écran. Les appuis sont toujours consommés (une
	 * touche frappée sans l'outil ne sert pas plus tard).
	 */
	static void tick(Minecraft minecraft, ItemStack held, boolean active) {
		long now = Util.getNanos();
		for (int i = 0; i < BINDINGS.length; i++) {
			Binding binding = BINDINGS[i];
			while (binding.mapping().consumeClick()) {
				// Touche tenue depuis le tick précédent : répétition du clavier, limitée (un vrai second appui passe par un relâchement).
				if (!active || WAS_DOWN[i] && now - LAST_TURN[i] < REPEAT_NANOS) {
					continue;
				}
				LAST_TURN[i] = now;
				turn(minecraft, held, binding.axis(), binding.plus());
			}
			WAS_DOWN[i] = binding.mapping().isDown();
		}
		while (ModKeyMappings.ROTATE_AUTO.consumeClick()) {
			if (active) {
				auto(minecraft, held);
			}
		}
	}

	/** Oubli du repère (déconnexion). */
	static void reset() {
		lastFrame = null;
		lastGrid = WORLD;
		RotationFeedback.reset();
	}

	/** Un quart de tour autour de l'axe {@code axis}, sens {@code plus}, pour l'outil tenu. */
	static void turn(Minecraft minecraft, ItemStack held, BuildRotation.Axis axis, boolean plus) {
		ConstructionSelection selection = ConstructionClient.effectiveSelection(held);
		Block block = ConstructionToolItem.selectedBlock(selection);
		LocalPlayer player = minecraft.player;
		if (block == null || selection == null || player == null) {
			return;
		}
		Kind kind = kind(block);
		if (kind == Kind.NONE) {
			player.sendOverlayMessage(Component.translatable("message.spacecraft.construction.rotation.none", block.getName()));
			return;
		}
		float partialTicks = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false);
		ConstructionGhostRenderer.Placement placement = ConstructionGhostRenderer.placement(minecraft, partialTicks, false);
		BlockState shown = placement != null && placement.state().getBlock() == block ? placement.state() : null;
		AxisRotation frame = frame(minecraft, grid(minecraft, placement), partialTicks);
		Direction turnAxis = BuildRotation.turnAxis(frame, axis, plus);
		if (kind == Kind.SHAPE) {
			OrientedBlock oriented = (OrientedBlock) block;
			ShapeOrientation current = selection.orientation().orElseGet(() -> startOrientation(oriented, selection, shown, frame));
			ShapeOrientation next = oriented.canonicalOrientation(current.then(AxisRotation.quarterTurn(turnAxis)));
			if (block instanceof FacingRollBlock && !ConstructionToolItem.imposableFacings(block).contains(next.north())) {
				// Bloc à face et roulis : face hors de sa liste (le serveur refuserait).
				RotationFeedback.deny(turnAxis);
				player.sendOverlayMessage(Component.translatable("message.spacecraft.construction.rotation.impossible", block.getName()));
				return;
			}
			ConstructionClient.select(InteractionHand.MAIN_HAND, block, Optional.empty(), Optional.of(next));
			RotationFeedback.turn(turnAxis);
			return;
		}
		Direction current = currentFacing(block, selection, shown);
		Direction next = BuildRotation.rotateFacing(current, turnAxis, ConstructionToolItem.imposableFacings(block));
		if (next == null) {
			RotationFeedback.deny(turnAxis);
			player.sendOverlayMessage(Component.translatable("message.spacecraft.construction.rotation.impossible", block.getName()));
			return;
		}
		ConstructionClient.select(InteractionHand.MAIN_HAND, block, Optional.of(next));
		RotationFeedback.turn(turnAxis);
	}

	/** Retour à l'orientation automatique (sans effet si elle l'est déjà). */
	static void auto(Minecraft minecraft, ItemStack held) {
		ConstructionSelection selection = ConstructionClient.effectiveSelection(held);
		Block block = ConstructionToolItem.selectedBlock(selection);
		if (block == null || selection == null || selection.facing().isEmpty() && selection.orientation().isEmpty()) {
			return;
		}
		ConstructionClient.select(InteractionHand.MAIN_HAND, block, Optional.empty(), Optional.empty());
		RotationFeedback.reset();
	}

	/**
	 * Orientation de départ d'un bloc orientable sans orientation imposée : celle de l'aperçu, sinon, pour un bloc à face et roulis
	 * d'une sélection à face seule (d'avant le roulis), sa pose automatique pour cette face, regard horizontal exprimé dans la grille
	 * des rotations ({@code frame} : vaisseau visé ou du joueur attaché, sinon le monde ; {@link BuildRotation#horizontalLook}), comme
	 * le regard local que prend le serveur ; sinon celle de l'état par défaut du bloc.
	 */
	private static ShapeOrientation startOrientation(OrientedBlock oriented, ConstructionSelection selection, @Nullable BlockState shown,
		AxisRotation frame) {
		if (shown != null) {
			return oriented.orientationOf(shown);
		}
		if (oriented instanceof FacingRollBlock rolled && selection.facing().isPresent()) {
			return rolled.autoOrientation(selection.facing().get(), BuildRotation.horizontalLook(frame));
		}
		return oriented.orientationOf(((Block) oriented).defaultBlockState());
	}

	/** Face imposée, sinon celle de l'aperçu, sinon celle de l'état par défaut du bloc. */
	private static Direction currentFacing(Block block, ConstructionSelection selection, @Nullable BlockState shown) {
		EnumProperty<Direction> property = ConstructionToolItem.facingProperty(block);
		if (selection.facing().isPresent()) {
			return selection.facing().get();
		}
		if (shown != null && property != null && shown.hasProperty(property)) {
			return shown.getValue(property);
		}
		BlockState fallback = block.defaultBlockState();
		return property != null && fallback.hasProperty(property) ? fallback.getValue(property) : Direction.NORTH;
	}

	/** Grille des rotations : celle de l'aperçu, sinon celle du bloc visé, sinon le vaisseau du joueur attaché, sinon le monde. */
	static @Nullable ShipEntity grid(Minecraft minecraft, ConstructionGhostRenderer.@Nullable Placement placement) {
		if (placement != null) {
			return placement.ship();
		}
		ConstructionClient.Aim aim = ConstructionClient.aim(minecraft);
		if (aim != null) {
			return aim.ship();
		}
		return minecraft.player == null ? null : ClientAttachment.shipOf(minecraft.player);
	}

	/**
	 * Repère de la vue ramené à la grille {@code grid} (null : le monde), avec hystérésis : rotation axiale dont les images de l'est, du
	 * haut et du sud sont la droite, le haut et l'arrière de la caméra ({@link BuildRotation#snap}). Caméra de la dernière image
	 * (troisième personne, roulis du vol libre et des vaisseaux compris), sinon regard du joueur.
	 */
	public static AxisRotation frame(Minecraft minecraft, @Nullable ShipEntity grid, float partialTicks) {
		Vector3d right = new Vector3d();
		Vector3d up = new Vector3d();
		Vector3d back = new Vector3d();
		cameraBasis(minecraft, partialTicks, right, up, back);
		if (grid != null) {
			ShipTransform pose = grid.getClientExtension() instanceof ClientShipState state ? state.renderTransform(partialTicks) : grid.getTransform();
			pose.worldDirToLocal(right, right);
			pose.worldDirToLocal(up, up);
			pose.worldDirToLocal(back, back);
		}
		int key = grid == null ? WORLD : grid.getId();
		AxisRotation snapped = BuildRotation.snap(right, up, back, key == lastGrid ? lastFrame : null);
		lastFrame = snapped;
		lastGrid = key;
		return snapped;
	}

	/** Droite, haut et arrière (vers l'œil) de la caméra dans le monde. */
	static void cameraBasis(Minecraft minecraft, float partialTicks, Vector3d right, Vector3d up, Vector3d back) {
		Camera camera = minecraft.gameRenderer.mainCamera();
		if (camera.isInitialized()) {
			right.set(camera.leftVector()).negate();
			up.set(camera.upVector());
			back.set(camera.forwardVector()).negate();
			return;
		}
		// Avant la première image : comme Camera#setRotation, depuis le regard du joueur.
		LocalPlayer player = minecraft.player;
		float yaw = player == null ? 0.0F : player.getViewYRot(partialTicks);
		float pitch = player == null ? 0.0F : player.getViewXRot(partialTicks);
		Quaternionf rotation = new Quaternionf().rotationYXZ((float) Math.PI - (float) Math.toRadians(yaw), (float) -Math.toRadians(pitch), 0.0F);
		right.set(new Vector3f(1.0F, 0.0F, 0.0F).rotate(rotation));
		up.set(new Vector3f(0.0F, 1.0F, 0.0F).rotate(rotation));
		back.set(new Vector3f(0.0F, 0.0F, 1.0F).rotate(rotation));
	}
}
