package first.carbon.mixin;

import first.carbon.client.ItemBatchRenderer;
import net.minecraft.world.entity.item.ItemEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(ItemEntity.class)
public abstract class ItemEntityCacheMixin implements ItemBatchRenderer.EntityCacheAccess {
    @Unique
    private ItemBatchRenderer.EntityCache carbon$cache = new ItemBatchRenderer.EntityCache();

    @Override
    public ItemBatchRenderer.EntityCache carbon$cache() {
        return carbon$cache;
    }

    @Override
    public void carbon$invalidate() {
        carbon$cache = new ItemBatchRenderer.EntityCache();
    }
}
