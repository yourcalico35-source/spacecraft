package com.spacecraft.network.payload;

import com.spacecraft.SpaceCraft;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Serveur vers un joueur assis à un poste de pilotage, quelques fois par seconde : données du HUD que le client ne
 * connaît pas (amortisseurs, poussée, énergie, masse, gravité). Vitesse et altitude viennent de la pose interpolée.
 *
 * @param controlling     le joueur est le pilote aux commandes (et pas un simple occupant d'un autre poste)
 * @param thrust          plus forte sollicitation d'un groupe de propulseurs, dans [0, 1]
 * @param powerFactor     fraction de la propulsion effectivement alimentée, dans [0, 1] ; {@link #HIDDEN} pour un étranger
 * @param storedMWh       énergie stockée dans les batteries du vaisseau ; {@link #HIDDEN} pour un étranger
 * @param capacityMWh     capacité des batteries ; {@link #HIDDEN} pour un étranger
 * @param massKg          masse du vaisseau
 * @param gravity         gravité naturelle appliquée au vaisseau (m/s²)
 * @param oxygenFraction  remplissage des réservoirs d'oxygène du vaisseau, −1 s'il n'en a pas
 * @param hydrogenFraction remplissage des réservoirs d'hydrogène du vaisseau, −1 s'il n'en a pas
 * @param orbitState      état orbital (P6b, ordinal de {@code OrbitState}) : approche, attente de la destination…
 * @param transitKind     genre du passage approché ou attendu (P6c, {@code TransitPlan.Kind#networkId}) : 0 sans passage,
 *                        sinon rentrée, montée, tranche au-dessus, tranche au-dessous (libellés « Orbite » et « Tranche »)
 * @param dockState       amarrage (P8, drapeaux {@link #CONNECTOR_READY}…, posé au lot 0, rempli par les lots B et C) ; 0 :
 *                        rien
 * @param tools           outils de vaisseau (P9, lot 3) : par outil, présent, actif, bloqué ({@code ShipTools.Summary}) ; 0 : aucun
 * @param cargoFill       remplissage des cargos du vaisseau quand il a des outils, dans [0, 1] ; −1 sinon
 * @param weapons         armes du vaisseau (P9, lot 4) : état d'ensemble ({@code WeaponService.Summary}) ; 0 : aucune
 * @param weaponRounds    coups disponibles dans les armes (charges et emplacements, sans les cargos)
 * @param handbrake       frein à main des roues serré (WHEELS_DESIGN, lot R2 ; affiché au lot R3)
 * @param wheelsTouching  roues au sol au dernier tick simulé (0 à 64)
 * @param wheelCount      roues physiques du corps (0 : véhicule sans roue)
 * @param wheelPowerKW    puissance de propulsion des roues au dernier tick simulé (kW)
 */
public record PilotStatusPayload(int shipId, boolean controlling, boolean dampeners, float thrust, float powerFactor,
		double storedMWh, double capacityMWh, double massKg, float gravity, float oxygenFraction, float hydrogenFraction, byte orbitState,
		byte transitKind, byte dockState, short tools, float cargoFill, byte weapons, int weaponRounds, boolean handbrake, byte wheelsTouching,
		byte wheelCount, float wheelPowerKW)
		implements CustomPacketPayload {
	/** Sans roues (signature d'avant WHEELS_DESIGN, lot R2). */
	public PilotStatusPayload(int shipId, boolean controlling, boolean dampeners, float thrust, float powerFactor, double storedMWh,
		double capacityMWh, double massKg, float gravity, float oxygenFraction, float hydrogenFraction, byte orbitState, byte transitKind,
		byte dockState, short tools, float cargoFill, byte weapons, int weaponRounds) {
		this(shipId, controlling, dampeners, thrust, powerFactor, storedMWh, capacityMWh, massKg, gravity, oxygenFraction, hydrogenFraction,
			orbitState, transitKind, dockState, tools, cargoFill, weapons, weaponRounds, false, (byte) 0, (byte) 0, 0.0F);
	}

	/** Sans genre de passage (signature de P9, lot 4). */
	public PilotStatusPayload(int shipId, boolean controlling, boolean dampeners, float thrust, float powerFactor, double storedMWh,
		double capacityMWh, double massKg, float gravity, float oxygenFraction, float hydrogenFraction, byte orbitState, byte dockState,
		short tools, float cargoFill, byte weapons, int weaponRounds) {
		this(shipId, controlling, dampeners, thrust, powerFactor, storedMWh, capacityMWh, massKg, gravity, oxygenFraction, hydrogenFraction,
			orbitState, (byte) 0, dockState, tools, cargoFill, weapons, weaponRounds);
	}

	/** Sans armes (signature du lot 3). */
	public PilotStatusPayload(int shipId, boolean controlling, boolean dampeners, float thrust, float powerFactor, double storedMWh,
		double capacityMWh, double massKg, float gravity, float oxygenFraction, float hydrogenFraction, byte orbitState, byte dockState,
		short tools, float cargoFill) {
		this(shipId, controlling, dampeners, thrust, powerFactor, storedMWh, capacityMWh, massKg, gravity, oxygenFraction, hydrogenFraction,
			orbitState, (byte) 0, dockState, tools, cargoFill, (byte) 0, 0);
	}

	/** Sans outils de vaisseau (signature d'avant P9). */
	public PilotStatusPayload(int shipId, boolean controlling, boolean dampeners, float thrust, float powerFactor, double storedMWh,
		double capacityMWh, double massKg, float gravity, float oxygenFraction, float hydrogenFraction, byte orbitState, byte dockState) {
		this(shipId, controlling, dampeners, thrust, powerFactor, storedMWh, capacityMWh, massKg, gravity, oxygenFraction, hydrogenFraction,
			orbitState, (byte) 0, dockState, (short) 0, -1.0F, (byte) 0, 0);
	}

	/** Valeur non dite à un occupant sans accès au contenu du vaisseau (passager étranger, docs/OWNERSHIP.md §2.2). */
	public static final int HIDDEN = -1;

	public static final Type<PilotStatusPayload> TYPE = new Type<>(SpaceCraft.id("pilot_status"));
	public static final StreamCodec<RegistryFriendlyByteBuf, PilotStatusPayload> CODEC = CustomPacketPayload.codec(
		PilotStatusPayload::write, PilotStatusPayload::read);

	/** Drapeaux de {@code dockState} (HUD d'amarrage, P8) : connecteur prêt ou verrouillé (lot B). */
	public static final int CONNECTOR_READY = 1;
	public static final int CONNECTOR_LOCKED = 1 << 1;
	/** Train d'atterrissage ou plaque magnétique prêt ou verrouillé sur un autre vaisseau (lot B). */
	public static final int GEAR_READY = 1 << 2;
	public static final int GEAR_LOCKED = 1 << 3;
	/** Bloc de fusion en cours d'alignement (lot C). */
	public static final int MERGE_ALIGNING = 1 << 4;
	/** Membre passif d'un groupe : un autre vaisseau du groupe a les commandes (lot B). */
	public static final int CONTROLLED_BY_OTHER = 1 << 5;

	/** Le bilan électrique est caché à cet occupant ({@link #HIDDEN}). */
	public boolean powerHidden() {
		return capacityMWh < 0.0;
	}

	public boolean hasDockFlag(int flag) {
		return (dockState & flag) != 0;
	}

	private void write(RegistryFriendlyByteBuf buf) {
		buf.writeVarInt(shipId);
		buf.writeBoolean(controlling);
		buf.writeBoolean(dampeners);
		buf.writeFloat(thrust);
		buf.writeFloat(powerFactor);
		buf.writeDouble(storedMWh);
		buf.writeDouble(capacityMWh);
		buf.writeDouble(massKg);
		buf.writeFloat(gravity);
		buf.writeFloat(oxygenFraction);
		buf.writeFloat(hydrogenFraction);
		// Ajouté après les champs de P5 (o2, h2).
		buf.writeByte(orbitState);
		// Ajouté après l'état orbital (P6c, étape 6) : genre du passage.
		buf.writeByte(transitKind);
		// Ajouté après l'état orbital (P8).
		buf.writeByte(dockState);
		// Ajouté après l'amarrage (P9, lot 3) : outils de vaisseau.
		buf.writeShort(tools);
		buf.writeFloat(cargoFill);
		// Ajouté après les outils (P9, lot 4) : armes.
		buf.writeByte(weapons);
		buf.writeVarInt(Math.max(0, weaponRounds));
		// Ajouté après les armes (WHEELS_DESIGN, lot R2) : roues.
		buf.writeBoolean(handbrake);
		buf.writeByte(wheelsTouching);
		buf.writeByte(wheelCount);
		buf.writeFloat(wheelPowerKW);
	}

	private static PilotStatusPayload read(RegistryFriendlyByteBuf buf) {
		return new PilotStatusPayload(buf.readVarInt(), buf.readBoolean(), buf.readBoolean(), buf.readFloat(), buf.readFloat(),
			buf.readDouble(), buf.readDouble(), buf.readDouble(), buf.readFloat(), buf.readFloat(), buf.readFloat(), buf.readByte(),
			buf.readByte(), buf.readByte(), buf.readShort(), buf.readFloat(), buf.readByte(), buf.readVarInt(), buf.readBoolean(), buf.readByte(),
			buf.readByte(), buf.readFloat());
	}

	@Override
	public Type<PilotStatusPayload> type() {
		return TYPE;
	}
}
