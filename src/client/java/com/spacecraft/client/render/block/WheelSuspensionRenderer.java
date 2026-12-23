package com.spacecraft.client.render.block;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.spacecraft.content.block.mech.WheelSuspensionBlock;
import com.spacecraft.content.blockentity.mech.WheelSuspensionBlockEntity;
import com.spacecraft.core.definition.BlockDefinitions.WheelDefinition;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.ship.collision.LevelCollisionWorld;
import com.spacecraft.ship.wheel.WheelCast;
import com.spacecraft.ship.wheel.WheelLayout;
import com.spacecraft.ship.wheel.WheelSet;
import com.spacecraft.ship.wheel.WheelSpecs;
import com.spacecraft.ship.wheel.WheelSize;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Roue d'une suspension posée dans le monde, grille statique (WHEELS_DESIGN, lot R1). Le carter est dessiné par le modèle du bloc ;
 * ce rendu ajoute ce qui sort du bloc : la jambe de suspension (corps d'amortisseur fixé au carter, tige qui coulisse dedans et
 * suit la roue, deux colonnes étirées selon Y comme le tube du piston) et la roue (blocs internes {@code wheel_part_NxN}).
 *
 * <p>L'état de rendu porte les paramètres qui font vivre la roue : {@link State#height} (réglage de hauteur de la roue, blocs : il
 * déplace toute la plage de la suspension, comme pour la physique), {@link State#compression} (blocs, de 0 à la course : la roue
 * remonte, la tige rentre), {@link State#roll} (angle de roulement, radians, autour de l'axe) et {@link State#steer} (braquage,
 * radians, autour de la verticale passant par le centre de la roue). Une roue du monde est à l'arrêt et droite, sa compression vient
 * du lancer de rayons sur le terrain à la pose du bloc (lot R3) ; la roue d'un vaisseau est dessinée par le rendu de pièce
 * {@code WheelPartRenderer}, qui réutilise {@link #submitWheel}. La roue est dessinée là où la physique la place
 * ({@link #axleDepth}, même formule que {@code WheelGeometry}).
 *
 * <p>Repère : origine de la pile au coin du bloc ; le rendu se place au centre du carter et tourne autour de Y pour que +Z
 * (axe de la roue, flanc extérieur) soit la face de montage ({@code WheelSuspensionBlock#MOUNT}). Disposition : {@link WheelLayout}.
 * Un squelette (palier {@code FRAME}) ne porte pas encore sa roue : rien n'est dessiné. Éclairage : celui de la case du côté de la roue
 * (celle du carter, opaque, est sombre).
 */
public final class WheelSuspensionRenderer implements BlockEntityRenderer<WheelSuspensionBlockEntity, WheelSuspensionRenderer.State> {
	/** Haut du corps d'amortisseur, au-dessus du centre du carter (blocs). */
	private static final double BODY_TOP = 0.4;
	/** Longueur du corps en fraction de la distance entre son haut et l'axe à pleine compression. */
	private static final double BODY_SHARE = 0.7;
	/** Longueur de tige qui reste dans le corps à toute compression (blocs). */
	private static final double ROD_OVERLAP = 0.1;
	private static final int[] NO_TINT = new int[0];
	/** Bloc de l'atlas en découpe sans élimination des faces arrière : roue dessinée en miroir (faces retournées). */
	private static final RenderType MIRRORED_SHEET = RenderTypes.entityCutout(TextureAtlas.LOCATION_BLOCKS);
	/** Couche « cutout » de l'atlas des blocs ({@code Sheets#cutoutBlockSheet} en 26.1, retiré en 26.2 : même type de rendu). */
	private static final RenderType CUTOUT_BLOCK_SHEET = RenderTypes.entityCutoutCull(TextureAtlas.LOCATION_BLOCKS);
	private static final RandomSource RANDOM = RandomSource.create(42L);
	/** Compression des roues du monde par block entity : tick de jeu du calcul, valeur. */
	private static final Map<WheelSuspensionBlockEntity, double[]> COMPRESSIONS = new WeakHashMap<>();

	/** Paramètres de rendu d'une roue : taille, face de montage, hauteur réglée, compression, roulement, braquage. */
	public static final class State extends BlockEntityRenderState {
		public WheelSize size = WheelSize.SMALL;
		public Direction mount = Direction.NORTH;
		/** Réglage de hauteur de la roue (blocs, positif : roue plus basse), dans les bornes de la taille. */
		public double height;
		/** Compression de la suspension (blocs, de 0 = pleine détente à la course maximale). */
		public double compression;
		/** Angle de roulement autour de l'axe de la roue (radians). */
		public float roll;
		/** Braquage autour de la verticale passant par le centre de la roue (radians). */
		public float steer;
		/** Le bloc est-il au-delà du squelette (palier {@code FRAME}) ? Sinon, pas de roue. */
		public boolean built;
	}

	@Override
	public State createRenderState() {
		return new State();
	}

	@Override
	public void extractRenderState(WheelSuspensionBlockEntity blockEntity, State state, float partialTicks, Vec3 cameraPosition,
		ModelFeatureRenderer.@Nullable CrumblingOverlay breakProgress) {
		BlockEntityRenderer.super.extractRenderState(blockEntity, state, partialTicks, cameraPosition, breakProgress);
		BlockState blockState = blockEntity.getBlockState();
		state.size = blockEntity.size();
		state.mount = WheelSuspensionBlock.mount(blockState);
		state.built = BuildStage.of(blockState) != BuildStage.FRAME;
		// Roue d'une grille statique : à l'arrêt et droite ; compression par le terrain (lot R3), relancée une fois par tick.
		// Hauteur réglée : le lancer de rayons compte la compression depuis la pleine détente de la roue réglée.
		state.height = blockEntity.params().height();
		state.compression = 0.0;
		state.roll = 0.0F;
		state.steer = 0.0F;
		Level level = blockEntity.getLevel();
		if (level != null) {
			state.lightCoords = LightCoordsUtil.getLightCoords(level, blockEntity.getBlockPos().relative(state.mount));
			if (state.built) {
				state.compression = compression(blockEntity, level);
			}
		}
	}

	@Override
	public void submit(State state, PoseStack poseStack, SubmitNodeCollector collector, CameraRenderState camera) {
		if (state.built) {
			submitWheel(poseStack, collector, state.size, state.mount, state.height, state.compression, state.roll, state.steer, false,
				state.lightCoords);
		}
	}

	/**
	 * Compression d'une roue posée dans le monde (WHEELS_DESIGN, lot R3) : rien ne charge sa suspension, elle pend à pleine détente et
	 * ne remonte que si le terrain la touche ({@link WheelCast#compression}, lancé à la pose du bloc depuis sa butée haute). Une fois
	 * par tick de jeu et par roue (cache faible : une block entity retirée s'en va avec son entrée).
	 */
	private static double compression(WheelSuspensionBlockEntity wheel, Level level) {
		long tick = level.getGameTime();
		double[] cached = COMPRESSIONS.get(wheel);
		if (cached != null && cached[0] == tick) {
			return cached[1];
		}
		BlockPos pos = wheel.getBlockPos();
		WheelSet.Spec spec = WheelSpecs.local(wheel.size(), wheel.params(), pos.getX(), pos.getY(), pos.getZ(), wheel.mount(), wheel.isWorking());
		double value = WheelCast.compression(new LevelCollisionWorld(level), spec);
		COMPRESSIONS.put(wheel, new double[] {tick, value});
		return value;
	}

	/** Les roues dépassent peu de leur bloc : la distance d'affichage par défaut (64 blocs) suffit. */
	@Override
	public int getViewDistance() {
		return 64;
	}

	/**
	 * Profondeur de l'axe dessiné sous le centre du carter (blocs) : celle de la physique ({@link WheelLayout#axleDepth}) pour la
	 * hauteur réglée de la roue et sa compression, celle-ci ramenée de 0 à la course maximale. Seule source de la position de la roue
	 * et de sa tige dans {@link #submitWheel} : les tests y mesurent l'écart entre la roue dessinée et le sol.
	 */
	public static double axleDepth(WheelSize size, double height, double compression) {
		return WheelLayout.axleDepth(size, height, Math.clamp(compression, 0.0, size.definition().maxTravel()));
	}

	/**
	 * Dessine la jambe et la roue d'une suspension dont le coin du bloc est à l'origine de la pile.
	 *
	 * @param height      réglage de hauteur de la roue (blocs, positif : roue plus basse), dans les bornes de la taille
	 * @param compression compression de la suspension (blocs), ramenée de 0 à la course maximale
	 * @param roll        angle de roulement (radians), autour de l'axe de la roue
	 * @param steer       braquage (radians), autour de la verticale passant par le centre de la roue
	 * @param mirrored    roue dessinée en miroir autour de son plan médian perpendiculaire à la bande de roulement (moyeu toujours
	 *                    dehors, rotation inchangée), pour que les chevrons pointent vers l'avant du véhicule des deux côtés (lot R3).
	 *                    Le miroir retourne les faces : la roue passe alors par un type de rendu sans élimination des faces arrière.
	 */
	public static void submitWheel(PoseStack poseStack, SubmitNodeCollector collector, WheelSize size, Direction mount, double height,
		double compression, float roll, float steer, boolean mirrored, int light) {
		WheelDefinition definition = size.definition();
		double depth = axleDepth(size, height, compression);
		double gapCentre = 0.5 + WheelLayout.STRUT_GAP / 2.0;
		double fullySqueezed = definition.axleDrop() - definition.maxTravel();
		double bodyLength = BODY_SHARE * (BODY_TOP + fullySqueezed);
		double bodyBottom = BODY_TOP - bodyLength;
		double rodTop = bodyBottom + ROD_OVERLAP;
		double rodLength = rodTop + depth;

		poseStack.pushPose();
		toHousing(poseStack, mount);

		// Corps d'amortisseur : colonne de 16 pixels étirée entre son bas et son haut, centrée dans l'intervalle de la jambe.
		column(poseStack, collector, parts(ModBlocks.WHEEL_STRUT_PART), gapCentre, bodyBottom, bodyLength, light);
		// Tige : du centre de l'axe jusque dans le corps ; elle suit la roue.
		column(poseStack, collector, parts(ModBlocks.WHEEL_ROD_PART), gapCentre, -depth, rodLength, light);

		toWheel(poseStack, size, depth, roll, steer, mirrored);
		List<BlockStateModelPart> wheel = wheelParts(size);
		if (mirrored) {
			if (!wheel.isEmpty()) {
				collector.submitBlockModel(poseStack, MIRRORED_SHEET, wheel, NO_TINT, light, OverlayTexture.NO_OVERLAY, 0);
			}
		} else {
			submit(poseStack, collector, wheel, light);
		}
		poseStack.popPose();
	}

	/** Du coin du bloc de suspension au centre du carter, +Z tourné vers la face de montage. */
	private static void toHousing(PoseStack poseStack, Direction mount) {
		poseStack.translate(0.5F, 0.5F, 0.5F);
		poseStack.mulPose(Axis.YP.rotation((float) Math.atan2(mount.getStepX(), mount.getStepZ())));
	}

	/**
	 * Du centre du carter à la case du modèle de roue : centre de la roue à la profondeur de l'axe et à la distance de montage,
	 * braquage puis roulement (et miroir), modèle ramené à son centre.
	 */
	private static void toWheel(PoseStack poseStack, WheelSize size, double depth, float roll, float steer, boolean mirrored) {
		poseStack.translate(0.0F, (float) -depth, (float) WheelLayout.axleOffset(size));
		poseStack.mulPose(Axis.YP.rotation(steer));
		poseStack.mulPose(Axis.ZP.rotation(roll));
		if (mirrored) {
			poseStack.scale(-1.0F, 1.0F, 1.0F);
		}
		poseStack.translate(-0.5F, -0.5F, -0.5F);
	}

	/**
	 * Amène la pile, posée au coin du bloc de suspension, à la case du modèle de roue, exactement comme {@link #submitWheel} avant
	 * d'émettre {@link #wheelParts} : les sommets du modèle transformés par le sommet de la pile sont ceux de la roue dessinée. Sert
	 * aux tests, qui y mesurent l'écart entre le pneu dessiné et le sol.
	 */
	public static void wheelPose(PoseStack poseStack, WheelSize size, Direction mount, double height, double compression, float roll,
		float steer, boolean mirrored) {
		toHousing(poseStack, mount);
		toWheel(poseStack, size, axleDepth(size, height, compression), roll, steer, mirrored);
	}

	/** Parties du modèle de la roue d'une taille (bloc interne {@code wheel_part_NxN}). */
	public static List<BlockStateModelPart> wheelParts(WheelSize size) {
		return parts(ModBlocks.wheelPart(size));
	}

	/** Colonne du modèle (case de hauteur 1, centrée en X et Z) posée à {@code (0, y, z)} et étirée sur {@code length} blocs. */
	private static void column(PoseStack poseStack, SubmitNodeCollector collector, List<BlockStateModelPart> parts, double z, double y,
		double length, int light) {
		if (length <= 1.0e-4) {
			return;
		}
		poseStack.pushPose();
		poseStack.translate(0.0F, (float) y, (float) z);
		poseStack.scale(1.0F, (float) length, 1.0F);
		poseStack.translate(-0.5F, 0.0F, -0.5F);
		submit(poseStack, collector, parts, light);
		poseStack.popPose();
	}

	/** Parties du modèle de l'état par défaut d'un bloc interne, relues à chaque image (un rechargement des ressources est suivi). */
	private static List<BlockStateModelPart> parts(Block block) {
		BlockStateModel model = Minecraft.getInstance().getModelManager().getBlockStateModelSet().get(block.defaultBlockState());
		List<BlockStateModelPart> parts = new ArrayList<>();
		RANDOM.setSeed(42L);
		model.collectParts(RANDOM, parts);
		return parts;
	}

	/** Émet le modèle comme un bloc ordinaire (couche « cutout » de l'atlas des blocs : flancs découpés en disque, Sodium et Iris compris). */
	private static void submit(PoseStack poseStack, SubmitNodeCollector collector, List<BlockStateModelPart> parts, int light) {
		if (!parts.isEmpty()) {
			collector.submitBlockModel(poseStack, CUTOUT_BLOCK_SHEET, parts, NO_TINT, light, OverlayTexture.NO_OVERLAY, 0);
		}
	}
}
