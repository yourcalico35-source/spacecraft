package com.spacecraft.test;

import com.spacecraft.content.block.SEBlock;
import com.spacecraft.content.block.mech.WheelSuspensionBlock;
import com.spacecraft.content.blockentity.BatteryBlockEntity;
import com.spacecraft.content.blockentity.SEBlockEntity;
import com.spacecraft.content.blockentity.mech.WheelSuspensionBlockEntity;
import com.spacecraft.content.blockentity.mech.WheelSuspensionBlockEntity.WheelState;
import com.spacecraft.content.item.ConstructionToolItem;
import com.spacecraft.core.definition.BlockDefinitions;
import com.spacecraft.core.definition.ConstructionDefinition;
import com.spacecraft.core.definition.ConstructionDefinition.ComponentGroup;
import com.spacecraft.core.definition.ConstructionDefinitions;
import com.spacecraft.core.definition.ConstructionDefinitions.Category;
import com.spacecraft.grid.GridContext;
import com.spacecraft.grid.GridMembership;
import com.spacecraft.logic.ActionArg;
import com.spacecraft.logic.ActionService;
import com.spacecraft.logic.ActionSlot;
import com.spacecraft.logic.ActionTarget;
import com.spacecraft.logic.Agent;
import com.spacecraft.logic.BlockActions;
import com.spacecraft.logic.CommonFields;
import com.spacecraft.logic.GridActions;
import com.spacecraft.logic.PropertyDef;
import com.spacecraft.logic.PropertyRegistry;
import com.spacecraft.logic.config.BlockConfigService;
import com.spacecraft.logic.config.ConfigField;
import com.spacecraft.logic.config.ConfigSchema;
import com.spacecraft.logic.config.ConfigType;
import com.spacecraft.logic.config.ConfigValue;
import com.spacecraft.network.payload.BlockConfigPayload;
import com.spacecraft.network.payload.ConstructionSelectPayload;
import com.spacecraft.registry.ModBlockEntities;
import com.spacecraft.registry.ModBlocks;
import com.spacecraft.registry.ModItems;
import com.spacecraft.ship.ShipEntity;
import com.spacecraft.ship.assembly.ShipAssembler;
import com.spacecraft.ship.assembly.ShipDisassembler;
import com.spacecraft.ship.assembly.ShipOperationResult;
import com.spacecraft.ship.math.AxisRotation;
import com.spacecraft.ship.math.ShipTransform;
import com.spacecraft.ship.physics.BlockMass;
import com.spacecraft.ship.wheel.WheelParams;
import com.spacecraft.ship.wheel.WheelSize;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.material.PushReaction;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;

/**
 * Contenu des roues (WHEELS_DESIGN, lot R1, sans physique) : pose et orientations, haut et bas refusés, contrat du bloc (catégorie,
 * liste de construction, masse, tag de grille, poussée), réglages (NBT, étiquette de mise à jour, écran générique, bornes, champ
 * d'état en lecture seule), énergie (demande horodatée, drainage réel de la batterie), assemblage en vaisseau et désassemblage,
 * désassemblage d'un vaisseau couché refusé avec motif, actions et propriétés du terminal, frein à main.
 */
public class WheelContentGameTests {
	static BlockState wheel(WheelSize size, Direction mount) {
		return ModBlocks.wheelSuspension(size).defaultBlockState().setValue(WheelSuspensionBlock.MOUNT, mount);
	}

	private static WheelSuspensionBlockEntity placed(GameTestHelper helper, BlockPos pos, WheelSize size, Direction mount) {
		helper.setBlock(pos, wheel(size, mount));
		return helper.getBlockEntity(pos, WheelSuspensionBlockEntity.class);
	}

	private static ServerPlayer survivor(GameTestHelper helper, BlockPos feet, String name) {
		ServerPlayer player = ConstructionTests.player(helper, GameType.SURVIVAL, feet, name);
		player.getInventory().clearContent();
		return player;
	}

	private static BlockConfigService.Outcome configure(ServerPlayer player, int fieldId, ConfigValue value) {
		BlockConfigService.resetRate(player);
		return BlockConfigService.onConfig(player, new BlockConfigPayload(player.containerMenu.containerId, fieldId, value));
	}

	private static ActionService.Result act(SEBlockEntity source, ActionTarget target, String action, ActionArg arg) {
		GridContext context = source.gridContext();
		if (context == null) {
			throw new AssertionError("source hors de toute grille : " + source);
		}
		return ActionService.perform(context, new Agent.BlockAgent(source), new ActionSlot(target, action, arg));
	}

	private static ActionService.Result act(SEBlockEntity source, WheelSuspensionBlockEntity target, String action) {
		return act(source, new ActionTarget.BlockRef(target.blockId()), action, ActionArg.NONE);
	}

	// --- Pose et orientations ---------------------------------------------------------------------------------

