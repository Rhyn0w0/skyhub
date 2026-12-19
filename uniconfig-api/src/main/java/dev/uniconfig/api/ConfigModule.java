package dev.uniconfig.api;

import java.util.List;
import java.util.Objects;

/**
 * Cohesive module grouping related {@link SettingEntry} items with an optional primary
 * enable toggle and any linked {@link HudWidget} elements.
 */
public final class ConfigModule {
    private final String id;
    private final String title;
    private final String description;
    private final String modId;
    private final String modName;
    private final String modulePath;
    private final SettingEntry primaryToggle;
    private final List<SettingEntry> settings;
    private final List<HudWidget> hudWidgets;

    private ConfigModule(Builder b) {
        this.id = Objects.requireNonNull(b.id, "id");
        this.title = Objects.requireNonNull(b.title, "title");
        this.description = b.description != null ? b.description : "";
        this.modId = b.modId != null ? b.modId : "";
        this.modName = b.modName != null ? b.modName : "";
        this.modulePath = b.modulePath != null ? b.modulePath : "";
        this.primaryToggle = b.primaryToggle;
        this.settings = b.settings != null ? List.copyOf(b.settings) : List.of();
        this.hudWidgets = b.hudWidgets != null ? List.copyOf(b.hudWidgets) : List.of();
    }

    public String id() { return id; }
    public String title() { return title; }
    public String description() { return description; }
    public String modId() { return modId; }
    public String modName() { return modName; }
    public String modulePath() { return modulePath; }
    public SettingEntry primaryToggle() { return primaryToggle; }
    public List<SettingEntry> settings() { return settings; }
    public List<HudWidget> hudWidgets() { return hudWidgets; }

    public boolean hasHud() {
        return !hudWidgets.isEmpty();
    }

    public HudWidget primaryHud() {
        return hudWidgets.isEmpty() ? null : hudWidgets.getFirst();
    }

    public boolean hasPrimaryToggle() {
        return primaryToggle != null && primaryToggle.type() == SettingType.BOOLEAN;
    }

    public boolean isEnabled() {
        return hasPrimaryToggle() && primaryToggle.getBooleanValue();
    }

    public boolean toggleEnabled() {
        return hasPrimaryToggle() && primaryToggle.toggle();
    }

    public int settingCount() {
        return settings.size();
    }

    public boolean isCrossMod() {
        if (settings.size() <= 1) return false;
        String first = settings.getFirst().modId();
        for (int i = 1; i < settings.size(); i++) {
            if (!first.equals(settings.get(i).modId())) {
                return true;
            }
        }
        return false;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private String id;
        private String title;
        private String description = "";
        private String modId = "";
        private String modName = "";
        private String modulePath = "";
        private SettingEntry primaryToggle;
        private List<SettingEntry> settings = List.of();
        private List<HudWidget> hudWidgets = List.of();

        public Builder id(String id) { this.id = id; return this; }
        public Builder title(String title) { this.title = title; return this; }
        public Builder description(String description) { this.description = description; return this; }
        public Builder modId(String modId) { this.modId = modId; return this; }
        public Builder modName(String modName) { this.modName = modName; return this; }
        public Builder modulePath(String modulePath) { this.modulePath = modulePath; return this; }
        public Builder primaryToggle(SettingEntry primaryToggle) { this.primaryToggle = primaryToggle; return this; }
        public Builder settings(List<SettingEntry> settings) { this.settings = settings; return this; }
        public Builder hudWidgets(List<HudWidget> hudWidgets) { this.hudWidgets = hudWidgets; return this; }

        public ConfigModule build() {
            return new ConfigModule(this);
        }
    }
}
