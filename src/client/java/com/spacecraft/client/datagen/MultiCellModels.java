package com.spacecraft.client.datagen;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.math.Quadrant;
import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.content.block.multicell.MultiCellSpec;
import com.spacecraft.core.definition.BlockSuccessors;
import com.spacecraft.grid.construction.BuildStage;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.regex.Pattern;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.data.models.BlockModelGenerators;
import net.minecraft.client.data.models.MultiVariant;
import net.minecraft.client.data.models.blockstates.BlockModelDefinitionGenerator;
import net.minecraft.client.data.models.blockstates.MultiVariantGenerator;
import net.minecraft.client.data.models.blockstates.PropertyDispatch;
import net.minecraft.client.data.models.model.ModelTemplate;
import net.minecraft.client.data.models.model.TextureMapping;
import net.minecraft.client.data.models.model.TextureSlot;
import net.minecraft.client.renderer.block.dispatch.VariantMutator;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;
import org.jspecify.annotations.Nullable;

/**
 * Modèles des blocs en relief, à empreinte (MULTICELL_DESIGN, décision 6) ou d'une case, à partir des <b>gabarits par case</b>
 * ({@code models/block/template_<bloc>_<ijk>.json}, contrôlés par {@code tools/multicell_models.py check}).
 *
 * <ul>
 *   <li>Textures : emplacements communs implicites ({@code #panel} → {@code machine_panel}, {@code #panel_port} →
 *       {@code machine_panel_port}, {@code #frame} → {@code machine_frame}, {@code #common} → {@code machine_parts},
 *       matières SE {@code #se_plate}, {@code #se_dark}, {@code #se_chrome}, {@code #se_copper}, {@code #se_hazard},
 *       {@code #se_grate}, {@code #se_vent}, {@code #se_port} → la texture de même nom ({@code tools/block_art.py} ; déclarés
 *       seulement pour les blocs dont un gabarit les utilise),
 *       {@code particle} → celle de {@code #panel}, ou d'un rôle propre : {@link Builder#particle}) et rôles propres
 *       {@code #<rôle>} → {@code <bloc>_<rôle>} ; successeur d'un ancien bloc d'une case : {@code <ancien bloc>_<rôle>}
 *       ({@link #textureOwner}).</li>
 *   <li>Par case : complet = gabarit et textures ; partiel = gabarit {@code _unlit} s'il existe (sinon le normal), textures
 *       {@code _partial} (communes comprises) ; endommagé = gabarit normal, textures {@code _damaged} ; squelette = gabarit
 *       {@code _frame} (collision réduite) en treillis, sinon une <b>cage</b> {@code construction_frame} qui ne garde que les faces
 *       de la case sur l'enveloppe, calculée dans le repère de la grille par (orientation, case) : 63 modèles partagés
 *       {@code block/construction_frame_cage_<masque>}, non tournés. Case intérieure : {@code block/multicell_empty}.</li>
 *   <li>États : {@code PropertyDispatch.initial(part, orientation, build_stage)} ; paliers détaillés tournés par
 *       {@code ShapeOrientation#modelRotation} (le modèle de la case tourne autour de son centre : le bloc entier tourne d'un
 *       tenant), squelette non tourné.</li>
 *   <li><b>Bloc d'une case</b> (mode dégénéré, pas de propriété {@code part} : kit de survie) : un gabarit
 *       {@code template_<bloc>_000} ; états {@code PropertyDispatch.initial(orientation, build_stage)}, paliers détaillés tournés
 *       de même ; squelette = le cube de treillis {@code block/construction_frame} des blocs d'une case (sauf gabarit
 *       {@code _frame}) ; objet : {@code template_<bloc>_item} s'il existe, sinon le modèle complet.</li>
 *   <li><b>Bloc d'une case sans empreinte</b> (pas un {@link FootprintBlock} : conteneur, connecteur, articulations, logique…) : mêmes
 *       gabarits {@code template_<bloc>_000}, mêmes paliers et même levier L2, mais les propriétés d'orientation du bloc restent les
 *       siennes : le bloc est tourné par {@code ModModelProvider#orientationDispatch} (face et roulis, face seule, face de montage, ou
 *       rien), squelette compris, comme avant son relief. Sans objet (têtes d'articulation) : pas de modèle d'objet.</li>
 *   <li>Le datagen échoue si un gabarit manque (case non intérieure sans gabarit, ou gabarit de case intérieure présent).</li>
 *   <li><b>Empreinte creuse</b> (COCKPIT_L_DESIGN §4.1) : seules les cases présentes ont des modèles et des états (la propriété
 *       {@code part} ne les numérote qu'elles) ; une face tournée vers une case absente est une face de l'enveloppe (cage du
 *       squelette comprise). Échec si un fichier {@code template_<bloc>_<ijk>(_<suffixe>)?.json} existe pour une case absente,
 *       quel que soit son suffixe.</li>
 *   <li>Objet : modèle composite {@code template_<bloc>_item} s'il existe ({@code multicell_models.py item}), sinon le modèle
 *       complet de la case principale.</li>
 *   <li><b>État visible</b> ({@link Builder#state}, MULTICELL_DESIGN, décision 6 « États visibles » ; batterie : {@code charge}) : une
 *       propriété du bloc dont le <b>repos</b> (valeur de l'état par défaut) est dessiné par le gabarit de base, et chaque autre
 *       valeur par une variante de gabarit {@code template_<bloc>_<ijk>_<propriété>_<valeur>} sur les seules cases qui la montrent
 *       ({@code split} les écrit depuis les éléments à {@code when} de la maquette) ; une case sans variante garde son gabarit.
 *       Paliers complet et endommagé : la variante de la valeur ; partiel : le repos (gabarit {@code _unlit} de base s'il existe) ;
 *       squelette : inchangé. États : {@code PropertyDispatch.initial([part,] orientation, build_stage, <propriété>)}. Échec si une
 *       variante du repos existe, si une valeur n'a de variante dans aucune case (elle se verrait comme le repos), si une variante
 *       tombe sur une case hors de {@code visualCells}, ou si un bloc de plusieurs cases n'a pas déclaré {@code visualCells}. Bloc d'une case sans empreinte : l'état dessiné peut aussi se déduire de deux propriétés
 *       ({@link Builder#drawnState} ; panneau de boutons : {@code lit} de {@code pressed} et {@code button}).</li>
 *   <li><b>Variante de bloc</b> ({@link Builder#templatesOf}, ORDRE §3) : les gabarits (et l'icône) d'un autre bloc, ses propres
 *       rôles {@code #<rôle>} → {@code <variante>_<rôle>}, sauf ceux laissés à la texture de l'autre bloc
 *       ({@link Builder#sharedRoles}).</li>
 *   <li><b>Gabarits provisoires</b> ({@link Builder#debug}, REFONTE_BLOCS_PLAN lot J : batterie avancée et réacteurs en attente de
 *       leur modèle Blockbench) : gabarits de débogage ({@code multicell_models.py debug}), texture {@code multicell_debug} à tous
 *       les paliers détaillés, état visible permis.</li>
 * </ul>
 * Toute la génération passe par cette aide. <b>Levier L2</b> ({@link #LAZY_ROTATION}, docs/MULTICELL_L2_DESIGN.md) : les entrées des
 * cases tournées passent au type d'état {@code spacecraft:multicell_part} ({@link MultiCellPartGenerator}), chaque modèle de case cuit
 * une fois en identité et ses rotations à la demande ; {@code EMPTY}, les cages et le cube de treillis restent vanilla.
 */
