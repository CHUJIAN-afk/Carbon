package first.carbon.client;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import first.carbon.Carbon;
import first.carbon.client.ItemBatchRenderer.ComponentVersion;
import first.carbon.client.ItemBatchRenderer.FoilState;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.OutlineBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.client.resources.model.SimpleBakedModel;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL;
import org.lwjgl.system.MemoryStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;

import static org.lwjgl.opengl.GL33.*;

public final class DroppedItemBatchRenderer {
    private final Logger logger = LoggerFactory.getLogger("Carbon");
    private final Int2ObjectOpenHashMap<List<GpuDroppedItemBatch>> buckets = new Int2ObjectOpenHashMap<>();
    final IdentityHashMap<SpriteContents, Boolean> opaqueSprites = new IdentityHashMap<>();
    private final Matrix4f view = new Matrix4f();
    private final Matrix4f projection = new Matrix4f();
    private ClientLevel level;
    private MultiBufferSource.BufferSource world;
    private OutlineBufferSource outlines;
    private List<? extends String> genericItems = List.of();
    int frame;
    private int foilTick, generation, program;
    private int irisGeneration = -1;
    private boolean active, failed;
    boolean capturing;
    private long budget;
    public ItemEntity current;
    public int instances, collected, parents, drawCalls, cacheMisses, outlineDraws, reusedBatches, reusedPoses;
    public long uploadedBytes, modelBytes, cacheUpdateNs;

    public void beginFrame(Matrix4f view, Matrix4f projection) {
        Minecraft minecraft = Minecraft.getInstance();
        boolean enabled = Carbon.CONFIG.enabled.get() && Carbon.CONFIG.optimizeDroppedItems.get() && Carbon.Client.IRIS.canInstance();
        var generic = Carbon.CONFIG.genericDroppedItems.get();
        if (level != minecraft.level || irisGeneration != Carbon.Client.IRIS.generation || !genericItems.equals(generic) || !enabled && program != 0) {
            clear();
            level = minecraft.level;
            irisGeneration = Carbon.Client.IRIS.generation;
            genericItems = List.copyOf(generic);
        }
        frame++;
        instances = collected = parents = drawCalls = cacheMisses = outlineDraws = reusedBatches = reusedPoses = 0;
        uploadedBytes = modelBytes = cacheUpdateNs = 0;
        active = false;
        if (enabled && !failed && level != null && GL.getCapabilities().OpenGL33 && !Carbon.Client.IRIS.shadowPass()) {
            if (program == 0) {
                int fragment = 0;
                try {
                    fragment = compile(GL_FRAGMENT_SHADER, "dropped_instanced.fsh");
                    program = createProgram("dropped_instanced.vsh", fragment);
                    logger.info("GPU item instancing ready: {} / {}", glGetString(GL_RENDERER), glGetString(GL_VERSION));
                } catch (Exception exception) {
                    failed = true;
                    logger.error("Dropped item instancing unavailable; retaining standard rendering", exception);
                } finally {
                    if (fragment != 0) glDeleteShader(fragment);
                }
            }
            active = program != 0;
            world = minecraft.renderBuffers().bufferSource();
            outlines = minecraft.renderBuffers().outlineBufferSource();
            this.view.set(view);
            this.projection.set(projection);
            foilTick = minecraft.gui.getGuiTicks();
            budget = (long) (Carbon.CONFIG.cacheUpdateBudgetMs.get() * 1_000_000);
        }
    }

