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

    public enum Format {
        COMPACT,
        VERBOSE
    }

    @Override
    public void onInitializeClient() {
        record Options(
            NativeConfig.Value<String> label,
            NativeConfig.Value<Integer> count,
            NativeConfig.Value<Boolean> shadow,
            NativeConfig.Value<Double> multiplier,
            NativeConfig.Value<Float> opacity,
            NativeConfig.Value<Format> format,
            NativeConfig.Value<Integer> color,
            NativeConfig.Value<String> token,
            HudWidget widget
        ) {}

        var options = UniConfig.register(ID, config -> {
            var display = config.category("Display");
            var label = display.text("label", "Label", "Example", text -> text.length() <= 32)
                .description("Text prefix shown before the counter")
                .searchTags("prefix", "title");
            var count = display.integer("count", "Count", 5, 0, 100, 1);
            var shadow = display.toggle("shadow", "Text shadow", true);
            var format = display.enumeration("format", "Display format", Format.COMPACT)
                .description("Controls how the counter text is formatted");
            var color = display.color("color", "Text color", 0xFFFFFFFF);
            var opacity = display.floating("opacity", "Opacity", 1.0f, 0.1f, 1.0f, 0.05f);

            var tuning = display.subcategory("Tuning");
            var multiplier = tuning.decimal("multiplier", "Multiplier", 1.0, 0.5, 4.0, 0.01)
                .description("Scales the displayed counter value");

            var sync = config.category("Sync");
            var token = sync.secret("sync.token", "API Token", "")
                .description("Optional secret token (masked in SkyHub UI)")
                .searchTags("auth", "key");
            sync.action("sync.reset_count", "Reset Counter", count::reset)
                .description("Resets the counter back to its default value");

            var widget = config.hud("counter", "Example counter", 16, 20, 1.0,
                () -> Minecraft.getInstance().font.width(label.get() + " " + count.get()), () -> 12);
            return new Options(label, count, shadow, multiplier, opacity, format, color, token, widget);
        });

        var widget = options.widget();
        HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(ID, "counter"), (graphics, tick) -> {
            if (!widget.isEnabled()) return;
            float scale = (float) widget.getScale();
            int scaled = (int) Math.round(options.count().get() * options.multiplier().get());
            String text = options.format().get() == Format.VERBOSE
                ? options.label().get() + ": " + scaled
                : options.label().get() + " " + scaled;
            int alpha = Math.clamp(Math.round(options.opacity().get() * 255.0f), 0, 255);
            int argb = (alpha << 24) | (options.color().get() & 0xFFFFFF);
            graphics.pose().pushMatrix();
            graphics.pose().translate(widget.getX(), widget.getY()).scale(scale, scale);
            graphics.text(Minecraft.getInstance().font, text, 0, 0, argb, options.shadow().get());
            graphics.pose().popMatrix();
        });
    }
}
