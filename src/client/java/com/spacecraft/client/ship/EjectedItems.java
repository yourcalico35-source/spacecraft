package com.spacecraft.client.ship;

import com.mojang.blaze3d.vertex.PoseStack;
import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.ship.ConnectorBlock;
import com.spacecraft.network.payload.ConnectorEjectPayload;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.dock.ConnectorEject;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.space.EntityGravity;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLevelEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;

/**
 * Animation d'un connecteur en mode Éjecter (P8_DESIGN §5.7 bis). Le serveur détruit les objets et annonce quelques sortes
 * ({@link ConnectorEjectPayload}) ; le client seul en montre quelques-uns, avec leur vrai modèle, qui sortent du port à la vitesse du
 * vaisseau, tournent, suivent la pesanteur du lieu (dérive en ligne droite dans l'espace) et rétrécissent en une à deux secondes. Un
 * objet qui touche un bloc du monde s'y arrête et disparaît. Rien à ramasser, aucune entité.
 *
 * <p>Bornes, quel que soit le débit : une annonce remplace la précédente du même port, au plus {@value #MAX_PER_PORT} objets en vol par
 * port et {@value #MAX_TOTAL} en tout. Réglage « Particules » de Minecraft : moitié moins d'objets en « Réduites », aucun en
 * « Minimales ». Dessin dans {@code COLLECT_SUBMITS} par la soumission ordinaire des objets : Sodium et Iris n'y changent rien. Thread
 * du client.
 */
public final class EjectedItems {
	static final int MAX_PER_PORT = 20;
	static final int MAX_TOTAL = 160;
	/** Ticks entre deux objets d'une même annonce : {@link ConnectorEjectPayload#MAX_PIECES} objets couvrent l'intervalle du serveur. */
	private static final int SPACING = ConnectorEject.EFFECT_INTERVAL / ConnectorEjectPayload.MAX_PIECES;
	private static final int MIN_LIFE = 26;
	private static final int MAX_LIFE = 38;
	private static final int GROW_TICKS = 3;
	private static final int SHRINK_TICKS = 10;
	/** Départ, depuis le centre du connecteur : juste derrière la face du port. */
	private static final double START = 0.4;
	/** Poussée et dispersion (blocs par tick). */
	private static final double PUSH = 0.22;
	private static final double SPREAD = 0.035;
	/** Pesanteur (blocs/tick²) et frottement de l'air d'un objet au sol de Minecraft, à pleine gravité. */
	private static final double GRAVITY = 0.04;
	private static final double AIR_DRAG = 0.02;
	private static final float SCALE = 1.4F;

	private static final Map<Key, Port> PORTS = new HashMap<>();
	private static final List<Piece> PIECES = new ArrayList<>();
	private static final RandomSource RANDOM = RandomSource.create();

	private record Key(int shipId, BlockPos pos) {
	}

	/** Port et direction de sortie dans le monde à cet instant, vitesse du port (blocs par tick). */
	private record Exit(Vec3 center, Vec3 out, Vec3 velocity) {
	}

	/** Annonce en cours d'un connecteur : objets restant à sortir. */
	private static final class Port {
		private List<Item> kinds = List.of();
		private int left;
		private int turn;
		private int wait;
	}

	/** Un objet en vol, dans le monde. */
	private static final class Piece {
		private final Key key;
		private final ItemStackRenderState model = new ItemStackRenderState();
		private final Vec3 center;
		private final Quaternionf turn = new Quaternionf();
		private final Vec3 axis;
		private final float angle;
		private final float spin;
		private Vec3 previous;
		private Vec3 position;
		private Vec3 velocity;
		private int light;
		private int age;
		private int life;

		Piece(Key key, ClientLevel level, Item item, Exit exit) {
			this.key = key;
			Minecraft.getInstance().getItemModelResolver().updateForTopItem(model, new ItemStack(item), ItemDisplayContext.GROUND, level, null,
				RANDOM.nextInt());
			center = model.getModelBoundingBox().getCenter();
			Vec3 random = scatter(1.0);
			axis = random.lengthSqr() < 1.0E-4 ? new Vec3(0.0, 1.0, 0.0) : random.normalize();
			angle = RANDOM.nextFloat() * Mth.TWO_PI;
			spin = (0.12F + 0.16F * RANDOM.nextFloat()) * (RANDOM.nextBoolean() ? 1.0F : -1.0F);
			velocity = exit.velocity.add(exit.out.scale(PUSH)).add(scatter(SPREAD));
			position = exit.center.add(exit.out.scale(START));
			previous = position.subtract(exit.velocity);
			life = MIN_LIFE + RANDOM.nextInt(MAX_LIFE - MIN_LIFE + 1);
			light = LightCoordsUtil.getLightCoords(level, BlockPos.containing(exit.center.add(exit.out)));
		}

		/** Un tick ; vrai quand l'objet a disparu. */
		boolean tick(ClientLevel level) {
			previous = position;
			if (++age >= life) {
				return true;
			}
			double gravity = EntityGravity.factor(level.dimension(), position.y);
			velocity = velocity.add(0.0, -GRAVITY * gravity, 0.0).scale(1.0 - AIR_DRAG * gravity);
			Vec3 next = position.add(velocity);
			// Le premier pas le sort encore du connecteur ; ensuite, un bloc plein l'arrête et il finit de rétrécir sur place.
			if (age > 1) {
				BlockPos cell = BlockPos.containing(next);
				BlockState state = level.getBlockState(cell);
				if (state.isCollisionShapeFullBlock(level, cell)) {
					velocity = Vec3.ZERO;
					life = Math.min(life, age + SHRINK_TICKS);
					return false;
				}
				light = LightCoordsUtil.getLightCoords(level, cell);
			}
			position = next;
			return false;
		}