    // 只在物理模组已选中该实体且本 tick 的落地姿态稳定时复用。
    public boolean resting(ItemEntity entity, BakedModel model, PoseStack.Pose input, MultiBufferSource buffers, int light, int copies) {
        if (!active || capturing || current != entity || entity.getClass() != ItemEntity.class || Carbon.Client.IRIS.shadowPass()) return false;
        EntityCache cache = ((EntityCacheAccess) entity).carbon$cache();
        boolean sameTick = cache.restTick == foilTick && cache.lastFrame == frame - 1 && cache.restAge == entity.tickCount;
        cache.restTick = -1;
        if (!entity.onGround() || model.getClass() != SimpleBakedModel.class) return false;
        ItemStack stack = entity.getItem();
        if (sameTick && cache.restPose != null && cache.generation == generation && cache.stack == stack && cache.model == model
                && cache.copies == copies && cache.version == ((ComponentVersion) (Object) stack).imo$version()
                && cache.pitch == entity.getXRot() && cache.yaw == entity.getYRot()
                && cache.inputPose.equals(input.pose()) && cache.inputNormal.equals(input.normal())
                && submit(entity, stack, model, cache.restPose, cache.restNormal, buffers, light, copies, cache.spread, cache.spacing)) {
            cache.restTick = foilTick;
            reusedPoses++;
            return true;
        }
        cache.pitch = entity.getXRot();
        cache.yaw = entity.getYRot();
        if (cache.inputPose == null) {
            cache.inputPose = new Matrix4f(input.pose());
            cache.inputNormal = new Matrix3f(input.normal());
        } else {
            cache.inputPose.set(input.pose());
            cache.inputNormal.set(input.normal());
        }
        cache.restAge = entity.tickCount;
        cache.sampling = frame;
        return false;
    }

    public boolean submit(ItemEntity entity, ItemStack stack, BakedModel model, PoseStack.Pose pose, MultiBufferSource buffers, int light,
                          int copies, boolean spread, float spacing) {
        return submit(entity, stack, model, pose.pose(), pose.normal(), buffers, light, copies, spread, spacing);
    }

