package com.spacecraft.client.construction;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.spacecraft.client.render.armor.ArmorShapeOutlines;
import com.spacecraft.client.render.ship.ShipOutlineRenderer;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.client.ship.ClientWheels;
import com.spacecraft.content.block.door.HangarShutterBlock;
import com.spacecraft.content.block.door.HangarShutterCurtainBlock;
import com.spacecraft.content.block.door.ShutterOrientation;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.mech.WheelSuspensionBlock;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.item.ConstructionSelection;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.grid.GridMembership;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.attach.AttachFrames;
import com.spacecraft.ship.attach.ShipAttachable;
import com.spacecraft.ship.attach.ShipAttachment;
import com.spacecraft.ship.interact.ShipOccupancy;
import com.spacecraft.ship.interact.ShipPlaceContext;
import com.spacecraft.ship.wheel.WheelGeometry;
import com.spacecraft.ship.wheel.WheelParams;
import com.spacecraft.ship.wheel.WheelSet;
import com.spacecraft.ship.wheel.WheelSize;
import com.spacecraft.ship.wheel.WheelSpecs;
import java.util.ArrayList;
import java.util.List;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.util.Util;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.EmptyBlockGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaternionf;
import org.joml.Vector3d;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/**
 * Aperçu fantôme de l'outil de construction (P4_DESIGN §8.2), dans {@code LevelRenderEvents.COLLECT_SUBMITS} : le modèle
 * <b>complet</b> du bloc sélectionné, à la position et dans l'état que calculerait le serveur (même contexte de pose :
 * {@link BlockPlaceContext} dans le monde, {@link ShipPlaceContext} à bord), translucide bleu s'il est posable, rouge s'il
 * est obstrué ou si le premier composant manque, avec son contour. À bord, il suit la pose de rendu du vaisseau (même
 * pile que le contour du bloc visé).
 *
 * <p>Suspension à roue (WHEELS_DESIGN, « Blocs » et lot R3) : si le volume balayé de la roue (toute la course et tout le braquage,
 * {@link WheelGeometry#sweptBox}) recoupe un bloc de la grille ou le volume d'une autre roue, la pose reste permise mais l'aperçu est
 * <b>orange</b> et le volume balayé est tracé : avertissement seulement, le terrain n'est jamais une gêne (dans le monde, seuls les
 * blocs de grille, tag {@code grid_member}, comptent).
 *
 * <p>Bloc de plusieurs cases ({@link MultiCellBlock} : porte coulissante de 2 blocs) : l'aperçu montre toutes ses cases (modèles
 * des deux moitiés, contour d'un seul tenant) et passe au rouge si l'une d'elles n'est pas libre, comme le refuserait le serveur.
 * Bloc à empreinte (MULTICELL_DESIGN) : toute l'empreinte depuis sa case principale (solveur de pose), les cases gênantes en rouge
 * et les autres en bleu, rotation animée autour du centre du bloc, contour de l'union des cases.
 *
 * <p>Porte de hangar à caisson (HANGAR_SHUTTER_DESIGN) : le caisson, plus sa course (rideau fermé sur la longueur par défaut)
 * en plus transparent, à titre indicatif ; la course n'entre ni dans la validité ni dans le contour (la pose n'y touche pas).
 *
 * <p>Rotation à la Space Engineers (ARMOR_SHAPES_DESIGN) : l'aperçu montre la sélection en attente sans attendre le serveur
 * ({@link ConstructionClient#effectiveSelection}) et tourne en douceur vers sa nouvelle orientation ({@link RotationFeedback}).
 */