		void submit(LevelRenderContext context, PoseStack poseStack, Vec3 camera, float partialTicks) {
			float time = age + partialTicks;
			float size = SCALE * Math.min(1.0F, Math.min(time / GROW_TICKS, (life - time) / SHRINK_TICKS));
			if (size <= 0.0F || model.isEmpty()) {
				return;
			}
			Vec3 at = previous.lerp(position, partialTicks).subtract(camera);
			poseStack.pushPose();
			poseStack.translate(at.x, at.y, at.z);
			poseStack.mulPose(turn.rotationAxis(angle + spin * time, (float) axis.x, (float) axis.y, (float) axis.z));
			poseStack.scale(size, size, size);
			poseStack.translate(-center.x, -center.y, -center.z);
			model.submit(poseStack, context.submitNodeCollector(), light, OverlayTexture.NO_OVERLAY, 0);
			poseStack.popPose();
		}
	}

	private EjectedItems() {
	}

	public static void initialize() {
		ClientPlayNetworking.registerGlobalReceiver(ConnectorEjectPayload.TYPE, (payload, context) -> accept(payload));
		ClientTickEvents.END_LEVEL_TICK.register(EjectedItems::tick);
		LevelRenderEvents.COLLECT_SUBMITS.register(EjectedItems::collect);
		ClientPlayConnectionEvents.DISCONNECT.register((listener, client) -> client.execute(EjectedItems::clear));
		ClientLevelEvents.AFTER_CLIENT_LEVEL_CHANGE.register((client, level) -> clear());
	}

	/** Positions des objets en vol (tests). */
	public static List<Vec3> positions() {
		return PIECES.stream().map(piece -> piece.position).toList();
	}

	private static void clear() {
		PORTS.clear();
		PIECES.clear();
	}

	private static void accept(ConnectorEjectPayload payload) {
		int pieces = switch (Minecraft.getInstance().options.particles().get()) {
			case ALL -> payload.pieces();
			case DECREASED -> Mth.positiveCeilDiv(payload.pieces(), 2);
			case MINIMAL -> 0;
		};
		if (pieces == 0) {
			return;
		}
		Port port = PORTS.computeIfAbsent(new Key(payload.shipId(), payload.pos()), key -> new Port());
		port.kinds = payload.kinds();
		port.left = pieces;
	}

	private static void tick(ClientLevel level) {
		PIECES.removeIf(piece -> piece.tick(level));
		PORTS.entrySet().removeIf(entry -> release(level, entry.getKey(), entry.getValue()));
	}

	/** Sort l'objet suivant d'un port quand son tour vient ; vrai quand l'annonce est épuisée. */
	private static boolean release(ClientLevel level, Key key, Port port) {
		if (port.wait > 0) {
			port.wait--;
			return false;
		}
		if (port.left <= 0) {
			return true;
		}
		Exit exit = exit(level, key);
		if (exit == null) {
			return true;
		}
		port.left--;
		port.wait = SPACING - 1;
		Item item = port.kinds.get(Math.floorMod(port.turn++, port.kinds.size()));
		if (PIECES.size() < MAX_TOTAL && PIECES.stream().filter(piece -> piece.key.equals(key)).count() < MAX_PER_PORT) {
			PIECES.add(new Piece(key, level, item, exit));
		}
		return false;
	}

	/** Sortie du connecteur dans le monde, ou null si le client ne connaît pas (ou plus) de connecteur à cette place. */
	private static @Nullable Exit exit(ClientLevel level, Key key) {
		Vec3 center = Vec3.atCenterOf(key.pos);
		if (key.shipId == ConnectorEjectPayload.WORLD) {
			BlockState state = level.getBlockState(key.pos);
			return state.getBlock() instanceof ConnectorBlock ? new Exit(center, SEBlock.facing(state).getUnitVec3(), Vec3.ZERO) : null;
		}
		ShipEntity ship = ShipManager.get(level).byId(key.shipId);
		if (ship == null || ship.isRemoved() || !(ship.getBlockState(key.pos).getBlock() instanceof ConnectorBlock)) {
			return null;
		}
		ShipTransform now = ship.getTransform();
		ShipTransform before = now;
		if (ship.getClientExtension() instanceof ClientShipState client) {
			now = client.currentTransform();
			before = client.previousTransform();
		}
		Vec3 at = now.toWorld(center);
		return new Exit(at, now.toWorldDir(SEBlock.facing(ship.getBlockState(key.pos)).getUnitVec3()), at.subtract(before.toWorld(center)));
	}

	/** Vecteur au hasard, chaque axe entre −{@code size} et {@code size}. */
	private static Vec3 scatter(double size) {
		return new Vec3((RANDOM.nextDouble() * 2.0 - 1.0) * size, (RANDOM.nextDouble() * 2.0 - 1.0) * size, (RANDOM.nextDouble() * 2.0 - 1.0) * size);
	}

	private static void collect(LevelRenderContext context) {
		if (PIECES.isEmpty()) {
			return;
		}
		Vec3 camera = context.levelState().cameraRenderState.pos;
		float partialTicks = Minecraft.getInstance().getDeltaTracker().getGameTimeDeltaPartialTick(true);
		PoseStack poseStack = context.poseStack();
		for (Piece piece : PIECES) {
			piece.submit(context, poseStack, camera, partialTicks);
		}
	}
}
