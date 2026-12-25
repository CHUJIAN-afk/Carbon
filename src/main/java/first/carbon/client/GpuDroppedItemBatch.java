package first.carbon.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.entity.ItemEntityRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;

import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.lwjgl.opengl.GL33.*;

final class GpuDroppedItemBatch implements AutoCloseable {
    final ItemStack stack;
    final BakedModel model;
    final List<Mesh> meshes = new ArrayList<>();
    final List<TextureAtlasSprite> sprites = new ArrayList<>();
    final float[] copyOffsets = new float[15];
    final IClientItemExtensions extensions;
    final int mode; // -1 = pose, 0 = vanilla entity, 1 = ItemPhysic, 2 = Physics Mod
    final int copies;
    final boolean gui3d;
    final boolean usesBlockLight;
    final float groundScaleY;
    final boolean spread;
    final float spacing;
    final boolean foil;
    final boolean outline;
    final int instanceStride;
    final int instanceBuffer;
    long meshBytes;
    int count, retainedCount, capacity, lastFrame;
    boolean closed;
    private ByteBuffer data, previous;
    private int gpuCapacity, uploadedCount;
    private boolean dirty;

    GpuDroppedItemBatch(ItemStack stack, BakedModel model, DroppedItemBatchRenderer renderer, int mode, int copies, boolean spread, float spacing, boolean foil, boolean outline) {
        this.stack = stack.copy();
        this.model = model;
        this.mode = mode;
        this.copies = copies;
        this.spread = spread;
        this.spacing = spacing;
        this.foil = foil;
        this.outline = outline;
        gui3d = model.isGui3d();
        usesBlockLight = model.usesBlockLight();
        var ground = model.getTransforms().getTransform(ItemDisplayContext.GROUND);
        groundScaleY = ground.scale.y();
        extensions = IClientItemExtensions.of(stack);
        instanceStride = mode < 0 ? 92 : 36;
        RandomSource random = RandomSource.create(ItemEntityRenderer.getSeedForItemStack(stack));
        if (mode == 2) {
            Vector3f translation = ground.translation;
            for (int copy = 0; copy < copies; copy++) {
                int offset = copy * 3;
                copyOffsets[offset] = -translation.x();
                copyOffsets[offset + 1] = -translation.y();
                copyOffsets[offset + 2] = -translation.z() + (gui3d ? 0 : (copy - (copies - 1)) * 0.05f);
            }
        } else if (mode == 1) {
            float baseZ = gui3d ? 0 : -0.5f * (copies - 1) * 0.09375f;
            for (int copy = 0; copy < copies; copy++) {
                int offset = copy * 3;
                if (!gui3d) {
                    copyOffsets[offset + 2] = baseZ + copy * 0.09375f;
                } else if (copy > 0) {
                    copyOffsets[offset] = (random.nextFloat() * 2 - 1) * 0.15f;
                    copyOffsets[offset + 1] = (random.nextFloat() * 2 - 1) * 0.15f;
                    copyOffsets[offset + 2] = (random.nextFloat() * 2 - 1) * 0.15f;
                }
            }
        } else {
            float range = gui3d ? 0.15f : 0.075f;
            float step = mode == 0 ? (gui3d ? 0 : 0.09375f * ground.scale.z()) : spacing;
            float baseZ = mode == 0 && !gui3d ? -0.5f * (copies - 1) * step : 0;
            for (int copy = 0; copy < copies; copy++) {
                int offset = copy * 3;
                copyOffsets[offset + 2] = baseZ + copy * step;
                if (spread && copy > 0) {
                    copyOffsets[offset] = (random.nextFloat() * 2 - 1) * range;
                    copyOffsets[offset + 1] = (random.nextFloat() * 2 - 1) * range;
                    if (gui3d) copyOffsets[offset + 2] = (random.nextFloat() * 2 - 1) * range;
                }
            }
        }
        instanceBuffer = glGenBuffers();
        int vao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        int buffer = glGetInteger(GL_ARRAY_BUFFER_BINDING);
        Map<RenderType, ByteBufferBuilder> allocators = new LinkedHashMap<>();
        Map<RenderType, BufferBuilder> builders = new LinkedHashMap<>();
        renderer.capturing = true;
        int[] irisState = first.carbon.Carbon.IRIS.captureItem();
        try {
            for (BakedModel pass : model.getRenderPasses(stack, true)) {
                boolean translucent = pass.getRenderTypes(stack, true).stream().anyMatch(type ->
                        type == RenderType.entityTranslucentCull(TextureAtlas.LOCATION_BLOCKS)
                                || type == RenderType.itemEntityTranslucentCull(TextureAtlas.LOCATION_BLOCKS));
                for (int face = -1; face < 6; face++) {
                    random.setSeed(42);
                    for (BakedQuad quad : pass.getQuads(null, face < 0 ? null : Direction.from3DDataValue(face), random)) {
                        if (!sprites.contains(quad.getSprite())) sprites.add(quad.getSprite());
                        if (translucent) {
                            boolean opaque = renderer.opaqueSprites.computeIfAbsent(quad.getSprite().contents(), sprite -> {
                                NativeImage image = sprite.getOriginalImage();
                                boolean binaryAlpha = true;
                                if (image.format().hasAlpha()) {
                                    for (int y = 0; y < image.getHeight() && binaryAlpha; y++) {
                                        for (int x = 0; x < image.getWidth() && binaryAlpha; x++) {
                                            int alpha = image.getPixelRGBA(x, y) >>> 24;
                                            binaryAlpha = alpha == 0 || alpha == 255;
                                        }
                                    }
                                }
                                return binaryAlpha;
                            });
                            if (!opaque) {
                                throw new IllegalArgumentException("Translucent pixels require vanilla sorting");
                            }
                        }
                        int[] vertices = quad.getVertices();
                        for (int i = 3; i < vertices.length; i += 8) {
                            int alpha = vertices[i] >>> 24;
                            if (alpha != 0 && alpha != 255) {
                                throw new IllegalArgumentException("Translucent vertex color requires vanilla sorting");
                            }
                        }
                    }
                }
            }
            Minecraft.getInstance().getItemRenderer().render(stack, ItemDisplayContext.GROUND, false, new PoseStack(),
                    type -> {
                        RenderType target = type == RenderType.entityTranslucentCull(TextureAtlas.LOCATION_BLOCKS)
                                || type == RenderType.itemEntityTranslucentCull(TextureAtlas.LOCATION_BLOCKS)
                                ? RenderType.entityCutout(TextureAtlas.LOCATION_BLOCKS) : type;
                        if (target != RenderType.entitySolid(TextureAtlas.LOCATION_BLOCKS) && target != RenderType.entityCutout(TextureAtlas.LOCATION_BLOCKS)
                                && target != RenderType.entityCutoutNoCull(TextureAtlas.LOCATION_BLOCKS)) {
                            throw new IllegalArgumentException("Unsupported render type");
                        }
                        return builders.computeIfAbsent(target, key -> {
                            if (key.format() != DefaultVertexFormat.NEW_ENTITY || key.mode() != VertexFormat.Mode.QUADS) {
                                throw new IllegalArgumentException("Unsupported vertex format");
                            }
                            ByteBufferBuilder allocator = new ByteBufferBuilder(4096);
                            allocators.put(key, allocator);
                            return new BufferBuilder(allocator, key.mode(), key.format());
                        });
                    }, 0, OverlayTexture.NO_OVERLAY, model);
            for (Map.Entry<RenderType, BufferBuilder> entry : builders.entrySet()) {
                try (MeshData mesh = entry.getValue().build()) {
                    if (mesh != null) {
                        int vertices = mesh.drawState().vertexCount();
                        VertexFormat format = mesh.drawState().format();
                        int stride = format.getVertexSize();
                        ByteBuffer vertexData = mesh.vertexBuffer();
                        for (int i = 0; i < vertices; i++) {
                            int alpha = vertexData.get(i * stride + 15) & 255;
                            if (alpha != 0 && alpha != 255) {
                                throw new IllegalArgumentException("Translucent vertex color requires vanilla sorting");
                            }
                        }
                        Mesh part = new Mesh(entry.getKey(), vertexData, vertices, format);
                        meshes.add(part);
                        meshBytes += vertexData.remaining() + part.indices * 4L;
                    }
                }
            }
            if (meshes.isEmpty()) {
                throw new IllegalArgumentException("Empty model");
            }
        } catch (RuntimeException exception) {
            close();
            throw exception;
        } finally {
            first.carbon.Carbon.IRIS.restoreCapture(irisState);
            renderer.capturing = false;
            for (ByteBufferBuilder allocator : allocators.values()) {
                allocator.close();
            }
            glBindVertexArray(vao);
            glBindBuffer(GL_ARRAY_BUFFER, buffer);
        }
    }

