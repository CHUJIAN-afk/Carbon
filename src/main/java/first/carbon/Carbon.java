package first.carbon;

import com.mojang.brigadier.arguments.BoolArgumentType;
import first.carbon.client.ItemBatchRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.client.event.AddClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.GameShuttingDownEvent;

import java.util.List;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

@Mod(value = "carbon", dist = Dist.CLIENT)
public final class Carbon {
    public static final first.carbon.compat.IrisCompatibility IRIS = new first.carbon.compat.IrisCompatibility();
    public static final first.carbon.compat.SodiumCompatibility SODIUM = new first.carbon.compat.SodiumCompatibility();
    public static final first.carbon.compat.ItemPhysicsCompatibility PHYSICS = new first.carbon.compat.ItemPhysicsCompatibility();
    public static final first.carbon.client.GenericItemRenderer GENERIC = new first.carbon.client.GenericItemRenderer();
    public static final first.carbon.client.GenericShadowRenderer SHADOWS = new first.carbon.client.GenericShadowRenderer();
    public static final ItemBatchRenderer RENDERER = new ItemBatchRenderer();
    public static final Settings CONFIG = new Settings();

    public Carbon(IEventBus modBus, ModContainer container) {
        var oldConfig = net.neoforged.fml.loading.FMLPaths.CONFIGDIR.get().resolve("item_model_optimization-client.toml");
        var config = net.neoforged.fml.loading.FMLPaths.CONFIGDIR.get().resolve("carbon-client.toml");
        if (java.nio.file.Files.isRegularFile(oldConfig) && !java.nio.file.Files.exists(config)) {
            try {
                java.nio.file.Files.copy(oldConfig, config);
            } catch (java.io.IOException exception) {
                org.slf4j.LoggerFactory.getLogger("Carbon").warn("Unable to migrate configuration", exception);
            }
        }
        container.registerConfig(ModConfig.Type.CLIENT, CONFIG.spec);
        container.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);
        modBus.addListener((AddClientReloadListenersEvent event) -> event.addListener(Identifier.fromNamespaceAndPath("carbon", "meshes"),
                (ResourceManagerReloadListener) manager -> {
                    IRIS.invalidate();
                    PHYSICS.clearCache();
                    RENDERER.invalidate();
                    GENERIC.invalidate();
                    SHADOWS.invalidate();
                }));
        NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> {
            PHYSICS.clearCache();
            RENDERER.invalidate();
            GENERIC.invalidate();
            SHADOWS.invalidate();
        });
        NeoForge.EVENT_BUS.addListener((GameShuttingDownEvent event) -> {
            PHYSICS.clearCache();
            RENDERER.invalidate();
            GENERIC.invalidate();
            SHADOWS.invalidate();
        });
        NeoForge.EVENT_BUS.addListener((RenderLevelStageEvent.AfterOpaqueFeatures event) -> RENDERER.flush(event.getLevelRenderState().cameraRenderState));
        NeoForge.EVENT_BUS.addListener((RegisterClientCommandsEvent event) -> event.getDispatcher().register(
                literal("carbon")
                        .then(literal("enabled").then(argument("enabled", BoolArgumentType.bool()).executes(context -> {
                            CONFIG.enabled.set(BoolArgumentType.getBool(context, "enabled"));
                            CONFIG.spec.save();
                            return 1;
                        })))
                        .then(literal("full").then(argument("enabled", BoolArgumentType.bool()).executes(context -> {
                            CONFIG.fullDroppedItemBatching.set(BoolArgumentType.getBool(context, "enabled"));
                            CONFIG.spec.save();
                            RENDERER.sceneDirty = true;
                            return 1;
                        })))
                        .then(literal("physics").then(argument("enabled", BoolArgumentType.bool()).executes(context -> {
                            CONFIG.dedicatedItemPhysics.set(BoolArgumentType.getBool(context, "enabled"));
                            CONFIG.spec.save();
                            RENDERER.sceneDirty = true;
                            return 1;
                        })))
                        .then(literal("stats").executes(context -> {
                            context.getSource().sendSuccess(() -> Component.literal(GENERIC.statistics() + "; " + SHADOWS.statistics() + "; dropped: " + RENDERER.statistics()), false);
                            return 1;
                        }))));
    }

    public static final class Settings {
        public final ModConfigSpec spec;
        public final ModConfigSpec.BooleanValue enabled;
        public final ModConfigSpec.BooleanValue optimizeDroppedItems;
        public final ModConfigSpec.BooleanValue fullDroppedItemBatching;
        public final ModConfigSpec.BooleanValue dedicatedItemPhysics;
        public final ModConfigSpec.BooleanValue optimizeGuiItems;
        public final ModConfigSpec.ConfigValue<List<? extends String>> genericDroppedItems;
        public final ModConfigSpec.DoubleValue cacheUpdateBudgetMs;

        private Settings() {
            ModConfigSpec.Builder builder = new ModConfigSpec.Builder();
            enabled = builder.comment("Cache standard item model geometry and instance matching render submissions.").translation("carbon.configuration.enabled").define("enabled", true);
            optimizeDroppedItems = builder.comment("Batch dropped items on the GPU. Disable to keep standard model-submission instancing.").translation("carbon.configuration.optimizeDroppedItems").define("optimizeDroppedItems", true);
            fullDroppedItemBatching = builder.comment("High-priority takeover ahead of entity count caps, frustum culling, and occlusion culling to reuse GPU scenes across frames. Disable to let upstream culling and limits run first.").translation("carbon.configuration.fullDroppedItemBatching").define("fullDroppedItemBatching", true);
            dedicatedItemPhysics = builder.comment("Use destructive specialized hooks for ItemPhysic Lite, ItemPhysic, and Physics Mod to move their transforms onto the GPU while preserving their original rendering. Disable to use generic pose capture.").translation("carbon.configuration.dedicatedItemPhysics").define("dedicatedItemPhysics", true);
            optimizeGuiItems = builder.comment("Optimize GUI items. Disabled by default because gains are usually small. Keep per-item draw boundaries; custom buffers and shader packs retain native GUI rendering.").translation("carbon.configuration.optimizeGuiItems").define("optimizeGuiItems", false);
            genericDroppedItems = builder.comment("Items using the standard model path, for example minecraft:stick or examplemod:*.")
                    .translation("carbon.configuration.genericDroppedItems").defineListAllowEmpty("genericDroppedItems", List.<String>of(), () -> "minecraft:stick",
                            value -> value instanceof String id && id.matches("[a-z0-9_.-]+:([a-z0-9_./-]+|\\*)"));
            cacheUpdateBudgetMs = builder.comment("Time budget for creating dropped-item meshes per frame in milliseconds. 0 is unlimited.")
                    .translation("carbon.configuration.cacheUpdateBudgetMs").defineInRange("cacheUpdateBudgetMs", 2.0, 0.0, 20.0);
            spec = builder.build();
        }
    }
}
