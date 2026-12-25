package first.carbon;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.common.Mod;

import java.util.List;

@Mod("carbon")
public final class Carbon {
    public static final Settings CONFIG = new Settings();

    public Carbon() {
        DistExecutor.safeRunWhenOn(Dist.CLIENT, () -> first.carbon.client.ClientEvents::register);
    }

    public static final class Client {
        public static final first.carbon.compat.IrisCompatibility IRIS = new first.carbon.compat.IrisCompatibility();
        public static final first.carbon.compat.ItemPhysicsCompatibility PHYSICS = new first.carbon.compat.ItemPhysicsCompatibility();
        public static final first.carbon.client.ItemBatchRenderer RENDERER = new first.carbon.client.ItemBatchRenderer();
        public static final first.carbon.client.DroppedItemBatchRenderer DROPPED_RENDERER = new first.carbon.client.DroppedItemBatchRenderer();
    }

    public static final class Settings {
        public final ForgeConfigSpec spec;
        public final ForgeConfigSpec.BooleanValue enabled;
        public final ForgeConfigSpec.BooleanValue optimizeDroppedItems;
        public final ForgeConfigSpec.BooleanValue fullDroppedItemBatching;
        public final ForgeConfigSpec.BooleanValue dedicatedItemPhysics;
        public final ForgeConfigSpec.BooleanValue optimizeGuiItems;
        public final ForgeConfigSpec.ConfigValue<List<? extends String>> genericDroppedItems;
        public final ForgeConfigSpec.DoubleValue cacheUpdateBudgetMs;

        private Settings() {
            ForgeConfigSpec.Builder builder = new ForgeConfigSpec.Builder();
            enabled = builder.comment("Cache standard item model geometry and instance matching render submissions.").translation("carbon.configuration.enabled").define("enabled", true);
            optimizeDroppedItems = builder.comment("Batch dropped items on the GPU. Disable to keep standard model-submission instancing.").translation("carbon.configuration.optimizeDroppedItems").define("optimizeDroppedItems", true);
            fullDroppedItemBatching = builder.comment("High-priority takeover ahead of entity count caps, frustum culling, and occlusion culling to reuse GPU scenes across frames. Disable to let upstream culling and limits run first.").translation("carbon.configuration.fullDroppedItemBatching").define("fullDroppedItemBatching", true);
            dedicatedItemPhysics = builder.comment("Use destructive specialized hooks for ItemPhysic Lite, ItemPhysic, and Physics Mod to move their transforms onto the GPU while preserving their original rendering. Disable to use generic pose capture.").translation("carbon.configuration.dedicatedItemPhysics").define("dedicatedItemPhysics", true);
            optimizeGuiItems = builder.comment("Optimize GUI items. Disabled by default because gains are usually small. Keep per-item draw boundaries; custom buffers and shader packs retain native GUI rendering.").translation("carbon.configuration.optimizeGuiItems").define("optimizeGuiItems", false);
            genericDroppedItems = builder.comment("Items using the standard model path, for example minecraft:stick or examplemod:*.")
                    .translation("carbon.configuration.genericDroppedItems").defineListAllowEmpty(List.of("genericDroppedItems"), () -> List.<String>of(),
                            value -> value instanceof String id && id.matches("[a-z0-9_.-]+:([a-z0-9_./-]+|\\*)"));
            cacheUpdateBudgetMs = builder.comment("Time budget for creating dropped-item meshes per frame in milliseconds. 0 is unlimited.")
                    .translation("carbon.configuration.cacheUpdateBudgetMs").defineInRange("cacheUpdateBudgetMs", 2.0, 0.0, 20.0);
            spec = builder.build();
        }
    }
}