	/**
	 * Pose par un joueur : la face cliquée si elle est horizontale (le carter se colle au flanc, la roue sort vers l'extérieur) ; sur
	 * le dessus ou le dessous, la face de montage regarde le joueur (jamais le haut ni le bas). Les trois tailles.
	 */
	@GameTest
	public void placementUsesClickedFaceOrFacesThePlayer(GameTestHelper helper) {
		ServerPlayer player = survivor(helper, new BlockPos(1, 1, 1), "wheel-placer");
		BlockPos clicked = helper.absolutePos(new BlockPos(3, 2, 3));
		for (WheelSize size : WheelSize.values()) {
			Block block = ModBlocks.wheelSuspension(size);
			ItemStack stack = new ItemStack(block.asItem());
			for (float yaw : new float[] {0.0F, 90.0F, 180.0F, 270.0F}) {
				player.setYRot(yaw);
				Direction looking = Direction.fromYRot(yaw);
				for (Direction face : Direction.values()) {
					BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(clicked), face, clicked, false);
					BlockPlaceContext context = new BlockPlaceContext(helper.getLevel(), player, InteractionHand.MAIN_HAND, stack, hit);
					BlockState state = block.getStateForPlacement(context);
					helper.assertTrue(state != null, "état de pose " + size.suffix() + " face " + face);
					Direction expected = face.getAxis().isHorizontal() ? face : looking.getOpposite();
					helper.assertValueEqual(state.getValue(WheelSuspensionBlock.MOUNT), expected,
						"face de montage " + size.suffix() + " (clic " + face + ", regard " + looking + ")");
				}
			}
		}
		ConstructionTests.remove(helper, player);
		helper.succeed();
	}

	/**
	 * Haut et bas refusés : la face de montage n'a que les quatre directions horizontales, la liste de construction ne les admet pas
	 * non plus, et l'outil de construction refuse de les imposer. Une face horizontale, elle, s'impose (rotation à la Space Engineers,
	 * lacet seul) : c'est celle du bloc posé.
	 */
	@GameTest
	public void upAndDownAreRefused(GameTestHelper helper) {
		Set<Direction> horizontals = EnumSet.of(Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST);
		ServerPlayer player = survivor(helper, new BlockPos(1, 1, 1), "wheel-tool");
		player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(ModItems.CONSTRUCTION_TOOL));
		for (WheelSize size : WheelSize.values()) {
			Block block = ModBlocks.wheelSuspension(size);
			helper.assertTrue(new java.util.HashSet<>(WheelSuspensionBlock.MOUNT.getPossibleValues()).equals(horizontals),
				"quatre faces de montage horizontales : " + WheelSuspensionBlock.MOUNT.getPossibleValues());
			helper.assertTrue(!block.defaultBlockState().hasProperty(SEBlock.FACING), "pas de FACING à six directions");
			helper.assertTrue(ConstructionDefinitions.get(block).allowedFacings().equals(horizontals), "liste de construction : horizontales seulement");
			for (Direction vertical : new Direction[] {Direction.UP, Direction.DOWN}) {
				helper.assertTrue(!ConstructionToolItem.select(player, InteractionHand.MAIN_HAND, net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block),
					(byte) vertical.ordinal()), "orientation " + vertical + " refusée par l'outil de construction");
			}
			helper.assertTrue(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND,
				net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block), ConstructionSelectPayload.AUTO), "orientation automatique acceptée");
			// Pose par l'outil : une face verticale imposée est ignorée (face cliquée), une face horizontale est appliquée.
			BlockPos clicked = helper.absolutePos(new BlockPos(3, 2, 3));
			BlockHitResult hit = new BlockHitResult(Vec3.atCenterOf(clicked), Direction.WEST, clicked, false);
			BlockPlaceContext context = new BlockPlaceContext(helper.getLevel(), player, InteractionHand.MAIN_HAND, new ItemStack(block.asItem()), hit);
			BlockState placed = ConstructionToolItem.placementState(block, context, Optional.of(Direction.UP));
			helper.assertTrue(placed != null && placed.getValue(WheelSuspensionBlock.MOUNT) == Direction.WEST, "outil : face cliquée " + placed);
			helper.assertTrue(ConstructionToolItem.select(player, InteractionHand.MAIN_HAND,
				net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block), (byte) Direction.EAST.ordinal()), "face est acceptée par l'outil");
			BlockState imposed = ConstructionToolItem.placementState(block, context, Optional.of(Direction.EAST));
			helper.assertTrue(imposed != null && imposed.getValue(WheelSuspensionBlock.MOUNT) == Direction.EAST, "outil : face imposée " + imposed);
		}
		ConstructionTests.remove(helper, player);
		helper.succeed();
	}

	/**
	 * Règles de rotation des vaisseaux et des plans : un quart de tour autour de la verticale tourne la face de montage ; un
	 * basculement qui la rendrait verticale n'est pas représentable (null : désassemblage et fusion couchés refusés), un basculement
	 * qui la laisse horizontale (autour de son propre axe) l'est.
	 */
	@GameTest
	public void rotationRulesKeepTheMountHorizontal(GameTestHelper helper) {
		AxisRotation yaw = AxisRotation.nearest(new Quaterniond().rotationY(Math.PI / 2));
		AxisRotation tiltAroundZ = AxisRotation.nearest(new Quaterniond().rotationZ(Math.PI / 2));
		// rotationAxis : Quaterniond#rotationX est faux dans le JOML livré avec le jeu (docs/api-26.1.md).
		AxisRotation tiltAroundX = AxisRotation.nearest(new Quaterniond().rotationAxis(Math.PI / 2, 1.0, 0.0, 0.0));
		for (WheelSize size : WheelSize.values()) {
			for (Direction mount : new Direction[] {Direction.NORTH, Direction.EAST, Direction.SOUTH, Direction.WEST}) {
				BlockState state = wheel(size, mount);
				BlockState turned = ShipDisassembler.rotate(state, yaw);
				Rotation turn = yaw.asYawRotation();
				helper.assertTrue(turn != null && turned != null && turned.equals(state.rotate(turn)), "quart de tour de " + mount + " : " + turned);
				helper.assertTrue(turned.getValue(WheelSuspensionBlock.MOUNT) != mount, "la face de montage a tourné");
				BlockState viaZ = ShipDisassembler.rotate(state, tiltAroundZ);
				BlockState viaX = ShipDisassembler.rotate(state, tiltAroundX);
				boolean alongX = mount.getAxis() == Direction.Axis.X;
				helper.assertTrue((viaZ == null) == alongX, "basculement autour de Z de " + mount + " : " + viaZ);
				helper.assertTrue((viaX == null) == (mount.getAxis() == Direction.Axis.Z), "basculement autour de X de " + mount + " : " + viaX);
				if (viaZ != null) {
					helper.assertValueEqual(viaZ.getValue(WheelSuspensionBlock.MOUNT), mount, "axe de roue inchangé autour de Z");
				}
			}
		}
		helper.succeed();
	}

	// --- Contrat du bloc ------------------------------------------------------------------------------------------

	/**
	 * Catégorie, liste de construction du plan (groupes, unité critique = moteur, temps), masse, tag de grille, poussée refusée, objet
	 * de bloc, blocs internes de rendu sans objet.
	 */
	@GameTest
	public void contentContract(GameTestHelper helper) {
		Item steel = ModItems.STEEL_PLATE;
		Item construction = ModItems.CONSTRUCTION_COMPONENT;
		Item small = ModItems.SMALL_STEEL_TUBE;
		Item large = ModItems.LARGE_STEEL_TUBE;
		Item grid = ModItems.METAL_GRID;
		Item motor = ModItems.MOTOR;
		List<List<ComponentGroup>> lists = List.of(
			List.of(new ComponentGroup(steel, 2), new ComponentGroup(construction, 2), new ComponentGroup(small, 2), new ComponentGroup(large, 1),
				new ComponentGroup(motor, 1), new ComponentGroup(steel, 1)),
			List.of(new ComponentGroup(steel, 3), new ComponentGroup(construction, 3), new ComponentGroup(small, 3), new ComponentGroup(large, 2),
				new ComponentGroup(motor, 2), new ComponentGroup(steel, 2)),
			List.of(new ComponentGroup(steel, 5), new ComponentGroup(construction, 4), new ComponentGroup(small, 4), new ComponentGroup(large, 3),
				new ComponentGroup(grid, 2), new ComponentGroup(motor, 4), new ComponentGroup(steel, 3)));
		float[] seconds = {6.0F, 9.0F, 14.0F};
		double[] masses = {600.0, 1600.0, 3600.0};
		int[] motorCounts = {1, 2, 4};
		for (WheelSize size : WheelSize.values()) {
			Block block = ModBlocks.wheelSuspension(size);
			String label = size.suffix();
			helper.assertTrue(ModBlocks.WHEELS.contains(block), "liste WHEELS : " + label);
			ConstructionDefinition definition = ConstructionDefinitions.get(block);
			helper.assertTrue(ConstructionDefinitions.isDeclared(block) && !ConstructionDefinitions.isHidden(block), "déclaré, dans la palette : " + label);
			helper.assertTrue(definition.groups().equals(lists.get(size.ordinal())), "liste de composants " + label + " : " + definition.groups());
			helper.assertValueEqual(definition.buildSeconds(), seconds[size.ordinal()], "temps de soudure " + label);
			// Unité critique : la dernière unité du groupe « moteur » (seuil de fonctionnement).
			int criticalIndex = -1;
			int unit = 0;
			for (ComponentGroup group : definition.groups()) {
				unit += group.count();
				if (group.item() == motor) {
					criticalIndex = unit - 1;
				}
			}
			helper.assertValueEqual(definition.criticalUnit(), criticalIndex, "unité critique = moteur " + label);
			helper.assertValueEqual(definition.unit(definition.criticalUnit()), motor, "objet critique " + label);
			helper.assertTrue(definition.criticalIntegrity() < definition.maxIntegrity(), "plaque finale après le seuil " + label);
			helper.assertValueEqual(motorCounts[size.ordinal()], definition.groups().stream().filter(group -> group.item() == motor).findFirst().orElseThrow().count(),
				"moteurs " + label);
			Category category = ConstructionDefinitions.declared().stream().filter(entry -> entry.block() == block).findFirst().orElseThrow().category();
			helper.assertValueEqual(category, Category.MECHANICAL, "catégorie " + label);
			helper.assertValueEqual(BlockMass.of(block.defaultBlockState()), masses[size.ordinal()], "masse " + label);
			helper.assertValueEqual(BlockMass.of(block.defaultBlockState()), size.definition().massKg(), "masse = définition " + label);
			helper.assertTrue(block.defaultBlockState().is(GridMembership.GRID_MEMBER), "tag grid_member " + label);
			helper.assertValueEqual(block.defaultBlockState().getPistonPushReaction(), PushReaction.BLOCK, "poussée refusée " + label);
			helper.assertTrue(block.defaultBlockState().hasBlockEntity() && ModBlockEntities.WHEEL_SUSPENSION.isValid(block.defaultBlockState()),
				"block entity commune " + label);
			helper.assertTrue(block.asItem() != net.minecraft.world.item.Items.AIR, "objet de bloc " + label);
		}
		for (Block part : ModBlocks.WHEEL_PARTS) {
			helper.assertTrue(part.asItem() == net.minecraft.world.item.Items.AIR, "pièce interne sans objet : " + part);
			helper.assertTrue(!ConstructionDefinitions.isDeclared(part), "pièce interne hors palette : " + part);
			helper.assertTrue(!ModBlocks.WHEELS.contains(part), "pièce interne hors de WHEELS");
		}
		helper.succeed();
	}

	// --- Réglages -----------------------------------------------------------------------------------------------

	/** Valeurs d'usine par taille, relues du tableau « Réglages par roue ». */
	@GameTest
	public void freshWheelHasFactoryDefaults(GameTestHelper helper) {
		BlockPos[] positions = {new BlockPos(1, 1, 1), new BlockPos(3, 1, 1), new BlockPos(5, 1, 1)};
		for (WheelSize size : WheelSize.values()) {
			WheelSuspensionBlockEntity wheel = placed(helper, positions[size.ordinal()], size, Direction.SOUTH);
			helper.assertValueEqual(wheel.params(), WheelParams.defaults(size), "réglages d'usine " + size.suffix());
			helper.assertValueEqual(wheel.size(), size, "taille");
			helper.assertValueEqual(wheel.mount(), Direction.SOUTH, "face de montage");
			helper.assertValueEqual(wheel.params().travel(), size.definition().maxTravel(), "course par défaut = maximum");
			helper.assertValueEqual(wheel.params().maxSpeed(), size.definition().defaultMaxSpeed(), "vitesse par défaut");
			helper.assertValueEqual(wheel.params().maxSteerDeg(), size.definition().defaultSteerDeg(), "braquage par défaut");
		}
		helper.succeed();
	}

	/**
	 * Réglages sauvegardés sous la clé {@code wheel} puis relus (rechargement du chunk), pour les trois tailles ; l'étiquette de mise
	 * à jour client porte les réglages et pas l'identifiant stable ni le poseur ; une valeur hors bornes d'un NBT trafiqué est ramenée.
	 */
	@GameTest
	public void settingsSurviveNbtAndReachClients(GameTestHelper helper) {
		HolderLookup.Provider registries = helper.getLevel().registryAccess();
		BlockPos[] positions = {new BlockPos(1, 1, 1), new BlockPos(3, 1, 1), new BlockPos(5, 1, 1)};
		for (WheelSize size : WheelSize.values()) {
			WheelSuspensionBlockEntity wheel = placed(helper, positions[size.ordinal()], size, Direction.EAST);
			WheelParams custom = WheelParams.defaults(size).withStrengthPct(75, size).withDampingPct(10, size).withTravel(WheelParams.minTravel(size) + 0.05, size)
				.withHeight(0.05, size).withFrictionPct(35, size).withPowerPct(60, size).withMaxSpeed(7.0, size).withMaxSteerDeg(12.0, size)
				.withInvertPropulsion(true).withInvertSteering(true).withPropulsion(false).withSteering(false).withBrake(true).withHandbrake(false)
				.withPropulsionOverridePct(-40, size).withSteeringOverridePct(55, size);
			helper.assertTrue(wheel.setParams(custom), "réglages posés " + size.suffix());
			wheel.blockId();
			CompoundTag saved = wheel.saveWithFullMetadata(registries);
			helper.assertTrue(saved.contains(WheelSuspensionBlockEntity.KEY), "clé wheel dans le NBT");
			BlockEntity reloaded = BlockEntity.loadStatic(wheel.getBlockPos(), wheel.getBlockState(), saved, registries);
			helper.assertTrue(reloaded instanceof WheelSuspensionBlockEntity, "block entity relue " + size.suffix());
			helper.assertValueEqual(((WheelSuspensionBlockEntity) reloaded).params(), custom, "réglages relus " + size.suffix());
			helper.assertValueEqual(((WheelSuspensionBlockEntity) reloaded).assignedBlockId(), wheel.assignedBlockId(), "identifiant stable relu");

			CompoundTag update = wheel.getUpdateTag(registries);
			helper.assertTrue(update.contains(WheelSuspensionBlockEntity.KEY), "étiquette de mise à jour : réglages");
			helper.assertTrue(!update.contains(CommonFields.BLOCK_ID_KEY), "étiquette de mise à jour : pas d'identifiant stable : " + update);
			helper.assertTrue(wheel.getUpdatePacket() != null, "paquet de mise à jour");
			// Côté client : la block entity est créée par le type du paquet, puis relit l'étiquette (loadCustomOnly).
			WheelSuspensionBlockEntity onClient = new WheelSuspensionBlockEntity(wheel.getBlockPos(), wheel.getBlockState());
			onClient.loadCustomOnly(TagValueInput.create(ProblemReporter.DISCARDING, registries, update));
			helper.assertValueEqual(onClient.params(), custom, "réglages reçus par le client " + size.suffix());

			CompoundTag tampered = wheel.saveWithFullMetadata(registries);
			CompoundTag tamperedWheel = tampered.getCompoundOrEmpty(WheelSuspensionBlockEntity.KEY);
			tamperedWheel.putInt("strength", 100000);
			tamperedWheel.putDouble("travel", 99.0);
			tamperedWheel.putDouble("max_speed", Double.NaN);
			tampered.put(WheelSuspensionBlockEntity.KEY, tamperedWheel);
			WheelParams clamped = ((WheelSuspensionBlockEntity) BlockEntity.loadStatic(wheel.getBlockPos(), wheel.getBlockState(), tampered, registries)).params();
			helper.assertValueEqual(clamped.strengthPct(), 100, "force ramenée");
			helper.assertValueEqual(clamped.travel(), size.definition().maxTravel(), "course ramenée");
			helper.assertValueEqual(clamped.maxSpeed(), size.definition().defaultMaxSpeed(), "vitesse non finie : valeur d'usine");
		}
		helper.succeed();
	}

	/**
	 * Schéma de l'écran générique (champs 16 à 32 du tableau) : types, bornes et pas ; chaque champ se règle par le payload de
	 * l'écran, hors bornes refusé, hauteur liée à la course, champ d'état (32) en lecture seule.
	 */
	@GameTest
	public void configurationScreenFields(GameTestHelper helper) {
		WheelSuspensionBlockEntity wheel = placed(helper, new BlockPos(2, 1, 2), WheelSize.SMALL, Direction.NORTH);
		ServerPlayer player = survivor(helper, new BlockPos(4, 1, 4), "wheel-config");
		ConfigSchema schema = wheel.schema();
		helper.assertValueEqual(schema.fields().size(), 17, "champs du schéma");
		for (int id = 16; id <= 32; id++) {
			helper.assertTrue(schema.field(id) != null, "champ " + id);
		}
		helper.assertValueEqual(schema.field(WheelSuspensionBlockEntity.FIELD_STRENGTH).min(), 5.0, "force min");
		helper.assertValueEqual(schema.field(WheelSuspensionBlockEntity.FIELD_STRENGTH).step(), 5.0, "force pas");
		helper.assertValueEqual(schema.field(WheelSuspensionBlockEntity.FIELD_HEIGHT).max(), WheelParams.maxHeight(0.40), "hauteur ± course/2");
		helper.assertValueEqual(schema.field(WheelSuspensionBlockEntity.FIELD_TRAVEL).max(), 0.40, "course max");
		helper.assertValueEqual(schema.field(WheelSuspensionBlockEntity.FIELD_MAX_SPEED).max(), 30.0, "borne de vitesse 1×1");
		helper.assertValueEqual(schema.field(WheelSuspensionBlockEntity.FIELD_MAX_STEER).max(), 45.0, "braquage max 45°");
		helper.assertValueEqual(schema.field(WheelSuspensionBlockEntity.FIELD_PROPULSION_OVERRIDE).min(), -100.0, "forçage −100");
		for (int id : new int[] {24, 25, 26, 27, 28, 29}) {
			helper.assertValueEqual(schema.field(id).type(), ConfigType.BOOL, "champ booléen " + id);
		}
		ConfigField state = schema.field(WheelSuspensionBlockEntity.FIELD_STATE);
		helper.assertValueEqual(state.type(), ConfigType.CHOICE, "état : choix");
		helper.assertValueEqual(state.options().size(), 5, "cinq états");

		helper.assertTrue(BlockConfigService.open(player, wheel.gridContext(), wheel.gridPos()), "écran ouvert");
		helper.assertValueEqual(configure(player, WheelSuspensionBlockEntity.FIELD_STRENGTH, new ConfigValue.Num(75.0)),
			BlockConfigService.Outcome.CHANGED, "force 75");
		helper.assertValueEqual(wheel.params().strengthPct(), 75, "force appliquée");
		helper.assertValueEqual(configure(player, WheelSuspensionBlockEntity.FIELD_STRENGTH, new ConfigValue.Num(75.0)),
			BlockConfigService.Outcome.UNCHANGED, "force inchangée");
		helper.assertValueEqual(configure(player, WheelSuspensionBlockEntity.FIELD_STRENGTH, new ConfigValue.Num(101.0)),
			BlockConfigService.Outcome.REFUSED, "force au-dessus de 100");
		helper.assertValueEqual(configure(player, WheelSuspensionBlockEntity.FIELD_STRENGTH, new ConfigValue.Num(3.0)),
			BlockConfigService.Outcome.REFUSED, "force sous 5");
		helper.assertValueEqual(configure(player, WheelSuspensionBlockEntity.FIELD_DAMPING, new ConfigValue.Num(0.0)),
			BlockConfigService.Outcome.CHANGED, "amortissement 0");
		helper.assertValueEqual(configure(player, WheelSuspensionBlockEntity.FIELD_HEIGHT, new ConfigValue.Num(0.2)),
			BlockConfigService.Outcome.CHANGED, "hauteur 0,2");
		helper.assertValueEqual(configure(player, WheelSuspensionBlockEntity.FIELD_HEIGHT, new ConfigValue.Num(0.25)),
			BlockConfigService.Outcome.REFUSED, "hauteur au-delà de course/2");
		helper.assertValueEqual(configure(player, WheelSuspensionBlockEntity.FIELD_TRAVEL, new ConfigValue.Num(0.2)),
			BlockConfigService.Outcome.CHANGED, "course 0,2");
		helper.assertTrue(Math.abs(wheel.params().height() - 0.1) < 1.0e-9, "hauteur ramenée dans ± la moitié de la nouvelle course : " + wheel.params().height());
		helper.assertTrue(Math.abs(wheel.schema().field(WheelSuspensionBlockEntity.FIELD_HEIGHT).max() - 0.1) < 1.0e-9, "bornes de la hauteur suivent la course");
		helper.assertValueEqual(configure(player, WheelSuspensionBlockEntity.FIELD_TRAVEL, new ConfigValue.Num(0.5)),
			BlockConfigService.Outcome.REFUSED, "course au-delà du maximum");
		helper.assertValueEqual(configure(player, WheelSuspensionBlockEntity.FIELD_FRICTION, new ConfigValue.Num(20.0)),
			BlockConfigService.Outcome.CHANGED, "adhérence 20");
		helper.assertValueEqual(configure(player, WheelSuspensionBlockEntity.FIELD_POWER, new ConfigValue.Num(50.0)),
			BlockConfigService.Outcome.CHANGED, "puissance 50");
		helper.assertValueEqual(configure(player, WheelSuspensionBlockEntity.FIELD_MAX_SPEED, new ConfigValue.Num(31.0)),
			BlockConfigService.Outcome.REFUSED, "vitesse au-dessus de la borne");
		helper.assertValueEqual(configure(player, WheelSuspensionBlockEntity.FIELD_MAX_SPEED, new ConfigValue.Num(30.0)),
			BlockConfigService.Outcome.CHANGED, "vitesse 30");
		helper.assertValueEqual(configure(player, WheelSuspensionBlockEntity.FIELD_MAX_STEER, new ConfigValue.Num(45.0)),
			BlockConfigService.Outcome.CHANGED, "braquage 45");
		helper.assertValueEqual(configure(player, WheelSuspensionBlockEntity.FIELD_MAX_STEER, new ConfigValue.Num(46.0)),
			BlockConfigService.Outcome.REFUSED, "braquage au-dessus de 45");
		int[] flags = {WheelSuspensionBlockEntity.FIELD_INVERT_PROPULSION, WheelSuspensionBlockEntity.FIELD_INVERT_STEERING,
			WheelSuspensionBlockEntity.FIELD_PROPULSION, WheelSuspensionBlockEntity.FIELD_STEERING, WheelSuspensionBlockEntity.FIELD_BRAKE,
			WheelSuspensionBlockEntity.FIELD_HANDBRAKE};
		boolean[] defaults = {false, false, true, true, false, true};
		for (int i = 0; i < flags.length; i++) {
			helper.assertValueEqual(configure(player, flags[i], new ConfigValue.Bool(!defaults[i])), BlockConfigService.Outcome.CHANGED, "booléen " + flags[i]);
		}
		helper.assertValueEqual(configure(player, WheelSuspensionBlockEntity.FIELD_PROPULSION_OVERRIDE, new ConfigValue.Num(-100.0)),
			BlockConfigService.Outcome.CHANGED, "forçage propulsion −100");
		helper.assertValueEqual(configure(player, WheelSuspensionBlockEntity.FIELD_STEERING_OVERRIDE, new ConfigValue.Num(100.0)),
			BlockConfigService.Outcome.CHANGED, "forçage braquage 100");
		helper.assertValueEqual(configure(player, WheelSuspensionBlockEntity.FIELD_STEERING_OVERRIDE, new ConfigValue.Num(101.0)),
			BlockConfigService.Outcome.REFUSED, "forçage au-dessus de 100");

		WheelParams p = wheel.params();
		helper.assertTrue(p.strengthPct() == 75 && p.dampingPct() == 0 && p.frictionPct() == 20 && p.powerPct() == 50 && p.maxSpeed() == 30.0
			&& p.maxSteerDeg() == 45.0 && p.invertPropulsion() && p.invertSteering() && !p.propulsion() && !p.steering() && p.brake() && !p.handbrake()
			&& p.propulsionOverridePct() == -100 && p.steeringOverridePct() == 100, "tous les réglages appliqués : " + p);
		for (ConfigField field : wheel.schema().fields()) {
			helper.assertTrue(wheel.configValue(field.id()) != null, "valeur du champ " + field.id());
		}
		helper.assertValueEqual(((ConfigValue.Num) wheel.configValue(WheelSuspensionBlockEntity.FIELD_STRENGTH)).value(), 75.0, "valeur affichée");

		// Champ 32 : lecture seule (un clic sur son bouton n'a aucun effet) ; valeur hors des options refusée ; champ inconnu.
		helper.assertValueEqual(((ConfigValue.Num) wheel.configValue(WheelSuspensionBlockEntity.FIELD_STATE)).value(), (double) WheelState.GROUNDED.ordinal(), "état affiché");
		helper.assertValueEqual(configure(player, WheelSuspensionBlockEntity.FIELD_STATE, new ConfigValue.Num(2.0)),
			BlockConfigService.Outcome.UNCHANGED, "champ d'état en lecture seule");
		helper.assertValueEqual(wheel.state(), WheelState.GROUNDED, "l'état n'a pas bougé");
		helper.assertValueEqual(configure(player, WheelSuspensionBlockEntity.FIELD_STATE, new ConfigValue.Num(9.0)),
			BlockConfigService.Outcome.REFUSED, "option inexistante");
		helper.assertValueEqual(configure(player, 40, new ConfigValue.Num(1.0)), BlockConfigService.Outcome.UNKNOWN_FIELD, "champ inconnu");
		ConstructionTests.remove(helper, player);
		helper.succeed();
	}

	/** État de la roue : « au sol » par défaut, « hors service » à l'arrêt, ce que la physique déclare quand elle tourne. */
	@GameTest
	public void stateFollowsServiceAndReports(GameTestHelper helper) {
		WheelSuspensionBlockEntity wheel = placed(helper, new BlockPos(2, 1, 2), WheelSize.MEDIUM, Direction.WEST);
		helper.assertValueEqual(wheel.state(), WheelState.GROUNDED, "par défaut : au sol");
		helper.assertTrue(wheel.isOperational() && wheel.isWorking(), "en service");
		wheel.setReportedState(WheelState.AIRBORNE);
		helper.assertValueEqual(wheel.state(), WheelState.AIRBORNE, "état déclaré par la physique");
		wheel.setReportedState(WheelState.OUT_OF_SERVICE);
		helper.assertValueEqual(wheel.state(), WheelState.AIRBORNE, "« hors service » est calculé, jamais déclaré");
		helper.assertTrue(wheel.setEnabled(false), "arrêt");
		helper.assertValueEqual(wheel.state(), WheelState.OUT_OF_SERVICE, "arrêté : hors service");
		helper.assertTrue(!wheel.isOperational(), "arrêté : pas opérationnelle");
		helper.assertTrue(wheel.setEnabled(true), "remise en marche");
		helper.assertValueEqual(wheel.state(), WheelState.AIRBORNE, "remise en marche : dernier état");
		// Squelette : sous le seuil critique, la roue n'est pas en service.
		GridContext context = wheel.gridContext();
		helper.assertTrue(context != null, "grille du bloc");
		BlockPos pos = helper.absolutePos(new BlockPos(2, 1, 2));
		helper.getLevel().setBlock(pos, wheel.getBlockState().setValue(com.spacecraft.grid.construction.BuildStage.PROPERTY, com.spacecraft.grid.construction.BuildStage.FRAME), 3);
		WheelSuspensionBlockEntity frame = helper.getBlockEntity(new BlockPos(2, 1, 2), WheelSuspensionBlockEntity.class);
		frame.updateFunctional(frame.gridContext());
		helper.assertTrue(!frame.isOperational(), "squelette : pas opérationnel");
		helper.assertValueEqual(frame.state(), WheelState.OUT_OF_SERVICE, "squelette : hors service");
		helper.assertValueEqual(frame.screenState().getStringOr(BlockConfigService.STATUS, ""), WheelState.OUT_OF_SERVICE.key(), "ligne d'état de l'écran");
		helper.succeed();
	}

	// --- Énergie ------------------------------------------------------------------------------------------------------

	/**
	 * Demande horodatée comme celle des propulseurs : 0 tant qu'aucune physique ne l'alimente, valable pour le tick où elle est fixée
	 * et le suivant, bornée par la puissance maximale, nulle pour une roue arrêtée ; priorité « Propulsion ».
	 */
	@GameTest(maxTicks = 80)
	public void powerDemandIsTimestamped(GameTestHelper helper) {
		WheelSuspensionBlockEntity wheel = placed(helper, new BlockPos(2, 1, 2), WheelSize.SMALL, Direction.EAST);
		helper.assertValueEqual(wheel.priority(), com.spacecraft.grid.power.PowerPriority.THRUSTERS, "priorité");
		helper.assertValueEqual(wheel.demand(), 0.0, "sans physique : 0");
		long[] stamp = new long[1];
		helper.startSequence()
			.thenExecute(() -> {
				stamp[0] = helper.getLevel().getGameTime();
				wheel.setPowerDemand(0.03, stamp[0]);
				helper.assertValueEqual(wheel.demand(), 0.03, "demande fixée");
				wheel.setPowerDemand(5.0, stamp[0]);
				helper.assertValueEqual(wheel.demand(), BlockDefinitions.WHEEL_1X1.maxPowerMW(), "bornée par la puissance maximale (50 kW)");
				wheel.setPowerDemand(Double.NaN, stamp[0]);
				helper.assertValueEqual(wheel.demand(), 0.0, "non finie : 0");
				wheel.setPowerDemand(0.03, stamp[0]);
				helper.assertTrue(wheel.setEnabled(false), "arrêt");
				helper.assertValueEqual(wheel.demand(), 0.0, "arrêtée : 0");
				wheel.setEnabled(true);
			})
			.thenIdle(1)
			.thenExecute(() -> helper.assertValueEqual(wheel.demand(), 0.03, "encore valable au tick suivant"))
			.thenIdle(2)
			.thenExecute(() -> helper.assertValueEqual(wheel.demand(), 0.0, "périmée ensuite"))
			.thenSucceed();
	}

	/** La demande est vraiment prélevée sur le réseau : la batterie voisine se vide, la roue reçoit sa satisfaction. */
	@GameTest(maxTicks = 120)
	public void powerIsDrawnFromTheNetwork(GameTestHelper helper) {
		WheelSuspensionBlockEntity wheel = placed(helper, new BlockPos(3, 1, 3), WheelSize.MEDIUM, Direction.SOUTH);
		BlockPos batteryPos = new BlockPos(2, 1, 3);
		helper.setBlock(batteryPos, ModBlocks.BATTERY);
		BatteryBlockEntity battery = helper.getBlockEntity(batteryPos, BatteryBlockEntity.class);
		double full = BlockDefinitions.BATTERY.capacityMWh();
		battery.setStored(full);
		double[] sawSatisfaction = {0.0};
		helper.onEachTick(() -> {
			wheel.setPowerDemand(BlockDefinitions.WHEEL_2X2.maxPowerMW(), helper.getLevel().getGameTime());
			sawSatisfaction[0] = Math.max(sawSatisfaction[0], wheel.satisfaction());
		});
		helper.succeedWhen(() -> {
			helper.assertTrue(battery.stored() < full - 1.0e-9, "la batterie s'est vidée : " + battery.stored() + " / " + full);
			helper.assertTrue(sawSatisfaction[0] > 0.99, "satisfaction reçue : " + sawSatisfaction[0]);
		});
	}

	// --- Assemblage, désassemblage ------------------------------------------------------------------------------

	/** Châssis de trois blocs d'armure sur l'axe X, une roue 1×1 à l'ouest et une 2×2 à l'est, leur face de montage vers l'extérieur. */
	private record Rover(BlockPos chassis, WheelSuspensionBlockEntity west, WheelSuspensionBlockEntity east, WheelParams westParams,
		WheelParams eastParams) {
	}

	private static Rover rover(GameTestHelper helper, BlockPos chassis) {
		for (int i = 0; i < 3; i++) {
			helper.setBlock(chassis.offset(i, 0, 0), ModBlocks.LIGHT_ARMOR_BLOCK);
		}
		WheelSuspensionBlockEntity west = placed(helper, chassis.offset(-1, 0, 0), WheelSize.SMALL, Direction.WEST);
		WheelSuspensionBlockEntity east = placed(helper, chassis.offset(3, 0, 0), WheelSize.MEDIUM, Direction.EAST);
		WheelParams westParams = WheelParams.defaults(WheelSize.SMALL).withStrengthPct(25, WheelSize.SMALL).withBrake(true).withMaxSpeed(9.0, WheelSize.SMALL);
		WheelParams eastParams = WheelParams.defaults(WheelSize.MEDIUM).withFrictionPct(55, WheelSize.MEDIUM).withInvertSteering(true)
			.withHeight(0.1, WheelSize.MEDIUM);
		west.setParams(westParams);
		east.setParams(eastParams);
		return new Rover(chassis, west, east, westParams, eastParams);
	}

	private static List<WheelSuspensionBlockEntity> wheelsOf(ShipEntity ship) {
		List<WheelSuspensionBlockEntity> wheels = new ArrayList<>();
		for (SEBlockEntity blockEntity : List.copyOf(ship.blockEntityHost().blockEntities())) {
			if (blockEntity instanceof WheelSuspensionBlockEntity wheel) {
				wheels.add(wheel);
			}
		}
		return wheels;
	}

	/**
	 * Assemblage : les roues deviennent des membres du vaisseau avec leurs réglages et leur orientation ; désassemblage : les blocs
	 * reviennent au même endroit, même face de montage, mêmes réglages, même identifiant stable.
	 */
	@GameTest(maxTicks = 60)
	public void assembleThenDisassembleKeepsTheWheels(GameTestHelper helper) {
		Rover rover = rover(helper, new BlockPos(2, 1, 3));
		long westId = rover.west().blockId();
		ServerLevel level = helper.getLevel();
		ShipOperationResult assembled = ShipAssembler.assemble(level, helper.absolutePos(rover.chassis()));
		helper.assertTrue(assembled.success(), "assemblage refusé : " + assembled.message().getString());
		ShipEntity ship = assembled.ship();
		helper.assertValueEqual(ship.getStorage().blockCount(), 5, "blocs embarqués : trois armures, deux roues");
		helper.assertValueEqual(ship.getStorage().blockEntityCount(), 2, "block entities embarquées");
		helper.assertBlockPresent(net.minecraft.world.level.block.Blocks.AIR, rover.chassis().offset(-1, 0, 0));
		List<WheelSuspensionBlockEntity> aboard = wheelsOf(ship);
		helper.assertValueEqual(aboard.size(), 2, "roues à bord");
		for (WheelSuspensionBlockEntity wheel : aboard) {
			helper.assertTrue(wheel.isHosted() && wheel.isOperational(), "roue de vaisseau en service");
			if (wheel.size() == WheelSize.SMALL) {
				helper.assertValueEqual(wheel.params(), rover.westParams(), "réglages de la 1×1 à bord");
				helper.assertValueEqual(wheel.mount(), Direction.WEST, "face de montage de la 1×1 à bord");
				helper.assertValueEqual(wheel.assignedBlockId(), westId, "identifiant stable à bord");
			} else {
				helper.assertValueEqual(wheel.params(), rover.eastParams(), "réglages de la 2×2 à bord");
				helper.assertValueEqual(wheel.mount(), Direction.EAST, "face de montage de la 2×2 à bord");
			}
		}
		// Réglage à bord par l'action du terminal, avant le retour au monde.
		WheelSuspensionBlockEntity aboardWest = aboard.stream().filter(wheel -> wheel.size() == WheelSize.SMALL).findFirst().orElseThrow();
		aboardWest.update(p -> p.withPowerPct(35, WheelSize.SMALL));

		ShipOperationResult disassembled = ShipDisassembler.disassemble(ship);
		helper.assertTrue(disassembled.success(), "désassemblage refusé : " + disassembled.message().getString());
		helper.assertTrue(ship.isRemoved(), "le vaisseau disparaît");
		BlockPos westPos = rover.chassis().offset(-1, 0, 0);
		BlockPos eastPos = rover.chassis().offset(3, 0, 0);
		helper.assertBlockPresent(ModBlocks.WHEEL_SUSPENSION_1X1, westPos);
		helper.assertBlockPresent(ModBlocks.WHEEL_SUSPENSION_2X2, eastPos);
		helper.assertValueEqual(helper.getBlockState(westPos).getValue(WheelSuspensionBlock.MOUNT), Direction.WEST, "1×1 : face de montage au retour");
		helper.assertValueEqual(helper.getBlockState(eastPos).getValue(WheelSuspensionBlock.MOUNT), Direction.EAST, "2×2 : face de montage au retour");
		WheelSuspensionBlockEntity backWest = helper.getBlockEntity(westPos, WheelSuspensionBlockEntity.class);
		WheelSuspensionBlockEntity backEast = helper.getBlockEntity(eastPos, WheelSuspensionBlockEntity.class);
		helper.assertValueEqual(backWest.params(), rover.westParams().withPowerPct(35, WheelSize.SMALL), "réglages de la 1×1 au retour (réglage fait à bord compris)");
		helper.assertValueEqual(backEast.params(), rover.eastParams(), "réglages de la 2×2 au retour");
		helper.assertValueEqual(backWest.assignedBlockId(), westId, "identifiant stable au retour");
		helper.succeed();
	}

	/**
	 * Vaisseau couché : un basculement qui rendrait la face de montage verticale n'est pas représentable, le désassemblage est refusé
	 * avec le motif « ne peut pas être posé dans cette orientation » (nom du bloc) sans rien modifier ; remis à plat, il réussit.
	 */
	@GameTest(maxTicks = 60)
	public void lyingShipRefusesDisassemblyWithAReason(GameTestHelper helper) {
		Rover rover = rover(helper, new BlockPos(2, 1, 3));
		ServerLevel level = helper.getLevel();
		ShipEntity ship = ShipAssembler.assemble(level, helper.absolutePos(rover.chassis())).ship();
		helper.assertTrue(ship != null, "assemblage");
		ShipTransform pose = ship.getTransform();
		// Couché sur le côté : autour de Z, l'est devient le haut (les roues, montées à l'est et à l'ouest, ne tiennent plus à l'horizontale).
		ship.setPose(new Vector3d(pose.position()), new Quaterniond().rotationZ(Math.PI / 2 + 0.03));
		ShipOperationResult refused = ShipDisassembler.disassemble(ship);
		helper.assertTrue(!refused.success(), "désassemblage couché accepté");
		helper.assertTrue(!ship.isRemoved(), "le vaisseau est intact après le refus");
		Component message = refused.message();
		helper.assertTrue(message.getContents() instanceof TranslatableContents contents
			&& contents.getKey().equals("message.spacecraft.ship.disassemble.cannot_rotate"), "motif : orientation impossible (" + message + ")");
		TranslatableContents contents = (TranslatableContents) message.getContents();
		helper.assertTrue(contents.getArgs().length == 1 && contents.getArgs()[0] instanceof Component name
			&& name.getContents() instanceof TranslatableContents key
			&& (key.getKey().equals(ModBlocks.WHEEL_SUSPENSION_1X1.getDescriptionId()) || key.getKey().equals(ModBlocks.WHEEL_SUSPENSION_2X2.getDescriptionId())),
			"le motif nomme la suspension à roue : " + java.util.Arrays.toString(contents.getArgs()));
		helper.assertBlockPresent(net.minecraft.world.level.block.Blocks.AIR, rover.chassis());
		// Remis à plat (quart de tour autour de la verticale : la face de montage reste horizontale), le désassemblage passe.
		ship.setPose(new Vector3d(pose.position()), new Quaterniond().rotationY(Math.PI / 2 + 0.03));
		ShipOperationResult accepted = ShipDisassembler.disassemble(ship);
		helper.assertTrue(accepted.success(), "désassemblage refusé : " + accepted.message().getString());
		helper.succeed();
	}

	// --- Terminal : actions, propriétés, frein à main ---------------------------------------------------------

	/** Une action de chaque famille, sur une roue du monde, par le registre du terminal : effet, argument hors bornes refusé. */
	@GameTest(maxTicks = 60)
	public void terminalActionsAndProperties(GameTestHelper helper) {
		WheelSuspensionBlockEntity wheel = placed(helper, new BlockPos(3, 1, 3), WheelSize.LARGE, Direction.NORTH);
		// Source adjacente : une construction est un ensemble de grilles contiguës (ou reliées par connecteurs).
		BlockPos sourcePos = new BlockPos(3, 1, 4);
		helper.setBlock(sourcePos, ModBlocks.BATTERY);
		BatteryBlockEntity source = helper.getBlockEntity(sourcePos, BatteryBlockEntity.class);
		wheel.blockId();
		var type = ModBlockEntities.WHEEL_SUSPENSION;

		List<String> actionIds = BlockActions.of(type).stream().map(def -> def.id()).toList();
		for (String id : List.of("onoff", "on", "off", "brake_toggle", "strength_inc", "strength_dec", "height_inc", "height_dec", "friction_inc",
			"friction_dec", "power_inc", "power_dec", "speed_inc", "speed_dec", "steer_inc", "steer_dec", "propulsion_toggle", "steering_toggle",
			"invert_propulsion", "invert_steering", "set_propulsion_override", "set_steering_override", "set_speed_limit")) {
			helper.assertTrue(actionIds.contains(id), "action déclarée : " + id);
		}
		List<String> propertyIds = PropertyRegistry.of(type).stream().map(PropertyDef::id).toList();
		for (String id : List.of("enabled", "functional", "working", "integrity", "speed", "compression", "grounded", "steer", "power", "braking", "obstructed")) {
			helper.assertTrue(propertyIds.contains(id), "propriété déclarée : " + id);
		}
		helper.assertTrue(GridActions.find("handbrake_toggle") != null, "action de grille handbrake_toggle");

		WheelParams start = wheel.params();
		helper.assertValueEqual(act(source, wheel, "brake_toggle"), ActionService.Result.OK, "brake_toggle");
		helper.assertTrue(wheel.params().brake(), "frein permanent serré");
		helper.assertValueEqual(act(source, wheel, "strength_inc"), ActionService.Result.OK, "strength_inc");
		helper.assertValueEqual(wheel.params().strengthPct(), start.strengthPct() + 5, "force +5");
		helper.assertValueEqual(act(source, wheel, "strength_dec"), ActionService.Result.OK, "strength_dec");
		helper.assertValueEqual(wheel.params().strengthPct(), start.strengthPct(), "force −5");
		helper.assertValueEqual(act(source, wheel, "height_inc"), ActionService.Result.OK, "height_inc");
		helper.assertTrue(Math.abs(wheel.params().height() - 0.05) < 1.0e-9, "hauteur +0,05");
		helper.assertValueEqual(act(source, wheel, "height_dec"), ActionService.Result.OK, "height_dec");
		helper.assertValueEqual(act(source, wheel, "friction_inc"), ActionService.Result.OK, "friction_inc");
		helper.assertValueEqual(wheel.params().frictionPct(), start.frictionPct() + 5, "adhérence +5");
		helper.assertValueEqual(act(source, wheel, "power_dec"), ActionService.Result.OK, "power_dec");
		helper.assertValueEqual(wheel.params().powerPct(), start.powerPct() - 5, "puissance −5");
		helper.assertValueEqual(act(source, wheel, "power_inc"), ActionService.Result.OK, "power_inc");
		helper.assertValueEqual(act(source, wheel, "power_inc"), ActionService.Result.NO_EFFECT, "puissance déjà au maximum : sans effet");
		helper.assertValueEqual(act(source, wheel, "speed_inc"), ActionService.Result.OK, "speed_inc");
		helper.assertValueEqual(wheel.params().maxSpeed(), start.maxSpeed() + 1.0, "vitesse +1");
		helper.assertValueEqual(act(source, wheel, "steer_dec"), ActionService.Result.OK, "steer_dec");
		helper.assertValueEqual(wheel.params().maxSteerDeg(), start.maxSteerDeg() - 5.0, "braquage −5°");
		helper.assertValueEqual(act(source, wheel, "propulsion_toggle"), ActionService.Result.OK, "propulsion_toggle");
		helper.assertTrue(!wheel.params().propulsion(), "propulsion coupée");
		helper.assertValueEqual(act(source, wheel, "steering_toggle"), ActionService.Result.OK, "steering_toggle");
		helper.assertTrue(!wheel.params().steering(), "braquage coupé");
		helper.assertValueEqual(act(source, wheel, "invert_propulsion"), ActionService.Result.OK, "invert_propulsion");
		helper.assertValueEqual(act(source, wheel, "invert_steering"), ActionService.Result.OK, "invert_steering");
		helper.assertTrue(wheel.params().invertPropulsion() && wheel.params().invertSteering(), "inversions");

		ActionTarget target = new ActionTarget.BlockRef(wheel.blockId());
		helper.assertValueEqual(act(source, target, "set_propulsion_override", new ActionArg.Num(-60.0)), ActionService.Result.OK, "set_propulsion_override");
		helper.assertValueEqual(wheel.params().propulsionOverridePct(), -60, "forçage propulsion");
		helper.assertValueEqual(act(source, target, "set_steering_override", new ActionArg.Num(100.0)), ActionService.Result.OK, "set_steering_override");
		helper.assertValueEqual(wheel.params().steeringOverridePct(), 100, "forçage braquage");
		helper.assertValueEqual(act(source, target, "set_steering_override", new ActionArg.Num(101.0)), ActionService.Result.BAD_ARG, "forçage hors bornes");
		helper.assertValueEqual(act(source, target, "set_speed_limit", new ActionArg.Num(12.0)), ActionService.Result.OK, "set_speed_limit");
		helper.assertValueEqual(wheel.params().maxSpeed(), 12.0, "limite de vitesse");
		helper.assertValueEqual(act(source, target, "set_speed_limit", new ActionArg.Num(41.0)), ActionService.Result.BAD_ARG, "limite hors bornes de l'action");
		helper.assertValueEqual(act(source, target, "set_speed_limit", new ActionArg.Num(40.0)), ActionService.Result.OK, "limite au maximum de la taille");
		helper.assertValueEqual(wheel.params().maxSpeed(), 40.0, "borne de la 3×3");
		helper.assertValueEqual(act(source, target, "set_speed_limit", new ActionArg.Num(30.0)), ActionService.Result.OK, "limite 30");
		helper.assertValueEqual(act(source, wheel, "onoff"), ActionService.Result.OK, "onoff");
		helper.assertTrue(!wheel.isEnabled(), "roue arrêtée");
		helper.assertValueEqual(PropertyRegistry.read(wheel, "working").orElse(-1), 0.0, "propriété working");
		helper.assertValueEqual(act(source, wheel, "on"), ActionService.Result.OK, "on");

		// Propriétés : roue sans physique, au repos ; la télémétrie déposée par la physique (R2) est lue telle quelle.
		helper.assertValueEqual(PropertyRegistry.read(wheel, "speed").orElse(-1), 0.0, "vitesse au repos");
		helper.assertValueEqual(PropertyRegistry.read(wheel, "grounded").orElse(-1), 0.0, "pas de contact sans physique");
		helper.assertValueEqual(PropertyRegistry.read(wheel, "power").orElse(-1), 0.0, "aucune puissance sans physique");
		helper.assertValueEqual(PropertyRegistry.read(wheel, "braking").orElse(-1), 1.0, "frein permanent réglé");
		long now = helper.getLevel().getGameTime();
		wheel.noteTelemetry(new WheelSuspensionBlockEntity.Telemetry(6.5, 0.4, -12.0, true, false, true), now);
		wheel.setPowerDemand(0.1, now);
		helper.assertValueEqual(PropertyRegistry.read(wheel, "speed").orElse(-1), 6.5, "propriété speed");
		helper.assertValueEqual(PropertyRegistry.read(wheel, "compression").orElse(-1), 0.4, "propriété compression");
		helper.assertValueEqual(PropertyRegistry.read(wheel, "grounded").orElse(-1), 1.0, "propriété grounded");
		helper.assertValueEqual(PropertyRegistry.read(wheel, "steer").orElse(-1), -12.0, "propriété steer");
		helper.assertValueEqual(PropertyRegistry.read(wheel, "obstructed").orElse(-1), 1.0, "propriété obstructed");
		helper.assertValueEqual(PropertyRegistry.read(wheel, "power").orElse(-1), 100.0, "propriété power : 0,1 MW = 100 kW");
		helper.succeed();
	}

	/** Frein à main : action de grille à bord d'un vaisseau (bascule le champ {@code handbrake} de {@code ShipControlState}). */
	@GameTest(maxTicks = 60)
	public void handbrakeGridActionToggles(GameTestHelper helper) {
		Rover rover = rover(helper, new BlockPos(2, 1, 3));
		helper.setBlock(new BlockPos(3, 2, 3), ModBlocks.BATTERY);
		ShipEntity ship = ShipAssembler.assemble(helper.getLevel(), helper.absolutePos(rover.chassis())).ship();
		helper.assertTrue(ship != null, "assemblage");
		BatteryBlockEntity battery = null;
		for (SEBlockEntity blockEntity : List.copyOf(ship.blockEntityHost().blockEntities())) {
			if (blockEntity instanceof BatteryBlockEntity found) {
				battery = found;
			}
		}
		helper.assertTrue(battery != null, "batterie à bord");
		helper.assertTrue(!ship.control().handbrake(), "frein à main desserré au départ");
		helper.assertValueEqual(act(battery, ActionTarget.GridRef.INSTANCE, "handbrake_toggle", ActionArg.NONE), ActionService.Result.OK, "serrage");
		helper.assertTrue(ship.control().handbrake(), "frein à main serré");
		helper.assertValueEqual(act(battery, ActionTarget.GridRef.INSTANCE, "handbrake_toggle", ActionArg.NONE), ActionService.Result.OK, "desserrage");
		helper.assertTrue(!ship.control().handbrake(), "frein à main desserré");
		ship.discard();
		helper.succeed();
	}
}
