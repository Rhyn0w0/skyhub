package example;

import dev.uniconfig.api.SettingAccess;
import dev.uniconfig.api.SettingEntry;
import dev.uniconfig.api.SettingType;
import dev.uniconfig.runtime.AdapterContext;
import dev.uniconfig.runtime.ModAdapter;

/** A session-only example. Real adapters should delegate to their target mod's getter, setter and save hook. */
public final class ExampleAdapter implements ModAdapter {
    private boolean enabled;

    @Override public String name() { return "Example"; }
    @Override public int priority() { return 40; }

    @Override
    public void collect(AdapterContext context) {
        String modId = "skyhub_adapter_example";
        context.addSetting(SettingEntry.builder()
            .id(modId + ":enabled")
            .modId(modId)
            .modName("Example")
            .category("General")
            .name("Example session toggle")
            .type(SettingType.BOOLEAN)
            .access(new SettingAccess() {
                @Override public Object get() { return enabled; }
                @Override public boolean set(Object value) {
                    if (!(value instanceof Boolean flag)) return false;
                    enabled = flag;
                    return true;
                }
                @Override public Object defaultValue() { return false; }
            }).build());
        context.markHealthy(modId, name(), "External adapter loaded");
    }
}
