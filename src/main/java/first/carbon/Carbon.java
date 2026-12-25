package first.carbon;

import com.mojang.brigadier.arguments.BoolArgumentType;
import first.carbon.client.ItemBatchRenderer;
import first.carbon.client.DroppedItemBatchRenderer;
import net.minecraft.network.chat.Component;
import net.minecraft.server.packs.resources.ResourceManagerReloadListener;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterClientReloadListenersEvent;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.event.GameShuttingDownEvent;

import java.util.List;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

@Mod(value = "carbon", dist = Dist.CLIENT)
public final class Carbon {
    public static final first.carbon.compat.IrisCompatibility IRIS = new first.carbon.compat.IrisCompatibility();
    public static final ItemBatchRenderer RENDERER = new ItemBatchRenderer();
    public static final DroppedItemBatchRenderer DROPPED_RENDERER = new DroppedItemBatchRenderer();
    public static final Settings CONFIG = new Settings();

    public Carbon(IEventBus modBus, ModContainer container) {
        var oldConfig = net.neoforged.fml.loading.FMLPaths.CONFIGDIR.get().resolve("item_model_optimization-client.toml");
        var config = net.neoforged.fml.loading.FMLPaths.CONFIGDIR.get().resolve("carbon-client.toml");
        if (java.nio.file.Files.isRegularFile(oldConfig) && !java.nio.file.Files.exists(config)) {
            try {
                java.nio.file.Files.copy(oldConfig, config);
            } catch (java.io.IOException exception) {
                org.slf4j.LoggerFactory.getLogger("Carbon").warn("Unable to migrate the previous client configuration", exception);
            }
        }
        container.registerConfig(ModConfig.Type.CLIENT, CONFIG.spec);
        container.registerExtensionPoint(IConfigScreenFactory.class, ConfigurationScreen::new);
        modBus.addListener((RegisterClientReloadListenersEvent event) -> event.registerReloadListener((ResourceManagerReloadListener) manager -> {
            IRIS.invalidate();
            RENDERER.invalidate();
            DROPPED_RENDERER.invalidate();
        }));
        NeoForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> {
            RENDERER.invalidate();
            DROPPED_RENDERER.invalidate();
        });
        NeoForge.EVENT_BUS.addListener((GameShuttingDownEvent event) -> {
            RENDERER.invalidate();
            DROPPED_RENDERER.invalidate();
        });
        NeoForge.EVENT_BUS.addListener((RenderFrameEvent.Pre event) -> {
            IRIS.beginFrame();
            RENDERER.beginFrame();
        });
        NeoForge.EVENT_BUS.addListener((RenderLevelStageEvent event) -> {
            if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
                DROPPED_RENDERER.flush();
                RENDERER.flushShadows();
            }
            if (event.getStage() == RenderLevelStageEvent.Stage.AFTER_LEVEL) {
                DROPPED_RENDERER.flush();
                DROPPED_RENDERER.endFrame();
                RENDERER.endWorld();
            }
        });
        NeoForge.EVENT_BUS.addListener((RegisterClientCommandsEvent event) -> event.getDispatcher().register(
                literal("carbon")
                        .then(literal("enabled").then(argument("enabled", BoolArgumentType.bool()).executes(context -> {
                            CONFIG.enabled.set(BoolArgumentType.getBool(context, "enabled"));
                            CONFIG.spec.save();
                            return 1;
                        })))
                        .then(literal("stats").executes(context -> {
                            context.getSource().sendSuccess(() -> Component.literal(RENDERER.statistics() + "; dropped: " + DROPPED_RENDERER.statistics()), false);
                            return 1;
                        }))));
    }

    public static final class Settings {
        public final ModConfigSpec spec;
        public final ModConfigSpec.BooleanValue enabled;
        public final ModConfigSpec.BooleanValue optimizeDroppedItems;
        public final ModConfigSpec.BooleanValue optimizeGuiItems;
        public final ModConfigSpec.ConfigValue<List<? extends String>> genericDroppedItems;
        public final ModConfigSpec.DoubleValue cacheUpdateBudgetMs;

        private Settings() {
            ModConfigSpec.Builder builder = new ModConfigSpec.Builder();
            enabled = builder.comment("Cache standard item model geometry and instance matching render submissions.").translation("carbon.configuration.enabled").define("enabled", true);
            optimizeDroppedItems = builder.comment("Batch visible dropped items with their renderer's actual transforms. Disable to use standard model instancing.").translation("carbon.configuration.optimizeDroppedItems").define("optimizeDroppedItems", true);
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
