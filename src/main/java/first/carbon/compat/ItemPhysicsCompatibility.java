package first.carbon.compat;

import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;

// 桥接 ItemPhysic Lite、ItemPhysic 完整版和 Physics Mod 的状态与旋转规则。
public final class ItemPhysicsCompatibility {
    private final Long2ByteOpenHashMap offsetCells = new Long2ByteOpenHashMap();
    private final BlockPos.MutableBlockPos belowPos = new BlockPos.MutableBlockPos();
    private boolean initialized;
    private int backend; // 0 = none, 1 = ItemPhysic Lite, 2 = ItemPhysic Full, 3 = Physics Mod
    private boolean broken;

    private MethodHandle skipCheck, stuckGetter, fluid1, fluid2, viscosity, sortingIs, hasItemPhysics;
    private Field lastTickField, configOwnerField, renderingField, rotateSpeedField, oldRotationField, vanillaRenderingField;
    private Field blockOffsetField, blockBelowOffsetField, physicsRotSpeedField;

    private Object activeBlockOffset, activeBlockBelowOffset;
    private boolean activeOldRotation, activeVanillaRendering, activePhysicsMod;
    private float activeRotateSpeed, activePhysicsRotSpeed;
    private long activeLastTick;
    private int stateHash;

    public void init() {
        if (!initialized) {
            initialized = true;
            offsetCells.defaultReturnValue((byte) -1);
            var lookup = MethodHandles.publicLookup();
            try {
                Class<?> client = Class.forName("team.creative.itemphysic.client.ItemPhysicClient");
                Class<?> main = Class.forName("team.creative.itemphysic.ItemPhysic");
                Class<?> common = Class.forName("team.creative.itemphysic.common.CommonPhysic");
                Class<?> rendering = Class.forName("team.creative.itemphysic.ItemPhysicConfig$Rendering");
                skipCheck = lookup.unreflect(Class.forName("team.creative.itemphysic.client.ItemEntityRendering").getMethod("skipRendering"));
                stuckGetter = lookup.unreflect(Class.forName("team.creative.itemphysic.mixin.EntityAccessor").getMethod("getStuckSpeedMultiplier"));
                fluid1 = lookup.unreflect(common.getMethod("getFluid", ItemEntity.class));
                fluid2 = lookup.unreflect(common.getMethod("getFluid", ItemEntity.class, boolean.class));
                viscosity = lookup.unreflect(common.getMethod("getViscosity", Fluid.class, Level.class));
                sortingIs = lookup.unreflect(Class.forName("team.creative.creativecore.common.util.type.list.SortingBlockList").getMethod("is", BlockState.class));
                lastTickField = client.getField("lastTickTime");
                configOwnerField = main.getField("CONFIG");
                renderingField = configOwnerField.getType().getField("rendering");
                rotateSpeedField = rendering.getField("rotateSpeed");
                oldRotationField = rendering.getField("oldRotation");
                vanillaRenderingField = rendering.getField("vanillaRendering");
                blockOffsetField = rendering.getField("blockRequireOffset");
                blockBelowOffsetField = rendering.getField("blockBelowRequireOffset");
                backend = 2;
            } catch (ClassNotFoundException ignored) {
                try {
                    Class<?> lite = Class.forName("team.creative.itemphysiclite.ItemPhysicLite");
                    Class<?> cfg = Class.forName("team.creative.itemphysiclite.ItemPhysicLiteConfig");
                    skipCheck = lookup.unreflect(Class.forName("team.creative.itemphysiclite.ItemEntityExtender").getMethod("vanillaRendered"));
                    stuckGetter = lookup.unreflect(Class.forName("team.creative.itemphysiclite.mixin.EntityAccessor").getMethod("getStuckSpeedMultiplier"));
                    fluid1 = lookup.unreflect(lite.getMethod("getFluid", ItemEntity.class));
                    fluid2 = lookup.unreflect(lite.getMethod("getFluid", ItemEntity.class, boolean.class));
                    viscosity = lookup.unreflect(lite.getMethod("getViscosity", Fluid.class, Level.class));
                    sortingIs = lookup.unreflect(Class.forName("team.creative.creativecore.common.util.type.list.SortingBlockList").getMethod("is", BlockState.class));
                    lastTickField = lite.getField("lastTickTime");
                    configOwnerField = lite.getField("CONFIG");
                    rotateSpeedField = cfg.getField("rotateSpeed");
                    blockOffsetField = cfg.getField("blockRequireOffset");
                    blockBelowOffsetField = cfg.getField("blockBelowRequireOffset");
                    backend = 1;
                } catch (ClassNotFoundException ignoredLite) {
                    try {
                        Class<?> cfg = Class.forName("net.diebuddies.config.ConfigClient");
                        hasItemPhysics = lookup.unreflect(cfg.getMethod("hasItemPhysics"));
                        physicsRotSpeedField = cfg.getField("itemRotationSpeed");
                        backend = 3;
                    } catch (ClassNotFoundException ignoredPhysics) {
                        backend = 0;
                    } catch (Throwable exception) {
                        broken = true;
                        LoggerFactory.getLogger("Carbon").warn("Physics Mod bridge unavailable", exception);
                    }
                } catch (Throwable exception) {
                    broken = true;
                    LoggerFactory.getLogger("Carbon").warn("ItemPhysic Lite bridge unavailable", exception);
                }
            } catch (Throwable exception) {
                broken = true;
                LoggerFactory.getLogger("Carbon").warn("ItemPhysic bridge unavailable", exception);
            }
        }
    }

