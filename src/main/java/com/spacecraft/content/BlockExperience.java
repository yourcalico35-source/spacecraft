package com.spacecraft.content;

import java.util.Optional;
import java.util.function.BooleanSupplier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.EnchantedItemInUse;
import net.minecraft.world.item.enchantment.EnchantmentEffectComponents;
import net.minecraft.world.item.enchantment.EnchantmentHelper;

/**
 * Expérience des blocs cassés par une machine ou une arme (demande du joueur du 2026-10-28 : « les minerais Space Engineers
 * donnent de l'XP quand on les mine »). La pioche et la foreuse à main gardent le chemin vanilla (orbes au bloc,
 * {@code Block#popExperience}) ; ici :
 * <ul>
 *   <li>{@link #capture} : exécute une casse en retenant l'expérience que les blocs auraient lâchée en orbes (crochet C14,
 *       {@code BlockMixin} sur {@code Block#popExperience}) : aucune orbe n'apparaît, le total est rendu. La foreuse de vaisseau
 *       le remet à son pilote ou en orbes regroupées ;</li>
 *   <li>{@link #withoutExperience} : de même, en jetant l'expérience (blocs détruits par les armes : aucune expérience, comme
 *       une explosion sans joueur) ;</li>
 *   <li>{@link #give} : expérience remise directement à un joueur, comme s'il avait ramassé les orbes : Raccommodage d'abord
 *       (même calcul que {@code ExperienceOrb#repairPlayerItems}), le reste en points.</li>
 * </ul>
 * La règle {@code block_drops}, vérifiée par vanilla dans {@code popExperience} (court-circuité pendant une capture), est à la
 * charge de qui remet l'expérience capturée. Thread du serveur ; captures emboîtables (une capture intérieure garde la sienne).
 */
public final class BlockExperience {
	/** Capture en cours du thread : profondeur et total retenu. */
	private static final class Sink {
		int depth;
		int total;
	}

	private static final ThreadLocal<Sink> SINK = ThreadLocal.withInitial(Sink::new);

	private BlockExperience() {
	}

	/** Exécute {@code breaking} sans orbe d'expérience ; renvoie l'expérience que ses casses auraient lâchée (points). */
	public static int capture(Runnable breaking) {
		Sink sink = SINK.get();
		int before = sink.total;
		int captured;
		sink.depth++;
		try {
			breaking.run();
		} finally {
			sink.depth--;
			captured = sink.total - before;
			sink.total = before;
		}
		return captured;
	}

	/** Exécute {@code breaking} en jetant l'expérience de ses casses ; renvoie son résultat. */
	public static boolean withoutExperience(BooleanSupplier breaking) {
		boolean[] result = new boolean[1];
		capture(() -> result[0] = breaking.getAsBoolean());
		return result[0];
	}

	/**
	 * Crochet C14 ({@code Block#popExperience}, en tête) : vrai si une capture est en cours sur ce thread, qui retient alors
	 * {@code amount} (l'orbe n'est pas créée).
	 */
	public static boolean intercept(int amount) {
		Sink sink = SINK.get();
		if (sink.depth == 0) {
			return false;
		}
		sink.total += amount;
		return true;
	}

	/**
	 * Remet {@code amount} points à {@code player} comme des orbes ramassées : un objet porté et abîmé avec Raccommodage (tiré au
	 * hasard, comme vanilla) est réparé d'abord, le reste va à la jauge.
	 */
	public static void give(ServerPlayer player, int amount) {
		int remaining = amount;
		while (remaining > 0) {
			Optional<EnchantedItemInUse> selected = EnchantmentHelper.getRandomItemWith(EnchantmentEffectComponents.REPAIR_WITH_XP, player,
				ItemStack::isDamaged);
			if (selected.isEmpty()) {
				player.giveExperiencePoints(remaining);
				return;
			}
			ItemStack stack = selected.get().itemStack();
			int durability = EnchantmentHelper.modifyDurabilityToRepairFromXp(player.level(), stack, remaining);
			int repair = Math.min(durability, stack.getDamageValue());
			stack.setDamageValue(stack.getDamageValue() - repair);
			if (repair <= 0 || durability <= 0) {
				// Vanilla : l'orbe est alors absorbée sans reste.
				return;
			}
			remaining -= repair * remaining / durability;
		}
	}
}
