package dev.skyhub.model;

import java.util.Locale;
import java.util.Set;

/**
 * Unified Hypixel SkyBlock feature categories for grouping settings by type
 * (Mod Settings, Dungeons, Mining, Farming, Fishing, Slayers, etc.) across all installed mods.
 */
public enum FeatureCategory {
    MOD_SETTINGS("Mod Settings", 0xFF94A3B8),
    DUNGEONS("Dungeons", 0xFFA855F7),
    MINING("Mining", 0xFF06B6D4),
    FARMING("Farming & Garden", 0xFF22C55E),
    FISHING("Fishing", 0xFF3B82F6),
    SLAYERS("Slayers", 0xFFEF4444),
    CRIMSON_ISLE("Crimson Isle", 0xFFF97316),
    THE_END("The End", 0xFFD946EF),
    FORAGING("Foraging & Hunting", 0xFF10B981),
    COMBAT("Combat & Events", 0xFFF43F5E),
    ECONOMY("Economy & Bazaar", 0xFFF59E0B),
    INVENTORY("Inventory & Items", 0xFFEAB308),
    CHAT("Chat & Party", 0xFF6366F1),
    HUD("HUD & Visuals", 0xFF38BDF8),
    GENERAL("General & Misc", 0xFF64748B);

    private static final Set<String> MOD_SETTING_CATEGORIES = Set.of(
        "about", "debug", "dev", "developer", "config", "updates", "updater", "repository", "repo"
    );

    private final String displayName;
    private final int accentColor;

    FeatureCategory(String displayName, int accentColor) {
        this.displayName = displayName;
        this.accentColor = accentColor;
    }

    public String displayName() {
        return displayName;
    }

    public int accentColor() {
        return accentColor;
    }

    /**
     * Classifies any normalized SettingEntry into a unified SkyBlock feature type
     * using token-based matching and a staged pipeline:
     * <ol>
     *   <li>Mod-management settings (updates, debug, repo, backups, PackCore)</li>
     *   <li>Single-domain mod hints (Feesh, BtrBz, CustomScoreboard, etc.)</li>
     *   <li>Authoritative native top-level category (with narrow cross-domain overrides)</li>
     *   <li>Subcategory, then name domain keywords (disambiguators -> Slayers -> Dungeons -> ...)</li>
     * </ol>
     */
    public static FeatureCategory classify(SettingEntry entry) {
        if (entry == null) return GENERAL;

        String modId = entry.modId().toLowerCase(Locale.ROOT);
        String normCat = normalizeForMatch(entry.category());
        String normSub = normalizeForMatch(entry.subcategory());
        String normName = normalizeForMatch(entry.name());
        String normPrimary = combineNormalized(normCat, normSub);
        String normSubName = combineNormalized(normSub, normName);
        String normFull = combineNormalized(normPrimary, normName);

        // Stage 0: Meta / mod-management settings always go to Mod Settings
        if (isModSetting(modId, normCat, normPrimary, normFull)) {
            return MOD_SETTINGS;
        }

        // Stage 1: Single-domain mod hints
        FeatureCategory fromMod = classifySingleDomainMod(modId);
        if (fromMod != null) {
            return fromMod;
        }

        // Stage 2: Authoritative native top-level category (with narrow Slayer override for The End)
        if ("odin".equals(modId) && "boss".equals(normCat.trim())) {
            return DUNGEONS;
        }
        FeatureCategory fromAuthoritativeCat = matchAuthoritativeCategory(normCat);
        if (fromAuthoritativeCat != null) {
            if (fromAuthoritativeCat == THE_END && hasExplicitSlayerEvidence(normSubName)) {
                return SLAYERS;
            }
            return fromAuthoritativeCat;
        }

        // Stage 2b: Overridable native top-level categories (Combat, Rift, Events, GUI/Render/UI)
        FeatureCategory fromOverridableCat = matchOverridableCategory(normCat, normSub, normSubName);
        if (fromOverridableCat != null) {
            return fromOverridableCat;
        }

        // Stage 3: Generic/multi-domain native categories (General, Misc, Helpers, Other Locations, Skyblock...)
        FeatureCategory fromSub = matchDomainKeywords(normSub, false);
        if (fromSub != null) {
            return fromSub;
        }

        FeatureCategory fromSubName = matchDomainKeywords(normSubName, false);
        if (fromSubName != null) {
            return fromSubName;
        }

        FeatureCategory fromFull = matchDomainKeywords(normFull, true);
        if (fromFull != null) {
            return fromFull;
        }

        return GENERAL;
    }

