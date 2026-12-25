package first.carbon.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import com.mojang.blaze3d.vertex.PoseStack;
import first.carbon.Carbon;
import first.carbon.client.DroppedItemBatchRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.ItemEntityRenderer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.LevelReader;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(EntityRenderDispatcher.class)
public abstract class EntityRenderDispatcherMixin implements DroppedItemBatchRenderer.ShadowSettings {
    @Shadow
    private boolean shouldRenderShadow;

    @Override
    public boolean imo$shadows() {
        return shouldRenderShadow;
    }
    @Inject(method = "render", at = @At("HEAD"))
    private void carbon$buffers(Entity entity, double x, double y, double z, float yaw, float partialTick, PoseStack pose, MultiBufferSource buffers, int light, CallbackInfo ci,
                                @Share("carbon$buffers") LocalRef<MultiBufferSource> rawBuffers) {
        rawBuffers.set(buffers);
    }

    @WrapOperation(method = "render", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/entity/EntityRenderer;render(Lnet/minecraft/world/entity/Entity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V"), require = 0)
    private void carbon$render(EntityRenderer<?> renderer, Entity entity, float yaw, float partialTick, PoseStack pose, MultiBufferSource buffers, int light, Operation<Void> original,
                               @Share("carbon$buffers") LocalRef<MultiBufferSource> rawBuffers) {
        var dropped = Carbon.Client.DROPPED_RENDERER;
        var iris = Carbon.Client.IRIS;
        ItemEntity previous = dropped.current;
        MultiBufferSource previousWrapped = iris.wrappedSource;
        MultiBufferSource previousUnwrapped = iris.unwrappedSource;
        dropped.current = entity instanceof ItemEntity item && renderer.getClass() == ItemEntityRenderer.class ? item : null;
        iris.wrappedSource = buffers;
        iris.unwrappedSource = rawBuffers.get();
        try {
            original.call(renderer, entity, yaw, partialTick, pose, buffers, light);
        } finally {
            dropped.current = previous;
            iris.wrappedSource = previousWrapped;
            iris.unwrappedSource = previousUnwrapped;
        }
    }

    @Inject(method = "renderShadow", at = @At("HEAD"), cancellable = true)
    private static void carbon$shadow(PoseStack pose, MultiBufferSource buffers, Entity entity, float strength, float partialTick, LevelReader level, float radius, CallbackInfo ci) {
        if (entity instanceof ItemEntity item && radius == 0.15f && Carbon.Client.RENDERER.submitShadow(item, partialTick, strength, buffers)) {
            ci.cancel();
        }
    }
}