public final class ConstructionGhostRenderer {
	private static final int VALID = 0x6E5AA8FF;
	private static final int INVALID = 0x6EFF4D4D;
	private static final int VALID_EDGE = 0xC85AA8FF;
	private static final int INVALID_EDGE = 0xC8FF4D4D;
	/** Roue posable mais gênée (volume balayé recoupé) : orange. */
	private static final int OBSTRUCTED = 0x6EFF9A2E;
	private static final int OBSTRUCTED_EDGE = 0xE6FF9A2E;
	/** Opacité de la course d'une porte de hangar (rideau fermé indicatif), plus transparente que le fantôme du caisson. */
	private static final int COURSE_ALPHA = 0x40;
	/** Le fantôme est légèrement rétréci pour ne pas scintiller contre les faces des blocs voisins. */
	private static final float INSET = 0.998F;

	/**
	 * Pose prévue : vaisseau (null : monde), case principale, état de la case principale, validité, et cases gênées d'un bloc à
	 * empreinte (un bit par indice de case, 0 sinon).
	 */
	record Placement(@Nullable ShipEntity ship, BlockPos pos, BlockState state, boolean valid, long blocked) {
		Placement(@Nullable ShipEntity ship, BlockPos pos, BlockState state, boolean valid) {
			this(ship, pos, state, valid, 0L);
		}
	}

	private ConstructionGhostRenderer() {
	}

