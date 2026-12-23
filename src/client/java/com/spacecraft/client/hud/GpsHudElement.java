package com.spacecraft.client.hud;

import com.spacecraft.client.ModUiScale;
import com.spacecraft.client.camera.OrbitCamera;
import com.spacecraft.client.gps.ClientGps;
import com.spacecraft.client.space.ClientEarth;
import com.spacecraft.gps.personal.EarthGps;
import com.spacecraft.gps.personal.PersonalGpsService;
import com.spacecraft.network.payload.GpsMarkersPayload;
import com.spacecraft.space.earth.EarthLayout;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.OptionalInt;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3fc;

/**
 * Marqueurs GPS dans le HUD (P6B_DESIGN §7.4) : un losange à la position projetée de chaque émetteur (une pastille ronde dans
 * sa couleur pour un point GPS personnel, docs/SOCIAL_DESIGN.md §3), avec son libellé et
 * sa distance (« Base · 850 m », « Base · 1.24 km », trois chiffres significatifs). Projection par
 * {@code GameRenderer#projectPointToScreen} (coordonnées normalisées ; elle suit le roulis de la caméra du pilote) ; un
 * émetteur hors de l'écran ou derrière la caméra est collé au bord, avec un chevron qui indique sa direction.
 * Palette ambre du HUD du pilote ({@link HudPalette}) ; antenne en cyan. Dans l'espace, marqueurs fixes de la Terre (bleu,
 * distance globale à sa surface) et du Soleil (jaune, sans distance), masqués avec les autres ({@link ClientGps#spaceMarkers}).
 * Les interfaces du mod masquées ({@link ModHud}, F7) cachent aussi tous les marqueurs, sans changer l'état de la touche N.
 *
 * <p>Points personnels de l'Overworld vus de l'espace (docs/SOCIAL_DESIGN.md §13, {@link ClientGps#earthPoints}) : pastille ronde
 * de leur couleur sur la Terre, « Base (Terre) · 12.4 km » à la distance réelle de leur point de surface ; grisée et à demi
 * transparente, libellé compris, quand leur face n'est pas tournée vers la caméra ({@link EarthGps#hidden}, {@link #hiddenColor}).
 * Points du serveur et points de la Terre partagent le plafond des {@value PersonalGpsService#MAX_HUD} points personnels les plus
 * proches ({@link EarthGps#cap}) ; balises et antennes gardent le leur.
 *
 * <p><b>Libellés</b> : un libellé qui en recouperait un déjà posé est décalé de {@value #LABEL_STEP} pixels, au plus
 * {@value HudLabelSlots#MAX_SHIFTS} fois ({@link HudLabelSlots}) : vers le bas à l'écran, en s'éloignant du bord pour un marqueur
 * collé au bord ; la pastille reste à sa place. Ordre de priorité, qui est aussi l'ordre de dessin : balises et antennes, puis
 * points personnels du serveur et de la Terre du plus proche au plus lointain, puis les marqueurs fixes de la Terre et du Soleil,
 * qui se décalent donc eux-mêmes.
 *
 * <p>Coût par image borné : au plus 128 projections affines, deux calculs de distance par point de la Terre (projection et
 * plafond), un seul tri d'au plus 160 entrées (le plafond), et le placement d'au plus ~70 libellés (comparaisons deux à deux).
 */
public final class GpsHudElement implements HudElement {
	private static final int ANTENNA_COLOR = 0xFF5FD3E8;
	/** Marqueurs fixes de l'espace : la Terre en bleu d'atmosphère, le Soleil en jaune. */
	private static final int EARTH_COLOR = 0xFF6FB0FF;
	private static final int SUN_COLOR = 0xFFFFD36A;
	private static final int LABEL_BACKGROUND = 0x9A15181B;
	/** Marge des marqueurs collés au bord de l'écran (pixels d'interface). */
	private static final int EDGE = 14;
	/** Marge du bas : au-dessus de la barre d'outils et des jauges (pixels à l'échelle de Minecraft). */
	private static final int EDGE_BOTTOM = 62;
	/** Grisage d'un point de la Terre caché : part de sa couleur gardée, le reste vers le gris des libellés ({@link HudPalette#LABEL}). */
	private static final double HIDDEN_KEEP = 0.35;
	/** Opacité d'un point de la Terre caché (pastille et libellé) : il se distingue d'un point visible même si sa couleur est grise. */
	private static final int HIDDEN_ALPHA = 0x8C;
	/** Pas du décalage d'un libellé qui en recouperait un autre (pixels de l'interface : une ligne de texte et sa marge). */
	public static final int LABEL_STEP = 10;
	/** Libellés posés à l'image courante, vidés en tête de chaque image. */
	private static final HudLabelSlots LABELS = new HudLabelSlots();

