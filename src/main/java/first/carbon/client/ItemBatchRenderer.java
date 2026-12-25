package first.carbon.client;

import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import first.carbon.Carbon;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.ItemEntityRenderState;
import net.minecraft.client.renderer.feature.ItemFeatureRenderer;
import net.minecraft.client.renderer.rendertype.TextureTransform;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import static org.lwjgl.opengl.GL33.*;

public final class ItemBatchRenderer {
    private final Logger logger = LoggerFactory.getLogger("Carbon");
    private final Int2ObjectOpenHashMap<List<GpuDroppedItemBatch>> buckets = new Int2ObjectOpenHashMap<>();
    private ClientLevel level;
    private List<? extends String> genericItems = List.of();
    int frame;
    private int foilTick, generation, program, framebuffer;
    private int irisGeneration = -1;
    private boolean active, failed;
    boolean capturing;
    private long budget;
    public ItemEntityRenderState current;
    public int instances, collected, parents, drawCalls, cacheMisses, outlineDraws, reusedBatches, reusedPoses;
    public long uploadedBytes, modelBytes, cacheUpdateNs;

    public void beginFrame() {
        Minecraft minecraft = Minecraft.getInstance();
        boolean enabled = Carbon.CONFIG.enabled.get() && Carbon.CONFIG.optimizeDroppedItems.get() && Carbon.IRIS.canInstance();
        var generic = Carbon.CONFIG.genericDroppedItems.get();
        if (level != minecraft.level || irisGeneration != Carbon.IRIS.generation || !genericItems.equals(generic) || !enabled && program != 0) {
            clear();
            level = minecraft.level;
            irisGeneration = Carbon.IRIS.generation;
            genericItems = List.copyOf(generic);
        }
        frame++;
        instances = collected = parents = drawCalls = cacheMisses = outlineDraws = reusedBatches = reusedPoses = 0;
        uploadedBytes = modelBytes = cacheUpdateNs = 0;
        active = false;
        if (enabled && !failed && level != null && minecraft.getMainRenderTarget().getColorTexture() instanceof GlTexture
                && GL.getCapabilities().OpenGL33 && !Carbon.IRIS.shadowPass()) {
            if (program == 0) {
                try {
                    program = createProgram("dropped_instanced.vsh", "dropped_instanced.fsh");
                    framebuffer = glGenFramebuffers();
                    logger.info("GPU item instancing ready: {} / {}", glGetString(GL_RENDERER), glGetString(GL_VERSION));
                } catch (Exception exception) {
                    clear();
                    failed = true;
                    logger.error("Dropped item instancing unavailable; retaining standard rendering", exception);
                }
            }
            active = !failed && program != 0;
            foilTick = minecraft.gui.getGuiTicks();
            budget = (long) (Carbon.CONFIG.cacheUpdateBudgetMs.get() * 1_000_000);
        }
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
                && !cache.batch.closed && cache.batch.model.equals(identity) && cache.copies == copies && cache.version == version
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

    // 每帧只接受通过上游筛选的实际提交，静止批次复用已上传的数据。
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
        if (cached.batch == null || cached.batch.closed || !cached.batch.model.equals(identity)
                || cached.copies != copies || cached.spreadX != spreadX || cached.spreadY != spreadY
                || cached.spreadZ != spreadZ || cached.spacing != spacing || cached.foil != foil || cached.outline != outline) {
            int hash = ItemStack.hashItemAndComponents(stack);
            List<GpuDroppedItemBatch> bucket = buckets.get(hash);
            GpuDroppedItemBatch batch = null;
            if (bucket != null) {
                for (GpuDroppedItemBatch candidate : bucket) {
                    if (candidate.model.equals(identity) && candidate.copies == copies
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
                    batch = new GpuDroppedItemBatch(stack, state.item, this, state.seed, copies, spreadX, spreadY, spreadZ, spacing, outline);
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

    public void flush(CameraRenderState state) {
        if (active && !Carbon.IRIS.shadowPass()) {
            active = false;
            if (instances > 0) {
                boolean hasOutlines = false;
                if (Carbon.IRIS.active()) {
                    var view = RenderSystem.getModelViewStack();
                    int[] previous = Carbon.IRIS.capture(null);
                    view.pushMatrix();
                    view.set(state.viewRotationMatrix);
                    try {
                        for (var bucket : buckets.values()) {
                            for (GpuDroppedItemBatch batch : bucket) {
                                if (batch.lastFrame == frame) {
                                    long uploaded = batch.upload();
                                    uploadedBytes += uploaded;
                                    if (uploaded == 0) reusedBatches++;
                                    Carbon.SODIUM.mark(batch.sprites);
                                    hasOutlines |= batch.outline;
                                    for (int pass = 0; pass < (batch.foil ? 2 : 1); pass++) {
                                        for (var mesh : batch.meshes) {
                                            var type = pass == 0 ? mesh.type : ItemFeatureRenderer.getFoilRenderType(mesh.type, true);
                                            Carbon.IRIS.draw(type, mesh.vertices, mesh.vertexBuffer, mesh.indexBuffer, mesh.format,
                                                    mesh.indices, batch.count, batch.copies, batch.copyOffsets, batch.instanceBuffer);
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
                        setCommonUniforms(state, memory);
                        for (var bucket : buckets.values()) {
                            for (GpuDroppedItemBatch batch : bucket) {
                                if (batch.lastFrame == frame) {
                                    long uploaded = batch.upload();
                                    uploadedBytes += uploaded;
                                    if (uploaded == 0) reusedBatches++;
                                    Carbon.SODIUM.mark(batch.sprites);
                                    hasOutlines |= batch.outline;
                                    glUniform1i(glGetUniformLocation(program, "Copies"), batch.copies);
                                    glUniform3fv(glGetUniformLocation(program, "Offsets[0]"), batch.copyOffsets);
                                    for (int pass = 0; pass < (batch.foil ? 2 : 1); pass++) {
                                        glUniform1i(glGetUniformLocation(program, "Pass"), pass);
                                        if (pass != 0) {
                                            glEnable(GL_BLEND);
                                            glBlendFuncSeparate(GL_SRC_COLOR, GL_ONE, GL_ZERO, GL_ONE);
                                            glDepthMask(false);
                                            glDepthFunc(GL_EQUAL);
                                            glUniformMatrix4fv(glGetUniformLocation(program, "TextureMat"), false,
                                                    TextureTransform.GLINT_TEXTURING.getMatrix().get(memory.mallocFloat(16)));
                                            glUniform1f(glGetUniformLocation(program, "GlintAlpha"), Minecraft.getInstance().options.glintStrength().get().floatValue());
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
                    }
                }
                if (hasOutlines) {
                    var outlineTarget = Minecraft.getInstance().levelRenderer.entityOutlineTarget();
                    if (outlineTarget != null && outlineTarget.getColorTexture() instanceof GlTexture) {
                        try (GpuFrame gpuFrame = new GpuFrame(framebuffer, outlineTarget); MemoryStack memory = MemoryStack.stackPush()) {
                            setCommonUniforms(state, memory);
                            glUniform1i(glGetUniformLocation(program, "Pass"), 2);
                            for (var bucket : buckets.values()) {
                                for (GpuDroppedItemBatch batch : bucket) {
                                    if (batch.lastFrame == frame && batch.outline) {
                                        glUniform1i(glGetUniformLocation(program, "Copies"), batch.copies);
                                        glUniform3fv(glGetUniformLocation(program, "Offsets[0]"), batch.copyOffsets);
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

    private void setCommonUniforms(CameraRenderState state, MemoryStack memory) {
        glUseProgram(program);
        glUniformMatrix4fv(glGetUniformLocation(program, "View"), false, state.viewRotationMatrix.get(memory.mallocFloat(16)));
        glUniformMatrix4fv(glGetUniformLocation(program, "Projection"), false, state.projectionMatrix.get(memory.mallocFloat(16)));
        glUniform1i(glGetUniformLocation(program, "Sampler0"), 0);
        glUniform1i(glGetUniformLocation(program, "Sampler2"), 2);
        glUniform4f(glGetUniformLocation(program, "ColorModulator"), 1, 1, 1, 1);
        var fog = state.fogData;
        glUniform4f(glGetUniformLocation(program, "FogColor"), fog.color.x, fog.color.y, fog.color.z, fog.color.w);
        glUniform1f(glGetUniformLocation(program, "FogStart"), fog.environmentalStart);
        glUniform1f(glGetUniformLocation(program, "FogEnd"), fog.environmentalEnd);
        glUniform1f(glGetUniformLocation(program, "RenderFogStart"), fog.renderDistanceStart);
        glUniform1f(glGetUniformLocation(program, "RenderFogEnd"), fog.renderDistanceEnd);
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
        active = failed = false;
        current = null;
        level = null;
        generation++;
        for (var bucket : buckets.values()) for (GpuDroppedItemBatch batch : bucket) batch.close();
        buckets.clear();
        if (program != 0) glDeleteProgram(program);
        if (framebuffer != 0) glDeleteFramebuffers(framebuffer);
        program = framebuffer = 0;
    }

    public String statistics() {
        return String.format(Locale.ROOT, "%d instances (%d collected), %d poses, %d instanced draws, %d outline draws, %d unchanged batches, %d reused poses, %d new meshes, %d instance bytes/frame, %d mesh bytes/frame, %.3f ms mesh cache",
                instances, collected, parents, drawCalls, outlineDraws, reusedBatches, reusedPoses, cacheMisses, uploadedBytes, modelBytes, cacheUpdateNs / 1_000_000.0);
    }

    public interface ComponentVersion {
        int imo$version();
    }

    public interface FoilState {
        boolean imo$foil(int tick);
    }

    public interface BufferAccess {
        int imo$handle();
    }

    public interface EntityCacheAccess {
        EntityCache carbon$cache();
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
    }

    public static final class EntityCache {
        private ItemStack stack;
        private GpuDroppedItemBatch batch;
        private int version, generation, copies;
        int lastFrame, shadowFrame;
        float shadowRadius, shadowStrength, shadowEffectiveRadius;
        Vec3 shadowPosition;
        List<EntityRenderState.ShadowPiece> shadowPieces;
        private boolean foil, outline, excluded;
        private int sampling, restAge, restTick = -1;
        private float pitch, yaw, spreadX, spreadY, spreadZ, spacing;
        private PoseStack.Pose input, restPose;
    }
}
