package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.ship.control.FlightModel;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import org.joml.Matrix3d;
import org.joml.Vector3d;

/**
 * Serveur vers le seul pilote aux commandes (P8_DESIGN §8.1 et §10, lot E) : modèle de vol du vaisseau ({@link FlightModel})
 * au tick serveur {@code tick}, pour la prédiction côté client. Envoyé à chaque changement notable (drapeaux, poste, masse,
 * plus de 1 % de poussée ou de couple) et au moins tous les 10 ticks, tant que le pilote numérote ses entrées.
 *
 * <p>Fil : {@code varint shipId}, {@code varLong tick}, 6 poussées, couple, masse, inertie (9 termes, colonne par colonne),
 * centre de masse (3), en double (parité à 1e-9 : écart au §10, qui prévoyait des float), puis {@code byte orientation} (repère
 * du poste, {@link ShapeOrientation#ordinal()}, 0..23 : COCKPIT_L_DESIGN §4.3) et {@code byte flags}. Un modèle illisible (poste
 * hors de 0..23, valeurs non finies ou négatives) est rejeté par le client ({@link #valid()}) : prédiction coupée.
 *
 * <p>Roues (WHEELS_DESIGN, lot R3) : avec le drapeau {@link FlightModel#WHEELED}, suivent {@code double wheelPower} (facteur
 * d'énergie de leur propulsion) et {@code varint wheelVersion} (version du jeu de roues) ; rien de plus sans roue.
 */
public record ShipFlightModelPayload(int shipId, long tick, FlightModel model, boolean orientationValid) implements CustomPacketPayload {
	public static final Type<ShipFlightModelPayload> TYPE = new Type<>(SpaceCraft.id("ship_flight_model"));
	/** Orientations de poste valides sur le fil : ordinaux 0..23 de {@link ShapeOrientation}. */
	static final int ORIENTATIONS = ShapeOrientation.values().length;
	public static final StreamCodec<RegistryFriendlyByteBuf, ShipFlightModelPayload> CODEC = CustomPacketPayload.codec(
		ShipFlightModelPayload::write, ShipFlightModelPayload::read);

	public ShipFlightModelPayload(int shipId, long tick, FlightModel model) {
		this(shipId, tick, model, true);
	}

	/** Modèle utilisable : poste valide, valeurs finies, masse positive. */
	public boolean valid() {
		return orientationValid && model.isValid();
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(shipId);
		buf.writeVarLong(tick);
		for (double thrust : model.maxThrust()) {
			buf.writeDouble(thrust);
		}
		buf.writeDouble(model.maxTorque());
		buf.writeDouble(model.mass());
		for (int column = 0; column < 3; column++) {
			for (int row = 0; row < 3; row++) {
				buf.writeDouble(model.inertia().get(column, row));
			}
		}
		buf.writeDouble(model.centerOfMass().x());
		buf.writeDouble(model.centerOfMass().y());
		buf.writeDouble(model.centerOfMass().z());
		buf.writeByte(model.orientation().ordinal());
		buf.writeByte(model.flags());
		if (model.has(FlightModel.WHEELED)) {
			buf.writeDouble(model.wheelPower());
			buf.writeVarInt(model.wheelVersion());
		}
	}

	private static ShipFlightModelPayload read(RegistryFriendlyByteBuf buf) {
		int shipId = buf.readVarInt();
		long tick = buf.readVarLong();
		double[] thrust = new double[6];
		for (int i = 0; i < 6; i++) {
			thrust[i] = buf.readDouble();
		}
		double torque = buf.readDouble();
		double mass = buf.readDouble();
		Matrix3d inertia = new Matrix3d();
		for (int column = 0; column < 3; column++) {
			for (int row = 0; row < 3; row++) {
				inertia.set(column, row, buf.readDouble());
			}
		}
		Vector3d center = new Vector3d(buf.readDouble(), buf.readDouble(), buf.readDouble());
		int orientation = buf.readUnsignedByte();
		int flags = buf.readUnsignedByte();
		double wheelPower = 0.0;
		int wheelVersion = 0;
		if ((flags & FlightModel.WHEELED) != 0) {
			wheelPower = buf.readDouble();
			wheelVersion = buf.readVarInt();
		}
		boolean orientationValid = orientation < ORIENTATIONS;
		return new ShipFlightModelPayload(shipId, tick, new FlightModel(thrust, torque, mass, inertia, center,
			ShapeOrientation.byOrdinal(orientationValid ? orientation : 0), flags, wheelPower, wheelVersion), orientationValid);
	}

	@Override
	public Type<ShipFlightModelPayload> type() {
		return TYPE;
	}
}
