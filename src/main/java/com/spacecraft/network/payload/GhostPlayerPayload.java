package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import io.netty.handler.codec.DecoderException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

/**
 * Joueur fantôme de la tranche voisine (P6C_DESIGN §J, étape 12), daté du tick serveur : apparence et pose, rien d'autre que ce
 * que vanilla envoie à ceux qui suivent un joueur (position, regard, corps, accroupi, monture, équipement visible).
 *
 * <ul>
 *   <li>Position des pieds, lacet, tangage et lacet du corps dans le repère monde de la tranche {@code sourceSlice} (le client
 *       convertit vers sa tranche voisine, boucle verticale comprise : {@code ClientSlices#offset},
 *       {@code SpaceSlices.Range#toNeighbourY}).</li>
 *   <li>{@link #FRAMED} : le joueur est attaché au vaisseau {@code frameShip} (vie à bord) ou assis à l'un de ses postes ; pieds
 *       locaux (repère de grille du vaisseau), lacet et tangage locaux. Le client s'en sert si ce vaisseau est aussi un fantôme
 *       chez lui (le joueur reste collé au pont à toute fraction d'image), sinon il prend la position monde.</li>
 *   <li>{@link #FREE_ORIENTATION} : orientation libre du corps (attachement {@code spacecraft:body_orientation}, convention de
 *       {@code Camera#setRotation}) et tangage de la tête, dans le repère du vaisseau si {@link #FRAMED}, sinon du monde.</li>
 *   <li>{@link #SEATED}, {@link #CROUCHING} : posture du modèle.</li>
 *   <li>Équipement (6 emplacements {@link #SLOTS}, codec facultatif vanilla) : seulement s'il a changé depuis le dernier envoi
 *       à cet observateur (et au premier) ; null sinon. Les piles sont des copies (en solo, l'objet est remis tel quel).</li>
 * </ul>
 * Envoyé à chaque tick s'il a changé, sinon une fois par seconde.
 */
