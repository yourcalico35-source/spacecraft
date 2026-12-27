package com.spacecraft.content.blockentity;

import com.spacecraft.access.AccessRules;
import com.spacecraft.content.menu.linked.LinkedContainers;
import com.spacecraft.grid.BlockGrid;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.construction.BuildStage;
import com.spacecraft.grid.staticgrid.StaticGridManager;
import com.spacecraft.logic.BlockActions;
import com.spacecraft.logic.CommonFields;
import com.spacecraft.logic.GridIndexes;
import com.spacecraft.logic.terminal.RemoteAccess;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.ShipSaves;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.Container;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/**
 * Block entity fonctionnelle du mod. Règle R1 : sa logique n'accède au monde que par le
 * {@link GridContext} reçu (tick, interactions), jamais par {@code level.getBlockState(pos)}.
 *
 * <p>Dans le monde, elle est tickée par le ticker vanilla et rattachée à une grille statique.
 * À bord d'un vaisseau (règle R2), l'hôte l'attache avec {@link #attachToHost}, la tick lui-même
 * et reçoit ses {@link #setChanged()} ; {@link #getBlockPos()} est alors sa position locale.
 *
 * <p>Fonctionnalité (P4) : {@link #isFunctional()} est une simple lecture d'un drapeau en cache, sûre pendant la
 * résolution des réseaux électrique et de convoyeurs (sans accès au monde). Il est recalculé depuis le contexte quand il
 * est marqué sale : changement de palier, tick, reconstruction de grille, et poussé par le service de construction
 * après chaque écriture. Prudent à la création : seul un bloc complet ou endommagé (toutes ses unités) est fonctionnel tant
 * qu'on n'a pas relu son entrée.
 *
 * <p>Champs communs (P9, lot S, {@link CommonFields}) : marche/arrêt ({@link #isEnabled} ; {@link #isWorking} =
 * fonctionnel et en marche, lu par les sites de travail : demande d'énergie, tick, propulsion), nom affiché
 * ({@link #customName}), groupes de blocs ({@link #groups}), identifiant stable ({@link #blockId}, tiré à la première
 * demande côté serveur) et joueur qui a posé le bloc dans le monde ({@link #placer}). Les sous-classes qui sauvegardent
 * appellent {@code super.loadAdditional} et {@code super.saveAdditional}.
 */
public abstract class SEBlockEntity extends BlockEntity {
	private @Nullable GridContext host;
	private boolean functional;
	private boolean functionalDirty;
	private final CommonFields common = new CommonFields();

	protected SEBlockEntity(BlockEntityType<?> type, BlockPos pos, BlockState state) {
		super(type, pos, state);
		this.functional = BuildStage.isOperational(state);
		this.functionalDirty = !functional;
	}

	/** Position dans la grille : position monde (grille statique) ou locale (vaisseau). */
	public final BlockPos gridPos() {
		return worldPosition;
	}

	/**
	 * Contexte courant, côté serveur uniquement : celui de l'hôte s'il y en a un, sinon celui de la
	 * grille statique contenant le bloc. Null côté client ou si la BE n'est plus dans le monde.
	 */
	public @Nullable GridContext gridContext() {
		if (host != null) {
			return host;
		}
		if (level instanceof ServerLevel serverLevel && !isRemoved()) {
			return StaticGridManager.get(serverLevel).contextOf(this);
		}
		return null;
	}

	/** Rattache la BE à un hôte hors monde (vaisseau). L'hôte doit aussi appeler {@code setLevel}. */
	public void attachToHost(GridContext host) {
		this.host = host;
	}

	public void detachFromHost() {
		this.host = null;
	}

	public boolean isHosted() {
		return host != null;
	}

	/** Tick serveur avec le contexte de la grille ; appelé une fois par tick par le monde ou l'hôte. */
	public void serverTick(GridContext context) {
	}

