package com.spacecraft.combat;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.item.ConstructionShortcuts;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.conveyor.ConveyorNetwork;
import com.spacecraft.logic.StatusDetail;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.Configurable;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.NonNullList;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.ContainerHelper;
import net.minecraft.world.WorldlyContainer;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Socle commun des armes (P9_DESIGN §8.2) : armes fixes ({@link WeaponBlockEntity}) et tourelle ({@link TurretBlockEntity}).
 * <ul>
 *   <li><b>Munitions</b> : un emplacement (au plus {@code bufferItems} objets de la munition de l'arme), rempli toutes les
 *       {@link WeaponSettings#ammoPullInterval} ticks par le réseau de convoyeurs de la grille (cargos reliés, connecteurs
 *       verrouillés compris) ; un tir entame un objet en {@code roundsPerItem} coups ({@link Magazine}). L'emplacement n'a
 *       aucune face (ni entonnoir ni tube) ; meulée ou détruite, l'arme rend ses objets intacts, la charge entamée est perdue :
 *       aucune duplication. Sauvegardés : {@code Items} et {@code rounds}.</li>
 *   <li><b>Cadence</b> : au plus un tir toutes les {@code cooldownTicks} ticks ({@link FireCadence}).</li>
 *   <li><b>Tir</b> : jamais dans le tick de la block entity ; {@link WeaponService} fait tirer les armes « armées » en fin de
 *       tick du niveau, après la physique des vaisseaux, avec leur pose finale (la bouche est exacte même à 100 m/s).</li>
 *   <li><b>Tireur</b> ({@link #shooter}) : instantané gardé {@value #SHOOTER_TICKS} ticks (construction, propriétaire,
 *       joueur à la gâchette).</li>
 * </ul>
 * État détaillé ({@link StatusDetail}) : écran générique et terminal de grille.
 */
public abstract class AbstractWeaponBlockEntity extends SEBlockEntity implements WorldlyContainer, Configurable, StatusDetail {
	public static final String ROUNDS_KEY = "rounds";
	/** Durée de vie de l'instantané du tireur (ticks). */
	static final int SHOOTER_TICKS = 20;
	private static final int[] NO_SLOTS = new int[0];

	private NonNullList<ItemStack> ammo = NonNullList.withSize(1, ItemStack.EMPTY);
	protected final Magazine magazine;
	protected final FireCadence cadence;
	protected WeaponStatus status = WeaponStatus.OFF;
	/** Décalage par bloc des tâches périodiques (remplissage, recherche, synchronisation). */
	protected final int phase;
	private @Nullable Shooter shooter;
	private long shooterTick = Long.MIN_VALUE;
	private @Nullable UUID shooterPlayer;
	/** Coups tirés depuis la création (statistiques, tests). */
	private long shotsFired;
	/** Tick de jeu du dernier son de tir (non sauvegardé). */
	private long shotSoundTick = Long.MIN_VALUE;

	protected AbstractWeaponBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state, WeaponKind kind) {
		super(type, pos, state);
		this.magazine = new Magazine(kind.definition().roundsPerItem());
		this.cadence = new FireCadence(kind.definition().cooldownTicks());
		this.phase = Math.floorMod(Long.hashCode(pos.asLong()) * 31, 1 << 10);
	}

	public abstract WeaponKind kind();

	public BlockDefinitions.WeaponDefinition definition() {
		return kind().definition();
	}

	/** Distance parcourue au plus par un projectile de cette arme (m) : celle de sa définition (la tourelle la règle). */
	public double shotRange() {
		return definition().range();
	}

	/** Face de la bouche (arme fixe) ou de la monture (tourelle), en coordonnées de grille. */
	public Direction facing() {
		return SEBlock.facing(getBlockState());
	}

	public WeaponStatus status() {
		return status;
	}

	public long shotsFired() {
		return shotsFired;
	}

	/**
	 * Le coup qui part doit-il porter le son ? Un fichier porte deux coups ({@code SESound#GATLING}) : le premier d'une rafale, puis un sur
	 * deux. Au plus un son tous les deux coups, comme avec un compte de parité, mais une rafale ne commence jamais muette.
	 */
	boolean takeShotSound(long gameTime) {
		if (shotSoundTick <= gameTime && gameTime - shotSoundTick < 2L * definition().cooldownTicks() && shotSoundTick != Long.MIN_VALUE) {
			return false;
		}
		shotSoundTick = gameTime;
		return true;
	}

	// --- Munitions ----------------------------------------------------------------------------------------------

	/** Objets de munition dans l'emplacement. */
	public int ammoItems() {
		ItemStack stack = ammo.getFirst();
		return stack.is(kind().ammo()) ? stack.getCount() : 0;
	}

	/** Coups de la charge entamée. */
	public int loadedRounds() {
		return magazine.rounds();
	}

	/** Coups disponibles sans les cargos : charge entamée et emplacement. */
	public int availableRounds() {
		return magazine.available(ammoItems());
	}

	/**
	 * Bloc détruit qui explose (dégâts de collision, {@code CrashBlasts#consume}) : munitions de l'emplacement et charge entamée
	 * consommées par l'explosion, rien n'est lâché.
	 */
	public void consumeAmmunition() {
		ammo.set(0, ItemStack.EMPTY);
		magazine.setRounds(0);
		setChanged();
	}

	/**
	 * Place pour un tir de cette arme ({@link WeaponService#hasCapacity(ServerLevel, WeaponKind, Supplier)}). Une arme sans munitions
	 * ne tirera pas : elle ne se déclare pas concurrente pour la part du plafond (multijoueur, audit 5.B2), seul le plafond du niveau
	 * est lu.
	 */
	public boolean hasFireCapacity(ServerLevel level, Supplier<Shooter> shooter) {
		return availableRounds() > 0 ? WeaponService.hasCapacity(level, kind(), shooter) : WeaponService.hasCapacity(level, kind());
	}

	/** Un coup : entame un objet de l'emplacement si besoin ; faux sans munition. */
	protected boolean consumeRound() {
		if (!magazine.fire(this::takeAmmoItem)) {
			return false;
		}
		shotsFired++;
		setChanged();
		return true;
	}

	private boolean takeAmmoItem() {
		ItemStack stack = ammo.getFirst();
		if (stack.isEmpty() || !stack.is(kind().ammo())) {
			return false;
		}
		stack.shrink(1);
		return true;
	}

	/** Remplit l'emplacement depuis le réseau de convoyeurs (au rythme de {@link WeaponSettings#ammoPullInterval}). */
	protected void refill(GridContext context) {
		if (!isFunctional() || level == null || Math.floorMod(level.getGameTime() + phase, Math.max(1, WeaponSettings.ammoPullInterval)) != 0) {
			return;
		}
		int want = definition().bufferItems() - ammoItems();
		if (want <= 0) {
			return;
		}
		ConveyorNetwork network = context.grid().conveyorNetwork(gridPos());
		if (network != null && network.pull(stack -> stack.is(kind().ammo()), want, null, this, 0, 1) > 0) {
			setChanged();
		}
	}

	// --- Tir ------------------------------------------------------------------------------------------------------

	/**
	 * Tireur du moment : instantané refait toutes les {@value #SHOOTER_TICKS} ticks, ou quand le joueur à la gâchette change.
	 */
	public Shooter shooter(GridContext context, @Nullable ServerPlayer player) {
		long now = context.level().getGameTime();
		UUID playerId = player == null ? null : player.getUUID();
		if (shooter == null || now - shooterTick >= SHOOTER_TICKS || now < shooterTick || !Objects.equals(playerId, shooterPlayer)) {
			shooter = Shooter.of(context, this, player);
			shooterTick = now;
			shooterPlayer = playerId;
		}
		return shooter;
	}

	/** Centre du bloc, en coordonnées de grille. */
	protected Vec3 center() {
		return Vec3.atCenterOf(gridPos());
	}

	@Override
	public void setRemoved() {
		super.setRemoved();
		shooter = null;
	}

	// --- État détaillé et configuration --------------------------------------------------------------------------

	/**
	 * État affiché (écran, terminal, propriété {@code status} des programmes et de la logique) : l'arme non fonctionnelle ou
	 * arrêtée est « à l'arrêt ».
	 */
	public WeaponStatus shownStatus() {
		return isWorking() ? status : WeaponStatus.OFF;
	}

	/** Les armes peuvent-elles tirer sur ce serveur ({@link WeaponSettings#active}) ? */
	protected boolean weaponsActive() {
		return level != null && level.getServer() != null && WeaponSettings.active(level.getServer());
	}

	@Override
	public Status statusDetail() {
		WeaponStatus shown = shownStatus();
		String argument = shown == WeaponStatus.READY || shown == WeaponStatus.FIRING || shown == WeaponStatus.TRACKING
			? Integer.toString(availableRounds()) : "";
		return new Status(shown.translationKey(), argument, shown.bad());
	}

	/** État de l'écran générique (relu toutes les 10 ticks par le menu). */
	@Override
	public CompoundTag screenState() {
		Status detail = statusDetail();
		CompoundTag tag = new CompoundTag();
		tag.putString(BlockConfigService.STATUS, detail.key());
		if (!detail.argument().isEmpty()) {
			tag.putString(BlockConfigService.STATUS_ARG, detail.argument());
		}
		if (detail.bad()) {
			tag.putBoolean(BlockConfigService.STATUS_BAD, true);
		}
		return tag;
	}

	// --- Emplacement de munitions (conteneur sans face) -------------------------------------------------------------

	@Override
	public int getContainerSize() {
		return 1;
	}

	@Override
	public int getMaxStackSize() {
		return Math.max(1, definition().bufferItems());
	}

	@Override
	public boolean canPlaceItem(int slot, ItemStack stack) {
		return stack.is(kind().ammo());
	}

	@Override
	public boolean isEmpty() {
		return ammo.getFirst().isEmpty();
	}

	@Override
	public ItemStack getItem(int slot) {
		return ammo.get(slot);
	}

	@Override
	public ItemStack removeItem(int slot, int count) {
		ItemStack removed = ContainerHelper.removeItem(ammo, slot, count);
		if (!removed.isEmpty()) {
			setChanged();
		}
		return removed;
	}

	@Override
	public ItemStack removeItemNoUpdate(int slot) {
		return ContainerHelper.takeItem(ammo, slot);
	}

	@Override
	public void setItem(int slot, ItemStack stack) {
		// Un raccourci de construction n'entre dans aucun conteneur : il est supprimé (ConstructionShortcuts#admit).
		stack = ConstructionShortcuts.admit(stack);
		ammo.set(slot, stack);
		stack.limitSize(getMaxStackSize(stack));
		setChanged();
	}

	@Override
	public void clearContent() {
		ammo.clear();
	}

	@Override
	public int[] getSlotsForFace(Direction direction) {
		return NO_SLOTS;
	}

	@Override
	public boolean canPlaceItemThroughFace(int slot, ItemStack stack, @Nullable Direction direction) {
		return false;
	}

	@Override
	public boolean canTakeItemThroughFace(int slot, ItemStack stack, Direction direction) {
		return false;
	}

	// --- NBT -------------------------------------------------------------------------------------------------------

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		ammo = NonNullList.withSize(1, ItemStack.EMPTY);
		ContainerHelper.loadAllItems(input, ammo);
		magazine.setRounds(input.getIntOr(ROUNDS_KEY, 0));
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		ContainerHelper.saveAllItems(output, ammo, false);
		if (magazine.rounds() > 0) {
			output.putInt(ROUNDS_KEY, magazine.rounds());
		}
	}
}
