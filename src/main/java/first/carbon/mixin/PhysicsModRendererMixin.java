package first.carbon.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import first.carbon.Carbon;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.ItemEntityRenderer;
import net.minecraft.world.entity.item.ItemEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 早于 Physics Mod 的默认优先级注入，专用物理化开关开启时直接接管渲染。
@Mixin(value = ItemEntityRenderer.class, priority = 500)
public abstract class PhysicsModRendererMixin extends EntityRenderer<ItemEntity> {
    protected PhysicsModRendererMixin(EntityRendererProvider.Context context) {
        super(context);
    }

    @Inject(method = "render(Lnet/minecraft/world/entity/item/ItemEntity;FFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    private void carbon$dedicatedPhysicsMod(ItemEntity entity, float yaw, float partialTick, PoseStack pose, MultiBufferSource buffers, int light, CallbackInfo ci) {
        if (Carbon.Client.DROPPED_RENDERER.submitDedicated(entity, 2, partialTick, pose, buffers, light)) {
            super.render(entity, yaw, partialTick, pose, buffers, light);
            ci.cancel();
        }
    }
}
