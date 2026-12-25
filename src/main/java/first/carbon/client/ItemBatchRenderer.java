package first.carbon.client;

import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import first.carbon.Carbon;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.debug.DebugScreenEntries;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.entity.ItemEntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.ItemClusterRenderState;
import net.minecraft.client.renderer.entity.state.ItemEntityRenderState;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.item.CuboidItemModelWrapper;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.TextureTransform;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.resources.model.cuboid.ItemTransform;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.lwjgl.opengl.GL33.*;

public final class ItemBatchRenderer {
    private final Logger logger = LoggerFactory.getLogger("Carbon");
    private final Int2ObjectOpenHashMap<List<GpuDroppedItemBatch>> buckets = new Int2ObjectOpenHashMap<>();
    private final IdentityHashMap<Class<?>, Boolean> dynamicFoil = new IdentityHashMap<>();
    private final Long2IntOpenHashMap lightCells = new Long2IntOpenHashMap();
    private final BlockPos.MutableBlockPos lightPos = new BlockPos.MutableBlockPos();
    private final List<Entity> remainingEntities = new ArrayList<>();
    private final List<Entity> remainingView = Collections.unmodifiableList(remainingEntities);
    private final ItemStackRenderState scratchState = new ItemStackRenderState();
    private final Vector3f irisCamera = new Vector3f();
    private ClientLevel level;
    private GpuShadowBatch shadows;
    private List<? extends String> genericItems = List.of();
    private Vec3 camera = Vec3.ZERO;
    private double originX, originY, originZ;
    private float partialTick, clock;
    private int ticks, foilTick, generation, program, entityProgram, framebuffer;
    private int irisGeneration = -1;
    private boolean active, fullMode, failed, showOutlines, frameHasOutlines;
    private boolean sceneValid, sceneStationary, sceneTickStable, sceneReused;
    private boolean sceneShadows, sceneOutlines, sceneHasOutlines, sceneDedicatedPhysics;
    private int sceneSkyDarken, sceneEntityCount, scenePhysicsState, sceneInstances, sceneCollected;
    private long sceneTick, sceneFoilTick, sceneBuilds, sceneReuses;
    private Entity sceneCameraEntity;
    private long budget;
    public int frame;
    public int collectFrame;
    public boolean interceptEntities;
    public volatile boolean sceneDirty = true;
    public volatile boolean blockCacheDirty = true;
    boolean capturing, collecting;
    public ItemEntityRenderState current;
    public int instances, collected, parents, drawCalls, cacheMisses, outlineDraws, reusedBatches, reusedPoses;
    public int shadowInstances, shadowDrawCalls;
    public long uploadedBytes, modelBytes, cacheUpdateNs;

    public void beginFrame(Camera camera, float partialTick, boolean showOutlines) {
        Minecraft minecraft = Minecraft.getInstance();
        boolean enabled = Carbon.CONFIG.enabled.get() && Carbon.CONFIG.optimizeDroppedItems.get() && Carbon.IRIS.canInstance();
        boolean full = Carbon.CONFIG.fullDroppedItemBatching.get();
        boolean dedicatedPhysics = Carbon.CONFIG.dedicatedItemPhysics.get();
        var generic = Carbon.CONFIG.genericDroppedItems.get();
        Vec3 pos = camera.position();
        if (level != minecraft.level || irisGeneration != Carbon.IRIS.generation || !genericItems.equals(generic)
                || Math.abs(pos.x - originX) > 1024 || Math.abs(pos.y - originY) > 1024 || Math.abs(pos.z - originZ) > 1024
                || !enabled && program != 0) {
            clear();
            level = minecraft.level;
            irisGeneration = Carbon.IRIS.generation;
            genericItems = List.copyOf(generic);
            originX = Math.floor(pos.x / 256) * 256;
            originY = Math.floor(pos.y / 256) * 256;
            originZ = Math.floor(pos.z / 256) * 256;
        }
        int physicsState = Carbon.PHYSICS.beginFrame(blockCacheDirty);
        frame++;
        this.camera = pos;
        irisCamera.set((float) (pos.x - originX), (float) (pos.y - originY), (float) (pos.z - originZ));
        this.partialTick = partialTick;
        this.showOutlines = showOutlines;
        ticks = level == null ? 0 : (int) (level.getGameTime() % 24000);
        clock = ticks + partialTick;
        foilTick = minecraft.gui.getGuiTicks();
        budget = (long) (Carbon.CONFIG.cacheUpdateBudgetMs.get() * 1_000_000);
        instances = collected = parents = drawCalls = cacheMisses = outlineDraws = reusedBatches = reusedPoses = 0;
        shadowInstances = shadowDrawCalls = 0;
        uploadedBytes = modelBytes = cacheUpdateNs = 0;
        active = fullMode = interceptEntities = frameHasOutlines = false;
        if (enabled && !failed && level != null && minecraft.getMainRenderTarget().getColorTexture() instanceof GlTexture
                && GL.getCapabilities().OpenGL33 && !Carbon.IRIS.shadowPass()) {
            if (program == 0) {
                try {
                    program = createProgram("dropped_instanced.vsh", "dropped_instanced.fsh");
                    entityProgram = createProgram("entity_instanced.vsh", "dropped_instanced.fsh");
                    shadows = new GpuShadowBatch(createProgram("shadow.vsh", "shadow.fsh"));
                    framebuffer = glGenFramebuffers();
                    logger.info("GPU item instancing ready: {} / {}", glGetString(GL_RENDERER), glGetString(GL_VERSION));
                } catch (Exception exception) {
                    clear();
                    failed = true;
                    logger.error("Dropped item instancing unavailable; retaining standard rendering", exception);
                }
            }
            active = !failed && program != 0 && entityProgram != 0;
        }
        fullMode = active && full && !minecraft.debugEntries.isCurrentlyEnabled(DebugScreenEntries.ENTITY_HITBOXES);
        boolean renderShadows = fullMode && minecraft.options.entityShadows().get() && !Carbon.IRIS.active();
        sceneReused = fullMode && sceneValid && sceneStationary && !sceneDirty && !blockCacheDirty
                && level.getSkyDarken() == sceneSkyDarken
                && level.getEntityCount() == sceneEntityCount
                && minecraft.getCameraEntity() == sceneCameraEntity
                && renderShadows == sceneShadows
                && showOutlines == sceneOutlines
                && dedicatedPhysics == sceneDedicatedPhysics
                && physicsState == scenePhysicsState
                && (sceneTickStable || level.getGameTime() == sceneTick && foilTick == sceneFoilTick)
                && level.getGameTime() / 24000 == sceneTick / 24000
                && !level.getChunkSource().getLightEngine().hasLightWork();
        if (blockCacheDirty) {
            lightCells.clear();
            lightCells.defaultReturnValue(-1);
            if (shadows != null) shadows.receivers.clear();
            blockCacheDirty = false;
        } else if (shadows != null && level != null && level.getSkyDarken() != sceneSkyDarken) {
            shadows.receivers.clear();
        }
        if (sceneReused) {
            instances = sceneInstances;
            collected = sceneCollected;
            frameHasOutlines = sceneHasOutlines;
            if (shadows != null) {
                shadows.count = shadows.retainedCount;
                shadows.flushed = false;
                shadowInstances = shadows.count;
            }
            for (var bucket : buckets.values()) {
                for (GpuDroppedItemBatch batch : bucket) {
                    if (batch.mode >= 0 && batch.retainedCount > 0) {
                        batch.count = batch.retainedCount;
                        batch.lastFrame = frame;
                    } else {
                        batch.count = 0;
                    }
                }
            }
        } else {
            if (!fullMode) {
                sceneValid = false;
                sceneDirty = true;
            }
            if (shadows != null) {
                shadows.count = 0;
                shadows.retainedCount = 0;
                shadows.flushed = false;
            }
            for (var bucket : buckets.values()) {
                for (GpuDroppedItemBatch batch : bucket) {
                    batch.count = 0;
                    batch.retainedCount = 0;
                }
            }
        }
    }

