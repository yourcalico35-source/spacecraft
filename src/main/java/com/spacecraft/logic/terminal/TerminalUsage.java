package com.spacecraft.logic.terminal;

import java.util.List;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.world.level.block.Block;

/**
 * Énergie de la construction vue d'un terminal de grille (2026-12-22, onglet « Énergie » de K), pour les seuls blocs que le joueur
 * peut commander : bilan de chaque grille membre, consommation par grille et par type de bloc, et consommation de chaque bloc de
 * la liste. Lu par {@code UsageReader} dans le relevé de la dernière résolution du réseau ({@code PowerReading}), jamais estimé.
 *
 * <p>Tout est en watts et en wattheures entiers : la consommation d'un type est la somme exacte de celle de ses blocs, et le total
 * (calculé par l'écran, {@link EnergyTable}) la somme exacte des lignes. « Au plus » ({@code maxW}) : ce que le bloc tirerait en
 * marche à pleine charge, avec ses réglages actuels ; jamais moins que ce qu'il tire.
 *
 * @param partial la construction a trop de blocs du monde à vérifier ({@code LogicSettings#terminalPowerChecks}) : les suivants ne
 *                sont pas comptés
 * @param members bilan de chaque membre, dans l'ordre de l'en-tête ({@link TerminalHeader#members})
 * @param types   consommation par membre et par type de bloc (blocs au-delà de la liste tronquée compris)
 * @param blocks  consommation de chaque bloc de la liste qui en a une
 */
public record TerminalUsage(boolean partial, List<MemberPower> members, List<TypeUsage> types, List<BlockUsage> blocks) {
	public static final TerminalUsage EMPTY = new TerminalUsage(false, List.of(), List.of(), List.of());

	/**
	 * Bilan d'un membre : production du moment et disponible (soleil, combustible), recharge et décharge des batteries, stock et
	 * capacité, recharge des combinaisons aux postes de pilotage (du moment et au plus ; seul consommateur qui n'est pas un bloc).
	 */
	public record MemberPower(long producedW, long availableW, long chargeW, long dischargeW, long storedWh, long capacityWh, long suitsW,
		long suitsMaxW) {
		public static final MemberPower NONE = new MemberPower(0, 0, 0, 0, 0, 0, 0, 0);

		public MemberPower {
			producedW = Math.max(0, producedW);
			availableW = Math.max(producedW, availableW);
			chargeW = Math.max(0, chargeW);
			dischargeW = Math.max(0, dischargeW);
			storedWh = Math.max(0, storedWh);
			capacityWh = Math.max(0, capacityWh);
			suitsW = Math.max(0, suitsW);
			suitsMaxW = Math.max(suitsW, suitsMaxW);
		}

		public static final StreamCodec<RegistryFriendlyByteBuf, MemberPower> STREAM_CODEC = StreamCodec.composite(
			ByteBufCodecs.VAR_LONG, MemberPower::producedW,
			ByteBufCodecs.VAR_LONG, MemberPower::availableW,
			ByteBufCodecs.VAR_LONG, MemberPower::chargeW,
			ByteBufCodecs.VAR_LONG, MemberPower::dischargeW,
			ByteBufCodecs.VAR_LONG, MemberPower::storedWh,
			ByteBufCodecs.VAR_LONG, MemberPower::capacityWh,
			ByteBufCodecs.VAR_LONG, MemberPower::suitsW,
			ByteBufCodecs.VAR_LONG, MemberPower::suitsMaxW,
			MemberPower::new);
	}

	/** Blocs d'un même type sur un membre : leur nombre, combien tirent de l'énergie, puissance du moment et au plus. */
	public record TypeUsage(int member, Block block, int count, int active, long nowW, long maxW) {
		public TypeUsage {
			nowW = Math.max(0, nowW);
			maxW = Math.max(nowW, maxW);
		}

		public static final StreamCodec<RegistryFriendlyByteBuf, TypeUsage> STREAM_CODEC = StreamCodec.composite(
			ByteBufCodecs.VAR_INT, TypeUsage::member,
			ByteBufCodecs.registry(Registries.BLOCK), TypeUsage::block,
			ByteBufCodecs.VAR_INT, TypeUsage::count,
			ByteBufCodecs.VAR_INT, TypeUsage::active,
			ByteBufCodecs.VAR_LONG, TypeUsage::nowW,
			ByteBufCodecs.VAR_LONG, TypeUsage::maxW,
			TypeUsage::new);
	}

	/** Un bloc : son identifiant ({@link TerminalEntry#blockId}), sa puissance du moment et au plus. */
	public record BlockUsage(long blockId, long nowW, long maxW) {
		public BlockUsage {
			nowW = Math.max(0, nowW);
			maxW = Math.max(nowW, maxW);
		}

		public static final StreamCodec<RegistryFriendlyByteBuf, BlockUsage> STREAM_CODEC = StreamCodec.composite(
			ByteBufCodecs.LONG, BlockUsage::blockId,
			ByteBufCodecs.VAR_LONG, BlockUsage::nowW,
			ByteBufCodecs.VAR_LONG, BlockUsage::maxW,
			BlockUsage::new);
	}

	public TerminalUsage {
		members = List.copyOf(members);
		types = List.copyOf(types);
		blocks = List.copyOf(blocks);
	}
}