public final class MultiCellModels {
	/** Levier L2 (docs/MULTICELL_L2_DESIGN.md) : rotations des cases cuites à la demande. false = états vanilla, une cuisson par rotation. */
	static final boolean LAZY_ROTATION = true;
	public static final TextureSlot PANEL = TextureSlot.create("panel");
	public static final TextureSlot PANEL_PORT = TextureSlot.create("panel_port");
	public static final TextureSlot FRAME = TextureSlot.create("frame");
	public static final TextureSlot COMMON = TextureSlot.create("common");
	/** Matières communes SE (32 × 32, refonte des blocs) : l'emplacement {@code #se_<matière>} donne la texture {@code se_<matière>}. */
	public static final List<String> SE_MATERIALS = List.of("se_plate", "se_dark", "se_chrome", "se_copper", "se_hazard", "se_grate",
			"se_vent", "se_port");
	/** Emplacement des gabarits de débogage (bloc de test). */
	public static final TextureSlot DEBUG = TextureSlot.create("debug");
	/** Modèle partagé des cases intérieures (aucun élément). */
	public static final Identifier EMPTY = SpaceCraft.id("block/multicell_empty");
	/** Squelette des blocs d'une case : le cube de treillis ({@code ModModelProvider} le génère). */
	private static final Identifier FRAME_CUBE = SpaceCraft.id("block/construction_frame");
	private static final Material FRAME_TEXTURE = material("construction_frame");
	/** Case seule d'un bloc sans empreinte. */
	private static final Footprint SINGLE_CELL = Footprint.of(1, 1, 1);

	private MultiCellModels() {
	}

	private static Material material(String texture) {
		return new Material(SpaceCraft.id("block/" + texture));
	}