    private void ensureCapacity() {
        if (count == capacity) {
            capacity = Math.max(64, capacity * 2);
            data = data == null ? MemoryUtil.memAlloc(capacity * instanceStride) : MemoryUtil.memRealloc(data, capacity * instanceStride);
            previous = previous == null ? MemoryUtil.memAlloc(capacity * instanceStride) : MemoryUtil.memRealloc(previous, capacity * instanceStride);
        }
    }

    void add(PoseStack.Pose pose, int light, int color) {
        ensureCapacity();
        int offset = count++ * instanceStride;
        pose.pose().get4x3(offset, data);
        pose.normal().get(offset + 48, data);
        data.putInt(offset + 84, light);
        data.putInt(offset + 88, color);
        dirty = true;
    }

    void addEntity(float x, float y, float z, float p0, float p1, float p2, float p3, int light, int color) {
        ensureCapacity();
        long address = MemoryUtil.memAddress(data) + (long) count++ * instanceStride;
        MemoryUtil.memPutFloat(address, x);
        MemoryUtil.memPutFloat(address + 4, y);
        MemoryUtil.memPutFloat(address + 8, z);
        MemoryUtil.memPutFloat(address + 12, p0);
        MemoryUtil.memPutFloat(address + 16, p1);
        MemoryUtil.memPutFloat(address + 20, p2);
        MemoryUtil.memPutFloat(address + 24, p3);
        MemoryUtil.memPutInt(address + 28, light);
        MemoryUtil.memPutInt(address + 32, color);
        dirty = true;
    }