    // 全量模式在 entitiesForRendering 返回处高优先级拦截，未变化时 O(1) 复用场景。
    public Iterable<Entity> collect(Iterable<Entity> entities) {
        if (!fullMode) return entities;
        if (collectFrame == frame) return remainingView;
        collectFrame = frame;
        if (sceneReused) {
            sceneReuses++;
            return remainingView;
        }
        Minecraft minecraft = Minecraft.getInstance();
        var dispatcher = minecraft.getEntityRenderDispatcher();
        var cameraEntity = minecraft.getCameraEntity();
        boolean dedicatedPhysics = Carbon.CONFIG.dedicatedItemPhysics.get();
        boolean renderShadows = minecraft.options.entityShadows().get() && !Carbon.IRIS.active();
        boolean rendererChecked = false;
        boolean standardRenderer = false;
        boolean stationary = true;
        boolean tickStable = true;
        boolean budgetExhausted = false;
        remainingEntities.clear();
        collecting = true;
        try {
            for (Entity entity : entities) {
                if (!(entity instanceof ItemEntity item)) {
                    remainingEntities.add(entity);
                    continue;
                }
                if (item.isRemoved()) continue;
                boolean submitted = false;
                if (item.getClass() == ItemEntity.class && item.getType() == EntityType.ITEM && item != cameraEntity
                        && !item.isPassenger() && !item.isVehicle() && !item.hasCustomName() && !item.displayFireAnimation()) {
                    if (!rendererChecked) {
                        standardRenderer = dispatcher.getRenderer(item).getClass() == ItemEntityRenderer.class;
                        rendererChecked = true;
                    }
                    if (standardRenderer) {
                        int mode = Carbon.PHYSICS.modeFor(item);
                        if (mode == 0 || dedicatedPhysics) {
                            if (item.tickCount == 0) {
                                item.xOld = item.getX();
                                item.yOld = item.getY();
                                item.zOld = item.getZ();
                            }
                            Vec3 probe = item.getLightProbePosition(partialTick);
                            lightPos.set(Mth.floor(probe.x), Mth.floor(probe.y), Mth.floor(probe.z));
                            long key = lightPos.asLong();
                            int light = lightCells.get(key);
                            if (light == -1) {
                                light = LightCoordsUtil.pack(level.getBrightness(LightLayer.BLOCK, lightPos), level.getBrightness(LightLayer.SKY, lightPos));
                                lightCells.put(key, light);
                            }
                            boolean outline = showOutlines && minecraft.shouldEntityAppearGlowing(item);
                            int color = outline ? 0xFF000000 | (item.getTeamColor() & 0xFFFFFF) : 0;
                            EntityCache cached = ((EntityCacheAccess) item).carbon$cache();
                            boolean movingPos = item.xOld != item.getX() || item.yOld != item.getY() || item.zOld != item.getZ();
                            if (movingPos) {
                                if (cached.trackedTickCount == item.tickCount && cached.trackedX == item.getX()
                                        && cached.trackedY == item.getY() && cached.trackedZ == item.getZ()) {
                                    if (level.getGameTime() - cached.trackedGameTime >= 2 || level.tickRateManager().isEntityFrozen(item)) {
                                        movingPos = false;
                                    }
                                } else {
                                    cached.trackedTickCount = item.tickCount;
                                    cached.trackedGameTime = level.getGameTime();
                                    cached.trackedX = item.getX();
                                    cached.trackedY = item.getY();
                                    cached.trackedZ = item.getZ();
                                }
                            }
                            float x = (float) ((movingPos ? Mth.lerp(partialTick, item.xOld, item.getX()) : item.getX()) - originX);
                            float y = (float) ((movingPos ? Mth.lerp(partialTick, item.yOld, item.getY()) : item.getY()) - originY);
                            float z = (float) ((movingPos ? Mth.lerp(partialTick, item.zOld, item.getZ()) : item.getZ()) - originZ);
                            int status = submitEntity(item, item.getItem(), null, mode, light, outline, color, x, y, z, true);
                            if (status > 0) {
                                submitted = true;
                                if (renderShadows && shadows != null) {
                                    shadows.add(item, partialTick, originX, originY, originZ);
                                }
                                stationary &= status == 1 && !movingPos
                                        && !cached.dynamicModel
                                        && (mode != 0 || cached.batch.extensions == IClientItemExtensions.DEFAULT);
                                tickStable &= !cached.dynamicFoil
                                        && !(Carbon.PHYSICS.isItemPhysic() && item.tickCount == 0);
                            } else if (status == -1) {
                                budgetExhausted = true;
                            }
                        }
                    }
                }
                if (!submitted) {
                    remainingEntities.add(item);
                }
            }
        } finally {
            collecting = false;
        }
        for (var bucket : buckets.values()) {
            for (GpuDroppedItemBatch batch : bucket) {
                if (batch.mode >= 0) batch.retainedCount = batch.count;
            }
        }
        if (shadows != null) {
            shadows.retainedCount = shadows.count;
            shadowInstances = shadows.count;
        }
        sceneValid = !budgetExhausted;
        sceneDirty = false;
        sceneStationary = stationary;
        sceneTickStable = tickStable;
        sceneSkyDarken = level.getSkyDarken();
        sceneEntityCount = level.getEntityCount();
        sceneCameraEntity = cameraEntity;
        sceneShadows = renderShadows;
        sceneOutlines = showOutlines;
        sceneHasOutlines = frameHasOutlines;
        sceneDedicatedPhysics = dedicatedPhysics;
        scenePhysicsState = Carbon.PHYSICS.stateHash();
        sceneTick = level.getGameTime();
        sceneFoilTick = foilTick;
        sceneInstances = instances;
        sceneCollected = collected;
        sceneBuilds++;
        return remainingView;
    }

