package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.ship.wheel.WheelGeometry;
import com.spacecraft.ship.wheel.WheelParams;
import com.spacecraft.ship.wheel.WheelSet;
import com.spacecraft.ship.wheel.WheelSize;
import com.spacecraft.ship.wheel.WheelSpecs;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import org.jspecify.annotations.Nullable;

/**
 * Serveur vers les joueurs qui suivent un vaisseau (WHEELS_DESIGN, « Réseau et prédiction », lot R3) : ses roues, au début du suivi
 * et à chaque changement de leur version ({@code ShipWheels#revision}), au plus deux fois par seconde. Le client en tire le jeu de
 * roues prédit du pilote ({@link #specs()} : mêmes spécifications, même ordre que le serveur, {@code WheelSpecs}) et le rendu des
 * roues de tous les vaisseaux (position, taille, face de montage, compression, braquage). Une liste vide : plus de roue.
 *
 * <p>Fil : {@code varint shipId}, {@code varint version}, {@code varint n} (au plus {@link #MAX_WHEELS}), puis par roue
 * ({@value #WHEEL_BYTES} octets) : position locale ({@code long}), taille, face de montage, drapeaux (physique, travaille),
 * pourcentages en octets (force, amortissement, adhérence, puissance, forçages), indicateurs, et hauteur, course, vitesse maximale
 * et braquage maximal en <b>double</b> : le jeu prédit doit être celui du serveur bit à bit ({@code WheelParams#streamCodec} les
 * passe en float, ce qui suffit à l'écran mais pas à la parité). Valeurs relues ramenées dans les bornes de la taille ; une taille
 * ou une face inconnue rend le paquet invalide ({@link #valid()} faux : ignoré).
 */
public record ShipWheelsPayload(int shipId, int version, List<Wheel> wheels, boolean valid) implements CustomPacketPayload {
	public static final Type<ShipWheelsPayload> TYPE = new Type<>(SpaceCraft.id("ship_wheels"));
	public static final StreamCodec<RegistryFriendlyByteBuf, ShipWheelsPayload> CODEC = CustomPacketPayload.codec(
		ShipWheelsPayload::write, ShipWheelsPayload::read);
	/** Blocs de suspension au plus par paquet (le serveur n'en simule que {@link WheelSet#MAX_WHEELS} par corps). */
	public static final int MAX_WHEELS = 256;
	/** Taille d'une roue sur le fil. */
	public static final int WHEEL_BYTES = 50;

	private static final int PHYSICAL = 1;
	private static final int WORKING = 2;
	private static final int FLAG_INVERT_PROPULSION = 1;
	private static final int FLAG_INVERT_STEERING = 2;
	private static final int FLAG_PROPULSION = 4;
	private static final int FLAG_STEERING = 8;
	private static final int FLAG_BRAKE = 16;
	private static final int FLAG_HANDBRAKE = 32;

	/**
	 * Un bloc de suspension du vaisseau.
	 *
	 * @param pos      position locale du bloc dans le vaisseau
	 * @param physical palier opérationnel : la roue porte, freine et compte dans les bornes (sinon simple bloc)
	 * @param working  la block entity travaille (en marche, au-dessus du seuil critique) : propulsion et braquage permis
	 * @param params   réglages (dans les bornes de la taille)
	 */
	public record Wheel(BlockPos pos, WheelSize size, Direction mount, boolean physical, boolean working, WheelParams params) {
		/** Spécification physique dans le repère du vaisseau (partie 0, roue commandée), comme le serveur pour un vaisseau seul. */
		public WheelSet.Spec spec() {
			return WheelSpecs.local(size, params, pos.getX(), pos.getY(), pos.getZ(), mount, working);
		}
	}

	public ShipWheelsPayload(int shipId, int version, List<Wheel> wheels) {
		this(shipId, version, wheels, true);
	}

	public ShipWheelsPayload {
		wheels = List.copyOf(wheels.size() > MAX_WHEELS ? wheels.subList(0, MAX_WHEELS) : wheels);
	}

	/**
	 * Spécifications des roues physiques, dans l'ordre du serveur et au plus {@link WheelSet#MAX_WHEELS} (les suivantes sont
	 * ignorées, comme par {@code WheelService}) : le jeu de roues du corps d'un vaisseau seul.
	 */
	public List<WheelSet.Spec> specs() {
		List<WheelSet.Spec> specs = new ArrayList<>();
		for (Wheel wheel : wheels) {
			if (wheel.physical() && specs.size() < WheelSet.MAX_WHEELS) {
				specs.add(wheel.spec());
			}
		}
		return specs;
	}

	/** Indices dans {@link #wheels()} des roues de {@link #specs()}, dans le même ordre. */
	public int[] specWheelIndices() {
		int[] indices = new int[Math.min(WheelSet.MAX_WHEELS, (int) wheels.stream().filter(Wheel::physical).count())];
		int n = 0;
		for (int i = 0; i < wheels.size() && n < indices.length; i++) {
			if (wheels.get(i).physical()) {
				indices[n++] = i;
			}
		}
		return indices;
	}