	/**
	 * Compteurs de la dernière image (tests seulement) : points de la Terre dessinés, dont grisés, dont collés au bord de l'écran,
	 * et points personnels du serveur dessinés.
	 */
	public static int earthDrawn;
	public static int earthHiddenDrawn;
	public static int earthEdgeDrawn;
	public static int personalDrawn;

	@Override
	public void extractRenderState(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker) {
		earthDrawn = 0;
		earthHiddenDrawn = 0;
		earthEdgeDrawn = 0;
		personalDrawn = 0;
		LABELS.reset();
		Minecraft minecraft = Minecraft.getInstance();
		if (minecraft.gui.hud.isHidden() || minecraft.player == null || minecraft.level == null || !ClientGps.visible()) {
			return;
		}
		// Distances depuis le personnage, pas depuis la caméra orbitale (jusqu'à 80 blocs derrière un grand vaisseau).
		Vec3 origin = distanceOrigin(minecraft);
		List<ClientGps.SpaceMarker> fixed = ClientGps.spaceMarkers(minecraft.level, origin);
		List<EarthGps.EarthPoint> earth = ClientGps.earthPoints(minecraft.level, origin);
		if (ClientGps.markers().isEmpty() && fixed.isEmpty() && earth.isEmpty()) {
			return;
		}
		float partialTick = deltaTracker.getGameTimeDeltaPartialTick(false);
		List<GpsMarkersPayload.Marker> personal = new ArrayList<>();
		for (GpsMarkersPayload.Marker marker : ClientGps.markers()) {
			if (marker.kind() == GpsMarkersPayload.MarkerKind.PERSONAL) {
				personal.add(marker);
				continue;
			}
			Vec3 position = ClientGps.position(marker, partialTick);
			Component label = Component.translatable("hud.spacecraft.gps.marker", label(marker), formatDistance(position.distanceTo(origin)));
			marker(graphics, minecraft, position, marker.kind() == GpsMarkersPayload.MarkerKind.ANTENNA ? ANTENNA_COLOR : HudPalette.AMBER, label, false);
		}
		EarthGps.Capped capped = EarthGps.cap(personal, earth, origin, PersonalGpsService.MAX_HUD);
		personalAndEarth(graphics, minecraft, capped, origin, partialTick);
		for (ClientGps.SpaceMarker marker : fixed) {
			if (marker.kind() == ClientGps.SpaceMarkerKind.EARTH) {
				marker(graphics, minecraft, marker.position(), EARTH_COLOR,
					Component.translatable("hud.spacecraft.gps.marker", Component.translatable("gps.spacecraft.earth"), formatDistance(marker.distance())), false);
			} else {
				marker(graphics, minecraft, marker.position(), SUN_COLOR, Component.translatable("gps.spacecraft.sun"), false);
			}
		}
	}

	/**
	 * Points personnels retenus par le plafond, du serveur et de la Terre, du plus proche au plus lointain (fusion des deux listes
	 * triées ; à égalité, le point du serveur d'abord, comme le plafond) : le plus proche garde la place de son libellé. Le
	 * masquage par la Terre se juge depuis la caméra (orbitale du mod comprise), la distance depuis le personnage.
	 */
	private static void personalAndEarth(GuiGraphicsExtractor graphics, Minecraft minecraft, EarthGps.Capped capped, Vec3 origin, float partialTick) {
		List<GpsMarkersPayload.Marker> personal = capped.personal();
		List<EarthGps.EarthPoint> earth = capped.earth();
		Vec3[] positions = new Vec3[personal.size()];
		for (int i = 0; i < positions.length; i++) {
			positions[i] = ClientGps.position(personal.get(i), partialTick);
		}
		OptionalInt slice = earth.isEmpty() ? OptionalInt.empty() : ClientEarth.slice(minecraft.level);
		EarthLayout layout = ClientEarth.layout();
		Vec3 camera = minecraft.gameRenderer.mainCamera().position();
		int i = 0;
		int j = 0;
		while (true) {
			boolean personalLeft = i < positions.length;
			boolean earthLeft = j < earth.size() && slice.isPresent();
			if (!personalLeft && !earthLeft) {
				break;
			}
			double distance = personalLeft ? positions[i].distanceTo(origin) : Double.NaN;
			if (personalLeft && !(earthLeft && earth.get(j).distance() < distance)) {
				GpsMarkersPayload.Marker marker = personal.get(i);
				Component label = Component.translatable("hud.spacecraft.gps.marker", label(marker), formatDistance(distance));
				marker(graphics, minecraft, positions[i], 0xFF000000 | marker.color(), label, true);
				personalDrawn++;
				i++;
			} else {
				EarthGps.EarthPoint point = earth.get(j);
				boolean hidden = EarthGps.hidden(layout, point.face(), slice.getAsInt(), camera.x, camera.y, camera.z);
				Component label = Component.translatable("hud.spacecraft.gps.marker",
					Component.translatable("hud.spacecraft.gps.earth_point", point.point().name()), formatDistance(point.distance()));
				boolean onScreen = marker(graphics, minecraft, point.position(), hidden ? hiddenColor(point.point().color())
					: 0xFF000000 | point.point().color(), label, true);
				earthDrawn++;
				earthHiddenDrawn += hidden ? 1 : 0;
				earthEdgeDrawn += onScreen ? 0 : 1;
				j++;
			}
		}
	}