    // 专用物理化开关启用时，由目标物理模组的破坏性 Mixin 直接送入紧凑 GPU 管线。
    public boolean submitDedicated(ItemEntityRenderState state, int mode, PoseStack pose) {
        if (!active || capturing || !Carbon.CONFIG.dedicatedItemPhysics.get() || current != state || Carbon.IRIS.shadowPass()) return false;
        var access = (RenderStateAccess) state;
        ItemEntity entity = access.carbon$entity();
        ItemStack stack = access.carbon$stack();
        if (entity == null || entity.getClass() != ItemEntity.class || entity.level() != level || entity.isRemoved()
                || stack.isEmpty() || state.item.isEmpty() || level.getEntity(entity.getId()) != entity
                || Carbon.PHYSICS.modeFor(entity) != mode) return false;
        Matrix4fc matrix = pose.last().pose();
        if (Math.abs(matrix.m00() - 1) > 1e-5f || Math.abs(matrix.m11() - 1) > 1e-5f || Math.abs(matrix.m22() - 1) > 1e-5f
                || Math.abs(matrix.m01()) > 1e-5f || Math.abs(matrix.m02()) > 1e-5f || Math.abs(matrix.m10()) > 1e-5f
                || Math.abs(matrix.m12()) > 1e-5f || Math.abs(matrix.m20()) > 1e-5f || Math.abs(matrix.m21()) > 1e-5f
                || Math.abs(matrix.m03()) > 1e-5f || Math.abs(matrix.m13()) > 1e-5f || Math.abs(matrix.m23()) > 1e-5f
                || Math.abs(matrix.m33() - 1) > 1e-5f) return false;
        float x = (float) (matrix.m30() + camera.x - originX);
        float y = (float) (matrix.m31() + camera.y - originY);
        float z = (float) (matrix.m32() + camera.z - originZ);
        collecting = true;
        try {
            if (submitEntity(entity, stack, state.item, mode, state.lightCoords, state.outlineColor != 0, state.outlineColor, x, y, z, false) > 0) {
                current = null;
                return true;
            }
        } finally {
            collecting = false;
        }
        return false;
    }

