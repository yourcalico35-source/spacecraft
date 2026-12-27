package com.spacecraft.logic.screen;

import com.spacecraft.content.block.logic.TextScreenBlock;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.VisualStateSync;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.power.PowerConsumer;
import com.spacecraft.grid.power.PowerPriority;
import com.spacecraft.grid.power.SuppliedPower;
import com.spacecraft.logic.CommonFields;
import com.spacecraft.logic.StatusDetail;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.script.ScreenPage;
import com.spacecraft.ship.ShipEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import org.jspecify.annotations.Nullable;

/**
 * Écran d'un programme (SCREENS_DESIGN) : garde la dernière page publiée, l'identifiant et le nom du bloc programmable qui l'a écrite,
 * et le bandeau de ce programme. Seul un lancement réussi écrit une page ({@code ProgrammableBlockEntity}) : aucun paquet d'un client
 * n'arrive ici. Dalle allumée ({@link TextScreenBlock#LIT}) en marche, fonctionnelle et alimentée ; éteinte, la page est gardée.
 *
 * <p>Un écran qui a une page est inscrit dans {@link ScreenIndex}, d'où {@link ScreenSync} l'envoie aux joueurs proches. Une écriture
 * identique ne change rien : ni sauvegarde, ni envoi.
 */
public class TextScreenBlockEntity extends SEBlockEntity implements PowerConsumer, StatusDetail {
	public static final String PAGE_KEY = "page";
	public static final String WRITER_KEY = "page_writer";
	public static final String WRITER_NAME_KEY = "page_writer_name";
	public static final String NOTICE_KEY = "page_notice";
	/** Rattrapage de la dalle d'une case qui n'était pas chargée (écran à cheval sur deux chunks), en ticks. */
	private static final int CELLS_INTERVAL = 100;

	/** Dernier numéro donné à un contenu ; fil du serveur. */
	private static int lastVersion;

	private final SuppliedPower supplied = new SuppliedPower();
	private final VisualStateSync cells = new VisualStateSync(CELLS_INTERVAL);
	private @Nullable ScreenPage page;
	private long writer;
	private String writerName = "";
	private ScreenNotice notice = ScreenNotice.NONE;
	private int version;
	/** Inscription dans {@link ScreenIndex}, tenue par lui. */
	@Nullable ServerLevel indexedLevel;
	long indexedWriter;
	int slot;

	public TextScreenBlockEntity(BlockPos pos, BlockState state) {
		super(ModBlockEntities.SCREEN, pos, state);
	}

	public ScreenSize size() {
		return getBlockState().getBlock() instanceof TextScreenBlock block ? block.size() : ScreenSize.SMALL;
	}

	// --- Page ---------------------------------------------------------------------------------------------

	/** Dernière page publiée, ou null. */
	public @Nullable ScreenPage page() {
		return page;
	}

	public ScreenNotice notice() {
		return notice;
	}

	/** Identifiant du bloc programmable qui a écrit la page (0 : aucun). */
	public long writer() {
		return writer;
	}

	/** Numéro de ce que voient les joueurs : un autre à chaque changement et à chaque inscription, jamais partagé par deux écrans. */
	int version() {
		return version;
	}

	/** Remplace toute la page par celle d'un lancement réussi du programme {@code writer} ; vrai si quelque chose change. */
	public boolean show(ScreenPage page, long writer, String writerName) {
		boolean sameView = page.equals(this.page) && notice == ScreenNotice.NONE;
		if (sameView && writer == this.writer && writerName.equals(this.writerName)) {
			return false;
		}
		this.page = page;
		this.writer = writer;
		this.writerName = writerName;
		this.notice = ScreenNotice.NONE;
		changed(!sameView);
		return true;
	}

	/** Pose ou retire le bandeau de la page ; vrai s'il change. */
	boolean mark(ScreenNotice notice) {
		if (page == null || this.notice == notice) {
			return false;
		}
		this.notice = notice;
		changed(true);
		return true;
	}

	/** Oublie la page et son programme ; vrai s'il y en avait une. */
	boolean wipe() {
		if (page == null) {
			return false;
		}
		forget();
		changed(true);
		return true;
	}

	private void forget() {
		page = null;
		writer = 0L;
		writerName = "";
		notice = ScreenNotice.NONE;
	}

	private void changed(boolean visible) {
		if (visible) {
			renew();
		}
		ScreenIndex.update(this);
		setChanged();
	}