	/** Modèles partagés : case intérieure vide et les 63 cages du squelette. À appeler une fois. */
	public static void createShared(BlockModelGenerators generators) {
		JsonObject empty = new JsonObject();
		JsonObject emptyTextures = new JsonObject();
		emptyTextures.addProperty("particle", FRAME_TEXTURE.sprite().toString());
		empty.add("textures", emptyTextures);
		empty.add("elements", new JsonArray());
		generators.modelOutput.accept(EMPTY, () -> empty);
		for (int mask = 1; mask < 64; mask++) {
			JsonObject cage = cage(mask);
			generators.modelOutput.accept(cageModel(mask), () -> cage);
		}
	}

	/** Cage du squelette qui ne garde que les faces de {@code mask} (bits {@code Direction#ordinal}, repère de la grille). */
	public static Identifier cageModel(int mask) {
		return mask == 0 ? EMPTY : SpaceCraft.id("block/construction_frame_cage_" + mask);
	}

	private static JsonObject cage(int mask) {
		JsonObject model = new JsonObject();
		JsonObject textures = new JsonObject();
		textures.addProperty("particle", FRAME_TEXTURE.sprite().toString());
		textures.addProperty("all", FRAME_TEXTURE.sprite().toString());
		model.add("textures", textures);
		JsonObject faces = new JsonObject();
		for (Direction direction : Direction.values()) {
			if ((mask & 1 << direction.ordinal()) == 0) {
				continue;
			}
			JsonObject face = new JsonObject();
			JsonArray uv = new JsonArray();
			uv.add(0);
			uv.add(0);
			uv.add(16);
			uv.add(16);
			face.add("uv", uv);
			face.addProperty("texture", "#all");
			face.addProperty("cullface", direction.getSerializedName());
			faces.add(direction.getSerializedName(), face);
		}
		JsonObject element = new JsonObject();
		JsonArray from = new JsonArray();
		JsonArray to = new JsonArray();
		for (int i = 0; i < 3; i++) {
			from.add(0);
			to.add(16);
		}
		element.add("from", from);
		element.add("to", to);
		element.add("faces", faces);
		JsonArray elements = new JsonArray();
		elements.add(element);
		model.add("elements", elements);
		return model;
	}

	/** Génération pas à pas d'un bloc à empreinte ou d'une case (rôles, particule, variante d'un autre bloc, état visible). */
	public static Builder of(Block block) {
		return new Builder(block);
	}

	/** Bloc de test : gabarits de débogage, texture {@code multicell_debug} à tous les paliers détaillés. */
	public static void createDebug(BlockModelGenerators generators, Block block) {
		of(block).debug().create(generators);
	}

	/**
	 * Options d'un bloc à empreinte ou d'une case : {@link #roles}, {@link #particle}, {@link #templatesOf}, {@link #state},
	 * {@link #drawnState}, {@link #debug}, puis {@link #create}.
	 */
	public static final class Builder {
		private final Block block;
		private Block templates;
		private @Nullable String particleRole;
		private String[] roles = new String[0];
		private Set<String> sharedRoles = Set.of();
		private @Nullable VisibleState state;
		private boolean debug;
		/** Rôles que seule l'icône montre : pièces mobiles dessinées en jeu par un renderer. */
		private final Map<TextureSlot, Material> itemTextures = new LinkedHashMap<>();

		private Builder(Block block) {
			this.block = block;
			this.templates = block;
		}

		/** Rôles propres : {@code #<rôle>} → texture {@code <bloc>_<rôle>} (et ses paliers). */
		public Builder roles(String... roles) {
			this.roles = roles.clone();
			return this;
		}

		/** Particule (casse, pas) prise au rôle propre ou à la matière SE {@code role} ; {@code null} (défaut) : le panneau commun. */
		public Builder particle(@Nullable String role) {
			this.particleRole = role;
			return this;
		}

		/**
		 * Variante (ORDRE §3) : gabarits {@code template_<modèle>_*} (et icône) du bloc {@code model}, même empreinte ; les rôles
		 * restent ceux de ce bloc ({@code <variante>_<rôle>}).
		 */
		public Builder templatesOf(Block model) {
			this.templates = model;
			return this;
		}

		/**
		 * Rôles d'une variante ({@link #templatesOf}) qui gardent la texture du bloc modèle ({@code <modèle>_<rôle>}, paliers compris),
		 * au lieu d'une copie à son nom. Chacun doit être dans {@link #roles}.
		 */
		public Builder sharedRoles(String... shared) {
			this.sharedRoles = Set.of(shared);
			return this;
		}

		/**
		 * Pièces mobiles de {@code part} montrées par la seule icône (tête d'une tourelle, {@code multicell_models.py item --with}) : ses
		 * rôles {@code #<rôle>} → {@code <part>_<rôle>}, matières SE à leur nom.
		 */
		public Builder itemPieces(String part, String... pieceRoles) {
			for (String role : pieceRoles) {
				itemTextures.put(TextureSlot.create(role), material(SE_MATERIALS.contains(role) ? role : part + "_" + role));
			}
			return this;
		}

