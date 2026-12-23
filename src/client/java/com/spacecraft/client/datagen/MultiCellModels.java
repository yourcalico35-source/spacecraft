package com.spacecraft.client.datagen;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.math.Quadrant;
import com.spacecraft.SpaceCraft;
import com.spacecraft.content.block.armor.shape.ShapeOrientation;
import com.spacecraft.content.block.multicell.Footprint;
import com.spacecraft.content.block.multicell.FootprintBlock;
import com.spacecraft.grid.construction.BuildStage;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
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
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;
import org.jspecify.annotations.Nullable;

/**
 * Modèles des blocs à empreinte (MULTICELL_DESIGN, décision 6) à partir des <b>gabarits par case</b> écrits à la main
 * ({@code models/block/template_<bloc>_<ijk>.json}, contrôlés par {@code tools/multicell_models.py check}).
 *
 * <ul>
 *   <li>Textures : emplacements communs implicites ({@code #panel} → {@code machine_panel}, {@code #panel_port} →
 *       {@code machine_panel_port}, {@code #frame} → {@code machine_frame}, {@code #common} → {@code machine_parts},
 *       matières SE {@code #se_plate}, {@code #se_dark}, {@code #se_chrome}, {@code #se_copper}, {@code #se_hazard},
 *       {@code #se_grate}, {@code #se_vent}, {@code #se_port} → la texture de même nom ({@code tools/block_art.py} ; déclarés
 *       seulement pour les blocs dont un gabarit les utilise),
 *       {@code particle} → celle de {@code #panel}, ou d'un rôle propre : {@link #createWithParticle}) et rôles propres
 *       {@code #<rôle>} → {@code <bloc>_<rôle>}.</li>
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
 *       variante du repos existe, si une variante tombe sur une case hors de {@code visualCells}, ou si un bloc de plusieurs cases
 *       n'a pas déclaré {@code visualCells}.</li>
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

	/** Bloc à empreinte à textures standard : communes implicites et rôles propres {@code <bloc>_<rôle>} ; particule du panneau. */
	public static void create(BlockModelGenerators generators, Block block, String... roles) {
		of(block).roles(roles).create(generators);
	}

	/**
	 * Comme {@link #create(BlockModelGenerators, Block, String...)}, la particule (casse, pas) prise au rôle propre
	 * {@code particleRole} (kit de survie : la tôle ambre du coffre) ; {@code null} : le panneau commun.
	 */
	public static void createWithParticle(BlockModelGenerators generators, Block block, @Nullable String particleRole, String... roles) {
		of(block).particle(particleRole).roles(roles).create(generators);
	}

	/** Génération pas à pas d'un bloc à empreinte (rôles, particule, variante d'un autre bloc, état visible). */
	public static Builder of(Block block) {
		return new Builder(block);
	}

	/** Bloc de test : gabarits de débogage, texture {@code multicell_debug} à tous les paliers détaillés. */
	public static void createDebug(BlockModelGenerators generators, Block block) {
		of(block).debug().create(generators);
	}

	/**
	 * Options d'un bloc à empreinte : {@link #roles}, {@link #particle}, {@link #templatesOf}, {@link #state}, {@link #debug}, puis
	 * {@link #create}.
	 */
	public static final class Builder {
		private final Block block;
		private Block templates;
		private @Nullable String particleRole;
		private String[] roles = new String[0];
		private Set<String> sharedRoles = Set.of();
		private @Nullable Property<?> state;
		private boolean debug;

		private Builder(Block block) {
			this.block = block;
			this.templates = block;
		}

		/** Rôles propres : {@code #<rôle>} → texture {@code <bloc>_<rôle>} (et ses paliers). */
		public Builder roles(String... roles) {
			this.roles = roles.clone();
			return this;
		}

		/** Particule (casse, pas) prise au rôle propre {@code role} ; {@code null} (défaut) : le panneau commun. */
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
		 * État visible : propriété du bloc montrée par des variantes de gabarit ({@code template_<bloc>_<ijk>_<propriété>_<valeur>}),
		 * repos = valeur de l'état par défaut (gabarit de base).
		 */
		public Builder state(Property<?> property) {
			this.state = property;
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
			if (state != null && !block.defaultBlockState().hasProperty(state)) {
				throw new IllegalArgumentException("état visible " + state.getName() + " : pas une propriété de " + name);
			}
			if (debug) {
				if (roles.length > 0 || particleRole != null) {
					throw new IllegalArgumentException("gabarits de débogage de " + name + " : ni rôles propres ni particule de rôle");
				}
				Map<TextureSlot, Material> textures = new LinkedHashMap<>();
				textures.put(DEBUG, material("multicell_debug"));
				MultiCellModels.create(generators, block, templates, textures, DEBUG, false, state);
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
			TextureSlot particle = PANEL;
			for (String role : roles) {
				TextureSlot slot = TextureSlot.create(role);
				String owner = sharedRoles.contains(role) ? BuiltInRegistries.BLOCK.getKey(templates).getPath() : name;
				textures.put(slot, material(owner + "_" + role));
				if (role.equals(particleRole)) {
					particle = slot;
				}
			}
			if (particleRole != null && particle == PANEL) {
				throw new IllegalArgumentException("rôle de particule inconnu : " + particleRole + " (" + name + ")");
			}
			MultiCellModels.create(generators, block, templates, textures, particle, true, state);
		}
	}

	/** Modèle d'une case et d'un palier, choisi par (case, orientation, palier, indice de la valeur de l'état visible). */
	@FunctionalInterface
	private interface CellVariant {
		MultiVariant get(int part, ShapeOrientation orientation, BuildStage stage, int value);
	}

	private static void create(BlockModelGenerators generators, Block block, Block templates, Map<TextureSlot, Material> slots,
		TextureSlot particle, boolean stageTextures, @Nullable Property<?> state) {
		if (!(block instanceof FootprintBlock footprintBlock)) {
			throw new IllegalArgumentException("pas un bloc à empreinte : " + block);
		}
		if (!(templates instanceof FootprintBlock model) || !model.spec().footprint().equals(footprintBlock.spec().footprint())) {
			throw new IllegalArgumentException("gabarits de " + templates + " : pas un bloc à empreinte de même taille que " + block);
		}
		String name = BuiltInRegistries.BLOCK.getKey(block).getPath();
		String source = BuiltInRegistries.BLOCK.getKey(templates).getPath();
		Footprint footprint = footprintBlock.spec().footprint();
		if (state != null && footprint.parts() > 1 && !footprintBlock.spec().visualCellsDeclared()) {
			throw new IllegalStateException("bloc de plusieurs cases à état visible " + state.getName() + " sans visualCells déclaré (" + name
				+ ") : l'état serait écrit sur toute l'empreinte");
		}
		List<String> suffixes = stateSuffixes(block, state);
		rejectAbsentTemplates(footprint, source);
		TextureSlot[] required = java.util.stream.Stream.concat(slots.keySet().stream(), java.util.stream.Stream.of(TextureSlot.PARTICLE))
			.toArray(TextureSlot[]::new);
		TextureMapping base = new TextureMapping();
		slots.forEach(base::put);
		base.put(TextureSlot.PARTICLE, slots.get(particle));
		TextureMapping frame = new TextureMapping();
		slots.keySet().forEach(slot -> frame.put(slot, FRAME_TEXTURE));
		frame.put(TextureSlot.PARTICLE, FRAME_TEXTURE);
		int parts = footprint.parts();
		int values = Math.max(1, suffixes.size());
		// [palier][case][indice de la valeur de l'état visible] ; sans état visible, une seule « valeur ».
		Identifier[][][] models = new Identifier[BuildStage.values().length][parts][values];
		boolean[] frameTemplate = new boolean[parts];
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
			if (state != null && exists(template + restSuffix(block, state))) {
				throw new IllegalStateException("variante du repos " + template + restSuffix(block, state) + " : le repos est le gabarit de base");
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
					if (!footprintBlock.spec().visualCell(part)) {
						throw new IllegalStateException("variante d'état " + template + suffix + " sur une case hors de visualCells (" + name + ")");
					}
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
		IntegerProperty partProperty = footprintBlock.partProperty();
		// Empreinte d'une case (bloc d'une case refait en relief) : 24 orientations × paliers ; squelette = cube de treillis de tous les
		// blocs d'une case (le masque de cage d'une case seule a ses six faces), sauf gabarit _frame propre. Plusieurs cases : cage.
		CellVariant variant = (part, orientation, stage, value) -> {
			if (stage == BuildStage.FRAME && !frameTemplate[part]) {
				return BlockModelGenerators.plainVariant(partProperty == null ? FRAME_CUBE : cageModel(footprint.cageMask(orientation, part)));
			}
			return rotated(BlockModelGenerators.plainVariant(models[stage.ordinal()][part][value]), orientation);
		};
		BlockModelDefinitionGenerator states = MultiVariantGenerator.dispatch(block).with(dispatch(partProperty, state, variant));
		generators.blockStateOutput.accept(LAZY_ROTATION ? new MultiCellPartGenerator(states, lazyModels(models)) : states);
		String itemTemplate = "template_" + source + "_item";
		Identifier item = exists(itemTemplate)
			? template(itemTemplate, required).create(SpaceCraft.id("block/" + name + "_item"), base, generators.modelOutput)
			: models[BuildStage.COMPLETE.ordinal()][footprint.mainPart()][Math.max(0, suffixes.indexOf(""))];
		generators.registerSimpleItemModel(block, item);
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

	/**
	 * Suffixes des variantes d'état, dans l'ordre des valeurs de la propriété ({@code _<propriété>_<valeur>}, "" pour le repos) ; liste
	 * vide sans état visible.
	 */
	private static List<String> stateSuffixes(Block block, @Nullable Property<?> state) {
		return state == null ? List.of() : suffixes(state, block.defaultBlockState().getValue(state));
	}

	private static <T extends Comparable<T>> List<String> suffixes(Property<T> state, Comparable<?> rest) {
		return state.getPossibleValues().stream().map(value -> value.equals(rest) ? "" : "_" + state.getName() + "_" + state.getName(value))
			.toList();
	}

	/** Suffixe qu'aurait une variante du repos (interdite : le repos est le gabarit de base). */
	private static String restSuffix(Block block, Property<?> state) {
		return "_" + state.getName() + "_" + valueName(state, block.defaultBlockState().getValue(state));
	}

	private static <T extends Comparable<T>> String valueName(Property<T> state, Comparable<?> value) {
		return state.getName(state.getValueClass().cast(value));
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