    // 返回值：0=未接管，-1=新建网格预算耗尽，1=已提交且静止，2=已提交但仍在运动。
    private int submitEntity(ItemEntity entity, ItemStack stack, ItemStackRenderState providedState, int mode,
                             int light, boolean outline, int color, float x, float y, float z, boolean stepPhysics) {
        if (stack.isEmpty()) return 0;
        EntityCache cached = ((EntityCacheAccess) entity).carbon$cache();
        int version = stack.getComponents() instanceof ComponentVersion components ? components.imo$version() : 0;
        Minecraft minecraft = Minecraft.getInstance();
        if (cached.stack != stack || cached.generation != generation || cached.version != version) {
            cached.generation = generation;
            cached.stack = stack;
            cached.version = version;
            cached.batch = null;
            cached.excluded = stack.is(Items.TRIDENT) || stack.is(Items.SPYGLASS);
            if (!genericItems.isEmpty()) {
                var id = BuiltInRegistries.ITEM.getKey(stack.getItem());
                cached.excluded |= genericItems.contains(id.toString()) || genericItems.contains(id.getNamespace() + ":*");
            }
            var modelId = stack.get(DataComponents.ITEM_MODEL);
            cached.dynamicModel = modelId == null || minecraft.getModelManager().getItemModel(modelId).getClass() != CuboidItemModelWrapper.class;
            if (!stack.has(DataComponents.ENCHANTMENT_GLINT_OVERRIDE)) {
                cached.dynamicFoil = dynamicFoil.computeIfAbsent(stack.getItem().getClass(), type -> {
                    try {
                        return type.getMethod("isFoil", ItemStack.class).getDeclaringClass() != Item.class;
                    } catch (ReflectiveOperationException exception) {
                        return true;
                    }
                });
            } else {
                cached.dynamicFoil = false;
            }
        }
        if (cached.excluded) return 0;
        boolean foil = ((FoilState) (Object) stack).imo$foil(foilTick);
        if (foil && (stack.is(ItemTags.COMPASSES) || stack.is(Items.CLOCK))) return 0;
        int renderedCount = ItemClusterRenderState.getRenderedAmount(stack.getCount());
        boolean needResolve = cached.batch == null || cached.batch.closed || cached.dynamicModel
                || cached.mode != mode || cached.renderedCount != renderedCount
                || cached.foil != foil || cached.outline != outline;
        if (needResolve) {
            ItemStackRenderState state = providedState;
            if (state == null) {
                scratchState.clear();
                minecraft.getItemModelResolver().updateForNonLiving(scratchState, stack, ItemDisplayContext.GROUND, entity);
                state = scratchState;
            }
            if (state.isEmpty()) return 0;
            boolean gui3d = state.getModelBoundingBox().getZsize() > 0.0625;
            int copies = mode == 1 ? (renderedCount > 1 ? 2 : 1) : mode == 2 && gui3d ? 1 : renderedCount;
            boolean spread = mode == 0 && copies > 1 && IClientItemExtensions.of(stack).shouldSpreadAsEntity(stack);
            float sx = spread ? (gui3d ? 0.15f : 0.075f) : 0;
            float sz = spread && gui3d ? 0.15f : 0;
            var identity = ((ItemStateAccess) state).imo$identity();
            GpuDroppedItemBatch batch = cached.batch;
            if (batch == null || batch.closed || !batch.model.equals(identity) || batch.mode != mode
                    || batch.copies != copies || batch.spreadX != sx || batch.spreadZ != sz
                    || batch.foil != foil || batch.outline != outline) {
                int hash = ItemStack.hashItemAndComponents(stack);
                List<GpuDroppedItemBatch> bucket = buckets.get(hash);
                batch = null;
                if (bucket != null) {
                    for (GpuDroppedItemBatch candidate : bucket) {
                        if (candidate.model.equals(identity) && candidate.mode == mode && candidate.copies == copies
                                && candidate.spreadX == sx && candidate.spreadY == sx && candidate.spreadZ == sz
                                && candidate.foil == foil && candidate.outline == outline
                                && ItemStack.isSameItemSameComponents(candidate.stack, stack)) {
                            batch = candidate;
                            break;
                        }
                    }
                }
                if (batch == null) {
                    if (budget > 0 && cacheUpdateNs >= budget) return -1;
                    long start = System.nanoTime();
                    try {
                        batch = new GpuDroppedItemBatch(stack, state, this, mode, ItemClusterRenderState.getSeedForItemStack(stack),
                                copies, sx, sx, sz, 0, outline);
                        buckets.computeIfAbsent(hash, key -> new ArrayList<>()).add(batch);
                        modelBytes += batch.meshBytes;
                        cacheMisses++;
                    } catch (IllegalArgumentException exception) {
                        logger.debug("Retaining standard rendering for {}: {}", stack.getItem(), exception.getMessage());
                    } catch (RuntimeException exception) {
                        logger.warn("Unable to cache dropped item {}", stack.getItem(), exception);
                    }
                    cacheUpdateNs += System.nanoTime() - start;
                }
            }
            cached.mode = mode;
            cached.renderedCount = renderedCount;
            cached.copies = copies;
            cached.spreadX = sx;
            cached.spreadY = sx;
            cached.spreadZ = sz;
            cached.spacing = 0;
            cached.foil = foil;
            cached.outline = outline;
            cached.batch = batch;
        }
        GpuDroppedItemBatch batch = cached.batch;
        if (batch == null || batch.lastFrame == frame && batch.count >= 65536) return 0;
        if (batch.lastFrame != frame) {
            batch.lastFrame = frame;
            batch.count = 0;
        }
        if (stack.getComponents() instanceof ComponentVersion components) components.imo$track();
        boolean moving = false;
        float p0, p1, p2, p3;
        if (mode == 0) {
            p0 = entity.tickCount - (float) ticks;
            p1 = entity.bobOffs;
            p2 = batch.extensions == IClientItemExtensions.DEFAULT || batch.extensions.shouldBobAsEntity(stack) ? 1.0f : 0.0f;
            p3 = 0.0f;
        } else if (mode == 1) {
            if (stepPhysics) moving = Carbon.PHYSICS.stepItemPhysic(entity, batch.usesBlockLight);
            p0 = entity.getXRot();
            p1 = entity.getYRot();
            p2 = batch.usesBlockLight ? -0.2f : 0.0f;
            p3 = batch.usesBlockLight ? -0.08f : Carbon.PHYSICS.itemPhysicGroundZ(entity);
        } else {
            if (stepPhysics) moving = Carbon.PHYSICS.stepPhysicsMod(entity, batch.gui3d, partialTick);
            p0 = entity.flyDist;
            p1 = entity.bobOffs;
            p2 = 0.0f;
            p3 = 0.0f;
        }
        batch.addEntity(x, y, z, p0, p1, p2, p3, light, color);
        if (outline) frameHasOutlines = true;
        if (cached.lastFrame != frame) {
            cached.lastFrame = frame;
            collected++;
        }
        parents++;
        instances += batch.copies;
        return moving ? 2 : 1;
    }

