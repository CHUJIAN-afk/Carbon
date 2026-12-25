package first.carbon.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexFormat;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.Direction;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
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
    final int copies;
    final boolean spread;
    final float spacing;
    final boolean foil;
    final boolean outline;
    final int instanceStride = 92;
    final int instanceBuffer;
    long meshBytes;
    int count, capacity, lastFrame;
    boolean closed;
    private ByteBuffer data, previous;
    private int gpuCapacity, uploadedCount;

    GpuDroppedItemBatch(ItemStack stack, BakedModel model, DroppedItemBatchRenderer renderer, int copies, boolean spread, float spacing, boolean foil, boolean outline) {
        this.stack = stack.copy();
        this.model = model;
        this.copies = copies;
        this.spread = spread;
        this.spacing = spacing;
        this.foil = foil;
        this.outline = outline;
        boolean gui3d = model.isGui3d();
        float range = gui3d ? 0.15f : 0.075f;
        RandomSource random = RandomSource.create(stack.isEmpty() ? 187 : Item.getId(stack.getItem()) + stack.getDamageValue());
        for (int copy = 0; copy < copies; copy++) {
            int offset = copy * 3;
            copyOffsets[offset + 2] = copy * spacing;
            if (spread && copy > 0) {
                copyOffsets[offset] = (random.nextFloat() * 2 - 1) * range;
                copyOffsets[offset + 1] = (random.nextFloat() * 2 - 1) * range;
                if (gui3d) copyOffsets[offset + 2] = (random.nextFloat() * 2 - 1) * range;
            }
        }
        instanceBuffer = glGenBuffers();
        int vao = glGetInteger(GL_VERTEX_ARRAY_BINDING);
        int buffer = glGetInteger(GL_ARRAY_BUFFER_BINDING);
        Map<RenderType, BufferBuilder> builders = new LinkedHashMap<>();
        renderer.capturing = true;
        int[] irisState = first.carbon.Carbon.Client.IRIS.captureItem();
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
                            BufferBuilder builder = new BufferBuilder(4096);
                            builder.begin(key.mode(), key.format());
                            return builder;
                        });
                    }, 0, OverlayTexture.NO_OVERLAY, model);
            for (Map.Entry<RenderType, BufferBuilder> entry : builders.entrySet()) {
                BufferBuilder.RenderedBuffer mesh = entry.getValue().endOrDiscardIfEmpty();
                try {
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
                } finally {
                    if (mesh != null) mesh.release();
                }
            }
            if (meshes.isEmpty()) {
                throw new IllegalArgumentException("Empty model");
            }
        } catch (RuntimeException exception) {
            close();
            throw exception;
        } finally {
            first.carbon.Carbon.Client.IRIS.restoreCapture(irisState);
            renderer.capturing = false;
            for (BufferBuilder builder : builders.values()) {
                if (builder.building()) builder.end().release();
            }
            glBindVertexArray(vao);
            glBindBuffer(GL_ARRAY_BUFFER, buffer);
        }
    }

    void add(Matrix4f pose, Matrix3f normal, int light, int color) {
        if (count == capacity) {
            capacity = Math.max(64, capacity * 2);
            data = data == null ? MemoryUtil.memAlloc(capacity * instanceStride) : MemoryUtil.memRealloc(data, capacity * instanceStride);
            previous = previous == null ? MemoryUtil.memAlloc(capacity * instanceStride) : MemoryUtil.memRealloc(previous, capacity * instanceStride);
        }
        int offset = count++ * instanceStride;
        pose.get4x3(offset, data);
        normal.get(offset + 48, data);
        data.putInt(offset + 84, light);
        data.putInt(offset + 88, color);
    }

    long upload() {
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
            for (int column = 0; column < 4; column++) glVertexAttribPointer(6 + column, 3, GL_FLOAT, false, instanceStride, column * 12L);
            for (int column = 0; column < 3; column++) glVertexAttribPointer(10 + column, 3, GL_FLOAT, false, instanceStride, 48 + column * 12L);
            glVertexAttribIPointer(13, 2, GL_UNSIGNED_SHORT, instanceStride, 84);
            glVertexAttribIPointer(14, 1, GL_UNSIGNED_INT, instanceStride, 88);
            for (int attribute = 6; attribute < 15; attribute++) {
                glEnableVertexAttribArray(attribute);
                glVertexAttribDivisor(attribute, copies);
            }
        }

        @Override
        public void close() {
            first.carbon.Carbon.Client.IRIS.releaseMesh(vertexBuffer);
            glDeleteVertexArrays(vao);
            glDeleteBuffers(vertexBuffer);
            glDeleteBuffers(indexBuffer);
        }
    }
}
