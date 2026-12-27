package com.spacecraft.client.logic.screen;

import com.spacecraft.client.render.ship.ShipPartRenderers;
import com.spacecraft.client.ship.ClientShipState;
import com.spacecraft.content.block.logic.TextScreenBlock;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.logic.screen.ScreenNotice;
import com.spacecraft.network.payload.ScreenPagesPayload;
import com.spacecraft.script.ScreenPage;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.math.ShipTransform;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Pages d'écran côté client (SCREENS_DESIGN §4) : ce que le serveur a envoyé ({@link ScreenPagesPayload}), par vaisseau et position de la
 * case principale. Une fois par tick, choix des écrans à dessiner : dalle allumée, à moins de {@value #DRAW_RANGE} blocs, tournée vers la
 * caméra, ceux de son champ puis les autres, les plus proches d'abord, jusqu'à {@value #MAX_QUADS} glyphes. {@link TextScreenRenderer} les
 * dessine à chaque image, avec une mise en page faite une seule fois ({@link ScreenLayout}). Fil du client.
 */
public final class ClientScreens {
	/** Au-delà, un caractère fait moins de deux pixels (blocs). */
	public static final int DRAW_RANGE = 32;
	/** Glyphes, barres et bandeaux d'une image. */
	public static final int MAX_QUADS = 8_000;
	/**
	 * Marge du champ de la caméra, en part de la distance de l'écran, de chaque côté : environ 25 degrés. Le choix se fait par tick : tant
	 * que la caméra tourne moins vite que cela en un tick, un écran qui entre dans l'image était déjà choisi, et rien ne clignote au bord.
	 */
	private static final double VIEW_MARGIN = 0.5;

	/** Page reçue d'un écran, avec sa mise en page et sa place, refaites quand il le faut. */
	private static final class Received {
		final ScreenPage page;
		final ScreenNotice notice;
		@Nullable ScreenLayout layout;
		/** État du bloc dont vient {@link #plane}. */
		@Nullable BlockState state;
		@Nullable ScreenPlane plane;

		Received(ScreenPage page, ScreenNotice notice) {
			this.page = page;
			this.notice = notice;
		}
	}

	/** Écran à dessiner : sa place dans la grille (monde ou vaisseau) et sa page. */
	record Drawn(ScreenPlane plane, ScreenLayout layout) {
	}

	/** Écran possible ; {@code inView} : dans le champ de la caméra, marge comprise. */
	private record Candidate(int shipId, Received screen, ScreenPlane plane, TextScreenBlock block, boolean inView, double distanceSqr) {
		static final Comparator<Candidate> ORDER = Comparator.comparing(Candidate::inView, Comparator.reverseOrder())
			.thenComparingDouble(Candidate::distanceSqr);
	}

	/** Caméra vue d'une grille : sa place dans le repère de la grille, la pose de la grille (null dans le monde) et le champ de l'image. */
	private record View(Vec3 camera, @Nullable ShipTransform pose, Frustum frustum) {
		boolean contains(ScreenPlane plane, double distance) {
			double box = plane.reach() + 2.0 * VIEW_MARGIN * distance;
			return frustum.isVisible(AABB.ofSize(pose == null ? plane.center() : pose.toWorld(plane.center()), box, box, box));
		}
	}

	private static final Int2ObjectOpenHashMap<Map<BlockPos, Received>> SCREENS = new Int2ObjectOpenHashMap<>();
	/** Choix du dernier tick, par vaisseau ; listes jamais modifiées une fois rangées. */
	private static final Int2ObjectOpenHashMap<List<Drawn>> DRAWN = new Int2ObjectOpenHashMap<>();
	private static int drawnQuads;
	/** Mises en page faites depuis le démarrage (tests). */
	private static int layoutsMade;

	private ClientScreens() {
	}

	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(ScreenPagesPayload.TYPE, (payload, context) -> accept(payload));
		ShipPartRenderers.register(new TextScreenRenderer());
		LevelRenderEvents.COLLECT_SUBMITS.register(TextScreenRenderer::collectWorld);
		ClientTickEvents.END_LEVEL_TICK.register(ClientScreens::choose);
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> clear());
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> clear());
	}

	private static void clear() {
		SCREENS.clear();
		forgetDrawn();
	}

	private static void forgetDrawn() {
		DRAWN.clear();
		drawnQuads = 0;
	}

	private static void accept(ScreenPagesPayload payload) {
		for (ScreenPagesPayload.Entry entry : payload.entries()) {
			if (entry.page() != null) {
				SCREENS.computeIfAbsent(entry.shipId(), key -> new HashMap<>()).put(entry.pos(), new Received(entry.page(), entry.notice()));
				continue;
			}
			Map<BlockPos, Received> screens = SCREENS.get(entry.shipId());
			if (screens != null && screens.remove(entry.pos()) != null && screens.isEmpty()) {
				SCREENS.remove(entry.shipId());
			}
		}
	}

	/** Police refaite : les glyphes gardés pointent vers des textures fermées. Les écrans reviennent au tick suivant. */
	public static void forgetLayouts() {
		forgetDrawn();
		for (Map<BlockPos, Received> screens : SCREENS.values()) {
			screens.values().forEach(screen -> screen.layout = null);
		}
	}

	private static void choose(ClientLevel level) {
		forgetDrawn();
		if (SCREENS.isEmpty()) {
			return;
		}
		Minecraft minecraft = Minecraft.getInstance();
		// Caméra de l'image : les yeux du joueur, la vue F5 ou une vue déportée. Son champ est celui de la dernière image.
		Vec3 camera = minecraft.gameRenderer.mainCamera().position();
		Frustum frustum = minecraft.gameRenderer.mainCamera().getCullFrustum();
		List<Candidate> candidates = new ArrayList<>();
		for (Int2ObjectMap.Entry<Map<BlockPos, Received>> grid : SCREENS.int2ObjectEntrySet()) {
			int shipId = grid.getIntKey();
			if (shipId == ScreenPagesPayload.WORLD) {
				View view = new View(camera, null, frustum);
				grid.getValue().forEach((pos, screen) -> addCandidate(candidates, shipId, screen, pos, level.getBlockState(pos), view));
				continue;
			}
			ShipEntity ship = ShipManager.get(level).byId(shipId);
			if (ship == null) {
				continue;
			}
			ShipTransform pose = ship.getClientExtension() instanceof ClientShipState client ? client.renderTransform(1.0F) : ship.getTransform();
			View view = new View(pose.toLocal(camera), pose, frustum);
			grid.getValue().forEach((pos, screen) -> addCandidate(candidates, shipId, screen, pos, ship.getStorage().getBlockState(pos), view));
		}
		candidates.sort(Candidate.ORDER);
		Font font = minecraft.font;
		for (Candidate candidate : candidates) {
			Received screen = candidate.screen();
			if (screen.layout == null) {
				screen.layout = ScreenLayout.of(screen.page, screen.notice, candidate.block().size(), font);
				layoutsMade++;
			}
			if (drawnQuads + screen.layout.quads() > MAX_QUADS) {
				return;
			}
			drawnQuads += screen.layout.quads();
			DRAWN.computeIfAbsent(candidate.shipId(), key -> new ArrayList<>()).add(new Drawn(candidate.plane(), screen.layout));
		}
	}

	/** Candidat si l'écran est là, allumé, à portée et vu de face ; {@code view} : la caméra vue de sa grille. */
	private static void addCandidate(List<Candidate> candidates, int shipId, Received screen, BlockPos pos, BlockState state, View view) {
		if (!(state.getBlock() instanceof TextScreenBlock block) || !TextScreenBlock.isLit(state) || MultiCellBlock.isSecondary(state)) {
			return;
		}
		if (screen.plane == null || screen.state != state) {
			if (screen.state != null && screen.state.getBlock() != block) {
				screen.layout = null;
			}
			screen.state = state;
			screen.plane = ScreenPlane.of(block.size(), FootprintBlock.orientation(state), pos);
		}
		double distanceSqr = screen.plane.center().distanceToSqr(view.camera());
		if (distanceSqr <= DRAW_RANGE * DRAW_RANGE && screen.plane.isFacing(view.camera())) {
			candidates.add(new Candidate(shipId, screen, screen.plane, block, view.contains(screen.plane, Math.sqrt(distanceSqr)), distanceSqr));
		}
	}

	/** Écrans à dessiner sur ce vaisseau, ou dans le monde ({@link ScreenPagesPayload#WORLD}) ; liste à ne pas modifier. */
	static List<Drawn> drawn(int shipId) {
		List<Drawn> drawn = DRAWN.get(shipId);
		return drawn == null ? List.of() : drawn;
	}

	// --- Lecture (tests et mesures) -------------------------------------------------------------------------

	/** Page reçue de l'écran, ou null. */
	public static @Nullable ScreenPage page(int shipId, BlockPos pos) {
		Received screen = received(shipId, pos);
		return screen == null ? null : screen.page;
	}

	/** Bandeau reçu de l'écran, ou null sans page. */
	public static @Nullable ScreenNotice notice(int shipId, BlockPos pos) {
		Received screen = received(shipId, pos);
		return screen == null ? null : screen.notice;
	}

	private static @Nullable Received received(int shipId, BlockPos pos) {
		Map<BlockPos, Received> screens = SCREENS.get(shipId);
		return screens == null ? null : screens.get(pos);
	}

	/** Cet écran a-t-il été choisi au dernier tick ? */
	public static boolean isDrawn(int shipId, BlockPos pos) {
		Received screen = received(shipId, pos);
		return screen != null && drawn(shipId).stream().anyMatch(drawn -> drawn.plane() == screen.plane);
	}

	/** Nombre de pages reçues. */
	public static int receivedCount() {
		return SCREENS.values().stream().mapToInt(Map::size).sum();
	}

	/** Écrans choisis au dernier tick. */
	public static int drawnScreens() {
		return DRAWN.values().stream().mapToInt(List::size).sum();
	}

	/** Glyphes, barres et bandeaux choisis au dernier tick. */
	public static int drawnQuads() {
		return drawnQuads;
	}

	public static int layoutsMade() {
		return layoutsMade;
	}

	/** Types de rendu des écrans choisis : appels de dessin d'une image, quel que soit le nombre d'écrans. */
	public static int drawnTypes() {
		Set<RenderType> types = Collections.newSetFromMap(new IdentityHashMap<>());
		DRAWN.values().forEach(screens -> screens.forEach(screen -> screen.layout().addTypes(types)));
		return types.size();
	}

	/** Temps de dessin des écrans et images dessinées, depuis le démarrage. */
	public static long renderNanos() {
		return TextScreenRenderer.nanos();
	}

	public static long renderFrames() {
		return TextScreenRenderer.frames();
	}
}