    // 只在物理模组已选中该实体且本 tick 的落地姿态稳定时复用。
    public boolean resting(ItemEntityRenderState state, PoseStack.Pose input, int copies) {
        if (!active || capturing || current != state || Carbon.IRIS.shadowPass()) return false;
        var access = (RenderStateAccess) state;
        ItemEntity entity = access.carbon$entity();
        ItemStack stack = access.carbon$stack();
        if (entity == null || entity.getClass() != ItemEntity.class || stack.isEmpty()) return false;
        EntityCache cache = ((EntityCacheAccess) entity).carbon$cache();
        boolean sameTick = cache.restTick == foilTick && cache.lastFrame == frame - 1 && cache.restAge == entity.tickCount;
        cache.restTick = -1;
        if (!entity.onGround()) return false;
        int version = stack.getComponents() instanceof ComponentVersion components ? components.imo$version() : 0;
        var identity = ((ItemStateAccess) state.item).imo$identity();
        if (sameTick && cache.restPose != null && cache.generation == generation && cache.stack == stack && cache.batch != null
                && !cache.batch.closed && cache.batch.mode == -1 && cache.batch.model.equals(identity) && cache.copies == copies && cache.version == version
                && cache.pitch == entity.getXRot() && cache.yaw == entity.getYRot()
                && cache.input.pose().equals(input.pose()) && cache.input.normal().equals(input.normal())
                && submit(state, cache.restPose, state.lightCoords, copies, cache.spreadX, cache.spreadY, cache.spreadZ, cache.spacing)) {
            cache.restTick = foilTick;
            reusedPoses++;
            return true;
        }
        cache.pitch = entity.getXRot();
        cache.yaw = entity.getYRot();
        if (cache.input == null) cache.input = input.copy();
        else {
            cache.input.pose().set(input.pose());
            cache.input.normal().set(input.normal());
        }
        cache.restAge = entity.tickCount;
        cache.sampling = frame;
        return false;
    }

    // 兼容路径接受通过上游筛选的实际姿态提交，静止批次复用已上传的数据。
    public boolean submit(ItemEntityRenderState state, PoseStack.Pose pose, int light, int copies,
                          float spreadX, float spreadY, float spreadZ, float spacing) {
        if (!active || capturing || !pose.pose().isAffine() || Carbon.IRIS.shadowPass()) return false;
        var access = (RenderStateAccess) state;
        ItemEntity entity = access.carbon$entity();
        ItemStack stack = access.carbon$stack();
        if (entity == null || entity.getClass() != ItemEntity.class || entity.level() != level || entity.isRemoved()
                || stack.isEmpty() || state.item.isEmpty()) return false;
        EntityCache cached = ((EntityCacheAccess) entity).carbon$cache();
        int version = stack.getComponents() instanceof ComponentVersion components ? components.imo$version() : 0;
        if (cached.stack != stack || cached.generation != generation || cached.version != version) {
            if (level.getEntity(entity.getId()) != entity) return false;
            cached.generation = generation;
            cached.stack = stack;
            cached.version = version;
            cached.batch = null;
            cached.excluded = stack.is(Items.TRIDENT) || stack.is(Items.SPYGLASS);
            if (!genericItems.isEmpty()) {
                var id = BuiltInRegistries.ITEM.getKey(stack.getItem());
                cached.excluded |= genericItems.contains(id.toString()) || genericItems.contains(id.getNamespace() + ":*");
            }
        }
        if (cached.excluded) return false;
        boolean foil = ((FoilState) (Object) stack).imo$foil(foilTick);
        if (foil && (stack.is(ItemTags.COMPASSES) || stack.is(Items.CLOCK))) return false;
        boolean outline = state.outlineColor != 0;
        var identity = ((ItemStateAccess) state.item).imo$identity();
        if (cached.batch == null || cached.batch.closed || cached.mode != -1 || !cached.batch.model.equals(identity)
                || cached.copies != copies || cached.spreadX != spreadX || cached.spreadY != spreadY
                || cached.spreadZ != spreadZ || cached.spacing != spacing || cached.foil != foil || cached.outline != outline) {
            int hash = ItemStack.hashItemAndComponents(stack);
            List<GpuDroppedItemBatch> bucket = buckets.get(hash);
            GpuDroppedItemBatch batch = null;
            if (bucket != null) {
                for (GpuDroppedItemBatch candidate : bucket) {
                    if (candidate.model.equals(identity) && candidate.mode == -1 && candidate.copies == copies
                            && candidate.spreadX == spreadX && candidate.spreadY == spreadY && candidate.spreadZ == spreadZ
                            && candidate.spacing == spacing && candidate.foil == foil && candidate.outline == outline
                            && ItemStack.isSameItemSameComponents(candidate.stack, stack)) {
                        batch = candidate;
                        break;
                    }
                }
            }
            if (batch == null) {
                if (budget > 0 && cacheUpdateNs >= budget) return false;
                long start = System.nanoTime();
                try {
                    batch = new GpuDroppedItemBatch(stack, state.item, this, -1, state.seed, copies, spreadX, spreadY, spreadZ, spacing, outline);
                    buckets.computeIfAbsent(hash, key -> new ArrayList<>()).add(batch);
                    modelBytes += batch.meshBytes;
                    cacheMisses++;
                } catch (IllegalArgumentException exception) {
                    logger.debug("Retaining standard rendering for {}: {}", stack.getItem(), exception.getMessage());
                } catch (RuntimeException exception) {
                    logger.warn("Unable to cache dropped item {}", stack.getItem(), exception);
                }
                cacheUpdateNs += System.nanoTime() - start;
            }
            cached.mode = -1;
            cached.copies = copies;
            cached.spreadX = spreadX;
            cached.spreadY = spreadY;
            cached.spreadZ = spreadZ;
            cached.spacing = spacing;
            cached.foil = foil;
            cached.outline = outline;
            cached.batch = batch;
        }
        GpuDroppedItemBatch batch = cached.batch;
        if (batch == null || batch.lastFrame == frame && batch.count >= 65536) return false;
        if (batch.lastFrame != frame) {
            batch.lastFrame = frame;
            batch.count = 0;
        }
        batch.add(pose, light, state.outlineColor);
        if (outline) frameHasOutlines = true;
        cached.restTick = -1;
        if (cached.sampling == frame && cached.pitch == entity.getXRot() && cached.yaw == entity.getYRot()) {
            cached.sampling = -1;
            cached.restTick = foilTick;
            if (cached.restPose == null) cached.restPose = pose.copy();
            else {
                cached.restPose.pose().set(pose.pose());
                cached.restPose.normal().set(pose.normal());
            }
        }
        if (cached.lastFrame != frame) {
            cached.lastFrame = frame;
            collected++;
        }
        parents++;
        instances += copies;
        return true;
    }

