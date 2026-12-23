package com.spacecraft.content.item;

import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.LevelEvent;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Animation de minage des foreuses (retour du joueur du 2026-10-28 : « les blocs cassés avec la foreuse n'ont pas l'animation
 * de minage »), commune à la foreuse à main ({@link HandDrill}) et aux foreuses de vaisseau ({@code ShipDrill}), sur le modèle
 * du minage vanilla et des fissures des armes ({@code VanillaBlockDamage}). Blocs du monde seulement : aucune foreuse ne touche
 * un bloc de vaisseau.
 * <ul>
 *   <li><b>Fissures</b> ({@link Crack}) : une par foreuse, sur le bloc en cours de forage, étape {@code ⌊10 × fait / dureté⌋}
 *       (0 à 9) envoyée quand elle change par le paquet vanilla {@code destroyBlockProgress} (joueurs à moins de 32 blocs,
 *       foreur compris : son client ne prédit rien). L'identifiant est stable pour la foreuse (à main : pendant le forage) et
 *       négatif (jamais celui d'une entité ni des armes, qui partent de −1 000 000) : la fissure passe d'elle-même au bloc
 *       suivant, elle est effacée quand le bloc casse sans suite et quand le forage s'arrête.</li>
 *   <li><b>Casse</b> ({@link Budget}) : événement vanilla 2001 (particules et son de casse du bloc, joueurs à moins de
 *       64 blocs), au plus {@link #breakEventsPerTick} par foreuse et par tick : les sons sont regroupés, les blocs suivants
 *       du même tick n'ont qu'une gerbe d'éclats sans son ({@link #burstsPerTick} au plus), au-delà rien. Plafonds par niveau
 *       et par tick ({@link #levelBreakEventsPerTick}, {@link #levelBurstsPerTick}) : une flotte de foreuses ne sature ni les
 *       sons ni les particules des clients ; la casse elle-même n'est jamais retardée.</li>
 * </ul>
 * Thread du serveur.
 */
public final class DrillEffects {
	/** Événements de casse vanilla (particules et son) par foreuse et par tick. */
	public static int breakEventsPerTick = 1;
	/** Gerbes d'éclats sans son, au-delà des événements de casse, par foreuse et par tick. */
	public static int burstsPerTick = 3;
	/** Événements de casse des foreuses par niveau et par tick (toutes foreuses confondues). */
	public static int levelBreakEventsPerTick = 6;
	/** Gerbes d'éclats des foreuses par niveau et par tick. */
	public static int levelBurstsPerTick = 24;
	/** Marge de l'étape de fissure (arrondi des sommes de débits). */
	private static final double STAGE_EPSILON = 1.0e-6;
	/** Particules d'une gerbe d'éclats (l'événement vanilla en fait 64 pour un cube). */
	static final int BURST_PARTICLES = 6;
	/** Plage des identifiants de fissure des foreuses (décroissants, négatifs ; les armes partent de −1 000 000). */
	static final int FIRST_CRACK_ID = -1_000;
	static final int LAST_CRACK_ID = -999_999;

	private static final AtomicInteger NEXT_CRACK_ID = new AtomicInteger(FIRST_CRACK_ID);
	private static final Map<ServerLevel, LevelCount> LEVELS = new WeakHashMap<>();

	/** Effets émis dans un niveau pendant son tick courant. */
	private static final class LevelCount {
		long tick = Long.MIN_VALUE;
		int events;
		int bursts;

		LevelCount reset(long now) {
			if (tick != now) {
				tick = now;
				events = 0;
				bursts = 0;
			}
			return this;
		}
	}

	private DrillEffects() {
	}

	/** Budget d'effets de casse d'une foreuse pour le tick en cours (à créer à chaque tick de forage). */
	public static Budget budget(ServerLevel level) {
		return new Budget(level);
	}

	private static LevelCount levelCount(ServerLevel level) {
		return LEVELS.computeIfAbsent(level, key -> new LevelCount()).reset(level.getGameTime());
	}

	static int allocateCrackId() {
		return NEXT_CRACK_ID.getAndUpdate(id -> id <= LAST_CRACK_ID ? FIRST_CRACK_ID : id - 1);
	}

	/**
	 * Étape de fissure ({@code 0..9}) d'un bloc de dureté {@code hardness} dont {@code done} est déjà abattu. Une marge absorbe
	 * l'arrondi des sommes de débits (0,6 + 0,6 sur la pierre, 1,5 : 0,799… → étape 8, pas 7).
	 */
	public static int stage(double done, double hardness) {
		if (!(hardness > 0.0)) {
			return 9;
		}
		return Math.clamp((int) (done / hardness * 10.0 + STAGE_EPSILON), 0, 9);
	}

	/**
	 * Fissure d'une foreuse : un bloc au plus, identifiant stable (attribué au premier affichage). Garde le niveau où elle a
	 * été envoyée, pour être effacée même si la foreuse a changé de niveau ou disparu.
	 */
	public static final class Crack {
		private int id;
		private @Nullable ServerLevel level;
		private @Nullable BlockPos pos;
		private int stage = -1;

		/** Montre l'avancement du forage du bloc {@code pos} (dureté {@code hardness}, {@code done} abattu). */
		public void show(ServerLevel level, BlockPos pos, double done, double hardness) {
			int next = DrillEffects.stage(done, hardness);
			if (this.level != level) {
				clear();
			}
			if (next == stage && pos.equals(this.pos)) {
				return;
			}
			if (id == 0) {
				id = allocateCrackId();
			}
			this.level = level;
			this.pos = pos.immutable();
			this.stage = next;
			// Même identifiant sur un autre bloc : le client y déplace la fissure.
			level.destroyBlockProgress(id, this.pos, next);
		}

		/** Efface la fissure affichée, s'il y en a une. */
		public void clear() {
			ServerLevel shown = level;
			BlockPos at = pos;
			level = null;
			pos = null;
			stage = -1;
			if (shown != null && at != null) {
				shown.destroyBlockProgress(id, at, -1);
			}
		}

		/** Bloc fissuré, ou null. */
		public @Nullable BlockPos pos() {
			return pos;
		}

		/** Étape affichée (−1 : aucune). */
		public int stage() {
			return stage;
		}

		/** Identifiant de fissure (0 tant qu'aucune n'a été montrée). */
		public int id() {
			return id;
		}
	}

	/** Effets de casse d'une foreuse pendant un tick, bornés (voir la classe). */
	public static final class Budget {
		private final ServerLevel level;
		private int events = breakEventsPerTick;
		private int bursts = burstsPerTick;

		private Budget(ServerLevel level) {
			this.level = level;
		}

		/** Bloc {@code state} foré en {@code pos} (déjà retiré) : événement de casse, gerbe d'éclats ou rien, selon le budget. */
		public void broken(BlockPos pos, BlockState state) {
			if (state.isAir()) {
				return;
			}
			LevelCount count = levelCount(level);
			if (events > 0 && count.events < levelBreakEventsPerTick) {
				events--;
				count.events++;
				level.levelEvent(LevelEvent.PARTICLES_DESTROY_BLOCK, pos, Block.getId(state));
				return;
			}
			if (bursts > 0 && count.bursts < levelBurstsPerTick) {
				bursts--;
				count.bursts++;
				Vec3 center = Vec3.atCenterOf(pos);
				level.sendParticles(new BlockParticleOption(ParticleTypes.BLOCK, state), center.x, center.y, center.z, BURST_PARTICLES,
					0.25, 0.25, 0.25, 0.05);
			}
		}
	}
}
