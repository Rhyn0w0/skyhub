package dev.skyhub.ui;

import com.mojang.blaze3d.Blaze3D;
import dev.skyhub.SkyHubClient;
import dev.skyhub.config.CustomMenuManager;
import dev.skyhub.config.SkyHubConfig;
import dev.skyhub.registry.SkyHubRegistry;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;

import java.net.URI;
import java.util.List;

public final class SkyHubSettingsScreen extends Screen {
    private static final String SOURCE_URL = "https://github.com/Rhyn0w0/skyhub";
    private static final String ISSUES_URL = "https://github.com/Rhyn0w0/skyhub/issues";
    private static final String MODRINTH_URL = "https://modrinth.com/mod/skyhub";

    private static final int FULL_WIDTH = 308;
    private static final int HALF_WIDTH = 150;
    private static final int GAP = 8;
    private static final int BUTTON_HEIGHT = 20;
    private static final int ROW_STEP = 24;

    private final Screen parent;
    private final String modVersion;

    private int startY;

    public SkyHubSettingsScreen(Screen parent) {
        super(Component.literal("SkyHub"));
        this.parent = parent;
        this.modVersion = FabricLoader.getInstance()
            .getModContainer(SkyHubClient.MOD_ID)
            .map(c -> c.getMetadata().getVersion().getFriendlyString())
            .orElse("0.1.0");
    }

    @Override
    protected void init() {
        CustomMenuManager.getInstance().ensureInitialized();
        SkyHubRegistry.INSTANCE.ensureInitialized();

        int left = (width - FULL_WIDTH) / 2;
        int right = left + HALF_WIDTH + GAP;
        startY = (height - 6 * ROW_STEP) / 2 + 12;

        SkyHubConfig cfg = SkyHubConfig.get();

        addRenderableWidget(Button.builder(
            Component.translatable("skyhub.settings.open_hub"),
            btn -> minecraft.gui.setScreen(parent instanceof SkyHubScreen ? parent : new SkyHubScreen(this))
        ).bounds(left, startY, HALF_WIDTH, BUTTON_HEIGHT).build());

        addRenderableWidget(Button.builder(
            Component.translatable("skyhub.settings.open_hud"),
            btn -> minecraft.gui.setScreen(new UnifiedHudCanvasScreen(this))
        ).bounds(right, startY, HALF_WIDTH, BUTTON_HEIGHT).build());

        int y1 = startY + ROW_STEP + 6;
        var layout = addRenderableWidget(Button.builder(
            menuLayoutLabel(cfg),
            btn -> {
                cycleMenuLayout(cfg);
                SkyHubConfig.save();
                btn.setMessage(menuLayoutLabel(cfg));
            }
        ).bounds(left, y1, HALF_WIDTH, BUTTON_HEIGHT).build());

        layout.active = cfg.hasCustomMenu() || !CustomMenuManager.getInstance().menus().isEmpty();
        addRenderableWidget(Button.builder(
            Component.translatable("skyhub.settings.skyhub_mods"),
            btn -> minecraft.gui.setScreen(new SkyHubModsScreen(this))
        ).bounds(right, y1, HALF_WIDTH, BUTTON_HEIGHT).build());

        int y2 = y1 + ROW_STEP;
        addRenderableWidget(Button.builder(
            hudSnapLabel(cfg),
            btn -> {
                cfg.setHudSnappingDefault(!cfg.hudSnappingDefault());
                SkyHubConfig.save();
                btn.setMessage(hudSnapLabel(cfg));
            }
        ).bounds(left, y2, HALF_WIDTH, BUTTON_HEIGHT).build());

        addRenderableWidget(Button.builder(
            Component.translatable("skyhub.settings.open_menus_folder"),
            btn -> {
                CustomMenuManager.getInstance().reload();
                Blaze3D.openPath(CustomMenuManager.menusDir());
            }
        ).bounds(right, y2, HALF_WIDTH, BUTTON_HEIGHT).build());

        int y3 = y2 + ROW_STEP + 6;
        addRenderableWidget(Button.builder(
            Component.translatable("skyhub.settings.report_bugs"),
            btn -> ConfirmLinkScreen.confirmLinkNow(this, URI.create(ISSUES_URL), true)
        ).bounds(left, y3, 100, BUTTON_HEIGHT).build());

        addRenderableWidget(Button.builder(
            Component.translatable("skyhub.settings.source"),
            btn -> ConfirmLinkScreen.confirmLinkNow(this, URI.create(SOURCE_URL), true)
        ).bounds(left + 104, y3, 100, BUTTON_HEIGHT).build());

        addRenderableWidget(Button.builder(
            Component.translatable("skyhub.settings.modrinth"),
            btn -> ConfirmLinkScreen.confirmLinkNow(this, URI.create(MODRINTH_URL), true)
        ).bounds(left + 208, y3, 100, BUTTON_HEIGHT).build());

        int doneY = y3 + ROW_STEP + 6;
        addRenderableWidget(Button.builder(
            CommonComponents.GUI_DONE,
            btn -> onClose()
        ).bounds(left, doneY, FULL_WIDTH, BUTTON_HEIGHT).build());
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g, int mouseX, int mouseY, float partialTick) {
        super.extractBackground(g, mouseX, mouseY, partialTick);
        int x = (width - FULL_WIDTH) / 2;
        g.fill(0, 0, width, height, SkyHubTheme.BACKDROP);
        SkyHubTheme.drawFrame(g, x - 6, startY - 40, FULL_WIDTH + 12, 182);
        SkyHubTheme.drawIcon(g, x + 3, startY - 32, 24);
        g.text(font, "SkyHub", x + 34, startY - 29, SkyHubTheme.TEXT_PRIMARY, true);
        g.text(font, "Preferences", x + 34, startY - 17, SkyHubTheme.ACCENT_CYAN, false);
        g.text(font, modVersion, x + FULL_WIDTH - 4 - font.width(modVersion), startY - 23, SkyHubTheme.TEXT_MUTED, false);
        g.horizontalLine(x, x + FULL_WIDTH - 1, startY + 24, SkyHubTheme.BORDER_SUBTLE);
        g.horizontalLine(x, x + FULL_WIDTH - 1, startY + 78, SkyHubTheme.BORDER_SUBTLE);
    }