public record GhostPlayerPayload(UUID playerId, int sourceSlice, long tick, int flags, double x, double y, double z, float yaw, float pitch,
	float bodyYaw, @Nullable UUID frameShip, float localX, float localY, float localZ, float localYaw, float localPitch, float qx, float qy,
	float qz, float qw, float headPitch, @Nullable List<ItemStack> equipment) implements CustomPacketPayload {
	public static final Type<GhostPlayerPayload> TYPE = new Type<>(SpaceCraft.id("ghost_player"));
	public static final StreamCodec<RegistryFriendlyByteBuf, GhostPlayerPayload> CODEC = CustomPacketPayload.codec(
		GhostPlayerPayload::write, GhostPlayerPayload::read);

	public static final int CROUCHING = 1;
	public static final int SEATED = 1 << 1;
	public static final int FRAMED = 1 << 2;
	public static final int FREE_ORIENTATION = 1 << 3;
	/** Drapeau de l'encodage seulement : l'équipement suit. */
	private static final int EQUIPMENT = 1 << 4;
	/** Emplacements d'équipement transmis, dans cet ordre. */
	public static final List<EquipmentSlot> SLOTS = List.of(EquipmentSlot.MAINHAND, EquipmentSlot.OFFHAND, EquipmentSlot.FEET, EquipmentSlot.LEGS,
		EquipmentSlot.CHEST, EquipmentSlot.HEAD);
	/** Taille encodée majorée hors équipement : base 68, repère 36, orientation libre 20. */
	public static final int MAX_SIZE_WITHOUT_EQUIPMENT = 68 + 36 + 20;

	public GhostPlayerPayload {
		flags &= CROUCHING | SEATED | FRAMED | FREE_ORIENTATION;
		if ((flags & FRAMED) != 0 && frameShip == null) {
			flags &= ~FRAMED;
		}
		if ((flags & FRAMED) == 0) {
			frameShip = null;
		}
		if (equipment != null) {
			if (equipment.size() != SLOTS.size()) {
				throw new IllegalArgumentException("équipement de " + equipment.size() + " emplacements au lieu de " + SLOTS.size());
			}
			equipment = List.copyOf(equipment);
		}
	}

	public boolean has(int flag) {
		return (flags & flag) != 0;
	}

	/** Même copie, avec l'équipement donné (null : sans). */
	public GhostPlayerPayload withEquipment(@Nullable List<ItemStack> stacks) {
		return new GhostPlayerPayload(playerId, sourceSlice, tick, flags, x, y, z, yaw, pitch, bodyYaw, frameShip, localX, localY, localZ, localYaw,
			localPitch, qx, qy, qz, qw, headPitch, stacks);
	}

	/** Même pose que {@code other} (tout sauf le tick et l'équipement) : rien à renvoyer avant le battement. */
	public boolean samePose(GhostPlayerPayload other) {
		return flags == other.flags && sourceSlice == other.sourceSlice && x == other.x && y == other.y && z == other.z && yaw == other.yaw
			&& pitch == other.pitch && bodyYaw == other.bodyYaw && Objects.equals(frameShip, other.frameShip) && localX == other.localX
			&& localY == other.localY && localZ == other.localZ && localYaw == other.localYaw && localPitch == other.localPitch && qx == other.qx
			&& qy == other.qy && qz == other.qz && qw == other.qw && headPitch == other.headPitch;
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeUUID(playerId);
		GhostWire.writeSlice(buf, sourceSlice);
		buf.writeVarLong(tick);
		buf.writeByte(flags | (equipment != null ? EQUIPMENT : 0));
		buf.writeDouble(x);
		buf.writeDouble(y);
		buf.writeDouble(z);
		buf.writeFloat(yaw);
		buf.writeFloat(pitch);
		buf.writeFloat(bodyYaw);
		if (has(FRAMED)) {
			buf.writeUUID(frameShip);
			buf.writeFloat(localX);
			buf.writeFloat(localY);
			buf.writeFloat(localZ);
			buf.writeFloat(localYaw);
			buf.writeFloat(localPitch);
		}
		if (has(FREE_ORIENTATION)) {
			buf.writeFloat(qx);
			buf.writeFloat(qy);
			buf.writeFloat(qz);
			buf.writeFloat(qw);
			buf.writeFloat(headPitch);
		}
		if (equipment != null) {
			for (ItemStack stack : equipment) {
				ItemStack.OPTIONAL_STREAM_CODEC.encode(buf, stack);
			}
		}
	}

	private static GhostPlayerPayload read(RegistryFriendlyByteBuf buf) {
		UUID playerId = buf.readUUID();
		int slice = GhostWire.readSlice(buf);
		long tick = buf.readVarLong();
		int flags = buf.readUnsignedByte();
		if ((flags & ~(CROUCHING | SEATED | FRAMED | FREE_ORIENTATION | EQUIPMENT)) != 0) {
			throw new DecoderException("Joueur fantôme : drapeaux inconnus " + flags);
		}
		double x = buf.readDouble();
		double y = buf.readDouble();
		double z = buf.readDouble();
		float yaw = buf.readFloat();
		float pitch = buf.readFloat();
		float bodyYaw = buf.readFloat();
		UUID frame = null;
		float lx = 0.0F, ly = 0.0F, lz = 0.0F, lyaw = 0.0F, lpitch = 0.0F;
		if ((flags & FRAMED) != 0) {
			frame = buf.readUUID();
			lx = buf.readFloat();
			ly = buf.readFloat();
			lz = buf.readFloat();
			lyaw = buf.readFloat();
			lpitch = buf.readFloat();
		}
		float qx = 0.0F, qy = 0.0F, qz = 0.0F, qw = 1.0F, head = 0.0F;
		if ((flags & FREE_ORIENTATION) != 0) {
			qx = buf.readFloat();
			qy = buf.readFloat();
			qz = buf.readFloat();
			qw = buf.readFloat();
			head = buf.readFloat();
		}
		List<ItemStack> equipment = null;
		if ((flags & EQUIPMENT) != 0) {
			equipment = new ArrayList<>(SLOTS.size());
			for (int i = 0; i < SLOTS.size(); i++) {
				equipment.add(ItemStack.OPTIONAL_STREAM_CODEC.decode(buf));
			}
		}
		return new GhostPlayerPayload(playerId, slice, tick, flags, x, y, z, yaw, pitch, bodyYaw, frame, lx, ly, lz, lyaw, lpitch, qx, qy, qz, qw,
			head, equipment);
	}

	@Override
	public Type<GhostPlayerPayload> type() {
		return TYPE;
	}
}