	/** Nouveau numéro de contenu : à envoyer à tous les joueurs proches. */
	void renew() {
		version = ++lastVersion;
	}

	/** Vaisseau porteur, ou null dans le monde. */
	@Nullable ShipEntity ship() {
		GridContext context = isHosted() ? gridContext() : null;
		return context != null && context.ship().orElse(null) instanceof ShipEntity ship ? ship : null;
	}

	// --- Énergie ------------------------------------------------------------------------------------------

	@Override
	public PowerPriority priority() {
		return PowerPriority.UTILITY;
	}

	@Override
	public double demand() {
		return isWorking() ? maxDemand() : 0.0;
	}

	@Override
	public double maxDemand() {
		return size().definition().powerMW();
	}

	@Override
	public void onPowerSupplied(double satisfaction) {
		if (level != null) {
			supplied.set(demand() > 0.0 ? satisfaction : 0.0, level.getGameTime());
		}
	}

	/** Dalle allumée : en marche, fonctionnelle et alimentée au dernier bilan. */
	public boolean lit() {
		return isWorking() && level != null && supplied.get(level.getGameTime()) >= 0.99;
	}

	@Override
	public void serverTick(GridContext context) {
		if (page != null && indexedLevel == null) {
			// Chargé, assemblé, désassemblé ou passé à un autre vaisseau : relu de sa sauvegarde, il se réinscrit.
			ScreenIndex.update(this);
		}
		boolean lit = lit();
		boolean request = cells.takeRequest();
		if (request || TextScreenBlock.isLit(getBlockState()) != lit || cells.periodic(context.level().getGameTime())) {
			VisualStateSync.writeCells(context, gridPos(), getBlockState(), TextScreenBlock.LIT, lit);
		}
	}

	@Override
	public void setRemoved() {
		ScreenIndex.remove(this);
		super.setRemoved();
	}

	// --- Terminal -----------------------------------------------------------------------------------------

	@Override
	public Status statusDetail() {
		if (isWorking() && !lit()) {
			return new Status("gui.spacecraft.screen.status.no_power", "", true);
		}
		if (page == null) {
			return new Status("gui.spacecraft.screen.status.empty", "", false);
		}
		if (notice != ScreenNotice.NONE) {
			return new Status(notice.textKey(), "", notice == ScreenNotice.ERROR);
		}
		return new Status("gui.spacecraft.screen.status.page",
			writerName.isEmpty() ? ModBlocks.PROGRAMMABLE_BLOCK.getDescriptionId() : writerName, false);
	}

	// --- NBT ----------------------------------------------------------------------------------------------

	@Override
	protected void loadAdditional(ValueInput input) {
		super.loadAdditional(input);
		forget();
		page = input.read(PAGE_KEY, ScreenPageCodec.PAGE).orElse(null);
		if (page != null) {
			writer = input.getLongOr(WRITER_KEY, 0L);
			writerName = CommonFields.sanitizeName(input.getStringOr(WRITER_NAME_KEY, ""));
			ScreenNotice saved = ScreenNotice.byIndex(input.getIntOr(NOTICE_KEY, 0));
			notice = saved == null ? ScreenNotice.STOPPED : saved;
		}
		// Page relue sur un écran déjà inscrit (/data, remplacement du contenu) : réinscrit et renvoyé au tick suivant.
		ScreenIndex.remove(this);
	}

	@Override
	protected void saveAdditional(ValueOutput output) {
		super.saveAdditional(output);
		if (page != null) {
			output.store(PAGE_KEY, ScreenPageCodec.PAGE, page);
			output.putLong(WRITER_KEY, writer);
			if (!writerName.isEmpty()) {
				output.putString(WRITER_NAME_KEY, writerName);
			}
			if (notice != ScreenNotice.NONE) {
				output.putInt(NOTICE_KEY, notice.ordinal());
			}
		}
	}

	/** Copie du bloc (sélection créative) : un autre écran, sans la page, qui peut être celle d'un autre joueur. */
	@Override
	@SuppressWarnings("deprecation")
	public void removeComponentsFromTag(ValueOutput output) {
		super.removeComponentsFromTag(output);
		output.discard(PAGE_KEY);
		output.discard(WRITER_KEY);
		output.discard(WRITER_NAME_KEY);
		output.discard(NOTICE_KEY);
	}
}