    /**
     * Classifies a HUD widget into a unified SkyBlock feature type for HUD Canvas filtering.
     */
    public static FeatureCategory classify(HudWidget widget) {
        if (widget == null) return HUD;

        String modId = widget.modId().toLowerCase(Locale.ROOT);
        FeatureCategory fromMod = classifySingleDomainMod(modId);
        if (fromMod != null) {
            return fromMod;
        }

        String normCat = normalizeForMatch(widget.category());
        String normName = normalizeForMatch(widget.name());

        FeatureCategory fromAuthCat = matchAuthoritativeCategory(normCat);
        if (fromAuthCat != null && fromAuthCat != GENERAL) {
            return fromAuthCat;
        }

        FeatureCategory fromName = matchDomainKeywords(combineNormalized(normCat, normName), false);
        if (fromName != null && fromName != GENERAL) {
            return fromName;
        }

        return HUD;
    }

    /**
     * Normalizes text into space-padded lowercase tokens:
     * splits camelCase and lowercase-to-digit runs ("Floor7" -> "floor 7"),
     * strips possessive "'s", and collapses all punctuation to single spaces.
     * The returned string always begins and ends with a single space (or is " " if empty),
     * enabling fast, exact word-boundary matching via {@link #containsKeyword(String, String)}.
     */
    public static String normalizeForMatch(String raw) {
        if (raw == null || raw.isBlank()) {
            return " ";
        }
        StringBuilder out = new StringBuilder(raw.length() + 4);
        out.append(' ');
        boolean prevSpace = true;
        int len = raw.length();

        for (int i = 0; i < len; i++) {
            char c = raw.charAt(i);
            // Strip Minecraft formatting codes (§x)
            if (c == '\u00A7' && i + 1 < len) {
                i++;
                continue;
            }
            // Strip possessive 's / ’s (e.g. "Melody's Harp" -> "melody harp", "Jacob's" -> "jacob")
            if ((c == '\'' || c == '\u2019') && i + 1 < len
                && (raw.charAt(i + 1) == 's' || raw.charAt(i + 1) == 'S')
                && (i + 2 >= len || !Character.isLetterOrDigit(raw.charAt(i + 2)))) {
                i++;
                continue;
            }
            if (Character.isLetterOrDigit(c)) {
                if (!prevSpace && i > 0) {
                    char prev = raw.charAt(i - 1);
                    int outLen = out.length();
                    boolean prevTokenHasTwoLetters = outLen >= 2
                        && Character.isLetter(out.charAt(outLen - 1))
                        && Character.isLetter(out.charAt(outLen - 2));
                    if ((Character.isLowerCase(prev) && Character.isUpperCase(c))
                        || (Character.isLetter(prev) && prevTokenHasTwoLetters && Character.isDigit(c))
                        || (Character.isDigit(prev) && Character.isUpperCase(c))) {
                        out.append(' ');
                    }
                }
                out.append(Character.toLowerCase(c));
                prevSpace = false;
            } else if (!prevSpace) {
                out.append(' ');
                prevSpace = true;
            }
        }
        if (!prevSpace) {
            out.append(' ');
        }
        return out.toString();
    }

    /**
     * Checks whether a normalized space-padded string contains the given keyword or phrase
     * on exact word boundaries.
     */
    public static boolean containsKeyword(String normalizedPadded, String rawKeyword) {
        if (normalizedPadded == null || rawKeyword == null || rawKeyword.isBlank()) {
            return false;
        }
        String normKw = normalizeForMatch(rawKeyword);
        return normKw.length() > 2 && normalizedPadded.contains(normKw);
    }

    private static String combineNormalized(String a, String b) {
        if (a.length() <= 1) return b;
        if (b.length() <= 1) return a;
        return a + b.substring(1);
    }

    private static boolean hasAny(String normalizedPadded, String... tokens) {
        for (String t : tokens) {
            if (normalizedPadded.contains(" " + t + " ")) {
                return true;
            }
        }
        return false;
    }

    private static FeatureCategory classifySingleDomainMod(String modId) {
        return switch (modId) {
            case "feesh" -> FISHING;
            case "btrbz", "marketguard", "scamscreener" -> ECONOMY;
            case "customscoreboard", "scaleme", "enhancedsoundcontrol" -> HUD;
            case "enhanced_chat", "better_hypixel_chat" -> CHAT;
            case "enhanced_storage", "inventorybuttons", "skyrecipes" -> INVENTORY;
            case "ping-offset-miner" -> MINING;
            case "modernwarpmenu" -> GENERAL;
            default -> null;
        };
    }