	/**
	 * Prévenue après chaque reconstruction de sa grille (réseaux électrique et convoyeurs renouvelés). Rafraîchit le
	 * drapeau de fonctionnalité : c'est le seul rafraîchissement automatique des block entities qui ne tiquent pas
	 * (cargo, propulseur, gyroscope). Les sous-classes qui la redéfinissent appellent {@code super}.
	 */
	public void onGridRebuilt(BlockGrid grid) {
		GridContext context = gridContext();
		if (context != null) {
			refreshFunctional(context);
		}
	}

	// --- Fonctionnalité (P4) ----------------------------------------------------------------------

	/** Intégrité au-dessus du seuil critique (valeur en cache, voir la documentation de la classe). */
	public boolean isFunctional() {
		return functional;
	}

	/** Recalcule le drapeau s'il est sale. Appelé avant chaque tick, à la reconstruction de la grille. */
	public void refreshFunctional(GridContext context) {
		if (functionalDirty) {
			functional = context.isFunctional(gridPos());
			functionalDirty = false;
		}
	}

	/** Recalcule le drapeau tout de suite (poussée du service de construction après une écriture). */
	public void updateFunctional(GridContext context) {
		functionalDirty = true;
		refreshFunctional(context);
	}

	/** Un changement de palier rend le drapeau sale (même bloc, nouvel état : chunk du monde ou hôte de vaisseau). */
	@Override
	@SuppressWarnings("deprecation")
	public void setBlockState(BlockState blockState) {
		if (BuildStage.of(blockState) != BuildStage.of(getBlockState())) {
			functionalDirty = true;
		}
		super.setBlockState(blockState);
	}

	/** Les modifications d'une BE de vaisseau sont signalées à l'hôte, pas au chunk sous-jacent. */
	@Override
	public void setChanged() {
		if (host != null) {
			host.markDirty(gridPos());
		} else {
			super.setChanged();
		}
	}

	/**
	 * « Marquer sans ticket » (revue du lot 6B, BL-1) : données changées en dehors du tick du bloc (résolution d'un réseau), à
	 * enregistrer. Dans un chunk du monde qui ne simule pas ses blocs (station chargée sans simulation, chunk en déchargement),
	 * {@code setChanged} vanilla relirait le chunk par {@code getChunkAt}, qui pose un ticket {@code unknown} d'un tick : reposé à chaque
	 * tick, il empêchait le chunk de se décharger. Là, le chunk est seulement noté à enregistrer ({@link #markUnsavedIfUnsimulated}),
	 * sans prévenir les blocs voisins (un comparateur n'y tique pas). Ailleurs (chunk simulé, à bord d'un vaisseau) : {@link #setChanged}.
	 */
	public final void markChangedWithoutTicket() {
		if (isHosted() || !markUnsavedIfUnsimulated(level, worldPosition)) {
			setChanged();
		}
	}

	/**
	 * Hors simulation des blocs en {@code pos} (niveau serveur) : le chunk, s'il est chargé, est noté à enregistrer sans ticket
	 * ({@code getChunkNow}) ; vrai alors. Faux dans un chunk simulé ou côté client : à l'appelant de prévenir le monde. Aide unique des
	 * BE et des contextes de grille du monde (revue du lot 6B, BL-1).
	 */
	public static boolean markUnsavedIfUnsimulated(@Nullable Level level, BlockPos pos) {
		if (!(level instanceof ServerLevel serverLevel) || serverLevel.shouldTickBlocksAt(pos)) {
			return false;
		}
		LevelChunk chunk = serverLevel.getChunkSource().getChunkNow(SectionPos.blockToSectionCoord(pos.getX()),
			SectionPos.blockToSectionCoord(pos.getZ()));
		if (chunk != null) {
			chunk.markUnsaved();
		}
		return true;
	}

