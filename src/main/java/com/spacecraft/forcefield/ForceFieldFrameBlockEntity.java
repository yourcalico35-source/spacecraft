package com.spacecraft.forcefield;

import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.SuppliedPower;
import com.spacecraft.logic.Crew;
import com.spacecraft.logic.GridOwners;
import com.spacecraft.logic.LogicPermissions;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.shield.ShieldSound;
import it.unimi.dsi.fastutil.longs.LongLinkedOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongList;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import org.jspecify.annotations.Nullable;

/**
 * Bloc de cadre d'un champ de force (docs/SHIELD_FIELD_DESIGN.md, d'après l'addon « Bouclier et champ de force » de Maxou, licence MIT).
 * Pour chaque passage entouré, un seul bloc du tour (le « chef », la plus petite position) paie l'énergie et pose le voile ; les autres
 * suivent. Un passage n'est recherché qu'une fois : le premier bloc qui le trouve le confie au chef et le dit à tout le tour. Ensuite, le
 * chef relit ses cases une fois par seconde, et les autres cherchent de moins en moins souvent. Rien n'est lu hors des chunks chargés.
 */
public final class ForceFieldFrameBlockEntity extends SEBlockEntity implements PowerConsumer {
	/** Relecture d'un champ par son chef, en ticks. */
	private static final int CHECK_TICKS = 20;
	/** Recherche d'un passage : juste après un changement, puis de moins en moins souvent, en ticks. */
	private static final int SEARCH_MIN = 20, SEARCH_MAX = 160;
	/** Au moins ce temps entre deux recherches d'un même bloc, même si ses voisins changent sans arrêt. */
	private static final int SEARCH_GAP = 4;
	/** La réserve se refait cinq fois moins vite qu'elle ne s'use : un courant haché ne tient pas un champ à bas prix. */
	private static final int REFILL = 5;
	/** Le tour est rallumé à ce rythme, et s'éteint seul un peu après si son chef ne répond plus. */
	private static final int LIGHT_TICKS = 20, LIGHT_HOLD = 45;
	/** Champ éteint faute de courant : ticks de chaque essai, et de repos entre deux. */
	private static final int TRY_TICKS = 3, REST_TICKS = 30;

	/** Un champ dont ce bloc est le chef. */
	private static final class Field {
		final ForceFieldPlane plane;
		/** Tour du passage, coins compris (ils ne touchent pas le voile, mais prolongent le tube). */
		final long[] lamps;
		/** Anneaux de voile posés, du cadre vers le centre. */
		int shown;

		Field(ForceFieldPlane plane) {
			this.plane = plane;
			LongLinkedOpenHashSet around = new LongLinkedOpenHashSet(plane.ring());
			for (long key : plane.ring()) {
				for (Direction side : ForceFieldPlane.sides(plane.axis())) {
					long next = BlockPos.offset(key, side);
					if (!plane.cells().contains(next)) {
						around.add(next);
					}
				}
			}
			this.lamps = around.toLongArray();
		}
	}

	private final SuppliedPower supplied = new SuppliedPower();
	private final List<Field> fields = new ArrayList<>();
	/** Les chefs des champs que ce bloc borde. */
	private final List<BlockPos> leaders = new ArrayList<>();
	/** Passages dont le chef vient de disparaître : ce bloc décide de leur voile à son prochain tick. */
	private final List<ForceFieldPlane> inherited = new ArrayList<>();
	private @Nullable BlockPos obstacle;
	private long nextCheck, nextSearch, lastSearch = Long.MIN_VALUE / 2;
	private int searchStep = SEARCH_MIN;
	/** Par axe et par côté : tick avant lequel chercher est inutile, un autre bloc du même tour vient d'échouer. */
	private long @Nullable [] skip;
	/** Ce que sont les six voisins (vide, cadre, autre chose), relevé quand l'un d'eux change ; -1 : pas encore. */
	private int around = -1;
	private boolean loaded, relink = true;
	/** Réserve entamée, en ticks sans courant multipliés par {@link #REFILL}. */
	private int outage;
	private boolean powered;
	/** Champ éteint faute de courant : ticks d'essai sans succès, puis tick avant lequel il ne demande plus rien. */
	private int hungry;
	private long restUntil;
	private boolean spread;
	private long litUntil;
	/** Tick où ce chef a reçu son dernier champ, et du dernier clic : le courant a le temps d'arriver avant qu'on parle de panne. */
	private long takenAt = -1L, switchedAt = -1L;
	private boolean wasFunctional;