    private static boolean isModSetting(String modId, String normCat, String normPrimary, String normFull) {
        if ("packcore".equals(modId)) {
            return true;
        }
        String trimmedCat = normCat.trim();
        if (MOD_SETTING_CATEGORIES.contains(trimmedCat)) {
            return true;
        }
        return hasAny(normPrimary,
            "about", "update stream", "auto update", "updater", "changelog",
            "debug", "developer", "dev mode", "dev tools", "repo", "repository", "neu repo",
            "config backup", "backup", "backups", "telemetry", "analytics", "api key", "hypixel api",
            "modmenu", "packcore", "setup wizard", "crash", "logging", "migration", "compat"
        ) || hasAny(normFull,
            "update stream", "auto update", "check for updates", "update checker",
            "download updates", "notify updates", "debug mode", "dev mode", "developer mode",
            "repo branch", "repo user", "repo name", "auto update repo", "config backup",
            "api key", "config style", "mod version"
        );
    }

    /**
     * Authoritative native top-level categories that clearly identify a single gameplay domain.
     * Matching on the native category alone prevents subcategory/setting keywords (like "Blaze",
     * "Boss", "Puzzler", "Nether Wart", "Dragon") from being stolen by another domain.
     */
    private static FeatureCategory matchAuthoritativeCategory(String normCat) {
        if (normCat.length() <= 1) return null;

        if (hasAny(normCat, "slayer", "slayers")) return SLAYERS;
        if (hasAny(normCat, "kuudra", "crimson isle", "crimson", "nether")) return CRIMSON_ISLE;
        if (hasAny(normCat, "dungeon", "dungeons", "catacomb", "catacombs", "floor 7", "f7", "m7")) return DUNGEONS;
        if (hasAny(normCat, "mining", "dwarven", "dwarven mines", "crystal hollows", "glacite")) return MINING;
        if (hasAny(normCat, "garden", "farming")) return FARMING;
        if (hasAny(normCat, "fishing")) return FISHING;
        if (hasAny(normCat, "the end", "end", "end island")) return THE_END;
        if (hasAny(normCat, "foraging", "hunting", "galatea")) return FORAGING;
        if (hasAny(normCat, "economy", "bazaar", "auction", "auction house")) return ECONOMY;
        if (hasAny(normCat, "inventory", "items", "storage")) return INVENTORY;
        if (hasAny(normCat, "chat", "messages", "party")) return CHAT;
        if (hasAny(normCat, "quick navigation", "quick nav", "warps", "warp")) return GENERAL;

        return null;
    }

    /**
     * Overridable native categories that act as a default domain unless the subcategory/name
     * explicitly belongs to a more specific gameplay domain (e.g. Rift -> Vampire Slayer,
     * Combat -> Slayer / The End / Crimson Isle).
     */
    private static FeatureCategory matchOverridableCategory(String normCat, String normSub, String normSubName) {
        if (hasAny(normCat, "rift")) {
            if (hasAny(normSubName, "vampire", "riftstalker", "bloodfiend", "mania", "steak", "ichor", "twinclaw", "impel")) {
                return SLAYERS;
            }
            return COMBAT;
        }
        if (hasAny(normCat, "combat")) {
            if (hasExplicitSlayerEvidence(normSubName)) {
                return SLAYERS;
            }
            FeatureCategory specific = matchDomainKeywords(normSub, false);
            if (specific == null) {
                specific = matchDomainKeywords(normSubName, false);
            }
            if (specific != null && specific != HUD && specific != GENERAL) {
                return specific;
            }
            return COMBAT;
        }
        if (hasAny(normCat, "event", "events", "event notifications", "diana", "mythological")) {
            return COMBAT;
        }
        if (hasAny(normCat, "gui", "ui and visuals", "ui visuals", "render", "visuals", "hud")) {
            FeatureCategory subDomain = matchAuthoritativeCategory(normSub);
            if (subDomain != null && subDomain != GENERAL) {
                return subDomain;
            }
            return HUD;
        }
        return null;
    }

