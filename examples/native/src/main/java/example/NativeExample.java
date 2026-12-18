package example;

import dev.uniconfig.api.HudWidget;
import dev.uniconfig.runtime.NativeConfig;
import dev.uniconfig.runtime.UniConfig;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;

public final class NativeExample implements ClientModInitializer {
    private static final String ID = "uniconfig_example";

    @Override
    public void onInitializeClient() {
        record Options(NativeConfig.Value<String> label, NativeConfig.Value<Integer> count,
                       NativeConfig.Value<Boolean> shadow, HudWidget widget) {}
        var options = UniConfig.register(ID, config -> {
            var label = config.text("label", "Label", "Example", text -> text.length() <= 32);
            var count = config.integer("count", "Count", 5, 0, 100);
            var shadow = config.toggle("shadow", "Text shadow", true);
            var widget = config.hud("counter", "Example counter", 16, 20, 1.0,
                () -> Minecraft.getInstance().font.width(label.get() + " " + count.get()), () -> 12);
            return new Options(label, count, shadow, widget);
        });
        var widget = options.widget();
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(ID, "counter"), (graphics, tick) -> {
            if (!widget.isEnabled()) return;
            float scale = (float) widget.getScale();
            graphics.pose().pushMatrix();
            graphics.pose().translate(widget.getX(), widget.getY()).scale(scale, scale);
            graphics.text(Minecraft.getInstance().font, options.label().get() + " " + options.count().get(),
                0, 0, 0xFFFFFFFF, options.shadow().get());
            graphics.pose().popMatrix();
        });
    }
}