    public int beginFrame(boolean clearBlocks) {
        init();
        if (clearBlocks) offsetCells.clear();
        int hash = backend;
        if (!broken && backend != 0) {
            try {
                if (backend == 1) {
                    Object cfg = configOwnerField.get(null);
                    activeRotateSpeed = rotateSpeedField.getFloat(cfg);
                    activeBlockOffset = blockOffsetField.get(cfg);
                    activeBlockBelowOffset = blockBelowOffsetField.get(cfg);
                    activeLastTick = lastTickField.getLong(null);
                    activeVanillaRendering = false;
                    activeOldRotation = false;
                    hash = 31 * hash + Float.floatToRawIntBits(activeRotateSpeed);
                } else if (backend == 2) {
                    Object cfg = renderingField.get(configOwnerField.get(null));
                    activeVanillaRendering = vanillaRenderingField.getBoolean(cfg);
                    activeOldRotation = oldRotationField.getBoolean(cfg);
                    activeRotateSpeed = rotateSpeedField.getFloat(cfg);
                    activeBlockOffset = blockOffsetField.get(cfg);
                    activeBlockBelowOffset = blockBelowOffsetField.get(cfg);
                    activeLastTick = lastTickField.getLong(null);
                    hash = 31 * hash + (activeVanillaRendering ? 1 : 0);
                    hash = 31 * hash + (activeOldRotation ? 2 : 0);
                    hash = 31 * hash + Float.floatToRawIntBits(activeRotateSpeed);
                } else {
                    activePhysicsMod = (boolean) hasItemPhysics.invokeExact();
                    activePhysicsRotSpeed = physicsRotSpeedField.getFloat(null);
                    hash = 31 * hash + (activePhysicsMod ? 1 : 0);
                    hash = 31 * hash + Float.floatToRawIntBits(activePhysicsRotSpeed);
                }
            } catch (Throwable exception) {
                broken = true;
                LoggerFactory.getLogger("Carbon").warn("Item physics bridge failed; retaining generic rendering", exception);
            }
        }
        stateHash = hash;
        return hash;
    }

    public int stateHash() {
        return stateHash;
    }

    public boolean present() {
        init();
        return !broken && backend != 0;
    }

    public boolean isItemPhysic() {
        return !broken && (backend == 1 || backend == 2) && !activeVanillaRendering;
    }

    public boolean isPhysicsMod() {
        return !broken && backend == 3 && activePhysicsMod;
    }

    // 返回该实体应使用的着色器模式：0=原版，1=ItemPhysic，2=Physics Mod。
    public int modeFor(ItemEntity entity) {
        if (!broken && backend != 0) {
            if (backend == 3) return activePhysicsMod ? 2 : 0;
            if (!activeVanillaRendering && entity.getAge() != 0) {
                try {
                    if (!(boolean) skipCheck.invoke(entity)) return 1;
                } catch (Throwable exception) {
                    broken = true;
                }
            }
        }
        return 0;
    }

