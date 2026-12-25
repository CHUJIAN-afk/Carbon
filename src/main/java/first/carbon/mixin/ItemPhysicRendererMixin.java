package first.carbon.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import first.carbon.Carbon;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.state.ItemEntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.resources.model.cuboid.ItemTransform;
import net.minecraft.util.RandomSource;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = {"team.creative.itemphysiclite.ItemPhysicLite", "team.creative.itemphysic.client.ItemPhysicClient"}, remap = false)
public abstract class ItemPhysicRendererMixin {
    // 专用物理化开关开启时直接在入口拦截，跳过原模组全部 CPU 变换与副本循环。
    @Inject(method = "submit(Lnet/minecraft/client/renderer/entity/state/ItemEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lnet/minecraft/util/RandomSource;)Z",
            at = @At("HEAD"), cancellable = true, require = 0)
    private static void carbon$dedicated(ItemEntityRenderState state, PoseStack pose, SubmitNodeCollector collector, CameraRenderState camera,
                                         RandomSource random, CallbackInfoReturnable<Boolean> ci) {
        if (Carbon.RENDERER.submitDedicated(state, 1, pose)) {
            ci.setReturnValue(true);
        }
    }

    @Inject(method = "submit(Lnet/minecraft/client/renderer/entity/state/ItemEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lnet/minecraft/util/RandomSource;)Z",
            at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/PoseStack;mulPose(Lorg/joml/Quaternionfc;)V", ordinal = 0), cancellable = true, require = 0)
    private static void carbon$rest(ItemEntityRenderState state, PoseStack pose, SubmitNodeCollector collector, CameraRenderState camera,
                                    RandomSource random, CallbackInfoReturnable<Boolean> ci, @Local(ordinal = 0) int copies) {
        if (copies >= 1 && copies <= 5 && Carbon.RENDERER.resting(state, pose.last(), copies)) {
            pose.popPose();
            ci.setReturnValue(true);
        }
    }

    // 两个版本都在进入副本循环前完成物理旋转与平面物品的起始偏移。
    @Inject(method = "submit(Lnet/minecraft/client/renderer/entity/state/ItemEntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;Lnet/minecraft/util/RandomSource;)Z",
            at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/PoseStack;pushPose()V", ordinal = 1), cancellable = true, require = 0)
    private static void carbon$copies(ItemEntityRenderState state, PoseStack pose, SubmitNodeCollector collector, CameraRenderState camera,
                                      RandomSource random, CallbackInfoReturnable<Boolean> ci, @Local(ordinal = 0) int copies,
                                      @Local(ordinal = 0) boolean isBlock, @Local ItemTransform transform, @Local(ordinal = 1) int copy) {
        var dropped = Carbon.RENDERER;
        if (copy == 0 && copies >= 1 && copies <= 5 && dropped.current == state) {
            var scale = transform.scale();
            boolean spread = copies > 1 && isBlock;
            if (dropped.submit(state, pose.last(), state.lightCoords, copies,
                    spread ? scale.x() : 0, spread ? scale.y() : 0, spread ? scale.z() : 0,
                    copies > 1 && !isBlock ? 0.09375f * scale.z() : 0)) {
                pose.popPose();
                ci.setReturnValue(true);
            } else {
                dropped.current = null;
            }
        }
    }
}
