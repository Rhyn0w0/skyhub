package dev.skyhub;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.suggestion.Suggestions;
import com.mojang.brigadier.suggestion.SuggestionsBuilder;
import dev.skyhub.adapter.fallback.FallbackModMenuAdapter;
import dev.skyhub.adapter.framework.MeowddingOverlayAdapter;
import dev.skyhub.adapter.framework.MidnightLibAdapter;
import dev.skyhub.adapter.framework.ResourcefulConfigAdapter;
import dev.skyhub.adapter.mod.OdinAdapter;
import dev.skyhub.adapter.mod.SboAdapter;
import dev.skyhub.adapter.mod.SkyHanniAdapter;
import dev.skyhub.adapter.mod.SkyblockerAdapter;
import dev.skyhub.adapter.mod.StellaAdapter;
import dev.skyhub.config.CustomMenuLayout;
import dev.skyhub.config.CustomMenuManager;
import dev.skyhub.config.ModuleCommand;
import dev.skyhub.config.SkyHubConfig;
import dev.skyhub.debug.MenuTreeDumper;
import dev.skyhub.model.SettingEntry;
import dev.skyhub.registry.UnifiedRegistry;
import dev.skyhub.ui.SkyHubModsScreen;
import dev.skyhub.ui.SkyHubScreen;
import dev.skyhub.ui.SkyHubSettingsScreen;
import dev.skyhub.ui.UnifiedHudCanvasScreen;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.command.v2.ClientCommands;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * SkyHub client entrypoint for SkyBlock Enhanced 5.4.9–5.4.15+ (Minecraft 26.2 / Fabric).
 */
public final class SkyHubClient implements ClientModInitializer {
    public static final String MOD_ID = "skyhub";
    public static final Logger LOGGER = LoggerFactory.getLogger("SkyHub");

    private static KeyMapping openHubKey;
    private static KeyMapping openHudKey;
    private static boolean autoDumpPending = Boolean.getBoolean("skyhub.dumpTree");
    private static final boolean AUTO_DUMP_AND_EXIT = Boolean.getBoolean("skyhub.dumpTreeAndExit");

