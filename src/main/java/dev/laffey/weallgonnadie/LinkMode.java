package dev.laffey.weallgonnadie;

import java.util.Locale;

/**
 * Supported health/death linking modes.
 */
public enum LinkMode {
    DEATH_LINK("death_link", "连坐死亡"),
    SHARED_HEALTH("shared_health", "共享血条");

    private final String id;
    private final String displayName;

    LinkMode(String id, String displayName) {
        this.id = id;
        this.displayName = displayName;
    }

    public String id() {
        return this.id;
    }

    public String displayName() {
        return this.displayName;
    }

    public static LinkMode fromId(String id) {
        if (id == null) {
            return null;
        }
        String normalized = id.trim().toLowerCase(Locale.ROOT);
        for (LinkMode mode : values()) {
            if (mode.id.equals(normalized)) {
                return mode;
            }
        }
        return null;
    }
}
