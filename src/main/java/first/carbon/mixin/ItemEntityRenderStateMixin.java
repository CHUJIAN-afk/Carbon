package first.carbon.mixin;

import first.carbon.client.ItemBatchRenderer;
import net.minecraft.client.renderer.entity.state.ItemEntityRenderState;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(ItemEntityRenderState.class)
public abstract class ItemEntityRenderStateMixin implements ItemBatchRenderer.RenderStateAccess {
    @Unique private ItemEntity carbon$entity;
    @Unique private ItemStack carbon$stack = ItemStack.EMPTY;

    @Override
    public ItemEntity carbon$entity() {
        return carbon$entity;
    }

    @Override
    public ItemStack carbon$stack() {
        return carbon$stack;
    }

    @Override
    public void carbon$set(ItemEntity entity, ItemStack stack) {
        carbon$entity = entity;
        carbon$stack = stack;
    }
}
