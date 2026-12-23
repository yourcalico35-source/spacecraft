package com.spacecraft.client.screen;

import com.spacecraft.client.network.ClientGridInfo;
import com.spacecraft.content.blockentity.MachineKind;
import com.spacecraft.content.blockentity.MachineStatus;
import com.spacecraft.content.menu.MachineLayout;
import com.spacecraft.content.menu.MachineMenu;
import com.spacecraft.content.recipe.AssemblingRecipe;
import com.spacecraft.content.recipe.MachineRecipes;
import com.spacecraft.core.PowerFormat;
import com.spacecraft.grid.power.PowerReport;
import com.spacecraft.network.payload.GridInfoPayload;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.RecipeHolder;
import org.jspecify.annotations.Nullable;

/**
 * Écran commun du kit de survie, de la raffinerie et de l'assembleur : grille de recettes et file
 * d'attente (si la machine assemble), progression du raffinage, état et énergie.
 * Clic sur une recette : +1 (Maj : +10) ; clic sur la file : −1 (Maj : tout retirer).
 *
 * <p>Kit de survie (P5) : bouton « Réapparition » dans le bandeau du titre (point de réapparition), et la ligne d'état
 * indique « Soin en cours » pendant un soin ou une recharge de la combinaison.
 */
public class MachineScreen extends SEScreen<MachineMenu> {
	private static final int COLUMNS = 9;
	private static final int CELL = 18;
	/** Bouton de réapparition du kit, dans le bandeau du titre (coordonnées relatives, à droite). */
	private static final int RESPAWN_BUTTON_Y = 4;
	private static final int RESPAWN_BUTTON_HEIGHT = 10;

	private final MachineLayout layout;
	private final Geometry geometry;
	private final MachineRecipes.AssemblyIndex recipeIndex;
	private int scrollRow;

	public MachineScreen(MachineMenu menu, Inventory inventory, Component title) {
		super(menu, inventory, title, menu.layout().imageWidth(), menu.layout().imageHeight());
		this.layout = menu.layout();
		this.geometry = Geometry.of(menu.kind());
		this.recipeIndex = new MachineRecipes.AssemblyIndex(menu.kind().basicRecipesOnly());
	}

	@Override
	protected int inventoryLabelY() {
		return layout.inventoryY() - 11;
	}

	private List<RecipeHolder<AssemblingRecipe>> recipes() {
		return minecraft != null && minecraft.level != null ? recipeIndex.recipes(minecraft.level) : List.of();
	}

	// --- Dessin -------------------------------------------------------------------------------

	private boolean hasRespawnButton() {
		return menu.kind() == MachineKind.SURVIVAL_KIT;
	}

	private int respawnButtonWidth() {
		return font.width(Component.translatable("gui.spacecraft.respawn.short")) + 8;
	}

	private int respawnButtonX() {
		return imageWidth - 5 - respawnButtonWidth();
	}

	@Override
	protected void extractPanelContents(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		if (hasRespawnButton()) {
			int x = leftPos + respawnButtonX();
			int y = topPos + RESPAWN_BUTTON_Y;
			boolean hovered = inArea(respawnButtonX(), RESPAWN_BUTTON_Y, respawnButtonWidth(), RESPAWN_BUTTON_HEIGHT, mouseX, mouseY);
			graphics.fill(x, y, x + respawnButtonWidth(), y + RESPAWN_BUTTON_HEIGHT, hovered ? AMBER : AMBER_DIM);
		}
		if (layout.assembles()) {
			extractRecipeGrid(graphics, mouseX, mouseY);
			extractQueue(graphics, mouseX, mouseY);
			bar(graphics, leftPos + 8, topPos + geometry.assemblyBarY, 162, 3, menu.assemblyProgress(), AMBER);
		}
		if (layout.refines()) {
			bar(graphics, leftPos + geometry.refineBarX, topPos + geometry.refineBarY, geometry.refineBarWidth, 8, menu.refineProgress(), AMBER);
			// Pointe de flèche vers les sorties.
			int tipX = leftPos + geometry.refineBarX + geometry.refineBarWidth;
			int tipY = topPos + geometry.refineBarY;
			graphics.fill(tipX, tipY - 1, tipX + 1, tipY + 9, TRACK);
			graphics.fill(tipX + 1, tipY + 1, tipX + 2, tipY + 7, TRACK);
			graphics.fill(tipX + 2, tipY + 3, tipX + 3, tipY + 5, TRACK);
		}
	}