    @Override
    public void onInitializeClient() {
        SkyHubConfig.load();
        CustomMenuManager.getInstance().reload();
        registerAdapters();
        registerKeyMappings();
        registerCommands();

        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (autoDumpPending && client.gui.screen() != null) {
                autoDumpPending = false;
                try {
                    CustomMenuManager.getInstance().reload();
                    UnifiedRegistry.getInstance().refresh();
                    MenuTreeDumper.DumpResult res = MenuTreeDumper.dumpLive(MenuTreeDumper.defaultOutputDir());
                    LOGGER.info("[SkyHub] Auto-dump complete: {} ({} settings, {} Other, {} duplicates)",
                        res.textFile(), res.totalSettings(), res.totalOtherBucketSettings(), res.duplicateTitleGroups());
                } catch (Throwable t) {
                    LOGGER.error("[SkyHub] Auto-dump failed", t);
                }
                if (AUTO_DUMP_AND_EXIT) {
                    client.stop();
                }
                return;
            }
            if (client.gui.screen() != null) return;
            while (openHubKey.consumeClick()) {
                client.gui.setScreen(new SkyHubScreen(null));
            }
            while (openHudKey.consumeClick()) {
                client.gui.setScreen(new UnifiedHudCanvasScreen(null));
            }
        });

        LOGGER.info("[SkyHub] Initialized for Minecraft 26.2. Press '\\' or run /skyhub to open.");
    }

    private void registerAdapters() {
        UnifiedRegistry registry = UnifiedRegistry.getInstance();
        registry.clearAdapters();

        // Tier-2: Mod-specific adapters (custom registries & HUD positions)
        registry.registerAdapter(new SkyHanniAdapter());
        registry.registerAdapter(new SkyblockerAdapter());
        registry.registerAdapter(new OdinAdapter());
        registry.registerAdapter(new StellaAdapter());
        registry.registerAdapter(new SboAdapter());

        // Tier-1: Framework adapters (cover multiple mods in one pass)
        registry.registerAdapter(new MeowddingOverlayAdapter());
        registry.registerAdapter(new ResourcefulConfigAdapter());
        registry.registerAdapter(new MidnightLibAdapter());

        // Tier-3: Universal fallback (ModMenu & native command openers)
        registry.registerAdapter(new FallbackModMenuAdapter());
    }

    private void registerKeyMappings() {
        KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MOD_ID, "main"));
        openHubKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
            "key.skyhub.open_hub",
            GLFW.GLFW_KEY_BACKSLASH,
            category
        ));
        openHudKey = KeyMappingHelper.registerKeyMapping(new KeyMapping(
            "key.skyhub.open_hud",
            GLFW.GLFW_KEY_RIGHT_BRACKET,
            category
        ));
    }

    private void registerCommands() {
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) -> {
            var root = ClientCommands.literal("skyhub")
                .executes(ctx -> {
                    Minecraft mc = Minecraft.getInstance();
                    mc.execute(() -> mc.gui.setScreen(new SkyHubScreen(null)));
                    return 1;
                })
                .then(ClientCommands.literal("config").executes(ctx -> {
                    Minecraft mc = Minecraft.getInstance();
                    mc.execute(() -> mc.gui.setScreen(new SkyHubScreen(null)));
                    return 1;
                }))
                .then(ClientCommands.literal("hud").executes(ctx -> {
                    Minecraft mc = Minecraft.getInstance();
                    mc.execute(() -> mc.gui.setScreen(new UnifiedHudCanvasScreen(null)));
                    return 1;
                }))
                .then(ClientCommands.literal("settings").executes(ctx -> {
                    Minecraft mc = Minecraft.getInstance();
                    mc.execute(() -> mc.gui.setScreen(new SkyHubSettingsScreen(null)));
                    return 1;
                }))
                .then(ClientCommands.literal("mods").executes(ctx -> {
                    Minecraft mc = Minecraft.getInstance();
                    mc.execute(() -> mc.gui.setScreen(new SkyHubModsScreen(null)));
                    return 1;
                }))
                .then(ClientCommands.literal("module")
                    .executes(ctx -> executeModuleCommand(ctx.getSource(), ""))
                    .then(ClientCommands.argument("args", StringArgumentType.greedyString())
                        .suggests((ctx, builder) -> suggestModuleArgs(builder))
                        .executes(ctx -> executeModuleCommand(
                            ctx.getSource(),
                            StringArgumentType.getString(ctx, "args")
                        ))))
                .then(ClientCommands.literal("reload").executes(ctx -> {
                    CustomMenuManager.getInstance().reload();
                    UnifiedRegistry.getInstance().refresh();
                    int settings = UnifiedRegistry.getInstance().settings().size();
                    int huds = UnifiedRegistry.getInstance().hudWidgets().size();
                    int mods = UnifiedRegistry.getInstance().mods().size();
                    int menus = CustomMenuManager.getInstance().menus().size();
                    ctx.getSource().sendFeedback(Component.literal(
                        "\u00A7b[SkyHub]\u00A7r Reloaded " + settings + " settings, " + huds + " HUDs across " + mods + " mods (" + menus + " custom menus)."
                    ));
                    return 1;
                }))
                .then(ClientCommands.literal("dump").executes(ctx -> executeDumpCommand(ctx.getSource())))
                .then(ClientCommands.literal("debug")
                    .then(ClientCommands.literal("dump").executes(ctx -> executeDumpCommand(ctx.getSource()))));

            var node = dispatcher.register(root);
            dispatcher.register(ClientCommands.literal("shhub").redirect(node));
        });
    }

    private int executeDumpCommand(net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource source) {
        try {
            CustomMenuManager.getInstance().reload();
            UnifiedRegistry.getInstance().refresh();
            MenuTreeDumper.DumpResult res = MenuTreeDumper.dumpLive(MenuTreeDumper.defaultOutputDir());
            source.sendFeedback(Component.literal(
                "\u00A7b[SkyHub]\u00A7r Dumped menu tree (" + res.totalSettings() + " settings, "
                    + res.totalMods() + " mods, " + res.totalOtherBucketSettings() + " in Other, "
                    + res.duplicateTitleGroups() + " duplicate title groups) to \u00A7e" + res.textFile()
            ));
            return 1;
        } catch (Throwable t) {
            LOGGER.error("[SkyHub] Failed to dump menu tree", t);
            source.sendFeedback(Component.literal("\u00A7c[SkyHub]\u00A7r Dump failed: " + t.getMessage()));
            return 0;
        }
    }

    private int executeModuleCommand(
        net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource source,
        String rawArgs
    ) {
        ModuleCommand.Parsed parsed = ModuleCommand.parse(rawArgs);
        SkyHubConfig cfg = SkyHubConfig.get();

        switch (parsed.action()) {
            case INVALID -> {
                source.sendFeedback(Component.literal("\u00A7c[SkyHub]\u00A7r " + parsed.error()));
                return 0;
            }
            case LIST -> {
                List<SkyHubConfig.ModuleOverride> list = cfg.moduleOverrides();
                if (list.isEmpty()) {
                    source.sendFeedback(Component.literal(
                        "\u00A7b[SkyHub]\u00A7r No module overrides set. Usage: \u00A7e/skyhub module <path> <section> [subsection]\u00A7r, \u00A7ehide <path>\u00A7r, \u00A7eremove <path>\u00A7r, \u00A7ereset\u00A7r"
                    ));
                } else {
                    source.sendFeedback(Component.literal(
                        "\u00A7b[SkyHub]\u00A7r Module overrides (" + list.size() + "):"
                    ));
                    for (SkyHubConfig.ModuleOverride ov : list) {
                        source.sendFeedback(Component.literal(
                            "  \u00A7e" + ov.path() + "\u00A7r \u2192 \u00A7a" + ov.targetDisplay()
                        ));
                    }
                }
                return 1;
            }
            case RESET -> {
                int removed = cfg.clearModuleOverrides();
                SkyHubConfig.save();
                source.sendFeedback(Component.literal(
                    "\u00A7b[SkyHub]\u00A7r Cleared " + removed + " module override" + (removed == 1 ? "" : "s") + "."
                ));
                return 1;
            }
            case REMOVE -> {
                boolean removed = cfg.removeModuleOverride(parsed.path());
                if (removed) {
                    SkyHubConfig.save();
                    source.sendFeedback(Component.literal(
                        "\u00A7b[SkyHub]\u00A7r Removed override for \u00A7e" + parsed.path() + "\u00A7r."
                    ));
                    return 1;
                }
                source.sendFeedback(Component.literal(
                    "\u00A7c[SkyHub]\u00A7r No module override found for \u00A7e" + parsed.path() + "\u00A7r."
                ));
                return 0;
            }
            case HIDE -> {
                UnifiedRegistry.getInstance().ensureInitialized();
                cfg.hideModuleOverride(parsed.path());
                SkyHubConfig.save();
                int matched = countMatchingSettings(parsed.path());
                source.sendFeedback(Component.literal(
                    "\u00A7b[SkyHub]\u00A7r Hidden \u00A7e" + parsed.path() + "\u00A7r (" + matched + " settings matched)."
                ));
                return 1;
            }
            case PLACE -> {
                UnifiedRegistry.getInstance().ensureInitialized();
                cfg.setModuleOverride(parsed.path(), parsed.section(), parsed.subsections());
                String modId = ModuleCommand.extractModId(parsed.path());
                boolean autoEnabled = false;
                if (modId != null && UnifiedRegistry.getInstance().mod(modId) != null && !cfg.isModEnabled(modId)) {
                    cfg.setModEnabled(modId, true);
                    autoEnabled = true;
                }
                SkyHubConfig.save();

                int matched = countMatchingSettings(parsed.path());
                String suffix = autoEnabled ? " (enabled mod '" + modId + "')" : "";
                if (matched > 0) {
                    source.sendFeedback(Component.literal(
                        "\u00A7b[SkyHub]\u00A7r Moved \u00A7e" + parsed.path() + "\u00A7r \u2192 \u00A7a"
                            + parsed.targetDisplay() + "\u00A7r (" + matched + " settings matched)" + suffix
                    ));
                } else {
                    source.sendFeedback(Component.literal(
                        "\u00A7b[SkyHub]\u00A7r Saved \u00A7e" + parsed.path() + "\u00A7r \u2192 \u00A7a"
                            + parsed.targetDisplay() + "\u00A7r \u00A77(0 currently loaded settings matched)" + suffix
                    ));
                }
                return 1;
            }
        }
        return 0;
    }

    private static int countMatchingSettings(String path) {
        int count = 0;
        for (SettingEntry entry : UnifiedRegistry.getInstance().settings()) {
            if (CustomMenuManager.matchPathSpecificity(path, entry) > 0) {
                count++;
            }
        }
        return count;
    }

    private static CompletableFuture<Suggestions> suggestModuleArgs(SuggestionsBuilder builder) {
        String remaining = builder.getRemaining();
        List<ModuleCommand.Token> tokens = ModuleCommand.tokenize(remaining);
        boolean trailingSpace = !remaining.isEmpty() && Character.isWhitespace(remaining.charAt(remaining.length() - 1));
        int activeIdx = trailingSpace ? tokens.size() : Math.max(0, tokens.size() - 1);
        int tokenStart = trailingSpace ? remaining.length() : (tokens.isEmpty() ? 0 : tokens.getLast().startOffset());
        String prefix = trailingSpace ? "" : (tokens.isEmpty() ? "" : tokens.getLast().value());
        String prefixLower = prefix.toLowerCase(Locale.ROOT);

        SuggestionsBuilder sub = builder.createOffset(builder.getStart() + tokenStart);
        UnifiedRegistry.getInstance().ensureInitialized();
        SkyHubConfig cfg = SkyHubConfig.get();

        if (activeIdx == 0) {
            for (String cmd : List.of("list", "hide", "remove", "reset")) {
                if (cmd.startsWith(prefixLower)) {
                    sub.suggest(cmd);
                }
            }
            for (String candidate : collectKnownModulePathSuggestions()) {
                if (candidate.toLowerCase(Locale.ROOT).startsWith(prefixLower)) {
                    sub.suggest(candidate);
                }
            }
            return sub.buildFuture();
        }

        String firstLower = tokens.getFirst().value().toLowerCase(Locale.ROOT);
        if (activeIdx == 1 && (firstLower.equals("remove") || firstLower.equals("rm") || firstLower.equals("delete"))) {
            for (SkyHubConfig.ModuleOverride ov : cfg.moduleOverrides()) {
                if (ov.path().toLowerCase(Locale.ROOT).startsWith(prefixLower)) {
                    sub.suggest(ov.path());
                }
            }
            return sub.buildFuture();
        }
        if (activeIdx == 1 && firstLower.equals("hide")) {
            for (String candidate : collectKnownModulePathSuggestions()) {
                if (candidate.toLowerCase(Locale.ROOT).startsWith(prefixLower)) {
                    sub.suggest(candidate);
                }
            }
            return sub.buildFuture();
        }

        CustomMenuLayout base = cfg.hasCustomMenu()
            ? java.util.Optional.ofNullable(CustomMenuManager.getInstance().findByFileName(cfg.customMenuFile()))
                .map(CustomMenuManager.LoadedMenu::layout)
                .orElseGet(CustomMenuManager::defaultLayout)
            : CustomMenuManager.defaultLayout();
        CustomMenuLayout activeLayout = CustomMenuManager.applyOverrides(base, cfg.moduleOverrides());

        if (activeIdx == 1) {
            for (CustomMenuLayout.ExplicitSection sec : activeLayout.explicitSections) {
                if (sec.devOnly && !CustomMenuManager.isDebugLaunch()) continue;
                String tok = ModuleCommand.toHyphenToken(sec.title);
                if (tok.toLowerCase(Locale.ROOT).startsWith(prefixLower)) {
                    sub.suggest(tok);
                }
            }
            return sub.buildFuture();
        }

        if (activeIdx == 2 && tokens.size() >= 2) {
            String secArg = ModuleCommand.formatUnquotedLabel(tokens.get(1).value());
            CustomMenuLayout.ExplicitSection sec = CustomMenuManager.findTopSection(activeLayout.explicitSections, secArg);
            if (sec != null && sec.items != null) {
                for (CustomMenuLayout.ExplicitItem item : sec.items) {
                    if (item instanceof CustomMenuLayout.SubsectionRef subRef) {
                        String tok = ModuleCommand.toHyphenToken(subRef.section().title);
                        if (tok.toLowerCase(Locale.ROOT).startsWith(prefixLower)) {
                            sub.suggest(tok);
                        }
                    }
                }
            }
        }
        return sub.buildFuture();
    }

    private static Set<String> collectKnownModulePathSuggestions() {
        Set<String> out = new LinkedHashSet<>();
        for (SettingEntry s : UnifiedRegistry.getInstance().settings()) {
            String mp = s.modulePath();
            if (mp == null || mp.isBlank()) continue;
            out.add(mp);
            out.add(mp + ".*");
            int firstDot = mp.indexOf('.');
            if (firstDot > 0) {
                int secondDot = mp.indexOf('.', firstDot + 1);
                if (secondDot > 0) {
                    String catPath = mp.substring(0, secondDot);
                    out.add(catPath + ".*");
                }
            }
        }
        return out;
    }
}
