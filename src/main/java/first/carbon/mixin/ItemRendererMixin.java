package first.carbon.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexSorting;
import first.carbon.Carbon;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ItemRenderer.class)
public abstract class ItemRendererMixin {
    // 物理模组自行展开副本时，每次调用都携带真实的物品姿态。
    @Inject(method = "render", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/PoseStack;pushPose()V", ordinal = 0), cancellable = true, require = 0)
    private void carbon$direct(ItemStack stack, ItemDisplayContext context, boolean leftHand, PoseStack pose, MultiBufferSource buffers, int light, int overlay, BakedModel model, CallbackInfo ci) {
        var dropped = Carbon.Client.DROPPED_RENDERER;
        if (dropped.current != null && context == ItemDisplayContext.GROUND && !leftHand && overlay == OverlayTexture.NO_OVERLAY
                && dropped.submit(dropped.current, stack, model, pose.last(), buffers, light, 1, false, 0)) {
            ci.cancel();
        }
    }

    @WrapOperation(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;hasFoil()Z"), require = 0)
    private boolean carbon$foil(ItemStack stack, Operation<Boolean> original) {
        return !Carbon.Client.DROPPED_RENDERER.capturingModel() && original.call(stack);
    }

    @WrapOperation(method = {"getFoilBufferDirect", "getFoilBuffer", "getCompassFoilBuffer"}, at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/MultiBufferSource;getBuffer(Lnet/minecraft/client/renderer/RenderType;)Lcom/mojang/blaze3d/vertex/VertexConsumer;"), require = 0)
    private static VertexConsumer carbon$buffer(MultiBufferSource source, RenderType type, Operation<VertexConsumer> original) {
        return !Carbon.Client.IRIS.active() || !Carbon.CONFIG.enabled.get() || RenderSystem.getVertexSorting() == VertexSorting.ORTHOGRAPHIC_Z
                ? original.call(source, type) : Carbon.Client.IRIS.getBuffer(source, type, original);
    }

    @Inject(method = "renderModelLists", at = @At("HEAD"), cancellable = true)
    private void imo$submit(BakedModel model, ItemStack stack, int light, int overlay, PoseStack pose, VertexConsumer vertices, CallbackInfo ci) {
        if (Carbon.Client.RENDERER.submit(model, stack, light, overlay, pose, vertices)) {
            ci.cancel();
        }
    }
}