	private void extractRecipeGrid(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		List<RecipeHolder<AssemblingRecipe>> recipes = recipes();
		int rows = layout.recipeRows();
		for (int cell = 0; cell < rows * COLUMNS; cell++) {
			int x = leftPos + 9 + (cell % COLUMNS) * CELL;
			int y = topPos + geometry.gridY + 1 + (cell / COLUMNS) * CELL;
			int index = scrollRow * COLUMNS + cell;
			boolean hovered = index < recipes.size() && mouseX >= x - 1 && mouseX < x + 17 && mouseY >= y - 1 && mouseY < y + 17;
			buttonCell(graphics, x, y, hovered ? AMBER : EDGE_LIGHT);
			if (index < recipes.size()) {
				ItemStack result = recipes.get(index).value().result().create();
				graphics.item(result, x, y);
				graphics.itemDecorations(font, result, x, y);
			}
		}
	}

	private void extractQueue(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		List<RecipeHolder<AssemblingRecipe>> recipes = recipes();
		for (int entry = 0; entry < MachineMenu.QUEUE_SLOTS; entry++) {
			int x = leftPos + 9 + entry * CELL;
			int y = topPos + geometry.queueY + 1;
			int recipe = menu.queueRecipe(entry);
			boolean filled = recipe >= 0 && recipe < recipes.size();
			buttonCell(graphics, x, y, filled && entry == 0 ? AMBER : AMBER_DIM);
			if (!filled) {
				continue;
			}
			ItemStack result = recipes.get(recipe).value().result().create();
			graphics.item(result, x, y);
			graphics.itemDecorations(font, result, x, y, String.valueOf(menu.queueCount(entry)));
		}
	}

	@Override
	protected void extractLabels(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		super.extractLabels(graphics, mouseX, mouseY);
		int y = geometry.textY;
		graphics.text(font, powerLine(), 8, y, powerColor(), false);
		if (hasRespawnButton() && menu.treating()) {
			graphics.text(font, Component.translatable("gui.spacecraft.medical.treating"), 8, y + 10, GOOD, false);
		} else {
			graphics.text(font, statusLine(), 8, y + 10, TEXT, false);
		}
		if (hasRespawnButton()) {
			graphics.text(font, Component.translatable("gui.spacecraft.respawn.short"), respawnButtonX() + 4, RESPAWN_BUTTON_Y + 1, PANEL_INSET, false);
		}
		if (geometry.gridLine) {
			graphics.text(font, gridLine(), 8, y + 20, TEXT_DIM, false);
		}
	}

	private Component powerLine() {
		double demand = menu.demandMW();
		if (demand <= 0) {
			return Component.translatable("gui.spacecraft.power.idle");
		}
		if (menu.satisfaction() < 0.01) {
			return Component.translatable("gui.spacecraft.power.none");
		}
		return Component.translatable("gui.spacecraft.power.supplied",
			PowerFormat.megawatts(demand * menu.satisfaction()), PowerFormat.percent(menu.satisfaction()));
	}

	private int powerColor() {
		if (menu.demandMW() <= 0) {
			return TEXT_DIM;
		}
		double satisfaction = menu.satisfaction();
		return satisfaction < 0.01 ? BAD : satisfaction < 0.999 ? AMBER : GOOD;
	}