	/**
	 * Bloc du monde dont le chunk ne simule pas ses blocs (revue du lot 6B, BL-1) : une grille statique dont aucun chunk ne simule est
	 * figée ({@code StaticGridManager} ne résout plus son réseau), et les lectures d'alimentation de ses blocs gardent le dernier état
	 * résolu (dans une grille encore simulée par un autre de ses chunks, c'est l'état du tick). Faux à bord d'un vaisseau et côté client.
	 */
	public final boolean unsimulatedInWorld() {
		return !isHosted() && level instanceof ServerLevel serverLevel && !serverLevel.shouldTickBlocksAt(worldPosition);
	}

	/**
	 * Un changement du contenu de ce bloc sera-t-il enregistré ? À bord d'un vaisseau, toujours. Dans le monde, seulement tant que son
	 * chunk est accessible : pendant un déchargement, le bloc est encore en mémoire et sa grille le référence encore quelques ticks,
	 * mais {@code Level#blockEntityChanged} ne note plus son chunk à enregistrer. Des objets pris là revenaient au rechargement
	 * (duplication, 2026-12-22), des objets déposés étaient perdus : ni menu ni convoyeur n'y touchent.
	 */
	public final boolean isContentSaved() {
		return isHosted() || level != null && level.isLoaded(worldPosition);
	}

	/**
	 * Le bloc est cassé ou remplacé (pas un simple déchargement), juste avant {@code setRemoved} : dans le monde par
	 * {@code preRemoveSideEffects}, à bord par l'hôte du vaisseau. Sert aux registres qui survivent au déchargement (GPS,
	 * P6b). Par défaut, rien.
	 */
	public void onBlockRemoved() {
	}

	@Override
	public void preRemoveSideEffects(BlockPos pos, BlockState state) {
		if (!isHosted()) {
			onBlockRemoved();
		}
		super.preRemoveSideEffects(pos, state);
	}

	// --- Champs communs (P9, lot S) -------------------------------------------------------------------

	/** En marche (réglage du joueur ou d'une action) ; vrai par défaut et pour un bloc sans marche/arrêt. */
	public final boolean isEnabled() {
		return common.enabled();
	}

	/** Fonctionnel (P4) et en marche : condition de travail de tous les blocs (énergie demandée, production, poussée). */
	public final boolean isWorking() {
		return isFunctional() && common.enabled();
	}

	/** Le bloc a-t-il une marche/arrêt ? Faux pour les blocs passifs exclus des actions communes (cargo). */
	public boolean hasOnOff() {
		return BlockActions.hasOnOff(getType());
	}

	/**
	 * Met en marche ou arrête le bloc ; vrai si l'état a changé. Sans effet sur un bloc sans marche/arrêt
	 * ({@link #hasOnOff}). Prévient la sous-classe ({@link #onEnabledChanged}) et marque la block entity modifiée.
	 */
	public final boolean setEnabled(boolean enabled) {
		if (!hasOnOff() || !common.setEnabled(enabled)) {
			return false;
		}
		setChanged();
		onEnabledChanged();
		return true;
	}

	/** Marche/arrêt changé ({@link #setEnabled}) : registres à rafraîchir, état visuel. Par défaut, rien. */
	protected void onEnabledChanged() {
	}

	/** Nom donné par les joueurs (vide : pas de nom). */
	public final String customName() {
		return common.customName();
	}

	/** Renomme le bloc (nom filtré, vide : nom retiré) ; vrai s'il a changé. */
	public final boolean setCustomName(@Nullable String raw) {
		if (!common.setCustomName(raw)) {
			return false;
		}
		setChanged();
		return true;
	}

	/** Nom affiché : le nom donné, sinon le nom du bloc. */
	public Component terminalName() {
		return common.customName().isEmpty() ? getBlockState().getBlock().getName() : Component.literal(common.customName());
	}

	/** Groupes de blocs (vue non modifiable, dans l'ordre d'ajout). */
	public final List<String> groups() {
		return common.groups();
	}

	public final boolean inGroup(String name) {
		return common.inGroup(name);
	}

