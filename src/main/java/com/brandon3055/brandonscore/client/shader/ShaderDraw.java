package com.brandon3055.brandonscore.client.shader;

import com.mojang.blaze3d.buffers.GpuBuffer;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.renderer.rendertype.*;
import org.joml.Matrix4f;
import org.lwjgl.system.MemoryUtil;
import java.nio.*;
import java.util.*;

/** Parameter ownership follows one extracted batch, never a global current shader. */
public final class ShaderDraw {
    private record Binding(BCShader<?> shader, RenderSetup setup) {}
    private static final Map<RenderType, Binding> bindings = new WeakHashMap<>();
    private static final Map<RenderType, byte[]> snapshots = new WeakHashMap<>();
    static void bind(RenderType type, BCShader<?> shader, RenderSetup setup) { bindings.put(type, new Binding(shader, setup)); }
    public static RenderType snapshot(RenderType type) {
        var binding = bindings.get(type);
        if (binding == null) return type;
        var frozen = RenderType.create("brandonscore/extracted", binding.setup);
        snapshots.put(frozen, binding.shader.snapshot());
        return frozen;
    }
    public static boolean hasParameters(RenderType type) { return snapshots.containsKey(type); }
    public static RenderType withPose(RenderType type, Matrix4f pose) {
        byte[] data = snapshots.get(type);
        if (data == null) return type;
        byte[] copy = data.clone();
        ByteBuffer block = ByteBuffer.wrap(copy).order(ByteOrder.nativeOrder());
        BCUniform.writeMatrix(block, 0, new Matrix4f(pose).mul(BCUniform.readMatrix(block, 0)));
        // The existing setup is immutable; its textures and pipeline are retained.
        var frozen = RenderType.create("brandonscore/posed", setup(type));
        snapshots.put(frozen, copy);
        ByteBuffer extra = extras.get(type);
        if (extra != null) extras.put(frozen, extra); // the posed type draws the same per-model bytes
        return frozen;
    }
    private static final Map<RenderType, RenderSetup> setups = new WeakHashMap<>();
    private static RenderSetup setup(RenderType type) { return Objects.requireNonNull(setups.get(type)); }
    public static RenderType capture(RenderType type) {
        RenderType frozen = snapshot(type);
        var binding = bindings.get(type);
        if (binding != null) setups.put(frozen, binding.setup);
        return frozen;
    }
    private static final Map<RenderType, ByteBuffer> extras = new WeakHashMap<>();
    /**
     * {@link #capture}, plus {@code extra}: bytes the draw uploads right after the shader's own parameter block (std140,
     * from {@code BCShader.BLOCK_SIZE}), for example one entry per model, so many models share one type and one draw.
     * The bytes from 0 to the buffer's limit are read when the type draws, not now, so the caller may keep filling the
     * buffer until then. Write them in native byte order. A type without shader parameters is returned unchanged.
     */
    public static RenderType capture(RenderType type, ByteBuffer extra) {
        RenderType frozen = capture(type);
        if (frozen != type) extras.put(frozen, Objects.requireNonNull(extra));
        return frozen;
    }
    /** A draw owns its upload until commands have been submitted; close releases the backend resource. */
    public static void draw(RenderType type, RenderPass pass, int baseVertex, int firstIndex, int count, int instances) {
        byte[] data = snapshots.get(type);
        if (data == null) { pass.drawIndexed(baseVertex, firstIndex, count, instances); return; }
        ByteBuffer extra = extras.get(type);
        ByteBuffer upload = MemoryUtil.memAlloc(data.length + (extra == null ? 0 : extra.limit()));
        try {
            upload.put(data);
            if (extra != null) upload.put(extra.duplicate().position(0));
            upload.flip();
            try (GpuBuffer uniform = RenderSystem.getDevice().createBuffer(() -> "BrandonsCore parameters", GpuBuffer.USAGE_UNIFORM, upload)) {
                pass.setUniform("BCParams", uniform);
                pass.drawIndexed(baseVertex, firstIndex, count, instances);
            }
        } finally { MemoryUtil.memFree(upload); }
    }
}
