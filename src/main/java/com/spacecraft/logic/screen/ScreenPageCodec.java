package com.spacecraft.logic.screen;

import com.mojang.datafixers.util.Pair;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import com.spacecraft.script.ScreenPage;
import java.util.List;
import java.util.Optional;

/**
 * Page d'un écran dans une sauvegarde : une ligne porte {@code text} ou {@code bar} (millièmes), sa taille et sa couleur. La relecture
 * est bornée comme l'écriture : texte filtré et coupé, page trop grande ou ligne invalide refusée (l'écran revient sans page).
 */
final class ScreenPageCodec {
	private record Saved(Optional<String> text, Optional<Integer> bar, int size, String color) {
		static final Codec<Saved> CODEC = RecordCodecBuilder.create(instance -> instance.group(
			Codec.STRING.optionalFieldOf("text").forGetter(Saved::text),
			Codec.INT.optionalFieldOf("bar").forGetter(Saved::bar),
			Codec.INT.optionalFieldOf("size", 1).forGetter(Saved::size),
			Codec.STRING.optionalFieldOf("color", ScreenPage.Color.WHITE.id()).forGetter(Saved::color)
		).apply(instance, Saved::new));

		static Saved of(ScreenPage.Line line) {
			return switch (line) {
				case ScreenPage.Text text -> new Saved(Optional.of(text.text()), Optional.empty(), text.size(), text.color().id());
				case ScreenPage.Bar bar -> new Saved(Optional.empty(), Optional.of(bar.level()), bar.size(), bar.color().id());
			};
		}

		DataResult<ScreenPage.Line> line() {
			ScreenPage.Color known = ScreenPage.Color.byId(color);
			if (known == null || size < 1 || size > ScreenPage.MAX_SIZE || text.isPresent() == bar.isPresent()) {
				return DataResult.error(() -> "ligne d'écran invalide");
			}
			return DataResult.success(bar.isPresent() ? new ScreenPage.Bar(bar.get(), size, known) : new ScreenPage.Text(text.get(), size, known));
		}
	}

	private static final Codec<ScreenPage.Line> LINE = Saved.CODEC.comapFlatMap(Saved::line, Saved::of);

	/** Une relecture en erreur garde d'ordinaire ce qu'elle a pu lire ; ici, une ligne invalide fait refuser toute la page. */
	private static final Codec.ResultFunction<ScreenPage> WHOLE = new Codec.ResultFunction<>() {
		@Override
		public <T> DataResult<Pair<ScreenPage, T>> apply(DynamicOps<T> ops, T input, DataResult<Pair<ScreenPage, T>> read) {
			return read.result().map(DataResult::success).orElseGet(() -> DataResult.error(() -> "page d'écran invalide"));
		}

		@Override
		public <T> DataResult<T> coApply(DynamicOps<T> ops, ScreenPage page, DataResult<T> written) {
			return written;
		}
	};

	static final Codec<ScreenPage> PAGE = LINE.listOf(0, ScreenPage.MAX_ROWS).comapFlatMap(ScreenPageCodec::page, ScreenPage::lines)
		.mapResult(WHOLE);

	private ScreenPageCodec() {
	}

	private static DataResult<ScreenPage> page(List<ScreenPage.Line> lines) {
		try {
			return DataResult.success(new ScreenPage(lines));
		} catch (IllegalArgumentException e) {
			return DataResult.error(e::getMessage);
		}
	}
}