    private static boolean hasExplicitSlayerEvidence(String norm) {
        return hasAny(norm,
            "slayer", "slayers", "voidgloom", "yang glyph", "nukekubi", "hit phase",
            "inferno demonlord", "inferno demon", "attunement", "quazii", "typhoeus", "hellion",
            "riftstalker", "vampire", "bloodfiend", "twinclaw", "impel",
            "revenant", "tarantula", "sven", "maddox", "batphone", "eman"
        );
    }

    private static FeatureCategory matchDomainKeywords(String s, boolean allowFallbackHudAndGeneral) {
        if (s.length() <= 1) return null;

        // 1. Compound disambiguators (checked before single-word domain rules)
        if (hasAny(s, "blaze slayer", "inferno demonlord", "inferno demon", "enderman slayer",
            "vampire slayer", "slayer boss", "slayer mini", "slayer minis", "slayer beacon",
            "slayer tracker", "voidgloom beacon")) {
            return SLAYERS;
        }
        if (hasAny(s, "melody harp", "harp")) {
            return GENERAL;
        }
        if (hasAny(s, "melody terminal", "blaze puzzle", "higher or lower", "m7 dragon", "m7 dragons", "wither king")) {
            return DUNGEONS;
        }
        if (hasAny(s, "barn fishing", "barn fish", "carrot king", "worm fishing", "lava worm",
            "flaming worm", "pitchin koi", "coral fish")) {
            return FISHING;
        }
        if (hasAny(s, "nether wart")) {
            return FARMING;
        }
        if (hasAny(s, "hot potato", "reforge", "reforges", "reforge stone")) {
            return INVENTORY;
        }
        if (hasAny(s, "magma boss", "kuudra", "ashfang", "vanquisher", "barbarian duke", "mage outlaw", "bladesoul", "matriarch")) {
            return CRIMSON_ISLE;
        }
        if (hasAny(s, "puzzler", "pickaxe", "pickobulus", "ch join", "flowstate")) {
            return MINING;
        }
        if (hasAny(s, "endstone protector", "endstone golem", "ender dragon", "summoning eye", "summoning eyes")) {
            return THE_END;
        }
        if (hasAny(s, "trevor", "trapper", "pelt", "pelts")) {
            return FARMING;
        }
        if (hasAny(s, "damage indicator", "dark auction")) {
            return COMBAT;
        }
        if (hasAny(s, "hide piggy", "color month names", "movement speed")) {
            return HUD;
        }

        // 2. Slayers (checked before Dungeons so slayer mechanics never leak into Dungeons)
        if (hasAny(s, "slayer", "slayers", "revenant", "tarantula", "sven", "voidgloom",
            "riftstalker", "vampire", "bloodfiend", "eman", "yang glyph", "attunement",
            "quazii", "typhoeus", "hellion", "nukekubi", "hit phase", "twinclaw", "impel",
            "maddox", "batphone")) {
            return SLAYERS;
        }

        // 3. Dungeons (specific dungeon terms only; no bare "boss", "blaze", "puzzle", "melody", "wither")
        if (hasAny(s, "dungeon", "dungeons", "catacomb", "catacombs", "floor 7", "f7", "m7",
            "terminal", "terminals", "livid", "dungeon secret", "secrets", "secret waypoint", "secret aura",
            "dungeon puzzle", "tic tac", "tic tac toe", "spirit leap", "blood room", "spirit bear",
            "watcher", "simon says", "water board", "creeper beams", "boulder puzzle", "silverfish puzzle",
            "three weirdos", "weirdos", "ice fill", "ice path", "teleport maze", "croesus",
            "dungeon map", "score calc", "necron", "storm", "maxor", "goldor", "sadan", "scarf",
            "bonzo", "thorn", "wither door", "blood door", "kismet", "starred mob", "starred mobs",
            "shadow assassin", "fels", "king midas", "lost adventurer", "angry archaeologist",
            "frozen adventurer", "predev", "i4", "arrow align", "superboom", "stonk")) {
            return DUNGEONS;
        }

        // 4. Mining
        if (hasAny(s, "mining", "dwarven", "crystal hollow", "crystal hollows", "glacite", "powder",
            "mithril", "gemstone", "gemstones", "commission", "commissions", "drill", "drills",
            "mineshaft", "mineshafts", "corpse", "corpses", "nucleus", "metal detector",
            "wishing compass", "forge", "hotm", "heart of the mountain", "goblin", "titanium",
            "fossil", "fossils", "scatha", "divan", "corleone", "automaton", "fetchur",
            "umber", "tungsten", "skymall", "pristine")) {
            return MINING;
        }

        // 5. Farming & Garden
        if (hasAny(s, "garden", "farming", "crop", "crops", "pest", "pests", "jacob", "composter",
            "visitor", "visitors", "greenhouse", "plot", "plots", "farming fortune", "finnegan",
            "sprayonator", "vacuum", "fermento", "melon", "melons", "pumpkin", "wheat",
            "carrot", "carrots", "potato", "potatoes", "cocoa", "sugar cane", "cactus", "mushroom")) {
            return FARMING;
        }

        // 6. Fishing
        if (hasAny(s, "fishing", "sea creature", "sea creatures", "trophy fish", "trophy fishing",
            "bobber", "lava fish", "lava fishing", "chum", "jawbus", "thunder", "plhlegblast",
            "fishing rod", "rod", "shark", "hotspot", "hotspots", "backwater", "bayou", "feesh",
            "magmafish", "golden fish", "double hook", "lootshare", "reindrake", "yeti", "grim reaper")) {
            return FISHING;
        }

        // 7. Crimson Isle
        if (hasAny(s, "crimson", "crimson isle", "dojo", "mage faction", "barbarian faction",
            "volcano", "sulphur", "blazing", "heavy pearl", "mycelium", "red sand",
            "faction", "factions", "mana drain", "dropship")) {
            return CRIMSON_ISLE;
        }

        // 8. The End
        if (hasAny(s, "the end", "end island", "zealot", "zealots", "bruiser", "endstone",
            "ender node", "ender nodes", "end race", "void sepulture", "dragon nest", "enderman")) {
            return THE_END;
        }

        // 9. Foraging & Hunting
        if (hasAny(s, "foraging", "galatea", "hunting", "tree", "trees", "sweep", "lasso",
            "axe", "axes", "forest", "shard", "shards", "attribute", "attributes",
            "the park")) {
            return FORAGING;
        }

        // 10. Economy & Bazaar
        if (hasAny(s, "bazaar", "bz", "auction", "auctions", "ah", "economy", "price", "prices",
            "networth", "coins", "profit", "flip", "flipper", "purse", "bank", "bits", "market",
            "lowest bin", "lbin", "npc sell", "sack", "sacks", "trade", "scam", "scammer", "cookie")) {
            return ECONOMY;
        }

        // 11. Inventory & Items
        if (hasAny(s, "inventory", "storage", "backpack", "backpacks", "ender chest", "echest",
            "wardrobe", "slot", "slots", "tooltip", "tooltips", "item", "items", "pet", "pets",
            "armor", "equipment", "museum", "accessory", "accessories", "talisman", "talismans",
            "recipe", "recipes", "craft", "crafting", "anvil", "enchant", "enchanting", "enchantment",
            "experiment", "experiments", "superpair", "superpairs", "ultrasequencer", "chronomatron",
            "search bar", "lock slot", "slot lock")) {
            return INVENTORY;
        }

        // 12. Chat & Party
        if (hasAny(s, "chat", "party", "guild", "spam", "mention", "mentions", "message", "messages",
            "whisper", "coop", "compact chat", "auto gg", "pfinder", "party finder", "chat filter")) {
            return CHAT;
        }

        // 13. Combat & Events
        if (hasAny(s, "combat", "diana", "mythological", "burrow", "burrows", "inquisitor", "griffin",
            "damage", "bestiary", "rift", "spooky", "jerry", "hoppity", "chocolate", "bingo",
            "mayor", "carnival", "dark auction", "enigma", "mirrorverse", "montezuma", "motes",
            "effigy", "gaia", "minos", "chimera", "spade", "event", "events")) {
            return COMBAT;
        }

        // 14. Warps & Keybinds -> General (before HUD so warps reach general -> warps_nav)
        if (hasAny(s, "warp", "warps", "quick nav", "quick navigation", "keybind", "keybinds")) {
            return GENERAL;
        }

        // 15. HUD & Visuals (only strong visual/audio terms; misc/general stay in GENERAL)
        if (allowFallbackHudAndGeneral && hasAny(s, "hud", "gui", "ui", "visual", "visuals",
            "scoreboard", "overlay", "overlays", "tab", "tablist", "tab list", "action bar",
            "health bar", "mana bar", "boss bar", "render", "glow", "highlight", "outline",
            "sound", "sounds", "sfx", "volume", "fullbright", "gamma", "cape", "fog",
            "particle", "particles", "notification", "notifications", "toast")) {
            return HUD;
        }

        return null;
    }
}