	/**
	 * Couleur ARGB d'un point de la Terre caché, pour sa pastille et son libellé : grisée, par composante {@code 0,35·c + 0,65·g}
	 * (g : {@link HudPalette#LABEL}), et à demi transparente ({@value #HIDDEN_ALPHA} sur 255), pour qu'un point gris caché se
	 * distingue encore d'un point gris visible.
	 */
	public static int hiddenColor(int rgb) {
		int result = HIDDEN_ALPHA << 24;
		for (int shift = 0; shift <= 16; shift += 8) {
			int c = (rgb >> shift) & 0xFF;
			int g = (HudPalette.LABEL >> shift) & 0xFF;
			result |= (int) Math.round(HIDDEN_KEEP * c + (1.0 - HIDDEN_KEEP) * g) << shift;
		}
		return result;
	}

	/** Copie des rectangles des libellés posés à la dernière image, {@code {x0, y0, x1, y1}} (tests). */
	public static int[][] lastLabels() {
		return LABELS.snapshot();
	}

	/** Libellés décalés à la dernière image pour ne pas en recouper un autre (tests). */
	public static int labelsShifted() {
		return LABELS.shifted();
	}

	/**
	 * Origine des distances affichées : l'œil du personnage à la troisième personne du mod ({@code OrbitCamera}, caméra jusqu'à
	 * 80 blocs derrière un grand vaisseau), sinon la caméra. La projection à l'écran reste celle de la caméra.
	 */
	public static Vec3 distanceOrigin(Minecraft minecraft) {
		Vec3 eye = OrbitCamera.eyePosition();
		return eye != null ? eye : minecraft.gameRenderer.mainCamera().position();
	}

	/**
	 * Un marqueur : losange (signal) ou pastille ronde (point personnel) et libellé à sa position projetée, ou collé au bord
	 * s'il est hors de l'écran ou derrière ; vrai s'il est à l'écran. Le libellé est décalé vers le bas s'il en recouperait un déjà
	 * posé ({@link HudLabelSlots}).
	 */
	private static boolean marker(GuiGraphicsExtractor graphics, Minecraft minecraft, Vec3 position, int color, Component label, boolean round) {
		Camera camera = minecraft.gameRenderer.mainCamera();
		Vec3 eye = camera.position();
		Vector3fc forward = camera.forwardVector();
		int width = graphics.guiWidth();
		int height = graphics.guiHeight();
		Font font = minecraft.font;
		Vec3 offset = position.subtract(eye);
		boolean behind = offset.x * forward.x() + offset.y * forward.y() + offset.z * forward.z() <= 0.0;
		Vec3 projected = minecraft.gameRenderer.projectPointToScreen(position);
		double nx = projected.x;
		double ny = projected.y;
		if (behind) {
			// Derrière : la projection est retournée ; on pousse le marqueur au bord dans la bonne direction.
			nx = -nx;
			ny = -ny;
		}
		boolean onScreen = !behind && Math.abs(nx) <= 1.0 && Math.abs(ny) <= 1.0;
		double sx = (nx + 1.0) / 2.0 * width;
		double sy = (1.0 - ny) / 2.0 * height;
		if (onScreen) {
			int x = (int) Math.round(sx);
			int y = (int) Math.round(sy);
			shape(graphics, x, y, color, round);
			int textWidth = font.width(label);
			int tx = x - textWidth / 2;
			int ty = y + 6;
			ty += LABELS.place(tx - 2, ty - 1, tx + textWidth + 2, ty + 9, LABEL_STEP);
			graphics.fill(tx - 2, ty - 1, tx + textWidth + 2, ty + 9, LABEL_BACKGROUND);
			graphics.text(font, label, tx, ty, color, false);
		} else {
			edgeMarker(graphics, font, sx, sy, width, height, behind, color, label, round);
		}
		return onScreen;
	}

