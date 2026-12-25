package first.carbon.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import first.carbon.Carbon;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.ItemEntityRenderer;
import net.minecraft.client.renderer.entity.ItemRenderer;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(ItemEntityRenderer.class)
public abstract class ItemEntityRendererMixin {
    // 等调用方完成数量、散布和起始偏移计算，成功提交后跳过副本循环。
    @ModifyVariable(method = "renderMultipleFromCount(Lnet/minecraft/client/renderer/entity/ItemRenderer;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;ILnet/minecraft/world/item/ItemStack;Lnet/minecraft/client/resources/model/BakedModel;ZLnet/minecraft/util/RandomSource;)V",
            at = @At("STORE"), ordinal = 2, require = 0)
    private static int carbon$copies(int copy, ItemRenderer renderer, PoseStack pose, MultiBufferSource buffers, int light, ItemStack stack,
                                     BakedModel model, boolean gui3d, RandomSource random, @Local(ordinal = 1) int copies,
                                     @Local(ordinal = 1) boolean spread, @Local(ordinal = 2) float scaleZ) {
        var dropped = Carbon.DROPPED_RENDERER;
        ItemEntity entity = dropped.current;
        if (entity != null && entity.getItem() == stack) {
            dropped.current = null;
            if (copy == 0 && copies > 0 && copies <= 5 && dropped.submit(entity, stack, model, pose.last(), buffers, light,
                    copies, copies > 1 && spread, gui3d || copies == 1 ? 0 : 0.09375f * scaleZ)) {
                return copies;
            }
        }
        return copy;
    }
}