	public ForceFieldFrameBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.FORCE_FIELD_FRAME, pos, state);
	}

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		loaded = true;
	}

	// ---------------------------------------------------------------- énergie

	@Override
	public PowerPriority priority() {
		return PowerPriority.LIFE_SUPPORT;
	}

	@Override
	public double maxDemand() {
		int cells = 0;
		for (Field field : fields) {
			cells += field.plane.size();
		}
		return ForceFieldSettings.demandMw(cells);
	}

	@Override
	public double demand() {
		return isWorking() && (level == null || level.getGameTime() >= restUntil) ? maxDemand() : 0.0;
	}

	@Override
	public void onPowerSupplied(double satisfaction) {
		if (level != null) {
			supplied.set(demand() > 0.0 ? satisfaction : 0.0, level.getGameTime());
		}
	}

	// ---------------------------------------------------------------- à chaque tick

	@Override
	public void serverTick(GridContext context) {
		long now = context.level().getGameTime();
		if (loaded) {
			// Relu du disque ou posé avec son vaisseau : tout le tour ne cherche pas au même tick.
			loaded = false;
			nextSearch = now + Math.floorMod(Mth.murmurHash3Mixer(gridPos().hashCode()), SEARCH_MIN);
			litUntil = getBlockState().getValue(ForceFieldFrameBlock.LIT) ? now + LIGHT_HOLD : 0L;
			wasFunctional = isFunctional();
		}
		if (wasFunctional != isFunctional()) {
			// Soudé, meulé ou abîmé : le tour vient de se fermer ou de s'ouvrir.
			wasFunctional = isFunctional();
			wake();
			wakeBeside(context);
		}
		if (spread) {
			spread = false;
			spreadSwitch(context);
		}
		if (!inherited.isEmpty()) {
			for (ForceFieldPlane plane : List.copyOf(inherited)) {
				release(context, plane);
			}
			inherited.clear();
		}
		if (!fields.isEmpty() && now >= nextCheck) {
			nextCheck = now + CHECK_TICKS;
			check(context);
		}
		if (relink) {
			relink = false;
			link(context);
		}
		if (now >= nextSearch) {
			search(context, now);
			nextSearch = now + searchStep;
			searchStep = Math.min(SEARCH_MAX, searchStep * 2);
		}
		if (!fields.isEmpty()) {
			run(context, now);
		}
		boolean lit = now < litUntil && isFunctional();
		BlockState state = getBlockState();
		if (state.getValue(ForceFieldFrameBlock.LIT) != lit) {
			context.setBlockState(gridPos(), state.setValue(ForceFieldFrameBlock.LIT, lit), Block.UPDATE_CLIENTS);
		}
	}

	private void run(GridContext context, long now) {
		boolean fed = isWorking() && (maxDemand() <= 0.0 || supplied.get(now) >= 0.99);
		int reserve = ForceFieldSettings.RESERVE_SECONDS.get() * 20 * REFILL;
		if (fed) {
			outage = Math.max(0, Math.min(outage, reserve) - 1);
			powered = true;
		} else if (!isWorking() || !powered || (outage += REFILL) > reserve) {
			powered = false;
		}
		if (powered || !isWorking()) {
			hungry = 0;
			restUntil = 0L;
		} else if (now >= restUntil && ++hungry > TRY_TICKS) {
			// Servi le premier, un champ trop grand pour la production prendrait tout le courant sans jamais s'allumer.
			hungry = 0;
			restUntil = now + REST_TICKS;
		}
		for (Field field : fields) {
			int total = field.plane.layers().size();
			if (powered) {
				// Panne : le cadre clignote pendant la réserve, pour prévenir.
				if (fed ? Math.floorMod(now + gridPos().asLong(), LIGHT_TICKS) == 0 || field.shown < total : now % 12 == 0) {
					light(context, field, now + (fed ? LIGHT_HOLD : 6));
				}
				if (field.shown < total) {
					if (field.shown == 0) {
						ShieldSound.FIELD_ON.play(context, gridPos());
					}
					fill(context, field.plane, field.shown++);
				}
			} else if (field.shown > 0) {
				if (field.shown == total) {
					ShieldSound.FIELD_OFF.play(context, gridPos());
					light(context, field, 0L);
				}
				empty(context, field.plane, --field.shown);
			}
		}
	}

	private static void light(GridContext context, Field field, long until) {
		BlockPos.MutableBlockPos next = new BlockPos.MutableBlockPos();
		for (long key : field.lamps) {
			ForceFieldFrameBlockEntity frame = frameAt(context, next.set(key));
			if (frame != null) {
				frame.litUntil = until;
			}
		}
	}

	/**
	 * La case est-elle lisible tout de suite ? Un chunk demandé mais pas encore prêt passe pour chargé auprès de {@code Level#isLoaded}, et le
	 * lire bloquerait le serveur : dans le monde, seul un chunk déjà là compte.
	 */
	private static boolean ready(GridContext context, BlockPos pos) {
		return !context.isShip() && context.level() instanceof ServerLevel level ? ready(level, pos) : context.isLoaded(pos);
	}

	static boolean ready(ServerLevel level, BlockPos pos) {
		return level.isInValidBounds(pos) && level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) != null;
	}

	/** Cadre en {@code pos}, sans jamais charger de chunk. */
	private static @Nullable ForceFieldFrameBlockEntity frameAt(GridContext context, BlockPos pos) {
		return ready(context, pos) && context.getBlockEntity(pos) instanceof ForceFieldFrameBlockEntity frame && !frame.isRemoved() ? frame : null;
	}

	private static void fill(GridContext context, ForceFieldPlane plane, int layer) {
		for (long key : plane.layers().get(layer)) {
			fill(context, plane, BlockPos.of(key));
		}
	}

	private static void fill(GridContext context, ForceFieldPlane plane, BlockPos cell) {
		if (ready(context, cell) && context.getBlockState(cell).isAir()) {
			context.setBlockState(cell, ModBlocks.FORCE_FIELD.defaultBlockState().setValue(ForceFieldBlock.AXIS, plane.axis()), ForceFieldPlane.PLACE_FLAGS);
		}
	}

	private static void empty(GridContext context, ForceFieldPlane plane, int layer) {
		for (long key : plane.layers().get(layer)) {
			BlockPos cell = BlockPos.of(key);
			if (ready(context, cell) && ForceFieldPlane.isVeil(context.getBlockState(cell), plane.axis())) {
				remove(context, cell);
			}
		}
	}

	private static void remove(GridContext context, BlockPos cell) {
		context.setBlockState(cell, Blocks.AIR.defaultBlockState(), ForceFieldPlane.removeFlags(cell, at -> ready(context, at)));
	}

	// ---------------------------------------------------------------- le tour du passage

	/** Le chef relit ses champs : trous rebouchés, voile de trop retiré (bout du passage déchargé pendant l'arrêt), champ rompu rendu. */
	private void check(GridContext context) {
		List<ForceFieldPlane> broken = new ArrayList<>();
		List<BlockPos> holes = new ArrayList<>(), strays = new ArrayList<>();
		for (Field field : fields) {
			holes.clear();
			strays.clear();
			ForceFieldPlane.Check check = isFunctional() ? field.plane.check(at -> ready(context, at), context::getBlockState, (cell, layer) -> {
				if (layer < field.shown) {
					holes.add(cell.immutable());
				}
			}, (cell, layer) -> {
				if (layer >= field.shown) {
					strays.add(cell.immutable());
				}
			}) : ForceFieldPlane.Check.BROKEN;
			if (check == ForceFieldPlane.Check.BROKEN) {
				broken.add(field.plane);
				continue;
			}
			for (BlockPos cell : strays) {
				remove(context, cell);
			}
			if (check == ForceFieldPlane.Check.INTACT) {
				for (BlockPos cell : holes) {
					fill(context, field.plane, cell);
				}
			}
		}
		for (ForceFieldPlane plane : broken) {
			fields.removeIf(field -> {
				if (field.plane != plane) {
					return false;
				}
				light(context, field, 0L);
				return true;
			});
			release(context, plane);
		}
	}

	/**
	 * Champ rompu : chaque morceau de son voile encore fermé par un tour complet (passage agrandi, réduit ou coupé en deux) passe à son
	 * nouveau chef sans retomber ; le reste disparaît.
	 */
	private static void release(GridContext context, ForceFieldPlane old) {
		LongOpenHashSet kept = new LongOpenHashSet();
		for (long key : old.cells()) {
			BlockPos cell = BlockPos.of(key);
			if (kept.contains(key) || !ready(context, cell) || !ForceFieldPlane.isVeil(context.getBlockState(cell), old.axis())) {
				continue;
			}
			ForceFieldPlane.Search search = find(context, cell, old.axis());
			if (search.plane() != null) {
				kept.addAll(search.plane().cells());
				assign(context, search.plane());
			} else if (!search.unloaded()) {
				ForceFieldPlane.collapse(cell, old.axis(), at -> ready(context, at), context::getBlockState, veil -> remove(context, veil));
			}
		}
	}

	private static ForceFieldPlane.Search find(GridContext context, BlockPos start, Direction.Axis axis) {
		return ForceFieldPlane.find(start, axis, ForceFieldSettings.MAX_SIDE.get(), at -> ready(context, at), context::getBlockState);
	}

	/** Confie un passage à son chef, et le dit à tout son tour ; faux si le chef ne répond pas. */
	private static boolean assign(GridContext context, ForceFieldPlane plane) {
		BlockPos leader = plane.leader();
		ForceFieldFrameBlockEntity chief = frameAt(context, leader);
		if (chief == null) {
			return false;
		}
		chief.take(context, plane);
		BlockPos.MutableBlockPos next = new BlockPos.MutableBlockPos();
		for (long key : plane.ring()) {
			ForceFieldFrameBlockEntity frame = frameAt(context, next.set(key));
			if (frame != null && !frame.leaders.contains(leader)) {
				frame.leaders.add(leader);
				frame.relink = true;
			}
		}
		return true;
	}

	private void take(GridContext context, ForceFieldPlane plane) {
		for (Field field : fields) {
			if (field.plane.same(plane)) {
				return;
			}
		}
		Field field = new Field(plane);
		// Voile déjà là (monde rechargé, vaisseau assemblé, passage retouché) : il ne retombe pas pendant que le réseau redémarre.
		int layers = plane.layers().size();
		for (int layer = 0; layer < layers; layer++) {
			for (long key : plane.layers().get(layer)) {
				BlockPos cell = BlockPos.of(key);
				if (ready(context, cell) && ForceFieldPlane.isVeil(context.getBlockState(cell), plane.axis())) {
					field.shown = layer + 1;
					break;
				}
			}
		}
		if (field.shown > 0) {
			powered = true;
			for (int layer = 0; layer < field.shown; layer++) {
				fill(context, plane, layer);
			}
		}
		fields.add(field);
		takenAt = context.level().getGameTime();
		nextCheck = takenAt + CHECK_TICKS;
	}

	/** Champ suivi par le chef en {@code leader} que borde ce bloc, dans {@code into} ; faux si le chef n'en a plus. */
	private boolean collect(GridContext context, BlockPos leader, List<ForceFieldPlane> into) {
		if (!ready(context, leader)) {
			return true;
		}
		ForceFieldFrameBlockEntity chief = frameAt(context, leader);
		boolean found = false;
		if (chief != null) {
			for (Field field : chief.fields) {
				if (field.plane.ring().contains(gridPos().asLong())) {
					into.add(field.plane);
					found = true;
				}
			}
		}
		return found;
	}

	/** Cherche les passages que ce bloc borde et qui n'ont pas encore de chef. */
	private void search(GridContext context, long now) {
		obstacle = null;
		lastSearch = now;
		List<ForceFieldPlane> seen = new ArrayList<>();
		if (leaders.removeIf(leader -> !collect(context, leader, seen))) {
			searchStep = SEARCH_MIN;
			relink = true;
		}
		if (!isFunctional()) {
			return;
		}
		for (Direction.Axis axis : Direction.Axis.values()) {
			search:
			for (Direction side : ForceFieldPlane.sides(axis)) {
				if (skip != null && now < skip[slot(axis, side.ordinal())]) {
					continue;
				}
				BlockPos start = gridPos().relative(side);
				for (ForceFieldPlane plane : seen) {
					if (plane.axis() == axis && plane.contains(start)) {
						continue search;
					}
				}
				ForceFieldPlane.Search search = find(context, start, axis);
				if (search.obstacle() != null) {
					obstacle = search.obstacle();
				}
				if (search.plane() != null) {
					seen.add(search.plane());
					if (assign(context, search.plane())) {
						searchStep = SEARCH_MIN;
					}
				} else {
					if (search.touched() != null) {
						share(context, axis, search.touched(), now + searchStep);
					}
					if (!search.unloaded()) {
						// Voile sans tour fermé, donc sans chef : il ne reste pas, étanche et gratuit.
						ForceFieldPlane.collapse(start, axis, at -> ready(context, at), context::getBlockState, veil -> remove(context, veil));
					}
				}
			}
		}
	}

	private static int slot(Direction.Axis axis, int side) {
		return axis.ordinal() * 6 + side;
	}

	/** Un grand tour resté ouvert n'est parcouru qu'une fois par période, pas une fois par cadre. */
	private static void share(GridContext context, Direction.Axis axis, LongList touched, long until) {
		BlockPos.MutableBlockPos next = new BlockPos.MutableBlockPos();
		for (int i = 0; i < touched.size(); i += 2) {
			ForceFieldFrameBlockEntity frame = frameAt(context, next.set(touched.getLong(i)));
			if (frame != null) {
				if (frame.skip == null) {
					frame.skip = new long[18];
				}
				frame.skip[slot(axis, (int) touched.getLong(i + 1))] = until;
			}
		}
	}

	/** Un bloc voisin a changé : on cherche de nouveau, et le tube est relié. */
	void wake() {
		nextSearch = lastSearch + SEARCH_GAP;
		searchStep = SEARCH_MIN;
		skip = null;
		relink = true;
	}

	/** Dans le monde, un voisin a changé : sans effet si le passage n'y gagne ni n'y perd rien (redstone, bloc remplacé par un autre). */
	void neighborChanged(Level level) {
		int seen = 0;
		BlockPos.MutableBlockPos next = new BlockPos.MutableBlockPos();
		for (Direction side : Direction.values()) {
			int kind = 3;
			if (level.isLoaded(next.setWithOffset(worldPosition, side))) {
				BlockState state = level.getBlockState(next);
				kind = state.isAir() || ForceFieldBlock.is(state) ? 0 : ForceFieldPlane.isFrame(state) ? 1 : state.getBlock() instanceof ForceFieldFrameBlock ? 2 : 3;
			}
			seen = seen << 2 | kind;
		}
		if (seen != around) {
			around = seen;
			wake();
		}
	}

	/** Oriente le bloc et relie son tube aux cadres voisins. */
	private void link(GridContext context) {
		BlockState state = getBlockState();
		Direction.Axis best = state.getValue(ForceFieldFrameBlock.AXIS);
		List<ForceFieldPlane> planes = new ArrayList<>();
		for (BlockPos leader : leaders) {
			collect(context, leader, planes);
		}
		if (!planes.isEmpty()) {
			best = planes.getLast().axis();
		} else {
			int most = links(context, best);
			for (Direction.Axis axis : Direction.Axis.values()) {
				int count = links(context, axis);
				if (count > most) {
					most = count;
					best = axis;
				}
			}
		}
		BlockState wanted = state.setValue(ForceFieldFrameBlock.AXIS, best);
		Direction[] sides = ForceFieldPlane.sides(best);
		for (int i = 0; i < sides.length; i++) {
			wanted = wanted.setValue(ForceFieldFrameBlock.LINKS[i], frameBeside(context, sides[i]));
		}
		if (wanted != state) {
			context.setBlockState(gridPos(), wanted, Block.UPDATE_CLIENTS);
		}
	}

	private boolean frameBeside(GridContext context, Direction side) {
		BlockPos beside = gridPos().relative(side);
		return ready(context, beside) && context.getBlockState(beside).getBlock() instanceof ForceFieldFrameBlock;
	}

	private int links(GridContext context, Direction.Axis axis) {
		int count = 0;
		for (Direction side : ForceFieldPlane.sides(axis)) {
			count += frameBeside(context, side) ? 1 : 0;
		}
		return count;
	}

	/** À bord comme dans le monde : les cadres voisins relient ou défont leur tube. */
	private void wakeBeside(GridContext context) {
		for (Direction side : Direction.values()) {
			ForceFieldFrameBlockEntity frame = frameAt(context, gridPos().relative(side));
			if (frame != null) {
				frame.wake();
			}
		}
	}

	// ---------------------------------------------------------------- marche / arrêt

	@Override
	protected void onEnabledChanged() {
		spread = true;
	}

	/** Un bouton, un capteur ou un clic sur n'importe quel bloc du tour commande tout le champ. */
	private void spreadSwitch(GridContext context) {
		List<ForceFieldPlane> planes = new ArrayList<>();
		for (BlockPos leader : leaders) {
			collect(context, leader, planes);
		}
		BlockPos.MutableBlockPos next = new BlockPos.MutableBlockPos();
		for (ForceFieldPlane plane : planes) {
			for (long key : plane.ring()) {
				ForceFieldFrameBlockEntity frame = frameAt(context, next.set(key));
				if (frame != null && frame != this && sameHands(context, frame)) {
					frame.setEnabled(isEnabled());
					frame.spread = false;
				}
			}
		}
	}

	/** Dans le monde, un cadre posé contre celui d'un autre joueur ne commande pas le sien : même équipage, ou bloc sans poseur connu. */
	private boolean sameHands(GridContext context, ForceFieldFrameBlockEntity other) {
		UUID theirs = GridOwners.ownerOf(context, other);
		return theirs == null || Crew.sameCrew(context.level(), GridOwners.ownerOf(context, this), GridOwners.ownerNameOf(context, this), theirs,
			GridOwners.ownerNameOf(context, other));
	}

	void toggle(GridContext context, ServerPlayer player) {
		long now = context.level().getGameTime();
		if (now >= lastSearch + SEARCH_GAP) { // des clics en rafale ne relancent pas la recherche
			skip = null;
			search(context, now);
		}
		ForceFieldFrameBlockEntity leader = null;
		for (BlockPos pos : leaders) {
			if (leader == null) {
				leader = frameAt(context, pos);
			}
		}
		if (leader == null) {
			player.sendOverlayMessage(obstacle == null ? Component.translatable("message.spacecraft.force_field.open")
				: Component.translatable("message.spacecraft.force_field.blocked", obstacle.getX(), obstacle.getY(), obstacle.getZ()));
			return;
		}
		if (leader != this && !LogicPermissions.checkConfigure(player, context, leader.gridPos())) {
			return;
		}
		String kw = String.valueOf(Math.round(leader.maxDemand() * 1000.0));
		if (leader.isEnabled() && leader.takenAt == now) {
			// Tour qui vient d'être reconnu par ce clic : il s'allume tout seul.
			player.sendOverlayMessage(Component.translatable("message.spacecraft.force_field.on", kw));
			return;
		}
		if (leader.isEnabled() && !leader.powered && leader.isFunctional() && now > Math.max(leader.takenAt, leader.switchedAt) + SEARCH_MIN) {
			player.sendOverlayMessage(Component.translatable("message.spacecraft.force_field.no_power", kw));
			return;
		}
		boolean on = !leader.isEnabled();
		setEnabled(on);
		leader.setEnabled(on);
		leader.switchedAt = now;
		leader.spread = false;
		spreadSwitch(context);
		spread = false;
		player.sendOverlayMessage(on ? Component.translatable("message.spacecraft.force_field.on", kw)
			: Component.translatable("message.spacecraft.force_field.off"));
	}

	// ---------------------------------------------------------------- casse et assemblage

	@Override
	public void onBlockRemoved() {
		super.onBlockRemoved();
		GridContext context = gridContext();
		if (context == null || context.level().isClientSide()) {
			return;
		}
		// Un chef détruit juste après l'autre (explosion) : ce que ce bloc avait reçu passe lui aussi au suivant.
		List<ForceFieldPlane> left = new ArrayList<>(inherited);
		inherited.clear();
		for (Field field : fields) {
			light(context, field, 0L);
			left.add(field.plane);
		}
		fields.clear();
		for (ForceFieldPlane plane : left) {
			ForceFieldFrameBlockEntity heir = null;
			BlockPos.MutableBlockPos next = new BlockPos.MutableBlockPos();
			for (long key : plane.ring()) {
				if (heir == null && key != gridPos().asLong()) {
					heir = frameAt(context, next.set(key));
				}
			}
			if (heir != null) {
				heir.inherited.add(plane);
			} else {
				for (int layer = plane.layers().size() - 1; layer >= 0; layer--) {
					empty(context, plane, layer);
				}
			}
		}
		if (left.isEmpty() && leaders.isEmpty()) {
			// Détruit avant d'avoir retrouvé son chef (monde ou vaisseau à peine chargé) : personne d'autre ne connaît ce voile.
			for (Direction.Axis axis : Direction.Axis.values()) {
				for (Direction side : ForceFieldPlane.sides(axis)) {
					ForceFieldPlane.collapse(gridPos().relative(side), axis, at -> ready(context, at), context::getBlockState, veil -> remove(context, veil));
				}
			}
		}
		for (BlockPos pos : leaders) {
			ForceFieldFrameBlockEntity leader = pos.equals(gridPos()) ? null : frameAt(context, pos);
			if (leader != null) {
				leader.nextCheck = 0L;
			}
		}
		leaders.clear();
		wakeBeside(context);
	}

	/**
	 * Cases de voile des champs du monde dont tout le tour fait partie des blocs {@code assembled} (parmi {@code positions}) : elles partent
	 * avec le vaisseau assemblé.
	 */
	public static List<BlockPos> veilsWithin(ServerLevel level, List<BlockPos> positions, LongSet assembled) {
		List<BlockPos> veils = new ArrayList<>();
		for (BlockPos pos : positions) {
			if (!(level.getBlockState(pos).getBlock() instanceof ForceFieldFrameBlock)
				|| !(level.getBlockEntity(pos) instanceof ForceFieldFrameBlockEntity frame)) {
				continue;
			}
			for (Field field : frame.fields) {
				if (!assembled.containsAll(field.plane.ring())) {
					continue;
				}
				for (long key : field.plane.cells()) {
					BlockPos cell = BlockPos.of(key);
					if (ready(level, cell) && ForceFieldPlane.isVeil(level.getBlockState(cell), field.plane.axis())) {
						veils.add(cell);
					}
				}
			}
		}
		return veils;
	}

	/** Le champ est-il entièrement déployé ? (tests) */
	public boolean isUp() {
		return !fields.isEmpty() && fields.stream().allMatch(field -> field.shown == field.plane.layers().size());
	}

	/** Champs dont ce bloc est le chef (tests). */
	public int fieldCount() {
		return fields.size();
	}
}