	/**
	 * Marqueur hors écran : sur le bord, dans la direction de l'émetteur, chevron tourné vers lui ; un libellé qui en recouperait un
	 * déjà posé s'éloigne du bord (vers le haut dans la moitié basse de l'écran, vers le bas dans la moitié haute).
	 */
	private static void edgeMarker(GuiGraphicsExtractor graphics, Font font, double sx, double sy, int width, int height, boolean behind, int color,
		Component label, boolean round) {
		double cx = width / 2.0;
		double cy = height / 2.0;
		double dx = sx - cx;
		double dy = sy - cy;
		if (behind && Math.abs(dx) < 1.0e-3 && Math.abs(dy) < 1.0e-3) {
			dy = 1.0;
		}
		double halfHeight = dy > 0.0 ? cy - ModUiScale.minecraftPixels(EDGE_BOTTOM) : cy - EDGE;
		double scale = Math.min((cx - EDGE) / Math.max(1.0e-6, Math.abs(dx)), halfHeight / Math.max(1.0e-6, Math.abs(dy)));
		int x = (int) Math.round(cx + dx * scale);
		int y = (int) Math.round(cy + dy * scale);
		shape(graphics, x, y, color, round);
		// Chevron : trois points vers l'extérieur, du côté de l'émetteur.
		int ox = (int) Math.signum(Math.round(dx * scale * 1000) / 1000.0);
		int oy = (int) Math.signum(Math.round(dy * scale * 1000) / 1000.0);
		for (int i = 1; i <= 3; i++) {
			int px = x + ox * (3 + i);
			int py = y + oy * (3 + i);
			graphics.fill(px - (oy != 0 ? 3 - i : 0), py - (ox != 0 ? 3 - i : 0), px + 1 + (oy != 0 ? 3 - i : 0), py + 1 + (ox != 0 ? 3 - i : 0), color);
		}
		int textWidth = font.width(label);
		int tx = Math.clamp(x - textWidth / 2, 2, Math.max(2, width - textWidth - 2));
		boolean lowerHalf = y > height / 2;
		int ty = lowerHalf ? y - 16 : y + 7;
		ty += LABELS.place(tx - 2, ty - 1, tx + textWidth + 2, ty + 9, lowerHalf ? -LABEL_STEP : LABEL_STEP);
		graphics.fill(tx - 2, ty - 1, tx + textWidth + 2, ty + 9, LABEL_BACKGROUND);
		graphics.text(font, label, tx, ty, color, false);
	}

	private static void shape(GuiGraphicsExtractor graphics, int x, int y, int color, boolean round) {
		if (round) {
			dot(graphics, x, y, color);
		} else {
			diamond(graphics, x, y, color);
		}
	}

	/** Contour sombre ({@link HudPalette#TRACK}) à l'opacité de la couleur du marqueur (point caché à demi transparent). */
	private static int outline(int color) {
		return (HudPalette.TRACK & 0x00FFFFFF) | (Math.min(color >>> 24, HudPalette.TRACK >>> 24) << 24);
	}

	/** Pastille ronde de 7 pixels (point personnel), contour sombre. */
	private static void dot(GuiGraphicsExtractor graphics, int x, int y, int color) {
		int outline = outline(color);
		graphics.fill(x - 2, y - 4, x + 3, y + 5, outline);
		graphics.fill(x - 3, y - 3, x + 4, y + 4, outline);
		graphics.fill(x - 4, y - 2, x + 5, y + 3, outline);
		graphics.fill(x - 1, y - 3, x + 2, y + 4, color);
		graphics.fill(x - 2, y - 2, x + 3, y + 3, color);
		graphics.fill(x - 3, y - 1, x + 4, y + 2, color);
	}

	/** Losange de 7 pixels, contour sombre. */
	private static void diamond(GuiGraphicsExtractor graphics, int x, int y, int color) {
		int outline = outline(color);
		for (int row = -3; row <= 3; row++) {
			int half = 3 - Math.abs(row);
			graphics.fill(x - half - 1, y + row, x + half + 2, y + row + 1, outline);
		}
		for (int row = -2; row <= 2; row++) {
			int half = 2 - Math.abs(row);
			graphics.fill(x - half, y + row, x + half + 1, y + row + 1, color);
		}
	}

	private static Component label(GpsMarkersPayload.Marker marker) {
		if (!marker.label().isEmpty()) {
			return Component.literal(marker.label());
		}
		return marker.ship().map(uuid -> (Component) Component.translatable("gps.spacecraft.default_ship", uuid.toString().substring(0, 4)))
			.orElse(Component.translatable("gps.spacecraft.default_station"));
	}

	/** Distance à trois chiffres significatifs : « 85.3 m », « 850 m », « 1.24 km », « 12.4 km ». */
	public static String formatDistance(double meters) {
		if (meters < 1000.0) {
			return meters < 100.0 ? String.format(Locale.ROOT, "%.1f m", meters) : String.format(Locale.ROOT, "%.0f m", meters);
		}
		double km = meters / 1000.0;
		return km < 10.0 ? String.format(Locale.ROOT, "%.2f km", km) : km < 100.0 ? String.format(Locale.ROOT, "%.1f km", km)
			: String.format(Locale.ROOT, "%.0f km", km);
	}
}