		/**
		 * État visible : propriété du bloc montrée par des variantes de gabarit ({@code template_<bloc>_<ijk>_<propriété>_<valeur>}),
		 * repos = valeur de l'état par défaut (gabarit de base).
		 */
		public Builder state(Property<?> property) {
			if (!block.defaultBlockState().hasProperty(property)) {
				throw new IllegalArgumentException("état visible " + property.getName() + " : pas une propriété de " + block);
			}
			this.state = VisibleState.of(block, property);
			return this;
		}

		/**
		 * État dessiné {@code name}, déduit de deux propriétés d'un bloc d'une case sans empreinte : {@code value} donne la valeur dessinée
		 * de chaque couple, celle de l'état par défaut étant le repos (gabarit de base) ; les autres, les variantes de gabarit
		 * {@code template_<bloc>_000_<name>_<valeur>}.
		 */
		public <A extends Comparable<A>, B extends Comparable<B>> Builder drawnState(String name, Property<A> first, Property<B> second,
			BiFunction<A, B, String> value) {
			this.state = VisibleState.of(block, name, first, second, value);
			return this;
		}

		/**
		 * Gabarits de débogage (bloc de test, ou gabarits provisoires d'un bloc en attente de son modèle) : seul emplacement
		 * {@code #debug} → {@code multicell_debug}, mêmes textures à tous les paliers détaillés (pas de {@code _partial} ni de
		 * {@code _damaged}) ; ni rôles propres ni particule de rôle.
		 */
		public Builder debug() {
			this.debug = true;
			return this;
		}

		public void create(BlockModelGenerators generators) {
			String name = BuiltInRegistries.BLOCK.getKey(block).getPath();
			if (debug) {
				if (roles.length > 0 || particleRole != null) {
					throw new IllegalArgumentException("gabarits de débogage de " + name + " : ni rôles propres ni particule de rôle");
				}
				Map<TextureSlot, Material> textures = new LinkedHashMap<>();
				textures.put(DEBUG, material("multicell_debug"));
				MultiCellModels.create(generators, block, templates, textures, textures.get(DEBUG), false, state, itemTextures);
				return;
			}
			Map<TextureSlot, Material> textures = new LinkedHashMap<>();
			textures.put(PANEL, material("machine_panel"));
			textures.put(PANEL_PORT, material("machine_panel_port"));
			textures.put(FRAME, material("machine_frame"));
			textures.put(COMMON, material("machine_parts"));
			// Matières SE : déclarées seulement si un gabarit du bloc les utilise (les modèles des blocs sans #se_* restent identiques à l'octet).
			for (String se : SE_MATERIALS) {
				if (templatesUse(BuiltInRegistries.BLOCK.getKey(templates).getPath(), se)) {
					textures.put(TextureSlot.create(se), material(se));
				}
			}
			if (!sharedRoles.isEmpty() && (templates == block || !List.of(roles).containsAll(sharedRoles))) {
				throw new IllegalArgumentException("rôles partagés de " + name + " : " + sharedRoles + ", sans bloc modèle ou hors des rôles");
			}
			Material particle = particleRole == null ? textures.get(PANEL) : SE_MATERIALS.contains(particleRole) ? material(particleRole) : null;
			for (String role : roles) {
				TextureSlot slot = TextureSlot.create(role);
				String owner = textureOwner(sharedRoles.contains(role) ? templates : block);
				textures.put(slot, material(owner + "_" + role));
				if (role.equals(particleRole)) {
					particle = textures.get(slot);
				}
			}
			if (particle == null) {
				throw new IllegalArgumentException("rôle de particule inconnu : " + particleRole + " (" + name + ")");
			}
			MultiCellModels.create(generators, block, templates, textures, particle, true, state, itemTextures);
		}
	}

	/**
	 * Préfixe des textures propres d'un bloc : son identifiant, ou celui de l'ancien bloc d'une case dont il est le successeur
	 * ({@link BlockSuccessors} : {@code oxygen_tank_1x2x1} → {@code oxygen_tank_<rôle>}). Les projets Blockbench et les peintres
	 * nomment ainsi les textures ; aucun rôle ne reprend le nom d'une texture de l'ancien cube ({@code _front}, {@code _side}…).
	 */
	private static String textureOwner(Block block) {
		Block predecessor = BlockSuccessors.predecessor(block);
		return BuiltInRegistries.BLOCK.getKey(predecessor != null ? predecessor : block).getPath();
	}

	/** Modèle d'une case et d'un palier, choisi par (case, orientation, palier, indice de la valeur de l'état visible). */
	@FunctionalInterface
	private interface CellVariant {
		MultiVariant get(int part, ShapeOrientation orientation, BuildStage stage, int value);
	}