    // 按原模组逻辑推进旋转状态，返回本帧是否仍在运动。
    public boolean stepItemPhysic(ItemEntity entity, boolean gui3d) {
        boolean moving = false;
        if (!broken && (backend == 1 || backend == 2)) {
            if (entity.onGround()) {
                if (!gui3d) {
                    if (entity.getXRot() != 0) entity.setXRot(0);
                } else if (backend == 2 && activeOldRotation) {
                    float xRot = entity.getXRot();
                    for (int i = 0; i < 4; i++) {
                        float target = i * 90.0f;
                        if (xRot > target - 5.0f && xRot < target + 5.0f) {
                            xRot = target;
                            entity.setXRot(target);
                        }
                    }
                    if (xRot != 0.0f && xRot != 90.0f && xRot != 180.0f && xRot != 270.0f) {
                        float step = computeRotateStep(entity);
                        if (step != 0) {
                            double d0 = Math.abs(xRot);
                            double d90 = Math.abs(xRot - 90.0f);
                            double d180 = Math.abs(xRot - 180.0f);
                            double d270 = Math.abs(xRot - 270.0f);
                            if (d0 <= d90 && d0 <= d180 && d0 <= d270) entity.setXRot(xRot < 0 ? xRot + step : xRot - step);
                            if (d90 < d0 && d90 <= d180 && d90 <= d270) entity.setXRot(xRot - 90.0f < 0 ? xRot + step : xRot - step);
                            if (d180 < d90 && d180 < d0 && d180 <= d270) entity.setXRot(xRot - 180.0f < 0 ? xRot + step : xRot - step);
                            if (d270 < d90 && d270 < d180 && d270 < d0) entity.setXRot(xRot - 270.0f < 0 ? xRot + step : xRot - step);
                        }
                        moving = true;
                    }
                }
            } else {
                float step = computeRotateStep(entity) * 2.0f;
                if (step != 0) {
                    try {
                        Fluid fluid = (Fluid) fluid1.invoke(entity);
                        if (fluid == null && gui3d) fluid = (Fluid) fluid2.invoke(entity, true);
                        if (fluid != null) step /= 1.0f + (float) viscosity.invoke(fluid, entity.level());
                    } catch (Throwable exception) {
                        broken = true;
                    }
                    entity.setXRot(entity.getXRot() + step);
                }
                moving = true;
            }
        }
        return moving;
    }

    public boolean stepPhysicsMod(ItemEntity entity, boolean gui3d, float partialTick) {
        if (entity.onGround()) {
            if (!gui3d && entity.flyDist != 0) entity.flyDist = 0;
            return false;
        }
        float passed = partialTick * 5.0f;
        double speed = entity.isInWater() ? 0.002 : 0.005 * activePhysicsRotSpeed;
        entity.flyDist += (float) (passed * speed);
        return true;
    }

    public float itemPhysicGroundZ(ItemEntity entity) {
        BlockPos pos = entity.blockPosition();
        long key = pos.asLong();
        byte cached = offsetCells.get(key);
        if (cached == -1) {
            cached = 0;
            if (!broken && (backend == 1 || backend == 2)) {
                try {
                    Level level = entity.level();
                    boolean require = (boolean) sortingIs.invoke(activeBlockOffset, level.getBlockState(pos));
                    if (!require) {
                        belowPos.set(pos.getX(), pos.getY() - 1, pos.getZ());
                        require = (boolean) sortingIs.invoke(activeBlockBelowOffset, level.getBlockState(belowPos));
                    }
                    cached = (byte) (require ? 1 : 0);
                } catch (Throwable exception) {
                    broken = true;
                }
            }
            offsetCells.put(key, cached);
        }
        return (float) ((cached != 0 ? -0.14 : -0.04) - entity.bobOffs * 0.007957747154594767);
    }

    private float computeRotateStep(ItemEntity entity) {
        if (activeLastTick == 0 || Minecraft.getInstance().isPaused()) return 0;
        float step = (System.nanoTime() - activeLastTick) / 2.0e8f * activeRotateSpeed;
        try {
            Vec3 stuck = (Vec3) stuckGetter.invoke(entity);
            if (stuck != null && stuck.lengthSqr() > 0) step = (float) (step * stuck.x * 0.2);
        } catch (Throwable exception) {
            broken = true;
        }
        return step;
    }

    public void clearCache() {
        offsetCells.clear();
    }
}