	/** Ajoute le bloc à un groupe (nom filtré) ; faux si le nom est vide, déjà présent ou la liste pleine. */
	public final boolean addGroup(@Nullable String raw) {
		if (!common.addGroup(raw)) {
			return false;
		}
		setChanged();
		GridIndexes.invalidate(this);
		return true;
	}

	/** Retire le bloc d'un groupe ; faux s'il n'y était pas. */
	public final boolean removeGroup(@Nullable String raw) {
		if (!common.removeGroup(raw)) {
			return false;
		}
		setChanged();
		GridIndexes.invalidate(this);
		return true;
	}

	/**
	 * Groupe ajouté au bloc ou retiré de lui par un lot (terminal de grille, {@code TerminalService#onGroups}) : comme
	 * {@link #addGroup} et {@link #removeGroup}, sans oublier l'index de la grille ; l'appelant le fait une fois par grille, après
	 * la boucle ({@link GridIndexes#invalidateGridsOf}). Réservé aux lots : seul, un bloc passe par {@link #addGroup} ou
	 * {@link #removeGroup}. Vrai si les groupes du bloc ont changé.
	 */
	public final boolean changeGroupInBatch(@Nullable String raw, boolean add) {
		if (!(add ? common.addGroup(raw) : common.removeGroup(raw))) {
			return false;
		}
		setChanged();
		return true;
	}

	/**
	 * Identifiant stable du bloc (D7), tiré à la première demande côté serveur puis sauvegardé avec la block entity : il
	 * survit au rechargement, à l'assemblage, au désassemblage, à la scission, à la fusion et au transit (il voyage dans le
	 * NBT). 0 côté client, ou hors d'un niveau, tant qu'il n'a pas été tiré.
	 */
	public final long blockId() {
		if (common.blockId() == 0L && level != null && !level.isClientSide() && common.ensureBlockId()) {
			setChanged();
		}
		return common.blockId();
	}

	/** Identifiant déjà tiré, sans en tirer un (0 sinon). */
	public final long assignedBlockId() {
		return common.blockId();
	}

	/** Joueur qui a posé le bloc dans le monde (propriétaire hors vaisseau, {@code GridOwners}), ou null. */
	public final @Nullable UUID placer() {
		return common.placer();
	}

	public final void setPlacer(@Nullable UUID placer) {
		UUID before = common.placer();
		String beforeName = common.placerName();
		common.setPlacer(placer);
		setChanged();
		countPlacerChange(before, beforeName);
		placerChanged(before);
		onPlacerSet();
	}

	/** Pose le poseur et son nom au moment de la pose (docs/OWNERSHIP.md : équipe d'un poseur hors ligne, messages). */
	public final void setPlacer(@Nullable UUID placer, @Nullable String name) {
		UUID before = common.placer();
		String beforeName = common.placerName();
		common.setPlacer(placer, name);
		setChanged();
		countPlacerChange(before, beforeName);
		placerChanged(before);
		onPlacerSet();
	}

	/**
	 * Changements de poseur (ou de son nom) depuis le démarrage, tous blocs confondus : avec l'empreinte d'une station, clé des poseurs
	 * qu'en garde le mode cible ({@code AutopilotTarget}, revue finale, IMP-1). Thread du serveur.
	 */
	public static long placerChanges() {
		return placerChanges;
	}

	private static long placerChanges;

	private void countPlacerChange(@Nullable UUID before, String beforeName) {
		if (!java.util.Objects.equals(before, common.placer()) || !beforeName.equals(common.placerName())) {
			placerChanges++;
		}
	}

	/**
	 * Poseur hérité (désassemblage d'un vaisseau : le propriétaire du vaisseau devient celui des blocs posés) : comme
	 * {@link #setPlacer(UUID, String)}, sans oublier l'index de la grille ; l'appelant le fait une fois par grille, après la
	 * boucle ({@link GridIndexes#invalidateGridsOf}). Vrai si le poseur a changé.
	 */
	public final boolean inheritPlacer(@Nullable UUID placer, @Nullable String name) {
		UUID before = common.placer();
		String beforeName = common.placerName();
		common.setPlacer(placer, name);
		setChanged();
		countPlacerChange(before, beforeName);
		boolean changed = !java.util.Objects.equals(before, common.placer());
		if (changed) {
			StaticGridManager.onPlacerChanged(this);
		}
		onPlacerSet();
		return changed;
	}