	/** Modèle d'un bloc d'une case sans empreinte, choisi par (palier, indice de la valeur de l'état visible) ; non tourné. */
	@FunctionalInterface
	private interface StageVariant {
		MultiVariant get(BuildStage stage, int value);
	}

	/**
	 * État visible : {@code suffixes} de gabarit des valeurs dessinées ("" : le repos), {@code rest} le suffixe qu'aurait une variante du
	 * repos (interdite : le repos est le gabarit de base), {@code property} la propriété montrée ({@code null} : état déduit de deux
	 * propriétés, {@link Builder#drawnState}), {@code single} les états d'un bloc d'une case sans empreinte.
	 */
	private record VisibleState(String name, List<String> suffixes, String rest, @Nullable Property<?> property,
		Function<StageVariant, PropertyDispatch<MultiVariant>> single) {
		/** Valeurs de {@code property}, dans leur ordre. */
		static <T extends Comparable<T>> VisibleState of(Block block, Property<T> property) {
			T rest = block.defaultBlockState().getValue(property);
			List<T> values = property.getPossibleValues();
			List<String> suffixes = values.stream().map(value -> value.equals(rest) ? "" : suffix(property.getName(), property.getName(value))).toList();
			return new VisibleState(property.getName(), suffixes, suffix(property.getName(), property.getName(rest)), property,
				variant -> PropertyDispatch.initial(BuildStage.PROPERTY, property).generate((stage, value) -> variant.get(stage, values.indexOf(value))));
		}

		/** Valeurs distinctes de {@code value} sur tous les couples de {@code first} et {@code second}, le repos d'abord. */
		static <A extends Comparable<A>, B extends Comparable<B>> VisibleState of(Block block, String name, Property<A> first, Property<B> second,
			BiFunction<A, B, String> value) {
			Set<String> values = new LinkedHashSet<>();
			String rest = value.apply(block.defaultBlockState().getValue(first), block.defaultBlockState().getValue(second));
			values.add(rest);
			first.getPossibleValues().forEach(a -> second.getPossibleValues().forEach(b -> values.add(value.apply(a, b))));
			List<String> order = List.copyOf(values);
			return new VisibleState(name, order.stream().map(v -> v.equals(rest) ? "" : suffix(name, v)).toList(), suffix(name, rest), null,
				variant -> PropertyDispatch.initial(BuildStage.PROPERTY, first, second)
					.generate((stage, a, b) -> variant.get(stage, order.indexOf(value.apply(a, b)))));
		}

		private static String suffix(String name, String value) {
			return "_" + name + "_" + value;
		}
	}

	private static Footprint footprint(Block block) {
		return block instanceof FootprintBlock footprint ? footprint.spec().footprint() : SINGLE_CELL;
	}