	/** État du procédé le plus parlant : l'assemblage s'il est actif, sinon le raffinage. */
	private Component statusLine() {
		if (layout.assembles() && (!layout.refines() || menu.assemblyStatus() != MachineStatus.IDLE)) {
			return switch (menu.assemblyStatus()) {
				case WORKING -> Component.translatable("gui.spacecraft.status.assembling", PowerFormat.percent(menu.assemblyProgress()));
				case MISSING_INGREDIENTS -> Component.translatable("gui.spacecraft.status.missing");
				case BLOCKED -> Component.translatable("gui.spacecraft.status.blocked");
				case NO_POWER -> Component.translatable("gui.spacecraft.status.no_power");
				case IDLE -> Component.translatable("gui.spacecraft.status.queue_empty");
			};
		}
		return switch (menu.refineStatus()) {
			case WORKING -> Component.translatable("gui.spacecraft.status.refining", PowerFormat.percent(menu.refineProgress()));
			case BLOCKED -> Component.translatable("gui.spacecraft.status.blocked");
			case NO_POWER -> Component.translatable("gui.spacecraft.status.no_power");
			case IDLE, MISSING_INGREDIENTS -> Component.translatable("gui.spacecraft.status.waiting_ore");
		};
	}

	private Component gridLine() {
		GridInfoPayload info = ClientGridInfo.forMenu(menu.containerId);
		if (info == null) {
			return Component.translatable("gui.spacecraft.grid.unknown");
		}
		PowerReport report = info.report();
		return Component.translatable("gui.spacecraft.grid.short", PowerFormat.megawatts(report.generationAvailable()),
			PowerFormat.megawattHours(report.storedMWh()));
	}

	@Override
	protected void extractTooltip(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
		super.extractTooltip(graphics, mouseX, mouseY);
		if (hoveredSlot != null && hoveredSlot.hasItem()) {
			return;
		}
		List<Component> lines = tooltipAt(mouseX, mouseY);
		if (!lines.isEmpty()) {
			graphics.setComponentTooltipForNextFrame(font, lines, mouseX, mouseY);
		}
	}

	private List<Component> tooltipAt(int mouseX, int mouseY) {
		List<Component> lines = new ArrayList<>();
		if (layout.assembles()) {
			RecipeHolder<AssemblingRecipe> recipe = recipeAt(mouseX, mouseY);
			if (recipe != null) {
				describeRecipe(recipe.value(), lines);
				lines.add(Component.translatable("gui.spacecraft.recipe.hint").withStyle(ChatFormatting.DARK_GRAY));
				return lines;
			}
			int entry = queueEntryAt(mouseX, mouseY);
			if (entry >= 0) {
				RecipeHolder<AssemblingRecipe> queued = byIndex(menu.queueRecipe(entry));
				if (queued != null) {
					lines.add(queued.value().result().create().getHoverName().copy().append(" ×" + menu.queueCount(entry)));
					lines.add(Component.translatable("gui.spacecraft.queue.hint").withStyle(ChatFormatting.DARK_GRAY));
				}
				return lines;
			}
		}
		if (inArea(8, geometry.textY - 1, 104, 10, mouseX, mouseY)) {
			describeGrid(lines);
		}
		if (hasRespawnButton() && inArea(respawnButtonX(), RESPAWN_BUTTON_Y, respawnButtonWidth(), RESPAWN_BUTTON_HEIGHT, mouseX, mouseY)) {
			lines.add(Component.translatable("gui.spacecraft.respawn.set"));
		}
		return lines;
	}

	private void describeRecipe(AssemblingRecipe recipe, List<Component> lines) {
		lines.add(recipe.result().create().getHoverName().copy().withStyle(ChatFormatting.GOLD));
		for (AssemblingRecipe.CountedIngredient ingredient : recipe.ingredients()) {
			Component name = ingredient.ingredient().items().findFirst()
				.map(item -> new ItemStack(item).getHoverName())
				.orElse(Component.literal("?"));
			lines.add(Component.literal(ingredient.count() + " × ").append(name).withStyle(ChatFormatting.GRAY));
		}
		double seconds = recipe.time() / 20.0 / menu.kind().definition().assemblySpeed();
		lines.add(Component.translatable("gui.spacecraft.recipe.time", String.format(Locale.ROOT, "%.1f", seconds)).withStyle(ChatFormatting.DARK_GRAY));
	}

