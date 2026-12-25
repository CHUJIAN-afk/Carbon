package first.carbon.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexFormat;
import first.carbon.Carbon;
import first.carbon.client.ItemBatchRenderer.ComponentVersion;
import first.carbon.client.ItemBatchRenderer.FoilState;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.OutlineBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.entity.ItemEntityRenderer;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.SimpleBakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;

import static org.lwjgl.opengl.GL33.*;

public final class DroppedItemBatchRenderer {
    private final Logger logger = LoggerFactory.getLogger("Carbon");
    private final Int2ObjectOpenHashMap<List<GpuDroppedItemBatch>> buckets = new Int2ObjectOpenHashMap<>();
    private final IdentityHashMap<Class<?>, Boolean> dynamicFoil = new IdentityHashMap<>();
    private final Long2IntOpenHashMap lightCells = new Long2IntOpenHashMap();
    private final BlockPos.MutableBlockPos lightPos = new BlockPos.MutableBlockPos();
    private final List<Entity> remainingEntities = new ArrayList<>();
    private final List<Entity> remainingView = Collections.unmodifiableList(remainingEntities);
    final IdentityHashMap<SpriteContents, Boolean> opaqueSprites = new IdentityHashMap<>();
    private final Matrix4f view = new Matrix4f();
    private final Matrix4f projection = new Matrix4f();
    private final Vector3f irisCamera = new Vector3f();
    private ClientLevel level;
    private LevelRenderer levelRenderer;
    private MultiBufferSource.BufferSource world;
    private OutlineBufferSource outlines;
    private GpuShadowBatch shadows;
    private List<? extends String> genericItems = List.of();
    private Vec3 camera = Vec3.ZERO;
    private double originX, originY, originZ;
    private float partialTick, clock;
    private int ticks, foilTick, generation, program, entityProgram;
    private int irisGeneration = -1;
    private boolean active, fullMode, failed;
    private boolean sceneValid, sceneStationary, sceneTickStable, sceneReused;
    private boolean sceneShadows, sceneOutlines, sceneDedicatedPhysics;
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
    public ItemEntity current;
    public int instances, collected, parents, drawCalls, cacheMisses, outlineDraws, reusedBatches, reusedPoses;
    public int shadowInstances, shadowDrawCalls;
    public long uploadedBytes, modelBytes, cacheUpdateNs;