	private static void create(BlockModelGenerators generators, Block block, Block templates, Map<TextureSlot, Material> slots,
		Material particle, boolean stageTextures, @Nullable VisibleState state, Map<TextureSlot, Material> itemTextures) {
		// Null : bloc d'une case sans empreinte (ses propres propriétés d'orientation).
		MultiCellSpec spec = block instanceof FootprintBlock footprintBlock ? footprintBlock.spec() : null;
		Footprint footprint = footprint(block);
		if (templates instanceof FootprintBlock != (spec != null) || !footprint(templates).equals(footprint)) {
			throw new IllegalArgumentException("gabarits de " + templates + " : pas un bloc de même empreinte que " + block);
		}
		String name = BuiltInRegistries.BLOCK.getKey(block).getPath();
		String source = BuiltInRegistries.BLOCK.getKey(templates).getPath();
		if (state != null && spec != null && state.property() == null) {
			throw new IllegalArgumentException("état dessiné " + state.name() + " de " + name + " : réservé aux blocs d'une case sans empreinte");
		}
		if (state != null && footprint.parts() > 1 && !spec.visualCellsDeclared()) {
			throw new IllegalStateException("bloc de plusieurs cases à état visible " + state.name() + " sans visualCells déclaré (" + name
				+ ") : l'état serait écrit sur toute l'empreinte");
		}
		List<String> suffixes = state == null ? List.of() : state.suffixes();
		rejectAbsentTemplates(footprint, source);
		TextureSlot[] required = java.util.stream.Stream.concat(slots.keySet().stream(), java.util.stream.Stream.of(TextureSlot.PARTICLE))
			.toArray(TextureSlot[]::new);
		TextureMapping base = new TextureMapping();
		slots.forEach(base::put);
		base.put(TextureSlot.PARTICLE, particle);
		TextureMapping frame = new TextureMapping();
		slots.keySet().forEach(slot -> frame.put(slot, FRAME_TEXTURE));
		frame.put(TextureSlot.PARTICLE, FRAME_TEXTURE);
		int parts = footprint.parts();
		int values = Math.max(1, suffixes.size());
		// [palier][case][indice de la valeur de l'état visible] ; sans état visible, une seule « valeur ».
		Identifier[][][] models = new Identifier[BuildStage.values().length][parts][values];
		boolean[] frameTemplate = new boolean[parts];
		// Valeurs de l'état visible qui n'ont encore de gabarit dans aucune case.
		Set<String> undrawn = new LinkedHashSet<>(suffixes);
		undrawn.remove("");
		for (int part = 0; part < parts; part++) {
			String cell = "" + footprint.x(part) + footprint.y(part) + footprint.z(part);
			String template = "template_" + source + "_" + cell;
			if (footprint.interior(part)) {
				if (exists(template)) {
					throw new IllegalStateException("case intérieure " + cell + " de " + source + " : gabarit présent (attendu : modèle vide)");
				}
				for (BuildStage stage : BuildStage.values()) {
					java.util.Arrays.fill(models[stage.ordinal()][part], EMPTY);
				}
				continue;
			}
			if (!exists(template)) {
				throw new IllegalStateException("gabarit manquant : models/block/" + template + ".json (" + name + ", case " + cell + ")");
			}
			if (state != null && exists(template + state.rest())) {
				throw new IllegalStateException("variante du repos " + template + state.rest() + " : le repos est le gabarit de base");
			}
			Identifier cellModel = SpaceCraft.id("block/" + name + "_" + cell);
			ModelTemplate normal = template(template, required);
			ModelTemplate unlit = exists(template + "_unlit") ? template(template + "_unlit", required) : normal;
			Identifier complete = normal.create(cellModel, base, generators.modelOutput);
			Identifier partial = unlit.create(cellModel.withSuffix("_partial"), stageTextures ? suffixed(base, "_partial") : base,
				generators.modelOutput);
			Identifier damaged = normal.create(cellModel.withSuffix("_damaged"), stageTextures ? suffixed(base, "_damaged") : base,
				generators.modelOutput);
			Identifier frameModel = null;
			if (exists(template + "_frame")) {
				frameTemplate[part] = true;
				frameModel = template(template + "_frame", required).create(cellModel.withSuffix("_frame"), frame, generators.modelOutput);
			}
			for (int value = 0; value < values; value++) {
				String suffix = suffixes.isEmpty() ? "" : suffixes.get(value);
				Identifier stateComplete = complete;
				Identifier stateDamaged = damaged;
				if (!suffix.isEmpty() && exists(template + suffix)) {
					if (spec != null && !spec.visualCell(part)) {
						throw new IllegalStateException("variante d'état " + template + suffix + " sur une case hors de visualCells (" + name + ")");
					}
					undrawn.remove(suffix);
					ModelTemplate variant = template(template + suffix, required);
					stateComplete = variant.create(cellModel.withSuffix(suffix), base, generators.modelOutput);
					stateDamaged = variant.create(cellModel.withSuffix(suffix + "_damaged"), stageTextures ? suffixed(base, "_damaged") : base,
						generators.modelOutput);
				}
				models[BuildStage.COMPLETE.ordinal()][part][value] = stateComplete;
				models[BuildStage.PARTIAL.ordinal()][part][value] = partial;
				models[BuildStage.DAMAGED.ordinal()][part][value] = stateDamaged;
				models[BuildStage.FRAME.ordinal()][part][value] = frameModel;
			}
		}
		if (!undrawn.isEmpty()) {
			throw new IllegalStateException("état visible " + state.name() + " de " + name + " : aucun gabarit template_" + source + "_<case> en "
				+ undrawn + " (la valeur se verrait comme le repos)");
		}
		BlockModelDefinitionGenerator states = block instanceof FootprintBlock footprintBlock
			? footprintStates(block, footprintBlock, models, frameTemplate, state) : singleStates(block, models, frameTemplate[0], state);
		generators.blockStateOutput.accept(LAZY_ROTATION ? new MultiCellPartGenerator(states, lazyModels(models)) : states);
		// Sans objet (tête d'articulation), ou objet qui pose encore l'ancien bloc du couple : pas de modèle d'objet.
		if (!(block.asItem() instanceof BlockItem item) || item.getBlock() != block) {
			return;
		}
		String itemTemplate = "template_" + source + "_item";
		TextureMapping icon = base;
		TextureSlot[] iconSlots = required;
		if (!itemTextures.isEmpty()) {
			Map<TextureSlot, Material> all = new LinkedHashMap<>(slots);
			all.putAll(itemTextures);
			icon = new TextureMapping();
			all.forEach(icon::put);
			icon.put(TextureSlot.PARTICLE, particle);
			iconSlots = java.util.stream.Stream.concat(all.keySet().stream(), java.util.stream.Stream.of(TextureSlot.PARTICLE)).toArray(TextureSlot[]::new);
		}
		Identifier itemModel = exists(itemTemplate)
			? template(itemTemplate, iconSlots).create(SpaceCraft.id("block/" + name + "_item"), icon, generators.modelOutput)
			: models[BuildStage.COMPLETE.ordinal()][footprint.mainPart()][Math.max(0, suffixes.indexOf(""))];
		generators.registerSimpleItemModel(block, itemModel);
	}

