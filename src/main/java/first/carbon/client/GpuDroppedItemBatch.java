package first.carbon.client;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexFormat;
import first.carbon.Carbon;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.AABB;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
import org.lwjgl.system.MemoryUtil;

import java.lang.reflect.Proxy;
import java.nio.ByteBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.lwjgl.opengl.GL33.*;

final class GpuDroppedItemBatch implements AutoCloseable {
    final ItemStack stack;
    final Object model;
    final List<Mesh> meshes = new ArrayList<>();
    final List<TextureAtlasSprite> sprites = new ArrayList<>();
    final float[] copyOffsets = new float[15];
    final IClientItemExtensions extensions;
    final int mode; // -1 = pose, 0 = vanilla entity, 1 = ItemPhysic, 2 = Physics Mod
    final int copies;
    final boolean gui3d;
    final boolean usesBlockLight;
    final float vanillaBaseY;
    final float physicsPivotY;
    final float spreadX, spreadY, spreadZ, spacing;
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

    @SuppressWarnings("unchecked")
    GpuDroppedItemBatch(ItemStack stack, ItemStackRenderState state, ItemBatchRenderer renderer, int mode, int seed, int copies,
                        float spreadX, float spreadY, float spreadZ, float spacing, boolean outline) {
        this.stack = stack.copy();
        var stateAccess = (ItemBatchRenderer.ItemStateAccess) state;
        this.model = List.copyOf(stateAccess.imo$identity());
        this.mode = mode;
        this.copies = copies;
        this.spreadX = spreadX;
        this.spreadY = spreadY;
        this.spreadZ = spreadZ;
        this.spacing = spacing;
        this.outline = outline;
        AABB bounds = state.getModelBoundingBox();
        float depth = (float) bounds.getZsize();
        gui3d = depth > 0.0625f;
        usesBlockLight = state.usesBlockLight();
        vanillaBaseY = -(float) bounds.minY + 0.0625f;
        var scale = stateAccess.carbon$firstTransform().scale();
        physicsPivotY = scale.y();
        extensions = IClientItemExtensions.of(stack);
        instanceStride = mode < 0 ? 92 : 36;
        RandomSource random = RandomSource.create(seed);
        if (mode == 2) {
            if (gui3d) {
                copyOffsets[1] = -0.145f;
            } else {
                for (int copy = 0; copy < copies; copy++) {
                    copyOffsets[copy * 3 + 2] = (copy - (copies - 1)) * 0.05f;
                }
            }
        } else if (mode == 1) {
            float baseZ = usesBlockLight ? 0 : -0.09375f * (copies - 1) * 0.5f;
            for (int copy = 0; copy < copies; copy++) {
                int offset = copy * 3;
                if (!usesBlockLight) {
                    copyOffsets[offset + 2] = baseZ + copy * 0.09375f * scale.z();
                } else if (copy > 0) {
                    copyOffsets[offset] = (random.nextFloat() * 2 - 1) * scale.x();
                    copyOffsets[offset + 1] = (random.nextFloat() * 2 - 1) * scale.y();
                    copyOffsets[offset + 2] = (random.nextFloat() * 2 - 1) * scale.z();
                }
            }
        } else if (mode == 0) {
            float step = gui3d || copies == 1 ? 0 : depth * 1.5f;
            float baseZ = gui3d || copies == 1 ? 0 : -0.5f * (copies - 1) * step;
            boolean spread = spreadX != 0 || spreadY != 0 || spreadZ != 0;
            for (int copy = 0; copy < copies; copy++) {
                int offset = copy * 3;
                copyOffsets[offset + 2] = baseZ + copy * step;
                if (spread && copy > 0) {
                    copyOffsets[offset] = (random.nextFloat() * 2 - 1) * spreadX;
                    copyOffsets[offset + 1] = (random.nextFloat() * 2 - 1) * spreadY;
                    if (spreadZ != 0) copyOffsets[offset + 2] = (random.nextFloat() * 2 - 1) * spreadZ;
                }
            }
        } else {
            boolean spread = spreadX != 0 || spreadY != 0 || spreadZ != 0;
            for (int copy = 0; copy < copies; copy++) {
                int offset = copy * 3;
                copyOffsets[offset + 2] = copy * spacing;
                if (spread && copy > 0) {
                    copyOffsets[offset] = (random.nextFloat() * 2 - 1) * spreadX;
                    copyOffsets[offset + 1] = (random.nextFloat() * 2 - 1) * spreadY;
                    if (spreadZ != 0) copyOffsets[offset + 2] = (random.nextFloat() * 2 - 1) * spreadZ;
                }
            }
        }
        instanceBuffer = glGenBuffers();
        int vao = glGetInteger(GL_VERTEX_ARRAY_BINDING), buffer = glGetInteger(GL_ARRAY_BUFFER_BINDING);
        Map<Material, ByteBufferBuilder> allocators = new LinkedHashMap<>();
        Map<Material, BufferBuilder> builders = new LinkedHashMap<>();
        QuadInstance instance = new QuadInstance();
        boolean[] hasFoil = new boolean[1];
        renderer.capturing = true;
        int[] captured = Carbon.IRIS.capture(null);
        try {
            SubmitNodeCollector collector = (SubmitNodeCollector) Proxy.newProxyInstance(SubmitNodeCollector.class.getClassLoader(), new Class<?>[]{SubmitNodeCollector.class}, (proxy, method, args) -> {
                if (method.getName().equals("order")) return proxy;
                if (!method.getName().equals("submitItem") || args[7] == ItemStackRenderState.FoilType.SPECIAL) {
                    throw new IllegalArgumentException("Special item submission requires vanilla rendering");
                }
                hasFoil[0] |= args[7] == ItemStackRenderState.FoilType.STANDARD;
                PoseStack.Pose pose = ((PoseStack) args[0]).last();
                int[] tints = (int[]) args[5];
                for (BakedQuad quad : (List<BakedQuad>) args[6]) {
                    var material = quad.materialInfo();
                    if (!sprites.contains(material.sprite())) sprites.add(material.sprite());
                    if (material.itemRenderType().hasBlending()) throw new IllegalArgumentException("Translucent material");
                    var pipeline = material.itemRenderType().pipeline();
                    String vertexShader = pipeline.getVertexShader().toString();
                    boolean unlit = vertexShader.equals("neoforge:core/item_unlit");
                    if (!unlit && !vertexShader.equals("minecraft:core/item")
                            || !pipeline.getFragmentShader().equals(Identifier.withDefaultNamespace("core/item"))) {
                        throw new IllegalArgumentException("Custom item shader");
                    }
                    Material key = new Material(material.sprite().atlasLocation(), pipeline.isCull(), Carbon.IRIS.active() ? material.itemRenderType() : null);
                    BufferBuilder builder = builders.computeIfAbsent(key, ignored -> {
                        ByteBufferBuilder allocator = new ByteBufferBuilder(4096);
                        allocators.put(key, allocator);
                        return new BufferBuilder(allocator, VertexFormat.Mode.QUADS, DefaultVertexFormat.ENTITY);
                    });
                    instance.setColor(material.tintIndex() >= 0 && material.tintIndex() < tints.length ? tints[material.tintIndex()] : -1);
                    instance.setLightCoords(0);
                    instance.setOverlayCoords(Carbon.IRIS.active() ? OverlayTexture.NO_OVERLAY : unlit ? 0 : 65537);
                    builder.putBakedQuad(pose, quad, instance);
                }
                return null;
            });
            state.submit(new PoseStack(), collector, 0, OverlayTexture.NO_OVERLAY, 0);
            for (var entry : builders.entrySet()) {
                try (MeshData mesh = entry.getValue().build()) {
                    if (mesh != null) {
                        ByteBuffer vertices = mesh.vertexBuffer();
                        int stride = mesh.drawState().format().getVertexSize();
                        for (int i = 0; i < mesh.drawState().vertexCount(); i++) {
                            int alpha = vertices.get(i * stride + 15) & 255;
                            if (alpha != 0 && alpha != 255) throw new IllegalArgumentException("Translucent vertex color");
                        }
                        Mesh part = new Mesh(entry.getKey().texture, entry.getKey().cull, entry.getKey().type, vertices, mesh.drawState().format(), mesh.drawState().vertexCount());
                        meshes.add(part);
                        meshBytes += vertices.remaining() + part.indices * 4L;
                    }
                }
            }
            if (meshes.isEmpty()) throw new IllegalArgumentException("Empty model");
            foil = hasFoil[0];
        } catch (RuntimeException exception) {
            close();
            throw exception;
        } finally {
            renderer.capturing = false;
            Carbon.IRIS.restore(captured);
            for (ByteBufferBuilder allocator : allocators.values()) allocator.close();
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
        data.putInt(offset + 88, color & 0xFFFFFF);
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
        MemoryUtil.memPutInt(address + 32, color & 0xFFFFFF);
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

    private record Material(Identifier texture, boolean cull, RenderType type) {}

    final class Mesh implements AutoCloseable {
        final Identifier texture;
        final boolean cull;
        final RenderType type;
        final VertexFormat format;
        final GpuBuffer vertices;
        final int vao;
        final int vertexBuffer;
        final int indexBuffer;
        final int indices;

        Mesh(Identifier texture, boolean cull, RenderType type, ByteBuffer vertices, VertexFormat format, int vertexCount) {
            this.texture = texture;
            this.cull = cull;
            this.type = type;
            this.format = format;
            vao = glGenVertexArrays();
            this.vertices = RenderSystem.getDevice().createBuffer(() -> "Carbon dropped item mesh", GpuBuffer.USAGE_VERTEX, vertices);
            vertexBuffer = ((ItemBatchRenderer.BufferAccess) this.vertices).imo$handle();
            indexBuffer = glGenBuffers();
            indices = vertexCount / 4 * 6;
            glBindVertexArray(vao);
            glBindBuffer(GL_ARRAY_BUFFER, vertexBuffer);
            int stride = format.getVertexSize();
            glVertexAttribPointer(0, 3, GL_FLOAT, false, stride, 0);
            glVertexAttribPointer(1, 4, GL_UNSIGNED_BYTE, true, stride, 12);
            glVertexAttribPointer(2, 2, GL_FLOAT, false, stride, 16);
            glVertexAttribIPointer(3, 2, GL_SHORT, stride, 24);
            glVertexAttribIPointer(4, 2, GL_SHORT, stride, 28);
            glVertexAttribPointer(5, 3, GL_BYTE, true, stride, 32);
            for (int attribute = 0; attribute < 6; attribute++) glEnableVertexAttribArray(attribute);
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
            glDeleteVertexArrays(vao);
            Carbon.IRIS.releaseMesh(vertexBuffer);
            vertices.close();
            glDeleteBuffers(indexBuffer);
        }
    }
}