    public void beginFrame(Camera camera, Matrix4f view, Matrix4f projection, float partialTick, LevelRenderer levelRenderer) {
        Minecraft minecraft = Minecraft.getInstance();
        boolean enabled = Carbon.CONFIG.enabled.get() && Carbon.CONFIG.optimizeDroppedItems.get() && Carbon.IRIS.canInstance();
        boolean full = Carbon.CONFIG.fullDroppedItemBatching.get();
        boolean dedicatedPhysics = Carbon.CONFIG.dedicatedItemPhysics.get();
        var generic = Carbon.CONFIG.genericDroppedItems.get();
        Vec3 pos = camera.getPosition();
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
        this.view.set(view);
        this.projection.set(projection);
        this.partialTick = partialTick;
        this.levelRenderer = levelRenderer;
        ticks = level == null ? 0 : (int) (level.getGameTime() % 24000);
        clock = ticks + partialTick;
        foilTick = minecraft.gui.getGuiTicks();
        budget = (long) (Carbon.CONFIG.cacheUpdateBudgetMs.get() * 1_000_000);
        instances = collected = parents = drawCalls = cacheMisses = outlineDraws = reusedBatches = reusedPoses = 0;
        shadowInstances = shadowDrawCalls = 0;
        uploadedBytes = modelBytes = cacheUpdateNs = 0;
        active = fullMode = interceptEntities = false;
        if (enabled && !failed && level != null && GL.getCapabilities().OpenGL33 && !Carbon.IRIS.shadowPass()) {
            if (program == 0) {
                int fragment = 0;
                int shadowFragment = 0;
                try {
                    fragment = compile(GL_FRAGMENT_SHADER, "dropped_instanced.fsh");
                    program = createProgram("dropped_instanced.vsh", fragment);
                    entityProgram = createProgram("entity_instanced.vsh", fragment);
                    shadowFragment = compile(GL_FRAGMENT_SHADER, "shadow.fsh");
                    shadows = new GpuShadowBatch(createProgram("shadow.vsh", shadowFragment));
                    logger.info("GPU item instancing ready: {} / {}", glGetString(GL_RENDERER), glGetString(GL_VERSION));
                } catch (Exception exception) {
                    failed = true;
                    logger.error("Dropped item instancing unavailable; retaining standard rendering", exception);
                } finally {
                    if (fragment != 0) glDeleteShader(fragment);
                    if (shadowFragment != 0) glDeleteShader(shadowFragment);
                }
            }
            active = program != 0 && entityProgram != 0;
            world = minecraft.renderBuffers().bufferSource();
            outlines = minecraft.renderBuffers().outlineBufferSource();
        }
        fullMode = active && full && !minecraft.getEntityRenderDispatcher().shouldRenderHitBoxes();
        boolean renderShadows = fullMode && minecraft.options.entityShadows().get()
                && ((ShadowSettings) minecraft.getEntityRenderDispatcher()).imo$shadows()
                && Carbon.IRIS.vanillaShadows();
        boolean showOutlines = fullMode && levelRenderer != null && levelRenderer.shouldShowEntityOutlines();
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
        var player = minecraft.player;
        var cameraEntity = minecraft.getCameraEntity();
        boolean dedicatedPhysics = Carbon.CONFIG.dedicatedItemPhysics.get();
        boolean renderShadows = minecraft.options.entityShadows().get()
                && ((ShadowSettings) dispatcher).imo$shadows()
                && Carbon.IRIS.vanillaShadows();
        boolean showOutlines = levelRenderer != null && levelRenderer.shouldShowEntityOutlines();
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
                        && !item.isPassenger() && !item.isVehicle() && !item.hasCustomName() && !item.displayFireAnimation()
                        && (!showOutlines || player == null || !item.hasCustomOutlineRendering(player))) {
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
                                light = LightTexture.pack(level.getBrightness(LightLayer.BLOCK, lightPos), level.getBrightness(LightLayer.SKY, lightPos));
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
                            int status = submitEntity(item, mode, partialTick, light, outline, color, x, y, z);
                            if (status > 0) {
                                submitted = true;
                                if (renderShadows && shadows != null) {
                                    shadows.add(item, partialTick, 0, originX, originY, originZ);
                                }
                                stationary &= status == 1 && !movingPos
                                        && !cached.dynamicModel
                                        && (mode != 0 || cached.batch.extensions == IClientItemExtensions.DEFAULT);
                                tickStable &= !cached.dynamicFoil
                                        && (mode != 0 || item.getAge() != -32768)
                                        && !(Carbon.PHYSICS.isItemPhysic() && item.getAge() == 0);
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
    public boolean submitDedicated(ItemEntity entity, int mode, float partialTick, PoseStack pose, MultiBufferSource buffers, int light) {
        if (!active || capturing || !Carbon.CONFIG.dedicatedItemPhysics.get() || current != entity || Carbon.IRIS.shadowPass()
                || entity.getClass() != ItemEntity.class || entity.level() != level || entity.isRemoved()
                || level.getEntity(entity.getId()) != entity || Carbon.PHYSICS.modeFor(entity) != mode) return false;
        Matrix4fc matrix = pose.last().pose();
        if (Math.abs(matrix.m00() - 1) > 1e-5f || Math.abs(matrix.m11() - 1) > 1e-5f || Math.abs(matrix.m22() - 1) > 1e-5f
                || Math.abs(matrix.m01()) > 1e-5f || Math.abs(matrix.m02()) > 1e-5f || Math.abs(matrix.m10()) > 1e-5f
                || Math.abs(matrix.m12()) > 1e-5f || Math.abs(matrix.m20()) > 1e-5f || Math.abs(matrix.m21()) > 1e-5f
                || Math.abs(matrix.m03()) > 1e-5f || Math.abs(matrix.m13()) > 1e-5f || Math.abs(matrix.m23()) > 1e-5f
                || Math.abs(matrix.m33() - 1) > 1e-5f) return false;
        if (buffers != world && buffers != outlines) {
            buffers = Carbon.IRIS.original(buffers);
            var renderBuffers = Minecraft.getInstance().renderBuffers();
            world = renderBuffers.bufferSource();
            outlines = renderBuffers.outlineBufferSource();
        }
        boolean outline = buffers == outlines;
        if (!outline && buffers != world) return false;
        int color = outline ? 0xFF000000 | (((OutlineColor) outlines).carbon$color() & 0xFFFFFF) : 0;
        float x = (float) (matrix.m30() + camera.x - originX);
        float y = (float) (matrix.m31() + camera.y - originY);
        float z = (float) (matrix.m32() + camera.z - originZ);
        collecting = true;
        try {
            if (submitEntity(entity, mode, partialTick, light, outline, color, x, y, z) > 0) {
                current = null;
                return true;
            }
        } finally {
            collecting = false;
        }
        return false;
    }

    // 返回值：0=未接管，-1=新建网格预算耗尽，1=已提交且静止，2=已提交但仍在运动。
    private int submitEntity(ItemEntity entity, int mode, float partialTick, int light, boolean outline, int color, float x, float y, float z) {
        ItemStack stack = entity.getItem();
        if (stack.isEmpty()) return 0;
        EntityCache cached = ((EntityCacheAccess) entity).carbon$cache();
        int version = ((ComponentVersion) stack.getComponents()).imo$version();
        var itemRenderer = Minecraft.getInstance().getItemRenderer();
        if (cached.stack != stack || cached.generation != generation || cached.version != version) {
            cached.generation = generation;
            cached.stack = stack;
            cached.version = version;
            cached.model = null;
            cached.batch = null;
            cached.excluded = stack.is(Items.TRIDENT) || stack.is(Items.SPYGLASS);
            if (!genericItems.isEmpty()) {
                var id = BuiltInRegistries.ITEM.getKey(stack.getItem());
                cached.excluded |= genericItems.contains(id.toString()) || genericItems.contains(id.getNamespace() + ":*");
            }
            BakedModel base = itemRenderer.getItemModelShaper().getItemModel(stack);
            cached.dynamicModel = base.getClass() == SimpleBakedModel.class && !base.getOverrides().getOverrides().isEmpty();
            cached.staticModel = !cached.dynamicModel && base.getClass() == SimpleBakedModel.class ? base : null;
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
        BakedModel model = cached.staticModel != null ? cached.staticModel : itemRenderer.getModel(stack, level, null, entity.getId());
        if (model.getClass() != SimpleBakedModel.class) return 0;
        boolean foil = ((FoilState) (Object) stack).imo$foil(foilTick);
        if (foil && (stack.is(ItemTags.COMPASSES) || stack.is(Items.CLOCK))) return 0;
        int count = stack.getCount();
        int copies = mode == 2 && model.isGui3d() ? 1 : count <= 1 ? 1 : count <= 16 ? 2 : count <= 32 ? 3 : count <= 48 ? 4 : 5;
        boolean spread = mode == 0 ? (copies > 1 && IClientItemExtensions.of(stack).shouldSpreadAsEntity(stack))
                : mode == 1 && copies > 1 && model.isGui3d();
        if (cached.model != model || cached.mode != mode || cached.copies != copies || cached.spread != spread
                || cached.foil != foil || cached.outline != outline || cached.batch != null && cached.batch.closed) {
            int hash = ItemStack.hashItemAndComponents(stack);
            List<GpuDroppedItemBatch> bucket = buckets.get(hash);
            GpuDroppedItemBatch batch = null;
            if (bucket != null) {
                for (GpuDroppedItemBatch candidate : bucket) {
                    if (candidate.model == model && candidate.mode == mode && candidate.copies == copies && candidate.spread == spread
                            && candidate.foil == foil && candidate.outline == outline && ItemStack.isSameItemSameComponents(candidate.stack, stack)) {
                        batch = candidate;
                        break;
                    }
                }
            }
            if (batch == null) {
                if (budget > 0 && cacheUpdateNs >= budget) return -1;
                long start = System.nanoTime();
                try {
                    batch = new GpuDroppedItemBatch(stack, model, this, mode, copies, spread, 0, foil, outline);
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
            cached.model = model;
            cached.mode = mode;
            cached.copies = copies;
            cached.spread = spread;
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
        ((ComponentVersion) stack.getComponents()).imo$track();
        boolean moving = false;
        float p0, p1, p2, p3;
        if (mode == 0) {
            p0 = entity.getAge() - (float) ticks;
            p1 = entity.bobOffs;
            p2 = batch.extensions == IClientItemExtensions.DEFAULT || batch.extensions.shouldBobAsEntity(stack) ? 1.0f : 0.0f;
            p3 = 0.0f;
        } else if (mode == 1) {
            moving = Carbon.PHYSICS.stepItemPhysic(entity, batch.gui3d);
            p0 = entity.getXRot();
            p1 = entity.getYRot();
            p2 = batch.usesBlockLight ? -0.2f : 0.0f;
            p3 = batch.usesBlockLight ? -0.08f : Carbon.PHYSICS.itemPhysicGroundZ(entity);
        } else {
            moving = Carbon.PHYSICS.stepPhysicsMod(entity, batch.gui3d, partialTick);
            p0 = entity.flyDist;
            p1 = entity.bobOffs;
            p2 = 0.0f;
            p3 = 0.0f;
        }
        batch.addEntity(x, y, z, p0, p1, p2, p3, light, color);
        if (cached.lastFrame != frame) {
            cached.lastFrame = frame;
            collected++;
        }
        parents++;
        instances += copies;
        return moving ? 2 : 1;
    }

    // 只在物理模组已选中该实体且本 tick 的落地姿态稳定时复用。
    public boolean resting(ItemEntity entity, BakedModel model, PoseStack.Pose input, MultiBufferSource buffers, int light, int copies) {
        if (!active || capturing || current != entity || entity.getClass() != ItemEntity.class || Carbon.IRIS.shadowPass()) return false;
        EntityCache cache = ((EntityCacheAccess) entity).carbon$cache();
        boolean sameTick = cache.restTick == foilTick && cache.lastFrame == frame - 1 && cache.restAge == entity.tickCount;
        cache.restTick = -1;
        if (!entity.onGround() || model.getClass() != SimpleBakedModel.class) return false;
        ItemStack stack = entity.getItem();
        if (sameTick && cache.restPose != null && cache.generation == generation && cache.stack == stack && cache.model == model
                && cache.copies == copies && cache.version == ((ComponentVersion) stack.getComponents()).imo$version()
                && cache.pitch == entity.getXRot() && cache.yaw == entity.getYRot()
                && cache.input.pose().equals(input.pose()) && cache.input.normal().equals(input.normal())
                && submit(entity, stack, model, cache.restPose, buffers, light, copies, cache.spread, cache.spacing)) {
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
    public boolean submit(ItemEntity entity, ItemStack stack, BakedModel model, PoseStack.Pose pose, MultiBufferSource buffers, int light,
                          int copies, boolean spread, float spacing) {
        if (!active || capturing || entity.getClass() != ItemEntity.class || entity.level() != level || entity.isRemoved()
                || entity.getItem() != stack || stack.isEmpty() || model.getClass() != SimpleBakedModel.class
                || !pose.pose().isAffine() || Carbon.IRIS.shadowPass()) return false;

        if (buffers != world && buffers != outlines) {
            buffers = Carbon.IRIS.original(buffers);
            var renderBuffers = Minecraft.getInstance().renderBuffers();
            world = renderBuffers.bufferSource();
            outlines = renderBuffers.outlineBufferSource();
        }
        boolean outline = buffers == outlines;
        if (!outline && buffers != world) return false;
        EntityCache cached = ((EntityCacheAccess) entity).carbon$cache();
        int version = ((ComponentVersion) stack.getComponents()).imo$version();
        if (cached.stack != stack || cached.generation != generation || cached.version != version) {
            if (level.getEntity(entity.getId()) != entity) return false;
            cached.generation = generation;
            cached.stack = stack;
            cached.version = version;
            cached.model = null;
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
        if (cached.model != model || cached.mode != -1 || cached.copies != copies || cached.spread != spread || cached.spacing != spacing || cached.foil != foil
                || cached.outline != outline || cached.batch != null && cached.batch.closed) {
            int hash = ItemStack.hashItemAndComponents(stack);
            List<GpuDroppedItemBatch> bucket = buckets.get(hash);
            GpuDroppedItemBatch batch = null;
            if (bucket != null) {
                for (GpuDroppedItemBatch candidate : bucket) {
                    if (candidate.model == model && candidate.mode == -1 && candidate.copies == copies && candidate.spread == spread && candidate.spacing == spacing
                            && candidate.foil == foil && candidate.outline == outline && ItemStack.isSameItemSameComponents(candidate.stack, stack)) {
                        batch = candidate;
                        break;
                    }
                }
            }
            if (batch == null) {
                if (budget > 0 && cacheUpdateNs >= budget) return false;
                long start = System.nanoTime();
                try {
                    batch = new GpuDroppedItemBatch(stack, model, this, -1, copies, spread, spacing, foil, outline);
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
            cached.model = model;
            cached.mode = -1;
            cached.copies = copies;
            cached.spread = spread;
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
        batch.add(pose, light, outline ? ((OutlineColor) outlines).carbon$color() : 0);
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

    public void flush() {
        if (active && !Carbon.IRIS.shadowPass()) {
            active = false;
            boolean drewOutlines = false;
            boolean hasShadows = shadows != null && shadows.count > 0 && !shadows.flushed;
            if (instances > 0 || hasShadows) {
                int vao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
                int buffer = glGetInteger(GL_ARRAY_BUFFER_BINDING);
                int previousProgram = glGetInteger(GL_CURRENT_PROGRAM);
                try {
                    if (instances > 0) {
                        for (var bucket : buckets.values()) {
                            for (GpuDroppedItemBatch batch : bucket) {
                                if (batch.lastFrame == frame && batch.count > 0) {
                                    long uploaded = batch.upload();
                                    uploadedBytes += uploaded;
                                    if (uploaded == 0) reusedBatches++;
                                    Carbon.RENDERER.markSprites(batch.sprites);
                                    for (GpuDroppedItemBatch.Mesh mesh : batch.meshes) {
                                        draw(batch, mesh, mesh.type, 0);
                                        if (batch.foil) draw(batch, mesh, RenderType.glint(), 1);
                                        if (batch.outline && mesh.type.outline().isPresent()) {
                                            draw(batch, mesh, mesh.type.outline().get(), 2);
                                            outlineDraws++;
                                            drewOutlines = true;
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (hasShadows) {
                        uploadedBytes += shadows.draw(view, projection, camera, originX, originY, originZ);
                        shadowDrawCalls++;
                    }
                } finally {
                    Carbon.IRIS.restoreProgram(previousProgram);
                    glBindVertexArray(vao);
                    glBindBuffer(GL_ARRAY_BUFFER, buffer);
                }
            }
            if (drewOutlines && levelRenderer != null) {
                levelRenderer.requestOutlineEffect();
            }
        }
    }

    private void draw(GpuDroppedItemBatch batch, GpuDroppedItemBatch.Mesh mesh, RenderType type, int pass) {
        type.setupRenderState();
        ShaderInstance shader = pass == 2 ? RenderSystem.getShader() : Carbon.IRIS.shader(RenderSystem.getShader(), type, true);
        try (MemoryStack memory = MemoryStack.stackPush()) {
            if (shader != null) {
                shader.setDefaultUniforms(VertexFormat.Mode.QUADS, view, projection, Minecraft.getInstance().getWindow());
                RenderSystem.setupShaderLights(shader);
                shader.apply();
            }
            if (pass != 2 && Carbon.IRIS.usesShader(shader)) {
                if (batch.mode < 0) {
                    Carbon.IRIS.draw(shader, batch.instanceBuffer, mesh.vertexBuffer, mesh.indexBuffer, mesh.format, mesh.indices,
                            batch.count, batch.copies, batch.copyOffsets);
                } else {
                    Carbon.IRIS.drawEntity(shader, batch.instanceBuffer, mesh.vertexBuffer, mesh.indexBuffer, mesh.format, mesh.indices,
                            batch.count, batch.copies, batch.copyOffsets, batch.mode, batch.gui3d, irisCamera, clock, batch.groundScaleY);
                }
            } else {
                int drawProgram = batch.mode < 0 ? program : entityProgram;
                glUseProgram(drawProgram);
                glUniform1i(glGetUniformLocation(drawProgram, "Pass"), pass);
                glUniform1i(glGetUniformLocation(drawProgram, "Copies"), batch.copies);
                glUniform3fv(glGetUniformLocation(drawProgram, "Offsets[0]"), batch.copyOffsets);
                if (batch.mode >= 0) {
                    glUniform1i(glGetUniformLocation(drawProgram, "Mode"), batch.mode);
                    glUniform1i(glGetUniformLocation(drawProgram, "Gui3d"), batch.gui3d ? 1 : 0);
                    glUniform3f(glGetUniformLocation(drawProgram, "Camera"), irisCamera.x, irisCamera.y, irisCamera.z);
                    glUniform1f(glGetUniformLocation(drawProgram, "Clock"), clock);
                    glUniform1f(glGetUniformLocation(drawProgram, "GroundScaleY"), batch.groundScaleY);
                }
                glUniformMatrix4fv(glGetUniformLocation(drawProgram, "View"), false, view.get(memory.mallocFloat(16)));
                glUniformMatrix4fv(glGetUniformLocation(drawProgram, "Projection"), false, projection.get(memory.mallocFloat(16)));
                glUniformMatrix4fv(glGetUniformLocation(drawProgram, "TextureMat"), false, RenderSystem.getTextureMatrix().get(memory.mallocFloat(16)));
                glUniform1f(glGetUniformLocation(drawProgram, "GlintAlpha"), RenderSystem.getShaderGlintAlpha());
                for (int sampler = 0; sampler < 3; sampler++) glUniform1i(glGetUniformLocation(drawProgram, "Sampler" + sampler), sampler);
                glUniform4fv(glGetUniformLocation(drawProgram, "FogColor"), RenderSystem.getShaderFogColor());
                glUniform4fv(glGetUniformLocation(drawProgram, "ColorModulator"), RenderSystem.getShaderColor());
                glUniform1f(glGetUniformLocation(drawProgram, "FogStart"), RenderSystem.getShaderFogStart());
                glUniform1f(glGetUniformLocation(drawProgram, "FogEnd"), RenderSystem.getShaderFogEnd());
                glUniform1i(glGetUniformLocation(drawProgram, "FogShape"), RenderSystem.getShaderFogShape().getIndex());
                if (shader != null && shader.LIGHT0_DIRECTION != null && shader.LIGHT1_DIRECTION != null) {
                    glUniform3fv(glGetUniformLocation(drawProgram, "Light0"), shader.LIGHT0_DIRECTION.getFloatBuffer());
                    glUniform3fv(glGetUniformLocation(drawProgram, "Light1"), shader.LIGHT1_DIRECTION.getFloatBuffer());
                }
                glBindVertexArray(mesh.vao);
                glDrawElementsInstanced(GL_TRIANGLES, mesh.indices, GL_UNSIGNED_INT, 0, batch.count * batch.copies);
            }
            drawCalls++;
        } finally {
            if (shader != null) shader.clear();
            type.clearRenderState();
        }
    }

    public void endFrame() {
        active = false;
        fullMode = false;
        interceptEntities = false;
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

    public String statistics() {
        return String.format(Locale.ROOT, "%d instances (%d collected), %d poses, %d instanced draws, %d outline draws, %d shadow instances/%d shadow draws, %d scene builds/%d reuses, %d unchanged batches, %d reused poses, %d new meshes, %d instance bytes/frame, %d mesh bytes/frame, %.3f ms mesh cache",
                instances, collected, parents, drawCalls, outlineDraws, shadowInstances, shadowDrawCalls, sceneBuilds, sceneReuses, reusedBatches, reusedPoses, cacheMisses, uploadedBytes, modelBytes, cacheUpdateNs / 1_000_000.0);
    }

    public void invalidate() {
        if (RenderSystem.isOnRenderThreadOrInit()) clear();
        else RenderSystem.recordRenderCall(this::clear);
    }

    public boolean capturingModel() {
        return capturing;
    }

    public boolean collectingScene() {
        return collecting;
    }

    private void clear() {
        active = fullMode = failed = interceptEntities = false;
        current = null;
        level = null;
        levelRenderer = null;
        world = null;
        outlines = null;
        generation++;
        sceneValid = sceneStationary = sceneTickStable = sceneReused = false;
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
        opaqueSprites.clear();
        if (program != 0) glDeleteProgram(program);
        program = 0;
        if (entityProgram != 0) glDeleteProgram(entityProgram);
        entityProgram = 0;
        if (shadows != null) shadows.close();
        shadows = null;
    }

    private int compile(int type, String name) throws IOException {
        String source;
        try (InputStream stream = getClass().getResourceAsStream("/assets/carbon/shaders/" + name)) {
            if (stream == null) {
                throw new IOException("Missing shader " + name);
            }
            source = new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
        int shader = glCreateShader(type);
        glShaderSource(shader, source);
        glCompileShader(shader);
        if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE) {
            String error = glGetShaderInfoLog(shader);
            glDeleteShader(shader);
            throw new IOException(error);
        }
        return shader;
    }

    private int createProgram(String name, int fragment) throws IOException {
        int vertex = compile(GL_VERTEX_SHADER, name);
        int result = glCreateProgram();
        try {
            glAttachShader(result, vertex);
            glAttachShader(result, fragment);
            glLinkProgram(result);
            if (glGetProgrami(result, GL_LINK_STATUS) == GL_FALSE) {
                throw new IOException(glGetProgramInfoLog(result));
            }
        } catch (IOException exception) {
            glDeleteProgram(result);
            throw exception;
        } finally {
            glDeleteShader(vertex);
        }
        return result;
    }

    public interface ShadowSettings {
        boolean imo$shadows();
    }

    public interface OutlineColor {
        int carbon$color();
    }

    public interface EntityCacheAccess {
        EntityCache carbon$cache();
        void carbon$invalidate();
    }

    public static final class EntityCache {
        private ItemStack stack;
        private BakedModel model, staticModel;
        private GpuDroppedItemBatch batch;
        private int version, generation = -1, mode = -2, copies;
        int lastFrame, shadowFrame, shadowIndex, shadowCount;
        float shadowStrength;
        Vec3 shadowPosition;
        private boolean spread, foil, outline, excluded, dynamicModel, dynamicFoil;
        private int sampling, restAge, restTick = -1, trackedTickCount = -1;
        private long trackedGameTime;
        private double trackedX, trackedY, trackedZ;
        private float pitch, yaw, spacing;
        private PoseStack.Pose input, restPose;

        public void invalidate() {
            generation = -1;
        }
    }
}
