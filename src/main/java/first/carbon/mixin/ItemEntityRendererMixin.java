package first.carbon.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import first.carbon.Carbon;
import first.carbon.client.ItemBatchRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.ItemEntityRenderer;
import net.minecraft.client.renderer.entity.state.ItemClusterRenderState;
import net.minecraft.client.renderer.entity.state.ItemEntityRenderState;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ItemEntityRenderer.class)
public abstract class ItemEntityRendererMixin {
    @Inject(method = "extractRenderState(Lnet/minecraft/world/entity/item/ItemEntity;Lnet/minecraft/client/renderer/entity/state/ItemEntityRenderState;F)V", at = @At("TAIL"))
    private void carbon$extract(ItemEntity entity, ItemEntityRenderState state, float partialTicks, CallbackInfo ci) {
        ((ItemBatchRenderer.RenderStateAccess) state).carbon$set(entity, entity.getItem());
    }

    // 等调用方完成旋转与浮动姿态，成功提交后跳过副本循环。
    @Inject(method = "submitMultipleFromCount(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/client/renderer/entity/state/ItemClusterRenderState;Lnet/minecraft/util/RandomSource;Lnet/minecraft/world/phys/AABB;)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    private static void carbon$copies(PoseStack poseStack, SubmitNodeCollector collector, int lightCoords, ItemClusterRenderState state,
                                      RandomSource random, AABB modelBoundingBox, CallbackInfo ci) {
        var dropped = Carbon.RENDERER;
        ItemEntityRenderState current = dropped.current;
        if (current != null && state == current) {
            dropped.current = null;
            int copies = state.count;
            if (copies > 0 && copies <= 5) {
                float depth = (float) modelBoundingBox.getZsize();
                boolean gui3d = depth > 0.0625f;
                float spacing = gui3d || copies == 1 ? 0 : depth * 1.5f;
                boolean spread = copies > 1 && state.shouldSpread;
                float sx = spread ? (gui3d ? 0.15f : 0.075f) : 0;
                float sz = spread && gui3d ? 0.15f : 0;
                float startZ = gui3d || copies == 1 ? 0 : -(spacing * (copies - 1) * 0.5f);
                if (startZ != 0) poseStack.pushPose();
                try {
                    if (startZ != 0) poseStack.translate(0, 0, startZ);
                    if (dropped.submit(current, poseStack.last(), lightCoords, copies, sx, sx, sz, spacing)) {
                        ci.cancel();
                    }
                } finally {
                    if (startZ != 0) poseStack.popPose();
                }
            }
        }
    }
}
