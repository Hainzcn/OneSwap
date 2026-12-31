package com.oneswap.mixin;

import com.mojang.blaze3d.buffers.GpuBufferSlice;
import com.oneswap.gui.WorldOverlay;
import net.minecraft.client.render.Camera;
import net.minecraft.client.render.RenderTickCounter;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.client.render.state.WorldRenderState;
import net.minecraft.client.util.memory.ObjectAllocator;
import org.joml.Matrix4f;
import org.joml.Vector4f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(WorldRenderer.class)
public abstract class WorldRendererMixin {
    @Shadow @Final private WorldRenderState worldRenderState;

    // Fabric 的提取事件仅提供剔除投影，计算像素间距需要包含视角晃动的实际投影。
    @Inject(method = "render", at = @At("HEAD"))
    private void oneswap$extractMarkers(ObjectAllocator allocator, RenderTickCounter ticks, boolean outline,
                                        Camera camera, Matrix4f view, Matrix4f projection, Matrix4f cullProjection,
                                        GpuBufferSlice fog, Vector4f fogColor, boolean sky, CallbackInfo ci) {
        WorldOverlay.extract(worldRenderState, camera, ticks, view, projection);
    }
}
