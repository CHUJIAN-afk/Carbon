package first.carbon.client;

import first.carbon.Carbon;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

public final class ItemConfigScreen extends Screen {
    private final Screen parent;

    public ItemConfigScreen(Screen parent) {
        super(Component.translatable("carbon.configuration.title", "Carbon"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        var settings = List.of(Carbon.CONFIG.enabled, Carbon.CONFIG.optimizeDroppedItems,
                Carbon.CONFIG.fullDroppedItemBatching, Carbon.CONFIG.dedicatedItemPhysics, Carbon.CONFIG.optimizeGuiItems);
        String[] names = {"enabled", "optimizeDroppedItems", "fullDroppedItemBatching", "dedicatedItemPhysics", "optimizeGuiItems"};
        int top = Math.max(48, height / 2 - 84);
        for (int i = 0; i < settings.size(); i++) {
            var setting = settings.get(i);
            String key = names[i];
            addRenderableWidget(CycleButton.onOffBuilder(setting.get())
                    .withTooltip(value -> Tooltip.create(Component.translatable("carbon.configuration." + key + ".tooltip")))
                    .create(width / 2 - 110, top + i * 24, 220, 20,
                            Component.translatable("carbon.configuration." + key), (button, value) -> {
                                setting.set(value);
                                Carbon.CONFIG.spec.save();
                                Carbon.Client.PHYSICS.clearCache();
                                Carbon.Client.RENDERER.invalidate();
                                Carbon.Client.DROPPED_RENDERER.invalidate();
                            }));
        }
        var generic = addRenderableWidget(new EditBox(font, width / 2 - 110, top + 120, 220, 20,
                Component.translatable("carbon.configuration.genericDroppedItems")));
        generic.setMaxLength(1024);
        generic.setHint(Component.literal("minecraft:stick, examplemod:*"));
        generic.setTooltip(Tooltip.create(Component.translatable("carbon.configuration.genericDroppedItems.tooltip")));
        generic.setValue(String.join(", ", Carbon.CONFIG.genericDroppedItems.get()));
        generic.setResponder(text -> {
            List<String> entries = new ArrayList<>();
            boolean valid = true;
            for (String part : text.split(",")) {
                String entry = part.trim();
                if (!entry.isEmpty()) {
                    if (entry.matches("[a-z0-9_.-]+:([a-z0-9_./-]+|\\*)")) entries.add(entry);
                    else valid = false;
                }
            }
            if (valid) {
                Carbon.CONFIG.genericDroppedItems.set(entries);
                Carbon.CONFIG.spec.save();
                Carbon.Client.DROPPED_RENDERER.invalidate();
            }
        });
        var budget = addRenderableWidget(new AbstractSliderButton(width / 2 - 110, top + 144, 220, 20,
                Component.translatable("carbon.configuration.cacheUpdateBudgetMs").append(": " + Carbon.CONFIG.cacheUpdateBudgetMs.get() + " ms"),
                Carbon.CONFIG.cacheUpdateBudgetMs.get() / 20) {
            @Override
            protected void updateMessage() {
                setMessage(Component.translatable("carbon.configuration.cacheUpdateBudgetMs").append(": " + Math.round(value * 200) / 10.0 + " ms"));
            }

            @Override
            protected void applyValue() {
                Carbon.CONFIG.cacheUpdateBudgetMs.set(Math.round(value * 200) / 10.0);
                Carbon.CONFIG.spec.save();
            }
        });
        budget.setTooltip(Tooltip.create(Component.translatable("carbon.configuration.cacheUpdateBudgetMs.tooltip")));
        addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, button -> onClose())
                .bounds(width / 2 - 110, top + 170, 220, 20).build());
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        super.render(graphics, mouseX, mouseY, partialTick);
        graphics.drawCenteredString(font, title, width / 2, 30, 0xFFFFFF);
    }

    @Override
    public void onClose() {
        if (minecraft != null) {
            minecraft.setScreen(parent);
        }
    }
}