    private static void cycleMenuLayout(SkyHubConfig cfg) {
        List<CustomMenuManager.LoadedMenu> customMenus = CustomMenuManager.getInstance().menus();
        if (customMenus.isEmpty()) {
            cfg.setCustomMenuFile("");
            return;
        }

        if (!cfg.hasCustomMenu()) {
            cfg.setCustomMenuFile(customMenus.getFirst().fileName());
            return;
        }

        String cur = cfg.customMenuFile();
        for (int i = 0; i < customMenus.size(); i++) {
            if (customMenus.get(i).fileName().equalsIgnoreCase(cur)) {
                if (i + 1 < customMenus.size()) {
                    cfg.setCustomMenuFile(customMenus.get(i + 1).fileName());
                } else {
                    cfg.setCustomMenuFile("");
                }
                return;
            }
        }
        cfg.setCustomMenuFile("");
    }

    private static Component menuLayoutLabel(SkyHubConfig cfg) {
        if (cfg.hasCustomMenu()) {
            CustomMenuManager.LoadedMenu m = CustomMenuManager.getInstance().findByFileName(cfg.customMenuFile());
            if (m != null) {
                String name = m.displayName();
                if (name.length() > 14) name = name.substring(0, 13) + "\u2026";
                return Component.literal("Menu: " + name);
            }
        }
        return Component.literal("Menu: Default");
    }

    private static Component hudSnapLabel(SkyHubConfig cfg) {
        return Component.literal("HUD Snap: " + (cfg.hudSnappingDefault() ? "ON" : "OFF"));
    }

    @Override
    public void onClose() {
        SkyHubConfig.save();
        minecraft.gui.setScreen(parent);
    }
}
