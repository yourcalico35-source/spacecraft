package com.spacecraft.survival;

import com.mojang.serialization.Codec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;

/**
 * Instantané de la combinaison d'un joueur (attachement Fabric {@code spacecraft:suit}) : persistant, synchronisé à son
 * seul propriétaire, non copié à la mort (on réapparaît avec une combinaison pleine). La valeur exacte vit côté serveur
 * dans {@link SuitRuntime} ; l'instantané en est une copie quantifiée, écrite au plus tous les 10 ticks ou à chaque
 * changement d'état (Fabric ne synchronise que si la valeur change).
 *
 * @param energy   batterie de la combinaison, fraction dans [0, 1]
 * @param oxygen   oxygène (L)
 * @param hydrogen hydrogène du jetpack (L)
 * @param toggles  bascules persistées : {@link #HELMET_CLOSED}, {@link #JETPACK_ON}, {@link #DAMPENERS_ON}
 * @param status   état calculé par le serveur, non persisté : {@link #BREATHABLE}, {@link #ASPHYXIA}…
 * @param ackSeq   dernière séquence de bascule appliquée par le serveur ({@code SuitControlPayload}), non persistée
 */
public record SuitState(float energy, float oxygen, float hydrogen, byte toggles, byte status, int ackSeq) {
	public static final byte HELMET_CLOSED = 1;
	public static final byte JETPACK_ON = 2;
	public static final byte DAMPENERS_ON = 4;
	public static final byte TOGGLE_MASK = HELMET_CLOSED | JETPACK_ON | DAMPENERS_ON;

	public static final byte BREATHABLE = 1;
	public static final byte ASPHYXIA = 2;
	public static final byte JET_STARVED = 4;
	public static final byte IN_COCKPIT = 8;
	public static final byte TREATED = 16;

	/** Disque : jauges et bascules seulement. */
	public static final Codec<SuitState> CODEC = RecordCodecBuilder.create(instance -> instance.group(
		Codec.FLOAT.fieldOf("energy").forGetter(SuitState::energy),
		Codec.FLOAT.fieldOf("oxygen").forGetter(SuitState::oxygen),
		Codec.FLOAT.fieldOf("hydrogen").forGetter(SuitState::hydrogen),
		Codec.BYTE.fieldOf("toggles").forGetter(SuitState::toggles)
	).apply(instance, (energy, oxygen, hydrogen, toggles) -> new SuitState(energy, oxygen, hydrogen, (byte) (toggles & TOGGLE_MASK), (byte) 0, 0)));

	/** Réseau : tout, état et acquittement compris. */
	public static final StreamCodec<RegistryFriendlyByteBuf, SuitState> STREAM_CODEC = StreamCodec.composite(
		ByteBufCodecs.FLOAT, SuitState::energy,
		ByteBufCodecs.FLOAT, SuitState::oxygen,
		ByteBufCodecs.FLOAT, SuitState::hydrogen,
		ByteBufCodecs.BYTE, SuitState::toggles,
		ByteBufCodecs.BYTE, SuitState::status,
		ByteBufCodecs.VAR_INT, SuitState::ackSeq,
		SuitState::new);

	/** Combinaison pleine, amortisseurs actifs, casque ouvert, jetpack coupé (arrivée, réapparition). */
	public static SuitState full() {
		return new SuitState(1.0F, (float) SuitSettings.oxygenCapacity, (float) SuitSettings.hydrogenCapacity, DAMPENERS_ON, (byte) 0, 0);
	}

	public boolean has(byte toggle) {
		return (toggles & toggle) != 0;
	}

	public boolean hasStatus(byte flag) {
		return (status & flag) != 0;
	}

	public double oxygenFraction() {
		return SuitSettings.oxygenCapacity > 0 ? oxygen / SuitSettings.oxygenCapacity : 0.0;
	}

	public double hydrogenFraction() {
		return SuitSettings.hydrogenCapacity > 0 ? hydrogen / SuitSettings.hydrogenCapacity : 0.0;
	}
}