	public static void collect(LevelRenderContext context) {
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.player == null || minecraft.level == null || minecraft.gui.hud.isHidden()) {
			return;
		}
		float partialTicks = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false);
		Placement placement = placement(minecraft, partialTicks, true);
		if (placement == null) {
			return;
		}
		Vec3 camera = context.levelState().cameraRenderState.pos;
		PoseStack poseStack = context.poseStack();
		if (placement.ship() != null) {
			if (!ShipOutlineRenderer.pushBlockFrame(poseStack, placement.ship(), placement.pos(), camera, partialTicks)) {
				return;
			}
		} else {
			poseStack.pushPose();
			poseStack.translate(placement.pos().getX() - camera.x, placement.pos().getY() - camera.y, placement.pos().getZ() - camera.z);
		}
		double[] swept = placement.valid() ? obstructedWheel(minecraft, placement) : null;
		if (swept != null) {
			// Volume balayé de la roue, repère de la case du carter (avant le léger rétrécissement du fantôme).
			submitBox(context, poseStack, swept, placement.pos(), OBSTRUCTED_EDGE, minecraft);
		}
		long now = Util.getNanos();
		if (placement.state().getBlock() instanceof FootprintBlock footprint) {
			submitFootprint(context, poseStack, placement, footprint, now, minecraft);
			poseStack.popPose();
			return;
		}
		poseStack.translate(0.5F, 0.5F, 0.5F);
		// Quart de tour animé : décalage vers l'orientation affichée avant l'appui, réduit à rien en ~0,14 s.
		poseStack.mulPose(RotationFeedback.offset(now, new Quaternionf()));
		poseStack.scale(INSET, INSET, INSET);
		poseStack.translate(-0.5F, -0.5F, -0.5F);
		int fill = swept != null ? OBSTRUCTED : placement.valid() ? VALID : INVALID;
		int edge = swept != null ? OBSTRUCTED_EDGE : placement.valid() ? VALID_EDGE : INVALID_EDGE;
		submitModel(context, poseStack, placement.state(), fill);
		submitShutterCourse(context, poseStack, placement.state(), fill);
		List<MultiCellBlock.Cell> secondaries = MultiCellBlock.secondaries(placement.state(), placement.pos());
		VoxelShape outline = placement.state().getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
		for (MultiCellBlock.Cell cell : secondaries) {
			// Autres cases (moitié haute d'une porte de 2 blocs) : leur modèle à leur place, leur forme ajoutée au contour.
			BlockPos offset = cell.pos().subtract(placement.pos());
			poseStack.pushPose();
			poseStack.translate(offset.getX(), offset.getY(), offset.getZ());
			submitModel(context, poseStack, cell.state(), fill);
			poseStack.popPose();
			outline = Shapes.or(outline, cell.state().getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO).move(offset.getX(), offset.getY(), offset.getZ()));
		}
		if (secondaries.isEmpty()) {
			submitOutline(context, poseStack, placement.state(), edge, minecraft);
		} else {
			submitEdges(context, poseStack, outline.optimize(), edge, minecraft);
		}
		poseStack.popPose();
	}

	/**
	 * Bloc à empreinte (MULTICELL_DESIGN, décision 2) : toute l'empreinte, chaque case à sa place, bleue si elle est libre et rouge si
	 * elle gêne (toutes rouges si le premier composant manque) ; le quart de tour animé tourne autour du centre du bloc entier ;
	 * contour d'un seul tenant (union des cases). La pile est au coin de la case principale.
	 */
	private static void submitFootprint(LevelRenderContext context, PoseStack poseStack, Placement placement, FootprintBlock block, long now,
		Minecraft minecraft) {
		ShapeOrientation orientation = FootprintBlock.orientation(placement.state());
		Footprint footprint = block.spec().footprint();
		Vector3d center = footprint.center(orientation);
		poseStack.translate(center.x, center.y, center.z);
		poseStack.mulPose(RotationFeedback.offset(now, new Quaternionf()));
		poseStack.scale(INSET, INSET, INSET);
		poseStack.translate(-center.x, -center.y, -center.z);
		boolean allRed = !placement.valid() && placement.blocked() == 0L;
		for (int part = 0; part < footprint.parts(); part++) {
			if (footprint.interior(part)) {
				continue;
			}
			BlockPos offset = footprint.offset(orientation, part);
			boolean red = allRed || (placement.blocked() & 1L << part) != 0L;
			poseStack.pushPose();
			poseStack.translate(offset.getX(), offset.getY(), offset.getZ());
			submitModel(context, poseStack, block.cellState(placement.state(), part), red ? INVALID : VALID);
			poseStack.popPose();
		}
		submitEdges(context, poseStack, block.spec().union(orientation), placement.valid() ? VALID_EDGE : INVALID_EDGE, minecraft);
	}

	/**
	 * Position et état de pose, côté client, avec le calcul du serveur ; null sans outil, sans sélection ou sans cible.
	 * {@code hideWhenSneaking} : rien en position accroupie (pipette) ; faux pour lire l'orientation affichée (touches de rotation).
	 */
	static @Nullable Placement placement(Minecraft minecraft, float partialTicks, boolean hideWhenSneaking) {
		LocalPlayer player = minecraft.player;
		ItemStack stack = player.getMainHandItem();
		// Sélection en attente comprise : un quart de tour se voit sans attendre le retour du serveur.
		ConstructionSelection selection = stack.getItem() instanceof ConstructionToolItem ? ConstructionClient.effectiveSelection(stack) : null;
		Block block = ConstructionToolItem.selectedBlock(selection);
		ConstructionClient.Aim aim = block == null ? null : ConstructionClient.aim(minecraft);
		if (aim == null || hideWhenSneaking && player.isSecondaryUseActive()) {
			return null;
		}
		ConstructionDefinition def = ConstructionDefinitions.get(block);
		boolean hasFirst = def != null && (player.hasInfiniteMaterials() || player.getInventory().countItem(def.unit(0)) > 0);
		if (aim.ship() == null) {
			BlockPlaceContext context = new BlockPlaceContext(player, InteractionHand.MAIN_HAND, stack,
				new BlockHitResult(aim.hit(), aim.face(), aim.pos(), false));
			if (!context.canPlace()) {
				return null;
			}
			MultiCellBlock.Cell cell = ConstructionToolItem.placement(block, context, selection);
			if (cell == null) {
				return null;
			}
			BlockPos pos = cell.pos();
			BlockState state = cell.state();
			if (state.getBlock() instanceof FootprintBlock) {
				// Bloc à empreinte : la case principale n'est pas forcément la case visée ; masque des cases gênées pour l'aperçu.
				long blocked = ConstructionToolItem.blockedCellsInWorld(minecraft.level, player, pos, state);
				return new Placement(null, pos, state, hasFirst && blocked == 0L && player.mayBuild(), blocked);
			}
			return new Placement(null, pos, state, hasFirst && ConstructionToolItem.canPlaceInWorld(minecraft.level, player, pos, state));
		}
		ShipEntity ship = aim.ship();
		ShipPlaceContext context = new ShipPlaceContext(ship, player, InteractionHand.MAIN_HAND, stack, aim.pos(), aim.face(), aim.hit(),
			localLook(player, ship, partialTicks));
		if (!context.canPlace()) {
			return null;
		}
		MultiCellBlock.Cell placed = ConstructionToolItem.placement(block, context, selection);
		if (placed == null) {
			return null;
		}
		BlockPos pos = placed.pos();
		BlockState state = placed.state();
		if (state.getBlock() instanceof FootprintBlock footprint) {
			// Bloc à empreinte, comme le serveur : chaque case (case principale comprise) doit être de l'air sans joueur attaché.
			Footprint cells = footprint.spec().footprint();
			ShapeOrientation orientation = FootprintBlock.orientation(state);
			long blocked = 0L;
			for (int part = 0; part < cells.parts(); part++) {
				BlockPos at = cells.cell(pos, orientation, part);
				if (!ship.getBlockState(at).canBeReplaced() || blocksPlayer(minecraft, ship, at, footprint.cellState(state, part))) {
					blocked |= 1L << part;
				}
			}
			return new Placement(ship, pos, state, hasFirst && blocked == 0L, blocked);
		}
		// Comme le serveur (ShipInteractionService) : aucun joueur attaché dans la case posée ni dans les cases secondaires, qui
		// doivent être libres (moitié haute d'une porte de 2 blocs).
		boolean free = !blocksPlayer(minecraft, ship, pos, state);
		for (MultiCellBlock.Cell cell : MultiCellBlock.secondaries(state, pos)) {
			free &= ship.getBlockState(cell.pos()).canBeReplaced() && !blocksPlayer(minecraft, ship, cell.pos(), cell.state());
		}
		return new Placement(ship, pos, state, hasFirst && free);
	}

	/**
	 * Le bloc {@code state} posé en {@code local} chevaucherait-il un joueur (vu du client) ? Même règle que le serveur
	 * ({@code ShipOccupancy#blocksPlayer}) : joueurs du niveau client attachés à ce vaisseau ou proches, boîtes en repère local.
	 */
	private static boolean blocksPlayer(Minecraft minecraft, ShipEntity ship, BlockPos local, BlockState state) {
		if (minecraft.level == null) {
			return false;
		}
		return ShipOccupancy.blocksPlayer(ship, local, state.getCollisionShape(EmptyBlockGetter.INSTANCE, local, CollisionContext.empty()),
			minecraft.level.players());
	}

	/**
	 * Volume balayé de la suspension à roue posée par {@code placement} s'il est gêné (repère de la grille : vaisseau ou monde), sinon
	 * null (pas une roue, ou rien ne gêne). Réglages par défaut de la taille ; gêne par un bloc de la grille (à bord : tout bloc ; dans
	 * le monde : les blocs de grille) ou par le volume d'une autre roue du vaisseau.
	 */
	static double @Nullable [] obstructedWheel(Minecraft minecraft, Placement placement) {
		if (!(placement.state().getBlock() instanceof WheelSuspensionBlock block)) {
			return null;
		}
		BlockPos pos = placement.pos();
		WheelSize size = block.size();
		WheelSet.Spec spec = WheelSpecs.local(size, WheelParams.defaults(size), pos.getX(), pos.getY(), pos.getZ(),
			WheelSuspensionBlock.mount(placement.state()), true);
		double[] box = new double[6];
		WheelGeometry.sweptBox(spec, box);
		ShipEntity ship = placement.ship();
		WheelGeometry.Occupancy occupied;
		if (ship != null) {
			occupied = (x, y, z) -> !ship.getStorage().getBlockState(x, y, z).isAir();
		} else {
			occupied = (x, y, z) -> GridMembership.isMember(minecraft.level.getBlockState(new BlockPos(x, y, z)));
		}
		boolean obstructed = WheelGeometry.obstructed(box, pos.getX(), pos.getY(), pos.getZ(), occupied);
		if (!obstructed && ship != null) {
			ClientWheels.Wheels wheels = ClientWheels.of(ship.getId());
			if (wheels != null) {
				double[] other = new double[6];
				for (WheelSet.Spec existing : wheels.specs) {
					WheelGeometry.sweptBox(existing, other);
					if (WheelGeometry.overlaps(box, other)) {
						obstructed = true;
						break;
					}
				}
			}
		}
		return obstructed ? box : null;
	}

	/** Arêtes d'une boîte de la grille {@code box}, la pile étant au coin de la case {@code origin}. */
	private static void submitBox(LevelRenderContext context, PoseStack poseStack, double[] box, BlockPos origin, int color, Minecraft minecraft) {
		float x0 = (float) (box[0] - origin.getX());
		float y0 = (float) (box[1] - origin.getY());
		float z0 = (float) (box[2] - origin.getZ());
		float x1 = (float) (box[3] - origin.getX());
		float y1 = (float) (box[4] - origin.getY());
		float z1 = (float) (box[5] - origin.getZ());
		float width = minecraft.gameRenderer.gameRenderState().windowRenderState.appropriateLineWidth;
		float[][] corners = {{x0, y0, z0}, {x1, y0, z0}, {x1, y0, z1}, {x0, y0, z1}, {x0, y1, z0}, {x1, y1, z0}, {x1, y1, z1}, {x0, y1, z1}};
		int[][] edges = {{0, 1}, {1, 2}, {2, 3}, {3, 0}, {4, 5}, {5, 6}, {6, 7}, {7, 4}, {0, 4}, {1, 5}, {2, 6}, {3, 7}};
		context.submitNodeCollector().submitCustomGeometry(poseStack, RenderTypes.lines(), (pose, buffer) -> {
			for (int[] edge : edges) {
				float[] a = corners[edge[0]];
				float[] b = corners[edge[1]];
				Vector3f normal = new Vector3f(b[0] - a[0], b[1] - a[1], b[2] - a[2]).normalize();
				buffer.addVertex(pose, a[0], a[1], a[2]).setColor(color).setNormal(pose, normal).setLineWidth(width);
				buffer.addVertex(pose, b[0], b[1], b[2]).setColor(color).setNormal(pose, normal).setLineWidth(width);
			}
		});
	}

	/** Regard local : celui de l'attache pour un joueur attaché à ce vaisseau, sinon le regard monde ramené par la pose. */
	private static Vec3 localLook(LocalPlayer player, ShipEntity ship, float partialTicks) {
		ShipAttachment attachment = ShipAttachable.of(player);
		if (attachment != null && attachment.shipId == ship.getId()) {
			return AttachFrames.viewVector(attachment.yaw, attachment.pitch);
		}
		if (ship.getClientExtension() instanceof ClientShipState state) {
			return state.renderTransform(partialTicks).toLocalDir(player.getViewVector(partialTicks));
		}
		return ship.getTransform().toLocalDir(player.getViewVector(partialTicks));
	}

	/**
	 * Porte de hangar à caisson (HANGAR_SHUTTER_DESIGN, étape 11) : sa course, rideau entièrement déroulé sur la longueur par défaut,
	 * plus transparente que le caisson ; indicative seulement (la pose ne touche pas à la course : ni la validité ni le contour n'en
	 * dépendent). Dans la pile du caisson : elle tourne avec lui pendant un quart de tour animé.
	 */
	private static void submitShutterCourse(LevelRenderContext context, PoseStack poseStack, BlockState state, int fill) {
		if (!(state.getBlock() instanceof HangarShutterBlock)) {
			return;
		}
		ShutterOrientation orientation = HangarShutterBlock.orientation(state);
		Direction exit = orientation.exit();
		int color = fill & 0x00FFFFFF | COURSE_ALPHA << 24;
		for (int k = 1; k <= HangarShutterBlock.DEFAULT_LENGTH; k++) {
			poseStack.pushPose();
			poseStack.translate(exit.getStepX() * k, exit.getStepY() * k, exit.getStepZ() * k);
			submitModel(context, poseStack, HangarShutterCurtainBlock.curtain(orientation, k, HangarShutterCurtainBlock.FULL, BuildStage.COMPLETE), color);
			poseStack.popPose();
		}
	}

	/** Quads du modèle complet, teintés (alpha de la couleur de sommet) et en pleine lumière. */
	private static void submitModel(LevelRenderContext context, PoseStack poseStack, BlockState state, int color) {
		BlockStateModel model = Minecraft.getInstance().getModelManager().getBlockStateModelSet().get(state);
		List<BlockStateModelPart> parts = new ArrayList<>();
		model.collectParts(RandomSource.create(42L), parts);
		QuadInstance instance = new QuadInstance();
		instance.setColor(color);
		context.submitNodeCollector().submitCustomGeometry(poseStack, RenderTypes.entityTranslucent(TextureAtlas.LOCATION_BLOCKS), (pose, buffer) -> {
			for (BlockStateModelPart part : parts) {
				for (BakedQuad quad : part.getQuads(null)) {
					buffer.putBakedQuad(pose, quad, instance);
				}
				for (Direction direction : Direction.values()) {
					for (BakedQuad quad : part.getQuads(direction)) {
						buffer.putBakedQuad(pose, quad, instance);
					}
				}
			}
		});
	}

	/** Contour de la forme du bloc (lisible même avec un pack de shaders qui gérerait mal la translucidité). */
	private static void submitOutline(LevelRenderContext context, PoseStack poseStack, BlockState state, int color, Minecraft minecraft) {
		VoxelShape shape = state.getShape(EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
		if (shape.isEmpty()) {
			return;
		}
		float width = minecraft.gameRenderer.gameRenderState().windowRenderState.appropriateLineWidth;
		float[] exact = ArmorShapeOutlines.edges(state);
		if (exact != null) {
			// Forme d'armure : arêtes exactes du polyèdre orienté.
			context.submitNodeCollector().submitCustomGeometry(poseStack, RenderTypes.lines(), (pose, buffer) ->
				ArmorShapeOutlines.emit(pose, buffer, exact, color, width));
			return;
		}
		submitEdges(context, poseStack, shape, color, minecraft);
	}

	/** Arêtes d'une forme (repère de la case de la pile). */
	private static void submitEdges(LevelRenderContext context, PoseStack poseStack, VoxelShape shape, int color, Minecraft minecraft) {
		if (shape.isEmpty()) {
			return;
		}
		float width = minecraft.gameRenderer.gameRenderState().windowRenderState.appropriateLineWidth;
		context.submitNodeCollector().submitCustomGeometry(poseStack, RenderTypes.lines(), (pose, buffer) ->
			shape.forAllEdges((x1, y1, z1, x2, y2, z2) -> {
				Vector3f normal = new Vector3f((float) (x2 - x1), (float) (y2 - y1), (float) (z2 - z1)).normalize();
				buffer.addVertex(pose, (float) x1, (float) y1, (float) z1).setColor(color).setNormal(pose, normal).setLineWidth(width);
				buffer.addVertex(pose, (float) x2, (float) y2, (float) z2).setColor(color).setNormal(pose, normal).setLineWidth(width);
			}));
	}
}