    public boolean hasOutlines() {
        return frameHasOutlines;
    }

    public boolean collectingScene() {
        return collecting;
    }

    public void flush(CameraRenderState state) {
        if (active && !Carbon.IRIS.shadowPass()) {
            active = false;
            boolean hasShadows = shadows != null && shadows.count > 0 && !shadows.flushed && !Carbon.IRIS.active();
            if (instances > 0 || hasShadows) {
                boolean hasOutlines = false;
                if (instances > 0) {
                    if (Carbon.IRIS.active()) {
                        var view = RenderSystem.getModelViewStack();
                        int[] previous = Carbon.IRIS.capture(null);
                        view.pushMatrix();
                        view.set(state.viewRotationMatrix);
                        try {
                            for (var bucket : buckets.values()) {
                                for (GpuDroppedItemBatch batch : bucket) {
                                    if (batch.lastFrame == frame && batch.count > 0) {
                                        long uploaded = batch.upload();
                                        uploadedBytes += uploaded;
                                        if (uploaded == 0) reusedBatches++;
                                        Carbon.SODIUM.mark(batch.sprites);
                                        hasOutlines |= batch.outline;
                                        for (int pass = 0; pass < (batch.foil ? 2 : 1); pass++) {
                                            for (var mesh : batch.meshes) {
                                                var type = pass == 0 ? mesh.type : ItemFeatureRenderer.getFoilRenderType(mesh.type, true);
                                                if (batch.mode < 0) {
                                                    Carbon.IRIS.draw(type, mesh.vertices, mesh.vertexBuffer, mesh.indexBuffer, mesh.format,
                                                            mesh.indices, batch.count, batch.copies, batch.copyOffsets, batch.instanceBuffer);
                                                } else {
                                                    Carbon.IRIS.drawEntity(type, mesh.vertices, mesh.vertexBuffer, mesh.indexBuffer, mesh.format,
                                                            mesh.indices, batch.count, batch.copies, batch.copyOffsets, batch.instanceBuffer,
                                                            batch.mode, batch.mode == 1 ? batch.usesBlockLight : batch.gui3d,
                                                            irisCamera, clock, batch.mode == 0 ? batch.vanillaBaseY : batch.physicsPivotY);
                                                }
                                                drawCalls++;
                                            }
                                        }
                                    }
                                }
                            }
                        } finally {
                            view.popMatrix();
                            Carbon.IRIS.restore(previous);
                        }
                    } else {
                        try (GpuFrame gpuFrame = new GpuFrame(framebuffer); MemoryStack memory = MemoryStack.stackPush()) {
                            int boundProgram = 0;
                            for (var bucket : buckets.values()) {
                                for (GpuDroppedItemBatch batch : bucket) {
                                    if (batch.lastFrame == frame && batch.count > 0) {
                                        long uploaded = batch.upload();
                                        uploadedBytes += uploaded;
                                        if (uploaded == 0) reusedBatches++;
                                        Carbon.SODIUM.mark(batch.sprites);
                                        hasOutlines |= batch.outline;
                                        int drawProgram = batch.mode < 0 ? program : entityProgram;
                                        if (boundProgram != drawProgram) {
                                            boundProgram = drawProgram;
                                            setCommonUniforms(drawProgram, state, memory);
                                        }
                                        glUniform1i(glGetUniformLocation(drawProgram, "Copies"), batch.copies);
                                        glUniform3fv(glGetUniformLocation(drawProgram, "Offsets[0]"), batch.copyOffsets);
                                        if (batch.mode >= 0) {
                                            glUniform1i(glGetUniformLocation(drawProgram, "Mode"), batch.mode);
                                            glUniform1i(glGetUniformLocation(drawProgram, "Gui3d"), (batch.mode == 1 ? batch.usesBlockLight : batch.gui3d) ? 1 : 0);
                                            glUniform3f(glGetUniformLocation(drawProgram, "Camera"), irisCamera.x, irisCamera.y, irisCamera.z);
                                            glUniform1f(glGetUniformLocation(drawProgram, "Clock"), clock);
                                            glUniform1f(glGetUniformLocation(drawProgram, "ScaleY"), batch.mode == 0 ? batch.vanillaBaseY : batch.physicsPivotY);
                                        }
                                        for (int pass = 0; pass < (batch.foil ? 2 : 1); pass++) {
                                            glUniform1i(glGetUniformLocation(drawProgram, "Pass"), pass);
                                            if (pass != 0) {
                                                glEnable(GL_BLEND);
                                                glBlendFuncSeparate(GL_SRC_COLOR, GL_ONE, GL_ZERO, GL_ONE);
                                                glDepthMask(false);
                                                glDepthFunc(GL_EQUAL);
                                                glUniformMatrix4fv(glGetUniformLocation(drawProgram, "TextureMat"), false,
                                                        TextureTransform.GLINT_TEXTURING.getMatrix().get(memory.mallocFloat(16)));
                                                glUniform1f(glGetUniformLocation(drawProgram, "GlintAlpha"), Minecraft.getInstance().options.glintStrength().get().floatValue());
                                            }
                                            for (var mesh : batch.meshes) {
                                                if (mesh.cull) glEnable(GL_CULL_FACE); else glDisable(GL_CULL_FACE);
                                                gpuFrame.bindTexture(0, pass == 0 ? mesh.texture : ItemFeatureRenderer.ENCHANTED_GLINT_ITEM);
                                                glBindVertexArray(mesh.vao);
                                                glDrawElementsInstanced(GL_TRIANGLES, mesh.indices, GL_UNSIGNED_INT, 0, batch.count * batch.copies);
                                                drawCalls++;
                                            }
                                        }
                                        glDisable(GL_BLEND);
                                        glDepthMask(true);
                                        glDepthFunc(GL_LEQUAL);
                                    }
                                }
                            }
                            if (hasShadows) {
                                uploadedBytes += shadows.draw(state, gpuFrame);
                                shadowDrawCalls++;
                                hasShadows = false;
                            }
                        }
                    }
                }
                if (hasShadows) {
                    try (GpuFrame gpuFrame = new GpuFrame(framebuffer)) {
                        uploadedBytes += shadows.draw(state, gpuFrame);
                        shadowDrawCalls++;
                    }
                }
                if (hasOutlines) {
                    var outlineTarget = Minecraft.getInstance().levelRenderer.entityOutlineTarget();
                    if (outlineTarget != null && outlineTarget.getColorTexture() instanceof GlTexture) {
                        try (GpuFrame gpuFrame = new GpuFrame(framebuffer, outlineTarget); MemoryStack memory = MemoryStack.stackPush()) {
                            int boundProgram = 0;
                            for (var bucket : buckets.values()) {
                                for (GpuDroppedItemBatch batch : bucket) {
                                    if (batch.lastFrame == frame && batch.count > 0 && batch.outline) {
                                        int drawProgram = batch.mode < 0 ? program : entityProgram;
                                        if (boundProgram != drawProgram) {
                                            boundProgram = drawProgram;
                                            setCommonUniforms(drawProgram, state, memory);
                                            glUniform1i(glGetUniformLocation(drawProgram, "Pass"), 2);
                                        }
                                        glUniform1i(glGetUniformLocation(drawProgram, "Copies"), batch.copies);
                                        glUniform3fv(glGetUniformLocation(drawProgram, "Offsets[0]"), batch.copyOffsets);
                                        if (batch.mode >= 0) {
                                            glUniform1i(glGetUniformLocation(drawProgram, "Mode"), batch.mode);
                                            glUniform1i(glGetUniformLocation(drawProgram, "Gui3d"), (batch.mode == 1 ? batch.usesBlockLight : batch.gui3d) ? 1 : 0);
                                            glUniform3f(glGetUniformLocation(drawProgram, "Camera"), irisCamera.x, irisCamera.y, irisCamera.z);
                                            glUniform1f(glGetUniformLocation(drawProgram, "Clock"), clock);
                                            glUniform1f(glGetUniformLocation(drawProgram, "ScaleY"), batch.mode == 0 ? batch.vanillaBaseY : batch.physicsPivotY);
                                        }
                                        for (var mesh : batch.meshes) {
                                            if (mesh.cull) glEnable(GL_CULL_FACE); else glDisable(GL_CULL_FACE);
                                            gpuFrame.bindTexture(0, mesh.texture);
                                            glBindVertexArray(mesh.vao);
                                            glDrawElementsInstanced(GL_TRIANGLES, mesh.indices, GL_UNSIGNED_INT, 0, batch.count * batch.copies);
                                            drawCalls++;
                                            outlineDraws++;
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            if ((frame & 63) == 0) {
                long allocated = 0;
                int count = 0;
                for (var bucket : buckets.values()) {
                    for (GpuDroppedItemBatch batch : bucket) {
                        allocated += batch.meshBytes + batch.capacity * (long) batch.instanceStride * 3;
                        count++;
                    }
                }
                var entries = buckets.values().iterator();
                while (entries.hasNext()) {
                    var bucket = entries.next();
                    var iterator = bucket.iterator();
                    while (iterator.hasNext()) {
                        GpuDroppedItemBatch batch = iterator.next();
                        if (frame - batch.lastFrame > 300 || batch.lastFrame != frame && (allocated > 67108864 || count > 256)) {
                            allocated -= batch.meshBytes + batch.capacity * (long) batch.instanceStride * 3;
                            count--;
                            batch.close();
                            iterator.remove();
                        }
                    }
                    if (bucket.isEmpty()) entries.remove();
                }
            }
        }
    }

    private void setCommonUniforms(int drawProgram, CameraRenderState state, MemoryStack memory) {
        glUseProgram(drawProgram);
        glUniformMatrix4fv(glGetUniformLocation(drawProgram, "View"), false, state.viewRotationMatrix.get(memory.mallocFloat(16)));
        glUniformMatrix4fv(glGetUniformLocation(drawProgram, "Projection"), false, state.projectionMatrix.get(memory.mallocFloat(16)));
        glUniform1i(glGetUniformLocation(drawProgram, "Sampler0"), 0);
        glUniform1i(glGetUniformLocation(drawProgram, "Sampler2"), 2);
        glUniform4f(glGetUniformLocation(drawProgram, "ColorModulator"), 1, 1, 1, 1);
        var fog = state.fogData;
        glUniform4f(glGetUniformLocation(drawProgram, "FogColor"), fog.color.x, fog.color.y, fog.color.z, fog.color.w);
        glUniform1f(glGetUniformLocation(drawProgram, "FogStart"), fog.environmentalStart);
        glUniform1f(glGetUniformLocation(drawProgram, "FogEnd"), fog.environmentalEnd);
        glUniform1f(glGetUniformLocation(drawProgram, "RenderFogStart"), fog.renderDistanceStart);
        glUniform1f(glGetUniformLocation(drawProgram, "RenderFogEnd"), fog.renderDistanceEnd);
    }

    static void setShadowUniforms(int drawProgram, CameraRenderState state) {
        var renderer = Carbon.RENDERER;
        glUseProgram(drawProgram);
        try (MemoryStack memory = MemoryStack.stackPush()) {
            glUniformMatrix4fv(glGetUniformLocation(drawProgram, "View"), false, state.viewRotationMatrix.get(memory.mallocFloat(16)));
            glUniformMatrix4fv(glGetUniformLocation(drawProgram, "Projection"), false, state.projectionMatrix.get(memory.mallocFloat(16)));
        }
        glUniform3f(glGetUniformLocation(drawProgram, "Camera"), (float) (state.pos.x - renderer.originX),
                (float) (state.pos.y - renderer.originY), (float) (state.pos.z - renderer.originZ));
        glUniform1i(glGetUniformLocation(drawProgram, "Sampler0"), 0);
        glUniform4f(glGetUniformLocation(drawProgram, "ColorModulator"), 1, 1, 1, 1);
        var fog = state.fogData;
        glUniform4f(glGetUniformLocation(drawProgram, "FogColor"), fog.color.x, fog.color.y, fog.color.z, fog.color.w);
        glUniform1f(glGetUniformLocation(drawProgram, "FogStart"), fog.environmentalStart);
        glUniform1f(glGetUniformLocation(drawProgram, "FogEnd"), fog.environmentalEnd);
        glUniform1f(glGetUniformLocation(drawProgram, "RenderFogStart"), fog.renderDistanceStart);
        glUniform1f(glGetUniformLocation(drawProgram, "RenderFogEnd"), fog.renderDistanceEnd);
    }

    int createProgram(String vertex, String fragment) throws Exception {
        int result = glCreateProgram();
        try {
            for (var entry : Map.of(GL_VERTEX_SHADER, vertex, GL_FRAGMENT_SHADER, fragment).entrySet()) {
                int shader = glCreateShader(entry.getKey());
                try (InputStream stream = getClass().getResourceAsStream("/assets/carbon/shaders/" + entry.getValue())) {
                    if (stream == null) throw new IllegalStateException("Missing shader " + entry.getValue());
                    glShaderSource(shader, new String(stream.readAllBytes(), StandardCharsets.UTF_8));
                    glCompileShader(shader);
                    if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE) throw new IllegalStateException(glGetShaderInfoLog(shader));
                    glAttachShader(result, shader);
                } finally {
                    glDeleteShader(shader);
                }
            }
            glLinkProgram(result);
            if (glGetProgrami(result, GL_LINK_STATUS) == GL_FALSE) throw new IllegalStateException(glGetProgramInfoLog(result));
            int lighting = glGetUniformBlockIndex(result, "Lighting");
            if (lighting != GL_INVALID_INDEX) glUniformBlockBinding(result, lighting, 3);
            return result;
        } catch (Exception exception) {
            glDeleteProgram(result);
            throw exception;
        }
    }

    public void invalidate() {
        if (RenderSystem.isOnRenderThread()) clear();
        else Minecraft.getInstance().execute(this::clear);
    }

    private void clear() {
        active = fullMode = failed = interceptEntities = frameHasOutlines = false;
        current = null;
        level = null;
        generation++;
        sceneValid = sceneStationary = sceneTickStable = sceneReused = sceneHasOutlines = false;
        sceneDirty = blockCacheDirty = true;
        sceneCameraEntity = null;
        sceneInstances = sceneCollected = 0;
        sceneBuilds = sceneReuses = 0;
        remainingEntities.clear();
        lightCells.clear();
        lightCells.defaultReturnValue(-1);
        dynamicFoil.clear();
        for (var bucket : buckets.values()) for (GpuDroppedItemBatch batch : bucket) batch.close();
        buckets.clear();
        if (program != 0) glDeleteProgram(program);
        if (entityProgram != 0) glDeleteProgram(entityProgram);
        if (framebuffer != 0) glDeleteFramebuffers(framebuffer);
        program = entityProgram = framebuffer = 0;
        if (shadows != null) shadows.close();
        shadows = null;
    }

    public String statistics() {
        return String.format(Locale.ROOT, "%d instances (%d collected), %d poses, %d instanced draws, %d outline draws, %d shadow instances/%d shadow draws, %d scene builds/%d reuses, %d unchanged batches, %d reused poses, %d new meshes, %d instance bytes/frame, %d mesh bytes/frame, %.3f ms mesh cache",
                instances, collected, parents, drawCalls, outlineDraws, shadowInstances, shadowDrawCalls, sceneBuilds, sceneReuses, reusedBatches, reusedPoses, cacheMisses, uploadedBytes, modelBytes, cacheUpdateNs / 1_000_000.0);
    }

    public interface ComponentVersion {
        int imo$version();
        void imo$track();
        boolean imo$tracked();
    }

    public interface FoilState {
        boolean imo$foil(int tick);
    }

    public interface BufferAccess {
        int imo$handle();
    }

    public interface EntityCacheAccess {
        EntityCache carbon$cache();
        void carbon$invalidate();
    }

    public interface RenderStateAccess {
        ItemEntity carbon$entity();
        ItemStack carbon$stack();
        void carbon$set(ItemEntity entity, ItemStack stack);
    }

    public interface ItemStateAccess {
        ItemStack imo$stack();
        void imo$stack(ItemStack stack);
        List<Object> imo$identity();
        ItemTransform carbon$firstTransform();
    }

    public static final class EntityCache {
        private ItemStack stack;
        private GpuDroppedItemBatch batch;
        private int version, generation, copies, renderedCount, mode = -2;
        int lastFrame, shadowFrame;
        float shadowRadius, shadowStrength, shadowEffectiveRadius;
        Vec3 shadowPosition;
        List<EntityRenderState.ShadowPiece> shadowPieces;
        private boolean foil, outline, excluded, dynamicModel, dynamicFoil;
        private int sampling, restAge, restTick = -1, trackedTickCount = Integer.MIN_VALUE;
        private long trackedGameTime;
        private double trackedX, trackedY, trackedZ;
        private float pitch, yaw, spreadX, spreadY, spreadZ, spacing;
        private PoseStack.Pose input, restPose;
    }
}