	/**
	 * Poseur (ou son nom) posé, changé ou hérité : par la pose, {@code /spacecraft owner}, un transfert ou un désassemblage. Par défaut,
	 * rien ; un émetteur du monde met tout de suite à jour le poseur retenu par le registre GPS (revue du lot 6B, I-7).
	 */
	protected void onPlacerSet() {
	}

	/**
	 * Les groupes sont rangés par poseur dans l'index de la grille ({@link GridIndexes}) : un autre poseur l'oublie. La base de la
	 * limite de vaisseaux et de bases est revue aussi (propriétaire majoritaire, {@link StaticGridManager#onPlacerChanged}).
	 */
	private void placerChanged(@Nullable UUID before) {
		if (!java.util.Objects.equals(before, common.placer())) {
			GridIndexes.invalidate(this);
			StaticGridManager.onPlacerChanged(this);
		}
	}

	/** Nom du poseur enregistré à la pose, ou null s'il est inconnu. */
	public final @Nullable String placerName() {
		return common.placerName().isEmpty() ? null : common.placerName();
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		common.read(input);
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		common.write(output);
	}

	/**
	 * Copie du bloc avec ses données (sélection créative, Ctrl + clic molette) : la copie posée est un autre bloc, elle
	 * tirera son propre identifiant et n'hérite pas du poseur (nom et groupes sont gardés, comme un réglage).
	 */
	@Override
	@SuppressWarnings("deprecation")
	public void removeComponentsFromTag(ValueOutput output) {
		super.removeComponentsFromTag(output);
		output.discard(CommonFields.BLOCK_ID_KEY);
		output.discard(CommonFields.PLACER_KEY);
		output.discard(CommonFields.PLACER_NAME_KEY);
	}

	/**
	 * Validité d'un menu ouvert sur ce bloc (distance, bloc toujours présent, fonctionnel et enregistré avec son chunk
	 * ({@link #isContentSaved}), accès au contenu). Un écran ouvert depuis le terminal de grille (P9, lot 2) reste valide hors de
	 * portée tant que l'accès du terminal l'est ({@link RemoteAccess#allowsOwnMenu}), jamais depuis une session de commande à distance : pas d'inventaire à distance (revue
	 * du lot 2, B-1) ; un conteneur ouvert depuis un autre, relié à lui, tant que cet autre est accessible et le lien intact
	 * ({@link LinkedContainers#allows}). L'accès ({@link AccessRules#mayAccess}, docs/OWNERSHIP.md) est revu à chaque tick : quitter l'équipe du
	 * propriétaire ferme l'écran.
	 *
	 * <p>Vanilla appelle ce contrôle à chaque tick d'un écran ouvert et avant chaque clic, quel que soit le menu : à bord, un écran
	 * valide note que ce joueur a pu changer le contenu du vaisseau ({@link ShipSaves#touchedBy}).
	 */
	public boolean stillValid(Player player) {
		if (isRemoved() || !functional || !isContentSaved()) {
			return false;
		}
		GridContext context = gridContext();
		if (context != null) {
			boolean valid = (context.canInteract(player, gridPos()) || RemoteAccess.allowsOwnMenu(player, this) || LinkedContainers.allows(player, this))
				&& AccessRules.mayAccess(player, context, this);
			if (valid && player instanceof ServerPlayer serverPlayer && context.ship().orElse(null) instanceof ShipEntity ship) {
				ShipSaves.touchedBy(serverPlayer, ship);
			}
			return valid;
		}
		return Container.stillValidBlockEntity(this, player);
	}
}