	/** États d'un bloc à empreinte : {@code [part,] orientation, build_stage[, état visible]}. */
	private static BlockModelDefinitionGenerator footprintStates(Block block, FootprintBlock footprintBlock, Identifier[][][] models,
		boolean[] frameTemplate, @Nullable VisibleState state) {
		Footprint footprint = footprintBlock.spec().footprint();
		IntegerProperty partProperty = footprintBlock.partProperty();
		// Empreinte d'une case (bloc d'une case refait en relief) : 24 orientations × paliers ; squelette = cube de treillis de tous les
		// blocs d'une case (le masque de cage d'une case seule a ses six faces), sauf gabarit _frame propre. Plusieurs cases : cage.
		CellVariant variant = (part, orientation, stage, value) -> {
			if (stage == BuildStage.FRAME && !frameTemplate[part]) {
				return BlockModelGenerators.plainVariant(partProperty == null ? FRAME_CUBE : cageModel(footprint.cageMask(orientation, part)));
			}
			return rotated(BlockModelGenerators.plainVariant(models[stage.ordinal()][part][value]), orientation);
		};
		return MultiVariantGenerator.dispatch(block).with(dispatch(partProperty, state == null ? null : state.property(), variant));
	}

	/**
	 * États d'un bloc d'une case sans empreinte : {@code build_stage[, état visible]}, puis la rotation de ses propres propriétés
	 * d'orientation sur tous les paliers, squelette compris (cube de treillis, ou gabarit {@code _frame} d'une collision réduite).
	 */
	private static BlockModelDefinitionGenerator singleStates(Block block, Identifier[][][] models, boolean frameTemplate,
		@Nullable VisibleState state) {
		StageVariant variant = (stage, value) -> BlockModelGenerators.plainVariant(stage == BuildStage.FRAME && !frameTemplate ? FRAME_CUBE
			: models[stage.ordinal()][0][value]);
		MultiVariantGenerator states = MultiVariantGenerator.dispatch(block).with(state == null
			? PropertyDispatch.initial(BuildStage.PROPERTY).generate(stage -> variant.get(stage, 0)) : state.single().apply(variant));
		PropertyDispatch<VariantMutator> orientation = ModModelProvider.orientationDispatch(block);
		return orientation == null ? states : states.with(orientation);
	}

	/**
	 * Empreinte creuse (COCKPIT_L_DESIGN §4.1) : une case absente n'a ni état, ni modèle, ni entrée L2 ; <b>tout</b> fichier
	 * {@code template_<source>_<ijk>(_<suffixe>)?.json} écrit pour elle (de base, {@code _unlit}, {@code _frame}, variante d'état ou
	 * tout autre suffixe) est une erreur. Même parcours du dossier des modèles que {@link #templatesUse}.
	 */
	private static void rejectAbsentTemplates(Footprint footprint, String source) {
		if (!footprint.hollow()) {
			return;
		}
		List<String> absent = new java.util.ArrayList<>();
		for (int z = 0; z < footprint.sizeZ(); z++) {
			for (int y = 0; y < footprint.sizeY(); y++) {
				for (int x = 0; x < footprint.sizeX(); x++) {
					if (!footprint.inside(x, y, z)) {
						absent.add("" + x + y + z);
					}
				}
			}
		}
		Pattern file = Pattern.compile("template_" + Pattern.quote(source) + "_(" + String.join("|", absent) + ")(_.*)?\\.json");
		List<String> found = modelFiles().stream().map(f -> f.getFileName().toString()).filter(name -> file.matcher(name).matches())
			.sorted().toList();
		if (!found.isEmpty()) {
			throw new IllegalStateException("cases absentes " + String.join(" ", absent) + " de " + source + " : gabarits " + found
				+ " présents (une case absente n'a aucun modèle)");
		}
	}

	/**
	 * Modèles des cases passés par {@link #rotated} (identité comprise) : tous les identifiants non nuls de
	 * {@code models[palier][case][valeur]}, sauf {@link #EMPTY} (cases intérieures : aucun élément, aucun quad à gagner ; reste vanilla).
	 * Les cages et le cube de treillis, jamais tournés, n'y sont pas.
	 */
	private static Set<Identifier> lazyModels(Identifier[][][] models) {
		Set<Identifier> lazy = new LinkedHashSet<>();
		for (Identifier[][] stage : models) {
			for (Identifier[] part : stage) {
				for (Identifier model : part) {
					if (model != null && !model.equals(EMPTY)) {
						lazy.add(model);
					}
				}
			}
		}
		return lazy;
	}

