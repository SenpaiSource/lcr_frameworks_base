/*
 * Copyright (C) 2024-2026 Lunaris AOSP
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.android.internal.util.lunaris;

import android.content.ContentResolver;
import android.content.Context;
import android.os.UserHandle;
import android.provider.Settings;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

public final class LunarisBarSettings {
    public static final String KEY = "status_bar_lunaris_bar";
    public static final String ALTERNATIVE_MEDIA =
            "status_bar_dynamic_island_alternative_media";
    private static final int MAX_CONFIG_LENGTH = 131072;
    public static final String[] PROFILE_KEYS = {
            "mini_alignment", "mini_scale_alignment", "mini_scale", "offset_x", "offset_y",
            "expanded_mode", "expanded_width", "expanded_shape", "stacked_compact",
            "corner_radius", "custom_radius", "collapsed_opacity", "collapsed_border",
            "camera_width", "camera_height", "mini_fade"
    };
    private final JSONObject values;
    private volatile String cachedJson;
    private volatile int cachedHashCode;

    public LunarisBarSettings() {
        values = new JSONObject();
    }

    private LunarisBarSettings(JSONObject values) {
        this.values = values;
    }

    private static JSONObject copyJson(JSONObject source) throws JSONException {
        JSONObject copy = new JSONObject();
        Iterator<String> keys = source.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            copy.put(key, source.opt(key));
        }
        return copy;
    }

    public static LunarisBarSettings parse(String json) {
        if (json == null || json.length() > MAX_CONFIG_LENGTH) {
            return new LunarisBarSettings();
        }
        try {
            return new LunarisBarSettings(new JSONObject(json));
        } catch (JSONException e) {
            return new LunarisBarSettings();
        }
    }

    public static LunarisBarSettings read(ContentResolver resolver, int userId) {
        return parse(Settings.System.getStringForUser(resolver, KEY, userId));
    }

    public static LunarisBarSettings read(ContentResolver resolver) {
        return read(resolver, UserHandle.USER_CURRENT);
    }

    public static Map<String, Integer> systemDefaults() {
        Map<String, Integer> defaults = new LinkedHashMap<>();
        defaults.put("status_bar_show_dynamic_island", 0);
        for (String feature : new String[] {"unlock", "now_playing", "recent_apps", "weather",
                "weather_alerts", "calendar", "steps", "lyrics", "lockscreen",
                "disable_in_landscape"}) {
            defaults.put("status_bar_dynamic_island_" + feature, 0);
        }
        defaults.put("status_bar_dynamic_island_hide_notification_content_on_lockscreen", 1);
        for (String feature : new String[] {"battery", "bluetooth", "calls", "notifications",
                "ongoing_activities", "hotspot", "vpn", "ringer", "timer", "audio_recording",
                "media_controls", "screen_recording", "alarms", "flashlight", "stopwatch",
                "live_scores", "redesigned_media"}) {
            defaults.put("status_bar_dynamic_island_" + feature, 1);
        }
        defaults.put("status_bar_dynamic_island_width_scale", 100);
        defaults.put("status_bar_dynamic_island_height_scale", 100);
        defaults.put(ALTERNATIVE_MEDIA, 1);
        return Collections.unmodifiableMap(defaults);
    }

    public static boolean reset(ContentResolver resolver, int userId) {
        boolean success = true;
        for (Map.Entry<String, Integer> entry : systemDefaults().entrySet()) {
            success &= Settings.System.putIntForUser(resolver, entry.getKey(), entry.getValue(), userId);
        }
        success &= new LunarisBarSettings().write(resolver, userId);
        return success;
    }

    public boolean write(ContentResolver resolver, int userId) {
        String json = toString();
        return json.length() <= MAX_CONFIG_LENGTH
                && Settings.System.putStringForUser(resolver, KEY, json, userId);
    }

    public int integer(String key, int fallback, int minimum, int maximum) {
        long value = values.optLong(key, fallback);
        return (int) Math.max(minimum, Math.min(maximum, value));
    }

    public boolean enabled(String key, boolean fallback) {
        return values.optBoolean(key, fallback);
    }

    public String text(String key, String fallback) {
        String value = values.optString(key, fallback);
        return value.length() <= 8192 ? value : fallback;
    }

    public LunarisBarSettings with(String key, Object value) {
        try {
            JSONObject copy = copyJson(values);
            copy.put(key, value);
            return new LunarisBarSettings(copy);
        } catch (JSONException e) {
            return this;
        }
    }

    public LunarisBarSettings withAll(Map<String, ?> overrides) {
        if (overrides == null || overrides.isEmpty()) return this;
        try {
            JSONObject copy = copyJson(values);
            for (Map.Entry<String, ?> entry : overrides.entrySet()) {
                copy.put(entry.getKey(), entry.getValue());
            }
            return new LunarisBarSettings(copy);
        } catch (JSONException e) {
            return this;
        }
    }

    public static int screenWidth(Context context) {
        return Math.round(context.getResources().getConfiguration().windowConfiguration
                .getMaxBounds().width() / context.getResources().getDisplayMetrics().density);
    }

    public static int screenHeight(Context context) {
        return Math.round(context.getResources().getConfiguration().windowConfiguration
                .getMaxBounds().height() / context.getResources().getDisplayMetrics().density);
    }

    public boolean hasScreenProfile(int width, int height) {
        return values.optJSONObject("profile_" + width + "x" + height) != null;
    }

    public static boolean isProfileKey(String key) {
        for (String entry : PROFILE_KEYS) if (entry.equals(key)) return true;
        return false;
    }

    public LunarisBarSettings forScreen(int width, int height) {
        JSONObject profile = values.optJSONObject("profile_" + width + "x" + height);
        if (profile == null) return this;
        try {
            JSONObject copy = null;
            for (String key : PROFILE_KEYS) {
                if (profile.has(key)) {
                    if (copy == null) copy = copyJson(values);
                    copy.put(key, profile.opt(key));
                }
            }
            return copy != null ? new LunarisBarSettings(copy) : this;
        } catch (JSONException e) {
            return this;
        }
    }

    public LunarisBarSettings withScreenProfile(int width, int height, boolean enabled) {
        JSONObject profile = new JSONObject();
        if (enabled) {
            try {
                for (String key : PROFILE_KEYS) {
                    if (values.has(key)) profile.put(key, values.opt(key));
                }
            } catch (JSONException e) {
                return this;
            }
        }
        return with("profile_" + width + "x" + height, enabled ? profile : null);
    }

    public LunarisBarSettings withScreenValue(int width, int height, String key, Object value) {
        String profileKey = "profile_" + width + "x" + height;
        JSONObject profile = values.optJSONObject(profileKey);
        if (profile == null || !isProfileKey(key)) return with(key, value);
        try {
            JSONObject copy = new JSONObject(profile.toString());
            copy.put(key, value);
            return with(profileKey, copy);
        } catch (JSONException e) {
            return this;
        }
    }

    public int getTheme() { return integer("theme", 0, 0, 2); }
    public int getAlignment() { return integer("mini_alignment", 0, 0, 2); }
    public int getScaleAlignment() { return integer("mini_scale_alignment", 0, 0, 2); }
    public float getMiniScale() { return integer("mini_scale", 100, 70, 200) / 100f; }
    public int getOffsetX() { return integer("offset_x", 0, -200, 200); }
    public int getOffsetY() { return integer("offset_y", 0, -24, 100); }
    public int getExpandedMode() { return integer("expanded_mode", 1, 0, 1); }
    public boolean isFullWidth() { return integer("expanded_width", 1, 0, 1) == 0; }
    public boolean isStackedCompact() { return false; }
    public boolean isCapsuleBlur() { return enabled("capsule_blur", true); }
    public boolean isExpandedDepth() { return true; }
    public boolean isCustomRadius() { return false; }
    public int getCornerRadius() { return 42; }
    public int getExpandedShape() { return 1; }
    public int getAnimationStyle() { return 0; }
    public float getAnimationSpeed() { return 1f; }
    public int getBounce() { return 1; }
    public boolean isReducedMotion() { return false; }
    public boolean isHapticsEnabled() { return true; }
    public boolean isCompanionEnabled() { return enabled("companion", true); }
    public boolean isAlwaysVisible() { return false; }
    public int getCapsuleStyle() { return integer("capsule_style", 0, 0, 4); }
    public String getEyeShape() { return text("eye_shape", "auto"); }
    public int getEyeWideAdj() { return integer("eye_wide_adj", 0, -20, 40); }
    public int getEyeHighAdj() { return integer("eye_high_adj", 0, -20, 40); }
    public int getExtraWidth() { return integer("extra_width", 0, -60, 120); }
    public boolean isTapOpensApp() { return enabled("tap_opens_app", false); }
    public boolean isAutoOpen() { return enabled("auto_open", false); }
    public boolean isIosIdle() { return enabled("ios_idle", true); }
    public int getOneCards() { return integer("one_cards", 0, 0, 2); }
    public boolean isOneGrey() { return enabled("one_grey", false); }
    public boolean isOriginGlow() { return enabled("origin_glow", true); }
    public int getMediaBackground() { return integer("media_background", 2, 0, 4); }
    public int getArtworkShape() { return integer("artwork_shape", 4, 0, 31); }
    public int getPlayerIcon() { return integer("player_icon", 0, 0, 2); }
    public boolean isArtworkRotating() { return enabled("rotate_artwork", true); }
    public boolean isEqualizerEnabled() { return enabled("equalizer", true); }
    public boolean isSliderVisible() { return enabled("media_slider", true); }

    public int palette(boolean mini, boolean dark) {
        return integer((mini ? "mini" : "capsule") + (dark ? "_palette_night" : "_palette_day"),
                4, 0, 20);
    }

    public int color(boolean mini, boolean dark, boolean foreground) {
        String prefix = mini ? "mini" : "capsule";
        return integer(prefix + (foreground ? "_foreground" : "_background")
                        + (dark ? "_night" : "_day"),
                foreground ? 0xffffffff : 0xff000000,
                Integer.MIN_VALUE, Integer.MAX_VALUE);
    }

    public float opacity(boolean mini, boolean dark) {
        return integer((mini ? "mini" : "capsule") + (dark ? "_opacity_night" : "_opacity_day"),
                100, 10, 100) / 100f;
    }

    public boolean outline(boolean dark) {
        return enabled(dark ? "outline_night" : "outline_day", dark);
    }

    public boolean shadow(boolean dark) {
        return enabled(dark ? "shadow_night" : "shadow_day", !dark);
    }

    public float getOutlineWidth() { return integer("outline_width", 10, 0, 30) / 10f; }
    public int getShadowElevation() { return integer("shadow_elevation", 12, 0, 32); }
    public float getCollapsedOpacity() { return integer("collapsed_opacity", 0, 0, 100) / 100f; }
    public int getCollapsedBorder() { return integer("collapsed_border", 0, 0, 3); }

    @Override
    public String toString() {
        String cached = cachedJson;
        if (cached == null) {
            cached = values.toString();
            cachedJson = cached;
        }
        return cached;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) return true;
        return other instanceof LunarisBarSettings
                && toString().equals(other.toString());
    }

    @Override
    public int hashCode() {
        int hash = cachedHashCode;
        if (hash == 0) {
            hash = toString().hashCode();
            cachedHashCode = hash;
        }
        return hash;
    }
}