    long upload() {
        if (!dirty && count == uploadedCount && gpuCapacity >= capacity) return 0;
        glBindBuffer(GL_ARRAY_BUFFER, instanceBuffer);
        int bytes = count * instanceStride;
        int first = 0;
        if (gpuCapacity < capacity) {
            glBufferData(GL_ARRAY_BUFFER, (long) capacity * instanceStride, GL_DYNAMIC_DRAW);
            gpuCapacity = capacity;
        } else {
            int common = Math.min(count, uploadedCount) * instanceStride;
            first = data.slice(0, common).mismatch(previous.slice(0, common));
            first = first < 0 ? common : first & ~3;
        }
        int last = bytes;
        if (count <= uploadedCount && first < bytes) {
            while (last - first >= 8 && data.getLong(last - 8) == previous.getLong(last - 8)) last -= 8;
        }
        uploadedCount = count;
        dirty = false;
        if (first < last) {
            glBufferSubData(GL_ARRAY_BUFFER, first, data.slice(first, last - first));
            MemoryUtil.memCopy(MemoryUtil.memAddress(data) + first, MemoryUtil.memAddress(previous) + first, last - first);
        }
        return last - first;
    }

    @Override
    public void close() {
        closed = true;
        for (Mesh mesh : meshes) mesh.close();
        meshes.clear();
        glDeleteBuffers(instanceBuffer);
        if (data != null) MemoryUtil.memFree(data);
        if (previous != null) MemoryUtil.memFree(previous);
    }