	/** Dispatch des états : {@code [part,] orientation, build_stage[, état visible]}. */
	private static PropertyDispatch<MultiVariant> dispatch(@Nullable IntegerProperty part, @Nullable Property<?> state, CellVariant variant) {
		if (state == null) {
			return part == null
				? PropertyDispatch.initial(FootprintBlock.ORIENTATION, BuildStage.PROPERTY).generate((o, s) -> variant.get(0, o, s, 0))
				: PropertyDispatch.initial(part, FootprintBlock.ORIENTATION, BuildStage.PROPERTY).generate((p, o, s) -> variant.get(p, o, s, 0));
		}
		return statedDispatch(part, state, variant);
	}

	private static <T extends Comparable<T>> PropertyDispatch<MultiVariant> statedDispatch(@Nullable IntegerProperty part, Property<T> state,
		CellVariant variant) {
		List<T> values = state.getPossibleValues();
		return part == null
			? PropertyDispatch.initial(FootprintBlock.ORIENTATION, BuildStage.PROPERTY, state)
				.generate((o, s, v) -> variant.get(0, o, s, values.indexOf(v)))
			: PropertyDispatch.initial(part, FootprintBlock.ORIENTATION, BuildStage.PROPERTY, state)
				.generate((p, o, s, v) -> variant.get(p, o, s, values.indexOf(v)));
	}

	/** Variante tournée par les quadrants (x, y, z) de l'orientation, rotations nulles omises. */
	private static MultiVariant rotated(MultiVariant variant, ShapeOrientation orientation) {
		Quadrant[] rotation = orientation.modelRotation();
		MultiVariant result = variant;
		if (rotation[0] != Quadrant.R0) {
			result = result.with(VariantMutator.X_ROT.withValue(rotation[0]));
		}
		if (rotation[1] != Quadrant.R0) {
			result = result.with(VariantMutator.Y_ROT.withValue(rotation[1]));
		}
		if (rotation[2] != Quadrant.R0) {
			result = result.with(VariantMutator.Z_ROT.withValue(rotation[2]));
		}
		return result;
	}

	private static ModelTemplate template(String name, TextureSlot[] required) {
		return new ModelTemplate(Optional.of(SpaceCraft.id("block/" + name)), Optional.empty(), required);
	}

	/** Un gabarit {@code template_<source>_<ijk>*.json} référence-t-il l'emplacement {@code #<slot>} (élément ou texture) ? */
	static boolean templatesUse(String source, String slot) {
		Pattern file = Pattern.compile("template_" + Pattern.quote(source) + "_\\d{3}.*\\.json");
		String needle = "\"#" + slot + "\"";
		return modelFiles().stream().filter(f -> file.matcher(f.getFileName().toString()).matches()).anyMatch(f -> {
			try {
				return java.nio.file.Files.readString(f).contains(needle);
			} catch (java.io.IOException e) {
				throw new java.io.UncheckedIOException(e);
			}
		});
	}

	/** Fichiers du dossier {@code assets/spacecraft/models/block} des ressources du mod (liste vide s'il manque). */
	private static List<java.nio.file.Path> modelFiles() {
		return FabricLoader.getInstance().getModContainer(SpaceCraft.MOD_ID)
			.flatMap(container -> container.findPath("assets/" + SpaceCraft.MOD_ID + "/models/block"))
			.map(dir -> {
				try (java.util.stream.Stream<java.nio.file.Path> files = java.nio.file.Files.list(dir)) {
					return files.toList();
				} catch (java.io.IOException e) {
					throw new java.io.UncheckedIOException(e);
				}
			}).orElse(List.of());
	}

	/** Le gabarit {@code models/block/<name>.json} existe-t-il dans les ressources du mod ? */
	private static boolean exists(String name) {
		return FabricLoader.getInstance().getModContainer(SpaceCraft.MOD_ID)
			.flatMap(container -> container.findPath("assets/" + SpaceCraft.MOD_ID + "/models/block/" + name + ".json"))
			.isPresent();
	}

	/** Mêmes emplacements, textures {@code <texture><suffixe>} (copie : {@code updateSlots} modifie en place). */
	private static TextureMapping suffixed(TextureMapping textures, String suffix) {
		return textures.copyAndUpdate(TextureSlot.create("spacecraft_multicell_copy"), FRAME_TEXTURE)
			.updateSlots((slot, material) -> new Material(material.sprite().withSuffix(suffix), material.forceTranslucent()));
	}
}
