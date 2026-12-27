package com.spacecraft.combat;

import com.spacecraft.access.AccessRules;
import com.spacecraft.content.block.Constructible;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.CollisionCraters;
import com.spacecraft.grid.construction.ConstructionRules;
import com.spacecraft.grid.construction.ConstructionService;
import com.spacecraft.grid.construction.ConstructionSettings;
import com.spacecraft.grid.construction.ExplosionDamage;
import com.spacecraft.grid.construction.GridDamage;
import com.spacecraft.grid.construction.MultiCellBlock;
import com.spacecraft.logic.GridAgent;
import com.spacecraft.shield.ShieldGuard;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipManager;
import com.spacecraft.ship.ShipOwnership;
import com.spacecraft.ship.interact.ShipProtection;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.storage.ShipBlockStorage;
import it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.ServerExplosion;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.structure.BoundingBox;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Explosions vanilla sur les blocs de vaisseau (P9_DESIGN §8.6, crochet C5 : {@code ServerExplosionMixin}, fin de
 * {@code ServerExplosion#explode}). Un vaisseau ignore les explosions vanilla ({@code ShipEntity#ignoreExplosion}) : sans ce
 * crochet, une TNT ou un creeper n'abîmerait aucun de ses blocs. Chaque bloc constructible du vaisseau à moins de
 * {@link ExplosionDamage#reach} du centre perd {@link ExplosionDamage#points} points d'intégrité ; une destruction rend une
 * récupération partielle ({@link ConstructionSettings#explosionSalvageRatio}) et déclenche la scission P8.
 * <ul>
 *   <li>Garde, de la moins à la plus coûteuse : explosion d'un missile en cours (déjà comptée), explosion sans effet sur les
 *       blocs ({@code KEEP}, déclenchement seul), niveau sans vaisseau, aucun vaisseau dans la sphère.</li>
 *   <li>Protections : les zones protégées (mods de protection, point d'apparition, bordure, mode aventure) sont consultées à
 *       la position monde de chaque bloc, avec le responsable de l'explosion (joueur qui a allumé la TNT) ; sans joueur (TNT de
 *       distributeur, creeper, cristal, lit), avec l'agent du responsable naturel, le faux joueur par défaut de Fabric (audit de
 *       sécurité du 2026-12-05, 4.H2 : avant, bordure et point d'apparition seulement), que les mods de protection courants
 *       refusent : un vaisseau dans une zone revendiquée n'est pas abîmé par une explosion sans auteur joueur. La
 *       protection par propriétaire ne protège plus contre la destruction (docs/OWNERSHIP.md : casser oui, fouiller non) : un
 *       vaisseau protégé est abîmé comme un autre, sauf règle de jeu {@code spacecraft:break_others_property} fausse (alors seulement
 *       par une explosion d'un joueur qui peut le modifier, comme avant).</li>
 *   <li>Réacteur allumé chargé d'uranium qui cède (docs/REACTOR_EXPLOSION_DESIGN.md §E) : il explose à son tour
 *       ({@link BlastJobs}), ce vaisseau toujours abîmé ; responsable, le joueur de l'explosion ou le propriétaire du vaisseau.
 *       Réservoirs et lance-missiles touchés par une explosion vanilla : pas d'explosion, comme avant.</li>
 * </ul>
 */
public final class ShipExplosions {
	private ShipExplosions() {
	}

	/** Fin d'une explosion vanilla : dégâts d'intégrité aux blocs des vaisseaux recoupés. */
	public static void afterExplosion(ServerExplosion explosion) {
		// Explosion d'un missile (déjà comptée) ou cratère d'un crash (le vaisseau a déjà ses dégâts de choc).
		if (WeaponExplosions.inProgress() || CollisionCraters.inProgress()) {
			return;
		}
		Explosion.BlockInteraction interaction = explosion.getBlockInteraction();
		if (interaction == Explosion.BlockInteraction.KEEP || interaction == Explosion.BlockInteraction.TRIGGER_BLOCK) {
			return;
		}
		ServerLevel level = explosion.level();
		ShipManager manager = ShipManager.get(level);
		if (manager.size() == 0) {
			return;
		}
		Vec3 center = explosion.center();
		double reach = ExplosionDamage.reach(explosion.radius());
		AABB box = new AABB(center, center).inflate(reach);
		if (!manager.anyIntersecting(box)) {
			return;
		}
		ServerPlayer responsible = explosion.getIndirectSourceEntity() instanceof ServerPlayer player ? player : null;
		// Audit 4.H2 : sans joueur, les protections du monde sont consultées au nom du responsable naturel (Shooter#natural), le faux
		// joueur par défaut de Fabric. Multijoueur seulement : en solo, bordure et point d'apparition, comme avant l'audit.
		ServerPlayer agent = responsible != null ? responsible
			: GridAgent.ownerRequired(level.getServer()) ? FakePlayer.get(level) : null;
		for (ShipEntity ship : List.copyOf(manager.intersecting(box))) {
			if (!ship.isUnreadable() && !protectedFrom(level, ship, responsible)) {
				damageShip(level, explosion, ship, center, explosion.radius(), reach, agent);
			}
		}
	}

	/**
	 * Serveur coopératif (règle {@code spacecraft:break_others_property} fausse) : comme avant, un vaisseau protégé n'est abîmé que
	 * si le responsable de l'explosion peut le modifier. Règle vraie (défaut) : jamais protégé. Sert aussi aux explosions des
	 * réacteurs ({@link BlastJobs}).
	 */
	static boolean protectedFrom(ServerLevel level, ShipEntity ship, @Nullable ServerPlayer responsible) {
		if (AccessRules.breakingOthersAllowed(level) || ship.owner() == null || !ShipOwnership.protectionActive(level.getServer())) {
			return false;
		}
		return responsible == null || !ShipOwnership.mayModify(responsible, ship);
	}

	private static void damageShip(ServerLevel level, Explosion explosion, ShipEntity ship, Vec3 center, double radius, double reach,
		@Nullable ServerPlayer agent) {
		GridContext context = ship.gridContext();
		ShipBlockStorage storage = ship.getStorage();
		BoundingBox bounds = storage.bounds();
		if (context == null || bounds == null) {
			return;
		}
		ShipTransform pose = ship.getTransform();
		Vec3 local = pose.toLocal(center);
		List<BlockPos> targets = new ArrayList<>();
		List<Float> amounts = new ArrayList<>();
		for (int x = Math.max(bounds.minX(), Mth.floor(local.x - reach)); x <= Math.min(bounds.maxX(), Mth.floor(local.x + reach)); x++) {
			for (int y = Math.max(bounds.minY(), Mth.floor(local.y - reach)); y <= Math.min(bounds.maxY(), Mth.floor(local.y + reach)); y++) {
				for (int z = Math.max(bounds.minZ(), Mth.floor(local.z - reach)); z <= Math.min(bounds.maxZ(), Mth.floor(local.z + reach)); z++) {
					BlockState state = storage.getBlockState(x, y, z);
					if (state.isAir() || !Constructible.is(state)) {
						continue;
					}
					float amount = ExplosionDamage.points(local.distanceTo(new Vec3(x + 0.5, y + 0.5, z + 0.5)), radius);
					if (amount > 0.0F) {
						targets.add(new BlockPos(x, y, z));
						amounts.add(amount);
					}
				}
			}
		}
		// Porte de 2 blocs : touchée une fois, par sa case la plus proche (P7_DESIGN §9.6).
		MultiCellBlock.mergeByOwner(targets, amounts, storage::getBlockState);
		Long2BooleanOpenHashMap claims = new Long2BooleanOpenHashMap();
		// Réacteur armé qui cède (docs/REACTOR_EXPLOSION_DESIGN.md §E) : il explose, ce vaisseau (son porteur) toujours abîmé ; une
		// chaîne par explosion vanilla, responsable le joueur de l'explosion (TNT allumée) ou le responsable naturel, jamais le
		// propriétaire du vaisseau. Réservoirs et lance-missiles : pas d'explosion, comme avant.
		Supplier<BlastJobs.Chain> chain = BlastJobs.explosionChain(level, explosion);
		for (int i = 0; i < targets.size(); i++) {
			BlockPos pos = targets.get(i);
			BlockPos world = ShipProtection.worldPos(ship, pos);
			boolean allowed = claims.computeIfAbsent(world.asLong(), key -> GridDamage.worldDamageAllowed(level, agent, world));
			float points = allowed ? ShieldGuard.blast(ship, null, local, amounts.get(i)) : 0.0F;
			if (points > 0.0F) {
				CrashBlasts.Blast blast = CrashBlasts.prepare(context, pos, points, chain, true);
				ConstructionRules.DamageResult result = ConstructionService.damage(context, pos, points, level.getRandom(),
					ConstructionSettings.explosionSalvageRatio);
				if (blast != null && result != null && result.destroyed()) {
					chain.get().push(blast);
				}
			}
		}
	}
}