	/**
	 * Roues hors service, pour le HUD du pilote : abîmées sous leur seuil critique (elles ne portent plus rien) ou arrêtées (elles ne
	 * propulsent ni ne braquent plus). Même règle que {@code WheelSuspensionBlockEntity#isOperational}.
	 */
	public int outOfService() {
		int count = 0;
		for (Wheel wheel : wheels) {
			if (!wheel.physical() || !wheel.working()) {
				count++;
			}
		}
		return count;
	}

	/**
	 * Union des volumes balayés des roues physiques (repère du vaisseau : {@code minX, minY, minZ, maxX, maxY, maxZ}), comme
	 * {@code ShipWheels#localBounds} côté serveur, ou null sans roue physique.
	 */
	public double @Nullable [] localBounds() {
		double[] union = null;
		double[] box = new double[6];
		for (Wheel wheel : wheels) {
			if (!wheel.physical()) {
				continue;
			}
			WheelGeometry.sweptBox(wheel.spec(), box);
			if (union == null) {
				union = box.clone();
			} else {
				for (int k = 0; k < 3; k++) {
					union[k] = Math.min(union[k], box[k]);
					union[k + 3] = Math.max(union[k + 3], box[k + 3]);
				}
			}
		}
		return union;
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(shipId);
		buf.writeVarInt(version);
		buf.writeVarInt(wheels.size());
		for (Wheel wheel : wheels) {
			WheelParams p = wheel.params();
			buf.writeLong(wheel.pos().asLong());
			buf.writeByte(wheel.size().ordinal());
			buf.writeByte(wheel.mount().get3DDataValue());
			buf.writeByte((wheel.physical() ? PHYSICAL : 0) | (wheel.working() ? WORKING : 0));
			buf.writeByte(p.strengthPct());
			buf.writeByte(p.dampingPct());
			buf.writeByte(p.frictionPct());
			buf.writeByte(p.powerPct());
			buf.writeByte((p.invertPropulsion() ? FLAG_INVERT_PROPULSION : 0) | (p.invertSteering() ? FLAG_INVERT_STEERING : 0)
				| (p.propulsion() ? FLAG_PROPULSION : 0) | (p.steering() ? FLAG_STEERING : 0) | (p.brake() ? FLAG_BRAKE : 0)
				| (p.handbrake() ? FLAG_HANDBRAKE : 0));
			buf.writeByte(p.propulsionOverridePct());
			buf.writeByte(p.steeringOverridePct());
			buf.writeDouble(p.height());
			buf.writeDouble(p.travel());
			buf.writeDouble(p.maxSpeed());
			buf.writeDouble(p.maxSteerDeg());
		}
	}

	private static ShipWheelsPayload read(RegistryFriendlyByteBuf buf) {
		int shipId = buf.readVarInt();
		int version = buf.readVarInt();
		int count = buf.readVarInt();
		if (count < 0 || count > MAX_WHEELS) {
			// Paquet hors des bornes : lu jusqu'au bout (le décodage exige un tampon vidé), puis ignoré.
			buf.skipBytes(buf.readableBytes());
			return new ShipWheelsPayload(shipId, version, List.of(), false);
		}
		boolean valid = true;
		List<Wheel> wheels = new ArrayList<>();
		for (int i = 0; i < count; i++) {
			BlockPos pos = BlockPos.of(buf.readLong());
			int sizeIndex = buf.readUnsignedByte();
			int mountIndex = buf.readUnsignedByte();
			int flags = buf.readUnsignedByte();
			int strength = buf.readByte();
			int damping = buf.readByte();
			int friction = buf.readByte();
			int power = buf.readByte();
			int paramFlags = buf.readUnsignedByte();
			int propulsionOverride = buf.readByte();
			int steeringOverride = buf.readByte();
			double height = buf.readDouble();
			double travel = buf.readDouble();
			double maxSpeed = buf.readDouble();
			double maxSteer = buf.readDouble();
			if (sizeIndex >= WheelSize.values().length || mountIndex >= 6 || Direction.from3DDataValue(mountIndex).getAxis().isVertical()) {
				valid = false;
				continue;
			}
			WheelSize size = WheelSize.values()[sizeIndex];
			WheelParams params = new WheelParams(strength, damping, height, travel, friction, power, maxSpeed, maxSteer,
				(paramFlags & FLAG_INVERT_PROPULSION) != 0, (paramFlags & FLAG_INVERT_STEERING) != 0, (paramFlags & FLAG_PROPULSION) != 0,
				(paramFlags & FLAG_STEERING) != 0, (paramFlags & FLAG_BRAKE) != 0, (paramFlags & FLAG_HANDBRAKE) != 0, propulsionOverride,
				steeringOverride).sanitized(size);
			wheels.add(new Wheel(pos, size, Direction.from3DDataValue(mountIndex), (flags & PHYSICAL) != 0, (flags & WORKING) != 0, params));
		}
		return new ShipWheelsPayload(shipId, version, valid ? wheels : List.of(), valid);
	}

	@Override
	public Type<ShipWheelsPayload> type() {
		return TYPE;
	}
}