	private void describeGrid(List<Component> lines) {
		GridInfoPayload info = ClientGridInfo.forMenu(menu.containerId);
		if (info == null) {
			return;
		}
		PowerReport report = info.report();
		lines.add(Component.translatable("gui.spacecraft.grid.title", info.gridId(), info.gridSize()).withStyle(ChatFormatting.GOLD));
		lines.add(Component.translatable("gui.spacecraft.grid.production", PowerFormat.megawatts(report.generation()),
			PowerFormat.megawatts(report.generationAvailable())));
		lines.add(Component.translatable("gui.spacecraft.grid.consumption", PowerFormat.megawatts(report.totalSupplied()),
			PowerFormat.megawatts(report.totalDemand())));
		lines.add(Component.translatable("gui.spacecraft.grid.stored", PowerFormat.megawattHoursOf(report.storedMWh(), report.capacityMWh())));
	}

	// --- Interactions -------------------------------------------------------------------------

	private @Nullable RecipeHolder<AssemblingRecipe> recipeAt(double mouseX, double mouseY) {
		int index = recipeIndexAt(mouseX, mouseY);
		return index >= 0 ? byIndex(index) : null;
	}

	private int recipeIndexAt(double mouseX, double mouseY) {
		if (!inArea(8, geometry.gridY, COLUMNS * CELL, layout.recipeRows() * CELL, mouseX, mouseY)) {
			return -1;
		}
		int column = (int) (mouseX - leftPos - 8) / CELL;
		int row = (int) (mouseY - topPos - geometry.gridY) / CELL;
		int index = (scrollRow + row) * COLUMNS + column;
		return index < recipes().size() ? index : -1;
	}

	private int queueEntryAt(double mouseX, double mouseY) {
		if (!inArea(8, geometry.queueY, MachineMenu.QUEUE_SLOTS * CELL, CELL, mouseX, mouseY)) {
			return -1;
		}
		int entry = (int) (mouseX - leftPos - 8) / CELL;
		return menu.queueRecipe(entry) >= 0 ? entry : -1;
	}

	private @Nullable RecipeHolder<AssemblingRecipe> byIndex(int index) {
		List<RecipeHolder<AssemblingRecipe>> recipes = recipes();
		return index >= 0 && index < recipes.size() ? recipes.get(index) : null;
	}

	@Override
	public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
		if (hasRespawnButton() && event.button() == 0
			&& inArea(respawnButtonX(), RESPAWN_BUTTON_Y, respawnButtonWidth(), RESPAWN_BUTTON_HEIGHT, event.x(), event.y())) {
			return pressButton(MachineMenu.BUTTON_SET_RESPAWN);
		}
		if (layout.assembles() && event.button() == 0) {
			boolean bulk = event.hasShiftDown();
			int recipe = recipeIndexAt(event.x(), event.y());
			if (recipe >= 0) {
				return pressButton(MachineMenu.addButton(recipe, bulk));
			}
			int entry = queueEntryAt(event.x(), event.y());
			if (entry >= 0) {
				return pressButton(MachineMenu.removeButton(entry, bulk));
			}
		}
		return super.mouseClicked(event, doubleClick);
	}

	private boolean pressButton(int buttonId) {
		if (minecraft == null || minecraft.gameMode == null) {
			return false;
		}
		minecraft.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0F));
		minecraft.gameMode.handleInventoryButtonClick(menu.containerId, buttonId);
		return true;
	}

	@Override
	public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
		if (layout.assembles() && inArea(8, geometry.gridY, COLUMNS * CELL, layout.recipeRows() * CELL, mouseX, mouseY)) {
			int totalRows = Mth.positiveCeilDiv(recipes().size(), COLUMNS);
			int maxScroll = Math.max(0, totalRows - layout.recipeRows());
			scrollRow = Mth.clamp(scrollRow - (int) Math.signum(scrollY), 0, maxScroll);
			return true;
		}
		return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
	}

	/** Positions (relatives) propres à chaque machine. */
	private record Geometry(int gridY, int queueY, int assemblyBarY, int refineBarX, int refineBarY, int refineBarWidth,
		int textY, boolean gridLine) {
		static Geometry of(MachineKind kind) {
			return switch (kind) {
				case SURVIVAL_KIT -> new Geometry(16, 56, 76, 27, 86, 20, 104, false);
				case REFINERY -> new Geometry(0, 0, 0, 48, 34, 60, 50, true);
				case ASSEMBLER -> new Geometry(16, 74, 94, 0, 0, 0, 122, false);
			};
		}
	}
}