    // 每帧只接受通过上游筛选的实际提交，静止批次复用已上传的数据。
    public boolean submit(ItemEntity entity, ItemStack stack, BakedModel model, Matrix4f pose, Matrix3f normal, MultiBufferSource buffers, int light,
                          int copies, boolean spread, float spacing) {
        if (!active || capturing || entity.getClass() != ItemEntity.class || entity.level() != level || entity.isRemoved()
                || entity.getItem() != stack || stack.isEmpty() || model.getClass() != SimpleBakedModel.class
                || !pose.isAffine() || Carbon.Client.IRIS.shadowPass()) return false;

        if (buffers != world && buffers != outlines) {
            buffers = Carbon.Client.IRIS.original(buffers);
            var renderBuffers = Minecraft.getInstance().renderBuffers();
            world = renderBuffers.bufferSource();
            outlines = renderBuffers.outlineBufferSource();
        }
        boolean outline = buffers == outlines;
        if (!outline && buffers != world) return false;
        EntityCache cached = ((EntityCacheAccess) entity).carbon$cache();
        int version = ((ComponentVersion) (Object) stack).imo$version();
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
        if (cached.model != model || cached.copies != copies || cached.spread != spread || cached.spacing != spacing || cached.foil != foil
                || cached.outline != outline || cached.batch != null && cached.batch.closed) {
            int hash = 31 * stack.getItem().hashCode() + (stack.getTag() == null ? 0 : stack.getTag().hashCode());
            List<GpuDroppedItemBatch> bucket = buckets.get(hash);
            GpuDroppedItemBatch batch = null;
            if (bucket != null) {
                for (GpuDroppedItemBatch candidate : bucket) {
                    if (candidate.model == model && candidate.copies == copies && candidate.spread == spread && candidate.spacing == spacing
                            && candidate.foil == foil && candidate.outline == outline && ItemStack.isSameItemSameTags(candidate.stack, stack)) {
                        batch = candidate;
                        break;
                    }
                }
            }
            if (batch == null) {
                if (budget > 0 && cacheUpdateNs >= budget) return false;
                long start = System.nanoTime();
                try {
                    batch = new GpuDroppedItemBatch(stack, model, this, copies, spread, spacing, foil, outline);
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
        batch.add(pose, normal, light, outline ? ((OutlineColor) outlines).carbon$color() : 0);
        cached.restTick = -1;
        if (cached.sampling == frame && cached.pitch == entity.getXRot() && cached.yaw == entity.getYRot()) {
            cached.sampling = -1;
            cached.restTick = foilTick;
            if (cached.restPose == null) {
                cached.restPose = new Matrix4f(pose);
                cached.restNormal = new Matrix3f(normal);
            } else {
                cached.restPose.set(pose);
                cached.restNormal.set(normal);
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
        if (active && !Carbon.Client.IRIS.shadowPass()) {
            active = false;
            if (instances > 0) {
                int vao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
                int buffer = glGetInteger(GL_ARRAY_BUFFER_BINDING);
                int previousProgram = glGetInteger(GL_CURRENT_PROGRAM);
                try {
                    for (var bucket : buckets.values()) {
                        for (GpuDroppedItemBatch batch : bucket) {
                            if (batch.lastFrame == frame) {
                                long uploaded = batch.upload();
                                uploadedBytes += uploaded;
                                if (uploaded == 0) reusedBatches++;
                                Carbon.Client.RENDERER.markSprites(batch.sprites);
                                for (GpuDroppedItemBatch.Mesh mesh : batch.meshes) {
                                    draw(batch, mesh, mesh.type, 0);
                                    if (batch.foil) draw(batch, mesh, RenderType.glint(), 1);
                                    if (batch.outline && mesh.type.outline().isPresent()) {
                                        draw(batch, mesh, mesh.type.outline().get(), 2);
                                        outlineDraws++;
                                    }
                                }
                            }
                        }
                    }
                } finally {
                    Carbon.Client.IRIS.restoreProgram(previousProgram);
                    glBindVertexArray(vao);
                    glBindBuffer(GL_ARRAY_BUFFER, buffer);
                }
            }
        }
    }

    private void draw(GpuDroppedItemBatch batch, GpuDroppedItemBatch.Mesh mesh, RenderType type, int pass) {
        type.setupRenderState();
        ShaderInstance shader = pass == 2 ? RenderSystem.getShader() : Carbon.Client.IRIS.shader(RenderSystem.getShader(), type, true);
        try (MemoryStack memory = MemoryStack.stackPush()) {
            if (shader != null) {
                for (int sampler = 0; sampler < 12; sampler++) shader.setSampler("Sampler" + sampler, RenderSystem.getShaderTexture(sampler));
                RenderSystem.setupShaderLights(shader);
                if (shader.MODEL_VIEW_MATRIX != null) shader.MODEL_VIEW_MATRIX.set(view);
                if (shader.PROJECTION_MATRIX != null) shader.PROJECTION_MATRIX.set(projection);
                if (shader.INVERSE_VIEW_ROTATION_MATRIX != null) shader.INVERSE_VIEW_ROTATION_MATRIX.set(RenderSystem.getInverseViewRotationMatrix());
                if (shader.COLOR_MODULATOR != null) shader.COLOR_MODULATOR.set(RenderSystem.getShaderColor());
                if (shader.GLINT_ALPHA != null) shader.GLINT_ALPHA.set(RenderSystem.getShaderGlintAlpha());
                if (shader.FOG_START != null) shader.FOG_START.set(RenderSystem.getShaderFogStart());
                if (shader.FOG_END != null) shader.FOG_END.set(RenderSystem.getShaderFogEnd());
                if (shader.FOG_COLOR != null) shader.FOG_COLOR.set(RenderSystem.getShaderFogColor());
                if (shader.FOG_SHAPE != null) shader.FOG_SHAPE.set(RenderSystem.getShaderFogShape().getIndex());
                if (shader.TEXTURE_MATRIX != null) shader.TEXTURE_MATRIX.set(RenderSystem.getTextureMatrix());
                if (shader.GAME_TIME != null) shader.GAME_TIME.set(RenderSystem.getShaderGameTime());
                Carbon.Client.IRIS.apply(shader);
            }
            if (pass != 2 && Carbon.Client.IRIS.usesShader(shader)) {
                Carbon.Client.IRIS.draw(shader, batch.instanceBuffer, mesh.vertexBuffer, mesh.indexBuffer, mesh.format, mesh.indices,
                        batch.count, batch.copies, batch.copyOffsets);
            } else {
                glUseProgram(program);
                glUniform1i(glGetUniformLocation(program, "Pass"), pass);
                glUniform1i(glGetUniformLocation(program, "Copies"), batch.copies);
                glUniform3fv(glGetUniformLocation(program, "Offsets[0]"), batch.copyOffsets);
                glUniformMatrix4fv(glGetUniformLocation(program, "View"), false, view.get(memory.mallocFloat(16)));
                glUniformMatrix4fv(glGetUniformLocation(program, "Projection"), false, projection.get(memory.mallocFloat(16)));
                glUniformMatrix4fv(glGetUniformLocation(program, "TextureMat"), false, RenderSystem.getTextureMatrix().get(memory.mallocFloat(16)));
                glUniform1f(glGetUniformLocation(program, "GlintAlpha"), RenderSystem.getShaderGlintAlpha());
                for (int sampler = 0; sampler < 3; sampler++) glUniform1i(glGetUniformLocation(program, "Sampler" + sampler), sampler);
                glUniform4fv(glGetUniformLocation(program, "FogColor"), RenderSystem.getShaderFogColor());
                glUniform4fv(glGetUniformLocation(program, "ColorModulator"), RenderSystem.getShaderColor());
                glUniform1f(glGetUniformLocation(program, "FogStart"), RenderSystem.getShaderFogStart());
                glUniform1f(glGetUniformLocation(program, "FogEnd"), RenderSystem.getShaderFogEnd());
                glUniform1i(glGetUniformLocation(program, "FogShape"), RenderSystem.getShaderFogShape().getIndex());
                if (shader != null && shader.LIGHT0_DIRECTION != null && shader.LIGHT1_DIRECTION != null) {
                    glUniform3fv(glGetUniformLocation(program, "Light0"), shader.LIGHT0_DIRECTION.getFloatBuffer());
                    glUniform3fv(glGetUniformLocation(program, "Light1"), shader.LIGHT1_DIRECTION.getFloatBuffer());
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
        return String.format(Locale.ROOT, "%d instances (%d collected), %d poses, %d instanced draws, %d outline draws, %d unchanged batches, %d reused poses, %d new meshes, %d instance bytes/frame, %d mesh bytes/frame, %.3f ms mesh cache",
                instances, collected, parents, drawCalls, outlineDraws, reusedBatches, reusedPoses, cacheMisses, uploadedBytes, modelBytes, cacheUpdateNs / 1_000_000.0);
    }

    public void invalidate() {
        if (RenderSystem.isOnRenderThreadOrInit()) clear();
        else RenderSystem.recordRenderCall(this::clear);
    }

    public boolean capturingModel() {
        return capturing;
    }

    private void clear() {
        active = failed = false;
        current = null;
        level = null;
        world = null;
        outlines = null;
        generation++;
        for (var bucket : buckets.values()) for (GpuDroppedItemBatch batch : bucket) batch.close();
        buckets.clear();
        opaqueSprites.clear();
        if (program != 0) glDeleteProgram(program);
        program = 0;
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

    public interface OutlineColor {
        int carbon$color();
    }

    public interface EntityCacheAccess {
        EntityCache carbon$cache();
    }

    public static final class EntityCache {
        private ItemStack stack;
        private BakedModel model;
        private GpuDroppedItemBatch batch;
        private int version, generation, copies;
        int lastFrame, shadowFrame, shadowIndex, shadowCount;
        float shadowStrength;
        Vec3 shadowPosition;
        private boolean spread, foil, outline, excluded;
        private int sampling, restAge, restTick = -1;
        private float pitch, yaw, spacing;
        private Matrix4f inputPose, restPose;
        private Matrix3f inputNormal, restNormal;
    }
}