    final class Mesh implements AutoCloseable {
        final RenderType type;
        final VertexFormat format;
        final int vao;
        final int vertexBuffer;
        final int indexBuffer;
        final int indices;

        Mesh(RenderType type, ByteBuffer vertices, int vertexCount, VertexFormat format) {
            this.type = type;
            this.format = format;
            vao = glGenVertexArrays();
            vertexBuffer = glGenBuffers();
            indexBuffer = glGenBuffers();
            indices = vertexCount / 4 * 6;
            glBindVertexArray(vao);
            glBindBuffer(GL_ARRAY_BUFFER, vertexBuffer);
            glBufferData(GL_ARRAY_BUFFER, vertices, GL_STATIC_DRAW);
            int stride = format.getVertexSize();
            glVertexAttribPointer(0, 3, GL_FLOAT, false, stride, 0);
            glVertexAttribPointer(1, 4, GL_UNSIGNED_BYTE, true, stride, 12);
            glVertexAttribPointer(2, 2, GL_FLOAT, false, stride, 16);
            glVertexAttribIPointer(3, 2, GL_SHORT, stride, 24);
            glVertexAttribIPointer(4, 2, GL_SHORT, stride, 28);
            glVertexAttribPointer(5, 3, GL_BYTE, true, stride, 32);
            for (int attribute = 0; attribute < 6; attribute++) {
                glEnableVertexAttribArray(attribute);
            }
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, indexBuffer);
            IntBuffer elements = MemoryUtil.memAllocInt(indices);
            try {
                for (int vertex = 0; vertex < vertexCount; vertex += 4) {
                    int base = vertex;
                    elements.put(base).put(base + 1).put(base + 2);
                    elements.put(base + 2).put(base + 3).put(base);
                }
                glBufferData(GL_ELEMENT_ARRAY_BUFFER, elements.flip(), GL_STATIC_DRAW);
            } finally {
                MemoryUtil.memFree(elements);
            }
            glBindBuffer(GL_ARRAY_BUFFER, instanceBuffer);
            if (mode < 0) {
                for (int column = 0; column < 4; column++) glVertexAttribPointer(6 + column, 3, GL_FLOAT, false, instanceStride, column * 12L);
                for (int column = 0; column < 3; column++) glVertexAttribPointer(10 + column, 3, GL_FLOAT, false, instanceStride, 48 + column * 12L);
                glVertexAttribIPointer(13, 2, GL_UNSIGNED_SHORT, instanceStride, 84);
                glVertexAttribIPointer(14, 1, GL_UNSIGNED_INT, instanceStride, 88);
                for (int attribute = 6; attribute < 15; attribute++) {
                    glEnableVertexAttribArray(attribute);
                    glVertexAttribDivisor(attribute, copies);
                }
            } else {
                glVertexAttribPointer(6, 3, GL_FLOAT, false, instanceStride, 0);
                glVertexAttribPointer(7, 4, GL_FLOAT, false, instanceStride, 12);
                glVertexAttribIPointer(8, 2, GL_UNSIGNED_SHORT, instanceStride, 28);
                glVertexAttribIPointer(9, 1, GL_UNSIGNED_INT, instanceStride, 32);
                for (int attribute = 6; attribute < 10; attribute++) {
                    glEnableVertexAttribArray(attribute);
                    glVertexAttribDivisor(attribute, copies);
                }
            }
        }

        @Override
        public void close() {
            first.carbon.Carbon.IRIS.releaseMesh(vertexBuffer);
            glDeleteVertexArrays(vao);
            glDeleteBuffers(vertexBuffer);
            glDeleteBuffers(indexBuffer);
        }
    }
}
